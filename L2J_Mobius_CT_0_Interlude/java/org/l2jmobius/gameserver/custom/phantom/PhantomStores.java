/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.PrivateStoreMsgBuy;
import org.l2jmobius.gameserver.network.serverpackets.PrivateStoreMsgSell;

/**
 * Private stores of phantoms in towns: real Interlude sell / buy stores that live players can use with the normal client windows.<br>
 * Sell stores offer the keeper's materials and gear from its loot, plus stock bought with its own adena (consumables at the NPC price, gear "found
 * cheap"), priced from the knowledge base items table with the category margins of Phantom.ini. Buy stores ask for materials below the NPC price
 * and are backed by the keeper's adena. What a buy store collects is sold later in a sell store.
 */
public final class PhantomStores
{
	/** objectId -> town key of open stores. */
	private static final Map<Integer, String> OPEN = new ConcurrentHashMap<>();
	private static volatile List<Integer> _materials;
	private static final Map<Integer, List<Integer>> GEAR_BY_GRADE = new ConcurrentHashMap<>();
	
	public static final AtomicLong OPENED_SELL = new AtomicLong();
	public static final AtomicLong OPENED_BUY = new AtomicLong();
	
	private PhantomStores()
	{
	}
	
	public static int openCount()
	{
		return OPEN.size();
	}
	
	public static boolean isOpen(Player player)
	{
		return OPEN.containsKey(player.getObjectId());
	}
	
	private static int countIn(String town)
	{
		int n = 0;
		for (String t : OPEN.values())
		{
			if (t.equals(town))
			{
				n++;
			}
		}
		return n;
	}
	
	/**
	 * Open a store where the phantom stands (it must be in town, out of no-store zones and not next to another store).
	 * @param brain the phantom
	 * @return true if a store was opened
	 */
	public static boolean open(PhantomBrain brain)
	{
		final Player p = brain.getPlayer();
		if (!PhantomConfig.SHOP_ENABLED || p.isInStoreMode() || p.isInCombat() || p.isInsideZone(ZoneId.NO_STORE) || (countIn(brain.getHomeTown()) >= PhantomConfig.SHOP_MAX_PER_TOWN))
		{
			return false;
		}
		// Dot trader rules: stores mainly in the trade towns (Giran, Dion, Gludio, Gludin); elsewhere at StoreOtherTownPercent.
		if (!PhantomEconomyKb.storeTownRoll(brain.getHomeTown(), Rnd.get(100)))
		{
			return false;
		}
		for (Player other : World.getVisibleObjectsInRange(p, Player.class, 120))
		{
			if (other.isInStoreMode())
			{
				return false;
			}
		}
		p.getAI().setIntentionIdle();
		final boolean canCraft = PhantomCraftShopManager.isCrafterClass(p.getPlayerClass()) && (p.getLevel() >= 20);
		final boolean canBuy = p.getAdena() > 20_000;
		if (PhantomConfig.DYNAMIC_ECONOMY_ENABLED)
		{
			final PrivateStoreType rec = PhantomMarketPricing.getInstance().recommendStoreType(brain.getHomeTown(), canCraft, canBuy, brain.getPersona());
			if ((rec == PrivateStoreType.MANUFACTURE) && PhantomCraftShopManager.getInstance().openCraftShop(brain))
			{
				OPEN.put(p.getObjectId(), brain.getHomeTown());
				return true;
			}
			final boolean ok = (rec == PrivateStoreType.BUY) ? openBuy(p) : openSell(p);
			if (ok)
			{
				OPEN.put(p.getObjectId(), brain.getHomeTown());
			}
			return ok;
		}
		final boolean buy = (Rnd.get(100) < PhantomConfig.SHOP_BUY_STORE_PERCENT) && canBuy;
		final boolean ok = buy ? openBuy(p) : openSell(p);
		if (ok)
		{
			OPEN.put(p.getObjectId(), brain.getHomeTown());
		}
		return ok;
	}
	
	private static boolean openSell(Player p)
	{
		final TradeList list = p.getSellList();
		list.clear();
		list.setPackaged(false);
		final List<Item> goods = new ArrayList<>();
		// 1) Own materials and spare gear.
		for (Item item : p.getInventory().getItems())
		{
			if (!item.isEquipped() && item.isTradeable() && !item.isQuestItem() && (item.getId() != PhantomGear.ADENA) && !PhantomGear.keepEndgameCurrency(item.getId()) && !org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(item.getId()))
			{
				final PhantomEconomy.Category c = PhantomEconomy.category(item.getId());
				if ((c == PhantomEconomy.Category.MATERIAL) || (c == PhantomEconomy.Category.GEAR) || PhantomLootRoutine.isStoreCandidate(p, item))
				{
					goods.add(item);
				}
			}
		}
		Collections.shuffle(goods);
		if (PhantomConfig.CRAFT_ECONOMY_ENABLED && PhantomConfig.TRADER_BEHAVIOR_ENABLED)
		{
			// Trader rule "Материалы": list the materials in demand first.
			final java.util.Set<Integer> demand = PhantomEconomyKb.getInstance().demandedMaterials();
			goods.sort((a, b) -> Boolean.compare(demand.contains(b.getId()), demand.contains(a.getId())));
		}
		int slots = Math.min(p.getPrivateSellStoreLimit(), 5);
		for (Item item : goods)
		{
			if (slots <= 0)
			{
				break;
			}
			final PhantomPsychologyEngine.PsychologyState psych = PhantomConfig.PSYCHOLOGY_ENABLED ? PhantomPsychologyEngine.getInstance().get(p.getObjectId()) : null;
			if (list.addItem(item.getObjectId(), item.getCount(), (PhantomConfig.DYNAMIC_ECONOMY_ENABLED ? PhantomMarketPricing.getInstance().computeSellPrice(item.getId(), PhantomEconomy.basePrice(item.getId()), PhantomPersona.of(p), psych) : PhantomEconomy.sellPrice(item.getId()))) != null)
			{
				slots--;
			}
		}
		// 2) Stock bought with the keeper's adena.
		long budget = (p.getAdena() * PhantomConfig.SHOP_STOCK_BUDGET_PERCENT) / 100;
		final int grade = Math.max(PhantomGear.gradeIndex(p), Math.min(5, p.getLevel() / 20));
		if ((slots > 0) && (budget > 0))
		{
			final int shot = Rnd.nextBoolean() ? PhantomGear.SOULSHOTS[grade] : PhantomGear.BLESSED_SPIRITSHOTS[grade];
			budget -= stock(p, list, shot, Rnd.get(300, 2000), budget);
			slots--;
		}
		if ((slots > 0) && (budget > 0) && Rnd.nextBoolean())
		{
			final int potion = PhantomGear.HP_POTIONS[Math.min(PhantomGear.HP_POTIONS.length - 1, grade / 2)];
			budget -= stock(p, list, potion, Rnd.get(30, 200), budget);
			slots--;
		}
		if ((slots > 0) && (budget > 0) && !PhantomConfig.STRICT_X1_ECONOMY)
		{
			final List<Integer> gear = gearOfGrade(Math.max(1, grade));
			for (int i = 0; (i < 4) && !gear.isEmpty(); i++)
			{
				final int id = gear.get(Rnd.get(gear.size()));
				if (org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(id))
				{
					continue;
				}
				final long cost = ((long) PhantomEconomy.basePrice(id) * PhantomConfig.SHOP_GEAR_STOCK_COST_PERCENT) / 100;
				if ((cost <= budget) && PhantomEconomy.pay(p, cost))
				{
					final Item item = p.getInventory().addItem(ItemProcessType.BUY, id, 1, p, null);
					if ((item != null) && (list.addItem(item.getObjectId(), 1, PhantomEconomy.sellPrice(id)) != null))
					{
						break;
					}
				}
			}
		}
		if (list.getItemCount() == 0)
		{
			return false;
		}
		final PhantomBrain sellBrain = PhantomManager.getInstance().getBrain(p);
		PhantomSpatialChoreography.getInstance().prepareShopPlacement(p, sellBrain != null ? PhantomConfig.TOWNS.get(sellBrain.getHomeTown()) : null);
		list.setTitle(title("store_sell", list.getItems()));
		p.sitDown();
		p.setPrivateStoreType(PrivateStoreType.SELL);
		p.broadcastUserInfo();
		p.broadcastPacket(new PrivateStoreMsgSell(p));
		OPENED_SELL.incrementAndGet();
		return true;
	}
	
	/** Buy count items at the NPC price and list them; returns the adena spent. */
	private static long stock(Player p, TradeList list, int itemId, int count, long budget)
	{
		if (org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(itemId))
		{
			return 0;
		}
		final int bought = PhantomEconomy.buy(p, itemId, count, budget);
		if (bought <= 0)
		{
			return 0;
		}
		final Item item = p.getInventory().getItemByItemId(itemId);
		if (item != null)
		{
			list.addItem(item.getObjectId(), Math.min(bought, item.getCount()), PhantomConfig.DYNAMIC_ECONOMY_ENABLED ? PhantomMarketPricing.getInstance().computeSellPrice(itemId, PhantomEconomy.basePrice(itemId), PhantomPersona.of(p)) : PhantomEconomy.sellPrice(itemId));
		}
		return (long) bought * PhantomEconomy.basePrice(itemId);
	}
	
	private static boolean openBuy(Player p)
	{
		final TradeList list = p.getBuyList();
		list.clear();
		final List<Integer> mats = materials();
		if (mats.isEmpty())
		{
			return false;
		}
		long budget = p.getAdena() / 2;
		final int kinds = Rnd.get(2, 4);
		for (int i = 0; (i < kinds) && (budget > 0); i++)
		{
			final int id = mats.get(Rnd.get(mats.size()));
			if (org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(id))
			{
				continue;
			}
			final int price = PhantomEconomy.buyPrice(id);
			final int count = (int) Math.min(Rnd.get(20, 200), budget / price);
			if (count > 0)
			{
				list.addItemByItemId(id, count, price);
				budget -= (long) count * price;
			}
		}
		if (list.getItemCount() == 0)
		{
			return false;
		}
		final PhantomBrain buyBrain = PhantomManager.getInstance().getBrain(p);
		PhantomSpatialChoreography.getInstance().prepareShopPlacement(p, buyBrain != null ? PhantomConfig.TOWNS.get(buyBrain.getHomeTown()) : null);
		list.setTitle(title("store_buy", list.getItems()));
		p.sitDown();
		p.setPrivateStoreType(PrivateStoreType.BUY);
		p.broadcastUserInfo();
		p.broadcastPacket(new PrivateStoreMsgBuy(p));
		OPENED_BUY.incrementAndGet();
		return true;
	}
	
	public static void close(Player p)
	{
		OPEN.remove(p.getObjectId());
		PhantomCraftShopManager.getInstance().onStoreClosed(p);
		if (p.getPrivateStoreType() == PrivateStoreType.NONE)
		{
			return;
		}
		// Phase 11: Record unsold sell-store items so market margin learning lowers overpriced margins.
		if (PhantomConfig.LEARNING_ENABLED && (p.getPrivateStoreType() == PrivateStoreType.SELL))
		{
			for (TradeItem unsold : p.getSellList().getItems())
			{
				if (unsold.getItem() != null)
				{
					PhantomLearningEngine.getInstance().recordStoreOutcome(unsold.getItem().getId(), false);
				}
			}
		}
		p.setPrivateStoreType(PrivateStoreType.NONE);
		p.getSellList().clear();
		p.getBuyList().clear();
		p.standUp();
		p.broadcastUserInfo();
	}
	
	/** Materials players can farm (KB base / resource kinds with a price). */
	private static List<Integer> materials()
	{
		List<Integer> list = _materials;
		if (list == null)
		{
			list = new ArrayList<>();
			for (PhantomEconomy.KbItem kb : PhantomEconomy.items())
			{
				if (("base".equals(kb.kind()) || "resource".equals(kb.kind())) && (kb.shopPrice() > 0) && (ItemData.getInstance().getTemplate(kb.id()) != null))
				{
					list.add(kb.id());
				}
			}
			_materials = list;
		}
		return list;
	}
	
	/** KB weapons and armor of a crystal grade with an NPC price. */
	private static List<Integer> gearOfGrade(int grade)
	{
		return GEAR_BY_GRADE.computeIfAbsent(grade, g ->
		{
			final List<Integer> list = new ArrayList<>();
			for (PhantomEconomy.KbItem kb : PhantomEconomy.items())
			{
				if ((kb.shopPrice() <= 0) || (PhantomEconomy.category(kb.id()) != PhantomEconomy.Category.GEAR))
				{
					continue;
				}
				final ItemTemplate t = ItemData.getInstance().getTemplate(kb.id());
				if ((t != null) && t.isTradeable() && (PhantomGear.gradeOf(t.getCrystalType()) == g))
				{
					list.add(kb.id());
				}
			}
			return list;
		});
	}
	
	/** Store message, at most 29 characters (client limit). */
	private static String title(String section, java.util.Collection<TradeItem> items)
	{
		final List<String> names = new ArrayList<>();
		for (TradeItem ti : items)
		{
			names.add(shortName(ti.getItem().getId()));
		}
		String line = PhantomChat.line(section, "", Map.of("items", String.join(", ", names)));
		if (line == null)
		{
			line = (section.equals("store_buy") ? "B> " : "S> ") + String.join(", ", names);
		}
		return line.length() > 29 ? line.substring(0, 29) : line;
	}
	
	private static String shortName(int itemId)
	{
		String n = PhantomEconomy.name(itemId, false);
		n = n.replace("No Grade", "NG").replace("Soulshot: ", "SS ").replace("Blessed Spiritshot: ", "BSPS ").replace("Spiritshot: ", "SPS ").replace("-Grade", "").replace(" Grade", "");
		return n;
	}
	
	/** @return "WTS Stem 180, SS D 22" style text of what the store offers, or null. */
	public static String advert(Player p)
	{
		final boolean buy = p.getPrivateStoreType() == PrivateStoreType.BUY;
		final TradeList list = buy ? p.getBuyList() : p.getSellList();
		if ((list == null) || (list.getItemCount() == 0))
		{
			return null;
		}
		final List<String> parts = new ArrayList<>();
		for (TradeItem ti : list.getItems())
		{
			if (org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(ti.getItem().getId()))
			{
				continue; // never advertise what the stage does not allow
			}
			parts.add(shortName(ti.getItem().getId()) + " " + PhantomEconomy.shortPrice(ti.getPrice()));
			if (parts.size() >= 3)
			{
				break;
			}
		}
		if (parts.isEmpty())
		{
			return null;
		}
		final String items = String.join(", ", parts);
		final String line = PhantomChat.line(buy ? "store_buy" : "store_sell", PhantomChat.persona(p), Map.of("items", items));
		return line != null ? line : (buy ? "WTB " : "WTS ") + items;
	}
	
	/**
	 * Store advert: sometimes a Dot trade-chat ad that matches the store (through the persona chat cooldowns, anti-repeat and
	 * style filter), otherwise the default advert of what the store really offers.
	 */
	public static String advertWithTradeAd(Player p)
	{
		final String base = advert(p);
		if ((base == null) || !PhantomConfig.CRAFT_ECONOMY_ENABLED || !PhantomConfig.TRADER_BEHAVIOR_ENABLED)
		{
			return base;
		}
		try
		{
			final PrivateStoreType type = p.getPrivateStoreType();
			final PhantomEconomyKb.AdKind kind = (type == PrivateStoreType.BUY) ? PhantomEconomyKb.AdKind.BUY : (type == PrivateStoreType.MANUFACTURE) ? PhantomEconomyKb.AdKind.CRAFT : PhantomEconomyKb.AdKind.SELL;
			final java.util.Set<String> grades = new java.util.HashSet<>();
			final TradeList list = (type == PrivateStoreType.BUY) ? p.getBuyList() : p.getSellList();
			if (list != null)
			{
				for (TradeItem ti : list.getItems())
				{
					grades.add(ti.getItem().getCrystalType().name());
				}
			}
			if (type == PrivateStoreType.MANUFACTURE)
			{
				for (int recipeId : p.getManufactureItems().keySet())
				{
					final var rec = org.l2jmobius.gameserver.data.xml.RecipeData.getInstance().getRecipeList(recipeId);
					final var t = (rec == null) ? null : org.l2jmobius.gameserver.data.xml.ItemData.getInstance().getTemplate(rec.getItemId());
					if (t != null)
					{
						grades.add(t.getCrystalType().name());
					}
				}
			}
			final String arch = org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().archetypeOf(p);
			final String ad = org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().tradeAd(p.getObjectId(), arch, kind, grades, System.currentTimeMillis(), new java.util.Random(Rnd.nextInt()));
			return (ad != null) ? ad : base;
		}
		catch (Exception e)
		{
			return base;
		}
	}
	
	/** A random phantom with an open store, or null. */
	public static Player randomOpen()
	{
		final List<Integer> ids = new ArrayList<>(OPEN.keySet());
		while (!ids.isEmpty())
		{
			final Player p = World.getPlayer(ids.remove(Rnd.get(ids.size())));
			if ((p != null) && p.isInStoreMode())
			{
				return p;
			}
		}
		return null;
	}
	
	/** Price facts for chat: what this phantom's store offers. */
	public static String priceFacts(Player p)
	{
		if (!p.isInStoreMode())
		{
			return null;
		}
		final String a = advert(p);
		return a == null ? null : a.replaceFirst("^(WTS|WTB|S>|B>|Продам|Куплю)\\s*", "");
	}
	
	public static String stats()
	{
		return "Stores: open=" + OPEN.size() + " openedSell=" + OPENED_SELL.get() + " openedBuy=" + OPENED_BUY.get();
	}
}
