/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.Teleporter;
import org.l2jmobius.gameserver.entity.actor.instance.Warehouse;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * World knowledge of the phantoms: race villages, the nearest town, the NPCs of a town (shops, warehouse, gatekeeper, newbie guide) they walk to,
 * and a cheap index of monster positions and levels (rebuilt every few minutes) for "where are monsters of my level near here".
 */
public final class PhantomWorld
{
	/** Town keys of the race villages (Phantom.ini Towns). */
	private static final Map<Race, String> RACE_VILLAGE = Map.of(Race.HUMAN, "talkingisland", Race.ELF, "elven", Race.DARK_ELF, "darkelven", Race.ORC, "orc", Race.DWARF, "dwarven");
	private static final int[] NEWBIE_GUIDES =
	{
		30598,
		30599,
		30600,
		30601,
		30602,
		31076,
		31077
	};
	
	public enum Poi
	{
		SHOP,
		WAREHOUSE,
		GATEKEEPER,
		GUIDE
	}
	
	/** One indexed monster: x, y, z, level. */
	public record Mob(int x, int y, int z, int level)
	{
	}
	
	private static final Map<String, Map<Poi, List<Location>>> POIS = new ConcurrentHashMap<>();
	private static volatile List<Mob> _mobs = Collections.emptyList();
	private static volatile long _mobsAt;
	
	private PhantomWorld()
	{
	}
	
	public static String raceVillage(Race race)
	{
		final String v = RACE_VILLAGE.get(race);
		return (v != null) && PhantomConfig.TOWNS.containsKey(v) ? v : null;
	}
	
	public static boolean isRaceVillage(String town)
	{
		return (town != null) && RACE_VILLAGE.containsValue(town);
	}
	
	/**
	 * Towns a phantom of this race and level calls home: below MainTownLevel its own race village (and Talking Island / Gludin for humans), later
	 * any big town or its own village. Other races' villages never.
	 * @param race the race
	 * @param level the level
	 * @param town a town key
	 * @return true if allowed
	 */
	public static boolean townAllowed(Race race, int level, String town)
	{
		final String own = raceVillage(race);
		if (town.equals(own))
		{
			return true;
		}
		if (isRaceVillage(town))
		{
			return false;
		}
		if (level < PhantomConfig.MAIN_TOWN_LEVEL)
		{
			return (race == Race.HUMAN) && "gludin".equals(town);
		}
		return true;
	}
	
	/** @return the nearest allowed town to the point (falls back to the race village). */
	public static String nearestTown(Race race, int level, int x, int y)
	{
		String best = null;
		double bestDist = Double.MAX_VALUE;
		for (Map.Entry<String, Location> e : PhantomConfig.TOWNS.entrySet())
		{
			if (!townAllowed(race, level, e.getKey()))
			{
				continue;
			}
			final double d = Math.hypot(e.getValue().getX() - x, e.getValue().getY() - y);
			if (d < bestDist)
			{
				bestDist = d;
				best = e.getKey();
			}
		}
		if (best == null)
		{
			best = raceVillage(race);
		}
		return best != null ? best : PhantomConfig.townNames().get(0);
	}
	
	// ------------------------------------------------------------------ town NPCs
	
	/**
	 * @param town a town key
	 * @param poi the kind of NPC
	 * @return the positions of such NPCs within 3000 of the town point (computed once)
	 */
	public static List<Location> pois(String town, Poi poi)
	{
		final Map<Poi, List<Location>> map = POIS.computeIfAbsent(town, PhantomWorld::scanPois);
		return map.getOrDefault(poi, Collections.emptyList());
	}
	
	private static Map<Poi, List<Location>> scanPois(String town)
	{
		final Map<Poi, List<Location>> map = new ConcurrentHashMap<>();
		final Location c = PhantomConfig.TOWNS.get(town);
		if (c == null)
		{
			return map;
		}
		for (WorldObject obj : World.getVisibleObjects())
		{
			if (!(obj instanceof Npc npc) || (obj instanceof Monster))
			{
				continue;
			}
			if ((Math.hypot(npc.getX() - c.getX(), npc.getY() - c.getY()) > 3000) || (Math.abs(npc.getZ() - c.getZ()) > 600))
			{
				continue;
			}
			Poi kind = null;
			if (npc instanceof Teleporter)
			{
				kind = Poi.GATEKEEPER;
			}
			else if (npc instanceof Warehouse)
			{
				kind = Poi.WAREHOUSE;
			}
			else if (npc instanceof Merchant)
			{
				kind = Poi.SHOP;
			}
			else
			{
				for (int id : NEWBIE_GUIDES)
				{
					if (npc.getId() == id)
					{
						kind = Poi.GUIDE;
						break;
					}
				}
			}
			if (kind != null)
			{
				map.computeIfAbsent(kind, k -> new ArrayList<>()).add(new Location(npc.getX(), npc.getY(), npc.getZ()));
			}
		}
		return map;
	}
	
	/**
	 * A standing point in front of an NPC (a few steps away, reachable in a straight line from the NPC).
	 * @param npc the NPC position
	 * @return the point
	 */
	public static Location standNear(Location npc)
	{
		for (int i = 0; i < 8; i++)
		{
			final double a = Rnd.nextDouble() * Math.PI * 2;
			final int r = Rnd.get(60, 130);
			final int x = npc.getX() + (int) (Math.cos(a) * r);
			final int y = npc.getY() + (int) (Math.sin(a) * r);
			final int z = GeoEngine.getInstance().getHeight(x, y, npc.getZ());
			if ((Math.abs(z - npc.getZ()) < 100) && GeoEngine.getInstance().canMoveToTarget(npc.getX(), npc.getY(), npc.getZ(), x, y, z, 0))
			{
				return new Location(x, y, z);
			}
		}
		return npc;
	}
	
	/** @return the closest NPC of that kind to the point, or null */
	public static Location closest(String town, Poi poi, int x, int y)
	{
		Location best = null;
		double bestDist = Double.MAX_VALUE;
		for (Location l : pois(town, poi))
		{
			final double d = Math.hypot(l.getX() - x, l.getY() - y);
			if (d < bestDist)
			{
				bestDist = d;
				best = l;
			}
		}
		return best;
	}
	
	// ------------------------------------------------------------------ monster index
	
	/** @return positions and levels of the live non-raid monsters (refreshed every 3 minutes). */
	public static List<Mob> mobs()
	{
		final long now = System.currentTimeMillis();
		if ((now - _mobsAt) > 180_000)
		{
			synchronized (PhantomWorld.class)
			{
				if ((now - _mobsAt) > 180_000)
				{
					final List<Mob> list = new ArrayList<>();
					for (WorldObject obj : World.getVisibleObjects())
					{
						if ((obj instanceof Monster mob) && !mob.isRaid() && !mob.isRaidMinion() && !mob.isDead() && mob.isTargetable() && (mob.getLevel() > 0))
						{
							list.add(new Mob(mob.getX(), mob.getY(), mob.getZ(), mob.getLevel()));
						}
					}
					_mobs = list;
					_mobsAt = now;
				}
			}
		}
		return _mobs;
	}
	
	/**
	 * Monsters for a level around a point.
	 * @param x centre x
	 * @param y centre y
	 * @param z centre z
	 * @param radius search radius
	 * @param minLevel lowest monster level
	 * @param maxLevel highest monster level
	 * @return the fitting monsters, nearest first
	 */
	public static List<Mob> mobsNear(int x, int y, int z, int radius, int minLevel, int maxLevel)
	{
		final List<Mob> result = new ArrayList<>();
		final long r2 = (long) radius * radius;
		for (Mob m : mobs())
		{
			final long dx = m.x() - x;
			final long dy = m.y() - y;
			if ((((dx * dx) + (dy * dy)) <= r2) && (Math.abs(m.z() - z) < 1200) && (m.level() >= minLevel) && (m.level() <= maxLevel))
			{
				result.add(m);
			}
		}
		result.sort((a, b) -> Long.compare(dist2(a, x, y), dist2(b, x, y)));
		return result;
	}
	
	private static long dist2(Mob m, int x, int y)
	{
		final long dx = m.x() - x;
		final long dy = m.y() - y;
		return (dx * dx) + (dy * dy);
	}
	
	// ------------------------------------------------------------------ bad places (shared by all phantoms)
	
	private static final Map<Long, Long> BAD = new ConcurrentHashMap<>();
	private static final int BAD_CELL = 400;
	
	private static long cell(int x, int y)
	{
		return (((long) Math.floorDiv(x, BAD_CELL)) << 32) ^ (Math.floorDiv(y, BAD_CELL) & 0xffffffffL);
	}
	
	/**
	 * A phantom could not get to a place (no path, or no progress for a long time): every phantom avoids it for BadPlaceHours, and it is written
	 * to log/phantom_stuck.log (from, to, reason) to fix the geodata or routes later.
	 * @param who the phantom name
	 * @param fromX where it got stuck
	 * @param fromY where it got stuck
	 * @param fromZ where it got stuck
	 * @param to the destination
	 * @param reason short reason
	 */
	public static void markBad(String who, int fromX, int fromY, int fromZ, Location to, String reason)
	{
		final long until = System.currentTimeMillis() + (PhantomConfig.BAD_PLACE_HOURS * 3_600_000L);
		if (to != null)
		{
			BAD.put(cell(to.getX(), to.getY()), until);
		}
		STUCK_COUNT.incrementAndGet();
		final String line = java.time.LocalDateTime.now().withNano(0) + "\t" + who + "\t" + reason + "\tfrom " + fromX + "," + fromY + "," + fromZ + "\tto " + (to == null ? "-" : to.getX() + "," + to.getY() + "," + to.getZ()) + System.lineSeparator();
		try
		{
			java.nio.file.Files.writeString(java.nio.file.Paths.get("./log/phantom_stuck.log"), line, java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		}
		catch (Exception e)
		{
			// Logging only.
		}
	}
	
	public static final java.util.concurrent.atomic.AtomicLong STUCK_COUNT = new java.util.concurrent.atomic.AtomicLong();
	
	/** @return true if a phantom recently could not get to this place */
	public static boolean isBad(int x, int y)
	{
		if (BAD.isEmpty())
		{
			return false;
		}
		final Long until = BAD.get(cell(x, y));
		if (until == null)
		{
			return false;
		}
		if (until < System.currentTimeMillis())
		{
			BAD.remove(cell(x, y));
			return false;
		}
		return true;
	}
	
	public static int badCount()
	{
		return BAD.size();
	}
	
	public static void clear()
	{
		POIS.clear();
		_mobsAt = 0;
	}
}
