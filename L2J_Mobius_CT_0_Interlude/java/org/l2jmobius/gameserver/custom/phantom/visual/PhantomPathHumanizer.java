/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 3: Path Micro-Curvature).
 */
package org.l2jmobius.gameserver.custom.phantom.visual;

import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * Geodata-safe lateral micro-curvature for medium/long movement legs in {@link LodTier#MICRO}.
 * Inserts a subtle Bezier/arc intermediate waypoint (40..130 units lateral offset) when walking
 * 350..1800 units so phantoms do not walk like lasers on straight rulers. Falls back seamlessly
 * to the straight line whenever geodata blocks either half of the curve.
 */
public final class PhantomPathHumanizer
{
	public static final double MIN_CURVE_DIST = 350.0;
	public static final double MAX_CURVE_DIST = 1800.0;
	public static final int MIN_LATERAL_OFFSET = 40;
	public static final int MAX_LATERAL_OFFSET = 130;
	
	public static final AtomicLong CURVES_APPLIED = new AtomicLong();
	public static final AtomicLong CURVES_FALLBACK = new AtomicLong();
	
	@FunctionalInterface
	public interface LegValidator
	{
		boolean canMove(int x1, int y1, int z1, int x2, int y2, int z2);
	}
	
	private PhantomPathHumanizer()
	{
	}
	
	/**
	 * Pure geometry helper: computes a subtle lateral arc midpoint between (x1, y1) and (x2, y2).
	 * Returns null if the leg is too short (&lt;350) or too long (&gt;1800).
	 */
	public static Location computeCurvedMidpoint(int x1, int y1, int x2, int y2, int z, int seed)
	{
		final double dx = x2 - x1;
		final double dy = y2 - y1;
		final double dist = Math.hypot(dx, dy);
		if ((dist < MIN_CURVE_DIST) || (dist > MAX_CURVE_DIST))
		{
			return null;
		}
		final int h = Math.abs(seed * 31 + 17);
		// Midpoint parameter t in [0.42, 0.58] for natural asymmetry.
		final double t = 0.42 + ((h % 17) / 100.0);
		final double mx = x1 + (dx * t);
		final double my = y1 + (dy * t);
		
		// Perpendicular unit vector (-dy/dist, dx/dist).
		final double px = -dy / dist;
		final double py = dx / dist;
		
		final int offsetMag = MIN_LATERAL_OFFSET + ((h >>> 5) % (MAX_LATERAL_OFFSET - MIN_LATERAL_OFFSET + 1));
		final double sign = ((seed & 1) == 0) ? 1.0 : -1.0;
		final int cx = (int) Math.round(mx + (px * offsetMag * sign));
		final int cy = (int) Math.round(my + (py * offsetMag * sign));
		return new Location(cx, cy, z);
	}
	
	/**
	 * Computes and validates a curved waypoint using a pluggable validator (used directly by unit tests).
	 */
	public static Location computeValidatedMidpoint(int x1, int y1, int z1, int x2, int y2, int z2, int seed, LegValidator validator)
	{
		final Location mid = computeCurvedMidpoint(x1, y1, x2, y2, (z1 + z2) / 2, seed);
		if (mid == null)
		{
			return null;
		}
		if ((validator != null) && (!validator.canMove(x1, y1, z1, mid.getX(), mid.getY(), mid.getZ()) || !validator.canMove(mid.getX(), mid.getY(), mid.getZ(), x2, y2, z2)))
		{
			CURVES_FALLBACK.incrementAndGet();
			return null;
		}
		CURVES_APPLIED.incrementAndGet();
		return mid;
	}
	
	/**
	 * Live geodata-validated waypoint humanizer for {@code PhantomWalker}.
	 * Active only in {@link LodTier#MICRO} when {@link PhantomConfig#PATH_HUMANIZER_ENABLED} is true.
	 */
	public static Location humanizeWaypoint(Player player, Location dest, LodTier lodTier)
	{
		if (!PhantomConfig.PATH_HUMANIZER_ENABLED || (player == null) || (dest == null) || (lodTier != LodTier.MICRO))
		{
			return null;
		}
		final int x1 = player.getX();
		final int y1 = player.getY();
		final int z1 = player.getZ();
		final int seed = player.getObjectId() ^ dest.getX() ^ (dest.getY() << 1);
		Location rawMid = computeCurvedMidpoint(x1, y1, dest.getX(), dest.getY(), z1, seed);
		if (rawMid == null)
		{
			return null;
		}
		// Phase 8: Steer curved waypoint away from learned stuck/oscillation avoidance zones.
		if (PhantomLearningEngine.getInstance().isNearAvoidanceZone(rawMid.getX(), rawMid.getY(), rawMid.getZ()))
		{
			final Location alt = computeCurvedMidpoint(x1, y1, dest.getX(), dest.getY(), z1, seed ^ 1);
			if ((alt == null) || PhantomLearningEngine.getInstance().isNearAvoidanceZone(alt.getX(), alt.getY(), alt.getZ()))
			{
				CURVES_FALLBACK.incrementAndGet();
				return null;
			}
			rawMid = alt;
		}
		final GeoEngine geo = GeoEngine.getInstance();
		if (!geo.hasGeo(rawMid.getX(), rawMid.getY()))
		{
			CURVES_FALLBACK.incrementAndGet();
			return null;
		}
		final int mz = geo.getHeight(rawMid.getX(), rawMid.getY(), z1);
		if (Math.abs(mz - z1) > 180)
		{
			CURVES_FALLBACK.incrementAndGet();
			return null;
		}
		final int inst = player.getInstanceId();
		if (geo.canMoveToTarget(x1, y1, z1, rawMid.getX(), rawMid.getY(), mz, inst) && geo.canMoveToTarget(rawMid.getX(), rawMid.getY(), mz, dest.getX(), dest.getY(), dest.getZ(), inst))
		{
			CURVES_APPLIED.incrementAndGet();
			return new Location(rawMid.getX(), rawMid.getY(), mz);
		}
		CURVES_FALLBACK.incrementAndGet();
		return null;
	}
	
	public static String stats()
	{
		return "curves[applied=" + CURVES_APPLIED.get() + " fallback=" + CURVES_FALLBACK.get() + "]";
	}
}
