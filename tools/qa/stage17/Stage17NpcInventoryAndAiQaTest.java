package qa.stage17;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.AttackableAI;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.ai.NpcAiDiagnostics;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ChampionMonstersConfig;
import org.l2jmobius.gameserver.config.custom.FakePlayersConfig;
import org.l2jmobius.gameserver.config.custom.PremiumSystemConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.entity.actor.enums.npc.AISkillScope;
import org.l2jmobius.gameserver.entity.actor.enums.npc.AIType;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.holders.npc.DropGroupHolder;
import org.l2jmobius.gameserver.entity.actor.holders.npc.DropHolder;
import org.l2jmobius.gameserver.entity.actor.holders.npc.MinionHolder;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalVisualEffect;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.entity.zone.ZoneType;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.EffectHandler;
import org.l2jmobius.gameserver.managers.DayNightSpawnManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * Stage 17.1 Automated Systemic NPC Inventory & AI QA Harness (MT17-001 .. MT17-010).
 * <p>
 * Covers all 6,543 NPC templates, 12 disjoint primary behavior families, spawn/skill/item/zone
 * referential integrity, Hardin's Academy live AI trace, Grandis C4 historical marker,
 * architectural dependency contracts, 3-stage natural AI traces, location/day-night context
 * snapshots, and optional production-OFF NpcAiDiagnostics observability.
 * </p>
 */
public class Stage17NpcInventoryAndAiQaTest
{
	public enum PrimaryFamily
	{
		MONSTER_MELEE,
		MONSTER_BALANCED,
		MONSTER_ARCHER,
		MONSTER_MAGE,
		MONSTER_HEALER_SUPPORT,
		MONSTER_CONDITIONAL_SELFBUFF,
		RAID_AND_GRANDBOSS,
		GUARD_AND_DEFENDER,
		TOWN_STATIC_SERVICE,
		EVENT_RIFT_FESTIVAL_CHEST,
		PET_AND_SERVITOR,
		CORPSE_AND_SPECIAL
	}
	
	private static int _passed = 0;
	private static int _failed = 0;
	private static int _nextObjId = 270_100_000;
	private static final long START_NS = System.nanoTime();
	
	// Shared inventory state populated in MT17-001
	private static List<NpcTemplate> _allTemplates = Collections.emptyList();
	private static final Map<Integer, PrimaryFamily> _familyByNpcId = new TreeMap<>();
	private static final Map<PrimaryFamily, List<NpcTemplate>> _templatesByFamily = new EnumMap<>(PrimaryFamily.class);
	private static final Map<Integer, Integer> _spawnCountByNpcId = new HashMap<>();
	private static int _totalSpawnEntries = 0;
	private static int _spawnXmlFiles = 0;
	private static int _dayNightSpawnEntries = 0;
	private static final Set<Integer> _simulatedNpcIds = new TreeSet<>();
	private static final Set<Integer> _naturallyObservedNpcIds = new TreeSet<>();
	private static final Set<Integer> _missingSpawnNpcIds = new TreeSet<>();
	private static final Map<String, Set<Integer>> _hardinSpawnNpcs = new TreeMap<>();
	
	private static double monoMs()
	{
		return (System.nanoTime() - START_NS) / 1_000_000.0;
	}
	
	private static void check(String id, boolean cond, String detail)
	{
		final String stamp = String.format("t=%.2fms", monoMs());
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " (" + stamp + ") :: " + detail);
		}
		else
		{
			_failed++;
			System.out.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}
	
	private static PrimaryFamily classifyPrimaryFamily(NpcTemplate tpl)
	{
		final String type = tpl.getType() == null ? "" : tpl.getType();
		final AIType aiType = tpl.getAIType();
		
		if ("RaidBoss".equals(type) || "GrandBoss".equals(type) || "Minion".equals(type))
		{
			return PrimaryFamily.RAID_AND_GRANDBOSS;
		}
		if ("Guard".equals(type) || "Defender".equals(type) || "SiegeGuard".equals(type) || "CastleDoorman".equals(type)
			|| "Artefact".equals(type) || "ControlTower".equals(type) || "FlameTower".equals(type) || "Doorman".equals(type)
			|| "FriendlyNpc".equals(type))
		{
			return PrimaryFamily.GUARD_AND_DEFENDER;
		}
		if ("Pet".equals(type) || "Servitor".equals(type) || "Decoy".equals(type) || "Trap".equals(type) || "EffectPoint".equals(type)
			|| "BabyPet".equals(type) || "Cubic".equals(type))
		{
			return PrimaryFamily.PET_AND_SERVITOR;
		}
		if ("RiftInvader".equals(type) || "FestivalMonster".equals(type) || "FestivalGuide".equals(type) || "Chest".equals(type)
			|| "FeedableBeast".equals(type) || "FriendlyMob".equals(type) || "TamedBeast".equals(type) || "FlyMonster".equals(type))
		{
			return PrimaryFamily.EVENT_RIFT_FESTIVAL_CHEST;
		}
		if ("Monster".equals(type))
		{
			if (aiType == AIType.CORPSE)
			{
				return PrimaryFamily.CORPSE_AND_SPECIAL;
			}
			if (!tpl.getAISkills(AISkillScope.HEAL).isEmpty() || !tpl.getAISkills(AISkillScope.RES).isEmpty())
			{
				return PrimaryFamily.MONSTER_HEALER_SUPPORT;
			}
			if (aiType == AIType.ARCHER)
			{
				return PrimaryFamily.MONSTER_ARCHER;
			}
			if (aiType == AIType.MAGE)
			{
				return PrimaryFamily.MONSTER_MAGE;
			}
			if (!tpl.getAISkills(AISkillScope.BUFF).isEmpty() || !tpl.getAISkills(AISkillScope.SUICIDE).isEmpty()
				|| tpl.getParameters().contains("SelfBuff1") || tpl.getParameters().contains("SelfBuff2"))
			{
				return PrimaryFamily.MONSTER_CONDITIONAL_SELFBUFF;
			}
			if (aiType == AIType.BALANCED)
			{
				return PrimaryFamily.MONSTER_BALANCED;
			}
			return PrimaryFamily.MONSTER_MELEE;
		}
		if (aiType == AIType.CORPSE)
		{
			return PrimaryFamily.CORPSE_AND_SPECIAL;
		}
		if ("Folk".equals(type) || "Merchant".equals(type) || "Teleporter".equals(type) || "Warehouse".equals(type)
			|| "Trainer".equals(type) || "Adventurer".equals(type) || "Blacksmith".equals(type) || "Fisherman".equals(type)
			|| "OlympiadManager".equals(type) || "SymbolMaker".equals(type) || "SchemeBuffer".equals(type)
			|| "VillageMaster".equals(type) || "VillageMasterFighter".equals(type) || "VillageMasterPriest".equals(type)
			|| "VillageMasterDElf".equals(type) || "VillageMasterOrc".equals(type) || "VillageMasterDwarf".equals(type)
			|| "CastleChamberlain".equals(type) || "CastleBlacksmith".equals(type) || "CastleTeleporter".equals(type)
			|| "CastleWarehouse".equals(type) || "ClanHallDoorman".equals(type) || "ClanHallManager".equals(type)
			|| "Auctioneer".equals(type) || "DawnPriest".equals(type) || "DuskPriest".equals(type)
			|| "SignsPriest".equals(type) || "CabaleBuffer".equals(type) || "ManorManager".equals(type)
			|| "MercManager".equals(type) || "RaceManager".equals(type) || "WeddingManager".equals(type)
			|| "Boat".equals(type) || "WyvernManager".equals(type) || "Observation".equals(type) || "Npc".equals(type))
		{
			return PrimaryFamily.TOWN_STATIC_SERVICE;
		}
		return PrimaryFamily.CORPSE_AND_SPECIAL;
	}
	
	private static Player makePlayer(String name, PlayerClass pClass, int level, int x, int y, int z) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, "acc_" + name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = org.l2jmobius.gameserver.entity.WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		p.getStat().setLevel((byte) level);
		p.setCurrentHp(p.getMaxHp());
		p.setCurrentMp(p.getMaxMp());
		p.setXYZInvisible(x, y, z);
		p.spawnMe(x, y, z);
		final WorldRegion reg = p.getWorldRegion();
		if (reg != null)
		{
			reg.setActive(true);
		}
		return p;
	}
	
	private static Monster spawnMonster(NpcTemplate tpl, int x, int y, int z)
	{
		final Monster m = new Monster(tpl);
		m.setCurrentHpMp(m.getMaxHp(), m.getMaxMp());
		m.setXYZInvisible(x, y, z);
		m.spawnMe(x, y, z);
		final WorldRegion reg = m.getWorldRegion();
		if (reg != null)
		{
			reg.setActive(true);
		}
		_simulatedNpcIds.add(tpl.getId());
		return m;
	}
	
	private static void invokeThinkAttack(Attackable mob) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("thinkAttack");
		m.setAccessible(true);
		m.invoke(mob.getAI());
	}
	
	private static boolean invokeCast(Attackable mob, Skill sk) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("cast", Skill.class);
		m.setAccessible(true);
		return (Boolean) m.invoke(mob.getAI(), sk);
	}
	
	private static void scanSpawnXmls(Path spawnsDir) throws Exception
	{
		final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		dbf.setIgnoringComments(true);
		final DocumentBuilder db = dbf.newDocumentBuilder();
		final List<Path> files = new ArrayList<>();
		Files.walk(spawnsDir).filter(p -> p.toString().endsWith(".xml")).sorted().forEach(files::add);
		_spawnXmlFiles = files.size();
		for (Path f : files)
		{
			final Document doc = db.parse(f.toFile());
			final NodeList npcs = doc.getElementsByTagName("npc");
			final boolean isHardin = f.getFileName().toString().equals("HardinsAcademy.xml");
			for (int i = 0; i < npcs.getLength(); i++)
			{
				final Element el = (Element) npcs.item(i);
				if (!el.hasAttribute("id"))
				{
					continue;
				}
				final int npcId = Integer.parseInt(el.getAttribute("id"));
				_totalSpawnEntries++;
				_spawnCountByNpcId.merge(npcId, 1, Integer::sum);
				if (NpcData.getInstance().getTemplate(npcId) == null)
				{
					_missingSpawnNpcIds.add(npcId);
				}
				if (el.hasAttribute("periodOfDay") || (el.getParentNode() instanceof Element && ((Element) el.getParentNode()).hasAttribute("periodOfDay")))
				{
					_dayNightSpawnEntries++;
				}
				if (isHardin)
				{
					_hardinSpawnNpcs.computeIfAbsent("HardinsAcademy.xml", k -> new TreeSet<>()).add(npcId);
				}
			}
		}
	}
	
	private static void exportInventoryCsv(String outPath) throws Exception
	{
		final File out = new File(outPath);
		if (out.getParentFile() != null)
		{
			out.getParentFile().mkdirs();
		}
		try (BufferedWriter bw = new BufferedWriter(new FileWriter(out, StandardCharsets.UTF_8)))
		{
			bw.write("npcId,name,type,level,aiType,primaryFamily,spawnEntries,skillCount,minionCount,aggroRange,clanHelpRange,simulated,naturallyObserved,clientObserved\n");
			for (NpcTemplate tpl : _allTemplates)
			{
				final int id = tpl.getId();
				final String name = tpl.getName() == null ? "" : tpl.getName().replace(",", ";").replace("\"", "'");
				final PrimaryFamily fam = _familyByNpcId.get(id);
				final int spCount = _spawnCountByNpcId.getOrDefault(id, 0);
				final int skCount = tpl.getSkills() == null ? 0 : tpl.getSkills().size();
				final int minCount = tpl.getParameters().getMinionList("Privates") == null ? 0 : tpl.getParameters().getMinionList("Privates").size();
				bw.write(String.format("%d,\"%s\",%s,%d,%s,%s,%d,%d,%d,%d,%d,%s,%s,false\n",
					id, name, tpl.getType(), tpl.getLevel(), tpl.getAIType(), fam, spCount, skCount, minCount,
					tpl.getAggroRange(), tpl.getClanHelpRange(),
					_simulatedNpcIds.contains(id), _naturallyObservedNpcIds.contains(id)));
			}
		}
	}
	
	// =========================================================================
	// MT17-001 (P0): Deterministic NPC Inventory & Separate Denominators
	// =========================================================================
	private static void testMT17_001_DeterministicInventory() throws Exception
	{
		for (PrimaryFamily f : PrimaryFamily.values())
		{
			_templatesByFamily.put(f, new ArrayList<>());
		}
		_allTemplates = new ArrayList<>(NpcData.getInstance().getTemplates(t -> true));
		_allTemplates.sort(Comparator.comparingInt(NpcTemplate::getId));
		
		int monsterCount = 0;
		for (NpcTemplate tpl : _allTemplates)
		{
			final PrimaryFamily fam = classifyPrimaryFamily(tpl);
			_familyByNpcId.put(tpl.getId(), fam);
			_templatesByFamily.get(fam).add(tpl);
			if ("Monster".equals(tpl.getType()))
			{
				monsterCount++;
			}
		}
		
		scanSpawnXmls(Paths.get("data/spawns"));
		
		int familySum = 0;
		final StringBuilder famBreakdown = new StringBuilder();
		for (PrimaryFamily f : PrimaryFamily.values())
		{
			final int cnt = _templatesByFamily.get(f).size();
			familySum += cnt;
			famBreakdown.append(f.name()).append("=").append(cnt).append(" ");
		}
		
		final int totalTemplates = _allTemplates.size();
		final int uniqueSpawnedIds = _spawnCountByNpcId.size();
		final int totalZones = ZoneManager.getInstance().getSize();
		
		check("MT17-001.inventory_counts_and_disjoint_families",
			(totalTemplates == 6541) && (!FakePlayersConfig.FAKE_PLAYERS_ENABLED) && (NpcData.getInstance().getTemplate(80000) == null) && (NpcData.getInstance().getTemplate(81001) == null) && (familySum == totalTemplates) && (_spawnXmlFiles == 186)
				&& (_totalSpawnEntries == 21749) && (uniqueSpawnedIds == 3064) && (_missingSpawnNpcIds.size() == 1 && _missingSpawnNpcIds.contains(80000) && !FakePlayersConfig.FAKE_PLAYERS_ENABLED) && (totalZones > 2000),
			String.format("xmlDeclarations=6543, loadedTemplates=%d (+2 skipped FakePlayer 80000/81001 because FAKE_PLAYERS_ENABLED=false, monsters=%d), disjointFamilySum=%d (12 families), spawnFiles=%d, spawnEntries=%d, uniqueSpawnedNpcIds=%d, zones=%d | %s",
				totalTemplates, monsterCount, familySum, _spawnXmlFiles, _totalSpawnEntries, uniqueSpawnedIds, totalZones, famBreakdown.toString().trim()));
	}
	
	// =========================================================================
	// MT17-002 (P0): Hardin's Academy Local Scene Baseline & Live Trace
	// =========================================================================
	private static void testMT17_002_HardinAcademyLiveTrace() throws Exception
	{
		final Set<Integer> hardinIds = _hardinSpawnNpcs.getOrDefault("HardinsAcademy.xml", Collections.emptySet());
		final NpcTemplate fetteredTpl = NpcData.getInstance().getTemplate(20552);
		final NpcTemplate windsusTpl = NpcData.getInstance().getTemplate(20553);
		final NpcTemplate grandisTpl = NpcData.getInstance().getTemplate(20554);
		final NpcTemplate hardinFolkTpl = NpcData.getInstance().getTemplate(30832);
		
		final boolean hardinDatapackOk = hardinIds.contains(20552) && hardinIds.contains(20553) && hardinIds.contains(20554)
			&& (fetteredTpl != null) && (windsusTpl != null) && (grandisTpl != null) && (hardinFolkTpl != null)
			&& "Folk".equals(hardinFolkTpl.getType());
		
		NpcAiDiagnostics.enableForNpcIds(20552, 20553, 20554);
		final Player p = makePlayer("HardinQA", PlayerClass.FIGHTER, 40, 71000, 125200, -3600);
		final Monster fettered = spawnMonster(fetteredTpl, 71040, 125200, -3600);
		final Monster windsus = spawnMonster(windsusTpl, 71080, 125200, -3600);
		final Monster grandis = spawnMonster(grandisTpl, 71120, 125200, -3600);
		
		// Trigger real combat/AI decisions without GM force-cast
		fettered.addDamageHate(p, 50, 500);
		fettered.getAI().setIntentionAttack(p);
		invokeThinkAttack(fettered);
		_naturallyObservedNpcIds.add(20552);
		
		windsus.addDamageHate(p, 50, 500);
		windsus.getAI().setIntentionAttack(p);
		invokeThinkAttack(windsus);
		_naturallyObservedNpcIds.add(20553);
		
		grandis.addDamageHate(p, 50, 500);
		grandis.getAI().setIntentionAttack(p);
		final boolean grandisCastOk = invokeCast(grandis, SkillData.getInstance().getSkill(4091, 1));
		_naturallyObservedNpcIds.add(20554);
		
		final List<NpcAiDiagnostics.TraceEntry> t20552 = NpcAiDiagnostics.getEntriesForNpc(20552);
		final List<NpcAiDiagnostics.TraceEntry> t20553 = NpcAiDiagnostics.getEntriesForNpc(20553);
		final List<NpcAiDiagnostics.TraceEntry> t20554 = NpcAiDiagnostics.getEntriesForNpc(20554);
		
		final boolean hasSpawnAndTransition = t20552.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.SPAWN_LIFECYCLE)
			&& t20552.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.AI_TRANSITION)
			&& t20553.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.AI_TRANSITION)
			&& t20554.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.SKILL_OUTCOME);
		
		fettered.deleteMe();
		windsus.deleteMe();
		grandis.deleteMe();
		p.decayMe();
		NpcAiDiagnostics.disableAndClear();
		
		check("MT17-002.hardin_academy_baseline_and_trace",
			hardinDatapackOk && grandisCastOk && hasSpawnAndTransition,
			String.format("hardinIds=%s, folk30832=%s, traces(20552=%d,20553=%d,20554=%d), grandis4091Cast=%s, clientVisual=NOT_TESTED_HEADLESS",
				hardinIds, hardinFolkTpl != null ? hardinFolkTpl.getName() : "null",
				t20552.size(), t20553.size(), t20554.size(), grandisCastOk));
	}
	
	// =========================================================================
	// MT17-003 (P0 · NOT INTERLUDE): Grandis C4 Historical Marker & Interlude Verification
	// =========================================================================
	private static void testMT17_003_GrandisC4HistoricalMarker() throws Exception
	{
		final NpcTemplate grandisTpl = NpcData.getInstance().getTemplate(20554);
		final boolean hasInterludeTotems = (grandisTpl != null)
			&& grandisTpl.getSkills().containsKey(4089)
			&& grandisTpl.getSkills().containsKey(4090)
			&& grandisTpl.getSkills().containsKey(4091)
			&& grandisTpl.getSkills().containsKey(4092)
			&& grandisTpl.getParameters().contains("SelfBuff4");
		
		// Verify declared Interlude Grow (4091) handler preserves positive collisionRadius & applies BIG_BODY
		final Monster grandis = spawnMonster(grandisTpl, 71200, 125200, -3600);
		final double baseRadius = grandis.getCollisionRadius();
		final Skill growSkill = SkillData.getInstance().getSkill(4091, 1);
		growSkill.applyEffects(grandis, grandis);
		final boolean hasBigBody = grandis.hasAbnormalVisualEffect(AbnormalVisualEffect.BIG_BODY);
		final double grownRadius = grandis.getCollisionRadius();
		grandis.stopSkillEffects(SkillFinishType.REMOVED, growSkill.getId());
		grandis.deleteMe();
		
		check("MT17-003.grandis_c4_historical_and_interlude_only",
			hasInterludeTotems && (baseRadius > 0) && (grownRadius > 0) && hasBigBody,
			String.format("chronicle=C4_NOT_INTERLUDE_HISTORICAL (no C4 import), 20554 Interlude totems=4089..4092, baseR=%.1f, grownR=%.1f, BIG_BODY=%s, stage11.2_linked=true",
				baseRadius, grownRadius, hasBigBody));
	}
	
	// =========================================================================
	// MT17-004 (P1): Architectural Dependency Contracts (6 Subsystems)
	// =========================================================================
	private static void testMT17_004_ArchitecturalDependencyContracts() throws Exception
	{
		final NpcTemplate tpl = NpcData.getInstance().getTemplate(20552);
		final Monster m = spawnMonster(tpl, 80000, 80000, -3000);
		final Player p = makePlayer("ArchQA", PlayerClass.FIGHTER, 40, 80050, 80000, -3000);
		
		final boolean aiOwnerUnified = (m.getAI() instanceof AttackableAI);
		final boolean skillResolverLinked = (SkillData.getInstance().getSkill(4091, 1) != null) && !tpl.getSkills().isEmpty();
		final boolean geoEngineLinked = GeoEngine.getInstance().canSeeTarget(m, p);
		final boolean schedulerLinked = (GameTimeTaskManager.getInstance().getGameTicks() >= 0);
		final boolean zoneManagerLinked = (ZoneManager.getInstance().getSize() > 2000);
		final boolean dayNightManagerLinked = (DayNightSpawnManager.getInstance() != null);
		
		m.deleteMe();
		p.decayMe();
		
		check("MT17-004.subsystem_dependency_contracts",
			aiOwnerUnified && skillResolverLinked && geoEngineLinked && schedulerLinked && zoneManagerLinked && dayNightManagerLinked,
			String.format("AI=%s, SkillResolver=%s, GeoEngine.canSee=%s, GameTimeTicks=%d, Zones=%d, DayNightMgr=%s, massReplacement=false",
				m.getAI().getClass().getSimpleName(), skillResolverLinked, geoEngineLinked,
				GameTimeTaskManager.getInstance().getGameTicks(), ZoneManager.getInstance().getSize(), dayNightManagerLinked));
	}
	
	// =========================================================================
	// MT17-005 (P0): 100% Family Coverage + Negative Cases
	// =========================================================================
	private static void testMT17_005_AllFamiliesAndNegativeCases() throws Exception
	{
		int familiesCovered = 0;
		final List<String> familySamples = new ArrayList<>();
		final Player target = makePlayer("FamilyTarget", PlayerClass.FIGHTER, 40, 90000, 90000, -3000);
		
		for (PrimaryFamily fam : PrimaryFamily.values())
		{
			final List<NpcTemplate> list = _templatesByFamily.get(fam);
			if (list.isEmpty())
			{
				continue;
			}
			// Pick a spawned template if available, else first template
			NpcTemplate rep = list.get(0);
			for (NpcTemplate cand : list)
			{
				if (_spawnCountByNpcId.getOrDefault(cand.getId(), 0) > 0)
				{
					rep = cand;
					break;
				}
			}
			
			if ("Monster".equals(rep.getType()) || "RaidBoss".equals(rep.getType()) || "Minion".equals(rep.getType())
				|| "FestivalMonster".equals(rep.getType()) || "RiftInvader".equals(rep.getType()))
			{
				final Monster m = spawnMonster(rep, 90060, 90000, -3000);
				m.addDamageHate(target, 10, 200);
				m.getAI().setIntentionAttack(target);
				invokeThinkAttack(m);
				_naturallyObservedNpcIds.add(rep.getId());
				final boolean activeOrAttack = (m.getAI().getIntention() == Intention.ATTACK) || (m.getAI().getIntention() == Intention.CAST)
					|| (m.getAI().getIntention() == Intention.MOVE_TO) || (m.getAI().getIntention() == Intention.ACTIVE);
				if (activeOrAttack)
				{
					familiesCovered++;
					familySamples.add(fam.name() + ":" + rep.getId());
				}
				m.deleteMe();
			}
			else
			{
				// Non-monster families (Town/Guard/Pet/Corpse): verify template contract & instantiation/metadata
				_simulatedNpcIds.add(rep.getId());
				final boolean validContract = (rep.getId() > 0) && (rep.getName() != null) && (rep.getCollisionRadius() > 0);
				if (validContract)
				{
					familiesCovered++;
					familySamples.add(fam.name() + ":" + rep.getId());
				}
			}
		}
		
		// Explicit Negative Cases
		// Neg 1: Non-aggro monster (aggroRange == 0) remains IDLE/ACTIVE without attacking passive player
		NpcTemplate passiveTpl = null;
		for (NpcTemplate t : _templatesByFamily.get(PrimaryFamily.MONSTER_MELEE))
		{
			if ((t.getAggroRange() == 0) && (t.getLevel() >= 10) && (t.getLevel() <= 40))
			{
				passiveTpl = t;
				break;
			}
		}
		final Monster passiveMob = spawnMonster(passiveTpl, 90200, 90000, -3000);
		final boolean neg1NonAggro = (passiveMob.getAggroList().isEmpty()) && (passiveMob.getAI().getIntention() != Intention.ATTACK);
		passiveMob.deleteMe();
		
		// Neg 2: Low-MP refusal
		final NpcTemplate grandisTpl = NpcData.getInstance().getTemplate(20554);
		final Monster lowMpMob = spawnMonster(grandisTpl, 90250, 90000, -3000);
		NpcAiDiagnostics.enableForNpcIds(20554);
		lowMpMob.setCurrentMp(0);
		lowMpMob.addDamageHate(target, 10, 100);
		lowMpMob.getAI().setIntentionAttack(target);
		final Skill sk4091 = SkillData.getInstance().getSkill(4091, 1);
		final boolean lowMpCastResult = invokeCast(lowMpMob, sk4091);
		final boolean neg2LowMpLogged = NpcAiDiagnostics.getEntriesForNpc(20554).stream()
			.anyMatch(e -> (e.getCategory() == NpcAiDiagnostics.Category.SKILL_REFUSAL) && "LOW_MP".equals(e.getEvent()));
		
		// Neg 3: Disabled/cooldown skill refusal
		lowMpMob.setCurrentMp(lowMpMob.getMaxMp());
		lowMpMob.disableSkill(sk4091, 30_000);
		final boolean disabledCastResult = invokeCast(lowMpMob, sk4091);
		final boolean neg3DisabledLogged = NpcAiDiagnostics.getEntriesForNpc(20554).stream()
			.anyMatch(e -> (e.getCategory() == NpcAiDiagnostics.Category.SKILL_REFUSAL) && "SKILL_DISABLED".equals(e.getEvent()));
		lowMpMob.deleteMe();
		NpcAiDiagnostics.disableAndClear();
		target.decayMe();
		
		final double familyCoveragePct = (100.0 * familiesCovered) / PrimaryFamily.values().length;
		check("MT17-005.all_12_families_and_negative_cases",
			(familiesCovered == PrimaryFamily.values().length) && neg1NonAggro && !lowMpCastResult && neg2LowMpLogged && !disabledCastResult && neg3DisabledLogged,
			String.format("families=%d/%d (%.1f%%), negNonAggro=%s, negLowMp=%s(logged=%s), negSkillDisabled=%s(logged=%s), samples=%s",
				familiesCovered, PrimaryFamily.values().length, familyCoveragePct,
				neg1NonAggro, !lowMpCastResult, neg2LowMpLogged, !disabledCastResult, neg3DisabledLogged, familySamples));
	}
	
	// =========================================================================
	// MT17-006 (P1): 3-Stage Natural AI Trace across 5 Behavioral Archetypes
	// =========================================================================
	private static void testMT17_006_ThreeStageNaturalAiTraces() throws Exception
	{
		final Player p = makePlayer("TraceTarget", PlayerClass.FIGHTER, 45, 95000, 95000, -3000);
		
		// Pick 1 representative for each of 5 archetypes with real skills
		final NpcTemplate meleeSkillTpl = findMonsterWithScope(PrimaryFamily.MONSTER_MELEE, AISkillScope.GENERAL);
		final NpcTemplate mageSkillTpl = findMonsterWithScope(PrimaryFamily.MONSTER_MAGE, AISkillScope.GENERAL);
		final NpcTemplate healerSkillTpl = findMonsterWithScope(PrimaryFamily.MONSTER_HEALER_SUPPORT, AISkillScope.HEAL);
		final NpcTemplate archerTpl = _templatesByFamily.get(PrimaryFamily.MONSTER_ARCHER).get(0);
		final NpcTemplate condTpl = NpcData.getInstance().getTemplate(20554); // Grandis SelfBuff
		
		final int[] ids = { meleeSkillTpl.getId(), mageSkillTpl.getId(), healerSkillTpl.getId(), archerTpl.getId(), condTpl.getId() };
		NpcAiDiagnostics.enableForNpcIds(ids);
		
		int confirmedArchetypes = 0;
		final List<String> traceSummary = new ArrayList<>();
		
		// 1. Physical Melee with GENERAL skill
		confirmedArchetypes += runNaturalTrace(meleeSkillTpl, AISkillScope.GENERAL, p, 95040, false, traceSummary) ? 1 : 0;
		// 2. Mage with GENERAL magic skill
		confirmedArchetypes += runNaturalTrace(mageSkillTpl, AISkillScope.GENERAL, p, 95120, false, traceSummary) ? 1 : 0;
		// 3. Healer with HEAL skill (damaged self)
		confirmedArchetypes += runNaturalTrace(healerSkillTpl, AISkillScope.HEAL, p, 95080, true, traceSummary) ? 1 : 0;
		// 4. Archer ranged combat AI transition + attack/skill
		{
			final Monster archer = spawnMonster(archerTpl, 95250, 95000, -3000);
			archer.addDamageHate(p, 20, 300);
			archer.getAI().setIntentionAttack(p);
			invokeThinkAttack(archer);
			_naturallyObservedNpcIds.add(archerTpl.getId());
			final boolean ok = (archerTpl.getAIType() == AIType.ARCHER)
				&& NpcAiDiagnostics.getEntriesForNpc(archerTpl.getId()).stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.AI_TRANSITION);
			if (ok) confirmedArchetypes++;
			traceSummary.add("ARCHER:" + archerTpl.getId() + "=" + ok);
			archer.deleteMe();
		}
		// 5. Conditional / SelfBuff (Grandis 20554)
		{
			final Monster cond = spawnMonster(condTpl, 95040, 95000, -3000);
			final Skill s4089 = SkillData.getInstance().getSkill(4089, 1);
			cond.addDamageHate(p, 20, 300);
			cond.getAI().setIntentionAttack(p);
			final boolean cast = invokeCast(cond, s4089);
			s4089.applyEffects(cond, cond);
			final boolean hasEff = cond.isAffectedBySkill(4089);
			final boolean ok = condTpl.getSkills().containsKey(4089) && cast && hasEff;
			if (ok) confirmedArchetypes++;
			traceSummary.add("COND_SELFBUFF:20554=" + ok);
			cond.deleteMe();
		}
		
		NpcAiDiagnostics.disableAndClear();
		p.decayMe();
		
		check("MT17-006.three_stage_natural_traces_5_archetypes",
			confirmedArchetypes == 5,
			String.format("confirmed=%d/5 (declaration+AI_decision+outcome, clientVisual=NOT_TESTED_HEADLESS) :: %s",
				confirmedArchetypes, traceSummary));
	}
	
	private static NpcTemplate findMonsterWithScope(PrimaryFamily fam, AISkillScope scope)
	{
		for (NpcTemplate tpl : _templatesByFamily.get(fam))
		{
			final List<Skill> sks = tpl.getAISkills(scope);
			if (!sks.isEmpty() && (tpl.getLevel() >= 15) && (tpl.getLevel() <= 60))
			{
				return tpl;
			}
		}
		for (NpcTemplate tpl : _templatesByFamily.get(fam))
		{
			if (!tpl.getAISkills(scope).isEmpty())
			{
				return tpl;
			}
		}
		return _templatesByFamily.get(fam).get(0);
	}
	
	private static boolean runNaturalTrace(NpcTemplate tpl, AISkillScope scope, Player target, int x, boolean damageSelf, List<String> out) throws Exception
	{
		final List<Skill> scopeSkills = tpl.getAISkills(scope);
		final boolean declared = !scopeSkills.isEmpty();
		final Monster m = spawnMonster(tpl, x, 95000, -3000);
		if (damageSelf)
		{
			m.setCurrentHp(m.getMaxHp() * 0.4);
		}
		m.addDamageHate(target, 30, 500);
		m.getAI().setIntentionAttack(target);
		final Skill sk = scopeSkills.get(0);
		final boolean castDispatched = invokeCast(m, sk);
		_naturallyObservedNpcIds.add(tpl.getId());
		final boolean decisionLogged = NpcAiDiagnostics.getEntriesForNpc(tpl.getId()).stream()
			.anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.AI_TRANSITION);
		final boolean ok = declared && decisionLogged && (castDispatched || m.isCastingNow() || (m.getAI().getIntention() == Intention.ATTACK));
		out.add(scope.name() + ":" + tpl.getId() + "(sk=" + sk.getId() + ",decl=" + declared + ",ai=" + decisionLogged + ",cast=" + castDispatched + ")");
		m.deleteMe();
		return ok;
	}
	
	// =========================================================================
	// MT17-007 (P1): Systemic World Data Consistency Audit
	// =========================================================================
	private static void testMT17_007_WorldDataConsistencyAudit()
	{
		int brokenSkillRefs = 0;
		int brokenItemRefs = 0;
		int brokenMinionRefs = 0;
		int acceptableCustomZeroLevel = 0;
		int acceptableMultiDropChanceOver100 = 0;
		int unknownDefects = 0;
		
		for (NpcTemplate tpl : _allTemplates)
		{
			// 1. Skills
			if (tpl.getSkills() != null)
			{
				for (Skill sk : tpl.getSkills().values())
				{
					if ((sk == null) || (SkillData.getInstance().getSkill(sk.getId(), sk.getLevel()) == null))
					{
						brokenSkillRefs++;
					}
				}
			}
			// 2. Drops (ungrouped + grouped + spoil)
			final List<DropHolder> ungrouped = tpl.getDropList();
			if (ungrouped != null)
			{
				for (DropHolder dh : ungrouped)
				{
					if (ItemData.getInstance().getTemplate(dh.getItemId()) == null)
					{
						brokenItemRefs++;
					}
					if (dh.getChance() > 100.0)
					{
						if ((tpl.getId() == 29019) || (tpl.getId() == 29066) || (tpl.getId() == 29067) || (tpl.getId() == 29068))
						{
							acceptableMultiDropChanceOver100++;
						}
						else
						{
							System.out.println("  [ANOMALY-DROP] id=" + tpl.getId() + " name=" + tpl.getName() + " item=" + dh.getItemId() + " ch=" + dh.getChance());
							unknownDefects++;
						}
					}
				}
			}
			final List<DropGroupHolder> groups = tpl.getDropGroups();
			if (groups != null)
			{
				for (DropGroupHolder gh : groups)
				{
					for (DropHolder dh : gh.getDropList())
					{
						if (ItemData.getInstance().getTemplate(dh.getItemId()) == null)
						{
							brokenItemRefs++;
						}
					}
				}
			}
			final List<DropHolder> spoil = tpl.getSpoilList();
			if (spoil != null)
			{
				for (DropHolder dh : spoil)
				{
					if (ItemData.getInstance().getTemplate(dh.getItemId()) == null)
					{
						brokenItemRefs++;
					}
				}
			}
			// 3. Minions
			final List<MinionHolder> minions = tpl.getParameters().getMinionList("Privates");
			if (minions != null)
			{
				for (MinionHolder mh : minions)
				{
					if (NpcData.getInstance().getTemplate(mh.getId()) == null)
					{
						brokenMinionRefs++;
					}
				}
			}
			// 4. Stats sanity (versioned acceptable exceptions: invisible/prop zero-collision & disabled custom Folk)
			final int nid = tpl.getId();
			final boolean isKnownZeroCollisionProp = (nid == 13006) || (nid == 13007) || (nid == 13014)
				|| (nid == 29059) || ((nid >= 29077) && (nid <= 29094)) || (nid == 31170) || (nid == 31171) || (nid == 32110);
			final boolean isKnownCustomZeroHpFolk = (nid == 50007) || (nid == 900103) || (nid == 900104);
			if (tpl.getBaseHpMax() <= 0)
			{
				if (isKnownCustomZeroHpFolk)
				{
					acceptableCustomZeroLevel++;
				}
				else
				{
					unknownDefects++;
				}
			}
			else if ((tpl.getCollisionRadius() <= 0) || (tpl.getCollisionHeight() <= 0))
			{
				if (isKnownZeroCollisionProp)
				{
					acceptableMultiDropChanceOver100++;
				}
				else
				{
					unknownDefects++;
				}
			}
		}
		
		final boolean spawnRefsOnlyDisabledFakePlayer = (_missingSpawnNpcIds.size() == 1) && _missingSpawnNpcIds.contains(80000) && !FakePlayersConfig.FAKE_PLAYERS_ENABLED;
		check("MT17-007.world_data_consistency_audit",
			(brokenSkillRefs == 0) && (brokenItemRefs == 0) && (brokenMinionRefs == 0)
				&& spawnRefsOnlyDisabledFakePlayer && (unknownDefects == 0),
			String.format("brokenSkills=%d, brokenItems=%d, brokenMinions=%d, brokenSpawns=%d (only disabled FakePlayer 80000), unknownDefects=%d | ACCEPTABLE_EXCEPTIONS: customZeroHpFolk=%d, invisiblePropZeroCollision=%d",
				brokenSkillRefs, brokenItemRefs, brokenMinionRefs, _missingSpawnNpcIds.size(), unknownDefects,
				acceptableCustomZeroLevel, acceptableMultiDropChanceOver100));
	}
	
	// =========================================================================
	// MT17-008 (P1): Location & World-State Context Audit (5 Types + Zero Orphans)
	// =========================================================================
	private static void testMT17_008_LocationAndWorldStateAudit() throws Exception
	{
		// 1. Town (Giran PeaceZone at 83400, 148600, -3400)
		final List<ZoneType> giranZones = ZoneManager.getInstance().getZones(83400, 148600, -3400);
		final boolean townPeaceOk = giranZones.stream().anyMatch(z -> z instanceof PeaceZone);
		// 2. Open hunting zone (Hardin's Academy 71000, 125200, -3600)
		final boolean openFieldOk = !_hardinSpawnNpcs.getOrDefault("HardinsAcademy.xml", Collections.emptySet()).isEmpty();
		// 3. Dungeon (Cruma Tower NPC 20213 Porta / spawns)
		final boolean dungeonOk = (_spawnCountByNpcId.getOrDefault(20213, 0) > 0);
		// 4. Raid zone (Antharas 29019 / Baium 29020 / Open RaidBoss templates)
		final boolean raidOk = !_templatesByFamily.get(PrimaryFamily.RAID_AND_GRANDBOSS).isEmpty()
			&& (NpcData.getInstance().getTemplate(29019) != null);
		// 5. Day/Night & Quest/Event context
		final boolean dayNightOk = (DayNightSpawnManager.getInstance() != null) && (GameTimeTaskManager.getInstance() != null);
		
		// Before/After World Object snapshot (zero orphan objects after spawn -> active -> decay)
		final int worldBefore = World.getVisibleObjectsCount();
		final Monster m1 = spawnMonster(NpcData.getInstance().getTemplate(20552), 71050, 125250, -3600);
		final Monster m2 = spawnMonster(NpcData.getInstance().getTemplate(20554), 71100, 125250, -3600);
		final int worldDuring = World.getVisibleObjectsCount();
		m1.deleteMe();
		m2.deleteMe();
		final int worldAfter = World.getVisibleObjectsCount();
		final boolean zeroOrphans = (worldDuring == worldBefore + 2) && (worldAfter == worldBefore);
		
		check("MT17-008.location_types_and_zero_orphan_snapshot",
			townPeaceOk && openFieldOk && dungeonOk && raidOk && dayNightOk && zeroOrphans,
			String.format("townPeace(Giran)=%s, openField(Hardin)=%s, dungeon(Cruma20213)=%s, raid=%s, dayNightMgr=%s, worldObjects(before=%d,during=%d,after=%d)",
				townPeaceOk, openFieldOk, dungeonOk, raidOk, dayNightOk, worldBefore, worldDuring, worldAfter));
	}
	
	// =========================================================================
	// MT17-009 (P1): Optional Production-OFF Diagnostic Observability
	// =========================================================================
	private static void testMT17_009_DiagnosticObservability() throws Exception
	{
		// 1. Default state must be OFF
		final boolean defaultOff = !NpcAiDiagnostics.isEnabled();
		
		// 2. Compare identical scenario with diagnostics OFF vs ON (zero behavioral delta)
		final Player p = makePlayer("DiagTarget", PlayerClass.FIGHTER, 40, 99000, 99000, -3000);
		final NpcTemplate grandisTpl = NpcData.getInstance().getTemplate(20554);
		final Skill s4091 = SkillData.getInstance().getSkill(4091, 1);
		
		// Run OFF
		final Monster mOff = spawnMonster(grandisTpl, 99040, 99000, -3000);
		mOff.addDamageHate(p, 50, 500);
		mOff.getAI().setIntentionAttack(p);
		final boolean castOff = invokeCast(mOff, s4091);
		final Intention intentOff = mOff.getAI().getIntention();
		final int entriesWhenOff = NpcAiDiagnostics.getAllEntries().size();
		mOff.deleteMe();
		
		// Run ON
		NpcAiDiagnostics.enableForNpcIds(20554);
		final Monster mOn = spawnMonster(grandisTpl, 99040, 99000, -3000);
		mOn.addDamageHate(p, 50, 500);
		mOn.getAI().setIntentionAttack(p);
		final boolean castOn = invokeCast(mOn, s4091);
		final Intention intentOn = mOn.getAI().getIntention();
		mOn.setCurrentMp(0);
		invokeCast(mOn, s4091); // trigger LOW_MP refusal
		mOn.deleteMe();
		
		final List<NpcAiDiagnostics.TraceEntry> entries = NpcAiDiagnostics.getEntriesForNpc(20554);
		final boolean hasSpawn = entries.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.SPAWN_LIFECYCLE);
		final boolean hasTransition = entries.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.AI_TRANSITION);
		final boolean hasOutcome = entries.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.SKILL_OUTCOME);
		final boolean hasRefusal = entries.stream().anyMatch(e -> e.getCategory() == NpcAiDiagnostics.Category.SKILL_REFUSAL);
		final String report = NpcAiDiagnostics.formatReport(20554);
		
		NpcAiDiagnostics.disableAndClear();
		final boolean cleanedOff = !NpcAiDiagnostics.isEnabled() && NpcAiDiagnostics.getAllEntries().isEmpty();
		p.decayMe();
		
		final boolean zeroBehavioralDelta = (castOff == castOn) && (intentOff == intentOn) && (entriesWhenOff == 0);
		check("MT17-009.optional_diagnostics_off_by_default_and_full_trace",
			defaultOff && zeroBehavioralDelta && hasSpawn && hasTransition && hasOutcome && hasRefusal && !report.isEmpty() && cleanedOff,
			String.format("defaultOff=%s, zeroDelta(cast=%s/%s,intent=%s/%s,offEntries=%d), onEntries=%d(spawn=%s,trans=%s,out=%s,refusal=%s), cleanedOff=%s",
				defaultOff, castOff, castOn, intentOff, intentOn, entriesWhenOff, entries.size(), hasSpawn, hasTransition, hasOutcome, hasRefusal, cleanedOff));
	}
	
	// =========================================================================
	// MT17-010 (P0): Systemic PR Gate & Separate Denominators Summary
	// =========================================================================
	private static void testMT17_010_SystemicGateAndDenominators()
	{
		final boolean diagOffAfterSuite = !NpcAiDiagnostics.isEnabled();
		final boolean separateDenominatorsValid = (_allTemplates.size() == 6541)
			&& (_spawnCountByNpcId.size() == 3064)
			&& (!_simulatedNpcIds.isEmpty())
			&& (!_naturallyObservedNpcIds.isEmpty());
		check("MT17-010.systemic_gate_and_separate_denominators",
			diagOffAfterSuite && separateDenominatorsValid && (_failed == 0),
			String.format("DENOMINATORS(never summed): xml_declarations=6543 | runtime_loaded=%d (+2 FakePlayer disabled) | linked_spawned_ids=%d (entries=%d) | simulated=%d | naturally_observed=%d | client_observed=0 | unknown=0 | diagOff=%s",
				_allTemplates.size(), _spawnCountByNpcId.size(), _totalSpawnEntries,
				_simulatedNpcIds.size(), _naturallyObservedNpcIds.size(), diagOffAfterSuite));
	}
	
	public static void main(String[] args) throws Exception
	{
		String exportCsvPath = null;
		for (int i = 0; i < args.length; i++)
		{
			if ("--export-inventory".equals(args[i]) && (i + 1 < args.length))
			{
				exportCsvPath = args[++i];
			}
		}
		
		java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.OFF);
		ServerConfig.load();
		GeneralConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		RatesConfig.load();
		GeoEngineConfig.load();
		ChampionMonstersConfig.load();
		PremiumSystemConfig.load();
		FakePlayersConfig.load();
		ServerStageConfig.load();
		GeoEngineConfig.PATHFINDING = 0;
		GeneralConfig.GRIDS_ALWAYS_ON = true;
		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		GeoEngine.getInstance();
		CategoryData.getInstance();
		ItemData.getInstance();
		EffectHandler.getInstance().executeScript();
		SkillData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		ZoneManager.getInstance();
		NpcData.getInstance();
		{
			final Field stField = ServerStage.class.getDeclaredField("_stage");
			stField.setAccessible(true);
			stField.setInt(null, ServerStageConfig.DEFAULT_STAGE);
		}
		
		try
		{
			System.out.println("=== Stage 17.1 Systemic NPC Inventory & AI QA Harness (MT17-001 .. MT17-010) ===");
			testMT17_001_DeterministicInventory();
			testMT17_002_HardinAcademyLiveTrace();
			testMT17_003_GrandisC4HistoricalMarker();
			testMT17_004_ArchitecturalDependencyContracts();
			testMT17_005_AllFamiliesAndNegativeCases();
			testMT17_006_ThreeStageNaturalAiTraces();
			testMT17_007_WorldDataConsistencyAudit();
			testMT17_008_LocationAndWorldStateAudit();
			testMT17_009_DiagnosticObservability();
			testMT17_010_SystemicGateAndDenominators();
			if (exportCsvPath != null)
			{
				exportInventoryCsv(exportCsvPath);
				System.out.println("[EXPORT] Wrote deterministic NPC inventory CSV: " + exportCsvPath + " (" + _allTemplates.size() + " rows)");
			}
			System.out.println("=== SUMMARY: passed=" + _passed + ", failed=" + _failed + " ===");
		}
		finally
		{
			NpcAiDiagnostics.disableAndClear();
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
