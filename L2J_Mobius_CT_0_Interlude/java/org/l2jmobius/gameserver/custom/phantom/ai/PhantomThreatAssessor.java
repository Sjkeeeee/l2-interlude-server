/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * Tactical PvP threat assessor for Phantom Players.
 * Evaluates power ratio between a phantom (plus nearby friendly/CP/clan allies within 1200)
 * and an enemy threat (plus nearby enemy allies within 1200) to produce a clear tactical verdict.
 */
public final class PhantomThreatAssessor
{
	public static final int ALLY_SCAN_RANGE = 1200;
	public static final int SKILL_ULTIMATE_DEFENSE = 110;
	public static final int SKILL_CELESTIAL_SHIELD = 1418;
	
	public enum Verdict
	{
		ENGAGE,
		KITE_ENGAGE,
		CALL_BACKUP,
		DISENGAGE_RETREAT
	}
	
	public record ThreatInput(
		int selfLevel,
		double selfHpRatio,
		double selfMpRatio,
		int selfWeaponEnchant,
		String selfArchetype,
		PhantomPersona.PvpStyle pvpStyle,
		int friendlyAllies,
		int enemyLevel,
		double enemyHpRatio,
		int enemyWeaponEnchant,
		String enemyArchetype,
		boolean enemyHasUdOrInvul,
		int enemyAllies)
	{
	}
	
	public record Assessment(double powerRatio, Verdict verdict, String reason)
	{
	}
	
	private final Map<Integer, Assessment> _lastAssessments = new ConcurrentHashMap<>();
	
	public final AtomicLong assessments = new AtomicLong();
	public final AtomicLong retreats = new AtomicLong();
	public final AtomicLong backupCalls = new AtomicLong();
	
	private PhantomThreatAssessor()
	{
	}
	
	/** Pure tactical power ratio & verdict calculation (unit-testable without live actors). */
	public static Assessment assess(ThreatInput in)
	{
		final PhantomPersona.PvpStyle style = in.pvpStyle() == null ? PhantomPersona.PvpStyle.KITE_AND_FIGHT : in.pvpStyle();
		final int levelDelta = in.selfLevel() - in.enemyLevel();
		final double levelFactor = 1.0 + Math.max(-0.45, Math.min(0.55, levelDelta * 0.06));
		
		final double selfEnchant = 1.0 + Math.max(0.0, Math.min(0.40, in.selfWeaponEnchant() * 0.04));
		final double enemyEnchant = 1.0 + Math.max(0.0, Math.min(0.40, in.enemyWeaponEnchant() * 0.04));
		
		final double selfVital = (0.45 + (0.55 * clamp01(in.selfHpRatio()))) * (0.75 + (0.25 * clamp01(in.selfMpRatio())));
		final double enemyVital = 0.45 + (0.55 * clamp01(in.enemyHpRatio()));
		
		final double selfAllies = 1.0 + (Math.max(0, in.friendlyAllies()) * 0.65);
		final double enemyAllies = 1.0 + (Math.max(0, in.enemyAllies()) * 0.72);
		
		final boolean selfRanged = isRangedArchetype(in.selfArchetype());
		final boolean enemyRanged = isRangedArchetype(in.enemyArchetype());
		final double matchup = (selfRanged && !enemyRanged) ? 1.08 : ((!selfRanged && enemyRanged) ? 0.94 : 1.0);
		
		final double selfPower = Math.max(0.1, levelFactor * selfEnchant * selfVital * selfAllies * matchup);
		double enemyPower = Math.max(0.1, enemyEnchant * enemyVital * enemyAllies);
		if (in.enemyHasUdOrInvul())
		{
			enemyPower *= 1.65;
		}
		
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		double learnedRetreatRatio = le.getRetreatThresholdRatio(in.selfArchetype());
		if (PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			final double evolvedRetreat = PhantomTacticEvolution.getInstance().chooseRetreatThresholdRatio(0, in.selfArchetype(), in.selfLevel(), "PVP", null, System.currentTimeMillis());
			learnedRetreatRatio = (learnedRetreatRatio * 0.6) + (evolvedRetreat * 0.4);
		}
		final double learnedAggBias = le.getAggressionBias(in.selfArchetype());
		final double ratio = Math.max(0.0, Math.min(3.0, (selfPower / enemyPower) + learnedAggBias));
		
		// Critical HP (adaptive learned retreat threshold) or strongly passive persona -> disengage immediately.
		if (in.selfHpRatio() < learnedRetreatRatio)
		{
			return new Assessment(ratio, Verdict.DISENGAGE_RETREAT, "low_hp");
		}
		if ((style == PhantomPersona.PvpStyle.RETREAT_SOE) && (ratio < 1.15))
		{
			return new Assessment(ratio, Verdict.DISENGAGE_RETREAT, "persona_retreat");
		}
		
		// Severely outnumbered or outgunned.
		if (ratio < 0.55)
		{
			if ((in.enemyAllies() >= 1) && (in.selfHpRatio() >= 0.40) && (style != PhantomPersona.PvpStyle.RETREAT_SOE))
			{
				return new Assessment(ratio, Verdict.CALL_BACKUP, "outnumbered_call_backup");
			}
			return new Assessment(ratio, Verdict.DISENGAGE_RETREAT, "outgunned");
		}
		
		// Slight disadvantage: kite if ranged/kite style, call backup if enemy has allies, else retreat.
		if (ratio < 0.85)
		{
			if (in.enemyHasUdOrInvul())
			{
				return new Assessment(ratio, Verdict.KITE_ENGAGE, "kite_enemy_ud");
			}
			if (selfRanged || (style == PhantomPersona.PvpStyle.KITE_AND_FIGHT))
			{
				return new Assessment(ratio, Verdict.KITE_ENGAGE, "kite_disadvantage");
			}
			if (in.enemyAllies() > in.friendlyAllies())
			{
				return new Assessment(ratio, Verdict.CALL_BACKUP, "allies_needed");
			}
			return new Assessment(ratio, Verdict.DISENGAGE_RETREAT, "unfavorable");
		}
		
		// Favorable or even matchup.
		if (in.enemyHasUdOrInvul() || selfRanged || (style == PhantomPersona.PvpStyle.KITE_AND_FIGHT))
		{
			return new Assessment(ratio, Verdict.KITE_ENGAGE, in.enemyHasUdOrInvul() ? "wait_out_ud" : "ranged_kite");
		}
		return new Assessment(ratio, Verdict.ENGAGE, "favorable_engage");
	}
	
	/** Evaluates live threat against an enemy player, scanning allies within 1200 units. */
	public Assessment assess(Player phantom, Player enemy, PhantomPersona persona)
	{
		if ((phantom == null) || (enemy == null))
		{
			return new Assessment(1.0, Verdict.ENGAGE, "none");
		}
		assessments.incrementAndGet();
		
		int friendlyAllies = 0;
		int enemyAllies = 0;
		for (Player nearby : World.getVisibleObjectsInRange(phantom, Player.class, ALLY_SCAN_RANGE))
		{
			if ((nearby == null) || nearby.isDead() || (nearby == phantom) || (nearby == enemy))
			{
				continue;
			}
			if (isAllied(phantom, nearby))
			{
				friendlyAllies++;
			}
			else if (isAllied(enemy, nearby))
			{
				enemyAllies++;
			}
		}
		
		final Item selfWep = phantom.getActiveWeaponInstance();
		final Item enemyWep = enemy.getActiveWeaponInstance();
		final boolean enemyUd = enemy.isInvul()
			|| enemy.isAffectedBySkill(SKILL_ULTIMATE_DEFENSE)
			|| enemy.isAffectedBySkill(SKILL_CELESTIAL_SHIELD);
		
		final ThreatInput input = new ThreatInput(
			phantom.getLevel(),
			phantom.getCurrentHp() / Math.max(1.0, phantom.getMaxHp()),
			phantom.getCurrentMp() / Math.max(1.0, phantom.getMaxMp()),
			selfWep == null ? 0 : selfWep.getEnchantLevel(),
			PhantomGear.archetype(phantom),
			persona == null ? PhantomPersona.PvpStyle.KITE_AND_FIGHT : persona.pvpStyle(),
			friendlyAllies,
			enemy.getLevel(),
			enemy.getCurrentHp() / Math.max(1.0, enemy.getMaxHp()),
			enemyWep == null ? 0 : enemyWep.getEnchantLevel(),
			PhantomGear.archetype(enemy),
			enemyUd,
			enemyAllies);
		
		final Assessment result = assess(input);
		_lastAssessments.put(phantom.getObjectId(), result);
		if (result.verdict() == Verdict.DISENGAGE_RETREAT)
		{
			retreats.incrementAndGet();
		}
		else if (result.verdict() == Verdict.CALL_BACKUP)
		{
			backupCalls.incrementAndGet();
		}
		return result;
	}
	
	public Assessment getLastAssessment(int objectId)
	{
		return _lastAssessments.get(objectId);
	}
	
	public void forget(int objectId)
	{
		_lastAssessments.remove(objectId);
	}
	
	public String stats()
	{
		return "threat[evals=" + assessments.get() + " retreats=" + retreats.get() + " backup=" + backupCalls.get() + "]";
	}
	
	private static boolean isAllied(Player a, Player b)
	{
		if (a.isInParty() && (a.getParty() == b.getParty()))
		{
			return true;
		}
		return (a.getClanId() > 0) && (a.getClanId() == b.getClanId());
	}
	
	private static boolean isRangedArchetype(String arch)
	{
		return "archer".equals(arch) || "nuker".equals(arch) || "healer".equals(arch) || "summoner".equals(arch);
	}
	
	private static double clamp01(double v)
	{
		return Math.max(0.0, Math.min(1.0, v));
	}
	
	public static PhantomThreatAssessor getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomThreatAssessor INSTANCE = new PhantomThreatAssessor();
	}
}
