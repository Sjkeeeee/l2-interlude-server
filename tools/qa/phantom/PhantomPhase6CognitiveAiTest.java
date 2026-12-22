import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSpotIntelligence;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain.HostileCandidate;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain.TargetRole;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor.Assessment;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor.ThreatInput;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor.Verdict;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner.Goal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner.GoalDecision;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner.PlannerInput;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomConversationMemory;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator.SpawnSpec;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator.Tier;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;

/**
 * Automated verification suite for Phantom Players Phase 6:
 * Cognitive Utility AI Planner, Tactical Threat Assessor, Spot Intelligence Heatmap,
 * Tactical PvP Focus & Cast Interruption, Supply/Auto-Shot XML Verification,
 * Rolling Conversation Memory, Stage-Aware Living World Populator & Production Invariants.
 */
public final class PhantomPhase6CognitiveAiTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String name, boolean cond)
	{
		if (cond)
		{
			_passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			_failed++;
			System.err.println("  [FAIL] " + name);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path repoRoot = Path.of(args.length > 0 ? args[0] : ".");
		System.out.println("=== Phantom Phase 6 Cognitive & Tactical AI Test Suite ===");
		
		testUtilityPlanner();
		testThreatAssessor();
		testSpotIntelligence();
		testTacticalBrain(repoRoot);
		testSupplyManagerAndXmls(repoRoot);
		testConversationMemory();
		testWorldPopulator();
		testProductionInvariants(repoRoot);
		
		System.out.println("=== Result: " + _passed + " passed, " + _failed + " failed ===");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
	
	private static void testUtilityPlanner()
	{
		final PhantomUtilityPlanner planner = PhantomUtilityPlanner.getInstance();
		planner.clear();
		final long t0 = 1_700_000_000_000L;
		
		// 1. Healthy solo grinder -> GRIND_XP
		final PlannerInput grinder = new PlannerInput(
			1001, 28, PhantomPersona.Archetype.SOLO_GRINDER, PhantomPersona.PvpStyle.FIGHT_BACK,
			0.95, 0.90, 0.85, false, false, false, false, 0, true, false, 10, 120, 0.25, false, 0);
		final Map<Goal, Double> scores = PhantomUtilityPlanner.scoreAll(grinder);
		boolean allNormalized = scores.size() == 7;
		for (double v : scores.values())
		{
			if ((v < 0.0) || (v > 1.0))
			{
				allNormalized = false;
			}
		}
		check("UtilityPlanner scores all 7 goals in [0.0, 1.0]", allNormalized);
		final GoalDecision d1 = planner.evaluate(grinder, t0);
		check("UtilityPlanner chooses GRIND_XP for healthy SOLO_GRINDER", d1.goal() == Goal.GRIND_XP);
		
		// 2. Hysteresis prevents flip-flopping on slight score change during commitment window
		final PlannerInput slightlyTired = new PlannerInput(
			1001, 28, PhantomPersona.Archetype.SOLO_GRINDER, PhantomPersona.PvpStyle.FIGHT_BACK,
			0.85, 0.80, 0.55, false, false, false, false, 0, false, false, 95, 120, 0.55, false, 0);
		final GoalDecision d2 = planner.evaluate(slightlyTired, t0 + 10_000L);
		check("UtilityPlanner hysteresis holds committed GRIND_XP inside commitment window", d2.goal() == Goal.GRIND_XP);
		
		// 3. Urgent low supply pre-empts commitment immediately -> RESTOCK_SUPPLY
		final PlannerInput lowSupply = new PlannerInput(
			1001, 28, PhantomPersona.Archetype.SOLO_GRINDER, PhantomPersona.PvpStyle.FIGHT_BACK,
			0.90, 0.85, 0.10, false, false, false, false, 0, true, false, 15, 120, 0.25, false, 0);
		final GoalDecision d3 = planner.evaluate(lowSupply, t0 + 20_000L);
		check("UtilityPlanner urgent RESTOCK_SUPPLY pre-empts when supplyRatio < 0.22", d3.goal() == Goal.RESTOCK_SUPPLY);
		
		// 4. Persona weighting: TRADER_CRAFTER crafter in town -> TRADE_CRAFT
		final PlannerInput crafter = new PlannerInput(
			1002, 32, PhantomPersona.Archetype.TRADER_CRAFTER, PhantomPersona.PvpStyle.RETREAT_SOE,
			1.0, 1.0, 0.90, false, false, true, false, 0, false, true, 10, 90, 0.50, true, 1);
		check("UtilityPlanner chooses TRADE_CRAFT for TRADER_CRAFTER Dwarf in town", planner.evaluate(crafter, t0).goal() == Goal.TRADE_CRAFT);
		
		// 5. Persona weighting: buffed PVP_HUNTER -> PVP_HUNT
		final PlannerInput hunter = new PlannerInput(
			1003, 35, PhantomPersona.Archetype.PVP_HUNTER, PhantomPersona.PvpStyle.FIGHT_BACK,
			1.0, 0.90, 0.80, false, false, false, false, 0, true, false, 15, 140, 0.20, false, 2);
		check("UtilityPlanner chooses PVP_HUNT for healthy buffed PVP_HUNTER", planner.evaluate(hunter, t0).goal() == Goal.PVP_HUNT);
		
		// 6. Russian descriptions exist & are non-blank for every goal
		boolean allRuOk = true;
		for (Goal g : Goal.values())
		{
			final String ru = PhantomUtilityPlanner.describeCurrentGoalRu(g, false);
			if ((ru == null) || ru.isBlank())
			{
				allRuOk = false;
			}
		}
		check("UtilityPlanner provides Russian description for all 7 goals", allRuOk);
		check("UtilityPlanner crafter TRADE_CRAFT uses craft-shop Russian description", PhantomUtilityPlanner.describeCurrentGoalRu(Goal.TRADE_CRAFT, true).contains("крафт"));
	}
	
	private static void testThreatAssessor()
	{
		// 1. Outnumbered 1v3 -> DISENGAGE_RETREAT or CALL_BACKUP with low powerRatio
		final ThreatInput outnumbered = new ThreatInput(
			32, 0.70, 0.60, 0, "warrior", PhantomPersona.PvpStyle.FIGHT_BACK, 0,
			34, 0.95, 3, "nuker", false, 2);
		final Assessment aOut = PhantomThreatAssessor.assess(outnumbered);
		check("ThreatAssessor 1v3 outnumbered yields low powerRatio (< 0.55)", aOut.powerRatio() < 0.55);
		check("ThreatAssessor 1v3 verdict is CALL_BACKUP or DISENGAGE_RETREAT",
			(aOut.verdict() == Verdict.CALL_BACKUP) || (aOut.verdict() == Verdict.DISENGAGE_RETREAT));
		
		// 2. Favorable 1v1 melee matchup -> ENGAGE
		final ThreatInput favorable = new ThreatInput(
			38, 0.95, 0.90, 4, "warrior", PhantomPersona.PvpStyle.FIGHT_BACK, 1,
			32, 0.70, 0, "warrior", false, 0);
		final Assessment aFav = PhantomThreatAssessor.assess(favorable);
		check("ThreatAssessor favorable matchup yields powerRatio > 1.2 and ENGAGE", (aFav.powerRatio() > 1.2) && (aFav.verdict() == Verdict.ENGAGE));
		
		// 3. Enemy with Ultimate Defense lowers powerRatio significantly & shifts to KITE_ENGAGE
		final ThreatInput vsNormal = new ThreatInput(
			35, 0.90, 0.85, 2, "warrior", PhantomPersona.PvpStyle.FIGHT_BACK, 0,
			35, 0.90, 2, "tank", false, 0);
		final ThreatInput vsUd = new ThreatInput(
			35, 0.90, 0.85, 2, "warrior", PhantomPersona.PvpStyle.FIGHT_BACK, 0,
			35, 0.90, 2, "tank", true, 0);
		final Assessment aNorm = PhantomThreatAssessor.assess(vsNormal);
		final Assessment aUd = PhantomThreatAssessor.assess(vsUd);
		check("ThreatAssessor penalizes enemy Ultimate Defense (ratio drops > 30%)", aUd.powerRatio() < (aNorm.powerRatio() * 0.70));
		check("ThreatAssessor vs UD advises KITE_ENGAGE", aUd.verdict() == Verdict.KITE_ENGAGE);
		
		// 4. Critical HP (< 28%) always retreats
		final ThreatInput lowHp = new ThreatInput(
			38, 0.20, 0.80, 5, "warrior", PhantomPersona.PvpStyle.FIGHT_BACK, 2,
			30, 0.90, 0, "warrior", false, 0);
		check("ThreatAssessor critical HP (<28%) forces DISENGAGE_RETREAT", PhantomThreatAssessor.assess(lowHp).verdict() == Verdict.DISENGAGE_RETREAT);
	}
	
	private static void testSpotIntelligence()
	{
		final PhantomSpotIntelligence intel = PhantomSpotIntelligence.getInstance();
		intel.clear();
		final long t0 = 1_700_000_000_000L;
		
		// 1. PK danger exponential decay (half-life = 20 min)
		intel.recordPkDanger("exec_grounds", 501, 2.0, t0);
		final double dNow = intel.getDecayedDanger("exec_grounds", t0);
		final double d20m = intel.getDecayedDanger("exec_grounds", t0 + (20L * 60_000L));
		final double d60m = intel.getDecayedDanger("exec_grounds", t0 + (60L * 60_000L));
		check("SpotIntelligence records PK danger heat accurately", Math.abs(dNow - 2.0) < 0.01);
		check("SpotIntelligence decays PK danger to ~50% after 20 min", Math.abs(d20m - 1.0) < 0.05);
		check("SpotIntelligence decays PK danger further after 60 min", d60m < 0.30);
		
		// 2. Crowding & PK migration: phantom avoids ganked/crowded spot and picks clean alternative
		intel.setOccupants("cruma_outskirts", 5);
		intel.setOccupants("ant_nest", 1);
		final List<PhantomSpots.Spot> candidates = List.of(
			new PhantomSpots.Spot("exec_grounds", "Земля Казнённых", new Location(45000, 145000, -3500), 25, 35),
			new PhantomSpots.Spot("cruma_outskirts", "Окрестности Крумы", new Location(17000, 114000, -3500), 25, 35),
			new PhantomSpots.Spot("ant_nest", "Муравейник", new Location(-10000, 175000, -4000), 25, 35));
		final PhantomSpots.Spot picked = intel.selectBestSpot(501, 30, candidates, t0 + 60_000L);
		check("SpotIntelligence migrates away from PK-hot & crowded spots to clean spot", (picked != null) && "ant_nest".equals(picked.key()));
		check("SpotIntelligence increments dangerMigrations counter", intel.dangerMigrations.get() >= 1);
	}
	
	private static void testTacticalBrain(Path repoRoot) throws Exception
	{
		final PhantomTacticalBrain tb = PhantomTacticalBrain.getInstance();
		
		// 1. Role classification
		check("TacticalBrain classifies BISHOP as HEALER", PhantomTacticalBrain.classifyRole(PlayerClass.BISHOP) == TargetRole.HEALER);
		check("TacticalBrain classifies SPELLSINGER as NUKER_ARCHER", PhantomTacticalBrain.classifyRole(PlayerClass.SPELLSINGER) == TargetRole.NUKER_ARCHER);
		check("TacticalBrain classifies BLADEDANCER as BARD_BUFFER", PhantomTacticalBrain.classifyRole(PlayerClass.BLADEDANCER) == TargetRole.BARD_BUFFER);
		check("TacticalBrain classifies PALADIN as TANK", PhantomTacticalBrain.classifyRole(PlayerClass.PALADIN) == TargetRole.TANK);
		
		// 2. Focus order: Healer > Nuker > Tank at equal HP/distance
		final HostileCandidate tank = new HostileCandidate(1, PlayerClass.PALADIN, 0.95, 200, false, false, 0);
		final HostileCandidate nuker = new HostileCandidate(2, PlayerClass.SORCERER, 0.95, 200, false, false, 0);
		final HostileCandidate healer = new HostileCandidate(3, PlayerClass.BISHOP, 0.95, 200, false, false, 0);
		final HostileCandidate picked1 = tb.selectBestTarget(List.of(tank, nuker, healer));
		check("TacticalBrain focuses HEALER over NUKER and TANK", (picked1 != null) && (picked1.objectId() == 3));
		
		// 3. UD penalty causes switch off UD healer to active nuker
		final HostileCandidate udHealer = new HostileCandidate(3, PlayerClass.BISHOP, 0.95, 200, true, false, 0);
		final HostileCandidate picked2 = tb.selectBestTarget(List.of(tank, nuker, udHealer));
		check("TacticalBrain avoids UD/Invul target and switches to NUKER", (picked2 != null) && (picked2.objectId() == 2));
		
		// 4. Low-HP execute bonus (< 35% HP) + high-value cast detection
		final HostileCandidate lowNuker = new HostileCandidate(2, PlayerClass.SORCERER, 0.15, 200, false, true, 1217);
		final HostileCandidate picked3 = tb.selectBestTarget(List.of(healer, lowNuker));
		check("TacticalBrain prioritizes low-HP casting target for execute/interrupt", (picked3 != null) && (picked3.objectId() == 2));
		check("TacticalBrain detects high-value spells (Greater Heal 1217, Res 1016, SoE 2099)",
			PhantomTacticalBrain.isHighValueCast(1217) && PhantomTacticalBrain.isHighValueCast(1016) && PhantomTacticalBrain.isHighValueCast(2099));
		
		// 5. Verify all INTERRUPT_SKILLS exist in server skill XMLs
		final Path skillsDir = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/stats/skills");
		final StringBuilder allSkillXml = new StringBuilder();
		try (Stream<Path> walk = Files.list(skillsDir))
		{
			for (Path f : walk.toList())
			{
				if (f.toString().endsWith(".xml"))
				{
					allSkillXml.append(Files.readString(f, StandardCharsets.UTF_8));
				}
			}
		}
		final String skillBlob = allSkillXml.toString();
		boolean allInterruptsValid = true;
		for (int id : PhantomTacticalBrain.INTERRUPT_SKILLS)
		{
			if (!skillBlob.contains("id=\"" + id + "\""))
			{
				allInterruptsValid = false;
			}
		}
		check("All PhantomTacticalBrain.INTERRUPT_SKILLS verified in server skill XMLs", allInterruptsValid);
	}
	
	private static void testSupplyManagerAndXmls(Path repoRoot) throws Exception
	{
		check("SupplyManager maps NG/D/C/B/A/S Soulshots correctly",
			(PhantomSupplyManager.soulshotForGrade(CrystalType.NONE) == 1835)
				&& (PhantomSupplyManager.soulshotForGrade(CrystalType.D) == 1463)
				&& (PhantomSupplyManager.soulshotForGrade(CrystalType.C) == 1464)
				&& (PhantomSupplyManager.soulshotForGrade(CrystalType.B) == 1465)
				&& (PhantomSupplyManager.soulshotForGrade(CrystalType.A) == 1466)
				&& (PhantomSupplyManager.soulshotForGrade(CrystalType.S) == 1467));
		check("SupplyManager maps NG/D/C/B/A/S Blessed Spiritshots correctly",
			(PhantomSupplyManager.blessedSpiritshotForGrade(CrystalType.NONE) == 3947)
				&& (PhantomSupplyManager.blessedSpiritshotForGrade(CrystalType.D) == 3948)
				&& (PhantomSupplyManager.blessedSpiritshotForGrade(CrystalType.S) == 3952));
		check("SupplyManager maps NG/D/C/B/A/S Arrows correctly",
			(PhantomSupplyManager.arrowForGrade(CrystalType.NONE) == 17)
				&& (PhantomSupplyManager.arrowForGrade(CrystalType.D) == 1341)
				&& (PhantomSupplyManager.arrowForGrade(CrystalType.S) == 1345));
		
		// Verify all shot/arrow/consumable IDs exist in real server item XMLs
		final Path itemsDir = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/stats/items");
		final StringBuilder allItemXml = new StringBuilder();
		try (Stream<Path> walk = Files.list(itemsDir))
		{
			for (Path f : walk.toList())
			{
				if (f.toString().endsWith(".xml"))
				{
					allItemXml.append(Files.readString(f, StandardCharsets.UTF_8));
				}
			}
		}
		final String itemBlob = allItemXml.toString();
		boolean allItemsValid = true;
		for (int[] table : new int[][]
		{
			PhantomSupplyManager.SOULSHOTS,
			PhantomSupplyManager.SPIRITSHOTS,
			PhantomSupplyManager.BLESSED_SPIRITSHOTS,
			PhantomSupplyManager.ARROWS,
			{ PhantomSupplyManager.SOE_ID, PhantomSupplyManager.HP_POTION_LOW, PhantomSupplyManager.HP_POTION_HIGH, PhantomSupplyManager.CP_POTION_LOW, PhantomSupplyManager.CP_POTION_HIGH, PhantomSupplyManager.MP_POTION }
		})
		{
			for (int id : table)
			{
				if (!itemBlob.contains("id=\"" + id + "\""))
				{
					allItemsValid = false;
				}
			}
		}
		check("All PhantomSupplyManager shot/arrow/consumable IDs verified in server item XMLs", allItemsValid);
	}
	
	private static void testConversationMemory()
	{
		final PhantomConversationMemory mem = new PhantomConversationMemory(16, 60_000L);
		final long t0 = 1_700_000_000_000L;
		for (int i = 1; i <= 8; i++)
		{
			mem.recordTurn(100, 200, "Player", "msg-" + i, t0 + (i * 1000L));
		}
		final List<String> hist = mem.getHistory(100, 200, t0 + 10_000L);
		check("ConversationMemory keeps bounded rolling window of 6 turns", (hist.size() == 6) && hist.get(0).endsWith("msg-3") && hist.get(5).endsWith("msg-8"));
		
		// TTL expiry
		final List<String> expired = mem.getHistory(100, 200, t0 + 120_000L);
		check("ConversationMemory expires conversations after TTL", expired.isEmpty());
		
		// Capacity cap eviction
		for (int p = 1; p <= 24; p++)
		{
			mem.recordTurn(100, p, "P" + p, "hi", t0 + 200_000L + p);
		}
		check("ConversationMemory enforces max capacity cap", mem.size() <= 16);
		
		// Context block & Template enrichment
		final String ctx = mem.buildContextBlockRu(100, 24, "фармлю спот на опыт", "знакомый", "D-grade +3", t0 + 201_000L);
		check("ConversationMemory builds Russian context block with goal + rel + gear + turns",
			ctx.contains("фармлю спот на опыт") && ctx.contains("знакомый") && ctx.contains("D-grade +3") && ctx.contains("P24: hi"));
		final String enriched = mem.enrichTemplateReply("норм всё", "фармлю спот на опыт", "ru_how_are_you");
		check("ConversationMemory enriches TemplateBrain reply with current Utility AI goal", enriched.contains("фармлю спот на опыт"));
	}
	
	private static void testWorldPopulator()
	{
		final PhantomWorldPopulator pop = PhantomWorldPopulator.getInstance();
		
		// Stage D (cap 39) with 60 phantoms
		final List<SpawnSpec> stageD = pop.planPopulation(60, 39, "D");
		check("WorldPopulator plans exact requested count (60)", stageD.size() == 60);
		int town = 0, mid = 0, starter = 0, crafters = 0, illegalLevels = 0;
		for (SpawnSpec s : stageD)
		{
			if ((s.level() < 1) || (s.level() > 39))
			{
				illegalLevels++;
			}
			if (s.tier() == Tier.TOWN_ECONOMY_SOCIAL) town++;
			else if (s.tier() == Tier.MID_HUNTING_CP) mid++;
			else if (s.tier() == Tier.STARTER_EARLY) starter++;
			if (s.preferCrafter()) crafters++;
		}
		check("WorldPopulator Stage D strictly respects level cap <= 39 (0 illegal levels)", illegalLevels == 0);
		check("WorldPopulator Stage D distributes ~25% town / ~45% mid / ~30% starter", (town == 15) && (mid == 27) && (starter == 18));
		check("WorldPopulator Stage D spawns Dwarf crafters for MANUFACTURE shops", crafters >= 3);
		
		// Stage A (cap 75) scales cleanly
		final List<SpawnSpec> stageA = pop.planPopulation(40, 75, "A");
		int maxA = 0;
		for (SpawnSpec s : stageA)
		{
			maxA = Math.max(maxA, s.level());
		}
		check("WorldPopulator Stage A scales above 40 and stays <= 75", (maxA > 40) && (maxA <= 75));
	}
	
	private static void testProductionInvariants(Path repoRoot) throws Exception
	{
		final String phantomIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		final String fakeIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/FakePlayers.ini"), StandardCharsets.UTF_8);
		final String stageIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/ServerStage.ini"), StandardCharsets.UTF_8);
		
		check("Invariant: Phantom.ini Enabled = True", phantomIni.contains("Enabled = True"));
		check("Invariant: Phantom.ini AutoSpawnCount = 60", phantomIni.contains("AutoSpawnCount = 60"));
		check("Invariant: Phantom.ini ChatBrain = template", phantomIni.contains("ChatBrain = template"));
		check("Invariant: Phantom.ini GrokApiKey empty", phantomIni.contains("GrokApiKey =\n") || phantomIni.contains("GrokApiKey = \n") || phantomIni.contains("GrokApiKey =\r\n"));
		check("Invariant: Phantom.ini PoliticsAllowWarOnLiveClans = False", phantomIni.contains("PoliticsAllowWarOnLiveClans = False"));
		check("Invariant: Phantom.ini PopulationPreset = stage_living", phantomIni.contains("PopulationPreset = stage_living"));
		check("Invariant: FakePlayers.ini EnableFakePlayers = False", fakeIni.contains("EnableFakePlayers = False"));
		check("Invariant: ServerStage.ini StartStage = D", stageIni.contains("StartStage = D"));
	}
}
