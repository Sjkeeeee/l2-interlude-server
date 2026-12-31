/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomEpicTactics;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Strategy-Trigger-Action combat engine for Phantom Players.
 * Evaluates {@link CommonSurvivalStrategy} + class {@link CombatStrategy} rules in priority order,
 * respecting LOD tier, MP floors, and per-phantom per-rule cooldowns.
 */
public final class PhantomCombatEngine
{
	private final Map<Integer, Map<String, Long>> _cooldowns = new ConcurrentHashMap<>();
	
	// Combat telemetry
	public final AtomicLong evaluations = new AtomicLong();
	public final AtomicLong skillsCast = new AtomicLong();
	public final AtomicLong healsCast = new AtomicLong();
	public final AtomicLong spoilsCast = new AtomicLong();
	public final AtomicLong sweepsCast = new AtomicLong();
	public final AtomicLong dancesSongsCast = new AtomicLong();
	public final AtomicLong backstabRepositions = new AtomicLong();
	public final AtomicLong potionsUsed = new AtomicLong();
	public final AtomicLong summonsCast = new AtomicLong();
	
	private PhantomCombatEngine()
	{
	}
	
	/**
	 * Evaluates and executes the highest-priority valid combat rule for a phantom on this tick.
	 * @param phantom the phantom player
	 * @param target current combat target (may be null for out-of-combat party heal/buff/summon)
	 * @param persona phantom's persona
	 * @param lodTier current proximity LOD tier
	 * @param isPvp true if fighting a player
	 * @param now current epoch millis
	 * @return {@code true} if a rule executed an action (skill cast, potion, reposition); {@code false} to fall back to auto-attack
	 */
	public boolean execute(Player phantom, Creature target, PhantomPersona persona, LodTier lodTier, boolean isPvp, long now)
	{
		if ((phantom == null) || phantom.isDead() || phantom.isCastingNow())
		{
			return false;
		}
		evaluations.incrementAndGet();
		
		// Phase 6: Tactical cast interruption on high-value enemy spells in PvP.
		if (isPvp && PhantomConfig.TACTICAL_PVP_FOCUS_ENABLED && (target != null) && PhantomTacticalBrain.getInstance().tryInterruptCast(phantom, target))
		{
			skillsCast.incrementAndGet();
			return true;
		}
		
		// Phase 8: Epic Boss tactical target override (e.g., Ant Nurse 29003 priority on Queen Ant).
		final Creature effectiveTarget = (!isPvp && (target != null)) ? PhantomEpicTactics.resolveTacticalTarget(phantom, target) : target;
		if ((effectiveTarget != null) && (effectiveTarget != target))
		{
			phantom.setTarget(effectiveTarget);
		}
		
		final CombatContext ctx = CombatContext.of(phantom, effectiveTarget, persona, lodTier, isPvp, now);
		final CombatStrategy strategy = PhantomClassRegistry.strategyFor(phantom.getPlayerClass());
		final Map<String, Long> cdMap = _cooldowns.computeIfAbsent(phantom.getObjectId(), k -> new ConcurrentHashMap<>());
		
		final String archetype = PhantomLearningEngine.resolveArchetype(phantom);
		final String matchupBucket = isPvp ? "PVP" : ((effectiveTarget != null && PhantomEpicTactics.isEpicBoss(effectiveTarget.getId())) ? "EPIC" : "PVE");
		final String rotationProfile = PhantomConfig.EPISODE_LEARNING_ENABLED ? PhantomTacticEvolution.getInstance().chooseRotationProfile(phantom.getObjectId(), archetype, phantom.getLevel(), isPvp ? "PVP" : (phantom.isInParty() ? "PARTY" : "SOLO"), persona, now) : "BALANCED";
		final List<CombatRule> combined = combineRules(strategy, archetype, matchupBucket, rotationProfile, ctx.mpPercent, phantom.getLevel(), phantom.getPlayerClass(), (PhantomTrainFarmer.getInstance().getSession(phantom.getObjectId()) != null ? 4 : 1));
		for (CombatRule rule : combined)
		{
			if (!isEligible(rule, ctx, cdMap))
			{
				continue;
			}
			final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
			final boolean nativeEvidence = PhantomConfig.LEARNING_ENABLED && !isPvp && "PVE".equals(matchupBucket)
				&& !phantom.isInParty() && PhantomManager.isPhantom(phantom)
				&& (effectiveTarget instanceof org.l2jmobius.gameserver.entity.actor.instance.Monster monster) && !monster.isRaid() && !monster.isMinion();
			final var receipt = nativeEvidence ? le.startCombatReceipt(phantom.getObjectId(), effectiveTarget.getObjectId(),
				rule.referencedSkillIds(), archetype, rule.name(), matchupBucket, now) : null;
			if (rule.action().execute(ctx))
			{
				if (rule.cooldownMs() > 0L)
				{
					cdMap.put(rule.name(), now + rule.cooldownMs());
				}
				if (rule.referencedSkillIds().length > 0)
				{
					skillsCast.incrementAndGet();
				}
				if (PhantomConfig.LEARNING_ENABLED)
				{
					le.recordLastRuleCast(phantom.getObjectId(), archetype, rule.name(), matchupBucket, now);
				}
				return true;
			}
			le.cancelCombatReceipt(phantom.getObjectId(), receipt);
		}
		return false;
	}
	
	/**
	 * Pure priority/trigger evaluation helper for unit tests (does not invoke actions or require a live Player).
	 * @return the highest-priority rule whose trigger matches the given {@link CombatContext}, or null
	 */
	public static CombatRule selectBestMatchingRule(CombatContext ctx, CombatStrategy strategy)
	{
		for (CombatRule rule : combineRules(strategy))
		{
			if (rule.isMicroOnly() && !ctx.isMicro())
			{
				continue;
			}
			if (ctx.mpPercent < rule.minMpPercent())
			{
				continue;
			}
			if (rule.trigger().test(ctx))
			{
				return rule;
			}
		}
		return null;
	}
	
	private static boolean isEligible(CombatRule rule, CombatContext ctx, Map<String, Long> cdMap)
	{
		if (rule.isMicroOnly() && !ctx.isMicro())
		{
			return false;
		}
		if (ctx.mpPercent < rule.minMpPercent())
		{
			return false;
		}
		final Long readyAt = cdMap.get(rule.name());
		if ((readyAt != null) && (ctx.now < readyAt.longValue()))
		{
			return false;
		}
		return rule.trigger().test(ctx);
	}
	
	private static List<CombatRule> combineRules(CombatStrategy strategy)
	{
		return combineRules(strategy, null, null, "BALANCED", 100.0, 1, null, 1);
	}
	
	private static List<CombatRule> combineRules(CombatStrategy strategy, String archetype, String matchupBucket, String rotationProfile, double mpPercent, int phantomLevel, org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass playerClass, int nearbyEnemies)
	{
		final List<CombatRule> all = new ArrayList<>(CommonSurvivalStrategy.INSTANCE.rules().size() + strategy.rules().size());
		all.addAll(CommonSurvivalStrategy.INSTANCE.rules());
		all.addAll(strategy.rules());
		if ((PhantomConfig.LEARNING_ENABLED || PhantomConfig.EPISODE_LEARNING_ENABLED || PhantomConfig.IMITATION_LEARNING_ENABLED) && (archetype != null) && (matchupBucket != null))
		{
			final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
			final PhantomImitationRecorder im = PhantomImitationRecorder.getInstance();
			final PhantomCombatMeta cm = PhantomCombatMeta.getInstance();
			final String tt = "PVP".equals(matchupBucket) ? "PVP" : ("EPIC".equals(matchupBucket) ? "RAID" : "NORMAL");
			all.sort((a, b) ->
			{
				final int pa = a.priority() + (PhantomConfig.LEARNING_ENABLED ? le.getRulePriorityBonus(archetype, a.name(), matchupBucket) : 0) + (PhantomConfig.EPISODE_LEARNING_ENABLED ? PhantomTacticEvolution.rotationProfilePriorityDelta(rotationProfile, a.name(), mpPercent) : 0) + (PhantomConfig.IMITATION_LEARNING_ENABLED ? im.getTemplateSkillPriorityBonus(archetype, phantomLevel, a.referencedSkillIds(), tt) : 0) + cm.selectRotationPriorityBonus(playerClass, a.referencedSkillIds(), nearbyEnemies, mpPercent, false) + cm.levelingPlanPriorityBonus(playerClass, phantomLevel, a.referencedSkillIds());
				final int pb = b.priority() + (PhantomConfig.LEARNING_ENABLED ? le.getRulePriorityBonus(archetype, b.name(), matchupBucket) : 0) + (PhantomConfig.EPISODE_LEARNING_ENABLED ? PhantomTacticEvolution.rotationProfilePriorityDelta(rotationProfile, b.name(), mpPercent) : 0) + (PhantomConfig.IMITATION_LEARNING_ENABLED ? im.getTemplateSkillPriorityBonus(archetype, phantomLevel, b.referencedSkillIds(), tt) : 0) + cm.selectRotationPriorityBonus(playerClass, b.referencedSkillIds(), nearbyEnemies, mpPercent, false) + cm.levelingPlanPriorityBonus(playerClass, phantomLevel, b.referencedSkillIds());
				return Integer.compare(pb, pa);
			});
		}
		else
		{
			Collections.sort(all);
		}
		return all;
	}
	
	/** Cleans up cooldown state when a phantom despawns. */
	public void remove(int objectId)
	{
		_cooldowns.remove(objectId);
		PhantomFinisherLearning.cancel(objectId);
	}
	
	/** Clears all cooldowns (used on purge). */
	public void clear()
	{
		_cooldowns.clear();
		PhantomFinisherLearning.clear();
	}
	
	public String stats()
	{
		return "combat[evals=" + evaluations.get()
			+ " skills=" + skillsCast.get()
			+ " heals=" + healsCast.get()
			+ " spoils=" + spoilsCast.get()
			+ " sweeps=" + sweepsCast.get()
			+ " dancesSongs=" + dancesSongsCast.get()
			+ " backstabs=" + backstabRepositions.get()
			+ " summons=" + summonsCast.get()
			+ " potions=" + potionsUsed.get() + "]";
	}
	
	public static PhantomCombatEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomCombatEngine INSTANCE = new PhantomCombatEngine();
	}
}
