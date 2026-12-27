import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals;
import org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals.Status;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;

public final class PhantomPhase15LifeGoalsTest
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
		final long now = System.currentTimeMillis();
		final int yaksa = 2503;
		final int spoiler = 55;
		final int actor = 1001;
		if (args.length > 0)
		{
			check(PhantomMemoryPersistence.getInstance().load(Path.of(args[0])).valid(), "native snapshot loaded in fresh JVM");
			final var loaded = PhantomLifeGoals.getInstance().get(actor);
			check(loaded != null && loaded.itemId() == yaksa && loaded.status() == Status.PURCHASED && loaded.paid() == 3600, "paid goal survives restart");
			check(loaded.quotedPrice() == 3550 && loaded.quotedAt() >= loaded.startedAt(), "observed price survives restart independently of the paid amount");
			return;
		}
		final var model = new PhantomLifeGoals();
		final var saving = model.update(actor, yaksa, spoiler, 1, 4000, 1000, false, now);
		check(saving.active() && !saving.permits(yaksa, 3600, 4599, 0), "does not spend protected supply reserve");
		check(saving.permits(yaksa, 3600, 4600, 1000) && !saving.permits(yaksa, 3600, 4600, 1200), "respects larger existing reserve");
		check(!saving.permits(yaksa, 4001, 10000, 0) && !saving.permits(171, 1000, 10000, 0), "refuses overpriced and unrelated offers");
		check(!model.purchasedAfterCommit(actor, 171, 800) && model.get(actor).active(), "unrelated purchase does not complete weapon goal");
		model.observePrice(actor, 171, 1400, now + 1000);
		check(model.get(actor).quotedPrice() == 0, "unrelated listing does not affect the goal");
		model.observePrice(actor, yaksa, 3900, now + 1000);
		model.observePrice(actor, yaksa, 3850, now + 1000);
		model.observePrice(actor, yaksa, 3860, now + 1000);
		check(model.get(actor).quotedPrice() == 3850 && model.get(actor).paid() == 0, "one scan retains the lowest seen quote without recording a purchase");
		model.observePrice(actor, yaksa, 3950, now + 1500);
		final var secondSession = model.update(actor, yaksa, spoiler, 1, 4000, 1000, false, now + 60_000);
		check(secondSession.startedAt() == now && secondSession.active() && secondSession.quotedPrice() == 3950, "repeat session preserves the goal and most recent quote");
		check(model.purchasedAfterCommit(actor, yaksa, 3600) && !model.purchasedAfterCommit(actor, yaksa, 3600), "paid completion is idempotent");
		check(model.update(actor, yaksa, spoiler, 1, 4000, 1000, true, now + 300_000).paid() == 3600, "owned-item check keeps actual purchase receipt");
		check(model.update(1002, yaksa, spoiler, 1, 4000, 1000, true, now).status() == Status.OWNED, "already-owned weapon is not reported as bought");
		model.update(1003, yaksa, spoiler, 1, 4000, 1000, false, now);
		check(model.update(1003, yaksa, spoiler, 1, 4000, 1000, false, now + 2L * 24 * 60 * 60_000).status() == Status.EXPIRED, "unfulfilled weapon plan does not lock equipment forever");
		check(model.update(1003, 171, spoiler, 2, 7000, 1200, false, now + 3L * 24 * 60 * 60_000).active(), "new stage can select a new target");

		final var live = PhantomLifeGoals.getInstance();
		live.update(actor, yaksa, spoiler, 1, 4000, 1000, false, now);
		live.observePrice(actor, yaksa, 3550, now);
		live.purchasedAfterCommit(actor, yaksa, 3600);
		final Path file = Files.createTempFile("phantom-weapon-goals", ".json");
		try
		{
			check(PhantomMemoryPersistence.getInstance().save(file), "saved with native memory serializer");
			final Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), PhantomPhase15LifeGoalsTest.class.getName(), file.toString()).inheritIO().start();
			final boolean ended = child.waitFor(20, TimeUnit.SECONDS);
			if (!ended)
			{
				child.destroyForcibly();
			}
			check(ended && child.exitValue() == 0, "three cold-load assertions passed");
		}
		finally
		{
			Files.deleteIfExists(file);
		}
		System.out.println("Phase 15 life goals: " + (checks + 3) + " passed, 0 failed");
	}
}
