import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomInspector;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.Episode;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeAggregate;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeContext;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeOutcome;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeType;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.InMemoryEpisodeDao;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSpotIntelligence;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution.DecisionDimension;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.entity.Location;

/**
 * Unit test suite for Stage 2 Part 1: PhantomEpisodeJournal & PhantomTacticEvolution.
 * Covers:
 * 1) Persistence round-trip with InMemoryEpisodeDao (batched writes + reload).
 * 2) Multi-armed bandit convergence to higher-reward option with decaying exploration & personality noise.
 * 3) All 6 decision dimensions & integration with PhantomSpotIntelligence / rotation profiles / party mode.
 * 4) Death-cause avoidance (PK spot & wipe mob) and TTL expiration.
 * 5) GM reset & JSON export round-trip.
 * 6) Strictly bounded memory with rollup into aggregates.
 */
public final class PhantomEpisodeLearningTest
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
	
	private static EpisodeContext makeCtx(int level, String arch, String spot, String route, String tactic, int partySize)
	{
		return new EpisodeContext(level, PhantomLearningEngine.levelBracket(level), 1, arch, "D", 6, partySize > 1, "NB+PP", partySize, partySize > 1 ? "MELEE+PP" : "SOLO", spot, spot, "20012,20015", route, tactic, "PRIME", 3);
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Stage 2 Part 1: Phantom Episode Journal & Tactic Evolution Test ===");
		
		PhantomConfig.EPISODE_LEARNING_ENABLED = true;
		PhantomConfig.EPISODE_EXPLORATION_RATE = 1.2;
		PhantomConfig.EPISODE_JOURNAL_MAX_SIZE = 4096;
		PhantomConfig.EPISODE_FLUSH_BATCH_SIZE = 16;
		
		final PhantomEpisodeJournal journal = PhantomEpisodeJournal.getInstance();
		final PhantomTacticEvolution evo = PhantomTacticEvolution.getInstance();
		final InMemoryEpisodeDao dao = new InMemoryEpisodeDao();
		journal.setDao(dao);
		journal.setMaxSizeOverride(-1);
		journal.setBatchSizeOverride(8);
		journal.reset(true);
		journal.init();
		
		final long t0 = 1_700_000_000_000L;
		
		// -------------------------------------------------------------------------
		// 1. Persistence round-trip (batched writes + reload)
		// -------------------------------------------------------------------------
		check("DAO schema ensured on init", dao.isSchemaEnsured(), "ensureSchema() not called");
		for (int i = 0; i < 10; i++)
		{
			final EpisodeType type = EpisodeType.values()[i % EpisodeType.values().length];
			final EpisodeContext ctx = makeCtx(25, "MELEE", "execution_grounds", "VIA_WAYPOINTS", "BURST", 2);
			final EpisodeOutcome out = new EpisodeOutcome(180_000.0 + (i * 5000.0), 42_000.0, 0, 2, 120, 60_000L, true, "");
			journal.record(1001 + i, type, ctx, out, t0 + (i * 1000L));
		}
		check("Batched auto-flush triggered at batch threshold", dao.batchWriteCount() >= 1L, "batches=" + dao.batchWriteCount());
		journal.flush();
		check("All 10 episodes persisted to DAO", dao.storedEpisodeCount() == 10, "stored=" + dao.storedEpisodeCount());
		check("Aggregates persisted to DAO", dao.storedAggregateCount() >= 4, "aggs=" + dao.storedAggregateCount());
		
		// Clear only in-memory state, keep DAO, then reload
		journal.reset(false);
		check("In-memory state cleared before reload", (journal.recentEpisodeCount() == 0) && (evo.armCount() == 0), "mem=" + journal.recentEpisodeCount() + " arms=" + evo.armCount());
		final int loaded = journal.reloadFromDao();
		check("Reload restored episodes & aggregates", (loaded >= 14) && (journal.recentEpisodeCount() == 10) && (evo.armCount() >= 4), "loaded=" + loaded + " mem=" + journal.recentEpisodeCount() + " arms=" + evo.armCount());
		final List<Episode> reloaded = journal.snapshotRecentEpisodes(20);
		check("Reloaded episode context & outcome intact", !reloaded.isEmpty() && "execution_grounds".equals(reloaded.get(0).context().spotKey()) && (reloaded.get(0).outcome().shotsSpent() == 120), "first=" + (reloaded.isEmpty() ? "none" : reloaded.get(0)));
		
		// -------------------------------------------------------------------------
		// 2. Bandit convergence in simulated environment + decaying exploration + personality noise
		// -------------------------------------------------------------------------
		journal.reset(true);
		journal.setBatchSizeOverride(64);
		final List<String> spots = List.of("spot_bad", "spot_mid", "spot_best");
		int lateBestCount = 0;
		final int totalRounds = 180;
		for (int round = 0; round < totalRounds; round++)
		{
			final int phantomId = 2000 + (round % 12);
			final PhantomPersona persona = PhantomPersona.of(phantomId, "SimBot" + (round % 12));
			final String chosen = evo.selectOption(phantomId, "ARCHER", 30, "DUO_BUF_D", DecisionDimension.SPOT_CHOICE, spots, persona, t0 + (round * 1000L));
			if (round >= (totalRounds - 60) && "spot_best".equals(chosen))
			{
				lateBestCount++;
			}
			final EpisodeOutcome outcome;
			if ("spot_best".equals(chosen))
			{
				outcome = new EpisodeOutcome(460_000.0, 95_000.0, 0, 1, 90, 60_000L, true, "");
			}
			else if ("spot_mid".equals(chosen))
			{
				outcome = new EpisodeOutcome(240_000.0, 48_000.0, (round % 20 == 0) ? 1 : 0, 3, 140, 60_000L, true, "");
			}
			else
			{
				final boolean died = (round % 3 == 0);
				outcome = new EpisodeOutcome(90_000.0, 12_000.0, died ? 1 : 0, 6, 180, 60_000L, !died, died ? "MOB:20999" : "");
			}
			journal.record(phantomId, EpisodeType.HUNTING_SESSION, makeCtx(34, "ARCHER", chosen, "DIRECT", "BALANCED", 2), outcome, t0 + (round * 1000L));
		}
		check("Bandit converged to highest-reward spot (>=75% in final 60 rounds)", lateBestCount >= 45, "lateBestCount=" + lateBestCount + "/60");
		
		final double earlyExplore = PhantomTacticEvolution.decayedExploration(1.2, 4L);
		final double lateExplore = PhantomTacticEvolution.decayedExploration(1.2, 250L);
		check("Exploration rate decays as data accumulates", (lateExplore < earlyExplore) && (lateExplore >= PhantomTacticEvolution.MIN_EXPLORATION_FLOOR), "early=" + earlyExplore + " late=" + lateExplore);
		
		final double noiseA = PhantomTacticEvolution.computePersonalityNoise(2001, DecisionDimension.SPOT_CHOICE, "spot_best", PhantomPersona.of(2001, "Alpha"));
		final double noiseB = PhantomTacticEvolution.computePersonalityNoise(2002, DecisionDimension.SPOT_CHOICE, "spot_best", PhantomPersona.of(2002, "Beta"));
		check("Individual personality noise is bounded and distinct across peers", (Math.abs(noiseA) <= 0.14) && (Math.abs(noiseB) <= 0.14) && (noiseA != noiseB), "noiseA=" + noiseA + " noiseB=" + noiseB);
		
		// -------------------------------------------------------------------------
		// 3. All 6 decision dimensions + existing system integrations
		// -------------------------------------------------------------------------
		for (int i = 0; i < 25; i++)
		{
			evo.observeDecision("DESTROYER", 50, "AOE_TRAIN", DecisionDimension.PULL_SIZE, "6", 1.15, 0, t0 + i);
			evo.observeDecision("DESTROYER", 50, "AOE_TRAIN", DecisionDimension.PULL_SIZE, "8", -0.60, 1, t0 + i);
			evo.observeDecision("MELEE", 40, "ANY", DecisionDimension.ROTATION_PROFILE, "BURST", 1.10, 0, t0 + i);
			evo.observeDecision("MELEE", 40, "ANY", DecisionDimension.ROTATION_PROFILE, "CONSERVE_MP", 0.20, 0, t0 + i);
			evo.observeDecision("MAGE", 40, "PVP", DecisionDimension.RETREAT_THRESHOLD, "30", 0.95, 0, t0 + i);
			evo.observeDecision("MAGE", 40, "PVP", DecisionDimension.RETREAT_THRESHOLD, "18", -0.75, 1, t0 + i);
			evo.observeDecision("MAGE", 40, "ANY", DecisionDimension.PARTY_VS_SOLO, "FULL_PARTY", 1.25, 0, t0 + i);
			evo.observeDecision("MAGE", 40, "ANY", DecisionDimension.PARTY_VS_SOLO, "SOLO", 0.15, 0, t0 + i);
			evo.observeDecision("ARCHER", 40, "SOLO", DecisionDimension.ROUTE, "TELEPORT_GK", 1.05, 0, t0 + i);
			evo.observeDecision("ARCHER", 40, "SOLO", DecisionDimension.ROUTE, "DIRECT", 0.10, 0, t0 + i);
		}
		final int chosenPull = evo.choosePullSize(3001, "DESTROYER", 52, "AOE_TRAIN", 4, 8, null, t0 + 100);
		final String chosenRot = evo.chooseRotationProfile(3002, "MELEE", 42, "ANY", null, t0 + 100);
		final double chosenRetreat = evo.chooseRetreatThresholdRatio(3003, "MAGE", 42, "PVP", null, t0 + 100);
		final boolean prefersParty = PhantomPartyRecruiter.prefersPartyOverSolo(3004, "MAGE", 42, t0 + 100);
		final String chosenRoute = evo.chooseRoute(3005, "ARCHER", 42, "SOLO", List.of("DIRECT", "TELEPORT_GK"), null, t0 + 100);
		check("PULL_SIZE evolved to winning option 6", chosenPull == 6, "chosenPull=" + chosenPull);
		check("ROTATION_PROFILE evolved to BURST", "BURST".equals(chosenRot), "chosenRot=" + chosenRot);
		check("RETREAT_THRESHOLD evolved to 0.30", Math.abs(chosenRetreat - 0.30) < 0.001, "chosenRetreat=" + chosenRetreat);
		check("PARTY_VS_SOLO evolved to prefer party", prefersParty, "prefersParty=" + prefersParty);
		check("ROUTE evolved to TELEPORT_GK", "TELEPORT_GK".equals(chosenRoute), "chosenRoute=" + chosenRoute);
		check("Rotation profile priority delta works", (PhantomTacticEvolution.rotationProfilePriorityDelta("BURST", "sonic_burst", 80.0) > 0) && (PhantomTacticEvolution.rotationProfilePriorityDelta("CONSERVE_MP", "aoe_nuke", 30.0) < 0), "delta check failed");
		
		// Integration with PhantomSpotIntelligence
		final PhantomSpots.Spot sBest = new PhantomSpots.Spot("spot_best", "Best", new Location(1000, 1000, -3000), 30, 38);
		final PhantomSpots.Spot sBad = new PhantomSpots.Spot("spot_bad", "Bad", new Location(2000, 2000, -3000), 30, 38);
		final PhantomSpots.Spot picked = PhantomSpotIntelligence.getInstance().selectBestSpot(2001, 34, List.of(sBad, sBest), t0 + 5000L);
		check("PhantomSpotIntelligence integrates episode evolution", (picked != null) && "spot_best".equals(picked.key()), "picked=" + picked);
		
		// -------------------------------------------------------------------------
		// 4. Death-cause avoidance (PK spot & wipe mob) + TTL decay
		// -------------------------------------------------------------------------
		final long tAvoid = t0 + 500_000L;
		journal.record(4001, EpisodeType.DEATH, makeCtx(34, "ARCHER", "spot_pk", "DIRECT", "BALANCED", 1), new EpisodeOutcome(0.0, 0.0, 1, 2, 10, 15_000L, false, "PK:RedKiller"), tAvoid);
		journal.record(4002, EpisodeType.DEATH, makeCtx(34, "ARCHER", "spot_wipe", "DIRECT", "BALANCED", 4), new EpisodeOutcome(0.0, 0.0, 1, 4, 20, 20_000L, false, "MOB:20455"), tAvoid);
		
		final double pkPen = evo.getSpotAvoidancePenalty(4001, "spot_pk", tAvoid + 1000L);
		final String afterPkChoice = evo.selectOption(4001, "ARCHER", 30, "ANY", DecisionDimension.SPOT_CHOICE, List.of("spot_pk", "spot_safe"), null, tAvoid + 1000L);
		check("PK death triggers strong spot avoidance", (pkPen >= 1.5) && "spot_safe".equals(afterPkChoice), "pkPen=" + pkPen + " choice=" + afterPkChoice);
		check("Mob wipe triggers mob avoidance", evo.isAvoidingMob(20455, tAvoid + 1000L), "penalty=" + evo.getMobAvoidancePenalty(20455, tAvoid + 1000L));
		
		final long afterTtl = tAvoid + PhantomTacticEvolution.PK_AVOID_TTL_MS + 10_000L;
		check("Avoidance expires cleanly after TTL", (evo.getSpotAvoidancePenalty(4001, "spot_pk", afterTtl) == 0.0) && !evo.isAvoidingMob(20455, afterTtl), "postTtlPen=" + evo.getSpotAvoidancePenalty(4001, "spot_pk", afterTtl));
		
		// -------------------------------------------------------------------------
		// 5. Bounded memory with rollup into aggregates
		// -------------------------------------------------------------------------
		journal.reset(true);
		journal.setMaxSizeOverride(32);
		journal.setBatchSizeOverride(16);
		for (int i = 0; i < 120; i++)
		{
			final String sp = "bounded_spot_" + (i % 4);
			journal.record(5000 + (i % 10), EpisodeType.HUNTING_SESSION, makeCtx(25, "MELEE", sp, "DIRECT", "BALANCED", 1), new EpisodeOutcome(150_000.0, 30_000.0, 0, 1, 50, 60_000L, true, ""), t0 + (i * 1000L));
		}
		journal.flush();
		final int memCount = journal.recentEpisodeCount();
		final long rolledUp = journal.totalRolledUp.get();
		long aggSpotSum = 0L;
		for (Map.Entry<String, EpisodeAggregate> e : journal.snapshotAggregates().entrySet())
		{
			if (DecisionDimension.SPOT_CHOICE.name().equals(e.getValue().dimension()))
			{
				aggSpotSum += e.getValue().episodes();
			}
		}
		check("In-memory journal strictly bounded to maxSize (32)", memCount == 32, "memCount=" + memCount);
		check("Evicted episodes counted as rolled up (88)", rolledUp == 88L, "rolledUp=" + rolledUp);
		check("DAO pruned old rows to bounded size", dao.storedEpisodeCount() <= 32, "daoStored=" + dao.storedEpisodeCount());
		check("Rolled-up aggregates preserve all 120 episodes", aggSpotSum == 120L, "aggSpotSum=" + aggSpotSum);
		
		// -------------------------------------------------------------------------
		// 6. Export JSON, Inspector HTML, and Reset command
		// -------------------------------------------------------------------------
		final Path exportTmp = Files.createTempFile("phantom_episode_export_", ".json");
		try
		{
			journal.exportToFile(exportTmp);
			final String exported = Files.readString(exportTmp);
			check("Export JSON contains summary, aggregates, and recentEpisodes", exported.contains("\"totalRecorded\": 120") && exported.contains("\"aggregates\"") && exported.contains("\"recentEpisodes\""), "len=" + exported.length());
		}
		finally
		{
			Files.deleteIfExists(exportTmp);
		}
		final String statsHtml = PhantomInspector.buildEpisodeLearnStatsHtml();
		final String learningHtml = PhantomInspector.buildLearningHtml();
		check("GM Inspector HTML renders episode learning stats", statsHtml.contains("Phantom Episode Journal") && learningHtml.contains("Episode Journal"), "html missing section");
		
		journal.reset(true);
		check("Reset clears journal, aggregates, bandit arms, avoidances, and DAO",
			(journal.recentEpisodeCount() == 0)
				&& (journal.aggregateCount() == 0)
				&& (journal.totalRecorded.get() == 0L)
				&& (evo.armCount() == 0)
				&& (dao.storedEpisodeCount() == 0)
				&& (dao.storedAggregateCount() == 0),
			"mem=" + journal.recentEpisodeCount() + " aggs=" + journal.aggregateCount() + " arms=" + evo.armCount() + " daoEp=" + dao.storedEpisodeCount());
		
		System.out.println("\n=== Result: " + passed + " passed, " + failed + " failed ===");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
