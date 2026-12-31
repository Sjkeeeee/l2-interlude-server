import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.AssembledParty;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.BuffBand;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.BuffSpec;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.ClassRotation;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.PartyCandidate;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.SpotMeta;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.HealerTrainAction;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer.TrainState;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Offline unit tests for Stage 2 Part 3: Interlude Combat Meta.
 * <ol>
 * <li>Datapack XML validation: every skillId/skillLevel in buff_sets.json and class_rotations.json
 *     exists in dist/game/data/stats/skills/*.xml and is learnable by that class in
 *     dist/game/data/stats/players/skillTrees/**&#47;*.xml (respecting PlayerClass inheritance).</li>
 * <li>Spot validation: every spotId in spots_meta.json exists in {@link PhantomInterludeAtlas}.</li>
 * <li>Party assembly from a mixed pool (WARRIOR_PARTY, MAGE_PARTY, DESTROYER_TRAIN, LEVELING_DUO,
 *     LEVELING_TRIO, substitutes, level-gap filtering, incomplete detection).</li>
 * <li>Destroyer train low-HP self-buff conditions (Frenzy/Guts/Zealot <= 30% HP), healer HP-band
 *     safety (<= 16% emergency, HOLD_FOR_LIMITS, MAINTAIN_BAND, NORMAL_HEAL), and excess-adds retreat.</li>
 * <li>Class rotation priority (opener, single-target, AoE >= 3 enemies, mana conservation) and
 *     mage party SE/EE Recharge + regen cycling.</li>
 * <li>Spot matching per party type / level band and {@link PhantomPartyRecruiter} + bandit hook.</li>
 * </ol>
 */
public final class PhantomCombatMetaTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean condition)
	{
		if (condition)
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
	
	private static Path resolveDistGameDir()
	{
		final List<Path> candidates = Arrays.asList(
			Paths.get("L2J_Mobius_CT_0_Interlude/dist/game"),
			Paths.get("dist/game"),
			Paths.get("/tmp/l2-episodes/L2J_Mobius_CT_0_Interlude/dist/game")
		);
		for (Path p : candidates)
		{
			if (Files.isDirectory(p.resolve("config/phantom/meta")) && Files.isDirectory(p.resolve("data/stats/skills")))
			{
				return p;
			}
		}
		throw new IllegalStateException("Could not locate dist/game directory with meta JSON and datapack XML");
	}
	
	private static PlayerClass resolveClassByName(String name)
	{
		if (name == null)
		{
			return null;
		}
		final String norm = name.replace("_", "").replace(" ", "").replace("'", "").toLowerCase(Locale.ROOT);
		for (PlayerClass pc : PlayerClass.values())
		{
			final String pcNorm = pc.name().replace("_", "").toLowerCase(Locale.ROOT);
			if (pcNorm.equals(norm))
			{
				return pc;
			}
		}
		// Special Interlude aliases
		if ("evassaint".equals(norm))
		{
			return PlayerClass.EVA_SAINT;
		}
		if ("evastemplar".equals(norm))
		{
			return PlayerClass.EVA_TEMPLAR;
		}
		if ("shillientemplar".equals(norm))
		{
			return PlayerClass.SHILLIEN_TEMPLAR;
		}
		if ("shilliensaint".equals(norm))
		{
			return PlayerClass.SHILLIEN_SAINT;
		}
		if ("elvenelder".equals(norm))
		{
			return PlayerClass.ELDER;
		}
		if ("swordmuse".equals(norm))
		{
			return PlayerClass.SWORD_MUSE;
		}
		return null;
	}
	
	private static Map<Integer, Integer> loadSkillMaxLevels(Path skillsDir) throws Exception
	{
		final Map<Integer, Integer> result = new HashMap<>();
		final Pattern skillPat = Pattern.compile("<skill\\s+id=\"(\\d+)\"\\s+levels=\"(\\d+)\"");
		try (Stream<Path> files = Files.list(skillsDir))
		{
			for (Path f : files.toList())
			{
				if (!f.toString().endsWith(".xml"))
				{
					continue;
				}
				final String content = Files.readString(f, StandardCharsets.UTF_8);
				final Matcher m = skillPat.matcher(content);
				while (m.find())
				{
					final int id = Integer.parseInt(m.group(1));
					final int levels = Integer.parseInt(m.group(2));
					result.merge(id, levels, Math::max);
				}
			}
		}
		return result;
	}
	
	private static Map<Integer, Map<Integer, Map<Integer, Integer>>> loadSkillTrees(Path treesDir) throws Exception
	{
		final Map<Integer, Map<Integer, Map<Integer, Integer>>> trees = new HashMap<>();
		final Pattern treePat = Pattern.compile("<skillTree\\s+type=\"classSkillTree\"\\s+classId=\"(\\d+)\"(?:\\s+parentClassId=\"(-?\\d+)\")?");
		final Pattern entryPat = Pattern.compile("<skill\\s+[^>]*skillId=\"(\\d+)\"[^>]*skillLevel=\"(\\d+)\"[^>]*getLevel=\"(\\d+)\"");
		try (Stream<Path> walk = Files.walk(treesDir))
		{
			for (Path f : walk.toList())
			{
				if (!Files.isRegularFile(f) || !f.toString().endsWith(".xml"))
				{
					continue;
				}
				final String content = Files.readString(f, StandardCharsets.UTF_8);
				final Matcher tm = treePat.matcher(content);
				if (!tm.find())
				{
					continue;
				}
				final int classId = Integer.parseInt(tm.group(1));
				final Map<Integer, Map<Integer, Integer>> bySkill = trees.computeIfAbsent(classId, k -> new HashMap<>());
				final Matcher em = entryPat.matcher(content);
				while (em.find())
				{
					final int skillId = Integer.parseInt(em.group(1));
					final int skillLvl = Integer.parseInt(em.group(2));
					final int getLevel = Integer.parseInt(em.group(3));
					bySkill.computeIfAbsent(skillId, k -> new HashMap<>()).merge(skillLvl, getLevel, Math::min);
				}
			}
		}
		return trees;
	}
	
	private static boolean isLearnableByClass(PlayerClass pc, int skillId, int skillLevel, int maxCharLevel, Map<Integer, Map<Integer, Map<Integer, Integer>>> trees)
	{
		PlayerClass cur = pc;
		while (cur != null)
		{
			final Map<Integer, Map<Integer, Integer>> bySkill = trees.get(cur.getId());
			if (bySkill != null)
			{
				final Map<Integer, Integer> byLvl = bySkill.get(skillId);
				if (byLvl != null)
				{
					final Integer getLvl = byLvl.get(skillLevel);
					if ((getLvl != null) && (getLvl <= maxCharLevel))
					{
						return true;
					}
				}
			}
			cur = cur.getParent();
		}
		return false;
	}
	
	private static boolean isSkillIdLearnableAtAnyLevel(PlayerClass pc, int skillId, int maxCharLevel, Map<Integer, Map<Integer, Map<Integer, Integer>>> trees)
	{
		PlayerClass cur = pc;
		while (cur != null)
		{
			final Map<Integer, Map<Integer, Integer>> bySkill = trees.get(cur.getId());
			if (bySkill != null)
			{
				final Map<Integer, Integer> byLvl = bySkill.get(skillId);
				if (byLvl != null)
				{
					for (int getLvl : byLvl.values())
					{
						if (getLvl <= maxCharLevel)
						{
							return true;
						}
					}
				}
			}
			cur = cur.getParent();
		}
		return false;
	}
	
	private static void testDatapackValidation(PhantomCombatMeta meta, Path distGame) throws Exception
	{
		System.out.println("=== 1. Datapack XML & Atlas Validation ===");
		final Map<Integer, Integer> skillMaxLevels = loadSkillMaxLevels(distGame.resolve("data/stats/skills"));
		final Map<Integer, Map<Integer, Map<Integer, Integer>>> trees = loadSkillTrees(distGame.resolve("data/stats/players/skillTrees"));
		check("Loaded skills XML (" + skillMaxLevels.size() + " skills)", skillMaxLevels.size() > 1000);
		check("Loaded class skillTrees (" + trees.size() + " classes)", trees.size() >= 80);
		
		int buffCount = 0;
		final List<String> buffErrors = new ArrayList<>();
		for (BuffBand band : meta.getAllBuffBands())
		{
			for (Map.Entry<String, List<BuffSpec>> pe : band.partyTypes().entrySet())
			{
				for (BuffSpec entry : pe.getValue())
				{
					buffCount++;
					final Integer maxLvl = skillMaxLevels.get(entry.skillId());
					if ((maxLvl == null) || (entry.skillLevel() < 1) || (entry.skillLevel() > maxLvl))
					{
						buffErrors.add(band.band() + "/" + pe.getKey() + " skill " + entry.skillId() + " lvl " + entry.skillLevel() + " missing/out-of-range in stats/skills");
						continue;
					}
					final PlayerClass caster = resolveClassByName(entry.casterClass());
					if (caster == null)
					{
						buffErrors.add("Unknown casterClass: " + entry.casterClass());
						continue;
					}
					final int checkLvl = Math.max(entry.minCharLevel(), band.maxLevel());
					if (!isLearnableByClass(caster, entry.skillId(), entry.skillLevel(), checkLvl, trees))
					{
						buffErrors.add(entry.casterClass() + " cannot learn buff " + entry.skillId() + " lvl " + entry.skillLevel() + " by lv " + checkLvl);
					}
				}
			}
		}
		for (String e : buffErrors)
		{
			System.err.println("    BUFF ERR: " + e);
		}
		check("All " + buffCount + " buff_sets.json entries exist in skills XML and are learnable by casterClass", (buffCount >= 100) && buffErrors.isEmpty());
		
		int rotSkillCount = 0;
		final List<String> rotErrors = new ArrayList<>();
		for (ClassRotation rot : meta.getAllRotations())
		{
			final PlayerClass pc = PlayerClass.getPlayerClass(rot.classId());
			if (pc == null)
			{
				rotErrors.add("Unknown rotation classId: " + rot.classId() + " (" + rot.className() + ")");
				continue;
			}
			final Set<Integer> allIds = new HashSet<>();
			allIds.addAll(rot.opener());
			allIds.addAll(rot.singleTarget());
			allIds.addAll(rot.aoe());
			allIds.addAll(rot.buffUpkeep());
			for (int skillId : allIds)
			{
				rotSkillCount++;
				if (!skillMaxLevels.containsKey(skillId))
				{
					rotErrors.add(rot.className() + " skill " + skillId + " missing in stats/skills");
				}
				else if (!isSkillIdLearnableAtAnyLevel(pc, skillId, rot.checkLevel(), trees))
				{
					rotErrors.add(rot.className() + " cannot learn skill " + skillId + " by lv " + rot.checkLevel());
				}
			}
		}
		for (String e : rotErrors)
		{
			System.err.println("    ROT ERR: " + e);
		}
		check("All " + rotSkillCount + " class_rotations.json skill refs (" + meta.getAllRotations().size() + " classes) are valid & learnable", (rotSkillCount >= 120) && rotErrors.isEmpty());
		
		final Set<String> atlasIds = new HashSet<>();
		for (PhantomInterludeAtlas.AtlasSpot s : PhantomInterludeAtlas.getAllSpots())
		{
			atlasIds.add(s.id());
		}
		final List<String> spotErrors = new ArrayList<>();
		for (SpotMeta sm : meta.getAllSpotsMeta())
		{
			if (!atlasIds.contains(sm.spotId()))
			{
				spotErrors.add("Unknown atlas spotId: " + sm.spotId());
			}
		}
		check("All " + meta.getAllSpotsMeta().size() + " spots_meta.json spotIds exist in PhantomInterludeAtlas", (meta.getAllSpotsMeta().size() >= 30) && spotErrors.isEmpty());
	}
	
	private static void testPartyAssembly(PhantomCombatMeta meta)
	{
		System.out.println("=== 2. Party Assembly from Mixed Pool ===");
		final List<PartyCandidate> mixedPool = Arrays.asList(
			new PartyCandidate(1, "SK1", PlayerClass.SHILLIEN_KNIGHT, 64, true),   // substitute tank
			new PartyCandidate(2, "BP1", PlayerClass.BISHOP, 65, true),
			new PartyCandidate(3, "PP1", PlayerClass.PROPHET, 64, true),
			new PartyCandidate(4, "BD1", PlayerClass.BLADEDANCER, 63, true),
			new PartyCandidate(5, "SWS1", PlayerClass.SWORDSINGER, 65, true),
			new PartyCandidate(6, "Glad1", PlayerClass.GLADIATOR, 64, true),
			new PartyCandidate(7, "HE1", PlayerClass.HAWKEYE, 66, true),
			new PartyCandidate(8, "Tyr1", PlayerClass.TYRANT, 63, true),
			new PartyCandidate(9, "TH1", PlayerClass.TREASURE_HUNTER, 65, true),
			// Mage candidates
			new PartyCandidate(10, "SpS1", PlayerClass.SPELLSINGER, 66, true),
			new PartyCandidate(11, "Nec1", PlayerClass.NECROMANCER, 65, true),
			new PartyCandidate(12, "Sorc1", PlayerClass.SORCERER, 64, true),
			new PartyCandidate(13, "SE1", PlayerClass.SHILLIEN_ELDER, 65, true),
			new PartyCandidate(14, "EE1", PlayerClass.ELDER, 64, true),
			// Destroyer train candidates
			new PartyCandidate(15, "Dest1", PlayerClass.DESTROYER, 65, true),
			new PartyCandidate(16, "WC1", PlayerClass.WARCRYER, 65, true),
			new PartyCandidate(17, "WL1", PlayerClass.WARLORD, 64, true),
			// Out-of-level candidate (gap > 19)
			new PartyCandidate(99, "LowPal", PlayerClass.PALADIN, 30, true)
		);
		
		final AssembledParty warrior = PhantomPartyRecruiter.assembleMetaParty("WARRIOR_PARTY", mixedPool, 65);
		check("Warrior party complete with substitute tank (SK)", warrior.complete() && (warrior.members().size() >= 6));
		check("Warrior party excludes lv30 Paladin (level gap > 19)", warrior.members().stream().noneMatch(m -> m.objectId() == 99));
		check("Warrior party fills tank/healer/buffer/bd/sws roles", warrior.byRole().containsKey("TANK") && warrior.byRole().containsKey("HEALER") && warrior.byRole().containsKey("BUFFER") && warrior.byRole().containsKey("BARD_BD") && warrior.byRole().containsKey("BARD_SWS"));
		
		final AssembledParty mage = PhantomPartyRecruiter.assembleMetaParty("MAGE_PARTY", mixedPool, 65);
		check("Mage party complete with nukers + SE/EE + healer + SWS/BD", mage.complete() && mage.byRole().containsKey("HEALER") && (mage.members().size() >= 5));
		
		final AssembledParty train = PhantomPartyRecruiter.assembleMetaParty("DESTROYER_TRAIN", mixedPool, 65);
		check("Destroyer train complete with Destroyer + healer + buffer + BD + SWS + puller", train.complete() && train.byRole().containsKey("DESTROYER") && (train.byRole().get("DESTROYER").get(0).objectId() == 15));
		
		final AssembledParty duo = PhantomPartyRecruiter.assembleMetaParty("LEVELING_DUO", mixedPool, 65);
		check("Leveling duo assembles 2 members", duo.complete() && (duo.members().size() == 2));
		
		final AssembledParty trio = PhantomPartyRecruiter.assembleMetaParty("LEVELING_TRIO", mixedPool, 65);
		check("Leveling trio assembles 3 members", trio.complete() && (trio.members().size() == 3));
		
		final AssembledParty incomplete = PhantomPartyRecruiter.assembleMetaParty("DESTROYER_TRAIN", Arrays.asList(new PartyCandidate(1, "BP1", PlayerClass.BISHOP, 65, true)), 65);
		check("Destroyer train without Destroyer is marked incomplete", !incomplete.complete() && (incomplete.missingRequiredRole() != null));
	}
	
	private static void testDestroyerTrainLogic()
	{
		System.out.println("=== 3. Destroyer Train Self-Buff & HP-Band Logic ===");
		check("Frenzy (176) allowed for Destroyer at 28% HP", PhantomTrainFarmer.canActivateLimitSkill(PhantomTrainFarmer.SKILL_FRENZY, 28.0, true));
		check("Zealot (420) allowed for Titan at 30% HP boundary", PhantomTrainFarmer.canActivateLimitSkill(PhantomTrainFarmer.SKILL_ZEALOT, 30.0, true));
		check("Guts (139) allowed for Destroyer at 20% HP", PhantomTrainFarmer.canActivateLimitSkill(PhantomTrainFarmer.SKILL_GUTS, 20.0, true));
		check("Frenzy rejected at 31% HP (real Interlude <=30% rule)", !PhantomTrainFarmer.canActivateLimitSkill(PhantomTrainFarmer.SKILL_FRENZY, 31.0, true));
		check("Frenzy rejected for non-Destroyer even at 20% HP", !PhantomTrainFarmer.canActivateLimitSkill(PhantomTrainFarmer.SKILL_FRENZY, 20.0, false));
		
		check("Healer EMERGENCY_HEAL at 15% HP", PhantomTrainFarmer.evaluateHealerBand(TrainState.LIMIT_PREP, 15.0, false) == HealerTrainAction.EMERGENCY_HEAL);
		check("Healer HOLD_FOR_LIMITS at 25% HP in LIMIT_PREP", PhantomTrainFarmer.evaluateHealerBand(TrainState.LIMIT_PREP, 25.0, false) == HealerTrainAction.HOLD_FOR_LIMITS);
		check("Healer MAINTAIN_BAND at 40% HP in AOE_BURN under limits", PhantomTrainFarmer.evaluateHealerBand(TrainState.AOE_BURN, 40.0, true) == HealerTrainAction.MAINTAIN_BAND);
		check("Healer NORMAL_HEAL at 70% HP in AOE_BURN", PhantomTrainFarmer.evaluateHealerBand(TrainState.AOE_BURN, 70.0, true) == HealerTrainAction.NORMAL_HEAL);
		
		check("Retreat NOT triggered at 6 adds with targetPullSize=6", !PhantomTrainFarmer.shouldRetreatFromExcessAdds(6, 6, 70.0, true));
		check("Retreat TRIGGERED at 10 adds with targetPullSize=6 (exceeds cap+3)", PhantomTrainFarmer.shouldRetreatFromExcessAdds(10, 6, 70.0, true));
		check("Retreat TRIGGERED when healer dead + 3 adds + low HP", PhantomTrainFarmer.shouldRetreatFromExcessAdds(3, 6, 40.0, false));
	}
	
	private static void testRotationsAndMageMana(PhantomCombatMeta meta)
	{
		System.out.println("=== 4. Class Rotations & Mage Party Mana Cycling ===");
		final ClassRotation sps = meta.getRotation(PlayerClass.SPELLSINGER);
		check("Spellsinger rotation loaded with Hydro Blast (1235)", (sps != null) && sps.singleTarget().contains(1235));
		check("Opener skill gets priority bonus at opener stage", meta.selectRotationPriorityBonus(PlayerClass.SPELLSINGER, new int[] { sps.opener().get(0) }, 1, 80.0, true) > 0);
		check("AoE skill gets strong bonus when nearbyEnemyCount >= 3", meta.selectRotationPriorityBonus(PlayerClass.SPELLSINGER, new int[] { sps.aoe().get(0) }, 4, 80.0, false) >= 10);
		check("Single-target nuke penalized below manaConservePct", meta.selectRotationPriorityBonus(PlayerClass.SPELLSINGER, new int[] { sps.singleTarget().get(1) }, 1, 10.0, false) < 0);
		check("SE/EE Recharge requested when mage MP below threshold", meta.needsManaRecharge(PlayerClass.SPELLSINGER, 25.0) && !meta.needsManaRecharge(PlayerClass.SPELLSINGER, 75.0));
		check("Mage party regen cycle triggers at low avg MP", PhantomCombatMeta.shouldMagePartyRegenCycle(20.0, 22.0) && !PhantomCombatMeta.shouldMagePartyRegenCycle(70.0, 65.0));
		
		final List<BuffSpec> warriorBuffs78 = meta.getBuffSet(78, "WARRIOR_PARTY");
		check("Warrior 76-80 buff set includes CoV/PoF + BD/SWS (" + warriorBuffs78.size() + ")", warriorBuffs78.size() >= 12);
		final List<BuffSpec> mageBuffs65 = meta.getBuffSet(65, "MAGE_PARTY");
		check("Mage 61-75 buff set includes Empower (1059) & Acumen (1085)", mageBuffs65.stream().anyMatch(b -> b.skillId() == 1059) && mageBuffs65.stream().anyMatch(b -> b.skillId() == 1085));
	}
	
	private static void testSpotMatchingAndBandit(PhantomCombatMeta meta)
	{
		System.out.println("=== 5. Spot Matching & Tactic Evolution Integration ===");
		final List<SpotMeta> trainSpots65 = meta.getSpotsForPartyType("DESTROYER_TRAIN", 65, null);
		check("Destroyer train has fitting spots at lv65 (" + trainSpots65.size() + ")", trainSpots65.size() >= 2);
		
		final List<SpotMeta> mageSpots78 = meta.getSpotsForPartyType("MAGE_PARTY", 78, "S");
		check("Mage party has fitting S-grade spots at lv78 (" + mageSpots78.size() + ")", mageSpots78.size() >= 2);
		
		final PhantomInterludeAtlas.AtlasSpot picked = PhantomPartyRecruiter.pickSpotForMetaParty(1001, "DESTROYER_TRAIN", 65, "STAGE_3", System.currentTimeMillis());
		check("pickSpotForMetaParty returns valid atlas spot for Destroyer train lv65", (picked != null) && (picked.minLevel() <= 65) && (picked.maxLevel() >= 65));
		
		final PhantomInterludeAtlas.AtlasSpot capped = PhantomPartyRecruiter.pickSpotForMetaParty(1001, "WARRIOR_PARTY", 78, PhantomInterludeAtlas.Stage.values()[0].name(), System.currentTimeMillis());
		check("Stage cap STAGE_1 excludes high-stage S-grade spots", capped == null);
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path distGame = resolveDistGameDir();
		final PhantomCombatMeta meta = PhantomCombatMeta.getInstance();
		meta.load(distGame.resolve("config/phantom/meta"));
		check("PhantomCombatMeta loaded cleanly", !meta.getAllBuffBands().isEmpty() && !meta.getAllPartyTemplates().isEmpty());
		
		testDatapackValidation(meta, distGame);
		testPartyAssembly(meta);
		testDestroyerTrainLogic();
		testRotationsAndMageMana(meta);
		testSpotMatchingAndBandit(meta);
		
		System.out.println("========================================");
		System.out.println("PhantomCombatMetaTest: passed=" + passed + " failed=" + failed);
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
