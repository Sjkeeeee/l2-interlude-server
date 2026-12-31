import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
		
		System.out.println("=== Lv1 & Class Quests Summary: " + _passed + " passed, " + _failed + " failed ===");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
