import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombRoute;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombRoute.Passage;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomWalker;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Stock gates and geodata only. The synthetic player replaces the client, not the movement engine. */
public final class CatacombPassageLive
{
	private record Trip(PhantomCatacombRoute route, int level, int stage, int entranceId, Location entrance, int exitId, Location exit)
	{
	}

	private static final Trip BRANDED = new Trip(PhantomCatacombRoute.BRANDED, 44, 1,
		31115, new Location(45808, 170304, -4979), 31121, new Location(46576, 170304, -4977));
	private static final Trip HERETIC = new Trip(PhantomCatacombRoute.HERETIC, 39, 0,
		31114, new Location(42608, 143952, -5379), 31120, new Location(-52832, -250272, -7905));

	private static void require(boolean condition, String reason)
	{
		if (!condition)
		{
			throw new AssertionError(reason);
		}
	}

	private static Spawn gate(int id, Location position) throws Exception
	{
		final Spawn spawn = new Spawn(id);
		spawn.setXYZ(position.getX(), position.getY(), position.getZ());
		spawn.doSpawn(false);
		spawn.stopRespawn();
		return spawn;
	}

	private static void visit(Trip trip, Map<Integer, PhantomBrain> active) throws Exception
	{
		ServerStage.set(trip.stage(), false);
		final String name = trip.route() == PhantomCatacombRoute.HERETIC ? "ScoutHeretic" : "ScoutBranded";
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(45), "catacombqa", name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		require((player != null) && !player.isGM(), "ordinary player");
		player.getStat().setLevel((byte) trip.level());
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		final Spawn entrance = gate(trip.entranceId(), trip.entrance());
		final Spawn exit = gate(trip.exitId(), trip.exit());
		player.spawnMe(trip.entrance().getX() + 16, trip.entrance().getY(), trip.entrance().getZ());
		player.setRunning();
		try
		{
			final var brain = new PhantomBrain(player, "dion", false, false);
			active.put(player.getObjectId(), brain);
			// Keep the general farm scheduler out of this fixture. The same walker and gate handlers are exercised below.
			brain.stop();
			final var signs = SevenSigns.getInstance();
			final int leading = signs.getCabalHighestScore();
			final int cabal = leading == SevenSigns.CABAL_NULL ? SevenSigns.CABAL_DAWN : leading;
			require(signs.setPlayerInfo(player.getObjectId(), cabal, SevenSigns.SEAL_GNOSIS) == cabal, trip.route() + " registration");
			require(trip.route().canGather(player), trip.route() + " gate, geodata and membership");
			require(trip.route().approachEntry(player, brain.walker()) == Passage.ARRIVED, trip.route() + " entry");
			require(!player.isTeleporting(), trip.route() + " completed native teleport");
			System.out.printf("CATACOMB_ROUTE_ENTERED route=%s stage=%s location=%s%n", trip.route(), ServerStage.name(trip.stage()), player.getLocation());

			final Location room = trip.route().room();
			brain.walker().walkTo(room);
			final long walkDeadline = System.currentTimeMillis() + 105_000;
			while ((player.calculateDistance2D(room) > 160) && (System.currentTimeMillis() < walkDeadline))
			{
				require(brain.walker().update() != PhantomWalker.Status.FAILED,
					trip.route() + " to room via " + player.getLocation() + ": " + brain.walker().getFailReason());
				Thread.sleep(180);
			}
			require((player.calculateDistance2D(room) <= 160) && (Math.abs(player.getZ() - room.getZ()) <= 180)
				&& GeoEngine.getInstance().hasGeo(player.getX(), player.getY()), trip.route() + " reached combat room");
			System.out.printf("CATACOMB_ROUTE_WALKED route=%s location=%s%n", trip.route(), player.getLocation());

			Passage passage = Passage.MOVING;
			final long exitDeadline = System.currentTimeMillis() + 105_000;
			while ((passage == Passage.MOVING) && (System.currentTimeMillis() < exitDeadline))
			{
				passage = trip.route().approachExit(player, brain.walker());
				if (passage == Passage.MOVING)
				{
					Thread.sleep(180);
				}
			}
			require((passage == Passage.ARRIVED) && !player.isIn7sDungeon() && !player.isTeleporting(),
				trip.route() + " native exit: " + player.getLocation() + " " + brain.walker().getFailReason());
			System.out.printf("CATACOMB_ROUTE_EXITED route=%s location=%s%n", trip.route(), player.getLocation());
		}
		finally
		{
			active.remove(player.getObjectId());
			player.deleteMe();
			entrance.getLastSpawn().deleteMe();
			exit.getLastSpawn().deleteMe();
		}
	}

	@SuppressWarnings("unchecked")
	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			require(Boolean.getBoolean("catacomb.passage.isolated"), "disposable stand only");
			new GameServer();
			final long deadline = System.currentTimeMillis() + 30_000;
			while ((LoginServerThread.getInstance().getServerName() == null) && (System.currentTimeMillis() < deadline))
			{
				Thread.sleep(100);
			}
			require((LoginServerThread.getInstance().getServerName() != null) && World.getPlayers().isEmpty(), "empty world on isolated LoginServer");
			final var field = PhantomManager.class.getDeclaredField("_active");
			field.setAccessible(true);
			final var active = (Map<Integer, PhantomBrain>) field.get(PhantomManager.getInstance());
			require(active.isEmpty(), "no existing phantoms");
			visit((args.length == 1 && "heretic".equals(args[0])) ? HERETIC : BRANDED, active);
			status = 0;
		}
		catch (Exception | AssertionError problem)
		{
			problem.printStackTrace();
		}
		System.exit(status);
	}
}
