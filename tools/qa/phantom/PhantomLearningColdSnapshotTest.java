import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;

/** Uses independent JVMs to distinguish disk persistence from retained singletons. */
public final class PhantomLearningColdSnapshotTest
{
	private static final String KEY = PhantomLearningEngine.spotBanditKey("WARLORD", 40, "branded");
	private static final double EXPECTED_WEIGHT = (1 - Math.pow(0.96, 100)) / 0.04 * 0.5;
	private static int passes;

	public static void main(String[] args) throws Exception
	{
		final var learning = PhantomLearningEngine.getInstance();
		final var storage = PhantomMemoryPersistence.getInstance();
		PhantomConfig.LEARNING_ENABLED = true;
		PhantomConfig.TRAIN_MAX_PULL_SIZE = 7;
		if (args.length > 0)
		{
			check(learning.snapshotSpotBandits().isEmpty() && learning.snapshotTrainProfiles().isEmpty(), "new JVM starts with empty memory");
			check(storage.load(Path.of(args[0])).valid(), "cold load succeeds");
			final var spot = learning.snapshotSpotBandits().get(KEY).snapshot();
			check(spot.visits() == 100 && Math.abs(spot.weight() - EXPECTED_WEIGHT) < 1e-10, "raw visits and decayed weight both survive");
			final var profile = learning.snapshotTrainProfiles().get("WARLORD");
			check(profile.recommended() == 6 && profile.consecutive() == 1 && profile.cleared() == 2 && profile.deaths() == 1 && profile.partial() == 2,
				"train size, streak, successes, deaths and partials survive");
			learning.recordTrainOutcome("WARLORD", 6, 6, 1_000, false, false);
			check(learning.getRecommendedTrainSize("WARLORD", 7) == 7, "next full clear applies restored streak");
			System.out.printf("Cold snapshot child: %d passed, 0 failed, weight=%.12f%n", passes, spot.weight());
			return;
		}
		final Path dir = Files.createTempDirectory("phantom-cold-train-");
		final Path fresh = dir.resolve("memory.json");
		final Path tmp = dir.resolve("memory.json.tmp");
		final Path legacy = dir.resolve("legacy.json");
		try
		{
			for (int i = 0; i < 100; i++)
			{
				learning.recordSpotOutcome("WARLORD", 40, "branded", 1000, -50, false);
			}
			learning.onStageChanged("C");
			check(Math.abs(learning.snapshotSpotBandits().get(KEY).discountedVisits() - EXPECTED_WEIGHT) < 1e-10,
				"100 samples with a 0.5 stage decay yield the expected weight");
			learning.recordTrainOutcome("WARLORD", 7, 2, 1_000, true, true);
			learning.recordTrainOutcome("WARLORD", 6, 1, 1_000, false, true);
			learning.recordTrainOutcome("WARLORD", 6, 5, 1_000, false, false); // all five engaged, below target six
			learning.recordTrainOutcome("WARLORD", 6, 6, 1_000, false, false);
			check(storage.save(fresh), "first atomic save succeeds");
			final byte[] usable = Files.readAllBytes(fresh);
			Files.createDirectory(tmp);
			check(!storage.save(fresh) && Arrays.equals(usable, Files.readAllBytes(fresh)), "failed write leaves the previous snapshot unchanged");
			Files.delete(tmp);
			final Path java = Path.of(System.getProperty("java.home"), "bin", "java");
			final Process child = new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
				PhantomLearningColdSnapshotTest.class.getName(), fresh.toString()).inheritIO().start();
			final boolean finished = child.waitFor(Duration.ofSeconds(15).toMillis(), TimeUnit.MILLISECONDS);
			if (!finished)
			{
				child.destroyForcibly();
			}
			check(finished && child.exitValue() == 0, "fresh child JVM verified snapshot and next decision");
			Files.writeString(legacy, """
				{"version":3,"learning":{"qTable":[{"k":"old","q":1,"u":1,"ts":3}],
				"spots":[{"k":"old-spot","v":90,"xp":9000,"adena":9000,"dr":0,"ts":42}]}}
				""");
			learning.clear();
			check(storage.load(legacy).valid() && learning.snapshotQTable().containsKey("old") && learning.snapshotSpotBandits().isEmpty(),
				"legacy unverifiable spot reward discarded, unrelated Q history preserved");
			Files.writeString(legacy, """
				{"version":4,"learning":{"qTable":[{"k":"kept","q":1,"u":1,"ts":3}],
				"trains":[{"arch":"WARLORD","size":500,"streak":6,"clears":0,"deaths":0,"partial":0}],
				"spots":[{"k":"corrupt","source":"observed-v4","v":1,"w":300,"xp":99,"adena":0,"dr":0,"ts":42}]}}
				""");
			check(storage.load(legacy).valid() && learning.snapshotQTable().containsKey("kept")
				&& learning.snapshotTrainProfiles().isEmpty() && learning.snapshotSpotBandits().isEmpty(),
				"invalid v4 entries cannot erase or contaminate healthy sections");
			System.out.println("Cold snapshot parent: " + passes + " passed, 0 failed");
		}
		finally
		{
			Files.deleteIfExists(tmp);
			Files.deleteIfExists(fresh);
			Files.deleteIfExists(legacy);
			Files.deleteIfExists(dir);
		}
	}

	private static void check(boolean ok, String step)
	{
		if (!ok)
		{
			throw new AssertionError(step);
		}
		passes++;
		System.out.println("PASS: " + step);
	}
}
