/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.chat.ChatEvent;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatRouter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.groups.PartyMessageType;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.JoinParty;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/**
 * Parties of phantoms.
 * <ul>
 * <li>Invites from live players: accepted within reason (level gap PartyMaxLevelGap, not busy with a store, dead, returning or another party,
 * PartyInviteAcceptPercent), then the phantom follows and assists the party leader for PartyMinMinutes..PartyMaxMinutes and leaves politely.</li>
 * <li>Phantom-only groups: GroupPercent of farming trips take 1..GroupSizeMax-1 phantoms of the same town and level along.</li>
 * </ul>
 */
public final class PhantomParty
{
	public static final String ACCEPT = "accept";
	public static final String HIGH = "high";
	public static final String LOW = "low";
	public static final String FULL = "full";
	public static final String BUSY = "busy";
	public static final String NO = "no";
	
	public static final AtomicLong INVITES = new AtomicLong();
	public static final AtomicLong ACCEPTED = new AtomicLong();
	public static final AtomicLong GROUPS = new AtomicLong();
	
	private PhantomParty()
	{
	}
	
	/** @return the answer of a phantom to a party invite: ACCEPT, HIGH (the inviter is far above), LOW, FULL, BUSY or NO. */
	public static String decide(Player requestor, Player phantom)
	{
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		if ((brain == null) || phantom.isInParty() || brain.isFollowing() || phantom.isInStoreMode() || phantom.isDead() || (brain.getState() == PhantomBrain.State.RETURN) || (brain.getState() == PhantomBrain.State.SHOP))
		{
			return BUSY;
		}
		if (requestor.isInParty() && !requestor.getParty().isLeader(requestor))
		{
			return BUSY; // only the leader can invite
		}
		final int diff = requestor.getLevel() - phantom.getLevel();
		if (diff > PhantomConfig.PARTY_MAX_LEVEL_GAP)
		{
			return HIGH;
		}
		if (diff < -PhantomConfig.PARTY_MAX_LEVEL_GAP)
		{
			return LOW;
		}
		if (requestor.isInParty() && (requestor.getParty().getMemberCount() >= 9))
		{
			return FULL;
		}
		return Rnd.get(100) < PhantomConfig.PARTY_INVITE_ACCEPT_PERCENT ? ACCEPT : NO;
	}
	
	/** Hook from RequestJoinParty: a live player invited a phantom. */
	public static void onInvite(Player requestor, Player phantom)
	{
		INVITES.incrementAndGet();
		final String decision = decide(requestor, phantom);
		final long delay = Rnd.get(1500, 4000);
		ThreadPool.schedule(() ->
		{
			if (ACCEPT.equals(decision) && accept(requestor, phantom))
			{
				return;
			}
			requestor.sendPacket(new JoinParty(0));
			requestor.sendPacket(new SystemMessage(SystemMessageId.THE_PLAYER_DECLINED_TO_JOIN_YOUR_PARTY));
		}, delay);
		PhantomChatRouter.getInstance().direct(new ChatEvent(ChatEvent.Kind.PARTY_INVITE, phantom, requestor, decision));
	}
	
	private static boolean accept(Player requestor, Player phantom)
	{
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		if ((brain == null) || !requestor.isOnline() || phantom.isInParty() || phantom.isDead())
		{
			return false;
		}
		Party party = requestor.getParty();
		if (party == null)
		{
			final PartyDistributionType type = requestor.getPartyDistributionType();
			party = new Party(requestor, type == null ? PartyDistributionType.FINDERS_KEEPERS : type);
			requestor.setParty(party);
		}
		else if (party.getMemberCount() >= 9)
		{
			return false;
		}
		requestor.sendPacket(new JoinParty(1));
		PhantomStores.close(phantom);
		phantom.joinParty(party);
		final long minutes = Rnd.get(PhantomConfig.PARTY_MIN_MINUTES, PhantomConfig.PARTY_MAX_MINUTES);
		brain.followLeader(party.getLeader(), System.currentTimeMillis() + (minutes * 60_000L));
		ACCEPTED.incrementAndGet();
		return true;
	}
	
	/**
	 * Take a few phantoms of the same town and level along on a farming trip (they follow and assist the leader).
	 * @param leader the phantom going to farm (friends within 2500 of it join and walk along)
	 */
	public static void formGroup(PhantomBrain leader)
	{
		final Player lp = leader.getPlayer();
		final long now = System.currentTimeMillis();
		final var recruiter = PhantomPartyRecruiter.getInstance();
		if (lp.isInParty() || PhantomBuffEngine.boundToCompanion(PhantomBuffEngine.isCompanion(lp), lp.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0) > 0) || recruiter.shouldWaitAtCatacomb(lp, now))
		{
			return;
		}
		final List<PhantomBrain> candidates = new ArrayList<>();
		for (PhantomBrain b : PhantomManager.getInstance().getActive())
		{
			final Player p = b.getPlayer();
			if ((b != leader) && (b.getState() == PhantomBrain.State.TOWN) && b.getHomeTown().equals(leader.getHomeTown()) && !b.isMerchant() && !b.isFollowing() && !p.isInParty() && !p.isInStoreMode() && !p.isDead() && (Math.abs(p.getLevel() - lp.getLevel()) <= 5) && (p.calculateDistance2D(lp) < 2500) && !PhantomBuffEngine.boundToCompanion(PhantomBuffEngine.isCompanion(p), p.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0) > 0)
				&& !recruiter.shouldWaitAtCatacomb(p, now))
			{
				candidates.add(b);
			}
		}
		if (candidates.isEmpty())
		{
			return;
		}
		Collections.shuffle(candidates);
		final int size = Math.min(candidates.size(), Rnd.get(1, PhantomConfig.GROUP_SIZE_MAX - 1));
		final Party party = new Party(lp, PartyDistributionType.FINDERS_KEEPERS);
		lp.setParty(party);
		for (int i = 0; i < size; i++)
		{
			final PhantomBrain b = candidates.get(i);
			b.getPlayer().joinParty(party);
			b.followLeader(lp, Long.MAX_VALUE);
			// Friends standing nearby: they walk along with the leader (no teleports).
		}
		leader.setGroupLeader(true);
		GROUPS.incrementAndGet();
		partyLine(candidates.get(0).getPlayer(), Rnd.nextBoolean() ? "group_hello" : "party_go");
	}
	
	/** Leave the party with a goodbye in party chat. */
	public static void leave(Player phantom, boolean polite)
	{
		final Party party = phantom.getParty();
		if (party == null)
		{
			return;
		}
		if (polite)
		{
			partyLine(phantom, Rnd.nextBoolean() ? "party_bye" : "ru_bye");
		}
		if (party.isLeader(phantom) && allPhantoms(party))
		{
			party.disbandParty();
		}
		else
		{
			party.removePartyMember(phantom, PartyMessageType.LEFT);
		}
	}
	
	public static boolean allPhantoms(Party party)
	{
		for (Player m : party.getMembers())
		{
			if (!PhantomManager.isPhantom(m))
			{
				return false;
			}
		}
		return true;
	}
	
	/** A template line in party chat. */
	public static void partyLine(Player phantom, String section)
	{
		final Party party = phantom.getParty();
		if ((party == null) || !PhantomConfig.CHAT_ENABLED)
		{
			return;
		}
		final Player leader = party.getLeader();
		final String line = PhantomChat.line(section, PhantomChat.persona(phantom), Map.of("name", leader == null ? "" : leader.getName(), "lvl", String.valueOf(phantom.getLevel())));
		PhantomChat.party(phantom, line);
	}
	
	public static String stats()
	{
		return "Party: invites=" + INVITES.get() + " accepted=" + ACCEPTED.get() + " groups=" + GROUPS.get();
	}
}
