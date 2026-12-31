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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Dot reference "gear, skills, buffs and consumables" (config/phantom/kb/gear), validated against the datapack.
 * Only recommendations are stored (skill priorities, gear sets per archetype, buff needs, hourly usage, minimum kit);
 * SP, books, prices and item stats are read from the datapack at runtime.
 * Only rows marked "matched" in validation.csv are used, and only while their SHA-256 still matches the validated row.
 */
public final class PhantomGearKb
{
	private static final Logger LOGGER = Logger.getLogger(PhantomGearKb.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb/gear";
	
	private static final PhantomGearKb INSTANCE = new PhantomGearKb();
	
	public enum Priority
	{
		REQUIRED,
		USEFUL,
		SKIP
	}
	
	public record GearSet(int row, String archetype, String grade, int levelFrom, int levelTo, boolean rich, int weapon, List<Integer> armor,
		List<int[]> jewels, String sources)
	{
		public List<Integer> allItems()
		{
			final List<Integer> out = new ArrayList<>();
			if (weapon > 0)
			{
				out.add(weapon);
			}
			out.addAll(armor);
			for (int[] j : jewels)
			{
				for (int i = 0; i < j[1]; i++)
				{
					out.add(j[0]);
				}
			}
			return out;
		}
	}
	
	public record BuffRow(String section, String line, String provider, int skillId, int skillLevel, int itemId, int levelFrom, String warrior,
		String archer, String mage, String tank)
	{
	}
	
	/** Hourly usage scenario: item id -> {low, high} pieces per hour. */
	public record Scenario(String archetype, String grade, Map<Integer, int[]> usage)
	{
	}
	
	public record MinKit(String archetype, int levelFrom, int levelTo, List<Integer> shots, List<Integer> consumables, List<Integer> buffs)
	{
	}
	
	private volatile boolean _loaded;
	private Map<Long, Map<Long, Priority>> _priorities = Map.of();
	private List<GearSet> _gear = List.of();
	private List<BuffRow> _buffs = List.of();
	private List<Scenario> _scenarios = List.of();
	private Map<Integer, Set<Integer>> _shops = Map.of(); // item -> npc ids selling it (Dot shop rows)
	private List<MinKit> _kits = List.of();
	private int _skillRows;
	private int _consumableRows;
	
	public static PhantomGearKb getInstance()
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
					load(Paths.get(DEFAULT_DIR));
				}
			}
		}
	}
	
	private void clear()
	{
		_priorities = Map.of();
		_gear = List.of();
		_buffs = List.of();
		_scenarios = List.of();
		_shops = Map.of();
		_kits = List.of();
		_skillRows = 0;
		_consumableRows = 0;
	}
	
	/** Atomic load: a missing or broken data set leaves this knowledge base empty (callers fall back to legacy behaviour). */
	public synchronized void load(Path dir)
	{
		clear();
		_loaded = true;
		if (!PhantomConfig.GEAR_PROGRESSION_ENABLED)
		{
			return;
		}
		try
		{
			final Map<String, String[]> validation = new HashMap<>();
			final Set<String> duplicates = new HashSet<>();
			final List<List<String>> v = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("validation.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < v.size(); i++)
			{
				final List<String> r = v.get(i);
				if ((r.size() < 4) || r.get(0).isBlank())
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
			
			final Map<Long, Map<Long, Priority>> priorities = new HashMap<>();
			final List<List<String>> sk = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("skill_priorities.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < sk.size(); i++)
			{
				final List<String> r = sk.get(i);
				if ((usable(validation, duplicates, "skills", i + 1, r) == null) || (r.size() < 4))
				{
					continue;
				}
				final Priority p = switch (r.get(3).trim())
				{
					case "required" -> Priority.REQUIRED;
					case "skip" -> Priority.SKIP;
					default -> Priority.USEFUL;
				};
				priorities.computeIfAbsent((long) intOf(r.get(0)), k -> new HashMap<>()).put(skillKey(intOf(r.get(1)), intOf(r.get(2))), p);
				_skillRows++;
			}
			
			final List<GearSet> gear = new ArrayList<>();
			final List<List<String>> g = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("gear_sets.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < g.size(); i++)
			{
				final List<String> r = g.get(i);
				if ((usable(validation, duplicates, "gear", i + 1, r) == null) || (r.size() < 10))
				{
					continue;
				}
				final List<int[]> jewels = new ArrayList<>();
				for (String part : r.get(7).trim().split("\\s+"))
				{
					if (part.isEmpty())
					{
						continue;
					}
					final String[] pc = part.split("x");
					jewels.add(new int[]
					{
						intOf(pc[0]),
						pc.length > 1 ? intOf(pc[1]) : 1
					});
				}
				gear.add(new GearSet(i + 1, r.get(0).trim(), r.get(1).trim(), intOf(r.get(2)), intOf(r.get(3)), "rich".equals(r.get(4).trim()),
					intOf(r.get(5)), ints(r.get(6)), List.copyOf(jewels), r.get(9).trim()));
			}
			
			final List<BuffRow> buffs = new ArrayList<>();
			final List<List<String>> b = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("buffs.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < b.size(); i++)
			{
				final List<String> r = b.get(i);
				if ((usable(validation, duplicates, "buffs", i + 1, r) == null) || (r.size() < 12))
				{
					continue;
				}
				buffs.add(new BuffRow(r.get(0).trim(), r.get(1).trim(), r.get(2).trim(), intOf(r.get(3)), intOf(r.get(4)), intOf(r.get(5)), intOf(r.get(6)),
					r.get(8).trim(), r.get(9).trim(), r.get(10).trim(), r.get(11).trim()));
			}
			
			final List<Scenario> scenarios = new ArrayList<>();
			final Map<Integer, Set<Integer>> shops = new HashMap<>();
			final List<List<String>> c = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("consumables.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < c.size(); i++)
			{
				final List<String> r = c.get(i);
				if ((usable(validation, duplicates, "consumables", i + 1, r) == null) || (r.size() < 9))
				{
					continue;
				}
				_consumableRows++;
				final String kind = r.get(0).trim();
				if (kind.equals("scenario"))
				{
					final Map<Integer, int[]> usage = new LinkedHashMap<>();
					for (String part : r.get(6).trim().split("\\s+"))
					{
						final String[] kv = part.split(":");
						if (kv.length == 2)
						{
							final String[] lh = kv[1].split("-");
							usage.put(intOf(kv[0]), new int[]
							{
								intOf(lh[0]),
								lh.length > 1 ? intOf(lh[1]) : intOf(lh[0])
							});
						}
					}
					scenarios.add(new Scenario(r.get(2).trim(), r.get(3).trim(), usage));
				}
				else if (kind.equals("shop"))
				{
					final int npc = intOf(r.get(7));
					for (int item : ints(r.get(5)))
					{
						shops.computeIfAbsent(item, k -> new HashSet<>()).add(npc);
					}
				}
			}
			
			final List<MinKit> kits = new ArrayList<>();
			final List<List<String>> m = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("min_kit.csv"), StandardCharsets.UTF_8));
			for (int i = 1; i < m.size(); i++)
			{
				final List<String> r = m.get(i);
				if ((usable(validation, duplicates, "min_kit", i + 1, r) == null) || (r.size() < 6))
				{
					continue;
				}
				kits.add(new MinKit(r.get(0).trim(), intOf(r.get(1)), intOf(r.get(2)), ints(r.get(3)), ints(r.get(4)), ints(r.get(5))));
			}
			
			_priorities = priorities;
			_gear = List.copyOf(gear);
			_buffs = List.copyOf(buffs);
			_scenarios = List.copyOf(scenarios);
			_shops = shops;
			_kits = List.copyOf(kits);
			LOGGER.info("Phantom gear KB: " + _skillRows + " skill priorities, " + _gear.size() + " gear sets, " + _buffs.size() + " buff rows, "
				+ _consumableRows + " consumable rows, " + _kits.size() + " minimum kit rows.");
		}
		catch (Exception e)
		{
			clear();
			LOGGER.warning("Phantom gear KB: not loaded (" + e + "); legacy gear/skill/supply behaviour stays.");
		}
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
			LOGGER.warning("Phantom gear KB: " + key + " changed since validation; ignored.");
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
	
	static List<Integer> ints(String s)
	{
		final List<Integer> out = new ArrayList<>();
		for (String p : s.trim().split("\\s+"))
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
	
	static long skillKey(int skillId, int level)
	{
		return ((long) skillId << 20) | (level & 0xFFFFF);
	}
	
	public boolean isLoaded()
	{
		ensureLoaded();
		return !_gear.isEmpty() || !_priorities.isEmpty();
	}
	
	public int skillRowCount()
	{
		ensureLoaded();
		return _skillRows;
	}
	
	public int gearSetCount()
	{
		ensureLoaded();
		return _gear.size();
	}
	
	public int buffRowCount()
	{
		ensureLoaded();
		return _buffs.size();
	}
	
	public int consumableRowCount()
	{
		ensureLoaded();
		return _consumableRows;
	}
	
	public int minKitCount()
	{
		ensureLoaded();
		return _kits.size();
	}
	
	/** @return the Dot priority of a skill rank for a class, or USEFUL when the row is absent. */
	public Priority priority(int classId, int skillId, int skillLevel)
	{
		ensureLoaded();
		final Map<Long, Priority> m = _priorities.get((long) classId);
		final Priority p = m == null ? null : m.get(skillKey(skillId, skillLevel));
		return p == null ? Priority.USEFUL : p;
	}
	
	public boolean hasPriority(int classId, int skillId, int skillLevel)
	{
		ensureLoaded();
		final Map<Long, Priority> m = _priorities.get((long) classId);
		return (m != null) && m.containsKey(skillKey(skillId, skillLevel));
	}
	
	public List<GearSet> gearSets()
	{
		ensureLoaded();
		return _gear;
	}
	
	/** @return the set for archetype and level, rich or economy budget; null if none. For levels above 75 the A set is used. */
	public GearSet gearSet(String archetype, int level, boolean rich)
	{
		ensureLoaded();
		GearSet best = null;
		for (GearSet s : _gear)
		{
			if (!s.archetype().equals(archetype) || (s.rich() != rich))
			{
				continue;
			}
			if ((level >= s.levelFrom()) && (level <= s.levelTo()))
			{
				return s;
			}
			if ((level > s.levelTo()) && ((best == null) || (s.levelTo() > best.levelTo())))
			{
				best = s;
			}
		}
		return best;
	}
	
	public List<BuffRow> buffs()
	{
		ensureLoaded();
		return _buffs;
	}
	
	public List<Scenario> scenarios()
	{
		ensureLoaded();
		return _scenarios;
	}
	
	/** @return Dot shop NPCs that sell the item (empty if none listed). */
	public Set<Integer> shopNpcs(int itemId)
	{
		ensureLoaded();
		return _shops.getOrDefault(itemId, Collections.emptySet());
	}
	
	public MinKit minKit(String archetype, int level)
	{
		ensureLoaded();
		MinKit best = null;
		for (MinKit k : _kits)
		{
			if (!k.archetype().equals(archetype))
			{
				continue;
			}
			if ((level >= k.levelFrom()) && (level <= k.levelTo()))
			{
				return k;
			}
			if ((level > k.levelTo()) && ((best == null) || (k.levelTo() > best.levelTo())))
			{
				best = k;
			}
		}
		return best;
	}
}
