import org.l2jmobius.gameserver.custom.phantom.PhantomBrandedRoute;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombRoute;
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
		final var heretic = PhantomCatacombRoute.forSpot("cata-heretic");
		check(heretic == PhantomCatacombRoute.HERETIC && PhantomCatacombRoute.forRoom(heretic.room()) == heretic, "Heretic uses its stock interior room");
		check(PhantomCatacombRoute.forRoom(new Location(42608, 143952, -5379)) == null, "Heretic surface Ziggurat is not a combat room");
		final String[] upperSpots = { "cata-apostate", "cata-witch", "cata-dark-omens", "cata-forbidden-path" };
		final PhantomCatacombRoute[] upperRoutes = { PhantomCatacombRoute.APOSTATE, PhantomCatacombRoute.WITCH,
			PhantomCatacombRoute.DARK_OMENS, PhantomCatacombRoute.FORBIDDEN_PATH };
		for (int index = 0; index < upperSpots.length; index++)
		{
			final var route = upperRoutes[index];
			check(PhantomCatacombRoute.forSpot(upperSpots[index]) == route && PhantomCatacombRoute.forRoom(route.room()) == route,
				"registered interior room for " + upperSpots[index]);
		}
		check(PhantomCatacombRoute.forSpot("necro-ascetic") == null, "an unverified stock gate does not opt into automation");
		check(heretic.approachExit(null, null) == PhantomCatacombRoute.Passage.DENIED, "exit rejects a missing actor");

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
		final var hereticTrip = recruiter.openSession(RecruitmentGoal.CATACOMB_TRAIN, 9301, "OrcRaider", 38, PartyRole.PULLER,
			"Heretic", 38, null, heretic.room(), 1_000);
		check(hereticTrip.addMemberInternal(9302, PartyRole.HEALER, false) && hereticTrip.addMemberInternal(9303, PartyRole.DD, false),
			"Heretic trio registered");
		check(PhantomPartyRecruiter.evaluateSessionState(hereticTrip, 2_000) == RecruitmentState.RECRUITING, "Heretic still requires four");
		check(hereticTrip.addMemberInternal(9304, PartyRole.BUFFER, false) && PhantomPartyRecruiter.evaluateSessionState(hereticTrip, 2_000) == RecruitmentState.LAUNCHING,
			"four-member Heretic party has the required roles");
		final var darkOmens = recruiter.openSession(RecruitmentGoal.CATACOMB_TRAIN, 9401, "Leader", 76, PartyRole.PULLER,
			"Dark Omens", 76, null, PhantomCatacombRoute.DARK_OMENS.room(), 1_000);
		darkOmens.addMemberInternal(9402, PartyRole.HEALER, false);
		darkOmens.addMemberInternal(9403, PartyRole.BUFFER, false);
		darkOmens.addMemberInternal(9404, PartyRole.DD, false);
		check(PhantomPartyRecruiter.evaluateSessionState(darkOmens, 2_000) == RecruitmentState.RECRUITING,
			"S route holds for the second damage dealer");
		check(darkOmens.addMemberInternal(9405, PartyRole.DD, false) && PhantomPartyRecruiter.evaluateSessionState(darkOmens, 2_000) == RecruitmentState.LAUNCHING,
			"the complete S roster can launch");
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
