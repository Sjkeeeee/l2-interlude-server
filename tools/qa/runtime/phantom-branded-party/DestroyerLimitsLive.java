import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainState;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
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

	private static Player prepare(String name, int classId, int offset)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(classId), "limitfixture", name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		require((player != null) && !player.isGM(), "ordinary fixture character");
		player.getStat().setExp(ExperienceData.getInstance().getExpForLevel(58));
		player.getStat().setLevel((byte) 58);
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(70400 + offset, 100300, -3514);
		PhantomGear.equipForLevel(player, false);
		PhantomGear.learnSkills(player);
		final int shots = PhantomSupplyManager.primaryShotFor(player);
		if (shots > 0)
		{
			player.addItem(ItemProcessType.REWARD, shots, 200, null, false);
			player.addAutoSoulShot(shots);
		}
		setResources(player, 100, player.getMaxMp());
		return player;
	}

	private static boolean heal(Player bishop, Player patient, boolean expected, String phase) throws InterruptedException
	{
		final var combat = PhantomCombatEngine.getInstance();
		final long openingCount = combat.healsCast.get();
		final double openingHp = patient.getCurrentHp();
		final double openingMp = bishop.getCurrentMp();
		final boolean started = combat.execute(bishop, null, PhantomPersona.of(bishop), LodTier.MICRO, false, System.currentTimeMillis());
		final boolean passed;
		if (expected)
		{
			final long until = System.currentTimeMillis() + 7000;
			while ((patient.getCurrentHp() < openingHp + 100) && (System.currentTimeMillis() < until))
			{
				if (!bishop.isCastingNow())
				{
					combat.execute(bishop, null, PhantomPersona.of(bishop), LodTier.MICRO, false, System.currentTimeMillis());
				}
				Thread.sleep(120);
			}
			passed = (combat.healsCast.get() > openingCount) && (patient.getCurrentHp() >= openingHp + 100) && (bishop.getCurrentMp() < openingMp);
		}
		else
		{
			passed = combat.healsCast.get() == openingCount;
		}
		final Skill last = bishop.getLastSkillCast();
		final boolean reuse = (last != null) && bishop.isSkillDisabled(last);
		System.out.printf("DESTROYER_LIMIT_HEAL phase=%s hpBefore=%.1f hpAfter=%.1f hpDelta=+%.1f healerMpBefore=%.1f healerMpAfter=%.1f reuse=%s accepted=%s casts=%d effect=%s skill=%s%n",
			phase, openingHp, patient.getCurrentHp(), patient.getCurrentHp() - openingHp, openingMp, bishop.getCurrentMp(), reuse, started, combat.healsCast.get() - openingCount, passed, last);
		return passed;
	}

	/** Starts after the route suite has removed its players and temporary NPCs. */
	static void partyControls() throws Exception
	{
		require(World.getPlayers().isEmpty(), "party controls need an empty test world");
		ServerStage.set(2, false);
		PhantomConfig.TRAIN_FARMING_ENABLED = true;
		final var farmer = PhantomTrainFarmer.getInstance();
		final var routine = PhantomTrainFarmer.class.getDeclaredMethod("tryDestroyerLimits", Player.class);
		routine.setAccessible(true);
		final Player interrupted = prepare("LimitInterrupt", 46, 0);
		final Player destroyer = prepare("LimitFighter", 46, 24);
		final Player bishop = prepare("LimitHealer", 16, 48);
		Spawn encounter = null;
		try
		{
			setResources(interrupted, 27, interrupted.getMaxMp());
			routine.invoke(farmer, interrupted);
			require(interrupted.isCastingNow() && (interrupted.getLastSkillCast() != null)
				&& (interrupted.getLastSkillCast().getId() == FRENZY), "native Frenzy cast started");
			final double castingMp = interrupted.getCurrentMp();
			routine.invoke(farmer, interrupted);
			require(interrupted.isCastingNow() && (interrupted.getLastSkillCast().getId() == FRENZY)
				&& (interrupted.getCurrentMp() == castingMp), "busy caster keeps the original cast");
			interrupted.abortCast();
			require(!interrupted.isCastingNow() && !interrupted.isAffectedBySkill(FRENZY), "aborted Frenzy never applies");
			setResources(interrupted, 27, interrupted.getMaxMp());
			final boolean reuse = interrupted.isSkillDisabled(interrupted.getKnownSkill(FRENZY));
			routine.invoke(farmer, interrupted);
			final int retriedSkill = interrupted.getLastSkillCast().getId();
			require(!reuse || (retriedSkill != FRENZY), "retry honors native reuse");
			waitForEffect(interrupted, retriedSkill);
			System.out.printf("DESTROYER_LIMIT_INTERRUPT busy=true aborted=true reuse=%s retry=%d%n", reuse, retriedSkill);

			final Party party = new Party(destroyer, PartyDistributionType.RANDOM);
			destroyer.setParty(party);
			bishop.joinParty(party);
			final var train = farmer.startSession(destroyer.getObjectId(), destroyer.getPlayerClass(), destroyer.getLocation(), System.currentTimeMillis());
			train.transition(TrainState.LIMIT_PREP, System.currentTimeMillis());
			setResources(destroyer, 29, destroyer.getMaxMp());
			require(farmer.shouldHoldHealForLimitPrep(destroyer), "native HP at 29% holds healing");
			final boolean held = heal(bishop, destroyer, false, "preparation");
			setResources(destroyer, 16, destroyer.getMaxMp());
			require(!farmer.shouldHoldHealForLimitPrep(destroyer), "native HP at 16% releases the heal hold");
			setResources(destroyer, 15, destroyer.getMaxMp());
			final boolean emergency = heal(bishop, destroyer, true, "emergency");
			final long castEnd = System.currentTimeMillis() + 6500;
			while (bishop.isCastingNow() && (System.currentTimeMillis() < castEnd))
			{
				Thread.sleep(40);
			}

			setResources(destroyer, 27, destroyer.getMaxMp());
			routine.invoke(farmer, destroyer);
			waitForEffect(destroyer, FRENZY);
			train.observeLimitEffect(destroyer.isAffectedBySkill(FRENZY), destroyer.isAffectedBySkill(GUTS), destroyer.isAffectedBySkill(ZEALOT));
			require(!farmer.shouldHoldHealForLimitPrep(destroyer), "applied limit releases the heal hold");
			final boolean recovery = heal(bishop, destroyer, true, "after-effect");

			encounter = new Spawn(21245);
			encounter.setXYZ(70400 + 110, 100300, -3514);
			final var enemy = encounter.doSpawn(false).asMonster();
			encounter.stopRespawn();
			require(destroyer.isAffectedBySkill(FRENZY), "Frenzy is active before the stock fight");
			destroyer.setTarget(enemy);
			destroyer.getAI().setIntentionAttack(enemy);
			final long battleEnd = System.currentTimeMillis() + 45_000;
			while (!enemy.isDead() && !destroyer.isDead() && (System.currentTimeMillis() < battleEnd))
			{
				Thread.sleep(100);
			}
			require(enemy.isDead() && !destroyer.isDead(), "stock Inquisitor fight finishes");
			System.out.printf("DESTROYER_LIMIT_FIGHT npc=21245 dead=true hp=%.1f mp=%.1f%n", destroyer.getCurrentHp(), destroyer.getCurrentMp());
			farmer.cancelActiveTrain(destroyer.getObjectId(), System.currentTimeMillis());
			require(!farmer.shouldHoldHealForLimitPrep(destroyer), "retreat releases the heal hold");
			// Verify timeout release of LIMIT_PREP resumes normal healing.
			final long tNow = System.currentTimeMillis();
			final var timeoutSession = farmer.startSession(destroyer.getObjectId(), destroyer.getPlayerClass(), destroyer.getLocation(), tNow);
			timeoutSession.transition(TrainState.LIMIT_PREP, tNow);
			setResources(destroyer, 28, destroyer.getMaxMp());
			require(farmer.shouldHoldHealForLimitPrep(destroyer), "timeout check starts with heal hold");
			final TrainState afterTimeout = PhantomTrainFarmer.evaluateNextState(timeoutSession, tNow + PhantomTrainFarmer.LIMIT_PREP_TIMEOUT_MS + 100L, 3, true, 28.0, true);
			require(afterTimeout == TrainState.AOE_BURN, "LIMIT_PREP timeout transitions to AOE_BURN");
			timeoutSession.transition(afterTimeout, tNow + PhantomTrainFarmer.LIMIT_PREP_TIMEOUT_MS + 100L);
			require(!farmer.shouldHoldHealForLimitPrep(destroyer), "timeout releases the heal hold");
			final boolean afterTimeoutHeal = heal(bishop, destroyer, true, "after-timeout");
			farmer.cancelActiveTrain(destroyer.getObjectId(), System.currentTimeMillis());

			// Verify single death count and separate failed limit-prep record.
			final boolean prevPsych = PhantomConfig.PSYCHOLOGY_ENABLED;
			final boolean prevLearn = PhantomConfig.LEARNING_ENABLED;
			PhantomConfig.PSYCHOLOGY_ENABLED = true;
			PhantomConfig.LEARNING_ENABLED = true;
			try
			{
				final var pe = PhantomPsychologyEngine.getInstance();
				final var le = PhantomLearningEngine.getInstance();
				final int deathsBefore = pe.getOrCreate(destroyer.getObjectId(), destroyer.getName()).toSnapshot().recentDeaths();
				final long analyzedBefore = le.deathsAnalyzed.get();
				final long abortedBefore = farmer.trainsAborted.get();
				final double retreatBefore = le.getRetreatThresholdRatio("DESTROYER");
				final var failPrep = farmer.startSession(destroyer.getObjectId(), destroyer.getPlayerClass(), destroyer.getLocation(), System.currentTimeMillis());
				failPrep.transition(TrainState.LIMIT_PREP, System.currentTimeMillis());
				// Bind the owner exactly as the live tickTrain path does, so the death is attributed.
				final var bind = failPrep.getClass().getDeclaredMethod("bind", Player.class);
				bind.setAccessible(true);
				bind.invoke(failPrep, destroyer);
				final boolean wasInLimitPrep = farmer.onPhantomDeath(destroyer);
				le.recordDeathMistake(destroyer, null, false, 18.0, wasInLimitPrep);
				final int deathsAfter = pe.getOrCreate(destroyer.getObjectId(), destroyer.getName()).toSnapshot().recentDeaths();
				final long analyzedAfter = le.deathsAnalyzed.get();
				final long abortedAfter = farmer.trainsAborted.get();
				final double retreatAfter = le.getRetreatThresholdRatio("DESTROYER");
				require(wasInLimitPrep, "failed LIMIT_PREP death flagged separately");
				require((deathsAfter - deathsBefore) == 1, "single death count in psychology");
				require((abortedAfter - abortedBefore) == 1, "single train abort recorded");
				require((analyzedAfter - analyzedBefore) == 1, "learning recorded death analysis");
				require(Double.compare(retreatAfter, retreatBefore) == 0, "failed limit-prep does not inflate retreat threshold");
				System.out.printf("DESTROYER_LIMIT_DEATH_RECORD wasInLimitPrep=%s deathDelta=%d abortDelta=%d retreatUnchanged=%s%n",
					wasInLimitPrep, deathsAfter - deathsBefore, abortedAfter - abortedBefore, Double.compare(retreatAfter, retreatBefore) == 0);
			}
			finally
			{
				PhantomConfig.PSYCHOLOGY_ENABLED = prevPsych;
				PhantomConfig.LEARNING_ENABLED = prevLearn;
			}

			require(held && emergency && recovery && afterTimeoutHeal, "native party healing in preparation, emergency, recovery and timeout");
			System.out.println("DESTROYER_LIMIT_PARTY_PASS");
		}
		finally
		{
			farmer.cancelActiveTrain(destroyer.getObjectId(), System.currentTimeMillis());
			if ((encounter != null) && (encounter.getLastSpawn() != null))
			{
				encounter.getLastSpawn().deleteMe();
			}
			for (Player player : new Player[] { bishop, destroyer, interrupted })
			{
				player.deleteMe();
			}
		}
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
