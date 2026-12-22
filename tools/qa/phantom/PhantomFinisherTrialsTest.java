import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials.Arm;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials.Context;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials.Result;

public class PhantomFinisherTrialsTest
{
	private static final Context MATCH = new Context(1, 27, 44, 20099, 5, 3, 4, 4, "matched gear, buffs, skills");
	private static final Context OTHER = new Context(0, 27, 44, 20099, 5, 3, 4, 4, "matched gear, buffs, skills");
	private static final Result USUAL = new Result(1_000, 30, 0);
	private static final Result CHEAPER = new Result(1_050, 20, 0);
	private static int passed;

	public static void main(String[] args)
	{
		final var t = new PhantomFinisherTrials();
		t.observe(10, 10, MATCH, 1_000);
		check(t.next(10, MATCH, 1_001) == null, "self is not a source");
		t.observe(10, 11, MATCH, 1_002);
		t.observe(10, 11, MATCH, 1_003);
		t.observe(10, 12, OTHER, 1_003);
		check(t.next(10, MATCH, 1_004) == null, "duplicate and different stage cannot authorize probe");
		t.observe(10, 12, MATCH, 1_004);
		check(t.next(13, MATCH, 1_005) == null, "observer evidence is not global");
		check(t.next(10, MATCH, 1_005) == Arm.USUAL, "two sources only allow baseline");
		t.finish(10, MATCH, Arm.USUAL, USUAL, 1_006);
		check(t.next(10, MATCH, 1_007) == Arm.PEER, "baseline first, then test one alternative");
		t.finish(10, MATCH, Arm.PEER, CHEAPER, 1_008);
		check(t.next(10, MATCH, 1_009) == Arm.USUAL, "one promising probe is not adoption");
		t.finish(10, MATCH, Arm.USUAL, USUAL, 1_010);
		check(t.next(10, MATCH, 1_011) == Arm.PEER, "second matched pair starts");
		t.finish(10, MATCH, Arm.PEER, CHEAPER, 1_012);
		check(t.next(10, MATCH, 1_013) == Arm.PEER && t.next(10, MATCH, 1_014) == Arm.PEER, "two cheaper safe finishers adopt locally");
		t.finish(10, MATCH, Arm.PEER, null, 1_015);
		check(t.next(10, MATCH, 1_016) == null, "failed finisher rolls back immediately");
		check(t.next(10, MATCH, 302_000) == Arm.USUAL, "retry starts at baseline, not inherited success");
		check(t.next(10, MATCH, 1_005 + PhantomFinisherTrials.TTL_MS) == null, "stale evidence expires");
		check(observeCosts(new Result(950, 30, 0)) == null, "negligible gain does not adopt");
		check(observeCosts(new Result(550, 20, 1)) == null, "cheaper and faster but took damage");
		check(observeCosts(new Result(1_120, 20, 0)) == null, "cheaper but unacceptably slower");
		check(observeCosts(new Result(870, 30, 0)) == Arm.PEER, "faster at same cost is valid");
		check(observeCosts(new Result(870, Double.NaN, 0)) == null, "bad metrics cannot train");
		System.out.println("Finisher trials: " + passed + " passed, 0 failed");
	}

	private static Arm observeCosts(Result result)
	{
		final var t = new PhantomFinisherTrials();
		t.observe(21, 22, MATCH, 1_000);
		t.observe(21, 23, MATCH, 1_000);
		for (int i = 0; i < 2; i++)
		{
			t.finish(21, MATCH, Arm.USUAL, USUAL, 1_001 + i * 2);
			t.finish(21, MATCH, Arm.PEER, result, 1_002 + i * 2);
		}
		return t.next(21, MATCH, 2_000);
	}

	private static void check(boolean ok, String step)
	{
		if (!ok)
		{
			throw new AssertionError(step);
		}
		passed++;
		System.out.println("PASS: " + step);
	}
}
