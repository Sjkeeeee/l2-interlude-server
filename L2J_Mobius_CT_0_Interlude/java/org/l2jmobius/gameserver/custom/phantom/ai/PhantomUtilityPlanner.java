/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Utility AI cognitive goal planner for Phantom Players.
 * Evaluates normalized 0.0..1.0 utility scores across 7 human goals with hysteresis
 * and minimum commitment windows to prevent erratic tick-to-tick flip-flopping.
 */
public final class PhantomUtilityPlanner
{
	public enum Goal
	{
		GRIND_XP,
		RESTOCK_SUPPLY,
		UPGRADE_GEAR,
		SOCIAL_CP,
		PVP_HUNT,
		TRADE_CRAFT,
		REST_AFK
	}
	
	/** Pure immutable snapshot of phantom state for deterministic scoring and unit tests. */
	public record PlannerInput(
		int objectId,
		int level,
		PhantomPersona.Archetype archetype,
		PhantomPersona.PvpStyle pvpStyle,
		double hpRatio,
		double mpRatio,
		double supplyRatio,
		boolean inventoryNearFull,
		boolean gearMilestoneDue,
		boolean hasSurplusTradeItems,
		boolean inParty,
		int recentDeaths,
		boolean isBuffed,
		boolean isCrafter,
		int sessionMinutesElapsed,
		int personaSessionMinutes,
		double afkTendency,
		boolean inTown,
		int livePlayersNearby)
	{
	}
	
	/** Committed goal decision with score breakdown and commitment expiry timestamp. */
	public record GoalDecision(
		Goal goal,
		double score,
		Map<Goal, Double> scores,
		long committedUntilMs)
	{
	}
	
	public static final long DEFAULT_COMMITMENT_MS = 90_000L;
	public static final double DEFAULT_HYSTERESIS = 0.15;
	
	private final Map<Integer, GoalDecision> _decisions = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _sessionStartMs = new ConcurrentHashMap<>();
	
	public final AtomicLong evaluations = new AtomicLong();
	public final AtomicLong goalSwitches = new AtomicLong();
	
	private PhantomUtilityPlanner()
	{
	}
	
	/**
	 * Computes normalized [0.0, 1.0] utility scores for all 7 goals without side effects.
	 * @param in state snapshot
	 * @return immutable map of goal -> utility score
	 */
	public static Map<Goal, Double> scoreAll(PlannerInput in)
	{
		final Map<Goal, Double> scores = new EnumMap<>(Goal.class);
		final PhantomPersona.Archetype arch = in.archetype() == null ? PhantomPersona.Archetype.SOLO_GRINDER : in.archetype();
		final PhantomPersona.PvpStyle pvp = in.pvpStyle() == null ? PhantomPersona.PvpStyle.KITE_AND_FIGHT : in.pvpStyle();
		final double fatigue = in.personaSessionMinutes() > 0 ? ((double) in.sessionMinutesElapsed() / in.personaSessionMinutes()) : 0.0;
		
		// 1. GRIND_XP: core baseline activity, boosted for grinders, penalized when out of supplies or tired.
		double grind = 0.56;
		if (arch == PhantomPersona.Archetype.SOLO_GRINDER)
		{
			grind += 0.20;
		}
		else if (arch == PhantomPersona.Archetype.PARTY_SOCIAL)
		{
			grind += 0.08;
		}
		else if (arch == PhantomPersona.Archetype.TRADER_CRAFTER)
		{
			grind -= 0.14;
		}
		if (in.supplyRatio() < 0.25)
		{
			grind -= 0.30;
		}
		if (in.hpRatio() < 0.45)
		{
			grind -= 0.14;
		}
		if (fatigue > 0.85)
		{
			grind -= 0.22;
		}
		scores.put(Goal.GRIND_XP, clamp01(grind));
		
		// 2. RESTOCK_SUPPLY: spikes sharply when shots/arrows/potions run low or bags are nearly full.
		double restock = 0.06;
		if (in.supplyRatio() < 0.22)
		{
			restock += 0.84;
		}
		else if (in.supplyRatio() < 0.45)
		{
			restock += 0.34;
		}
		if (in.inventoryNearFull())
		{
			restock += 0.58;
		}
		scores.put(Goal.RESTOCK_SUPPLY, clamp01(restock));
		
		// 3. UPGRADE_GEAR: spikes on stage/grade milestones or class transfer levels (20/40/76).
		double upgrade = 0.05;
		if (in.gearMilestoneDue())
		{
			upgrade += 0.78;
		}
		scores.put(Goal.UPGRADE_GEAR, clamp01(upgrade));
		
		// 4. SOCIAL_CP: seek CP / regroup / LFP when lonely, social persona, or after repeated deaths.
		double social = 0.16;
		if (arch == PhantomPersona.Archetype.PARTY_SOCIAL)
		{
			social += 0.34;
		}
		if (!in.inParty() && (in.recentDeaths() >= 2))
		{
			social += 0.30;
		}
		if (!in.inParty() && (in.livePlayersNearby() > 0))
		{
			social += 0.12;
		}
		if (in.inParty())
		{
			social *= 0.35;
		}
		scores.put(Goal.SOCIAL_CP, clamp01(social));
		
		// 5. PVP_HUNT: seek PvP/duel/rival clash when aggressive, buffed, healthy, and at least lv 20.
		double pvpScore = 0.10;
		if (arch == PhantomPersona.Archetype.PVP_HUNTER)
		{
			pvpScore += 0.52;
		}
		if (in.isBuffed() && (in.hpRatio() >= 0.80) && (in.mpRatio() >= 0.45))
		{
			pvpScore += 0.18;
		}
		if (pvp == PhantomPersona.PvpStyle.RETREAT_SOE)
		{
			pvpScore -= 0.25;
		}
		if (in.hpRatio() < 0.60)
		{
			pvpScore -= 0.30;
		}
		if (in.level() < 20)
		{
			pvpScore -= 0.35;
		}
		scores.put(Goal.PVP_HUNT, clamp01(pvpScore));
		
		// 6. TRADE_CRAFT: open sell/buy/craft shop in town when trader/crafter or carrying surplus.
		double trade = 0.08;
		if (arch == PhantomPersona.Archetype.TRADER_CRAFTER)
		{
			trade += 0.56;
		}
		if (in.isCrafter() && (in.level() >= 20))
		{
			trade += 0.24;
		}
		if (in.hasSurplusTradeItems())
		{
			trade += 0.22;
		}
		if (in.inTown())
		{
			trade += 0.08;
		}
		if (in.level() < 15)
		{
			trade -= 0.30;
		}
		scores.put(Goal.TRADE_CRAFT, clamp01(trade));
		
		// 7. REST_AFK: natural fatigue / post-session town break.
		double rest = 0.06 + (0.24 * clamp01(in.afkTendency()));
		if (arch == PhantomPersona.Archetype.CASUAL_EXPLORER)
		{
			rest += 0.14;
		}
		if (fatigue > 0.60)
		{
			rest += 0.62 * clamp01((fatigue - 0.60) / 0.45);
		}
		scores.put(Goal.REST_AFK, clamp01(rest));
		
		return Collections.unmodifiableMap(scores);
	}
	
	/**
	 * Evaluates and commits a goal with hysteresis and minimum commitment window.
	 * Urgent RESTOCK_SUPPLY (>= 0.80) or UPGRADE_GEAR (>= 0.75) may pre-empt an active commitment.
	 */
	public GoalDecision evaluate(PlannerInput in, long now)
	{
		evaluations.incrementAndGet();
		final Map<Goal, Double> scores = scoreAll(in);
		Goal bestGoal = Goal.GRIND_XP;
		double bestScore = -1.0;
		for (Map.Entry<Goal, Double> e : scores.entrySet())
		{
			if (e.getValue() > bestScore)
			{
				bestScore = e.getValue();
				bestGoal = e.getKey();
			}
		}
		
		final GoalDecision prev = _decisions.get(in.objectId());
		if (prev != null)
		{
			final double prevScore = scores.getOrDefault(prev.goal(), 0.0);
			final boolean urgent = ((bestGoal == Goal.RESTOCK_SUPPLY) && (bestScore >= 0.80))
				|| ((bestGoal == Goal.UPGRADE_GEAR) && (bestScore >= 0.75));
			final boolean stillCommitted = now < prev.committedUntilMs();
			if ((prev.goal() != bestGoal) && !urgent)
			{
				if (stillCommitted && (bestScore < (prevScore + DEFAULT_HYSTERESIS)))
				{
					final GoalDecision kept = new GoalDecision(prev.goal(), prevScore, scores, prev.committedUntilMs());
					_decisions.put(in.objectId(), kept);
					return kept;
				}
				if (!stillCommitted && (bestScore < (prevScore + (DEFAULT_HYSTERESIS * 0.5))))
				{
					final GoalDecision kept = new GoalDecision(prev.goal(), prevScore, scores, now + (DEFAULT_COMMITMENT_MS / 2));
					_decisions.put(in.objectId(), kept);
					return kept;
				}
			}
			if (prev.goal() == bestGoal)
			{
				final GoalDecision refreshed = new GoalDecision(bestGoal, bestScore, scores, Math.max(prev.committedUntilMs(), now + (DEFAULT_COMMITMENT_MS / 2)));
				_decisions.put(in.objectId(), refreshed);
				return refreshed;
			}
			goalSwitches.incrementAndGet();
		}
		
		final long commitMs = Math.max(15_000L, PhantomConfig.UTILITY_COMMITMENT_SEC * 1000L);
		final GoalDecision decision = new GoalDecision(bestGoal, bestScore, scores, now + commitMs);
		_decisions.put(in.objectId(), decision);
		return decision;
	}
	
	/** Live convenience wrapper extracting a {@link PlannerInput} from a running {@link PhantomBrain}. */
	public GoalDecision evaluate(PhantomBrain brain, long now)
	{
		if (brain == null)
		{
			return null;
		}
		final Player p = brain.getPlayer();
		if (p == null)
		{
			return null;
		}
		final long start = _sessionStartMs.computeIfAbsent(p.getObjectId(), k -> now);
		final int elapsedMin = (int) Math.max(0L, (now - start) / 60_000L);
		final PhantomPersona persona = brain.getPersona();
		final double hpRatio = p.getCurrentHp() / Math.max(1.0, p.getMaxHp());
		final double mpRatio = p.getCurrentMp() / Math.max(1.0, p.getMaxMp());
		final double supply = PhantomSupplyManager.getInstance().supplyRatio(p);
		final boolean invFull = p.getInventory().getSize() >= Math.max(30, p.getInventoryLimit() - 10);
		final boolean isCrafter = PhantomCraftShopManager.isCrafterClass(p.getPlayerClass());
		final boolean surplus = p.getInventory().getSize() >= 25;
		final boolean buffed = p.getEffectList().getBuffCount() >= 2;
		final boolean inTown = brain.getState() == PhantomBrain.State.TOWN || brain.getState() == PhantomBrain.State.SHOP;
		final PlannerInput input = new PlannerInput(
			p.getObjectId(),
			p.getLevel(),
			persona.archetype(),
			persona.pvpStyle(),
			hpRatio,
			mpRatio,
			supply,
			invFull,
			brain.isGearMilestoneDue(),
			surplus,
			p.isInParty(),
			brain.getDeaths(),
			buffed,
			isCrafter,
			elapsedMin,
			persona.sessionMinutes(),
			persona.afkTendency(),
			inTown,
			0);
		return evaluate(input, now);
	}
	
	public GoalDecision getCurrentDecision(int objectId)
	{
		return _decisions.get(objectId);
	}
	
	public Goal getCurrentGoal(int objectId)
	{
		final GoalDecision d = _decisions.get(objectId);
		return d == null ? Goal.GRIND_XP : d.goal();
	}
	
	/** @return natural Russian summary of the phantom's current Utility AI goal for chat & GM inspect. */
	public static String describeCurrentGoalRu(Goal goal, boolean isCrafter)
	{
		if (goal == null)
		{
			return "фармлю спот на опыт";
		}
		return switch (goal)
		{
			case GRIND_XP -> "фармлю спот на опыт";
			case RESTOCK_SUPPLY -> "иду в город докупить соски и банки";
			case UPGRADE_GEAR -> "забежал в город обновить эквип и профу";
			case SOCIAL_CP -> "ищу КП на кач";
			case PVP_HUNT -> "ищу PvP и стычки на спотах";
			case TRADE_CRAFT -> isCrafter ? "сижу в крафт-лавке в городе" : "торгую в Гиране";
			case REST_AFK -> "отдыхаю в городе после кача";
		};
	}
	
	public String describeCurrentGoalRu(int objectId, boolean isCrafter)
	{
		return describeCurrentGoalRu(getCurrentGoal(objectId), isCrafter);
	}
	
	public void forget(int objectId)
	{
		_decisions.remove(objectId);
		_sessionStartMs.remove(objectId);
	}
	
	public void clear()
	{
		_decisions.clear();
		_sessionStartMs.clear();
	}
	
	public String stats()
	{
		final Map<Goal, Integer> dist = new EnumMap<>(Goal.class);
		for (GoalDecision d : _decisions.values())
		{
			dist.merge(d.goal(), 1, Integer::sum);
		}
		return "utility[evals=" + evaluations.get() + " switches=" + goalSwitches.get() + " goals=" + dist + "]";
	}
	
	private static double clamp01(double v)
	{
		return Math.max(0.0, Math.min(1.0, v));
	}
	
	public static PhantomUtilityPlanner getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomUtilityPlanner INSTANCE = new PhantomUtilityPlanner();
	}
}
