import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/** Native HP-gated effects and the limits selected by the phantom train code. */
public final class DestroyerLimitsLive
{
	private static final int FRENZY = 176;
	private static final int GUTS = 139;
	private static final int ZEALOT = 420;

	private static void require(boolean value, String condition)
	{
		if (!value)
		{
			throw new AssertionError(condition);
		}
	}

	private static void setResources(Player actor, double hpPercent, double mp)
	{
		actor.setCurrentHpMp(actor.getMaxHp() * hpPercent / 100.0, mp);
	}

	private static void waitForEffect(Player actor, int id) throws InterruptedException
	{
		final long deadline = System.currentTimeMillis() + 6500;
		while ((!actor.isAffectedBySkill(id) || actor.isCastingNow()) && (System.currentTimeMillis() < deadline))
		{
			Thread.sleep(40);
		}
		require(actor.isAffectedBySkill(id) && !actor.isCastingNow(), "native cast did not complete for " + id);
	}

	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			require(Boolean.getBoolean("phantom.destroyer.isolated"), "disposable no-spawn stand only");
			new GameServer();
			final long start = System.currentTimeMillis();
			while ((LoginServerThread.getInstance().getServerName() == null) && (System.currentTimeMillis() - start < 30_000))
			{
				Thread.sleep(100);
			}
			require((LoginServerThread.getInstance().getServerName() != null) && World.getPlayers().isEmpty(), "isolated empty world");
			ServerStage.set(2, false);
			final Player actor = Player.create(PlayerTemplateData.getInstance().getTemplate(46), "limitfixture", "LimitProbe",
				new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
			require(actor != null && !actor.isGM() && !actor.isFakePlayer(), "ordinary character with native restrictions");
			actor.getStat().setLevel((byte) 58);
			actor.setEnteredWorld();
			actor.setOnlineStatus(true, false);
			actor.spawnMe(70400, 100300, -3514);
			PhantomGear.equipForLevel(actor, false);
			PhantomGear.learnSkills(actor);
			final Skill frenzy = actor.getKnownSkill(FRENZY);
			final Skill guts = actor.getKnownSkill(GUTS);
			final Skill zealot = actor.getKnownSkill(ZEALOT);
			require(frenzy != null && guts != null && zealot != null, "stock level-58 skills");

			for (int hp : new int[] { 35, 33, 30, 29, 16 })
			{
				setResources(actor, hp, actor.getMaxMp());
				final boolean allowed = hp <= 30;
				require((frenzy.checkCondition(actor, actor, false) == allowed) && (guts.checkCondition(actor, actor, false) == allowed)
					&& (zealot.checkCondition(actor, actor, false) == allowed), "native skill HP boundary at " + hp);
				System.out.printf("DESTROYER_LIMIT_HP percent=%d allowed=%s%n", hp, allowed);
			}
			final var routine = PhantomTrainFarmer.class.getDeclaredMethod("tryDestroyerLimits", Player.class);
			routine.setAccessible(true);
			final var farmer = PhantomTrainFarmer.getInstance();
			setResources(actor, 27, 0);
			routine.invoke(farmer, actor);
			require(!actor.isCastingNow() && !actor.isAffectedBySkill(FRENZY) && !actor.isSkillDisabled(frenzy),
				"no cast, effect or cooldown without MP");
			System.out.println("DESTROYER_LIMIT_NO_MP=rejected");
			setResources(actor, 27, actor.getMaxMp());
			routine.invoke(farmer, actor);
			waitForEffect(actor, FRENZY);
			require(!actor.isAffectedBySkill(GUTS), "Frenzy excludes Guts");
			setResources(actor, 27, actor.getMaxMp());
			final double hpBefore = actor.getCurrentHp(), mpBefore = actor.getCurrentMp();
			routine.invoke(farmer, actor);
			waitForEffect(actor, ZEALOT);
			require(actor.isAffectedBySkill(FRENZY) && !actor.isAffectedBySkill(GUTS), "Zealot coexists with one PINCH effect");
			require(actor.getCurrentHp() < hpBefore && actor.getCurrentMp() < mpBefore, "native Zealot spent HP and MP");
			require(actor.isSkillDisabled(frenzy) && actor.isSkillDisabled(zealot), "native reuse starts after the successful casts");
			require(PhantomTrainFarmer.selectDestroyerLimitSkill(16, false, false, false, true, true, true, true) == GUTS,
				"emergency defense selects Guts");
			System.out.printf("DESTROYER_LIMIT_EFFECTS frenzy=true zealot=true guts=false hpBefore=%.1f hpAfter=%.1f mpBefore=%.1f mpAfter=%.1f%n",
				hpBefore, actor.getCurrentHp(), mpBefore, actor.getCurrentMp());
			System.out.println("DESTROYER_LIMIT_PASS");
			status = 0;
		}
		catch (Exception | AssertionError issue)
		{
			issue.printStackTrace();
		}
		System.exit(status);
	}
}
