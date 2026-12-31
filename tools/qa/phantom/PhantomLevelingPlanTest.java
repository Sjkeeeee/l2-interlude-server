import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase;
import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingMeasurements;
import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingPlan;
import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingPlan.Candidate;
import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingPlan.PlanRow;
import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingPlan.PlanSkill;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.Episode;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeContext;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeOutcome;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeType;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/** Offline checks for the Dot leveling plan import (config/phantom/kb/leveling). */
public class PhantomLevelingPlanTest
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
	
	public static void main(String[] args) throws Exception
	{
		Path dist = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game");
		if (!Files.isDirectory(dist))
		{
			dist = Paths.get("dist/game");
		}
		final Path dir = dist.resolve("config/phantom/kb/leveling");
		PhantomConfig.LEVELING_PLAN_ENABLED = true;
		PhantomConfig.LEVELING_PLAN_SPOTS_ENABLED = true;
		PhantomConfig.LEVELING_PLAN_COMBAT_META_ENABLED = true;
		final PhantomLevelingPlan plan = PhantomLevelingPlan.getInstance();
		plan.load(dir);
		
		// 1. Loader.
		check("loader reads 558 leveling rows", plan.getLevelingRowCount() == 558);
		check("loader reads 102 popular spots", plan.getPopularSpotCount() == 102);
		final List<List<String>> v = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("validation.csv")));
		int matchedLv = 0, matchedSp = 0, notMatched = 0;
		final Map<Integer, String> lvStatus = new HashMap<>();
		for (int i = 1; i < v.size(); i++)
		{
			final List<String> r = v.get(i);
			if ("leveling".equals(r.get(0)))
			{
				lvStatus.put(Integer.parseInt(r.get(1)), r.get(2));
				if ("matched".equals(r.get(2)))
				{
					matchedLv++;
				}
				else
				{
					notMatched++;
				}
			}
			else if ("spots".equals(r.get(0)) && "matched".equals(r.get(2)))
			{
				matchedSp++;
			}
		}
		check("validated leveling rows loaded == matched rows in validation.csv (" + matchedLv + ")", plan.getValidatedRows().size() == matchedLv);
		check("validated popular spots loaded == matched spots (" + matchedSp + ")", plan.getValidatedPopularSpots().size() == matchedSp);
		
		// 2. Validation filter: a copy with some rows marked mismatched/unknown must drop exactly those rows.
		final Path tmp = Files.createTempDirectory("lvlplan");
		for (String f : new String[] { "leveling_31_classes.csv", "popular_spots.csv" })
		{
			Files.copy(dir.resolve(f), tmp.resolve(f));
		}
		final List<String> lines = new ArrayList<>(Files.readAllLines(dir.resolve("validation.csv")));
		int changed = 0;
		for (int i = 1; i < lines.size(); i++)
		{
			if (lines.get(i).startsWith("leveling,") && ((i % 7) == 0))
			{
				lines.set(i, lines.get(i).replaceFirst(",matched,", (i % 2) == 0 ? ",mismatched," : ",unknown,"));
				changed++;
			}
		}
		Files.write(tmp.resolve("validation.csv"), lines);
		plan.load(tmp);
		check("validation filter drops mismatched/unknown rows (" + changed + ")", (changed > 0) && (plan.getValidatedRows().size() == (matchedLv - changed)));
		boolean onlyMatched = true;
		for (PlanRow r : plan.getValidatedRows())
		{
			onlyMatched &= "matched".equals(lvStatus.get(r.row()));
		}
		check("no non-matched row is loaded", onlyMatched);
		Files.deleteIfExists(tmp.resolve("validation.csv"));
		plan.load(tmp);
		check("missing validation.csv => nothing validated", plan.getValidatedRows().isEmpty() && plan.getValidatedPopularSpots().isEmpty());
		plan.load(dir);
		
		// 3. Picker candidates: only validated spots, right class and band.
		int bad = 0, total = 0, wrongBand = 0;
		for (PlayerClass pc : new PlayerClass[] { PlayerClass.FIGHTER, PlayerClass.WARRIOR, PlayerClass.MAGE, PlayerClass.GLADIATOR, PlayerClass.SORCERER, PlayerClass.DUELIST, PlayerClass.DWARVEN_FIGHTER })
		{
			for (int level = 1; level <= 80; level++)
			{
				final List<Candidate> cands = plan.candidatesFor(pc, level);
				for (Candidate c : cands)
				{
					total++;
					if (c.key().startsWith(PhantomLevelingPlan.SPOT_PREFIX))
					{
						final int row = Integer.parseInt(c.key().substring(PhantomLevelingPlan.SPOT_PREFIX.length()).replace("_alt", ""));
						if (!"matched".equals(lvStatus.get(row)))
						{
							bad++;
						}
						PlanRow pr = null;
						for (PlanRow r : plan.getValidatedRows())
						{
							if (r.row() == row)
							{
								pr = r;
							}
						}
						if ((pr == null) || (pr.classId() != pc.getId()) || !pr.inBand(level))
						{
							wrongBand++;
						}
					}
					else if (c.key().startsWith(PhantomLevelingPlan.POPULAR_PREFIX))
					{
						if ((level < (c.minLevel() - 1)) || (level > (c.maxLevel() + 1)))
						{
							wrongBand++;
						}
					}
					else
					{
						bad++;
					}
				}
			}
		}
		check("picker returns candidates (" + total + ")", total > 0);
		check("picker returns only validated Dot spots", bad == 0);
		check("picker returns only spots of the right class and band", wrongBand == 0);
		boolean fighterHasLow = !plan.candidatesFor(PlayerClass.FIGHTER, 3).isEmpty();
		check("Human Fighter lv3 has Dot candidates", fighterHasLow);
		boolean duelistNoLowClassRows = true;
		for (Candidate c : plan.candidatesFor(PlayerClass.DUELIST, 3))
		{
			duelistNoLowClassRows &= !c.key().startsWith(PhantomLevelingPlan.SPOT_PREFIX); // Duelist is lv 76+, no class row for lv3
		}
		check("class-specific candidates respect the current class", duelistNoLowClassRows);
		PhantomConfig.LEVELING_PLAN_SPOTS_ENABLED = false;
		check("LevelingPlanSpotsEnabled=False => no candidates", plan.candidatesFor(PlayerClass.FIGHTER, 3).isEmpty());
		PhantomConfig.LEVELING_PLAN_SPOTS_ENABLED = true;
		
		// 4. Rotation skills exist for that class/level.
		int skillChecks = 0, skillBad = 0;
		for (PlanRow r : plan.getValidatedRows())
		{
			PlayerClass pc = null;
			for (PlayerClass x : PlayerClass.values())
			{
				if (x.getId() == r.classId())
				{
					pc = x;
				}
			}
			for (int level = r.fromLevel(); level < Math.max(r.fromLevel() + 1, r.toLevel()); level++)
			{
				for (int sid : plan.skillsFor(r.classId(), level))
				{
					skillChecks++;
					boolean learned = false;
					for (PlanSkill s : r.skills())
					{
						if ((s.skillId() == sid) && (s.learnLevel() <= level))
						{
							learned = true;
						}
					}
					if (!learned || (pc == null))
					{
						skillBad++;
					}
				}
			}
		}
		check("rotation skills are only offered once learned (" + skillChecks + " checks)", (skillChecks > 0) && (skillBad == 0));
		check("Human Fighter lv1 has no Power Strike yet (learned at 5)", !plan.skillsFor(0, 1).contains(3));
		check("Human Fighter lv5 has Power Strike", plan.skillsFor(0, 5).contains(3));
		final PhantomCombatMeta meta = PhantomCombatMeta.getInstance();
		check("combat meta exposes plan skills", !meta.getLevelingPlanSkills(PlayerClass.FIGHTER, 5).isEmpty());
		check("combat meta priority bonus only for plan skills", (meta.levelingPlanPriorityBonus(PlayerClass.FIGHTER, 5, new int[] { 3 }) == 3) && (meta.levelingPlanPriorityBonus(PlayerClass.FIGHTER, 1, new int[] { 3 }) == 0));
		boolean templatesExist = true;
		for (String id : meta.getLevelingPlanPartyTemplates(PlayerClass.WARRIOR, 30))
		{
			templatesExist &= meta.getPartyTemplate(id) != null;
		}
		check("party templates mapped to existing meta templates " + meta.getLevelingPlanPartyTemplates(PlayerClass.WARRIOR, 30), templatesExist);
		check("consumables resolved for Human Fighter lv3", !meta.getLevelingPlanConsumables(PlayerClass.FIGHTER, 3).isEmpty());
		
		// 5. Measurement export format.
		final List<Episode> eps = new ArrayList<>();
		// Human Fighter (0), level 3 (band 1-6), spot dotlv_1: 30 min, 60000 exp/h, 1 death, 300 shots, 10 potions.
		eps.add(new Episode(1L, 1, EpisodeType.HUNTING_SESSION, ctx(3, 0, "dotlv_1"), new EpisodeOutcome(60000, 1000, 1, 10, 300, 1_800_000L, false, ""), 0));
		// same class/band, 30 min, 20000 exp/h
		eps.add(new Episode(2L, 2, EpisodeType.HUNTING_SESSION, ctx(4, 0, "talking-island"), new EpisodeOutcome(20000, 1000, 0, 2, 100, 1_800_000L, true, ""), 0));
		// death episode must not double count
		eps.add(new Episode(3L, 1, EpisodeType.DEATH, ctx(3, 0, "dotlv_1"), new EpisodeOutcome(0, 0, 1, 0, 0, 0L, false, "mob"), 0));
		final String csv = PhantomLevelingMeasurements.exportCsv(eps);
		final String[] lines2 = csv.split("\n");
		check("export header matches Dot sheet columns", lines2[0].startsWith("Целевая 3-я профессия,Текущая профессия (ID),С,До (цель),Основной спот,") && lines2[0].contains("Сосок/ч, факт x1,HP банок/ч, факт x1,EXP/ч, факт x1"));
		int dataLines = 1; // header
		for (String l : lines2)
		{
			if (l.startsWith("#"))
			{
				break;
			}
			if (!l.isBlank() && !l.startsWith("Целевая"))
			{
				dataLines++;
			}
		}
		check("export has one line per sheet row (558)", dataLines == 559);
		String duelist1 = null;
		for (String l : lines2)
		{
			if (l.startsWith("Duelist,Human Fighter (0),1,6,"))
			{
				duelist1 = l;
			}
		}
		check("measured row present", duelist1 != null);
		if (duelist1 != null)
		{
			final List<List<String>> parsed = PhantomKnowledgeBase.parseCsv(duelist1 + "\n");
			final List<String> c = parsed.get(0);
			// columns: target,current,from,to,spot,episodes,minutes,shots/h,potions/h,exp/h,deaths,deaths/h
			check("episodes = 2 (death episode excluded)", c.get(5).equals("2"));
			check("EXP/h duration-weighted = 40000", c.get(9).equals("40000.0"));
			check("shots/h = 400", c.get(7).equals("400.0"));
			check("potions/h = 12", c.get(8).equals("12.0"));
			check("deaths = 1 (no double count)", c.get(10).equals("1"));
		}
		String unmeasured = null;
		for (String l : lines2)
		{
			if (l.startsWith("Duelist,Human Fighter (0),6,11,"))
			{
				unmeasured = l;
			}
		}
		check("unmeasured rows keep '?' in fact columns", (unmeasured != null) && unmeasured.contains(",?,?,?,"));
		check("per-spot section present", csv.contains("# По (класс, диапазон, спот)") && csv.contains("dotlv_1"));
		check("band index: lv6 -> 6-11, lv80 -> 79-80", (PhantomLevelingMeasurements.bandIndex(6) == 1) && (PhantomLevelingMeasurements.bandIndex(80) == 17) && (PhantomLevelingMeasurements.bandIndex(1) == 0));
		
		System.out.println("PhantomLevelingPlanTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
	
	private static EpisodeContext ctx(int level, int classId, String spot)
	{
		return new EpisodeContext(level, (level / 10) * 10, classId, "MELEE", "NG", 0, false, "", 1, "SOLO", spot, spot, "", "DIRECT", "BALANCED", "DAY", 0);
	}
}
