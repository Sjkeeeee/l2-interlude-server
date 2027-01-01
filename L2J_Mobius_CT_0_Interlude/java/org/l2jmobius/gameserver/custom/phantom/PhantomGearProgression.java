/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.Armor;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ArmorType;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Gear, skills, consumables and buff recommendations from the validated Dot reference (PhantomGearKb).
 * Everything is paid with the phantom's own adena and SP; nothing is created for free.
 */
public final class PhantomGearProgression
{
	private static final Logger LOGGER = Logger.getLogger(PhantomGearProgression.class.getName());
	
	public static final AtomicLong SKILLS_LEARNED = new AtomicLong();
	public static final AtomicLong BOOKS_BOUGHT = new AtomicLong();
	public static final AtomicLong BOOKS_SKIPPED = new AtomicLong();
	public static final AtomicLong GEAR_BOUGHT = new AtomicLong();
	public static final AtomicLong GEAR_SOLD = new AtomicLong();
	public static final AtomicLong GEAR_DEFERRED = new AtomicLong();
	public static final AtomicLong SHOTS_BOUGHT = new AtomicLong();
	public static final AtomicLong KIT_RESTOCKED = new AtomicLong();
	public static final AtomicLong KIT_CHEAPER_SPOT = new AtomicLong();
	
	public static final String VAR_ELIGIBLE_LEVEL = "PHANTOM_GEAR_ELIGIBLE_LEVEL";
	public static final String VAR_ELIGIBLE_SET = "PHANTOM_GEAR_ELIGIBLE_SET";
	public static final String VAR_BOOK_SKIPS = "PHANTOM_SKILL_BOOK_SKIPS";
	
	private static final int[] SOULSHOTS = { 1835, 1463, 1464, 1465, 1466, 1467 };
	private static final int[] SPIRITSHOTS = { 2509, 2510, 2511, 2512, 2513, 2514 };
	private static final int[] BLESSED_SPIRITSHOTS = { 3947, 3948, 3949, 3950, 3951, 3952 };
	private static final int[] ARROWS = { 17, 1341, 1342, 1343, 1344, 1345 };
	
	private PhantomGearProgression()
	{
	}
	
	// ------------------------------------------------------------------ buylists (datapack)
	
	private static volatile Map<Integer, Integer> _shopPrices; // item -> cheapest NPC price for items sold in any buylist
	
	/** @return true if some NPC buylist in the datapack sells the item. */
	public static boolean soldByNpc(int itemId)
	{
		return PhantomNpcShops.soldByAnyNpc(itemId) && shopPrices().containsKey(itemId);
	}
	
	static Map<Integer, Integer> shopPrices()
	{
		Map<Integer, Integer> m = _shopPrices;
		if (m == null)
		{
			synchronized (PhantomGearProgression.class)
			{
				if (_shopPrices == null)
				{
					_shopPrices = loadShopPrices();
				}
				m = _shopPrices;
			}
		}
		return m;
	}
	
	private static Map<Integer, Integer> loadShopPrices()
	{
		final Map<Integer, Integer> out = new HashMap<>();
		Path dir = Paths.get("./data/buylists");
		if (!Files.isDirectory(dir))
		{
			dir = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game/data/buylists");
		}
		if (!Files.isDirectory(dir))
		{
			LOGGER.warning("Phantom gear progression: buylists not found; NPC purchases limited to known prices.");
			return out;
		}
		try (Stream<Path> files = Files.list(dir))
		{
			final DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			for (Path p : files.filter(x -> x.toString().endsWith(".xml")).toList())
			{
				try
				{
					final NodeList list = f.newDocumentBuilder().parse(p.toFile()).getElementsByTagName("item");
					for (int i = 0; i < list.getLength(); i++)
					{
						final Element e = (Element) list.item(i);
						final int id = Integer.parseInt(e.getAttribute("id"));
						final ItemTemplate t = ItemData.getInstance().getTemplate(id);
						int price = e.hasAttribute("price") ? Integer.parseInt(e.getAttribute("price")) : (t == null ? 0 : t.getReferencePrice());
						if (price <= 0)
						{
							price = PhantomEconomy.basePrice(id);
						}
						out.merge(id, price, Math::min);
					}
				}
				catch (Exception ex)
				{
					LOGGER.warning("Phantom gear progression: cannot read " + p + ": " + ex);
				}
			}
		}
		catch (IOException e)
		{
			LOGGER.warning("Phantom gear progression: cannot list buylists: " + e);
		}
		return out;
	}
	
	/** NPC price of an item (buylist price if listed, else the economy base price). */
	public static int price(int itemId)
	{
		final Integer p = shopPrices().get(itemId);
		return (p != null) && (p > 0) ? p : PhantomEconomy.basePrice(itemId);
	}
	
	/**
	 * Buy count items from an NPC shop with the phantom's own adena, keeping reserve adena untouched.
	 * @return how many were bought
	 */
	/** The merchant the phantom is currently trading with (set by the town-trip errand while standing next to it). */
	private static final ThreadLocal<org.l2jmobius.gameserver.entity.actor.instance.Merchant> CURRENT_MERCHANT = new ThreadLocal<>();
	
	public static void setCurrentMerchant(org.l2jmobius.gameserver.entity.actor.instance.Merchant m)
	{
		if (m == null)
		{
			CURRENT_MERCHANT.remove();
		}
		else
		{
			CURRENT_MERCHANT.set(m);
		}
	}
	
	/**
	 * Buy only at a real merchant next to the phantom that sells the item (no remote charging).
	 * When the town-trip errand set a merchant, that merchant is used; otherwise any nearby merchant that sells the item.
	 */
	public static int buyFromNpc(Player player, int itemId, int count, long reserve)
	{
		if ((count <= 0) || !PhantomNpcShops.soldByAnyNpc(itemId) || ServerStage.isItemLocked(itemId))
		{
			return 0;
		}
		org.l2jmobius.gameserver.entity.actor.instance.Merchant m = CURRENT_MERCHANT.get();
		if ((m != null) && !PhantomNpcShops.npcSells(m.getId(), itemId))
		{
			return 0;
		}
		if (m == null)
		{
			for (org.l2jmobius.gameserver.entity.actor.Npc npc : org.l2jmobius.gameserver.entity.World.getVisibleObjectsInRange(player, org.l2jmobius.gameserver.entity.actor.Npc.class, PhantomNpcShops.INTERACT_RANGE))
			{
				if ((npc instanceof org.l2jmobius.gameserver.entity.actor.instance.Merchant mm) && PhantomNpcShops.npcSells(npc.getId(), itemId) && (player.calculateDistance3D(npc) <= PhantomNpcShops.INTERACT_RANGE))
				{
					m = mm;
					break;
				}
			}
		}
		if (m == null)
		{
			return 0;
		}
		return PhantomNpcShops.buy(player, m, itemId, count, reserve);
	}
	
	/** Merchant the errand is trading with, or any merchant next to the player. */
	static org.l2jmobius.gameserver.entity.actor.instance.Merchant nearbyMerchant(Player player)
	{
		final org.l2jmobius.gameserver.entity.actor.instance.Merchant m = CURRENT_MERCHANT.get();
		if ((m != null) && (player.calculateDistance3D(m) <= PhantomNpcShops.INTERACT_RANGE))
		{
			return m;
		}
		return PhantomNpcShops.liveAnyMerchant(player);
	}
	
	// ------------------------------------------------------------------ archetypes
	
	/** @return Dot gear archetype: tank, archer, dagger, nuker, summoner, healer, buffer, dwarf. */
	public static String gearArchetype(Player player)
	{
		final String a = PhantomGear.archetype(player);
		switch (a)
		{
			case "archer":
			case "dagger":
			case "summoner":
			case "healer":
			case "nuker":
				return a;
			case "spoiler":
			case "warsmith":
				return "dwarf";
			case "tank":
				return "tank";
			default:
			{
				final String n = player.getPlayerClass().name();
				if (player.getPlayerClass().isMage())
				{
					return "buffer";
				}
				if (n.contains("DWAR") || n.contains("SCAVENGER") || n.contains("ARTISAN") || n.contains("BOUNTY") || n.contains("WARSMITH") || n.contains("MAESTRO") || n.contains("FORTUNE"))
				{
					return "dwarf";
				}
				return "tank";
			}
		}
	}
	
	/** Buff need column: warrior, archer, mage, tank. */
	public static String buffColumn(Player player)
	{
		final String a = gearArchetype(player);
		return switch (a)
		{
			case "archer" -> "archer";
			case "tank" -> PhantomGear.kind(player).equals("TANK_SHIELD") ? "tank" : "warrior";
			default -> player.getPlayerClass().isMage() ? "mage" : "warrior";
		};
	}
	
	static String gradeName(int idx)
	{
		return switch (idx)
		{
			case 1 -> "D";
			case 2 -> "C";
			case 3 -> "B";
			case 4 -> "A";
			case 5 -> "S";
			default -> "NG";
		};
	}
	
	// ------------------------------------------------------------------ skills
	
	public static boolean skillLearningEnabled()
	{
		return PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_SKILL_LEARNING_ENABLED && PhantomGearKb.getInstance().skillRowCount() > 0;
	}
	
	/**
	 * Learn skills like a player at the class trainer: auto-get skills are granted, the rest are learned in Dot priority order
	 * (required, then useful; "skip" only when LearnSkipSkills is True) paying the real SP, and required books are bought with own adena
	 * when an NPC sells them. Skills that cannot be paid are left for later.
	 * @return number of skills learned
	 */
	public static int learnSkills(Player player)
	{
		if (player == null)
		{
			return 0;
		}
		player.giveAvailableAutoGetSkills();
		// Trainer skills are learned only next to a class trainer of this class (like a player).
		if (PhantomConfig.GEAR_NPC_TRADE_ENABLED && (PhantomNpcShops.liveTrainer(player, player.getPlayerClass().getId()) == null))
		{
			return 0;
		}
		final PlayerClass pc = player.getPlayerClass();
		final PhantomGearKb kb = PhantomGearKb.getInstance();
		int learned = 0;
		final Set<Integer> skippedBooks = new LinkedHashSet<>();
		// Several passes: learning one rank can unlock the next.
		for (int pass = 0; pass < 12; pass++)
		{
			final Collection<SkillLearn> available = SkillTreeData.getInstance().getAvailableSkills(player, pc, false, false);
			final List<SkillLearn> ordered = new ArrayList<>();
			for (SkillLearn sl : available)
			{
				if (sl.isAutoGet() || !sl.isLearnedByNpc() || (sl.getGetLevel() > player.getLevel()))
				{
					continue;
				}
				final PhantomGearKb.Priority p = kb.priority(pc.getId(), sl.getSkillId(), sl.getSkillLevel());
				if ((p == PhantomGearKb.Priority.SKIP) && !PhantomConfig.GEAR_LEARN_SKIP_SKILLS)
				{
					continue;
				}
				ordered.add(sl);
			}
			ordered.sort(Comparator.<SkillLearn> comparingInt(sl -> rank(kb.priority(pc.getId(), sl.getSkillId(), sl.getSkillLevel())))
				.thenComparingInt(SkillLearn::getGetLevel).thenComparingInt(SkillLearn::getLevelUpSp));
			int learnedThisPass = 0;
			for (SkillLearn sl : ordered)
			{
				if (player.getSkillLevel(sl.getSkillId()) >= sl.getSkillLevel())
				{
					continue;
				}
				final int sp = sl.getCalculatedLevelUpSp(pc, player.getLearningClass());
				if (sp > player.getSp())
				{
					continue;
				}
				boolean prereqOk = true;
				for (var pre : sl.getPreReqSkills())
				{
					if (player.getSkillLevel(pre.getSkillId()) < pre.getSkillLevel())
					{
						prereqOk = false;
					}
				}
				if (!prereqOk)
				{
					continue;
				}
				// Required books: buy the missing ones with own adena if an NPC sells them.
				boolean booksOk = true;
				for (ItemHolder req : sl.getRequiredItems())
				{
					final long have = player.getInventory().getInventoryItemCount(req.getId(), -1);
					if (have < req.getCount())
					{
						final int need = (int) (req.getCount() - have);
						final int bought = buyFromNpc(player, req.getId(), need, PhantomConfig.GEAR_BOOK_RESERVE_ADENA);
						if (bought < need)
						{
							booksOk = false;
							skippedBooks.add(req.getId());
						}
						else
						{
							BOOKS_BOUGHT.addAndGet(bought);
						}
					}
				}
				if (!booksOk)
				{
					BOOKS_SKIPPED.incrementAndGet();
					continue;
				}
				final Skill skill = SkillData.getInstance().getSkill(sl.getSkillId(), sl.getSkillLevel());
				if (skill == null)
				{
					continue;
				}
				for (ItemHolder req : sl.getRequiredItems())
				{
					player.destroyItemByItemId(ItemProcessType.FEE, req.getId(), req.getCount(), null, false);
				}
				if (sp > 0)
				{
					player.setSp(player.getSp() - sp);
				}
				player.addSkill(skill, true);
				learned++;
				learnedThisPass++;
				SKILLS_LEARNED.incrementAndGet();
			}
			if (learnedThisPass == 0)
			{
				break;
			}
		}
		if (!skippedBooks.isEmpty())
		{
			final StringBuilder sb = new StringBuilder();
			for (int id : skippedBooks)
			{
				sb.append(sb.length() > 0 ? "," : "").append(id);
			}
			player.getVariables().set(VAR_BOOK_SKIPS, sb.toString());
		}
		else
		{
			player.getVariables().remove(VAR_BOOK_SKIPS);
		}
		if (learned > 0)
		{
			player.sendSkillList();
		}
		return learned;
	}
	
	private static int rank(PhantomGearKb.Priority p)
	{
		return switch (p)
		{
			case REQUIRED -> 0;
			case USEFUL -> 1;
			case SKIP -> 2;
		};
	}
	
	// ------------------------------------------------------------------ gear
	
	public static boolean gearProgressionOn()
	{
		return PhantomConfig.GEAR_PROGRESSION_ENABLED;
	}
	
	public static boolean gearEnabled()
	{
		return PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_PROGRESSION_SETS_ENABLED && (PhantomGearKb.getInstance().gearSetCount() > 0);
	}
	
	static boolean weaponFits(Player player, ItemTemplate t)
	{
		if (!(t instanceof Weapon w))
		{
			return false;
		}
		final WeaponType wt = w.getItemType();
		return switch (PhantomGear.kind(player))
		{
			case "ARCHER" -> wt == WeaponType.BOW;
			case "DAGGER" -> (wt == WeaponType.DAGGER) || (wt == WeaponType.DUALDAGGER);
			case "DUAL" -> wt == WeaponType.DUAL;
			case "POLE" -> wt == WeaponType.POLE;
			case "FIST" -> (wt == WeaponType.DUALFIST) || (wt == WeaponType.FIST);
			case "BLUNT" -> (wt == WeaponType.BLUNT) || (wt == WeaponType.SWORD);
			case "MYSTIC" -> w.isMagicWeapon() || (wt == WeaponType.BLUNT) || (wt == WeaponType.SWORD);
			default -> (wt == WeaponType.SWORD) || (wt == WeaponType.BLUNT);
		};
	}
	
	static boolean armorFits(Player player, ItemTemplate t)
	{
		if (!(t instanceof Armor a))
		{
			return false;
		}
		final ArmorType at = a.getItemType();
		final BodyPart bp = a.getBodyPart();
		if ((bp != BodyPart.CHEST) && (bp != BodyPart.FULL_ARMOR) && (bp != BodyPart.LEGS))
		{
			return true; // helmet, gloves, boots, shield, jewels
		}
		if (player.getPlayerClass().isMage())
		{
			return at != ArmorType.HEAVY;
		}
		return true;
	}
	
	static boolean gradeAllowed(Player player, ItemTemplate t)
	{
		return t.getCrystalType().getLevel() <= player.getExpertiseLevel();
	}
	
	static double power(ItemTemplate t)
	{
		return t.getCrystalType().getLevel() * 1000.0 + (t.getReferencePrice() / 1000.0);
	}
	
	/** Legacy class weapon for the level (existing Gear.<KIND> table), used when the Dot weapon does not fit the class weapon type. */
	static int legacyWeapon(Player player)
	{
		for (int id : PhantomConfig.gearFor(PhantomGear.kind(player), player.getLevel()))
		{
			final ItemTemplate t = ItemData.getInstance().getTemplate(id);
			if ((t instanceof Weapon) && weaponFits(player, t))
			{
				return id;
			}
		}
		return 0;
	}
	
	/**
	 * Target set for the phantom: rich budget when it can pay the rich set and still keep the consumable reserve, else economy.
	 */
	public static PhantomGearKb.GearSet targetSet(Player player)
	{
		final PhantomGearKb kb = PhantomGearKb.getInstance();
		final String arch = gearArchetype(player);
		final PhantomGearKb.GearSet rich = kb.gearSet(arch, player.getLevel(), true);
		final PhantomGearKb.GearSet eco = kb.gearSet(arch, player.getLevel(), false);
		if ((rich != null) && (eco != null))
		{
			final long reserve = consumableReserveAdena(player);
			if (missingCost(player, rich) + reserve <= player.getAdena())
			{
				return rich;
			}
		}
		return eco != null ? eco : rich;
	}
	
	static long missingCost(Player player, PhantomGearKb.GearSet set)
	{
		long cost = 0;
		final Map<Integer, Integer> need = new HashMap<>();
		for (int id : set.allItems())
		{
			need.merge(id, 1, Integer::sum);
		}
		for (Map.Entry<Integer, Integer> e : need.entrySet())
		{
			final long have = player.getInventory().getInventoryItemCount(e.getKey(), -1);
			if (have < e.getValue())
			{
				cost += (e.getValue() - have) * price(e.getKey());
			}
		}
		return cost;
	}
	
	/**
	 * Buy (NPC shop, own adena) and equip the target set pieces that are affordable after the consumable reserve; equip owned pieces
	 * (drop, craft, coupon, shadow); sell replaced gear to the NPC. Never creates items.
	 * @return true if something new was equipped
	 */
	public static boolean upgradeGear(Player player, boolean pay)
	{
		if (player == null)
		{
			return false;
		}
		final PhantomGearKb.GearSet set = targetSet(player);
		if (set == null)
		{
			return false;
		}
		// Track when the phantom became eligible for this set.
		final String setKey = set.archetype() + ":" + set.grade() + ":" + (set.rich() ? "rich" : "economy");
		if (!setKey.equals(player.getVariables().getString(VAR_ELIGIBLE_SET, "")))
		{
			player.getVariables().set(VAR_ELIGIBLE_SET, setKey);
			player.getVariables().set(VAR_ELIGIBLE_LEVEL, Math.max(set.levelFrom(), 1));
		}
		
		final List<Integer> wanted = new ArrayList<>();
		int weapon = set.weapon();
		ItemTemplate wt = weapon > 0 ? ItemData.getInstance().getTemplate(weapon) : null;
		if ((wt == null) || !weaponFits(player, wt))
		{
			weapon = legacyWeapon(player);
			wt = weapon > 0 ? ItemData.getInstance().getTemplate(weapon) : null;
		}
		if (weapon > 0)
		{
			wanted.add(weapon);
		}
		for (int id : set.armor())
		{
			wanted.add(id);
		}
		for (int[] j : set.jewels())
		{
			for (int i = 0; i < j[1]; i++)
			{
				wanted.add(j[0]);
			}
		}
		// Dot budget buy order: tanks, healers and buffers buy protection first, others the weapon first.
		if ((weapon > 0) && PhantomLootRoutine.armorFirst(player) && (wanted.size() > 1) && (wanted.get(0) == weapon))
		{
			wanted.remove(0);
			int at = 0;
			for (int id : set.armor())
			{
				at++;
			}
			wanted.add(Math.min(at, wanted.size()), weapon);
		}
		
		// Dot budget: keep the consumable reserve plus savings toward the next gear grade.
		final long reserve = PhantomLootRoutine.gearReserve(player, consumableReserveAdena(player));
		boolean changed = false;
		final Set<Integer> keep = new HashSet<>(wanted);
		final Map<Integer, Integer> seenCount = new HashMap<>();
		for (int id : wanted)
		{
			final int occurrence = seenCount.merge(id, 1, Integer::sum);
			if (occurrence > 1)
			{
				// Second earring/ring: buy another copy if only one is owned.
				if (pay && (player.getInventory().getInventoryItemCount(id, -1) < occurrence))
				{
					if (buyFromNpc(player, id, 1, reserve) > 0)
					{
						GEAR_BOUGHT.incrementAndGet();
					}
				}
				continue;
			}
			final ItemTemplate t = ItemData.getInstance().getTemplate(id);
			if ((t == null) || !t.isEquipable() || ServerStage.isItemLocked(id) || !gradeAllowed(player, t) || !armorFits(player, t))
			{
				continue;
			}
			Item item = bestOwned(player, id);
			if ((item == null) && (t instanceof Weapon))
			{
				// Use an owned coupon or shadow weapon instead of buying the target weapon over it.
				final Item free = ownedFreeWeapon(player, t);
				if (free != null)
				{
					keep.add(free.getId());
					if (!free.isEquipped())
					{
						player.getInventory().equipItem(free);
						changed = true;
					}
					continue;
				}
			}
			if (item == null)
			{
				if (!pay)
				{
					continue;
				}
				// Budget-aware: keep the consumable reserve; gear is bought only from NPC shops.
				// A nearby phantom store cheaper than the NPC first, else the NPC shop.
				if (!PhantomLootRoutine.buyGearFromStore(player, id, reserve) && (buyFromNpc(player, id, 1, reserve) <= 0))
				{
					GEAR_DEFERRED.incrementAndGet();
					continue;
				}
				GEAR_BOUGHT.incrementAndGet();
				item = bestOwned(player, id);
			}
			if ((item == null) || item.isEquipped())
			{
				continue;
			}
			// Do not replace a better piece already worn in the same slot (e.g. a coupon or shadow weapon of higher grade).
			final Item worn = wornInSlot(player, t);
			if ((worn != null) && (worn.getId() != id) && (power(worn.getTemplate()) > power(t)) && !worn.isShadowItem())
			{
				keep.add(worn.getId());
				continue;
			}
			if ((worn != null) && worn.isShadowItem() && (t instanceof Weapon) && (power(worn.getTemplate()) >= power(t)))
			{
				keep.add(worn.getId());
				continue;
			}
			player.getInventory().equipItem(item);
			changed = true;
		}
		// Jewels come in pairs; bestOwned returns one instance per id, so equip a second copy if wanted twice.
		for (int[] j : set.jewels())
		{
			if (j[1] < 2)
			{
				continue;
			}
			int equipped = 0;
			for (Item it : player.getInventory().getItems())
			{
				if ((it.getId() == j[0]) && it.isEquipped())
				{
					equipped++;
				}
			}
			for (Item it : player.getInventory().getItems())
			{
				if ((equipped >= j[1]))
				{
					break;
				}
				if ((it.getId() == j[0]) && !it.isEquipped())
				{
					player.getInventory().equipItem(it);
					equipped++;
					changed = true;
				}
			}
		}
		// Sell replaced gear, only at a merchant next to the phantom.
		final org.l2jmobius.gameserver.entity.actor.instance.Merchant sellNpc = nearbyMerchant(player);
		for (Item item : (sellNpc == null ? new ArrayList<Item>() : new ArrayList<>(player.getInventory().getItems())))
			{
			if (!item.isEquipable() || item.isEquipped() || item.isQuestItem() || item.isShadowItem() || COUPON_WEAPONS.contains(item.getId()) || keep.contains(item.getId()) || item.isStackable())
			{
				continue;
			}
			if (!item.getTemplate().isSellable() || PhantomCrafting.keepMaterial(player, item.getId()))
			{
				continue;
			}
			if (PhantomNpcShops.sell(player, sellNpc, item, item.getCount()))
			{
				GEAR_SOLD.incrementAndGet();
			}
		}
		if (changed)
		{
			player.broadcastUserInfo();
		}
		return changed;
	}
	
	/** Weapon ids given for newbie / traveller weapon coupons (#246). */
	static final Set<Integer> COUPON_WEAPONS = Set.of(7816, 7817, 7818, 7819, 7820, 7821, 7822, 7823, 7824, 7825, 7826, 7827, 7828, 7829, 7830, 7831);
	
	static boolean isFreeWeapon(Item it)
	{
		return it.isWeapon() && (it.isShadowItem() || COUPON_WEAPONS.contains(it.getId())) && (!it.isShadowItem() || (it.getMana() > 0));
	}
	
	/**
	 * Best owned coupon or shadow weapon that fits the class and is not weaker than the target weapon {@code target},
	 * or null. Gear progression uses it instead of buying the target weapon.
	 */
	static Item ownedFreeWeapon(Player player, ItemTemplate target)
	{
		Item best = null;
		for (Item it : player.getInventory().getItems())
		{
			if (!isFreeWeapon(it) || (it.getId() == target.getId()) || !it.isEquipable() || ServerStage.isItemLocked(it.getId()) || !weaponFits(player, it.getTemplate()))
			{
				continue;
			}
			if (!it.getTemplate().checkCondition(player, player, false) || (power(it.getTemplate()) < power(target)))
			{
				continue;
			}
			if ((best == null) || (it.isEquipped() && !best.isEquipped()) || (power(it.getTemplate()) > power(best.getTemplate())))
			{
				best = it;
			}
		}
		return best;
	}
	
	private static Item bestOwned(Player player, int id)
	{
		Item best = null;
		for (Item it : player.getInventory().getItems())
		{
			if (it.getId() != id)
			{
				continue;
			}
			if ((best == null) || (it.isEquipped() && !best.isEquipped()) || ((it.isEquipped() == best.isEquipped()) && (it.getEnchantLevel() > best.getEnchantLevel())))
			{
				best = it;
			}
		}
		return best;
	}
	
	private static Item wornInSlot(Player player, ItemTemplate t)
	{
		final BodyPart bp = t.getBodyPart();
		for (Item it : player.getInventory().getItems())
		{
			if (!it.isEquipped() || !it.isEquipable())
			{
				continue;
			}
			final BodyPart ob = it.getTemplate().getBodyPart();
			if (ob == bp)
			{
				return it;
			}
			if ((t instanceof Weapon) && (it.getTemplate() instanceof Weapon) && isHand(ob) && isHand(bp))
			{
				return it;
			}
			if (((bp == BodyPart.FULL_ARMOR) && (ob == BodyPart.CHEST)) || ((bp == BodyPart.CHEST) && (ob == BodyPart.FULL_ARMOR)))
			{
				return it;
			}
		}
		return null;
	}
	
	private static boolean isHand(BodyPart bp)
	{
		return (bp == BodyPart.R_HAND) || (bp == BodyPart.LR_HAND);
	}
	
	// ------------------------------------------------------------------ consumables
	
	public static boolean consumablesEnabled()
	{
		return PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_CONSUMABLES_ENABLED && (PhantomGearKb.getInstance().consumableRowCount() > 0);
	}
	
	/** Weapon grade index 0..5 of the equipped weapon (level-based when unarmed). */
	public static int weaponGrade(Player player)
	{
		return PhantomGear.gradeOf(PhantomSupplyManager.resolveWeaponGrade(player));
	}
	
	/** Shot for the equipped weapon grade: soulshots for fighters, blessed spiritshots (spiritshots if BSS not sold) for mystics. */
	public static int shotFor(Player player)
	{
		int idx = weaponGrade(player);
		final boolean mage = player.getPlayerClass().isMage();
		final int[] table = mage ? BLESSED_SPIRITSHOTS : SOULSHOTS;
		while ((idx > 0) && (ServerStage.isItemLocked(table[idx]) || !soldByNpc(table[idx])))
		{
			idx--;
		}
		if (mage && !soldByNpc(table[idx]))
		{
			return SPIRITSHOTS[idx];
		}
		return table[idx];
	}
	
	static PhantomGearKb.Scenario scenario(Player player)
	{
		final String arch = gearArchetype(player);
		final String grade = gradeName(Math.min(4, weaponGrade(player)));
		PhantomGearKb.Scenario any = null;
		for (PhantomGearKb.Scenario s : PhantomGearKb.getInstance().scenarios())
		{
			if (!s.grade().equals(grade))
			{
				continue;
			}
			if (s.archetype().equals(arch))
			{
				return s;
			}
			if (any == null)
			{
				any = s;
			}
		}
		return any;
	}
	
	/** Hourly usage (high end of the Dot scenario) of the shot / arrows / potions for this phantom. */
	static int hourlyUsage(Player player, int itemId, int fallback)
	{
		final PhantomGearKb.Scenario s = scenario(player);
		if (s != null)
		{
			final int[] u = s.usage().get(itemId);
			if (u != null)
			{
				return Math.max(1, u[1]);
			}
			// Shot of another grade in the scenario: use its count.
			for (int[] table : new int[][] { SOULSHOTS, SPIRITSHOTS, BLESSED_SPIRITSHOTS, ARROWS })
			{
				boolean in = false;
				for (int id : table)
				{
					in |= id == itemId;
				}
				if (in)
				{
					for (int id : table)
					{
						final int[] v = s.usage().get(id);
						if (v != null)
						{
							return Math.max(1, v[1]);
						}
					}
				}
			}
		}
		return fallback;
	}
	
	/** Target stock: usage for the next farm session plus a reserve. */
	public static int targetStock(Player player, int itemId, int fallbackPerHour)
	{
		final int perHour = hourlyUsage(player, itemId, fallbackPerHour);
		final double hours = (PhantomConfig.GEAR_SESSION_MINUTES / 60.0) * (1.0 + (PhantomConfig.GEAR_RESERVE_PERCENT / 100.0));
		return Math.max(1, (int) Math.ceil(perHour * hours));
	}
	
	/** Adena to keep for consumables (shots + potions + escape scrolls for one session). */
	public static long consumableReserveAdena(Player player)
	{
		if (!consumablesEnabled())
		{
			return 0;
		}
		final int shot = shotFor(player);
		long reserve = (long) targetStock(player, shot, 600) * price(shot);
		final int pot = PhantomGear.potionFor(player);
		reserve += (long) targetStock(player, pot, 6) * price(pot);
		reserve += 2L * price(PhantomGear.SOE);
		return reserve;
	}
	
	static void topUp(Player player, int itemId, int target, long reserve)
	{
		final int have = PhantomEconomy.count(player, itemId);
		if (have >= target)
		{
			return;
		}
		final int bought = buyFromNpc(player, itemId, target - have, reserve);
		if (bought > 0)
		{
			SHOTS_BOUGHT.addAndGet(bought);
		}
	}
	
	private static void buyShotFromNearbyStore(Player player, int shotId, int target)
	{
		final int have = PhantomEconomy.count(player, shotId);
		if ((have >= target) || (player.getAdena() <= 0))
		{
			return;
		}
		final int need = target - have;
		for (Player seller : org.l2jmobius.gameserver.entity.World.getVisibleObjectsInRange(player, Player.class, 4000))
		{
			if ((seller == null) || (seller == player) || !seller.isInStoreMode() || (seller.getPrivateStoreType() != org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType.SELL))
			{
				continue;
			}
			final org.l2jmobius.gameserver.network.holders.TradeList list = seller.getSellList();
			if (list == null)
			{
				continue;
			}
			for (org.l2jmobius.gameserver.network.holders.TradeItem ti : list.getItems())
			{
				if ((ti == null) || (ti.getItem().getId() != shotId) || (ti.getCount() <= 0) || (ti.getPrice() <= 0))
				{
					continue;
				}
				final int canBuy = (int) Math.min(Math.min(need, ti.getCount()), player.getAdena() / ti.getPrice());
				if (canBuy <= 0)
				{
					continue;
				}
				final java.util.Set<org.l2jmobius.gameserver.network.holders.RequestTrade> req = new java.util.HashSet<>();
				req.add(new org.l2jmobius.gameserver.network.holders.RequestTrade(ti.getObjectId(), canBuy, ti.getPrice()));
				if (list.privateStoreBuy(player, req) == 0)
				{
					SHOTS_BOUGHT.addAndGet(canBuy);
					return;
				}
			}
		}
	}

	private static Item findOwnedNgWeapon(Player player)
	{
		Item best = null;
		int bestAtk = -1;
		final boolean mage = player.getPlayerClass().isMage();
		for (Item it : player.getInventory().getItems())
		{
			if ((it == null) || !it.isWeapon() || it.isEquipped() || (PhantomGear.gradeOf(it.getTemplate().getCrystalType()) != 0))
			{
				continue;
			}
			final int atk = it.getReferencePrice();
			if (atk > bestAtk)
			{
				bestAtk = atk;
				best = it;
			}
		}
		return best;
	}

	/** Restock shots of the weapon grade, arrows, potions and escape scrolls for the next session plus reserve, with own adena. */
	public static void restock(Player player)
	{
		if ((player == null) || !consumablesEnabled())
		{
			return;
		}
		final int pot = PhantomGear.potionFor(player);
		topUp(player, pot, targetStock(player, pot, 6), 0);
		topUp(player, PhantomGear.SOE, 2, 0);
		if (PhantomConfig.USE_SHOTS)
		{
			final int expected = PhantomBuffEngine.expectedShot(player);
			int shot = expected;
			final int wanted = targetStock(player, shot, 600);
			if (PhantomNpcShops.soldByAnyNpc(shot))
			{
				topUp(player, shot, wanted, 0);
			}
			else
			{
				buyShotFromNearbyStore(player, shot, wanted);
			}
			// If the equipped weapon's shot grade has no spawned NPC seller and no nearby private store stock (e.g. player-crafted D-grade shots on a fresh server),
			// fall back to an owned NG weapon so the phantom can buy and fire NG shots rather than fighting without shots.
			if ((PhantomEconomy.count(player, shot) <= 0) && !PhantomNpcShops.soldByAnyNpc(shot) && (weaponGrade(player) > 0))
			{
				Item ngWeapon = findOwnedNgWeapon(player);
				if (ngWeapon == null)
				{
					final int[] fallbackNg = player.getPlayerClass().isMage() ? new int[] { 6, 7, 177, 176 } : new int[] { 1, 2, 129, 130, 14 };
					for (int wid : fallbackNg)
					{
						if (buyFromNpc(player, wid, 1, 0) > 0)
						{
							ngWeapon = player.getInventory().getItemByItemId(wid);
							if (ngWeapon != null)
							{
								break;
							}
						}
					}
				}
				if (ngWeapon != null)
				{
					player.getInventory().equipItem(ngWeapon);
					shot = PhantomBuffEngine.expectedShot(player);
					if (PhantomNpcShops.soldByAnyNpc(shot))
					{
						topUp(player, shot, targetStock(player, shot, 600), 0);
					}
				}
			}
			final int activeShot = shot;
			if (player.getInventory().getItemByItemId(activeShot) != null)
			{
				player.getAutoSoulShot().removeIf(id -> isShot(id) && (id != activeShot));
				if (!player.getAutoSoulShot().contains(activeShot))
				{
					player.addAutoSoulShot(activeShot);
				}
				player.rechargeShots(true, true);
			}
		}
		final Weapon w = player.getActiveWeaponItem();
		if ((w != null) && (w.getItemType() == WeaponType.BOW))
		{
			int idx = PhantomGear.gradeOf(w.getCrystalType());
			while ((idx > 0) && ServerStage.isItemLocked(ARROWS[idx]))
			{
				idx--;
			}
			final int arrows = ARROWS[idx];
			topUp(player, arrows, targetStock(player, arrows, 300), 0);
			final Item a = player.getInventory().getItemByItemId(arrows);
			if ((a != null) && !a.isEquipped())
			{
				player.getInventory().equipItem(a);
			}
		}
	}
	
	static boolean isShot(int id)
	{
		for (int[] t : new int[][] { SOULSHOTS, SPIRITSHOTS, BLESSED_SPIRITSHOTS })
		{
			for (int x : t)
			{
				if (x == id)
				{
					return true;
				}
			}
		}
		return false;
	}
	
	// ------------------------------------------------------------------ buffs
	
	public static boolean buffDataEnabled()
	{
		return PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_BUFF_DATA_ENABLED && (PhantomGearKb.getInstance().buffRowCount() > 0);
	}
	
	static boolean wanted(String need)
	{
		return need.startsWith("обязательно") || need.startsWith("желательно");
	}
	
	/**
	 * Buffs a phantom of this archetype wants at this level, from the Dot buffer rows (required first, then useful),
	 * limited to buffs a buffer of level {@code bufferLevel} can know. Distinct skill ids.
	 */
	public static int[] wantedBuffs(Player player, int bufferLevel)
	{
		if ((player == null) || !buffDataEnabled())
		{
			return new int[0];
		}
		final String col = buffColumn(player);
		final List<int[]> req = new ArrayList<>();
		final List<int[]> use = new ArrayList<>();
		final Set<Integer> seen = new HashSet<>();
		for (PhantomGearKb.BuffRow r : PhantomGearKb.getInstance().buffs())
		{
			if (!r.section().equals("buffer") || (r.levelFrom() > bufferLevel))
			{
				continue;
			}
			final String need = switch (col)
			{
				case "archer" -> r.archer();
				case "mage" -> r.mage();
				case "tank" -> r.tank();
				default -> r.warrior();
			};
			if (!wanted(need))
			{
				continue;
			}
			(need.startsWith("обязательно") ? req : use).add(new int[] { r.skillId(), r.levelFrom() });
		}
		final List<Integer> out = new ArrayList<>();
		for (List<int[]> l : List.of(req, use))
		{
			for (int[] x : l)
			{
				if (seen.add(x[0]))
				{
					out.add(x[0]);
				}
			}
		}
		return out.stream().mapToInt(Integer::intValue).toArray();
	}
	
	/** Solo buff items after level 25 (Dot "without buffer: item" rows), affordable ones only: potions 734/735/6035 and elixirs. */
	public static int[] soloBuffItems()
	{
		final List<Integer> out = new ArrayList<>();
		for (PhantomGearKb.BuffRow r : PhantomGearKb.getInstance().buffs())
		{
			if (r.section().equals("solo_item") && (r.itemId() > 0) && !out.contains(r.itemId()) && soldByNpc(r.itemId()))
			{
				out.add(r.itemId());
			}
		}
		return out.stream().mapToInt(Integer::intValue).toArray();
	}
	
	/** Solo after 25 without a buffer: buy a small stock of the Dot solo buff items if affordable after the consumable reserve. */
	public static void buySoloBuffItems(Player player)
	{
		if ((player == null) || !buffDataEnabled() || (player.getLevel() <= PhantomBuffEngine.NEWBIE_BUFF_MAX_LEVEL))
		{
			return;
		}
		final long reserve = consumableReserveAdena(player);
		for (int id : soloBuffItems())
		{
			final ItemTemplate t = ItemData.getInstance().getTemplate(id);
			if ((t == null) || (PhantomEconomy.count(player, id) >= 5))
			{
				continue;
			}
			// Buff potions first; elixirs only if still affordable.
			buyFromNpc(player, id, 5 - PhantomEconomy.count(player, id), reserve + (t.isElixir() ? reserve : 0));
		}
	}
	
	// ------------------------------------------------------------------ town shopping plan
	
	/**
	 * Items the phantom would buy on this town visit (consumables below target, missing target gear pieces, missing skill books,
	 * solo buff items and buff potions), so the town trip can walk to the NPCs that sell them.
	 */
	public static List<Integer> plannedPurchases(Player player)
	{
		final LinkedHashSet<Integer> out = new LinkedHashSet<>();
		if (player == null)
		{
			return new ArrayList<>(out);
		}
		if (consumablesEnabled())
		{
			final int pot = PhantomGear.potionFor(player);
			if (PhantomEconomy.count(player, pot) < targetStock(player, pot, 6))
			{
				out.add(pot);
			}
			if (PhantomEconomy.count(player, PhantomGear.SOE) < 2)
			{
				out.add(PhantomGear.SOE);
			}
			if (PhantomConfig.USE_SHOTS)
			{
				final int shot = shotFor(player);
				if (PhantomEconomy.count(player, shot) < targetStock(player, shot, 600))
			{
					out.add(shot);
				}
			}
			final Weapon w = player.getActiveWeaponItem();
			if ((w != null) && (w.getItemType() == WeaponType.BOW))
			{
				int idx = PhantomGear.gradeOf(w.getCrystalType());
				while ((idx > 0) && ServerStage.isItemLocked(ARROWS[idx]))
				{
					idx--;
				}
				if (PhantomEconomy.count(player, ARROWS[idx]) < targetStock(player, ARROWS[idx], 300))
				{
					out.add(ARROWS[idx]);
				}
			}
		}
		if (gearEnabled())
		{
			final PhantomGearKb.GearSet set = targetSet(player);
			if (set != null)
			{
				final Map<Integer, Integer> need = new HashMap<>();
				int weapon = set.weapon();
				final ItemTemplate wt = weapon > 0 ? ItemData.getInstance().getTemplate(weapon) : null;
				if ((wt == null) || !weaponFits(player, wt))
				{
					weapon = legacyWeapon(player);
				}
				if (weapon > 0)
				{
					need.merge(weapon, 1, Integer::sum);
				}
				for (int id : set.armor())
				{
					need.merge(id, 1, Integer::sum);
				}
				for (int[] j : set.jewels())
				{
					need.merge(j[0], j[1], Integer::sum);
				}
				for (Map.Entry<Integer, Integer> e : need.entrySet())
				{
					final ItemTemplate et = ItemData.getInstance().getTemplate(e.getKey());
					if ((et instanceof Weapon) && (ownedFreeWeapon(player, et) != null))
					{
						continue; // coupon / shadow weapon covers it
					}
					if ((player.getInventory().getInventoryItemCount(e.getKey(), -1) < e.getValue()) && PhantomNpcShops.soldByAnyNpc(e.getKey()))
					{
						out.add(e.getKey());
					}
				}
			}
		}
		if (PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_SKILL_LEARNING_ENABLED)
		{
			final PlayerClass pc = player.getPlayerClass();
			for (SkillLearn sl : SkillTreeData.getInstance().getAvailableSkills(player, pc, false, false))
			{
				if (sl.isAutoGet() || !sl.isLearnedByNpc() || (sl.getGetLevel() > player.getLevel()))
				{
					continue;
				}
				for (ItemHolder req : sl.getRequiredItems())
				{
					if ((player.getInventory().getInventoryItemCount(req.getId(), -1) < req.getCount()) && PhantomNpcShops.soldByAnyNpc(req.getId()))
					{
						out.add(req.getId());
					}
				}
			}
		}
		if (buffDataEnabled() && (player.getLevel() > PhantomBuffEngine.NEWBIE_BUFF_MAX_LEVEL))
		{
			for (int id : soloBuffItems())
			{
				if (PhantomEconomy.count(player, id) < 5)
				{
					out.add(id);
				}
			}
		}
		if (PhantomConfig.BUFF_SYSTEM_ENABLED && PhantomConfig.BUFF_POTIONS_ENABLED)
		{
			for (int id : PhantomBuffEngine.wantedBuffPotions(player.getPlayerClass().isMage()))
			{
				if (PhantomEconomy.count(player, id) < PhantomConfig.BUFF_POTION_STOCK)
				{
					out.add(id);
				}
			}
		}
		out.addAll(PhantomLootRoutine.plannedEnchantScrolls(player));
		return new ArrayList<>(out);
	}

	/** Buy the missing books of skills this phantom can learn now, at the merchant it is standing at (if that merchant sells them). */
	public static int buyMissingBooks(Player player)
	{
		if ((player == null) || !PhantomConfig.GEAR_PROGRESSION_ENABLED || !PhantomConfig.GEAR_SKILL_LEARNING_ENABLED)
		{
			return 0;
		}
		final PlayerClass pc = player.getPlayerClass();
		int bought = 0;
		for (SkillLearn sl : SkillTreeData.getInstance().getAvailableSkills(player, pc, false, false))
		{
			if (sl.isAutoGet() || !sl.isLearnedByNpc() || (sl.getGetLevel() > player.getLevel()))
			{
				continue;
			}
			for (ItemHolder req : sl.getRequiredItems())
			{
				final long have = player.getInventory().getInventoryItemCount(req.getId(), -1);
				if (have < req.getCount())
				{
					final int n = buyFromNpc(player, req.getId(), (int) (req.getCount() - have), PhantomConfig.GEAR_BOOK_RESERVE_ADENA);
					BOOKS_BOUGHT.addAndGet(n);
					bought += n;
				}
			}
		}
		return bought;
	}
	
	// ------------------------------------------------------------------ minimum kit gate
	
	public static boolean minKitEnabled()
	{
		return PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_MIN_KIT_GATE_ENABLED && (PhantomGearKb.getInstance().minKitCount() > 0);
	}
	
	public enum KitDecision
	{
		OK,
		CHEAPER_SPOT
	}
	
	/**
	 * Hard gate before leaving town: weapon, shots of the weapon grade, arrows for bows, potions. Missing supplies are bought first.
	 * If the phantom is broke, it still leaves, but for a cheaper (lower-level) spot: never idle in town.
	 */
	public static KitDecision checkKitBeforeFarm(Player player)
	{
		if ((player == null) || !minKitEnabled())
		{
			return KitDecision.OK;
		}
		if (kitComplete(player))
		{
			return KitDecision.OK;
		}
		PhantomGear.sellLoot(player, false);
		restock(player);
		KIT_RESTOCKED.incrementAndGet();
		if (kitComplete(player))
		{
			return KitDecision.OK;
		}
		KIT_CHEAPER_SPOT.incrementAndGet();
		return KitDecision.CHEAPER_SPOT;
	}
	
	public static boolean kitComplete(Player player)
	{
		if (player.getActiveWeaponItem() == null)
		{
			return false;
		}
		if (PhantomConfig.USE_SHOTS)
		{
			final int shot = shotFor(player);
			final int min = Math.max(1, targetStock(player, shot, 600) / 4);
			if (PhantomEconomy.count(player, shot) < min)
			{
				return false;
			}
		}
		final Weapon w = player.getActiveWeaponItem();
		if ((w != null) && (w.getItemType() == WeaponType.BOW))
		{
			int arrows = 0;
			for (int id : ARROWS)
			{
				arrows += PhantomEconomy.count(player, id);
			}
			if (arrows < 20)
			{
				return false;
			}
		}
		final PhantomGearKb.MinKit kit = PhantomGearKb.getInstance().minKit(gearArchetype(player), player.getLevel());
		if (kit != null)
		{
			for (int id : kit.consumables())
			{
				final ItemTemplate t = ItemData.getInstance().getTemplate(id);
				if ((t != null) && t.isPotion() && (id == PhantomGear.potionFor(player)) && (PhantomEconomy.count(player, id) <= 0))
				{
					return false;
				}
			}
		}
		return true;
	}
	
	/** When broke, prefer a spot whose level band is below the phantom level (cheaper shots/potions use). */
	public static PhantomSpots.Spot cheaperSpot(Player player, List<PhantomSpots.Spot> candidates)
	{
		PhantomSpots.Spot best = null;
		for (PhantomSpots.Spot s : candidates)
		{
			if ((s == null) || (s.maxLevel() >= player.getLevel()))
			{
				continue;
			}
			if ((best == null) || (s.maxLevel() > best.maxLevel()))
			{
				best = s;
			}
		}
		return best;
	}
	
	public static String stats()
	{
		return "gearProgression[skills=" + SKILLS_LEARNED.get() + " booksBought=" + BOOKS_BOUGHT.get() + " booksSkipped=" + BOOKS_SKIPPED.get()
			+ " gearBought=" + GEAR_BOUGHT.get() + " gearSold=" + GEAR_SOLD.get() + " gearDeferred=" + GEAR_DEFERRED.get()
			+ " suppliesBought=" + SHOTS_BOUGHT.get() + " kitRestocked=" + KIT_RESTOCKED.get() + " kitCheaperSpot=" + KIT_CHEAPER_SPOT.get() + "]";
	}
	
}
