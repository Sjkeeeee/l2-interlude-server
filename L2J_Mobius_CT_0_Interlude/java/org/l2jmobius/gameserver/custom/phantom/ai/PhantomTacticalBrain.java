/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.combat.CombatHelpers;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Tactical PvP target focus and enemy cast-interruption brain.
 * Prioritizes HEALER > NUKER/ARCHER > BARD/BUFFER > MELEE_DD > TANK, penalizes active UD/Invul,
 * rewards low-HP execute targets and dangerous casts, and interrupts high-value spells.
 */
public final class PhantomTacticalBrain
{
	public enum TargetRole
	{
		HEALER(100.0),
		NUKER_ARCHER(82.0),
		BARD_BUFFER(68.0),
		MELEE_DD(54.0),
		TANK(34.0);
		
		private final double _basePriority;
		
		TargetRole(double basePriority)
		{
			_basePriority = basePriority;
		}
		
		public double basePriority()
		{
			return _basePriority;
		}
	}
	
	/** Pure candidate snapshot for deterministic PvP focus scoring & unit testing. */
	public record HostileCandidate(
		int objectId,
		PlayerClass playerClass,
		double hpRatio,
		double distance,
		boolean hasUdOrInvul,
		boolean isCastingHighValue,
		int castingSkillId)
	{
	}
	
	/** High-value Interlude spells worth interrupting immediately (Heals, Res, Escape/SoE, Cancel, Big Nukes/Debuffs). */
	public static final Set<Integer> HIGH_VALUE_CAST_SKILLS = Set.of(
		1011, 1015, 1217, 1218, 1219, 1258, 1401, 1402, // Heals & Group Heals
		1016, 1254, // Resurrection, Mass Resurrection
		1050, 1255, 2099, 2100, // Return, Party Recall, Escape / SoE
		1056, // Cancellation
		1230, 1234, 1235, 1239, 1148, // Prominence, Vampiric Claw, Hydro Blast, Hurricane, Death Spike
		1336, 1337, 1338, 1343 // Curse of Doom, Curse of Abyss, Curse of Gloom, etc.
	);
	
	/** Verified Interlude interrupt skills in priority order. */
	public static final int[] INTERRUPT_SKILLS =
	{
		92,   // Shield Stun
		101,  // Stunning Shot
		358,  // Bluff
		1064, // Silence
		1056, // Cancellation
		260,  // Hammer Crush
		100,  // Stun Attack
		1069, // Sleep
		1170  // Anchor
	};
	
	public final AtomicLong focusSelections = new AtomicLong();
	public final AtomicLong interruptsAttempted = new AtomicLong();
	public final AtomicLong interruptsCast = new AtomicLong();
	
	private PhantomTacticalBrain()
	{
	}
	
	/** Classifies any Interlude PlayerClass into its tactical PvP focus role. */
	public static TargetRole classifyRole(PlayerClass pc)
	{
		if (pc == null)
		{
			return TargetRole.MELEE_DD;
		}
		return switch (pc)
		{
			// Healers (highest priority)
			case CLERIC, BISHOP, CARDINAL, ORACLE, ELDER, EVA_SAINT, SHILLIEN_ORACLE, SHILLIEN_ELDER, SHILLIEN_SAINT -> TargetRole.HEALER;
			
			// Nukers, Archers, Summoners (glass-cannon DPS)
			case WIZARD, SORCERER, ARCHMAGE, NECROMANCER, SOULTAKER, ELVEN_WIZARD, SPELLSINGER, MYSTIC_MUSE,
				DARK_WIZARD, SPELLHOWLER, STORM_SCREAMER,
				HAWKEYE, SAGITTARIUS, SILVER_RANGER, MOONLIGHT_SENTINEL, PHANTOM_RANGER, GHOST_SENTINEL,
				WARLOCK, ARCANA_LORD, ELEMENTAL_SUMMONER, ELEMENTAL_MASTER, PHANTOM_SUMMONER, SPECTRAL_MASTER,
				MAGE, ELVEN_MAGE, DARK_MAGE -> TargetRole.NUKER_ARCHER;
			
			// Bards & Buffers
			case PROPHET, HIEROPHANT, SWORDSINGER, SWORD_MUSE, BLADEDANCER, SPECTRAL_DANCER,
				ORC_SHAMAN, OVERLORD, DOMINATOR, WARCRYER, DOOMCRYER, ORC_MAGE -> TargetRole.BARD_BUFFER;
			
			// Tanks (lowest focus priority)
			case KNIGHT, PALADIN, PHOENIX_KNIGHT, DARK_AVENGER, HELL_KNIGHT,
				ELVEN_KNIGHT, TEMPLE_KNIGHT, EVA_TEMPLAR, PALUS_KNIGHT, SHILLIEN_KNIGHT, SHILLIEN_TEMPLAR -> TargetRole.TANK;
			
			// Melee DD, Daggers, Destro, Tyrant, Gladiator, Warlord, Dwarves
			default -> TargetRole.MELEE_DD;
		};
	}
	
	public static boolean isHighValueCast(int skillId)
	{
		return HIGH_VALUE_CAST_SKILLS.contains(skillId);
	}
	
	/** Computes tactical focus score for a hostile candidate. */
	public static double scoreTarget(HostileCandidate c)
	{
		if (c == null)
		{
			return Double.NEGATIVE_INFINITY;
		}
		final TargetRole role = classifyRole(c.playerClass());
		double score = role.basePriority();
		
		// Low-HP execute bonus (< 35% HP).
		if ((c.hpRatio() > 0.0) && (c.hpRatio() < 0.35))
		{
			score += 36.0 * (1.0 - (c.hpRatio() / 0.35));
		}
		
		// Casting a high-value spell (heal/res/escape/nuke) makes them an immediate priority.
		if (c.isCastingHighValue() || isHighValueCast(c.castingSkillId()))
		{
			score += 28.0;
		}
		
		// Distance decay.
		score -= Math.min(25.0, Math.max(0.0, c.distance()) / 60.0);
		
		// Active Ultimate Defense / Invulnerability strongly discourages wasting burst on them.
		if (c.hasUdOrInvul())
		{
			score -= 75.0;
		}
		return score;
	}
	
	/** Pure target focus selector for unit tests & tactical planning. */
	public HostileCandidate selectBestTarget(List<HostileCandidate> candidates)
	{
		if ((candidates == null) || candidates.isEmpty())
		{
			return null;
		}
		focusSelections.incrementAndGet();
		HostileCandidate best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (HostileCandidate c : candidates)
		{
			final double s = scoreTarget(c);
			if (s > bestScore)
			{
				bestScore = s;
				best = c;
			}
		}
		return best;
	}
	
	/** Live target focus selector across visible hostile players. */
	public Player selectBestTarget(Player phantom, Collection<Player> enemies)
	{
		if ((phantom == null) || (enemies == null) || enemies.isEmpty())
		{
			return null;
		}
		final List<HostileCandidate> list = new ArrayList<>(enemies.size());
		final List<Player> players = new ArrayList<>(enemies.size());
		for (Player e : enemies)
		{
			if ((e == null) || e.isDead() || !e.isOnline())
			{
				continue;
			}
			final boolean ud = e.isInvul()
				|| e.isAffectedBySkill(PhantomThreatAssessor.SKILL_ULTIMATE_DEFENSE)
				|| e.isAffectedBySkill(PhantomThreatAssessor.SKILL_CELESTIAL_SHIELD);
			final Skill casting = e.isCastingNow() ? e.getLastSkillCast() : null;
			final int castId = casting == null ? 0 : casting.getId();
			list.add(new HostileCandidate(
				e.getObjectId(),
				e.getPlayerClass(),
				e.getCurrentHp() / Math.max(1.0, e.getMaxHp()),
				phantom.calculateDistance2D(e),
				ud,
				isHighValueCast(castId),
				castId));
			players.add(e);
		}
		final HostileCandidate best = selectBestTarget(list);
		if (best == null)
		{
			return null;
		}
		for (Player p : players)
		{
			if (p.getObjectId() == best.objectId())
			{
				return p;
			}
		}
		return null;
	}
	
	/**
	 * Checks whether the current enemy target is casting a high-value spell and attempts
	 * to interrupt it with the highest-priority ready interrupt skill.
	 * @return true if an interrupt skill was cast
	 */
	public boolean tryInterruptCast(Player phantom, Creature target)
	{
		if ((phantom == null) || (target == null) || target.isDead() || !target.isCastingNow())
		{
			return false;
		}
		final Skill cast = target.getLastSkillCast();
		if ((cast == null) || !isHighValueCast(cast.getId()))
		{
			return false;
		}
		interruptsAttempted.incrementAndGet();
		if (CombatHelpers.castFirstOnTarget(phantom, target, INTERRUPT_SKILLS))
		{
			interruptsCast.incrementAndGet();
			return true;
		}
		return false;
	}
	
	public String stats()
	{
		return "tactical[focus=" + focusSelections.get() + " intTry=" + interruptsAttempted.get() + " intCast=" + interruptsCast.get() + "]";
	}
	
	public static PhantomTacticalBrain getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomTacticalBrain INSTANCE = new PhantomTacticalBrain();
	}
}
