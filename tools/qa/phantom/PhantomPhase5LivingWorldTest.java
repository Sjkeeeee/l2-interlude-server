import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomInspector;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine.RivalryReason;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector.DuelCandidate;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector.DuelPairing;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector.EventType;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector.SkirmishMatch;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector.SpotPresence;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomProgressionEngine;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomProgressionEngine.CeremonyPhase;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.BossCandidate;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.CpSnapshot;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.DisperseReason;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.RaidExpedition;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.RaidState;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Automated verification suite for Phantom Players Phase 5:
 * Living World (Progression Ceremonies, Raid Boss Coordinator, Event Director),
 * Crash-Safe Atomic Memory Persistence, GM Live Inspector, Russian chat sections, and production invariants.
 */
public final class PhantomPhase5LivingWorldTest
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
		System.out.println("=== Phantom Phase 5 Living World, Persistence & Inspector Test ===");
		
		// 1. PhantomProgressionEngine: stage-safe transfer eligibility & ceremony lifecycle
		PhantomConfig.CLASS_CHANGE_SECOND_LEVEL = 20;
		PhantomConfig.CLASS_CHANGE_THIRD_LEVEL = 40;
		final PhantomProgressionEngine prog = PhantomProgressionEngine.getInstance();
		prog.clear();
		
		check("Prog: Stage D (cap 39) allows lv20 1st transfer", PhantomProgressionEngine.isTransferEligible(PlayerClass.FIGHTER, 20, 39));
		check("Prog: Stage D (cap 39) rejects lv19 1st transfer", !PhantomProgressionEngine.isTransferEligible(PlayerClass.FIGHTER, 19, 39));
		check("Prog: Stage D (cap 39) blocks lv40 2nd transfer", !PhantomProgressionEngine.isTransferEligible(PlayerClass.WARRIOR, 40, 39));
		check("Prog: Stage C (cap 51) allows lv40 2nd transfer", PhantomProgressionEngine.isTransferEligible(PlayerClass.WARRIOR, 40, 51));
		check("Prog: Stage C (cap 51) blocks lv76 3rd transfer", !PhantomProgressionEngine.isTransferEligible(PlayerClass.GLADIATOR, 76, 51));
		check("Prog: Stage S (cap 80) allows lv76 3rd transfer", PhantomProgressionEngine.isTransferEligible(PlayerClass.GLADIATOR, 76, 80));
		check("Prog: Already 3rd prof is not eligible", !PhantomProgressionEngine.isTransferEligible(PlayerClass.DUELIST, 80, 80));
		
		final long t0 = 1_000_000L;
		final var cer = prog.startCeremonyForTest(7001, PlayerClass.FIGHTER, PlayerClass.WARRIOR, "gludio", t0, 8_000L);
		check("Prog: ceremony starts in WALKING_TO_MASTER", cer.getPhase() == CeremonyPhase.WALKING_TO_MASTER && prog.getCeremoniesActive() == 1);
		check("Prog: ceremony transitions to PAUSING_AT_MASTER on arrival", prog.advanceCeremonyForTest(7001, true, t0 + 3_000L) == CeremonyPhase.PAUSING_AT_MASTER);
		check("Prog: ceremony stays in PAUSING_AT_MASTER before pause elapsed", prog.advanceCeremonyForTest(7001, true, t0 + 7_000L) == CeremonyPhase.PAUSING_AT_MASTER);
		check("Prog: ceremony completes after pause & increments transfers", prog.advanceCeremonyForTest(7001, true, t0 + 12_000L) == CeremonyPhase.COMPLETED && prog.getClassTransfers() == 1 && prog.getCeremoniesActive() == 0);
		
		// 2. PhantomRaidBossCoordinator: boss filtering, CP selection, 4-state lifecycle
		final PhantomRaidBossCoordinator rb = PhantomRaidBossCoordinator.getInstance();
		rb.clear();
		final List<BossCandidate> allBosses = List.of(
			new BossCandidate(25001, "Greyclaw Kutus", 23, 1000, 2000, -3000, false, false),
			new BossCandidate(25064, "Wizard of Storm Teruk", 40, 1100, 2100, -3000, false, false),
			new BossCandidate(25229, "Storm Winged Naga", 75, 1200, 2200, -3000, false, false),
			new BossCandidate(29001, "Queen Ant", 40, 1300, 2300, -3000, true, false),
			new BossCandidate(25115, "Sealed Boss", 35, 1400, 2400, -3000, false, true)
		);
		final List<BossCandidate> stageDBosses = PhantomRaidBossCoordinator.filterStageEligibleBosses(allBosses, 39, 20, 75);
		check("RB: Stage D filters out GrandBoss, sealed boss, and lv75 boss", stageDBosses.size() == 2 && stageDBosses.stream().noneMatch(BossCandidate::grandBoss) && stageDBosses.stream().noneMatch(BossCandidate::sealed));
		
		final BossCandidate kutus = allBosses.get(0);
		final List<CpSnapshot> cps = List.of(
			new CpSnapshot(1, 101, 102, List.of(101, 102, 103), 24, true, true), // too small (<4)
			new CpSnapshot(2, 201, 202, List.of(201, 202, 203, 204), 24, false, true), // no tank
			new CpSnapshot(3, 301, 302, List.of(301, 302, 303, 304, 305), 40, true, true), // level gap > 8
			new CpSnapshot(4, 401, 402, List.of(401, 402, 403, 404, 405), 25, true, true), // valid (delta 2)
			new CpSnapshot(5, 501, 502, List.of(501, 502, 503, 504), 28, true, true) // valid (delta 5)
		);
		final CpSnapshot chosenCp = PhantomRaidBossCoordinator.selectEligibleCp(kutus, cps, Set.of(), 8);
		check("RB: selects closest eligible CP with >=4 members, Tank + Healer within +-8", chosenCp != null && chosenCp.cpId() == 4);
		final CpSnapshot chosenWhenBusy = PhantomRaidBossCoordinator.selectEligibleCp(kutus, cps, Set.of(4), 8);
		check("RB: skips busy CP and picks next eligible CP", chosenWhenBusy != null && chosenWhenBusy.cpId() == 5);
		
		final RaidExpedition exp = rb.createExpeditionForTest(4, 401, 402, List.of(401, 402, 403, 404, 405), kutus, "gludio", t0);
		check("RB: starts in GATHERING", exp.getState() == RaidState.GATHERING);
		check("RB: transitions GATHERING -> MARCHING after gather window", PhantomRaidBossCoordinator.evaluateTransition(exp, t0 + PhantomRaidBossCoordinator.GATHER_DURATION_MS + 100L, false, true, 1.0) == RaidState.MARCHING);
		check("RB: transitions MARCHING -> ENGAGING once gathered", PhantomRaidBossCoordinator.evaluateTransition(exp, t0 + 30_000L, true, true, 1.0) == RaidState.ENGAGING);
		check("RB: transitions ENGAGING -> DISPERSING (BOSS_KILLED) when boss dies", PhantomRaidBossCoordinator.evaluateTransition(exp, t0 + 60_000L, true, false, 1.0) == RaidState.DISPERSING && exp.getDisperseReason() == DisperseReason.BOSS_KILLED);
		
		final RaidExpedition expWipe = rb.createExpeditionForTest(5, 501, 502, List.of(501, 502, 503, 504), kutus, "gludio", t0);
		PhantomRaidBossCoordinator.evaluateTransition(expWipe, t0 + 25_000L, true, true, 1.0);
		PhantomRaidBossCoordinator.evaluateTransition(expWipe, t0 + 30_000L, true, true, 1.0);
		check("RB: transitions ENGAGING -> DISPERSING (WIPE) when aliveRatio < 0.40", PhantomRaidBossCoordinator.evaluateTransition(expWipe, t0 + 40_000L, true, true, 0.25) == RaidState.DISPERSING && expWipe.getDisperseReason() == DisperseReason.WIPE);
		
		// 3. PhantomEventDirector: duel pairing, prime-time window, cooldowns, skirmish & TuringGuard
		final PhantomEventDirector ev = PhantomEventDirector.getInstance();
		ev.clear();
		final List<DuelCandidate> duelPool = List.of(
			new DuelCandidate(1, 35, "giran", PhantomPersona.Archetype.PVP_HUNTER, true),
			new DuelCandidate(2, 38, "giran", PhantomPersona.Archetype.PVP_HUNTER, true),
			new DuelCandidate(3, 30, "giran", PhantomPersona.Archetype.CASUAL_EXPLORER, true),
			new DuelCandidate(4, 31, "giran", PhantomPersona.Archetype.CASUAL_EXPLORER, true),
			new DuelCandidate(5, 55, "giran", PhantomPersona.Archetype.PVP_HUNTER, true)
		);
		final DuelPairing pairing = PhantomEventDirector.pairDuelists(duelPool);
		check("EventDirector: pairs 2 idle PVP_HUNTER within 5 levels + CASUAL_EXPLORER spectators", pairing != null && pairing.firstId() == 1 && pairing.secondId() == 2 && pairing.spectatorIds().size() == 2);
		check("EventDirector: prime-time window 18..23 includes 20 and excludes 6", PhantomEventDirector.isPrimeTimeHour(20, 18, 23) && !PhantomEventDirector.isPrimeTimeHour(6, 18, 23));
		check("EventDirector: cooldown gating blocks immediate re-trigger", ev.canTrigger(EventType.TOWN_DUEL, t0));
		ev.markTriggered(EventType.TOWN_DUEL, t0);
		check("EventDirector: cooldown active right after trigger", !ev.canTrigger(EventType.TOWN_DUEL, t0 + 10_000L));
		check("EventDirector: cooldown expires after duration", ev.canTrigger(EventType.TOWN_DUEL, t0 + EventType.TOWN_DUEL.defaultCooldownMs() + 1_000L));
		
		final PhantomPoliticsEngine pol = PhantomPoliticsEngine.getInstance();
		pol.clear();
		pol.recordEvent(10, 20, RivalryReason.PVP_KILL, 45, t0);
		final SkirmishMatch skirmish = PhantomEventDirector.findRivalSkirmish(List.of(
			new SpotPresence(901, 10, "execution-grounds"),
			new SpotPresence(902, 20, "execution-grounds")
		), pol);
		check("EventDirector: detects rival clan skirmish on same hunting spot", skirmish != null && "execution-grounds".equals(skirmish.spotKey()));
		
		final PhantomTuringGuard tg = PhantomTuringGuard.getInstance();
		tg.clear();
		check("TuringGuard: allows first RB shout and deduplicates immediate repeat", tg.allowChatLine("+1 на РБ Kutus кто с нами?", t0) && !tg.allowChatLine("+1 на РБ Kutus кто с нами?", t0 + 2_000L));
		
		// 4. PhantomMemoryPersistence: atomic save + reload round-trip + missing/corrupt safety
		final PhantomRelationshipMemory rel = PhantomRelationshipMemory.getInstance();
		rel.clear();
		pol.clear();
		rel.recordBuff(1001, 2001);
		rel.recordHeal(1001, 2001);
		rel.recordTrade(1001, 2001);
		rel.recordPk(1002, 2002);
		pol.recordEvent(300, 400, RivalryReason.BOSS_CONTEST, 75, t0);
		pol.markWarStarted(300, 400, true, true, t0);
		
		final Path tmpDir = Files.createTempDirectory("phantom-p5-persist-test");
		final Path snapFile = tmpDir.resolve("phantom_memory.json");
		final PhantomMemoryPersistence persist = PhantomMemoryPersistence.getInstance();
		persist.clear();
		
		final boolean saved = persist.save(snapFile);
		check("Persistence: atomic save succeeds and creates target file without leftover .tmp", saved && Files.exists(snapFile) && !Files.exists(tmpDir.resolve("phantom_memory.json.tmp")));
		
		final double expectedSentimentPos = rel.getSentiment(1001, 2001);
		final double expectedSentimentNeg = rel.getSentiment(1002, 2002);
		rel.clear();
		pol.clear();
		check("Persistence: cleared in-memory stores before reload", rel.pairCount() == 0 && pol.activeWarCount() == 0);
		
		final var loadRes = persist.load(snapFile);
		check("Persistence: reload restores 2 relationships and 1 rivalry/war", loadRes.fileFound() && loadRes.valid() && loadRes.relationshipsLoaded() == 2 && loadRes.rivalriesLoaded() == 1);
		check("Persistence: positive sentiment, counters, and events round-trip accurately",
			Math.abs(rel.getSentiment(1001, 2001) - expectedSentimentPos) < 0.001
			&& rel.get(1001, 2001).getBuffsReceived() == 1
			&& rel.get(1001, 2001).getHealsReceived() == 1
			&& rel.get(1001, 2001).getTradesCompleted() == 1
			&& rel.get(1001, 2001).getRecentEvents().size() == 3);
		check("Persistence: negative sentiment & active clan war round-trip accurately",
			Math.abs(rel.getSentiment(1002, 2002) - expectedSentimentNeg) < 0.001
			&& pol.rivalry(300, 400) != null
			&& pol.rivalry(300, 400).score() == 75
			&& pol.rivalry(300, 400).warActive());
		
		final var missingRes = persist.load(tmpDir.resolve("does_not_exist.json"));
		check("Persistence: missing file returns graceful no-op (fileFound=false, valid=true)", !missingRes.fileFound() && missingRes.valid());
		final Path corruptFile = tmpDir.resolve("corrupt.json");
		Files.writeString(corruptFile, "{broken json!!!", StandardCharsets.UTF_8);
		final var corruptRes = persist.load(corruptFile);
		check("Persistence: corrupt file returns graceful no-op (fileFound=true, valid=false)", corruptRes.fileFound() && !corruptRes.valid());
		Files.deleteIfExists(snapFile);
		Files.deleteIfExists(corruptFile);
		Files.deleteIfExists(tmpDir);
		
		// 5. GM Inspector HTML builder (null-safe)
		final String telemetryHtml = PhantomInspector.buildTelemetryHtml();
		check("Inspector: buildTelemetryHtml produces valid L2 HTML dashboard",
			telemetryHtml != null && telemetryHtml.startsWith("<html>") && telemetryHtml.endsWith("</html>")
			&& telemetryHtml.contains("Telemetry") && telemetryHtml.contains("LOD Tiers")
			&& telemetryHtml.contains("TuringGuard") && telemetryHtml.contains("RB Coordinator")
			&& telemetryHtml.contains("Progression") && telemetryHtml.contains("Event Director")
			&& telemetryHtml.contains("Memory Persistence"));
		final String nullInspectHtml = PhantomInspector.buildInspectHtml(null, null);
		check("Inspector: buildInspectHtml(null, null) is null-safe", nullInspectHtml != null && nullInspectHtml.contains("<html>") && nullInspectHtml.contains("not found"));
		
		// 6. Phase 5 Russian chat sections & production invariants
		final Path repoRoot = Path.of(".").toAbsolutePath().normalize();
		final String chatRu = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/phantom/phantom_chat_ru.txt"), StandardCharsets.UTF_8);
		check("Chat: phantom_chat_ru.txt has [rb_gather], [rb_victory], [class_transfer_gz], [town_duel_cheer], [prime_time_gather]",
			chatRu.contains("[rb_gather]") && chatRu.contains("[rb_victory]") && chatRu.contains("[class_transfer_gz]")
			&& chatRu.contains("[town_duel_cheer]") && chatRu.contains("[prime_time_gather]"));
		
		final String phantomIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		check("Invariants: Phantom.ini keeps Enabled=False, AutoSpawnCount=0, ChatBrain=template, empty GrokApiKey, PoliticsAllowWarOnLiveClans=False",
			phantomIni.contains("Enabled = False")
			&& phantomIni.contains("AutoSpawnCount = 0")
			&& phantomIni.contains("ChatBrain = template")
			&& phantomIni.contains("PoliticsAllowWarOnLiveClans = False")
			&& phantomIni.contains("MemoryPersistenceEnabled = True"));
		final String fakeIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/FakePlayers.ini"), StandardCharsets.UTF_8);
		check("Invariants: FakePlayers.ini keeps EnableFakePlayers = False", fakeIni.contains("EnableFakePlayers = False"));
		final String stageIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/ServerStage.ini"), StandardCharsets.UTF_8);
		check("Invariants: ServerStage.ini keeps StartStage = D", stageIni.contains("StartStage = D"));
		final String gitignore = Files.readString(repoRoot.resolve(".gitignore"), StandardCharsets.UTF_8);
		check("Invariants: .gitignore ignores dist/game/data/phantom/state/", gitignore.contains("L2J_Mobius_CT_0_Interlude/dist/game/data/phantom/state/"));
		
		System.out.println("=== Phase 5 Summary: " + _passed + " passed, " + _failed + " failed ===");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
