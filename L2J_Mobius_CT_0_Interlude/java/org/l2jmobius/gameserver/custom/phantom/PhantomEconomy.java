/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;

/**
 * Prices and the adena flow of phantoms.<br>
 * Prices come from the knowledge base items table (data/phantom/items.tsv: NPC shop prices) or the item reference price. Phantoms pay real
 * adena for supplies, gear upgrades and store stock, and earn it from monster drops, loot sold to NPCs and sales in their private stores.
 * Safety floor: a phantom that cannot pay for FloorPotions healing potions and FloorScrollsOfEscape escape scrolls gets just those for free, so it
 * can always go hunting again (counted as "floor grants").
 */
public final class PhantomEconomy
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEconomy.class.getName());
	
	public enum Category
	{
		CONSUMABLE,
		MATERIAL,
		GEAR,
		OTHER
	}
	
	public record KbItem(int id, String en, String ru, String kind, int shopPrice)
	{
	}
	
	private static final Map<Integer, KbItem> ITEMS = new HashMap<>();
	private static final Set<Integer> CONSUMABLES = new HashSet<>();
	
	// Counters for //phantom_info.
	public static final AtomicLong ADENA_SPENT = new AtomicLong();
	public static final AtomicLong ADENA_EARNED_NPC = new AtomicLong();
	public static final AtomicLong ADENA_EARNED_STORES = new AtomicLong();
	public static final AtomicLong ADENA_SPENT_STORES = new AtomicLong();
	public static final AtomicLong FLOOR_GRANTS = new AtomicLong();
	public static final AtomicLong GEAR_DEFERRED = new AtomicLong();
	
	private PhantomEconomy()
	{
	}
	
	public static void load()
	{
		ITEMS.clear();
		final Path path = Paths.get("./data/phantom/items.tsv");
		if (Files.exists(path))
		{
			try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8))
			{
				String line;
				while ((line = r.readLine()) != null)
				{
					if (line.isBlank() || line.startsWith("#"))
					{
						continue;
					}
					// id en ru kind shopPrice
					final String[] f = line.split("\t");
					if (f.length < 5)
					{
						continue;
					}
					try
					{
						final int id = Integer.parseInt(f[0].trim());
						ITEMS.put(id, new KbItem(id, f[1].trim(), f[2].trim(), f[3].trim(), Integer.parseInt(f[4].trim())));
					}
					catch (NumberFormatException e)
					{
						// Skip a broken row.
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.warning("Phantoms: couldn't read " + path + ": " + e.getMessage());
			}
		}
		CONSUMABLES.clear();
		for (int[] list : new int[][]
		{
			PhantomGear.SOULSHOTS,
			PhantomGear.BLESSED_SPIRITSHOTS,
			PhantomGear.ARROWS,
			PhantomGear.HP_POTIONS
		})
		{
			for (int id : list)
			{
				CONSUMABLES.add(id);
			}
		}
		CONSUMABLES.add(PhantomGear.SOE);
		LOGGER.info("Phantoms: loaded " + ITEMS.size() + " item prices.");
	}
	
	public static java.util.Collection<KbItem> items()
	{
		return ITEMS.values();
	}
	
	public static KbItem kb(int itemId)
	{
		return ITEMS.get(itemId);
	}
	
	/** @return the NPC price of an item (knowledge base shop price, else the reference price), at least 1. */
	public static int basePrice(int itemId)
	{
		final KbItem kb = ITEMS.get(itemId);
		final ItemTemplate t = ItemData.getInstance().getTemplate(itemId);
		final int ref = t == null ? 0 : t.getReferencePrice();
		// Consumables (shots, potions, arrows): the datapack price is the NPC price; the KB table holds bogus 100 for many shots.
		if ((ref > 0) && isConsumableLike(itemId, kb))
		{
			return ref;
		}
		return Math.max(1, Math.max(kb == null ? 0 : kb.shopPrice(), ref));
	}
	
	private static boolean isConsumableLike(int itemId, KbItem kb)
	{
		if (CONSUMABLES.contains(itemId))
		{
			return true;
		}
		if (kb == null)
		{
			return false;
		}
		return switch (kb.kind())
		{
			case "potion", "scroll", "arrow" -> true;
			default -> kb.en().startsWith("Soulshot") || kb.en().startsWith("Spiritshot") || kb.en().startsWith("Blessed Spiritshot");
		};
	}
	
	public static Category category(int itemId)
	{
		if (CONSUMABLES.contains(itemId))
		{
			return Category.CONSUMABLE;
		}
		final KbItem kb = ITEMS.get(itemId);
		final String kind = kb == null ? "" : kb.kind();
		switch (kind)
		{
			case "potion", "scroll", "arrow":
				return Category.CONSUMABLE;
			case "base", "resource", "material", "part":
				return Category.MATERIAL;
			case "weapon", "armor", "jewelry", "equipment":
				return Category.GEAR;
			default:
			{
				final ItemTemplate t = ItemData.getInstance().getTemplate(itemId);
				if ((t != null) && (t.isWeapon() || t.isArmor()))
				{
					return Category.GEAR;
				}
				return Category.OTHER;
			}
		}
	}
	
	/** @return a player-market sell price: the NPC price times a random margin of the item category. */
	public static int sellPrice(int itemId)
	{
		final int[] range = switch (category(itemId))
		{
			case CONSUMABLE -> PhantomConfig.SHOP_PRICE_CONSUMABLE;
			case MATERIAL -> PhantomConfig.SHOP_PRICE_MATERIAL;
			case GEAR -> PhantomConfig.SHOP_PRICE_GEAR;
			default -> PhantomConfig.SHOP_PRICE_MATERIAL;
		};
		final int legacy = round(((long) basePrice(itemId) * Rnd.get(range[0], range[1])) / 100);
		final PhantomEconomyKb kb = PhantomEconomyKb.getInstance();
		final int dot = kb.sellPrice(itemId, basePrice(itemId), legacy);
		return dot == legacy ? legacy : round(((long) dot * Rnd.get(95, 105)) / 100);
	}
	
	/** @return a buy-store price (what a phantom pays players for a material). */
	public static int buyPrice(int itemId)
	{
		final int[] range = PhantomConfig.SHOP_BUY_PRICE_MATERIAL;
		final int legacy = round(((long) basePrice(itemId) * Rnd.get(range[0], range[1])) / 100);
		final int dot = PhantomEconomyKb.getInstance().buyPrice(itemId, basePrice(itemId), legacy);
		return dot == legacy ? legacy : round(((long) dot * Rnd.get(95, 105)) / 100);
	}
	
	/** Prices like players set them: 2 significant digits. */
	static int round(long price)
	{
		if (price < 100)
		{
			return (int) Math.max(1, price);
		}
		long div = 1;
		while ((price / div) >= 100)
		{
			div *= 10;
		}
		return (int) Math.min(Integer.MAX_VALUE, (price / div) * div);
	}
	
	/** Short name for store titles and trade chat (Russian KB name half of the time). */
	public static String name(int itemId, boolean ru)
	{
		final KbItem kb = ITEMS.get(itemId);
		if ((kb != null) && ru && !kb.ru().isEmpty())
		{
			return kb.ru();
		}
		if ((kb != null) && !kb.en().isEmpty())
		{
			return kb.en();
		}
		final ItemTemplate t = ItemData.getInstance().getTemplate(itemId);
		return t == null ? String.valueOf(itemId) : t.getName();
	}
	
	/** "1.2k", "35k", "1.5kk". */
	public static String shortPrice(long price)
	{
		if (price >= 1_000_000)
		{
			final double v = price / 1_000_000.0;
			return (v >= 10 ? String.valueOf(Math.round(v)) : String.valueOf(Math.round(v * 10) / 10.0).replace(".0", "")) + "kk";
		}
		if (price >= 1_000)
		{
			final double v = price / 1_000.0;
			return (v >= 10 ? String.valueOf(Math.round(v)) : String.valueOf(Math.round(v * 10) / 10.0).replace(".0", "")) + "k";
		}
		return String.valueOf(price);
	}
	
	/**
	 * Pay adena (to an NPC or for stock).
	 * @param player the phantom
	 * @param amount the price
	 * @return false if the phantom has not enough adena (nothing is paid)
	 */
	public static boolean pay(Player player, long amount)
	{
		if (amount <= 0)
		{
			return true;
		}
		if ((amount > Integer.MAX_VALUE) || (player.getAdena() < amount))
		{
			return false;
		}
		player.reduceAdena(ItemProcessType.BUY, (int) amount, null, false);
		ADENA_SPENT.addAndGet(amount);
		return true;
	}
	
	/**
	 * Buy up to count items at the NPC price with the phantom's adena.
	 * @param player the phantom
	 * @param itemId the item
	 * @param count how many are wanted
	 * @param budget the most adena to spend
	 * @return how many were bought
	 */
	public static int buy(Player player, int itemId, int count, long budget)
	{
		if (count <= 0)
		{
			return 0;
		}
		final int price = basePrice(itemId);
		final long canPay = Math.min(budget, player.getAdena());
		final int n = (int) Math.min(count, canPay / price);
		if ((n <= 0) || !pay(player, (long) n * price))
		{
			return 0;
		}
		player.getInventory().addItem(ItemProcessType.BUY, itemId, n, player, null);
		return n;
	}
	
	/** Free minimal kit when the phantom cannot pay for it (it must never be stuck in town). */
	public static void floor(Player player, int potionId, int potions, int soe)
	{
		boolean granted = false;
		if (potions > 0)
		{
			final int have = count(player, potionId);
			if (have < potions)
			{
				final int missing = potions - have;
				if (buy(player, potionId, missing, Long.MAX_VALUE) < missing)
				{
					player.getInventory().addItem(ItemProcessType.REWARD, potionId, potions - count(player, potionId), player, null);
					granted = true;
				}
			}
		}
		if ((soe > 0) && (count(player, PhantomGear.SOE) < soe))
		{
			if (buy(player, PhantomGear.SOE, soe, Long.MAX_VALUE) < soe)
			{
				player.getInventory().addItem(ItemProcessType.REWARD, PhantomGear.SOE, soe - count(player, PhantomGear.SOE), player, null);
				granted = true;
			}
		}
		if (granted)
		{
			FLOOR_GRANTS.incrementAndGet();
		}
	}
	
	public static int count(Player player, int itemId)
	{
		final var item = player.getInventory().getItemByItemId(itemId);
		return item == null ? 0 : item.getCount();
	}
	
	public static String stats()
	{
		return "Economy: spent=" + shortPrice(ADENA_SPENT.get()) + " npcSales=" + shortPrice(ADENA_EARNED_NPC.get()) + " storeSales=" + shortPrice(ADENA_EARNED_STORES.get()) + " storeBuys=" + shortPrice(ADENA_SPENT_STORES.get()) + " floorGrants=" + FLOOR_GRANTS.get() + " gearDeferred=" + GEAR_DEFERRED.get();
	}
}
