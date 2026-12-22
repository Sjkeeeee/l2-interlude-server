import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory.Pair;

public final class PhantomPhase13SocialMemoryTest
{
	private static final long DAY = 24 * 60 * 60 * 1000L;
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
		final Pair accepted = new Pair(1001, 2001);
		final Pair completed = new Pair(1001, 2002);
		if (args.length > 0)
		{
			check(PhantomMemoryPersistence.getInstance().load(Path.of(args[0])).valid(), "native JSON accepted in fresh JVM");
			final var loaded = PhantomSocialMemory.getInstance();
			check(loaded.hasPartyPlan(accepted, now) && loaded.preference(accepted, now) == 0.0, "active plan restored, without unearned trust");
			check(!loaded.hasPartyPlan(completed, now) && loaded.preference(completed, now) > 0.0, "proved clear restored with closed plan");
			check(loaded.recentCompletedTrades(completed, now) == 2, "confirmed trade history restored independently of party trust");
			check(loaded.checkInStatus(accepted, now) == PhantomSocialMemory.CheckIn.READY, "addressed check-in survives restart without automatic invitation");
			return;
		}
		final var memory = new PhantomSocialMemory(2);
		check(org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.parseCheckInMinutes("буду через 2 минуты") == 2
			&& org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.parseCheckInMinutes("не буду через 2 минуты") == 0, "explicit check-in only");
		check(memory.scheduleCheckIn(accepted, 2, now) && memory.checkInStatus(accepted, now + 60_000L) == PhantomSocialMemory.CheckIn.EARLY, "no early check-in");
		check(memory.checkInStatus(accepted, now + 120_000L) == PhantomSocialMemory.CheckIn.READY
			&& memory.checkInStatus(accepted, now + 240_000L) == PhantomSocialMemory.CheckIn.NONE
			&& memory.checkInStatus(completed, now + 120_000L) == PhantomSocialMemory.CheckIn.NONE, "ready interval, expiry and correct partner");
		memory.clearCheckIn(accepted);
		check(memory.checkInStatus(accepted, now + 120_000L) == PhantomSocialMemory.CheckIn.NONE, "accepted appointment consumed once");
		memory.recordPartyJoined(accepted, now);
		check(memory.hasPartyPlan(accepted, now) && memory.preference(accepted, now) == 0.0, "a native join is only a plan");
		check(!memory.hasPartyPlan(accepted, now + 16 * 60_000L) && memory.preference(accepted, now + 16 * 60_000L) == 0.0, "missed plan expires without blame");
		memory.recordPartyJoined(completed, now);
		check(memory.recordSharedClear(completed, now + 1, now + 2), "confirmed shared clear earns trust");
		check(!memory.hasPartyPlan(completed, now + 2) && memory.preference(completed, now + 2) > 0.0, "cleared group resolves only its own plan");
		check(!memory.recordSharedClear(completed, now + 1, now + 3), "duplicate clear ignored");
		check(memory.preference(new Pair(2002, 1001), now + 3) == 0.0, "relationship is directional");
		final double recent = memory.preference(completed, now + 3);
		final double aged = memory.preference(completed, now + 7 * DAY);
		check((aged > 0.0) && (aged < recent) && memory.preference(completed, now + 29 * DAY) == 0.0, "trust ages and expires");
		memory.recordPartyJoined(new Pair(1001, 2003), now + 4);
		check(memory.snapshot(now + 4).size() == 2 && !memory.hasPartyPlan(accepted, now + 4), "bounded memory evicts oldest pair");

		final var live = PhantomSocialMemory.getInstance();
		live.recordPartyJoined(accepted, now - 123_000);
		live.scheduleCheckIn(accepted, 2, now - 122_000);
		live.recordPartyJoined(completed, now - 1000);
		live.recordSharedClear(completed, now - 700, now - 500);
		live.recordCompletedTrade(completed, now - 400);
		live.recordCompletedTrade(completed, now - 350);
		check(live.recentCompletedTrades(completed, now) == 2 && live.recentCompletedTrades(completed, now + 29 * DAY) == 0,
			"trade observations age out separately");
		final Path path = Files.createTempFile("phantom-social", ".json");
		try
		{
			check(PhantomMemoryPersistence.getInstance().save(path), "saved with native memory serializer");
			final Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), PhantomPhase13SocialMemoryTest.class.getName(), path.toString()).inheritIO().start();
			final boolean finished = child.waitFor(20, TimeUnit.SECONDS);
			if (!finished)
			{
				child.destroyForcibly();
			}
			check(finished && child.exitValue() == 0, "five cold-load assertions passed");
		}
		finally
		{
			Files.deleteIfExists(path);
		}
		System.out.println("Phase 13 social memory: " + (checks + 5) + " passed, 0 failed");
	}
}
