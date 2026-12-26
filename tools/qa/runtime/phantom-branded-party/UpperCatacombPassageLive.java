import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomWalker;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.DungeonGatekeeper;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Stock gate and movement evidence before a route is enabled for automatic party recruitment. */
public final class UpperCatacombPassageLive
{
	private record Gate(int id, Location position, Location landing)
	{
	}

	private record Route(String name, int stage, int level, Gate entry, Location room, Gate exit)
	{
	}

	// Gate positions and landings come from CatacombsNPCs.xml and teleporters/dungeon.
	// Rooms are within the first spawn territories of their respective catacombs.
	private static final List<Route> ROUTES = List.of(
		new Route("Apostate", 2, 58, new Gate(31116, new Location(77312, 78400, -5123), new Location(-20230, -250780, -8168)),
			new Location(-20208, -249052, -8168), new Gate(31122, new Location(-20208, -250784, -8161), new Location(77225, 78362, -5119))),
		new Route("Witch", 3, 68, new Gate(31117, new Location(140032, 79680, -5427), new Location(140404, 79678, -5431)),
			new Location(141875, 79688, -5431), new Gate(31123, new Location(140784, 79680, -5425), new Location(139965, 79678, -5433))),
		new Route("DarkOmens", 4, 76, new Gate(31118, new Location(-19888, 13504, -4899), new Location(-19500, 13508, -4905)),
			new Location(-16733, 13822, -4905), new Gate(31124, new Location(-19072, 13504, -4897), new Location(-19931, 13502, -4905))),
		new Route("Forbidden", 4, 78, new Gate(31119, new Location(113552, 84544, -6544), new Location(12521, -248481, -9585)),
			new Location(13680, -247040, -9585), new Gate(31125, new Location(12944, -248480, -9577), new Location(113429, 84540, -6545))));

	private static void require(boolean condition, String reason)
	{
		if (!condition)
		{
			throw new AssertionError(reason);
		}
	}

	private static DungeonGatekeeper gate(Gate gate) throws Exception
	{
		final Spawn spawn = new Spawn(gate.id());
		spawn.setXYZ(gate.position().getX(), gate.position().getY(), gate.position().getZ());
		spawn.doSpawn(false);
		spawn.stopRespawn();
		return (DungeonGatekeeper) spawn.getLastSpawn();
	}

	private static void walk(Player player, PhantomWalker walker, Location destination, int radius) throws Exception
	{
		walker.walkTo(destination);
		final long until = System.currentTimeMillis() + 50_000;
		while ((player.calculateDistance2D(destination) > radius) && (System.currentTimeMillis() < until))
		{
			require(walker.update() != PhantomWalker.Status.FAILED,
				"walk from " + player.getLocation() + " to " + destination + " failed: " + walker.getFailReason());
			Thread.sleep(180);
		}
		require((player.calculateDistance2D(destination) <= radius) && (Math.abs(player.getZ() - destination.getZ()) <= 150),
			"did not reach " + destination + " from " + player.getLocation());
		walker.clear();
	}

	private static void useGate(Player player, DungeonGatekeeper gatekeeper, Gate gate, boolean entering)
	{
		require(player.calculateDistance2D(gatekeeper) <= 100 && GeoEngine.getInstance().canSeeTarget(player, gatekeeper),
			"outside native gate interaction: " + gate.id());
		gatekeeper.onBypassFeedback(player, entering ? "cata 0" : "exit 0");
		require((player.isIn7sDungeon() == entering) && player.calculateDistance2D(gate.landing()) <= 180
			&& Math.abs(player.getZ() - gate.landing().getZ()) <= 120, "unexpected landing at gate " + gate.id() + ": " + player.getLocation());
		if (player.isTeleporting())
		{
			player.onTeleported();
		}
		require(!player.isTeleporting(), "native teleport did not finish");
	}

	private static void visit(Route route, Map<Integer, PhantomBrain> active) throws Exception
	{
		ServerStage.set(route.stage(), false);
		final var geo = GeoEngine.getInstance();
		for (Location point : List.of(route.entry().position(), route.entry().landing(), route.room(), route.exit().position()))
		{
			require(geo.hasGeo(point.getX(), point.getY()), "geodata absent at " + point);
		}
		require(ServerStage.isLocationClosed(route.room().getX(), route.room().getY(), route.room().getZ()) == null, "room closed by stage");
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(45), "catacombqa", "Scout" + route.name(),
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		require(player != null && !player.isGM(), "ordinary scout");
		player.getStat().setLevel((byte) route.level());
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		final var entry = gate(route.entry());
		final var exit = gate(route.exit());
		try
		{
			player.spawnMe(entry.getX() + 16, entry.getY(), entry.getZ());
			player.setRunning();
			final var brain = new PhantomBrain(player, "dion", false, false);
			active.put(player.getObjectId(), brain);
			brain.stop();
			final var signs = SevenSigns.getInstance();
			final int leading = signs.getCabalHighestScore();
			final int cabal = leading == SevenSigns.CABAL_NULL ? SevenSigns.CABAL_DAWN : leading;
			require(signs.setPlayerInfo(player.getObjectId(), cabal, SevenSigns.SEAL_GNOSIS) == cabal, "Seven Signs registration");
			useGate(player, entry, route.entry(), true);
			System.out.printf("UPPER_CATA_ENTERED route=%s stage=%s location=%s%n", route.name(), ServerStage.name(route.stage()), player.getLocation());
			walk(player, brain.walker(), route.room(), 160);
			System.out.printf("UPPER_CATA_ROOM route=%s location=%s%n", route.name(), player.getLocation());
			walk(player, brain.walker(), route.exit().position(), 95);
			useGate(player, exit, route.exit(), false);
			System.out.printf("UPPER_CATA_EXITED route=%s location=%s%n", route.name(), player.getLocation());
		}
		finally
		{
			active.remove(player.getObjectId());
			player.deleteMe();
			entry.deleteMe();
			exit.deleteMe();
		}
	}

	@SuppressWarnings("unchecked")
	private static int run() throws Exception
	{
		require(Boolean.getBoolean("phantom.upper.catacombs.isolated"), "disposable no-spawn stand only");
		new GameServer();
		final long until = System.currentTimeMillis() + 30_000;
		while ((LoginServerThread.getInstance().getServerName() == null) && (System.currentTimeMillis() < until))
		{
			Thread.sleep(100);
		}
		require(LoginServerThread.getInstance().getServerName() != null && World.getPlayers().isEmpty(), "empty isolated World");
		final var field = PhantomManager.class.getDeclaredField("_active");
		field.setAccessible(true);
		final var active = (Map<Integer, PhantomBrain>) field.get(PhantomManager.getInstance());
		int passed = 0;
		for (Route route : ROUTES)
		{
			try
			{
				visit(route, active);
				passed++;
			}
			catch (Exception | AssertionError failure)
			{
				System.out.printf("UPPER_CATA_FAILED route=%s reason=%s%n", route.name(), failure.getMessage());
			}
		}
		System.out.printf("UPPER_CATA_TOTAL=%d/%d%n", passed, ROUTES.size());
		return passed == ROUTES.size() ? 0 : 1;
	}

	public static void main(String[] args)
	{
		try
		{
			System.exit(run());
		}
		catch (Exception | AssertionError failure)
		{
			failure.printStackTrace();
			System.exit(1);
		}
	}
}
