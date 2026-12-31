/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.Recipe;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.actor.holders.npc.DropHolder;
import org.l2jmobius.gameserver.data.holders.RecipeHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.managers.RecipeManager;
import org.l2jmobius.gameserver.mechanics.buylist.BuyListHolder;
import org.l2jmobius.gameserver.mechanics.buylist.Product;
import org.l2jmobius.gameserver.mechanics.skill.CommonSkill;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * Dwarven crafting for phantoms, driven by the validated Dot recipe list.<br>
 * Recipes are learned only by real means: a recipe item already in the inventory is used (native recipe handler), or a recipe sold by a
 * merchant recipe shop is bought with the phantom's own adena and then used. Materials come from the phantom's own loot and spoil, from
 * merchant shops that sell them, or from nearby phantom sell stores. Crafting goes through {@link RecipeManager#requestMakeItem}, so MP cost,
 * success rate, ingredient consumption and server-stage locks are the native ones. Nothing is granted for free.
 * <p>
 * Priority: class-quest craft steps (Q216 cond 6: 7 Journeyman Rings; Q221 cond 8: Key of the Titan), then shots for the phantom and its
 * party, then shots and materials to sell.
 */
public final class PhantomCrafting
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCrafting.class.getName());
	
	public static final int RECIPE_JOURNEYMAN_RING = 315;
	public static final int RECIPE_TITAN_KEY = 314;
	public static final int JOURNEYMAN_RING = 3139;
	public static final int KEY_OF_TITAN = 3030;
	public static final int CRYSTALLIZE = CommonSkill.CRYSTALLIZE.getId();
	
	/** Soulshot / blessed spiritshot recipe ids by grade index (D=1, C=2, B=3). */
	private static final int[] SOULSHOT_RECIPES = { 0, 20, 21, 22 };
	private static final int[] BLESSED_SPIRITSHOT_RECIPES = { 0, 323, 324, 325 };
	private static final int[] CRYSTALS = { 1458, 1459, 1460 };
	
	public static final AtomicLong RECIPES_LEARNED_FROM_ITEM = new AtomicLong();
	public static final AtomicLong RECIPES_BOUGHT = new AtomicLong();
	public static final AtomicLong CRAFT_ATTEMPTS = new AtomicLong();
	public static final AtomicLong CRAFT_SUCCESS = new AtomicLong();
	public static final AtomicLong QUEST_CRAFTS = new AtomicLong();
	public static final AtomicLong MATERIALS_BOUGHT_NPC = new AtomicLong();
	public static final AtomicLong MATERIALS_BOUGHT_STORES = new AtomicLong();
	public static final AtomicLong CRYSTALLIZED = new AtomicLong();
	
	/** Materials a crafter still needs; kept when selling loot. objectId -> item ids. */
	private static final Map<Integer, Set<Integer>> NEEDED = new ConcurrentHashMap<>();
	
	private static volatile Map<Integer, List<int[]>> _dropSources;
	private static volatile Map<Integer, List<int[]>> _spoilSources;
	private static volatile Map<Integer, long[]> _npcShop; // item -> {price, npcId}
	
	private PhantomCrafting()
	{
	}
	
	public static boolean enabled()
	{
		return PhantomConfig.ENABLED && PhantomConfig.CRAFT_ECONOMY_ENABLED && PhantomConfig.DWARVEN_CRAFTING_ENABLED;
	}
	
	// ------------------------------------------------------------------
	// Eligibility (pure rules, unit-tested)
	// ------------------------------------------------------------------
	
	/** A dwarf with the Create Item skill. */
	public static boolean isCrafter(Race race, boolean hasDwarvenCraft)
	{
		return (race == Race.DWARF) && hasDwarvenCraft;
	}
	
	public static boolean isCrafter(Player p)
	{
		return (p != null) && isCrafter(p.getRace(), p.hasDwarvenCraft());
	}
	
	/**
	 * Can this crafter craft the recipe now?
	 * @param dwarven recipe is dwarven
	 * @param craftLevel recipe level
	 * @param skillLevel the phantom's Create Item level
	 * @param known recipe is in the recipe book
	 * @param ownsRecipeItem recipe item is in the inventory (can be learned)
	 * @param soldInShop recipe is sold by a merchant recipe shop
	 */
	public static boolean eligible(boolean dwarven, int craftLevel, int skillLevel, boolean known, boolean ownsRecipeItem, boolean soldInShop)
	{
		return dwarven && (skillLevel >= 1) && (craftLevel <= skillLevel) && (known || ownsRecipeItem || soldInShop);
	}
	
	public enum Goal
	{
		QUEST,
		SHOTS_SELF,
		SHOTS_PARTY,
		SELL
	}
	
	public record Plan(Goal goal, int recipeId, int productId, int wanted)
	{
	}
	
	/**
	 * Quest craft requirement for the current class quest step, or null.
	 * @return {recipeId, productId, wanted count}
	 */
	public static int[] questCraft(int questId, int cond)
	{
		if ((questId == 216) && (cond == 6))
		{
			return new int[] { RECIPE_JOURNEYMAN_RING, JOURNEYMAN_RING, 7 };
		}
		if ((questId == 221) && (cond == 8))
		{
			return new int[] { RECIPE_TITAN_KEY, KEY_OF_TITAN, 1 };
		}
		return null;
	}
	
	/**
	 * Picks what to craft, in priority order: quest item, own shots, party shots, shots to sell.
	 * @param quest quest requirement or null
	 * @param questHave product count already owned for the quest
	 * @param grade grade index of the phantom (1 = D, 2 = C, 3 = B)
	 * @param mystic uses blessed spiritshots
	 * @param ownShots shots of that grade the phantom owns
	 * @param partyShort a party member is short of shots
	 * @param reserve shots kept before crafting for sale
	 */
	public static Plan choosePlan(int[] quest, int questHave, int grade, boolean mystic, int ownShots, boolean partyShort, int reserve)
	{
		if ((quest != null) && (questHave < quest[2]))
		{
			return new Plan(Goal.QUEST, quest[0], quest[1], quest[2] - questHave);
		}
		if ((grade < 1) || (grade > 3))
		{
			return null;
		}
		final int recipe = mystic ? BLESSED_SPIRITSHOT_RECIPES[grade] : SOULSHOT_RECIPES[grade];
		final int product = mystic ? PhantomGear.BLESSED_SPIRITSHOTS[grade] : PhantomGear.SOULSHOTS[grade];
		if (ownShots < reserve)
		{
			return new Plan(Goal.SHOTS_SELF, recipe, product, 1);
		}
		if (partyShort)
		{
			return new Plan(Goal.SHOTS_PARTY, recipe, product, 1);
		}
		return new Plan(Goal.SELL, recipe, product, 1);
	}
	
	// ------------------------------------------------------------------
	// Datapack sources
	// ------------------------------------------------------------------
	
	private static void indexSources()
	{
		if (_dropSources != null)
		{
			return;
		}
		synchronized (PhantomCrafting.class)
		{
			if (_dropSources != null)
			{
				return;
			}
			final Map<Integer, List<int[]>> drop = new HashMap<>();
			final Map<Integer, List<int[]>> spoil = new HashMap<>();
			try
			{
				for (int level = 1; level <= 90; level++)
				{
					for (NpcTemplate t : NpcData.getInstance().getAllMonstersOfLevel(level))
					{
						if (t.getDropList() != null)
						{
							for (DropHolder d : t.getDropList())
							{
								drop.computeIfAbsent(d.getItemId(), k -> new ArrayList<>()).add(new int[] { t.getId(), t.getLevel() });
							}
						}
						if (t.getSpoilList() != null)
						{
							for (DropHolder d : t.getSpoilList())
							{
								spoil.computeIfAbsent(d.getItemId(), k -> new ArrayList<>()).add(new int[] { t.getId(), t.getLevel() });
							}
						}
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.warning("Phantom crafting: couldn't index NPC drops: " + e);
			}
			_spoilSources = spoil;
			_dropSources = drop;
		}
	}
	
	/** Monsters whose template drops the item ({npcId, level}), from the datapack. */
	public static List<int[]> dropSources(int itemId)
	{
		indexSources();
		return _dropSources.getOrDefault(itemId, List.of());
	}
	
	/** Monsters whose template spoils the item ({npcId, level}), from the datapack. */
	public static List<int[]> spoilSources(int itemId)
	{
		indexSources();
		return _spoilSources.getOrDefault(itemId, List.of());
	}
	
	/** NPC shop price and npc for an item, only from real merchant lists (test helper 31756 and lists without NPC excluded). */
	private static long[] npcShop(int itemId)
	{
		Map<Integer, long[]> shop = _npcShop;
		if (shop == null)
		{
			shop = new HashMap<>();
			_npcShop = shop;
		}
		final long[] cached = shop.get(itemId);
		if (cached != null)
		{
			return cached[0] > 0 ? cached : null;
		}
		long[] best = new long[] { 0, 0 };
		try
		{
			for (int listId = 1; listId < 10000000; listId++)
			{
				// Buylist ids are sparse; scanning is done once per item through the known lists below.
				break;
			}
			for (BuyListHolder list : buyLists())
			{
				final Product product = list.getProductByItemId(itemId);
				if (product == null)
				{
					continue;
				}
				for (int npc : list.getNpcsAllowed())
				{
					if ((npc == 31756) || (NpcData.getInstance().getTemplate(npc) == null))
					{
						continue;
					}
					final int price = product.getPrice() > 0 ? product.getPrice() : product.getItem().getReferencePrice();
					if ((price > 0) && ((best[0] == 0) || (price < best[0])))
					{
						best = new long[] { price, npc };
					}
				}
			}
		}
		catch (Exception e)
		{
			// No shop data: treat as not sold.
		}
		shop.put(itemId, best);
		return best[0] > 0 ? best : null;
	}
	
	private static volatile List<BuyListHolder> _lists;
	
	/** All loaded buylists. BuyListData has no iterator, so the lists are read from the XML files once. */
	private static List<BuyListHolder> buyLists()
	{
		List<BuyListHolder> lists = _lists;
		if (lists != null)
		{
			return lists;
		}
		lists = new ArrayList<>();
		final java.io.File dir = new java.io.File("./data/buylists");
		final java.io.File[] files = dir.listFiles((d, n) -> n.endsWith(".xml"));
		if (files != null)
		{
			for (java.io.File f : files)
			{
				try
				{
					final String n = f.getName().replace(".xml", "");
					final BuyListHolder list = BuyListData.getInstance().getBuyList(Integer.parseInt(n));
					if (list != null)
					{
						lists.add(list);
					}
				}
				catch (Exception e)
				{
					// skip
				}
			}
		}
		_lists = lists;
		return lists;
	}
	
	// ------------------------------------------------------------------
	// Recipe learning
	// ------------------------------------------------------------------
	
	private static boolean knows(Player p, RecipeList rec)
	{
		return p.getDwarvenRecipeBook().contains(rec) || p.hasRecipeList(rec.getId());
	}
	
	private static boolean useRecipeItem(Player p, int recipeItemId)
	{
		final Item item = p.getInventory().getItemByItemId(recipeItemId);
		if (item == null)
		{
			return false;
		}
		final IItemHandler handler = ItemHandler.getInstance().getHandler(item.getEtcItem());
		return (handler != null) && handler.onItemUse(p, item, false);
	}
	
	/**
	 * Makes sure the recipe is in the book: uses an owned recipe item, or buys one at a recipe shop with own adena and uses it.
	 * @return true if the recipe is known afterwards
	 */
	public static boolean ensureRecipe(Player p, Recipe r)
	{
		final RecipeList rec = RecipeData.getInstance().getRecipeList(r.recipeId());
		if ((rec == null) || !rec.isDwarvenRecipe() || (rec.getLevel() > p.getDwarvenCraft()))
		{
			return false;
		}
		if (knows(p, rec))
		{
			return true;
		}
		if (p.getInventory().getItemByItemId(r.recipeItemId()) != null)
		{
			if (useRecipeItem(p, r.recipeItemId()) && knows(p, rec))
			{
				RECIPES_LEARNED_FROM_ITEM.incrementAndGet();
				return true;
			}
			return false;
		}
		if (r.shopNpcIds().isEmpty() || ServerStage.isItemLocked(r.recipeItemId()))
		{
			return false;
		}
		final long[] shop = npcShop(r.recipeItemId());
		if (shop == null)
		{
			return false;
		}
		// Keep some adena for supplies.
		if (p.getAdena() < (shop[0] + 1000))
		{
			return false;
		}
		if (!PhantomEconomy.pay(p, shop[0]))
		{
			return false;
		}
		p.getInventory().addItem(ItemProcessType.BUY, r.recipeItemId(), 1, p, null);
		if (useRecipeItem(p, r.recipeItemId()) && knows(p, rec))
		{
			RECIPES_BOUGHT.incrementAndGet();
			return true;
		}
		return false;
	}
	
	// ------------------------------------------------------------------
	// Materials
	// ------------------------------------------------------------------
	
	private static int count(Player p, int itemId)
	{
		return PhantomEconomy.count(p, itemId);
	}
	
	/** Ingredients still missing for {@code attempts} crafts, excluding the recipe item itself. */
	public static Map<Integer, Integer> missing(Player p, RecipeList rec, int attempts)
	{
		final Map<Integer, Integer> miss = new LinkedHashMap<>();
		for (var ing : rec.getRecipes())
		{
			if (ing.getItemId() == rec.getRecipeId())
			{
				continue; // recipe consumed per attempt: only for recipes that need it; handled by the native craft
			}
			final int need = ing.getQuantity() * attempts;
			final int have = count(p, ing.getItemId());
			if (have < need)
			{
				miss.put(ing.getItemId(), need - have);
			}
		}
		return miss;
	}
	
	/** Buys missing materials from NPC shops (own adena) or nearby phantom sell stores. */
	private static void obtainMaterials(Player p, Map<Integer, Integer> miss)
	{
		for (Map.Entry<Integer, Integer> e : miss.entrySet())
		{
			final int itemId = e.getKey();
			int need = e.getValue();
			if (ServerStage.isItemLocked(itemId))
			{
				continue;
			}
			final long[] shop = npcShop(itemId);
			if (shop != null)
			{
				final long budget = Math.max(0, p.getAdena() - 1000);
				final int n = (int) Math.min(need, budget / shop[0]);
				if ((n > 0) && PhantomEconomy.pay(p, n * shop[0]))
				{
					p.getInventory().addItem(ItemProcessType.BUY, itemId, n, p, null);
					MATERIALS_BOUGHT_NPC.addAndGet(n);
					need -= n;
				}
			}
			if (need > 0)
			{
				need -= buyFromNearbyStore(p, itemId, need);
			}
		}
	}
	
	/** Buys from a phantom sell store within trade range, through the native private-store purchase. */
	private static int buyFromNearbyStore(Player p, int itemId, int need)
	{
		int bought = 0;
		for (Player store : World.getVisibleObjectsInRange(p, Player.class, 150))
		{
			if ((bought >= need) || (store == p) || !PhantomManager.isPhantom(store) || (store.getPrivateStoreType() != PrivateStoreType.SELL) || (store.getSellList() == null))
			{
				continue;
			}
			final TradeList list = store.getSellList();
			for (TradeItem ti : list.getItems())
			{
				if ((ti.getItem().getId() != itemId) || (ti.getPrice() <= 0))
				{
					continue;
				}
				final long maxPrice = PhantomEconomyKb.boundPrice(PhantomEconomyKb.getInstance().referencePrice(itemId, PhantomEconomy.basePrice(itemId)), PhantomEconomy.basePrice(itemId));
				if (ti.getPrice() > Math.max(maxPrice, PhantomEconomy.basePrice(itemId)))
				{
					continue;
				}
				final int n = (int) Math.min(need - bought, Math.min(ti.getCount(), Math.max(0, p.getAdena() - 1000) / ti.getPrice()));
				if (n <= 0)
				{
					continue;
				}
				final Set<RequestTrade> req = new HashSet<>();
				req.add(new RequestTrade(ti.getObjectId(), n, ti.getPrice()));
				if (list.privateStoreBuy(p, req) == 0)
				{
					bought += n;
					MATERIALS_BOUGHT_STORES.addAndGet(n);
					PhantomEconomy.ADENA_SPENT_STORES.addAndGet((long) n * ti.getPrice());
				}
				break;
			}
		}
		return bought;
	}
	
	/**
	 * Crystallizes spare, unequipped, tradeable D/C/B gear from the phantom's own inventory to get crystals (native rules:
	 * Crystallize skill level limits the grade). Never touches quest items, shadow items or the equipped gear.
	 */
	private static void crystallizeFor(Player p, int crystalId, int need)
	{
		final int skill = p.getSkillLevel(CRYSTALLIZE);
		if (skill <= 0)
		{
			return;
		}
		int grade = crystalId == CRYSTALS[0] ? 1 : crystalId == CRYSTALS[1] ? 2 : crystalId == CRYSTALS[2] ? 3 : 0;
		if ((grade == 0) || (skill < grade))
		{
			return;
		}
		for (Item item : new ArrayList<>(p.getInventory().getItems()))
		{
			if (count(p, crystalId) >= need)
			{
				return;
			}
			final ItemTemplate t = item.getTemplate();
			if (item.isEquipped() || item.isQuestItem() || !item.isTradeable() || item.isShadowItem() || !t.isCrystallizable() || (t.getCrystalCount() <= 0) || ((t.isWeapon() || t.isArmor()) == false))
			{
				continue;
			}
			if (t.getCrystalType().getLevel() != grade)
			{
				continue;
			}
			final int crystals = t.getCrystalCount();
			if (p.destroyItem(ItemProcessType.DESTROY, item, 1, p, false))
			{
				p.getInventory().addItem(ItemProcessType.REWARD, crystalId, crystals, p, null);
				CRYSTALLIZED.incrementAndGet();
			}
		}
	}
	
	// ------------------------------------------------------------------
	// Crafting
	// ------------------------------------------------------------------
	
	/** One native craft attempt. @return true if the product count grew. */
	private static boolean craftOnce(Player p, RecipeList rec)
	{
		if (p.isCrafting() || p.isInStoreMode() || p.isInCombat())
		{
			return false;
		}
		final int before = count(p, rec.getItemId());
		CRAFT_ATTEMPTS.incrementAndGet();
		RecipeManager.getInstance().requestMakeItem(p, rec.getId());
		final boolean ok = count(p, rec.getItemId()) > before;
		if (ok)
		{
			CRAFT_SUCCESS.incrementAndGet();
		}
		return ok;
	}
	
	/**
	 * Tries to craft {@code plan}. Learns the recipe by real means, gets missing materials, then crafts with the native mechanic.
	 * @return number of successful crafts
	 */
	public static int tryCraft(Player p, Plan plan)
	{
		final PhantomEconomyKb kb = PhantomEconomyKb.getInstance();
		final Recipe r = kb.recipe(plan.recipeId());
		final RecipeList rec = RecipeData.getInstance().getRecipeList(plan.recipeId());
		if ((r == null) || (rec == null) || !r.dwarven())
		{
			return 0;
		}
		if (!eligible(rec.isDwarvenRecipe(), rec.getLevel(), p.getDwarvenCraft(), knows(p, rec), p.getInventory().getItemByItemId(r.recipeItemId()) != null, !r.shopNpcIds().isEmpty()))
		{
			return 0;
		}
		if (!ensureRecipe(p, r))
		{
			return 0;
		}
		int done = 0;
		final int limit = Math.min(plan.wanted(), PhantomConfig.CRAFT_MAX_PER_VISIT);
		for (int i = 0; i < limit; i++)
		{
			Map<Integer, Integer> miss = missing(p, rec, 1);
			if (!miss.isEmpty())
			{
				for (Map.Entry<Integer, Integer> e : miss.entrySet())
				{
					if ((e.getKey() == CRYSTALS[0]) || (e.getKey() == CRYSTALS[1]) || (e.getKey() == CRYSTALS[2]))
					{
						crystallizeFor(p, e.getKey(), e.getValue());
					}
				}
				obtainMaterials(p, missing(p, rec, 1));
				miss = missing(p, rec, 1);
			}
			if (!miss.isEmpty())
			{
				NEEDED.computeIfAbsent(p.getObjectId(), k -> ConcurrentHashMap.newKeySet()).addAll(miss.keySet());
				break;
			}
			if (p.getCurrentMp() < r.mp())
			{
				break;
			}
			final boolean ok = craftOnce(p, rec);
			if (ok)
			{
				done++;
				if (plan.goal() == Goal.QUEST)
				{
					QUEST_CRAFTS.incrementAndGet();
				}
			}
			else if (p.isCrafting())
			{
				break;
			}
		}
		return done;
	}
	
	private static int gradeIndex(Player p)
	{
		final int lvl = p.getLevel();
		if (lvl < 20)
		{
			return 0;
		}
		if (lvl < 40)
		{
			return 1;
		}
		if (lvl < 52)
		{
			return 2;
		}
		return 3;
	}
	
	private static boolean mystic(Player p)
	{
		return p.isMageClass();
	}
	
	private static boolean partyShortOfShots(Player p, int shotId)
	{
		if (p.getParty() == null)
		{
			return false;
		}
		for (Player m : p.getParty().getMembers())
		{
			if ((m != p) && (count(m, shotId) < (PhantomConfig.CRAFT_SHOT_RESERVE / 3)))
			{
				return true;
			}
		}
		return false;
	}
	
	/** Town visit: craft by priority (own shots, party shots, shots to sell). Quest crafts are driven by the class-quest engine. */
	public static void onTownVisit(Player p)
	{
		try
		{
			if (!enabled() || !isCrafter(p) || p.isDead() || p.isInStoreMode() || (p.getDwarvenCraft() < 1))
			{
				return;
			}
			PhantomEconomyKb.getInstance().ensureLoaded();
			final int grade = gradeIndex(p);
			if (grade < 1)
			{
				return;
			}
			final boolean mystic = mystic(p);
			final int shotId = mystic ? PhantomGear.BLESSED_SPIRITSHOTS[grade] : PhantomGear.SOULSHOTS[grade];
			final Plan plan = choosePlan(null, 0, grade, mystic, count(p, shotId), partyShortOfShots(p, shotId), PhantomConfig.CRAFT_SHOT_RESERVE);
			if (plan != null)
			{
				tryCraft(p, plan);
			}
			// Party members short of the other shot type (e.g. mages needing blessed spiritshots from a fighter dwarf):
			// craft that type too, once the crafter has its own reserve.
			if (PhantomConfig.CRAFT_PARTY_SHOT_SHARE_ENABLED && (count(p, shotId) >= PhantomConfig.CRAFT_SHOT_RESERVE))
			{
				final int need = partyShotNeeded(p);
				if ((need > 0) && (need != shotId))
				{
					tryCraft(p, new Plan(Goal.SHOTS_PARTY, recipeForShot(need), need, 1));
				}
			}
			sharePartyShots(p);
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom crafting: " + e);
		}
	}
	
	/**
	 * Class-quest hook: craft the quest item of Q216 cond 6 / Q221 cond 8 when it is missing.
	 * @return true if a craft was attempted (the quest step should wait for the result)
	 */
	public static boolean questStep(Player p, int questId, int cond)
	{
		try
		{
			if (!enabled() || !isCrafter(p))
			{
				return false;
			}
			final int[] q = questCraft(questId, cond);
			if (q == null)
			{
				return false;
			}
			final int have = count(p, q[1]);
			if (have >= q[2])
			{
				return false;
			}
			final Plan plan = choosePlan(q, have, 0, false, 0, false, 0);
			final int before = have;
			tryCraft(p, plan);
			return count(p, q[1]) > before;
		}
		catch (Exception e)
		{
			return false;
		}
	}
	
	
	// ------------------------------------------------------------------
	// Party shot sharing
	// ------------------------------------------------------------------
	
	public static final AtomicLong PARTY_SHOTS_TRADED = new AtomicLong();
	public static final AtomicLong PARTY_SHOT_TRADES = new AtomicLong();
	private static final Map<Integer, Long> LAST_SHARE = new ConcurrentHashMap<>();
	
	/** Shot kind a class uses: soulshots for fighters, blessed spiritshots for mages (what the phantom supply logic buys). */
	public static int[] shotTable(boolean mage)
	{
		return mage ? PhantomGear.BLESSED_SPIRITSHOTS : PhantomGear.SOULSHOTS;
	}
	
	/** Dwarven recipe for a shot item, or 0 when it is not a craftable D/C/B shot. */
	public static int recipeForShot(int shotId)
	{
		for (int g = 1; g <= 3; g++)
		{
			if (PhantomGear.SOULSHOTS[g] == shotId)
			{
				return SOULSHOT_RECIPES[g];
			}
			if (PhantomGear.BLESSED_SPIRITSHOTS[g] == shotId)
			{
				return BLESSED_SPIRITSHOT_RECIPES[g];
			}
		}
		return 0;
	}
	
	/** A party member is low when it has less than a third of the crafter reserve (at least 1) of its own shots. */
	public static int lowThreshold(int reserve)
	{
		return Math.max(1, reserve / 3);
	}
	
	/**
	 * How many shots the crafter hands to one member (pure rule, unit-tested).
	 * @param memberShots shots of its own grade/type the member has
	 * @param crafterShots shots of that id the crafter has
	 * @param reserveKept shots of that id the crafter keeps (its reserve when it uses the same shot itself, else 0)
	 * @param lowBelow member is low below this count
	 * @param target member is topped up to this count
	 */
	public static int shareAmount(int memberShots, int crafterShots, int reserveKept, int lowBelow, int target)
	{
		if (memberShots >= lowBelow)
		{
			return 0;
		}
		final int spare = Math.max(0, crafterShots - Math.max(0, reserveKept));
		return Math.max(0, Math.min(spare, target - memberShots));
	}
	
	/** Reserve the crafter keeps of a shot id: its own reserve for the shot it uses itself, nothing for other shots. */
	public static int reserveKept(int shotId, int ownShotId, int reserve)
	{
		return (shotId == ownShotId) ? reserve : 0;
	}
	
	private static int ownShot(Player p)
	{
		final int g = gradeIndex(p);
		return mystic(p) ? PhantomGear.BLESSED_SPIRITSHOTS[g] : PhantomGear.SOULSHOTS[g];
	}
	
	private static int memberShot(Player m)
	{
		final int s = PhantomBuffEngine.expectedShot(m);
		if (s > 0)
		{
			return s;
		}
		final int g = gradeIndex(m);
		return mystic(m) ? PhantomGear.BLESSED_SPIRITSHOTS[g] : PhantomGear.SOULSHOTS[g];
	}
	
	/**
	 * Hands crafted or spare shots to party members that are low, each member getting the shot of its own grade and type.
	 * The transfer goes through the native player trade ({@link Player#startTrade}, trade list, both sides confirm), so no item
	 * is created; the crafter keeps its reserve of its own shots.
	 * @return shots handed over
	 */
	public static int sharePartyShots(Player p)
	{
		int given = 0;
		try
		{
			if (!enabled() || !PhantomConfig.CRAFT_PARTY_SHOT_SHARE_ENABLED || !isCrafter(p) || p.isDead() || p.isInStoreMode() || (p.getParty() == null) || p.isInCombat())
			{
				return 0;
			}
			final long now = System.currentTimeMillis();
			final Long last = LAST_SHARE.get(p.getObjectId());
			if ((last != null) && ((now - last) < 5_000L))
			{
				return 0;
			}
			LAST_SHARE.put(p.getObjectId(), now);
			final int own = ownShot(p);
			final int low = lowThreshold(PhantomConfig.CRAFT_SHOT_RESERVE);
			for (Player m : p.getParty().getMembers())
			{
				if ((m == p) || (m == null) || !PhantomManager.isPhantom(m) || m.isDead() || m.isInStoreMode() || (m.getActiveTradeList() != null) || (p.calculateDistance3D(m) > 150))
				{
					continue;
				}
				final int shot = memberShot(m);
				final int n = shareAmount(count(m, shot), count(p, shot), reserveKept(shot, own, PhantomConfig.CRAFT_SHOT_RESERVE), low, Math.max(low, PhantomConfig.CRAFT_PARTY_SHOT_TARGET));
				if ((n > 0) && tradeShots(p, m, shot, n))
				{
					given += n;
					if (!m.getAutoSoulShot().contains(shot))
					{
						m.addAutoSoulShot(shot);
					}
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom crafting: party shot share: " + e);
		}
		return given;
	}
	
	/** Native trade of {@code n} shots from one phantom to another: open trade, put the shots in, both confirm. */
	static boolean tradeShots(Player from, Player to, int shotId, int n)
	{
		if ((from.getActiveTradeList() != null) || (to.getActiveTradeList() != null) || (n <= 0))
		{
			return false;
		}
		final Item item = from.getInventory().getItemByItemId(shotId);
		if ((item == null) || (item.getCount() < n))
		{
			return false;
		}
		final int before = count(to, shotId);
		try
		{
			from.startTrade(to);
			final TradeList list = from.getActiveTradeList();
			if ((list == null) || (list.addItem(item.getObjectId(), n) == null))
			{
				return false;
			}
			list.confirm();
			final TradeList other = to.getActiveTradeList();
			if (other == null)
			{
				return false;
			}
			other.confirm();
		}
		finally
		{
			if (from.getActiveTradeList() != null)
			{
				from.cancelActiveTrade();
			}
			if (to.getActiveTradeList() != null)
			{
				to.cancelActiveTrade();
			}
		}
		final int moved = count(to, shotId) - before;
		if (moved > 0)
		{
			PARTY_SHOTS_TRADED.addAndGet(moved);
			PARTY_SHOT_TRADES.incrementAndGet();
		}
		return moved > 0;
	}
	
	/** Shot a party member is low on and the crafter should craft for the party, or 0. */
	private static int partyShotNeeded(Player p)
	{
		if (p.getParty() == null)
		{
			return 0;
		}
		final int low = lowThreshold(PhantomConfig.CRAFT_SHOT_RESERVE);
		for (Player m : p.getParty().getMembers())
		{
			if ((m == p) || (m == null))
			{
				continue;
			}
			final int shot = memberShot(m);
			if ((recipeForShot(shot) > 0) && (count(m, shot) < low) && (count(p, shot) < (PhantomConfig.CRAFT_PARTY_SHOT_TARGET + reserveKept(shot, ownShot(p), PhantomConfig.CRAFT_SHOT_RESERVE))))
			{
				return shot;
			}
		}
		return 0;
	}
	/** Materials this crafter still needs (kept when selling loot). */
	public static boolean keepMaterial(Player p, int itemId)
	{
		if (!enabled())
		{
			return false;
		}
		final Set<Integer> s = NEEDED.get(p.getObjectId());
		return (s != null) && s.contains(itemId);
	}
	
	public static String stats()
	{
		return "craft[learnedItem=" + RECIPES_LEARNED_FROM_ITEM.get() + " boughtRecipes=" + RECIPES_BOUGHT.get() + " attempts=" + CRAFT_ATTEMPTS.get() + " success=" + CRAFT_SUCCESS.get() + " quest=" + QUEST_CRAFTS.get() + " matsNpc=" + MATERIALS_BOUGHT_NPC.get() + " matsStores=" + MATERIALS_BOUGHT_STORES.get() + " crystallized=" + CRYSTALLIZED.get() + " partyShotTrades=" + PARTY_SHOT_TRADES.get() + " partyShotsTraded=" + PARTY_SHOTS_TRADED.get() + "]";
	}
}
