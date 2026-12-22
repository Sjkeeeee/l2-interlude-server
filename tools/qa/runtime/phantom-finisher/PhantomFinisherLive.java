import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatContext;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomFinisherLearning;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;

public final class PhantomFinisherLive
{
	private static final int X = 70400, Y = 100300, Z = -3514;
	private static final int HYDRO = 1235, SWIRL = 1175;
	private static final int[] SKILLS = { 1340, HYDRO, 1265, SWIRL, 1177 };
	private static final List<Player> ACTORS = new ArrayList<>();
	private static Map<Integer, PhantomBrain> active;

	private static void check(boolean ok, String step)
	{
		if (!ok)
		{
			throw new AssertionError(step);
		}
	}

	private static Player actor(String name, boolean register)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(27), "finisher" + name, name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		check((player != null) && !player.isGM(), "ordinary fixture " + name);
		player.getStat().setLevel((byte) 44);
		player.setCurrentHp(player.getMaxHp());
		player.setCurrentMp(player.getMaxMp());
		player.addSkill(SkillData.getInstance().getSkill(HYDRO, 4), false);
		player.addSkill(SkillData.getInstance().getSkill(SWIRL, 8), false);
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(X, Y + 2 * ACTORS.size(), Z);
		ACTORS.add(player);
		if (register)
		{
			active.put(player.getObjectId(), new PhantomBrain(player, "giran", false, false));
		}
		return player;
	}

	private static void finish(Player player, int expected, boolean usualUnavailable) throws Exception
	{
		player.setCurrentHp(player.getMaxHp());
		player.setCurrentMp(player.getMaxMp());
		player.enableSkill(player.getKnownSkill(HYDRO));
		player.enableSkill(player.getKnownSkill(SWIRL));
		if (usualUnavailable)
		{
			player.disableSkill(player.getKnownSkill(HYDRO), 10_000);
		}
		final Spawn spawn = new Spawn(20002);
		spawn.setXYZ(X + 350, Y, Z);
		final Monster monster = spawn.doSpawn(false).asMonster();
		spawn.stopRespawn();
		try
		{
			monster.setMustRewardExpSp(false);
			monster.setCurrentHp(monster.getMaxHp() * 0.18);
			final long start = System.currentTimeMillis();
			check(PhantomFinisherLearning.cast(CombatContext.of(player, monster, null, LodTier.MICRO, false, start), SKILLS),
				"native start by " + player.getName());
			while (!monster.isDead() && (System.currentTimeMillis() - start < 7_000))
			{
				Thread.sleep(30);
			}
			Thread.sleep(80); // allow the synchronous native kill handler and HP delta notification to finish
			final int observed = player.getLastSkillCast() == null ? 0 : player.getLastSkillCast().getId();
			check(monster.isDead() && (observed == expected), player.getName() + " expected=" + expected + " actual=" + observed
				+ " dead=" + monster.isDead() + " targetHp=" + monster.getCurrentHp() + " dist=" + player.calculateDistance2D(monster));
			System.out.printf("FINISHER_LIVE actor=%s skill=%d died=true elapsed_ms=%d mp_delta=%.1f%n",
				player.getName(), observed, System.currentTimeMillis() - start, player.getMaxMp() - player.getCurrentMp());
		}
		finally
		{
			if (monster.isSpawned())
			{
				monster.deleteMe();
			}
			player.abortCast();
		}
	}

	@SuppressWarnings("unchecked")
	private static void run() throws Exception
	{
		check(Boolean.getBoolean("phantom.finisher.isolated"), "disposable no-spawn server only");
		new GameServer();
		final long end = System.currentTimeMillis() + 30_000;
		while ((LoginServerThread.getInstance().getServerName() == null) && (System.currentTimeMillis() < end))
		{
			Thread.sleep(100);
		}
		check(LoginServerThread.getInstance().getServerName() != null && World.getPlayers().isEmpty(), "empty isolated server");
		final var field = PhantomManager.class.getDeclaredField("_active");
		field.setAccessible(true);
		active = (Map<Integer, PhantomBrain>) field.get(PhantomManager.getInstance());
		check(active.isEmpty(), "no managed fixture phantoms preloaded");
		PhantomConfig.ENABLED = true;
		PhantomConfig.LEARNING_ENABLED = true;
		PhantomConfig.FINISHER_LEARNING_ENABLED = true;
		PhantomConfig.FINISHER_TRIALS_ENABLED = true;
		ServerStage.set(1, false);
		final Player learner = actor("FiniLearner", true);
		final Player first = actor("FiniFirst", true);
		final Player second = actor("FiniSecond", true);
		final Player ordinary = actor("FiniControl", false);
		finish(first, SWIRL, true);
		finish(learner, HYDRO, false); // a single source cannot trigger an alternative
		finish(second, SWIRL, true);
		finish(ordinary, HYDRO, false);
		finish(learner, HYDRO, false);
		finish(learner, SWIRL, false);
		finish(learner, HYDRO, false);
		finish(learner, SWIRL, false);
		finish(learner, SWIRL, false);
		PhantomConfig.FINISHER_TRIALS_ENABLED = false;
		finish(learner, HYDRO, false);
		System.out.println("FINISHER_LIVE_PASS");
	}

	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			run();
			status = 0;
		}
		catch (Exception | AssertionError error)
		{
			error.printStackTrace();
		}
		finally
		{
			PhantomFinisherLearning.clear();
			for (Player p : ACTORS)
			{
				if (active != null)
				{
					active.remove(p.getObjectId());
				}
				if (p.isSpawned())
				{
					p.deleteMe();
				}
			}
		}
		System.exit(status);
	}
}
