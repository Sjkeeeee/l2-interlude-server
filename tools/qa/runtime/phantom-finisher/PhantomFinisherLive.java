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
	private static final Mage SPELLSINGER = new Mage("Spellsinger", 27, 1235, 1175, new int[] { 1340, 1235, 1265, 1175, 1177 });
	private static final Mage SPELLHOWLER = new Mage("Spellhowler", 40, 1239, 1178, new int[] { 1341, 1239, 1267, 1178, 1234, 1177 });
	private static final List<Player> ACTORS = new ArrayList<>();
	private static Map<Integer, PhantomBrain> active;

	private record Mage(String name, int classId, int standard, int cheaper, int[] rotation)
	{
	}

	private static void check(boolean ok, String step)
	{
		if (!ok)
		{
			throw new AssertionError(step);
		}
	}

	private static Player actor(Mage mage, String name, boolean register)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(mage.classId()), "finisher" + name, name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		check((player != null) && !player.isGM(), "ordinary fixture " + name);
		player.getStat().setLevel((byte) 44);
		player.setCurrentHp(player.getMaxHp());
		player.setCurrentMp(player.getMaxMp());
		player.addSkill(SkillData.getInstance().getSkill(mage.standard(), 4), false);
		player.addSkill(SkillData.getInstance().getSkill(mage.cheaper(), 8), false);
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

	private static boolean finish(Mage mage, Player player, String arm, int expected, boolean usualUnavailable) throws Exception
	{
		player.setCurrentHp(player.getMaxHp());
		player.setCurrentMp(player.getMaxMp());
		player.enableSkill(player.getKnownSkill(mage.standard()));
		player.enableSkill(player.getKnownSkill(mage.cheaper()));
		if (usualUnavailable)
		{
			player.disableSkill(player.getKnownSkill(mage.standard()), 10_000);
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
			check(PhantomFinisherLearning.cast(CombatContext.of(player, monster, null, LodTier.MICRO, false, start), mage.rotation()),
				"native start by " + player.getName());
			while (!monster.isDead() && (System.currentTimeMillis() - start < 7_000))
			{
				Thread.sleep(30);
			}
			Thread.sleep(80); // allow the synchronous native kill handler and HP delta notification to finish
			final int observed = player.getLastSkillCast() == null ? 0 : player.getLastSkillCast().getId();
			check(observed == expected, player.getName() + " expected=" + expected + " actual=" + observed
				+ " dead=" + monster.isDead() + " targetHp=" + monster.getCurrentHp() + " dist=" + player.calculateDistance2D(monster));
			final var usedSkill = player.getKnownSkill(observed);
			System.out.printf("FINISHER_LIVE class=%s arm=%s skill=%d died=%s elapsed_ms=%d mp_cost=%d mp_delta=%.1f%n",
				mage.name(), arm, observed, monster.isDead(), System.currentTimeMillis() - start, usedSkill.getMpInitialConsume() + usedSkill.getMpConsume(),
				player.getMaxMp() - player.getCurrentMp());
			return monster.isDead();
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
	private static void run(Mage mage) throws Exception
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
		ServerStage.set(1, false);
		final String prefix = mage == SPELLSINGER ? "Singer" : "Howler";
		final Player learner = actor(mage, prefix + "Learner", true);
		final Player first = actor(mage, prefix + "First", true);
		final Player second = actor(mage, prefix + "Second", true);
		final Player ordinary = actor(mage, prefix + "Control", false);
		final int standard = mage.standard(), cheaper = mage.cheaper();

		PhantomConfig.FINISHER_LEARNING_ENABLED = false;
		PhantomConfig.FINISHER_TRIALS_ENABLED = false;
		finish(mage, learner, "disabled", standard, false);
		PhantomConfig.FINISHER_LEARNING_ENABLED = true;
		check(finish(mage, first, "witness-1", cheaper, true), "first witness needs a confirmed native kill");
		finish(mage, learner, "observe-one", standard, false);
		check(finish(mage, second, "witness-2", cheaper, true), "second witness needs a confirmed native kill");
		finish(mage, learner, "observe-two", standard, false);
		PhantomConfig.FINISHER_TRIALS_ENABLED = true;
		finish(mage, ordinary, "ordinary-player", standard, false);
		for (int pair = 1; pair <= 2; pair++)
		{
			if (!finish(mage, learner, "baseline-" + pair, standard, false) || !finish(mage, learner, "trial-" + pair, cheaper, false))
			{
				// A native miss or interruption is part of the scenario. Verify the next decision rather than seeding a success.
				finish(mage, learner, "after-failure", standard, false);
				System.out.println("FINISHER_LIVE_ROLLBACK class=" + mage.name());
				return;
			}
		}
		if (!finish(mage, learner, "accepted", cheaper, false))
		{
			finish(mage, learner, "after-failure", standard, false);
			System.out.println("FINISHER_LIVE_ROLLBACK class=" + mage.name());
			return;
		}
		PhantomConfig.FINISHER_TRIALS_ENABLED = false;
		finish(mage, learner, "trial-switch-off", standard, false);
		PhantomConfig.FINISHER_TRIALS_ENABLED = true;
		ServerStage.set(2, false);
		finish(mage, learner, "different-stage", standard, false);
		System.out.println("FINISHER_LIVE_PASS class=" + mage.name());
	}

	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			run((args.length == 1 && "spellhowler".equals(args[0])) ? SPELLHOWLER : SPELLSINGER);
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
