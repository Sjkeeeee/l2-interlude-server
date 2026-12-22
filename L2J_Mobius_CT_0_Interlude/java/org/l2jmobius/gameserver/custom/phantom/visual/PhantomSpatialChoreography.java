/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.visual;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.network.serverpackets.ValidateLocation;

/**
 * Phase 7: 3D Spatial Choreography.
 * <ul>
 * <li><b>Anti-Stacking Town Shop Placement</b>: ensures seated SELL/BUY/MANUFACTURE traders keep
 * {@code >= 75} units of clearance and face toward the town plaza center.</li>
 * <li><b>Role-Aware CP Formation Slots</b>: places Tanks ahead, Melee DD on flanks, Ranged DD mid-rear,
 * and Healers/Bards in safe rear relative to the CP leader's heading.</li>
 * <li><b>Idle Micro-Turns</b>: subtly turns resting/AFK/town phantoms in {@code MICRO} LOD toward passing
 * live players or nearby NPCs with a natural cooldown.</li>
 * </ul>
 */
public final class PhantomSpatialChoreography
{
	public enum FormationRole
	{
		TANK,
		MELEE_DD,
		RANGED_DD,
		HEALER_BARD
	}
	
	public static final int MIN_SHOP_CLEARANCE = 75;
	public static final int SHOP_SCAN_RADIUS = 260;
	public static final int SHOP_SEARCH_MIN_RADIUS = 80;
	public static final int SHOP_SEARCH_MAX_RADIUS = 220;
	public static final int HEADING_MODULO = 65536;
	
	/** phantomObjectId -> next allowed idle micro-turn timestamp (ms). */
	private final Map<Integer, Long> _nextIdleTurnMs = new ConcurrentHashMap<>();
	
	public final AtomicLong shopsChecked = new AtomicLong();
	public final AtomicLong shopsRelocated = new AtomicLong();
	public final AtomicLong formationSlots = new AtomicLong();
	public final AtomicLong idleTurns = new AtomicLong();
	public final AtomicInteger minObservedShopDist = new AtomicInteger(Integer.MAX_VALUE);
	
	private PhantomSpatialChoreography()
	{
	}
	
	// ------------------------------------------------------------------ 1. Anti-stacking town shop placement
	
	/**
	 * Pure 2D spiral/ring candidate search ensuring {@code >= minClearance} distance from every occupied shop point.
	 * @param originX current X
	 * @param originY current Y
	 * @param occupiedXY list of {@code [x, y]} coordinates of nearby seated/store players
	 * @param minClearance minimum spacing in world units (default 75)
	 * @param minRadius inner search ring radius (default 80)
	 * @param maxRadius outer search ring radius (default 220)
	 * @return {@code [x, y]} of a free spot (either origin if already clear, or a relocated spot), or null if crowded
	 */
	public static int[] findFreeSpot2D(int originX, int originY, List<int[]> occupiedXY, int minClearance, int minRadius, int maxRadius)
	{
		if (isClear2D(originX, originY, occupiedXY, minClearance))
		{
			return new int[]
			{
				originX,
				originY
			};
		}
		final int rings = 4;
		final int spokes = 12;
		final double stepR = (double) Math.max(10, maxRadius - minRadius) / Math.max(1, rings - 1);
		for (int rIdx = 0; rIdx < rings; rIdx++)
		{
			final double radius = minRadius + (rIdx * stepR);
			final double phase = (rIdx % 2) * (Math.PI / spokes);
			for (int s = 0; s < spokes; s++)
			{
				final double angle = phase + ((2.0 * Math.PI * s) / spokes);
				final int cx = originX + (int) Math.round(Math.cos(angle) * radius);
				final int cy = originY + (int) Math.round(Math.sin(angle) * radius);
				if (isClear2D(cx, cy, occupiedXY, minClearance))
				{
					return new int[]
					{
						cx,
						cy
					};
				}
			}
		}
		return null;
	}
	
	public static boolean isClear2D(int x, int y, List<int[]> occupiedXY, int minClearance)
	{
		if ((occupiedXY == null) || occupiedXY.isEmpty())
		{
			return true;
		}
		final long minSq = (long) minClearance * minClearance;
		for (int[] pt : occupiedXY)
		{
			if ((pt == null) || (pt.length < 2))
			{
				continue;
			}
			final long dx = x - pt[0];
			final long dy = y - pt[1];
			if (((dx * dx) + (dy * dy)) < minSq)
			{
				return false;
			}
		}
		return true;
	}
	
	/**
	 * Checks nearby seated/store players before a phantom sits down to open a SELL/BUY/MANUFACTURE shop.
	 * Relocates cleanly via {@link GeoEngine} if crowded ({@code < 75} units) and faces the town plaza center.
	 * @param phantom the merchant/crafter phantom
	 * @param plazaCenter optional town center location to face toward
	 */
	public void prepareShopPlacement(Player phantom, Location plazaCenter)
	{
		if (!PhantomConfig.SPATIAL_CHOREOGRAPHY_ENABLED || (phantom == null) || !phantom.isSpawned() || (phantom.getWorldRegion() == null))
		{
			return;
		}
		shopsChecked.incrementAndGet();
		final List<int[]> occupied = new ArrayList<>();
		World.forEachVisibleObjectInRange(phantom, Player.class, SHOP_SCAN_RADIUS, other ->
		{
			if ((other != phantom) && (other.isSitting() || other.isInStoreMode()))
			{
				occupied.add(new int[]
				{
					other.getX(),
					other.getY()
				});
			}
		});
		
		int targetX = phantom.getX();
		int targetY = phantom.getY();
		int targetZ = phantom.getZ();
		if (!isClear2D(targetX, targetY, occupied, MIN_SHOP_CLEARANCE))
		{
			final GeoEngine geo = GeoEngine.getInstance();
			final int rings = 4;
			final int spokes = 12;
			final double stepR = (double) (SHOP_SEARCH_MAX_RADIUS - SHOP_SEARCH_MIN_RADIUS) / (rings - 1);
			boolean relocated = false;
			outer:
			for (int rIdx = 0; rIdx < rings; rIdx++)
			{
				final double radius = SHOP_SEARCH_MIN_RADIUS + (rIdx * stepR);
				final double phase = (rIdx % 2) * (Math.PI / spokes);
				for (int s = 0; s < spokes; s++)
				{
					final double angle = phase + ((2.0 * Math.PI * s) / spokes);
					final int cx = phantom.getX() + (int) Math.round(Math.cos(angle) * radius);
					final int cy = phantom.getY() + (int) Math.round(Math.sin(angle) * radius);
					if (!isClear2D(cx, cy, occupied, MIN_SHOP_CLEARANCE))
					{
						continue;
					}
					final int cz = geo.getHeight(cx, cy, phantom.getZ());
					if (geo.canMoveToTarget(phantom.getX(), phantom.getY(), phantom.getZ(), cx, cy, cz, phantom.getInstanceId()) && geo.canSeeTarget(phantom.getX(), phantom.getY(), phantom.getZ(), cx, cy, cz, phantom.getInstanceId()))
					{
						targetX = cx;
						targetY = cy;
						targetZ = cz;
						phantom.setXYZ(targetX, targetY, targetZ);
						shopsRelocated.incrementAndGet();
						relocated = true;
						break outer;
					}
				}
			}
			if (!relocated)
			{
				// Graceful fallback: keep current spot if geodata prevents movement.
			}
		}
		
		// Record minimum spacing telemetry against nearby seated stores.
		if (!occupied.isEmpty())
		{
			int nearest = Integer.MAX_VALUE;
			for (int[] pt : occupied)
			{
				final int d = (int) Math.round(Math.hypot(targetX - pt[0], targetY - pt[1]));
				if (d < nearest)
				{
					nearest = d;
				}
			}
			final int observed = nearest;
			minObservedShopDist.accumulateAndGet(observed, Math::min);
		}
		
		// Face toward town plaza center so traders look natural instead of staring at walls.
		if (plazaCenter != null)
		{
			final int heading = computeHeadingToward(targetX, targetY, plazaCenter.getX(), plazaCenter.getY());
			phantom.setHeading(heading);
			phantom.broadcastPacket(new ValidateLocation(phantom));
		}
	}
	
	// ------------------------------------------------------------------ 2. Role-aware CP formation slots
	
	/**
	 * Maps any Interlude {@link PlayerClass} to its 3D CP formation role.
	 */
	public static FormationRole classifyRole(PlayerClass playerClass)
	{
		if (playerClass == null)
		{
			return FormationRole.MELEE_DD;
		}
		final PhantomConstantPartyManager.Role role = PhantomConstantPartyManager.classifyRole(playerClass);
		return classifyRole(role);
	}
	
	public static FormationRole classifyRole(PhantomConstantPartyManager.Role role)
	{
		if (role == null)
		{
			return FormationRole.MELEE_DD;
		}
		return switch (role)
		{
			case TANK -> FormationRole.TANK;
			case HEALER, BUFFER, BARD -> FormationRole.HEALER_BARD;
			case DD_ARCHER, DD_NUKER, SUMMONER -> FormationRole.RANGED_DD;
			case DD_MELEE, SPOILER -> FormationRole.MELEE_DD;
		};
	}
	
	/**
	 * Pure 2D role-aware CP formation slot calculation relative to the leader's position and L2 heading.
	 * <ul>
	 * <li>{@code TANK}: front (+45..+85 along heading, +-35 lateral)</li>
	 * <li>{@code MELEE_DD}: flanks (+-90..150 lateral, -20..+40 longitudinal)</li>
	 * <li>{@code RANGED_DD}: mid-rear (-160..-260 behind, +-80..180 lateral)</li>
	 * <li>{@code HEALER_BARD}: safe rear (-220..-330 behind, +-60..140 lateral)</li>
	 * </ul>
	 * @return {@code [x, y]} world coordinates for this formation slot
	 */
	public static int[] computeFormationOffset(int leaderX, int leaderY, int leaderHeading, FormationRole role, int slotIndex)
	{
		final int normHeading = ((leaderHeading % HEADING_MODULO) + HEADING_MODULO) % HEADING_MODULO;
		final double theta = (normHeading / (double) HEADING_MODULO) * 2.0 * Math.PI;
		final double fwdX = Math.cos(theta);
		final double fwdY = Math.sin(theta);
		final double rightX = -fwdY;
		final double rightY = fwdX;
		
		final int idx = Math.max(0, slotIndex);
		final int side = (idx % 2 == 0) ? 1 : -1;
		final int rank = idx / 2;
		
		final double forward;
		final double lateral;
		switch (role)
		{
			case TANK ->
			{
				forward = 55.0 + ((idx % 3) * 15.0); // +55..+85 ahead
				lateral = (idx == 0) ? 0.0 : (side * 35.0);
			}
			case MELEE_DD ->
			{
				forward = 25.0 - ((rank % 3) * 20.0); // +25..-15 near front-flank
				lateral = side * (100.0 + ((rank % 2) * 40.0)); // +-100..+-140 flanks
			}
			case RANGED_DD ->
			{
				forward = -(175.0 + ((rank % 3) * 35.0)); // -175..-245 mid-rear
				lateral = side * (95.0 + ((rank % 3) * 40.0)); // +-95..+-175 spread
			}
			case HEALER_BARD ->
			{
				forward = -(235.0 + ((rank % 3) * 40.0)); // -235..-315 safe rear
				lateral = side * (70.0 + ((rank % 3) * 30.0)); // +-70..+-130 spread
			}
			default ->
			{
				forward = 0.0;
				lateral = side * 110.0;
			}
		}
		final int tx = leaderX + (int) Math.round((fwdX * forward) + (rightX * lateral));
		final int ty = leaderY + (int) Math.round((fwdY * forward) + (rightY * lateral));
		return new int[]
		{
			tx,
			ty
		};
	}
	
	/**
	 * Computes a geodata-validated 3D CP formation destination for a party member following {@code leader}.
	 */
	public Location computeCpFormationTarget(Player leader, Player member, int slotIndex)
	{
		if ((leader == null) || (member == null))
		{
			return null;
		}
		final FormationRole role = classifyRole(member.getPlayerClass());
		final int[] xy = computeFormationOffset(leader.getX(), leader.getY(), leader.getHeading(), role, slotIndex);
		final GeoEngine geo = GeoEngine.getInstance();
		final int z = geo.getHeight(xy[0], xy[1], leader.getZ());
		formationSlots.incrementAndGet();
		if (geo.canMoveToTarget(leader.getX(), leader.getY(), leader.getZ(), xy[0], xy[1], z, leader.getInstanceId()))
		{
			return new Location(xy[0], xy[1], z);
		}
		// Graceful fallback: halfway between leader and slot if terrain blocks full offset.
		final int midX = (leader.getX() + xy[0]) / 2;
		final int midY = (leader.getY() + xy[1]) / 2;
		final int midZ = geo.getHeight(midX, midY, leader.getZ());
		if (geo.canMoveToTarget(leader.getX(), leader.getY(), leader.getZ(), midX, midY, midZ, leader.getInstanceId()))
		{
			return new Location(midX, midY, midZ);
		}
		return new Location(leader.getX(), leader.getY(), leader.getZ());
	}
	
	// ------------------------------------------------------------------ 3. Idle micro-turns
	
	/**
	 * Computes L2 heading strictly in {@code [0, 65535]} from {@code (fromX, fromY)} toward {@code (toX, toY)}.
	 */
	public static int computeHeadingToward(int fromX, int fromY, int toX, int toY)
	{
		final double angle = Math.atan2(toY - fromY, toX - fromX);
		int heading = (int) Math.round((angle / (2.0 * Math.PI)) * HEADING_MODULO);
		heading = ((heading % HEADING_MODULO) + HEADING_MODULO) % HEADING_MODULO;
		return heading;
	}
	
	/**
	 * Pure helper for idle micro-turn heading with optional small natural jitter, always strictly in {@code [0, 65535]}.
	 */
	public static int computeIdleFacingHeading(int currentHeading, int fromX, int fromY, Integer targetX, Integer targetY, int jitterDeg)
	{
		final int base = ((targetX != null) && (targetY != null)) ? computeHeadingToward(fromX, fromY, targetX, targetY) : currentHeading;
		final int jitterUnits = (int) Math.round((jitterDeg / 360.0) * HEADING_MODULO);
		return (((base + jitterUnits) % HEADING_MODULO) + HEADING_MODULO) % HEADING_MODULO;
	}
	
	/**
	 * Occasionally turns an idle/resting/AFK phantom in {@code MICRO} LOD toward a nearby live player or NPC.
	 * Uses a per-phantom cooldown (8..18s) so phantoms never spin robotically.
	 */
	public boolean maybeIdleMicroTurn(Player phantom, long nowMs)
	{
		if (!PhantomConfig.SPATIAL_CHOREOGRAPHY_ENABLED || (phantom == null) || !phantom.isSpawned() || (phantom.getWorldRegion() == null) || phantom.isMoving() || phantom.isInCombat() || phantom.isDead() || phantom.isInStoreMode())
		{
			return false;
		}
		if (PhantomLodManager.getInstance().evaluateTier(phantom, false) != PhantomLodManager.LodTier.MICRO)
		{
			return false;
		}
		final Long nextAllowed = _nextIdleTurnMs.get(phantom.getObjectId());
		if ((nextAllowed != null) && (nowMs < nextAllowed))
		{
			return false;
		}
		_nextIdleTurnMs.put(phantom.getObjectId(), nowMs + Rnd.get(8_000L, 18_000L));
		
		// Prefer facing a nearby live player, else a nearby NPC.
		final Player[] nearestLive = new Player[1];
		final double[] bestDist =
		{
			360.0
		};
		World.forEachVisibleObjectInRange(phantom, Player.class, 350, other ->
		{
			if ((other != phantom) && !PhantomManager.isPhantom(other))
			{
				final double d = phantom.calculateDistance2D(other);
				if (d < bestDist[0])
				{
					bestDist[0] = d;
					nearestLive[0] = other;
				}
			}
		});
		
		Integer tx = null;
		Integer ty = null;
		if (nearestLive[0] != null)
		{
			tx = nearestLive[0].getX();
			ty = nearestLive[0].getY();
		}
		else
		{
			final Npc[] nearestNpc = new Npc[1];
			final double[] bestNpcDist =
			{
				320.0
			};
			World.forEachVisibleObjectInRange(phantom, Npc.class, 300, npc ->
			{
				final double d = phantom.calculateDistance2D(npc);
				if (d < bestNpcDist[0])
				{
					bestNpcDist[0] = d;
					nearestNpc[0] = npc;
				}
			});
			if (nearestNpc[0] != null)
			{
				tx = nearestNpc[0].getX();
				ty = nearestNpc[0].getY();
			}
		}
		
		final int jitterDeg = Rnd.get(-12, 12);
		final int newHeading = computeIdleFacingHeading(phantom.getHeading(), phantom.getX(), phantom.getY(), tx, ty, jitterDeg);
		phantom.setHeading(newHeading);
		phantom.broadcastPacket(new ValidateLocation(phantom));
		idleTurns.incrementAndGet();
		return true;
	}
	
	public void forget(int phantomId)
	{
		_nextIdleTurnMs.remove(phantomId);
	}
	
	public String stats()
	{
		final int minDist = minObservedShopDist.get();
		return "choreo[shopsChecked=" + shopsChecked.get() + " relocated=" + shopsRelocated.get() + " minShopDist=" + (minDist == Integer.MAX_VALUE ? "-" : minDist) + " formations=" + formationSlots.get() + " idleTurns=" + idleTurns.get() + "]";
	}
	
	public static PhantomSpatialChoreography getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomSpatialChoreography INSTANCE = new PhantomSpatialChoreography();
	}
}
