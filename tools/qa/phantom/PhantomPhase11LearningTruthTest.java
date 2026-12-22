import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain.SpotProfitabilitySample;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainSession;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainState;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.ApplyIntent;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.PartyRole;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentGoal;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentSession;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentState;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.BossCandidate;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Phase 11 QA Test Suite: Self-Learning Truthfulness, Recruiter/Train Bug Fixes & Default-ON Phantoms.
 * Reproduces all 6 post-Phase-10 audit bugs and verifies each fix end-to-end.
 */
public final class PhantomPhase11LearningTruthTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			failed++;
			System.out.println("  [FAIL] " + name + " :: " + detail);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phase 11: Self-Learning Truthfulness & Default-ON Verification ===");
		PhantomConfig.LEARNING_ENABLED = true;
		PhantomConfig.TRAIN_FARMING_ENABLED = true;
		PhantomConfig.DYNAMIC_LFP_ENABLED = true;
		PhantomConfig.TRAIN_MAX_PULL_SIZE = 7;
		
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		final PhantomTrainFarmer tf = PhantomTrainFarmer.getInstance();
		final PhantomPartyRecruiter lfp = PhantomPartyRecruiter.getInstance();
		le.clear();
		tf.clear();
		lfp.clear();
		
		// =====================================================================
		// Bug #1: PhantomPartyRecruiter Parser, Pending Invites & Live Guard
		// =====================================================================
		final ApplyIntent a1 = PhantomPartyRecruiter.parseApplyIntent("+биш 52");
		final ApplyIntent a2 = PhantomPartyRecruiter.parseApplyIntent("+ биш 52");
		final ApplyIntent a3 = PhantomPartyRecruiter.parseApplyIntent("не инвайт");
		final ApplyIntent a4 = PhantomPartyRecruiter.parseApplyIntent("+танк +биш на РБ 60+");
		final ApplyIntent a5 = PhantomPartyRecruiter.parseApplyIntent("го");
		final ApplyIntent a6 = PhantomPartyRecruiter.parseApplyIntent("не надо пати, я соло");
		final ApplyIntent a7 = PhantomPartyRecruiter.parseApplyIntent("собираем +танк +биш в каты");
		final ApplyIntent a8 = PhantomPartyRecruiter.parseApplyIntent("+ танк 58");
		
		check("Bug #1a: '+биш 52' -> HEALER", a1.matched() && (a1.requestedRole() == PartyRole.HEALER), "got=" + a1);
		check("Bug #1b: '+ биш 52' (space after +) -> HEALER, NOT DD", a2.matched() && (a2.requestedRole() == PartyRole.HEALER), "got=" + a2);
		check("Bug #1c: 'не инвайт' -> NONE (negation rejected)", !a3.matched(), "got=" + a3);
		check("Bug #1d: '+танк +биш на РБ 60+' -> NONE (other PL shout rejected)", !a4.matched(), "got=" + a4);
		check("Bug #1e: bare 'го' -> NONE", !a5.matched(), "got=" + a5);
		check("Bug #1f: 'не надо пати, я соло' -> NONE", !a6.matched(), "got=" + a6);
		check("Bug #1g: 'собираем +танк +биш в каты' -> NONE", !a7.matched(), "got=" + a7);
		check("Bug #1h: '+ танк 58' -> TANK", a8.matched() && (a8.requestedRole() == PartyRole.TANK), "got=" + a8);
		
		final long t0 = 1_000_000L;
		final BossCandidate rb = new BossCandidate(25119, "Messenger of Fairy Queen Berun", 50, 50000, 140000, -3500, true, false);
		final RecruitmentSession sess = lfp.openSession(RecruitmentGoal.RAID_BOSS, 1001, "PL_Tank", 52, PartyRole.TANK, rb.name(), rb.level(), rb, new Location(rb.x(), rb.y(), rb.z()), t0);
		sess.addMemberInternal(1002, PartyRole.BUFFER, false);
		sess.addMemberInternal(1003, PartyRole.DD, false);
		
		// Live player writes "+ биш 52" -> MUST remain PENDING (not joined!), liveJoined == 0, session MUST NOT launch!
		final RecruitmentSession matched = lfp.tryMatchLiveApplicant(9991, 52, PlayerClass.BISHOP, "+ биш 52", t0 + 5_000L);
		final RecruitmentState stateBeforeAccept = PhantomPartyRecruiter.evaluateSessionState(sess, t0 + 6_000L);
		check("Bug #1i: Pending live invite NOT counted as joined and does NOT trigger LAUNCHING",
			(matched == sess)
				&& sess.hasPendingLiveInvite(9991)
				&& !sess.hasMember(9991)
				&& (sess.memberCount() == 3)
				&& (sess.missingCountFor(PartyRole.HEALER) == 1)
				&& (lfp.liveJoined.get() == 0)
				&& (stateBeforeAccept == RecruitmentState.RECRUITING),
			"members=" + sess.memberCount() + " liveJoined=" + lfp.liveJoined.get() + " state=" + stateBeforeAccept);
		
		// Pending invite expires cleanly after 20s if declined/ignored
		final int pruned = sess.pruneExpiredPendingInvites(t0 + 5_000L + PhantomPartyRecruiter.PENDING_INVITE_TTL_MS + 100L);
		check("Bug #1j: Expired pending invite pruned & healer slot stays open",
			(pruned == 1) && !sess.hasPendingLiveInvite(9991) && (sess.missingCountFor(PartyRole.HEALER) == 1),
			"pruned=" + pruned);
		
		// Second live player accepts -> confirmLiveApplicantJoined -> NOW counted as joined & launches
		lfp.tryMatchLiveApplicant(9992, 52, PlayerClass.BISHOP, "+биш 52", t0 + 30_000L);
		final boolean confirmed = lfp.confirmLiveApplicantJoined(sess, 9992);
		final RecruitmentState stateAfterAccept = PhantomPartyRecruiter.evaluateSessionState(sess, t0 + 31_000L);
		check("Bug #1k: Confirmed live Party membership increments liveJoined once & allows LAUNCHING",
			confirmed && sess.hasMember(9992) && (lfp.liveJoined.get() == 1) && (stateAfterAccept == RecruitmentState.LAUNCHING),
			"confirmed=" + confirmed + " liveJoined=" + lfp.liveJoined.get() + " state=" + stateAfterAccept);
		
		// Two compatible announcements: a private application is scoped to its recipient.
		lfp.clear();
		final RecruitmentSession first = lfp.openSession(RecruitmentGoal.RAID_BOSS, 2001, "First", 52, PartyRole.TANK, rb.name(), rb.level(), rb, new Location(rb.x(), rb.y(), rb.z()), t0);
		final RecruitmentSession second = lfp.openSession(RecruitmentGoal.RAID_BOSS, 2002, "Second", 52, PartyRole.TANK, rb.name(), rb.level(), rb, new Location(rb.x(), rb.y(), rb.z()), t0);
		check("Two eligible public groups do not create an arbitrary invitation",
			(lfp.tryMatchLiveApplicant(9993, 52, PlayerClass.BISHOP, "+ биш", t0 + 1_000L) == null)
				&& (first.pendingLiveInviteCount() == 0) && (second.pendingLiveInviteCount() == 0), "ambiguous public application");
		check("Whisper reserves the addressed leader only without joining",
			(lfp.tryMatchLiveApplicant(9993, 52, PlayerClass.BISHOP, "+ биш", t0 + 1_001L, 2002) == second)
				&& !first.hasPendingLiveInvite(9993) && second.hasPendingLiveInvite(9993) && !second.hasMember(9993), "private recipient");
		second.cancelPendingLiveInvite(9993);
		check("Failed offer frees its reservation for an immediate retry",
			lfp.tryMatchLiveApplicant(9993, 52, PlayerClass.BISHOP, "+ биш", t0 + 1_002L, 2002) == second, "cancelled reservation");
		check("The native answer from a different leader cannot close the reservation",
			!lfp.finishLiveInvitation(2001, 9993, false) && second.hasPendingLiveInvite(9993), "unrelated answer");
		check("A native refusal immediately releases the addressed reservation",
			lfp.finishLiveInvitation(2002, 9993, false) && !second.hasPendingLiveInvite(9993) && !second.hasMember(9993), "refusal");
		check("Explicit role is checked against the applicant class",
			lfp.tryMatchLiveApplicant(9994, 52, PlayerClass.BISHOP, "+ танк", t0 + 1_003L, 2002) == null, "claimed role");
		lfp.clear();

		// Live player AI command guard in RaidBossCoordinator
		check("Bug #1l: RaidBossCoordinator NEVER commands live players (canAiCommandPlayer)",
			!PhantomRaidBossCoordinator.canAiCommandPlayer(false, false)
				&& !PhantomRaidBossCoordinator.canAiCommandPlayer(true, true)
				&& PhantomRaidBossCoordinator.canAiCommandPlayer(true, false),
			"canAiCommandPlayer invariant failed");
		
		// =====================================================================
		// Bug #2: PhantomTrainFarmer Real Kill Counting & Honest Timeout Abort
		// =====================================================================
		le.clear();
		tf.clear();
		final TrainSession train = tf.startSession(5001, PlayerClass.TITAN, new Location(42950, 143934, -5381), t0);
		for (int mobId = 80001; mobId <= 80007; mobId++)
		{
			train.addPulledMob(mobId);
		}
		train.transition(TrainState.AOE_BURN, t0 + 10_000L);
		// Timeout expires while all 7 mobs are STILL ALIVE (0 confirmed kills)!
		final TrainState afterTimeout = PhantomTrainFarmer.evaluateNextState(train, t0 + 10_000L + PhantomTrainFarmer.AOE_BURN_TIMEOUT_MS + 1000L, 7, true, 65.0, false);
		check("Bug #2a: AOE_BURN timeout with 7 alive mobs returns null (ABORT), NEVER LOOT_REST",
			(afterTimeout == null) && train.isTimedOut() && (train.confirmedKillCount() == 0),
			"afterTimeout=" + afterTimeout + " timedOut=" + train.isTimedOut() + " kills=" + train.confirmedKillCount());
		
		// Simulate death shrinking pull size 7 -> 6, then TWO aborted 0-kill timeouts -> pull size MUST NOT grow back to 7!
		le.recordTrainOutcome("DESTROYER", 7, 0, 20_000L, true, true);
		final int afterDeathSize = le.getRecommendedTrainSize("DESTROYER", 7);
		le.recordTrainOutcome("DESTROYER", 6, 0, 35_000L, false, true);
		le.recordTrainOutcome("DESTROYER", 6, 0, 35_000L, false, true);
		final int afterTwoTimeoutsSize = le.getRecommendedTrainSize("DESTROYER", 7);
		check("Bug #2b: Aborted 0-kill train timeouts NEVER grow recommended pull size back up",
			(afterDeathSize == 6) && (afterTwoTimeoutsSize == 6),
			"afterDeath=" + afterDeathSize + " afterTwoTimeouts=" + afterTwoTimeoutsSize);
		
		// Confirmed kills DO grow pull size after 2 real clears
		le.recordTrainOutcome("DESTROYER", 6, 6, 25_000L, false, false);
		le.recordTrainOutcome("DESTROYER", 6, 6, 24_000L, false, false);
		final int afterRealClearsSize = le.getRecommendedTrainSize("DESTROYER", 7);
		check("Bug #2c: Two confirmed 6-kill clears legitimately grow pull size (6 -> 7)",
			afterRealClearsSize == 7,
			"afterRealClears=" + afterRealClearsSize);
		
		// =====================================================================
		// Bug #3: Real Measured Spot Profitability (No Synthetic Level Formula)
		// =====================================================================
		// Level 60: 5-minute session on Spot A (5,000 XP, 3,000 adena, 1,000 loot, 500 spent) vs Spot B (20,000 XP, 14,000 adena, 4,000 loot, 500 spent)
		final SpotProfitabilitySample spotA = PhantomBrain.computeSpotProfitability(5_000L, 3_000L, 1_000L, 500L, 300_000L);
		final SpotProfitabilitySample spotB = PhantomBrain.computeSpotProfitability(20_000L, 14_000L, 4_000L, 500L, 300_000L);
		check("Bug #3a: Real measured XP/min scales with actual gained XP (1000 vs 4000, NOT equal 1950)",
			(Math.abs(spotA.xpPerMin() - 1000.0) < 0.01) && (Math.abs(spotB.xpPerMin() - 4000.0) < 0.01) && (spotB.xpPerMin() > spotA.xpPerMin()),
			"spotA=" + spotA + " spotB=" + spotB);
		check("Bug #3b: Real measured net Adena/min accounts for adena + loot - expenses (700 vs 3500, NOT equal 2400)",
			(Math.abs(spotA.netAdenaPerMin() - 700.0) < 0.01) && (Math.abs(spotB.netAdenaPerMin() - 3500.0) < 0.01) && (spotB.netAdenaPerMin() > spotA.netAdenaPerMin()),
			"spotA=" + spotA + " spotB=" + spotB);
		
		final SpotProfitabilitySample light = PhantomBrain.computeSpotProfitability(5_000L, 3_000L, 1_000L, 500L, 300_000L);
		final SpotProfitabilitySample heavy = PhantomBrain.computeSpotProfitability(5_000L, 3_000L, 1_000L, 4_500L, 300_000L);
		check("Same receipts, higher consumption yields a strictly lower signed spot result",
			(light.netAdenaPerMin() == 700.0) && (heavy.netAdenaPerMin() == -100.0)
				&& (light.xpPerMin() == heavy.xpPerMin()), "light=" + light + " heavy=" + heavy);
		final var losingSpot = new PhantomLearningEngine.SpotBanditEntry(1L, 1_000.0, -100.0, 0.0, t0);
		losingSpot.record(1_000.0, -200.0, false, t0 + 1_000L);
		check("Learning and restart restore keep a negative farming sample negative",
			losingSpot.avgAdenaPerMin() < -100.0, "net=" + losingSpot.avgAdenaPerMin());

		final String brainSource = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/PhantomBrain.java"), StandardCharsets.UTF_8);
		check("Bug #3c: Synthetic formulas 450.0 + (_player.getLevel() * 25.0) & 300.0 + (_player.getLevel() * 35.0) removed from PhantomBrain.java",
			!brainSource.contains("450.0 + (_player.getLevel() * 25.0)") && !brainSource.contains("300.0 + (_player.getLevel() * 35.0)"),
			"Synthetic formula still present in PhantomBrain.java");
		
		// =====================================================================
		// Bug #4: No Double-Counting Destroyer Deaths & No FIGHTER Pollution
		// =====================================================================
		le.clear();
		check("Bug #4a: resolveArchetype(TITAN/DESTROYER) -> DESTROYER (never FIGHTER)",
			"DESTROYER".equals(PhantomLearningEngine.resolveArchetype(PlayerClass.TITAN))
				&& "DESTROYER".equals(PhantomLearningEngine.resolveArchetype(PlayerClass.DESTROYER))
				&& "WARLORD".equals(PhantomLearningEngine.resolveArchetype(PlayerClass.DREADNOUGHT)),
			"titan=" + PhantomLearningEngine.resolveArchetype(PlayerClass.TITAN));
		
		final double fighterHealBefore = le.getSurvivalProfile("FIGHTER").healThresholdPct();
		final double destroHealBefore = le.getSurvivalProfile("DESTROYER").healThresholdPct();
		// Simulate single Titan death during LIMIT_PREP:
		// 1) TrainFarmer records train death (pull size adaptation only — no deathsAnalyzed bump, no survival profile bump)
		le.recordTrainOutcome("DESTROYER", 7, 0, 12_000L, true, true);
		// 2) Brain calls recordDeathMistake ONCE with inLimitPrepContext = true
		le.recordDeathMistake("DESTROYER", false, 25.0, true);
		final long deathsAfter = le.deathsAnalyzed.get();
		final double fighterHealAfter = le.getSurvivalProfile("FIGHTER").healThresholdPct();
		final double destroHealAfter = le.getSurvivalProfile("DESTROYER").healThresholdPct();
		check("Bug #4b: Single Titan LIMIT_PREP death increments deathsAnalyzed by 1 (NOT 2), leaves FIGHTER & DESTROYER heal thresholds untouched",
			(deathsAfter == 1L)
				&& (Math.abs(fighterHealAfter - fighterHealBefore) < 0.001)
				&& (Math.abs(destroHealAfter - destroHealBefore) < 0.001),
			"deaths=" + deathsAfter + " fighter=" + fighterHealBefore + "->" + fighterHealAfter + " destro=" + destroHealBefore + "->" + destroHealAfter);
		
		// =====================================================================
		// Bug #5: Authentic Interlude Limit Stacking & Hard <= 30% HP Cap
		// =====================================================================
		le.clear();
		for (int i = 0; i < 10; i++)
		{
			le.recordTrainOutcome("DESTROYER", 6, 0, 10_000L, true, true);
		}
		final double maxLimitThreshold = le.getLimitPrepHpThresholdPct("DESTROYER");
		check("Bug #5a: Limit-prep HP threshold strictly capped <= 30.0% even after 10 train deaths (NEVER 35%)",
			(maxLimitThreshold >= 26.0) && (maxLimitThreshold <= 30.0),
			"threshold=" + maxLimitThreshold);
		
		// At 33% HP: cannot cast any limit skill (0), LIMIT_PREP must NOT exit early
		final TrainSession limSess = tf.startSession(5002, PlayerClass.TITAN, new Location(42950, 143934, -5381), t0);
		limSess.transition(TrainState.LIMIT_PREP, t0 + 5_000L);
		final TrainState at33Pct = PhantomTrainFarmer.evaluateNextState(limSess, t0 + 7_000L, 5, true, 33.0, true);
		final TrainState at29Pct = PhantomTrainFarmer.evaluateNextState(limSess, t0 + 8_000L, 5, true, 29.0, true);
		check("Bug #5b: HP threshold alone never records a successful limit",
			(at33Pct == TrainState.LIMIT_PREP) && (at29Pct == TrainState.LIMIT_PREP) && !limSess.isLimitsPopped(),
			"at33=" + at33Pct + " at29=" + at29Pct);
		limSess.observeLimitEffect(false, false, false);
		check("Rejected or interrupted limit releases heal hold at the emergency floor or timeout without claiming success",
			(PhantomTrainFarmer.evaluateNextState(limSess, t0 + 8_100L, 5, true, 16.0, true) == TrainState.AOE_BURN)
				&& (PhantomTrainFarmer.evaluateNextState(limSess, t0 + 15_000L, 5, true, 29.0, true) == TrainState.AOE_BURN)
				&& !limSess.isLimitsPopped(), "not a confirmed limit");
		limSess.observeLimitEffect(false, false, true);
		check("A real Zealot effect completes preparation before the deadline",
			limSess.isLimitsPopped() && (PhantomTrainFarmer.evaluateNextState(limSess, t0 + 8_200L, 5, true, 29.0, true) == TrainState.AOE_BURN), "seen effect");
		
		// Frenzy (176) and Guts (139) share PINCH -> mutually exclusive; Zealot (420, PD_UP_SPECIAL) stacks with Frenzy!
		final int at35 = PhantomTrainFarmer.selectDestroyerLimitSkill(35.0, false, false, false, true, true, true, false);
		final int firstPick = PhantomTrainFarmer.selectDestroyerLimitSkill(29.0, false, false, false, true, true, true, false);
		final int stackWithFrenzy = PhantomTrainFarmer.selectDestroyerLimitSkill(28.0, true, false, false, false, true, true, false);
		final int noGutsOverFrenzy = PhantomTrainFarmer.selectDestroyerLimitSkill(22.0, true, false, true, false, false, true, true);
		final int noFrenzyOverGuts = PhantomTrainFarmer.selectDestroyerLimitSkill(28.0, false, true, true, true, false, false, false);
		check("Bug #5c: Interlude limit rules: >30%->0, first->Frenzy(176), stack->Zealot(420), NEVER Guts over Frenzy or Frenzy over Guts",
			(at35 == 0)
				&& (firstPick == PhantomTrainFarmer.SKILL_FRENZY)
				&& (stackWithFrenzy == PhantomTrainFarmer.SKILL_ZEALOT)
				&& (noGutsOverFrenzy == 0)
				&& (noFrenzyOverGuts == 0),
			"at35=" + at35 + " first=" + firstPick + " stack=" + stackWithFrenzy + " noGuts=" + noGutsOverFrenzy + " noFrenzy=" + noFrenzyOverGuts);
		
		// =====================================================================
		// Bug #6: Real Runtime Wiring of recordExecutedDeal & recordStoreOutcome
		// =====================================================================
		final String tnSrc = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/economy/PhantomTradeNegotiator.java"), StandardCharsets.UTF_8);
		final String tlSrc = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/network/holders/TradeList.java"), StandardCharsets.UTF_8);
		final String stSrc = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/PhantomStores.java"), StandardCharsets.UTF_8);
		check("Bug #6a: Production game code invokes recordExecutedDeal in TradeNegotiator & TradeList",
			tnSrc.contains("recordExecutedDeal(") && tlSrc.contains("recordExecutedDeal("),
			"Missing runtime recordExecutedDeal wiring");
		check("Bug #6b: Production game code invokes recordStoreOutcome in TradeNegotiator, TradeList & PhantomStores",
			tnSrc.contains("recordStoreOutcome(") && tlSrc.contains("recordStoreOutcome(") && stSrc.contains("recordStoreOutcome("),
			"Missing runtime recordStoreOutcome wiring");
		
		// Behavioral check on executed deal & store outcome
		final var offers = new PhantomMarketPricing.ListingSnapshot();
		final var firstAsk = new PhantomMarketPricing.ListedOffer(1, 1060, 60, PhantomMarketPricing.ObservationKind.SELL, true);
		final var changedAsk = new PhantomMarketPricing.ListedOffer(1, 1060, 70, PhantomMarketPricing.ObservationKind.SELL, true);
		final var otherAsk = new PhantomMarketPricing.ListedOffer(2, 1060, 70, PhantomMarketPricing.ObservationKind.SELL, true);
		final var firstBid = new PhantomMarketPricing.ListedOffer(1, 1060, 70, PhantomMarketPricing.ObservationKind.BUY, true);
		check("A standing ask is observed once, not again on every scan",
			offers.replace(java.util.Set.of(firstAsk)).contains(firstAsk) && offers.replace(java.util.Set.of(firstAsk)).isEmpty(), "standing ask");
		check("Changed prices, independent sellers and bids have distinct signals",
			offers.replace(java.util.Set.of(changedAsk, otherAsk, firstBid)).size() == 3, "listing identities");
		check("Closure produces no price signal; a later relist does",
			offers.replace(java.util.Set.of()).isEmpty() && offers.replace(java.util.Set.of(changedAsk)).contains(changedAsk), "closure and relist");
		final PhantomMarketPricing mp = PhantomMarketPricing.getInstance();
		mp.recordExecutedDeal(1864, 150L, true);
		le.recordStoreOutcome(1864, true);
		final double biasAfterSale = le.getLearnedMarginBias(1864);
		le.recordStoreOutcome(1864, false);
		le.recordStoreOutcome(1864, false);
		final double biasAfterUnsold = le.getLearnedMarginBias(1864);
		check("Bug #6c: recordExecutedDeal updates market estimate & recordStoreOutcome shifts margin bias up/down",
			(mp.estimatedMarketPrice(1864) > 0L) && (biasAfterSale > 0.0) && (biasAfterUnsold < biasAfterSale),
			"est=" + mp.estimatedMarketPrice(1864) + " biasSale=" + biasAfterSale + " biasUnsold=" + biasAfterUnsold);
		
		// =====================================================================
		// Default-ON Phantom.ini & Production Safety Invariants
		// =====================================================================
		final String phantomIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		final String fakeIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/FakePlayers.ini"), StandardCharsets.UTF_8);
		final String ratesIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Rates.ini"), StandardCharsets.UTF_8);
		final String stageIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/ServerStage.ini"), StandardCharsets.UTF_8);
		check("Default-ON Phantom.ini: Enabled=True, AutoSpawnCount=60, PopulationPreset=stage_living, StrictX1Economy=True",
			phantomIni.contains("Enabled = True")
				&& phantomIni.contains("AutoSpawnCount = 60")
				&& phantomIni.contains("PopulationPreset = stage_living")
				&& phantomIni.contains("StrictX1Economy = True"),
			"Phantom.ini defaults mismatch");
		check("Production safety invariants preserved (FakePlayers=False, template, empty GrokApiKey, PoliticsAllowWarOnLiveClans=False, x1, Stage D)",
			fakeIni.contains("EnableFakePlayers = False")
				&& phantomIni.contains("ChatBrain = template")
				&& phantomIni.lines().anyMatch(l -> l.trim().equals("GrokApiKey =") || l.trim().equals("GrokApiKey="))
				&& phantomIni.contains("PoliticsAllowWarOnLiveClans = False")
				&& ratesIni.contains("RateXp = 1")
				&& stageIni.contains("StartStage = D"),
			"Safety invariant mismatch");
		
		System.out.println("====================================================");
		System.out.println("Phase 11 Tests: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
