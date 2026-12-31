/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Dot reference "Loot, trade and farm routine C6 x1" (config/phantom/kb/loot), validated against the datapack.
 * Only rows marked matched in validation.csv and unchanged since validation are loaded. Drop tables are not stored:
 * loot decisions use the item flags stored here and the live inventory.
 */
public final class PhantomLootKb
{
	private static final Logger LOGGER = Logger.getLogger(PhantomLootKb.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb/loot";
	private static final PhantomLootKb INSTANCE = new PhantomLootKb();
	
	public enum Decision
	{
		GEAR,
		RECIPE,
		CRAFT_MATERIAL,
		SPELLBOOK,
		OTHER,
		QUEST_TURNIN,
		CONSUMABLE,
		ENCHANT_SCROLL,
		HERB,
		CURRENCY,
		EVENT,
		ADENA,
		CLAN
	}
	
	public record LootRule(int itemId, String name, String kind, Decision decision, boolean storeOk, boolean sellable, boolean tradeable,
		boolean destroyable, boolean depositable, boolean questItem, boolean craftIngredient, List<Integer> questIds)
	{
	}
	
	public record IncomeSpot(String spotId, int levelFrom, int levelTo, String name, int x, int y, int z, List<Integer> mobIds,
		double soloCostH, double partyCostH, double soloIncomeH, double soloNetH, double soloNetSpoilH, double partyIncomeH, double partyNetH,
		double partyNetSpoilH)
	{
	}
	
	public record BudgetRow(String section, String archetype, String grade, int levelFrom, int levelTo, String variant, int weaponId,
		List<Integer> itemIds, long npcTotal, double reserve, String buyFirst)
	{
	}
	
	public record RoutineRow(String block, String stage, String condition, String action, String ids)
	{
	}
	
	private volatile boolean _loaded;
	private Map<Integer, LootRule> _loot = Map.of();
	private List<IncomeSpot> _income = List.of();
	private Map<String, List<IncomeSpot>> _incomeByName = Map.of();
	private List<BudgetRow> _budget = List.of();
	private List<RoutineRow> _routine = List.of();
	private int _marketRows;
	
	public PhantomLootKb()
	{
	}
	
	public static PhantomLootKb getInstance()
	{
		return INSTANCE;
	}
	
	public void ensureLoaded()
	{
		if (!_loaded)
		{
			synchronized (this)
			{
				if (!_loaded)
				{
					Path dir = Paths.get(DEFAULT_DIR);
					if (!Files.isDirectory(dir))
					{
						dir = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb/loot");
					}
					load(dir);
				}
			}
		}
	}
	
	/** Atomic load: a missing or broken data set leaves this knowledge base empty (callers fall back to legacy behaviour). */
	public synchronized void load(Path dir)
	{
		_loaded = true;
		_loot = Map.of();
		_income = List.of();
		_incomeByName = Map.of();
		_budget = List.of();
		_routine = List.of();
		_marketRows = 0;
		if (!PhantomConfig.LOOT_ROUTINE_ENABLED)
		{
			return;
		}
		try
		{
			final Map<String, String[]> validation = new HashMap<>();
			final Set<String> duplicates = new HashSet<>();
			for (List<String> r : PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("validation.csv"), StandardCharsets.UTF_8)))
			{
				if ((r.size() < 4) || r.get(0).isBlank() || r.get(0).equals("section"))
				{
					continue;
				}
				if (validation.put(r.get(0) + ":" + r.get(1), new String[]
				{
					r.get(2),
					r.get(3)
				}) != null)
				{
					duplicates.add(r.get(0) + ":" + r.get(1));
				}
			}
			
			final Map<Integer, LootRule> loot = new HashMap<>();
			List<List<String>> rows = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("loot_rules.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < rows.size(); i++)
			{
				final List<String> r = rows.get(i);
				if ((r.size() < 16) || (usable(validation, duplicates, "loot", intOf(r.get(15)), r) == null))
				{
					continue;
				}
				final Decision d;
				try
				{
					d = Decision.valueOf(r.get(3).trim());
				}
				catch (Exception e)
				{
					continue;
				}
				final int id = intOf(r.get(0));
				loot.put(id, new LootRule(id, r.get(1), r.get(2), d, flag(r.get(5)), flag(r.get(6)), flag(r.get(7)), flag(r.get(9)), flag(r.get(10)),
					flag(r.get(11)), "ingredient".equals(r.get(12).trim()), ints(r.get(13))));
			}
			
			final List<IncomeSpot> income = new ArrayList<>();
			final Map<String, List<IncomeSpot>> byName = new HashMap<>();
			rows = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("income_spots.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < rows.size(); i++)
			{
				final List<String> r = rows.get(i);
				if ((r.size() < 21) || (usable(validation, duplicates, "income", intOf(r.get(20)), r) == null))
				{
					continue;
				}
				final IncomeSpot s = new IncomeSpot(r.get(0), intOf(r.get(1)), intOf(r.get(2)), r.get(5).trim(), intOf(r.get(6)), intOf(r.get(7)),
					intOf(r.get(8)), ints(r.get(9)), dbl(r.get(11)), dbl(r.get(12)), dbl(r.get(13)), dbl(r.get(14)), dbl(r.get(15)), dbl(r.get(16)),
					dbl(r.get(17)), dbl(r.get(18)));
				income.add(s);
				byName.computeIfAbsent(s.name(), k -> new ArrayList<>()).add(s);
			}
			
			final List<BudgetRow> budget = new ArrayList<>();
			rows = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("budget.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < rows.size(); i++)
			{
				final List<String> r = rows.get(i);
				if ((r.size() < 12) || (usable(validation, duplicates, "budget", intOf(r.get(11)), r) == null))
				{
					continue;
				}
				budget.add(new BudgetRow(r.get(0), r.get(1), r.get(2), intOf(r.get(3)), intOf(r.get(4)), r.get(5), intOf(r.get(6)), ints(r.get(7)),
					r.get(8).isBlank() ? -1 : (long) dbl(r.get(8)), dbl(r.get(9)), r.get(10).trim()));
			}
			
			final List<RoutineRow> routine = new ArrayList<>();
			rows = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("routine.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < rows.size(); i++)
			{
				final List<String> r = rows.get(i);
				if ((r.size() < 10) || (usable(validation, duplicates, "routine", intOf(r.get(9)), r) == null))
				{
					continue;
				}
				routine.add(new RoutineRow(r.get(0), r.get(1), r.get(2), r.get(3), r.get(4)));
			}
			
			int market = 0;
			rows = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("market.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < rows.size(); i++)
			{
				final List<String> r = rows.get(i);
				if ((r.size() >= 12) && (usable(validation, duplicates, "market", intOf(r.get(11)), r) != null))
				{
					market++;
				}
			}
			
			_loot = Map.copyOf(loot);
			_income = List.copyOf(income);
			_incomeByName = Map.copyOf(byName);
			_budget = List.copyOf(budget);
			_routine = List.copyOf(routine);
			_marketRows = market;
			LOGGER.info("Phantom loot KB: " + loot.size() + " loot rules, " + income.size() + " income spots, " + budget.size() + " budget rows, "
				+ routine.size() + " routine rows, " + market + " market rows.");
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom loot KB: cannot load " + dir + ": " + e);
		}
	}
	
	private static boolean flag(String s)
	{
		return "1".equals(s.trim());
	}
	
	private static String[] usable(Map<String, String[]> validation, Set<String> duplicates, String section, int row, List<String> cells) throws Exception
	{
		final String key = section + ":" + row;
		final String[] val = validation.get(key);
		if ((val == null) || duplicates.contains(key) || !"matched".equals(val[0]))
		{
			return null;
		}
		if (!digest(cells).equals(val[1]))
		{
			LOGGER.warning("Phantom loot KB: " + key + " changed since validation; ignored.");
			return null;
		}
		return val;
	}
	
	static String digest(List<String> cells) throws Exception
	{
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		for (String c : cells)
		{
			final byte[] b = c.getBytes(StandardCharsets.UTF_8);
			md.update((b.length + ":").getBytes(StandardCharsets.US_ASCII));
			md.update(b);
		}
		return HexFormat.of().formatHex(md.digest());
	}
	
	static int intOf(String s)
	{
		try
		{
			return (int) Double.parseDouble(s.trim());
		}
		catch (Exception e)
		{
			return 0;
		}
	}
	
	static double dbl(String s)
	{
		try
		{
			return Double.parseDouble(s.trim());
		}
		catch (Exception e)
		{
			return 0;
		}
	}
	
	static List<Integer> ints(String s)
	{
		final List<Integer> out = new ArrayList<>();
		for (String p : s.trim().split("[;\\s]+"))
		{
			if (!p.isEmpty())
			{
				final int v = intOf(p);
				if (v > 0)
				{
					out.add(v);
				}
			}
		}
		return List.copyOf(out);
	}
	
	public boolean isLoaded()
	{
		ensureLoaded();
		return !_loot.isEmpty();
	}
	
	public LootRule rule(int itemId)
	{
		ensureLoaded();
		return _loot.get(itemId);
	}
	
	public int lootRuleCount()
	{
		ensureLoaded();
		return _loot.size();
	}
	
	public List<IncomeSpot> incomeSpots()
	{
		ensureLoaded();
		return _income;
	}
	
	/** Income rows whose spot name equals the candidate name (Dot leveling plan names), preferring an overlapping level band. */
	public IncomeSpot incomeFor(String name, int level, int x, int y)
	{
		ensureLoaded();
		if (name == null)
		{
			return null;
		}
		final List<IncomeSpot> list = _incomeByName.get(name.trim());
		if ((list == null) || list.isEmpty())
		{
			return null;
		}
		IncomeSpot best = null;
		double bestScore = Double.MAX_VALUE;
		for (IncomeSpot s : list)
		{
			final boolean band = (level >= (s.levelFrom() - 2)) && (level <= (s.levelTo() + 2));
			final double d = Math.hypot(s.x() - x, s.y() - y);
			final double score = (band ? 0 : 1_000_000) + d;
			if (score < bestScore)
			{
				bestScore = score;
				best = s;
			}
		}
		return best;
	}
	
	public List<BudgetRow> budget()
	{
		ensureLoaded();
		return _budget;
	}
	
	public List<RoutineRow> routine()
	{
		ensureLoaded();
		return _routine;
	}
	
	public int marketRowCount()
	{
		ensureLoaded();
		return _marketRows;
	}
	
	public String stats()
	{
		return "lootKb[loot=" + lootRuleCount() + " income=" + incomeSpots().size() + " budget=" + budget().size() + " routine=" + routine().size()
			+ " market=" + marketRowCount() + "]";
	}
}
