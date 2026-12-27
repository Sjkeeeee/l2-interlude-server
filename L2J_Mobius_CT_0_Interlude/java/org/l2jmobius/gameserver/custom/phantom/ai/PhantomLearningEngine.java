/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 8: Self-Learning Adaptive AI).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Online self-learning engine for Phantom Players.
 * <p>
 * Combines five bounded, deterministic, thread-safe learning subsystems with zero external ML dependencies:
 * <ol>
 * <li><b>Combat Skill &amp; Matchup Q-Learning:</b> EMA Q-values in {@code [-1.0 .. +1.0]} per
 * {@code (archetype, ruleName, matchupBucket)} mapped to a {@code [-25 .. +25]} priority delta in
 * {@code PhantomCombatEngine}.</li>
 * <li><b>Adaptive Survival Threshold Learning:</b> raises heal / defensive-CD / retreat HP thresholds and lowers
 * aggression bias after deaths, and gently relaxes them after clean combat victories.</li>
 * <li><b>UCB1 Spot Bandit Learning:</b> exploration + exploitation scoring per
 * {@code (archetype, levelBracket, spotId)} wired into {@code PhantomSpotIntelligence}.</li>
 * <li><b>Market Margin Learning:</b> per-{@code itemId} bounded margin bias {@code [-0.12 .. +0.12]} from sale
 * velocity, wired into {@code PhantomMarketPricing}.</li>
 * <li><b>Navigation Mistake Memory:</b> bounded LRU avoidance zones recorded when a phantom gets stuck or
 * oscillates, queried by {@code PhantomPathHumanizer}.</li>
 * </ol>
 */
public final class PhantomLearningEngine
{
	public static final int MAX_Q_ENTRIES = 4096;
	public static final int MAX_SPOT_ENTRIES = 2048;
	public static final int MAX_MARKET_ENTRIES = 1024;
	public static final int MAX_AVOIDANCE_ZONES = 256;
	public static final int DEFAULT_AVOIDANCE_RADIUS = 160;
	public static final long AVOIDANCE_TTL_MS = 45L * 60_000L;
	
	public static final double MIN_HEAL_THRESHOLD_PCT = 45.0;
	public static final double MAX_HEAL_THRESHOLD_PCT = 72.0;
	public static final double MIN_DEF_CD_THRESHOLD_PCT = 30.0;
	public static final double MAX_DEF_CD_THRESHOLD_PCT = 62.0;
	public static final double MIN_RETREAT_THRESHOLD_PCT = 18.0;
	public static final double MAX_RETREAT_THRESHOLD_PCT = 40.0;
	public static final double MIN_AGGRESSION_BIAS = -0.25;
	public static final double MAX_AGGRESSION_BIAS = 0.25;
	public static final double MIN_MARKET_MARGIN_BIAS = -0.12;
	public static final double MAX_MARKET_MARGIN_BIAS = 0.12;
	
	public static final class QEntry
	{
		private double _qValue;
		private long _updates;
		private long _lastUpdatedMs;
		
		public QEntry(double qValue, long updates, long lastUpdatedMs)
		{
			_qValue = clamp(qValue, -1.0, 1.0);
			_updates = Math.max(0L, updates);
			_lastUpdatedMs = lastUpdatedMs;
		}
		
		public synchronized void update(double reward, double alpha, long nowMs)
		{
			final double r = clamp(reward, -1.0, 1.0);
			_qValue = clamp(_qValue + (alpha * (r - _qValue)), -1.0, 1.0);
			_updates++;
			_lastUpdatedMs = nowMs;
		}
		
		public synchronized double qValue()
		{
			return _qValue;
		}
		
		public synchronized long updates()
		{
			return _updates;
		}
		
		public synchronized long lastUpdatedMs()
		{
			return _lastUpdatedMs;
		}
	}
	
	public static final class SurvivalProfile
	{
		private double _healThresholdPct = 55.0;
		private double _defensiveCdThresholdPct = 42.0;
		private double _retreatThresholdPct = 26.0;
		private double _aggressionBias = 0.0;
		private long _deaths;
		private long _victories;
		
		public SurvivalProfile()
		{
		}
		
		public SurvivalProfile(double healPct, double defCdPct, double retreatPct, double aggBias, long deaths, long victories)
		{
			_healThresholdPct = clamp(healPct, MIN_HEAL_THRESHOLD_PCT, MAX_HEAL_THRESHOLD_PCT);
			_defensiveCdThresholdPct = clamp(defCdPct, MIN_DEF_CD_THRESHOLD_PCT, MAX_DEF_CD_THRESHOLD_PCT);
			_retreatThresholdPct = clamp(retreatPct, MIN_RETREAT_THRESHOLD_PCT, MAX_RETREAT_THRESHOLD_PCT);
			_aggressionBias = clamp(aggBias, MIN_AGGRESSION_BIAS, MAX_AGGRESSION_BIAS);
			_deaths = Math.max(0L, deaths);
			_victories = Math.max(0L, victories);
		}
		
		public synchronized void onDeathMistake(boolean hadDefensiveCdUnused, double hpAtLastHealPct)
		{
			final double healBump = (hpAtLastHealPct < 45.0) ? 2.5 : 1.8;
			final double defBump = hadDefensiveCdUnused ? 2.4 : 1.0;
			_healThresholdPct = clamp(_healThresholdPct + healBump, MIN_HEAL_THRESHOLD_PCT, MAX_HEAL_THRESHOLD_PCT);
			_defensiveCdThresholdPct = clamp(_defensiveCdThresholdPct + defBump, MIN_DEF_CD_THRESHOLD_PCT, MAX_DEF_CD_THRESHOLD_PCT);
			_retreatThresholdPct = clamp(_retreatThresholdPct + 1.5, MIN_RETREAT_THRESHOLD_PCT, MAX_RETREAT_THRESHOLD_PCT);
			_aggressionBias = clamp(_aggressionBias - 0.03, MIN_AGGRESSION_BIAS, MAX_AGGRESSION_BIAS);
			_deaths++;
		}
		
		public synchronized void onCombatVictory(boolean toughFight)
		{
			final double step = toughFight ? 1.0 : 0.5;
			_healThresholdPct = clamp(_healThresholdPct - (0.35 * step), MIN_HEAL_THRESHOLD_PCT, MAX_HEAL_THRESHOLD_PCT);
			_defensiveCdThresholdPct = clamp(_defensiveCdThresholdPct - (0.30 * step), MIN_DEF_CD_THRESHOLD_PCT, MAX_DEF_CD_THRESHOLD_PCT);
			_retreatThresholdPct = clamp(_retreatThresholdPct - (0.25 * step), MIN_RETREAT_THRESHOLD_PCT, MAX_RETREAT_THRESHOLD_PCT);
			_aggressionBias = clamp(_aggressionBias + (0.015 * step), MIN_AGGRESSION_BIAS, MAX_AGGRESSION_BIAS);
			_victories++;
		}
		
		public synchronized double healThresholdPct()
		{
			return _healThresholdPct;
		}
		
		public synchronized double defensiveCdThresholdPct()
		{
			return _defensiveCdThresholdPct;
		}
		
		public synchronized double retreatThresholdPct()
		{
			return _retreatThresholdPct;
		}
		
		public synchronized double aggressionBias()
		{
			return _aggressionBias;
		}
		
		public synchronized long deaths()
		{
			return _deaths;
		}
		
		public synchronized long victories()
		{
			return _victories;
		}
	}
	
	public static final double DISCOUNT_GAMMA = 0.96;
	
	public record SpotSnapshot(long visits, double weight, double xp, double adena, double deathRate, long updated, boolean measuredAdena)
	{
		public SpotSnapshot(long visits, double weight, double xp, double adena, double deathRate, long updated)
		{
			this(visits, weight, xp, adena, deathRate, updated, true);
		}
	}

	public static final class SpotBanditEntry
	{
		private long _visits;
		private double _discountedVisits;
		private double _avgXpPerMin;
		private double _avgAdenaPerMin;
		private boolean _measuredAdena;
		private double _deathRate;
		private long _lastUpdatedMs;
		
		public SpotBanditEntry()
		{
		}
		
		public SpotBanditEntry(long visits, double avgXpPerMin, double avgAdenaPerMin, double deathRate, long lastUpdatedMs)
		{
			this(visits, Math.min(1.0, Math.max(0.0, visits)), avgXpPerMin, avgAdenaPerMin, deathRate, lastUpdatedMs);
		}

		public SpotBanditEntry(long visits, double discountedVisits, double avgXpPerMin, double avgAdenaPerMin, double deathRate, long lastUpdatedMs)
		{
			this(new SpotSnapshot(visits, discountedVisits, avgXpPerMin, avgAdenaPerMin, deathRate, lastUpdatedMs));
		}

		private SpotBanditEntry(SpotSnapshot snapshot)
		{
			_visits = Math.max(0L, snapshot.visits());
			_discountedVisits = snapshot.weight();
			_avgXpPerMin = Math.max(0.0, snapshot.xp());
			_measuredAdena = snapshot.measuredAdena();
			_avgAdenaPerMin = _measuredAdena ? snapshot.adena() : 0.0;
			_deathRate = clamp(snapshot.deathRate(), 0.0, 1.0);
			_lastUpdatedMs = snapshot.updated();
		}
		
		public void record(double xpPerMin, double adenaPerMin, boolean died, long nowMs)
		{
			record(xpPerMin, adenaPerMin, true, died, nowMs);
		}

		private synchronized void record(double xpPerMin, double adenaPerMin, boolean measuredAdena, boolean died, long nowMs)
		{
			_visits++;
			// Discounted UCB (Garivier & Moulines): decay prior visit weight by gamma = 0.96 for non-stationary spots.
			_discountedVisits = (_discountedVisits * DISCOUNT_GAMMA) + 1.0;
			final double w = (_visits <= 1L) ? 1.0 : Math.max(0.14, 1.0 / _discountedVisits);
			_avgXpPerMin = _avgXpPerMin + (w * (Math.max(0.0, xpPerMin) - _avgXpPerMin));
			if (measuredAdena)
			{
				_avgAdenaPerMin = _measuredAdena ? _avgAdenaPerMin + (w * (adenaPerMin - _avgAdenaPerMin)) : adenaPerMin;
				_measuredAdena = true;
			}
			_deathRate = clamp(_deathRate + (w * ((died ? 1.0 : 0.0) - _deathRate)), 0.0, 1.0);
			_lastUpdatedMs = nowMs;
		}
		
		public synchronized void decay(double factor)
		{
			final double f = clamp(factor, 0.10, 1.0);
			_discountedVisits = Math.max(0.5, _discountedVisits * f);
			_avgXpPerMin *= f;
			_avgAdenaPerMin *= f;
			_deathRate *= f;
		}
		
		public synchronized long visits()
		{
			return _visits;
		}
		
		public synchronized SpotSnapshot snapshot()
		{
			return new SpotSnapshot(_visits, _discountedVisits, _avgXpPerMin, _avgAdenaPerMin, _deathRate, _lastUpdatedMs, _measuredAdena);
		}

		public synchronized double discountedVisits()
		{
			return Math.max(0.5, _discountedVisits);
		}
		
		public synchronized double avgXpPerMin()
		{
			return _avgXpPerMin;
		}
		
		public synchronized double avgAdenaPerMin()
		{
			return _avgAdenaPerMin;
		}
		
		public synchronized double deathRate()
		{
			return _deathRate;
		}
		
		public synchronized long lastUpdatedMs()
		{
			return _lastUpdatedMs;
		}
	}
	
	public static final class MarketMarginEntry
	{
		private double _marginBias;
		private long _quickSales;
		private long _slowListings;
		private long _lastUpdatedMs;
		
		public MarketMarginEntry()
		{
		}
		
		public MarketMarginEntry(double marginBias, long quickSales, long slowListings, long lastUpdatedMs)
		{
			_marginBias = clamp(marginBias, MIN_MARKET_MARGIN_BIAS, MAX_MARKET_MARGIN_BIAS);
			_quickSales = Math.max(0L, quickSales);
			_slowListings = Math.max(0L, slowListings);
			_lastUpdatedMs = lastUpdatedMs;
		}
		
		public synchronized void record(boolean soldQuickly, long nowMs)
		{
			if (soldQuickly)
			{
				_marginBias = clamp(_marginBias + 0.015, MIN_MARKET_MARGIN_BIAS, MAX_MARKET_MARGIN_BIAS);
				_quickSales++;
			}
			else
			{
				_marginBias = clamp(_marginBias - 0.015, MIN_MARKET_MARGIN_BIAS, MAX_MARKET_MARGIN_BIAS);
				_slowListings++;
			}
			_lastUpdatedMs = nowMs;
		}
		
		public synchronized double marginBias()
		{
			return _marginBias;
		}
		
		public synchronized long quickSales()
		{
			return _quickSales;
		}
		
		public synchronized long slowListings()
		{
			return _slowListings;
		}
		
		public synchronized long lastUpdatedMs()
		{
			return _lastUpdatedMs;
		}
	}
	
	public static final class AvoidanceZone
	{
		private final int _x;
		private final int _y;
		private final int _z;
		private final int _radius;
		private int _failCount;
		private long _lastSeenMs;
		
		public AvoidanceZone(int x, int y, int z, int radius, int failCount, long lastSeenMs)
		{
			_x = x;
			_y = y;
			_z = z;
			_radius = Math.max(60, radius);
			_failCount = Math.max(1, failCount);
			_lastSeenMs = lastSeenMs;
		}
		
		public synchronized void bump(long nowMs)
		{
			_failCount = Math.min(999, _failCount + 1);
			_lastSeenMs = nowMs;
		}
		
		public boolean contains(int x, int y, int z)
		{
			if (Math.abs(z - _z) > 300)
			{
				return false;
			}
			final long dx = (long) x - _x;
			final long dy = (long) y - _y;
			return ((dx * dx) + (dy * dy)) <= ((long) _radius * _radius);
		}
		
		public int x()
		{
			return _x;
		}
		
		public int y()
		{
			return _y;
		}
		
		public int z()
		{
			return _z;
		}
		
		public int radius()
		{
			return _radius;
		}
		
		public synchronized int failCount()
		{
			return _failCount;
		}
		
		public synchronized long lastSeenMs()
		{
			return _lastSeenMs;
		}
	}
	
	public record LastRuleCast(String archetype, String ruleName, String matchupBucket, long castMs)
	{
	}
	
	public record RankedQRule(String key, double qValue, int priorityBonus, long updates)
	{
	}
	
	public record RankedSpot(String key, long visits, double avgXpPerMin, double avgAdenaPerMin, double deathRate, double ucbScore)
	{
	}
	
	private final Map<String, QEntry> _qTable = new ConcurrentHashMap<>();
	private final Map<String, SurvivalProfile> _survivalProfiles = new ConcurrentHashMap<>();
	private final Map<String, SpotBanditEntry> _spotBandits = new ConcurrentHashMap<>();
	private final Map<Integer, MarketMarginEntry> _marketMargins = new ConcurrentHashMap<>();
	private final List<AvoidanceZone> _avoidanceZones = new ArrayList<>();

	public record TrainSnapshot(int recommended, int consecutive, long cleared, long deaths, long partial)
	{
	}

	public static final class TrainProfile
	{
		private int _recommendedPullSize;
		private int _consecutiveCleanClears;
		private long _trainsCleared;
		private long _trainDeaths;
		private long _trainPartial;
		
		public TrainProfile(int initialPullSize)
		{
			_recommendedPullSize = Math.max(3, Math.min(10, initialPullSize));
		}
		
		private TrainProfile(TrainSnapshot snapshot)
		{
			this(snapshot.recommended());
			_consecutiveCleanClears = snapshot.consecutive();
			_trainsCleared = snapshot.cleared();
			_trainDeaths = snapshot.deaths();
			_trainPartial = snapshot.partial();
		}

		public synchronized TrainSnapshot snapshot()
		{
			return new TrainSnapshot(_recommendedPullSize, _consecutiveCleanClears, _trainsCleared, _trainDeaths, _trainPartial);
		}

		public synchronized void recordOutcome(int pullSize, int mobsCleared, boolean died, int maxCap)
		{
			recordOutcome(pullSize, mobsCleared, died, !died && (mobsCleared <= 0), maxCap);
		}
		
		/** Phase 11: Distinguishes aborted/timed-out trains (0 kills) from genuine clears so failed pulls NEVER grow pull size. */
		public synchronized void recordOutcome(int pullSize, int mobsCleared, boolean died, boolean aborted, int maxCap)
		{
			final int cap = Math.max(3, Math.min(10, maxCap));
			if ((aborted || died) && (mobsCleared > 0))
			{
				_trainPartial++;
			}
			if (died)
			{
				_trainDeaths++;
				_consecutiveCleanClears = 0;
				_recommendedPullSize = Math.max(3, Math.min(_recommendedPullSize, pullSize) - 1);
			}
			else if (aborted || (mobsCleared <= 0))
			{
				// Aborted / timed-out pull with 0 confirmed kills: reset streak, do NOT count as cleared or grow pull size!
				_consecutiveCleanClears = 0;
			}
			else
			{
				_trainsCleared++;
				if (mobsCleared >= Math.max(3, pullSize))
				{
					_consecutiveCleanClears++;
					if (_consecutiveCleanClears >= 2)
					{
						_recommendedPullSize = Math.min(cap, _recommendedPullSize + 1);
						_consecutiveCleanClears = 0;
					}
				}
				else
				{
					_consecutiveCleanClears = 0;
				}
			}
		}
		
		public synchronized int recommendedPullSize(int maxCap)
		{
			return Math.max(3, Math.min(Math.max(3, maxCap), _recommendedPullSize));
		}
		
		public synchronized long trainDeaths()
		{
			return _trainDeaths;
		}
		
		public synchronized long trainsCleared()
		{
			return _trainsCleared;
		}
	}
	
	private final Map<String, TrainProfile> _trainProfiles = new ConcurrentHashMap<>();

	private final Map<Integer, LastRuleCast> _lastCastByPhantom = new ConcurrentHashMap<>();
	private final Map<Integer, PhantomCombatReceipt> _combatReceipts = new ConcurrentHashMap<>();
	
	public final AtomicLong totalEpisodes = new AtomicLong();
	public final AtomicLong deathsAnalyzed = new AtomicLong();
	public final AtomicLong skillUpdates = new AtomicLong();
	public final AtomicLong spotUpdates = new AtomicLong();
	public final AtomicLong marketUpdates = new AtomicLong();
	public final AtomicLong navMistakesRecorded = new AtomicLong();
	
	private PhantomLearningEngine()
	{
	}
	
	// =========================================================================
	// 1. Combat Skill & Matchup Q-Learning
	// =========================================================================
	
	public static String qKey(String archetype, String ruleName, String matchupBucket)
	{
		return normalizeTag(archetype) + "|" + normalizeTag(ruleName) + "|" + normalizeTag(matchupBucket);
	}
	
	public void recordLastRuleCast(int phantomObjectId, String archetype, String ruleName, String matchupBucket, long nowMs)
	{
		if ((phantomObjectId <= 0) || (ruleName == null) || ruleName.isEmpty())
		{
			return;
		}
		_lastCastByPhantom.put(phantomObjectId, new LastRuleCast(normalizeTag(archetype), normalizeTag(ruleName), normalizeTag(matchupBucket), nowMs));
	}
	
	public LastRuleCast getLastRuleCast(int phantomObjectId)
	{
		return _lastCastByPhantom.get(phantomObjectId);
	}
	
	public void forgetPhantom(int phantomObjectId)
	{
		_lastCastByPhantom.remove(phantomObjectId);
		_combatReceipts.remove(phantomObjectId);
	}
	
	public void recordSkillOutcome(String archetype, String ruleName, String matchupBucket, double reward)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (ruleName == null) || ruleName.isEmpty())
		{
			return;
		}
		final String key = qKey(archetype, ruleName, matchupBucket);
		if (!_qTable.containsKey(key) && (_qTable.size() >= MAX_Q_ENTRIES))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final double alpha = clamp(PhantomConfig.LEARNING_RATE, 0.02, 0.50);
		_qTable.computeIfAbsent(key, k -> new QEntry(0.0, 0L, now)).update(reward, alpha, now);
		skillUpdates.incrementAndGet();
		totalEpisodes.incrementAndGet();
	}
	
	public double getQValue(String archetype, String ruleName, String matchupBucket)
	{
		final QEntry e = _qTable.get(qKey(archetype, ruleName, matchupBucket));
		return (e == null) ? 0.0 : e.qValue();
	}
	
	/** Returns learned integer priority delta in {@code [-25 .. +25]} for {@code PhantomCombatEngine}. */
	public int getRulePriorityBonus(String archetype, String ruleName, String matchupBucket)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (ruleName == null) || ruleName.isEmpty())
		{
			return 0;
		}
		final QEntry e = _qTable.get(qKey(archetype, ruleName, matchupBucket));
		if ((e == null) || (e.updates() == 0L))
		{
			return 0;
		}
		return (int) Math.max(-25L, Math.min(25L, Math.round(e.qValue() * 25.0)));
	}
	
	// =========================================================================
	// 2. Adaptive Survival Threshold Learning (Death Mistake Correction)
	// =========================================================================
	
	public void recordDeathMistake(Player phantom, Creature killer, boolean hadDefensiveCdUnused, double hpAtLastHealPct)
	{
		recordDeathMistake(phantom, killer, hadDefensiveCdUnused, hpAtLastHealPct, false);
	}
	
	/** Phase 11: Accepts explicit {@code inLimitPrepContext} captured before removing the train session on death. */
	public void recordDeathMistake(Player phantom, Creature killer, boolean hadDefensiveCdUnused, double hpAtLastHealPct, boolean inLimitPrepOverride)
	{
		if ((phantom == null) || !PhantomConfig.LEARNING_ENABLED)
		{
			return;
		}
		final String arch = resolveArchetype(phantom);
		final boolean inLimitPrep = inLimitPrepOverride || org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.getInstance().shouldHoldHealForLimitPrep(phantom);
		recordDeathMistake(arch, hadDefensiveCdUnused, hpAtLastHealPct, inLimitPrep);
		
		// Penalize the most recent combat rule if the phantom died shortly (< 12 s) after casting it.
		final LastRuleCast last = _lastCastByPhantom.remove(phantom.getObjectId());
		if ((last != null) && ((System.currentTimeMillis() - last.castMs()) <= 12_000L))
		{
			recordSkillOutcome(last.archetype(), last.ruleName(), last.matchupBucket(), (killer instanceof Player) ? -0.65 : -0.45);
		}
	}
	
	public void recordDeathMistake(String archetype, boolean hadDefensiveCdUnused, double hpAtLastHealPct)
	{
		recordDeathMistake(archetype, hadDefensiveCdUnused, hpAtLastHealPct, false);
	}
	
	/**
	 * Phase 10: Limit-prep-aware death learning. When a Destroyer/Titan dies during intentional
	 * low-HP Frenzy/Zealot preparation ({@code inLimitPrepContext == true}), do NOT raise the
	 * survival retreat threshold so Destroyers never learn to fear dropping below 30% HP!
	 */
	public void recordDeathMistake(String archetype, boolean hadDefensiveCdUnused, double hpAtLastHealPct, boolean inLimitPrepContext)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return;
		}
		final String arch = normalizeTag(archetype);
		if (!inLimitPrepContext)
		{
			_survivalProfiles.computeIfAbsent(arch, k -> new SurvivalProfile()).onDeathMistake(hadDefensiveCdUnused, hpAtLastHealPct);
		}
		deathsAnalyzed.incrementAndGet();
		totalEpisodes.incrementAndGet();
	}
	
	public PhantomCombatReceipt startCombatReceipt(int actorId, int victimId, int[] skills, String archetype, String rule, String matchup, long now)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (actorId <= 0) || (victimId <= 0) || (skills.length == 0))
		{
			return null;
		}
		final PhantomCombatReceipt receipt = new PhantomCombatReceipt(victimId, skills, archetype, rule, matchup, now);
		_combatReceipts.put(actorId, receipt);
		return receipt;
	}

	public void cancelCombatReceipt(int actorId, PhantomCombatReceipt receipt)
	{
		if (receipt != null)
		{
			_combatReceipts.remove(actorId, receipt);
		}
	}

	public void recordAppliedPvESkill(int actorId, int victimId, int skillId, double hpLoss, long now)
	{
		final PhantomCombatReceipt receipt = _combatReceipts.get(actorId);
		if (receipt != null)
		{
			if (receipt.expired(now))
			{
				_combatReceipts.remove(actorId, receipt);
			}
			else
			{
				creditReceipt(actorId, receipt, receipt.damage(victimId, skillId, hpLoss, now));
			}
		}
	}

	public void recordNativePvEVictory(Player phantom, int victimId, long now)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return;
		}
		recordCombatVictory(resolveArchetype(phantom), false);
		final int actorId = phantom.getObjectId();
		final PhantomCombatReceipt receipt = _combatReceipts.get(actorId);
		if (receipt != null)
		{
			creditReceipt(actorId, receipt, receipt.kill(victimId, now));
		}
	}

	private void creditReceipt(int actorId, PhantomCombatReceipt receipt, PhantomCombatReceipt.Credit credit)
	{
		if (credit != null)
		{
			_combatReceipts.remove(actorId, receipt);
			recordSkillOutcome(credit.archetype(), credit.rule(), credit.matchup(), 0.35);
		}
	}

	public void recordCombatVictory(String archetype, boolean toughFight)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return;
		}
		final String arch = normalizeTag(archetype);
		_survivalProfiles.computeIfAbsent(arch, k -> new SurvivalProfile()).onCombatVictory(toughFight);
		totalEpisodes.incrementAndGet();
	}
	
	public SurvivalProfile getSurvivalProfile(String archetype)
	{
		return _survivalProfiles.computeIfAbsent(normalizeTag(archetype), k -> new SurvivalProfile());
	}
	
	public double getRetreatThresholdRatio(String archetype)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return 0.28;
		}
		final SurvivalProfile p = _survivalProfiles.get(normalizeTag(archetype));
		return (p == null) ? 0.28 : (p.retreatThresholdPct() / 100.0);
	}
	
	public double getAggressionBias(String archetype)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return 0.0;
		}
		final SurvivalProfile p = _survivalProfiles.get(normalizeTag(archetype));
		return (p == null) ? 0.0 : p.aggressionBias();
	}
	
	// =========================================================================
	// 3. UCB1 Spot Bandit Learning
	// =========================================================================
	
	public static int levelBracket(int level)
	{
		return (Math.max(1, level) / 10) * 10;
	}
	
	public static String spotBanditKey(String archetype, int levelBracket, String spotId)
	{
		return normalizeTag(archetype) + "|" + levelBracket + "|" + normalizeTag(spotId);
	}
	
	public void recordSpotOutcome(String archetype, int levelBracket, String spotId, double xpPerMin, double adenaPerMin, boolean died)
	{
		recordSpotOutcome(archetype, levelBracket, spotId, xpPerMin, adenaPerMin, true, died);
	}

	public void recordSpotOutcome(String archetype, int levelBracket, String spotId, double xpPerMin, double adenaPerMin, boolean measuredAdena, boolean died)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (spotId == null) || spotId.isEmpty() || !Double.isFinite(xpPerMin) || !Double.isFinite(adenaPerMin))
		{
			return;
		}
		final String key = spotBanditKey(archetype, levelBracket, spotId);
		if (!_spotBandits.containsKey(key) && (_spotBandits.size() >= MAX_SPOT_ENTRIES))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		_spotBandits.computeIfAbsent(key, k -> new SpotBanditEntry()).record(xpPerMin, adenaPerMin, measuredAdena, died, now);
		spotUpdates.incrementAndGet();
		totalEpisodes.incrementAndGet();
	}
	
	public long getTotalArchetypeVisits(String archetype, int levelBracket)
	{
		final String prefix = normalizeTag(archetype) + "|" + levelBracket + "|";
		long total = 0L;
		for (Map.Entry<String, SpotBanditEntry> e : _spotBandits.entrySet())
		{
			if (e.getKey().startsWith(prefix))
			{
				total += e.getValue().visits();
			}
		}
		return total;
	}
	
	/**
	 * Phase 10: Decays old spot rewards when ServerStage advances (e.g. D -> C) so legacy rewards
	 * do not lock phantoms onto outdated hunting grounds.
	 */
	public void onStageChanged(String newStage)
	{
		for (SpotBanditEntry entry : _spotBandits.values())
		{
			entry.decay(0.50);
		}
	}
	
	/**
	 * Discounted UCB exploration + exploitation score for a hunting spot (backwards-compatible overload).
	 */
	public double computeSpotUcbScore(String archetype, int levelBracket, String spotId, long totalArchetypeVisits)
	{
		return computeSpotUcbScore(archetype, levelBracket, spotId, totalArchetypeVisits, 0, Math.max(1, PhantomConfig.SPOT_MAX_PHANTOMS), 0);
	}
	
	/**
	 * Phase 10: Discounted UCB score with spot crowding penalty and per-phantom deterministic personality bias
	 * so phantoms never stampede onto a single spot and maintain diverse individual preferences.
	 */
	public double computeSpotUcbScore(String archetype, int levelBracket, String spotId, long totalArchetypeVisits, int activePhantomsOnSpot, int spotCapacity, int phantomObjectId)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (spotId == null) || spotId.isEmpty())
		{
			return 0.0;
		}
		final double c = Math.max(0.1, PhantomConfig.LEARNING_EXPLORE_C);
		final SpotBanditEntry entry = _spotBandits.get(spotBanditKey(archetype, levelBracket, spotId));
		final int cap = Math.max(1, spotCapacity);
		final double crowdingPenalty = (activePhantomsOnSpot >= cap)
			? (0.45 + (0.20 * (activePhantomsOnSpot - cap)))
			: (activePhantomsOnSpot > (cap / 2) ? (0.12 * activePhantomsOnSpot / cap) : 0.0);
		final double personalBias = (phantomObjectId != 0)
			? (((((phantomObjectId * 31) ^ spotId.hashCode()) & 0xFF) / 255.0) - 0.5) * 0.16
			: 0.0;
		if ((entry == null) || (entry.visits() <= 0L))
		{
			// Optimistic exploration bonus for untried spots, still respecting crowding & personality.
			return (1.0 + c) - crowdingPenalty + personalBias;
		}
		final double xpNorm = Math.min(2.0, entry.avgXpPerMin() / 1500.0);
		final double adenaNorm = Math.clamp(entry.avgAdenaPerMin() / 2500.0, -2.0, 2.0);
		final double reward = (xpNorm * 0.65) + (adenaNorm * 0.35);
		final double nDisc = entry.discountedVisits();
		final double nTotal = Math.max(nDisc + 1.0, Math.max(2.0, (double) totalArchetypeVisits));
		final double explore = c * Math.sqrt(Math.log(nTotal) / nDisc);
		final double deathPenalty = Math.min(1.5, entry.deathRate() * 1.4);
		return reward + explore - deathPenalty - crowdingPenalty + personalBias;
	}
	
	// =========================================================================
	// 4. Market Margin Learning
	// =========================================================================
	
	public void recordStoreOutcome(int itemId, boolean soldQuickly)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (itemId <= 0))
		{
			return;
		}
		if (!_marketMargins.containsKey(itemId) && (_marketMargins.size() >= MAX_MARKET_ENTRIES))
		{
			return;
		}
		_marketMargins.computeIfAbsent(itemId, k -> new MarketMarginEntry()).record(soldQuickly, System.currentTimeMillis());
		marketUpdates.incrementAndGet();
		totalEpisodes.incrementAndGet();
	}
	
	public double getLearnedMarginBias(int itemId)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (itemId <= 0))
		{
			return 0.0;
		}
		final MarketMarginEntry e = _marketMargins.get(itemId);
		return (e == null) ? 0.0 : e.marginBias();
	}
	
	// =========================================================================
	// 5. Navigation Mistake Memory (Avoidance Zones)
	// =========================================================================
	
	public void recordNavigationMistake(int x, int y, int z)
	{
		recordNavigationMistake(x, y, z, System.currentTimeMillis());
	}
	
	public void recordNavigationMistake(int x, int y, int z, long nowMs)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return;
		}
		synchronized (_avoidanceZones)
		{
			for (AvoidanceZone zone : _avoidanceZones)
			{
				if (zone.contains(x, y, z))
				{
					zone.bump(nowMs);
					navMistakesRecorded.incrementAndGet();
					totalEpisodes.incrementAndGet();
					return;
				}
			}
			if (_avoidanceZones.size() >= MAX_AVOIDANCE_ZONES)
			{
				_avoidanceZones.sort(Comparator.comparingLong(AvoidanceZone::lastSeenMs));
				_avoidanceZones.remove(0);
			}
			_avoidanceZones.add(new AvoidanceZone(x, y, z, DEFAULT_AVOIDANCE_RADIUS, 1, nowMs));
		}
		navMistakesRecorded.incrementAndGet();
		totalEpisodes.incrementAndGet();
	}
	
	public boolean isNearAvoidanceZone(int x, int y, int z)
	{
		return isNearAvoidanceZone(x, y, z, System.currentTimeMillis());
	}
	
	public boolean isNearAvoidanceZone(int x, int y, int z, long nowMs)
	{
		if (!PhantomConfig.LEARNING_ENABLED)
		{
			return false;
		}
		synchronized (_avoidanceZones)
		{
			for (AvoidanceZone zone : _avoidanceZones)
			{
				if (((nowMs - zone.lastSeenMs()) <= AVOIDANCE_TTL_MS) && zone.contains(x, y, z))
				{
					return true;
				}
			}
		}
		return false;
	}
	
	public int pruneExpiredAvoidanceZones(long nowMs)
	{
		int removed = 0;
		synchronized (_avoidanceZones)
		{
			final Iterator<AvoidanceZone> it = _avoidanceZones.iterator();
			while (it.hasNext())
			{
				final AvoidanceZone z = it.next();
				if ((nowMs - z.lastSeenMs()) > AVOIDANCE_TTL_MS)
				{
					it.remove();
					removed++;
				}
			}
		}
		return removed;
	}
	
	public int avoidanceZoneCount()
	{
		synchronized (_avoidanceZones)
		{
			return _avoidanceZones.size();
		}
	}
	
	// =========================================================================
	// 6. Telemetry, Inspection & Persistence v2 Snapshots
	// =========================================================================
	
	public long learningGeneration()
	{
		return 1L + (totalEpisodes.get() / 100L);
	}
	
	public Map<String, QEntry> snapshotQTable()
	{
		return Collections.unmodifiableMap(_qTable);
	}
	
	public Map<String, SurvivalProfile> snapshotSurvivalProfiles()
	{
		return Collections.unmodifiableMap(_survivalProfiles);
	}
	
	public Map<String, SpotBanditEntry> snapshotSpotBandits()
	{
		return Collections.unmodifiableMap(_spotBandits);
	}
	
	public Map<Integer, MarketMarginEntry> snapshotMarketMargins()
	{
		return Collections.unmodifiableMap(_marketMargins);
	}
	
	public List<AvoidanceZone> snapshotAvoidanceZones()
	{
		synchronized (_avoidanceZones)
		{
			return new ArrayList<>(_avoidanceZones);
		}
	}
	
	public void restoreQEntry(String key, double qValue, long updates, long lastUpdatedMs)
	{
		if ((key == null) || key.isEmpty() || (_qTable.size() >= MAX_Q_ENTRIES))
		{
			return;
		}
		_qTable.put(key, new QEntry(qValue, updates, lastUpdatedMs));
	}
	
	public void restoreSurvivalProfile(String archetype, double healPct, double defCdPct, double retreatPct, double aggBias, long deaths, long victories)
	{
		if ((archetype == null) || archetype.isEmpty())
		{
			return;
		}
		_survivalProfiles.put(normalizeTag(archetype), new SurvivalProfile(healPct, defCdPct, retreatPct, aggBias, deaths, victories));
	}
	
	public boolean restoreSpotBandit(String key, SpotSnapshot snapshot)
	{
		if ((key == null) || key.isEmpty() || (_spotBandits.size() >= MAX_SPOT_ENTRIES)
			|| (snapshot.visits() <= 0) || !Double.isFinite(snapshot.weight()) || (snapshot.weight() < 0.5)
			|| (snapshot.weight() > Math.min(snapshot.visits(), 1.0 / (1.0 - DISCOUNT_GAMMA) + 1e-8))
			|| !Double.isFinite(snapshot.xp()) || (snapshot.xp() < 0) || !Double.isFinite(snapshot.adena())
			|| !Double.isFinite(snapshot.deathRate()) || (snapshot.deathRate() < 0) || (snapshot.deathRate() > 1)
			|| (snapshot.updated() <= 0))
		{
			return false;
		}
		_spotBandits.put(key, new SpotBanditEntry(snapshot));
		return true;
	}

	public Map<String, TrainSnapshot> snapshotTrainProfiles()
	{
		final Map<String, TrainSnapshot> records = new java.util.HashMap<>();
		_trainProfiles.forEach((key, profile) -> records.put(key, profile.snapshot()));
		return Map.copyOf(records);
	}

	public boolean restoreTrainProfile(String archetype, TrainSnapshot snapshot)
	{
		if ((archetype == null) || !(archetype.equals("DESTROYER") || archetype.equals("WARLORD"))
			|| (snapshot.recommended() < 3) || (snapshot.recommended() > 10) || (snapshot.consecutive() < 0)
			|| (snapshot.consecutive() > 1) || (snapshot.cleared() < snapshot.consecutive()) || (snapshot.deaths() < 0) || (snapshot.partial() < 0))
		{
			return false;
		}
		_trainProfiles.put(archetype, new TrainProfile(snapshot));
		return true;
	}
	
	public void restoreMarketMargin(int itemId, double marginBias, long quickSales, long slowListings, long lastUpdatedMs)
	{
		if ((itemId <= 0) || (_marketMargins.size() >= MAX_MARKET_ENTRIES))
		{
			return;
		}
		_marketMargins.put(itemId, new MarketMarginEntry(marginBias, quickSales, slowListings, lastUpdatedMs));
	}
	
	public void restoreAvoidanceZone(int x, int y, int z, int radius, int failCount, long lastSeenMs)
	{
		synchronized (_avoidanceZones)
		{
			if (_avoidanceZones.size() < MAX_AVOIDANCE_ZONES)
			{
				_avoidanceZones.add(new AvoidanceZone(x, y, z, radius, failCount, lastSeenMs));
			}
		}
	}
	
	public void restoreCounters(long episodes, long deaths, long qUpd, long spotUpd, long mktUpd, long navUpd)
	{
		totalEpisodes.set(Math.max(0L, episodes));
		deathsAnalyzed.set(Math.max(0L, deaths));
		skillUpdates.set(Math.max(0L, qUpd));
		spotUpdates.set(Math.max(0L, spotUpd));
		marketUpdates.set(Math.max(0L, mktUpd));
		navMistakesRecorded.set(Math.max(0L, navUpd));
	}
	
	public List<RankedQRule> topLearnedRules(int limit)
	{
		final List<RankedQRule> list = new ArrayList<>();
		for (Map.Entry<String, QEntry> e : _qTable.entrySet())
		{
			final double q = e.getValue().qValue();
			list.add(new RankedQRule(e.getKey(), q, (int) Math.round(q * 25.0), e.getValue().updates()));
		}
		list.sort((a, b) -> Double.compare(Math.abs(b.qValue()), Math.abs(a.qValue())));
		return list.subList(0, Math.min(Math.max(0, limit), list.size()));
	}
	
	public List<RankedSpot> topLearnedSpots(int limit)
	{
		final List<RankedSpot> list = new ArrayList<>();
		for (Map.Entry<String, SpotBanditEntry> e : _spotBandits.entrySet())
		{
			final String[] parts = e.getKey().split("\\|");
			final String arch = parts.length > 0 ? parts[0] : "FIGHTER";
			final int bracket = parts.length > 1 ? parseIntSafe(parts[1], 20) : 20;
			final String spotId = parts.length > 2 ? parts[2] : e.getKey();
			final long total = Math.max(2L, getTotalArchetypeVisits(arch, bracket));
			final double score = computeSpotUcbScore(arch, bracket, spotId, total);
			final SpotBanditEntry v = e.getValue();
			list.add(new RankedSpot(e.getKey(), v.visits(), v.avgXpPerMin(), v.avgAdenaPerMin(), v.deathRate(), score));
		}
		list.sort((a, b) -> Double.compare(b.ucbScore(), a.ucbScore()));
		return list.subList(0, Math.min(Math.max(0, limit), list.size()));
	}
	
	public static String resolveArchetype(Player player)
	{
		if (player == null)
		{
			return "FIGHTER";
		}
		return resolveArchetype(player.getPlayerClass());
	}
	
	public static String resolveArchetype(PlayerClass pc)
	{
		if (pc == null)
		{
			return "FIGHTER";
		}
		return switch (pc)
		{
			case HAWKEYE, SILVER_RANGER, PHANTOM_RANGER, SAGITTARIUS, MOONLIGHT_SENTINEL, GHOST_SENTINEL -> "ARCHER";
			case TREASURE_HUNTER, PLAINS_WALKER, ABYSS_WALKER, ADVENTURER, WIND_RIDER, GHOST_HUNTER -> "DAGGER";
			case SORCERER, SPELLSINGER, SPELLHOWLER, NECROMANCER, ARCHMAGE, MYSTIC_MUSE, STORM_SCREAMER, SOULTAKER -> "NUKER";
			case BISHOP, ELDER, SHILLIEN_ELDER, CARDINAL, EVA_SAINT, SHILLIEN_SAINT -> "HEALER";
			case PROPHET, OVERLORD, WARCRYER, HIEROPHANT, DOMINATOR, DOOMCRYER -> "BUFFER";
			case SWORDSINGER, BLADEDANCER, SWORD_MUSE, SPECTRAL_DANCER -> "BARD";
			case PALADIN, DARK_AVENGER, TEMPLE_KNIGHT, SHILLIEN_KNIGHT, PHOENIX_KNIGHT, HELL_KNIGHT, EVA_TEMPLAR, SHILLIEN_TEMPLAR -> "TANK";
			case WARLOCK, ELEMENTAL_SUMMONER, PHANTOM_SUMMONER, ARCANA_LORD, ELEMENTAL_MASTER, SPECTRAL_MASTER -> "SUMMONER";
			case BOUNTY_HUNTER, FORTUNE_SEEKER, SCAVENGER -> "SPOILER";
			case WARSMITH, MAESTRO, ARTISAN -> "CRAFTER";
			case ORC_RAIDER, DESTROYER, TITAN -> "DESTROYER";
			case WARLORD, DREADNOUGHT -> "WARLORD";
			default -> pc.isMage() ? "NUKER" : "FIGHTER";
		};
	}
	
	
	// =========================================================================
	// 6. Phase 9: Adaptive Train Pull Size & Limit Prep Learning
	// =========================================================================
	
	public void recordTrainOutcome(String archetype, int pullSize, int mobsCleared, long durationMs, boolean died)
	{
		recordTrainOutcome(archetype, pullSize, mobsCleared, durationMs, died, !died && (mobsCleared <= 0));
	}
	
	/**
	 * Phase 11: Records train pull outcome into {@link TrainProfile} ONLY (pull size & limit prep adaptation).
	 * Does NOT duplicate {@code deathsAnalyzed} or pollute {@link SurvivalProfile} — survival death analysis is
	 * handled exclusively once by {@link #recordDeathMistake}.
	 */
	public void recordTrainOutcome(String archetype, int pullSize, int mobsCleared, long durationMs, boolean died, boolean aborted)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (archetype == null) || archetype.isEmpty())
		{
			return;
		}
		final String key = archetype.toUpperCase(java.util.Locale.ROOT);
		final TrainProfile tp = _trainProfiles.computeIfAbsent(key, k -> new TrainProfile(PhantomConfig.TRAIN_MAX_PULL_SIZE));
		tp.recordOutcome(pullSize, mobsCleared, died, aborted, PhantomConfig.TRAIN_MAX_PULL_SIZE);
		totalEpisodes.incrementAndGet();
	}
	
	public int getRecommendedTrainSize(String archetype, int baseMax)
	{
		final int clampedBase = Math.max(3, Math.min(10, baseMax));
		if (!PhantomConfig.LEARNING_ENABLED || (archetype == null) || archetype.isEmpty())
		{
			return clampedBase;
		}
		final TrainProfile tp = _trainProfiles.get(archetype.toUpperCase(java.util.Locale.ROOT));
		return (tp == null) ? clampedBase : tp.recommendedPullSize(clampedBase);
	}
	
	/**
	 * Phase 11: Authentic Interlude Destroyer limit-prep threshold.
	 * Interlude XML {@code <player hp="30"/>} forbids casting Frenzy/Guts/Zealot above 30% HP!
	 * Baseline 26%, adapting conservatively up to a hard cap of {@code 30.0%} (NEVER 35%).
	 */
	public double getLimitPrepHpThresholdPct(String archetype)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (archetype == null) || archetype.isEmpty())
		{
			return 26.0;
		}
		final TrainProfile tp = _trainProfiles.get(archetype.toUpperCase(java.util.Locale.ROOT));
		if ((tp == null) || (tp.trainDeaths() <= 0))
		{
			return 26.0;
		}
		return Math.min(30.0, 26.0 + (tp.trainDeaths() * 2.0));
	}

	public void clear()
	{
		_qTable.clear();
		_survivalProfiles.clear();
		_spotBandits.clear();
		_marketMargins.clear();
		synchronized (_avoidanceZones)
		{
			_avoidanceZones.clear();
		_trainProfiles.clear();
		}
		_lastCastByPhantom.clear();
		_combatReceipts.clear();
		totalEpisodes.set(0L);
		deathsAnalyzed.set(0L);
		skillUpdates.set(0L);
		spotUpdates.set(0L);
		marketUpdates.set(0L);
		navMistakesRecorded.set(0L);
	}
	
	public String stats()
	{
		return "learn[gen=" + learningGeneration()
			+ " ep=" + totalEpisodes.get()
			+ " deaths=" + deathsAnalyzed.get()
			+ " q=" + _qTable.size()
			+ " spots=" + _spotBandits.size()
			+ " mkt=" + _marketMargins.size()
			+ " nav=" + avoidanceZoneCount() + "]";
	}
	
	private static String normalizeTag(String s)
	{
		return (s == null) ? "UNKNOWN" : s.trim().toUpperCase().replace('|', '_');
	}
	
	private static double clamp(double v, double min, double max)
	{
		return Math.max(min, Math.min(max, v));
	}
	
	private static int parseIntSafe(String s, int def)
	{
		try
		{
			return Integer.parseInt(s);
		}
		catch (NumberFormatException e)
		{
			return def;
		}
	}
	
	public static PhantomLearningEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomLearningEngine INSTANCE = new PhantomLearningEngine();
	}
}
