/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.DungeonGatekeeper;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** A stock Ziggurat pair and a combat room in the same dungeon. */
public enum PhantomCatacombRoute
{
	HERETIC("cata-heretic", 30, 39, 0, 31114, new Location(42608, 143952, -5379),
		new Location(-53174, -250275, -7911), new Location(-51028, -249533, -7867), 31120, new Location(-52832, -250272, -7905), new Location(42514, 143917, -5385)),
	BRANDED("cata-branded", 40, 50, 1, 31115, new Location(45808, 170304, -4979),
		new Location(46217, 170290, -4971), new Location(49040, 170300, -4976), 31121, new Location(46576, 170304, -4977), new Location(45770, 170299, -4985)),
	APOSTATE("cata-apostate", 50, 60, 2, 31116, new Location(77312, 78400, -5123),
		new Location(-20230, -250780, -8168), new Location(-20208, -249052, -8168), 31122, new Location(-20208, -250784, -8161), new Location(77225, 78362, -5119)),
	WITCH("cata-witch", 60, 70, 3, 31117, new Location(140032, 79680, -5427),
		new Location(140404, 79678, -5431), new Location(141875, 79688, -5431), 31123, new Location(140784, 79680, -5425), new Location(139965, 79678, -5433)),
	DARK_OMENS("cata-dark-omens", 70, 78, 4, 31118, new Location(-19888, 13504, -4899),
		new Location(-19500, 13508, -4905), new Location(-16733, 13822, -4905), 31124, new Location(-19072, 13504, -4897), new Location(-19931, 13502, -4905)),
	FORBIDDEN_PATH("cata-forbidden-path", 70, 78, 4, 31119, new Location(113552, 84544, -6544),
		new Location(12521, -248481, -9585), new Location(13680, -247040, -9585), 31125, new Location(12944, -248480, -9577), new Location(113429, 84540, -6545));

	private static final int GATHER_RADIUS = 850;
	private static final int INTERACTION_RADIUS = 100;
	private static final int FLOOR_TOLERANCE = 120;
	private static final PhantomCatacombRoute[] ROUTES = values();

	public enum Passage { MOVING, ARRIVED, DENIED }

	private final String _spotKey;
	private final int _minLevel;
	private final int _maxLevel;
	private final int _minStage;
	private final Gate _entry;
	private final Location _room;
	private final Gate _exit;

	private record Gate(int id, Location position, Location landing, String command)
	{
	}

	PhantomCatacombRoute(String spotKey, int minLevel, int maxLevel, int minStage,
		int entryId, Location entrance, Location landing, Location room, int exitId, Location exit, Location surface)
	{
		_spotKey = spotKey;
		_minLevel = minLevel;
		_maxLevel = maxLevel;
		_minStage = minStage;
		_entry = new Gate(entryId, entrance, landing, "cata 0");
		_room = room;
		_exit = new Gate(exitId, exit, surface, "exit 0");
	}

	public static PhantomCatacombRoute forSpot(String spotKey)
	{
		for (PhantomCatacombRoute route : ROUTES)
		{
			if (route._spotKey.equals(spotKey))
			{
				return route;
			}
		}
		return null;
	}

	public static PhantomCatacombRoute forRoom(Location room)
	{
		for (PhantomCatacombRoute route : ROUTES)
		{
			if (route.isRoom(room))
			{
				return route;
			}
		}
		return null;
	}

	public Location room()
	{
		return new Location(_room.getX(), _room.getY(), _room.getZ());
	}

	public int minimumPartySize()
	{
		if (this == BRANDED)
		{
			return 3;
		}
		return _minStage == 4 ? 5 : 4;
	}

	public boolean isRoom(Location candidate)
	{
		return (candidate != null) && (candidate.getX() == _room.getX()) && (candidate.getY() == _room.getY()) && (candidate.getZ() == _room.getZ());
	}

	public boolean canGather(Player actor)
	{
		if (!eligiblePhantom(actor) || (actor.getLevel() < _minLevel) || (actor.getLevel() > _maxLevel)
			|| (ServerStage.enabled() && (ServerStage.current() < _minStage))
			|| (ServerStage.isLocationClosed(_room.getX(), _room.getY(), _room.getZ()) != null))
		{
			return false;
		}
		final GeoEngine geo = GeoEngine.getInstance();
		if (!geo.hasGeo(actor.getX(), actor.getY()) || !hasGeo(geo, _entry.position()) || !hasGeo(geo, _entry.landing()) || !hasGeo(geo, _room))
		{
			return false;
		}
		if (actor.isIn7sDungeon())
		{
			return near(actor, _entry.landing(), GATHER_RADIUS) || near(actor, _room, GATHER_RADIUS);
		}
		return near(actor, _entry.position(), GATHER_RADIUS) && (findGate(actor, _entry) != null)
			&& (FeatureConfig.ALT_SEVENSIGNS_OPEN_CATACUMBS || (SevenSigns.getInstance().getPlayerCabal(actor.getObjectId()) != SevenSigns.CABAL_NULL));
	}

	public Passage approachEntry(Player actor, PhantomWalker walker)
	{
		if (!canGather(actor))
		{
			return Passage.DENIED;
		}
		return actor.isIn7sDungeon() ? Passage.ARRIVED : useGate(actor, walker, _entry, true);
	}

	public Passage approachExit(Player actor, PhantomWalker walker)
	{
		if (!eligiblePhantom(actor))
		{
			return Passage.DENIED;
		}
		if (!actor.isIn7sDungeon())
		{
			return near(actor, _exit.landing(), 180) ? Passage.ARRIVED : Passage.DENIED;
		}
		if (!near(actor, _exit.position(), 4200) || !hasGeo(GeoEngine.getInstance(), _exit.position()))
		{
			return Passage.DENIED;
		}
		return useGate(actor, walker, _exit, false);
	}

	private static boolean eligiblePhantom(Player actor)
	{
		return PhantomManager.isPhantom(actor) && actor.isOnline() && !actor.isDead() && (actor.getInstanceId() == 0);
	}

	private static Passage useGate(Player actor, PhantomWalker walker, Gate gate, boolean entering)
	{
		final DungeonGatekeeper npc = findGate(actor, gate);
		if ((npc == null) || (actor.calculateDistance2D(npc) > INTERACTION_RADIUS) || !GeoEngine.getInstance().canSeeTarget(actor, npc))
		{
			final Location destination = walker.getDestination();
			if ((destination == null) || (destination.getX() != gate.position().getX()) || (destination.getY() != gate.position().getY()) || (destination.getZ() != gate.position().getZ()))
			{
				walker.walkTo(gate.position());
			}
			return walker.update() == PhantomWalker.Status.FAILED ? Passage.DENIED : Passage.MOVING;
		}
		walker.clear();
		npc.onBypassFeedback(actor, gate.command());
		if ((actor.isIn7sDungeon() != entering) || !near(actor, gate.landing(), 180))
		{
			return Passage.DENIED;
		}
		if (PhantomManager.isPhantom(actor) && actor.isTeleporting())
		{
			// The gate has already moved the actor. A phantom has no client to acknowledge arrival.
			actor.onTeleported();
		}
		return Passage.ARRIVED;
	}

	private static DungeonGatekeeper findGate(Player actor, Gate gate)
	{
		return World.getVisibleObjectsInRange(actor, DungeonGatekeeper.class, GATHER_RADIUS + INTERACTION_RADIUS).stream()
			.filter(npc -> (npc.getId() == gate.id()) && (npc.getInstanceId() == 0) && !npc.isDead()
				&& (npc.calculateDistance2D(gate.position()) <= 48) && (Math.abs(npc.getZ() - gate.position().getZ()) <= FLOOR_TOLERANCE))
			.findFirst().orElse(null);
	}

	private static boolean near(Player actor, Location location, int radius)
	{
		return (actor.calculateDistance2D(location) <= radius) && (Math.abs(actor.getZ() - location.getZ()) <= FLOOR_TOLERANCE);
	}

	private static boolean hasGeo(GeoEngine geo, Location location)
	{
		return geo.hasGeo(location.getX(), location.getY());
	}
}
