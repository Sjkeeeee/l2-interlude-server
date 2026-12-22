import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine.TrainProfile;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainEvidence;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainEvidence.End;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainEvidence.Outcome;

/** Outcome is about the specific encounter, not a disappearance or seen corpse. */
public final class PhantomTrainEvidenceTest
{
	private static int passes;
	private static final Object A = new Object();
	private static final Object B = new Object();
	private static final Object C = new Object();

	public static void main(String[] args)
	{
		var full = trio();
		check(full.nativeDeath(1, A, 3, true), "native party death recorded");
		check(!full.nativeDeath(1, A, 3, true), "duplicate callback rejected");
		full.nativeDeath(2, B, 3, true);
		full.nativeDeath(3, C, 3, true);
		check(full.finish(End.NORMAL).fullClear(), "3/3 of the same encounter completes");
		check(full.finish(End.NORMAL) == null, "finish once");
		var partial = trio();
		partial.nativeDeath(1, A, 3, true);
		final var outcome = partial.finish(End.NORMAL);
		check(outcome.outcome() == Outcome.PARTIAL_CLEAR && outcome.killed() == 1 && outcome.unconfirmed() == 2, "one death + two lost is partial");
		check(!partial.nativeDeath(2, B, 3, true), "late death after completion cannot train");
		var timeout = trio().finish(End.TIMEOUT);
		check(timeout.outcome() == Outcome.TIMEOUT && timeout.killed() == 0, "0/3 timeout");
		var foreign = trio();
		foreign.nativeDeath(1, A, 3, false);
		foreign.nativeDeath(2, B, 3, true);
		foreign.nativeDeath(3, C, 3, true);
		check(foreign.finish(End.NORMAL).outcome() == Outcome.FOREIGN_KILL && foreign.result().foreign() == 1
			&& foreign.result().killed() == 2, "outsider's kill invalidates full clear");
		var respawn = trio();
		check(!respawn.nativeDeath(1, A, 4, true) && !respawn.nativeDeath(1, new Object(), 3, true)
			&& respawn.partyKills() == 0, "same id with respawn generation or different object cannot credit old pull");
		check(!respawn.watch(1, A, 4, 3), "do not replace encounter life identity");
		check(trio().finish(End.MEMBER_DEATH).outcome() == Outcome.MEMBER_DEATH, "member death invalidates clean clear");
		check(trio().finish(End.PARTY_CHANGED).outcome() == Outcome.PARTY_CHANGED, "membership or leadership change aborts");
		check(trio().finish(End.LEADER_DEATH).outcome() == Outcome.LEADER_DEATH, "leader death distinct");
		check(trio().finish(End.RETREAT).outcome() == Outcome.RETREAT, "retreat distinct");
		var pending = new PhantomTrainEvidence();
		pending.watch(1, A, 3, 3);
		check(pending.pulledIds().isEmpty(), "cast request alone is not a pull");
		check(pending.nativeDeath(1, A, 3, true) && pending.pulledIds().contains(1), "native finishing hit before aggro poll is real contact");
		final var profile = new TrainProfile(5);
		for (int i = 0; i < 2; i++)
		{
			profile.recordOutcome(5, outcome.killed(), false, !outcome.fullClear(), 7);
		}
		check(profile.recommendedPullSize(7) == 5 && profile.trainsCleared() == 0, "partial outcomes do not reward learning");
		for (int i = 0; i < 2; i++)
		{
			profile.recordOutcome(5, 5, false, false, 7);
		}
		check(profile.recommendedPullSize(7) == 6 && profile.trainsCleared() == 2, "two full-sized clears reward learning");
		System.out.println("Train evidence: " + passes + " passed, 0 failed");
	}

	private static PhantomTrainEvidence trio()
	{
		var e = new PhantomTrainEvidence();
		e.watch(1, A, 3, 3);
		e.watch(2, B, 3, 3);
		e.watch(3, C, 3, 3);
		e.confirmAggro(1, A, 3);
		e.confirmAggro(2, B, 3);
		e.confirmAggro(3, C, 3);
		return e;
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
