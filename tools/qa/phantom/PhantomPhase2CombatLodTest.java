import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.RealPlayerPoint;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatContext;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatHelpers;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatRule;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatStrategy;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Automated JDK 27 verification harness for Phantom Phase 2:
 * Proximity LOD (PhantomLodManager) + Strategy-Trigger-Action Combat Engine + 31 Interlude class profiles.
 */
public final class PhantomPhase2CombatLodTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("[PASS] " + name + (detail != null ? " :: " + detail : ""));
		}
		else
		{
			failed++;
			System.err.println("[FAIL] " + name + (detail != null ? " :: " + detail : ""));
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path repoRoot = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
		final Path distGame = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game");
		final Path skillsDir = distGame.resolve("data/stats/skills");
		
		// 1. All 31 Interlude 3rd classes resolve to 31 distinct non-null profiles
		final Set<String> thirdClassProfileIds = new HashSet<>();
		int thirdClassCount = 0;
		for (int id = 88; id <= 118; id++)
		{
			final PlayerClass pc = PlayerClass.getPlayerClass(id);
			if (pc != null)
			{
				thirdClassCount++;
				final CombatStrategy strat = PhantomClassRegistry.strategyFor(pc);
				if (strat != null)
				{
					thirdClassProfileIds.add(strat.id());
				}
			}
		}
		check("registry.all_31_third_classes",
			(thirdClassCount == 31) && (thirdClassProfileIds.size() == 31) && (PhantomClassRegistry.allProfiles().size() == 31),
			"thirdClasses=" + thirdClassCount + " distinctProfiles=" + thirdClassProfileIds.size());
		
		// 2. All PlayerClass enum values (0th/1st/2nd/3rd) explicitly mapped and non-null
		int mappedCount = 0;
		for (PlayerClass pc : PlayerClass.values())
		{
			if (PhantomClassRegistry.allMappings().containsKey(pc) && (PhantomClassRegistry.strategyFor(pc) != null))
			{
				mappedCount++;
			}
		}
		check("registry.all_predecessors_mapped",
			mappedCount == PlayerClass.values().length,
			"mapped=" + mappedCount + "/" + PlayerClass.values().length);
		
		// 3. Every skill ID referenced across all 31 profiles exists in dist/game/data/stats/skills/*.xml
		final Set<Integer> xmlSkillIds = new HashSet<>();
		final Pattern skillPat = Pattern.compile("<skill\\s+id=\"(\\d+)\"");
		try (DirectoryStream<Path> ds = Files.newDirectoryStream(skillsDir, "*.xml"))
		{
			for (Path f : ds)
			{
				final String content = Files.readString(f, StandardCharsets.UTF_8);
				final Matcher m = skillPat.matcher(content);
				while (m.find())
				{
					xmlSkillIds.add(Integer.parseInt(m.group(1)));
				}
			}
		}
		final Set<Integer> referenced = PhantomClassRegistry.allReferencedSkillIds();
		final List<Integer> missingSkills = new ArrayList<>();
		for (int sid : referenced)
		{
			if (!xmlSkillIds.contains(sid))
			{
				missingSkills.add(sid);
			}
		}
		check("skills.all_referenced_exist_in_datapack",
			!referenced.isEmpty() && missingSkills.isEmpty(),
			"referenced=" + referenced.size() + " datapackTotal=" + xmlSkillIds.size() + " missing=" + missingSkills);
		
		// 4. Healer triage priority (Cardinal & Eva's Saint)
		final CombatStrategy cardinal = PhantomClassRegistry.strategyFor(PlayerClass.CARDINAL);
		final CombatContext healerSelfCrit = CombatContext.forUnitTest(LodTier.MICRO, 35, 80, 100, 90, 400, false, true, false, false, false, false, false, 50, true, 40, true, false, 0, 0, 1000L);
		final CombatRule rHealerSelf = PhantomCombatEngine.selectBestMatchingRule(healerSelfCrit, cardinal);
		check("combat.healer_self_heal_over_nuke",
			(rHealerSelf != null) && (rHealerSelf.name().contains("emergency_hp_potion") || rHealerSelf.name().contains("self_heal")),
			"selected=" + (rHealerSelf != null ? rHealerSelf.name() : "null"));
		
		final CombatContext healerRez = CombatContext.forUnitTest(LodTier.MICRO, 85, 80, 100, 90, 400, false, true, false, false, false, false, false, 60, true, 80, false, false, 0, 0, 1000L);
		final CombatRule rHealerRez = PhantomCombatEngine.selectBestMatchingRule(healerRez, cardinal);
		check("combat.healer_resurrect_over_party_heal",
			(rHealerRez != null) && rHealerRez.name().equals("cardinal.resurrect_ally"),
			"selected=" + (rHealerRez != null ? rHealerRez.name() : "null"));
		
		final CombatContext healerPartyHeal = CombatContext.forUnitTest(LodTier.MICRO, 90, 80, 100, 90, 400, false, true, false, false, false, false, false, 55, false, 80, false, false, 0, 0, 1000L);
		final CombatRule rHealerParty = PhantomCombatEngine.selectBestMatchingRule(healerPartyHeal, cardinal);
		check("combat.healer_party_heal_over_nuke",
			(rHealerParty != null) && rHealerParty.name().equals("cardinal.party_heal"),
			"selected=" + (rHealerParty != null ? rHealerParty.name() : "null"));
		
		// 5. Spoiler Spoil + Sweep priority
		final CombatStrategy spoiler = PhantomClassRegistry.strategyFor(PlayerClass.FORTUNE_SEEKER);
		final CombatContext sweepCtx = CombatContext.forUnitTest(LodTier.MICRO, 90, 80, 100, 0, 60, false, true, true, true, true, false, false, 100, false, 100, false, false, 0, 0, 1000L);
		final CombatRule rSweep = PhantomCombatEngine.selectBestMatchingRule(sweepCtx, spoiler);
		check("combat.spoiler_sweeper_on_dead_spoiled",
			(rSweep != null) && rSweep.name().equals("spoiler.sweeper"),
			"selected=" + (rSweep != null ? rSweep.name() : "null"));
		
		final CombatContext spoilCtx = CombatContext.forUnitTest(LodTier.MICRO, 90, 80, 100, 100, 80, false, true, false, false, false, false, false, 100, false, 100, false, false, 0, 0, 1000L);
		final CombatRule rSpoil = PhantomCombatEngine.selectBestMatchingRule(spoilCtx, spoiler);
		// Note: spoiler.spoil requires ctx.target != null in live run; verify priority ordering of spoil > stun > spoil_crush
		final CombatRule spoilRule = spoiler.rules().stream().filter(r -> r.name().equals("spoiler.spoil")).findFirst().orElse(null);
		final CombatRule sweepRule = spoiler.rules().stream().filter(r -> r.name().equals("spoiler.sweeper")).findFirst().orElse(null);
		final CombatRule crushRule = spoiler.rules().stream().filter(r -> r.name().equals("spoiler.spoil_crush")).findFirst().orElse(null);
		check("combat.spoiler_priority_order",
			(sweepRule != null) && (spoilRule != null) && (crushRule != null)
				&& (sweepRule.priority() > spoilRule.priority()) && (spoilRule.priority() > crushRule.priority()),
			"sweep=" + (sweepRule != null ? sweepRule.priority() : -1)
				+ " spoil=" + (spoilRule != null ? spoilRule.priority() : -1)
				+ " crush=" + (crushRule != null ? crushRule.priority() : -1));
		
		// 6. Dagger behind-target math + MICRO-only reposition gating
		final int[] behindEast = CombatHelpers.computeBehindCoords(1000, 1000, 0, 50); // facing +X -> behind is -X
		final int[] behindNorth = CombatHelpers.computeBehindCoords(1000, 1000, 16384, 50); // facing +Y -> behind is -Y
		check("combat.dagger_behind_math",
			(behindEast[0] == 950) && (behindEast[1] == 1000)
				&& CombatHelpers.isBehindCoords(behindEast[0], behindEast[1], 1000, 1000, 0)
				&& !CombatHelpers.isBehindCoords(1050, 1000, 1000, 1000, 0)
				&& (behindNorth[0] == 1000) && (behindNorth[1] == 950)
				&& CombatHelpers.isBehindCoords(behindNorth[0], behindNorth[1], 1000, 1000, 16384),
			"behindEast=(" + behindEast[0] + "," + behindEast[1] + ") behindNorth=(" + behindNorth[0] + "," + behindNorth[1] + ")");
		
		final CombatStrategy adv = PhantomClassRegistry.strategyFor(PlayerClass.ADVENTURER);
		final CombatRule repoRule = adv.rules().stream().filter(r -> r.name().equals("adventurer.reposition_behind")).findFirst().orElse(null);
		check("combat.dagger_reposition_is_micro_only",
			(repoRule != null) && repoRule.isMicroOnly(),
			"rule=" + (repoRule != null ? repoRule.name() + " microOnly=" + repoRule.isMicroOnly() : "null"));
		
		// 7. Destroyer (Titan) low-HP Frenzy/Guts/Zealot trigger
		final CombatStrategy titan = PhantomClassRegistry.strategyFor(PlayerClass.TITAN);
		final CombatContext titanLowHp = CombatContext.forUnitTest(LodTier.MICRO, 26, 70, 100, 80, 70, false, true, false, false, false, false, false, 100, false, 100, false, false, 0, 0, 1000L);
		final CombatRule rTitan = PhantomCombatEngine.selectBestMatchingRule(titanLowHp, titan);
		check("combat.titan_low_hp_limits",
			(rTitan != null) && rTitan.name().equals("titan.low_hp_limits"),
			"selected=" + (rTitan != null ? rTitan.name() : "null"));
		
		// 8. BD & SWS dance/song rotation priority
		final CombatStrategy bd = PhantomClassRegistry.strategyFor(PlayerClass.SPECTRAL_DANCER);
		final CombatStrategy sws = PhantomClassRegistry.strategyFor(PlayerClass.SWORD_MUSE);
		final CombatContext bardCtx = CombatContext.forUnitTest(LodTier.MICRO, 95, 80, 100, 90, 100, false, true, false, false, false, false, false, 100, false, 100, false, false, 0, 0, 1000L);
		final CombatRule rBd = PhantomCombatEngine.selectBestMatchingRule(bardCtx, bd);
		final CombatRule rSws = PhantomCombatEngine.selectBestMatchingRule(bardCtx, sws);
		check("combat.bards_dance_song_priority",
			(rBd != null) && rBd.name().equals("bd.dance_rotation")
				&& (rSws != null) && rSws.name().equals("sws.song_rotation"),
			"bd=" + (rBd != null ? rBd.name() : "null") + " sws=" + (rSws != null ? rSws.name() : "null"));
		
		// 9. Necro (Soultaker) summon + Body to Mind + Transfer Pain
		final CombatStrategy necro = PhantomClassRegistry.strategyFor(PlayerClass.SOULTAKER);
		final CombatContext necroNoSum = CombatContext.forUnitTest(LodTier.MICRO, 90, 80, 100, 90, 500, false, true, false, false, false, false, false, 100, false, 100, false, false, 0, 0, 1000L);
		final CombatRule rNecroSum = PhantomCombatEngine.selectBestMatchingRule(necroNoSum, necro);
		final CombatContext necroLowMp = CombatContext.forUnitTest(LodTier.MICRO, 85, 30, 100, 90, 500, false, true, false, false, false, false, false, 100, false, 100, false, true, 90, 0, 1000L);
		final CombatRule rNecroBtm = PhantomCombatEngine.selectBestMatchingRule(necroLowMp, necro);
		check("combat.necro_summon_and_btm",
			(rNecroSum != null) && rNecroSum.name().equals("soultaker.summon_undead")
				&& (rNecroBtm != null) && rNecroBtm.name().equals("soultaker.body_to_mind"),
			"noSummon=" + (rNecroSum != null ? rNecroSum.name() : "null") + " lowMp=" + (rNecroBtm != null ? rNecroBtm.name() : "null"));
		
		// 10. Tank defensive CD + Summoner servitor heal + Archer kite micro-only
		final CombatStrategy pk = PhantomClassRegistry.strategyFor(PlayerClass.PHOENIX_KNIGHT);
		final CombatContext pkLowHp = CombatContext.forUnitTest(LodTier.MICRO, 32, 70, 100, 80, 80, false, true, false, false, false, false, false, 100, false, 100, false, false, 0, 0, 1000L);
		final CombatRule rPk = PhantomCombatEngine.selectBestMatchingRule(pkLowHp, pk);
		
		final CombatStrategy warlock = PhantomClassRegistry.strategyFor(PlayerClass.ARCANA_LORD);
		final CombatContext sumHurt = CombatContext.forUnitTest(LodTier.MICRO, 95, 80, 100, 80, 400, false, true, false, false, false, false, false, 100, false, 100, false, true, 45, 0, 1000L);
		final CombatRule rSumHeal = PhantomCombatEngine.selectBestMatchingRule(sumHurt, warlock);
		
		final CombatStrategy sag = PhantomClassRegistry.strategyFor(PlayerClass.SAGITTARIUS);
		final CombatRule kiteRule = sag.rules().stream().filter(r -> r.name().equals("sagittarius.kite_stepback")).findFirst().orElse(null);
		check("combat.tank_summoner_archer_rules",
			(rPk != null) && rPk.name().equals("phoenix_knight.defensive_cd")
				&& (rSumHeal != null) && rSumHeal.name().equals("arcana_lord.servitor_heal")
				&& (kiteRule != null) && kiteRule.isMicroOnly(),
			"pk=" + (rPk != null ? rPk.name() : "null") + " warlock=" + (rSumHeal != null ? rSumHeal.name() : "null") + " kiteMicro=" + (kiteRule != null && kiteRule.isMicroOnly()));
		
		// 11. PhantomLodManager tier transitions, PvP/party override, tick scaling, atomic counters
		final List<RealPlayerPoint> snap = List.of(new RealPlayerPoint(1, 10000, 10000, -3000, 0));
		final LodTier tMicro = PhantomLodManager.evaluateTier(12000, 10000, 0, false, snap, 3000, 9000);
		final LodTier tMeso = PhantomLodManager.evaluateTier(16000, 10000, 0, false, snap, 3000, 9000);
		final LodTier tMacro = PhantomLodManager.evaluateTier(25000, 10000, 0, false, snap, 3000, 9000);
		final LodTier tDiffInst = PhantomLodManager.evaluateTier(10000, 10000, 7, false, snap, 3000, 9000);
		final LodTier tForceMicro = PhantomLodManager.evaluateTier(50000, 50000, 0, true, snap, 3000, 9000);
		final LodTier tEmpty = PhantomLodManager.evaluateTier(10000, 10000, 0, false, List.of(), 3000, 9000);
		check("lod.tier_transitions",
			(tMicro == LodTier.MICRO) && (tMeso == LodTier.MESO) && (tMacro == LodTier.MACRO)
				&& (tDiffInst == LodTier.MACRO) && (tForceMicro == LodTier.MICRO) && (tEmpty == LodTier.MACRO),
			"micro=" + tMicro + " meso=" + tMeso + " macro=" + tMacro + " diffInst=" + tDiffInst + " forceMicro=" + tForceMicro + " empty=" + tEmpty);
		
		PhantomConfig.LOD_ENABLED = true;
		PhantomConfig.LOD_MESO_TICK_MULTIPLIER = 2.5;
		PhantomConfig.LOD_MACRO_TICK_MULTIPLIER = 5.5;
		final long dMicro = PhantomLodManager.scaleDelayMs(1000L, LodTier.MICRO);
		final long dMeso = PhantomLodManager.scaleDelayMs(1000L, LodTier.MESO);
		final long dMacro = PhantomLodManager.scaleDelayMs(1000L, LodTier.MACRO);
		check("lod.tick_scaling",
			(dMicro == 1000L) && (dMeso == 2500L) && (dMacro == 5500L),
			"micro=" + dMicro + "ms meso=" + dMeso + "ms macro=" + dMacro + "ms");
		
		final PhantomLodManager lod = PhantomLodManager.getInstance();
		lod.clear();
		lod.recordTier(101, LodTier.MICRO);
		lod.recordTier(102, LodTier.MESO);
		lod.recordTier(103, LodTier.MACRO);
		lod.recordTier(102, LodTier.MICRO); // transition MESO -> MICRO
		lod.remove(103); // remove MACRO
		check("lod.atomic_counters",
			(lod.getMicroCount() == 2) && (lod.getMesoCount() == 0) && (lod.getMacroCount() == 0),
			lod.stats());
		lod.clear();
		
		// 12. Production invariants in Phantom.ini, FakePlayers.ini, Rates.ini, Stage.ini
		final Properties pIni = new Properties();
		try (var r = Files.newBufferedReader(distGame.resolve("config/Custom/Phantom.ini"), StandardCharsets.UTF_8))
		{
			pIni.load(r);
		}
		final Properties fpIni = new Properties();
		try (var r = Files.newBufferedReader(distGame.resolve("config/Custom/FakePlayers.ini"), StandardCharsets.UTF_8))
		{
			fpIni.load(r);
		}
		check("invariants.production_defaults",
			"False".equalsIgnoreCase(pIni.getProperty("Enabled"))
				&& "0".equals(pIni.getProperty("AutoSpawnCount"))
				&& "template".equalsIgnoreCase(pIni.getProperty("ChatBrain"))
				&& "".equals(pIni.getProperty("GrokApiKey", "").trim())
				&& "True".equalsIgnoreCase(pIni.getProperty("LodEnabled"))
				&& "3000".equals(pIni.getProperty("LodMicroRadius"))
				&& "9000".equals(pIni.getProperty("LodMesoRadius"))
				&& "False".equalsIgnoreCase(fpIni.getProperty("EnableFakePlayers")),
			"Enabled=" + pIni.getProperty("Enabled") + " AutoSpawn=" + pIni.getProperty("AutoSpawnCount")
				+ " LodEnabled=" + pIni.getProperty("LodEnabled") + " FakePlayers=" + fpIni.getProperty("EnableFakePlayers"));
		
		System.out.println("=== SUMMARY: passed=" + passed + " failed=" + failed + " ===");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
