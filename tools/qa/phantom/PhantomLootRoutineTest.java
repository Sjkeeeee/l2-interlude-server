import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb.BudgetRow;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb.Decision;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb.IncomeSpot;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb.LootRule;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootRoutine;

/** Offline checks for the Dot loot / trade / farm routine reference (config/phantom/kb/loot) and its pure rules. */
public class PhantomLootRoutineTest
{
	private static int passed;
	private static int failed;
	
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
		final Path dir = dist.resolve("config/phantom/kb/loot");
		PhantomConfig.LOOT_ROUTINE_ENABLED = true;
		final PhantomLootKb kb = new PhantomLootKb();
		kb.load(dir);
		
		check("loot rules loaded: 1944", kb.lootRuleCount() == 1944);
		check("income spots loaded: 102", kb.incomeSpots().size() == 102);
		check("budget rows loaded: 152", kb.budget().size() == 152);
		check("routine rows loaded: 96", kb.routine().size() == 96);
		check("market rows loaded: 112", kb.marketRowCount() == 112);
		
		final LootRule adena = kb.rule(57);
		check("adena is ADENA", (adena != null) && (adena.decision() == Decision.ADENA));
		final LootRule bone = kb.rule(1872);
		check("animal bone is a craft material and recipe ingredient", (bone != null) && (bone.decision() == Decision.CRAFT_MATERIAL) && bone.craftIngredient());
		final LootRule recipe = kb.rule(1786);
		check("Recipe: Broad Sword is RECIPE", (recipe != null) && (recipe.decision() == Decision.RECIPE));
		final LootRule quest = kb.rule(1087);
		check("Giant Spider Leg is a quest turn-in (Q261)", (quest != null) && (quest.decision() == Decision.QUEST_TURNIN) && quest.questIds().contains(261));
		final LootRule ews = kb.rule(955);
		check("Scroll: Enchant Weapon D is ENCHANT_SCROLL", (ews != null) && (ews.decision() == Decision.ENCHANT_SCROLL));
		final LootRule sword = kb.rule(1);
		check("Short Sword is GEAR", (sword != null) && (sword.decision() == Decision.GEAR));
		int quests = 0;
		for (int id : new int[] { 1114, 1115, 1087, 707, 963, 1118, 809, 1077, 1359, 1360, 1361, 1366, 1347, 1348, 1346, 1365, 1452, 1453, 1454, 4337, 4259, 4252, 5865, 5866, 5867, 5872, 5871, 5870 })
		{
			final LootRule r = kb.rule(id);
			if ((r != null) && (r.decision() == Decision.QUEST_TURNIN) && !r.questIds().isEmpty())
			{
				quests++;
			}
		}
		check("all 28 quest turn-in items linked to a quest script", quests == 28);
		
		// Income: spot names match the Dot leveling plan; scenario numbers present.
		final IncomeSpot ti = kb.incomeFor("Talking Island Monsters / Окрестности Talking Island Village", 3, -80564, 243886);
		check("income spot for Talking Island found", (ti != null) && ti.mobIds().contains(20432));
		check("income spot carries scenario cost and net", (ti != null) && (ti.soloCostH() > 0) && (ti.soloNetH() != 0));
		check("unknown spot name gives no prior", kb.incomeFor("nowhere", 10, 0, 0) == null);
		int withMobs = 0;
		for (IncomeSpot s : kb.incomeSpots())
		{
			if (!s.mobIds().isEmpty())
			{
				withMobs++;
			}
		}
		check("every income spot lists mobs", withMobs == kb.incomeSpots().size());
		
		// Budget: buy order per archetype.
		boolean tankArmor = false, archerWeapon = false;
		int gearBudgets = 0;
		for (BudgetRow b : kb.budget())
		{
			if (b.section().startsWith("Бюджет"))
			{
				gearBudgets++;
				if (b.archetype().equals("tank") && b.grade().equals("D") && b.buyFirst().equals("armor"))
				{
					tankArmor = true;
				}
				if (b.archetype().equals("archer") && b.grade().equals("D") && b.buyFirst().equals("weapon"))
				{
					archerWeapon = true;
				}
			}
		}
		check("budget has 96 archetype x grade x variant rows", gearBudgets == 96);
		check("tank D buys armor first", tankArmor);
		check("archer D buys weapon first", archerWeapon);
		
		// Grade bands from the Dot budget.
		check("grade bands NG/D/C/B/A", PhantomLootRoutine.gradeOfLevel(1).equals("NG") && PhantomLootRoutine.gradeOfLevel(20).equals("D")
			&& PhantomLootRoutine.gradeOfLevel(40).equals("C") && PhantomLootRoutine.gradeOfLevel(52).equals("B") && PhantomLootRoutine.gradeOfLevel(61).equals("A"));
		check("next grade chain", "D".equals(PhantomLootRoutine.nextGrade("NG")) && "A".equals(PhantomLootRoutine.nextGrade("B")) && (PhantomLootRoutine.nextGrade("A") == null));
		check("grade starts 20/40/52/61", (PhantomLootRoutine.gradeStart("D") == 20) && (PhantomLootRoutine.gradeStart("C") == 40) && (PhantomLootRoutine.gradeStart("B") == 52) && (PhantomLootRoutine.gradeStart("A") == 61));
		check("town weight threshold is 50% (Dot weight penalty)", PhantomLootRoutine.TOWN_WEIGHT_PERCENT == 50);
		check("safe enchant limit +3", PhantomLootRoutine.SAFE_ENCHANT == 3);
		
		// Measured income overrides: recording updates the running mean.
		PhantomLootRoutine.recordMeasuredIncome("test_spot_loot", 1000);
		PhantomLootRoutine.recordMeasuredIncome("test_spot_loot", 3000);
		final Double m = PhantomLootRoutine.measuredIncome("test_spot_loot");
		check("measured income averaged", (m != null) && (Math.abs(m - 2000) < 0.01));
		check("unmeasured spot has no measurement", PhantomLootRoutine.measuredIncome("no_such_spot_loot") == null);
		
		// Tamper check: a changed row is ignored.
		final Path tmp = Files.createTempDirectory("lootkb");
		for (String f : List.of("loot_rules.csv", "income_spots.csv", "budget.csv", "routine.csv", "market.csv", "validation.csv"))
		{
			Files.copy(dir.resolve(f), tmp.resolve(f));
		}
		final List<String> lines = Files.readAllLines(tmp.resolve("loot_rules.csv"));
		lines.set(1, lines.get(1).replaceFirst("^57,", "57,"));
		lines.set(2, lines.get(2) + " ");
		Files.write(tmp.resolve("loot_rules.csv"), lines);
		final PhantomLootKb kb2 = new PhantomLootKb();
		kb2.load(tmp);
		check("row changed after validation is ignored", kb2.lootRuleCount() == 1943);
		
		PhantomConfig.LOOT_ROUTINE_ENABLED = false;
		final PhantomLootKb kb3 = new PhantomLootKb();
		kb3.load(dir);
		check("disabled switch loads nothing", kb3.lootRuleCount() == 0);
		PhantomConfig.LOOT_ROUTINE_ENABLED = true;
		
		System.out.println("PhantomLootRoutineTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
