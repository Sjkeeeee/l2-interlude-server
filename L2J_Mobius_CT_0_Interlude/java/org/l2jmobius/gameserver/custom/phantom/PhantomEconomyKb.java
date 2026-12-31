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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Dot craft and economy reference (config/phantom/kb/economy): recipes, materials, x1 prices and trader behaviour.<br>
 * Only rows marked "matched" in validation.csv are used, and only while their SHA-256 still matches the validated row.
 * Drop and spoil sources are not stored: they are read from the loaded NPC templates by {@link PhantomCrafting}.
 */
public final class PhantomEconomyKb
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEconomyKb.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb/economy";
	
	private static final PhantomEconomyKb INSTANCE = new PhantomEconomyKb();
	
	public static PhantomEconomyKb getInstance()
	{
		return INSTANCE;
	}
	
	/** One validated recipe row. {@code recipeIds} holds the internal Recipes.xml ids (usually one). */
	public record Recipe(int row, List<Integer> recipeIds, int recipeItemId, int productId, int productCount, boolean dwarven, int craftLevel, int successRate, int mp, String grade, String category, List<int[]> ingredients, Set<Integer> shopNpcIds)
	{
		public int recipeId()
		{
			return recipeIds.isEmpty() ? 0 : recipeIds.get(0);
		}
	}
	
	public record Material(int row, int itemId, String name)
	{
	}
	
	/** Price row: {@code normal} is the Dot normal x1 price (0 = unknown), {@code historical} an absolute historical observation (0 = none). */
	public record Price(int row, int itemId, String name, long normal, long historical)
	{
	}
	
	public record TraderRow(int row, String section, String situation, String text)
	{
	}
	
	private volatile boolean _loaded;
	private Map<Integer, Recipe> _byRecipeId = Map.of();
	private Map<Integer, Recipe> _byProduct = Map.of();
	private Map<Integer, Recipe> _byRecipeItem = Map.of();
	private Map<Integer, Material> _materials = Map.of();
	private Map<Integer, Price> _prices = Map.of();
	private List<TraderRow> _traders = List.of();
	private int _recipeRows;
	private int _materialRows;
	private int _priceRows;
	private int _traderRows;
	
	public PhantomEconomyKb()
	{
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
	
	/** Atomic load: a missing or broken data set leaves this knowledge base empty. */
	public synchronized void load(Path dir)
	{
		clear();
		_loaded = true;
		if (!PhantomConfig.CRAFT_ECONOMY_ENABLED)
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
				final String key = r.get(0) + ":" + r.get(1);
				if (validation.put(key, new String[]
				{
					r.get(2), r.get(3), r.size() > 6 ? r.get(6) : "", r.size() > 7 ? r.get(7) : ""
				}) != null)
				{
					duplicates.add(key);
				}
			}
			
			final Map<Integer, Recipe> byRecipeId = new LinkedHashMap<>();
			final Map<Integer, Recipe> byProduct = new LinkedHashMap<>();
			final Map<Integer, Recipe> byRecipeItem = new LinkedHashMap<>();
			final List<List<String>> recipes = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("recipes.csv"), StandardCharsets.UTF_8));
			_recipeRows = Math.max(0, recipes.size() - 1);
			for (int i = 1; i < recipes.size(); i++)
			{
				final List<String> r = recipes.get(i);
				final String[] val = usable(validation, duplicates, "recipes", i + 1, r);
				if ((val == null) || (r.size() < 13))
				{
					continue;
				}
				final List<Integer> ids = new ArrayList<>();
				for (String s : r.get(4).split(","))
				{
					if (!s.isBlank())
					{
						ids.add(Integer.parseInt(s.trim()));
					}
				}
				final List<int[]> ing = new ArrayList<>();
				final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[(\\d+)\\] \u00d7(\\d+)").matcher(r.get(12));
				while (m.find())
				{
					ing.add(new int[]
					{
						Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))
					});
				}
				final Set<Integer> shops = new LinkedHashSet<>();
				for (String s : val[3].split(";"))
				{
					if (!s.isBlank())
					{
						shops.add(Integer.parseInt(s.trim()));
					}
				}
				final Recipe rec = new Recipe(i + 1, List.copyOf(ids), intOf(r.get(3)), intOf(r.get(6)), intOf(r.get(7)), r.get(8).contains("dwarven"), intOf(r.get(9)), intOf(r.get(10)), intOf(r.get(11)), r.get(0).trim(), r.get(1).trim(), List.copyOf(ing), Collections.unmodifiableSet(shops));
				for (int id : ids)
				{
					byRecipeId.put(id, rec);
				}
				byProduct.putIfAbsent(rec.productId(), rec);
				byRecipeItem.putIfAbsent(rec.recipeItemId(), rec);
			}
			
			final Map<Integer, Material> materials = new LinkedHashMap<>();
			final List<List<String>> mats = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("materials.csv"), StandardCharsets.UTF_8));
			_materialRows = Math.max(0, mats.size() - 1);
			for (int i = 1; i < mats.size(); i++)
			{
				final List<String> r = mats.get(i);
				if ((usable(validation, duplicates, "materials", i + 1, r) == null) || (r.size() < 2))
				{
					continue;
				}
				materials.put(intOf(r.get(1)), new Material(i + 1, intOf(r.get(1)), r.get(0).trim()));
			}
			
			final Map<Integer, Price> prices = new LinkedHashMap<>();
			final List<List<String>> pr = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("prices_x1.csv"), StandardCharsets.UTF_8));
			_priceRows = Math.max(0, pr.size() - 1);
			for (int i = 1; i < pr.size(); i++)
			{
				final List<String> r = pr.get(i);
				final String[] val = usable(validation, duplicates, "prices", i + 1, r);
				if ((val == null) || (r.size() < 6))
				{
					continue;
				}
				final int itemId = intOf(r.get(2));
				if (itemId <= 0)
				{
					continue;
				}
				final long normal = longOf(r.get(5));
				final long hist = val[2].isBlank() ? 0 : Long.parseLong(val[2].trim());
				prices.putIfAbsent(itemId, new Price(i + 1, itemId, r.get(1).trim(), normal, hist));
			}
			
			final List<TraderRow> traders = new ArrayList<>();
			final List<List<String>> tr = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("traders.csv"), StandardCharsets.UTF_8));
			_traderRows = Math.max(0, tr.size() - 1);
			for (int i = 1; i < tr.size(); i++)
			{
				final List<String> r = tr.get(i);
				if ((usable(validation, duplicates, "traders", i + 1, r) == null) || (r.size() < 3))
				{
					continue;
				}
				traders.add(new TraderRow(i + 1, r.get(0).trim(), r.get(1).trim(), r.get(2).trim()));
			}
			
			_byRecipeId = Collections.unmodifiableMap(byRecipeId);
			_byProduct = Collections.unmodifiableMap(byProduct);
			_byRecipeItem = Collections.unmodifiableMap(byRecipeItem);
			_materials = Collections.unmodifiableMap(materials);
			_prices = Collections.unmodifiableMap(prices);
			_traders = Collections.unmodifiableList(traders);
			LOGGER.info("Phantom economy KB: " + byRecipeItem.size() + " recipes, " + materials.size() + " materials, " + prices.size() + " price rows, " + traders.size() + " trader rows (validated).");
		}
		catch (Exception e)
		{
			clear();
			LOGGER.warning("Phantom economy KB: couldn't load " + dir + ": " + e);
		}
	}
	
	private void clear()
	{
		_byRecipeId = Map.of();
		_byProduct = Map.of();
		_byRecipeItem = Map.of();
		_materials = Map.of();
		_prices = Map.of();
		_traders = List.of();
	}
	
	/** @return the validation record when the row is matched and unchanged since validation, else null. */
	private static String[] usable(Map<String, String[]> validation, Set<String> duplicates, String section, int row, List<String> cells) throws Exception
	{
		final String key = section + ":" + row;
		final String[] v = validation.get(key);
		if ((v == null) || duplicates.contains(key) || !"matched".equals(v[0]))
		{
			return null;
		}
		if (!digest(cells).equals(v[1]))
		{
			LOGGER.warning("Phantom economy KB: " + key + " changed since validation; ignored.");
			return null;
		}
		return v;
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
			return (int) Math.round(Double.parseDouble(s.trim()));
		}
		catch (Exception e)
		{
			return 0;
		}
	}
	
	static long longOf(String s)
	{
		try
		{
			return Math.round(Double.parseDouble(s.trim().replace(" ", "")));
		}
		catch (Exception e)
		{
			return 0;
		}
	}
	
	public Recipe recipe(int recipeId)
	{
		ensureLoaded();
		return _byRecipeId.get(recipeId);
	}
	
	public Recipe recipeForProduct(int productId)
	{
		ensureLoaded();
		return _byProduct.get(productId);
	}
	
	public Recipe recipeByItem(int recipeItemId)
	{
		ensureLoaded();
		return _byRecipeItem.get(recipeItemId);
	}
	
	public List<Recipe> recipes()
	{
		ensureLoaded();
		return new ArrayList<>(new LinkedHashSet<>(_byRecipeId.values()));
	}
	
	public boolean isMaterial(int itemId)
	{
		ensureLoaded();
		return _materials.containsKey(itemId);
	}
	
	public Set<Integer> materialIds()
	{
		ensureLoaded();
		return _materials.keySet();
	}
	
	public Price price(int itemId)
	{
		ensureLoaded();
		return _prices.get(itemId);
	}
	
	public List<TraderRow> traders()
	{
		ensureLoaded();
		return _traders;
	}
	
	public int recipeCount()
	{
		ensureLoaded();
		return new HashSet<>(_byRecipeId.values()).size();
	}
	
	public int materialCount()
	{
		ensureLoaded();
		return _materials.size();
	}
	
	public int priceCount()
	{
		ensureLoaded();
		return _prices.size();
	}
	
	public int traderCount()
	{
		ensureLoaded();
		return _traders.size();
	}
	
	public String stats()
	{
		return "economyKb[recipes=" + recipeCount() + "/" + _recipeRows + " materials=" + materialCount() + "/" + _materialRows + " prices=" + priceCount() + "/" + _priceRows + " traders=" + traderCount() + "/" + _traderRows + "]";
	}
	
	// ------------------------------------------------------------------
	// Prices
	// ------------------------------------------------------------------
	
	/**
	 * Reference market price for an item: Dot normal x1 price, else an absolute historical observation,
	 * else the NPC/reference price times the fallback factor. 0 when nothing is known.
	 */
	public long referencePrice(int itemId, long npcPrice)
	{
		if (!PhantomConfig.CRAFT_ECONOMY_ENABLED || !PhantomConfig.ECONOMY_PRICES_ENABLED)
		{
			return 0;
		}
		ensureLoaded();
		final Price p = _prices.get(itemId);
		if (p != null)
		{
			if (p.normal() > 0)
			{
				return p.normal();
			}
			if (p.historical() > 0)
			{
				return p.historical();
			}
		}
		if (npcPrice <= 0)
		{
			return 0;
		}
		return Math.max(1, (npcPrice * PhantomConfig.ECONOMY_PRICE_FALLBACK_PERCENT) / 100);
	}
	
	/**
	 * Bounds a phantom store price so phantoms cannot crash the market: between min% and max% of the NPC/reference price.
	 * @param price the proposed price
	 * @param npcPrice the NPC/reference price
	 * @return the bounded price
	 */
	public static long boundPrice(long price, long npcPrice)
	{
		if (npcPrice <= 0)
		{
			return Math.max(1, price);
		}
		final long low = Math.max(1, (npcPrice * PhantomConfig.ECONOMY_PRICE_MIN_PERCENT) / 100);
		final long high = Math.max(low, (npcPrice * PhantomConfig.ECONOMY_PRICE_MAX_PERCENT) / 100);
		return Math.max(low, Math.min(high, price));
	}
	
	/** Sell-store price from the Dot price table, bounded; falls back to {@code fallback} when the table is off or unknown. */
	public int sellPrice(int itemId, int npcPrice, int fallback)
	{
		final long ref = referencePrice(itemId, npcPrice);
		if (ref <= 0)
		{
			return fallback;
		}
		return (int) Math.min(Integer.MAX_VALUE, boundPrice(ref, npcPrice));
	}
	
	/** Buy-store price: below the reference price (buy percent), never above the bounded sell price. */
	public int buyPrice(int itemId, int npcPrice, int fallback)
	{
		final long ref = referencePrice(itemId, npcPrice);
		if (ref <= 0)
		{
			return fallback;
		}
		final long buy = (ref * PhantomConfig.ECONOMY_BUY_PRICE_PERCENT) / 100;
		return (int) Math.min(Integer.MAX_VALUE, Math.max(1, Math.min(boundPrice(ref, npcPrice), boundPrice(buy, npcPrice))));
	}
	
	// ------------------------------------------------------------------
	// Trader behaviour
	// ------------------------------------------------------------------
	
	/** Towns named by the Dot "Локация" rules, mapped to Phantom.ini town keys. */
	public Set<String> traderTowns()
	{
		ensureLoaded();
		final Set<String> towns = new LinkedHashSet<>();
		for (TraderRow t : _traders)
		{
			if (!"Локация".equals(t.section()))
			{
				continue;
			}
			switch (t.situation().toLowerCase(Locale.ROOT))
			{
				case "гиран" -> towns.add("giran");
				case "дион" -> towns.add("dion");
				case "глудио" -> towns.add("gludio");
				case "глудин" -> towns.add("gludin");
				default ->
				{
				}
			}
		}
		return towns;
	}
	
	/**
	 * Trader rules: phantom stores are set up in the trade towns named by Dot (Giran, Dion, Gludio, Gludin).
	 * Allowed when the behaviour is off, when no town is known, or when the town is one of them.
	 */
	public static boolean storeTownAllowed(String town)
	{
		return storeTownChancePercent(town) >= 100;
	}
	
	/**
	 * Chance (percent) that a store attempt in this town may open a store: 100 in the trade towns (Giran, Dion, Gludio, Gludin),
	 * {@code StoreOtherTownPercent} in the other towns.
	 */
	public static int storeTownChancePercent(String town)
	{
		if (!PhantomConfig.CRAFT_ECONOMY_ENABLED || !PhantomConfig.TRADER_BEHAVIOR_ENABLED || (town == null) || town.isBlank())
		{
			return 100;
		}
		final Set<String> towns = getInstance().traderTowns();
		return (towns.isEmpty() || towns.contains(town.toLowerCase(Locale.ROOT))) ? 100 : PhantomConfig.STORE_OTHER_TOWN_PERCENT;
	}
	
	/** Rolls {@link #storeTownChancePercent(String)} against a 0..99 roll. */
	public static boolean storeTownRoll(String town, int roll0to99)
	{
		final int chance = storeTownChancePercent(town);
		return (chance >= 100) || (roll0to99 < chance);
	}
	
	/** Materials the trader rules name as in demand (bones, varnish, ore, coal, SOP, CBP). */
	public Set<Integer> demandedMaterials()
	{
		ensureLoaded();
		final Set<Integer> ids = new LinkedHashSet<>();
		for (TraderRow t : _traders)
		{
			if ("Материалы".equals(t.situation()))
			{
				ids.add(1872); // Animal Bone
				ids.add(1865); // Varnish
				ids.add(1869); // Iron Ore
				ids.add(1870); // Coal
				ids.add(1875); // Stone of Purity
				ids.add(1881); // Coarse Bone Powder
			}
		}
		return ids;
	}
	
	public enum AdKind
	{
		SELL,
		BUY,
		CRAFT
	}
	
	public record Ad(AdKind kind, String situation, String text)
	{
	}
	
	/** Trade-chat ad lines from the Dot examples (sale, purchase and craft ads only; replies and haggling are not ads). */
	public List<Ad> tradeAds()
	{
		ensureLoaded();
		final List<Ad> ads = new ArrayList<>();
		for (TraderRow t : _traders)
		{
			if (!"Чат".equals(t.section()))
			{
				continue;
			}
			final AdKind kind = switch (t.situation())
			{
				case "Продажа" -> AdKind.SELL;
				case "Покупка" -> AdKind.BUY;
				case "Крафт" -> AdKind.CRAFT;
				default -> null;
			};
			if ((kind != null) && org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.isAllowed(t.text()))
			{
				ads.add(new Ad(kind, t.situation(), t.text()));
			}
		}
		return ads;
	}
}
