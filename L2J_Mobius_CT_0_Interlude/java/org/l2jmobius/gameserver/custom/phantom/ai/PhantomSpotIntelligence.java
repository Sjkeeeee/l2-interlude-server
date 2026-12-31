/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingPlan;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;

/**
 * Shared + per-phantom hunting spot intelligence and PK danger heatmap.
 * Tracks exponentially decaying PK/gank danger per spot, crowding, and observed kill throughput
 * so phantoms organically spread across hunting zones and migrate away from hot/ganked spots.
 */
public final class PhantomSpotIntelligence
{
	/** Half-life of PK danger heat: 20 minutes. */
	public static final double DANGER_HALF_LIFE_MS = 20.0 * 60_000.0;
	/** Per-phantom personal death avoidance window on a spot: 25 minutes. */
	public static final long PERSONAL_AVOID_MS = 25L * 60_000L;
	private static final double LN2 = Math.log(2.0);
	
	public static final class SpotMetrics
	{
		private double _dangerHeat;
		private long _lastDangerAtMs;
		private int _killsObserved;
		private int _occupants;
		
		public synchronized void addDanger(double severity, long now)
		{
			_dangerHeat = decayedDanger(now) + Math.max(0.1, severity);
			if (_dangerHeat > 5.0)
			{
				_dangerHeat = 5.0;
			}
			_lastDangerAtMs = now;
		}
		
		public synchronized double decayedDanger(long now)
		{
			if ((_dangerHeat <= 0.001) || (_lastDangerAtMs <= 0L))
			{
				return 0.0;
			}
			final long elapsed = Math.max(0L, now - _lastDangerAtMs);
			final double decayed = _dangerHeat * Math.exp((-LN2 * elapsed) / DANGER_HALF_LIFE_MS);
			return decayed < 0.01 ? 0.0 : decayed;
		}
		
		public synchronized void recordKill()
		{
			if (_killsObserved < 500)
			{
				_killsObserved++;
			}
		}
		
		public synchronized int killsObserved()
		{
			return _killsObserved;
		}
		
		public synchronized void setOccupants(int count)
		{
			_occupants = Math.max(0, count);
		}
		
		public synchronized int occupants()
		{
			return _occupants;
		}
	}
	
	private final Map<String, SpotMetrics> _spots = new ConcurrentHashMap<>();
	/** "phantomId:spotKey" -> epoch ms until personal avoidance expires. */
	private final Map<String, Long> _personalAvoid = new ConcurrentHashMap<>();
	
	public final AtomicLong pkReports = new AtomicLong();
	public final AtomicLong spotSelections = new AtomicLong();
	public final AtomicLong dangerMigrations = new AtomicLong();
	
	private PhantomSpotIntelligence()
	{
	}
	
	public void recordPkDanger(String spotKey, int victimPhantomId, double severity, long now)
	{
		if ((spotKey == null) || spotKey.isBlank())
		{
			return;
		}
		pkReports.incrementAndGet();
		_spots.computeIfAbsent(spotKey, k -> new SpotMetrics()).addDanger(severity, now);
		if (victimPhantomId > 0)
		{
			_personalAvoid.put(victimPhantomId + ":" + spotKey, now + PERSONAL_AVOID_MS);
		}
	}
	
	public void recordKill(String spotKey)
	{
		if ((spotKey == null) || spotKey.isBlank())
		{
			return;
		}
		_spots.computeIfAbsent(spotKey, k -> new SpotMetrics()).recordKill();
	}
	
	public void setOccupants(String spotKey, int count)
	{
		if ((spotKey == null) || spotKey.isBlank())
		{
			return;
		}
		_spots.computeIfAbsent(spotKey, k -> new SpotMetrics()).setOccupants(count);
	}
	
	public double getDecayedDanger(String spotKey, long now)
	{
		final SpotMetrics m = spotKey == null ? null : _spots.get(spotKey);
		return m == null ? 0.0 : m.decayedDanger(now);
	}
	
	public boolean isPersonallyAvoiding(int phantomId, String spotKey, long now)
	{
		if ((phantomId <= 0) || (spotKey == null))
		{
			return false;
		}
		final Long until = _personalAvoid.get(phantomId + ":" + spotKey);
		if (until == null)
		{
			return false;
		}
		if (now >= until)
		{
			_personalAvoid.remove(phantomId + ":" + spotKey);
			return false;
		}
		return true;
	}
	
	/**
	 * Scores a candidate hunting spot for a phantom.
	 * Higher is better: level fit + observed yield - crowding penalty - PK danger penalty.
	 */
	public double scoreSpot(int phantomId, int phantomLevel, String spotKey, int spotMinLv, int spotMaxLv, int occupantsOverride, long now)
	{
		final double midLv = (spotMinLv + spotMaxLv) * 0.5;
		final double levelFit = 1.0 - Math.min(0.85, Math.abs(phantomLevel - midLv) * 0.075);
		
		final SpotMetrics m = spotKey == null ? null : _spots.get(spotKey);
		final int kills = m == null ? 0 : m.killsObserved();
		final int occupants = occupantsOverride >= 0 ? occupantsOverride : (m == null ? 0 : m.occupants());
		final double danger = m == null ? 0.0 : m.decayedDanger(now);
		final boolean personalAvoid = isPersonallyAvoiding(phantomId, spotKey, now);
		
		final double yieldBonus = Math.min(0.25, kills * 0.008);
		final double crowdingPenalty = Math.max(0, occupants - 1) * 0.18;
		final double pkPenalty = (danger * 0.45) + (personalAvoid ? 0.70 : 0.0);
		double ucbBonus = 0.0;
		if (PhantomConfig.LEARNING_ENABLED && (spotKey != null))
		{
			final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
			final int bracket = PhantomLearningEngine.levelBracket(phantomLevel);
			final long totalVisits = le.getTotalArchetypeVisits("ANY", bracket);
			if (totalVisits > 0L)
			{
				ucbBonus = Math.max(-0.35, Math.min(0.35, le.computeSpotUcbScore("ANY", bracket, spotKey, totalVisits) * 0.15));
			}
		}
		double episodeBonus = 0.0;
		if (PhantomConfig.EPISODE_LEARNING_ENABLED && (spotKey != null))
		{
			final int bracket = PhantomLearningEngine.levelBracket(phantomLevel);
			episodeBonus = Math.max(-1.20, Math.min(0.60, PhantomTacticEvolution.getInstance().scoreSpotOption(phantomId, "ANY", bracket, "ANY", spotKey, null, now) * 0.25));
		}
		return levelFit + yieldBonus + ucbBonus + episodeBonus - crowdingPenalty - pkPenalty;
	}
	
	/**
	 * Selects the highest-scoring hunting spot from a list of candidates.
	 */
	public PhantomSpots.Spot selectBestSpot(int phantomId, int phantomLevel, List<PhantomSpots.Spot> candidates, long now)
	{
		if ((candidates == null) || candidates.isEmpty())
		{
			return null;
		}
		spotSelections.incrementAndGet();
		PhantomSpots.Spot best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		boolean skippedHot = false;
		for (PhantomSpots.Spot s : candidates)
		{
			if (s == null)
			{
				continue;
			}
			double score = scoreSpot(phantomId, phantomLevel, s.key(), s.minLevel(), s.maxLevel(), -1, now) + PhantomLevelingPlan.getInstance().crowdAdjustment(s.key(), s.anchor());
			score += org.l2jmobius.gameserver.custom.phantom.PhantomLootRoutine.spotIncomeAdjustment(org.l2jmobius.gameserver.entity.World.getPlayer(phantomId), s);
			if (getDecayedDanger(s.key(), now) >= 0.8)
			{
				skippedHot = true;
			}
			if (score > bestScore)
			{
				bestScore = score;
				best = s;
			}
		}
		if (skippedHot && (best != null) && (getDecayedDanger(best.key(), now) < 0.5))
		{
			dangerMigrations.incrementAndGet();
		}
		return best;
	}
	
	/**
	 * Selects the best hunting spot from {@link PhantomInterludeAtlas} for the given phantom,
	 * strictly bounded by {@code stageName} and weighted by UCB1 learned scores + danger heatmap.
	 */
	public PhantomInterludeAtlas.AtlasSpot selectBestAtlasSpot(int phantomId, int phantomLevel, String archetype, String stageName, long now)
	{
		final List<PhantomInterludeAtlas.AtlasSpot> candidates = PhantomInterludeAtlas.getSpotsForLevelAndStage(phantomLevel, stageName);
		if (candidates.isEmpty())
		{
			return null;
		}
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		final int bracket = PhantomLearningEngine.levelBracket(phantomLevel);
		final long totalVisits = le.getTotalArchetypeVisits(archetype, bracket);
		PhantomInterludeAtlas.AtlasSpot best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (PhantomInterludeAtlas.AtlasSpot s : candidates)
		{
			double sc = scoreSpot(phantomId, phantomLevel, s.id(), s.minLevel(), s.maxLevel(), -1, now);
			if (PhantomConfig.LEARNING_ENABLED)
			{
				sc += le.computeSpotUcbScore(archetype, bracket, s.id(), totalVisits) * 0.25;
			}
			if (PhantomConfig.EPISODE_LEARNING_ENABLED)
			{
				sc += PhantomTacticEvolution.getInstance().scoreSpotOption(phantomId, archetype, bracket, "ANY", s.id(), null, now) * 0.22;
			}
			if ((archetype != null) && (archetype.equalsIgnoreCase(s.preferredArchetype()) || "ANY".equals(s.preferredArchetype())))
			{
				sc += 0.12;
			}
			if (sc > bestScore)
			{
				bestScore = sc;
				best = s;
			}
		}
		return best;
	}
	
	public void clear()
	{
		_spots.clear();
		_personalAvoid.clear();
	}
	
	public String stats()
	{
		final long now = System.currentTimeMillis();
		int hot = 0;
		for (SpotMetrics m : _spots.values())
		{
			if (m.decayedDanger(now) >= 0.5)
			{
				hot++;
			}
		}
		return "spotsIntel[tracked=" + _spots.size() + " hot=" + hot + " pkReports=" + pkReports.get() + " migrations=" + dangerMigrations.get() + "]";
	}
	
	public static PhantomSpotIntelligence getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomSpotIntelligence INSTANCE = new PhantomSpotIntelligence();
	}
}
