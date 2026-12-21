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
package org.l2jmobius.gameserver.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.holders.npc.MinionList;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * Deterministic, geodata-aware spatial formation distributor for NPC minion groups (Stage 18.1 MT18-001/002).
 * <p>
 * Organizes group members across {@value #RINGS} concentric rings and {@value #SECTORS} angular sectors
 * ({@value #TOTAL_SLOTS} spatial slots) around the group leader, oriented relative to the leader's heading.
 * Candidate slots are validated against {@link GeoEngine} terrain height and movement reachability, with
 * deterministic fallback probing across adjacent sectors/rings and {@link GeoEngine#getValidLocation} when
 * corridors, corners, or cliffs block the primary slot.
 * </p>
 */
public final class NpcGroupFormation
{
	public static final int RINGS = 5;
	public static final int SECTORS = 8;
	public static final int TOTAL_SLOTS = RINGS * SECTORS;
	
	public static final int NORMAL_FOLLOW_OFFSET = 200;
	public static final int RAID_FOLLOW_OFFSET = 500;
	public static final int MIN_RADIUS = 30;
	public static final int MAX_SLOT_Z_DELTA = 128;
	public static final int MOVE_REUSE_TOLERANCE = 24;
	
	private static final int[] SECTOR_PROBE_OFFSETS =
	{
		0,
		1,
		-1,
		2,
		-2,
		3,
		-3,
		4
	};
	
	public static final class FormationSlot
	{
		private final int _x;
		private final int _y;
		private final int _z;
		private final int _slotIndex;
		private final int _ring;
		private final int _sector;
		private final boolean _fallbackUsed;
		private final boolean _pathable;
		
		public FormationSlot(int x, int y, int z, int slotIndex, int ring, int sector, boolean fallbackUsed, boolean pathable)
		{
			_x = x;
			_y = y;
			_z = z;
			_slotIndex = slotIndex;
			_ring = ring;
			_sector = sector;
			_fallbackUsed = fallbackUsed;
			_pathable = pathable;
		}
		
		public int getX()
		{
			return _x;
		}
		
		public int getY()
		{
			return _y;
		}
		
		public int getZ()
		{
			return _z;
		}
		
		public int getSlotIndex()
		{
			return _slotIndex;
		}
		
		public int getRing()
		{
			return _ring;
		}
		
		public int getSector()
		{
			return _sector;
		}
		
		public boolean isFallbackUsed()
		{
			return _fallbackUsed;
		}
		
		public boolean isPathable()
		{
			return _pathable;
		}
		
		public Location toLocation()
		{
			return new Location(_x, _y, _z);
		}
	}
	
	private NpcGroupFormation()
	{
	}
	
	/**
	 * Computes a deterministic, geodata-validated formation slot for {@code minion} around {@code leader}.
	 * @param leader the group leader
	 * @param minion the group member
	 * @param maxRadius outer formation radius (typically 200 for normal minions, 500 for raid minions)
	 * @param minRadius minimum clearance beyond collision radii (typically 30)
	 * @return a resolved {@link FormationSlot}
	 */
	public static FormationSlot computeSlot(Creature leader, Npc minion, int maxRadius, int minRadius)
	{
		final int leaderX = leader.getX();
		final int leaderY = leader.getY();
		final int leaderZ = leader.getZ();
		final int instanceId = leader.getInstanceId();
		
		final int[] indexAndSize = resolveMemberIndexAndSize(leader, minion);
		final int rawIndex = indexAndSize[0];
		final int groupSize = Math.max(1, indexAndSize[1]);
		final int slotIndex = Math.floorMod(rawIndex, TOTAL_SLOTS);
		final int primaryRing = slotIndex / SECTORS;
		final int primarySector = slotIndex % SECTORS;
		
		final int leaderCol = (int) Math.ceil(leader.getTemplate().getFCollisionRadius());
		final int minionCol = (int) Math.ceil(minion.getTemplate().getFCollisionRadius());
		final int baseMin = (maxRadius >= RAID_FOLLOW_OFFSET) ? 90 : 65;
		final int innerR = Math.min(Math.max(minRadius + leaderCol + minionCol, baseMin), Math.max(minRadius + 20, maxRadius - 25));
		final int outerR = Math.max(innerR + 20, maxRadius - 15);
		
		final double headingRad = (leader.getHeading() / 65535.0) * (2.0 * Math.PI);
		final GeoEngine geo = GeoEngine.getInstance();
		
		// Build deterministic ring probe order: primary ring first, then inner rings toward leader, then outer rings.
		final int[] ringOrder = buildRingProbeOrder(primaryRing);
		
		int primaryX = leaderX;
		int primaryY = leaderY;
		int primaryZ = leaderZ;
		boolean primaryCaptured = false;
		
		for (int rIdx = 0; rIdx < ringOrder.length; rIdx++)
		{
			final int ring = ringOrder[rIdx];
			final double radius = computeRingRadius(ring, innerR, outerR);
			final int inRingCount = Math.min(SECTORS, Math.max(1, groupSize - (ring * SECTORS)));
			final double stagger = ((ring & 1) == 1) ? (Math.PI / SECTORS) : 0.0;
			
			for (int sProbe = 0; sProbe < SECTOR_PROBE_OFFSETS.length; sProbe++)
			{
				final int sector;
				final double angle;
				if ((ring == primaryRing) && (inRingCount < SECTORS))
				{
					// Even angular spacing around the leader for small groups (2, 4, 6 members).
					final int baseSlotInRing = primarySector % inRingCount;
					if (sProbe == 0)
					{
						sector = Math.floorMod((baseSlotInRing * SECTORS) / inRingCount, SECTORS);
						// Offset by PI + PI/inRingCount so 2-member groups flank left/right behind leader.
						angle = headingRad + Math.PI + (((2.0 * Math.PI) * (baseSlotInRing + 0.5)) / inRingCount) + stagger;
					}
					else
					{
						sector = Math.floorMod(((baseSlotInRing * SECTORS) / inRingCount) + SECTOR_PROBE_OFFSETS[sProbe], SECTORS);
						angle = headingRad + Math.PI + (((2.0 * Math.PI) * sector) / SECTORS) + stagger;
					}
				}
				else
				{
					sector = Math.floorMod(primarySector + SECTOR_PROBE_OFFSETS[sProbe], SECTORS);
					angle = headingRad + Math.PI + (((2.0 * Math.PI) * sector) / SECTORS) + stagger;
				}
				
				final int cx = leaderX + (int) Math.round(Math.cos(angle) * radius);
				final int cy = leaderY + (int) Math.round(Math.sin(angle) * radius);
				final int cz = safeGetHeight(geo, cx, cy, leaderZ);
				
				if (!primaryCaptured)
				{
					primaryX = cx;
					primaryY = cy;
					primaryZ = cz;
					primaryCaptured = true;
				}
				
				if (isValidSlot(geo, leaderX, leaderY, leaderZ, cx, cy, cz, instanceId))
				{
					final boolean fallback = (rIdx > 0) || (sProbe > 0);
					return new FormationSlot(cx, cy, cz, (ring * SECTORS) + sector, ring, sector, fallback, true);
				}
			}
		}
		
		// All radial slots blocked (e.g., 1-cell narrow corridor): project primary slot via GeoEngine.getValidLocation.
		if (geo != null)
		{
			final Location valid = geo.getValidLocation(leaderX, leaderY, leaderZ, primaryX, primaryY, primaryZ, instanceId);
			if ((valid != null) && isValidSlot(geo, leaderX, leaderY, leaderZ, valid.getX(), valid.getY(), valid.getZ(), instanceId))
			{
				return new FormationSlot(valid.getX(), valid.getY(), valid.getZ(), slotIndex, primaryRing, primarySector, true, true);
			}
		}
		
		// Final safe fallback: leader's own verified position.
		return new FormationSlot(leaderX, leaderY, leaderZ, slotIndex, 0, primarySector, true, true);
	}
	
	/**
	 * Checks whether {@code minion} is already moving toward {@code slot} within {@code tolerance} units,
	 * avoiding redundant {@code moveTo} packet broadcasts on consecutive AI ticks.
	 * @param minion the moving NPC
	 * @param slot the target formation slot
	 * @param tolerance distance tolerance in world units
	 * @return {@code true} if already moving to the same slot
	 */
	public static boolean isAlreadyMovingToSlot(Npc minion, FormationSlot slot, int tolerance)
	{
		if ((minion == null) || (slot == null) || !minion.isMoving())
		{
			return false;
		}
		final long dx = (long) minion.getXdestination() - slot.getX();
		final long dy = (long) minion.getYdestination() - slot.getY();
		return ((dx * dx) + (dy * dy)) <= ((long) tolerance * tolerance);
	}
	
	private static int[] resolveMemberIndexAndSize(Creature leader, Npc minion)
	{
		if (leader instanceof Monster)
		{
			final Monster master = (Monster) leader;
			if (master.hasMinions())
			{
				final MinionList list = master.getMinionList();
				if (list != null)
				{
					final List<Monster> alive = new ArrayList<>();
					for (Monster m : list.getSpawnedMinions())
					{
						if ((m != null) && !m.isDead())
						{
							alive.add(m);
						}
					}
					alive.sort(Comparator.comparingInt(Monster::getObjectId));
					for (int i = 0; i < alive.size(); i++)
					{
						if (alive.get(i) == minion)
						{
							return new int[]
							{
								i,
								alive.size()
							};
						}
					}
					// Minion is being initialized before onMinionSpawn() adds it to _spawnedMinions.
					return new int[]
					{
						alive.size(),
						alive.size() + 1
					};
				}
			}
		}
		return new int[]
		{
			Math.floorMod(minion.getObjectId(), TOTAL_SLOTS),
			1
		};
	}
	
	private static double computeRingRadius(int ring, int innerR, int outerR)
	{
		if (RINGS <= 1)
		{
			return innerR;
		}
		final int clamped = Math.max(0, Math.min(RINGS - 1, ring));
		return innerR + (((double) (outerR - innerR) * clamped) / (RINGS - 1));
	}
	
	private static int[] buildRingProbeOrder(int primaryRing)
	{
		final int[] order = new int[RINGS];
		int idx = 0;
		order[idx++] = primaryRing;
		for (int r = primaryRing - 1; r >= 0; r--)
		{
			order[idx++] = r;
		}
		for (int r = primaryRing + 1; r < RINGS; r++)
		{
			order[idx++] = r;
		}
		return order;
	}
	
	private static int safeGetHeight(GeoEngine geo, int x, int y, int z)
	{
		if (geo == null)
		{
			return z;
		}
		try
		{
			return geo.getHeight(x, y, z);
		}
		catch (Exception e)
		{
			return z;
		}
	}
	
	private static boolean isValidSlot(GeoEngine geo, int lx, int ly, int lz, int cx, int cy, int cz, int instanceId)
	{
		if (Math.abs(cz - lz) > MAX_SLOT_Z_DELTA)
		{
			return false;
		}
		if (geo == null)
		{
			return true;
		}
		try
		{
			return geo.canMoveToTarget(lx, ly, lz, cx, cy, cz, instanceId);
		}
		catch (Exception e)
		{
			return true;
		}
	}
}
