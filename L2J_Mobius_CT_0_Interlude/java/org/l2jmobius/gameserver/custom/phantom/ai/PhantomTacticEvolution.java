/*
 * Phantom players for L2J Mobius CT_0 Interlude (Stage 2: Episode Journal & Tactic Evolution).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;

/**
 * Online tactic and route evolution engine driven by {@link PhantomEpisodeJournal}.
 * <p>
 * Maintains multi-armed bandit statistics per {@code (classArchetype, levelBand, contextTag, dimension)}
 * across six decision dimensions:
 * <ul>
 * <li>{@link DecisionDimension#SPOT_CHOICE}: hunting spot selection</li>
 * <li>{@link DecisionDimension#ROUTE}: travel/farming route choice</li>
 * <li>{@link DecisionDimension#PULL_SIZE}: AoE train pull size</li>
 * <li>{@link DecisionDimension#ROTATION_PROFILE}: combat skill rotation profile</li>
 * <li>{@link DecisionDimension#RETREAT_THRESHOLD}: adaptive HP retreat threshold</li>
 * <li>{@link DecisionDimension#PARTY_VS_SOLO}: solo vs duo-buffer vs full-party preference</li>
 * </ul>
 * Uses UCB1 with decaying exploration and optional Thompson-style variance optimism, shared across peers
 * while preserving deterministic individual personality noise from {@link PhantomPersona} and
 * {@link PhantomPsychologyEngine}. Death causes feed TTL-decayed spot/mob/PK avoidance.
 */
public final class PhantomTacticEvolution
{
	public static final int MAX_ARMS = 8192;
	public static final int MAX_AVOIDANCES = 1024;
	public static final long PK_AVOID_TTL_MS = 35L * 60_000L;
	public static final long MOB_WIPE_AVOID_TTL_MS = 20L * 60_000L;
	public static final double MIN_EXPLORATION_FLOOR = 0.15;
	
	public static final List<String> DEFAULT_ROUTES = List.of("DIRECT", "VIA_WAYPOINTS", "TELEPORT_GK", "SAFE_DETOUR");
	public static final List<String> DEFAULT_ROTATION_PROFILES = List.of("BALANCED", "BURST", "CONSERVE_MP", "KITE_DEFENSIVE", "AOE_FOCUS");
	public static final List<String> DEFAULT_PULL_SIZES = List.of("3", "4", "5", "6", "7", "8");
	public static final List<String> DEFAULT_RETREAT_THRESHOLDS = List.of("18", "24", "30", "36");
	public static final List<String> DEFAULT_PARTY_MODES = List.of("SOLO", "DUO_BUFFER", "FULL_PARTY");
	
	public enum DecisionDimension
	{
		SPOT_CHOICE,
		ROUTE,
		PULL_SIZE,
		ROTATION_PROFILE,
		RETREAT_THRESHOLD,
		PARTY_VS_SOLO
	}
	
	/** Learned bandit arm for one candidate option. */
	public static final class BanditArm
	{
		private final String _armKey;
		private final String _archetype;
		private final int _levelBand;
		private final String _contextTag;
		private final DecisionDimension _dimension;
		private final String _optionKey;
		private long _pulls;
		private double _sumReward;
		private double _sumRewardSq;
		private long _deaths;
		private long _lastUpdatedMs;
		
		public BanditArm(String armKey, String archetype, int levelBand, String contextTag, DecisionDimension dimension, String optionKey)
		{
			_armKey = armKey;
			_archetype = archetype;
			_levelBand = levelBand;
			_contextTag = contextTag;
			_dimension = dimension;
			_optionKey = optionKey;
		}
		
		public synchronized void update(double reward, int deaths, long nowMs)
		{
			_pulls++;
			_sumReward += reward;
			_sumRewardSq += reward * reward;
			_deaths += Math.max(0, deaths);
			_lastUpdatedMs = nowMs;
		}
		
		public synchronized void restore(long pulls, double sumReward, double sumRewardSq, long deaths, long updatedAtMs)
		{
			_pulls = Math.max(0L, pulls);
			_sumReward = sumReward;
			_sumRewardSq = Math.max(0.0, sumRewardSq);
			_deaths = Math.max(0L, deaths);
			_lastUpdatedMs = updatedAtMs;
		}
		
		public String armKey()
		{
			return _armKey;
		}
		
		public String archetype()
		{
			return _archetype;
		}
		
		public int levelBand()
		{
			return _levelBand;
		}
		
		public String contextTag()
		{
			return _contextTag;
		}
		
		public DecisionDimension dimension()
		{
			return _dimension;
		}
		
		public String optionKey()
		{
			return _optionKey;
		}
		
		public synchronized long pulls()
		{
			return _pulls;
		}
		
		public synchronized double meanReward()
		{
			return _pulls > 0L ? (_sumReward / _pulls) : 0.0;
		}
		
		public synchronized double stdDev()
		{
			if (_pulls <= 1L)
			{
				return 0.5;
			}
			final double mean = _sumReward / _pulls;
			final double var = Math.max(0.01, (_sumRewardSq / _pulls) - (mean * mean));
			return Math.sqrt(var);
		}
		
		public synchronized long deaths()
		{
			return _deaths;
		}
		
		public synchronized double deathRate()
		{
			return _pulls > 0L ? ((double) _deaths / _pulls) : 0.0;
		}
		
		public synchronized long lastUpdatedMs()
		{
			return _lastUpdatedMs;
		}
	}
	
	/** TTL-decayed avoidance record triggered by PK deaths or mob wipes. */
	public static final class DeathAvoidance
	{
		private final String _targetKey;
		private final String _cause;
		private double _severity;
		private long _expiresAtMs;
		private long _updatedAtMs;
		
		public DeathAvoidance(String targetKey, String cause, double severity, long expiresAtMs, long updatedAtMs)
		{
			_targetKey = targetKey;
			_cause = cause;
			_severity = severity;
			_expiresAtMs = expiresAtMs;
			_updatedAtMs = updatedAtMs;
		}
		
		public synchronized void reinforce(double addSeverity, long newExpiresAtMs, long nowMs)
		{
			_severity = Math.min(3.0, effectiveSeverity(nowMs) + addSeverity);
			_expiresAtMs = Math.max(_expiresAtMs, newExpiresAtMs);
			_updatedAtMs = nowMs;
		}
		
		public synchronized double effectiveSeverity(long nowMs)
		{
			if (nowMs >= _expiresAtMs)
			{
				return 0.0;
			}
			final long totalWindow = Math.max(1L, _expiresAtMs - _updatedAtMs);
			final long remaining = Math.max(0L, _expiresAtMs - nowMs);
			final double factor = Math.min(1.0, (double) remaining / totalWindow);
			return _severity * factor;
		}
		
		public String targetKey()
		{
			return _targetKey;
		}
		
		public String cause()
		{
			return _cause;
		}
		
		public synchronized long expiresAtMs()
		{
			return _expiresAtMs;
		}
	}
	
	public record RankedOption(String dimension, String archetype, int levelBand, String optionKey, long pulls, double meanReward, double deathRate)
	{
	}
	
	/** Strong prior injected by an applied {@link PhantomImitationRecorder.ImitationProfile}, decaying as own episodes accumulate. */
	public record ImitationPrior(String archetype, int levelBand, DecisionDimension dimension, String optionKey, double priorReward, double priorWeight, String profileId, int version)
	{
	}
	
	private final Map<String, BanditArm> _arms = new ConcurrentHashMap<>();
	/** Key: "archetype|levelBand|dimension" -> active imitation prior. */
	private final Map<String, ImitationPrior> _imitationPriors = new ConcurrentHashMap<>();
	/** Key: "phantomId:spot:<spotKey>", "SHARED:spot:<spotKey>", or "SHARED:mob:<mobId>". */
	private final Map<String, DeathAvoidance> _avoidances = new ConcurrentHashMap<>();
	/** Last selected rotation profile per phantomId so episodes know which profile was active. */
	private final Map<Integer, String> _activeRotation = new ConcurrentHashMap<>();
	/** Last selected route per phantomId. */
	private final Map<Integer, String> _activeRoute = new ConcurrentHashMap<>();
	
	public final AtomicLong decisionsMade = new AtomicLong();
	public final AtomicLong episodesObserved = new AtomicLong();
	public final AtomicLong avoidanceHits = new AtomicLong();
	
	private PhantomTacticEvolution()
	{
	}
	
	/**
	 * Computes a normalized scalar reward combining EXP/hour, adena/hour, and death penalty.
	 * Bounded in {@code [-1.50 .. +2.00]}. Purely evaluative; never grants or alters game values.
	 */
	public static double computeReward(int level, PhantomEpisodeJournal.EpisodeOutcome outcome)
	{
		if (outcome == null)
		{
			return 0.0;
		}
		final int lvl = Math.max(1, level);
		// Baseline expected x1 Interlude EXP/h and adena/h scaling smoothly by level.
		final double expBaseline = 12_000.0 + (lvl * lvl * 420.0);
		final double adenaBaseline = 4_000.0 + (lvl * lvl * 85.0);
		
		final double expTerm = Math.min(1.4, outcome.expPerHour() / expBaseline);
		final double adenaTerm = Math.max(-0.4, Math.min(0.6, outcome.adenaPerHour() / adenaBaseline));
		final double deathPenalty = outcome.deaths() * 0.85;
		final double consumableCostPenalty = Math.min(0.18, (outcome.potionsSpent() * 0.004) + (outcome.shotsSpent() * 0.00015));
		final double successBonus = outcome.success() ? 0.12 : -0.18;
		
		final double raw = (expTerm * 0.72) + (adenaTerm * 0.28) + successBonus - deathPenalty - consumableCostPenalty;
		return Math.max(-1.50, Math.min(2.00, raw));
	}
	
	/**
	 * Computes the effective exploration coefficient, decaying smoothly as observations accumulate.
	 */
	public static double decayedExploration(double baseExplore, long totalPulls)
	{
		final double base = Math.max(MIN_EXPLORATION_FLOOR, baseExplore);
		final double decayed = base / (1.0 + (0.06 * Math.sqrt(Math.max(0L, totalPulls))));
		return Math.max(MIN_EXPLORATION_FLOOR, decayed);
	}
	
	/** Computes the effective imitation prior weight after exponential decay as phantoms accumulate their own episodes. */
	public static double effectivePriorWeight(double baseWeight, long ownEpisodes, int halfLifeEpisodes)
	{
		if (baseWeight <= 0.0)
		{
			return 0.0;
		}
		final int hl = Math.max(1, halfLifeEpisodes);
		return baseWeight * Math.pow(0.5, Math.max(0L, ownEpisodes) / (double) hl);
	}
	
	public void setImitationPrior(String archetype, int levelBand, DecisionDimension dimension, String optionKey, double priorReward, double priorWeight, String profileId, int version)
	{
		if ((archetype == null) || (dimension == null) || (optionKey == null) || optionKey.isBlank())
		{
			return;
		}
		final String arch = archetype.toUpperCase(Locale.ROOT);
		final String key = priorKey(arch, Math.max(1, levelBand), dimension);
		_imitationPriors.put(key, new ImitationPrior(arch, Math.max(1, levelBand), dimension, optionKey, priorReward, Math.max(0.0, priorWeight), profileId == null ? "" : profileId, version));
	}
	
	public ImitationPrior getImitationPrior(String archetype, int levelBand, DecisionDimension dimension)
	{
		if ((archetype == null) || (dimension == null))
		{
			return null;
		}
		return _imitationPriors.get(priorKey(archetype.toUpperCase(Locale.ROOT), Math.max(1, levelBand), dimension));
	}
	
	public void clearImitationPriorsForProfile(String profileId)
	{
		if (profileId == null)
		{
			return;
		}
		_imitationPriors.entrySet().removeIf(e -> profileId.equals(e.getValue().profileId()));
	}
	
	public int imitationPriorCount()
	{
		return _imitationPriors.size();
	}
	
	private static String priorKey(String archetype, int levelBand, DecisionDimension dimension)
	{
		return archetype + "|" + levelBand + "|" + dimension.name();
	}
	
	/** Restores bandit arms from persisted {@link PhantomEpisodeJournal.EpisodeAggregate} snapshots. */
	public void restoreFromAggregates(Collection<PhantomEpisodeJournal.EpisodeAggregate> aggregates)
	{
		if (aggregates == null)
		{
			return;
		}
		for (PhantomEpisodeJournal.EpisodeAggregate agg : aggregates)
		{
			if (agg == null)
			{
				continue;
			}
			DecisionDimension dim;
			try
			{
				dim = DecisionDimension.valueOf(agg.dimension());
			}
			catch (Exception ignored)
			{
				continue;
			}
			final String key = armKey(agg.archetype(), agg.levelBand(), agg.contextTag(), dim, agg.optionKey());
			final BanditArm arm = _arms.computeIfAbsent(key, k -> new BanditArm(k, agg.archetype(), agg.levelBand(), agg.contextTag(), dim, agg.optionKey()));
			arm.restore(agg.episodes(), agg.sumReward(), agg.sumRewardSq(), agg.totalDeaths(), agg.updatedAtMs());
		}
	}
	
	/** Observes a completed episode, updating bandit arms and death-cause avoidance. */
	public void observeEpisode(PhantomEpisodeJournal.Episode ep)
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED || (ep == null))
		{
			return;
		}
		episodesObserved.incrementAndGet();
		final PhantomEpisodeJournal.EpisodeContext c = ep.context();
		final PhantomEpisodeJournal.EpisodeOutcome o = ep.outcome();
		final String ctxTag = c.contextTag();
		final long nowMs = ep.recordedAtMs();
		final double r = ep.reward();
		
		if (!c.spotKey().isEmpty())
		{
			updateArm(c.archetype(), c.levelBand(), ctxTag, DecisionDimension.SPOT_CHOICE, c.spotKey(), r, o.deaths(), nowMs);
			// Also maintain a wildcard contextTag ("ANY") for cross-context peer learning fallback.
			updateArm(c.archetype(), c.levelBand(), "ANY", DecisionDimension.SPOT_CHOICE, c.spotKey(), r, o.deaths(), nowMs);
		}
		if (!c.routeKey().isEmpty())
		{
			updateArm(c.archetype(), c.levelBand(), ctxTag, DecisionDimension.ROUTE, c.routeKey(), r, o.deaths(), nowMs);
			updateArm(c.archetype(), c.levelBand(), "ANY", DecisionDimension.ROUTE, c.routeKey(), r, o.deaths(), nowMs);
		}
		if (!c.tacticProfile().isEmpty())
		{
			updateArm(c.archetype(), c.levelBand(), ctxTag, DecisionDimension.ROTATION_PROFILE, c.tacticProfile(), r, o.deaths(), nowMs);
			updateArm(c.archetype(), c.levelBand(), "ANY", DecisionDimension.ROTATION_PROFILE, c.tacticProfile(), r, o.deaths(), nowMs);
		}
		final String partyMode = c.partySize() >= 4 ? "FULL_PARTY" : (c.partySize() > 1 ? "DUO_BUFFER" : "SOLO");
		updateArm(c.archetype(), c.levelBand(), "ANY", DecisionDimension.PARTY_VS_SOLO, partyMode, r, o.deaths(), nowMs);
		
		// Death-cause avoidance.
		if ((o.deaths() > 0) || (ep.type() == PhantomEpisodeJournal.EpisodeType.DEATH))
		{
			recordDeathAvoidance(ep.phantomId(), c.spotKey(), o.causeOfDeath(), c.mobIds(), nowMs);
		}
	}
	
	/** Explicitly records an outcome for a specific decision dimension (e.g. PULL_SIZE or RETREAT_THRESHOLD). */
	public void observeDecision(String archetype, int levelBand, String contextTag, DecisionDimension dimension, String optionKey, double reward, int deaths, long nowMs)
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED || (dimension == null) || (optionKey == null) || optionKey.isBlank())
		{
			return;
		}
		final String arch = (archetype == null || archetype.isBlank()) ? "MELEE" : archetype;
		final String ctx = (contextTag == null || contextTag.isBlank()) ? "ANY" : contextTag;
		updateArm(arch, Math.max(1, levelBand), ctx, dimension, optionKey, reward, deaths, nowMs);
		if (!"ANY".equals(ctx))
		{
			updateArm(arch, Math.max(1, levelBand), "ANY", dimension, optionKey, reward, deaths, nowMs);
		}
	}
	
	private void updateArm(String archetype, int levelBand, String contextTag, DecisionDimension dimension, String optionKey, double reward, int deaths, long nowMs)
	{
		final String key = armKey(archetype, levelBand, contextTag, dimension, optionKey);
		if (!_arms.containsKey(key) && (_arms.size() >= MAX_ARMS))
		{
			evictOldestArm();
		}
		_arms.computeIfAbsent(key, k -> new BanditArm(k, archetype, levelBand, contextTag, dimension, optionKey)).update(reward, deaths, nowMs);
	}
	
	private void evictOldestArm()
	{
		String oldest = null;
		long oldestTs = Long.MAX_VALUE;
		for (Map.Entry<String, BanditArm> e : _arms.entrySet())
		{
			final long ts = e.getValue().lastUpdatedMs();
			if (ts < oldestTs)
			{
				oldestTs = ts;
				oldest = e.getKey();
			}
		}
		if (oldest != null)
		{
			_arms.remove(oldest);
		}
	}
	
	/**
	 * Selects the best option from {@code candidates} using decaying-exploration UCB1 + peer aggregates +
	 * individual personality noise + death-cause avoidance.
	 */
	public String selectOption(int phantomId, String archetype, int levelBand, String contextTag, DecisionDimension dimension, List<String> candidates, PhantomPersona persona, long nowMs)
	{
		if ((candidates == null) || candidates.isEmpty())
		{
			return null;
		}
		if (candidates.size() == 1)
		{
			return candidates.get(0);
		}
		decisionsMade.incrementAndGet();
		
		final String arch = (archetype == null || archetype.isBlank()) ? "MELEE" : archetype;
		final String ctx = (contextTag == null || contextTag.isBlank()) ? "ANY" : contextTag;
		long totalPulls = 0L;
		for (String opt : candidates)
		{
			final BanditArm arm = findArm(arch, levelBand, ctx, dimension, opt);
			if (arm != null)
			{
				totalPulls += arm.pulls();
			}
		}
		final double exploreC = decayedExploration(PhantomConfig.EPISODE_EXPLORATION_RATE, totalPulls);
		final double logTotal = Math.log(Math.max(2L, totalPulls + 1L));
		
		String best = candidates.get(0);
		double bestScore = Double.NEGATIVE_INFINITY;
		for (String opt : candidates)
		{
			final double score = scoreOption(phantomId, arch, levelBand, ctx, dimension, opt, exploreC, logTotal, persona, nowMs);
			if (score > bestScore)
			{
				bestScore = score;
				best = opt;
			}
		}
		return best;
	}
	
	/** Scores a single candidate option (also used by {@link PhantomSpotIntelligence} to blend with spot heatmap). */
	public double scoreSpotOption(int phantomId, String archetype, int levelBand, String contextTag, String spotKey, PhantomPersona persona, long nowMs)
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED || (spotKey == null) || spotKey.isBlank())
		{
			return 0.0;
		}
		final String arch = (archetype == null || archetype.isBlank()) ? "MELEE" : archetype;
		final String ctx = (contextTag == null || contextTag.isBlank()) ? "ANY" : contextTag;
		final BanditArm arm = findArm(arch, levelBand, ctx, DecisionDimension.SPOT_CHOICE, spotKey);
		final long totalPulls = Math.max(1L, countDimensionPulls(arch, levelBand, DecisionDimension.SPOT_CHOICE));
		final double exploreC = decayedExploration(PhantomConfig.EPISODE_EXPLORATION_RATE, totalPulls);
		final double logTotal = Math.log(Math.max(2L, totalPulls + 1L));
		
		double score = 0.0;
		if ((arm != null) && (arm.pulls() > 0L))
		{
			final double ucbBonus = exploreC * Math.sqrt(logTotal / arm.pulls()) * 0.25;
			score = arm.meanReward() + ucbBonus;
		}
		else
		{
			// Mild optimism for unvisited spots so phantoms explore new spots early, decaying over time.
			score = 0.20 * (exploreC / Math.max(0.2, PhantomConfig.EPISODE_EXPLORATION_RATE));
		}
		score += computePersonalityNoise(phantomId, DecisionDimension.SPOT_CHOICE, spotKey, persona);
		score -= getSpotAvoidancePenalty(phantomId, spotKey, nowMs);
		return score;
	}
	
	private double scoreOption(int phantomId, String arch, int levelBand, String ctx, DecisionDimension dimension, String optionKey, double exploreC, double logTotal, PhantomPersona persona, long nowMs)
	{
		final BanditArm arm = findArm(arch, levelBand, ctx, dimension, optionKey);
		final ImitationPrior prior = PhantomConfig.IMITATION_LEARNING_ENABLED ? getImitationPrior(arch, levelBand, dimension) : null;
		final boolean priorMatches = (prior != null) && prior.optionKey().equals(optionKey);
		final long dimPulls = priorMatches ? countDimensionPulls(arch, levelBand, dimension) : 0L;
		final double decayedW = priorMatches ? effectivePriorWeight(prior.priorWeight(), dimPulls, PhantomConfig.IMITATION_DECAY_HALF_LIFE_EPISODES) : 0.0;
		double base;
		if ((arm == null) || (arm.pulls() == 0L))
		{
			if (decayedW > 0.05)
			{
				// Strong prior from owner's applied ImitationProfile, boosted proportionally to decayed weight.
				base = prior.priorReward() + (0.35 * exploreC) + Math.min(0.65, decayedW * 0.05);
			}
			else
			{
				// Unexplored option receives optimism proportional to current exploration rate.
				base = 0.55 * exploreC;
			}
		}
		else
		{
			final double effPulls = arm.pulls() + decayedW;
			final double priorContrib = ((prior != null) && (decayedW > 0.0)) ? (decayedW * prior.priorReward()) : 0.0;
			final double blendedMean = ((arm.pulls() * arm.meanReward()) + priorContrib) / Math.max(1.0, effPulls);
			final double ucb = exploreC * Math.sqrt(logTotal / Math.max(1.0, effPulls));
			// Incorporate variance-aware Thompson-like optimism scaled down with pulls.
			final double varianceBonus = (arm.stdDev() / Math.sqrt(effPulls + 1.0)) * 0.25;
			base = blendedMean + ucb + varianceBonus;
		}
		base += computePersonalityNoise(phantomId, dimension, optionKey, persona);
		if (dimension == DecisionDimension.SPOT_CHOICE)
		{
			base -= getSpotAvoidancePenalty(phantomId, optionKey, nowMs);
		}
		return base;
	}
	
	/**
	 * Deterministic per-phantom personality noise respecting {@link PhantomPersona} and {@link PhantomPsychologyEngine}.
	 * Bounded to {@code [-0.14 .. +0.14]} so strong reward differences always win while peers retain individuality.
	 */
	public static double computePersonalityNoise(int phantomId, DecisionDimension dimension, String optionKey, PhantomPersona persona)
	{
		double bias = 0.0;
		if (persona != null)
		{
			if (dimension == DecisionDimension.ROTATION_PROFILE)
			{
				if ("BURST".equals(optionKey) && (persona.pvpStyle() == PhantomPersona.PvpStyle.FIGHT_BACK))
				{
					bias += 0.06;
				}
				else if ("KITE_DEFENSIVE".equals(optionKey) && ((persona.pvpStyle() == PhantomPersona.PvpStyle.KITE_AND_FIGHT) || (persona.pvpStyle() == PhantomPersona.PvpStyle.RETREAT_SOE)))
				{
					bias += 0.06;
				}
			}
			else if (dimension == DecisionDimension.RETREAT_THRESHOLD)
			{
				if (("30".equals(optionKey) || "36".equals(optionKey)) && (persona.pvpStyle() == PhantomPersona.PvpStyle.RETREAT_SOE))
				{
					bias += 0.05;
				}
				else if ("18".equals(optionKey) && (persona.pvpStyle() == PhantomPersona.PvpStyle.FIGHT_BACK))
				{
					bias += 0.04;
				}
			}
		}
		if (PhantomConfig.PSYCHOLOGY_ENABLED && (phantomId > 0))
		{
			final PhantomPsychologyEngine.PsychologyState psych = PhantomPsychologyEngine.getInstance().get(phantomId);
			if (psych != null)
			{
				if (dimension == DecisionDimension.PULL_SIZE)
				{
					final int size = parseIntOr(optionKey, 5);
					final double riskPref = (psych.getTraits().riskAppetite() - psych.getTraits().caution()) * 0.03;
					bias += (size >= 6 ? riskPref : -riskPref);
				}
				else if (dimension == DecisionDimension.PARTY_VS_SOLO)
				{
					final double social = (psych.getTraits().patience() - 0.5) * 0.06;
					bias += ("FULL_PARTY".equals(optionKey) ? social : 0.0);
				}
			}
		}
		// Small deterministic per-(phantomId, optionKey) hash jitter in [-0.05 .. +0.05].
		final int h = (phantomId * 31) ^ (dimension.ordinal() * 131) ^ (optionKey == null ? 0 : optionKey.hashCode());
		final double jitter = (((h & 0x7FFFFFFF) % 1001) / 1000.0 - 0.5) * 0.10;
		return Math.max(-0.14, Math.min(0.14, bias + jitter));
	}
	
	/** Convenience helper: chooses a route option and remembers it for the phantom's next episode. */
	public String chooseRoute(int phantomId, String archetype, int level, String contextTag, List<String> routes, PhantomPersona persona, long nowMs)
	{
		final List<String> opts = (routes == null || routes.isEmpty()) ? DEFAULT_ROUTES : routes;
		final String chosen = selectOption(phantomId, archetype, PhantomLearningEngine.levelBracket(level), contextTag, DecisionDimension.ROUTE, opts, persona, nowMs);
		if ((phantomId > 0) && (chosen != null))
		{
			_activeRoute.put(phantomId, chosen);
		}
		return chosen == null ? "DIRECT" : chosen;
	}
	
	public String getActiveRoute(int phantomId)
	{
		return _activeRoute.getOrDefault(phantomId, "DIRECT");
	}
	
	/** Convenience helper: chooses a combat rotation profile and remembers it for the phantom. */
	public String chooseRotationProfile(int phantomId, String archetype, int level, String contextTag, PhantomPersona persona, long nowMs)
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			return "BALANCED";
		}
		final String chosen = selectOption(phantomId, archetype, PhantomLearningEngine.levelBracket(level), contextTag, DecisionDimension.ROTATION_PROFILE, DEFAULT_ROTATION_PROFILES, persona, nowMs);
		if ((phantomId > 0) && (chosen != null))
		{
			_activeRotation.put(phantomId, chosen);
		}
		return chosen == null ? "BALANCED" : chosen;
	}
	
	public String getActiveRotationProfile(int phantomId)
	{
		return _activeRotation.getOrDefault(phantomId, "BALANCED");
	}
	
	/**
	 * Priority delta for {@code PhantomCombatEngine} based on the active learned rotation profile.
	 * Purely reorders combat rule choices; never changes stats, damage, or cooldowns.
	 */
	public static int rotationProfilePriorityDelta(String profile, String ruleName, double mpPercent)
	{
		if ((profile == null) || "BALANCED".equals(profile) || (ruleName == null))
		{
			return 0;
		}
		final String r = ruleName.toLowerCase(Locale.ROOT);
		return switch (profile)
		{
			case "BURST" -> (r.contains("burst") || r.contains("blow") || r.contains("nuke") || r.contains("shot") || r.contains("frenzy") || r.contains("zealot") || r.contains("triple") || r.contains("sonic")) ? 8 : 0;
			case "CONSERVE_MP" -> (mpPercent < 55.0) ? ((r.contains("nuke") || r.contains("aoe") || r.contains("drain") || r.contains("spam")) ? -10 : (r.contains("basic") || r.contains("auto") || r.contains("recharge") ? 6 : 0)) : 0;
			case "KITE_DEFENSIVE" -> (r.contains("heal") || r.contains("ud") || r.contains("shield") || r.contains("kite") || r.contains("root") || r.contains("sleep") || r.contains("stun") || r.contains("pot")) ? 9 : 0;
			case "AOE_FOCUS" -> (r.contains("aoe") || r.contains("sweep") || r.contains("whirlwind") || r.contains("provoke") || r.contains("pole") || r.contains("train")) ? 10 : 0;
			default -> 0;
		};
	}
	
	/** Convenience helper: chooses a train pull size in [minSize .. maxSize]. */
	public int choosePullSize(int phantomId, String archetype, int level, String contextTag, int minSize, int maxSize, PhantomPersona persona, long nowMs)
	{
		final int lo = Math.max(2, minSize);
		final int hi = Math.max(lo, maxSize);
		final List<String> opts = new ArrayList<>();
		for (int s = lo; s <= hi; s++)
		{
			opts.add(String.valueOf(s));
		}
		final String chosen = selectOption(phantomId, archetype, PhantomLearningEngine.levelBracket(level), contextTag, DecisionDimension.PULL_SIZE, opts, persona, nowMs);
		return Math.max(lo, Math.min(hi, parseIntOr(chosen, Math.min(5, hi))));
	}
	
	/** Convenience helper: chooses a retreat HP ratio (0.18 .. 0.36). */
	public double chooseRetreatThresholdRatio(int phantomId, String archetype, int level, String contextTag, PhantomPersona persona, long nowMs)
	{
		final String chosen = selectOption(phantomId, archetype, PhantomLearningEngine.levelBracket(level), contextTag, DecisionDimension.RETREAT_THRESHOLD, DEFAULT_RETREAT_THRESHOLDS, persona, nowMs);
		final int pct = Math.max(18, Math.min(40, parseIntOr(chosen, 24)));
		return pct / 100.0;
	}
	
	/** Convenience helper: chooses SOLO / DUO_BUFFER / FULL_PARTY. */
	public String choosePartyMode(int phantomId, String archetype, int level, String contextTag, PhantomPersona persona, long nowMs)
	{
		final String chosen = selectOption(phantomId, archetype, PhantomLearningEngine.levelBracket(level), contextTag, DecisionDimension.PARTY_VS_SOLO, DEFAULT_PARTY_MODES, persona, nowMs);
		return chosen == null ? "DUO_BUFFER" : chosen;
	}
	
	/** Records death-cause avoidance for PK spots and wipe mobs. */
	public void recordDeathAvoidance(int phantomId, String spotKey, String causeOfDeath, String mobIds, long nowMs)
	{
		final String cause = causeOfDeath == null ? "" : causeOfDeath.trim();
		final boolean isPk = cause.startsWith("PK:") || cause.startsWith("PLAYER:");
		if ((spotKey != null) && !spotKey.isBlank())
		{
			final long ttl = isPk ? PK_AVOID_TTL_MS : MOB_WIPE_AVOID_TTL_MS;
			final double personalSeverity = isPk ? 1.4 : 0.75;
			final double sharedSeverity = isPk ? 0.55 : 0.25;
			if (phantomId > 0)
			{
				putAvoidance(phantomId + ":spot:" + spotKey, cause.isEmpty() ? "DEATH" : cause, personalSeverity, nowMs + ttl, nowMs);
			}
			putAvoidance("SHARED:spot:" + spotKey, cause.isEmpty() ? "DEATH" : cause, sharedSeverity, nowMs + ttl, nowMs);
		}
		// Record mob-id avoidance if a mob killed us.
		if (cause.startsWith("MOB:"))
		{
			for (String tok : cause.substring(4).split("[,;\s]+"))
			{
				if (!tok.isBlank())
				{
					putAvoidance("SHARED:mob:" + tok.trim(), cause, 0.80, nowMs + MOB_WIPE_AVOID_TTL_MS, nowMs);
				}
			}
		}
		else if (!isPk && (mobIds != null) && !mobIds.isBlank())
		{
			for (String tok : mobIds.split("[,;\s]+"))
			{
				if (!tok.isBlank())
				{
					putAvoidance("SHARED:mob:" + tok.trim(), "WIPE_MOB", 0.45, nowMs + MOB_WIPE_AVOID_TTL_MS, nowMs);
				}
			}
		}
	}
	
	private void putAvoidance(String key, String cause, double severity, long expiresAtMs, long nowMs)
	{
		if (!_avoidances.containsKey(key) && (_avoidances.size() >= MAX_AVOIDANCES))
		{
			pruneExpiredAvoidances(nowMs);
		}
		if (!_avoidances.containsKey(key) && (_avoidances.size() >= MAX_AVOIDANCES))
		{
			return;
		}
		_avoidances.compute(key, (k, existing) ->
		{
			if (existing == null)
			{
				return new DeathAvoidance(k, cause, severity, expiresAtMs, nowMs);
			}
			existing.reinforce(severity, expiresAtMs, nowMs);
			return existing;
		});
	}
	
	public double getSpotAvoidancePenalty(int phantomId, String spotKey, long nowMs)
	{
		if ((spotKey == null) || spotKey.isBlank())
		{
			return 0.0;
		}
		double penalty = 0.0;
		if (phantomId > 0)
		{
			final DeathAvoidance personal = _avoidances.get(phantomId + ":spot:" + spotKey);
			if (personal != null)
			{
				final double s = personal.effectiveSeverity(nowMs);
				if (s > 0.0)
				{
					penalty += s;
				}
				else
				{
					_avoidances.remove(phantomId + ":spot:" + spotKey);
				}
			}
		}
		final DeathAvoidance shared = _avoidances.get("SHARED:spot:" + spotKey);
		if (shared != null)
		{
			final double s = shared.effectiveSeverity(nowMs);
			if (s > 0.0)
			{
				penalty += s;
			}
			else
			{
				_avoidances.remove("SHARED:spot:" + spotKey);
			}
		}
		if (penalty > 0.0)
		{
			avoidanceHits.incrementAndGet();
		}
		return Math.min(2.5, penalty);
	}
	
	public double getMobAvoidancePenalty(int mobNpcId, long nowMs)
	{
		if (mobNpcId <= 0)
		{
			return 0.0;
		}
		final String key = "SHARED:mob:" + mobNpcId;
		final DeathAvoidance av = _avoidances.get(key);
		if (av == null)
		{
			return 0.0;
		}
		final double s = av.effectiveSeverity(nowMs);
		if (s <= 0.0)
		{
			_avoidances.remove(key);
			return 0.0;
		}
		avoidanceHits.incrementAndGet();
		return s;
	}
	
	public boolean isAvoidingMob(int mobNpcId, long nowMs)
	{
		return getMobAvoidancePenalty(mobNpcId, nowMs) >= 0.40;
	}
	
	public int activeAvoidanceCount(long nowMs)
	{
		pruneExpiredAvoidances(nowMs);
		return _avoidances.size();
	}
	
	private void pruneExpiredAvoidances(long nowMs)
	{
		_avoidances.entrySet().removeIf(e -> e.getValue().effectiveSeverity(nowMs) <= 0.0);
	}
	
	public List<RankedOption> topOptions(DecisionDimension dimension, int limit)
	{
		final List<RankedOption> list = new ArrayList<>();
		for (BanditArm arm : _arms.values())
		{
			if (((dimension == null) || (arm.dimension() == dimension)) && "ANY".equals(arm.contextTag()) && (arm.pulls() > 0L))
			{
				list.add(new RankedOption(arm.dimension().name(), arm.archetype(), arm.levelBand(), arm.optionKey(), arm.pulls(), arm.meanReward(), arm.deathRate()));
			}
		}
		list.sort(Comparator.comparingDouble(RankedOption::meanReward).reversed());
		return list.size() <= limit ? list : list.subList(0, limit);
	}
	
	public int armCount()
	{
		return _arms.size();
	}
	
	public void forgetPhantom(int phantomId)
	{
		_activeRotation.remove(phantomId);
		_activeRoute.remove(phantomId);
	}
	
	public void clear()
	{
		_arms.clear();
		_imitationPriors.clear();
		_avoidances.clear();
		_activeRotation.clear();
		_activeRoute.clear();
		decisionsMade.set(0L);
		episodesObserved.set(0L);
		avoidanceHits.set(0L);
	}
	
	public String stats()
	{
		return "tactics[arms=" + _arms.size() + " decisions=" + decisionsMade.get() + " obs=" + episodesObserved.get() + " avoid=" + _avoidances.size() + " avoidHits=" + avoidanceHits.get() + "]";
	}
	
	private BanditArm findArm(String archetype, int levelBand, String contextTag, DecisionDimension dimension, String optionKey)
	{
		final BanditArm exact = _arms.get(armKey(archetype, levelBand, contextTag, dimension, optionKey));
		if ((exact != null) && (exact.pulls() >= 3L))
		{
			return exact;
		}
		final BanditArm fallback = _arms.get(armKey(archetype, levelBand, "ANY", dimension, optionKey));
		return fallback != null ? fallback : exact;
	}
	
	private long countDimensionPulls(String archetype, int levelBand, DecisionDimension dimension)
	{
		long total = 0L;
		for (BanditArm arm : _arms.values())
		{
			if ((arm.dimension() == dimension) && (arm.levelBand() == levelBand) && archetype.equals(arm.archetype()) && "ANY".equals(arm.contextTag()))
			{
				total += arm.pulls();
			}
		}
		return total;
	}
	
	public static String armKey(String archetype, int levelBand, String contextTag, DecisionDimension dimension, String optionKey)
	{
		return archetype + "|" + levelBand + "|" + contextTag + "|" + dimension.name() + "|" + optionKey;
	}
	
	private static int parseIntOr(String s, int fallback)
	{
		if (s == null)
		{
			return fallback;
		}
		try
		{
			return Integer.parseInt(s.trim());
		}
		catch (NumberFormatException e)
		{
			return fallback;
		}
	}
	
	public static PhantomTacticEvolution getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomTacticEvolution INSTANCE = new PhantomTacticEvolution();
	}
}
