import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomInspector;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine.ActivityMode;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine.EmotionalState;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine.PsychologyState;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine.PsychologyTraits;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine.SetbackCopingStyle;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine.SetbackDecision;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainSession;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator.OfferDecision;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence.LoadResult;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.PartyRole;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentSession;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Phase 12 QA Test Suite: Psychology, Attention, Fatigue, Individual Traits & Emotional State.
 */
public final class PhantomPhase12PsychologyTest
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
		System.out.println("=== Phase 12 Psychology, Attention & Emotional State Tests ===");
		final PhantomPsychologyEngine pe = PhantomPsychologyEngine.getInstance();
		pe.resetForTest();
		PhantomTrainFarmer.getInstance().clear();
		PhantomPartyRecruiter.getInstance().clear();
		
		// 1. Deterministic traits & population diversity
		System.out.println("-- 1. Deterministic Traits & Diversity --");
		final PsychologyTraits t1a = PhantomPsychologyEngine.deriveTraits("GromDestroyer");
		final PsychologyTraits t1b = PhantomPsychologyEngine.deriveTraits("gromdestroyer");
		check("Traits are deterministic for same character seed", t1a.equals(t1b), t1a + " vs " + t1b);
		check("Trait bounds within [0.05, 0.95]",
			(t1a.patience() >= 0.05) && (t1a.patience() <= 0.95)
			&& (t1a.greed() >= 0.05) && (t1a.greed() <= 0.95)
			&& (t1a.caution() >= 0.05) && (t1a.caution() <= 0.95)
			&& (t1a.riskAppetite() >= 0.05) && (t1a.riskAppetite() <= 0.95),
			t1a.toString());
		
		final Set<SetbackCopingStyle> seenStyles = EnumSet.noneOf(SetbackCopingStyle.class);
		double minPatience = 1.0, maxPatience = 0.0;
		for (int i = 0; i < 60; i++)
		{
			final PsychologyTraits ti = PhantomPsychologyEngine.deriveTraits("PhantomHero_" + i);
			seenStyles.add(ti.copingStyle());
			minPatience = Math.min(minPatience, ti.patience());
			maxPatience = Math.max(maxPatience, ti.patience());
		}
		check("All 3 SetbackCopingStyle values represented across 60 phantoms", seenStyles.size() == 3, "seen=" + seenStyles);
		check("Population patience has healthy spread (>0.45 range)", (maxPatience - minPatience) > 0.45, "range=" + (maxPatience - minPatience));
		
		// 2. Fatigue growth during grind & recovery during sit/town
		System.out.println("-- 2. Fatigue Accumulation & Recovery --");
		long t = 1_000_000L;
		final PsychologyState grinder = pe.getOrCreate(1001, "KaelGrinder", new PsychologyTraits(0.5, 0.5, 0.5, 0.5, 0.55, SetbackCopingStyle.REDUCE_PULL), t);
		final double initialFatigue = grinder.getFatigue();
		for (int i = 0; i < 30; i++)
		{
			t += 60_000L; // 30 minutes of active combat grind
			pe.tick(1001, "KaelGrinder", ActivityMode.COMBAT_GRIND, 2, 0, false, t);
		}
		final double afterGrindFatigue = grinder.getFatigue();
		check("Fatigue rises meaningfully after 30 min combat grind", afterGrindFatigue > (initialFatigue + 0.25), "before=" + initialFatigue + " after=" + afterGrindFatigue);
		check("Active session minutes tracked accurately (~30 min)", Math.abs(grinder.getActiveSessionMinutes() - 30.0) < 0.5, "mins=" + grinder.getActiveSessionMinutes());
		
		for (int i = 0; i < 10; i++)
		{
			t += 60_000L; // 10 minutes of town rest
			pe.tick(1001, "KaelGrinder", ActivityMode.TOWN_REST, 0, 0, false, t);
		}
		final double afterTownFatigue = grinder.getFatigue();
		check("Town rest recovers fatigue substantially", afterTownFatigue < (afterGrindFatigue - 0.20), "afterGrind=" + afterGrindFatigue + " afterTown=" + afterTownFatigue);
		
		// 3. Attention/focus load scaling & NO random heal-skip / emergency survival bypass
		System.out.println("-- 3. Attention Load, Reaction Delay & Emergency Survival Invariant --");
		final PsychologyState fresh = pe.getOrCreate(1002, "FreshArcher", new PsychologyTraits(0.5, 0.5, 0.5, 0.5, 0.60, SetbackCopingStyle.SWITCH_SPOT), t);
		pe.tick(1002, "FreshArcher", ActivityMode.COMBAT_GRIND, 1, 0, false, t + 1000L);
		final double freshFocus = fresh.getFocus();
		final long freshDelay = PhantomPsychologyEngine.computeReactionDelayMs(1000L, fresh, false);
		check("Fresh 1-target phantom has high focus (>= 0.88)", freshFocus >= 0.88, "focus=" + freshFocus);
		check("Fresh phantom reaction delay is crisp (<= 1000ms)", freshDelay <= 1000L, "delay=" + freshDelay);
		
		// Tire out a phantom heavily and put under chaotic multi-mob + PvP load
		long t2 = t;
		final PsychologyState overloaded = pe.getOrCreate(1003, "TiredBishop", new PsychologyTraits(0.3, 0.4, 0.6, 0.3, 0.55, SetbackCopingStyle.SEEK_HEALER), t2);
		for (int i = 0; i < 75; i++)
		{
			t2 += 60_000L;
			pe.tick(1003, "TiredBishop", ActivityMode.TRAIN_FARM, 8, 8, true, t2);
		}
		final double overloadedFocus = overloaded.getFocus();
		final long overloadedDelay = PhantomPsychologyEngine.computeReactionDelayMs(1000L, overloaded, false);
		final long emergencyDelay = PhantomPsychologyEngine.computeReactionDelayMs(1000L, overloaded, true);
		check("Fatigued overloaded phantom has lower focus than fresh (< 0.60, >= 0.25)", (overloadedFocus < 0.60) && (overloadedFocus >= 0.25), "focus=" + overloadedFocus);
		check("Fatigued overloaded phantom has slower normal reaction delay (> fresh)", overloadedDelay > freshDelay, "overloaded=" + overloadedDelay + " fresh=" + freshDelay);
		check("Normal reaction delay is strictly bounded (<= base + cap)", overloadedDelay <= (1000L + PhantomConfig.PSYCHOLOGY_REACTION_DELAY_CAP_MS), "delay=" + overloadedDelay);
		check("CRITICAL SAFETY INVARIANT: Emergency survival/heal NEVER delayed by fatigue (<= 250ms)", emergencyDelay <= 250L, "emergencyDelay=" + emergencyDelay);
		check("Tired phantom reaches TIRED emotional state", overloaded.getMood() == EmotionalState.TIRED, "mood=" + overloaded.getMood());
		check("High fatigue triggers natural town rest break", pe.shouldTakeFatigueTownBreak(overloaded), "fatigue=" + overloaded.getFatigue());
		
		// 4. Bounded situational kite perception error
		System.out.println("-- 4. Situational Kite Perception Drift --");
		final double freshKiteErr = PhantomPsychologyEngine.computeKitePerceptionErrorRad(fresh, 1, 10L);
		final double tiredKiteErr = PhantomPsychologyEngine.computeKitePerceptionErrorRad(overloaded, 4, 10L);
		check("Fresh focused phantom has 0.0 kite perception drift", freshKiteErr == 0.0, "err=" + freshKiteErr);
		check("Fatigued overloaded phantom has bounded non-zero kite drift (0 < |err| <= 0.30)", (Math.abs(tiredKiteErr) > 0.01) && (Math.abs(tiredKiteErr) <= 0.30), "err=" + tiredKiteErr);
		
		// 5. Three distinct Destroyer setback behaviors after 2 deaths
		System.out.println("-- 5. Three Distinct Destroyer Setback Behaviors After 2 Deaths --");
		final PsychologyState dest1 = pe.getOrCreate(2001, "DestroPullShrink", new PsychologyTraits(0.5, 0.5, 0.70, 0.4, 0.55, SetbackCopingStyle.REDUCE_PULL), t);
		final PsychologyState dest2 = pe.getOrCreate(2002, "DestroSpotSwitch", new PsychologyTraits(0.4, 0.5, 0.50, 0.5, 0.55, SetbackCopingStyle.SWITCH_SPOT), t);
		final PsychologyState dest3 = pe.getOrCreate(2003, "DestroSeekHealer", new PsychologyTraits(0.6, 0.5, 0.55, 0.5, 0.55, SetbackCopingStyle.SEEK_HEALER), t);
		
		// Baseline pull size before deaths
		final TrainSession baseSession = PhantomTrainFarmer.getInstance().startSession(2001, PlayerClass.DESTROYER, new Location(0, 0, 0), t);
		final int basePull = baseSession.getTargetPullSize();
		
		// 2 deaths each
		pe.recordDeath(2001, "DestroPullShrink", true, t + 1000L);
		pe.recordDeath(2001, "DestroPullShrink", true, t + 2000L);
		pe.recordDeath(2002, "DestroSpotSwitch", true, t + 1000L);
		pe.recordDeath(2002, "DestroSpotSwitch", true, t + 2000L);
		pe.recordDeath(2003, "DestroSeekHealer", true, t + 1000L);
		pe.recordDeath(2003, "DestroSeekHealer", true, t + 2000L);
		
		final SetbackDecision dec1 = pe.evaluateTrainSetback(dest1, basePull);
		final SetbackDecision dec2 = pe.evaluateTrainSetback(dest2, basePull);
		final SetbackDecision dec3 = pe.evaluateTrainSetback(dest3, basePull);
		
		check("Destroyer #1 (REDUCE_PULL) shrinks pull size after 2 deaths", (dec1 != null) && (dec1.action() == SetbackCopingStyle.REDUCE_PULL) && (dec1.pullSizeDelta() < 0) && !dec1.shouldSwitchSpot() && !dec1.shouldSeekHealer(), String.valueOf(dec1));
		PhantomTrainFarmer.getInstance().cancelActiveTrain(2001, t + 2999L);
		final TrainSession afterSession = PhantomTrainFarmer.getInstance().startSession(2001, PlayerClass.DESTROYER, new Location(0, 0, 0), t + 3000L);
		check("PhantomTrainFarmer reduces target pull size for Destroyer #1", afterSession.getTargetPullSize() < basePull, "base=" + basePull + " after=" + afterSession.getTargetPullSize());
		check("Destroyer #2 (SWITCH_SPOT) decides to change room/spot after 2 deaths", (dec2 != null) && (dec2.action() == SetbackCopingStyle.SWITCH_SPOT) && dec2.shouldSwitchSpot() && !dec2.shouldSeekHealer(), String.valueOf(dec2));
		check("Destroyer #3 (SEEK_HEALER) decides to recruit extra healer after 2 deaths", (dec3 != null) && (dec3.action() == SetbackCopingStyle.SEEK_HEALER) && dec3.shouldSeekHealer(), String.valueOf(dec3));
		
		final RecruitmentSession healerLfp = PhantomPartyRecruiter.getInstance().openHealerSupportSession(2003, "DestroSeekHealer", 62, "Catacomb of the Branded", new Location(0, 0, 0), t + 4000L);
		check("PhantomPartyRecruiter opens healer-support session requesting HEALER", (healerLfp != null) && (healerLfp.getMissingRoles().getOrDefault(PartyRole.HEALER, 0) >= 1), String.valueOf(healerLfp));
		check("All three Destroyers entered FRUSTRATED mood after 2 deaths", (dest1.getMood() == EmotionalState.FRUSTRATED) && (dest2.getMood() == EmotionalState.FRUSTRATED) && (dest3.getMood() == EmotionalState.FRUSTRATED), dest1.getMood() + "/" + dest2.getMood() + "/" + dest3.getMood());
		
		// 6. Confidence & Mood transitions on kills / big drops / KS
		System.out.println("-- 6. Confidence & Mood Transitions --");
		final PsychologyState lucky = pe.getOrCreate(3001, "LuckySpoiler", new PsychologyTraits(0.5, 0.7, 0.4, 0.6, 0.60, SetbackCopingStyle.SWITCH_SPOT), t);
		final double baseConf = lucky.getConfidence();
		pe.recordBigDropOrBossKill(3001, "LuckySpoiler", t + 1000L);
		check("Big drop raises confidence and triggers EUPHORIC mood", (lucky.getConfidence() > baseConf) && (lucky.getMood() == EmotionalState.EUPHORIC), "conf=" + lucky.getConfidence() + " mood=" + lucky.getMood());
		
		final PsychologyState ksed = pe.getOrCreate(3002, "KsedMage", new PsychologyTraits(0.7, 0.3, 0.75, 0.25, 0.55, SetbackCopingStyle.SWITCH_SPOT), t);
		pe.recordKs(3002, "KsedMage", t + 1000L);
		check("Single KS lowers confidence and triggers TENSE mood", (ksed.getConfidence() < 0.55) && (ksed.getMood() == EmotionalState.TENSE), "conf=" + ksed.getConfidence() + " mood=" + ksed.getMood());
		check("Cautious patient phantom yields cleanly on KS", PhantomPsychologyEngine.shouldYieldOnKs(ksed), "shouldYield=false");
		
		// 7. Economy / Trade greed & patience effects
		System.out.println("-- 7. Trade Greed & Patience Effects --");
		final PsychologyState greedy = pe.getOrCreate(4001, "GreedyDwarf", new PsychologyTraits(0.85, 0.90, 0.5, 0.4, 0.60, SetbackCopingStyle.REDUCE_PULL), t);
		final PsychologyState generous = pe.getOrCreate(4002, "GenerousElf", new PsychologyTraits(0.20, 0.15, 0.5, 0.5, 0.60, SetbackCopingStyle.REDUCE_PULL), t);
		final PhantomPersona traderPersona = PhantomPersona.of(4001, "GreedyDwarf");
		final OfferDecision greedyOffer = PhantomTradeNegotiator.computeFairOffer(100_000L, traderPersona, 0.5, 500_000L, 500_000L, greedy);
		final OfferDecision generousOffer = PhantomTradeNegotiator.computeFairOffer(100_000L, traderPersona, 0.5, 500_000L, 500_000L, generous);
		check("Greedy phantom offers less adena on buyback than low-greed phantom", greedyOffer.accept() && generousOffer.accept() && (greedyOffer.adenaOffer() < generousOffer.adenaOffer()), "greedy=" + greedyOffer.adenaOffer() + " generous=" + generousOffer.adenaOffer());
		check("Greedy patient phantom asks higher store sell multiplier", PhantomPsychologyEngine.computeStoreSellPriceMultiplier(greedy) > PhantomPsychologyEngine.computeStoreSellPriceMultiplier(generous), "greedy=" + PhantomPsychologyEngine.computeStoreSellPriceMultiplier(greedy));
		check("Patient phantom holds store price longer before repricing", PhantomPsychologyEngine.computeStoreHoldDurationMultiplier(greedy) > PhantomPsychologyEngine.computeStoreHoldDurationMultiplier(generous), "greedy=" + PhantomPsychologyEngine.computeStoreHoldDurationMultiplier(greedy));
		final int greedySell = PhantomMarketPricing.getInstance().computeSellPrice(1463, 1000, traderPersona, greedy);
		check("Psychology-aware computeSellPrice returns positive humanized price", greedySell > 0, "price=" + greedySell);
		
		// 8. Non-toxic chat tone modulation & GM inspector HTML
		System.out.println("-- 8. Chat Tone Modulation & GM Inspector --");
		final String tiredLine = PhantomPsychologyEngine.modulateChatTone("Иду в город отдохнуть, а потом снова вернусь на спот!", EmotionalState.TIRED, greedy.getTraits());
		final String frustLine = PhantomPsychologyEngine.modulateChatTone("Ладно, сейчас попробую ещё раз! :)", EmotionalState.FRUSTRATED, greedy.getTraits());
		final String euphLine = PhantomPsychologyEngine.modulateChatTone("Отличный дроп выпал", EmotionalState.EUPHORIC, lucky.getTraits());
		check("TIRED tone shortens long multi-clause reply cleanly", tiredLine.endsWith("...") && (tiredLine.length() < 40), tiredLine);
		check("FRUSTRATED tone is terse and strictly non-toxic", !frustLine.contains(":)") && !frustLine.contains("!"), frustLine);
		check("EUPHORIC tone adds upbeat punctuation", euphLine.endsWith("!"), euphLine);
		final String html = PhantomInspector.buildPsychologyHtml(null);
		check("GM //phantom mind overview HTML renders cleanly", html.contains("Phantom Psychology Overview") && html.contains("Mood Distribution"), "len=" + html.length());
		
		// 9. Persistence v3 round-trip & backward compatibility with v2 JSON
		System.out.println("-- 9. Persistence v3 Round-Trip & v2 Backward Compatibility --");
		final Path tmpDir = Files.createTempDirectory("phantom_p12_test_");
		final Path v3File = tmpDir.resolve("phantom_memory_v3.json");
		final boolean saved = PhantomMemoryPersistence.getInstance().save(v3File);
		final String jsonText = Files.readString(v3File, StandardCharsets.UTF_8);
		check("Current schema snapshot saved with psychology section", saved && jsonText.contains("\"version\": " + PhantomMemoryPersistence.SCHEMA_VERSION) && jsonText.contains("\"psychology\""), "saved=" + saved);
		
		pe.resetForTest();
		final LoadResult v3Load = PhantomMemoryPersistence.getInstance().load(v3File);
		final PsychologyState restoredLucky = pe.get(3001);
		check("Current schema reload restores psychology states cleanly", v3Load.valid() && (restoredLucky != null) && (restoredLucky.getRecentBigDrops() == 1), "valid=" + v3Load.valid() + " restored=" + restoredLucky);
		
		// Legacy v2 snapshot without "psychology" key must load cleanly with zero errors
		final Path v2File = tmpDir.resolve("phantom_memory_v2.json");
		Files.writeString(v2File, "{\n  \"version\": 2,\n  \"savedAtMs\": 1700000000000,\n  \"relationships\": [],\n  \"rivalries\": [],\n  \"learning\": {\"counters\": {}, \"qTable\": [], \"survival\": [], \"spots\": [], \"market\": [], \"navAvoid\": []}\n}\n", StandardCharsets.UTF_8);
		final LoadResult v2Load = PhantomMemoryPersistence.getInstance().load(v2File);
		check("Legacy v2 snapshot loads cleanly with zero errors", v2Load.valid() && v2Load.fileFound(), String.valueOf(v2Load));
		Files.deleteIfExists(v3File);
		Files.deleteIfExists(v2File);
		Files.deleteIfExists(tmpDir);
		
		// 10. Production config defaults & invariants
		System.out.println("-- 10. Production Config Defaults & Invariants --");
		final String ini = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		check("Phantom.ini enables PsychologyEnabled = True", ini.contains("PsychologyEnabled = True"), "missing PsychologyEnabled");
		check("Phantom.ini preserves Enabled = True & AutoSpawnCount = 60", ini.contains("Enabled = True") && ini.contains("AutoSpawnCount = 60"), "default-ON invariant");
		check("Phantom.ini preserves StrictX1Economy = True & PopulationPreset = stage_living", ini.contains("StrictX1Economy = True") && ini.contains("PopulationPreset = stage_living"), "x1/stage_living invariant");
		check("Phantom.ini preserves PoliticsAllowWarOnLiveClans = False & ChatBrain = template", ini.contains("PoliticsAllowWarOnLiveClans = False") && ini.contains("ChatBrain = template"), "safety invariant");
		
		System.out.println("============================================================");
		System.out.println("Phase 12 Psychology Test Summary: " + passed + " passed, " + failed + " failed");
		System.out.println("============================================================");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
