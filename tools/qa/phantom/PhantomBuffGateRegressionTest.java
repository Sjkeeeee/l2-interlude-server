import java.nio.file.Files;
import java.nio.file.Path;

import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine;

/**
 * Unit checks for the live buff QA fixes: the pre-pull gate is not skipped by the lingering combat flag,
 * unarmed Orc Monk quest fights do not require soulshots, and buffer-party members resume following the leader.
 */
public final class PhantomBuffGateRegressionTest
{
	private static int passed = 0;
	private static int failed = 0;

	private static void check(String name, boolean cond)
	{
		if (cond)
		{
			passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			failed++;
			System.err.println("  [FAIL] " + name);
		}
	}

	private static String read(String rel) throws Exception
	{
		return Files.readString(Path.of(rel));
	}

	public static void main(String[] args) throws Exception
	{
		check("gate applies to a new pull while combat flag still set", PhantomBuffEngine.gateAppliesToAttack(false, false));
		check("gate applies when mob targets someone else and attacks", PhantomBuffEngine.gateAppliesToAttack(false, true));
		check("gate applies when mob targets us but is not attacking", PhantomBuffEngine.gateAppliesToAttack(true, false));
		check("defence against a mob attacking us is exempt", !PhantomBuffEngine.gateAppliesToAttack(true, true));

		check("shots required with a weapon", PhantomBuffEngine.shotsRequired(true, false));
		check("shots required with a weapon even on monk path", PhantomBuffEngine.shotsRequired(true, true));
		check("shots required when unarmed outside monk path", PhantomBuffEngine.shotsRequired(false, false));
		check("shots not required when unarmed on monk path", !PhantomBuffEngine.shotsRequired(false, true));

		check("member not following resumes follow", PhantomBuffEngine.shouldResumePartyFollow(true, false, false, false, true, true));
		check("leader does not follow itself", !PhantomBuffEngine.shouldResumePartyFollow(true, true, false, false, true, true));
		check("already following stays", !PhantomBuffEngine.shouldResumePartyFollow(true, false, true, false, true, true));
		check("own task is not interrupted", !PhantomBuffEngine.shouldResumePartyFollow(true, false, false, true, true, true));
		check("solo phantom unaffected", !PhantomBuffEngine.shouldResumePartyFollow(false, false, false, false, true, true));
		check("live leader party unaffected", !PhantomBuffEngine.shouldResumePartyFollow(true, false, false, false, false, true));
		check("party without buffer unaffected", !PhantomBuffEngine.shouldResumePartyFollow(true, false, false, false, true, false));

		final String base = "L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/";
		final String brain = read(base + "PhantomBrain.java");
		check("brain attack uses gateAppliesToAttack", brain.contains("PhantomBuffEngine.gateAppliesToAttack(gateMob.getTarget() == _player, gateMob.isAttackingNow())"));
		check("brain attack no longer exempts lingering combat flag", !brain.contains("(gateMob.getTarget() != _player) && !_player.isInCombat() && !safeFallbackPullAllowed"));
		check("class quest hunt uses gateAppliesToAttack", read(base + "world/PhantomClassQuestEngine.java").contains("gateAppliesToAttack(mob.getTarget() == player, mob.isAttackingNow())"));
		check("side quest hunt uses gateAppliesToAttack", read(base + "world/PhantomSideQuestEngine.java").contains("gateAppliesToAttack(mob.getTarget() == player, mob.isAttackingNow())"));
		check("brain resumes party follow", brain.contains("resumePartyFollow()"));
		check("follower restocks supplies in town", brain.contains("A follower in town restocks its own supplies"));
		check("phantom buffer party member does not drop follow when leader is far", brain.contains("stay in the party and travel to the leader's town"));

		final String brain2 = read(base + "PhantomBrain.java");
		check("main with own companion in party does not resume following another leader", brain2.contains("A main that owns a buffer companion leads its own pair"));
		check("main already following another leader returns to leading its pair", brain2.contains("leads its own pair instead of following another leader"));

		System.out.println("PhantomBuffGateRegressionTest: passed=" + passed + " failed=" + failed);
		System.exit(failed == 0 ? 0 : 1);
	}
}
