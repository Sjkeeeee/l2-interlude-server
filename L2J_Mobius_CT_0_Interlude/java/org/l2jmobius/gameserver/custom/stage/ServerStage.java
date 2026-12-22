/*
 * Server stages (D -> C -> B -> A -> S) for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.stage;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntConsumer;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.data.xml.EnchantItemData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.zone.ZoneType;
import org.l2jmobius.gameserver.interfaces.ILocational;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureZoneEnter;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.network.serverpackets.ExShowScreenMessage;

/**
 * One server-wide stage (progressive server: D -> C -> B -> A -> S) for every player, phantoms included.<br>
 * A stage sets:
 * <ul>
 * <li>a level cap: experience stops at the last point of the cap level (main and subclass);</li>
 * <li>the highest open item grade: NPC shops and multisells hide higher items, recipes of higher items fail, mob drops and spoil of higher items
 * are removed, higher items cannot be equipped or used (crystals, enchant scrolls, shots and recipes have the grade of what they are for);</li>
 * <li>closed zones (listed by zone id or name, see data/zones/stage_zones.xml): players are sent to town and gatekeepers refuse the teleport;</li>
 * <li>sealed bosses (listed npc ids, plus raid bosses above cap + RaidLevelMargin): they stay in the world but invisible, invulnerable and
 * without AI, and wake up when their stage opens.</li>
 * </ul>
 * The stage is stored in global variables (SERVER_STAGE) and changed by //stage or by StageDates.<br>
 * Other code (phantoms) should use {@link #enabled()}, {@link #current()}, {@link #levelCap()}, {@link #maxGrade()}, {@link #isItemLocked(int)},
 * {@link #isLocationClosed(int, int, int)} and {@link #addStageListener(IntConsumer)}.
 */
public final class ServerStage
{
	private static final Logger LOGGER = Logger.getLogger(ServerStage.class.getName());
	private static final String VAR = "SERVER_STAGE";
	private static final String VAR_AUTO = "SERVER_STAGE_AUTO";
	
	private static final Map<Integer, CrystalType> ITEM_GRADES = new ConcurrentHashMap<>();
	private static volatile Map<Integer, CrystalType> _scrollGrades;
	private static final Map<ZoneType, Integer> ZONE_STAGES = new ConcurrentHashMap<>();
	private static final Set<Npc> SEALED = ConcurrentHashMap.newKeySet();
	private static final List<IntConsumer> LISTENERS = new CopyOnWriteArrayList<>();
	private static volatile int _stage = -1;
	private static boolean _initialized;
	
	private ServerStage()
	{
	}
	
	// ------------------------------------------------------------------ state
	
	public static boolean enabled()
	{
		return ServerStageConfig.ENABLED;
	}
	
	public static int count()
	{
		return ServerStageConfig.NAMES.length;
	}
	
	/** @return the current stage, 0-based (0 = D with the defaults). */
	public static int current()
	{
		if (_stage < 0)
		{
			final int stored = GlobalVariablesManager.getInstance().getInt(VAR, ServerStageConfig.DEFAULT_STAGE);
			_stage = Math.max(0, Math.min(count() - 1, stored));
		}
		return _stage;
	}
	
	public static String name(int stage)
	{
		return ((stage >= 0) && (stage < count())) ? ServerStageConfig.NAMES[stage] : "?";
	}
	
	public static String currentName()
	{
		return name(current());
	}
	
	/** @return the level cap of the current stage, 0 = none (or stages off). */
	public static int levelCap()
	{
		return enabled() ? levelCap(current()) : 0;
	}
	
	public static int levelCap(int stage)
	{
		final int cap = ServerStageConfig.LEVEL_CAPS[stage];
		return (cap <= 0) || (cap >= ExperienceData.getInstance().getMaxLevel()) ? 0 : cap;
	}
	
	/** @return the highest open item grade (S when stages are off). */
	public static CrystalType maxGrade()
	{
		return enabled() ? ServerStageConfig.GRADES[current()] : CrystalType.S;
	}
	
	/**
	 * Called once at startup (after the zones are loaded): zone listeners, date switch.
	 */
	public static synchronized void init()
	{
		if (_initialized || !enabled())
		{
			return;
		}
		_initialized = true;
		ZONE_STAGES.clear();
		for (Map.Entry<String, Integer> e : ServerStageConfig.ZONES.entrySet())
		{
			ZoneType zone = null;
			try
			{
				zone = ZoneManager.getInstance().getZoneById(Integer.parseInt(e.getKey()));
			}
			catch (NumberFormatException ex)
			{
				zone = ZoneManager.getInstance().getZoneByName(e.getKey());
			}
			if (zone == null)
			{
				LOGGER.warning("ServerStage: zone '" + e.getKey() + "' from ZoneStages not found.");
				continue;
			}
			ZONE_STAGES.put(zone, e.getValue());
			zone.addListener(new ConsumerEventListener(zone, EventType.ON_CREATURE_ZONE_ENTER, (OnCreatureZoneEnter event) -> onZoneEnter(event.getCreature(), event.getZone()), ServerStage.class));
		}
		LOGGER.info("ServerStage: stage " + currentName() + " (" + (current() + 1) + "/" + count() + "), level cap " + levelCap() + ", grade " + maxGrade() + ", " + ZONE_STAGES.size() + " stage zones, " + ServerStageConfig.BOSSES.size() + " listed bosses, raid level margin " + ServerStageConfig.RAID_LEVEL_MARGIN + ".");
		if (!ServerStageConfig.DATES.isEmpty())
		{
			checkDates();
			ThreadPool.scheduleAtFixedRate(ServerStage::checkDates, ServerStageConfig.DATE_CHECK_MINUTES * 60000L, ServerStageConfig.DATE_CHECK_MINUTES * 60000L);
		}
	}
	
	/**
	 * StageDates: each date switches the stage once (a GM can still move the stage by hand afterwards).
	 */
	private static void checkDates()
	{
		try
		{
			final LocalDateTime now = LocalDateTime.now();
			int target = -1;
			for (Map.Entry<Integer, LocalDateTime> e : ServerStageConfig.DATES.entrySet())
			{
				if (!e.getValue().isAfter(now))
				{
					target = Math.max(target, e.getKey());
				}
			}
			final int done = GlobalVariablesManager.getInstance().getInt(VAR_AUTO, -1);
			if (target > done)
			{
				GlobalVariablesManager.getInstance().set(VAR_AUTO, target);
				if (target != current())
				{
					LOGGER.info("ServerStage: StageDates -> stage " + name(target) + ".");
					set(target, true);
				}
				else
				{
					GlobalVariablesManager.getInstance().storeMe();
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("ServerStage: date check failed: " + e.getMessage());
		}
	}
	
	/**
	 * Changes the stage: stores it, announces it, wakes up or seals bosses and clears closed zones.
	 * @param stage the 0-based stage
	 * @param announce true to announce to all players
	 */
	public static synchronized void set(int stage, boolean announce)
	{
		final int newStage = Math.max(0, Math.min(count() - 1, stage));
		final int old = current();
		_stage = newStage;
		GlobalVariablesManager.getInstance().set(VAR, newStage);
		GlobalVariablesManager.getInstance().storeMe();
		LOGGER.info("ServerStage: stage " + name(old) + " -> " + name(newStage) + ".");
		if (!enabled())
		{
			return;
		}
		
		final int woken = refreshBosses();
		kickFromClosedZones();
		if (announce && (old != newStage))
		{
			final int cap = levelCap();
			final String text = "Сервер перешёл на стадию " + currentName() + ": " + (cap > 0 ? "кап " + cap + " уровень" : "кап снят") + ", открыт " + gradeText(maxGrade()) + (woken > 0 ? ", проснулись боссы: " + woken : "") + ".";
			World.broadcastToAllOnlinePlayers(text, true);
			if (ServerStageConfig.ANNOUNCE_ON_SCREEN)
			{
				World.broadcastToAllOnlinePlayers(new ExShowScreenMessage("Стадия сервера: " + currentName() + (cap > 0 ? " (кап " + cap + ")" : ""), ExShowScreenMessage.TOP_CENTER, 8000));
			}
		}
		if (old != newStage)
		{
			for (IntConsumer listener : LISTENERS)
			{
				try
				{
					listener.accept(newStage);
				}
				catch (Exception e)
				{
					LOGGER.warning("ServerStage: listener failed: " + e.getMessage());
				}
			}
		}
	}
	
	/**
	 * @param listener called with the new 0-based stage after every change
	 */
	public static void addStageListener(IntConsumer listener)
	{
		LISTENERS.add(listener);
	}
	
	private static String gradeText(CrystalType grade)
	{
		return grade == CrystalType.S ? "весь грейд до S" : (grade == CrystalType.NONE ? "только no-grade" : "грейд до " + grade.name());
	}
	
	public static String status()
	{
		if (!enabled())
		{
			return "Server stages: off (config/Custom/ServerStage.ini Enabled = False).";
		}
		final int cap = levelCap();
		return "Server stage " + currentName() + " (" + (current() + 1) + "/" + count() + "), level cap " + (cap > 0 ? cap : "none") + ", max grade " + maxGrade() + ", sealed bosses " + SEALED.size() + ", closed zones " + closedZoneCount() + ".";
	}
	
	public static String loginText()
	{
		final int cap = levelCap();
		return "Текущая стадия сервера: " + currentName() + (cap > 0 ? " (кап " + cap + ")" : " (без капа)") + ".";
	}
	
	public static void onEnterWorld(Player player)
	{
		if (enabled() && ServerStageConfig.LOGIN_MESSAGE)
		{
			player.sendMessage(loginText());
		}
	}
	
	// ------------------------------------------------------------------ experience
	
	/**
	 * Experience hook (PlayerStat.addExp): cut the gain at the last point of the cap level.
	 * @param player the player
	 * @param value the experience to add
	 * @return the experience that may be added (0 = none)
	 */
	public static long capExp(Player player, long value)
	{
		if ((value <= 0) || !enabled())
		{
			return value;
		}
		final int cap = levelCap();
		if (cap <= 0)
		{
			return value;
		}
		final long max = ExperienceData.getInstance().getExpForLevel(cap + 1) - 1;
		final long exp = player.getExp();
		return exp >= max ? 0 : Math.min(value, max - exp);
	}
	
	// ------------------------------------------------------------------ items
	
	/**
	 * @param itemId an item id
	 * @return the grade of the item: its crystal grade, or for enchant scrolls and recipes the grade of what they enchant / make
	 */
	public static CrystalType itemGrade(int itemId)
	{
		// Not computeIfAbsent: computeGrade can call itemGrade again (recipe -> product), and a nested
		// computeIfAbsent on the same ConcurrentHashMap throws "Recursive update".
		final CrystalType cached = ITEM_GRADES.get(itemId);
		if (cached != null)
		{
			return cached;
		}
		final CrystalType grade = computeGrade(itemId);
		ITEM_GRADES.put(itemId, grade);
		return grade;
	}
	
	private static CrystalType computeGrade(int itemId)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(itemId);
		if (template == null)
		{
			return CrystalType.NONE;
		}
		if (template.getCrystalType() != CrystalType.NONE)
		{
			return template.getCrystalType();
		}
		Map<Integer, CrystalType> scrolls = _scrollGrades;
		if (scrolls == null)
		{
			scrolls = new ConcurrentHashMap<>();
			for (EnchantScroll scroll : EnchantItemData.getInstance().getScrolls())
			{
				if (scroll.getGrade() != null)
				{
					scrolls.put(scroll.getId(), scroll.getGrade());
				}
			}
			_scrollGrades = scrolls;
		}
		final CrystalType scroll = scrolls.get(itemId);
		if (scroll != null)
		{
			return scroll;
		}
		final RecipeList recipe = RecipeData.getInstance().getRecipeByItemId(itemId);
		if ((recipe != null) && (recipe.getItemId() != itemId))
		{
			return itemGrade(recipe.getItemId());
		}
		return CrystalType.NONE;
	}
	
	/**
	 * @param itemId an item id
	 * @return true if the item is above the open grade of the current stage
	 */
	public static boolean isItemLocked(int itemId)
	{
		return enabled() && (itemGrade(itemId).getLevel() > maxGrade().getLevel());
	}
	
	/**
	 * @param grade an item grade
	 * @return the name of the first stage where that grade is open
	 */
	public static String stageForGrade(CrystalType grade)
	{
		for (int i = 0; i < count(); i++)
		{
			if (ServerStageConfig.GRADES[i].getLevel() >= grade.getLevel())
			{
				return name(i);
			}
		}
		return name(count() - 1);
	}
	
	public static String lockedItemText(int itemId)
	{
		final CrystalType grade = itemGrade(itemId);
		return grade.name() + "-грейд откроется на стадии " + stageForGrade(grade) + " (сейчас стадия " + currentName() + ").";
	}
	
	/**
	 * Shop / multisell filter.
	 * @param itemId the item id
	 * @param multisell true for multisell lists
	 * @return true if the item must be hidden / refused
	 */
	public static boolean isShopLocked(int itemId, boolean multisell)
	{
		return (multisell ? ServerStageConfig.LOCK_MULTISELL : ServerStageConfig.LOCK_SHOPS) && isItemLocked(itemId);
	}
	
	/**
	 * Equip / use hook.
	 * @param player the player
	 * @param item the item
	 * @return true if refused (a message was sent)
	 */
	public static boolean refuseItem(Player player, Item item)
	{
		if (!ServerStageConfig.LOCK_ITEMS || (item == null) || item.isEquipped() || (ServerStageConfig.GM_ITEM_BYPASS && player.isGM()) || !isItemLocked(item.getId()))
		{
			return false;
		}
		player.sendMessage("Нельзя использовать: " + lockedItemText(item.getId()));
		return true;
	}
	
	/**
	 * Craft hook (RecipeManager).
	 * @param player the player who asked
	 * @param recipe the recipe
	 * @return true if refused (a message was sent)
	 */
	public static boolean refuseCraft(Player player, RecipeList recipe)
	{
		if (!ServerStageConfig.LOCK_CRAFT || (recipe == null) || !isItemLocked(recipe.getItemId()))
		{
			return false;
		}
		player.sendMessage("Крафт не удался: " + lockedItemText(recipe.getItemId()));
		return true;
	}
	
	/**
	 * Drop / spoil hook (NpcTemplate.calculateDrops): items above the open grade are removed (no replacement).
	 * @param drops the calculated drops (may be null)
	 * @return the same list
	 */
	public static List<ItemHolder> filterDrops(List<ItemHolder> drops)
	{
		if ((drops != null) && !drops.isEmpty() && ServerStageConfig.LOCK_DROPS && enabled())
		{
			drops.removeIf(i -> isItemLocked(i.getId()));
		}
		return drops;
	}
	
	// ------------------------------------------------------------------ zones
	
	private static int closedZoneCount()
	{
		int n = 0;
		for (int s : ZONE_STAGES.values())
		{
			if (s > current())
			{
				n++;
			}
		}
		return n;
	}
	
	/**
	 * @param x x
	 * @param y y
	 * @param z z
	 * @return the name of the stage that opens the closed zone at this point, null if the point is open
	 */
	public static String isLocationClosed(int x, int y, int z)
	{
		if (!enabled())
		{
			return null;
		}
		final int stage = current();
		for (Map.Entry<ZoneType, Integer> e : ZONE_STAGES.entrySet())
		{
			if ((e.getValue() > stage) && e.getKey().isInsideZone(x, y, z))
			{
				return name(e.getValue());
			}
		}
		return null;
	}
	
	/** Check a walking segment against the same stage gates as teleport destinations. */
	public static boolean isPathClosed(ILocational from, ILocational to)
	{
		if (!enabled())
		{
			return false;
		}

		final int stage = current();
		final int x = from.getX();
		final int y = from.getY();
		final int z = from.getZ();
		for (Map.Entry<ZoneType, Integer> e : ZONE_STAGES.entrySet())
		{
			if ((e.getValue() > stage) && e.getKey().getZone().intersectsSegment(x, y, z, to.getX(), to.getY(), to.getZ()))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Teleport hook (gatekeepers).
	 * @param player the player
	 * @param x x
	 * @param y y
	 * @param z z
	 * @return true if refused (a message was sent)
	 */
	public static boolean refuseTeleport(Player player, int x, int y, int z)
	{
		if (player.isGM())
		{
			return false;
		}
		final String opens = isLocationClosed(x, y, z);
		if (opens == null)
		{
			return false;
		}
		player.sendMessage("Эта зона закрыта до стадии " + opens + " (сейчас стадия " + currentName() + ").");
		return true;
	}
	
	private static void onZoneEnter(Creature creature, ZoneType zone)
	{
		if ((creature == null) || !creature.isPlayer() || !enabled())
		{
			return;
		}
		final Integer opens = ZONE_STAGES.get(zone);
		final Player player = creature.asPlayer();
		if ((opens == null) || (opens <= current()) || player.isGM())
		{
			return;
		}
		// Off the zone-revalidation thread, after login / teleport finished.
		ThreadPool.schedule(() -> kick(player, zone), 1000);
	}
	
	private static void kick(Player player, ZoneType zone)
	{
		final Integer opens = ZONE_STAGES.get(zone);
		if ((opens == null) || (opens <= current()) || !player.isOnline() || player.isGM() || !zone.isCharacterInZone(player))
		{
			return;
		}
		player.sendMessage("Эта зона закрыта до стадии " + name(opens) + " (сейчас стадия " + currentName() + "). Возвращаем в город.");
		player.teleToLocation(TeleportWhereType.TOWN);
		if (player.getClient() == null)
		{
			player.onTeleported(); // Client-less players (phantoms) finish the teleport themselves.
		}
	}
	
	private static void kickFromClosedZones()
	{
		for (Map.Entry<ZoneType, Integer> e : ZONE_STAGES.entrySet())
		{
			if (e.getValue() > current())
			{
				for (Player player : e.getKey().getPlayersInside())
				{
					kick(player, e.getKey());
				}
			}
		}
	}
	
	// ------------------------------------------------------------------ bosses
	
	/**
	 * @param npc an npc
	 * @return true if the npc is a boss (or a minion of a boss) that must sleep in the current stage
	 */
	public static boolean isBossSealed(Npc npc)
	{
		if (!enabled())
		{
			return false;
		}
		final Integer opens = ServerStageConfig.BOSSES.get(npc.getId());
		if (opens != null)
		{
			return opens > current();
		}
		if (npc.isMonster() && (npc.asMonster().getLeader() != null))
		{
			return SEALED.contains(npc.asMonster().getLeader());
		}
		if ((ServerStageConfig.RAID_LEVEL_MARGIN >= 0) && npc.isRaid() && !npc.isRaidMinion())
		{
			final int cap = levelCap();
			return (cap > 0) && (npc.getLevel() > (cap + ServerStageConfig.RAID_LEVEL_MARGIN));
		}
		return false;
	}
	
	/**
	 * Spawn hook (Npc.onSpawn).
	 * @param npc the spawned npc
	 */
	public static void onNpcSpawn(Npc npc)
	{
		if (enabled() && (npc.isRaid() || npc.isRaidMinion() || ServerStageConfig.BOSSES.containsKey(npc.getId()) || (npc.isMonster() && (npc.asMonster().getLeader() != null))) && isBossSealed(npc))
		{
			seal(npc);
		}
	}
	
	public static boolean isSealed(Npc npc)
	{
		return SEALED.contains(npc);
	}
	
	private static void seal(Npc npc)
	{
		if (!SEALED.add(npc))
		{
			return;
		}
		// The npc keeps the state its scripts set (and set while it sleeps): e.g. an immobile Core, a sleeping Antharas, Queen Ant larva.
		npc.stageSeal();
	}
	
	private static void unseal(Npc npc)
	{
		if (!SEALED.remove(npc))
		{
			return;
		}
		npc.stageUnseal();
	}
	
	/**
	 * Re-checks every sealed boss and every boss in the world after a stage change.
	 * @return the number of bosses (not minions) woken up
	 */
	private static int refreshBosses()
	{
		int woken = 0;
		// Leaders first, then minions (a minion follows its leader).
		final Collection<Npc> sealed = new ArrayList<>(SEALED);
		for (int pass = 0; pass < 2; pass++)
		{
			for (Npc npc : sealed)
			{
				final boolean minion = npc.isMonster() && (npc.asMonster().getLeader() != null);
				if ((minion == (pass == 1)) && SEALED.contains(npc))
				{
					if (npc.isDecayed() || !npc.isSpawned())
					{
						SEALED.remove(npc);
					}
					else if (!isBossSealed(npc))
					{
						unseal(npc);
						if (!minion)
						{
							woken++;
						}
					}
				}
			}
		}
		// Bosses that became locked again (a GM moved the stage back).
		for (WorldObject object : World.getVisibleObjects())
		{
			if (object.isNpc() && !SEALED.contains(object))
			{
				final Npc npc = object.asNpc();
				if (!npc.isDead() && (npc.isRaid() || npc.isRaidMinion() || ServerStageConfig.BOSSES.containsKey(npc.getId())) && isBossSealed(npc))
				{
					seal(npc);
				}
			}
		}
		return woken;
	}
}
