import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestDef;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.TransferPlan;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomProgressionEngine;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Unit verification for Phase 1: Honest Level-1 Fresh Start (PopulationPreset = starter)
 * and Real 1st/2nd Class Transfer Quests (RealClassQuestsEnabled = True).
 */
public final class PhantomLv1AndClassQuestsTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String name, boolean cond)
	{
		if (cond)
		{
			_passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			_failed++;
			System.err.println("  [FAIL] " + name);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phantom Level-1 Start & Real Class Quests Test ===");
		
		// 1. Config & Phantom.ini defaults
		final String phantomIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		final String playerIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Player.ini"), StandardCharsets.UTF_8);
		check("Phantom.ini default PopulationPreset = starter", phantomIni.contains("PopulationPreset = starter"));
		check("Phantom.ini default RealClassQuestsEnabled = True", phantomIni.contains("RealClassQuestsEnabled = True"));
		check("Phantom.ini preserves production invariants", phantomIni.contains("Enabled = True")
			&& phantomIni.contains("AutoSpawnCount = 60")
			&& phantomIni.contains("StrictX1Economy = True")
			&& phantomIni.contains("ReuseStoredPhantoms = True")
			&& phantomIni.contains("ChatBrain = template")
			&& phantomIni.contains("GrokApiKey = ")
			&& !phantomIni.contains("GrokApiKey = xai-")
			&& phantomIni.contains("PoliticsAllowWarOnLiveClans = False")
			&& phantomIni.contains("LearningEnabled = True")
			&& phantomIni.contains("TrainFarmingEnabled = True")
			&& phantomIni.contains("DynamicLfpEnabled = True")
			&& phantomIni.contains("PsychologyEnabled = True"));
		check("Player.ini StartingAdena = 0", playerIni.contains("StartingAdena = 0"));
		
		// 2. PhantomConfig & PhantomWorldPopulator defaults + stage_living fallback
		check("PhantomConfig.POPULATION_PRESET defaults to starter", "starter".equals(PhantomConfig.POPULATION_PRESET));
		check("PhantomConfig.REAL_CLASS_QUESTS_ENABLED defaults to true", PhantomConfig.REAL_CLASS_QUESTS_ENABLED);
		check("PhantomWorldPopulator.isStarterPreset() true by default", PhantomWorldPopulator.isStarterPreset() && !PhantomWorldPopulator.isStageLivingPreset());
		
		final String prevPreset = PhantomConfig.POPULATION_PRESET;
		try
		{
			PhantomConfig.POPULATION_PRESET = "stage_living";
			check("stage_living preset still selectable", PhantomWorldPopulator.isStageLivingPreset() && !PhantomWorldPopulator.isStarterPreset());
			final List<PhantomWorldPopulator.SpawnSpec> specs = PhantomWorldPopulator.getInstance().planPopulation(60, 39, "D");
			check("stage_living plans 60 specs capped <= 39", (specs.size() == 60) && specs.stream().allMatch(s -> s.level() <= 39));
		}
		finally
		{
			PhantomConfig.POPULATION_PRESET = prevPreset;
		}
		
		// 3. Complete quest registry coverage (all 41 class quests: 18 first-class + 23 second-class)
		check("41 class quests registered (18 1st + 23 2nd)", PhantomClassQuestData.allQuests().size() == 41);
		check("49 transfer plans registered (18 1st + 31 2nd)", PhantomClassQuestData.allTransferPlans().size() == 49);
		
		final PlayerClass[] baseClasses =
		{
			PlayerClass.FIGHTER,
			PlayerClass.MAGE,
			PlayerClass.ELVEN_FIGHTER,
			PlayerClass.ELVEN_MAGE,
			PlayerClass.DARK_FIGHTER,
			PlayerClass.DARK_MAGE,
			PlayerClass.ORC_FIGHTER,
			PlayerClass.ORC_MAGE,
			PlayerClass.DWARVEN_FIGHTER
		};
		int tier1Count = 0;
		int tier2Count = 0;
		for (PlayerClass base : baseClasses)
		{
			final List<TransferPlan> t1 = PhantomClassQuestData.getTransferPlans(base);
			check("Base class " + base + " has 1st-class plans matching PlayerClass.getNextClasses()", t1.size() == base.getNextClasses().size());
			tier1Count += t1.size();
			for (TransferPlan p1 : t1)
			{
				final List<TransferPlan> t2 = PhantomClassQuestData.getTransferPlans(p1.targetClass());
				check("1st class " + p1.targetClass() + " has 2nd-class plans matching PlayerClass.getNextClasses()", t2.size() == p1.targetClass().getNextClasses().size());
				tier2Count += t2.size();
			}
		}
		check("Total 1st-class lineages = 18", tier1Count == 18);
		check("Total 2nd-class lineages = 31", tier2Count == 31);
		
		// Verify every registered quest script & village master script exists in datapack
		final Path questsDir = Path.of("L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/quests");
		final Path vmDir = Path.of("L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/village_master");
		boolean allQuestFilesExist = true;
		boolean allQuestDefsValid = true;
		for (QuestDef q : PhantomClassQuestData.allQuests().values())
		{
			if (!Files.exists(questsDir.resolve(q.questName()).resolve(q.questName() + ".java")))
			{
				allQuestFilesExist = false;
				System.err.println("Missing quest script: " + q.questName());
			}
			if ((q.markItemId() <= 0) || (q.startNpcId() <= 0) || (q.talkNpcIds().length == 0) || (q.killMobIds().length == 0))
			{
				allQuestDefsValid = false;
				System.err.println("Invalid QuestDef: " + q.questName());
			}
		}
		check("All 41 quest Java scripts exist on disk", allQuestFilesExist);
		check("All 41 QuestDefs have valid marks, NPCs, and kill mobs", allQuestDefsValid);
		
		boolean allVmScriptsExist = true;
		boolean allPlansHaveUniqueMarks = true;
		for (TransferPlan p : PhantomClassQuestData.allTransferPlans().values())
		{
			if (!Files.exists(vmDir.resolve(p.villageMasterScript()).resolve(p.villageMasterScript() + ".java")))
			{
				allVmScriptsExist = false;
				System.err.println("Missing VM script: " + p.villageMasterScript());
			}
			final int expectedMarks = (p.tier() == 1) ? 1 : 3;
			final Set<Integer> uniqueMarks = new HashSet<>();
			for (int mid : p.markItemIds())
			{
				uniqueMarks.add(mid);
			}
			if ((p.questIds().length != expectedMarks) || (uniqueMarks.size() != expectedMarks) || (p.villageMasterNpcIds().length == 0))
			{
				allPlansHaveUniqueMarks = false;
				System.err.println("Invalid TransferPlan: " + p.targetClass());
			}
		}
		check("All Village Master scripts exist on disk", allVmScriptsExist);
		check("All 49 TransferPlans have exact unique marks (1 for 1st, 3 for 2nd) and VM NPCs", allPlansHaveUniqueMarks);
		
		// 4. Stage-aware eligibility & deterministic plan resolution
		check("lv18 Fighter not yet quest-eligible", !PhantomClassQuestData.isQuestEligible(PlayerClass.FIGHTER, 18, 39));
		check("lv19 Fighter eligible for 1st-class quest on Stage D (cap 39)", PhantomClassQuestData.isQuestEligible(PlayerClass.FIGHTER, 19, 39));
		check("lv39 Warrior blocked from 2nd-class quest on Stage D (cap 39)", !PhantomClassQuestData.isQuestEligible(PlayerClass.WARRIOR, 39, 39));
		check("lv39 Warrior eligible for 2nd-class quest on Stage C (cap 51)", PhantomClassQuestData.isQuestEligible(PlayerClass.WARRIOR, 39, 51));
		check("lv39 Warrior eligible when uncapped (cap 0)", PhantomClassQuestData.isQuestEligible(PlayerClass.WARRIOR, 39, 0));
		
		final TransferPlan resumedByQuest = PhantomClassQuestEngine.resolveTargetPlan(PlayerClass.FIGHTER, PlayerClass.ROGUE.getId(), 401);
		check("resolveTargetPlan prioritizes active quest Q401 -> WARRIOR", (resumedByQuest != null) && (resumedByQuest.targetClass() == PlayerClass.WARRIOR));
		final TransferPlan resumedBySaved = PhantomClassQuestEngine.resolveTargetPlan(PlayerClass.FIGHTER, PlayerClass.ROGUE.getId(), 0);
		check("resolveTargetPlan honors saved target ROGUE", (resumedBySaved != null) && (resumedBySaved.targetClass() == PlayerClass.ROGUE));
		
		// 5. HTML dialog bypass parser & x1 Gatekeeper fee model
		final String sampleHtml = "<html><body>"
			+ "<a action='bypass Script Q00401_PathOfTheWarrior 30010-05.htm'>Accept</a>"
			+ "<a action='bypass -h Quest Q00401_PathOfTheWarrior 30010-06.htm'>Start</a>"
			+ "<a action='bypass Script Q00401_PathOfTheWarrior 30010-05.htm'>Dup</a>"
			+ "<a action='bypass Script Q00401_PathOfTheWarrior quit.htm'>Quit</a>"
			+ "<a action='bypass Script Q00999_Other other.htm'>Other</a>"
			+ "</body></html>";
		final List<String> parsed = PhantomClassQuestEngine.extractQuestEvents(sampleHtml, "Q00401_PathOfTheWarrior");
		check("extractQuestEvents parses Script & Quest links, deduplicates, filters quit/other", parsed.equals(List.of("30010-05.htm", "30010-06.htm")));
		check("Gatekeeper fee is 0 for lv<=20 (retail newbie privilege)", PhantomClassQuestEngine.computeGatekeeperFee(19, 30_000) == 0 && PhantomClassQuestEngine.computeGatekeeperFee(20, 30_000) == 0);
		check("Gatekeeper fee is positive adena for lv>20", PhantomClassQuestEngine.computeGatekeeperFee(39, 10_000) == 1500 && PhantomClassQuestEngine.computeGatekeeperFee(40, 25_000) == 3000 && PhantomClassQuestEngine.computeGatekeeperFee(40, 50_000) == 5000);
		
		// 6. Refusal to shortcut setPlayerClass when RealClassQuestsEnabled = True
		PhantomConfig.REAL_CLASS_QUESTS_ENABLED = true;
		check("PhantomGear.changeClassIfDue refuses shortcut when RealClassQuestsEnabled=True", !PhantomGear.changeClassIfDue(null));
		check("PhantomProgressionEngine.scheduleOrAdvance refuses shortcut when RealClassQuestsEnabled=True", !PhantomProgressionEngine.getInstance().scheduleOrAdvance(null, "giran"));
		
		// 7. Q00211_TrialOfTheChallenger scripted steps follow the real script (cond 6 -> kill Baraham ... cond 10 -> Raldo gives the mark)
		check("Q00211 has scripted steps", PhantomClassQuestData.hasScriptedSteps(211));
		final int[][] q211 = { {1, 0, 27110}, {2, 1, 30644}, {3, 1, 30645}, {4, 0, 27112}, {5, 1, 30645}, {6, 0, 27113}, {7, 1, 30646}, {8, 1, 30535}, {9, 0, 27114}, {10, 1, 30646} };
		boolean q211Ok = true;
		for (int[] e : q211)
		{
			final PhantomClassQuestData.QuestStep st = PhantomClassQuestData.stepFor(211, e[0]);
			if ((st == null) || (st.talk() != (e[1] == 1)) || (st.targetId() != e[2]))
			{
				q211Ok = false;
			}
		}
		check("Q00211 cond 1..10 map to the real NPC/boss of each stage", q211Ok);
		final PhantomClassQuestData.QuestStep s7 = PhantomClassQuestData.stepFor(211, 7);
		final PhantomClassQuestData.QuestStep s10 = PhantomClassQuestData.stepFor(211, 10);
		check("Q00211 cond 7 re-summons Raldo via Baraham (27113)", (s7 != null) && (s7.respawnMobId() == 27113));
		check("Q00211 cond 10 re-summons Raldo via Succubus Queen (27114)", (s10 != null) && (s10.respawnMobId() == 27114));
		check("Q00211 has no step for cond 0/11", (PhantomClassQuestData.stepFor(211, 0) == null) && (PhantomClassQuestData.stepFor(211, 11) == null));
		check("Q00401 has scripted steps", PhantomClassQuestData.hasScriptedSteps(401));
		final PhantomClassQuestData.QuestStep q401c5 = PhantomClassQuestData.stepFor(401, 5);
		check("Q00401 cond 5 hunts Poison Spiders/Arachnid Trackers (20038/20043), not sword Trackers", (q401c5 != null) && !q401c5.talk() && (q401c5.targetId() == 20038) && (q401c5.altTargetId() == 20043));
		final PhantomClassQuestData.QuestStep q401c2 = PhantomClassQuestData.stepFor(401, 2);
		check("Q00401 cond 2 hunts Trackers (20035/20042)", (q401c2 != null) && !q401c2.talk() && (q401c2.targetId() == 20035) && (q401c2.altTargetId() == 20042));
		
		// 8. Every class quest has scripted steps covering every cond its real script uses (startQuest => cond 1, plus every setCond(N)).
		int scriptedQuests = 0;
		boolean allCondsCovered = true;
		for (QuestDef q : PhantomClassQuestData.allQuests().values())
		{
			final int qid = q.questId();
			if (!PhantomClassQuestData.hasScriptedSteps(qid))
			{
				allCondsCovered = false;
				System.err.println("Quest " + qid + " has no scripted steps");
				continue;
			}
			scriptedQuests++;
			final String src = Files.readString(questsDir.resolve(q.questName()).resolve(q.questName() + ".java"), StandardCharsets.UTF_8);
			final Set<Integer> conds = new HashSet<>();
			conds.add(1);
			final java.util.regex.Matcher m = java.util.regex.Pattern.compile("setCond[\\s]*[\\(]?(\\d+)").matcher(src);
			while (m.find())
			{
				conds.add(Integer.parseInt(m.group(1)));
			}
			final Set<Integer> covered = new HashSet<>();
			for (PhantomClassQuestData.QuestStep st : PhantomClassQuestData.stepsOf(qid))
			{
				covered.add(st.cond());
				if (st.targetIds().length == 0)
				{
					allCondsCovered = false;
					System.err.println("Quest " + qid + " has a step without a target");
				}
			}
			for (int c : conds)
			{
				if (!covered.contains(c))
				{
					allCondsCovered = false;
					System.err.println("Quest " + qid + " has no step for cond " + c);
				}
			}
		}
		check("All 41 class quests have scripted per-stage steps", scriptedQuests == 41);
		check("Scripted steps cover every cond used by each real quest script (incl. cond 1)", allCondsCovered);
		
		final var B = org.l2jmobius.gameserver.custom.phantom.PhantomBrain.class;
		final var S = org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.class;
		check("stuck watchdog: standing still in FARM is a stuck candidate", org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.FARM, false, false, false, false, false));
		check("stuck watchdog: standing still in TASK/TRAVEL/RETURN is a stuck candidate", org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.TASK, false, false, false, false, false) && org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.TRAVEL, false, false, false, false, false) && org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.RETURN, false, false, false, false, false));
		check("stuck watchdog: moving phantom is not stuck", !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.FARM, true, false, false, false, false));
		check("stuck watchdog: sitting (rest/AFK) is not stuck", !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.FARM, false, true, false, false, false));
		check("stuck watchdog: fighting or casting is not stuck", !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.FARM, false, false, false, true, false) && !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.FARM, false, false, false, false, true));
		check("stuck watchdog: TOWN/REST/SHOP idle is allowed", !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.TOWN, false, false, false, false, false) && !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.REST, false, false, false, false, false) && !org.l2jmobius.gameserver.custom.phantom.PhantomBrain.stuckCandidate(org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.SHOP, false, false, false, false, false));

		// Newbie Guide coverage: every racial starter village and town a lv8-25 phantom can be in has a guide spawn nearby.
		{
			final StringBuilder spawns = new StringBuilder();
			try (java.util.stream.Stream<Path> files = Files.walk(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/data/spawns")))
			{
				for (Path f : files.filter(f -> f.toString().endsWith(".xml")).toList())
				{
					spawns.append(Files.readString(f, StandardCharsets.UTF_8)).append('\n');
				}
			}
			final java.util.regex.Matcher gm = java.util.regex.Pattern.compile("<npc id=\"(30598|30599|30600|30601|30602|31076|31077)\" x=\"(-?\\d+)\" y=\"(-?\\d+)\"").matcher(spawns);
			final List<int[]> guides = new java.util.ArrayList<>();
			while (gm.find())
			{
				guides.add(new int[] { Integer.parseInt(gm.group(2)), Integer.parseInt(gm.group(3)) });
			}
			check("newbie guide spawns found in datapack (" + guides.size() + ")", guides.size() >= 8);
			final String ini = phantomIni.replace("\\r", "").replaceAll("\\\\\\n\\s*", "");
			final java.util.regex.Matcher tm = java.util.regex.Pattern.compile("(?m)^Towns\s*=\s*(.*)$").matcher(ini);
			final java.util.Map<String, int[]> towns = new java.util.HashMap<>();
			if (tm.find())
			{
				for (String kv : tm.group(1).split(";"))
				{
					final String[] p2 = kv.trim().split("=");
					if (p2.length == 2)
					{
						final String[] xyz = p2[1].split(",");
						towns.put(p2[0].trim().toLowerCase(), new int[] { Integer.parseInt(xyz[0].trim()), Integer.parseInt(xyz[1].trim()) });
					}
				}
			}
			for (String town : org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.NEWBIE_GUIDE_TOWNS)
			{
				final int[] c = towns.get(town);
				double best = Double.MAX_VALUE;
				if (c != null)
				{
					for (int[] g : guides)
					{
						best = Math.min(best, Math.hypot(g[0] - c[0], g[1] - c[1]));
					}
				}
				check("newbie guide resolvable near " + town + " (" + (int) best + ")", (c != null) && (best <= 6000));
			}
			final String brain = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/PhantomBrain.java"), StandardCharsets.UTF_8);
			final int townIdx = brain.indexOf("private void thinkTown(long now)");
			final String thinkTown = brain.substring(townIdx, brain.indexOf("private void thinkGatekeeper", townIdx));
			check("TOWN state queues a Newbie Guide visit when buffs are needed", thinkTown.contains("needsNewbieBuff") && thinkTown.contains("Poi.GUIDE"));
			final String buffs = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/PhantomBuffEngine.java"), StandardCharsets.UTF_8);
			check("guide lookup falls back to the spawn table", buffs.contains("best = findSpawnedGuide(player, radius);"));
		}
		
		// 9. Cross-check fixes vs datapack quest scripts (codex/phantom-quest-crosscheck).
		{
			final java.util.function.BiFunction<Integer, Integer, java.util.List<PhantomClassQuestData.QuestStep>> at = (qid, cond) ->
			{
				final java.util.List<PhantomClassQuestData.QuestStep> out = new ArrayList<>();
				for (PhantomClassQuestData.QuestStep st : PhantomClassQuestData.stepsOf(qid))
				{
					if (st.cond() == cond)
					{
						out.add(st);
					}
				}
				return out;
			};
			final java.util.function.BiPredicate<int[], Integer> has = (arr, id) ->
			{
				for (int v : arr)
				{
					if (v == id)
					{
						return true;
					}
				}
				return false;
			};
			// Q00217 cond 6: gates are the collected items 2754/2753/2752, not the scrolls 2740-2742.
			final var q217c6 = at.apply(217, 6);
			boolean q217c6Ok = q217c6.size() == 3;
			for (var st : q217c6)
			{
				q217c6Ok &= !has.test(st.lacksItems(), 2740) && !has.test(st.lacksItems(), 2741) && !has.test(st.lacksItems(), 2742);
			}
			q217c6Ok &= has.test(q217c6.get(0).lacksItems(), 2754) && has.test(q217c6.get(1).lacksItems(), 2753) && has.test(q217c6.get(2).lacksItems(), 2752);
			q217c6Ok &= has.test(q217c6.get(0).targetIds(), 20157) && has.test(q217c6.get(1).targetIds(), 20082);
			check("Q00217 cond 6 switches collection by Stakato Ichor / Honey Dew / Basilik Plasma and knows all drop mobs", q217c6Ok);
			final var q217c2 = at.apply(217, 2);
			check("Q00217 cond 2 keeps Actea/Luell as second target and adds Dryad/Lirein spawners", (q217c2.size() == 2) && (q217c2.get(0).targetIds()[1] == 27121) && has.test(q217c2.get(0).targetIds(), 20013) && (q217c2.get(1).targetIds()[1] == 27120) && has.test(q217c2.get(1).targetIds(), 20036));
			final var q217c12 = at.apply(217, 12);
			check("Q00217 cond 12 talks to Kakai (30565) without impossible item gates", (q217c12.size() == 1) && q217c12.get(0).talk() && (q217c12.get(0).targetId() == 30565) && (q217c12.get(0).hasItems().length == 0));
			
			// Q00216 cond 5: Duning Keys from Breka, materials mapped to the right mobs.
			boolean keys = false;
			boolean bone = false;
			boolean yarn = false;
			boolean pigment = false;
			boolean duningReturn = false;
			for (var st : at.apply(216, 5))
			{
				if (!st.talk() && (st.countItem() == 3128))
				{
					keys = has.test(st.targetIds(), 20267) && !has.test(st.targetIds(), 20079);
				}
				if (!st.talk() && (st.countItem() == 3130))
				{
					bone = has.test(st.targetIds(), 20200) && !has.test(st.targetIds(), 20168);
				}
				if (!st.talk() && (st.countItem() == 3133))
				{
					yarn = has.test(st.targetIds(), 20168) && !has.test(st.targetIds(), 20267);
				}
				if (!st.talk() && (st.countItem() == 3132))
				{
					pigment = (st.targetIds().length == 1) && (st.targetId() == 20202);
				}
				if (st.talk() && (st.targetId() == 30688) && (st.countItem() == 3128) && (st.countMin() == 30))
				{
					duningReturn = true;
				}
			}
			check("Q00216 cond 5 hunts Breka Orcs for Duning Keys and returns 30 keys to Duning", keys && duningReturn);
			check("Q00216 cond 5 material steps target the mobs that drop them (3130 Strain/Ghoul, 3132 Dead Seeker, 3133 Silenos)", bone && pigment && yarn);
			
			// Q00226: spirits are spawned by Mystery Dark Elf 30661.
			check("Q00226 cond 13/15/17 talk to Mystery Dark Elf 30661 to spawn the spirits", (at.apply(226, 13).get(0).targetId() == 30661) && (at.apply(226, 15).get(0).targetId() == 30661) && (at.apply(226, 17).get(0).targetId() == 30661));
			
			// Q00228 cond 5: Rukal and Gauen branches collect every required item and stop when done.
			boolean rukalLegs = false;
			boolean rukalSkulls = false;
			boolean rukalBlood = false;
			int gauen = 0;
			for (var st : at.apply(228, 5))
			{
				if (st.talk() || !has.test(st.hasItems(), 2861) && !has.test(st.hasItems(), 2863))
				{
					continue;
				}
				if (has.test(st.hasItems(), 2861))
				{
					rukalBlood |= (st.countItem() == 2850) && (st.countMax() == 19);
					rukalLegs |= has.test(st.targetIds(), 20176) && (st.countItem() == 2851);
					rukalSkulls |= has.test(st.targetIds(), 20553) && (st.countItem() == 2852);
				}
				if (has.test(st.hasItems(), 2863) && (st.countItem() >= 2853) && (st.countItem() <= 2855))
				{
					gauen++;
				}
			}
			check("Q00228 cond 5 Rukal branch collects Blood, Legs and Skulls and hands in afterwards", rukalBlood && rukalLegs && rukalSkulls);
			check("Q00228 cond 5 Gauen branch is count-gated for all three crystals", gauen == 3);
			
			// Q00405 / Q00219: kill steps stop once the drop is collected.
			boolean cleric = false;
			for (var st : at.apply(405, 1))
			{
				if (!st.talk() && has.test(st.hasItems(), 1199))
				{
					cleric = has.test(st.lacksItems(), 1198);
				}
			}
			check("Q00405 cond 1 stops hunting once the Zombie Lord item (1198) dropped", cleric);
			boolean fate = false;
			for (var st : at.apply(219, 17))
			{
				if (!st.talk() && (st.targetId() == 27079))
				{
					fate = has.test(st.lacksItems(), 3200);
				}
			}
			check("Q00219 cond 17 stops hunting the guardian once 3200 dropped", fate);
			
			// Q00227 cond 7: talk to the spawned Ol Mahum Pilgrim.
			final var q227c7 = at.apply(227, 7);
			check("Q00227 cond 7 talks to the Ol Mahum Pilgrim 30732", (q227c7.size() == 1) && q227c7.get(0).talk() && (q227c7.get(0).targetId() == 30732));
			
			// Q00230: Lara lists drive the material hunt at cond 2 and 3.
			int lara2 = 0;
			int lara3 = 0;
			for (var st : at.apply(230, 2))
			{
				if (!st.talk() && (st.hasItems().length == 1) && (st.hasItems()[0] >= 3347) && (st.hasItems()[0] <= 3351))
				{
					lara2++;
				}
			}
			for (var st : at.apply(230, 3))
			{
				if (!st.talk() && (st.hasItems().length == 1) && (st.hasItems()[0] >= 3347) && (st.hasItems()[0] <= 3351))
				{
					lara3++;
				}
			}
			check("Q00230 cond 2 and 3 collect Lara's list materials (5 lists each)", (lara2 == 10) && (lara3 == 10));
			
			// Q00232 cond 1: kill steps for the chief branches.
			boolean breka = false;
			boolean timak = false;
			boolean spider = false;
			boolean eye = false;
			for (var st : at.apply(232, 1))
			{
				if (st.talk())
				{
					continue;
				}
				breka |= has.test(st.targetIds(), 20269) && (st.countItem() == 3398);
				timak |= has.test(st.targetIds(), 20583) && (st.countItem() == 3403);
				spider |= (st.targetId() == 20233);
				eye |= (st.targetId() == 20564) && (st.countItem() == 3410);
			}
			check("Q00232 cond 1 has kill steps for Breka fangs, Timak skulls, Marsh Spiders and Monstereye corneas", breka && timak && spider && eye);
			
			// Q00233: correct mobs per branch and Somak for cond 2/4.
			boolean tonar = false;
			boolean medusa = false;
			boolean braki = false;
			boolean kiruna = false;
			for (var st : at.apply(233, 1))
			{
				if (st.talk())
				{
					continue;
				}
				tonar |= has.test(st.targetIds(), 20581) && has.test(st.hasItems(), 2888);
				medusa |= (st.targetId() == 20158) && has.test(st.hasItems(), 2895);
				braki |= (st.targetId() == 20213) && has.test(st.hasItems(), 2883);
				kiruna |= has.test(st.targetIds(), 20089) && has.test(st.hasItems(), 2904);
			}
			check("Q00233 cond 1 hunts the right mobs for Braki, Kiruna, Tonar and Hermodt", tonar && medusa && braki && kiruna);
			// Q00231: branch progress lives in bCond/aCond/fCond; Arin branch goes to Toma 30556, Filaur branch hunts 20229/20233/20225.
			boolean toma = false;
			boolean oldTomaGate = false;
			boolean jailer = false;
			boolean needle = false;
			boolean web = false;
			boolean blood = false;
			boolean eyeLordStop = false;
			for (var st : at.apply(231, 1))
			{
				if (st.talk() && (st.targetId() == 30556))
				{
					toma = true;
					oldTomaGate |= has.test(st.hasItems(), 2868);
				}
				jailer |= st.talk() && (st.targetId() == 30672);
				if (!st.talk())
				{
					needle |= (st.targetId() == 20229) && (st.countItem() == 2876);
					web |= (st.targetId() == 20233) && (st.countItem() == 2877);
					blood |= (st.targetId() == 20225) && (st.countItem() == 2878);
					eyeLordStop |= (st.targetId() == 27133) && has.test(st.lacksItems(), 2870);
				}
			}
			check("Q00231 cond 1 Arin branch talks to Master Toma 30556 (not gated on Balanki letter 2868) and never sends to jailer Dubabah 30672", toma && !oldTomaGate && !jailer);
			check("Q00231 cond 1 Filaur branch hunts Needles/Webs/Blood and Evil Eye Lord hunt stops at Necklace 2870", needle && web && blood && eyeLordStop);
			check("Q00233 cond 2 and 4 return to Seer Somak 30510", (at.apply(233, 2).get(0).targetId() == 30510) && (at.apply(233, 4).get(0).targetId() == 30510));
			
			// Grand Master lists per plan equal the village master script NPC lists.
			final Path vmScriptsDir = Path.of("L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/village_master");
			boolean vmOk = true;
			int vmChecked = 0;
			for (TransferPlan plan : PhantomClassQuestData.allTransferPlans().values())
			{
				final Path f = vmScriptsDir.resolve(plan.villageMasterScript()).resolve(plan.villageMasterScript() + ".java");
				final String src = Files.readString(f, StandardCharsets.UTF_8);
				final int a = src.indexOf("NPCS");
				final String block = src.substring(src.indexOf('{', a) + 1, src.indexOf('}', a));
				final Set<Integer> ids = new HashSet<>();
				final java.util.regex.Matcher mm = java.util.regex.Pattern.compile("\\b(\\d{5})\\b").matcher(block.replaceAll("//[^\\n]*", ""));
				while (mm.find())
				{
					ids.add(Integer.parseInt(mm.group(1)));
				}
				final Set<Integer> ours = new HashSet<>();
				for (int id : plan.villageMasterNpcIds())
				{
					ours.add(id);
				}
				vmChecked++;
				if (!ids.equals(ours))
				{
					vmOk = false;
					System.err.println("Village master mismatch for " + plan.targetClass() + ": script " + ids + " vs plan " + ours);
				}
			}
			check("Every class transfer plan uses exactly the village master NPCs of its script (" + vmChecked + " plans)", vmOk && (vmChecked == 49));
		}
		
		System.out.println("=== Lv1 & Class Quests Summary: " + _passed + " passed, " + _failed + " failed ===");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
