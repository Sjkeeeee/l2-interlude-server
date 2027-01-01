/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.mechanics.buylist.BuyListHolder;
import org.l2jmobius.gameserver.mechanics.buylist.Product;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Live-player-like NPC trade for phantoms: a purchase or sale happens only next to a real merchant NPC that offers it,
 * at the buylist price with the merchant tax, like RequestBuyItem / RequestSellItem.
 */
public final class PhantomNpcShops
{
	private static final Logger LOGGER = Logger.getLogger(PhantomNpcShops.class.getName());
	public static final int INTERACT_RANGE = 200;
	
	public record SpawnPoint(int npcId, int x, int y, int z)
	{
	}
	
	private static volatile Map<Integer, List<SpawnPoint>> _spawns; // npc id -> spawn points
	private static volatile Map<Integer, List<Integer>> _listsByNpc; // npc id -> buylist ids
	private static volatile Map<Integer, Set<Integer>> _sellers; // item id -> npc ids
	private static volatile Map<Integer, Set<Integer>> _trainers; // class id -> trainer npc ids
	
	private PhantomNpcShops()
	{
	}
	
	private static File dataDir(String sub)
	{
		File f = new File("./data/" + sub);
		if (!f.isDirectory())
		{
			f = new File("L2J_Mobius_CT_0_Interlude/dist/game/data/" + sub);
		}
		return f;
	}
	
	private static void load()
	{
		if (_spawns != null)
		{
			return;
		}
		synchronized (PhantomNpcShops.class)
		{
			if (_spawns != null)
			{
				return;
			}
			final Map<Integer, List<SpawnPoint>> spawns = new HashMap<>();
			final Map<Integer, List<Integer>> listsByNpc = new HashMap<>();
			final Map<Integer, Set<Integer>> sellers = new HashMap<>();
			final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
			try
			{
				dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
			}
			catch (Exception e)
			{
				// default parser
			}
			final File buyDir = dataDir("buylists");
			final File[] buyFiles = buyDir.listFiles((d, n) -> n.endsWith(".xml"));
			if (buyFiles != null)
			{
				for (File f : buyFiles)
				{
					try
					{
						final int listId = Integer.parseInt(f.getName().replace(".xml", ""));
						final BuyListHolder list = BuyListData.getInstance().getBuyList(listId);
						final org.w3c.dom.Document doc = dbf.newDocumentBuilder().parse(f);
						final NodeList npcs = doc.getElementsByTagName("npc");
						final NodeList items = doc.getElementsByTagName("item");
						for (int i = 0; i < npcs.getLength(); i++)
						{
							final String t = npcs.item(i).getTextContent().trim();
							if (!t.matches("\\d+"))
							{
								continue;
							}
							final int npc = Integer.parseInt(t);
							listsByNpc.computeIfAbsent(npc, k -> new ArrayList<>()).add(listId);
							for (int j = 0; j < items.getLength(); j++)
							{
								final Element e = (Element) items.item(j);
								sellers.computeIfAbsent(Integer.parseInt(e.getAttribute("id")), k -> new HashSet<>()).add(npc);
							}
						}
						if (list == null)
						{
							// Buylist data not loaded (offline tests): XML data is still indexed.
						}
					}
					catch (Exception e)
					{
						// skip unreadable list
					}
				}
			}
			final File spawnDir = dataDir("spawns");
			final List<File> spawnFiles = new ArrayList<>();
			collect(spawnDir, spawnFiles);
			for (File f : spawnFiles)
			{
				try
				{
					final NodeList npcs = dbf.newDocumentBuilder().parse(f).getElementsByTagName("npc");
					for (int i = 0; i < npcs.getLength(); i++)
					{
						final Element e = (Element) npcs.item(i);
						if (!e.hasAttribute("x") || !e.hasAttribute("id"))
						{
							continue;
						}
						final int id = Integer.parseInt(e.getAttribute("id"));
						spawns.computeIfAbsent(id, k -> new ArrayList<>()).add(new SpawnPoint(id, Integer.parseInt(e.getAttribute("x")), Integer.parseInt(e.getAttribute("y")), Integer.parseInt(e.getAttribute("z"))));
					}
				}
				catch (Exception e)
				{
					// skip
				}
			}
			final Map<Integer, Set<Integer>> trainers = new HashMap<>();
			try
			{
				final NodeList nodes = dbf.newDocumentBuilder().parse(new File(dataDir(""), "SkillLearn.xml")).getElementsByTagName("npc");
				for (int i = 0; i < nodes.getLength(); i++)
				{
					final Element e = (Element) nodes.item(i);
					final int npc = Integer.parseInt(e.getAttribute("id"));
					final NodeList cs = e.getElementsByTagName("classId");
					for (int j = 0; j < cs.getLength(); j++)
					{
						trainers.computeIfAbsent(Integer.parseInt(cs.item(j).getTextContent().trim()), k -> new HashSet<>()).add(npc);
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.warning("Phantom NPC shops: cannot read SkillLearn.xml: " + e);
			}
			sellers.values().forEach(set -> set.removeIf(npc -> spawns.getOrDefault(npc, List.of()).isEmpty()));
			sellers.entrySet().removeIf(e -> e.getValue().isEmpty());
			_trainers = trainers;
			_listsByNpc = listsByNpc;
			_sellers = sellers;
			_spawns = spawns;
			LOGGER.info("Phantom NPC shops: " + listsByNpc.size() + " shop NPCs, " + sellers.size() + " sold items, " + spawns.size() + " spawned NPC ids.");
		}
	}
	
	private static void collect(File dir, List<File> out)
	{
		final File[] files = dir.listFiles();
		if (files == null)
		{
			return;
		}
		for (File f : files)
		{
			if (f.isDirectory())
			{
				collect(f, out);
			}
			else if (f.getName().endsWith(".xml"))
			{
				out.add(f);
			}
		}
	}
	
	/** Nearest class trainer of this class within maxDistance. */
	public static SpawnPoint nearestTrainer(Player player, int classId, int maxDistance)
	{
		return nearestTrainer(player.getX(), player.getY(), classId, maxDistance);
	}
	
	public static SpawnPoint nearestTrainer(int px, int py, int classId, int maxDistance)
	{
		load();
		final Set<Integer> t = _trainers.get(classId);
		return t == null ? null : nearestOf(px, py, t, maxDistance);
	}
	
	/** Live trainer of this class next to the player. */
	public static Npc liveTrainer(Player player, int classId)
	{
		load();
		final Set<Integer> t = _trainers.get(classId);
		if (t == null)
		{
			return null;
		}
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, INTERACT_RANGE + 60))
		{
			if (t.contains(npc.getId()) && !npc.isDead() && npc.isSpawned() && (player.calculateDistance3D(npc) <= INTERACT_RANGE))
			{
				return npc;
			}
		}
		return null;
	}
	
	public static boolean isTrainerOf(int npcId, int classId)
	{
		load();
		final Set<Integer> t = _trainers.get(classId);
		return (t != null) && t.contains(npcId);
	}
	
	public static boolean soldByAnyNpc(int itemId)
	{
		load();
		return _sellers.containsKey(itemId);
	}
	
	public static boolean npcSells(int npcId, int itemId)
	{
		load();
		final Set<Integer> s = _sellers.get(itemId);
		return (s != null) && s.contains(npcId);
	}
	
	/** Buylist of this NPC that contains the item, or -1. */
	public static int listFor(int npcId, int itemId)
	{
		load();
		for (int listId : _listsByNpc.getOrDefault(npcId, List.of()))
		{
			final BuyListHolder list = BuyListData.getInstance().getBuyList(listId);
			if ((list != null) && list.isNpcAllowed(npcId) && (list.getProductByItemId(itemId) != null))
			{
				return listId;
			}
		}
		return -1;
	}
	
	/**
	 * Nearest spawn point of an NPC that sells the item, within maxDistance of the player (2D). Null if none.
	 */
	public static SpawnPoint nearestSeller(Player player, int itemId, int maxDistance)
	{
		load();
		final Set<Integer> npcs = _sellers.get(itemId);
		if (npcs == null)
		{
			return null;
		}
		SpawnPoint best = null;
		double bestD = maxDistance;
		for (int npc : npcs)
		{
			for (SpawnPoint p : _spawns.getOrDefault(npc, List.of()))
			{
				final double d = Math.hypot(p.x() - player.getX(), p.y() - player.getY());
				if (d < bestD)
				{
					bestD = d;
					best = p;
				}
			}
		}
		return best;
	}
	
	/** Nearest spawn point of any of the given NPC ids within maxDistance. */
	public static SpawnPoint nearestOf(Player player, Set<Integer> npcIds, int maxDistance)
	{
		return nearestOf(player.getX(), player.getY(), npcIds, maxDistance);
	}
	
	public static SpawnPoint nearestOf(int px, int py, Set<Integer> npcIds, int maxDistance)
	{
		load();
		SpawnPoint best = null;
		double bestD = maxDistance;
		for (int npc : npcIds)
		{
			for (SpawnPoint p : _spawns.getOrDefault(npc, List.of()))
			{
				final double d = Math.hypot(p.x() - px, p.y() - py);
				if (d < bestD)
				{
					bestD = d;
					best = p;
				}
			}
		}
		return best;
	}
	
	public static Set<Integer> merchantIds()
	{
		load();
		return _listsByNpc.keySet();
	}
	
	public static List<SpawnPoint> spawnsOf(int npcId)
	{
		load();
		return _spawns.getOrDefault(npcId, List.of());
	}
	
	/** Nearest merchant NPC (any shop) within maxDistance, for selling. */
	public static SpawnPoint nearestMerchant(Player player, int maxDistance)
	{
		return nearestMerchant(player.getX(), player.getY(), maxDistance);
	}
	
	public static SpawnPoint nearestMerchant(int px, int py, int maxDistance)
	{
		load();
		return nearestOf(px, py, _listsByNpc.keySet(), maxDistance);
	}
	
	/** Live merchant NPC with this id next to the player, or null. */
	public static Merchant liveMerchant(Player player, int npcId)
	{
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, INTERACT_RANGE + 60))
		{
			if ((npc instanceof Merchant m) && (npc.getId() == npcId) && !npc.isDead() && npc.isSpawned() && (player.calculateDistance3D(npc) <= INTERACT_RANGE))
			{
				return m;
			}
		}
		return null;
	}
	
	/** Any live merchant next to the player. */
	public static Merchant liveAnyMerchant(Player player)
	{
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, INTERACT_RANGE + 60))
		{
			if ((npc instanceof Merchant m) && !npc.isDead() && npc.isSpawned() && (player.calculateDistance3D(npc) <= INTERACT_RANGE))
			{
				return m;
			}
		}
		return null;
	}
	
	static double taxRate(Merchant merchant)
	{
		try
		{
			return merchant.getMpc().getCastleTaxRate() + merchant.getMpc().getBaseTaxRate();
		}
		catch (Exception e)
		{
			return 0;
		}
	}
	
	/** Price per unit at this merchant including tax (0 if not sold). */
	public static int unitPrice(Merchant merchant, int itemId)
	{
		final int listId = listFor(merchant.getId(), itemId);
		if (listId < 0)
		{
			return 0;
		}
		final Product p = BuyListData.getInstance().getBuyList(listId).getProductByItemId(itemId);
		int price = p.getPrice();
		if (price <= 0)
		{
			price = p.getItem().getReferencePrice();
		}
		return (int) (price * (1 + taxRate(merchant)));
	}
	
	/**
	 * Buy at a merchant next to the player, through the same checks as the player buy packet: NPC sells the item, stage lock,
	 * stock, weight and capacity, adena. Keeps {@code reserve} adena untouched.
	 * @return how many were bought
	 */
	public static int buy(Player player, Merchant merchant, int itemId, int count, long reserve)
	{
		if ((count <= 0) || (merchant == null) || merchant.isDead() || !merchant.isSpawned() || (player.calculateDistance3D(merchant) > INTERACT_RANGE))
		{
			return 0;
		}
		final int listId = listFor(merchant.getId(), itemId);
		if ((listId < 0) || ServerStage.isShopLocked(itemId, false))
		{
			return 0;
		}
		final Product product = BuyListData.getInstance().getBuyList(listId).getProductByItemId(itemId);
		final ItemTemplate t = product.getItem();
		int n = count;
		if (!t.isStackable())
		{
			n = 1;
		}
		if (product.hasLimitedStock())
		{
			n = (int) Math.min(n, product.getCount());
		}
		final int price = unitPrice(merchant, itemId);
		if (price <= 0)
		{
			return 0;
		}
		final long budget = player.getAdena() - Math.max(0, reserve);
		n = (int) Math.min(n, budget / price);
		if (n <= 0)
		{
			return 0;
		}
		final long weight = (long) n * t.getWeight();
		if ((weight > Integer.MAX_VALUE) || !player.getInventory().validateWeight((int) weight))
		{
			return 0;
		}
		if (!t.isStackable() && !player.getInventory().validateCapacity(1))
		{
			return 0;
		}
		final long total = (long) n * price;
		if ((total > Integer.MAX_VALUE) || !player.reduceAdena(ItemProcessType.BUY, (int) total, merchant, false))
		{
			return 0;
		}
		PhantomEconomy.ADENA_SPENT.addAndGet(total);
		player.getInventory().addItem(ItemProcessType.BUY, itemId, n, player, merchant);
		if (product.hasLimitedStock())
		{
			product.decreaseCount(n);
		}
		final double castle = merchant.getMpc() == null ? 0 : merchant.getMpc().getCastleTaxRate();
		if ((castle > 0) && merchant.getMpc().hasCastle())
		{
			merchant.getMpc().getCastle().addToTreasury((long) (total * castle / (1 + taxRate(merchant))));
		}
		return n;
	}
	
	/** Sell one item stack to a merchant next to the player at the NPC sell price (half the reference price). */
	public static boolean sell(Player player, Merchant merchant, Item item, long count)
	{
		if ((merchant == null) || (item == null) || merchant.isDead() || !merchant.isSpawned() || (player.calculateDistance3D(merchant) > INTERACT_RANGE) || !item.isSellable() || item.isEquipped())
		{
			return false;
		}
		final long n = Math.min(count, item.getCount());
		if (n <= 0)
		{
			return false;
		}
		final long gain = (item.getReferencePrice() / 2) * n;
		if (player.getInventory().destroyItem(ItemProcessType.SELL, item, (int) n, player, merchant) == null)
		{
			return false;
		}
		if (gain > 0)
		{
			player.addAdena(ItemProcessType.SELL, (int) Math.min(gain, Integer.MAX_VALUE), merchant, false);
			PhantomEconomy.ADENA_EARNED_NPC.addAndGet(gain);
		}
		return true;
	}
	
}
