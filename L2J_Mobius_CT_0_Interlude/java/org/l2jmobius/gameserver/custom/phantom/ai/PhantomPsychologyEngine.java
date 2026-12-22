/*
 * Copyright (c) 2013 L2jMobius
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;

/**
 * Phase 12: Phantom Psychology, Attention, Fatigue, Individual Traits &amp; Emotional State Engine.
 * <p>
 * Replaces artificial random coin-flip mistakes (which compound catastrophically across repeated checks)
 * with a deterministic, event-driven cognitive model:
 * <ul>
 * <li><b>Stable per-phantom personality traits</b> seeded deterministically from character identity:
 * {@code patience}, {@code greed}, {@code caution}, {@code riskAppetite}, {@code baselineConfidence},
 * and {@link SetbackCopingStyle}.</li>
 * <li><b>Dynamic cognitive &amp; emotional state</b> updated smoothly from real gameplay events and time:
 * {@code fatigue}, {@code focus}, {@code confidence}, {@link EmotionalState}, and recent streak counters.</li>
 * <li><b>Hard survival safety invariant:</b> critical survival heals and emergency saves are NEVER skipped
 * or delayed by fatigue/attention load.</li>
 * </ul>
 */
public final class PhantomPsychologyEngine
{
	public static final int MAX_TRACKED_PHANTOMS = 4096;
	
	/** Current emotional state derived deterministically from dynamic state and recent events. */
	public enum EmotionalState
	{
		CALM,
		FOCUSED,
		EUPHORIC,
		TENSE,
		FRUSTRATED,
		TIRED
	}
	
	/**
	 * How an individual phantom (especially a Destroyer/Warlord train farmer) responds to repeated setbacks
	 * (2+ deaths or aborted trains):
	 * <ul>
	 * <li>{@link #REDUCE_PULL} &mdash; shrinks target pull size.</li>
	 * <li>{@link #SWITCH_SPOT} &mdash; rotates to a different hunting room/spot.</li>
	 * <li>{@link #SEEK_HEALER} &mdash; prioritizes recruiting an additional healer via LFP.</li>
	 * </ul>
	 */
	public enum SetbackCopingStyle
	{
		REDUCE_PULL,
		SWITCH_SPOT,
		SEEK_HEALER
	}
	
	/** Activity mode fed into each psychology tick to drive fatigue accumulation vs recovery. */
	public enum ActivityMode
	{
		COMBAT_GRIND,
		TRAIN_FARM,
		REST_SIT,
		TOWN_REST,
		SHOP_IDLE
	}
	
	/** Immutable per-phantom personality traits (all continuous traits clamped to [0.10, 0.90]). */
	public record PsychologyTraits(double patience, double greed, double caution, double riskAppetite, double baselineConfidence, SetbackCopingStyle copingStyle)
	{
		public PsychologyTraits
		{
			patience = clamp(patience, 0.05, 0.95);
			greed = clamp(greed, 0.05, 0.95);
			caution = clamp(caution, 0.05, 0.95);
			riskAppetite = clamp(riskAppetite, 0.05, 0.95);
			baselineConfidence = clamp(baselineConfidence, 0.15, 0.85);
			if (copingStyle == null)
			{
				copingStyle = SetbackCopingStyle.REDUCE_PULL;
			}
		}
	}
	
	/** Concrete reaction to repeated train setbacks for a specific phantom. */
	public record SetbackDecision(SetbackCopingStyle action, int pullSizeDelta, boolean shouldSwitchSpot, boolean shouldSeekHealer, String reason)
	{
	}
	
	/** Immutable snapshot for persistence, telemetry, and inspection. */
	public record StateSnapshot(int phantomId, String characterName, PsychologyTraits traits, double fatigue, double focus, double confidence, EmotionalState mood, int recentDeaths, int recentTrainSetbacks, int recentKills, int recentKsEvents, int recentBigDrops, double activeSessionMinutes, long lastUpdatedMs)
	{
	}
	
	/** Mutable thread-safe dynamic state for a single phantom. */
	public static final class PsychologyState
	{
		private final int _phantomId;
		private final String _characterName;
		private final PsychologyTraits _traits;
		
		private double _fatigue;
		private double _focus;
		private double _confidence;
		private EmotionalState _mood;
		
		private int _recentDeaths;
		private int _recentTrainSetbacks;
		private int _recentKills;
		private int _recentKsEvents;
		private int _recentBigDrops;
		private double _activeSessionMinutes;
		private long _lastTickMs;
		private long _lastUpdatedMs;
		
		public PsychologyState(int phantomId, String characterName, PsychologyTraits traits, long nowMs)
		{
			_phantomId = phantomId;
			_characterName = (characterName != null) ? characterName : ("Phantom#" + phantomId);
			_traits = (traits != null) ? traits : deriveTraits(_characterName + ":" + phantomId);
			_fatigue = 0.0;
			_focus = 0.94;
			_confidence = _traits.baselineConfidence();
			_mood = EmotionalState.CALM;
			_lastTickMs = nowMs;
			_lastUpdatedMs = nowMs;
		}
		
		public int getPhantomId()
		{
			return _phantomId;
		}
		
		public String getCharacterName()
		{
			return _characterName;
		}
		
		public PsychologyTraits getTraits()
		{
			return _traits;
		}
		
		public synchronized double getFatigue()
		{
			return _fatigue;
		}
		
		public synchronized double getFocus()
		{
			return _focus;
		}
		
		public synchronized double getConfidence()
		{
			return _confidence;
		}
		
		public synchronized EmotionalState getMood()
		{
			return _mood;
		}
		
		public synchronized int getRecentDeaths()
		{
			return _recentDeaths;
		}
		
		public synchronized int getRecentTrainSetbacks()
		{
			return _recentTrainSetbacks;
		}
		
		public synchronized int getRecentKills()
		{
			return _recentKills;
		}
		
		public synchronized int getRecentKsEvents()
		{
			return _recentKsEvents;
		}
		
		public synchronized int getRecentBigDrops()
		{
			return _recentBigDrops;
		}
		
		public synchronized double getActiveSessionMinutes()
		{
			return _activeSessionMinutes;
		}
		
		public synchronized long getLastUpdatedMs()
		{
			return _lastUpdatedMs;
		}
		
		synchronized void applyTick(ActivityMode mode, int nearbyMobs, int nearbyAllies, boolean inPvp, long nowMs, double fatigueRateMult)
		{
			if (_lastTickMs <= 0)
			{
				_lastTickMs = nowMs;
			}
			final long deltaMs = Math.max(0L, Math.min(600_000L, nowMs - _lastTickMs));
			_lastTickMs = nowMs;
			final double deltaMin = deltaMs / 60_000.0;
			final double rateMult = Math.max(0.1, Math.min(5.0, fatigueRateMult));
			
			switch (mode)
			{
				case COMBAT_GRIND ->
				{
					// Active solo/party grind slowly builds fatigue (~0.012/min, less for patient phantoms).
					final double staminaFactor = 1.15 - (0.30 * _traits.patience());
					_fatigue = clamp(_fatigue + (deltaMin * 0.012 * staminaFactor * rateMult), 0.0, 1.0);
					_activeSessionMinutes += deltaMin;
				}
				case TRAIN_FARM ->
				{
					// High-intensity AoE train farming tires slightly faster (~0.018/min).
					final double staminaFactor = 1.15 - (0.25 * _traits.patience());
					_fatigue = clamp(_fatigue + (deltaMin * 0.018 * staminaFactor * rateMult), 0.0, 1.0);
					_activeSessionMinutes += deltaMin;
				}
				case REST_SIT ->
				{
					// Sitting/resting recovers fatigue moderately (~0.035/min).
					_fatigue = clamp(_fatigue - (deltaMin * 0.035 * rateMult), 0.0, 1.0);
				}
				case TOWN_REST, SHOP_IDLE ->
				{
					// Town break recovers fatigue quickly (~0.065/min) and calms streak tension.
					_fatigue = clamp(_fatigue - (deltaMin * 0.065 * rateMult), 0.0, 1.0);
					_confidence = driftToward(_confidence, _traits.baselineConfidence(), deltaMin * 0.025);
					if ((_fatigue <= 0.15) && (deltaMin >= 1.0))
					{
						if (_recentDeaths > 0)
						{
							_recentDeaths = Math.max(0, _recentDeaths - 1);
						}
						if (_recentKsEvents > 0)
						{
							_recentKsEvents = Math.max(0, _recentKsEvents - 1);
						}
					}
				}
			}
			
			// Compute attention/focus from fatigue + real situational cognitive load (never 0, never freezes).
			final boolean inCombat = (mode == ActivityMode.COMBAT_GRIND) || (mode == ActivityMode.TRAIN_FARM);
			final double mobLoad = Math.max(0, nearbyMobs - 2) * 0.032;
			final double allyLoad = Math.max(0, nearbyAllies - 3) * 0.015;
			final double pvpLoad = inPvp ? 0.08 : 0.0;
			final double trainLoad = (mode == ActivityMode.TRAIN_FARM) ? 0.05 : 0.0;
			final double totalLoad = Math.min(0.42, mobLoad + allyLoad + pvpLoad + trainLoad);
			final double baseFocus = 0.96 - (0.42 * _fatigue) - (totalLoad * (0.55 + (0.65 * _fatigue)));
			_focus = clamp(baseFocus, 0.25, 0.98);
			
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, inCombat, inPvp);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordKill(long nowMs)
		{
			_recentKills = Math.min(500, _recentKills + 1);
			_confidence = clamp(_confidence + 0.015, 0.05, 0.98);
			if ((_recentKills % 8) == 0)
			{
				if (_recentDeaths > 0)
				{
					_recentDeaths--;
				}
				if (_recentTrainSetbacks > 0)
				{
					_recentTrainSetbacks--;
				}
			}
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, true, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordBigDropOrBossKill(long nowMs)
		{
			_recentBigDrops = Math.min(50, _recentBigDrops + 1);
			_confidence = clamp(_confidence + 0.08, 0.05, 0.98);
			_fatigue = clamp(_fatigue - 0.04, 0.0, 1.0); // adrenaline boost on great drop/boss
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, true, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordGoodTrade(long nowMs)
		{
			_confidence = clamp(_confidence + 0.03, 0.05, 0.98);
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, false, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordDeath(boolean inTrain, long nowMs)
		{
			_recentDeaths = Math.min(20, _recentDeaths + 1);
			if (inTrain)
			{
				_recentTrainSetbacks = Math.min(20, _recentTrainSetbacks + 1);
			}
			_recentKills = Math.max(0, _recentKills / 2);
			_recentBigDrops = 0;
			_confidence = clamp(_confidence - 0.14, 0.05, 0.98);
			_fatigue = clamp(_fatigue + 0.06, 0.0, 1.0);
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, false, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordTrainAbort(long nowMs)
		{
			_recentTrainSetbacks = Math.min(20, _recentTrainSetbacks + 1);
			_confidence = clamp(_confidence - 0.07, 0.05, 0.98);
			_fatigue = clamp(_fatigue + 0.03, 0.0, 1.0);
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, true, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordTrainClear(int mobsCleared, long nowMs)
		{
			_recentKills = Math.min(500, _recentKills + Math.max(1, mobsCleared));
			_recentTrainSetbacks = Math.max(0, _recentTrainSetbacks - 1);
			_confidence = clamp(_confidence + 0.05, 0.05, 0.98);
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, true, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void recordKs(long nowMs)
		{
			_recentKsEvents = Math.min(20, _recentKsEvents + 1);
			_confidence = clamp(_confidence - 0.06, 0.05, 0.98);
			_mood = deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, true, false);
			_lastUpdatedMs = nowMs;
		}
		
		synchronized void restoreFromSnapshot(double fatigue, double focus, double confidence, EmotionalState mood, int recentDeaths, int recentTrainSetbacks, int recentKills, int recentKsEvents, int recentBigDrops, double activeSessionMinutes, long savedAtMs, long nowMs)
		{
			// Offline recovery: phantoms recover fatigue while logged off / across restarts.
			final double offlineMin = (savedAtMs > 0 && nowMs > savedAtMs) ? ((nowMs - savedAtMs) / 60_000.0) : 0.0;
			_fatigue = clamp(fatigue - (offlineMin * 0.02), 0.0, 1.0);
			_focus = clamp(focus, 0.25, 0.98);
			_confidence = clamp(confidence, 0.05, 0.98);
			_recentDeaths = Math.max(0, recentDeaths);
			_recentTrainSetbacks = Math.max(0, recentTrainSetbacks);
			_recentKills = Math.max(0, recentKills);
			_recentKsEvents = Math.max(0, recentKsEvents);
			_recentBigDrops = Math.max(0, recentBigDrops);
			_activeSessionMinutes = Math.max(0.0, activeSessionMinutes);
			_mood = (mood != null) ? mood : deriveEmotionalState(_fatigue, _focus, _confidence, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, false, false);
			_lastTickMs = nowMs;
			_lastUpdatedMs = nowMs;
		}
		
		public synchronized StateSnapshot toSnapshot()
		{
			return new StateSnapshot(_phantomId, _characterName, _traits, _fatigue, _focus, _confidence, _mood, _recentDeaths, _recentTrainSetbacks, _recentKills, _recentKsEvents, _recentBigDrops, _activeSessionMinutes, _lastUpdatedMs);
		}
	}
	
	private final Map<Integer, PsychologyState> _states = new ConcurrentHashMap<>();
	
	public final AtomicLong ticksProcessed = new AtomicLong();
	public final AtomicLong killsProcessed = new AtomicLong();
	public final AtomicLong deathsProcessed = new AtomicLong();
	public final AtomicLong bigDropsProcessed = new AtomicLong();
	public final AtomicLong ksProcessed = new AtomicLong();
	public final AtomicLong trainSetbacksProcessed = new AtomicLong();
	public final AtomicLong setbackReducePull = new AtomicLong();
	public final AtomicLong setbackSwitchSpot = new AtomicLong();
	public final AtomicLong setbackSeekHealer = new AtomicLong();
	public final AtomicLong fatigueTownBreaks = new AtomicLong();
	
	private PhantomPsychologyEngine()
	{
	}
	
	// ------------------------------------------------------------------ deterministic trait & mood derivation
	
	/**
	 * Deterministically derives stable individual personality traits from a character seed key
	 * (e.g., character name or id). Guarantees realistic population diversity across all traits
	 * and all three {@link SetbackCopingStyle} responses.
	 */
	public static PsychologyTraits deriveTraits(String seedKey)
	{
		final String key = (seedKey != null) ? seedKey.trim().toLowerCase(Locale.ROOT) : "default";
		long h = 0xcbf29ce484222325L;
		for (int i = 0; i < key.length(); i++)
		{
			h ^= key.charAt(i);
			h *= 0x100000001b3L;
		}
		final double patience = nextUnit(h = splitMix64(h)) * 0.80 + 0.10;
		final double greed = nextUnit(h = splitMix64(h)) * 0.80 + 0.10;
		final double caution = nextUnit(h = splitMix64(h)) * 0.80 + 0.10;
		final double riskAppetite = clamp((1.0 - (0.45 * caution)) * (0.55 + (0.45 * nextUnit(h = splitMix64(h)))), 0.10, 0.90);
		final double baselineConfidence = nextUnit(h = splitMix64(h)) * 0.50 + 0.30; // [0.30, 0.80]
		final int styleIdx = (int) (Math.floorMod(splitMix64(h), 3));
		final SetbackCopingStyle coping = SetbackCopingStyle.values()[styleIdx];
		return new PsychologyTraits(patience, greed, caution, riskAppetite, baselineConfidence, coping);
	}
	
	/** Deterministically derives the current {@link EmotionalState} from state and recent streaks. */
	public static EmotionalState deriveEmotionalState(double fatigue, double focus, double confidence, int recentDeaths, int recentTrainSetbacks, int recentKills, int recentKsEvents, int recentBigDrops, boolean inCombat, boolean inPvp)
	{
		if (fatigue >= 0.72)
		{
			return EmotionalState.TIRED;
		}
		if ((recentDeaths >= 2) || (recentTrainSetbacks >= 2) || ((recentKsEvents >= 2) && (confidence < 0.45)) || (confidence <= 0.25))
		{
			return EmotionalState.FRUSTRATED;
		}
		if (((recentBigDrops >= 1) && (confidence >= 0.65)) || ((recentKills >= 12) && (recentDeaths == 0) && (confidence >= 0.78)))
		{
			return EmotionalState.EUPHORIC;
		}
		if (inPvp || (recentDeaths == 1) || (recentKsEvents == 1) || (fatigue >= 0.55))
		{
			return EmotionalState.TENSE;
		}
		if (inCombat && (focus >= 0.78) && (fatigue < 0.45))
		{
			return EmotionalState.FOCUSED;
		}
		return EmotionalState.CALM;
	}
	
	// ------------------------------------------------------------------ live state access & event hooks
	
	public PsychologyState getOrCreate(int phantomId, String characterName)
	{
		return getOrCreate(phantomId, characterName, null, System.currentTimeMillis());
	}
	
	public PsychologyState getOrCreate(int phantomId, String characterName, PsychologyTraits explicitTraits, long nowMs)
	{
		return _states.computeIfAbsent(phantomId, id ->
		{
			if (_states.size() >= MAX_TRACKED_PHANTOMS)
			{
				evictOldest();
			}
			final PsychologyTraits traits = (explicitTraits != null) ? explicitTraits : deriveTraits((characterName != null && !characterName.isBlank()) ? characterName : ("phantom_" + id));
			return new PsychologyState(id, characterName, traits, nowMs);
		});
	}
	
	public PsychologyState get(int phantomId)
	{
		return _states.get(phantomId);
	}
	
	public PsychologyState findByName(String name)
	{
		if ((name == null) || name.isBlank())
		{
			return null;
		}
		for (PsychologyState s : _states.values())
		{
			if (name.equalsIgnoreCase(s.getCharacterName()))
			{
				return s;
			}
		}
		return null;
	}
	
	public void tick(int phantomId, String characterName, ActivityMode mode, int nearbyMobs, int nearbyAllies, boolean inPvp, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		final PsychologyState state = getOrCreate(phantomId, characterName, null, nowMs);
		state.applyTick(mode, nearbyMobs, nearbyAllies, inPvp, nowMs, PhantomConfig.PSYCHOLOGY_FATIGUE_RATE_MULT);
		ticksProcessed.incrementAndGet();
	}
	
	public void recordKill(int phantomId, String characterName, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordKill(nowMs);
		killsProcessed.incrementAndGet();
	}
	
	public void recordBigDropOrBossKill(int phantomId, String characterName, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordBigDropOrBossKill(nowMs);
		bigDropsProcessed.incrementAndGet();
	}
	
	public void recordGoodTrade(int phantomId, String characterName, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordGoodTrade(nowMs);
	}
	
	public void recordDeath(int phantomId, String characterName, boolean inTrain, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordDeath(inTrain, nowMs);
		deathsProcessed.incrementAndGet();
		if (inTrain)
		{
			trainSetbacksProcessed.incrementAndGet();
		}
	}
	
	public void recordTrainAbort(int phantomId, String characterName, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordTrainAbort(nowMs);
		trainSetbacksProcessed.incrementAndGet();
	}
	
	public void recordTrainClear(int phantomId, String characterName, int mobsCleared, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordTrainClear(mobsCleared, nowMs);
		killsProcessed.addAndGet(Math.max(1, mobsCleared));
	}
	
	public void recordKs(int phantomId, String characterName, long nowMs)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			return;
		}
		getOrCreate(phantomId, characterName, null, nowMs).recordKs(nowMs);
		ksProcessed.incrementAndGet();
	}
	
	// ------------------------------------------------------------------ behavioral decision modifiers (pure & deterministic)
	
	/**
	 * Computes attention/fatigue-scaled reaction cadence in milliseconds.
	 * <p>
	 * <b>Hard safety invariant:</b> When {@code isEmergencySurvival} is {@code true} (critical heal,
	 * emergency save, or sub-30% survival response), fatigue NEVER delays or skips the action.
	 */
	public static long computeReactionDelayMs(long baseDelayMs, PsychologyState state, boolean isEmergencySurvival)
	{
		final long safeBase = Math.max(50L, baseDelayMs);
		if (isEmergencySurvival)
		{
			return Math.min(safeBase, 250L);
		}
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return safeBase;
		}
		final double fatigue = state.getFatigue();
		final double focus = state.getFocus();
		// Fresh & focused (focus ~0.95, fatigue 0) -> ~0.92x; tired & overloaded (focus ~0.30, fatigue ~0.9) -> ~1.45x
		final double mult = clamp(0.90 + (0.30 * fatigue) + (0.32 * (1.0 - focus)), 0.85, 1.48);
		final long scaled = Math.round(safeBase * mult);
		final long capAdd = Math.max(100, PhantomConfig.PSYCHOLOGY_REACTION_DELAY_CAP_MS);
		return Math.min(scaled, safeBase + capAdd);
	}
	
	/**
	 * Computes a bounded situational perception angle drift (in radians) for ranged kiting
	 * driven by {@code focus} and {@code fatigue} — NOT random wall-collision bugs.
	 * Returns {@code 0.0} when fresh and focused ({@code focus >= 0.82}).
	 */
	public static double computeKitePerceptionErrorRad(PsychologyState state, int nearbyThreats, long tickBucket)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return 0.0;
		}
		final double focus = state.getFocus();
		if (focus >= 0.82)
		{
			return 0.0;
		}
		final double deficit = clamp(0.82 - focus, 0.0, 0.57);
		final double threatScale = 1.0 + Math.min(0.4, Math.max(0, nearbyThreats - 1) * 0.12);
		final double magnitude = Math.min(0.30, deficit * 0.42 * threatScale); // max ~17 deg, still GeoEngine validated
		final double sign = (((state.getPhantomId() + tickBucket) & 1L) == 0L) ? 1.0 : -1.0;
		return sign * magnitude;
	}
	
	/**
	 * Evaluates how a Destroyer/Warlord responds after repeated train setbacks (2+ deaths or aborts).
	 * Returns {@code null} if setback count is below 2.
	 */
	public SetbackDecision evaluateTrainSetback(PsychologyState state, int currentPullSize)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return null;
		}
		final int setbacks = Math.max(state.getRecentTrainSetbacks(), state.getRecentDeaths());
		if (setbacks < 2)
		{
			return null;
		}
		final PsychologyTraits t = state.getTraits();
		return switch (t.copingStyle())
		{
			case REDUCE_PULL ->
			{
				setbackReducePull.incrementAndGet();
				final int delta = (t.caution() >= 0.65) ? -2 : -1;
				yield new SetbackDecision(SetbackCopingStyle.REDUCE_PULL, delta, false, false, "setbacks=" + setbacks + " -> shrink pull by " + delta);
			}
			case SWITCH_SPOT ->
			{
				setbackSwitchSpot.incrementAndGet();
				yield new SetbackDecision(SetbackCopingStyle.SWITCH_SPOT, 0, true, false, "setbacks=" + setbacks + " -> rotate room/spot");
			}
			case SEEK_HEALER ->
			{
				setbackSeekHealer.incrementAndGet();
				final int delta = (t.caution() >= 0.70) ? -1 : 0;
				yield new SetbackDecision(SetbackCopingStyle.SEEK_HEALER, delta, false, true, "setbacks=" + setbacks + " -> recruit extra healer");
			}
		};
	}
	
	/**
	 * Modulates train pull size within [-2, +1] based on individual confidence, risk appetite,
	 * fatigue, and recent setbacks. Caller must still clamp to [MIN_TRAIN_PULL_SIZE, MAX_TRAIN_PULL_SIZE_CAP].
	 */
	public static int computePsychPullSizeModifier(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return 0;
		}
		final PsychologyTraits t = state.getTraits();
		int mod = 0;
		if ((state.getConfidence() >= 0.75) && (t.riskAppetite() >= 0.62) && (state.getFatigue() < 0.45) && (state.getRecentTrainSetbacks() == 0))
		{
			mod += 1;
		}
		if ((state.getFatigue() >= 0.68) || (state.getConfidence() <= 0.35))
		{
			mod -= 1;
		}
		if ((state.getRecentTrainSetbacks() >= 2) && (t.copingStyle() == SetbackCopingStyle.REDUCE_PULL))
		{
			mod -= (t.caution() >= 0.65) ? 2 : 1;
		}
		return Math.max(-2, Math.min(1, mod));
	}
	
	/**
	 * Offset in percentage points for HP/MP rest thresholds.
	 * Cautious or tired phantoms rest slightly higher (+1..+8%); greedy/euphoric phantoms push slightly harder (-1..-5%).
	 */
	public static int computeRestThresholdOffsetPct(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return 0;
		}
		final PsychologyTraits t = state.getTraits();
		double offset = ((t.caution() - 0.5) * 8.0) + (state.getFatigue() * 6.0) - ((t.greed() - 0.5) * 5.0);
		if (state.getMood() == EmotionalState.EUPHORIC)
		{
			offset -= 3.0;
		}
		else if (state.getMood() == EmotionalState.FRUSTRATED)
		{
			offset += 3.0;
		}
		return (int) Math.round(clamp(offset, -5.0, 8.0));
	}
	
	/** Returns {@code true} when fatigue is high enough that the phantom should naturally take a town break. */
	public boolean shouldTakeFatigueTownBreak(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return false;
		}
		final double threshold = 0.84 - (0.12 * state.getTraits().caution()) + (0.06 * state.getTraits().greed());
		if (state.getFatigue() >= clamp(threshold, 0.70, 0.90))
		{
			fatigueTownBreaks.incrementAndGet();
			return true;
		}
		return false;
	}
	
	/** Scales spot-switch patience (how long a phantom tolerates a slow/crowded spot before moving). */
	public static int computeSpotSwitchPatienceSec(PsychologyState state, int baseSec)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return baseSec;
		}
		double mult = 0.65 + (0.80 * state.getTraits().patience());
		if (state.getMood() == EmotionalState.FRUSTRATED)
		{
			mult *= 0.80;
		}
		else if (state.getMood() == EmotionalState.EUPHORIC)
		{
			mult *= 1.15;
		}
		return Math.max(15, (int) Math.round(baseSec * clamp(mult, 0.55, 1.50)));
	}
	
	/**
	 * Trade negotiation buyback margin delta based on greed, patience, and mood.
	 * High greed offers less (-0.06); low patience / tired accepts slightly higher (+0.04).
	 */
	public static double computeTradeBuybackMarginDelta(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return 0.0;
		}
		final PsychologyTraits t = state.getTraits();
		double delta = -((t.greed() - 0.5) * 0.14) - ((t.patience() - 0.5) * 0.05);
		if (state.getMood() == EmotionalState.TIRED)
		{
			delta += 0.03;
		}
		else if (state.getMood() == EmotionalState.EUPHORIC)
		{
			delta += 0.025;
		}
		else if (state.getMood() == EmotionalState.FRUSTRATED)
		{
			delta -= 0.025;
		}
		return clamp(delta, -0.08, 0.06);
	}
	
	/** Private store sell price multiplier driven by greed and patience (bounded to [0.93, 1.09]). */
	public static double computeStoreSellPriceMultiplier(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return 1.0;
		}
		final PsychologyTraits t = state.getTraits();
		double mult = 1.0 + ((t.greed() - 0.5) * 0.12) + ((t.patience() - 0.5) * 0.06);
		if (state.getMood() == EmotionalState.TIRED)
		{
			mult -= 0.03; // wants to liquidate faster and rest
		}
		return clamp(mult, 0.93, 1.09);
	}
	
	/** Private store hold duration multiplier before repricing/closing (patient traders hold longer). */
	public static double computeStoreHoldDurationMultiplier(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return 1.0;
		}
		double mult = 0.70 + (0.70 * state.getTraits().patience());
		if (state.getMood() == EmotionalState.TIRED)
		{
			mult *= 0.80;
		}
		return clamp(mult, 0.60, 1.45);
	}
	
	/**
	 * Determines whether a phantom yields a contested KS mob cleanly (non-toxic).
	 * High patience/caution or fatigue favors yielding; low caution + high confidence holds ground.
	 */
	public static boolean shouldYieldOnKs(PsychologyState state)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (state == null))
		{
			return false;
		}
		final PsychologyTraits t = state.getTraits();
		final double yieldScore = (0.45 * t.caution()) + (0.35 * t.patience()) + (0.25 * state.getFatigue()) - (0.30 * t.riskAppetite());
		return yieldScore >= 0.42;
	}
	
	/**
	 * Subtly adapts chat tone and brevity according to emotional state.
	 * Strictly non-toxic: never adds insults, profanity, or harassment.
	 */
	public static String modulateChatTone(String baseLine, EmotionalState mood, PsychologyTraits traits)
	{
		if ((baseLine == null) || baseLine.isBlank() || (mood == null))
		{
			return baseLine;
		}
		final String trimmed = baseLine.trim();
		return switch (mood)
		{
			case TIRED ->
			{
				// Tired players write slightly shorter, lower-energy replies.
				final int comma = trimmed.indexOf(',');
				if ((comma >= 8) && (trimmed.length() > 36))
				{
					yield trimmed.substring(0, comma).trim() + "...";
				}
				yield trimmed.replace("!", ".");
			}
			case FRUSTRATED ->
			{
				// Terse and cautious, never toxic or abusive.
				final String calm = trimmed.replace("!", ".").replace(":)", "").replace("))", "").trim();
				yield calm.isEmpty() ? trimmed : calm;
			}
			case EUPHORIC ->
			{
				if (!trimmed.endsWith("!") && !trimmed.endsWith("?") && (trimmed.length() < 80))
				{
					yield trimmed + "!";
				}
				yield trimmed;
			}
			case CALM, FOCUSED, TENSE -> trimmed;
		};
	}
	
	// ------------------------------------------------------------------ persistence & telemetry helpers
	
	public List<StateSnapshot> snapshotStates()
	{
		final List<StateSnapshot> out = new ArrayList<>(_states.size());
		for (PsychologyState s : _states.values())
		{
			out.add(s.toSnapshot());
		}
		return out;
	}
	
	public void restoreState(int phantomId, String characterName, double fatigue, double focus, double confidence, EmotionalState mood, int recentDeaths, int recentTrainSetbacks, int recentKills, int recentKsEvents, int recentBigDrops, double activeSessionMinutes, long savedAtMs)
	{
		final long now = System.currentTimeMillis();
		final PsychologyState state = getOrCreate(phantomId, characterName, null, now);
		state.restoreFromSnapshot(fatigue, focus, confidence, mood, recentDeaths, recentTrainSetbacks, recentKills, recentKsEvents, recentBigDrops, activeSessionMinutes, savedAtMs, now);
	}
	
	public Map<EmotionalState, Integer> moodDistribution()
	{
		final Map<EmotionalState, Integer> dist = new EnumMap<>(EmotionalState.class);
		for (EmotionalState m : EmotionalState.values())
		{
			dist.put(m, 0);
		}
		for (PsychologyState s : _states.values())
		{
			dist.merge(s.getMood(), 1, Integer::sum);
		}
		return Collections.unmodifiableMap(dist);
	}
	
	public double averageFatigue()
	{
		if (_states.isEmpty())
		{
			return 0.0;
		}
		double sum = 0.0;
		int count = 0;
		for (PsychologyState s : _states.values())
		{
			sum += s.getFatigue();
			count++;
		}
		return count > 0 ? (sum / count) : 0.0;
	}
	
	public int trackedCount()
	{
		return _states.size();
	}
	
	public String compactSummary()
	{
		final Map<EmotionalState, Integer> dist = moodDistribution();
		return String.format(Locale.ROOT, "tracked=%d avgFatigue=%.0f%% moods[CALM=%d FOC=%d EUPH=%d TENSE=%d FRUST=%d TIRED=%d] setbacks[pull=%d spot=%d heal=%d]", _states.size(), averageFatigue() * 100.0, dist.get(EmotionalState.CALM), dist.get(EmotionalState.FOCUSED), dist.get(EmotionalState.EUPHORIC), dist.get(EmotionalState.TENSE), dist.get(EmotionalState.FRUSTRATED), dist.get(EmotionalState.TIRED), setbackReducePull.get(), setbackSwitchSpot.get(), setbackSeekHealer.get());
	}
	
	public void resetForTest()
	{
		_states.clear();
		ticksProcessed.set(0);
		killsProcessed.set(0);
		deathsProcessed.set(0);
		bigDropsProcessed.set(0);
		ksProcessed.set(0);
		trainSetbacksProcessed.set(0);
		setbackReducePull.set(0);
		setbackSwitchSpot.set(0);
		setbackSeekHealer.set(0);
		fatigueTownBreaks.set(0);
	}
	
	private void evictOldest()
	{
		int oldestId = -1;
		long oldestTs = Long.MAX_VALUE;
		for (Map.Entry<Integer, PsychologyState> e : _states.entrySet())
		{
			final long ts = e.getValue().getLastUpdatedMs();
			if (ts < oldestTs)
			{
				oldestTs = ts;
				oldestId = e.getKey();
			}
		}
		if (oldestId >= 0)
		{
			_states.remove(oldestId);
		}
	}
	
	private static long splitMix64(long z)
	{
		z += 0x9e3779b97f4a7c15L;
		z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
		z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
		return z ^ (z >>> 31);
	}
	
	private static double nextUnit(long h)
	{
		return ((h >>> 11) * 0x1.0p-53);
	}
	
	private static double clamp(double v, double min, double max)
	{
		return Math.max(min, Math.min(max, v));
	}
	
	private static double driftToward(double current, double target, double step)
	{
		if (current < target)
		{
			return Math.min(target, current + step);
		}
		return Math.max(target, current - step);
	}
	
	public static PhantomPsychologyEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomPsychologyEngine INSTANCE = new PhantomPsychologyEngine();
	}
}
