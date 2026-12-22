/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomParty;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomInteractionHandler;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.DuelManager;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinParty;

/**
 * Phase 7: Action-Driven Chat Bridge.
 * Turns natural Russian/English player requests (or structured GrokBrain {@code [ACTION:...]} tags)
 * into real, human-delayed (1.2..3.5s) in-world phantom actions: buffs, heals/res, party invites,
 * duels, temporary follow-leader, and factual gear/goal status replies.
 */
public final class PhantomChatActionBridge
{
	public enum ActionType
	{
		NONE,
		BUFF,
		HEAL_RES,
		PARTY,
		DUEL,
		FOLLOW,
		GEAR_STATUS
	}
	
	public record ParsedAction(ActionType action, String cleanReply)
	{
	}
	
	private static final Pattern ACTION_TAG = Pattern.compile("\\[ACTION:([A-Za-z_]+)\\]", Pattern.CASE_INSENSITIVE);
	
	// Order matters: more specific requests first.
	private static final Pattern PAT_GEAR_STATUS = Pattern.compile(
		"что за пушк|какая пушк|какой шмот|покажи шмот|какой лвл|какой у тебя лвл|что делаешь|куда идеш|куда идёш|чем занят|what weapon|your gear",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern PAT_HEAL_RES = Pattern.compile(
		"\\bхил|хильни|подхил|\\bрес\\b|ресни|подними|\\bheal\\b|\\bres\\b",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern PAT_BUFF = Pattern.compile(
		"\\bбаф|бафни|дай баф|кинь баф|\\bвв\\b|\\bww\\b|\\bacumen\\b|\\bhaste\\b|\\bempower\\b|\\bmight\\b|\\bshield\\b|\\bbuff\\b",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern PAT_PARTY = Pattern.compile(
		"\\bпати\\b|инвайт|го в кп|возьми в пати|кинь пати|возьмешь в пати|\\bparty\\b|\\binv\\b",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern PAT_DUEL = Pattern.compile(
		"\\bдуэл|\\bдуел|1х1|1x1|1v1|го пвп|\\bпвп\\b|\\bduel\\b",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern PAT_FOLLOW = Pattern.compile(
		"за мной|пошли со мной|пошли\\b|\\bидем\\b|\\bидём\\b|\\bfollow\\b",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	
	/** Interlude targetable buff skill IDs verified against game XML. */
	private static final int[] TARGETABLE_BUFFS =
	{
		1204, // Wind Walk
		1040, // Shield
		1068, // Might
		1085, // Acumen
		1086, // Haste
		1059, // Empower
		1045, // Bless the Body
		1048, // Bless the Soul
		1035, // Mental Shield
		1077, // Focus
		1242, // Death Whisper
		1240, // Guidance
		1087, // Agility
		1078, // Concentration
		1036, // Magic Barrier
		1062, // Berserker Spirit
		1044, // Regeneration
		1303, // Wild Magic
		1388, // Greater Might
		1389  // Greater Shield
	};
	
	private static final int[] RES_SKILLS =
	{
		1016, // Resurrection
		1254  // Mass Resurrection
	};
	
	private static final int[] HEAL_SKILLS =
	{
		1218, // Greater Battle Heal
		1217, // Greater Heal
		1401, // Major Heal
		1015, // Battle Heal
		1011, // Heal
		1020, // Vitalize
		1258  // Restore Life
	};
	
	public static final int ACTION_RANGE = 900;
	public static final int DEFAULT_MIN_DELAY_MS = 1200;
	public static final int DEFAULT_MAX_DELAY_MS = 3500;
	
	public final AtomicLong executed = new AtomicLong();
	public final AtomicLong buffs = new AtomicLong();
	public final AtomicLong heals = new AtomicLong();
	public final AtomicLong parties = new AtomicLong();
	public final AtomicLong duels = new AtomicLong();
	public final AtomicLong follows = new AtomicLong();
	public final AtomicLong gearReplies = new AtomicLong();
	
	private PhantomChatActionBridge()
	{
	}
	
	/**
	 * Detects a natural Russian/English actionable intent from a live player's chat message.
	 * Works in both {@code template} and {@code grok} chat modes without any external API.
	 * @param text raw incoming chat text
	 * @return detected {@link ActionType} or {@link ActionType#NONE}
	 */
	public static ActionType detectIntent(String text)
	{
		if ((text == null) || text.isBlank())
		{
			return ActionType.NONE;
		}
		final String trimmed = text.trim();
		if (PAT_GEAR_STATUS.matcher(trimmed).find())
		{
			return ActionType.GEAR_STATUS;
		}
		if (PAT_HEAL_RES.matcher(trimmed).find())
		{
			return ActionType.HEAL_RES;
		}
		if (PAT_BUFF.matcher(trimmed).find())
		{
			return ActionType.BUFF;
		}
		if (PAT_PARTY.matcher(trimmed).find())
		{
			return ActionType.PARTY;
		}
		if (PAT_DUEL.matcher(trimmed).find())
		{
			return ActionType.DUEL;
		}
		if (PAT_FOLLOW.matcher(trimmed).find())
		{
			return ActionType.FOLLOW;
		}
		return ActionType.NONE;
	}
	
	/**
	 * Parses and strips an optional {@code [ACTION:<TYPE>]} tag produced by {@link GrokBrain}.
	 * @param rawReply model output text
	 * @return {@link ParsedAction} with the extracted action and clean displayable text
	 */
	public static ParsedAction parseGrokActionTag(String rawReply)
	{
		if (rawReply == null)
		{
			return new ParsedAction(ActionType.NONE, "");
		}
		final Matcher m = ACTION_TAG.matcher(rawReply);
		ActionType found = ActionType.NONE;
		if (m.find())
		{
			final String token = m.group(1).toUpperCase(Locale.ROOT).trim();
			found = switch (token)
			{
				case "BUFF" -> ActionType.BUFF;
				case "HEAL", "RES", "HEAL_RES" -> ActionType.HEAL_RES;
				case "PARTY", "INVITE" -> ActionType.PARTY;
				case "DUEL", "PVP" -> ActionType.DUEL;
				case "FOLLOW" -> ActionType.FOLLOW;
				case "GEAR", "STATUS", "GEAR_STATUS" -> ActionType.GEAR_STATUS;
				default -> ActionType.NONE;
			};
		}
		final String cleaned = ACTION_TAG.matcher(rawReply).replaceAll("").replaceAll("\\s{2,}", " ").trim();
		return new ParsedAction(found, cleaned);
	}
	
	/**
	 * Builds a factual Russian gear + current goal status line for a phantom.
	 * Pure helper for unit tests and live {@link ActionType#GEAR_STATUS} replies.
	 */
	public static String formatGearStatusRu(int level, String className, String weaponName, int enchantLevel, String currentGoalRu)
	{
		final String cls = (className == null) || className.isBlank() ? "боец" : className;
		final String wpn;
		if ((weaponName == null) || weaponName.isBlank())
		{
			wpn = "без пушки";
		}
		else if (enchantLevel > 0)
		{
			wpn = weaponName + " +" + enchantLevel;
		}
		else
		{
			wpn = weaponName;
		}
		final String goal = (currentGoalRu == null) || currentGoalRu.isBlank() ? "качаюсь потихоньку" : currentGoalRu;
		return level + " лвл " + cls + ", " + wpn + ", сейчас " + goal;
	}
	
	/**
	 * Schedules the detected in-world action with a realistic human reaction delay (1.2..3.5s).
	 * @param event the chat event that triggered this action
	 * @param action the resolved action type
	 * @param replyAlreadySent true if GrokBrain/TemplateBrain already delivered a text reply
	 * @return true if an action was scheduled
	 */
	public boolean scheduleAction(ChatEvent event, ActionType action, boolean replyAlreadySent)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.CHAT_ACTIONS_ENABLED || (event == null) || (action == null) || (action == ActionType.NONE))
		{
			return false;
		}
		final Player phantom = event.phantom();
		final Player sender = event.sender();
		if ((phantom == null) || (sender == null) || !PhantomManager.isPhantom(phantom))
		{
			return false;
		}
		final long delay = Rnd.get(DEFAULT_MIN_DELAY_MS, DEFAULT_MAX_DELAY_MS);
		ThreadPool.schedule(() -> execute(event, phantom, sender, action, replyAlreadySent), delay);
		return true;
	}
	
	private void execute(ChatEvent event, Player phantom, Player sender, ActionType action, boolean replyAlreadySent)
	{
		if (!phantom.isOnline() || !sender.isOnline() || phantom.isDead() || phantom.isInStoreMode())
		{
			return;
		}
		switch (action)
		{
			case BUFF -> executeBuff(event, phantom, sender, replyAlreadySent);
			case HEAL_RES -> executeHealOrRes(event, phantom, sender, replyAlreadySent);
			case PARTY -> executeParty(event, phantom, sender, replyAlreadySent);
			case DUEL -> executeDuel(event, phantom, sender, replyAlreadySent);
			case FOLLOW -> executeFollow(event, phantom, sender, replyAlreadySent);
			case GEAR_STATUS -> executeGearStatus(event, phantom, sender);
			default ->
			{
			}
		}
	}
	
	private void executeBuff(ChatEvent event, Player phantom, Player sender, boolean replyAlreadySent)
	{
		final List<Skill> knownBuffs = new ArrayList<>();
		for (int id : TARGETABLE_BUFFS)
		{
			final Skill sk = phantom.getKnownSkill(id);
			if ((sk != null) && !phantom.isSkillDisabled(sk))
			{
				knownBuffs.add(sk);
			}
		}
		if (knownBuffs.isEmpty())
		{
			if (!replyAlreadySent)
			{
				replyLine(event, phantom, sender, "chat_action_not_buffer", "я не бафер, сори");
			}
			return;
		}
		if (sender.isDead() || (phantom.calculateDistance3D(sender) > ACTION_RANGE))
		{
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, "подойди ближе, кину баф");
			}
			return;
		}
		final int count = Math.min(knownBuffs.size(), Rnd.get(1, 3));
		executed.incrementAndGet();
		buffs.incrementAndGet();
		if (PhantomConfig.RELATIONSHIP_ENABLED)
		{
			PhantomRelationshipMemory.getInstance().recordBuff(phantom.getObjectId(), sender.getObjectId());
		}
		if (!replyAlreadySent)
		{
			replyLine(event, phantom, sender, "chat_action_buff", "держи баф");
		}
		for (int i = 0; i < count; i++)
		{
			final Skill sk = knownBuffs.get(i);
			final long offsetMs = i * 1500L;
			ThreadPool.schedule(() ->
			{
				if (!phantom.isOnline() || !sender.isOnline() || phantom.isDead() || sender.isDead() || (phantom.calculateDistance3D(sender) > ACTION_RANGE))
				{
					return;
				}
				phantom.setTarget(sender);
				phantom.useMagic(sk, false, false);
			}, offsetMs);
		}
	}
	
	private void executeHealOrRes(ChatEvent event, Player phantom, Player sender, boolean replyAlreadySent)
	{
		if (phantom.calculateDistance3D(sender) > ACTION_RANGE)
		{
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, "далеко стоишь, не достаю");
			}
			return;
		}
		if (sender.isDead())
		{
			for (int id : RES_SKILLS)
			{
				final Skill sk = phantom.getKnownSkill(id);
				if ((sk != null) && !phantom.isSkillDisabled(sk))
				{
					phantom.setTarget(sender);
					phantom.useMagic(sk, false, false);
					executed.incrementAndGet();
					heals.incrementAndGet();
					if (PhantomConfig.RELATIONSHIP_ENABLED)
					{
						PhantomRelationshipMemory.getInstance().recordRes(phantom.getObjectId(), sender.getObjectId());
					}
					if (!replyAlreadySent)
					{
						replyRaw(event, phantom, sender, "ресаю, вставай");
					}
					return;
				}
			}
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, "у меня реса нет, сори");
			}
			return;
		}
		if (sender.getCurrentHp() < (sender.getMaxHp() * 0.95))
		{
			for (int id : HEAL_SKILLS)
			{
				final Skill sk = phantom.getKnownSkill(id);
				if ((sk != null) && !phantom.isSkillDisabled(sk))
				{
					phantom.setTarget(sender);
					phantom.useMagic(sk, false, false);
					executed.incrementAndGet();
					heals.incrementAndGet();
					if (PhantomConfig.RELATIONSHIP_ENABLED)
					{
						PhantomRelationshipMemory.getInstance().recordHeal(phantom.getObjectId(), sender.getObjectId());
					}
					if (!replyAlreadySent)
					{
						replyRaw(event, phantom, sender, "лови хил");
					}
					return;
				}
			}
		}
		if (!replyAlreadySent)
		{
			replyLine(event, phantom, sender, "chat_action_not_buffer", "я не хил, сори");
		}
	}
	
	private void executeParty(ChatEvent event, Player phantom, Player sender, boolean replyAlreadySent)
	{
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final PhantomPersona persona = brain != null ? brain.getPersona() : null;
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), sender.getObjectId());
		final int levelGap = Math.abs(phantom.getLevel() - sender.getLevel());
		if ((sentiment < 0.25) || (levelGap > PhantomInteractionHandler.MAX_PARTY_LEVEL_GAP))
		{
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, levelGap > PhantomInteractionHandler.MAX_PARTY_LEVEL_GAP ? "разница по лвлу большая" : "не, без пати");
			}
			return;
		}
		// Case 1: Phantom is leader of a party with room and live player is solo -> send party invite.
		if (phantom.isInParty())
		{
			final Party party = phantom.getParty();
			if ((party != null) && party.isLeader(phantom) && (party.getMemberCount() < 9) && !sender.isInParty() && !sender.isProcessingRequest())
			{
				final PartyDistributionType dist = party.getDistributionType();
				if (phantom.offerPartyInvitation(sender, party, dist))
				{
					party.setPendingInvitation(true);
					sender.sendPacket(new AskJoinParty(phantom.getName(), dist));
					executed.incrementAndGet();
					parties.incrementAndGet();
					if (!replyAlreadySent)
					{
						replyRaw(event, phantom, sender, "кинул пати, принимай");
					}
					return;
				}
			}
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, "я уже в фуловой пати, сори");
			}
			return;
		}
		// Case 2: Both solo -> phantom offers a new party invite to live player.
		if (!sender.isInParty() && !sender.isProcessingRequest())
		{
			final int chance = PhantomInteractionHandler.partyAcceptChance(persona, sentiment);
			if (Rnd.get(100) < chance)
			{
				final PartyDistributionType dist = PartyDistributionType.FINDERS_KEEPERS;
				if (phantom.offerPartyInvitation(sender, null, dist))
				{
					phantom.setPartyDistributionType(dist);
					sender.sendPacket(new AskJoinParty(phantom.getName(), dist));
					executed.incrementAndGet();
					parties.incrementAndGet();
					if (!replyAlreadySent)
					{
						replyRaw(event, phantom, sender, "кинул инвайт, го");
					}
					return;
				}
			}
		}
		// Case 3: Live player already has a party with room -> join if persona agrees.
		if (sender.isInParty() && (sender.getParty().getMemberCount() < 9) && (brain != null))
		{
			final PhantomInteractionHandler.Decision dec = PhantomInteractionHandler.decidePartyInvite(persona, sentiment, levelGap, false, false, false, Rnd.get(100));
			if (dec == PhantomInteractionHandler.Decision.ACCEPT)
			{
				phantom.joinParty(sender.getParty());
				final long until = System.currentTimeMillis() + (Rnd.get(PhantomConfig.PARTY_MIN_MINUTES, PhantomConfig.PARTY_MAX_MINUTES) * 60_000L);
				brain.followLeader(sender, until);
				PhantomParty.ACCEPTED.incrementAndGet();
				executed.incrementAndGet();
				parties.incrementAndGet();
				if (PhantomConfig.RELATIONSHIP_ENABLED)
				{
					PhantomRelationshipMemory.getInstance().recordParty(phantom.getObjectId(), sender.getObjectId());
				}
				if (!replyAlreadySent)
				{
					replyRaw(event, phantom, sender, "залетел, пошли кач");
				}
				return;
			}
		}
		if (!replyAlreadySent)
		{
			replyRaw(event, phantom, sender, "сейчас соло пока, сори");
		}
	}
	
	private void executeDuel(ChatEvent event, Player phantom, Player sender, boolean replyAlreadySent)
	{
		if (phantom.isInCombat() || sender.isInCombat() || phantom.isInDuel() || sender.isInDuel() || phantom.isInsideZone(ZoneId.PEACE) || sender.isInsideZone(ZoneId.PEACE) || (phantom.calculateDistance3D(sender) > 600))
		{
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, phantom.isInsideZone(ZoneId.PEACE) ? "выйдем из мирной зоны — можно" : "не сейчас, занят");
			}
			return;
		}
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), sender.getObjectId());
		final double hpRatio = phantom.getMaxHp() > 0 ? phantom.getCurrentHp() / phantom.getMaxHp() : 1.0;
		final PhantomInteractionHandler.Decision dec = PhantomInteractionHandler.decideDuelRequest(brain != null ? brain.getPersona() : null, sentiment, hpRatio, false, false, Rnd.get(100));
		if (dec == PhantomInteractionHandler.Decision.ACCEPT)
		{
			DuelManager.getInstance().addDuel(sender, phantom, 0);
			executed.incrementAndGet();
			duels.incrementAndGet();
			if (PhantomConfig.RELATIONSHIP_ENABLED)
			{
				PhantomRelationshipMemory.getInstance().recordDuel(phantom.getObjectId(), sender.getObjectId());
			}
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, "го 1х1, погнали");
			}
		}
		else if (!replyAlreadySent)
		{
			replyRaw(event, phantom, sender, "не, потом как-нибудь");
		}
	}
	
	private void executeFollow(ChatEvent event, Player phantom, Player sender, boolean replyAlreadySent)
	{
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		if ((brain == null) || !phantom.isInParty() || !sender.isInParty() || (phantom.getParty() != sender.getParty()) || (phantom.calculateDistance3D(sender) > 1500))
		{
			if (!replyAlreadySent)
			{
				replyRaw(event, phantom, sender, "кинь сначала пати, тогда пойду");
			}
			return;
		}
		final long followUntil = System.currentTimeMillis() + Rnd.get(30_000L, 60_000L);
		brain.followLeader(sender, followUntil);
		executed.incrementAndGet();
		follows.incrementAndGet();
		if (!replyAlreadySent)
		{
			replyRaw(event, phantom, sender, "иду за тобой, веди");
		}
	}
	
	private void executeGearStatus(ChatEvent event, Player phantom, Player sender)
	{
		final Item wpn = phantom.getActiveWeaponInstance();
		final String wpnName = wpn != null ? wpn.getItemName() : "";
		final int enchant = wpn != null ? wpn.getEnchantLevel() : 0;
		final boolean isCrafter = "DWARF".equals(phantom.getRace().name());
		final String goalRu = PhantomUtilityPlanner.getInstance().describeCurrentGoalRu(phantom.getObjectId(), isCrafter);
		final String line = formatGearStatusRu(phantom.getLevel(), phantom.getPlayerClass().toString().toLowerCase(Locale.ROOT).replace('_', ' '), wpnName, enchant, goalRu);
		executed.incrementAndGet();
		gearReplies.incrementAndGet();
		replyRaw(event, phantom, sender, line);
	}
	
	private static void replyLine(ChatEvent event, Player phantom, Player sender, String section, String fallback)
	{
		final String line = PhantomChat.line(section, PhantomChat.persona(phantom), Map.of("player", sender.getName()));
		replyRaw(event, phantom, sender, (line != null) && !line.isBlank() ? line : fallback);
	}
	
	private static void replyRaw(ChatEvent event, Player phantom, Player sender, String text)
	{
		if ((text == null) || text.isBlank())
		{
			return;
		}
		if (event.kind() == ChatEvent.Kind.WHISPER)
		{
			PhantomChat.whisper(phantom, sender, text);
		}
		else if (phantom.isInParty() && sender.isInParty() && (phantom.getParty() == sender.getParty()))
		{
			PhantomChat.party(phantom, text);
		}
		else
		{
			PhantomChat.say(phantom, text);
		}
	}
	
	public String stats()
	{
		return "chatActions[executed=" + executed.get() + " buffs=" + buffs.get() + " heals=" + heals.get() + " parties=" + parties.get() + " duels=" + duels.get() + " follows=" + follows.get() + " gear=" + gearReplies.get() + "]";
	}
	
	public static PhantomChatActionBridge getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomChatActionBridge INSTANCE = new PhantomChatActionBridge();
	}
}
