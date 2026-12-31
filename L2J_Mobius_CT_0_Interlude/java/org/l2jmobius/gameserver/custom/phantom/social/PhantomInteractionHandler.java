/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 3: Live-Player Interactions).
 */
package org.l2jmobius.gameserver.custom.phantom.social;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomParty;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.chat.ChatEvent;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatRouter;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.DuelManager;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.JoinParty;
import org.l2jmobius.gameserver.network.serverpackets.JoinPledge;
import org.l2jmobius.gameserver.network.serverpackets.L2Friend;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowInfoUpdate;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListAdd;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListAll;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/**
 * Gives phantoms delayed (1.5-4.5s, never 0ms) human-like reactions when a live player initiates
 * party invites, duels, trades, clan invites, or friend requests.
 * Every entrypoint is strictly guarded so disabled phantoms or live-to-live requests have zero overhead.
 */
public final class PhantomInteractionHandler
{
	private static final Logger LOGGER = Logger.getLogger(PhantomInteractionHandler.class.getName());
	
	public static final int DEFAULT_MIN_DELAY_MS = 1500;
	public static final int DEFAULT_MAX_DELAY_MS = 4500;
	public static final int MAX_PARTY_LEVEL_GAP = 15;
	
	public enum Decision
	{
		ACCEPT,
		DECLINE_BUSY,
		DECLINE_LEVEL,
		DECLINE_FULL,
		DECLINE_POLITE,
		DECLINE_HOSTILE
	}
	
	public static final AtomicLong PARTY_REQUESTS = new AtomicLong();
	public static final AtomicLong DUEL_REQUESTS = new AtomicLong();
	public static final AtomicLong TRADE_REQUESTS = new AtomicLong();
	public static final AtomicLong CLAN_REQUESTS = new AtomicLong();
	public static final AtomicLong FRIEND_REQUESTS = new AtomicLong();
	public static final AtomicLong ACCEPTED_TOTAL = new AtomicLong();
	public static final AtomicLong DECLINED_TOTAL = new AtomicLong();
	
	private PhantomInteractionHandler()
	{
	}
	
	/**
	 * Computes a human-like reaction delay strictly in [1500..4500] ms (or configured bounds >= 1500).
	 */
	public static long computeInteractionDelayMs()
	{
		final int min = Math.max(DEFAULT_MIN_DELAY_MS, PhantomConfig.INTERACTION_DELAY_MIN_MS > 0 ? PhantomConfig.INTERACTION_DELAY_MIN_MS : DEFAULT_MIN_DELAY_MS);
		final int max = Math.max(min, PhantomConfig.INTERACTION_DELAY_MAX_MS > 0 ? PhantomConfig.INTERACTION_DELAY_MAX_MS : DEFAULT_MAX_DELAY_MS);
		return Rnd.get(min, max);
	}
	
	// ------------------------------------------------------------------ pure decision matrices (unit-testable)
	
	/**
	 * Computes acceptance probability (0..100) for a party invite based on persona and relationship sentiment.
	 */
	public static int partyAcceptChance(PhantomPersona persona, double sentiment)
	{
		final PhantomPersona.Archetype arch = persona == null ? PhantomPersona.Archetype.CASUAL_EXPLORER : persona.archetype();
		int base = switch (arch)
		{
			case PARTY_SOCIAL -> 82;
			case PVP_HUNTER -> 60;
			case CASUAL_EXPLORER -> 52;
			case TRADER_CRAFTER -> 35;
			case SOLO_GRINDER -> 25;
		};
		final double s = PhantomRelationshipMemory.clamp(sentiment);
		if (s < 0.25)
		{
			return 0; // ENEMY never accepted
		}
		base += (int) Math.round((s - 0.50) * 60.0);
		return Math.max(0, Math.min(100, base));
	}
	
	public static Decision decidePartyInvite(PhantomPersona persona, double sentiment, int levelDiff, boolean alreadyInParty, boolean busy, boolean targetPartyFull, int roll0To99)
	{
		if (alreadyInParty || busy)
		{
			return Decision.DECLINE_BUSY;
		}
		if (targetPartyFull)
		{
			return Decision.DECLINE_FULL;
		}
		final int maxGap = PhantomConfig.PARTY_MAX_LEVEL_GAP > 0 ? Math.min(MAX_PARTY_LEVEL_GAP, PhantomConfig.PARTY_MAX_LEVEL_GAP) : MAX_PARTY_LEVEL_GAP;
		if (Math.abs(levelDiff) > maxGap)
		{
			return Decision.DECLINE_LEVEL;
		}
		if (sentiment < 0.25)
		{
			return Decision.DECLINE_HOSTILE;
		}
		final int chance = partyAcceptChance(persona, sentiment);
		return roll0To99 < chance ? Decision.ACCEPT : Decision.DECLINE_POLITE;
	}
	
	/**
	 * Computes acceptance probability (0..100) for a duel request.
	 */
	public static int duelAcceptChance(PhantomPersona persona, double sentiment, double hpRatio, boolean inCombat)
	{
		if (inCombat || (hpRatio < 0.70))
		{
			return 0;
		}
		final PhantomPersona.Archetype arch = persona == null ? PhantomPersona.Archetype.CASUAL_EXPLORER : persona.archetype();
		int base = switch (arch)
		{
			case PVP_HUNTER -> 85;
			case PARTY_SOCIAL -> 55;
			case SOLO_GRINDER -> 40;
			case CASUAL_EXPLORER -> 30;
			case TRADER_CRAFTER -> 10;
		};
		final double s = PhantomRelationshipMemory.clamp(sentiment);
		if (s >= 0.60)
		{
			base += 20; // FRIENDLY / ALLY friendly spar
		}
		else if (s < 0.25)
		{
			base += (arch == PhantomPersona.Archetype.PVP_HUNTER) ? 10 : -15;
		}
		return Math.max(0, Math.min(100, base));
	}
	
	public static Decision decideDuelRequest(PhantomPersona persona, double sentiment, double hpRatio, boolean inCombat, boolean busy, int roll0To99)
	{
		if (busy || inCombat || (hpRatio < 0.70))
		{
			return Decision.DECLINE_BUSY;
		}
		final int chance = duelAcceptChance(persona, sentiment, hpRatio, inCombat);
		return roll0To99 < chance ? Decision.ACCEPT : Decision.DECLINE_POLITE;
	}
	
	/**
	 * Computes acceptance probability (0..100) for a trade request.
	 */
	public static int tradeAcceptChance(PhantomPersona persona, double sentiment, boolean inCombat)
	{
		if (inCombat)
		{
			return 0;
		}
		final PhantomPersona.Archetype arch = persona == null ? PhantomPersona.Archetype.CASUAL_EXPLORER : persona.archetype();
		int base = switch (arch)
		{
			case TRADER_CRAFTER -> 80;
			case PARTY_SOCIAL -> 55;
			case CASUAL_EXPLORER -> 45;
			case PVP_HUNTER -> 25;
			case SOLO_GRINDER -> 20;
		};
		final double s = PhantomRelationshipMemory.clamp(sentiment);
		if (s < 0.25)
		{
			return 5;
		}
		base += (int) Math.round((s - 0.50) * 50.0);
		return Math.max(0, Math.min(100, base));
	}
	
	public static Decision decideTradeRequest(PhantomPersona persona, double sentiment, boolean inCombat, boolean busy, int roll0To99)
	{
		if (busy || inCombat)
		{
			return Decision.DECLINE_BUSY;
		}
		final int chance = tradeAcceptChance(persona, sentiment, inCombat);
		return roll0To99 < chance ? Decision.ACCEPT : Decision.DECLINE_POLITE;
	}
	
	public static Decision decideClanInvite(PhantomPersona persona, double sentiment, boolean alreadyInClan, int roll0To99)
	{
		if (alreadyInClan)
		{
			return Decision.DECLINE_BUSY;
		}
		if (sentiment < 0.30)
		{
			return Decision.DECLINE_HOSTILE;
		}
		final PhantomPersona.Archetype arch = persona == null ? PhantomPersona.Archetype.CASUAL_EXPLORER : persona.archetype();
		int chance = switch (arch)
		{
			case PARTY_SOCIAL -> 65;
			case PVP_HUNTER -> 55;
			case CASUAL_EXPLORER -> 40;
			case TRADER_CRAFTER -> 30;
			case SOLO_GRINDER -> 20;
		};
		chance += (int) Math.round((PhantomRelationshipMemory.clamp(sentiment) - 0.50) * 45.0);
		return roll0To99 < Math.max(0, Math.min(95, chance)) ? Decision.ACCEPT : Decision.DECLINE_POLITE;
	}
	
	public static Decision decideFriendInvite(PhantomPersona persona, double sentiment, boolean alreadyFriends, int roll0To99)
	{
		if (alreadyFriends)
		{
			return Decision.DECLINE_BUSY;
		}
		if (sentiment < 0.25)
		{
			return Decision.DECLINE_HOSTILE;
		}
		final PhantomPersona.Archetype arch = persona == null ? PhantomPersona.Archetype.CASUAL_EXPLORER : persona.archetype();
		int chance = switch (arch)
		{
			case PARTY_SOCIAL -> 88;
			case CASUAL_EXPLORER -> 72;
			case TRADER_CRAFTER -> 65;
			case PVP_HUNTER -> 50;
			case SOLO_GRINDER -> 40;
		};
		chance += (int) Math.round((PhantomRelationshipMemory.clamp(sentiment) - 0.50) * 50.0);
		return roll0To99 < Math.max(0, Math.min(98, chance)) ? Decision.ACCEPT : Decision.DECLINE_POLITE;
	}
	
	// ------------------------------------------------------------------ live packet hooks
	
	/**
	 * Handles a party invite from a live player to a phantom.
	 */
	public static void onPartyInvite(Player requestor, Player phantom)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.INTERACTIONS_ENABLED || (requestor == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		PARTY_REQUESTS.incrementAndGet();
		PhantomParty.INVITES.incrementAndGet();
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), requestor.getObjectId());
		final boolean busy = (brain == null) || brain.isFollowing() || phantom.isInStoreMode() || phantom.isDead() || (brain.getState() == PhantomBrain.State.RETURN) || (brain.getState() == PhantomBrain.State.SHOP) || (requestor.isInParty() && !requestor.getParty().isLeader(requestor));
		final boolean full = requestor.isInParty() && (requestor.getParty().getMemberCount() >= 9);
		final int diff = requestor.getLevel() - phantom.getLevel();
		final Decision dec = decidePartyInvite(brain != null ? brain.getPersona() : null, sentiment, diff, phantom.isInParty(), busy, full, Rnd.get(100));
		
		final String legacyCode = switch (dec)
		{
			case ACCEPT -> PhantomParty.ACCEPT;
			case DECLINE_LEVEL -> diff > 0 ? PhantomParty.HIGH : PhantomParty.LOW;
			case DECLINE_FULL -> PhantomParty.FULL;
			case DECLINE_BUSY -> PhantomParty.BUSY;
			default -> PhantomParty.NO;
		};
		
		final long delay = computeInteractionDelayMs();
		ThreadPool.schedule(() ->
		{
			if (!requestor.isOnline() || !phantom.isOnline())
			{
				return;
			}
			if ((dec == Decision.ACCEPT) && acceptParty(requestor, phantom, brain))
			{
				ACCEPTED_TOTAL.incrementAndGet();
				PhantomRelationshipMemory.getInstance().recordParty(phantom.getObjectId(), requestor.getObjectId());
				sayInteractionLine(phantom, requestor, "interaction_party_accept", "го, кинул плюс");
				return;
			}
			DECLINED_TOTAL.incrementAndGet();
			requestor.sendPacket(new JoinParty(0));
			requestor.sendPacket(new SystemMessage(SystemMessageId.THE_PLAYER_DECLINED_TO_JOIN_YOUR_PARTY));
			final String section = (dec == Decision.DECLINE_HOSTILE) ? "relationship_rival_taunt" : "interaction_party_decline";
			sayInteractionLine(phantom, requestor, section, "сори, ща занят");
		}, delay);
		if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED)
		{
			final boolean accepted = Decision.ACCEPT == dec;
			ThreadPool.schedule(() ->
			{
				if (requestor.isOnline() && phantom.isOnline())
				{
					org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(phantom, requestor, accepted ? org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.PARTY_INVITE : org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.PARTY_REFUSED);
				}
			}, delay + 500);
			return;
		}
		PhantomChatRouter.getInstance().direct(new ChatEvent(ChatEvent.Kind.PARTY_INVITE, phantom, requestor, legacyCode));
	}
	
	private static boolean acceptParty(Player requestor, Player phantom, PhantomBrain brain)
	{
		if ((brain == null) || !requestor.isOnline() || phantom.isInParty() || phantom.isDead())
		{
			return false;
		}
		Party party = requestor.getParty();
		if (party == null)
		{
			final PartyDistributionType type = requestor.getPartyDistributionType() != null ? requestor.getPartyDistributionType() : PartyDistributionType.FINDERS_KEEPERS;
			party = new Party(requestor, type);
			requestor.setParty(party);
		}
		if (party.getMemberCount() >= 9)
		{
			return false;
		}
		requestor.sendPacket(new JoinParty(1));
		phantom.joinParty(party);
		final long until = System.currentTimeMillis() + (Rnd.get(PhantomConfig.PARTY_MIN_MINUTES, PhantomConfig.PARTY_MAX_MINUTES) * 60_000L);
		brain.followLeader(requestor, until);
		PhantomParty.ACCEPTED.incrementAndGet();
		return true;
	}
	
	/**
	 * Handles a duel request from a live player to a phantom (called from RequestDuelStart).
	 */
	public static void onDuelRequest(Player requestor, Player phantom, int partyDuel)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.INTERACTIONS_ENABLED || (requestor == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		DUEL_REQUESTS.incrementAndGet();
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), requestor.getObjectId());
		final double hpRatio = phantom.getMaxHp() > 0 ? (phantom.getCurrentHp() / phantom.getMaxHp()) : 0.0;
		final boolean busy = (brain == null) || phantom.isDead() || phantom.isInStoreMode() || phantom.isInDuel() || (partyDuel == 1);
		final Decision dec = decideDuelRequest(brain != null ? brain.getPersona() : null, sentiment, hpRatio, phantom.isInCombat(), busy, Rnd.get(100));
		
		final long delay = computeInteractionDelayMs();
		ThreadPool.schedule(() ->
		{
			if (!requestor.isOnline() || !phantom.isOnline())
			{
				return;
			}
			try
			{
				if ((dec == Decision.ACCEPT) && !requestor.isInDuel() && !phantom.isInDuel() && requestor.canDuel() && phantom.canDuel() && requestor.isInsideRadius2D(phantom, 400))
				{
					ACCEPTED_TOTAL.incrementAndGet();
					final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_ACCEPTED_YOUR_CHALLENGE_TO_A_DUEL_THE_DUEL_WILL_BEGIN_IN_A_FEW_MOMENTS);
					msg.addString(phantom.getName());
					requestor.sendPacket(msg);
					DuelManager.getInstance().addDuel(requestor, phantom, 0);
					PhantomRelationshipMemory.getInstance().recordDuel(phantom.getObjectId(), requestor.getObjectId());
					sayInteractionLine(phantom, requestor, "interaction_duel_accept", "го пвп, погнали");
				}
				else
				{
					DECLINED_TOTAL.incrementAndGet();
					final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_DECLINED_YOUR_CHALLENGE_TO_A_DUEL);
					msg.addPcName(phantom);
					requestor.sendPacket(msg);
					sayInteractionLine(phantom, requestor, "interaction_duel_decline", "не, ща не до дуэли");
				}
			}
			finally
			{
				phantom.setActiveRequester(null);
				requestor.onTransactionResponse();
			}
		}, delay);
	}
	
	/**
	 * Handles a trade request from a live player to a phantom (called from TradeRequest).
	 * Always schedules a safe 15-25s auto-cancel if accepted so phantoms never get stuck in a trade window.
	 */
	public static void onTradeRequest(Player requestor, Player phantom)
	{
		if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED && (requestor != null) && (phantom != null) && PhantomManager.isPhantom(phantom))
		{
			org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(phantom, requestor, org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.TRADE_REQUEST);
		}
		if (!PhantomConfig.ENABLED || !PhantomConfig.INTERACTIONS_ENABLED || (requestor == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		TRADE_REQUESTS.incrementAndGet();
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), requestor.getObjectId());
		final boolean busy = (brain == null) || phantom.isDead() || phantom.isInStoreMode() || (phantom.getActiveTradeList() != null);
		final Decision dec = decideTradeRequest(brain != null ? brain.getPersona() : null, sentiment, phantom.isInCombat(), busy, Rnd.get(100));
		
		final long delay = computeInteractionDelayMs();
		ThreadPool.schedule(() ->
		{
			if (!requestor.isOnline() || !phantom.isOnline())
			{
				return;
			}
			try
			{
				if ((dec == Decision.ACCEPT) && !requestor.isRequestExpired() && !phantom.isAlikeDead() && !requestor.isAlikeDead() && !phantom.isInStoreMode() && !requestor.isInStoreMode() && (phantom.getActiveTradeList() == null) && (requestor.getActiveTradeList() == null) && (phantom.calculateDistance3D(requestor) <= 150))
				{
					ACCEPTED_TOTAL.incrementAndGet();
					phantom.startTrade(requestor);
					PhantomRelationshipMemory.getInstance().recordTrade(phantom.getObjectId(), requestor.getObjectId());
					// Safe auto-cancel after 15..25s so phantom never remains stuck in an open trade window.
					final long autoCloseMs = Rnd.get(15_000, 25_000);
					ThreadPool.schedule(() ->
					{
						if (phantom.getActiveTradeList() != null)
						{
							phantom.cancelActiveTrade();
						}
					}, autoCloseMs);
				}
				else
				{
					DECLINED_TOTAL.incrementAndGet();
					final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_DENIED_YOUR_REQUEST_TO_TRADE);
					msg.addString(phantom.getName());
					requestor.sendPacket(msg);
					sayInteractionLine(phantom, requestor, "interaction_trade_decline", "сори, не торгуюсь сейчас");
				}
			}
			finally
			{
				phantom.setActiveRequester(null);
				requestor.onTransactionResponse();
			}
		}, delay);
	}
	
	/**
	 * Handles a clan invite from a live player to a phantom (called from RequestJoinPledge).
	 */
	public static void onClanInvite(Player requestor, Player phantom, int pledgeType)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.INTERACTIONS_ENABLED || (requestor == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		CLAN_REQUESTS.incrementAndGet();
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), requestor.getObjectId());
		final Decision dec = decideClanInvite(brain != null ? brain.getPersona() : null, sentiment, phantom.getClanId() != 0, Rnd.get(100));
		
		final long delay = computeInteractionDelayMs();
		ThreadPool.schedule(() ->
		{
			if (!requestor.isOnline() || !phantom.isOnline())
			{
				return;
			}
			try
			{
				final Clan clan = requestor.getClan();
				if ((dec == Decision.ACCEPT) && (clan != null) && (phantom.getClanId() == 0) && clan.checkClanJoinCondition(requestor, phantom, pledgeType))
				{
					ACCEPTED_TOTAL.incrementAndGet();
					phantom.sendPacket(new JoinPledge(requestor.getClanId()));
					phantom.setPledgeType(pledgeType);
					if (pledgeType == Clan.SUBUNIT_ACADEMY)
					{
						phantom.setPowerGrade(9);
						phantom.setLvlJoinedAcademy(phantom.getLevel());
					}
					else
					{
						phantom.setPowerGrade(5);
					}
					clan.addClanMember(phantom);
					phantom.setClanPrivileges(clan.getRankPrivs(phantom.getPowerGrade()));
					final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_JOINED_THE_CLAN);
					sm.addString(phantom.getName());
					clan.broadcastToOnlineMembers(sm);
					if (clan.getCastleId() > 0)
					{
						final Castle castle = CastleManager.getInstance().getCastleByOwner(clan);
						if (castle != null)
						{
							castle.giveResidentialSkills(phantom);
						}
					}
					clan.broadcastToOtherOnlineMembers(new PledgeShowMemberListAdd(phantom), phantom);
					clan.broadcastToOnlineMembers(new PledgeShowInfoUpdate(clan));
					phantom.sendPacket(new PledgeShowMemberListAll(clan, phantom));
					phantom.setClanJoinExpiryTime(0);
					phantom.broadcastUserInfo();
					PhantomRelationshipMemory.getInstance().recordParty(phantom.getObjectId(), requestor.getObjectId());
				}
				else
				{
					DECLINED_TOTAL.incrementAndGet();
					final SystemMessage sm = new SystemMessage(SystemMessageId.S1_DID_NOT_RESPOND_INVITATION_TO_THE_CLAN_HAS_BEEN_CANCELLED);
					sm.addString(phantom.getName());
					requestor.sendPacket(sm);
					sayInteractionLine(phantom, requestor, "interaction_clan_decline", "спасибо, но пока без клана бегаю");
				}
			}
			finally
			{
				phantom.getRequest().onRequestResponse();
				requestor.getRequest().onRequestResponse();
			}
		}, delay);
	}
	
	/**
	 * Handles a friend invite from a live player to a phantom (called from RequestFriendInvite).
	 */
	public static void onFriendInvite(Player requestor, Player phantom)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.INTERACTIONS_ENABLED || (requestor == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		FRIEND_REQUESTS.incrementAndGet();
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), requestor.getObjectId());
		final boolean already = phantom.getFriendList().contains(requestor.getObjectId()) || requestor.getFriendList().contains(phantom.getObjectId());
		final Decision dec = decideFriendInvite(brain != null ? brain.getPersona() : null, sentiment, already, Rnd.get(100));
		
		final long delay = computeInteractionDelayMs();
		ThreadPool.schedule(() ->
		{
			if (!requestor.isOnline() || !phantom.isOnline())
			{
				return;
			}
			try
			{
				if ((dec == Decision.ACCEPT) && !phantom.getFriendList().contains(requestor.getObjectId()) && !requestor.getFriendList().contains(phantom.getObjectId()))
				{
					try (Connection con = DatabaseFactory.getConnection();
						PreparedStatement ps = con.prepareStatement("INSERT INTO character_friends (charId, friendId) VALUES (?, ?), (?, ?)"))
					{
						ps.setInt(1, requestor.getObjectId());
						ps.setInt(2, phantom.getObjectId());
						ps.setInt(3, phantom.getObjectId());
						ps.setInt(4, requestor.getObjectId());
						ps.execute();
						requestor.getFriendList().add(phantom.getObjectId());
						phantom.getFriendList().add(requestor.getObjectId());
						final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_BEEN_ADDED_TO_YOUR_FRIENDS_LIST);
						msg.addString(phantom.getName());
						requestor.sendPacket(msg);
						requestor.sendPacket(new L2Friend(phantom, 1));
						ACCEPTED_TOTAL.incrementAndGet();
						PhantomRelationshipMemory.getInstance().recordChat(phantom.getObjectId(), requestor.getObjectId());
					}
					catch (Exception e)
					{
						LOGGER.warning("Phantoms: friend add failed: " + e.getMessage());
					}
				}
				else
				{
					DECLINED_TOTAL.incrementAndGet();
					requestor.sendPacket(new SystemMessage(SystemMessageId.YOU_HAVE_FAILED_TO_ADD_A_FRIEND_TO_YOUR_FRIENDS_LIST));
				}
			}
			finally
			{
				phantom.setActiveRequester(null);
				requestor.onTransactionResponse();
			}
		}, delay);
	}
	
	private static void sayInteractionLine(Player phantom, Player requestor, String section, String fallback)
	{
		if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED && (section.startsWith("interaction_party") || section.startsWith("interaction_trade") || section.equals("relationship_rival_taunt")))
		{
			// Persona event chat answers party/trade requests itself (party or whisper, not general chat).
			return;
		}
		if (!PhantomConfig.CHAT_ENABLED || !phantom.isSpawned() || phantom.isDead())
		{
			return;
		}
		final String line = PhantomChat.line(section, PhantomChat.persona(phantom), Map.of("name", requestor.getName()));
		PhantomChat.say(phantom, line != null ? line : fallback);
	}
	
	public static String stats()
	{
		return "interactions[party=" + PARTY_REQUESTS.get() + " duel=" + DUEL_REQUESTS.get() + " trade=" + TRADE_REQUESTS.get() + " clan=" + CLAN_REQUESTS.get() + " friend=" + FRIEND_REQUESTS.get() + " ok=" + ACCEPTED_TOTAL.get() + " no=" + DECLINED_TOTAL.get() + "]";
	}
}
