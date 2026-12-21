/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 3: Anti-Bot-Pattern Supervisor).
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;

/**
 * Anti-bot-pattern supervisor and live telemetry engine for Phantom Players:
 * <ul>
 * <li><b>Synchronized decision spike guard:</b> counts decisions per 50ms bucket; if too many
 * phantoms act in the exact same bucket, injects 50..350ms micro-desync jitter.</li>
 * <li><b>Stuck / oscillation detector:</b> flags phantoms repeatedly oscillating within &lt;35 units
 * while supposedly moving without combat, triggering an unstuck reroute.</li>
 * <li><b>Duplicate recent chat suppression:</b> prevents two phantoms from repeating the exact same
 * phrase within a rolling window.</li>
 * <li><b>Solo target over-stacking guard:</b> prevents more than 2 non-party solo phantoms from
 * piling onto the exact same mob.</li>
 * <li><b>Composite {@code humanLikenessScore} (0..100):</b> live health metric logged in telemetry.</li>
 * </ul>
 */
public final class PhantomTuringGuard
{
	public static final long BUCKET_MS = 50L;
	public static final int DEFAULT_SYNC_BUCKET_MAX = 6;
	public static final int DEFAULT_CHAT_DEDUP_WINDOW_SEC = 45;
	public static final int MAX_SOLO_ON_SAME_MOB = 2;
	
	private static final class MotionSample
	{
		int lastX;
		int lastY;
		int sameSpotHits;
		long lastAt;
	}
	
	private volatile long _currentBucket = -1L;
	private final AtomicInteger _bucketCount = new AtomicInteger();
	
	private final Map<String, Long> _recentChat = new ConcurrentHashMap<>();
	private final Map<Integer, MotionSample> _motion = new ConcurrentHashMap<>();
	private final Map<Integer, Set<Integer>> _soloMobTargets = new ConcurrentHashMap<>();
	
	private final AtomicLong _totalDecisions = new AtomicLong();
	private final AtomicLong _desyncInjected = new AtomicLong();
	private final AtomicLong _chatEvaluated = new AtomicLong();
	private final AtomicLong _chatDedupBlocked = new AtomicLong();
	private final AtomicLong _unstuckTriggers = new AtomicLong();
	private final AtomicLong _overstackBlocked = new AtomicLong();
	
	private PhantomTuringGuard()
	{
	}
	
	/**
	 * Records a phantom decision tick and returns micro-desync jitter (50..350ms) if too many
	 * phantoms executed in the exact same 50ms bucket.
	 * @param now current epoch millis
	 * @return additional delay in ms (0 if no spike, 50..350 if spike detected)
	 */
	public long recordDecisionAndDesyncMs(long now)
	{
		_totalDecisions.incrementAndGet();
		if (!PhantomConfig.TURING_GUARD_ENABLED)
		{
			return 0L;
		}
		final long bucket = now / BUCKET_MS;
		final int count;
		if (bucket != _currentBucket)
		{
			synchronized (this)
			{
				if (bucket != _currentBucket)
				{
					_currentBucket = bucket;
					_bucketCount.set(1);
					count = 1;
				}
				else
				{
					count = _bucketCount.incrementAndGet();
				}
			}
		}
		else
		{
			count = _bucketCount.incrementAndGet();
		}
		final int maxPerBucket = Math.max(2, PhantomConfig.TURING_SYNC_BUCKET_MAX > 0 ? PhantomConfig.TURING_SYNC_BUCKET_MAX : DEFAULT_SYNC_BUCKET_MAX);
		if (count > maxPerBucket)
		{
			_desyncInjected.incrementAndGet();
			return Rnd.get(50, 350);
		}
		return 0L;
	}
	
	/**
	 * Checks whether a chat line is allowed (not a duplicate of a recently spoken phrase by any phantom).
	 * @param line the candidate chat text
	 * @param now current epoch millis
	 * @return true if allowed; false if suppressed as a recent duplicate
	 */
	public boolean allowChatLine(String line, long now)
	{
		if ((line == null) || line.isBlank())
		{
			return false;
		}
		_chatEvaluated.incrementAndGet();
		if (!PhantomConfig.TURING_GUARD_ENABLED)
		{
			return true;
		}
		final String norm = line.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\s+", " ").strip();
		final long windowMs = Math.max(5, PhantomConfig.TURING_CHAT_DEDUP_WINDOW_SEC > 0 ? PhantomConfig.TURING_CHAT_DEDUP_WINDOW_SEC : DEFAULT_CHAT_DEDUP_WINDOW_SEC) * 1000L;
		
		// Opportunistic prune to keep map tiny.
		if (_recentChat.size() > 256)
		{
			_recentChat.values().removeIf(ts -> (now - ts) > windowMs);
		}
		
		final Long prev = _recentChat.get(norm);
		if ((prev != null) && ((now - prev) < windowMs))
		{
			_chatDedupBlocked.incrementAndGet();
			return false;
		}
		_recentChat.put(norm, now);
		return true;
	}
	
	/**
	 * Tracks movement progress for a phantom that is supposed to be walking (not in combat).
	 * @return true if an oscillation/stuck loop was detected and the phantom should reroute
	 */
	public boolean checkStuckOscillation(int phantomId, int x, int y, boolean moving, boolean inCombat, long now)
	{
		if (!PhantomConfig.TURING_GUARD_ENABLED || !moving || inCombat)
		{
			_motion.remove(phantomId);
			return false;
		}
		final MotionSample s = _motion.computeIfAbsent(phantomId, k ->
		{
			final MotionSample m = new MotionSample();
			m.lastX = x;
			m.lastY = y;
			m.lastAt = now;
			return m;
		});
		if ((now - s.lastAt) < 1200L)
		{
			return false;
		}
		final int moved = Math.abs(x - s.lastX) + Math.abs(y - s.lastY);
		s.lastX = x;
		s.lastY = y;
		s.lastAt = now;
		if (moved < 35)
		{
			s.sameSpotHits++;
			if (s.sameSpotHits >= 4)
			{
				s.sameSpotHits = 0;
				_unstuckTriggers.incrementAndGet();
				return true;
			}
		}
		else
		{
			s.sameSpotHits = 0;
		}
		return false;
	}
	
	/**
	 * Registers a solo phantom targeting a mob (no-op for party members).
	 */
	public void registerSoloTarget(int phantomId, int mobId, boolean inParty)
	{
		if (inParty || (mobId <= 0))
		{
			return;
		}
		_soloMobTargets.computeIfAbsent(mobId, k -> ConcurrentHashMap.newKeySet()).add(phantomId);
	}
	
	/**
	 * Releases a solo phantom's target claim.
	 */
	public void releaseSoloTarget(int phantomId, int mobId)
	{
		if (mobId <= 0)
		{
			return;
		}
		final Set<Integer> set = _soloMobTargets.get(mobId);
		if (set != null)
		{
			set.remove(phantomId);
			if (set.isEmpty())
			{
				_soloMobTargets.remove(mobId);
			}
		}
	}
	
	/**
	 * @return true if too many solo phantoms are already piling onto this mob
	 */
	public boolean isTargetOverstacked(int phantomId, int mobId, boolean inParty)
	{
		if (!PhantomConfig.TURING_GUARD_ENABLED || inParty || (mobId <= 0))
		{
			return false;
		}
		final Set<Integer> set = _soloMobTargets.get(mobId);
		if ((set == null) || set.contains(phantomId))
		{
			return false;
		}
		if (set.size() >= MAX_SOLO_ON_SAME_MOB)
		{
			_overstackBlocked.incrementAndGet();
			return true;
		}
		return false;
	}
	
	/**
	 * Computes a live composite human-likeness score in [0..100].
	 * Starts near 100 when decisions are desynchronized, chat is varied, and phantoms are not stuck.
	 */
	public int humanLikenessScore()
	{
		double score = 100.0;
		final long decisions = Math.max(1L, _totalDecisions.get());
		final double desyncRate = (double) _desyncInjected.get() / decisions;
		score -= Math.min(25.0, desyncRate * 60.0);
		
		final long chats = Math.max(1L, _chatEvaluated.get());
		final double dupRate = (double) _chatDedupBlocked.get() / chats;
		score -= Math.min(20.0, dupRate * 40.0);
		
		final double unstuckRate = (double) _unstuckTriggers.get() / Math.max(10L, decisions / 10L);
		score -= Math.min(35.0, unstuckRate * 50.0);
		
		final double overstackRate = (double) _overstackBlocked.get() / Math.max(10L, decisions / 10L);
		score -= Math.min(15.0, overstackRate * 25.0);
		
		return (int) Math.max(0L, Math.min(100L, Math.round(score)));
	}
	
	public long getDesyncCount()
	{
		return _desyncInjected.get();
	}
	
	public long getChatDedupCount()
	{
		return _chatDedupBlocked.get();
	}
	
	public long getUnstuckCount()
	{
		return _unstuckTriggers.get();
	}
	
	public long getOverstackCount()
	{
		return _overstackBlocked.get();
	}
	
	public void removePhantom(int phantomId)
	{
		_motion.remove(phantomId);
		for (Set<Integer> set : _soloMobTargets.values())
		{
			set.remove(phantomId);
		}
	}
	
	public void clear()
	{
		_currentBucket = -1L;
		_bucketCount.set(0);
		_recentChat.clear();
		_motion.clear();
		_soloMobTargets.clear();
		_totalDecisions.set(0);
		_desyncInjected.set(0);
		_chatEvaluated.set(0);
		_chatDedupBlocked.set(0);
		_unstuckTriggers.set(0);
		_overstackBlocked.set(0);
	}
	
	public String stats()
	{
		return "turing[score=" + humanLikenessScore() + " desyncs=" + _desyncInjected.get() + " chatDedup=" + _chatDedupBlocked.get() + " unstucks=" + _unstuckTriggers.get() + " overstack=" + _overstackBlocked.get() + "]";
	}
	
	public static PhantomTuringGuard getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomTuringGuard INSTANCE = new PhantomTuringGuard();
	}
}
