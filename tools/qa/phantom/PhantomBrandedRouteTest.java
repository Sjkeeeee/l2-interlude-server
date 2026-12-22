import org.l2jmobius.gameserver.custom.phantom.PhantomBrandedRoute;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.PartyRole;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentGoal;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentState;
import org.l2jmobius.gameserver.entity.Location;

public final class PhantomBrandedRouteTest
{
	private static int passed;

	public static void main(String[] args)
	{
		final var recruiter = PhantomPartyRecruiter.getInstance();
		final var room = PhantomBrandedRoute.room();
		check(PhantomBrandedRoute.isRoom(room), "selected interior hunt point is recognized");
		check(!PhantomBrandedRoute.isRoom(new Location(45808, 170304, -4979)), "native outside gate is not a combat room");
		check(!PhantomBrandedRoute.isRoom(new Location(42950, 143934, -5381)), "old Heretic outside point cannot acquire the Branded route");
		check(!PhantomBrandedRoute.canGather(null) && !PhantomCatacombTask.isLocalRoom(null, room), "missing actor cannot request or trigger entry");

		final var trip = recruiter.openSession(RecruitmentGoal.CATACOMB_TRAIN, 9101, "Lead", 44, PartyRole.PULLER, "Branded", 44, null, room, 1_000);
		check(trip.addMemberInternal(9102, PartyRole.HEALER, false), "healer slot");
		check(PhantomPartyRecruiter.evaluateSessionState(trip, 2_000) == RecruitmentState.RECRUITING, "puller and healer alone wait");
		check(trip.addMemberInternal(9103, PartyRole.BUFFER, false), "support slot");
		check(PhantomPartyRecruiter.evaluateSessionState(trip, 2_000) == RecruitmentState.RECRUITING, "support alone does not substitute damage");
		check(trip.removeMemberInternal(9103) && trip.addMemberInternal(9104, PartyRole.DD, false), "third slot may be damage");
		check(PhantomPartyRecruiter.evaluateSessionState(trip, 2_000) == RecruitmentState.LAUNCHING, "validated Branded trio is launchable");

		final var other = recruiter.openSession(RecruitmentGoal.CATACOMB_TRAIN, 9201, "Other", 44, PartyRole.PULLER, "Other", 44, null,
			new Location(42950, 143934, -5381), 1_000);
		other.addMemberInternal(9202, PartyRole.HEALER, false);
		other.addMemberInternal(9203, PartyRole.DD, false);
		check(PhantomPartyRecruiter.evaluateSessionState(other, 2_000) == RecruitmentState.RECRUITING, "unvalidated routes keep the four-member requirement");
		System.out.println("Branded route: " + passed + " passed, 0 failed");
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
