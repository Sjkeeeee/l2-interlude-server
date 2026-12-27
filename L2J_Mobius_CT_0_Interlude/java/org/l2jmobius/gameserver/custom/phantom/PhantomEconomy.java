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
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;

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
	public static final AtomicLong ADENA_EARNED_FARM = new AtomicLong();
	public static final AtomicLong FARM_EXPERIENCE_RECEIVED = new AtomicLong();
	public static final AtomicLong RECEIVED_LOOT_REFERENCE_VALUE = new AtomicLong();
	public static final AtomicLong SUPPLIES_USED_COST = new AtomicLong();
	public static final AtomicLong ESCAPE_SCROLLS_USED_COST = new AtomicLong();
	public static final AtomicLong UNKNOWN_SUPPLIES_USED = new AtomicLong();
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
		return round(((long) basePrice(itemId) * Rnd.get(range[0], range[1])) / 100);
	}
	
	/** @return a buy-store price (what a phantom pays players for a material). */
	public static int buyPrice(int itemId)
	{
		final int[] range = PhantomConfig.SHOP_BUY_PRICE_MATERIAL;
		return round(((long) basePrice(itemId) * Rnd.get(range[0], range[1])) / 100);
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
		if (amount == 0)
		{
			return true;
		}
		if ((amount < 0) || (amount > Integer.MAX_VALUE) || !player.reduceAdena(ItemProcessType.BUY, (int) amount, null, false))
		{
			return false;
		}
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
		if ((count <= 0) || (ItemData.getInstance().getTemplate(itemId) == null))
		{
			return 0;
		}
		final int price = basePrice(itemId);
		final long canPay = Math.min(budget, player.getAdena());
		final int n = (int) Math.min(count, canPay / price);
		final int before = count(player, itemId);
		if ((n <= 0) || ItemContainer.isStackOverflow(itemId, before, n) || !pay(player, (long) n * price))
		{
			return 0;
		}
		final Item delivered = player.getInventory().addItem(ItemProcessType.BUY, itemId, n, player, null);
		if (delivered == null)
		{
			final int refunded = n * price;
			player.addAdena(ItemProcessType.REFUND, refunded, null, false);
			ADENA_SPENT.addAndGet(-refunded);
			return 0;
		}
		recordSupplyAcquired(player, itemId, delivered.getObjectId(), before, n, price);
		return n;
	}

	/** Store receipts call this only after confirmation from JDBC. */
	public static void recordSupplyAcquired(Player player, int itemId, int stackId, int before, int count, int price)
	{
		if (!PhantomGear.isFarmSupply(itemId) || (stackId <= 0) || (before < 0) || (count <= 0) || (price < 0) || (count > (Integer.MAX_VALUE - before)))
		{
			return;
		}
		final PlayerVariables variables = player.getVariables();
		synchronized (variables)
		{
			final Item item = player.getInventory().getItemByObjectId(stackId);
			if ((item == null) || (item.getId() != itemId) || (item.getCount() != (before + count)))
			{
				return;
			}
			final String key = supplyKey(itemId);
			final PhantomSupplyStock stock = PhantomSupplyStock.restore(variables.getString(key, ""), stackId, before);
			stock.add(count, price);
			variables.set(key, stock.snapshot());
		}
	}

	/** Native consumption and transfer share the same FIFO, but only consumption charges farming. */
	static PhantomSupplyStock.Cost takeSupply(Player player, Item item, int remaining, int count)
	{
		if ((remaining < 0) || (count > (Integer.MAX_VALUE - remaining)))
		{
			return new PhantomSupplyStock.Cost(0L, count);
		}
		final PlayerVariables variables = player.getVariables();
		final String key = supplyKey(item.getId());
		synchronized (variables)
		{
			final String saved = variables.getString(key, "");
			if (saved.isEmpty())
			{
				return new PhantomSupplyStock.Cost(0L, count);
			}
			final PhantomSupplyStock stock = PhantomSupplyStock.restore(saved, item.getObjectId(), remaining + count);
			final PhantomSupplyStock.Cost used = stock.remove(count);
			final String snapshot = stock.snapshot();
			if (snapshot.isEmpty())
			{
				variables.remove(key);
			}
			else
			{
				variables.set(key, snapshot);
			}
			return used;
		}
	}

	private static String supplyKey(int itemId)
	{
		return "phantom.supplyCost." + itemId;
	}

	static void creditNpcSale(Player player, int amount)
	{
		final int before = player.getAdena();
		player.addAdena(ItemProcessType.SELL, amount, null, false);
		ADENA_EARNED_NPC.addAndGet(Math.max(0, player.getAdena() - before));
	}

	private static boolean grantSupply(Player player, int itemId, int count)
	{
		if (count <= 0)
		{
			return false;
		}
		final int before = count(player, itemId);
		final Item received = player.getInventory().addItem(ItemProcessType.REWARD, itemId, count, player, null);
		if (received == null)
		{
			return false;
		}
		recordSupplyAcquired(player, itemId, received.getObjectId(), before, count, 0);
		return true;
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
				granted = grantSupply(player, potionId, potions - count(player, potionId));
				}
			}
		}
		if ((soe > 0) && (count(player, PhantomGear.SOE) < soe))
		{
			if (buy(player, PhantomGear.SOE, soe, Long.MAX_VALUE) < soe)
			{
				granted |= grantSupply(player, PhantomGear.SOE, soe - count(player, PhantomGear.SOE));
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
		return "Economy: spent=" + ADENA_SPENT.get() + " npcSales=" + ADENA_EARNED_NPC.get() + " storeSales=" + ADENA_EARNED_STORES.get()
			+ " storeBuys=" + ADENA_SPENT_STORES.get() + " farmAdena=" + ADENA_EARNED_FARM.get() + " farmXp=" + FARM_EXPERIENCE_RECEIVED.get()
			+ " receivedLootReferenceValue=" + RECEIVED_LOOT_REFERENCE_VALUE.get()
			+ " supplyCostUsed=" + SUPPLIES_USED_COST.get() + " escapeScrollCostUsed=" + ESCAPE_SCROLLS_USED_COST.get() + " unknownSupplyUnitsUsed=" + UNKNOWN_SUPPLIES_USED.get()
			+ " floorGrants=" + FLOOR_GRANTS.get() + " gearDeferred=" + GEAR_DEFERRED.get();
	}
}
