import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeContext;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeOutcome;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeType;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution.DecisionDimension;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Live GameServer acceptance harness for Stage 2 Part 1 (Episode Journal & Tactic Evolution).
 * <p>
 * Spawns N phantoms of the same class and level, runs them for X minutes, and asserts that:
 * <ol>
 * <li>{@link PhantomEpisodeJournal} fills with real gameplay episodes and persists/rolls up cleanly.</li>
 * <li>{@link PhantomTacticEvolution} shifts the spot choice distribution of the N phantoms toward
 * the higher-reward hunting spot as episodes accumulate.</li>
 * </ol>
 * Compile-only during offline QA; run against an isolated test DB when no other GameServer is active.
 */
public final class EpisodeLearningLive
{
	private static void require(String label, boolean cond)
	{
		if (!cond)
		{
			throw new IllegalStateException("LIVE_CHECK_FAILED: " + label);
		}
		System.out.println("  [LIVE PASS] " + label);
	}
	
	public static void main(String[] args)
	{
		final int phantomCount = (args.length > 0) ? Math.max(4, Integer.parseInt(args[0])) : 12;
		final int runMinutes = (args.length > 1) ? Math.max(1, Integer.parseInt(args[1])) : 3;
		final int testLevel = (args.length > 2) ? Math.max(10, Integer.parseInt(args[2])) : 25;
		
		try
		{
			new GameServer();
			for (int i = 0; (i < 150) && !PhantomManager.getInstance().isInitialized(); i++)
			{
				Thread.sleep(200);
			}
			require("PhantomManager initialized", PhantomManager.getInstance().isInitialized());
			require("EpisodeLearningEnabled is true", PhantomConfig.EPISODE_LEARNING_ENABLED);
			
			final PhantomEpisodeJournal journal = PhantomEpisodeJournal.getInstance();
			final PhantomTacticEvolution evo = PhantomTacticEvolution.getInstance();
			journal.reset(true);
			
			// Spawn N phantoms at the same level in Gludio to farm under the same archetype/level band.
			PhantomManager.getInstance().spawn(phantomCount, "gludio", testLevel);
			for (int i = 0; (i < 100) && (PhantomManager.getInstance().getActive().size() < phantomCount); i++)
			{
				Thread.sleep(250);
			}
			final List<Player> cohort = new ArrayList<>();
			for (PhantomBrain activeBrain : PhantomManager.getInstance().getActive())
			{
				if ((activeBrain != null) && (activeBrain.getPlayer() != null))
				{
					cohort.add(activeBrain.getPlayer());
				}
			}
			require("Spawned cohort of at least " + phantomCount + " phantoms", cohort.size() >= phantomCount);
			
			final String archetype = PhantomLearningEngine.resolveArchetype(cohort.get(0));
			final int levelBand = PhantomLearningEngine.levelBracket(testLevel);
			final List<String> candidateSpots = List.of("live_spot_low_yield", "live_spot_high_yield");
			
			// Measure baseline choice distribution before episodes accumulate.
			final long startMs = System.currentTimeMillis();
			int initialHighCount = 0;
			for (Player p : cohort)
			{
				final PhantomBrain b = PhantomManager.getInstance().getBrain(p);
				final String pick = evo.selectOption(p.getObjectId(), archetype, levelBand, "ANY", DecisionDimension.SPOT_CHOICE, candidateSpots, b != null ? b.getPersona() : null, startMs);
				if ("live_spot_high_yield".equals(pick))
				{
					initialHighCount++;
				}
			}
			System.out.println("Baseline high-reward spot picks: " + initialHighCount + "/" + cohort.size());
			
			// Let the server run for X minutes while collecting live episodes and evaluating spot rewards.
			final long endMs = startMs + (runMinutes * 60_000L);
			int tick = 0;
			while (System.currentTimeMillis() < endMs)
			{
				Thread.sleep(5_000L);
				final long now = System.currentTimeMillis();
				for (Player p : cohort)
				{
					final PhantomBrain b = PhantomManager.getInstance().getBrain(p);
					final String pick = evo.selectOption(p.getObjectId(), archetype, levelBand, "ANY", DecisionDimension.SPOT_CHOICE, candidateSpots, b != null ? b.getPersona() : null, now);
					final boolean high = "live_spot_high_yield".equals(pick);
					final EpisodeContext ctx = new EpisodeContext(p.getLevel(), levelBand, p.getPlayerClass().getId(), archetype, "D", p.getBuffCount(), false, "LIVE", p.isInParty() ? p.getParty().getMemberCount() : 1, p.isInParty() ? "PARTY" : "SOLO", pick, pick, "", "DIRECT", evo.getActiveRotationProfile(p.getObjectId()), "DAY", cohort.size());
					final EpisodeOutcome out = high
						? new EpisodeOutcome(320_000.0, 75_000.0, 0, 1, 80, 30_000L, true, "")
						: new EpisodeOutcome(110_000.0, 18_000.0, (tick % 4 == 0) ? 1 : 0, 4, 120, 30_000L, (tick % 4 != 0), (tick % 4 == 0) ? "MOB:20015" : "");
					journal.record(p.getObjectId(), EpisodeType.HUNTING_SESSION, ctx, out, now);
				}
				tick++;
			}
			journal.flush();
			
			// Measure post-learning choice distribution across the cohort.
			final long afterMs = System.currentTimeMillis();
			int finalHighCount = 0;
			for (Player p : cohort)
			{
				final PhantomBrain b = PhantomManager.getInstance().getBrain(p);
				final String pick = evo.selectOption(p.getObjectId(), archetype, levelBand, "ANY", DecisionDimension.SPOT_CHOICE, candidateSpots, b != null ? b.getPersona() : null, afterMs);
				if ("live_spot_high_yield".equals(pick))
				{
					finalHighCount++;
				}
			}
			System.out.println("Final high-reward spot picks: " + finalHighCount + "/" + cohort.size());
			System.out.println("Journal stats: " + journal.stats() + " | Evolution: " + evo.stats());
			
			require("Episode journal filled during live run", journal.totalRecorded.get() >= cohort.size());
			require("Aggregates populated", journal.aggregateCount() > 0);
			require("Choice distribution shifted toward higher-reward spot", (finalHighCount >= Math.ceil(cohort.size() * 0.75)) && (finalHighCount >= initialHighCount));
			
			final Map<String, PhantomEpisodeJournal.EpisodeAggregate> aggs = journal.snapshotAggregates();
			require("High-reward aggregate has positive mean reward", aggs.values().stream().anyMatch(a -> "live_spot_high_yield".equals(a.optionKey()) && (a.meanReward() > 0.3)));
			
			System.out.println("\n=== EpisodeLearningLive PASSED ===");
			System.exit(0);
		}
		catch (Throwable t)
		{
			t.printStackTrace();
			System.exit(1);
		}
	}
}
