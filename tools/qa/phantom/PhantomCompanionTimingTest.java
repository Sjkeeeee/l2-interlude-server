import java.util.Map;
import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.WaitFallback;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.PartyRole;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentGoal;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentSession;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentState;

/** Early buffer companion timing, level-gap keeping and LFP recruiter integration. */
public class PhantomCompanionTimingTest
{
	private static int _passed = 0;
	private static int _failed = 0;

	private static void check(String name, boolean cond)
	{
		if (cond)
		{
			_passed++;
		}
		else
		{
			_failed++;
			System.out.println("FAIL: " + name);
		}
	}

	public static void main(String[] args)
	{
		check("default create level is 15", PhantomConfig.BUFFER_ALT_CREATE_LEVEL == 15);
		check("fresh lv1 main gets companion immediately", PhantomBuffEngine.shouldCreateCompanion(1, true, 15, true));
		check("fresh main without slot waits", !PhantomBuffEngine.shouldCreateCompanion(1, true, 15, false));
		check("solo main lv10 not yet", !PhantomBuffEngine.shouldCreateCompanion(10, false, 15, true));
		check("solo main lv15 yes", PhantomBuffEngine.shouldCreateCompanion(15, false, 15, true));
		check("solo main lv26 yes", PhantomBuffEngine.shouldCreateCompanion(26, false, 15, true));
		check("configurable level 18", !PhantomBuffEngine.shouldCreateCompanion(17, false, 18, true) && PhantomBuffEngine.shouldCreateCompanion(18, false, 18, true));
		check("no slot no companion", !PhantomBuffEngine.shouldCreateCompanion(20, false, 15, false));

		check("party xp cutoff is 20", PhantomBuffEngine.PARTY_XP_MAX_LEVEL_GAP == 20);
		check("lv15 main with lv1 companion shares xp", PhantomBuffEngine.sharesPartyXp(15, 1, PhantomBuffEngine.PARTY_XP_MAX_LEVEL_GAP));
		check("gap 20 shares", PhantomBuffEngine.sharesPartyXp(40, 20, 20));
		check("gap 21 does not share", !PhantomBuffEngine.sharesPartyXp(41, 20, 20));
		check("companion 3 below stays in party", !PhantomBuffEngine.companionNeedsCatchUp(20, 17, PhantomBuffEngine.COMPANION_CATCHUP_GAP));
		check("companion 6 below catches up solo", PhantomBuffEngine.companionNeedsCatchUp(20, 14, PhantomBuffEngine.COMPANION_CATCHUP_GAP));
		check("catch-up gap keeps within xp cutoff", PhantomBuffEngine.COMPANION_CATCHUP_GAP < PhantomBuffEngine.PARTY_XP_MAX_LEVEL_GAP);

		check("safe farm when self-buffs and potions ok", PhantomBuffEngine.waitFallback(true, true, true) == WaitFallback.SAFE_FARM);
		check("sell loot when not safe", PhantomBuffEngine.waitFallback(false, true, false) == WaitFallback.SELL);
		check("dwarf crafts", PhantomBuffEngine.waitFallback(false, false, true) == WaitFallback.CRAFT);
		check("otherwise guide", PhantomBuffEngine.waitFallback(false, false, false) == WaitFallback.GUIDE);
		check("safe mob 5 below", PhantomBuffEngine.safeFallbackMob(15, 20));
		check("mob 4 below not safe", !PhantomBuffEngine.safeFallbackMob(16, 20));

		final PhantomPartyRecruiter rec = PhantomPartyRecruiter.getInstance();
		final Map<PartyRole, Integer> slots = PhantomPartyRecruiter.defaultLevelingSlots();
		check("leveling slots need a buffer", slots.getOrDefault(PartyRole.BUFFER, 0) >= 1);
		final RecruitmentSession s = rec.openSession(RecruitmentGoal.LEVELING, 900001, "Main", 27, PartyRole.DD, "levelling", 27, null, null, 1000L);
		check("leveling session created", (s != null) && (s.getGoal() == RecruitmentGoal.LEVELING));
		check("leader alone is not core", !s.hasCoreComposition());
		check("buffer is missing", s.missingCountFor(PartyRole.BUFFER) == 1);
		s.addMemberInternal(900002, PartyRole.DD, false);
		check("dd without buffer is not core", !s.hasCoreComposition());
		s.addMemberInternal(900003, PartyRole.BUFFER, false);
		check("buffer makes levelling party core", s.hasCoreComposition());
		check("core launches", PhantomPartyRecruiter.evaluateSessionState(s, 2000L) == RecruitmentState.LAUNCHING);
		final String shout = PhantomPartyRecruiter.buildShoutText(s, false);
		check("leveling shout is LFP", shout.startsWith("LFP 27+"));
		final RecruitmentSession lone = rec.openSession(RecruitmentGoal.LEVELING, 900010, "Solo", 30, PartyRole.DD, "levelling", 30, null, null, 0L);
		check("timeout cancels empty leveling session", PhantomPartyRecruiter.evaluateSessionState(lone, PhantomPartyRecruiter.RECRUIT_TIMEOUT_MS) == RecruitmentState.CANCELLED);

		check("lagging companion idle in town is sent hunting", PhantomBuffEngine.companionShouldHuntAlone(true, false, false, false));
		check("lagging companion resting in town is sent hunting", PhantomBuffEngine.companionShouldHuntAlone(false, true, false, false));
		check("lagging companion already farming/travelling is left alone", !PhantomBuffEngine.companionShouldHuntAlone(false, false, false, false));
		check("following companion is not sent off alone", !PhantomBuffEngine.companionShouldHuntAlone(true, false, true, false));
		check("dead companion is not sent hunting", !PhantomBuffEngine.companionShouldHuntAlone(true, false, false, true));
		check("brain town/rest count as idle", org.l2jmobius.gameserver.custom.phantom.PhantomBrain.isIdleTownState(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.TOWN) && !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.isIdleTownState(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.FARM));

		System.out.println("PhantomCompanionTimingTest: " + _passed + " passed, " + _failed + " failed");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
