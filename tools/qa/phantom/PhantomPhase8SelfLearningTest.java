import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomInspector;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSpotIntelligence;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomEpicTactics;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;

/**
 * Standalone verification suite for Phase 8:
 * Self-Learning Adaptive AI (Q-learning, death-mistake adaptation, UCB1 spot bandit,
 * market margin learning, nav avoidance), Persistence v2 (with v1 backward compatibility),
 * Full Interlude D-S World Atlas, 7 Epic Boss Tactics, GM Learning Dashboard & Production Invariants.
 */
public final class PhantomPhase8SelfLearningTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("  PASS: " + name);
		}
		else
		{
			failed++;
			System.out.println("  FAIL: " + name + " -> " + detail);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phase 8 Self-Learning AI, D-S Atlas & 7 Epic Bosses Test ===");
		PhantomConfig.LEARNING_ENABLED = true;
		PhantomConfig.LEARNING_RATE = 0.15;
		PhantomConfig.LEARNING_EXPLORE_C = 1.2;
		
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		le.clear();
		
		// 1. Q-Learning combat rule priority adaptation
		for (int i = 0; i < 12; i++)
		{
			le.recordSkillOutcome("ARCHER", "double_shot", "PVP", 0.90);
			le.recordSkillOutcome("ARCHER", "weak_drain", "PVP", -0.85);
		}
		final int goodBonus = le.getRulePriorityBonus("ARCHER", "double_shot", "PVP");
		final int badBonus = le.getRulePriorityBonus("ARCHER", "weak_drain", "PVP");
		check("Q-Learning: positive reward raises rule priority (> +10)", goodBonus > 10 && goodBonus <= 25, "got " + goodBonus);
		check("Q-Learning: negative reward lowers rule priority (< -10)", badBonus < -10 && badBonus >= -25, "got " + badBonus);
		check("Q-Learning: unseen rule has 0 priority bonus", le.getRulePriorityBonus("ARCHER", "never_seen", "PVP") == 0, "got non-zero");
		check("Q-Learning: Q-value bounded in [-1, 1]", le.getQValue("ARCHER", "double_shot", "PVP") <= 1.0 && le.getQValue("ARCHER", "weak_drain", "PVP") >= -1.0, "out of bounds");
		
		// 2. Adaptive survival threshold learning (death mistake correction + victory relaxation)
		final var profBefore = le.getSurvivalProfile("DAGGER");
		final double heal0 = profBefore.healThresholdPct();
		final double def0 = profBefore.defensiveCdThresholdPct();
		final double ret0 = profBefore.retreatThresholdPct();
		final double agg0 = profBefore.aggressionBias();
		for (int i = 0; i < 5; i++)
		{
			le.recordDeathMistake("DAGGER", true, 38.0);
		}
		check("Survival: deaths raise healThresholdPct", profBefore.healThresholdPct() > heal0 && profBefore.healThresholdPct() <= 72.0, "got " + profBefore.healThresholdPct());
		check("Survival: unused defensive CD raises defCdThresholdPct", profBefore.defensiveCdThresholdPct() > def0 && profBefore.defensiveCdThresholdPct() <= 62.0, "got " + profBefore.defensiveCdThresholdPct());
		check("Survival: deaths raise retreatThresholdPct", profBefore.retreatThresholdPct() > ret0 && profBefore.retreatThresholdPct() <= 40.0, "got " + profBefore.retreatThresholdPct());
		check("Survival: deaths lower aggressionBias", profBefore.aggressionBias() < agg0 && profBefore.aggressionBias() >= -0.25, "got " + profBefore.aggressionBias());
		
		// Verify PhantomThreatAssessor consumes learned retreat threshold
		final var threatAfterDeaths = PhantomThreatAssessor.assess(new PhantomThreatAssessor.ThreatInput(
			40, 0.31, 0.90, 0, "DAGGER", PhantomPersona.PvpStyle.FIGHT_BACK, 0, 40, 0.90, 0, "FIGHTER", false, 0));
		check("ThreatAssessor: learned higher retreat threshold triggers DISENGAGE at 31% HP",
			threatAfterDeaths.verdict() == PhantomThreatAssessor.Verdict.DISENGAGE_RETREAT,
			"got " + threatAfterDeaths);
		
		final double healAfterDeaths = profBefore.healThresholdPct();
		for (int i = 0; i < 6; i++)
		{
			le.recordCombatVictory("DAGGER", true);
		}
		check("Survival: clean victories gently relax heal threshold", profBefore.healThresholdPct() < healAfterDeaths, "got " + profBefore.healThresholdPct());
		
		// 3. UCB1 Spot Bandit Learning
		for (int i = 0; i < 8; i++)
		{
			le.recordSpotOutcome("NUKER", 30, "dion_execution_grounds", 1800.0, 2600.0, false);
			le.recordSpotOutcome("NUKER", 30, "gludio_ant_nest", 400.0, 500.0, true);
		}
		final long totalNuker30 = le.getTotalArchetypeVisits("NUKER", 30);
		final double safeScore = le.computeSpotUcbScore("NUKER", 30, "dion_execution_grounds", totalNuker30);
		final double lethalScore = le.computeSpotUcbScore("NUKER", 30, "gludio_ant_nest", totalNuker30);
		final double untriedScore = le.computeSpotUcbScore("NUKER", 30, "dion_cruma_marsh", totalNuker30);
		check("UCB1: high-yield safe spot outranks lethal low-yield spot", safeScore > lethalScore + 0.8, "safe=" + safeScore + " lethal=" + lethalScore);
		check("UCB1: untried spot receives optimistic exploration bonus", untriedScore > 1.5, "untried=" + untriedScore);
		
		// 4. Market Margin Learning
		for (int i = 0; i < 6; i++)
		{
			le.recordStoreOutcome(1463, true); // SSD sells fast -> raise margin
			le.recordStoreOutcome(1866, false); // slow item -> lower margin
		}
		check("Market: quick sales raise margin bias (<= +0.12)", le.getLearnedMarginBias(1463) > 0.05 && le.getLearnedMarginBias(1463) <= 0.12, "got " + le.getLearnedMarginBias(1463));
		check("Market: slow listings lower margin bias (>= -0.12)", le.getLearnedMarginBias(1866) < -0.05 && le.getLearnedMarginBias(1866) >= -0.12, "got " + le.getLearnedMarginBias(1866));
		final int sellFast = PhantomMarketPricing.getInstance().computeSellPrice(1463, 1000, null);
		check("Market: computeSellPrice returns sane positive rounded value", sellFast > 500 && sellFast < 2000, "got " + sellFast);
		
		// 5. Navigation Mistake Memory (Avoidance Zones & Decay)
		final long tNow = 1_700_000_000_000L;
		le.recordNavigationMistake(82500, 148500, -3460, tNow);
		le.recordNavigationMistake(82530, 148520, -3460, tNow + 1000L); // merges into same zone
		check("NavAvoid: detects coordinate inside avoidance zone", le.isNearAvoidanceZone(82560, 148540, -3460, tNow + 2000L), "expected true");
		check("NavAvoid: distant coordinate not blocked", !le.isNearAvoidanceZone(84000, 148540, -3460, tNow + 2000L), "expected false");
		check("NavAvoid: nearby failures merge into 1 zone", le.avoidanceZoneCount() == 1, "got " + le.avoidanceZoneCount());
		check("NavAvoid: expired zone decays after TTL", !le.isNearAvoidanceZone(82560, 148540, -3460, tNow + PhantomLearningEngine.AVOIDANCE_TTL_MS + 5000L), "expected decayed");
		final int pruned = le.pruneExpiredAvoidanceZones(tNow + PhantomLearningEngine.AVOIDANCE_TTL_MS + 5000L);
		check("NavAvoid: pruneExpiredAvoidanceZones removes stale zone", pruned == 1 && le.avoidanceZoneCount() == 0, "pruned=" + pruned);
		// Re-add one fresh zone for persistence test
		le.recordNavigationMistake(82500, 148500, -3460, System.currentTimeMillis());
		
		// 6. Persistence v2 Round-Trip + v1 Backward Compatibility
		final PhantomRelationshipMemory rel = PhantomRelationshipMemory.getInstance();
		final PhantomPoliticsEngine pol = PhantomPoliticsEngine.getInstance();
		rel.clear();
		pol.clear();
		rel.recordBuff(1001, 2002);
		pol.restoreRivalry(10, 20, 45, false, 0L, 0L, System.currentTimeMillis());
		
		final Path tmpDir = Files.createTempDirectory("phantom-p8-persist");
		final Path v2File = tmpDir.resolve("phantom_memory_v2.json");
		final PhantomMemoryPersistence persist = PhantomMemoryPersistence.getInstance();
		persist.clear();
		final boolean saved = persist.save(v2File);
		check("Persist v2: atomic save succeeds", saved && Files.exists(v2File), "saved=" + saved);
		final String v2Json = Files.readString(v2File, StandardCharsets.UTF_8);
		check("Persist v2+: writes current schema version and learning section", v2Json.contains("\"version\": " + PhantomMemoryPersistence.SCHEMA_VERSION) && v2Json.contains("\"learning\""), "missing schema/learning fields");
		
		// Clear everything and reload from v2
		final long origEpisodes = le.totalEpisodes.get();
		final double origQ = le.getQValue("ARCHER", "double_shot", "PVP");
		final double origHeal = le.getSurvivalProfile("DAGGER").healThresholdPct();
		rel.clear();
		pol.clear();
		le.clear();
		final var resV2 = persist.load(v2File);
		check("Persist v2: reload valid with rel & riv", resV2.valid() && resV2.relationshipsLoaded() == 1 && resV2.rivalriesLoaded() == 1, "res=" + resV2);
		check("Persist v2+: schema version >= 2 & learning entries restored", persist.getLastLoadedSchemaVersion() >= 2 && persist.getLastLoadedLearningEntries() >= 6, "ver=" + persist.getLastLoadedSchemaVersion() + " entries=" + persist.getLastLoadedLearningEntries());
		check("Persist v2: Q-value restored accurately", Math.abs(le.getQValue("ARCHER", "double_shot", "PVP") - origQ) < 0.002, "got " + le.getQValue("ARCHER", "double_shot", "PVP"));
		check("Persist v2: survival profile restored accurately", Math.abs(le.getSurvivalProfile("DAGGER").healThresholdPct() - origHeal) < 0.05, "got " + le.getSurvivalProfile("DAGGER").healThresholdPct());
		check("Persist v2: totalEpisodes & nav avoidance restored", le.totalEpisodes.get() == origEpisodes && le.avoidanceZoneCount() == 1, "ep=" + le.totalEpisodes.get() + " nav=" + le.avoidanceZoneCount());
		
		// Backward compatibility: load a schema v1 snapshot (no "learning" key)
		final Path v1File = tmpDir.resolve("phantom_memory_v1.json");
		Files.writeString(v1File, "{\"version\":1,\"savedAtMs\":1700000000000,\"relationships\":[{\"phantomId\":5001,\"targetId\":6002,\"sentiment\":0.75,\"buffs\":2,\"events\":[]}],\"rivalries\":[]}", StandardCharsets.UTF_8);
		rel.clear();
		le.clear();
		final var resV1 = persist.load(v1File);
		check("Persist v1 compat: loads cleanly with 1 relationship and 0 learning entries", resV1.valid() && resV1.relationshipsLoaded() == 1 && persist.getLastLoadedSchemaVersion() == 1 && persist.getLastLoadedLearningEntries() == 0, "res=" + resV1);
		Files.deleteIfExists(v2File);
		Files.deleteIfExists(v1File);
		Files.deleteIfExists(tmpDir);
		
		// 7. PhantomInterludeAtlas: 14 hubs, >= 50 spots across D/C/B/A/S, strict Stage D filtering
		check("Atlas: exactly 14 hubs (9 major towns + 5 starter villages)", PhantomInterludeAtlas.getAllTownHubs().size() == 14, "got " + PhantomInterludeAtlas.getAllTownHubs().size());
		check("Atlas: >= 50 hunting spots across Interlude", PhantomInterludeAtlas.getAllSpots().size() >= 50, "got " + PhantomInterludeAtlas.getAllSpots().size());
		for (String town : List.of("giran", "dion", "gludio", "gludin", "oren", "aden", "heine", "goddard", "rune", "talkingisland", "elven", "darkelven", "orc", "dwarven"))
		{
			final var h = PhantomInterludeAtlas.getTownHub(town);
			check("Atlas hub '" + town + "' has GK/WH/BS/Plaza/Gate", h != null && h.gatekeeper() != null && h.warehouse() != null && h.blacksmith() != null && h.plazaCenter() != null && h.townGate() != null, "missing hub " + town);
		}
		final var stageDSpots = PhantomInterludeAtlas.getSpotsForStage("D");
		final boolean noHighLeakD = stageDSpots.stream().allMatch(s -> s.stage() == PhantomInterludeAtlas.Stage.D && s.maxLevel() <= 39);
		check("Atlas: Stage D strictly contains only lv<=39 Stage D spots", !stageDSpots.isEmpty() && noHighLeakD, "count=" + stageDSpots.size());
		final var lv38StageD = PhantomInterludeAtlas.getSpotsForLevelAndStage(38, "D");
		check("Atlas: lv 38 on Stage D never leaks lv 40+ spots", !lv38StageD.isEmpty() && lv38StageD.stream().allMatch(s -> s.maxLevel() <= 39), "got " + lv38StageD.size());
		final var lv78StageS = PhantomInterludeAtlas.getSpotsForLevelAndStage(78, "S");
		check("Atlas: lv 78 on Stage S includes S-grade endgame spots (Varka/Ketra/FoG/MoS)", lv78StageS.size() >= 5, "got " + lv78StageS.size());
		final var nearestGiran = PhantomInterludeAtlas.getNearestTown(82700, 148600);
		check("Atlas: getNearestTown resolves Giran accurately", nearestGiran != null && "giran".equals(nearestGiran.id()), "got " + nearestGiran);
		final var bestAtlas = PhantomSpotIntelligence.getInstance().selectBestAtlasSpot(1, 32, "NUKER", "D", System.currentTimeMillis());
		check("SpotIntelligence + Atlas: selectBestAtlasSpot returns valid Stage D spot", bestAtlas != null && bestAtlas.maxLevel() <= 39, "got " + bestAtlas);
		
		// 8. PhantomEpicTactics: All 7 iconic Interlude Epic Bosses
		check("EpicTactics: exactly 7 canonical epic boss profiles", PhantomEpicTactics.allProfiles().size() == 7, "got " + PhantomEpicTactics.allProfiles().size());
		for (int id : new int[] { 29001, 29006, 29014, 29022, 29020, 29019, 29066, 29067, 29068, 29028 })
		{
			check("EpicTactics: resolves boss npcId " + id, PhantomEpicTactics.resolveEpicProfile(id) != null, "null for " + id);
		}
		final var qa = PhantomEpicTactics.resolveEpicProfile(PhantomEpicTactics.QUEEN_ANT_ID);
		check("EpicTactics: Queen Ant prioritizes Ant Nurse (29003)", qa.isPriorityMinion(PhantomEpicTactics.ANT_NURSE_ID), "missing Ant Nurse");
		check("EpicTactics: Queen Ant enforces lv<=48 raid-curse guard", PhantomEpicTactics.isLevelSafeForEpic(29001, 44) && !PhantomEpicTactics.isLevelSafeForEpic(29001, 52), "level guard broken");
		final var orfen = PhantomEpicTactics.resolveEpicProfile(PhantomEpicTactics.ORFEN_ID);
		check("EpicTactics: Orfen tracks HP<50% nest teleport transition", Math.abs(orfen.phaseTransitionHpRatio() - 0.50) < 0.01, "got " + orfen.phaseTransitionHpRatio());
		
		// 9. GM Learning Dashboard HTML (null-safe)
		final String html = PhantomInspector.buildLearningHtml();
		check("Inspector: buildLearningHtml renders valid L2 HTML", html != null && html.startsWith("<html>") && html.contains("Phantom Self-Learning Dashboard") && html.endsWith("</html>"), "bad html");
		
		// 10. Production Invariants Check on committed Phantom.ini
		final Path iniPath = Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini");
		if (Files.exists(iniPath))
		{
			final String ini = Files.readString(iniPath, StandardCharsets.UTF_8);
			check("Invariant: Phantom.ini Enabled = True", ini.contains("Enabled = True"), "Enabled not True");
			check("Invariant: Phantom.ini AutoSpawnCount = 60", ini.contains("AutoSpawnCount = 60"), "AutoSpawnCount not 60");
			check("Invariant: Phantom.ini ChatBrain = template", ini.contains("ChatBrain = template"), "ChatBrain not template");
			check("Invariant: Phantom.ini PoliticsAllowWarOnLiveClans = False", ini.contains("PoliticsAllowWarOnLiveClans = False"), "PoliticsAllowWarOnLiveClans not False");
			check("Invariant: Phantom.ini LearningEnabled = True", ini.contains("LearningEnabled = True"), "LearningEnabled not True");
		}
		
		le.clear();
		System.out.println("=== Phase 8 Summary: " + passed + " passed, " + failed + " failed ===");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
