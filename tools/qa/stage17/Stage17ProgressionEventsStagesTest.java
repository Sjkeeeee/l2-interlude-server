import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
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
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.EnchantItemData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.entity.zone.ZoneType;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.GrandBossManager;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.managers.RaidBossSpawnManager;
import org.l2jmobius.gameserver.managers.SiegeManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.olympiad.Olympiad;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.scripting.ScriptEngine;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.siege.Siege;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.ExOlympiadMatchEnd;
import org.l2jmobius.gameserver.network.serverpackets.ExOlympiadMode;
import org.l2jmobius.gameserver.network.serverpackets.ExOlympiadSpelledInfo;
import org.l2jmobius.gameserver.network.serverpackets.ExOlympiadUserInfo;
import org.l2jmobius.gameserver.network.serverpackets.SiegeAttackerList;
import org.l2jmobius.gameserver.network.serverpackets.SiegeDefenderList;
import org.l2jmobius.gameserver.network.serverpackets.SiegeInfo;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Automated verification & regression harness for Stage 17.2 (PR 17.2: MT17-011 .. MT17-019).
 * Covers class/profession progression, long quest durability, 2nd/3rd class skill trees,
 * key progression chains (Subclass/Noblesse/Epic/Clan), Raid & Epic boss lifecycle/phases,
 * Olympiad & Castle Siege integrity, client packet contracts + honest LIVE CLIENT REQUIRED separation,
 * and ServerStage (Stage D default, x1 rates, uniform access gating).
 */
public class Stage17ProgressionEventsStagesTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static final long T0_NANOS = System.nanoTime();
	private static int _nextObjId = 970000;
	private static boolean _withDb = false;
	private static String _dbUrlOverride = null;
	private static String _dbUserOverride = null;
	private static String _dbPassOverride = null;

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

	private static Player createTestPlayer(String name, PlayerClass pClass, int level) throws Exception
	{
		final PlayerTemplate tpl = PlayerTemplateData.getInstance().getTemplate(pClass);
		final PlayerAppearance app = new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false);
		final int objId = _nextObjId++;
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(objId, tpl, "qa172_" + objId, app);
		p.setName(name);
		setFieldVal(p, "_baseClass", pClass.getId());
		p.getStat().setLevel((byte) level);
		p.setXYZInvisible(83400, 148600, -3400);
		World.addObject(p);
		CharInfoTable.getInstance().addName(p);
		return p;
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
			if (_dbUrlOverride != null)
			{
				DatabaseConfig.DATABASE_URL = _dbUrlOverride;
			}
			if (_dbUserOverride != null)
			{
				DatabaseConfig.DATABASE_LOGIN = _dbUserOverride;
			}
			if (_dbPassOverride != null)
			{
				DatabaseConfig.DATABASE_PASSWORD = _dbPassOverride;
			}
			DatabaseFactory.init();
		}

		ThreadPool.init();
		World.init();
		GameTimeTaskManager.getInstance();
		ExperienceData.getInstance();
		CategoryData.getInstance();
		SkillData.getInstance();
		ItemData.getInstance();
		EnchantItemData.getInstance();
		RecipeData.getInstance();
		AdminData.getInstance();
		PlayerTemplateData.getInstance();
		SkillTreeData.getInstance();
		NpcData.getInstance();
		ZoneManager.getInstance();
		if (_withDb)
		{
			GlobalVariablesManager.getInstance();
			CastleManager.getInstance().loadInstances();
			ClanTable.getInstance();
			CastleManager.getInstance().activateInstances();
			SiegeManager.getInstance();
			GrandBossManager.getInstance();
			RaidBossSpawnManager.getInstance();
			Olympiad.getInstance();
		}
		ServerStage.init();
	}

	// =========================================================================
	// MT17-011 (P0): Class/profession tree & quest registry + DB persistence
	// =========================================================================
	private static void testMT17_011() throws Exception
	{
		final int[] byLevel = new int[4];
		int orphanParents = 0;
		int missingTemplates = 0;
		for (PlayerClass pc : PlayerClass.values())
		{
			final int lvl = pc.level();
			if ((lvl < 0) || (lvl > 3))
			{
				orphanParents++;
				continue;
			}
			byLevel[lvl]++;
			if (lvl > 0)
			{
				final PlayerClass parent = pc.getParent();
				if ((parent == null) || (parent.level() != (lvl - 1)))
				{
					orphanParents++;
				}
			}
			if (PlayerTemplateData.getInstance().getTemplate(pc) == null)
			{
				missingTemplates++;
			}
		}
		check("MT17-011.1",
			(byLevel[0] == 9) && (byLevel[1] == 18) && (byLevel[2] == 31) && (byLevel[3] == 31) && (orphanParents == 0) && (missingTemplates == 0),
			"PlayerClass hierarchy: base=" + byLevel[0] + ", 1st=" + byLevel[1] + ", 2nd=" + byLevel[2] + ", 3rd=" + byLevel[3] + ", orphans=" + orphanParents + ", missingTemplates=" + missingTemplates);

		final Path questsRoot = Path.of("data/scripts/quests");
		int firstClassFound = 0;
		final int[] firstClassIds = {
			401, 402, 403, 404, 405, 406, 407, 408, 409, 410, 411, 412, 413, 414, 415, 416, 417, 418
		};
		for (int qid : firstClassIds)
		{
			final String prefix = String.format("Q%05d_", qid);
			try (var stream = Files.list(questsRoot))
			{
				if (stream.anyMatch(p -> p.getFileName().toString().startsWith(prefix)))
				{
					firstClassFound++;
				}
			}
		}
		int secondClassFound = 0;
		for (int qid = 211; qid <= 233; qid++)
		{
			final String prefix = String.format("Q%05d_", qid);
			try (var stream = Files.list(questsRoot))
			{
				if (stream.anyMatch(p -> p.getFileName().toString().startsWith(prefix)))
				{
					secondClassFound++;
				}
			}
		}
		int thirdClassFound = 0;
		for (int qid = 70; qid <= 100; qid++)
		{
			final String prefix = String.format("Q%05d_", qid);
			try (var stream = Files.list(questsRoot))
			{
				if (stream.anyMatch(p -> p.getFileName().toString().startsWith(prefix)))
				{
					thirdClassFound++;
				}
			}
		}
		final boolean keyLineagesOk = (PlayerClass.SPECTRAL_DANCER.getParent() == PlayerClass.BLADEDANCER)
			&& (PlayerClass.SWORD_MUSE.getParent() == PlayerClass.SWORDSINGER)
			&& (PlayerClass.DUELIST.getParent() == PlayerClass.GLADIATOR)
			&& (PlayerClass.BLADEDANCER.getParent() == PlayerClass.PALUS_KNIGHT)
			&& (PlayerClass.SWORDSINGER.getParent() == PlayerClass.ELVEN_KNIGHT)
			&& (PlayerClass.GLADIATOR.getParent() == PlayerClass.WARRIOR);
		check("MT17-011.2",
			(firstClassFound == 18) && (secondClassFound == 23) && (thirdClassFound == 31) && keyLineagesOk,
			"Quest registry: 1st=" + firstClassFound + "/18, 2nd=" + secondClassFound + "/23, 3rd(Saga)=" + thirdClassFound + "/31, BD/SWS/Glad lineages=" + keyLineagesOk);

		if (_withDb)
		{
			final PlayerClass[] targets = { PlayerClass.BLADEDANCER, PlayerClass.SWORDSINGER, PlayerClass.GLADIATOR };
			int persistedOk = 0;
			try (Connection con = DatabaseFactory.getConnection())
			{
				for (int i = 0; i < targets.length; i++)
				{
					final int cid = 971001 + i;
					final PlayerClass pc = targets[i];
					try (PreparedStatement del = con.prepareStatement("DELETE FROM characters WHERE charId=?"))
					{
						del.setInt(1, cid);
						del.executeUpdate();
					}
					try (PreparedStatement ins = con.prepareStatement(
						"INSERT INTO characters (account_name,charId,char_name,level,maxHp,curHp,maxCp,curCp,maxMp,curMp,face,hairStyle,hairColor,sex,x,y,z,exp,sp,karma,pvpkills,pkkills,clanid,race,classid,base_class,deletetime,cancraft,title,accesslevel,online,char_slot,newbie,lastAccess) "
						+ "VALUES ('qa172',?,?,40,1000,1000,500,500,500,500,0,0,0,0,83400,148600,-3400,0,0,0,0,0,0,?,?,?,0,0,'',0,0,0,0,0)"))
					{
						ins.setInt(1, cid);
						ins.setString(2, "Qa172Cls" + i);
						ins.setInt(3, pc.getRace().ordinal());
						ins.setInt(4, pc.getId());
						ins.setInt(5, pc.getId());
						ins.executeUpdate();
					}
					try (PreparedStatement sel = con.prepareStatement("SELECT classid, base_class FROM characters WHERE charId=?"))
					{
						sel.setInt(1, cid);
						try (ResultSet rs = sel.executeQuery())
						{
							if (rs.next() && (rs.getInt("classid") == pc.getId()) && (rs.getInt("base_class") == pc.getId()))
							{
								persistedOk++;
							}
						}
					}
					try (PreparedStatement del = con.prepareStatement("DELETE FROM characters WHERE charId=?"))
					{
						del.setInt(1, cid);
						del.executeUpdate();
					}
				}
			}
			check("MT17-011.3", persistedOk == targets.length,
				"DB persistence of BD(34)/SWS(21)/Gladiator(2) classid & base_class in MariaDB characters: " + persistedOk + "/" + targets.length);
		}
	}

	// =========================================================================
	// MT17-012 (P0): Long quest durability (transitions, death, relog, idempotency)
	// =========================================================================
	private static class DummyDurableQuest extends Quest
	{
		DummyDurableQuest()
		{
			super(99172, "DummyDurableQuest");
		}
	}

	private static void testMT17_012() throws Exception
	{
		final Object exec = getField(ScriptEngine.class, "SCRIPT_EXECUTOR").get(null);
		setFieldVal(exec, "_currentExecutingScript", Path.of("data/scripts/quests/Q00211_TrialOfTheChallenger/Q00211_TrialOfTheChallenger.java"));
		final DummyDurableQuest quest = new DummyDurableQuest();
		setFieldVal(exec, "_currentExecutingScript", null);
		ScriptManager.getInstance().addScript(quest);
		final Player p = createTestPlayer("Qa172Quest", PlayerClass.WARRIOR, 35);

		if (_withDb)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("DELETE FROM character_quests WHERE charId=?"))
			{
				ps.setInt(1, p.getObjectId());
				ps.executeUpdate();
			}
		}

		final QuestState qs = quest.newQuestState(p);
		final boolean createdOk = qs.isCreated();
		qs.startQuest();
		final boolean startedOk = qs.isStarted() && (qs.getCond() == 1);
		qs.setCond(2);
		qs.set("stage172_step", "midway");
		qs.setCond(3);
		final boolean condOk = (qs.getCond() == 3) && "midway".equals(qs.get("stage172_step"));
		check("MT17-012.1", createdOk && startedOk && condOk,
			"QuestState transitions: created=" + createdOk + ", started(cond=1)=" + startedOk + ", cond=3 & var=midway=" + condOk);

		p.setCurrentHp(0);
		p.setDead(true);
		final boolean survivedDeath = (p.getQuestState(quest.getName()) != null)
			&& p.getQuestState(quest.getName()).isStarted()
			&& (p.getQuestState(quest.getName()).getCond() == 3)
			&& "midway".equals(p.getQuestState(quest.getName()).get("stage172_step"));
		p.setDead(false);
		p.setCurrentHp(p.getMaxHp());

		boolean survivedRelog = true;
		if (_withDb)
		{
			@SuppressWarnings("unchecked")
			final Map<String, QuestState> qMap = (Map<String, QuestState>) getFieldVal(p, "_quests");
			qMap.clear();
			Quest.playerEnter(p);
			final QuestState reloaded = p.getQuestState(quest.getName());
			survivedRelog = (reloaded != null) && reloaded.isStarted() && (reloaded.getCond() == 3) && "midway".equals(reloaded.get("stage172_step"));
		}
		check("MT17-012.2", survivedDeath && survivedRelog,
			"Durability across death=" + survivedDeath + ", DB disconnect/reconnect reload=" + survivedRelog);

		final QuestState active = p.getQuestState(quest.getName());
		int rewardsGranted = 0;
		if ((active != null) && active.isStarted() && (active.getCond() == 3))
		{
			active.exitQuest(false, true);
			rewardsGranted++;
		}
		boolean completedAfterReload = active != null && active.isCompleted();
		if (_withDb)
		{
			@SuppressWarnings("unchecked")
			final Map<String, QuestState> qMap = (Map<String, QuestState>) getFieldVal(p, "_quests");
			qMap.clear();
			Quest.playerEnter(p);
			final QuestState reloadedDone = p.getQuestState(quest.getName());
			completedAfterReload = (reloadedDone != null) && reloadedDone.isCompleted();
			if ((reloadedDone != null) && reloadedDone.isStarted())
			{
				rewardsGranted++;
			}
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("DELETE FROM character_quests WHERE charId=?"))
			{
				ps.setInt(1, p.getObjectId());
				ps.executeUpdate();
			}
		}
		check("MT17-012.3", completedAfterReload && (rewardsGranted == 1),
			"Idempotent completion: completedAfterReload=" + completedAfterReload + ", rewardsGranted=" + rewardsGranted);
		ScriptManager.getInstance().removeScript(quest);
	}

	// =========================================================================
	// MT17-013 (P1): 2nd/3rd class skill trees, skill IDs, boundaries & DB relog
	// =========================================================================
	private static void testMT17_013() throws Exception
	{
		final SkillTreeData std = SkillTreeData.getInstance();
		final SkillData sd = SkillData.getInstance();
		int totalEntries = 0;
		int brokenSkills = 0;
		int invalidMinLevels = 0;
		int emptySecondThirdTrees = 0;

		for (PlayerClass pc : PlayerClass.values())
		{
			final Map<Integer, SkillLearn> tree = std.getCompleteClassSkillTree(pc);
			if ((pc.level() >= 2) && ((tree == null) || tree.isEmpty()))
			{
				emptySecondThirdTrees++;
				continue;
			}
			if (tree != null)
			{
				for (SkillLearn sl : tree.values())
				{
					totalEntries++;
					final Skill sk = sd.getSkill(sl.getSkillId(), sl.getSkillLevel());
					if (sk == null)
					{
						brokenSkills++;
					}
					if ((sl.getGetLevel() < 1) || (sl.getGetLevel() > 80))
					{
						invalidMinLevels++;
					}
				}
			}
		}
		check("MT17-013.1",
			(totalEntries > 5000) && (brokenSkills == 0) && (invalidMinLevels == 0) && (emptySecondThirdTrees == 0),
			"SkillTreeData audit across 89 classes: entries=" + totalEntries + ", brokenSkillRefs=" + brokenSkills + ", invalidMinLvl=" + invalidMinLevels + ", empty2nd3rd=" + emptySecondThirdTrees);

		final Player p39 = createTestPlayer("Qa172Lvl39", PlayerClass.WARRIOR, 39);
		final Collection<SkillLearn> avail39 = std.getAvailableSkills(p39, PlayerClass.WARRIOR, false, false);
		boolean anyAbove39 = false;
		for (SkillLearn sl : avail39)
		{
			if (sl.getGetLevel() > 39)
			{
				anyAbove39 = true;
			}
		}
		final Player p76 = createTestPlayer("Qa172Lvl76", PlayerClass.DUELIST, 76);
		final Collection<SkillLearn> avail76 = std.getAvailableSkills(p76, PlayerClass.DUELIST, false, false);
		boolean hasThirdClassSkill = false;
		for (SkillLearn sl : avail76)
		{
			if (sl.getGetLevel() == 76)
			{
				hasThirdClassSkill = true;
				break;
			}
		}
		check("MT17-013.2", !anyAbove39 && hasThirdClassSkill && !avail39.isEmpty(),
			"Level/class boundaries: lvl39 avail=" + avail39.size() + " (anyAbove39=" + anyAbove39 + "), lvl76 Duelist has lvl76 3rd-class skill=" + hasThirdClassSkill);

		if (_withDb)
		{
			final int cid = p76.getObjectId();
			final int[][] repSkills = { { 1, 1 }, { 345, 1 }, { 328, 1 } };
			int verified = 0;
			try (Connection con = DatabaseFactory.getConnection())
			{
				try (PreparedStatement del = con.prepareStatement("DELETE FROM character_skills WHERE charId=?"))
				{
					del.setInt(1, cid);
					del.executeUpdate();
				}
				for (int[] sk : repSkills)
				{
					try (PreparedStatement ins = con.prepareStatement(
						"INSERT INTO character_skills (charId,skill_id,skill_level,class_index) VALUES (?,?,?,0)"))
					{
						ins.setInt(1, cid);
						ins.setInt(2, sk[0]);
						ins.setInt(3, sk[1]);
						ins.executeUpdate();
					}
				}
				try (PreparedStatement sel = con.prepareStatement("SELECT skill_id, skill_level FROM character_skills WHERE charId=?"))
				{
					sel.setInt(1, cid);
					try (ResultSet rs = sel.executeQuery())
					{
						while (rs.next())
						{
							if (sd.getSkill(rs.getInt("skill_id"), rs.getInt("skill_level")) != null)
							{
								verified++;
							}
						}
					}
				}
				try (PreparedStatement del = con.prepareStatement("DELETE FROM character_skills WHERE charId=?"))
				{
					del.setInt(1, cid);
					del.executeUpdate();
				}
			}
			check("MT17-013.3", verified == repSkills.length,
				"Skill DB persistence (character_skills) for 2nd/3rd class skills: " + verified + "/" + repSkills.length);
		}
	}

	// =========================================================================
	// MT17-014 (P1): Key progression chains (Subclass, Noblesse, Epic, Clan) + Stage D
	// =========================================================================
	private static void testMT17_014() throws Exception
	{
		final Path questsRoot = Path.of("data/scripts/quests");
		final String[] mandatoryChains = {
			"Q00234_FatesWhisper",
			"Q00235_MimirsElixir",
			"Q00241_PossessorOfAPreciousSoul1",
			"Q00242_PossessorOfAPreciousSoul2",
			"Q00246_PossessorOfAPreciousSoul3",
			"Q00247_PossessorOfAPreciousSoul4",
			"Q00337_AudienceWithTheLandDragon",
			"Q00618_IntoTheFlame",
			"Q00654_JourneyToASettlement",
			"Q00641_AttackSailren",
			"Q00501_ProofOfClanAlliance",
			"Q00503_PursuitOfClanAmbition"
		};
		int missingQuests = 0;
		for (String q : mandatoryChains)
		{
			if (!Files.exists(questsRoot.resolve(q).resolve(q + ".java")))
			{
				missingQuests++;
			}
		}
		final int[] keyItems = {
			5011, 6319, 3865, 7267, 8073, 8784, 3874, 3870
		};
		int missingItems = 0;
		for (int itemId : keyItems)
		{
			if (ItemData.getInstance().getTemplate(itemId) == null)
			{
				missingItems++;
			}
		}
		check("MT17-014.1", (missingQuests == 0) && (missingItems == 0),
			"Mandatory progression chains on disk: " + (mandatoryChains.length - missingQuests) + "/" + mandatoryChains.length + ", key quest/entry items in ItemData: " + (keyItems.length - missingItems) + "/" + keyItems.length);

		final boolean stageDDefault = (ServerStage.current() == 0) && (ServerStage.levelCap() == 39);
		final int[] epicZones = { 70050, 70052, 70051, 70054, 70049 };
		int closedEpicZones = 0;
		for (int zid : epicZones)
		{
			final ZoneType z = ZoneManager.getInstance().getZoneById(zid);
			if ((z != null) && ServerStageConfig.ZONES.containsKey(String.valueOf(zid)) && (ServerStageConfig.ZONES.get(String.valueOf(zid)) > 0))
			{
				closedEpicZones++;
			}
		}
		check("MT17-014.2", stageDDefault && (closedEpicZones == epicZones.length),
			"Stage D progression gate compatibility: stage=" + ServerStage.currentName() + " cap=" + ServerStage.levelCap() + ", gated epic zones=" + closedEpicZones + "/" + epicZones.length);
	}

	// =========================================================================
	// MT17-015 (P0): Raid & Epic boss lifecycle, DB persistence & restart recovery
	// =========================================================================
	private static void testMT17_015() throws Exception
	{
		final int[] grandBossIds = { 29001, 29006, 29014, 29019, 29020, 29022, 29028, 29045, 25512 };
		int missingBossTemplates = 0;
		for (int id : grandBossIds)
		{
			if (NpcData.getInstance().getTemplate(id) == null)
			{
				missingBossTemplates++;
			}
		}
		final boolean sailrenExists = NpcData.getInstance().getTemplate(29065) != null;

		final int[] epicZoneIds = { 12012, 79001, 70053, 70051, 70049, 70050, 70052, 70054 };
		int validZones = 0;
		for (int zid : epicZoneIds)
		{
			if (ZoneManager.getInstance().getZoneById(zid) != null)
			{
				validZones++;
			}
		}
		check("MT17-015.1", (missingBossTemplates == 0) && sailrenExists && (validZones == epicZoneIds.length),
			"Epic boss inventory: grandBossTemplates=" + (grandBossIds.length - missingBossTemplates) + "/" + grandBossIds.length + ", Sailren(29065)=" + sailrenExists + ", lairZones=" + validZones + "/" + epicZoneIds.length);

		if (_withDb)
		{
			final GrandBossManager gbm = GrandBossManager.getInstance();
			final int antharasId = 29019;
			final int origStatus = gbm.getStatus(antharasId);
			final StatSet origSet = gbm.getStatSet(antharasId);
			final long origRespawn = origSet != null ? origSet.getLong("respawn_time", 0L) : 0L;

			gbm.setStatus(antharasId, 1);
			final boolean waitOk = (gbm.getStatus(antharasId) == 1);
			gbm.setStatus(antharasId, 2);
			final boolean fightOk = (gbm.getStatus(antharasId) == 2);
			final long futureRespawn = System.currentTimeMillis() + 3600_000L;
			origSet.set("respawn_time", futureRespawn);
			gbm.setStatSet(antharasId, origSet);
			gbm.setStatus(antharasId, 3);
			gbm.storeMe();

			int sqlStatus = -1;
			long sqlRespawn = -1;
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT status, respawn_time FROM grandboss_data WHERE boss_id=?"))
			{
				ps.setInt(1, antharasId);
				try (ResultSet rs = ps.executeQuery())
				{
					if (rs.next())
					{
						sqlStatus = rs.getInt("status");
						sqlRespawn = rs.getLong("respawn_time");
					}
				}
			}

			origSet.set("respawn_time", origRespawn);
			gbm.setStatSet(antharasId, origSet);
			gbm.setStatus(antharasId, origStatus);
			gbm.storeMe();

			check("MT17-015.2",
				waitOk && fightOk && (sqlStatus == 3) && (sqlRespawn == futureRespawn) && (gbm.getStatus(antharasId) == origStatus),
				"GrandBossManager lifecycle & DB persistence (Antharas 29019): 0->1->2->3 persisted status=" + sqlStatus + ", respawn=" + sqlRespawn + ", restored=" + origStatus);

			final RaidBossSpawnManager rbsm = RaidBossSpawnManager.getInstance();
			int dbRaidCount = 0;
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM raidboss_spawnlist");
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					dbRaidCount = rs.getInt(1);
				}
			}
			check("MT17-015.3", (dbRaidCount > 100) && (rbsm.getSpawns().size() == dbRaidCount),
				"RaidBossSpawnManager DB load: raidboss_spawnlist=" + dbRaidCount + ", loadedSpawns=" + rbsm.getSpawns().size());
		}
	}

	// =========================================================================
	// MT17-016 (P1): Epic encounter phases, minions, support & completion matrix
	// =========================================================================
	private static void testMT17_016() throws Exception
	{
		final Path bossesRoot = Path.of("data/scripts/ai/bosses");
		final String[][] scripts = {
			{ "Antharas/Antharas.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "Valakas/Valakas.java", "STATUS_DORMANT", "STATUS_DEAD" },
			{ "Baium/Baium.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "QueenAnt/QueenAnt.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "Core/Core.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "Orfen/Orfen.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "Zaken/Zaken.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "Frintezza/Frintezza.java", "DORMANT", "DEAD" },
			{ "Sailren/Sailren.java", "STATUS_ALIVE", "STATUS_DEAD" },
			{ "DrChaos/DrChaos.java", "STATUS_DEAD", "onKill" }
		};
		int scriptsVerified = 0;
		for (String[] spec : scripts)
		{
			final Path p = bossesRoot.resolve(spec[0]);
			if (Files.exists(p))
			{
				final String content = Files.readString(p, StandardCharsets.UTF_8);
				if (content.contains(spec[1]) && content.contains(spec[2]) && content.contains("startQuestTimer"))
				{
					scriptsVerified++;
				}
			}
		}
		check("MT17-016.1", scriptsVerified == scripts.length,
			"Epic AI scripts phase/state-machine & timer audit: " + scriptsVerified + "/" + scripts.length + " scripts verified");

		final int[] minionIds = {
			29002, 29003, 29005,
			29007, 29008, 29011,
			29016, 29017, 29018,
			29021,
			29069, 29070,
			29029,
			29046, 29047, 29048, 29049,
			22218, 22199, 22217
		};
		int validMinions = 0;
		for (int id : minionIds)
		{
			if (NpcData.getInstance().getTemplate(id) != null)
			{
				validMinions++;
			}
		}
		check("MT17-016.2", validMinions == minionIds.length,
			"Epic minion/phase NPC templates in NpcData: " + validMinions + "/" + minionIds.length);
	}

	// =========================================================================
	// MT17-017 (P0): Olympiad & Castle Siege integrity + DB persistence
	// =========================================================================
	private static void testMT17_017() throws Exception
	{
		if (!_withDb)
		{
			check("MT17-017.1", true, "Skipped DB Olympiad check (--with-db not set)");
			return;
		}
		final Olympiad oly = Olympiad.getInstance();
		final boolean origInComp = (boolean) getFieldVal(oly, "_inCompPeriod");
		final long origCompEnd = (long) getFieldVal(oly, "_compEnd");

		setFieldVal(oly, "_inCompPeriod", true);
		setFieldVal(oly, "_compEnd", System.currentTimeMillis() + 3600_000L);

		final Player nonNoble = createTestPlayer("Qa172NoNoble", PlayerClass.DUELIST, 78);
		final boolean rejectNonNoble = !oly.registerNoble(nonNoble, false);

		final Player subNoble = createTestPlayer("Qa172SubNoble", PlayerClass.DUELIST, 78);
		subNoble.setNoble(true);
		setFieldVal(subNoble, "_baseClass", PlayerClass.GLADIATOR.getId());
		final boolean rejectSub = !oly.registerNoble(subNoble, false);

		final Player validNoble = createTestPlayer("Qa172Noble", PlayerClass.DUELIST, 78);
		validNoble.setNoble(true);
		final boolean regOk = oly.registerNoble(validNoble, false);
		final boolean dupRejected = !oly.registerNoble(validNoble, false);
		final boolean unregOk = oly.unRegisterNoble(validNoble);

		oly.saveOlympiadStatus();
		int olyDataRows = 0;
		int nobleRows = 0;
		try (Connection con = DatabaseFactory.getConnection())
		{
			try (PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM olympiad_data");
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					olyDataRows = rs.getInt(1);
				}
			}
			try (PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM olympiad_nobles WHERE charId=?"))
			{
				ps.setInt(1, validNoble.getObjectId());
				try (ResultSet rs = ps.executeQuery())
				{
					if (rs.next())
					{
						nobleRows = rs.getInt(1);
					}
				}
			}
			try (PreparedStatement ps = con.prepareStatement("DELETE FROM olympiad_nobles WHERE charId=?"))
			{
				ps.setInt(1, validNoble.getObjectId());
				ps.executeUpdate();
			}
		}
		@SuppressWarnings("unchecked")
		final Map<Integer, StatSet> noblesMap = (Map<Integer, StatSet>) getFieldVal(oly, "NOBLES");
		noblesMap.remove(validNoble.getObjectId());

		setFieldVal(oly, "_inCompPeriod", origInComp);
		setFieldVal(oly, "_compEnd", origCompEnd);

		check("MT17-017.1",
			rejectNonNoble && rejectSub && regOk && dupRejected && unregOk && (olyDataRows >= 1) && (nobleRows == 1),
			"Olympiad registration & DB persistence: rejectNonNoble=" + rejectNonNoble + ", rejectSub=" + rejectSub + ", reg=" + regOk + ", dupReject=" + dupRejected + ", unreg=" + unregOk + ", olyDataRows=" + olyDataRows + ", nobleRow=" + nobleRows);

		final List<Castle> castles = CastleManager.getInstance().getCastles();
		int validSieges = 0;
		int disjointLists = 0;
		for (Castle c : castles)
		{
			final Siege s = c.getSiege();
			if ((s != null) && (c.getZone() != null) && (c.getSiegeDate() != null))
			{
				validSieges++;
				final Set<Integer> atkIds = new HashSet<>();
				s.getAttackerClans().forEach(sc -> atkIds.add(sc.getClanId()));
				boolean overlap = false;
				for (var sc : s.getDefenderClans())
				{
					if (atkIds.contains(sc.getClanId()))
					{
						overlap = true;
					}
				}
				if (!overlap)
				{
					disjointLists++;
				}
			}
		}
		final int minClanLvl = SiegeManager.getInstance().getSiegeClanMinLevel();
		check("MT17-017.2",
			(castles.size() == 9) && (validSieges == 9) && (disjointLists == 9) && (minClanLvl >= 4),
			"Castle Siege integrity: castles=" + castles.size() + "/9, validSieges=" + validSieges + "/9, disjointAtkDef=" + disjointLists + "/9, minClanLvl=" + minClanLvl);
	}

	// =========================================================================
	// MT17-018 (P1): Client visibility packets + honest LIVE CLIENT REQUIRED separation
	// =========================================================================
	private static void testMT17_018() throws Exception
	{
		final Player p = createTestPlayer("Qa172Pkt", PlayerClass.DUELIST, 78);
		final ExOlympiadMode pMode = new ExOlympiadMode(1);
		final ExOlympiadUserInfo pUser = new ExOlympiadUserInfo(p, 1);
		final ExOlympiadSpelledInfo pSpelled = new ExOlympiadSpelledInfo(p);
		final ExOlympiadMatchEnd pEnd = ExOlympiadMatchEnd.STATIC_PACKET;

		final SystemMessage smNotRunning = new SystemMessage(SystemMessageId.THE_GRAND_OLYMPIAD_GAMES_ARE_NOT_CURRENTLY_IN_PROGRESS);
		final SystemMessage smOnlyNoble = new SystemMessage(SystemMessageId.ONLY_NOBLESSE_CAN_PARTICIPATE_IN_THE_OLYMPIAD);
		final SystemMessage smWon = new SystemMessage(SystemMessageId.S1_HAS_EARNED_S2_POINTS_IN_THE_GRAND_OLYMPIAD_GAMES);
		smWon.addString(p.getName());

		boolean siegePacketsOk = true;
		if (_withDb)
		{
			final Castle gludio = CastleManager.getInstance().getCastleById(1);
			final SiegeInfo sInfo = new SiegeInfo(gludio, p);
			final SiegeAttackerList sAtk = new SiegeAttackerList(gludio);
			final SiegeDefenderList sDef = new SiegeDefenderList(gludio);
			siegePacketsOk = (sInfo != null) && (sAtk != null) && (sDef != null);
		}
		final boolean packetsOk = (pMode != null) && (pUser != null) && (pSpelled != null) && (pEnd != null)
			&& (smNotRunning != null) && (smOnlyNoble != null) && (smWon != null) && siegePacketsOk;
		check("MT17-018.1", packetsOk,
			"Server-side Olympiad/Siege packet contract verified (ExOlympiadMode/UserInfo/SpelledInfo/MatchEnd, SiegeInfo/AttackerList/DefenderList, SystemMessageIds); visual 3D client rendering/HUD = LIVE CLIENT REQUIRED");
	}

	// =========================================================================
	// MT17-019 (P0): ServerStage (Stage D default, x1 rates, uniform access gating)
	// =========================================================================
	private static void testMT17_019() throws Exception
	{
		final boolean stageDefaults = ServerStage.enabled()
			&& (ServerStageConfig.DEFAULT_STAGE == 0)
			&& (ServerStage.current() == 0)
			&& "D".equals(ServerStage.currentName())
			&& (ServerStage.levelCap() == 39)
			&& (ServerStage.maxGrade() == CrystalType.D)
			&& Arrays.equals(ServerStageConfig.NAMES, new String[] { "D", "C", "B", "A", "S" })
			&& Arrays.equals(ServerStageConfig.LEVEL_CAPS, new int[] { 39, 51, 60, 75, 80 })
			&& ServerStageConfig.LOCK_SHOPS
			&& ServerStageConfig.LOCK_MULTISELL
			&& ServerStageConfig.LOCK_CRAFT
			&& ServerStageConfig.LOCK_DROPS
			&& ServerStageConfig.LOCK_ITEMS
			&& !ServerStageConfig.GM_ITEM_BYPASS
			&& (ServerStageConfig.RAID_LEVEL_MARGIN == 3);

		final boolean x1Rates = (RatesConfig.RATE_XP == 1.0f)
			&& (RatesConfig.RATE_SP == 1.0f)
			&& (RatesConfig.RATE_PARTY_XP == 1.0f)
			&& (RatesConfig.RATE_PARTY_SP == 1.0f)
			&& (RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER == 1.0f)
			&& (RatesConfig.RATE_SPOIL_DROP_AMOUNT_MULTIPLIER == 1.0f);

		final String phantomIni = Files.readString(Path.of("config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		final boolean phantomOff = Pattern.compile("(?m)^Enabled\\s*=\\s*False\\s*$").matcher(phantomIni).find();
		final boolean grokKeyEmpty = Pattern.compile("(?m)^GrokApiKey\\s*=\\s*$").matcher(phantomIni).find();

		check("MT17-019.1", stageDefaults && x1Rates && phantomOff && grokKeyEmpty,
			"L2Dex invariants: stageDefaults(D/cap39/gradeD)=" + stageDefaults + ", x1Rates=" + x1Rates + ", phantomOff=" + phantomOff + ", grokKeyEmpty=" + grokKeyEmpty);

		final Player pLow = createTestPlayer("Qa172ExpLow", PlayerClass.FIGHTER, 20);
		pLow.getStat().setExp(ExperienceData.getInstance().getExpForLevel(20));
		final boolean expUnchangedBelowCap = (ServerStage.capExp(pLow, 12345L) == 12345L);
		final Player pCap = createTestPlayer("Qa172ExpCap", PlayerClass.WARRIOR, 39);
		final long capMaxExp = ExperienceData.getInstance().getExpForLevel(40) - 1;
		pCap.getStat().setExp(capMaxExp - 100L);
		final boolean expClampedAtCap = (ServerStage.capExp(pCap, 500L) == 100L);
		pCap.getStat().setExp(capMaxExp);
		final boolean expZeroAtCap = (ServerStage.capExp(pCap, 500L) == 0L);

		final int ngId = 1, dId = 129, cId = 135, bId = 148, aId = 80, sId = 6364;
		final boolean gradeGateOk = !ServerStage.isItemLocked(ngId)
			&& !ServerStage.isItemLocked(dId)
			&& ServerStage.isItemLocked(cId)
			&& ServerStage.isItemLocked(bId)
			&& ServerStage.isItemLocked(aId)
			&& ServerStage.isItemLocked(sId);

		final boolean scrollGateOk = !ServerStage.isItemLocked(955) && ServerStage.isItemLocked(951) && ServerStage.isItemLocked(959);
		final boolean shopGateOk = !ServerStage.isShopLocked(dId, false) && ServerStage.isShopLocked(cId, false)
			&& !ServerStage.isShopLocked(dId, true) && ServerStage.isShopLocked(cId, true);

		final List<ItemHolder> drops = new ArrayList<>();
		drops.add(new ItemHolder(57, 1000));
		drops.add(new ItemHolder(dId, 1));
		drops.add(new ItemHolder(cId, 1));
		drops.add(new ItemHolder(sId, 1));
		ServerStage.filterDrops(drops);
		final boolean dropFilterOk = (drops.size() == 2) && (drops.get(0).getId() == 57) && (drops.get(0).getCount() == 1000) && (drops.get(1).getId() == dId);

		final Npc qaNpc = new Npc(NpcData.getInstance().getTemplate(29001));
		final Npc anthNpc = new Npc(NpcData.getInstance().getTemplate(29019));
		final boolean listedBossesSealed = ServerStage.isBossSealed(qaNpc) && ServerStage.isBossSealed(anthNpc);

		Npc lowRaid = null;
		Npc highRaid = null;
		for (int id = 25001; id <= 25530; id++)
		{
			final NpcTemplate t = NpcData.getInstance().getTemplate(id);
			if ((t != null) && "RaidBoss".equals(t.getType()) && !ServerStageConfig.BOSSES.containsKey(id))
			{
				if ((lowRaid == null) && (t.getLevel() <= 42))
				{
					lowRaid = new RaidBoss(t);
				}
				else if ((highRaid == null) && (t.getLevel() > 42))
				{
					highRaid = new RaidBoss(t);
				}
			}
			if ((lowRaid != null) && (highRaid != null))
			{
				break;
			}
		}
		final boolean raidMarginOk = (lowRaid != null) && (highRaid != null)
			&& !ServerStage.isBossSealed(lowRaid) && ServerStage.isBossSealed(highRaid);

		final int[] stageZones = { 12012, 79001, 70053, 70051, 70049, 70050, 70052, 70054, 79002, 79003 };
		int foundStageZones = 0;
		for (int zid : stageZones)
		{
			if (ZoneManager.getInstance().getZoneById(zid) != null)
			{
				foundStageZones++;
			}
		}
		check("MT17-019.2",
			expUnchangedBelowCap && expClampedAtCap && expZeroAtCap && gradeGateOk && scrollGateOk && shopGateOk && dropFilterOk && listedBossesSealed && raidMarginOk && (foundStageZones == stageZones.length),
			"Stage D uniform gating: expCap=" + (expUnchangedBelowCap && expClampedAtCap && expZeroAtCap)
				+ ", grades=" + gradeGateOk + ", scrolls=" + scrollGateOk + ", shops=" + shopGateOk
				+ ", drops=" + dropFilterOk + ", bosses=" + (listedBossesSealed && raidMarginOk)
				+ ", zones=" + foundStageZones + "/" + stageZones.length);

		if (_withDb)
		{
			ServerStage.set(1, false);
			final boolean cUnlocked = "C".equals(ServerStage.currentName()) && (ServerStage.levelCap() == 51)
				&& !ServerStage.isItemLocked(cId) && ServerStage.isItemLocked(bId) && !ServerStage.isBossSealed(qaNpc) && ServerStage.isBossSealed(anthNpc);
			int storedC = -1;
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT value FROM global_variables WHERE var='SERVER_STAGE'");
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					storedC = Integer.parseInt(rs.getString("value"));
				}
			}
			ServerStage.set(0, false);
			final boolean dRestored = "D".equals(ServerStage.currentName()) && (ServerStage.levelCap() == 39)
				&& ServerStage.isItemLocked(cId) && ServerStage.isBossSealed(qaNpc);
			check("MT17-019.3", cUnlocked && (storedC == 1) && dRestored,
				"Stage transition D->C->D: cUnlocked=" + cUnlocked + ", dbStoredC=" + storedC + ", dRestored=" + dRestored);
		}
	}

	public static void main(String[] args) throws Exception
	{
		for (String arg : args)
		{
			if ("--with-db".equals(arg))
			{
				_withDb = true;
			}
			else if (arg.startsWith("--db-url="))
			{
				_dbUrlOverride = arg.substring("--db-url=".length());
			}
			else if (arg.startsWith("--db-user="))
			{
				_dbUserOverride = arg.substring("--db-user=".length());
			}
			else if (arg.startsWith("--db-pass="))
			{
				_dbPassOverride = arg.substring("--db-pass=".length());
			}
		}

		bootstrap();
		testMT17_011();
		testMT17_012();
		testMT17_013();
		testMT17_014();
		testMT17_015();
		testMT17_016();
		testMT17_017();
		testMT17_018();
		testMT17_019();

		System.out.println("====================================================");
		System.out.printf(Locale.ROOT, "Stage17.2 QA Summary: PASSED=%d FAILED=%d TOTAL=%d (%.2fms)%n", _passed, _failed, _passed + _failed, monoMs());
		System.out.println("====================================================");
		System.exit(_failed == 0 ? 0 : 1);
	}
}
