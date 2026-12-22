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

/** A single validated route: stock Ziggurat, native arrival, then pathfinding to the first Branded room. */
public final class PhantomBrandedRoute
{
	private static final int GATE_NPC_ID = 31115;
	private static final Location GATE = new Location(45808, 170304, -4979);
	private static final Location LANDING = new Location(46217, 170290, -4971);
	private static final Location ROOM = new Location(49040, 170300, -4976);
	private static final int GATHER_RADIUS = 850;
	private static final int INTERACTION_RADIUS = 100;
	private static final int FLOOR_TOLERANCE = 120;

	public enum Entry { MOVING, ENTERED, DENIED }

	public static Location room()
	{
		return new Location(ROOM.getX(), ROOM.getY(), ROOM.getZ());
	}

	public static boolean isRoom(Location candidate)
	{
		return (candidate != null) && (candidate.getX() == ROOM.getX()) && (candidate.getY() == ROOM.getY()) && (candidate.getZ() == ROOM.getZ());
	}

	public static boolean canGather(Player actor)
	{
		if (!PhantomManager.isPhantom(actor) || !actor.isOnline() || actor.isDead() || (actor.getInstanceId() != 0)
			|| (actor.getLevel() < 40) || (actor.getLevel() > 50)
			|| (ServerStage.enabled() && (ServerStage.current() < 1))
			|| (ServerStage.isLocationClosed(ROOM.getX(), ROOM.getY(), ROOM.getZ()) != null))
		{
			return false;
		}
		final GeoEngine geo = GeoEngine.getInstance();
		if (!geo.hasGeo(actor.getX(), actor.getY()) || !geo.hasGeo(GATE.getX(), GATE.getY())
			|| !geo.hasGeo(LANDING.getX(), LANDING.getY()) || !geo.hasGeo(ROOM.getX(), ROOM.getY()))
		{
			return false;
		}
		if (actor.isIn7sDungeon())
		{
			return near(actor, LANDING, GATHER_RADIUS) || near(actor, ROOM, GATHER_RADIUS);
		}
		return near(actor, GATE, GATHER_RADIUS) && (findGate(actor) != null)
			&& (FeatureConfig.ALT_SEVENSIGNS_OPEN_CATACUMBS
				|| (SevenSigns.getInstance().getPlayerCabal(actor.getObjectId()) != SevenSigns.CABAL_NULL));
	}

	public static Entry approachEntry(Player actor, PhantomWalker walker)
	{
		if (!canGather(actor))
		{
			return Entry.DENIED;
		}
		if (actor.isIn7sDungeon())
		{
			return Entry.ENTERED;
		}
		final DungeonGatekeeper gate = findGate(actor);
		if (gate == null)
		{
			return Entry.DENIED;
		}
		if ((actor.calculateDistance2D(gate) > INTERACTION_RADIUS) || !GeoEngine.getInstance().canSeeTarget(actor, gate))
		{
			if (!walker.isActive())
			{
				walker.walkTo(gate.getLocation());
			}
			return walker.update() == PhantomWalker.Status.FAILED ? Entry.DENIED : Entry.MOVING;
		}
		walker.clear();
		// Native handler checks current cabal, seal and stage; do not grant any access or move to the interior ourselves.
		gate.onBypassFeedback(actor, "cata 0");
		return actor.isIn7sDungeon() && near(actor, LANDING, 180) ? Entry.ENTERED : Entry.DENIED;
	}

	private static DungeonGatekeeper findGate(Player actor)
	{
		return World.getVisibleObjectsInRange(actor, DungeonGatekeeper.class, GATHER_RADIUS + INTERACTION_RADIUS).stream()
			.filter(npc -> (npc.getId() == GATE_NPC_ID) && (npc.getInstanceId() == 0) && !npc.isDead()
				&& (npc.calculateDistance2D(GATE) <= 48) && (Math.abs(npc.getZ() - GATE.getZ()) <= FLOOR_TOLERANCE))
			.findFirst().orElse(null);
	}

	private static boolean near(Player actor, Location location, int radius)
	{
		return (actor.calculateDistance2D(location) <= radius) && Math.abs(actor.getZ() - location.getZ()) <= FLOOR_TOLERANCE;
	}

	private PhantomBrandedRoute()
	{
	}
}
