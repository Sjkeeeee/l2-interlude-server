/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;

/**
 * Farm spots. Primary source: the knowledge base tables (data/phantom/zones.tsv + spots.tsv: hunting zones with level ranges, taken from the
 * owner's aCis phantom KB). Each zone is anchored on real monsters of the live world (a spawned monster near the zone centre with a fitting level),
 * so the phantom never walks to a point inside a wall. Fallback: clusters of live monsters (grid cells) by average level.
 */
public final class PhantomSpots
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSpots.class.getName());
	
	public record Zone(String key, String nameRu, int minLevel, int maxLevel, Location center)
	{
	}
	
	public record SpotRule(int from, int to, String zoneKey, String archetype)
	{
	}
	
	/** A place to farm: an anchor monster position and the level band of the monsters around it. */
	public record Spot(String key, String nameRu, Location anchor, int minLevel, int maxLevel, List<Location> via)
	{
		public Spot(String key, String nameRu, Location anchor, int minLevel, int maxLevel)
		{
			this(key, nameRu, anchor, minLevel, maxLevel, List.of());
		}
	}
	
	/** A levelling route row of data/phantom/routes.tsv. */
	public record Route(String town, int from, int to, String zoneKey, List<Location> via)
	{
	}
	
	private static final List<Route> ROUTES = new ArrayList<>();
	
	private static final Map<String, Zone> ZONES = new HashMap<>();
	private static final List<SpotRule> RULES = new ArrayList<>();
	/** zone key -> anchor positions of live monsters (computed lazily, empty list = no monsters found). */
	private static final Map<String, List<int[]>> ANCHORS = new ConcurrentHashMap<>();
	private static volatile List<Spot> _clusters;
	
	private PhantomSpots()
	{
	}
	
	public static void load()
	{
		ZONES.clear();
		RULES.clear();
		ANCHORS.clear();
		_clusters = null;
		for (String[] f : readTsv(Paths.get("./data/phantom/zones.tsv")))
		{
			// key en ru minLv maxLv x,y,z mobs nearestTownRu
			if (f.length < 6)
			{
				continue;
			}
			try
			{
				final String[] xyz = f[5].split(",");
				ZONES.put(f[0], new Zone(f[0], f[2].isEmpty() ? f[1] : f[2], Integer.parseInt(f[3]), Integer.parseInt(f[4]), new Location(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]))));
			}
			catch (Exception e)
			{
				// Skip a broken row.
			}
		}
		for (String[] f : readTsv(Paths.get("./data/phantom/spots.tsv")))
		{
			// from to zoneKey archetype whyRu
			if (f.length < 4)
			{
				continue;
			}
			try
			{
				RULES.add(new SpotRule(Integer.parseInt(f[0]), Integer.parseInt(f[1]), f[2], f[3]));
			}
			catch (Exception e)
			{
				// Skip a broken row.
			}
		}
		ROUTES.clear();
		for (String[] f : readTsv(Paths.get("./data/phantom/routes.tsv")))
		{
			// town fromLv toLv zoneKey via
			if (f.length < 4)
			{
				continue;
			}
			try
			{
				final List<Location> via = new ArrayList<>();
				if ((f.length > 4) && !f[4].isBlank())
				{
					for (String p : f[4].split(";"))
					{
						final String[] xyz = p.trim().split(",");
						via.add(new Location(Integer.parseInt(xyz[0].trim()), Integer.parseInt(xyz[1].trim()), Integer.parseInt(xyz[2].trim())));
					}
				}
				ROUTES.add(new Route(f[0].trim().toLowerCase(), Integer.parseInt(f[1].trim()), Integer.parseInt(f[2].trim()), f[3].trim(), via));
			}
			catch (Exception e)
			{
				// Skip a broken row.
			}
		}
		LOGGER.info("Phantoms: loaded " + ZONES.size() + " hunting zones, " + RULES.size() + " spot rules and " + ROUTES.size() + " levelling routes.");
	}
	
	private static List<String[]> readTsv(Path path)
	{
		final List<String[]> rows = new ArrayList<>();
		if (!Files.exists(path))
		{
			LOGGER.warning("Phantoms: missing " + path);
			return rows;
		}
		try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8))
		{
			String line;
			while ((line = r.readLine()) != null)
			{
				if (line.isBlank() || line.startsWith("#"))
				{
					continue;
				}
				rows.add(line.split("\t", -1));
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: couldn't read " + path + ": " + e.getMessage());
		}
		return rows;
	}
	
	/**
	 * @param level the phantom level
	 * @param archetype the phantom combat archetype (tank, warrior, dagger, archer, nuker, healer, ...)
	 * @return a farm spot for the level, or null
	 */
	public static Spot pick(int level, String archetype)
	{
		final List<String> keys = new ArrayList<>();
		for (SpotRule r : RULES)
		{
			if ((level >= r.from()) && (level <= r.to()) && ("any".equals(r.archetype()) || r.archetype().equals(archetype)) && ZONES.containsKey(r.zoneKey()) && isOpen(ZONES.get(r.zoneKey())))
			{
				keys.add(r.zoneKey());
			}
		}
		if (keys.isEmpty())
		{
			for (Zone z : ZONES.values())
			{
				if ((level >= (z.minLevel() - 2)) && (level <= (z.maxLevel() + 2)) && isOpen(z))
				{
					keys.add(z.key());
				}
			}
		}
		
		// Try a few random KB zones; each needs live monsters of a fitting level around its centre.
		for (int i = 0; (i < 6) && !keys.isEmpty(); i++)
		{
			final String key = keys.remove(Rnd.get(keys.size()));
			final Zone zone = ZONES.get(key);
			final List<int[]> anchors = anchorsFor(zone, level);
			anchors.removeIf(a -> org.l2jmobius.gameserver.custom.stage.ServerStage.isLocationClosed(a[0], a[1], a[2]) != null);
			if (!anchors.isEmpty())
			{
				final int[] a = anchors.get(Rnd.get(anchors.size()));
				return new Spot(zone.key(), zone.nameRu(), new Location(a[0], a[1], a[2]), Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW), level + PhantomConfig.FARM_LEVEL_ABOVE);
			}
		}
		
		// Extra candidates: validated Dot KB locations, only when the tuned zones above found nothing.
		final Spot kb = knowledgeBaseSpot(level);
		if (kb != null)
		{
			return kb;
		}
		
		// Fallback: live monster clusters.
		final List<Spot> fitting = new ArrayList<>();
		for (Spot s : clusters())
		{
			if ((s.minLevel() >= (level - PhantomConfig.FARM_LEVEL_BELOW)) && (s.minLevel() <= (level + PhantomConfig.FARM_LEVEL_ABOVE)) && pointOpen(s.anchor()))
			{
				fitting.add(s);
			}
		}
		return fitting.isEmpty() ? null : fitting.get(Rnd.get(fitting.size()));
	}
	
	/**
	 * The natural route of a levelling player: monsters of the level around where it is (the newbie area of its race at first), then the hunting
	 * zones nearest to it (the next area over), later any zone of the level, nearest ones first.
	 * @param level the phantom level
	 * @param archetype the combat archetype
	 * @param x where it is now
	 * @param y where it is now
	 * @param z where it is now
	 * @param attempt 0 for the first try; later tries widen the search
	 * @return a spot, or null
	 */
	public static Spot pickNear(String town, int level, String archetype, int x, int y, int z, int attempt)
	{
		final int minLv = (level >= 3) ? Math.max(1, level - 1) : Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW);
		final int maxLv = (level < 10) ? Math.min(level + 2, level + PhantomConfig.FARM_LEVEL_ABOVE) : (level + PhantomConfig.FARM_LEVEL_ABOVE);
		Spot spot = null;
		if (level < 6)
		{
			spot = local(level, minLv, maxLv, x, y, z, attempt);
			if (spot == null)
			{
				spot = route(town, level, attempt);
			}
			if (spot == null)
			{
				spot = nearestZone(level, archetype, x, y, 30000, attempt);
			}
		}
		else if (level < PhantomConfig.MAIN_TOWN_LEVEL)
		{
			spot = route(town, level, attempt);
			if (spot == null)
			{
				spot = nearestZone(level, archetype, x, y, 30000, attempt);
			}
			if (spot == null)
			{
				spot = local(level, minLv, maxLv, x, y, z, attempt + 2);
			}
		}
		else
		{
			spot = nearestZone(level, archetype, x, y, Integer.MAX_VALUE, attempt);
		}
		if (spot == null)
		{
			spot = pick(level, archetype);
		}
		return spot;
	}

	/** Pick a remote hunting zone (route -> nearestZone -> pick), skipping local() pockets. */
	public static Spot pickRemote(String town, int level, String archetype, int x, int y, int attempt)
	{
		Spot spot = route(town, level, attempt);
		if (spot == null)
		{
			spot = nearestZone(level, archetype, x, y, 30000, attempt);
		}
		if (spot == null)
		{
			spot = pick(level, archetype);
		}
		return spot;
	}
	
	/** A zone of the home village's levelling route (routes.tsv) for the level. */
	private static Spot route(String town, int level, int attempt)
	{
		final List<Route> fit = new ArrayList<>();
		for (Route r : ROUTES)
		{
			if (r.town().equals(town) && (level >= r.from()) && (level <= r.to()) && ZONES.containsKey(r.zoneKey()) && isOpen(ZONES.get(r.zoneKey())))
			{
				fit.add(r);
			}
		}
		while (!fit.isEmpty())
		{
			final Route r = fit.remove(Rnd.get(fit.size()));
			final Zone zone = ZONES.get(r.zoneKey());
			final List<int[]> anchors = anchorsFor(zone, level);
			anchors.removeIf(a -> PhantomWorld.isBad(a[0], a[1]) || (org.l2jmobius.gameserver.custom.stage.ServerStage.isLocationClosed(a[0], a[1], a[2]) != null));
			final int[] a = pickLiveAnchor(anchors, level);
			if (a != null)
			{
				return new Spot(zone.key(), zone.nameRu(), new Location(a[0], a[1], a[2]), Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW), level + PhantomConfig.FARM_LEVEL_ABOVE, r.via());
			}
		}
		return null;
	}
	
	/** Monsters of the level around the point: a random one of the nearest few is the anchor (phantoms spread over the area). */
	/** True if (tx,ty,tz) is on a similar elevation and has a walkable PathFinding route within maxPathLen. */
	public static boolean isShortReachablePath(int x, int y, int z, int tx, int ty, int tz, double maxPathLen)
	{
		if ((Math.abs(tz - z) > 450) || (Math.hypot(tx - x, ty - y) > maxPathLen))
		{
			return false;
		}
		final List<org.l2jmobius.gameserver.geoengine.pathfinding.GeoLocation> path = org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding.getInstance().findPath(x, y, z, tx, ty, tz, 0, true);
		if ((path == null) || path.isEmpty())
		{
			return false;
		}
		double len = 0;
		int px = x;
		int py = y;
		for (org.l2jmobius.gameserver.geoengine.pathfinding.GeoLocation g : path)
		{
			len += Math.hypot(g.getX() - px, g.getY() - py);
			if (len > maxPathLen)
			{
				return false;
			}
			px = g.getX();
			py = g.getY();
		}
		return true;
	}

	/** Picks a random anchor that currently has at least one alive, visible, reachable monster in [minLv..maxLv]. */
	private static int[] pickLiveAnchor(List<int[]> anchors, int level)
	{
		if (anchors.isEmpty())
		{
			return null;
		}
		final int minLv = (level >= 4) ? Math.max(1, level - 2) : Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW);
		final int maxLv = level + PhantomConfig.FARM_LEVEL_ABOVE;
		final int tries = Math.min(10, anchors.size());
		for (int i = 0; i < tries; i++)
		{
			final int[] a = anchors.get(Rnd.get(anchors.size()));
			if (hasLiveMonsterNear(a[0], a[1], a[2], 900, minLv, maxLv))
			{
				return a;
			}
		}
		return null;
	}

	/** True if at least one alive, non-raid, targetable Monster in [minLv..maxLv] is currently spawned near (x,y,z). */
	private static boolean hasLiveMonsterNear(int x, int y, int z, int radius, int minLv, int maxLv)
	{
		final org.l2jmobius.gameserver.entity.WorldRegion center = World.getRegion(x, y, z);
		if (center == null)
		{
			return true;
		}
		final long r2 = (long) radius * radius;
		for (org.l2jmobius.gameserver.entity.WorldRegion reg : center.getSurroundingRegions())
		{
			for (WorldObject obj : reg.getVisibleObjects())
			{
				if (!(obj instanceof Monster mob) || mob.isDead() || mob.isRaid() || mob.isRaidMinion() || !mob.isSpawned() || !mob.isTargetable() || (mob.getTarget() != null) || (mob.getCurrentHp() < mob.getMaxHp()))
				{
					continue;
				}
				final int ml = mob.getLevel();
				if ((ml < minLv) || (ml > maxLv) || (Math.abs(mob.getZ() - z) > 400))
				{
					continue;
				}
				final long dx = mob.getX() - x;
				final long dy = mob.getY() - y;
				if (((dx * dx) + (dy * dy)) <= r2)
				{
					final boolean inPeace = org.l2jmobius.gameserver.managers.ZoneManager.getInstance().getZones(mob.getX(), mob.getY(), mob.getZ()).stream().anyMatch(zo -> zo instanceof org.l2jmobius.gameserver.entity.zone.type.PeaceZone);
					if (!inPeace && org.l2jmobius.gameserver.geoengine.GeoEngine.getInstance().canSeeTarget(x, y, z, mob.getX(), mob.getY(), mob.getZ()) && org.l2jmobius.gameserver.geoengine.GeoEngine.getInstance().canMoveToTarget(x, y, z, mob.getX(), mob.getY(), mob.getZ(), 0))
					{
						return true;
					}
				}
			}
		}
		return false;
	}

	private static Spot local(int level, int minLv, int maxLv, int x, int y, int z, int attempt)
	{
		final int[] radii = (level < 10)
			? new int[] { 2500, 4500, 6500 }
			: new int[] { 3000, 5500, 9000, 14000 };
		final double maxPathLen = (level < 10) ? 7000.0 : (PhantomConfig.WALK_MAX_DISTANCE * 1.25);
		for (int i = Math.min(attempt, radii.length - 1); i < radii.length; i++)
		{
			final List<PhantomWorld.Mob> mobs = PhantomWorld.mobsNear(x, y, z, radii[i], minLv, maxLv);
			mobs.removeIf(m -> PhantomWorld.isBad(m.x(), m.y()) || (Math.abs(m.z() - z) > 450) || org.l2jmobius.gameserver.managers.ZoneManager.getInstance().getZones(m.x(), m.y(), m.z()).stream().anyMatch(zo -> zo instanceof org.l2jmobius.gameserver.entity.zone.type.PeaceZone));
			if (mobs.size() < 4)
			{
				continue;
			}
			final int pool = Math.min(mobs.size(), 12 + (attempt * 6));
			for (int tries = 0; tries < Math.min(6, pool); tries++)
			{
				final PhantomWorld.Mob m = mobs.get(Rnd.get(pool));
				final Location anchor = new Location(m.x(), m.y(), m.z());
				if (!pointOpen(anchor) || !hasLiveMonsterNear(m.x(), m.y(), m.z(), 800, minLv, maxLv) || !isShortReachablePath(x, y, z, m.x(), m.y(), m.z(), maxPathLen))
				{
					continue;
				}
				return new Spot("local", null, anchor, Math.max(minLv, m.level() - 1), Math.max(m.level(), m.level() + 1));
			}
		}
		return null;
	}
	
	/** KB hunting zones for the level within maxDistance, one of the 3 nearest (nearest first on the first attempt). */
	private static Spot nearestZone(int level, String archetype, int x, int y, int maxDistance, int attempt)
	{
		final List<String> keys = new ArrayList<>();
		for (SpotRule r : RULES)
		{
			if ((level >= r.from()) && (level <= r.to()) && ("any".equals(r.archetype()) || r.archetype().equals(archetype)) && ZONES.containsKey(r.zoneKey()) && isOpen(ZONES.get(r.zoneKey())) && !keys.contains(r.zoneKey()))
			{
				keys.add(r.zoneKey());
			}
		}
		for (Zone z : ZONES.values())
		{
			if ((level >= (z.minLevel() - 1)) && (level <= (z.maxLevel() + 2)) && isOpen(z) && !keys.contains(z.key()))
			{
				keys.add(z.key());
			}
		}
		keys.removeIf(k -> Math.hypot(ZONES.get(k).center().getX() - x, ZONES.get(k).center().getY() - y) > maxDistance);
		keys.sort(Comparator.comparingDouble(k -> Math.hypot(ZONES.get(k).center().getX() - x, ZONES.get(k).center().getY() - y)));
		final int window = Math.min(keys.size(), 3 + attempt);
		final List<String> near = new ArrayList<>(keys.subList(0, window));
		while (!near.isEmpty())
		{
			final String key = near.remove(attempt == 0 ? 0 : Rnd.get(near.size()));
			final Zone zone = ZONES.get(key);
			final List<int[]> anchors = anchorsFor(zone, level);
			anchors.removeIf(a -> PhantomWorld.isBad(a[0], a[1]) || (org.l2jmobius.gameserver.custom.stage.ServerStage.isLocationClosed(a[0], a[1], a[2]) != null));
			final int[] a = pickLiveAnchor(anchors, level);
			if (a != null)
			{
				return new Spot(zone.key(), zone.nameRu(), new Location(a[0], a[1], a[2]), Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW), level + PhantomConfig.FARM_LEVEL_ABOVE);
			}
		}
		return null;
	}
	
	/** A validated KB location for the level (anchor checked to be open), or null. */
	private static Spot knowledgeBaseSpot(int level)
	{
		final List<PhantomKnowledgeBase.KbSpot> kb = new ArrayList<>(PhantomKnowledgeBase.getInstance().spotsForLevel(level));
		while (!kb.isEmpty())
		{
			final PhantomKnowledgeBase.KbSpot s = kb.remove(Rnd.get(kb.size()));
			final Location anchor = s.anchor();
			if (PhantomWorld.isBad(anchor.getX(), anchor.getY()) || !pointOpen(anchor))
			{
				continue;
			}
			return new Spot("kb_" + s.row(), s.name(), anchor, Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW), level + PhantomConfig.FARM_LEVEL_ABOVE);
		}
		return null;
	}
	
	private static boolean isOpen(Zone zone)
	{
		return PhantomStage.zoneOpen(zone.key(), zone.minLevel());
	}
	
	/** @return false if the point is within 4000 of the centre of a zone closed by the current stage. */
	public static boolean pointOpen(Location loc)
	{
		if (org.l2jmobius.gameserver.custom.stage.ServerStage.isLocationClosed(loc.getX(), loc.getY(), loc.getZ()) != null)
		{
			return false;
		}
		if (!PhantomStage.enabled())
		{
			return true;
		}
		for (Zone z : ZONES.values())
		{
			if (!isOpen(z) && (Math.hypot(loc.getX() - z.center().getX(), loc.getY() - z.center().getY()) < 4000))
			{
				return false;
			}
		}
		return true;
	}
	
	/** @return the zone with that key, or null. */
	public static Zone zone(String key)
	{
		return ZONES.get(key);
	}
	
	/** Returns the nearest known hunting zone to (x, y), or null if zones are not loaded. */
	public static Zone nearestZoneByCoords(int x, int y)
	{
		Zone best = null;
		double bestDistSq = Double.MAX_VALUE;
		for (Zone z : ZONES.values())
		{
			if ((z == null) || (z.center() == null))
			{
				continue;
			}
			final double dx = z.center().getX() - x;
			final double dy = z.center().getY() - y;
			final double d2 = (dx * dx) + (dy * dy);
			if (d2 < bestDistSq)
			{
				bestDistSq = d2;
				best = z;
			}
		}
		return best;
	}
	
	private static List<int[]> anchorsFor(Zone zone, int level)
	{
		final List<int[]> all = ANCHORS.computeIfAbsent(zone.key(), k -> scan(zone));
		final int minLv = (level >= 4) ? Math.max(1, level - 2) : Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW);
		final List<int[]> fit = new ArrayList<>();
		for (int[] a : all)
		{
			if ((a[3] >= minLv) && (a[3] <= (level + PhantomConfig.FARM_LEVEL_ABOVE)))
			{
				fit.add(a);
			}
		}
		return fit;
	}
	
	/** Monster positions (x, y, z, level) within 4000 of the zone centre. */
	private static List<int[]> scan(Zone zone)
	{
		final List<int[]> result = new ArrayList<>();
		for (WorldObject obj : World.getVisibleObjects())
		{
			if (!(obj instanceof Monster mob) || mob.isRaid() || mob.isRaidMinion() || mob.isDead() || org.l2jmobius.gameserver.managers.ZoneManager.getInstance().getZones(mob.getX(), mob.getY(), mob.getZ()).stream().anyMatch(zo -> zo instanceof org.l2jmobius.gameserver.entity.zone.type.PeaceZone))
			{
				continue;
			}
			final long dx = mob.getX() - zone.center().getX();
			final long dy = mob.getY() - zone.center().getY();
			if (((dx * dx) + (dy * dy)) > (4000L * 4000L) || (Math.abs(mob.getZ() - zone.center().getZ()) > 1500))
			{
				continue;
			}
			result.add(new int[]
			{
				mob.getX(),
				mob.getY(),
				mob.getZ(),
				mob.getLevel()
			});
		}
		return result;
	}
	
	/** Grid cells (3000x3000) with at least 6 non-raid monsters; anchor = the monster closest to the cell average. */
	private static List<Spot> clusters()
	{
		List<Spot> spots = _clusters;
		if (spots != null)
		{
			return spots;
		}
		synchronized (PhantomSpots.class)
		{
			if (_clusters != null)
			{
				return _clusters;
			}
			final int cell = 3000;
			final Map<Long, List<Monster>> cells = new HashMap<>();
			for (WorldObject obj : World.getVisibleObjects())
			{
				if (!(obj instanceof Monster mob) || mob.isRaid() || mob.isRaidMinion() || mob.isDead() || (mob.getLevel() < 1) || (mob.getLevel() > 80))
				{
					continue;
				}
				final long key = (((long) Math.floorDiv(mob.getX(), cell)) << 32) ^ (Math.floorDiv(mob.getY(), cell) & 0xffffffffL);
				cells.computeIfAbsent(key, k -> new ArrayList<>()).add(mob);
			}
			final List<Spot> result = new ArrayList<>();
			for (List<Monster> mobs : cells.values())
			{
				if (mobs.size() < 6)
				{
					continue;
				}
				long sx = 0;
				long sy = 0;
				long sl = 0;
				for (Monster m : mobs)
				{
					sx += m.getX();
					sy += m.getY();
					sl += m.getLevel();
				}
				final int ax = (int) (sx / mobs.size());
				final int ay = (int) (sy / mobs.size());
				final int avg = (int) Math.round((double) sl / mobs.size());
				final Monster anchor = mobs.stream().min(Comparator.comparingDouble(m -> Math.hypot(m.getX() - ax, m.getY() - ay))).get();
				result.add(new Spot("cluster", null, new Location(anchor.getX(), anchor.getY(), anchor.getZ()), avg, avg));
			}
			LOGGER.info("Phantoms: indexed " + result.size() + " monster clusters.");
			_clusters = result;
			return result;
		}
	}
	
	public static int zoneCount()
	{
		return ZONES.size();
	}
}
