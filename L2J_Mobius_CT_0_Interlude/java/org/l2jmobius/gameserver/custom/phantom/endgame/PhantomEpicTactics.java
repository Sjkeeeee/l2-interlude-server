/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 8: 7 Iconic Interlude Epic Boss Tactics).
 */
package org.l2jmobius.gameserver.custom.phantom.endgame;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Dedicated tactical profiles for all 7 iconic Interlude Epic Bosses:
 * Queen Ant, Core, Orfen, Zaken, Baium, Antharas, and Valakas.
 * <p>
 * Provides raid-curse level guards (e.g. Queen Ant lv &lt;= 48), priority minion target overrides
 * (e.g. Ant Nurse 29003 interrupt/kill focus), phase transitions (Orfen HP &lt; 50%), and role-based
 * positioning ranges.
 */
public final class PhantomEpicTactics
{
	public static final int QUEEN_ANT_ID = 29001;
	public static final int ANT_NURSE_ID = 29003;
	public static final int ANT_GUARD_ID = 29005;
	
	public static final int CORE_ID = 29006;
	public static final int CORE_DEATH_KNIGHT_ID = 29007;
	public static final int CORE_DEATH_WRAITH_ID = 29008;
	public static final int CORE_SUSCEPTOR_ID = 29011;
	
	public static final int ORFEN_ID = 29014;
	public static final int ORFEN_RAIKEL_LEOS_ID = 29016;
	public static final int ORFEN_RIBA_IREN_ID = 29018;
	
	public static final int ZAKEN_ID = 29022;
	public static final int BAIUM_ID = 29020;
	public static final int BAIUM_ARCHANGEL_ID = 29021;
	
	public static final int ANTHARAS_OLD_ID = 29019;
	public static final int ANTHARAS_WEAK_ID = 29066;
	public static final int ANTHARAS_NORMAL_ID = 29067;
	public static final int ANTHARAS_STRONG_ID = 29068;
	
	public static final int VALAKAS_ID = 29028;
	
	public record EpicProfile(
		int canonicalNpcId,
		String name,
		int bossLevel,
		String stage,
		int maxSafePlayerLevel,
		Set<Integer> priorityMinionIds,
		Set<Integer> avoidClumpNpcIds,
		int meleeRange,
		int rangedRange,
		int healerRange,
		double phaseTransitionHpRatio,
		String tacticalSummary)
	{
		public boolean isLevelSafe(int playerLevel)
		{
			return (maxSafePlayerLevel <= 0) || (playerLevel <= maxSafePlayerLevel);
		}
		
		public boolean isPriorityMinion(int npcId)
		{
			return priorityMinionIds.contains(npcId);
		}
	}
	
	private static final Map<Integer, EpicProfile> BY_NPC_ID = new LinkedHashMap<>();
	private static final List<EpicProfile> CANONICAL_PROFILES;
	
	static
	{
		final EpicProfile queenAnt = new EpicProfile(
			QUEEN_ANT_ID, "Queen Ant", 40, "D", 48,
			Set.of(ANT_NURSE_ID), Set.of(ANT_GUARD_ID),
			110, 520, 620, 0.0,
			"Focus/interrupt Ant Nurse (29003) before boss burn; avoid Ant Guard clump; enforce lv<=48 raid-curse guard.");
		
		final EpicProfile core = new EpicProfile(
			CORE_ID, "Core", 50, "C", 58,
			Set.of(CORE_DEATH_KNIGHT_ID, CORE_DEATH_WRAITH_ID, CORE_SUSCEPTOR_ID), Set.of(),
			120, 550, 650, 0.0,
			"Clear Death Knight/Susceptor minions first; ranged spread; healer cleanse & sustain.");
		
		final EpicProfile orfen = new EpicProfile(
			ORFEN_ID, "Orfen", 50, "C", 58,
			Set.of(ORFEN_RAIKEL_LEOS_ID, ORFEN_RIBA_IREN_ID), Set.of(),
			120, 560, 650, 0.50,
			"Watch HP<50% nest teleport transition; ranged/nuker pressure; rapid re-aggro on jump.");
		
		final EpicProfile zaken = new EpicProfile(
			ZAKEN_ID, "Zaken", 60, "B", 68,
			Set.of(), Set.of(),
			110, 480, 600, 0.0,
			"Night-window & drain-cancel awareness; tight CP regroup around tank; rapid res chain.");
		
		final EpicProfile baium = new EpicProfile(
			BAIUM_ID, "Baium", 75, "A", 80,
			Set.of(BAIUM_ARCHANGEL_ID), Set.of(),
			130, 600, 750, 0.30,
			"Off-tank kites Archangel minions; healers at max range 750; UD rotation on AoE stun.");
		
		final EpicProfile antharas = new EpicProfile(
			ANTHARAS_OLD_ID, "Antharas", 79, "S", 80,
			Set.of(), Set.of(),
			180, 680, 820, 0.40,
			"Tail/fear spread formation; dedicated cleanse/res backline; MP recharge rotation.");
		
		final EpicProfile valakas = new EpicProfile(
			VALAKAS_ID, "Valakas", 85, "S", 80,
			Set.of(), Set.of(),
			180, 700, 850, 0.45,
			"Fire-resist spacing; high-priority Bishop/EE sustain; staggered DPS burst windows.");
		
		BY_NPC_ID.put(QUEEN_ANT_ID, queenAnt);
		BY_NPC_ID.put(CORE_ID, core);
		BY_NPC_ID.put(ORFEN_ID, orfen);
		BY_NPC_ID.put(ZAKEN_ID, zaken);
		BY_NPC_ID.put(BAIUM_ID, baium);
		BY_NPC_ID.put(ANTHARAS_OLD_ID, antharas);
		BY_NPC_ID.put(ANTHARAS_WEAK_ID, antharas);
		BY_NPC_ID.put(ANTHARAS_NORMAL_ID, antharas);
		BY_NPC_ID.put(ANTHARAS_STRONG_ID, antharas);
		BY_NPC_ID.put(VALAKAS_ID, valakas);
		
		CANONICAL_PROFILES = List.of(queenAnt, core, orfen, zaken, baium, antharas, valakas);
	}
	
	private PhantomEpicTactics()
	{
	}
	
	public static EpicProfile resolveEpicProfile(int npcId)
	{
		return BY_NPC_ID.get(npcId);
	}
	
	public static boolean isEpicBoss(int npcId)
	{
		return BY_NPC_ID.containsKey(npcId);
	}
	
	public static boolean isLevelSafeForEpic(int npcId, int playerLevel)
	{
		final EpicProfile profile = BY_NPC_ID.get(npcId);
		return (profile == null) || profile.isLevelSafe(playerLevel);
	}
	
	public static Collection<EpicProfile> allProfiles()
	{
		return Collections.unmodifiableList(CANONICAL_PROFILES);
	}
	
	public static int getPreferredStandRange(EpicProfile profile, String archetype)
	{
		if (profile == null)
		{
			return 140;
		}
		final String arch = (archetype == null) ? "FIGHTER" : archetype.toUpperCase();
		if ("HEALER".equals(arch) || "BUFFER".equals(arch))
		{
			return profile.healerRange();
		}
		if ("ARCHER".equals(arch) || "NUKER".equals(arch) || "SUMMONER".equals(arch))
		{
			return profile.rangedRange();
		}
		return profile.meleeRange();
	}
	
	/**
	 * Resolves a tactical target override during an Epic Boss fight.
	 * For example, against Queen Ant (29001), returns the closest alive Ant Nurse (29003) within 900 units
	 * so DPS/interrupt classes stop the boss heals before burning the boss.
	 */
	public static Creature resolveTacticalTarget(Player phantom, Creature boss)
	{
		if ((phantom == null) || (boss == null) || !boss.isAttackable())
		{
			return boss;
		}
		final EpicProfile profile = resolveEpicProfile(boss.getId());
		if ((profile == null) || profile.priorityMinionIds().isEmpty())
		{
			return boss;
		}
		final Attackable[] bestMinion = new Attackable[1];
		final double[] bestDist = { 900.0 };
		World.forEachVisibleObjectInRange(boss, Attackable.class, 900, mob ->
		{
			if ((mob == null) || mob.isDead() || !mob.isSpawned())
			{
				return;
			}
			if (!profile.isPriorityMinion(mob.getId()))
			{
				return;
			}
			final double d = phantom.calculateDistance2D(mob);
			if (d < bestDist[0])
			{
				bestDist[0] = d;
				bestMinion[0] = mob;
			}
		});
		return (bestMinion[0] != null) ? bestMinion[0] : boss;
	}
	
	public static String stats()
	{
		return "epics[profiles=" + CANONICAL_PROFILES.size() + "]";
	}
}
