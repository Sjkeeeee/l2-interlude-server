/*
 * Phase 10 QA Suite: Full Audit Remediation & x1 Authenticity Hardening.
 * Verifies every critical & high-priority finding from the Dec 22, 2026 technical audit.
 */
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge.ActionType;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatRule;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.MeleeFighterProfiles;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing.ObservationKind;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing.PriceTracker;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.BossCandidate;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.DisperseReason;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.RaidExpedition;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.RaidState;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

public final class PhantomPhase10AuditRemediationTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + name);
		}
		else
		{
			_failed++;
			System.err.println("[FAIL] " + name + " :: " + detail);
		}
	}
	
	private static void check(String name, boolean cond)
	{
		check(name, cond, "assertion failed");
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path repoRoot = Path.of(args.length > 0 ? args[0] : ".");
		final Path distDir = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game");
		final Path phantomSrcDir = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom");
		
		testFinding1ClassWeaponXmlAudit(distDir);
		testFinding2IntentNegationAndSpecificBuffs();
		testFinding3UtilityBrainStatusSync();
		testFinding4NoCheatTeleports(phantomSrcDir);
		testFinding5SpoilerSweeperInSoloFarm(phantomSrcDir);
		testFinding6HonestRaidBossKillAttribution();
		testFinding7OrderInvariantPriceTrackerAndStrictX1(distDir);
		testFinding8DiscountedUcbAndDestroyerLimits();
		
		System.out.println("====================================================");
		System.out.println("PHASE 10 AUDIT REMEDIATION SUMMARY: " + _passed + " passed, " + _failed + " failed");
		System.out.println("====================================================");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
	
	private static void testFinding1ClassWeaponXmlAudit(Path distDir) throws Exception
	{
		// Parse Phantom.ini Gear.* bands
		final Properties props = new Properties();
		try (var in = Files.newInputStream(distDir.resolve("config/Custom/Phantom.ini")))
		{
			props.load(in);
		}
		final Map<String, Map<Integer, int[]>> gear = new HashMap<>();
		for (String key : props.stringPropertyNames())
		{
			if (!key.startsWith("Gear."))
			{
				continue;
			}
			final String[] parts = key.split("\\.");
			if (parts.length != 3)
			{
				continue;
			}
			final String[] toks = props.getProperty(key, "").split(",");
			final int[] ids = new int[toks.length];
			for (int i = 0; i < toks.length; i++)
			{
				ids[i] = Integer.parseInt(toks[i].trim());
			}
			gear.computeIfAbsent(parts[1].toUpperCase(), k -> new HashMap<>()).put(Integer.parseInt(parts[2]), ids);
		}
		
		// Parse actual server item XMLs for weapon_type & bodypart
		final Map<Integer, String> itemWeaponType = new HashMap<>();
		final Map<Integer, String> itemBodypart = new HashMap<>();
		final Set<Integer> allItemIds = new HashSet<>();
		final Pattern itemBlock = Pattern.compile("<item id=\"(\\d+)\"[^>]*>(.*?)</item>", Pattern.DOTALL);
		final Pattern setPat = Pattern.compile("<set name=\"([^\"]+)\" val=\"([^\"]+)\"");
		final File[] xmlFiles = distDir.resolve("data/stats/items").toFile().listFiles((d, n) -> n.endsWith(".xml"));
		check("Finding #1: server items XML directory readable", (xmlFiles != null) && (xmlFiles.length > 0));
		for (File f : xmlFiles)
		{
			final String xml = Files.readString(f.toPath());
			final Matcher m = itemBlock.matcher(xml);
			while (m.find())
			{
				final int id = Integer.parseInt(m.group(1));
				allItemIds.add(id);
				final Matcher sm = setPat.matcher(m.group(2));
				while (sm.find())
				{
					final String k = sm.group(1);
					final String v = sm.group(2);
					if ("weapon_type".equals(k))
					{
						itemWeaponType.put(id, v.toUpperCase());
					}
					else if ("bodypart".equals(k))
					{
						itemBodypart.put(id, v.toLowerCase());
					}
				}
			}
		}
		
		// Verify every item ID in Phantom.ini Gear.* exists in server XML
		int totalGearRefs = 0;
		int missingRefs = 0;
		for (var e : gear.entrySet())
		{
			for (int[] ids : e.getValue().values())
			{
				for (int id : ids)
				{
					totalGearRefs++;
					if (!allItemIds.contains(id))
					{
						missingRefs++;
					}
				}
			}
		}
		check("Finding #1: ALL Phantom.ini Gear.* item IDs exist in server XML (" + totalGearRefs + " refs)", missingRefs == 0, "missing=" + missingRefs);
		
		// Verify class -> gear kind -> XML weapon_type / shield lhand across all grades (20, 40, 52, 61, 76)
		final int[] levels = {20, 40, 52, 61, 76};
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.SPECTRAL_DANCER, "DUAL", "DUAL", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.BLADEDANCER, "DUAL", "DUAL", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.DUELIST, "DUAL", "DUAL", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.GLADIATOR, "DUAL", "DUAL", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.DREADNOUGHT, "POLE", "POLE", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.WARLORD, "POLE", "POLE", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.TITAN, "POLE", "POLE", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.DESTROYER, "POLE", "POLE", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.GRAND_KHAVATARI, "FIST", "DUALFIST", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.TYRANT, "FIST", "DUALFIST", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.FORTUNE_SEEKER, "BLUNT", "BLUNT", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.BOUNTY_HUNTER, "BLUNT", "BLUNT", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.MAESTRO, "BLUNT", "BLUNT", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.WARSMITH, "BLUNT", "BLUNT", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.PHOENIX_KNIGHT, "TANK_SHIELD", "SWORD", true, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.HELL_KNIGHT, "TANK_SHIELD", "SWORD", true, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.EVA_TEMPLAR, "TANK_SHIELD", "SWORD", true, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.SHILLIEN_TEMPLAR, "TANK_SHIELD", "SWORD", true, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.SWORD_MUSE, "TANK_SHIELD", "SWORD", true, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.SAGITTARIUS, "ARCHER", "BOW", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.ADVENTURER, "DAGGER", "DAGGER", false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.ARCHMAGE, "MYSTIC", null, false, levels);
		checkClassGear(gear, itemWeaponType, itemBodypart, PlayerClass.CARDINAL, "MYSTIC", null, false, levels);
		
		// Verify all 89 PlayerClass values map cleanly to a configured gear kind
		int unmapped = 0;
		for (PlayerClass pc : PlayerClass.values())
		{
			final String k = PhantomGear.kind(pc);
			if ((k == null) || !gear.containsKey(k))
			{
				unmapped++;
			}
		}
		check("Finding #1: ALL " + PlayerClass.values().length + " PlayerClass values map to a valid Gear.* band", unmapped == 0, "unmapped=" + unmapped);
	}
	
	private static void checkClassGear(Map<String, Map<Integer, int[]>> gear, Map<Integer, String> wt, Map<Integer, String> bp, PlayerClass pc, String expectedKind, String expectedWeaponType, boolean requireShield, int[] levels)
	{
		final String kind = PhantomGear.kind(pc);
		boolean ok = expectedKind.equals(kind);
		String detail = "kind=" + kind;
		if (ok)
		{
			final Map<Integer, int[]> bands = gear.get(kind);
			for (int lvl : levels)
			{
				final int[] ids = bands.get(lvl);
				if ((ids == null) || (ids.length == 0))
				{
					ok = false;
					detail = "missing band lv=" + lvl;
					break;
				}
				if (expectedWeaponType != null)
				{
					boolean hasWpn = false;
					for (int id : ids)
					{
						if (expectedWeaponType.equals(wt.get(id)))
						{
							hasWpn = true;
							break;
						}
					}
					if (!hasWpn)
					{
						ok = false;
						detail = "lv=" + lvl + " missing weapon_type=" + expectedWeaponType;
						break;
					}
				}
				if (requireShield)
				{
					boolean hasShield = false;
					for (int id : ids)
					{
						if ("lhand".equals(bp.get(id)))
						{
							hasShield = true;
							break;
						}
					}
					if (!hasShield)
					{
						ok = false;
						detail = "lv=" + lvl + " missing shield (bodypart=lhand)";
						break;
					}
				}
			}
		}
		check("Finding #1: " + pc.name() + " -> " + expectedKind + (expectedWeaponType != null ? " (" + expectedWeaponType + (requireShield ? "+SHIELD" : "") + ")" : ""), ok, detail);
	}
	
	private static void testFinding2IntentNegationAndSpecificBuffs()
	{
		// Exact 7 failing phrases from the ChatGPT audit
		check("Finding #2: 'Не хиль, я под френзи' -> NONE", PhantomChatActionBridge.detectIntent("Не хиль, я под френзи") == ActionType.NONE, "got " + PhantomChatActionBridge.detectIntent("Не хиль, я под френзи"));
		check("Finding #2: 'Не бафай, слотов нет' -> NONE", PhantomChatActionBridge.detectIntent("Не бафай, слотов нет") == ActionType.NONE, "got " + PhantomChatActionBridge.detectIntent("Не бафай, слотов нет"));
		check("Finding #2: 'Хил есть в пати?' -> NONE", PhantomChatActionBridge.detectIntent("Хил есть в пати?") == ActionType.NONE, "got " + PhantomChatActionBridge.detectIntent("Хил есть в пати?"));
		check("Finding #2: 'Стой, не иди за мной' -> NONE", PhantomChatActionBridge.detectIntent("Стой, не иди за мной") == ActionType.NONE, "got " + PhantomChatActionBridge.detectIntent("Стой, не иди за мной"));
		check("Finding #2: 'Не бери в пати' -> NONE", PhantomChatActionBridge.detectIntent("Не бери в пати") == ActionType.NONE, "got " + PhantomChatActionBridge.detectIntent("Не бери в пати"));
		check("Finding #2: '+ биш 52' -> LFP_REPLY", PhantomChatActionBridge.detectIntent("+ биш 52") == ActionType.LFP_REPLY, "got " + PhantomChatActionBridge.detectIntent("+ биш 52"));
		check("Finding #2: '+' -> LFP_REPLY", PhantomChatActionBridge.detectIntent("+") == ActionType.LFP_REPLY, "got " + PhantomChatActionBridge.detectIntent("+"));
		check("Finding #2: 'Куда идёшь? Кинь ВВ' -> BUFF", PhantomChatActionBridge.detectIntent("Куда идёшь? Кинь ВВ") == ActionType.BUFF, "got " + PhantomChatActionBridge.detectIntent("Куда идёшь? Кинь ВВ"));
		check("Finding #2: 'Только Haste' -> BUFF", PhantomChatActionBridge.detectIntent("Только Haste") == ActionType.BUFF, "got " + PhantomChatActionBridge.detectIntent("Только Haste"));
		
		// Specific buff skill ID resolution
		final List<Integer> ww = PhantomChatActionBridge.parseRequestedBuffSkillIds("Куда идёшь? Кинь ВВ");
		check("Finding #2: 'Кинь ВВ' resolves Wind Walk (1204)", ww.size() == 1 && ww.get(0) == 1204, "got " + ww);
		final List<Integer> haste = PhantomChatActionBridge.parseRequestedBuffSkillIds("Только Haste");
		check("Finding #2: 'Только Haste' resolves Haste (1086)", haste.size() == 1 && haste.get(0) == 1086, "got " + haste);
		final List<Integer> multi = PhantomChatActionBridge.parseRequestedBuffSkillIds("дай акум, эмп и вм плз");
		check("Finding #2: 'акум, эмп и вм' resolves [1085, 1059, 1303]", multi.contains(1085) && multi.contains(1059) && multi.contains(1303), "got " + multi);
		final List<Integer> mp = PhantomChatActionBridge.parseRequestedBuffSkillIds("речардж ману плз");
		check("Finding #2: 'речардж ману' resolves Recharge (1013)", mp.contains(1013), "got " + mp);
		check("Finding #2: isCancellationOrStop('Стой, не иди за мной') == true", PhantomChatActionBridge.isCancellationOrStop("Стой, не иди за мной"));
		check("Finding #2: isCancellationOrStop('Не хиль, я под френзи') == true", PhantomChatActionBridge.isCancellationOrStop("Не хиль, я под френзи"));
		check("Finding #2: isCancellationOrStop('бафни плз') == false", !PhantomChatActionBridge.isCancellationOrStop("бафни плз"));
	}
	
	private static void testFinding3UtilityBrainStatusSync()
	{
		// Warrior 35 outside town in FARM state must NEVER say "торгую в Гиране"
		final String farmAct = PhantomBrain.describeActualActivityRu(PhantomBrain.State.FARM, false, false, false, "giran", "execution_grounds");
		final String farmLine = PhantomChatActionBridge.formatGearStatusRu(35, "warrior", "Sword of Revolution", 0, farmAct);
		check("Finding #3: FARM outside town reports farming, never trading", farmLine.contains("фармлю") && !farmLine.contains("торгую"), "got: " + farmLine);
		
		// Spoiler in SHOP state must NOT claim to be crafting
		final String spoilerShop = PhantomBrain.describeActualActivityRu(PhantomBrain.State.SHOP, true, true, false, "giran", null);
		check("Finding #3: Spoiler in SHOP says trading, not crafting", spoilerShop.contains("торгую") && !spoilerShop.contains("крафчу"), "got: " + spoilerShop);
		
		// Actual Crafter (Warsmith/Maestro) in SHOP says crafting
		final String crafterShop = PhantomBrain.describeActualActivityRu(PhantomBrain.State.SHOP, true, true, true, "giran", null);
		check("Finding #3: Crafter in SHOP says crafting", crafterShop.contains("крафчу"), "got: " + crafterShop);
		
		// In TOWN without open store says in town, NOT trading
		final String townIdle = PhantomBrain.describeActualActivityRu(PhantomBrain.State.TOWN, true, false, false, "giran", null);
		check("Finding #3: TOWN without store does not claim trading", townIdle.contains("в городе") && !townIdle.contains("торгую"), "got: " + townIdle);
	}
	
	private static void testFinding4NoCheatTeleports(Path phantomSrcDir) throws Exception
	{
		final String brainSrc = Files.readString(phantomSrcDir.resolve("PhantomBrain.java"));
		final String raidSrc = Files.readString(phantomSrcDir.resolve("world/PhantomRaidBossCoordinator.java"));
		check("Finding #4: PhantomBrain.thinkFollow no longer calls teleportNear(leader)", !brainSrc.contains("teleportNear(leader)"));
		check("Finding #4: PhantomRaidBossCoordinator no longer blinks directly onto RB at dist > 4500", !raidSrc.contains("p.teleToLocation(approach, false)"));
	}
	
	private static void testFinding5SpoilerSweeperInSoloFarm(Path phantomSrcDir) throws Exception
	{
		check("Finding #5: shouldSweepCorpseBeforeRelease true for own spoiled dead mob", PhantomBrain.shouldSweepCorpseBeforeRelease(true, true, 1001, 1001));
		check("Finding #5: shouldSweepCorpseBeforeRelease false for other spoiler", !PhantomBrain.shouldSweepCorpseBeforeRelease(true, true, 2002, 1001));
		check("Finding #5: shouldSweepCorpseBeforeRelease false for unspoiled mob", !PhantomBrain.shouldSweepCorpseBeforeRelease(true, false, 1001, 1001));
		check("Finding #5: shouldSweepCorpseBeforeRelease false for alive mob", !PhantomBrain.shouldSweepCorpseBeforeRelease(false, true, 1001, 1001));
		
		final String brainSrc = Files.readString(phantomSrcDir.resolve("PhantomBrain.java"));
		final int farmIdx = brainSrc.indexOf("private void thinkFarm(long now)");
		final int sweepIdx = brainSrc.indexOf("shouldSweepCorpseBeforeRelease(", farmIdx);
		final int relIdx = brainSrc.indexOf("releaseTarget();", sweepIdx);
		check("Finding #5: thinkFarm invokes Sweeper check BEFORE releaseTarget()", (farmIdx > 0) && (sweepIdx > farmIdx) && (relIdx > sweepIdx));
	}
	
	private static void testFinding6HonestRaidBossKillAttribution()
	{
		// Exact audit scenario: 4 members, all alive, membersGathered=false at 15s, 30s, 45s, 60s, 75s, boss gone at 90s
		final BossCandidate boss = new BossCandidate(25001, "Greyclaw Kutus", 23, 10000, 20000, -3000, false, false);
		final long t0 = 1_000_000L;
		final PhantomRaidBossCoordinator rb = PhantomRaidBossCoordinator.getInstance();
		final RaidExpedition unengaged = rb.createExpeditionForTest(10, 100, 101, List.of(100, 101, 102, 103), boss, "gludio", t0);
		
		check("Finding #6: t=15s GATHERING", PhantomRaidBossCoordinator.evaluateTransition(unengaged, t0 + 15_000L, false, true, 1.0) == RaidState.GATHERING);
		check("Finding #6: t=30s MARCHING", PhantomRaidBossCoordinator.evaluateTransition(unengaged, t0 + 30_000L, false, true, 1.0) == RaidState.MARCHING);
		check("Finding #6: t=75s ENGAGING (by timeout, not gathered)", PhantomRaidBossCoordinator.evaluateTransition(unengaged, t0 + 75_000L, false, true, 1.0) == RaidState.ENGAGING);
		check("Finding #6: unengaged expedition hasEngagedBoss() == false", !unengaged.hasEngagedBoss());
		final RaidState s90 = PhantomRaidBossCoordinator.evaluateTransition(unengaged, t0 + 90_000L, false, false, 1.0);
		check("Finding #6: t=90s boss gone without engagement -> BOSS_STOLEN_OR_UNAVAILABLE (NOT BOSS_KILLED)", (s90 == RaidState.DISPERSING) && (unengaged.getDisperseReason() == DisperseReason.BOSS_STOLEN_OR_UNAVAILABLE), "got " + s90 + " / " + unengaged.getDisperseReason());
		
		// Positive case: CP actually gathered & engaged -> BOSS_KILLED
		final RaidExpedition engaged = rb.createExpeditionForTest(11, 200, 201, List.of(200, 201, 202, 203), boss, "gludio", t0);
		PhantomRaidBossCoordinator.evaluateTransition(engaged, t0 + 30_000L, false, true, 1.0); // -> MARCHING
		PhantomRaidBossCoordinator.evaluateTransition(engaged, t0 + 45_000L, true, true, 1.0);  // -> ENGAGING (gathered!)
		final RaidState sKill = PhantomRaidBossCoordinator.evaluateTransition(engaged, t0 + 90_000L, true, false, 1.0);
		check("Finding #6: gathered & engaged CP gets BOSS_KILLED", (sKill == RaidState.DISPERSING) && (engaged.getDisperseReason() == DisperseReason.BOSS_KILLED), "got " + sKill + " / " + engaged.getDisperseReason());
	}
	
	private static void testFinding7OrderInvariantPriceTrackerAndStrictX1(Path distDir) throws Exception
	{
		// Exact 12-cycle audit experiment: BUY=100, SELL=200 in both orders -> both must give exact 150!
		final PriceTracker buyFirst = new PriceTracker();
		final PriceTracker sellFirst = new PriceTracker();
		long now = 1_000_000L;
		for (int i = 0; i < 12; i++)
		{
			buyFirst.record(100L, ObservationKind.BUY, true, now);
			buyFirst.record(200L, ObservationKind.SELL, true, now + 1);
			
			sellFirst.record(200L, ObservationKind.SELL, true, now);
			sellFirst.record(100L, ObservationKind.BUY, true, now + 1);
			now += 60_000L;
		}
		final long estBuyFirst = buyFirst.clampedEstimate();
		final long estSellFirst = sellFirst.clampedEstimate();
		check("Finding #7: PriceTracker BUY->SELL == 150", estBuyFirst == 150L, "got " + estBuyFirst);
		check("Finding #7: PriceTracker SELL->BUY == 150 (order-invariant)", estSellFirst == 150L, "got " + estSellFirst);
		check("Finding #7: Order invariance BUY->SELL == SELL->BUY", estBuyFirst == estSellFirst, estBuyFirst + " vs " + estSellFirst);
		
		// Executed deal takes precedence over unexecuted listings
		buyFirst.record(175L, ObservationKind.EXECUTED_DEAL, true, now);
		check("Finding #7: EXECUTED_DEAL (175) takes precedence over listings", buyFirst.clampedEstimate() == 175L, "got " + buyFirst.clampedEstimate());
		
		// StrictX1Economy default in Phantom.ini
		final Properties props = new Properties();
		try (var in = Files.newInputStream(distDir.resolve("config/Custom/Phantom.ini")))
		{
			props.load(in);
		}
		check("Finding #7: Phantom.ini StrictX1Economy = True", "True".equalsIgnoreCase(props.getProperty("StrictX1Economy", "")));
		final int perLvl = Integer.parseInt(props.getProperty("BootstrapAdenaPerLevel", "4000").trim());
		check("Finding #7: BootstrapAdenaPerLevel <= 500 (strict x1 pocket money)", perLvl > 0 && perLvl <= 500, "got " + perLvl);
	}
	
	private static void testFinding8DiscountedUcbAndDestroyerLimits()
	{
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		le.clear();
		PhantomConfig.LEARNING_ENABLED = true;
		
		// Destroyer LIMIT_PREP death context must NOT raise retreat threshold
		final double beforeRetreat = le.getSurvivalProfile("TITAN").retreatThresholdPct();
		le.recordDeathMistake("TITAN", true, 20.0, true);
		le.recordDeathMistake("TITAN", true, 18.0, true);
		final double afterLimitPrepDeath = le.getSurvivalProfile("TITAN").retreatThresholdPct();
		check("Finding #8: Destroyer LIMIT_PREP deaths do NOT raise retreat threshold", Math.abs(afterLimitPrepDeath - beforeRetreat) < 0.001, beforeRetreat + " -> " + afterLimitPrepDeath);
		
		// Non-limit-prep death DOES raise retreat threshold
		final double beforeArcher = le.getSurvivalProfile("ARCHER").retreatThresholdPct();
		le.recordDeathMistake("ARCHER", true, 20.0, false);
		check("Finding #8: Normal death DOES raise survival threshold", le.getSurvivalProfile("ARCHER").retreatThresholdPct() > beforeArcher, beforeArcher + " -> " + le.getSurvivalProfile("ARCHER").retreatThresholdPct());
		
		// Discounted UCB: crowding penalty & stage decay & per-phantom diversity
		le.recordSpotOutcome("WARRIOR", 30, "spot_alpha", 1800.0, 2200.0, false);
		le.recordSpotOutcome("WARRIOR", 30, "spot_alpha", 1800.0, 2200.0, false);
		final double uncrowded = le.computeSpotUcbScore("WARRIOR", 30, "spot_alpha", 10L, 1, 6, 1001);
		final double crowded = le.computeSpotUcbScore("WARRIOR", 30, "spot_alpha", 10L, 7, 6, 1001);
		check("Finding #8: Crowded spot receives Discounted UCB penalty", crowded < (uncrowded - 0.30), uncrowded + " vs " + crowded);
		
		// Stage transition decays old rewards
		final double beforeStage = le.computeSpotUcbScore("WARRIOR", 30, "spot_alpha", 10L, 0, 6, 0);
		le.onStageChanged("C");
		final double afterStage = le.computeSpotUcbScore("WARRIOR", 30, "spot_alpha", 10L, 0, 6, 0);
		check("Finding #8: onStageChanged('C') decays legacy spot reward", afterStage != beforeStage, beforeStage + " vs " + afterStage);
		
		// Destroyer TITAN profile has 3 distinct limit rules: Zealot (420), Frenzy (176), Guts (139)
		final List<CombatRule> titanRules = MeleeFighterProfiles.TITAN.rules();
		final boolean hasZealot = titanRules.stream().anyMatch(r -> r.name().equals("titan.zealot"));
		final boolean hasFrenzy = titanRules.stream().anyMatch(r -> r.name().equals("titan.frenzy"));
		final boolean hasGuts = titanRules.stream().anyMatch(r -> r.name().equals("titan.guts"));
		check("Finding #8: TITAN splits Zealot / Frenzy / Guts into 3 distinct rules", hasZealot && hasFrenzy && hasGuts);
	}
}
