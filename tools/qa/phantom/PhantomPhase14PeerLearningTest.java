import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning.Context;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning.Recommendation;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning.Window;

public final class PhantomPhase14PeerLearningTest
{
	private static int checks;

	private static void check(boolean ok, String name)
	{
		if (!ok)
		{
			throw new AssertionError(name);
		}
		checks++;
		System.out.println("PASS: " + name);
	}

	public static void main(String[] args) throws Exception
	{
		final var model = new PhantomPeerLearning();
		final var fit = new Context(0, 55, 33, 150, 300);
		final var otherStage = new Context(1, 55, 33, 150, 300);
		final var otherBuff = new Context(0, 55, 33, 150, 301);
		final int learner = 10;
		final var spots = List.of("baseline", "peer");
		if (args.length > 0)
		{
			check(PhantomMemoryPersistence.getInstance().load(Path.of(args[0])).valid(), "native peer history JSON loaded after restart");
			check(PhantomPeerLearning.getInstance().compare(learner, fit, "baseline", spots, 2, System.currentTimeMillis()).kind() == Recommendation.ADOPT,
				"personal verified result was restored");
			return;
		}
		final long now = System.currentTimeMillis();
		model.observePeer(learner, 20, fit, fit, "peer", new Window(1, 60_000, 1800, 700, false), now);
		model.observePeer(learner, 20, fit, fit, "peer", new Window(2, 60_000, 2500, 700, false), now);
		model.observePeer(learner, 21, fit, otherStage, "peer", new Window(1, 60_000, 2200, 700, false), now);
		model.observePeer(learner, 22, fit, otherBuff, "peer", new Window(1, 60_000, 2200, 700, false), now);
		model.recordOwn(learner, fit, "baseline", new Window(1, 60_000, 1000, 500, false), now);
		model.recordOwn(learner, fit, "baseline", new Window(2, 60_000, 1100, 500, false), now);
		check(model.compare(learner, fit, "baseline", spots, 0, now).kind() == Recommendation.KEEP, "repeated or incompatible observations do not produce a trial");
		model.observePeer(learner, 21, fit, fit, "peer", new Window(2, 3000, 2400, 700, false), now);
		check(model.compare(learner, fit, "baseline", spots, 0, now).kind() == Recommendation.KEEP, "too short an observation is not evidence");
		model.observePeer(learner, 21, fit, fit, "peer", new Window(2, 60_000, 2400, 700, false), now);
		check(model.compare(learner, fit, "baseline", spots, 0, now).kind() == Recommendation.PROBE, "two distinct witnesses can propose a trial instead of claiming success");
		check(model.compare(learner, fit, "baseline", spots, 1, now).kind() == Recommendation.KEEP, "conventional trip retained");
		check(model.compare(learner, fit, "baseline", List.of("baseline"), 0, now).kind() == Recommendation.KEEP, "ineligible alternatives never selected");
		check(model.compare(11, fit, "baseline", spots, 4, now).kind() == Recommendation.KEEP, "a different learner does not inherit someone else's results");
		model.recordOwn(learner, fit, "peer", new Window(3, 60_000, 1800, 500, false), now);
		model.recordOwn(learner, fit, "peer", new Window(3, 60_000, 1950, 500, false), now);
		check(model.compare(learner, fit, "baseline", spots, 0, now).kind() == Recommendation.PROBE, "two windows in one visit are not two trials");
		model.recordOwn(learner, fit, "peer", new Window(4, 60_000, 2100, 550, false), now);
		check(model.compare(learner, fit, "baseline", spots, 2, now).kind() == Recommendation.ADOPT, "two personal visits outperform baseline at no cost loss");
		check(model.compare(learner, fit, "baseline", spots, 1, now).kind() == Recommendation.KEEP, "adoption is not permanent takeover");
		final var persistent = PhantomPeerLearning.getInstance();
		for (var snapshot : model.snapshot(now))
		{
			persistent.restore(snapshot, now);
		}
		final Path file = Files.createTempFile("phantom-peer-history", ".json");
		try
		{
			check(PhantomMemoryPersistence.getInstance().save(file), "verified evidence saved");
			final Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
				"-cp", System.getProperty("java.class.path"), PhantomPhase14PeerLearningTest.class.getName(), file.toString()).inheritIO().start();
			final boolean ended = child.waitFor(20, TimeUnit.SECONDS);
			if (!ended)
			{
				child.destroyForcibly();
			}
			check(ended && child.exitValue() == 0, "native cold load passed both checks");
		}
		finally
		{
			Files.deleteIfExists(file);
		}
		persistent.invalidateSpotEvidence(learner, fit, "peer");
		check(persistent.compare(learner, fit, "baseline", spots, 2, now).kind() == Recommendation.KEEP,
			"a death with unpriced supplies abandons the learned alternative");
		check(model.compare(learner, fit, "baseline", spots, 2, now).kind() == Recommendation.ADOPT,
			"invalidation only affects the history that received the death");
		final var negative = new PhantomPeerLearning();
		negative.observePeer(learner, 20, fit, fit, "peer", new Window(1, 60_000, 1800, 700, false), now);
		negative.observePeer(learner, 21, fit, fit, "peer", new Window(2, 60_000, 2400, 700, false), now);
		negative.recordOwn(learner, fit, "baseline", new Window(1, 60_000, 1000, 500, false), now);
		negative.recordOwn(learner, fit, "baseline", new Window(2, 60_000, 1100, 500, false), now);
		negative.recordOwn(learner, fit, "peer", new Window(3, 60_000, 1800, -100, false), now);
		negative.recordOwn(learner, fit, "peer", new Window(4, 60_000, 2100, -200, false), now);
		check(negative.compare(learner, fit, "baseline", spots, 0, now).kind() == Recommendation.KEEP, "higher XP gains do not hide worse adena outcomes");

		model.recordOwn(learner, fit, "peer", new Window(4, 3000, 0, -100, true), now);
		check(model.compare(learner, fit, "baseline", spots, 0, now).kind() == Recommendation.KEEP, "late death in the same visit disables adoption");
		check(model.compare(learner, fit, "baseline", spots, 0, now + 4L * 24 * 60 * 60_000).kind() == Recommendation.KEEP, "expired hypotheses no longer influence routing");
		System.out.println("Phase 14 peer learning: " + (checks + 2) + " passed, 0 failed");
	}
}
