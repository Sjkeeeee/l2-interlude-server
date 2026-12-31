/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.data.xml.EnchantItemData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.itemcontainer.PlayerWarehouse;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * Loot decisions, farm routine, budget and spot income prior from the validated Dot loot reference.
 * Everything moves real items and real adena only: NPC sales pay the NPC price, warehouse deposits pay the 30 adena fee,
 * enchanting consumes a real scroll and uses the server's enchant chances. Nothing is created.
 */
public final class PhantomLootRoutine
{
	private static final Logger LOGGER = Logger.getLogger(PhantomLootRoutine.class.getName());
	
	public static final AtomicLong SOLD_NPC = new AtomicLong();
	public static final AtomicLong KEPT = new AtomicLong();
	public static final AtomicLong DISCARDED = new AtomicLong();
	public static final AtomicLong STORED_LISTED = new AtomicLong();
	public static final AtomicLong WAREHOUSE_DEPOSITS = new AtomicLong();
	public static final AtomicLong WAREHOUSE_ADENA = new AtomicLong();
	public static final AtomicLong TOWN_BY_WEIGHT = new AtomicLong();
	public static final AtomicLong TOWN_BY_SUPPLY = new AtomicLong();
	public static final AtomicLong TOWN_BY_SLOTS = new AtomicLong();
	public static final AtomicLong STORE_GEAR_BUYS = new AtomicLong();
	public static final AtomicLong ENCHANTS = new AtomicLong();
	public static final AtomicLong ENCHANT_SCROLLS_BOUGHT = new AtomicLong();
	
	/** Dot routine: weight penalty (regen x0.5) starts at 50% load; inventory target below 80% of slots. */
	public static final int TOWN_WEIGHT_PERCENT = 50;
	public static final int DISCARD_WEIGHT_PERCENT = 80;
	public static final int SLOT_PERCENT = 80;
	public static final int WAREHOUSE_FEE = 30;
	public static final int SAFE_ENCHANT = 3;
	
	/** Normal (non-blessed) enchant scrolls by crystal grade index 1..4 = D, C, B, A: weapon, armor. */
	private static final int[] WEAPON_SCROLLS = { 0, 955, 951, 947, 729 };
	private static final int[] ARMOR_SCROLLS = { 0, 956, 952, 948, 730 };
	
	private static final Map<Integer, Long> SESSION_START = new ConcurrentHashMap<>();
	
	private PhantomLootRoutine()
	{
	}
	
	public static boolean enabled()
	{
		return PhantomConfig.LOOT_ROUTINE_ENABLED && PhantomLootKb.getInstance().isLoaded();
	}
	
	public static boolean decisionsEnabled()
	{
		return enabled() && PhantomConfig.LOOT_DECISIONS_ENABLED;
	}
	
	// ------------------------------------------------------------------ loot decisions
	
	public enum Action
	{
		SELL_NPC,
		STORE,
		KEEP,
		QUEST,
		DISCARD
	}
	
	private static boolean isDwarfCrafter(Player p)
	{
		return PhantomCraftShopManager.isCrafterClass(p.getPlayerClass());
	}
	
	private static boolean isSupply(int id)
	{
		for (int[] list : new int[][]
		{
			PhantomGear.SOULSHOTS,
			PhantomGear.BLESSED_SPIRITSHOTS,
			PhantomGear.ARROWS,
			PhantomGear.HP_POTIONS
		})
		{
			for (int x : list)
			{
				if (x == id)
				{
					return true;
				}
			}
		}
		return (id == PhantomGear.SOE) || (id == PhantomGear.ADENA);
	}
	
	/**
	 * What to do with one inventory stack on a town trip.
	 * @param pressure inventory slots or weight are high: store candidates that nobody bought are sold to the NPC instead of clogging the bag
	 */
	public static Action decide(Player p, Item item, boolean pressure)
	{
		if ((p == null) || (item == null) || item.isEquipped())
		{
			return Action.KEEP;
		}
		final int id = item.getId();
		if (isSupply(id) || item.isQuestItem())
		{
			return item.isQuestItem() ? Action.QUEST : Action.KEEP;
		}
		final PhantomLootKb.LootRule rule = PhantomLootKb.getInstance().rule(id);
		if (rule == null)
		{
			return item.isSellable() ? Action.SELL_NPC : Action.KEEP;
		}
		switch (rule.decision())
		{
			case QUEST_TURNIN:
				return Action.QUEST;
			case CURRENCY:
			case EVENT:
			case CLAN:
			case ADENA:
				return Action.KEEP;
			case HERB:
				return Action.KEEP; // auto-used on pickup
			case ENCHANT_SCROLL:
			case SPELLBOOK:
			case RECIPE:
				return pressure && !isDwarfCrafter(p) && item.isSellable() && (rule.decision() != PhantomLootKb.Decision.ENCHANT_SCROLL) ? Action.SELL_NPC : Action.STORE;
			case CRAFT_MATERIAL:
				if (PhantomCrafting.keepMaterial(p, id) || isDwarfCrafter(p))
				{
					return Action.KEEP;
				}
				return pressure && item.isSellable() ? Action.SELL_NPC : Action.STORE;
			case CONSUMABLE:
				return Action.KEEP;
			case GEAR:
			{
				// Spare gear: sell to the NPC unless it is worth more in a private store (reference price well above NPC price and store allowed).
				if (item.isShadowItem())
				{
					return Action.KEEP;
				}
				if (rule.storeOk() && item.isTradeable() && (item.getReferencePrice() >= 100_000) && !pressure)
				{
					return Action.STORE;
				}
				return item.isSellable() ? Action.SELL_NPC : Action.KEEP;
			}
			default:
			{
				if (rule.storeOk() && item.isTradeable() && (item.getReferencePrice() >= 10_000) && !pressure)
				{
					return Action.STORE;
				}
				if (item.isSellable())
				{
					return Action.SELL_NPC;
				}
				return canDiscard(item, rule) ? Action.DISCARD : Action.KEEP;
			}
		}
	}
	
	private static boolean canDiscard(Item item, PhantomLootKb.LootRule rule)
	{
		return item.isDestroyable() && !item.isQuestItem() && ((rule == null) || (!rule.questItem() && rule.destroyable()))
			&& (item.getReferencePrice() <= 0 || !item.isSellable());
	}
	
	public static boolean inventoryPressure(Player p)
	{
		return (weightPercent(p) >= DISCARD_WEIGHT_PERCENT) || (slotPercent(p) >= 90);
	}
	
	/**
	 * Town-trip loot sorting by the Dot decisions: sell NPC-sale loot, keep craft materials, recipes, books, quest turn-ins and
	 * enchant scrolls, keep store candidates for the private store, discard worthless junk when overloaded.
	 * @return stacks sold
	 */
	public static int sellDecided(Player p, boolean keepMaterials, Seller seller)
	{
		final boolean pressure = inventoryPressure(p);
		int sold = 0;
		for (Item item : new ArrayList<>(p.getInventory().getItems()))
		{
			if (item.isEquipped() || (item.getId() == PhantomGear.ADENA))
			{
				continue;
			}
			final Action a = decide(p, item, pressure);
			switch (a)
			{
				case SELL_NPC ->
				{
					if (keepMaterials && (PhantomEconomy.category(item.getId()) != PhantomEconomy.Category.OTHER))
					{
						KEPT.incrementAndGet();
						continue;
					}
					if (seller.sell(item))
					{
						sold++;
						SOLD_NPC.incrementAndGet();
					}
				}
				case DISCARD ->
				{
					if (weightPercent(p) >= DISCARD_WEIGHT_PERCENT)
					{
						p.getInventory().destroyItem(ItemProcessType.DESTROY, item, p, null);
						DISCARDED.incrementAndGet();
					}
				}
				default -> KEPT.incrementAndGet();
			}
		}
		return sold;
	}
	
	/** How the caller sells one stack to an NPC (legacy direct sale or the real merchant sale of the town route). */
	public interface Seller
	{
		boolean sell(Item item);
	}
	
	/** Store candidates (materials, recipes, spare valuable gear) that a sell store should list first. */
	public static boolean isStoreCandidate(Player p, Item item)
	{
		if (!decisionsEnabled())
		{
			return false;
		}
		final Action a = decide(p, item, false);
		return (a == Action.STORE) && item.isTradeable();
	}
	
	// ------------------------------------------------------------------ farm routine
	
	public static int weightPercent(Player p)
	{
		final int max = p.getMaxLoad();
		return max <= 0 ? 0 : (int) ((p.getCurrentLoad() * 100L) / max);
	}
	
	public static int slotPercent(Player p)
	{
		final int limit = p.getInventoryLimit();
		return limit <= 0 ? 0 : (p.getInventory().getNonQuestSize() * 100) / limit;
	}
	
	/**
	 * Reasons to go back to town while farming (Dot routine): weight at the 50% penalty threshold, inventory slots at 80%,
	 * shots/potions below the minimum kit. Never keeps the phantom in town: it only decides when to return.
	 */
	public static boolean shouldReturnToTown(Player p)
	{
		if ((p == null) || !enabled() || !PhantomConfig.LOOT_FARM_ROUTINE_ENABLED || p.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		if (weightPercent(p) >= PhantomConfig.LOOT_TOWN_WEIGHT_PERCENT)
		{
			TOWN_BY_WEIGHT.incrementAndGet();
			return true;
		}
		if (slotPercent(p) >= SLOT_PERCENT)
		{
			TOWN_BY_SLOTS.incrementAndGet();
			return true;
		}
		if (PhantomGearProgression.minKitEnabled() && (p.getLevel() >= 1) && suppliesBelowKit(p) && PhantomBuffEngine.canAffordSupplies(p))
		{
			TOWN_BY_SUPPLY.incrementAndGet();
			return true;
		}
		return false;
	}
	
	/** Shots or potions used up (below the minimum kit), not merely low. */
	static boolean suppliesBelowKit(Player p)
	{
		if (PhantomConfig.USE_SHOTS && (p.getActiveWeaponItem() != null))
		{
			final int shot = PhantomGearProgression.shotFor(p);
			if (PhantomEconomy.count(p, shot) <= 0)
			{
				return true;
			}
		}
		return PhantomSupplyManager.getInstance().supplyRatio(p) <= 0.0;
	}
	
	public static void noteFarmStart(Player p)
	{
		SESSION_START.putIfAbsent(p.getObjectId(), System.currentTimeMillis());
	}
	
	// ------------------------------------------------------------------ warehouse
	
	/** Warehouse keeper within interaction range. */
	public static Npc nearbyWarehouse(Player p)
	{
		for (Npc npc : World.getVisibleObjectsInRange(p, Npc.class, 250))
		{
			if ((npc != null) && npc.isWarehouse() && !npc.isDead())
			{
				return npc;
			}
		}
		return null;
	}
	
	/** Operating reserve: consumables for the next session plus the next gear grade savings is kept in the bag; adena above it goes to the warehouse. */
	public static long operatingReserve(Player p)
	{
		return PhantomGearProgression.consumableReserveAdena(p) + nextGradeSavings(p);
	}
	
	/**
	 * At the warehouse keeper: deposit keep-items (craft stock, recipes, books, quest turn-ins, store candidates) when the bag is under
	 * pressure, and surplus adena above the operating reserve. Pays the 30 adena fee per deposited stack. Real transfer only.
	 * @return deposited stacks
	 */
	public static int warehouseVisit(Player p)
	{
		if ((p == null) || !enabled() || !PhantomConfig.LOOT_WAREHOUSE_ENABLED || p.isInStoreMode())
		{
			return 0;
		}
		final Npc wh = nearbyWarehouse(p);
		if (wh == null)
		{
			return 0;
		}
		final PlayerWarehouse warehouse = p.getWarehouse();
		if (warehouse == null)
		{
			return 0;
		}
		int deposited = 0;
		final boolean pressure = (slotPercent(p) >= 60) || (weightPercent(p) >= 40);
		if (pressure)
		{
			for (Item item : new ArrayList<>(p.getInventory().getItems()))
			{
				if (item.isEquipped() || (item.getId() == PhantomGear.ADENA) || !item.isDepositable(true))
				{
					continue;
				}
				final Action a = decide(p, item, false);
				if ((a == Action.QUEST) && org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.isTurnInItem(item.getId()))
				{
					continue; // keep quest turn-ins in the bag for the quest NPC in the next suitable town
				}
				final boolean keep = (a == Action.STORE) || (a == Action.QUEST) || ((a == Action.KEEP) && !isSupply(item.getId())
					&& (PhantomLootKb.getInstance().rule(item.getId()) != null) && (PhantomLootKb.getInstance().rule(item.getId()).decision() != PhantomLootKb.Decision.HERB));
				if (!keep || (p.getAdena() < WAREHOUSE_FEE) || !warehouse.validateCapacity(1))
				{
					continue;
				}
				if (!p.reduceAdena(ItemProcessType.FEE, WAREHOUSE_FEE, wh, false))
				{
					break;
				}
				if (p.getInventory().transferItem(ItemProcessType.TRANSFER, item.getObjectId(), item.getCount(), warehouse, p, wh) != null)
				{
					deposited++;
					WAREHOUSE_DEPOSITS.incrementAndGet();
				}
			}
		}
		// Surplus adena above the operating reserve (and the next grade savings) goes to the warehouse.
		final long keepAdena = Math.max(operatingReserve(p), 0) + WAREHOUSE_FEE;
		final long surplus = p.getAdena() - keepAdena;
		if ((surplus >= Math.max(10_000, keepAdena)) && (p.getAdena() >= (surplus + WAREHOUSE_FEE)))
		{
			if (p.reduceAdena(ItemProcessType.FEE, WAREHOUSE_FEE, wh, false))
			{
				final Item moved = p.getInventory().transferItem(ItemProcessType.TRANSFER, p.getInventory().getAdenaInstance().getObjectId(), (int) Math.min(surplus, Integer.MAX_VALUE), warehouse, p, wh);
				if (moved != null)
				{
					WAREHOUSE_ADENA.addAndGet(surplus);
					deposited++;
				}
			}
		}
		return deposited;
	}
	
	// ------------------------------------------------------------------ budget
	
	public static String gradeOfLevel(int level)
	{
		return level < 20 ? "NG" : (level < 40 ? "D" : (level < 52 ? "C" : (level < 61 ? "B" : "A")));
	}
	
	public static String nextGrade(String grade)
	{
		return switch (grade)
		{
			case "NG" -> "D";
			case "D" -> "C";
			case "C" -> "B";
			case "B" -> "A";
			default -> null;
		};
	}
	
	public static int gradeStart(String grade)
	{
		return switch (grade)
		{
			case "D" -> 20;
			case "C" -> 40;
			case "B" -> 52;
			case "A" -> 61;
			default -> 76;
		};
	}
	
	/** Adena target of the next gear grade for this archetype (Dot budget, economy variant), from the sheet or the price chain. */
	public static long nextGradeTarget(Player p)
	{
		final String next = nextGrade(gradeOfLevel(p.getLevel()));
		if (next == null)
		{
			return 0;
		}
		final String arch = PhantomGearProgression.gearArchetype(p);
		for (PhantomLootKb.BudgetRow b : PhantomLootKb.getInstance().budget())
		{
			if (b.section().startsWith("Бюджет") && b.archetype().equals(arch) && b.grade().equals(next) && "economy".equals(b.variant()))
			{
				if (b.npcTotal() > 0)
				{
					return b.npcTotal();
				}
				long sum = 0;
				for (int id : b.itemIds())
				{
					sum += marketPrice(id);
				}
				return sum;
			}
		}
		final PhantomGearKb.GearSet set = PhantomGearKb.getInstance().gearSet(arch, gradeStart(next), false);
		if (set == null)
		{
			return 0;
		}
		long sum = 0;
		for (int id : set.allItems())
		{
			sum += marketPrice(id);
		}
		return sum;
	}
	
	/** Price chain for "?" prices: x1 price table (#248), else NPC price x fallback factor. */
	public static long marketPrice(int itemId)
	{
		final long npc = PhantomGearProgression.price(itemId);
		final long ref = PhantomEconomyKb.getInstance().referencePrice(itemId, npc);
		return ref > 0 ? ref : npc;
	}
	
	/**
	 * Savings toward the next grade: starts 5 levels before the next grade and grows linearly to the full target at the grade level.
	 * Only the part not yet covered is reserved, and never more than the wallet allows above the consumable reserve.
	 */
	public static long nextGradeSavings(Player p)
	{
		if ((p == null) || !enabled() || !PhantomConfig.LOOT_BUDGET_ENABLED)
		{
			return 0;
		}
		final String next = nextGrade(gradeOfLevel(p.getLevel()));
		if (next == null)
		{
			return 0;
		}
		final int start = gradeStart(next);
		final int level = p.getLevel();
		if (level < (start - 5))
		{
			return 0;
		}
		final long target = nextGradeTarget(p);
		if (target <= 0)
		{
			return 0;
		}
		final double progress = Math.min(1.0, (level - (start - 6)) / 6.0);
		return (long) (target * Math.max(0, progress));
	}
	
	/** Reserve the gear purchase must leave untouched: consumables plus savings for the next grade. */
	public static long gearReserve(Player p, long consumableReserve)
	{
		if (!enabled() || !PhantomConfig.LOOT_BUDGET_ENABLED)
		{
			return consumableReserve;
		}
		final long savings = nextGradeSavings(p);
		// Savings never block the consumables: they only hold back optional gear spending above the reserve.
		return consumableReserve + Math.min(savings, Math.max(0, p.getAdena() - consumableReserve) / 2);
	}
	
	/** Buy order from the Dot budget: armor first for tanks, healers and buffers; weapon first otherwise. */
	public static boolean armorFirst(Player p)
	{
		if (!enabled() || !PhantomConfig.LOOT_BUDGET_ENABLED)
		{
			return false;
		}
		final String arch = PhantomGearProgression.gearArchetype(p);
		final String grade = gradeOfLevel(p.getLevel());
		for (PhantomLootKb.BudgetRow b : PhantomLootKb.getInstance().budget())
		{
			if (b.section().startsWith("Бюджет") && b.archetype().equals(arch) && b.grade().equals(grade))
			{
				return "armor".equals(b.buyFirst());
			}
		}
		return false;
	}
	
	/**
	 * Buy one gear piece from a nearby phantom sell store when it is cheaper than the NPC price, paying real adena through the native store purchase.
	 * @return true if bought
	 */
	public static boolean buyGearFromStore(Player p, int itemId, long reserve)
	{
		if ((p == null) || !enabled() || !PhantomConfig.LOOT_BUDGET_ENABLED)
		{
			return false;
		}
		final long npcPrice = PhantomGearProgression.soldByNpc(itemId) ? PhantomGearProgression.price(itemId) : Long.MAX_VALUE;
		for (Player store : World.getVisibleObjectsInRange(p, Player.class, 1500))
		{
			if ((store == p) || !PhantomManager.isPhantom(store) || (store.getPrivateStoreType() != PrivateStoreType.SELL) || (store.getSellList() == null))
			{
				continue;
			}
			final TradeList list = store.getSellList();
			for (TradeItem ti : list.getItems())
			{
				if ((ti.getItem() == null) || (ti.getItem().getId() != itemId) || (ti.getPrice() <= 0) || (ti.getCount() < 1))
				{
					continue;
				}
				if ((ti.getPrice() >= npcPrice) || ((p.getAdena() - reserve) < ti.getPrice()))
				{
					continue;
				}
				if (p.calculateDistance2D(store) > 150)
				{
					continue; // trade range; the town route walks past stores, no teleporting to them
				}
				final Set<RequestTrade> req = new HashSet<>();
				req.add(new RequestTrade(ti.getObjectId(), 1, ti.getPrice()));
				if (list.privateStoreBuy(p, req) == 0)
				{
					STORE_GEAR_BUYS.incrementAndGet();
					return true;
				}
			}
		}
		return false;
	}
	
	// ------------------------------------------------------------------ enchant
	
	/**
	 * Safe enchant up to +3 of the worn weapon and armor with real scrolls (owned, or bought with own adena after the reserve),
	 * using the server's enchant scroll validity and chances. Attempts only when the chance is 100%.
	 */
	public static int safeEnchant(Player p)
	{
		if ((p == null) || !enabled() || !PhantomConfig.LOOT_ENCHANT_ENABLED || (p.getLevel() < 20))
		{
			return 0;
		}
		int done = 0;
		final long reserve = PhantomGearProgression.consumableReserveAdena(p) + nextGradeSavings(p);
		for (Item item : new ArrayList<>(p.getInventory().getItems()))
		{
			if (!item.isEquipped() || !item.isEnchantable() || item.isShadowItem() || (item.getEnchantLevel() >= SAFE_ENCHANT))
			{
				continue;
			}
			final boolean weapon = item.isWeapon();
			if (!weapon && !item.isArmor())
			{
				continue;
			}
			final int grade = item.getTemplate().getCrystalType().getLevel();
			if ((grade < 1) || (grade > 4))
			{
				continue; // NG and S are not enchanted by phantoms here
			}
			final int scrollId = weapon ? WEAPON_SCROLLS[grade] : ARMOR_SCROLLS[grade];
			int guard = 0;
			while ((item.getEnchantLevel() < SAFE_ENCHANT) && (guard++ < SAFE_ENCHANT))
			{
				if (!enchantOne(p, item, scrollId, true, reserve))
				{
					break;
				}
				done++;
			}
		}
		if (done > 0)
		{
			p.broadcastUserInfo();
		}
		return done;
	}

	private static int enchantScrollFor(Item item)
	{
		if ((item == null) || !item.isEquipped() || !item.isEnchantable() || item.isShadowItem() || (item.getEnchantLevel() >= SAFE_ENCHANT))
		{
			return 0;
		}
		final boolean weapon = item.isWeapon();
		if (!weapon && !item.isArmor())
		{
			return 0;
		}
		final int grade = item.getTemplate().getCrystalType().getLevel();
		if ((grade < 1) || (grade > 4))
		{
			return 0;
		}
		return weapon ? WEAPON_SCROLLS[grade] : ARMOR_SCROLLS[grade];
	}

	/** Enchant scrolls the worn gear needs and the bag does not have. */
	public static Set<Integer> neededEnchantScrolls(Player p)
	{
		final Set<Integer> out = new java.util.LinkedHashSet<>();
		if ((p == null) || !enabled() || !PhantomConfig.LOOT_ENCHANT_ENABLED || (p.getLevel() < 20))
		{
			return out;
		}
		for (Item item : p.getInventory().getItems())
		{
			final int id = enchantScrollFor(item);
			if ((id > 0) && (p.getInventory().getItemByItemId(id) == null))
			{
				out.add(id);
			}
		}
		return out;
	}

	/** Needed enchant scrolls an NPC sells that the phantom can pay for above the reserve. */
	public static List<Integer> plannedEnchantScrolls(Player p)
	{
		final List<Integer> out = new ArrayList<>();
		final Set<Integer> need = neededEnchantScrolls(p);
		if (need.isEmpty())
		{
			return out;
		}
		long left = p.getAdena() - (PhantomGearProgression.consumableReserveAdena(p) + nextGradeSavings(p));
		for (int id : need)
		{
			if (!PhantomNpcShops.soldByAnyNpc(id) || org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(id) || org.l2jmobius.gameserver.custom.stage.ServerStage.isShopLocked(id, false))
			{
				continue;
			}
			final long price = PhantomGearProgression.price(id);
			if ((price > 0) && (left >= price))
			{
				out.add(id);
				left -= price;
			}
		}
		return out;
	}

	private static boolean usableStore(Player p, Player store)
	{
		return (store != null) && (store != p) && PhantomManager.isPhantom(store) && !store.isDead() && store.isSpawned()
			&& (store.getInstanceId() == p.getInstanceId()) && (store.getPrivateStoreType() == PrivateStoreType.SELL)
			&& (store.getSellList() != null) && !store.getSellList().isPackaged();
	}

	private static boolean affordableStoreItem(TradeItem ti, int id, long available)
	{
		return (ti != null) && (ti.getItem() != null) && (ti.getItem().getId() == id) && (ti.getCount() >= 1)
			&& (ti.getPrice() > 0) && (ti.getPrice() <= available);
	}

	/**
	 * Most enchant scrolls are not sold by town NPCs (retail x1): find a phantom private store in this town selling a needed scroll
	 * that no planned NPC stop covers.
	 */
	public static Player enchantStore(Player p, Set<Integer> npcCovered)
	{
		final Set<Integer> need = neededEnchantScrolls(p);
		need.removeAll(npcCovered);
		if (need.isEmpty())
		{
			return null;
		}
		final long available = p.getAdena() - (PhantomGearProgression.consumableReserveAdena(p) + nextGradeSavings(p));
		if (available <= 0)
		{
			return null;
		}
		Player best = null;
		double bestD = Double.MAX_VALUE;
		for (Player store : World.getPlayers())
		{
			if (!usableStore(p, store) || !org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.sameTown(p.getX(), p.getY(), store.getX(), store.getY()))
			{
				continue;
			}
			final double d = p.calculateDistance2D(store);
			if (d >= bestD)
			{
				continue;
			}
			for (TradeItem ti : store.getSellList().getItems())
			{
				if ((ti.getItem() != null) && need.contains(ti.getItem().getId()) && affordableStoreItem(ti, ti.getItem().getId(), available)
					&& !org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(ti.getItem().getId()))
				{
					best = store;
					bestD = d;
					break;
				}
			}
		}
		return best;
	}

	/** Buy needed enchant scrolls from the private store the phantom walked to, then enchant safely. */
	public static int buyEnchantAtStore(Player p, int storeId)
	{
		if (p == null)
		{
			return 0;
		}
		final Player store = World.getPlayer(storeId);
		if (!usableStore(p, store) || (p.calculateDistance3D(store) > 250))
		{
			return 0;
		}
		int bought = 0;
		final long reserve = PhantomGearProgression.consumableReserveAdena(p) + nextGradeSavings(p);
		for (Item item : new ArrayList<>(p.getInventory().getItems()))
		{
			final int id = enchantScrollFor(item);
			if ((id == 0) || org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(id))
			{
				continue;
			}
			while (usableStore(p, store) && (item.getEnchantLevel() < SAFE_ENCHANT))
			{
				if (p.getInventory().getItemByItemId(id) == null)
				{
					TradeItem offer = null;
					for (TradeItem ti : store.getSellList().getItems())
					{
						if (affordableStoreItem(ti, id, p.getAdena() - reserve))
						{
							offer = ti;
							break;
						}
					}
					if (offer == null)
					{
						break;
					}
					final Set<RequestTrade> req = new HashSet<>();
					req.add(new RequestTrade(offer.getObjectId(), 1, offer.getPrice()));
					if (store.getSellList().privateStoreBuy(p, req) != 0)
					{
						break;
					}
					bought++;
					ENCHANT_SCROLLS_BOUGHT.incrementAndGet();
				}
				final int before = item.getEnchantLevel();
				enchantOne(p, item, id, false, reserve);
				if (item.getEnchantLevel() == before)
				{
					break;
				}
				if (!usableStore(p, store))
				{
					break;
				}
			}
		}
		if (bought > 0)
		{
			p.broadcastUserInfo();
		}
		return bought;
	}

	private static boolean enchantOne(Player p, Item item, int scrollId, boolean buy, long reserve)
	{
		Item scroll = p.getInventory().getItemByItemId(scrollId);
		if (scroll == null)
		{
			if (!buy || (PhantomGearProgression.buyFromNpc(p, scrollId, 1, reserve) <= 0))
			{
				return false;
			}
			ENCHANT_SCROLLS_BOUGHT.incrementAndGet();
			scroll = p.getInventory().getItemByItemId(scrollId);
			if (scroll == null)
			{
				return false;
			}
		}
		final EnchantScroll st = EnchantItemData.getInstance().getEnchantScroll(scroll);
		if ((st == null) || !st.isValid(item) || (st.getChance(p, item) < 100.0))
		{
			return false; // not safe: never risk the gear
		}
		if (p.getInventory().destroyItem(ItemProcessType.FEE, scroll.getObjectId(), 1, p, item) == null)
		{
			return false;
		}
		item.setEnchantLevel(item.getEnchantLevel() + 1);
		item.updateDatabase();
		ENCHANTS.incrementAndGet();
		return true;
	}

	// ------------------------------------------------------------------ spot income prior
	
	private static final Map<String, double[]> MEASURED = new ConcurrentHashMap<>(); // spot key -> {net per hour, samples}
	private static volatile boolean _measuredLoaded;
	public static final String MEASURED_PATH = "data/phantom/state/phantom_spot_income.csv";
	
	private static void loadMeasured()
	{
		if (_measuredLoaded)
		{
			return;
		}
		final Path measuredFile = measuredFile();
		synchronized (MEASURED)
		{
			if (_measuredLoaded)
			{
				return;
			}
			_measuredLoaded = true;
			try
			{
				final Path f = Paths.get(MEASURED_PATH);
				if (Files.exists(f))
				{
					for (String line : Files.readAllLines(f, StandardCharsets.UTF_8))
					{
						final String[] c = line.split(",");
						if (c.length >= 3)
						{
							try
							{
								MEASURED.put(c[0].trim(), new double[]
								{
									Double.parseDouble(c[1].trim()),
									Double.parseDouble(c[2].trim())
								});
							}
							catch (NumberFormatException e)
							{
								// skip bad line
							}
						}
					}
				}
			}
			catch (IOException e)
			{
				LOGGER.warning("Phantom loot routine: cannot read measured spot income: " + e);
			}
		}
	}
	
	/**
	 * Live measurement from the harness or learning: net adena per hour observed on a spot. Measured data overrides the Dot scenario prior.
	 * Appended to {@link #MEASURED_PATH} so later runs keep it.
	 */
	/** Measured income file: under ./data on the game server, under dist/game/data when run from the repository root. */
	static Path measuredFile()
	{
		final Path dist = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game");
		if (!Files.isDirectory(Paths.get("data/buylists")) && Files.isDirectory(dist.resolve("data")))
		{
			return dist.resolve(MEASURED_PATH);
		}
		return Paths.get(MEASURED_PATH);
	}
	
	public static void recordMeasuredIncome(String spotKey, double netPerHour)
	{
		if (spotKey == null)
		{
			return;
		}
		loadMeasured();
		MEASURED.compute(spotKey, (k, v) ->
		{
			if (v == null)
			{
				return new double[]
				{
					netPerHour,
					1
				};
			}
			final double n = v[1] + 1;
			return new double[]
			{
				v[0] + ((netPerHour - v[0]) / n),
				n
			};
		});
		try
		{
			final Path f = measuredFile();
			if (f.getParent() != null)
			{
				Files.createDirectories(f.getParent());
			}
			final double[] v = MEASURED.get(spotKey);
			Files.writeString(f, spotKey + "," + v[0] + "," + (int) v[1] + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE,
				StandardOpenOption.APPEND);
		}
		catch (IOException e)
		{
			// measurements stay in memory
		}
	}
	
	public static Double measuredIncome(String spotKey)
	{
		loadMeasured();
		final double[] v = MEASURED.get(spotKey);
		return (v == null) || (v[1] < 1) ? null : v[0];
	}
	
	/**
	 * Spot score adjustment from the income tab: net profit per hour (after consumable cost) relative to the income, bounded to +-0.3.
	 * Measured income for the spot key overrides the scenario prior. 0 when disabled or unknown.
	 */
	public static double spotIncomeAdjustment(Player p, PhantomSpots.Spot spot)
	{
		if ((p == null) || (spot == null) || !enabled() || !PhantomConfig.LOOT_SPOT_INCOME_ENABLED)
		{
			return 0;
		}
		final Double measured = measuredIncome(spot.key());
		final boolean party = p.getParty() != null;
		double net;
		double scale;
		if (measured != null)
		{
			net = measured;
			scale = Math.max(1000, Math.abs(measured));
		}
		else
		{
			final PhantomLootKb.IncomeSpot s = PhantomLootKb.getInstance().incomeFor(spot.nameRu(), p.getLevel(), spot.anchor().getX(), spot.anchor().getY());
			if (s == null)
			{
				return 0;
			}
			final boolean spoil = isDwarfCrafter(p) || (p.getPlayerClass().getId() == 54) || (p.getPlayerClass().getId() == 55) || (p.getPlayerClass().getId() == 117);
			net = party ? (spoil ? s.partyNetSpoilH() : s.partyNetH()) : (spoil ? s.soloNetSpoilH() : s.soloNetH());
			scale = Math.max(1000, party ? s.partyCostH() : s.soloCostH());
		}
		return Math.max(-0.3, Math.min(0.3, (net / scale) * 0.3));
	}
	
	public static String stats()
	{
		return "lootRoutine[soldNpc=" + SOLD_NPC.get() + " kept=" + KEPT.get() + " discarded=" + DISCARDED.get() + " storeListed=" + STORED_LISTED.get()
			+ " whDeposits=" + WAREHOUSE_DEPOSITS.get() + " whAdena=" + WAREHOUSE_ADENA.get() + " townWeight=" + TOWN_BY_WEIGHT.get()
			+ " townSupply=" + TOWN_BY_SUPPLY.get() + " townSlots=" + TOWN_BY_SLOTS.get() + " storeGearBuys=" + STORE_GEAR_BUYS.get()
			+ " enchants=" + ENCHANTS.get() + " enchantScrollsBought=" + ENCHANT_SCROLLS_BOUGHT.get() + "]";
	}
}
