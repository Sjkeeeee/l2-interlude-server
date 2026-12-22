import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainSession;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainState;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.ApplyIntent;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.PartyRole;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentGoal;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentSession;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentState;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.BossCandidate;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Standalone verification suite for Phase 9:
 * - PhantomTrainFarmer: 5-state Destroyer/Warlord AoE train lifecycle, anti-KS guard,
 *   healer limit-prep hold (true at 25% HP, false at 14% emergency or outside LIMIT_PREP),
 *   and adaptive pull size learning via PhantomLearningEngine (shrink after death, grow after smooth clears).
 * - PhantomPartyRecruiter: role-slot tracking, authentic RU/EN shout text naming exact RB + missing roles,
 *   live player + / +биш / inv matching & <=19 party level gap validation, solo phantom staggered join,
 *   minimum-viable launch transition into RB/Catacomb handoff, timeout cancellation, and production invariants.
 */
public final class PhantomPhase9TrainsLfpTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("  PASS: " + name);
		}
		else
		{
			failed++;
			System.out.println("  FAIL: " + name + " -> " + detail);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phase 9 Destroyer/Warlord Trains & Dynamic LFP Recruitment Test ===");
		PhantomConfig.LEARNING_ENABLED = true;
		PhantomConfig.TRAIN_FARMING_ENABLED = true;
		PhantomConfig.TRAIN_MAX_PULL_SIZE = 7;
		PhantomConfig.DYNAMIC_LFP_ENABLED = true;
		PhantomConfig.DYNAMIC_LFP_MAX_OPEN = 3;
		
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		final PhantomTrainFarmer tf = PhantomTrainFarmer.getInstance();
		final PhantomPartyRecruiter lfp = PhantomPartyRecruiter.getInstance();
		le.clear();
		tf.clear();
		lfp.clear();
		
		// =====================================================================
		// Part A: PhantomTrainFarmer
		// =====================================================================
		check("Class eligibility (Destroyer/Titan/Raider/Warlord/Dreadnought)",
			PhantomTrainFarmer.isTrainEligible(PlayerClass.ORC_RAIDER)
				&& PhantomTrainFarmer.isTrainEligible(PlayerClass.DESTROYER)
				&& PhantomTrainFarmer.isTrainEligible(PlayerClass.TITAN)
				&& PhantomTrainFarmer.isTrainEligible(PlayerClass.WARLORD)
				&& PhantomTrainFarmer.isTrainEligible(PlayerClass.DREADNOUGHT)
				&& !PhantomTrainFarmer.isTrainEligible(PlayerClass.BISHOP)
				&& !PhantomTrainFarmer.isTrainEligible(PlayerClass.HAWKEYE),
			"Unexpected class eligibility result");
		
		// Anti-KS guard
		check("Anti-KS accepts free live mob",
			PhantomTrainFarmer.isMobEligibleForTrain(true, false, true, 0, false, 1001, Set.of(1001, 1002), false),
			"Should accept free non-raid mob");
		check("Anti-KS skips mob targeting a live player outside party",
			!PhantomTrainFarmer.isMobEligibleForTrain(true, false, true, 9999, true, 1001, Set.of(1001, 1002), false),
			"Must NOT pull mob owned by a live player");
		check("Anti-KS skips raid boss / minion",
			!PhantomTrainFarmer.isMobEligibleForTrain(true, true, true, 0, false, 1001, Set.of(1001), false),
			"Must NOT pull raid boss or raid minion");
		check("Anti-KS skips mob claimed by another phantom",
			!PhantomTrainFarmer.isMobEligibleForTrain(true, false, true, 0, false, 1001, Set.of(1001), true),
			"Must NOT pull mob claimed by another phantom");
		
		// Full 5-state Destroyer train lifecycle: PULLING -> CORNERING -> LIMIT_PREP -> AOE_BURN -> LOOT_REST -> done
		final long t0 = 1_000_000L;
		final TrainSession destr = tf.startSession(5001, PlayerClass.DESTROYER, new Location(45000, 124000, -5400), t0);
		check("Initial state is PULLING with targetPullSize=7",
			(destr.getState() == TrainState.PULLING) && (destr.getTargetPullSize() == 7),
			"state=" + destr.getState() + " target=" + destr.getTargetPullSize());
		
		for (int i = 1; i <= 7; i++)
		{
			destr.addPulledMob(80000 + i);
		}
		final TrainState s1 = PhantomTrainFarmer.evaluateNextState(destr, t0 + 4000L, 7, false, 95.0, true);
		check("PULLING -> CORNERING once target pull size reached", s1 == TrainState.CORNERING, "got=" + s1);
		destr.transition(s1, t0 + 4000L);
		
		final TrainState s2 = PhantomTrainFarmer.evaluateNextState(destr, t0 + 7000L, 7, true, 65.0, true);
		check("CORNERING -> LIMIT_PREP for Destroyer with Frenzy ready", s2 == TrainState.LIMIT_PREP, "got=" + s2);
		destr.transition(s2, t0 + 7000L);
		
		// Healer coordination during LIMIT_PREP
		check("Healer holds heal during LIMIT_PREP at 25% HP",
			tf.shouldHoldHealForLimitPrep(5001, 25.0),
			"Should hold heal at 25% HP in LIMIT_PREP");
		check("Healer DOES NOT hold heal at 14% emergency HP",
			!tf.shouldHoldHealForLimitPrep(5001, 14.0),
			"Must emergency-heal Destroyer at <= 16% HP");
		
		// Reaching 28% opens the cast window; only a confirmed effect starts the buffed burn.
		destr.observeLimitEffect(true, false, false);
		final TrainState s3 = PhantomTrainFarmer.evaluateNextState(destr, t0 + 9500L, 7, true, 28.0, true);
		check("LIMIT_PREP -> AOE_BURN after Frenzy is present", s3 == TrainState.AOE_BURN, "got=" + s3);
		destr.transition(s3, t0 + 9500L);
		
		check("Healer DOES NOT hold heal outside LIMIT_PREP (in AOE_BURN)",
			!tf.shouldHoldHealForLimitPrep(5001, 25.0),
			"Should allow healing normally during AOE_BURN");
		
		// All mobs cleared (confirmed deaths) -> LOOT_REST -> null (finished)
		for (int i = 1; i <= 7; i++)
		{
			destr.recordMobKilled(80000 + i);
		}
		final TrainState s4 = PhantomTrainFarmer.evaluateNextState(destr, t0 + 22000L, 0, true, 48.0, false);
		check("AOE_BURN -> LOOT_REST when all pulled mobs dead", s4 == TrainState.LOOT_REST, "got=" + s4);
		destr.transition(s4, t0 + 22000L);
		
		final TrainState s5 = PhantomTrainFarmer.evaluateNextState(destr, t0 + 27000L, 0, true, 88.0, false);
		check("LOOT_REST completes cleanly (returns null)", s5 == null, "got=" + s5);
		tf.completeSessionForTest(5001, 7, 27000L, false);
		
		// Warlord skips LIMIT_PREP and goes straight CORNERING -> AOE_BURN
		final TrainSession wl = tf.startSession(5002, PlayerClass.WARLORD, new Location(45100, 124100, -5400), t0);
		for (int i = 1; i <= 7; i++)
		{
			wl.addPulledMob(81000 + i);
		}
		wl.transition(TrainState.CORNERING, t0 + 3000L);
		final TrainState wlNext = PhantomTrainFarmer.evaluateNextState(wl, t0 + 5000L, 7, true, 80.0, true);
		check("Warlord transitions CORNERING -> AOE_BURN directly (no LIMIT_PREP)", wlNext == TrainState.AOE_BURN, "got=" + wlNext);
		tf.completeSessionForTest(5002, 7, 20000L, false);
		
		// Adaptive pull size learning via PhantomLearningEngine
		final int beforeDeath = le.getRecommendedTrainSize("DESTROYER", 7);
		le.recordTrainOutcome("DESTROYER", 7, 2, 18000L, true);
		le.recordTrainOutcome("DESTROYER", 6, 2, 15000L, true);
		final int afterDeaths = le.getRecommendedTrainSize("DESTROYER", 7);
		final double raisedLimitPct = le.getLimitPrepHpThresholdPct("DESTROYER");
		check("Adaptive train size shrinks after train deaths (7 -> 5)",
			(beforeDeath == 7) && (afterDeaths == 5),
			"before=" + beforeDeath + " after=" + afterDeaths);
		check("Limit prep threshold adapts conservatively up to Interlude <= 30% cap (26% -> 30%)",
			(raisedLimitPct >= 29.5) && (raisedLimitPct <= 30.0),
			"limitPct=" + raisedLimitPct);
		
		// Clean clears grow train size back up (5 -> 6 -> 7)
		le.recordTrainOutcome("DESTROYER", 5, 5, 22000L, false);
		le.recordTrainOutcome("DESTROYER", 5, 5, 21000L, false);
		final int after2Clears = le.getRecommendedTrainSize("DESTROYER", 7);
		le.recordTrainOutcome("DESTROYER", 6, 6, 23000L, false);
		le.recordTrainOutcome("DESTROYER", 6, 6, 24000L, false);
		final int after4Clears = le.getRecommendedTrainSize("DESTROYER", 7);
		check("Adaptive train size grows after smooth clears (5 -> 6 -> 7)",
			(after2Clears == 6) && (after4Clears == 7),
			"after2=" + after2Clears + " after4=" + after4Clears);
		
		check("TrainFarmer telemetry format",
			tf.stats().contains("trains[") && tf.stats().contains("started=") && tf.stats().contains("cleared="),
			tf.stats());
		
		// =====================================================================
		// Part B: PhantomPartyRecruiter
		// =====================================================================
		final BossCandidate rb = new BossCandidate(25060, "Unrequited Kael", 24, 52000, 145000, -3500, true, false);
		final RecruitmentSession rbSess = lfp.openSession(RecruitmentGoal.RAID_BOSS, 7001, "KaelLeader", 25, PartyRole.DD, rb.name(), rb.level(), rb, new Location(rb.x(), rb.y(), rb.z()), t0);
		
		// Role slots & shout text
		final Map<PartyRole, Integer> missing0 = rbSess.getMissingRoles();
		check("RB session tracks missing TANK/HEALER/BUFFER/DD roles",
			(missing0.getOrDefault(PartyRole.TANK, 0) == 1)
				&& (missing0.getOrDefault(PartyRole.HEALER, 0) == 1)
				&& (missing0.getOrDefault(PartyRole.BUFFER, 0) == 1)
				&& (missing0.getOrDefault(PartyRole.DD, 0) == 2),
			"missing=" + missing0);
		
		final String shoutRu = PhantomPartyRecruiter.buildShoutText(rbSess, true);
		final String shoutEn = PhantomPartyRecruiter.buildShoutText(rbSess, false);
		check("RU shout names exact RB, level & missing roles",
			shoutRu.contains("Unrequited Kael") && shoutRu.contains("(24)") && shoutRu.contains("+танк") && shoutRu.contains("+биш"),
			shoutRu);
		check("EN shout names exact RB, level & missing roles",
			shoutEn.contains("Unrequited Kael") && shoutEn.contains("(24)") && shoutEn.contains("+tank") && shoutEn.contains("+healer"),
			shoutEn);
		
		// Apply intent parser
		final ApplyIntent iPlus = PhantomPartyRecruiter.parseApplyIntent("+");
		final ApplyIntent iBish = PhantomPartyRecruiter.parseApplyIntent("+биш");
		final ApplyIntent iInv = PhantomPartyRecruiter.parseApplyIntent("inv");
		final ApplyIntent iNoise = PhantomPartyRecruiter.parseApplyIntent("продаю соски д грейд дешево в гиране");
		check("Chat + / +биш / inv intent parsing & noise rejection",
			iPlus.matched() && (iPlus.requestedRole() == null)
				&& iBish.matched() && (iBish.requestedRole() == PartyRole.HEALER)
				&& iInv.matched()
				&& !iNoise.matched(),
			"plus=" + iPlus + " bish=" + iBish + " inv=" + iInv + " noise=" + iNoise);
		
		// Party level gap validation (<= 19)
		check("Rejects live applicant with >19 level gap",
			lfp.tryMatchLiveApplicant(9001, 55, PlayerClass.BISHOP, "+биш", t0 + 1000L) == null,
			"Level 55 should not join Lv 24 RB party");
		
		// Live player +биш creates pending invite first, then joins ONLY upon real Party confirmation!
		final RecruitmentSession mLive = lfp.tryMatchLiveApplicant(9002, 26, PlayerClass.CLERIC, "+биш", t0 + 2000L);
		final boolean pendingBeforeConfirm = (mLive == rbSess) && rbSess.hasPendingLiveInvite(9002) && !rbSess.hasMember(9002) && (lfp.liveJoined.get() == 0);
		final boolean confirmed = lfp.confirmLiveApplicantJoined(rbSess, 9002);
		check("Live player +биш stays pending until Party confirmation, then joins RB session",
			pendingBeforeConfirm && confirmed && rbSess.hasMember(9002) && (rbSess.missingCountFor(PartyRole.HEALER) == 0) && (lfp.liveJoined.get() == 1),
			"pending=" + pendingBeforeConfirm + " confirmed=" + confirmed + " liveJoined=" + lfp.liveJoined.get());
		
		// Shout updates dynamically after healer joined (no longer asks for +биш!)
		final String shoutAfterHealer = PhantomPartyRecruiter.buildShoutText(rbSess, true);
		check("Updated shout drops filled +биш role and still asks for +танк",
			!shoutAfterHealer.contains("+биш") && shoutAfterHealer.contains("+танк"),
			shoutAfterHealer);
		
		// Solo phantoms join as TANK and BUFFER -> reaches minimum viable 4-member composition (DD + HEALER + TANK + BUFFER) -> LAUNCHING!
		rbSess.addMemberInternal(7002, PartyRole.TANK, false);
		rbSess.addMemberInternal(7003, PartyRole.BUFFER, false);
		final RecruitmentState evalLaunch = PhantomPartyRecruiter.evaluateSessionState(rbSess, t0 + 15_000L);
		check("Reaches minimum viable composition and transitions to LAUNCHING",
			rbSess.hasCoreComposition() && (evalLaunch == RecruitmentState.LAUNCHING),
			"size=" + rbSess.memberCount() + " eval=" + evalLaunch);
		
		// Timeout cancellation when not enough players join
		final RecruitmentSession cataSess = lfp.openSession(RecruitmentGoal.CATACOMB_TRAIN, 7101, "DestroPL", 35, PartyRole.PULLER, "Катакомбы Еретиков", 35, null, new Location(42950, 143934, -5381), t0);
		final String cataShout = PhantomPartyRecruiter.buildShoutText(cataSess, true);
		check("Catacomb AoE shout names Catacomb and missing roles",
			cataShout.contains("Катакомбы Еретиков") && cataShout.contains("+биш"),
			cataShout);
		final RecruitmentState evalCancel = PhantomPartyRecruiter.evaluateSessionState(cataSess, t0 + PhantomPartyRecruiter.RECRUIT_TIMEOUT_MS + 1000L);
		check("Under-filled session cancels cleanly on timeout",
			evalCancel == RecruitmentState.CANCELLED,
			"got=" + evalCancel);
		
		check("PartyRecruiter telemetry format",
			lfp.stats().contains("lfp[open=") && lfp.stats().contains("formed=") && lfp.stats().contains("liveJoined="),
			lfp.stats());
		
		// =====================================================================
		// Part C: Production Invariants Check
		// =====================================================================
		final String phantomIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		check("Phantom.ini preserves Enabled = True & AutoSpawnCount = 60 & Phase 9 keys",
			phantomIni.contains("Enabled = True")
				&& phantomIni.contains("AutoSpawnCount = 60")
				&& phantomIni.contains("TrainFarmingEnabled = True")
				&& phantomIni.contains("DynamicLfpEnabled = True"),
			"Phantom.ini invariant check failed");
		
		System.out.println("====================================================");
		check("A local catacomb handoff cannot pull with fewer than three members, no healer sight or low healer MP",
			!org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask.readyForFirstPull(2, true, 0.9)
				&& !org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask.readyForFirstPull(4, false, 0.9)
				&& !org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask.readyForFirstPull(4, true, 0.349), "room readiness");
		check("Gathered native party and visible healer with 35% MP permit the first pull",
			org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask.readyForFirstPull(3, true, 0.35), "room readiness boundary");

		System.out.println("Phase 9 Tests: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
