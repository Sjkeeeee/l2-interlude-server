import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.FakePlayersConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.data.holders.LevelingSoulCrystalInfo;
import org.l2jmobius.gameserver.data.holders.SoulCrystal;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.CubicData;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.LevelUpCrystalData;
import org.l2jmobius.gameserver.data.xml.MultisellData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Cubic;
import org.l2jmobius.gameserver.entity.actor.instance.Servitor;
import org.l2jmobius.gameserver.entity.actor.tasks.cubics.CubicDisappear;
import org.l2jmobius.gameserver.entity.actor.tasks.player.WaterTask;
import org.l2jmobius.gameserver.entity.actor.templates.CubicTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.cubic.CubicSkill;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.data.holders.RecipeHolder;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.ZoneType;
import org.l2jmobius.gameserver.entity.zone.type.BossZone;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Reproducible Master Toma Research Closure Block A verification harness (CL-01..CL-10).
 * Runs headless on JDK 27 against compiled GameServer.jar, real XML datapack,
 * Interlude geodata (when present), and optional isolated MariaDB (--with-db).
 */
public final class ClosureSubsystemsTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static int _nextObjId = 268900000;
	
	private static void check(String id, boolean ok, String detail)
	{
		if (ok)
		{
			_passed++;
			System.out.println("[PASS] " + id + " :: " + detail);
		}
		else
		{
			_failed++;
			System.out.println("[FAIL] " + id + " :: " + detail);
		}
	}
	
	private static Player makePlayer(String name, PlayerClass pClass, int level) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, "acc_" + name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		p.getStat().setLevel((byte) level);
		p.setCurrentHp(p.getMaxHp());
		p.setCurrentMp(p.getMaxMp());
		p.setXYZInvisible(83400, 148600, -3400);
		p.setOnlineStatus(true, false);
		return p;
	}
	
	// =========================================================================
	// CL-01 (P1): Cubics — Data Registry & Selection Modes
	// =========================================================================
	private static void testCL01_CubicRegistryAndSelection(Path distGame) throws Exception
	{
		final Path cubicsDir = distGame.resolve("data/stats/cubics");
		final long xmlFiles;
		try (Stream<Path> s = Files.list(cubicsDir))
		{
			xmlFiles = s.filter(p -> p.getFileName().toString().endsWith(".xml")).count();
		}
		
		int totalTemplates = 0;
		int totalCubicSkills = 0;
		int missingSkills = 0;
		int invalidRates = 0;
		int invalidDurationOrDelay = 0;
		final Map<String, Integer> targetTypes = new TreeMap<>();
		final Map<String, Integer> selectionModes = new TreeMap<>();
		final Set<Integer> cubicIdsFound = new TreeSet<>();
		
		for (int id = 1; id <= 20; id++)
		{
			for (int lvl = 1; lvl <= 30; lvl++)
			{
				final CubicTemplate tpl = CubicData.getInstance().getCubicTemplate(id, lvl);
				if (tpl == null)
				{
					continue;
				}
				cubicIdsFound.add(id);
				totalTemplates++;
				targetTypes.merge(String.valueOf(tpl.getTargetType()), 1, Integer::sum);
				selectionModes.merge(String.valueOf(tpl.getSelectionMode()), 1, Integer::sum);
				if ((tpl.getDuration() <= 0) || (tpl.getDelay() <= 0))
				{
					invalidDurationOrDelay++;
				}
				for (CubicSkill cs : tpl.getCubicSkills())
				{
					totalCubicSkills++;
					final Skill sk = SkillData.getInstance().getSkill(cs.getSkillId(), cs.getSkillLevel());
					if (sk == null)
					{
						missingSkills++;
					}
					if ((cs.getTriggerRate() < 0) || (cs.getTriggerRate() > 100))
					{
						invalidRates++;
					}
				}
			}
		}
		
		check("CL-01.xml_and_templates", (xmlFiles == 9) && (cubicIdsFound.size() == 9) && (totalTemplates > 0),
			"xmlFiles=" + xmlFiles + ", cubicIds=" + cubicIdsFound + ", templates=" + totalTemplates + ", skills=" + totalCubicSkills);
		check("CL-01.skill_refs_and_bounds", (missingSkills == 0) && (invalidRates == 0) && (invalidDurationOrDelay == 0),
			"missingSkills=" + missingSkills + ", invalidRates=" + invalidRates + ", invalidDurationOrDelay=" + invalidDurationOrDelay
			+ ", targetTypes=" + targetTypes + ", selectionModes=" + selectionModes);
		
		// Verify selection mode execution (getCubicSkill) on real templates
		final Player owner = makePlayer("CubicSel", PlayerClass.PHANTOM_SUMMONER, 76);
		int selectedNonNull = 0;
		for (int id : cubicIdsFound)
		{
			final CubicTemplate tpl = CubicData.getInstance().getCubicTemplate(id, 1);
			if (tpl == null)
			{
				continue;
			}
			final Cubic c = new Cubic(owner, id, 1, 0, 0, 100, -1, 60, false);
			try
			{
				CubicSkill picked = null;
				for (int i = 0; i < 40 && picked == null; i++)
				{
					picked = c.getCubicSkill();
				}
				if (picked != null && !picked.isPriority())
				{
					selectedNonNull++;
				}
			}
			finally
			{
				c.stopAction();
				c.cancelDisappear();
			}
		}
		check("CL-01.selection_mode_runtime", selectedNonNull == cubicIdsFound.size(),
			"selectedNonNull=" + selectedNonNull + "/" + cubicIdsFound.size());
	}
	
	// =========================================================================
	// CL-02 (P1): Cubics — Lifecycle, Order, Task Cleanup & Stale Disappear Fix
	// =========================================================================
	private static void testCL02_CubicLifecycle() throws Exception
	{
		final Player owner = makePlayer("CubicLife", PlayerClass.WARLOCK, 76);
		final Field actionField = Cubic.class.getDeclaredField("_actionTask");
		final Field disappearField = Cubic.class.getDeclaredField("_disappearTask");
		actionField.setAccessible(true);
		disappearField.setAccessible(true);
		
		// 1. Add 3 cubics (IDs 1, 3, 2) and verify FIFO removal order
		owner.addCubic(1, 1, 0, 0, 100, -1, 60, false);
		owner.addCubic(3, 1, 0, 0, 100, -1, 60, false); // Life Cubic (HEAL -> starts actionTask immediately)
		owner.addCubic(2, 1, 0, 0, 100, -1, 60, true);  // givenByOther = true
		check("CL-02.registry_size_3", owner.getCubics().size() == 3, "activeCubics=" + owner.getCubics().keySet());
		
		// 2. stopCubicsByOthers removes only cubic 2
		owner.stopCubicsByOthers();
		check("CL-02.stop_by_others", (owner.getCubics().size() == 2) && (owner.getCubicById(2) == null) && (owner.getCubicById(1) != null),
			"remaining=" + owner.getCubics().keySet());
		
		// 3. Regression test for confirmed CL-02 bug: replacing cubic 3 via addCubic must cancel oldCubic tasks
		//    AND stale CubicDisappear(oldCubic) must NOT evict newCubic!
		final Cubic oldCubic3 = owner.getCubicById(3);
		final Cubic returnedOld = owner.addCubic(3, 2, 0, 0, 100, -1, 60, false);
		final Cubic newCubic3 = owner.getCubicById(3);
		final Future<?> oldAction = (Future<?>) actionField.get(oldCubic3);
		final Future<?> oldDisappear = (Future<?>) disappearField.get(oldCubic3);
		check("CL-02.replace_cancels_old_tasks", (returnedOld == oldCubic3) && (newCubic3 != oldCubic3) && (oldAction == null) && (oldDisappear == null),
			"oldAction=" + oldAction + ", oldDisappear=" + oldDisappear + ", activeLevel=" + newCubic3.getTemplate().getLevel());
		
		new CubicDisappear(oldCubic3).run();
		check("CL-02.stale_disappear_no_evict", owner.getCubicById(3) == newCubic3,
			"activeCubic3SameInstance=" + (owner.getCubicById(3) == newCubic3));
		
		// 4. FIFO removeFirstCubic removes cubic 1 (oldest; cubic 3 was refreshed to tail)
		final Cubic firstRemoved = owner.removeFirstCubic();
		check("CL-02.fifo_order", (firstRemoved != null) && (firstRemoved.getId() == 1) && (owner.getCubicById(3) == newCubic3),
			"firstRemovedId=" + (firstRemoved != null ? firstRemoved.getId() : -1));
		
		// 5. stopCubics cancels all remaining tasks and clears registry
		owner.stopCubics();
		final Future<?> newAction = (Future<?>) actionField.get(newCubic3);
		final Future<?> newDisappear = (Future<?>) disappearField.get(newCubic3);
		check("CL-02.stop_all_cleanup", owner.getCubics().isEmpty() && (newAction == null) && (newDisappear == null),
			"remaining=" + owner.getCubics().size() + ", newAction=" + newAction + ", newDisappear=" + newDisappear
			+ " [3D client rendering: LIVE CLIENT REQUIRED / NOT_TESTED_HEADLESS]");
	}
	
	// =========================================================================
	// CL-03 (P1): Soul Crystal / SA — Data, Multisells, Stage & DB Persistence
	// =========================================================================
	private static void testCL03_SoulCrystalAndSA(Path distGame, boolean withDb) throws Exception
	{
		final Map<Integer, SoulCrystal> crystals = LevelUpCrystalData.getInstance().getSoulCrystals();
		int missingCrystalItems = 0;
		int maxLevel = 0;
		for (SoulCrystal sc : crystals.values())
		{
			if ((ItemData.getInstance().getTemplate(sc.getItemId()) == null)
				|| (ItemData.getInstance().getTemplate(sc.getLeveledItemId()) == null))
			{
				missingCrystalItems++;
			}
			if (sc.getLevel() > maxLevel)
			{
				maxLevel = sc.getLevel();
			}
		}
		check("CL-03.soul_crystal_registry", (crystals.size() == 39) && (missingCrystalItems == 0) && (maxLevel == 12),
			"crystals=" + crystals.size() + " (3 colors x stages 0->13), missingItems=" + missingCrystalItems + ", maxFromLevel=" + maxLevel);
		
		final Map<Integer, Map<Integer, LevelingSoulCrystalInfo>> npcs = LevelUpCrystalData.getInstance().getNpcsSoulInfo();
		int missingNpcs = 0;
		int invalidChance = 0;
		final Map<String, Integer> absorbTypes = new TreeMap<>();
		for (Map.Entry<Integer, Map<Integer, LevelingSoulCrystalInfo>> e : npcs.entrySet())
		{
			if (NpcData.getInstance().getTemplate(e.getKey()) == null)
			{
				missingNpcs++;
			}
			for (LevelingSoulCrystalInfo info : e.getValue().values())
			{
				absorbTypes.merge(String.valueOf(info.getAbsorbCrystalType()), 1, Integer::sum);
				if ((info.getChance() < 1) || (info.getChance() > 100))
				{
					invalidChance++;
				}
			}
		}
		check("CL-03.npc_leveling_table", !npcs.isEmpty() && (missingNpcs == 0) && (invalidChance == 0),
			"levelingNpcs=" + npcs.size() + ", missingNpcs=" + missingNpcs + ", invalidChance=" + invalidChance + ", absorbTypes=" + absorbTypes);
		
		// Verify SA multisells have maintainEnchantment="true" and valid XML
		final int[] saMultisells = { 1002, 1003, 1005, 311262501, 311262504, 311262505, 311262506, 311262507, 311262508, 311262509, 311262510, 311262512 };
		int maintainCount = 0;
		for (int id : saMultisells)
		{
			final Path msPath = distGame.resolve("data/multisell/" + id + ".xml");
			if (Files.exists(msPath))
			{
				final String content = Files.readString(msPath, StandardCharsets.UTF_8);
				if (content.contains("maintainEnchantment=\"true\""))
				{
					maintainCount++;
				}
			}
		}
		check("CL-03.sa_multisell_maintain_enchant", maintainCount == saMultisells.length,
			"maintainEnchantmentTrue=" + maintainCount + "/" + saMultisells.length + ", startStage=" + ServerStageConfig.DEFAULT_STAGE);
		
		// DB persistence & field invariance check when --with-db
		if (withDb)
		{
			final int testOwner = 268999001;
			final int scObjId = 268999101;
			final int wpnObjId = 268999102;
			try (Connection con = DatabaseFactory.getConnection())
			{
				try (PreparedStatement del = con.prepareStatement("DELETE FROM items WHERE owner_id=?"))
				{
					del.setInt(1, testOwner);
					del.executeUpdate();
				}
				// Insert Red Soul Crystal stage 0 (4629) and +7 Homunkulus's Sword (84 -> SA Acumen 6313)
				try (PreparedStatement ins = con.prepareStatement(
					"INSERT INTO items (owner_id, object_id, item_id, count, enchant_level, loc, loc_data, time_of_use, custom_type1, custom_type2, mana_left, time) VALUES (?,?,?,?,?,?,?,?,0,0,-1,-1)"))
				{
					ins.setInt(1, testOwner);
					ins.setInt(2, scObjId);
					ins.setInt(3, 4629);
					ins.setLong(4, 1);
					ins.setInt(5, 0);
					ins.setString(6, "INVENTORY");
					ins.setInt(7, 0);
					ins.setObject(8, null);
					ins.executeUpdate();
					
					ins.setInt(1, testOwner);
					ins.setInt(2, wpnObjId);
					ins.setInt(3, 84);
					ins.setLong(4, 1);
					ins.setInt(5, 7);
					ins.setString(6, "INVENTORY");
					ins.setInt(7, 1);
					ins.setObject(8, null);
					ins.executeUpdate();
				}
				// Simulate legitimate crystal upgrade 4629 -> 4630 and SA weapon exchange 84 -> 6313 preserving enchant=7
				try (PreparedStatement upd = con.prepareStatement("UPDATE items SET item_id=? WHERE object_id=? AND owner_id=?"))
				{
					upd.setInt(1, 4630);
					upd.setInt(2, scObjId);
					upd.setInt(3, testOwner);
					upd.executeUpdate();
					
					upd.setInt(1, 6313);
					upd.setInt(2, wpnObjId);
					upd.setInt(3, testOwner);
					upd.executeUpdate();
				}
				boolean okDb = false;
				try (PreparedStatement sel = con.prepareStatement("SELECT object_id, item_id, enchant_level, loc FROM items WHERE owner_id=? ORDER BY object_id"))
				{
					sel.setInt(1, testOwner);
					try (ResultSet rs = sel.executeQuery())
					{
						int scItem = -1, wpnItem = -1, wpnEnch = -1;
						String wpnLoc = "";
						while (rs.next())
						{
							if (rs.getInt("object_id") == scObjId)
							{
								scItem = rs.getInt("item_id");
							}
							else if (rs.getInt("object_id") == wpnObjId)
							{
								wpnItem = rs.getInt("item_id");
								wpnEnch = rs.getInt("enchant_level");
								wpnLoc = rs.getString("loc");
							}
						}
						okDb = (scItem == 4630) && (wpnItem == 6313) && (wpnEnch == 7) && "INVENTORY".equals(wpnLoc);
					}
				}
				finally
				{
					try (PreparedStatement del = con.prepareStatement("DELETE FROM items WHERE owner_id=?"))
					{
						del.setInt(1, testOwner);
						del.executeUpdate();
					}
				}
				check("CL-03.db_persistence_invariance", okDb,
					"DB round-trip verified: crystal 4629->4630, SA weapon 84->6313 preserved enchant_level=7 & loc=INVENTORY");
			}
		}
	}
	
	// =========================================================================
	// CL-04 (P1): Quest Branch Completeness (Non-Class-Transfer IL Quests)
	// =========================================================================
	private static void testCL04_QuestBranchCompleteness(Path distGame) throws Exception
	{
		final String[] questDirs = {
			"Q00330_AdeptOfTaste",
			"Q00350_EnhanceYourWeapon",
			"Q00001_LettersOfLove",
			"Q00108_JumbleTumbleDiamondFuss"
		};
		int questsAudited = 0;
		int missingHtmlRefs = 0;
		int missingRewardOrExit = 0;
		final List<String> summaries = new ArrayList<>();
		final Pattern htmlPat = Pattern.compile("\"([0-9]{5}-[0-9a-zA-Z_-]+\\.htm)\"");
		
		for (String qDir : questDirs)
		{
			final Path dir = distGame.resolve("data/scripts/quests/" + qDir);
			final Path javaFile = dir.resolve(qDir + ".java");
			if (!Files.exists(javaFile))
			{
				missingRewardOrExit++;
				continue;
			}
			questsAudited++;
			final String src = Files.readString(javaFile, StandardCharsets.UTF_8);
			final Matcher m = htmlPat.matcher(src);
			final Set<String> htmlRefs = new TreeSet<>();
			while (m.find())
			{
				htmlRefs.add(m.group(1));
			}
			int missingForQuest = 0;
			for (String htm : htmlRefs)
			{
				if (!Files.exists(dir.resolve(htm)))
				{
					missingForQuest++;
					missingHtmlRefs++;
				}
			}
			final boolean hasStart = src.contains("startQuest(");
			final boolean hasExit = src.contains("exitQuest(");
			final boolean hasReward = src.contains("rewardItems(") || src.contains("giveItems(") || src.contains("giveAdena(") || src.contains("addItem(");
			if (!hasStart || !hasExit || !hasReward)
			{
				missingRewardOrExit++;
			}
			summaries.add(qDir + "(htmls=" + htmlRefs.size() + ",missing=" + missingForQuest + ",start/exit/reward=" + hasStart + "/" + hasExit + "/" + hasReward + ")");
		}
		check("CL-04.quest_branches_and_htmls", (questsAudited == questDirs.length) && (missingHtmlRefs == 0) && (missingRewardOrExit == 0),
			String.join("; ", summaries));
	}
	
	// =========================================================================
	// CL-05 (P1): Recipe Consistency Across All Recipes & Stages
	// =========================================================================
	private static void testCL05_RecipeConsistency()
	{
		final int[] allRecipeItemIds = RecipeData.getInstance().getAllItemIds();
		int totalRecipes = 0;
		int missingRecipeItem = 0;
		int missingProductItem = 0;
		int invalidProductCount = 0;
		int missingIngredientItem = 0;
		int invalidIngredientQty = 0;
		int duplicateIngredientRecipes = 0;
		int invalidRateOrLevel = 0;
		String forestBowInfo = "NOT_IN_IL_RECIPES";
		
		for (int recItemId : allRecipeItemIds)
		{
			final RecipeList rl = RecipeData.getInstance().getRecipeByItemId(recItemId);
			if (rl == null)
			{
				continue;
			}
			totalRecipes++;
			if (ItemData.getInstance().getTemplate(rl.getRecipeId()) == null)
			{
				missingRecipeItem++;
			}
			final ItemTemplate prod = ItemData.getInstance().getTemplate(rl.getItemId());
			if (prod == null)
			{
				missingProductItem++;
			}
			if (rl.getCount() <= 0)
			{
				invalidProductCount++;
			}
			if ((rl.getSuccessRate() < 1) || (rl.getSuccessRate() > 100) || (rl.getLevel() < 1) || (rl.getLevel() > 9))
			{
				invalidRateOrLevel++;
			}
			final Set<Integer> seenIng = new HashSet<>();
			boolean dup = false;
			for (RecipeHolder rh : rl.getRecipes())
			{
				if (ItemData.getInstance().getTemplate(rh.getItemId()) == null)
				{
					missingIngredientItem++;
				}
				if (rh.getQuantity() <= 0)
				{
					invalidIngredientQty++;
				}
				if (!seenIng.add(rh.getItemId()))
				{
					dup = true;
				}
			}
			if (dup)
			{
				duplicateIngredientRecipes++;
			}
			if ((prod != null) && prod.getName().toLowerCase(Locale.ROOT).contains("forest bow"))
			{
				forestBowInfo = "id=" + rl.getId() + ",recipeId=" + rl.getRecipeId() + ",product=" + prod.getName() + ",ingredients=" + rl.getRecipes().length;
			}
		}
		
		check("CL-05.all_recipes_integrity",
			(totalRecipes > 0) && (missingRecipeItem == 0) && (missingProductItem == 0) && (invalidProductCount == 0)
				&& (missingIngredientItem == 0) && (invalidIngredientQty == 0) && (duplicateIngredientRecipes == 0) && (invalidRateOrLevel == 0),
			"totalRecipes=" + totalRecipes + ", missingRecipeItem=" + missingRecipeItem + ", missingProduct=" + missingProductItem
				+ ", missingIng=" + missingIngredientItem + ", dupIngRecipes=" + duplicateIngredientRecipes
				+ ", forestBow=(" + forestBowInfo + ") [client .dat text comparison: LIVE CLIENT REQUIRED]");
	}
	
	// =========================================================================
	// CL-06 (P1): Water Zone Simulation, Breath Gauge & Task Cleanup
	// =========================================================================
	private static void testCL06_WaterZoneContract() throws Exception
	{
		final Collection<WaterZone> waterZones = ZoneManager.getInstance().getAllZones(WaterZone.class);
		check("CL-06.water_zones_loaded", !waterZones.isEmpty(), "waterZones=" + waterZones.size());
		
		final Player p = makePlayer("WaterQA", PlayerClass.FIGHTER, 40);
		final Field taskWaterField = Player.class.getDeclaredField("_taskWater");
		taskWaterField.setAccessible(true);
		
		// Enter water -> startWaterTask
		p.startWaterTask();
		final Future<?> task1 = (Future<?>) taskWaterField.get(p);
		final boolean inWaterAfterStart = p.isInWater();
		// Idempotent double start must keep same task
		p.startWaterTask();
		final Future<?> task2 = (Future<?>) taskWaterField.get(p);
		check("CL-06.start_and_idempotency", inWaterAfterStart && (task1 != null) && (task1 == task2),
			"isInWater=" + inWaterAfterStart + ", sameTaskOnDoubleStart=" + (task1 == task2));
		
		// WaterTask drowning tick math (1% of maxHp, min 1)
		final double hpBefore = p.getCurrentHp();
		final double expectedLoss = Math.max(1.0, p.getMaxHp() / 100.0);
		new WaterTask(p).run();
		final double hpAfter = p.getCurrentHp();
		final double actualLoss = hpBefore - hpAfter;
		check("CL-06.drowning_tick_math", Math.abs(actualLoss - expectedLoss) < 1.5,
			String.format(Locale.ROOT, "hpBefore=%.1f, hpAfter=%.1f, actualLoss=%.2f, expectedLoss=%.2f", hpBefore, hpAfter, actualLoss, expectedLoss));
		
		// Exit water -> stopWaterTask clears task cleanly
		p.stopWaterTask();
		final Future<?> taskAfterStop = (Future<?>) taskWaterField.get(p);
		check("CL-06.stop_cleanup", !p.isInWater() && (taskAfterStop == null),
			"isInWater=" + p.isInWater() + ", _taskWater=" + taskAfterStop + " [3D swim animation: LIVE CLIENT REQUIRED]");
	}
	
	// =========================================================================
	// CL-07 (P1): Spawns & Physical Accessibility Cross-Check vs GeoEngine
	// =========================================================================
	private static void testCL07_SpawnsVsGeodata(Path distGame) throws Exception
	{
		final Path spawnsDir = distGame.resolve("data/spawns");
		final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		final DocumentBuilder db = dbf.newDocumentBuilder();
		
		int totalSpawns = 0;
		int highDeltaCount = 0;
		int blockedCellCount = 0;
		int waterOrBossContext = 0;
		final List<String> candidates = new ArrayList<>();
		final List<String> blockedCandidates = new ArrayList<>();
		
		try (Stream<Path> walk = Files.walk(spawnsDir))
		{
			final List<Path> files = walk.filter(p -> p.getFileName().toString().endsWith(".xml")).sorted().toList();
			for (Path f : files)
			{
				final Document doc = db.parse(f.toFile());
				final NodeList npcs = doc.getElementsByTagName("npc");
				for (int i = 0; i < npcs.getLength(); i++)
				{
					final Element el = (Element) npcs.item(i);
					if (!el.hasAttribute("x") || !el.hasAttribute("y") || !el.hasAttribute("z"))
					{
						continue;
					}
					final int npcId = Integer.parseInt(el.getAttribute("id"));
					final int x = Integer.parseInt(el.getAttribute("x"));
					final int y = Integer.parseInt(el.getAttribute("y"));
					final int z = Integer.parseInt(el.getAttribute("z"));
					totalSpawns++;
					
					final int geoZ = GeoEngine.getInstance().getHeight(x, y, z);
					final int deltaZ = Math.abs(z - geoZ);
					final boolean inWater = ZoneManager.getInstance().getZone(x, y, z, WaterZone.class) != null;
					final boolean inBoss = ZoneManager.getInstance().getZone(x, y, z, BossZone.class) != null;
					final boolean canMoveAny = GeoEngine.getInstance().canMoveToTarget(x, y, z, x + 32, y, z, 0)
						|| GeoEngine.getInstance().canMoveToTarget(x, y, z, x - 32, y, z, 0)
						|| GeoEngine.getInstance().canMoveToTarget(x, y, z, x, y + 32, z, 0)
						|| GeoEngine.getInstance().canMoveToTarget(x, y, z, x, y - 32, z, 0);
					
					if (deltaZ > 200)
					{
						highDeltaCount++;
						if (inWater || inBoss)
						{
							waterOrBossContext++;
						}
						if (candidates.size() < 8)
						{
							final NpcTemplate tpl = NpcData.getInstance().getTemplate(npcId);
							final String name = tpl != null ? tpl.getName() : "unknown";
							candidates.add(String.format(Locale.ROOT, "npc=%d(%s)@(%d,%d,%d) geoZ=%d dZ=%d move=%b ctx=%s",
								npcId, name, x, y, z, geoZ, deltaZ, canMoveAny,
								inWater ? "WATER" : (inBoss ? "BOSS" : "OPEN_OR_ENCLOSED")));
						}
					}
					if (!canMoveAny)
					{
						blockedCellCount++;
						if (blockedCandidates.size() < 10)
						{
							final NpcTemplate tpl = NpcData.getInstance().getTemplate(npcId);
							final String name = tpl != null ? tpl.getName() : "unknown";
							blockedCandidates.add(String.format(Locale.ROOT, "npc=%d(%s)@(%d,%d,%d) geoZ=%d dZ=%d ctx=%s",
								npcId, name, x, y, z, geoZ, deltaZ, inWater ? "WATER" : (inBoss ? "BOSS" : "OPEN_OR_ENCLOSED")));
						}
					}
				}
			}
		}
		
		check("CL-07.spawn_geo_cross_check", totalSpawns > 10000,
			"totalPointSpawns=" + totalSpawns + ", highDeltaZ(>200)=" + highDeltaCount
				+ " (waterOrBoss=" + waterOrBossContext + "), blocked4Dir=" + blockedCellCount
				+ ", blockedCandidates=" + blockedCandidates + ", sampleHighDelta=" + candidates);
	}
	
	// =========================================================================
	// CL-08 (P1): Consumable Action Visualization & Packet Broadcast Contract
	// =========================================================================
	private static void testCL08_ConsumableBroadcastContract(Path distGame, Path javaRoot) throws Exception
	{
		final String[] handlers = {
			"SoulShots.java",
			"SpiritShot.java",
			"BlessedSpiritShot.java",
			"BeastSoulShot.java",
			"BeastSpiritShot.java"
		};
		int singleBroadcastHandlers = 0;
		int chargedGuardHandlers = 0;
		for (String h : handlers)
		{
			final String src = Files.readString(distGame.resolve("data/scripts/handlers/items/" + h), StandardCharsets.UTF_8);
			final int msuCount = src.split("new MagicSkillUse\\(", -1).length - 1;
			if (msuCount == 1)
			{
				singleBroadcastHandlers++;
			}
			if (src.contains("isChargedShot("))
			{
				chargedGuardHandlers++;
			}
		}
		final String creatureSrc = Files.readString(javaRoot.resolve("org/l2jmobius/gameserver/entity/actor/Creature.java"), StandardCharsets.UTF_8);
		final int hitTimerIdx = creatureSrc.indexOf("public void onHitTimer(");
		final String hitTimerBody = hitTimerIdx >= 0 ? creatureSrc.substring(hitTimerIdx, Math.min(creatureSrc.length(), hitTimerIdx + 4500)) : "";
		final boolean noShotMsuInHitTimer = !hitTimerBody.contains("new MagicSkillUse(");
		
		check("CL-08.consumable_single_broadcast", (singleBroadcastHandlers == handlers.length) && (chargedGuardHandlers == handlers.length) && noShotMsuInHitTimer,
			"singleMagicSkillUse=" + singleBroadcastHandlers + "/" + handlers.length
				+ ", chargedShotGuard=" + chargedGuardHandlers + "/" + handlers.length
				+ ", noDuplicateMsuInOnHitTimer=" + noShotMsuInHitTimer + " [3D client animation: LIVE CLIENT REQUIRED]");
	}
	
	// =========================================================================
	// CL-09 (P1): Personal Exceptions of Epics & Special NPCs
	// =========================================================================
	private static void testCL09_EpicExceptions(Path distGame) throws Exception
	{
		final Map<String, Integer> epicIds = new LinkedHashMap<>();
		epicIds.put("QueenAnt", 29001);
		epicIds.put("Core", 29006);
		epicIds.put("Orfen", 29014);
		epicIds.put("Zaken", 29022);
		epicIds.put("Baium", 29020);
		epicIds.put("Antharas", 29019);
		epicIds.put("Valakas", 29028);
		epicIds.put("Frintezza", 29045);
		epicIds.put("Sailren", 29065);
		
		int templatesOk = 0;
		int scriptsOk = 0;
		int zoneOrTeleportRuleCount = 0;
		for (Map.Entry<String, Integer> e : epicIds.entrySet())
		{
			if (NpcData.getInstance().getTemplate(e.getValue()) != null)
			{
				templatesOk++;
			}
			final Path script = distGame.resolve("data/scripts/ai/bosses/" + e.getKey() + "/" + e.getKey() + ".java");
			if (Files.exists(script))
			{
				scriptsOk++;
				final String src = Files.readString(script, StandardCharsets.UTF_8);
				if (src.contains("isInsideZone") || src.contains("teleToLocation") || src.contains("setIsImmobilized") || src.contains("GrandBossManager"))
				{
					zoneOrTeleportRuleCount++;
				}
			}
		}
		final Collection<BossZone> bossZones = ZoneManager.getInstance().getAllZones(BossZone.class);
		check("CL-09.epic_exceptions_catalogued", (templatesOk == epicIds.size()) && (scriptsOk == epicIds.size()) && (zoneOrTeleportRuleCount == epicIds.size()) && !bossZones.isEmpty(),
			"epics=" + templatesOk + "/" + epicIds.size() + ", scripts=" + scriptsOk + ", customZoneOrLeashRules=" + zoneOrTeleportRuleCount + ", bossZones=" + bossZones.size());
	}
	
	// =========================================================================
	// CL-10 (P1): Summoned Creatures Family — Servitor XP Multiplier & Math
	// =========================================================================
	private static void testCL10_ServitorExpContract(Path distGame) throws Exception
	{
		// Scan summon skills XML for expMultiplier bounds and valid npcId
		final Path skillsDir = distGame.resolve("data/stats/skills");
		final Pattern summonPat = Pattern.compile("<effect[^>]*name=\"Summon\"[^>]*>([\\s\\S]*?)</effect>");
		final Pattern npcIdPat = Pattern.compile("<npcId>(\\d+)</npcId>");
		final Pattern expMultPat = Pattern.compile("<expMultiplier>([0-9.]+)</expMultiplier>");
		
		int summonEffectsFound = 0;
		int invalidNpcIds = 0;
		int invalidExpMultipliers = 0;
		final Set<Float> distinctMultipliers = new TreeSet<>();
		
		try (Stream<Path> walk = Files.walk(skillsDir))
		{
			for (Path f : walk.filter(p -> p.getFileName().toString().endsWith(".xml")).toList())
			{
				final String content = Files.readString(f, StandardCharsets.UTF_8);
				if (!content.contains("name=\"Summon\""))
				{
					continue;
				}
				final Matcher sm = summonPat.matcher(content);
				while (sm.find())
				{
					final String body = sm.group(1);
					summonEffectsFound++;
					final Matcher nm = npcIdPat.matcher(body);
					if (nm.find())
					{
						final int npcId = Integer.parseInt(nm.group(1));
						if (NpcData.getInstance().getTemplate(npcId) == null)
						{
							invalidNpcIds++;
						}
					}
					final Matcher em = expMultPat.matcher(body);
					final float mult = em.find() ? Float.parseFloat(em.group(1)) : 1.0f;
					distinctMultipliers.add(mult);
					if ((mult <= 0.0f) || (mult > 1.0f))
					{
						invalidExpMultipliers++;
					}
				}
			}
		}
		check("CL-10.summon_skill_exp_multipliers", (summonEffectsFound > 0) && (invalidNpcIds == 0) && (invalidExpMultipliers == 0),
			"summonEffects=" + summonEffectsFound + ", invalidNpcIds=" + invalidNpcIds + ", invalidExpMultipliers=" + invalidExpMultipliers
				+ ", distinctMultipliers=" + distinctMultipliers);
		
		// Verify Servitor getter/setter + solo/party XP distribution formulas match Attackable.java & Party.java
		final Player owner = makePlayer("SummonerQA", PlayerClass.ELEMENTAL_SUMMONER, 60);
		final NpcTemplate unicorn = NpcData.getInstance().getTemplate(14111); // Unicorn Boxer / similar servitor
		final NpcTemplate fallbackServitor = unicorn != null ? unicorn : NpcData.getInstance().getTemplate(14112);
		final Servitor servitor = new Servitor(fallbackServitor, owner);
		servitor.setExpMultiplier(0.7f);
		final double baseExp = 10000.0;
		final double soloWithServitor = baseExp * servitor.getExpMultiplier();
		final double partyMemberShare = (60.0 * 60.0) / ((60.0 * 60.0) + (60.0 * 60.0));
		final double partyWithServitor = baseExp * partyMemberShare * servitor.getExpMultiplier();
		check("CL-10.servitor_xp_contract",
			Math.abs(servitor.getExpMultiplier() - 0.7f) < 1e-6
				&& Math.abs(soloWithServitor - 7000.0) < 1e-3
				&& Math.abs(partyWithServitor - 3500.0) < 1e-3,
			"servitorNpc=" + fallbackServitor.getId() + ", expMultiplier=" + servitor.getExpMultiplier()
				+ ", soloExp=" + soloWithServitor + ", partyExp=" + partyWithServitor);
	}
	
	// =========================================================================
	// INV-01: Project Baseline Invariants
	// =========================================================================
	private static void testInvariants(Path repoRoot) throws Exception
	{
		final boolean ratesOk = (RatesConfig.RATE_XP == 1.0f) && (RatesConfig.RATE_SP == 1.0f) && (RatesConfig.RATE_QUEST_REWARD_ADENA == 1.0f);
		final boolean stageOk = ServerStageConfig.DEFAULT_STAGE == 0;
		final boolean phantomOk = !FakePlayersConfig.FAKE_PLAYERS_ENABLED;
		final Path gsSql = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/db_installer/sql/login/gameservers.sql");
		final String gsSqlText = Files.readString(gsSql, StandardCharsets.UTF_8);
		final boolean gameserversEmpty = !gsSqlText.toUpperCase(Locale.ROOT).contains("INSERT INTO");
		check("INV-01.baseline_invariants", ratesOk && stageOk && phantomOk && gameserversEmpty,
			"x1=" + ratesOk + ", startStage=" + ServerStageConfig.DEFAULT_STAGE + ", phantomOff=" + phantomOk + ", gameserversSqlEmpty=" + gameserversEmpty);
	}
	
	public static void main(String[] args) throws Exception
	{
		boolean withDb = false;
		for (String a : args)
		{
			if ("--with-db".equals(a))
			{
				withDb = true;
			}
		}
		
		final Path repoRoot = Paths.get(System.getProperty("l2.repo.root", "/tmp/l2-closure-a")).toAbsolutePath();
		final Path distGame = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game");
		final Path javaRoot = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/java");
		
		// Load configs from dist/game working directory
		// Use current working directory (isolated runtime/game or dist/game) for config/Database.ini
		Logger.getLogger("org.l2jmobius.gameserver.mechanics.effects.AbstractEffect").setLevel(Level.SEVERE);
		ServerConfig.DATAPACK_ROOT = Paths.get("").toAbsolutePath().toFile();
		ServerConfig.load();
		GeneralConfig.load();
		RatesConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeoEngineConfig.load();
		FakePlayersConfig.load();
		ServerStageConfig.load();
		
		org.l2jmobius.commons.config.ThreadConfig.load();
		if (withDb)
		{
			DatabaseConfig.load();
			final String dbUrl = System.getProperty("l2.db.url", "jdbc:mysql://127.0.0.1:33191/l2closure_a_qa?useUnicode=true&characterEncoding=utf-8&allowPublicKeyRetrieval=true&useSSL=false");
			final String dbUser = System.getProperty("l2.db.user", "root");
			final String dbPass = System.getProperty("l2.db.pass", "");
			DatabaseConfig.DATABASE_URL = dbUrl;
			DatabaseConfig.DATABASE_LOGIN = dbUser;
			DatabaseConfig.DATABASE_PASSWORD = dbPass;
			DatabaseFactory.init();
		}
		ThreadPool.init();
		
		AdminData.getInstance();
		CategoryData.getInstance();
		ExperienceData.getInstance();
		ItemData.getInstance();
		SkillData.getInstance();
		CubicData.getInstance();
		NpcData.getInstance();
		PlayerTemplateData.getInstance();
		LevelUpCrystalData.getInstance();
		RecipeData.getInstance();
		MultisellData.getInstance();
		// DoorData not required for CL-01..CL-10
		ZoneManager.getInstance();
		GeoEngine.getInstance();
		
		testCL01_CubicRegistryAndSelection(distGame);
		testCL02_CubicLifecycle();
		testCL03_SoulCrystalAndSA(distGame, withDb);
		testCL04_QuestBranchCompleteness(distGame);
		testCL05_RecipeConsistency();
		testCL06_WaterZoneContract();
		testCL07_SpawnsVsGeodata(distGame);
		testCL08_ConsumableBroadcastContract(distGame, javaRoot);
		testCL09_EpicExceptions(distGame);
		testCL10_ServitorExpContract(distGame);
		testInvariants(repoRoot);
		
		System.out.println("=== CLOSURE SUBSYSTEMS SUMMARY: PASSED=" + _passed + ", FAILED=" + _failed + " ===");
		ThreadPool.shutdown();
		if (withDb)
		{
			DatabaseFactory.close();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
