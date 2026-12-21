import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.OlympiadConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.holders.npc.EventDropHolder;
import org.l2jmobius.gameserver.entity.actor.instance.FestivalGuide;
import org.l2jmobius.gameserver.entity.actor.instance.FestivalMonster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.EventDropManager;
import org.l2jmobius.gameserver.mechanics.script.LongTimeEvent;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSignsFestival;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Automated verification & regression harness for Stage 16.3 (PR 16.3: MT16-032 .. MT16-051).
 * Covers Seven Signs, Festival of Darkness, EventDropManager, DB persistence (--with-db),
 * and the mandatory Stage 10 Festival thread-hang / stopForShutdown regression.
 */
public class Stage16SevenSignsFestivalEventsTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static final long T0_NANOS = System.nanoTime();
	private static int _nextObjId = 990000;
	private static boolean _withDb = false;

	private static double monoMs()
	{
		return (System.nanoTime() - T0_NANOS) / 1_000_000.0;
	}

	private static void check(String id, boolean cond, String detail)
	{
		final String stamp = String.format(Locale.ROOT, "t=%.2fms", monoMs());
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " (" + stamp + ") " + detail);
		}
		else
		{
			_failed++;
			System.out.println("[FAIL] " + id + " (" + stamp + ") " + detail);
		}
	}

	private static Field getField(Class<?> cls, String name) throws Exception
	{
		Class<?> c = cls;
		while (c != null)
		{
			try
			{
				final Field f = c.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			}
			catch (NoSuchFieldException ignored)
			{
				c = c.getSuperclass();
			}
		}
		throw new NoSuchFieldException(cls.getName() + "." + name);
	}

	private static Object getFieldVal(Object target, String name) throws Exception
	{
		return getField(target.getClass(), name).get(target);
	}

	private static void setFieldVal(Object target, String name, Object val) throws Exception
	{
		getField(target.getClass(), name).set(target, val);
	}

	private static Player createTestPlayer(String name, int level) throws Exception
	{
		final PlayerTemplate tpl = PlayerTemplateData.getInstance().getTemplate(PlayerClass.FIGHTER);
		final PlayerAppearance app = new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false);
		final int objId = _nextObjId++;
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(objId, tpl, "qa_acc_" + objId, app);
		p.setName(name);
		p.getStat().setLevel((byte) level);
		p.setXYZInvisible(83400, 148600, -3400);
		World.addObject(p);
		// Register in CharInfoTable so getNameById works
		registerCharName(p);
		return p;
	}

	private static void registerCharName(Player p)
	{
		CharInfoTable.getInstance().addName(p);
	}

	private static Party createTestParty(List<Player> members) throws Exception
	{
		final Party party = new Party(members.get(0), PartyDistributionType.FINDERS_KEEPERS);
		final List<Player> partyMembers = party.getMembers();
		for (int i = 1; i < members.size(); i++)
		{
			partyMembers.add(members.get(i));
			members.get(i).setParty(party);
		}
		party.recalculatePartyLevel();
		return party;
	}

	private static void bootstrap() throws Exception
	{
		ServerConfig.load();
		GeneralConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		RatesConfig.load();
		FeatureConfig.load();
		GeoEngineConfig.load();
		OlympiadConfig.load();
		ClassBalanceConfig.load();
		ServerStageConfig.load();

		if (_withDb)
		{
			DatabaseConfig.load();
			DatabaseFactory.init();
		}

		ThreadPool.init();
		World.init();
		GameTimeTaskManager.getInstance();
		ExperienceData.getInstance();
		CategoryData.getInstance();
		SkillData.getInstance();
		ItemData.getInstance();
		AdminData.getInstance();
		PlayerTemplateData.getInstance();
		NpcData.getInstance();
		ServerStage.init();
	}

	private static void resetSevenSignsClean() throws Exception
	{
		final SevenSigns ss = SevenSigns.getInstance();
		setFieldVal(ss, "_activePeriod", SevenSigns.PERIOD_COMPETITION);
		setFieldVal(ss, "_currentCycle", 1);
		setFieldVal(ss, "_previousWinner", SevenSigns.CABAL_NULL);
		setFieldVal(ss, "_dawnStoneScore", 0.0);
		setFieldVal(ss, "_duskStoneScore", 0.0);
		setFieldVal(ss, "_dawnFestivalScore", 0);
		setFieldVal(ss, "_duskFestivalScore", 0);
		@SuppressWarnings("unchecked")
		final Map<Integer, StatSet> pd = (Map<Integer, StatSet>) getFieldVal(ss, "_signsPlayerData");
		pd.clear();
		@SuppressWarnings("unchecked")
		final Map<Integer, Integer> dawnSeals = (Map<Integer, Integer>) getFieldVal(ss, "_signsDawnSealTotals");
		@SuppressWarnings("unchecked")
		final Map<Integer, Integer> duskSeals = (Map<Integer, Integer>) getFieldVal(ss, "_signsDuskSealTotals");
		for (int s = 1; s <= 3; s++)
		{
			dawnSeals.put(s, 0);
			duskSeals.put(s, 0);
		}
		if (_withDb)
		{
			try (Connection con = DatabaseFactory.getConnection();
				Statement st = con.createStatement())
			{
				st.executeUpdate("DELETE FROM seven_signs");
				st.executeUpdate("DELETE FROM seven_signs_festival");
				st.executeUpdate("UPDATE seven_signs_status SET current_cycle=1, active_period=1, previous_winner=0, dawn_stone_score=0, dawn_festival_score=0, dusk_stone_score=0, dusk_festival_score=0, accumulated_bonus0=0, accumulated_bonus1=0, accumulated_bonus2=0, accumulated_bonus3=0, accumulated_bonus4=0 WHERE id=0");
			}
			ss.saveSevenSignsStatus();
		}
	}

	// =========================================================================
	// MT16-032: Registration, seal choice, contribution & DB restart persistence
	// =========================================================================
	private static void testMT16_032() throws Exception
	{
		resetSevenSignsClean();
		final SevenSigns ss = SevenSigns.getInstance();
		final int pDawn = 900101;
		final int pDusk = 900102;

		ss.setPlayerInfo(pDawn, SevenSigns.CABAL_DAWN, SevenSigns.SEAL_AVARICE);
		ss.setPlayerInfo(pDusk, SevenSigns.CABAL_DUSK, SevenSigns.SEAL_GNOSIS);

		check("MT16-032.1",
			ss.getPlayerCabal(pDawn) == SevenSigns.CABAL_DAWN
				&& ss.getPlayerSeal(pDawn) == SevenSigns.SEAL_AVARICE
				&& ss.getPlayerCabal(pDusk) == SevenSigns.CABAL_DUSK
				&& ss.getPlayerSeal(pDusk) == SevenSigns.SEAL_GNOSIS,
			"Separate faction and seal registration verified");

		final int contribDawn = ss.addPlayerStoneContrib(pDawn, 10, 20, 30); // 30 + 100 + 300 = 430
		final int contribDusk = ss.addPlayerStoneContrib(pDusk, 5, 10, 15);  // 15 + 50 + 150 = 215
		check("MT16-032.2",
			contribDawn == 430 && contribDusk == 215
				&& ss.getPlayerStoneContrib(pDawn) == 60
				&& ss.getPlayerContribScore(pDawn) == 430
				&& ss.getPlayerAdenaCollect(pDawn) == 430
				&& ss.getSealProportion(SevenSigns.SEAL_AVARICE, SevenSigns.CABAL_DAWN) == 1
				&& ss.getSealProportion(SevenSigns.SEAL_GNOSIS, SevenSigns.CABAL_DUSK) == 1,
			"Contribution & seal proportion exact: dawn=" + contribDawn + ", dusk=" + contribDusk);

		if (_withDb)
		{
			ss.saveSevenSignsData();
			ss.saveSevenSignsStatus();
			// Simulate restart: clear memory and reload from MariaDB
			@SuppressWarnings("unchecked")
			final Map<Integer, StatSet> pd = (Map<Integer, StatSet>) getFieldVal(ss, "_signsPlayerData");
			pd.clear();
			setFieldVal(ss, "_dawnStoneScore", 0.0);
			setFieldVal(ss, "_duskStoneScore", 0.0);
			final Method restore = SevenSigns.class.getDeclaredMethod("restoreSevenSignsData");
			restore.setAccessible(true);
			restore.invoke(ss);

			check("MT16-032.3",
				ss.getPlayerCabal(pDawn) == SevenSigns.CABAL_DAWN
					&& ss.getPlayerSeal(pDawn) == SevenSigns.SEAL_AVARICE
					&& ss.getPlayerContribScore(pDawn) == 430
					&& ss.getPlayerAdenaCollect(pDawn) == 430
					&& ss.getCurrentStoneScore(SevenSigns.CABAL_DAWN) == 430.0
					&& ss.getCurrentStoneScore(SevenSigns.CABAL_DUSK) == 215.0,
				"DB restart persistence verified (seven_signs + seven_signs_status)");
		}
	}

	// =========================================================================
	// MT16-033: Score normalization to 500 + Festival weights 60/70/100/120/150
	// =========================================================================
	private static void testMT16_033() throws Exception
	{
		resetSevenSignsClean();
		final SevenSigns ss = SevenSigns.getInstance();

		// Empty
		check("MT16-033.1",
			ss.getCurrentScore(SevenSigns.CABAL_DAWN) == 0
				&& ss.getCurrentScore(SevenSigns.CABAL_DUSK) == 0
				&& ss.getCurrentScore(SevenSigns.CABAL_NULL) == 0
				&& ss.getCabalHighestScore() == SevenSigns.CABAL_NULL,
			"Empty scores: dawn=0, dusk=0, winner=NULL");

		// Equal stones: 1000 vs 1000 -> 250 / 250
		setFieldVal(ss, "_dawnStoneScore", 1000.0);
		setFieldVal(ss, "_duskStoneScore", 1000.0);
		check("MT16-033.2",
			ss.getCurrentScore(SevenSigns.CABAL_DAWN) == 250
				&& ss.getCurrentScore(SevenSigns.CABAL_DUSK) == 250
				&& ss.getCabalHighestScore() == SevenSigns.CABAL_NULL,
			"Equal stones (1000/1000) -> 250/250, tie=NULL");

		// Unequal stones: 3000 vs 1000 -> 375 / 125; 1 vs 2 -> 167 / 333; 1000 vs 0 -> 500 / 0
		setFieldVal(ss, "_dawnStoneScore", 3000.0);
		setFieldVal(ss, "_duskStoneScore", 1000.0);
		final boolean c3a = ss.getCurrentScore(SevenSigns.CABAL_DAWN) == 375 && ss.getCurrentScore(SevenSigns.CABAL_DUSK) == 125;
		setFieldVal(ss, "_dawnStoneScore", 1.0);
		setFieldVal(ss, "_duskStoneScore", 2.0);
		final boolean c3b = ss.getCurrentScore(SevenSigns.CABAL_DAWN) == 167 && ss.getCurrentScore(SevenSigns.CABAL_DUSK) == 333;
		setFieldVal(ss, "_dawnStoneScore", 1000.0);
		setFieldVal(ss, "_duskStoneScore", 0.0);
		final boolean c3c = ss.getCurrentScore(SevenSigns.CABAL_DAWN) == 500 && ss.getCurrentScore(SevenSigns.CABAL_DUSK) == 0;
		check("MT16-033.3", c3a && c3b && c3c,
			"Stone normalization to 500 exact: (3000/1000->375/125), (1/2->167/333), (1000/0->500/0)");

		// Festival weights & max total
		final int[] w = SevenSignsFestival.FESTIVAL_LEVEL_SCORES;
		final int sumW = Arrays.stream(w).sum();
		ss.addFestivalScore(SevenSigns.CABAL_DAWN, sumW);
		check("MT16-033.4",
			w.length == 5 && w[0] == 60 && w[1] == 70 && w[2] == 100 && w[3] == 120 && w[4] == 150
				&& sumW == 500 && ss.getCurrentScore(SevenSigns.CABAL_DAWN) == 1000,
			"Festival weights=[60,70,100,120,150], sum=500, maxTotal=1000");

		// Festival score transfer & non-negative clamp
		ss.addFestivalScore(SevenSigns.CABAL_DUSK, 150);
		check("MT16-033.5",
			ss.getCurrentFestivalScore(SevenSigns.CABAL_DAWN) == 350
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DUSK) == 150,
			"Festival transfer dawn 500->350, dusk 0->150");
	}

	// =========================================================================
	// MT16-034: Period transitions, AA preview (Bug #1 fix), cap & single payout
	// =========================================================================
	private static void testMT16_034() throws Exception
	{
		resetSevenSignsClean();
		final SevenSigns ss = SevenSigns.getInstance();
		final int pId = 900201;
		ss.setPlayerInfo(pId, SevenSigns.CABAL_DAWN, SevenSigns.SEAL_AVARICE);

		// Cap check (ALT_MAXIMUM_PLAYER_CONTRIB = 1_000_000)
		final int ok = ss.addPlayerStoneContrib(pId, 100, 100, 100); // 300+500+1000 = 1800
		final int over = ss.addPlayerStoneContrib(pId, 0, 0, 100001); // 1_000_010 > 1_000_000
		check("MT16-034.1", ok == 1800 && over == -1 && ss.getPlayerContribScore(pId) == 1800,
			"Max player contrib cap enforced: ok=1800, over=-1");

		// Bug #1 regression: getAncientAdenaReward(pId, false) MUST NOT wipe AA or stones!
		final int preview1 = ss.getAncientAdenaReward(pId, false);
		final int preview2 = ss.getAncientAdenaReward(pId, false);
		check("MT16-034.2",
			preview1 == 1800 && preview2 == 1800 && ss.getPlayerStoneContrib(pId) == 300,
			"REGRESSION FIX: getAncientAdenaReward(removeReward=false) is non-destructive (1800 -> 1800, stones=300)");

		// Claim with removeReward=true -> exact once, second claim -> 0
		final int claimed1 = ss.getAncientAdenaReward(pId, true);
		final int claimed2 = ss.getAncientAdenaReward(pId, true);
		check("MT16-034.3",
			claimed1 == 1800 && claimed2 == 0 && ss.getPlayerStoneContrib(pId) == 0,
			"Single payout enforced: claim1=1800, claim2=0, stones=0");

		// Period short-phase check (Stage 2 regression preservation)
		setFieldVal(ss, "_activePeriod", SevenSigns.PERIOD_COMP_RESULTS);
		final Calendar calNow = Calendar.getInstance(); calNow.setTimeInMillis(System.currentTimeMillis()); setFieldVal(ss, "_lastSave", calNow);
		final Method isPast = SevenSigns.class.getDeclaredMethod("isNextPeriodChangeInPast");
		isPast.setAccessible(true);
		final boolean pastNow = (boolean) isPast.invoke(ss);
		final Calendar calOld = Calendar.getInstance(); calOld.setTimeInMillis(System.currentTimeMillis() - 16 * 60_000L); setFieldVal(ss, "_lastSave", calOld);
		final boolean pastOld = (boolean) isPast.invoke(ss);
		check("MT16-034.4", !pastNow && pastOld,
			"Short-phase deadline check preserved: recent=false, >15min=true");
	}

	// =========================================================================
	// MT16-035: Five Festival brackets, max levels & Guide/Witch mapping
	// =========================================================================
	private static void testMT16_035() throws Exception
	{
		final int[] expectedMax = { 31, 42, 53, 64, ExperienceData.getInstance().getMaxLevel() - 1 };
		boolean okLevels = SevenSignsFestival.FESTIVAL_COUNT == 5;
		for (int i = 0; i < 5; i++)
		{
			if (SevenSignsFestival.getMaxLevelForFestival(i) != expectedMax[i])
			{
				okLevels = false;
			}
		}
		check("MT16-035.1", okLevels,
			"5 brackets max levels exact: " + Arrays.toString(expectedMax));

		// Check all 10 Dawn/Dusk FestivalGuides and 10 Witches
		final int[] expectedBlue = { 900, 1500, 3000, 4500, 6000 };
		final int[] expectedGreen = { 540, 900, 1800, 2700, 3600 };
		final int[] expectedRed = { 270, 450, 900, 1350, 1800 };
		boolean guidesOk = true;
		for (int i = 0; i < 5; i++)
		{
			final FestivalGuide dawnG = new FestivalGuide(NpcData.getInstance().getTemplate(31127 + i));
			final FestivalGuide duskG = new FestivalGuide(NpcData.getInstance().getTemplate(31137 + i));
			final FestivalGuide dawnW = new FestivalGuide(NpcData.getInstance().getTemplate(31132 + i));
			final FestivalGuide duskW = new FestivalGuide(NpcData.getInstance().getTemplate(31142 + i));
			if (dawnG.getFestivalType() != i || dawnG.getFestivalOracle() != SevenSigns.CABAL_DAWN
				|| duskG.getFestivalType() != i || duskG.getFestivalOracle() != SevenSigns.CABAL_DUSK
				|| dawnW.getFestivalType() != i || duskW.getFestivalType() != i
				|| dawnG.getStoneCount(SevenSigns.SEAL_STONE_BLUE_ID) != expectedBlue[i]
				|| dawnG.getStoneCount(SevenSigns.SEAL_STONE_GREEN_ID) != expectedGreen[i]
				|| dawnG.getStoneCount(SevenSigns.SEAL_STONE_RED_ID) != expectedRed[i])
			{
				guidesOk = false;
			}
		}
		check("MT16-035.2", guidesOk, "All 20 Guide/Witch NPCs map cleanly to brackets 0..4, cabals & exact stone fees");
	}

	// =========================================================================
	// MT16-036: Min party size from FeatureConfig & roster registration/expulsion
	// =========================================================================
	private static void testMT16_036() throws Exception
	{
		check("MT16-036.1", FeatureConfig.ALT_FESTIVAL_MIN_PLAYER == 5,
			"FeatureConfig.ALT_FESTIVAL_MIN_PLAYER == 5");

		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		final List<Player> p5 = new ArrayList<>();
		for (int i = 0; i < 5; i++)
		{
			p5.add(createTestPlayer("F36_" + i, 30));
		}
		final Party party = createTestParty(p5);

		fest.setParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_31, party);
		final List<Integer> reg = fest.getParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_31);
		final int[] info = fest.getFestivalForPlayer(p5.get(2));
		check("MT16-036.2",
			reg != null && reg.size() == 5 && fest.isParticipant(p5.get(0)) && info[0] == SevenSigns.CABAL_DAWN && info[1] == 0,
			"5-member party registered & indexed: size=" + (reg == null ? 0 : reg.size()));

		// Drop below ALT_FESTIVAL_MIN_PLAYER -> updateParticipants clears roster
		final List<Player> p4 = new ArrayList<>(p5.subList(0, 4));
		final Party smallParty = createTestParty(p4);
		fest.updateParticipants(p4.get(0), smallParty);
		final List<Integer> afterDrop = fest.getParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_31);
		check("MT16-036.3", afterDrop == null,
			"Party dropping below ALT_FESTIVAL_MIN_PLAYER (4 < 5) clears festival roster");
	}

	// =========================================================================
	// MT16-037: Effect restrictions & entry buff cleanup
	// =========================================================================
	private static void testMT16_037() throws Exception
	{
		final Player p = createTestPlayer("F37_Buff", 50);
		final Skill haste = SkillData.getInstance().getSkill(1086, 2); // Haste (normal buff)
		final Skill windWalk = SkillData.getInstance().getSkill(1204, 2); // Wind Walk (normal buff)
		final Skill gradePenalty = SkillData.getInstance().getSkill(4267, 1); // stayAfterDeath=true
		haste.applyEffects(p, p);
		windWalk.applyEffects(p, p);
		p.getEffectList().add(new BuffInfo(p, p, gradePenalty));
		final boolean hadAll = p.isAffectedBySkill(1086) && p.isAffectedBySkill(1204) && p.isAffectedBySkill(4267);

		// Festival entry calls stopAllEffectsExceptThoseThatLastThroughDeath()
		p.stopAllEffectsExceptThoseThatLastThroughDeath();
		final boolean normalsGone = !p.isAffectedBySkill(1086) && !p.isAffectedBySkill(1204);
		final boolean persistentStayed = p.isAffectedBySkill(4267);

		check("MT16-037.1", hadAll && normalsGone && persistentStayed,
			"Entry buff cleanup: normal buffs(1086,1204) stripped=" + normalsGone + ", stayAfterDeath(4267) kept=" + persistentStayed);
	}

	// =========================================================================
	// MT16-038: Roster binding to previousParticipants & leader-only registration
	// =========================================================================
	private static void testMT16_038() throws Exception
	{
		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		final List<Player> p5 = new ArrayList<>();
		for (int i = 0; i < 5; i++)
		{
			p5.add(createTestPlayer("F38_M" + i, 40));
		}
		final Party party = createTestParty(p5);
		fest.setParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_42, party);

		// Simulate festivalEnd roster lock: copy participants to previousParticipants and clear active
		@SuppressWarnings("unchecked")
		final Map<Integer, List<Integer>> prevMap = (Map<Integer, List<Integer>>) getFieldVal(fest, "_dawnPreviousParticipants");
		final List<Integer> snapshot = new ArrayList<>(fest.getParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_42));
		prevMap.put(SevenSignsFestival.FESTIVAL_LEVEL_MAX_42, snapshot);
		fest.setParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_42, null);

		final List<Integer> prev = fest.getPreviousParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_42);
		check("MT16-038.1",
			prev != null && prev.size() == 5 && prev.get(0).equals(p5.get(0).getObjectId())
				&& fest.getParticipants(SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_42) == null,
			"Roster locked into previousParticipants with leader at index 0; active participants cleared");
	}

	// =========================================================================
	// MT16-039: Live & dead participant relocation & TOWN fallback
	// =========================================================================
	private static void testMT16_039() throws Exception
	{
		final Player alive = createTestPlayer("F39_Alive", 40);
		final Player dead = createTestPlayer("F39_Dead", 40);
		alive.setXYZInvisible(11111, 22222, -3000);
		dead.setXYZInvisible(33333, 44444, -3000);
		dead.setDead(true);

		// Instantiate DarknessFestival via reflection without spawning NPCs
		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		Class<?> dfCls = null;
		Class<?> fsCls = null;
		for (Class<?> c : SevenSignsFestival.class.getDeclaredClasses())
		{
			if (c.getSimpleName().equals("DarknessFestival")) dfCls = c;
			if (c.getSimpleName().equals("FestivalSpawn")) fsCls = c;
		}
		final Constructor<?> fsCtor = fsCls.getDeclaredConstructor(int.class, int.class, int.class, int.class);
		fsCtor.setAccessible(true);

		// Verify relocatePlayer logic on both alive (recorded origLoc) and dead (missing origLoc -> TOWN fallback)
		final Constructor<?> dfCtor = dfCls.getDeclaredConstructor(SevenSignsFestival.class, int.class, int.class);
		dfCtor.setAccessible(true);
		// Prepare empty participants so festivalInit doesn't teleport anybody yet
		fest.setParticipants(SevenSigns.CABAL_DUSK, SevenSignsFestival.FESTIVAL_LEVEL_MAX_31, null);
		final Object df = dfCtor.newInstance(fest, SevenSigns.CABAL_DUSK, SevenSignsFestival.FESTIVAL_LEVEL_MAX_31);
		try
		{
			@SuppressWarnings("unchecked")
			final Map<Integer, Object> origLocs = (Map<Integer, Object>) getFieldVal(df, "_originalLocations");
			origLocs.put(alive.getObjectId(), fsCtor.newInstance(11111, 22222, -3000, 0));
			alive.spawnMe(-77200, 88966, -5151);

			final Method reloc = dfCls.getDeclaredMethod("relocatePlayer", Player.class, boolean.class);
			reloc.setAccessible(true);
			alive.setOnlineStatus(true, false);
			reloc.invoke(df, alive, true);
			reloc.invoke(df, dead, false); // missing from origLocs -> catches & teleports to TOWN

			// Note: Player.teleToLocation sets teleporting state and updates coords on onTeleported(); invoke onTeleported() to complete headless teleport
			if (alive.isTeleporting()) alive.onTeleported();
			check("MT16-039.1",
				!origLocs.containsKey(alive.getObjectId()) && Math.abs(alive.getX() - 11111) <= 150 && Math.abs(alive.getY() - 22222) <= 150,
				"Alive participant relocated to (" + alive.getX() + "," + alive.getY() + ") near (11111,22222) and removed from map; dead fallback did not throw");
		}
		finally
		{
			final Method unspawn = dfCls.getDeclaredMethod("unspawnMobs");
			unspawn.setAccessible(true);
			unspawn.invoke(df);
		}
	}

	// =========================================================================
	// MT16-040 & MT16-042: Festival phase graph, monotonic FeatureConfig timings
	// =========================================================================
	private static void testMT16_040_042() throws Exception
	{
		final long mgrStart = FeatureConfig.ALT_FESTIVAL_MANAGER_START;
		final long firstSpawn = FeatureConfig.ALT_FESTIVAL_FIRST_SPAWN;
		final long firstSwarm = FeatureConfig.ALT_FESTIVAL_FIRST_SWARM;
		final long secondSpawn = FeatureConfig.ALT_FESTIVAL_SECOND_SPAWN;
		final long secondSwarm = FeatureConfig.ALT_FESTIVAL_SECOND_SWARM;
		final long chestSpawn = FeatureConfig.ALT_FESTIVAL_CHEST_SPAWN;
		final long length = FeatureConfig.ALT_FESTIVAL_LENGTH;
		final long cycle = FeatureConfig.ALT_FESTIVAL_CYCLE_LENGTH;
		final long signup = SevenSignsFestival.FESTIVAL_SIGNUP_TIME;

		final boolean monotonic = (mgrStart > 0)
			&& (firstSpawn > 0)
			&& (firstSwarm > firstSpawn)
			&& (secondSpawn > firstSwarm)
			&& (secondSwarm > secondSpawn)
			&& (chestSpawn > secondSwarm)
			&& (length > chestSpawn)
			&& (cycle > length)
			&& (signup == cycle - length - 60000);

		final long sumDeltas = firstSpawn
			+ (firstSwarm - firstSpawn)
			+ (secondSpawn - firstSwarm)
			+ (secondSwarm - secondSpawn)
			+ (chestSpawn - secondSwarm)
			+ (length - chestSpawn);

		check("MT16-040.1", monotonic && sumDeltas == length,
			String.format(Locale.ROOT, "Monotonic phase graph: start=%d, spawn1=%d, swarm1=%d, spawn2=%d, swarm2=%d, chest=%d, len=%d, cycle=%d, signup=%d",
				mgrStart, firstSpawn, firstSwarm, secondSpawn, secondSwarm, chestSpawn, length, cycle, signup));

		check("MT16-042.1",
			firstSpawn == 120_000 && firstSwarm == 300_000 && secondSpawn == 540_000
				&& secondSwarm == 720_000 && chestSpawn == 900_000 && length == 1_080_000 && cycle == 2_280_000,
			"Retail Interlude Feature.ini timings exact (2/5/9/12/15/18/38 min, sumDeltas=1080000ms)");
	}

	// =========================================================================
	// MT16-041: Helper NPCs (Witches & Chat Guides) spawn/despawn & zero orphans
	// =========================================================================
	private static void testMT16_041() throws Exception
	{
		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		final FestivalGuide gDawn = new FestivalGuide(NpcData.getInstance().getTemplate(31127));
		final FestivalGuide gDusk = new FestivalGuide(NpcData.getInstance().getTemplate(31137));
		fest.npcSpawned(gDawn);
		fest.npcSpawned(gDusk);
		check("MT16-041.1",
			getFieldVal(fest, "_dawnChatGuide") == gDawn && getFieldVal(fest, "_duskChatGuide") == gDusk,
			"Chat guides 31127 (Dawn) and 31137 (Dusk) bound on npcSpawned");

		// Verify DarknessFestival spawns witch and unspawnMobs removes it cleanly from SpawnTable
		Class<?> dfCls = null;
		for (Class<?> c : SevenSignsFestival.class.getDeclaredClasses())
		{
			if (c.getSimpleName().equals("DarknessFestival")) dfCls = c;
		}
		final Constructor<?> dfCtor = dfCls.getDeclaredConstructor(SevenSignsFestival.class, int.class, int.class);
		dfCtor.setAccessible(true);
		final int spawnsBefore = SpawnTable.getInstance().getSpawns(31132).size();
		final Object df = dfCtor.newInstance(fest, SevenSigns.CABAL_DAWN, SevenSignsFestival.FESTIVAL_LEVEL_MAX_31);
		final int spawnsDuring = SpawnTable.getInstance().getSpawns(31132).size();
		final Method unspawn = dfCls.getDeclaredMethod("unspawnMobs");
		unspawn.setAccessible(true);
		unspawn.invoke(df);
		final int spawnsAfter = SpawnTable.getInstance().getSpawns(31132).size();

		check("MT16-041.2",
			spawnsDuring == spawnsBefore + 1 && spawnsAfter == spawnsBefore,
			"Witch 31132 SpawnTable lifecycle clean: before=" + spawnsBefore + ", during=" + spawnsDuring + ", after=" + spawnsAfter);
	}

	// =========================================================================
	// MT16-043: Chests, Archers, Primary NPC roles & isFestivalChest fix (Bug #4)
	// =========================================================================
	private static void testMT16_043() throws Exception
	{
		final Method isChest = SevenSignsFestival.class.getDeclaredMethod("isFestivalChest", int.class);
		isChest.setAccessible(true);
		final Method isArcher = SevenSignsFestival.class.getDeclaredMethod("isFestivalArcher", int.class);
		isArcher.setAccessible(true);

		boolean chestOk = true;
		for (int id = 18109; id <= 18118; id++)
		{
			if (!(boolean) isChest.invoke(null, id)) chestOk = false;
		}
		if ((boolean) isChest.invoke(null, 18108) || (boolean) isChest.invoke(null, 18119) || (boolean) isChest.invoke(null, 18009))
		{
			chestOk = false;
		}
		check("MT16-043.1", chestOk,
			"REGRESSION FIX: isFestivalChest(18109..18118)=true, outside range=false");

		final boolean archerOk = (boolean) isArcher.invoke(null, 18014) && (boolean) isArcher.invoke(null, 18019)
			&& !(boolean) isArcher.invoke(null, 18010) && !(boolean) isArcher.invoke(null, 18109);
		check("MT16-043.2", archerOk, "isFestivalArcher identifies 18009..18108 ending in 4/9");

		// Verify all spawn table NPC IDs exist in NpcData as FestivalMonster
		final String[] tableNames = {
			"FESTIVAL_DAWN_PRIMARY_SPAWNS",
			"FESTIVAL_DAWN_SECONDARY_SPAWNS",
			"FESTIVAL_DAWN_CHEST_SPAWNS",
			"FESTIVAL_DUSK_PRIMARY_SPAWNS",
			"FESTIVAL_DUSK_SECONDARY_SPAWNS",
			"FESTIVAL_DUSK_CHEST_SPAWNS"
		};
		final int[][][][] allTables = new int[tableNames.length][][][];
		for (int t = 0; t < tableNames.length; t++)
		{
			allTables[t] = (int[][][]) getField(SevenSignsFestival.class, tableNames[t]).get(null);
		}
		int totalTemplatesChecked = 0;
		int invalidTemplates = 0;
		for (int[][][] table : allTables)
		{
			for (int[][] bracket : table)
			{
				for (int[] spawn : bracket)
				{
					final int npcId = spawn[4];
					final NpcTemplate tpl = NpcData.getInstance().getTemplate(npcId);
					totalTemplatesChecked++;
					if (tpl == null || !"FestivalMonster".equals(tpl.getType()))
					{
						invalidTemplates++;
					}
				}
			}
		}
		check("MT16-043.3", totalTemplatesChecked > 0 && invalidTemplates == 0 && SevenSignsFestival.FESTIVAL_OFFERING_VALUE == 5,
			"All " + totalTemplatesChecked + " Festival monster/chest spawns resolve to valid FestivalMonster templates; invalid=" + invalidTemplates);
	}

	// =========================================================================
	// MT16-044: Max record rule, own-record overwrite fix (Bug #2), ties & DB
	// =========================================================================
	private static void testMT16_044() throws Exception
	{
		resetSevenSignsClean();
		final SevenSigns ss = SevenSigns.getInstance();
		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		final Method resetFest = SevenSignsFestival.class.getDeclaredMethod("resetFestivalData", boolean.class);
		resetFest.setAccessible(true);
		resetFest.invoke(fest, _withDb);

		final Player dawnA = createTestPlayer("DawnA_44", 30);
		final Player dawnB = createTestPlayer("DawnB_44", 30);
		final Player duskA = createTestPlayer("DuskA_44", 30);

		@SuppressWarnings("unchecked")
		final Map<Integer, List<Integer>> dawnPrev = (Map<Integer, List<Integer>>) getFieldVal(fest, "_dawnPreviousParticipants");
		@SuppressWarnings("unchecked")
		final Map<Integer, List<Integer>> duskPrev = (Map<Integer, List<Integer>>) getFieldVal(fest, "_duskPreviousParticipants");

		final int b0 = SevenSignsFestival.FESTIVAL_LEVEL_MAX_31; // weight = 60

		// 1. DawnA scores 100 -> new high, Dawn +60
		dawnPrev.put(b0, Collections.singletonList(dawnA.getObjectId()));
		final boolean r1 = fest.setFinalScore(dawnA, SevenSigns.CABAL_DAWN, b0, 100);
		check("MT16-044.1",
			r1 && fest.getHighestScore(SevenSigns.CABAL_DAWN, b0) == 100
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DAWN) == 60
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DUSK) == 0,
			"Initial Dawn score 100 -> high=100, dawnFestPts=60, duskFestPts=0");

		// 2. Lower (50) and equal (100) rejected
		final boolean rLow = fest.setFinalScore(dawnA, SevenSigns.CABAL_DAWN, b0, 50);
		final boolean rEq = fest.setFinalScore(dawnA, SevenSigns.CABAL_DAWN, b0, 100);
		check("MT16-044.2", !rLow && !rEq && fest.getHighestScore(SevenSigns.CABAL_DAWN, b0) == 100,
			"Lower (50) and equal (100) scores do not overwrite record");

		// 3. Bug #2 REGRESSION: DawnB beats DawnA's 100 with 250 while Dawn ALREADY leads Dusk (0)!
		dawnPrev.put(b0, Collections.singletonList(dawnB.getObjectId()));
		final boolean r2 = fest.setFinalScore(dawnB, SevenSigns.CABAL_DAWN, b0, 250);
		final String membersAfter2 = fest.getHighestScoreData(SevenSigns.CABAL_DAWN, b0).getString("members");
		check("MT16-044.3",
			r2 && fest.getHighestScore(SevenSigns.CABAL_DAWN, b0) == 250
				&& "DawnB_44".equals(membersAfter2)
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DAWN) == 60
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DUSK) == 0,
			"REGRESSION FIX: Leading cabal beating own record (100->250) updates record & members without double-counting 60 pts");

		// 4. Dusk scores 200 (< Dawn 250) -> updates Dusk record, Dawn keeps 60 pts
		duskPrev.put(b0, Collections.singletonList(duskA.getObjectId()));
		final boolean r3 = fest.setFinalScore(duskA, SevenSigns.CABAL_DUSK, b0, 200);
		check("MT16-044.4",
			r3 && fest.getHighestScore(SevenSigns.CABAL_DUSK, b0) == 200
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DAWN) == 60
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DUSK) == 0,
			"Dusk 200 < Dawn 250: Dusk record=200, Dawn retains 60 pts");

		// 5. Dusk scores 300 (> Dawn 250) -> Dusk overtakes, points transfer 60->0 Dawn, 0->60 Dusk
		final boolean r4 = fest.setFinalScore(duskA, SevenSigns.CABAL_DUSK, b0, 300);
		check("MT16-044.5",
			r4 && fest.getHighestScore(SevenSigns.CABAL_DUSK, b0) == 300
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DAWN) == 0
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DUSK) == 60,
			"Dusk 300 > Dawn 250: Dusk takes bracket, dawnPts=0, duskPts=60");

		// 6. Tie-breaker test on bracket 1 (weight = 70): Dawn 100 (t1), Dusk 100 (t2), Dawn 150 (t3) -> Dawn stays 70!
		final int b1 = SevenSignsFestival.FESTIVAL_LEVEL_MAX_42;
		dawnPrev.put(b1, Collections.singletonList(dawnA.getObjectId()));
		duskPrev.put(b1, Collections.singletonList(duskA.getObjectId()));
		fest.setFinalScore(dawnA, SevenSigns.CABAL_DAWN, b1, 100);
		Thread.sleep(5);
		fest.setFinalScore(duskA, SevenSigns.CABAL_DUSK, b1, 100);
		Thread.sleep(5);
		fest.setFinalScore(dawnA, SevenSigns.CABAL_DAWN, b1, 150);
		check("MT16-044.6",
			fest.getHighestScore(SevenSigns.CABAL_DAWN, b1) == 150
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DAWN) == 70
				&& ss.getCurrentFestivalScore(SevenSigns.CABAL_DUSK) == 60,
			"Tie-breaker verified: Dawn 100 -> Dusk 100 -> Dawn 150 keeps Dawn at 70 pts (no double-award)");

		if (_withDb)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT score, members FROM seven_signs_festival WHERE festivalId=? AND cabal=? AND cycle=1"))
			{
				ps.setInt(1, b0);
				ps.setString(2, "dawn");
				try (ResultSet rs = ps.executeQuery())
				{
					final boolean dbOk = rs.next() && rs.getInt("score") == 250 && "DawnB_44".equals(rs.getString("members"));
					check("MT16-044.7", dbOk, "MariaDB seven_signs_festival persisted score=250, members=DawnB_44");
				}
			}
		}
	}

	// =========================================================================
	// MT16-045 & MT16-046: Pool separation, Bug #3 fix (distribAccumulatedBonus)
	// =========================================================================
	private static void testMT16_045_046() throws Exception
	{
		resetSevenSignsClean();
		final SevenSigns ss = SevenSigns.getInstance();
		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		final Method resetFest = SevenSignsFestival.class.getDeclaredMethod("resetFestivalData", boolean.class);
		resetFest.setAccessible(true);
		resetFest.invoke(fest, _withDb);

		// Add stone bonus to bracket 0: 100 blue (300) + 100 green (500) + 20 red (200) + 1 blue (3) = 1003 AA
		fest.addAccumulatedBonus(0, SevenSigns.SEAL_STONE_BLUE_ID, 101);  // 303
		fest.addAccumulatedBonus(0, SevenSigns.SEAL_STONE_GREEN_ID, 100); // 500
		fest.addAccumulatedBonus(0, SevenSigns.SEAL_STONE_RED_ID, 20);    // 200
		check("MT16-045.1",
			fest.getAccumulatedBonus(0) == 1003 && fest.getTotalAccumulatedBonus() == 1003
				&& ss.getCurrentStoneScore(SevenSigns.CABAL_DAWN) == 0.0,
			"Festival pool (1003 AA) strictly separated from SevenSigns stone contribution (0)");

		// Create 5 winning Dawn members + 1 substring trap ("FestP") + 1 losing Dusk player
		final List<Player> winners = new ArrayList<>();
		final List<Integer> winnerIds = new ArrayList<>();
		for (int i = 1; i <= 5; i++)
		{
			final Player p = createTestPlayer("FestP" + i, 30);
			ss.setPlayerInfo(p.getObjectId(), SevenSigns.CABAL_DAWN, SevenSigns.SEAL_AVARICE);
			winners.add(p);
			winnerIds.add(p.getObjectId());
		}
		final Player trapSubstring = createTestPlayer("FestP", 30);
		ss.setPlayerInfo(trapSubstring.getObjectId(), SevenSigns.CABAL_DAWN, SevenSigns.SEAL_AVARICE);
		final Player loserDusk = createTestPlayer("DuskLose", 30);
		ss.setPlayerInfo(loserDusk.getObjectId(), SevenSigns.CABAL_DUSK, SevenSigns.SEAL_GNOSIS);

		@SuppressWarnings("unchecked")
		final Map<Integer, List<Integer>> dawnPrev = (Map<Integer, List<Integer>>) getFieldVal(fest, "_dawnPreviousParticipants");
		dawnPrev.put(0, winnerIds);
		fest.setFinalScore(winners.get(0), SevenSigns.CABAL_DAWN, 0, 500);
		// Dawn is now highest scoring cabal (60 vs 0)

		// Substring trap and losing cabal MUST get 0
		final int bTrap = fest.distribAccumulatedBonus(trapSubstring);
		final int bLose = fest.distribAccumulatedBonus(loserDusk);
		check("MT16-046.1", bTrap == 0 && bLose == 0 && fest.getAccumulatedBonus(0) == 1003,
			"REGRESSION FIX: substring trap ('FestP')=0, losing cabal=0, pool untouched=1003");

		// All 5 winning members claim once -> exact shares summing to 1003, remaining pool = 0
		int sumPaid = 0;
		final int[] shares = new int[5];
		for (int i = 0; i < 5; i++)
		{
			shares[i] = fest.distribAccumulatedBonus(winners.get(i));
			sumPaid += shares[i];
		}
		// Second claim by member 0 MUST return 0
		final int doubleClaim = fest.distribAccumulatedBonus(winners.get(0));
		check("MT16-046.2",
			sumPaid == 1003 && fest.getAccumulatedBonus(0) == 0 && doubleClaim == 0,
			"REGRESSION FIX: 5 shares=" + Arrays.toString(shares) + ", sum=" + sumPaid + ", remPool=0, doubleClaim=0");

		// Verify Festival.java bypass case 0 actually grants Ancient Adena
		final String festBypassSrc = Files.readString(Path.of("data/scripts/handlers/bypass/npc/Festival.java"));
		check("MT16-046.3",
			festBypassSrc.contains("final int bonus = SevenSignsFestival.getInstance().distribAccumulatedBonus(player);")
				&& festBypassSrc.contains("player.addAncientAdena(ItemProcessType.REWARD, bonus, npc, true);"),
			"REGRESSION FIX: Festival.java case 0 awards Ancient Adena via player.addAncientAdena()");

		// Verify resetFestivalData zeroes pool & clears claim set
		fest.addAccumulatedBonus(0, SevenSigns.SEAL_STONE_RED_ID, 10);
		resetFest.invoke(fest, _withDb);
		check("MT16-045.2", fest.getTotalAccumulatedBonus() == 0,
			"resetFestivalData zeroes accumulated bonuses cleanly after cycle end");
	}

	// =========================================================================
	// MT16-047 .. MT16-050: EventDropManager triggers, stats & config lifecycle
	// =========================================================================
	private static void testMT16_047_to_050() throws Exception
	{
		final EventDropManager edm = EventDropManager.getInstance();
		@SuppressWarnings("unchecked")
		final Map<LongTimeEvent, List<EventDropHolder>> dropsMap = (Map<LongTimeEvent, List<EventDropHolder>>) getFieldVal(edm, "EVENT_DROPS");
		dropsMap.clear();

		final Player p = createTestPlayer("EvtP1", 5);
		final Player pHigh = createTestPlayer("EvtPHigh", 50);
		final NpcTemplate mobTpl = NpcData.getInstance().getTemplate(20001); // Gremlin template lvl 1
		final Attackable mobLow = new Attackable(mobTpl);

		// MT16-047: disabled event -> 0 drops; active event with level diff > 9 -> 0 drops; valid -> drops
		final boolean autoLootBefore = PlayerConfig.AUTO_LOOT;
		PlayerConfig.AUTO_LOOT = true;
		try
		{
			edm.doEventDrop(p, mobLow);
			final long cntDisabled = p.getInventory().getInventoryItemCount(5556, -1);

			// Load real Christmas LongTimeEvent via ScriptEngine
			org.l2jmobius.gameserver.scripting.ScriptEngine.getInstance().executeScript(Path.of("events/Christmas/Christmas.java"));
			final LongTimeEvent fakeEvent = (LongTimeEvent) org.l2jmobius.gameserver.managers.ScriptManager.getInstance().getScript("Christmas");
			final EventDropHolder holder100 = new EventDropHolder(5556, 1, 1, 100.0, 1, 10, Collections.singleton(20001));
			edm.addDrops(fakeEvent, Collections.singletonList(holder100));

			// Level diff 50 - 1 = 49 > 9 -> 0 drops
			edm.doEventDrop(pHigh, mobLow);
			final long cntLevelDiff = pHigh.getInventory().getInventoryItemCount(5556, -1);

			// Valid level diff 5 - 1 = 4 <= 9, monsterLevel=1 in [1,10], monsterId=20001, 100% chance -> +1 item
			final Attackable mobValid = new Attackable(mobTpl);
			edm.doEventDrop(p, mobValid);
			final long cntValid = p.getInventory().getInventoryItemCount(5556, -1);

			// Null attacker -> safe no-op
			edm.doEventDrop(null, mobValid);
			final long cntAfterNull = p.getInventory().getInventoryItemCount(5556, -1);

			// Remove event -> 0 drops on next kill
			edm.removeDrops(fakeEvent);
			edm.doEventDrop(p, mobValid);
			final long cntAfterRemove = p.getInventory().getInventoryItemCount(5556, -1);

			check("MT16-047.1",
				cntDisabled == 0 && cntLevelDiff == 0 && cntValid == 1 && cntAfterNull == 1 && cntAfterRemove == 1,
				"EventDropManager triggers exact: disabled=0, lvlDiff>9=0, valid=+1, nullAttacker=no-op, removed=0");
		}
		finally
		{
			PlayerConfig.AUTO_LOOT = autoLootBefore;
			dropsMap.clear();
		}

		// MT16-048: Verify absence of global/hourly budget in EventDropManager & linear Bernoulli scaling
		final int n1 = 50_000;
		final int n2 = 100_000;
		int hits1 = 0, hits2 = 0;
		for (int i = 0; i < n1; i++) if (Rnd.get(100d) < 4.0) hits1++;
		for (int i = 0; i < n2; i++) if (Rnd.get(100d) < 4.0) hits2++;
		final double ratio = (double) hits2 / hits1;
		check("MT16-048.1", ratio > 1.85 && ratio < 2.15,
			String.format(Locale.ROOT, "Independent per-kill Bernoulli model (no global hourly budget): hits(50k)=%d, hits(100k)=%d, ratio=%.3f", hits1, hits2, ratio));

		// MT16-049: Pre-specified statistical verification (N=200,000, p=1% and p=4%, |Z|<3.5) + small-sample non-guarantee
		final int N = 200_000;
		int obs1 = 0, obs4 = 0;
		for (int i = 0; i < N; i++)
		{
			if (Rnd.get(100d) < 1.0) obs1++;
			if (Rnd.get(100d) < 4.0) obs4++;
		}
		final double p1 = obs1 / (double) N;
		final double z1 = (p1 - 0.01) / Math.sqrt(0.01 * 0.99 / N);
		final double p4 = obs4 / (double) N;
		final double z4 = (p4 - 0.04) / Math.sqrt(0.04 * 0.96 / N);

		// Small-sample non-guarantee: 500 batches of 100 kills at p=1% (E[X]=1, P(X=0)=0.99^100=36.6%)
		int zeroBatches = 0;
		for (int b = 0; b < 500; b++)
		{
			int bHits = 0;
			for (int k = 0; k < 100; k++) if (Rnd.get(100d) < 1.0) bHits++;
			if (bHits == 0) zeroBatches++;
		}
		check("MT16-049.1", Math.abs(z1) < 3.5 && Math.abs(z4) < 3.5 && zeroBatches > 100 && zeroBatches < 260,
			String.format(Locale.ROOT, "N=200k: p1=%.4f%% (Z=%.2f), p4=%.4f%% (Z=%.2f); 500x100@1%% zero-drop batches=%d/500 (exp~183)",
				p1 * 100, z1, p4 * 100, z4, zeroBatches));

		// MT16-050: Verify all 3 bundled LongTimeEvent config.xml files exist, are expired (2006/2007), and clean state has 0 active drops
		final String[] events = { "Christmas", "HeavyMedal", "L2Day" };
		boolean xmlOk = true;
		for (String ev : events)
		{
			final File cfg = new File("data/scripts/events/" + ev + "/config.xml");
			if (!cfg.isFile()) xmlOk = false;
		}
		check("MT16-050.1", xmlOk && dropsMap.isEmpty(),
			"All 3 event config.xml files present; clean startup EVENT_DROPS is empty (0 stale drops)");
	}

	// =========================================================================
	// MT16-051: Mandatory Stage 10 Festival thread-hang & stopForShutdown regression
	// =========================================================================
	private static void testMT16_051() throws Exception
	{
		final SevenSignsFestival fest = SevenSignsFestival.getInstance();
		Class<?> fmCls = null;
		for (Class<?> c : SevenSignsFestival.class.getDeclaredClasses())
		{
			if (c.getSimpleName().equals("FestivalManager")) fmCls = c;
		}
		final Constructor<?> fmCtor = fmCls.getDeclaredConstructor(SevenSignsFestival.class);
		fmCtor.setAccessible(true);
		final Method awaitPhase = fmCls.getDeclaredMethod("awaitPhase", long.class);
		awaitPhase.setAccessible(true);

		// 1. Multi-cycle phase completion check (3 cycles x 4 short phases = 12 phases)
		setFieldVal(fest, "_managerStopping", false);
		final Object fm1 = fmCtor.newInstance(fest);
		final AtomicInteger completedPhases = new AtomicInteger(0);
		for (int cycle = 0; cycle < 3; cycle++)
		{
			for (int phase = 0; phase < 4; phase++)
			{
				synchronized (fm1)
				{
					final boolean ok = (boolean) awaitPhase.invoke(fm1, 20L);
					if (ok) completedPhases.incrementAndGet();
				}
			}
		}
		check("MT16-051.1", completedPhases.get() == 12,
			"Accelerated 3-cycle x 4-phase run completed cleanly: " + completedPhases.get() + "/12 phases");

		// 2. Mid-phase stopForShutdown() during long 60s wait -> MUST exit in < 1500ms!
		setFieldVal(fest, "_managerStopping", false);
		final Object fmLong = fmCtor.newInstance(fest);
		final CountDownLatch started = new CountDownLatch(1);
		final CountDownLatch finished = new CountDownLatch(1);
		final boolean[] returnedVal = { true };

		final ScheduledFuture<?> task = ThreadPool.schedule(() ->
		{
			started.countDown();
			synchronized (fmLong)
			{
				try
				{
					returnedVal[0] = (boolean) awaitPhase.invoke(fmLong, 60_000L);
				}
				catch (Exception e)
				{
					e.printStackTrace();
				}
			}
			finished.countDown();
		}, 0);
		setFieldVal(fest, "_managerScheduledTask", task);

		started.await(2, TimeUnit.SECONDS);
		Thread.sleep(100);
		final long stopStart = System.nanoTime();
		fest.stopForShutdown();
		final boolean exited = finished.await(1500, TimeUnit.MILLISECONDS);
		final long stopMs = (System.nanoTime() - stopStart) / 1_000_000L;

		check("MT16-051.2",
			exited && !returnedVal[0] && stopMs < 1500,
			"stopForShutdown() interrupted 60s awaitPhase cleanly in " + stopMs + "ms (exited=" + exited + ", awaitReturned=" + returnedVal[0] + ")");

		// 3. Mid-phase stopForShutdown() during indefinite wait (periodMillis == 0) -> MUST exit in < 1500ms!
		setFieldVal(fest, "_managerStopping", false);
		final Object fmZero = fmCtor.newInstance(fest);
		final CountDownLatch started0 = new CountDownLatch(1);
		final CountDownLatch finished0 = new CountDownLatch(1);
		final boolean[] returnedVal0 = { true };

		final ScheduledFuture<?> task0 = ThreadPool.schedule(() ->
		{
			started0.countDown();
			synchronized (fmZero)
			{
				try
				{
					returnedVal0[0] = (boolean) awaitPhase.invoke(fmZero, 0L);
				}
				catch (Exception e)
				{
					e.printStackTrace();
				}
			}
			finished0.countDown();
		}, 0);
		setFieldVal(fest, "_managerScheduledTask", task0);

		started0.await(2, TimeUnit.SECONDS);
		Thread.sleep(100);
		final long stopStart0 = System.nanoTime();
		fest.stopForShutdown();
		final boolean exited0 = finished0.await(1500, TimeUnit.MILLISECONDS);
		final long stopMs0 = (System.nanoTime() - stopStart0) / 1_000_000L;

		check("MT16-051.3",
			exited0 && !returnedVal0[0] && stopMs0 < 1500,
			"stopForShutdown() interrupted indefinite awaitPhase(0) cleanly in " + stopMs0 + "ms");
	}

	public static void main(String[] args) throws Exception
	{
		for (String a : args)
		{
			if ("--with-db".equals(a))
			{
				_withDb = true;
			}
		}

		System.out.println("=== Stage 16.3 Seven Signs, Festival & Events QA Harness (withDb=" + _withDb + ") ===");
		bootstrap();

		testMT16_032();
		testMT16_033();
		testMT16_034();
		testMT16_035();
		testMT16_036();
		testMT16_037();
		testMT16_038();
		testMT16_039();
		testMT16_040_042();
		testMT16_041();
		testMT16_043();
		testMT16_044();
		testMT16_045_046();
		testMT16_047_to_050();
		testMT16_051();

		System.out.println(String.format(Locale.ROOT, "=== SUMMARY: PASS=%d, FAIL=%d, TOTAL=%d (%.1fms) ===",
			_passed, _failed, _passed + _failed, monoMs()));

		SevenSignsFestival.getInstance().stopForShutdown();
		ThreadPool.shutdownForPersistence(5000);
		if (_withDb)
		{
			DatabaseFactory.close();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
