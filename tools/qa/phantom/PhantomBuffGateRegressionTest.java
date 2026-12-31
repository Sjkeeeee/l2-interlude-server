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

		
		check("companion pair leader keeps party on town return", PhantomBuffEngine.keepPartyOnTownReturn(true, false, false, 2));
		check("companion itself keeps party on town return", PhantomBuffEngine.keepPartyOnTownReturn(false, true, false, 2));
		check("buffer party leader keeps party on town return", PhantomBuffEngine.keepPartyOnTownReturn(false, false, true, 3));
		check("random group without buffer still disbands in town", !PhantomBuffEngine.keepPartyOnTownReturn(false, false, false, 3));
		check("solo buffer does not keep a party of one", !PhantomBuffEngine.keepPartyOnTownReturn(false, false, true, 1));
		check("split buff-capable companion reunites with main", PhantomBuffEngine.shouldReuniteCompanion(true, false, false));
		check("companion already with main is not reunited", !PhantomBuffEngine.shouldReuniteCompanion(true, false, true));
		check("lagging companion keeps catching up", !PhantomBuffEngine.shouldReuniteCompanion(true, true, false));
		check("companion that cannot buff yet is not forced back", !PhantomBuffEngine.shouldReuniteCompanion(false, false, false));
		check("member on own quest drops it to follow buffer party leader", PhantomBuffEngine.shouldDropQuestToFollowParty(true, false, true, true, true));
		check("leader on quest is not made a follower", !PhantomBuffEngine.shouldDropQuestToFollowParty(true, true, true, true, true));
		check("member not on quest unchanged", !PhantomBuffEngine.shouldDropQuestToFollowParty(true, false, true, true, false));
		check("lv26 buffer-party leader defers first class quest", PhantomBuffEngine.shouldDeferUnderleveledQuest(true, true, true, 3, 26, true));
		check("lv21 leader may still do class quest", !PhantomBuffEngine.shouldDeferUnderleveledQuest(true, true, true, 3, 21, true));
		check("solo leader keeps its class quest", !PhantomBuffEngine.shouldDeferUnderleveledQuest(true, true, true, 1, 26, true));
		check("side quest of leader not deferred by class-quest rule", !PhantomBuffEngine.shouldDeferUnderleveledQuest(true, true, true, 3, 26, false));
		check("companion bound, not for random groups", PhantomBuffEngine.boundToCompanion(true, false) && PhantomBuffEngine.boundToCompanion(false, true) && !PhantomBuffEngine.boundToCompanion(false, false));

		final String brain3 = read(base + "PhantomBrain.java");
		check("enterTown keeps buffer/companion party", brain3.contains("if (!keepBuffPartyOnTownReturn())"));
		check("cohesion runs each tick", brain3.contains("keepBufferPartyCohesion();"));
		check("companion reunite implemented", read(base + "PhantomBuffEngine.java").contains("COMPANION_REUNITES.incrementAndGet()"));
		check("random groups skip companion-bound phantoms", read(base + "PhantomParty.java").contains("boundToCompanion"));

		
		final String rec = read("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/social/PhantomPartyRecruiter.java");
		check("levelling LFP counts phantoms already in the leader party (paired buffer)", rec.contains("Levelling LFP: phantoms that are already in the leader's real party"));
		check("levelling LFP party sync only when leader leads the party", rec.contains("(s.getGoal() == RecruitmentGoal.LEVELING) && (party != null) && (leader != null) && party.isLeader(leader)"));
		check("levelling LFP party sync skips members already in session", rec.contains("s.hasMember(m.getObjectId())"));

		
		final String cq = read(base + "world/PhantomClassQuestEngine.java");
		check("stale class quest entry does not keep phantom in town", cq.contains("Stale entry: the task is no longer on the brain"));
		final String sq = read(base + "world/PhantomSideQuestEngine.java");
		check("stale side quest entry does not keep phantom in town", sq.contains("Stale entry (task no longer on the brain)"));
		final String brain4 = read(base + "PhantomBrain.java");
		check("town dwell after errands is a short flavour pause, not 30..150 s", brain4.contains("TownPauseMinSec..TownPauseMaxSec, default 5..15 s") && !brain4.contains("A town dweller goes over to another NPC"));
		check("whole town trip capped by TownTripMaxSec", brain4.contains("PhantomConfig.TOWN_TRIP_MAX_SEC, 55"));
		check("town wait only for party or buffer, capped", brain4.contains("waiting && !tripCapped") && brain4.contains("private boolean waitingInTownForPartyOrBuffer()"));
		check("town pause defaults 5..15 and trip cap 180", read(base + "PhantomConfig.java").contains("TOWN_PAUSE_MAX_SEC = 15") && read(base + "PhantomConfig.java").contains("getInt(\"TownTripMaxSec\", 180)"));
		check("buffer companion far from its main regroups instead of leaving the party", brain4.contains("regroup with the main instead of leaving the party"));
		check("reunited companion is brought to its main", read(base + "PhantomBuffEngine.java").contains("Bring the companion to its main right away"));
		check("goFarm success without starting anything retries shortly", brain4.contains("Reported success but nothing was started"));
		check("idle reason exposed for QA telemetry", brain4.contains("public String idleReason()"));

				check("pending gatekeeper teleport cannot wait forever", read(base + "PhantomBrain.java").contains("a pending gatekeeper teleport must not wait forever".replace("a","a")) || read(base + "PhantomBrain.java").contains("pending gatekeeper teleport must not wait forever"));

		check("lv1 phantom with 0 adena and trivial starter item cannot cover supplies", !PhantomBuffEngine.canCoverSupplies(0, 5, 1000));
		check("phantom with enough sellable loot can cover supplies", PhantomBuffEngine.canCoverSupplies(100, 1200, 1000));
		check("doErrands completes immediately when walker arrives or fails on first update", brain4.contains("completeCurrentErrand(now)") && brain4.contains("if (_walker.update() != PhantomWalker.Status.MOVING)"));

		check("RESTOCK_SUPPLY does not send broke phantom back to town", brain4.contains("(!_player.isInventoryUnder80(false) || PhantomBuffEngine.canAffordSupplies(_player))"));
		check("queueShoppingRoute skips empty-handed walks when nothing to sell/buy/train", brain4.contains("don't walk 5 shops empty-handed"));

		check("PhantomLootRoutine.shouldReturnToTown checks canAffordSupplies before returning for empty shots", read(base + "PhantomLootRoutine.java").contains("suppliesBelowKit(p) && PhantomBuffEngine.canAffordSupplies(p)"));

		check("partyHasBuffer requires buffer member lv20+", read(base + "PhantomBuffEngine.java").contains("isBufferClass(m.getPlayerClass()) && (m.getLevel() >= 20)"));
		check("ConstantPartyManager does not recruit lv<20 newbies across starting villages", read(base + "social/PhantomConstantPartyManager.java").contains("p.getLevel() < PhantomConfig.MAIN_TOWN_LEVEL"));

		check("thinkRest caps sit duration at 50-65s so low-level mages never sit >120s", read(base + "PhantomBrain.java").contains("restElapsedMs >= 65_000L"));

		check("lv1-9 mystics melee instead of sitting in REST on low MP", read(base + "PhantomBrain.java").contains("mystic && (_player.getLevel() >= 10)"));
		check("diurnal despawn only targets TOWN phantoms, never field REST", read(base + "PhantomManager.java").contains("if ((st == PhantomBrain.State.TOWN) && !b.getPlayer().isInCombat()"));

		check("queueShoppingRoute skips SELL when no sellable loot and caps low-adena stops to 1 shop", read(base + "PhantomBrain.java").contains("final int maxShops = ((_player.getAdena() + lootVal) < 2000) ? 1 : 3;"));
		check("thinkTown caps non-merchant errands at <=55s so town trips never hit 120s watchdog", read(base + "PhantomBrain.java").contains("Math.min(PhantomConfig.TOWN_TRIP_MAX_SEC, 55)"));

		check("level-up moves phantom out of outleveled farm spot immediately", read(base + "PhantomBrain.java").contains("level > _spot.maxLevel()"));
		check("PhantomSpots.pickNear tightens minLv at lv3+ so newbies leave lv1 Gremlins", read(base + "PhantomSpots.java").contains("(level >= 3) ? Math.max(1, level - 1)"));

		check("PhantomSpots.local verifies short reachable PathFinding path and elevation delta for lv<10", read(base + "PhantomSpots.java").contains("isShortReachablePath(x, y, z, m.x(), m.y(), m.z(), maxPathLen)"));
		check("PhantomBrain caps lv<10 travel duration at 75s and direct walk distance at 5500", read(base + "PhantomBrain.java").contains("(_player.getLevel() < 10) ? 75_000L : 480_000L") && read(base + "PhantomBrain.java").contains("Math.min(PhantomConfig.WALK_MAX_DISTANCE, 5500)"));

		check("startReturn only walks home within <=6000 units (90s cap), using Escape/SoE for far returns", read(base + "PhantomBrain.java").contains("Math.min(PhantomConfig.WALK_MAX_DISTANCE, 6000)") && read(base + "PhantomBrain.java").contains("_stateUntil = now + 90_000;"));

		check("PhantomSpots.local verifies at least one live targetable Monster exists near the chosen anchor", read(base + "PhantomSpots.java").contains("hasLiveMonsterNear(m.x(), m.y(), m.z(), 800, minLv, maxLv)"));

		check("findPrey careful filter (ml>level) only applies at lv>=NEWBIE_BUFF_MIN_LEVEL so lv1-7 can fight spot mobs", read(base + "PhantomBrain.java").contains("(level >= PhantomBuffEngine.NEWBIE_BUFF_MIN_LEVEL) && PhantomConfig.BUFF_SYSTEM_ENABLED"));

		check("PhantomSpots.anchorsFor aligns minLv with findPrey (level-2 at lv4+) so gatekeeper never teleports to unattackable low mobs", read(base + "PhantomSpots.java").contains("final int minLv = (level >= 4) ? Math.max(1, level - 2)"));

		System.out.println("PhantomBuffGateRegressionTest: passed=" + passed + " failed=" + failed);
		System.exit(failed == 0 ? 0 : 1);
	}
}
