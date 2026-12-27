/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Proximity LOD).
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;

/**
 * Three-tier Proximity Level-of-Detail (LOD) manager for Phantom Players.
 * <p>
 * Keeps a lightweight immutable snapshot of online non-phantom (real) player coordinates refreshed periodically, so every phantom can evaluate its tier in O(realPlayers) with zero world locks.
 */
public final class PhantomLodManager
{
	public enum LodTier
	{
		/** <= LodMicroRadius from a real player, or in PvP/Olympiad/Siege/party with a real player. */
		MICRO,
		/** <= LodMesoRadius from a real player. */
		MESO,
		/** > LodMesoRadius from all real players (or no real players online). */
		MACRO
	}
	
	/** Immutable coordinate snapshot of one online non-phantom player. */
	public record RealPlayerPoint(int objectId, int x, int y, int z, int instanceId)
	{
	}
	
	private final AtomicReference<List<RealPlayerPoint>> _realPlayers = new AtomicReference<>(Collections.emptyList());
	private final Map<Integer, LodTier> _phantomTiers = new ConcurrentHashMap<>();
	private final AtomicInteger _microCount = new AtomicInteger();
	private final AtomicInteger _mesoCount = new AtomicInteger();
	private final AtomicInteger _macroCount = new AtomicInteger();
	private volatile long _lastRefreshMs;
	
	private PhantomLodManager()
	{
	}
	
	/** Refreshes the cached coordinate snapshot of online real (non-phantom) players if stale. */
	public void refreshIfStale(long now, long intervalMs)
	{
		if ((now - _lastRefreshMs) < intervalMs)
		{
			return;
		}
		refreshRealPlayers(now);
	}
	
	/** Immediately rebuilds the immutable snapshot of online non-phantom players. */
	public void refreshRealPlayers(long now)
	{
		_lastRefreshMs = now;
		final List<RealPlayerPoint> points = new ArrayList<>();
		for (Player p : World.getPlayers())
		{
			if ((p == null) || !p.isOnline() || PhantomManager.isPhantom(p) || p.isInOfflineMode())
			{
				continue;
			}
			points.add(new RealPlayerPoint(p.getObjectId(), p.getX(), p.getY(), p.getZ(), p.getInstanceId()));
		}
		_realPlayers.set(points.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(points));
	}
	
	/** Test helper to inject a deterministic snapshot without booting World. */
	public void setSnapshotForTest(List<RealPlayerPoint> points)
	{
		_realPlayers.set((points == null) || points.isEmpty() ? Collections.emptyList() : List.copyOf(points));
	}
	
	/** @return current immutable real-player snapshot. */
	public List<RealPlayerPoint> getSnapshot()
	{
		return _realPlayers.get();
	}
	
	/**
	 * Evaluates and records the LOD tier for a live phantom player.
	 * @param phantom the phantom player
	 * @param inPvp true if the phantom is actively engaged in PvP
	 * @return assigned {@link LodTier}
	 */
	public LodTier evaluateAndRecord(Player phantom, boolean inPvp)
	{
		if (phantom == null)
		{
			return LodTier.MACRO;
		}
		final LodTier tier = evaluateTier(phantom, inPvp);
		recordTier(phantom.getObjectId(), tier);
		return tier;
	}
	
	/**
	 * Evaluates the LOD tier for a phantom player without mutating counters.
	 * @param phantom the phantom player
	 * @param inPvp true if actively engaged in PvP
	 * @return {@link LodTier}
	 */
	public LodTier evaluateTier(Player phantom, boolean inPvp)
	{
		if (!PhantomConfig.LOD_ENABLED)
		{
			return LodTier.MICRO;
		}
		final boolean forceMicro = inPvp || (phantom.getPvpFlag() > 0) || phantom.isInOlympiadMode() || phantom.isInSiege() || hasRealPartyMember(phantom) || (phantom.isIn7sDungeon() && phantom.isInParty());
		return evaluateTier(phantom.getX(), phantom.getY(), phantom.getInstanceId(), forceMicro, _realPlayers.get(), PhantomConfig.LOD_MICRO_RADIUS, PhantomConfig.LOD_MESO_RADIUS);
	}
	
	/**
	 * Pure-math LOD tier calculation (safe for unit tests without World/Player).
	 * @param x phantom X
	 * @param y phantom Y
	 * @param instanceId phantom instance ID
	 * @param forceMicro true if PvP / Olympiad / Siege / party with real player
	 * @param realPlayers cached real-player coordinates
	 * @param microRadius MICRO distance threshold
	 * @param mesoRadius MESO distance threshold
	 * @return computed {@link LodTier}
	 */
	public static LodTier evaluateTier(int x, int y, int instanceId, boolean forceMicro, List<RealPlayerPoint> realPlayers, int microRadius, int mesoRadius)
	{
		if (forceMicro)
		{
			return LodTier.MICRO;
		}
		if ((realPlayers == null) || realPlayers.isEmpty())
		{
			return LodTier.MACRO;
		}
		final long microSq = (long) microRadius * microRadius;
		final long mesoSq = (long) mesoRadius * mesoRadius;
		long minDistSq = Long.MAX_VALUE;
		for (RealPlayerPoint rp : realPlayers)
		{
			if (rp.instanceId() != instanceId)
			{
				continue;
			}
			final long dx = (long) x - rp.x();
			final long dy = (long) y - rp.y();
			final long dSq = (dx * dx) + (dy * dy);
			if (dSq <= microSq)
			{
				return LodTier.MICRO;
			}
			if (dSq < minDistSq)
			{
				minDistSq = dSq;
			}
		}
		return minDistSq <= mesoSq ? LodTier.MESO : LodTier.MACRO;
	}
	
	private static boolean hasRealPartyMember(Player phantom)
	{
		final Party party = phantom.getParty();
		if (party == null)
		{
			return false;
		}
		for (Player member : party.getMembers())
		{
			if ((member != null) && (member != phantom) && !PhantomManager.isPhantom(member))
			{
				return true;
			}
		}
		return false;
	}
	
	/**
	 * Scales a base think delay according to the phantom's current LOD tier.
	 * @param baseDelayMs base human-jittered think delay
	 * @param tier current LOD tier
	 * @return scaled delay in milliseconds
	 */
	public static long scaleDelayMs(long baseDelayMs, LodTier tier)
	{
		if (!PhantomConfig.LOD_ENABLED || (tier == null) || (tier == LodTier.MICRO))
		{
			return baseDelayMs;
		}
		final double mult = tier == LodTier.MESO ? PhantomConfig.LOD_MESO_TICK_MULTIPLIER : PhantomConfig.LOD_MACRO_TICK_MULTIPLIER;
		return Math.max(baseDelayMs, Math.round(baseDelayMs * mult));
	}
	
	/** Records a phantom's tier and updates atomic tier counts incrementally. */
	public void recordTier(int objectId, LodTier tier)
	{
		final LodTier prev = _phantomTiers.put(objectId, tier);
		if (prev == tier)
		{
			return;
		}
		if (prev != null)
		{
			counterFor(prev).decrementAndGet();
		}
		counterFor(tier).incrementAndGet();
	}
	
	/** Removes a despawned phantom from LOD accounting. */
	public void remove(int objectId)
	{
		final LodTier prev = _phantomTiers.remove(objectId);
		if (prev != null)
		{
			counterFor(prev).decrementAndGet();
		}
	}
	
	/** Clears all tracked tiers (used on purge/reset). */
	public void clear()
	{
		_phantomTiers.clear();
		_microCount.set(0);
		_mesoCount.set(0);
		_macroCount.set(0);
	}
	
	private AtomicInteger counterFor(LodTier tier)
	{
		return switch (tier)
		{
			case MICRO -> _microCount;
			case MESO -> _mesoCount;
			case MACRO -> _macroCount;
		};
	}
	
	public int getMicroCount()
	{
		return Math.max(0, _microCount.get());
	}
	
	public int getMesoCount()
	{
		return Math.max(0, _mesoCount.get());
	}
	
	public int getMacroCount()
	{
		return Math.max(0, _macroCount.get());
	}
	
	public String stats()
	{
		return "lod[enabled=" + PhantomConfig.LOD_ENABLED + " micro=" + getMicroCount() + " meso=" + getMesoCount() + " macro=" + getMacroCount() + " realPlayers=" + _realPlayers.get().size() + "]";
	}
	
	public static PhantomLodManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomLodManager INSTANCE = new PhantomLodManager();
	}
}
