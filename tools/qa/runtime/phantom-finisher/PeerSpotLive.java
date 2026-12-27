import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning.Recommendation;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;

/** Controlled population changes at one geodata site. XP, cash and observation come from normal play. */
public final class PeerSpotLive
{
	private static final Location SITE = new Location(70400, 100300, -3514);
	private static final PhantomSpots.Spot BASE = new PhantomSpots.Spot("qa-base", "Baseline", SITE, 20, 39);
	private static final PhantomSpots.Spot ALTERNATIVE = new PhantomSpots.Spot("qa-alternative", "Alternative", SITE, 20, 39);
	private static final List<String> ELIGIBLE = List.of(BASE.key(), ALTERNATIVE.key());
	private static final long WINDOW_MS = 63_000;

	private static void require(boolean condition, String reason)
	{
		if (!condition)
		{
			throw new AssertionError(reason);
		}
	}

	private static Field field(Class<?> owner, String name) throws NoSuchFieldException
	{
		final var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static PhantomBrain actor(Map<Integer, PhantomBrain> active, String name, int offset) throws Exception
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(1), "peerfixture", name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		require(player != null && !player.isGM(), "ordinary warrior");
		player.getStat().addExp(ExperienceData.getInstance().getExpForLevel(20) + 100);
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(SITE.getX(), SITE.getY() + offset, SITE.getZ());
		player.setRunning();
		player.addAdena(ItemProcessType.REWARD, 35_000, null, false);
		PhantomGear.equipForLevel(player, false);
		PhantomGear.learnSkills(player);
		// War Cry lasts one minute and would move this controlled comparison between buff contexts.
		final var warCry = player.getKnownSkill(78);
		if (warCry != null)
		{
			player.disableSkill(warCry, 600_000);
		}
		PhantomGear.restock(player);
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		final PhantomBrain brain = new PhantomBrain(player, "dion", false, false);
		field(PhantomBrain.class, "_nextThink").setLong(brain, Long.MAX_VALUE);
		active.put(player.getObjectId(), brain);
		return brain;
	}

	private static void hunt(PhantomBrain brain, PhantomSpots.Spot spot, int population, int respawn, String arm) throws Exception
	{
		final Player player = brain.getPlayer();
		final List<Spawn> spawns = new ArrayList<>();
		final Field nextThink = field(PhantomBrain.class, "_nextThink");
		for (int i = 0; i < population; i++)
		{
			final Spawn spawn = new Spawn(20099);
			spawn.setXYZ(SITE.getX() + 110 + (i % 2) * 135, SITE.getY() + 135 * (i / 2), SITE.getZ());
			spawn.setAmount(1);
			spawn.setRespawnDelay(respawn);
			spawn.startRespawn();
			spawn.doSpawn(false);
			spawns.add(spawn);
		}
		try
		{
			final var begin = PhantomBrain.class.getDeclaredMethod("beginSpotSession", PhantomSpots.Spot.class, long.class);
			final var close = PhantomBrain.class.getDeclaredMethod("closeSpotSession", long.class);
			final var context = PhantomBrain.class.getDeclaredMethod("peerContext", Player.class);
			begin.setAccessible(true);
			close.setAccessible(true);
			context.setAccessible(true);
			final var startingContext = (PhantomPeerLearning.Context) context.invoke(null, player);
			final long started = System.currentTimeMillis();
			final long xp = player.getExp();
			final long adena = player.getAdena();
			synchronized (brain)
			{
				field(PhantomBrain.class, "_spot").set(brain, spot);
				field(PhantomBrain.class, "_peerVisit").setLong(brain, 0);
				field(PhantomBrain.class, "_farmUntil").setLong(brain, started + WINDOW_MS + 10_000);
				field(PhantomBrain.class, "_state").set(brain, PhantomBrain.State.FARM);
				begin.invoke(brain, spot, started);
				nextThink.setLong(brain, started);
			}
			while (System.currentTimeMillis() - started < WINDOW_MS && !player.isDead())
			{
				Thread.sleep(200);
			}
			synchronized (brain)
			{
				nextThink.setLong(brain, Long.MAX_VALUE);
				close.invoke(brain, System.currentTimeMillis());
				player.abortAttack();
				player.abortCast();
				player.getAI().setIntentionIdle();
			}
			final var endingContext = (PhantomPeerLearning.Context) context.invoke(null, player);
			final boolean sameContext = startingContext != null && startingContext.equals(endingContext);
			System.out.printf("PEER_SPOT_WINDOW arm=%s elapsed=%d xp=%d adena=%d state=%s died=%s matched=%s%n", arm,
				System.currentTimeMillis() - started, player.getExp() - xp, player.getAdena() - adena, brain.getState(), player.isDead(), sameContext);
			if (!sameContext && startingContext != null && endingContext != null)
			{
				System.out.printf("PEER_SPOT_CONTEXT stage=%d/%d class=%d/%d level=%d/%d gearChanged=%s buffsChanged=%s%n", startingContext.stage(),
					endingContext.stage(), startingContext.classId(), endingContext.classId(), startingContext.level(), endingContext.level(),
					startingContext.gear() != endingContext.gear(), startingContext.buffs() != endingContext.buffs());
			}
			require(!player.isDead() && (player.getExp() > xp) && sameContext, "native farm awards XP in a matched context in " + arm);
		}
		finally
		{
			for (Spawn spawn : spawns)
			{
				spawn.stopRespawn();
				final var npc = spawn.getLastSpawn();
				if (npc != null && npc.isSpawned())
				{
					npc.deleteMe();
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	public static void main(String[] args) throws Exception
	{
		int status = 1;
		try
		{
			require(Boolean.getBoolean("phantom.peers.isolated"), "disposable no-spawn server only");
			new GameServer();
			final long limit = System.currentTimeMillis() + 30_000;
			while (LoginServerThread.getInstance().getServerName() == null && System.currentTimeMillis() < limit)
			{
				Thread.sleep(200);
			}
			require(LoginServerThread.getInstance().getServerName() != null && World.getPlayers().isEmpty() && ServerStage.current() == 0,
				"empty x1/D fixture world");
			PhantomConfig.PEER_LEARNING_OBSERVATIONS_ENABLED = true;
			PhantomConfig.COGNITIVE_AI_ENABLED = false;
			final var active = (Map<Integer, PhantomBrain>) field(PhantomManager.class, "_active").get(PhantomManager.getInstance());
			final PhantomBrain learner = actor(active, "PeerFieldLearner", 0);
			final PhantomBrain first = actor(active, "PeerFieldFirst", -20);
			final PhantomBrain second = actor(active, "PeerFieldSecond", 20);
			final Player player = learner.getPlayer();
			final var contextMethod = PhantomBrain.class.getDeclaredMethod("peerContext", Player.class);
			contextMethod.setAccessible(true);
			final var context = (PhantomPeerLearning.Context) contextMethod.invoke(null, player);
			final var evidence = PhantomPeerLearning.getInstance();
			final long trialTurn = Math.floorMod(-player.getObjectId(), 5);
			hunt(learner, BASE, 1, 20, "baseline-1");
			hunt(learner, BASE, 1, 20, "baseline-2");
			require(evidence.snapshot(System.currentTimeMillis()).stream().anyMatch(s -> s.learner() == player.getObjectId()
				&& s.context().equals(context) && s.spot().equals(BASE.key()) && s.windows() == 2 && s.xp() > 0), "two matched native baseline windows");
			hunt(first, ALTERNATIVE, 4, 13, "first-peer");
			require(evidence.compare(player.getObjectId(), context, BASE.key(), ELIGIBLE, trialTurn, System.currentTimeMillis()).kind() == Recommendation.KEEP,
				"one witness cannot enable an experiment");
			hunt(second, ALTERNATIVE, 4, 13, "second-peer");
			final var decision = evidence.compare(player.getObjectId(), context, BASE.key(), ELIGIBLE, trialTurn, System.currentTimeMillis());
			System.out.println("PEER_SPOT_OBSERVED action=" + decision.kind());
			hunt(learner, ALTERNATIVE, 4, 13, "trial-1");
			require(evidence.compare(player.getObjectId(), context, BASE.key(), ELIGIBLE, trialTurn, System.currentTimeMillis()).kind() != Recommendation.ADOPT,
				"one personal trial does not establish adoption");
			hunt(learner, ALTERNATIVE, 4, 13, "trial-2");
			final var measured = evidence.snapshot(System.currentTimeMillis()).stream().filter(s -> s.learner() == player.getObjectId()
				&& s.context().equals(context) && s.spot().equals(ALTERNATIVE.key())).findFirst().orElseThrow();
			require(measured.windows() == 2 && measured.xp() > 0 && measured.firstPeer() == first.getPlayer().getObjectId()
				&& measured.secondPeer() == second.getPlayer().getObjectId(), "captured two actual observations and both personal trials");
			final var result = evidence.compare(player.getObjectId(), context, BASE.key(), ELIGIBLE, trialTurn, System.currentTimeMillis());
			require(result.kind() != Recommendation.PROBE || decision.kind() != Recommendation.PROBE, "two personal windows settled the probe");
			ServerStage.set(1, false);
			final var changed = (PhantomPeerLearning.Context) contextMethod.invoke(null, player);
			require(evidence.compare(player.getObjectId(), changed, BASE.key(), ELIGIBLE, trialTurn, System.currentTimeMillis()).kind() == Recommendation.KEEP,
				"the next stage does not use old samples");
			System.out.println("PEER_SPOT_PASS decision=" + result.kind() + " stageChange=KEEP");
			status = 0;
		}
		catch (Exception | AssertionError problem)
		{
			problem.printStackTrace();
		}
		System.exit(status);
	}
}
