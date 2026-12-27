/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.ConfigReader;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomOlympiadTactics;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSiegeTactics;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.instance.Artefact;
import org.l2jmobius.gameserver.entity.actor.instance.Defender;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.GrandBossManager;
import org.l2jmobius.gameserver.managers.RaidBossSpawnManager;
import org.l2jmobius.gameserver.managers.SiegeManager;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.olympiad.Olympiad;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Siege;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillUseHolder;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;

/**
 * Endgame life of the phantoms, behind Phantom.ini toggles: raid parties and epic groups, purchases from live players' stores, castle sieges,
 * the olympiad and clan level-ups with the real requirements. One coordinator tick (its own thread) forms groups and offers activities
 * ({@link PhantomTask}); the activities run on the shared brain tick.
 */
public final class PhantomEndgame
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEndgame.class.getName());
	
	// ------------------------------------------------------------------ config (Phantom.ini, "endgame" section)
	public static boolean RAID_ENABLED;
	public static int RAID_CHECK_SEC;
	public static int RAID_CHANCE_PERCENT;
	public static int RAID_MAX_GROUPS;
	public static int RAID_PARTY_MIN;
	public static int RAID_PARTY_SIZE;
	public static int RAID_MIN_LEVEL;
	public static int RAID_LEVEL_BELOW;
	public static int RAID_LEVEL_ABOVE;
	public static boolean RAID_REQUIRE_HEALER;
	public static int RAID_MAX_MINUTES;
	public static int RAID_WIPE_PERCENT;
	public static boolean EPIC_ENABLED;
	public static Set<Integer> EPIC_BOSSES = Set.of();
	public static int EPIC_PARTIES;
	public static int RAID_PARTIES;
	public static int[] CLAN_MIN_MEMBERS = {5, 8, 11, 14, 17};
	public static boolean MARKET_ENABLED;
	public static int MARKET_BUY_PERCENT;
	public static int MARKET_MAX_CONSUMABLE;
	public static int MARKET_MAX_MATERIAL;
	public static int MARKET_MAX_GEAR;
	public static int MARKET_KEEP_ADENA_PERCENT;
	public static boolean SIEGE_ENABLED;
	public static int SIEGE_REGISTER_PERCENT;
	public static int SIEGE_DEFEND_PERCENT;
	public static int SIEGE_MIN_LEVEL;
	public static int SIEGE_MAX_PHANTOMS;
	public static boolean OLY_ENABLED;
	public static int OLY_REGISTER_PERCENT;
	public static int OLY_MIN_LEVEL;
	public static boolean CLAN_QUEST_ITEMS;
	
	static void load(ConfigReader c)
	{
		RAID_ENABLED = c.getBoolean("RaidEnabled", true);
		RAID_CHECK_SEC = Math.max(10, c.getInt("RaidCheckSec", 60));
		RAID_CHANCE_PERCENT = c.getInt("RaidChancePercent", 35);
		RAID_MAX_GROUPS = c.getInt("RaidMaxGroups", 3);
		RAID_PARTY_MIN = Math.max(2, c.getInt("RaidPartyMin", 5));
		RAID_PARTY_SIZE = Math.max(RAID_PARTY_MIN, Math.min(9, c.getInt("RaidPartySize", 9)));
		RAID_MIN_LEVEL = c.getInt("RaidMinLevel", 20);
		RAID_LEVEL_BELOW = c.getInt("RaidLevelBelow", -3);
		// Interlude raid curse: more than 8 levels above the boss.
		RAID_LEVEL_ABOVE = Math.min(8, c.getInt("RaidLevelAbove", 8));
		RAID_REQUIRE_HEALER = c.getBoolean("RaidRequireHealer", true);
		RAID_MAX_MINUTES = c.getInt("RaidMaxMinutes", 20);
		RAID_WIPE_PERCENT = c.getInt("RaidWipePercent", 40);
		EPIC_ENABLED = c.getBoolean("EpicEnabled", true);
		final Set<Integer> epics = ConcurrentHashMap.newKeySet();
		for (String s : c.getString("EpicBosses", "29001,29006,29014,29022").split(","))
		{
			try
			{
				epics.add(Integer.parseInt(s.trim()));
			}
			catch (NumberFormatException e)
			{
				// Skip.
			}
		}
		EPIC_BOSSES = epics;
		EPIC_PARTIES = Math.max(2, c.getInt("EpicParties", 3));
		RAID_PARTIES = Math.max(1, c.getInt("RaidParties", 2));
		final String[] mm = c.getString("ClanLevelUpMinMembers", "5,8,11,14,17").split(",");
		final int[] mins = new int[mm.length];
		for (int i = 0; i < mm.length; i++)
		{
			try
			{
				mins[i] = Integer.parseInt(mm[i].trim());
			}
			catch (NumberFormatException e)
			{
				mins[i] = 0;
			}
		}
		CLAN_MIN_MEMBERS = mins;
		MARKET_ENABLED = c.getBoolean("MarketBuyEnabled", true);
		MARKET_BUY_PERCENT = c.getInt("MarketBuyPercent", 40);
		MARKET_MAX_CONSUMABLE = c.getInt("MarketMaxPriceConsumable", 110);
		MARKET_MAX_MATERIAL = c.getInt("MarketMaxPriceMaterial", 140);
		MARKET_MAX_GEAR = c.getInt("MarketMaxPriceGear", 90);
		MARKET_KEEP_ADENA_PERCENT = c.getInt("MarketKeepAdenaPercent", 40);
		SIEGE_ENABLED = c.getBoolean("SiegeEnabled", true);
		SIEGE_REGISTER_PERCENT = c.getInt("SiegeRegisterPercent", 20);
		SIEGE_DEFEND_PERCENT = c.getInt("SiegeDefendPercent", 30);
		SIEGE_MIN_LEVEL = c.getInt("SiegeMinLevel", 30);
		SIEGE_MAX_PHANTOMS = c.getInt("SiegeMaxPhantoms", 60);
		OLY_ENABLED = c.getBoolean("OlympiadEnabled", true);
		OLY_REGISTER_PERCENT = c.getInt("OlympiadRegisterPercent", 30);
		OLY_MIN_LEVEL = c.getInt("OlympiadMinLevel", 76);
		CLAN_QUEST_ITEMS = c.getBoolean("ClanQuestItems", true);
	}
	
	// ------------------------------------------------------------------ stats
	public static final AtomicLong RAIDS = new AtomicLong();
	public static final AtomicLong RAID_KILLS = new AtomicLong();
	public static final AtomicLong RAID_WIPES = new AtomicLong();
	public static final AtomicLong EPICS = new AtomicLong();
	public static final AtomicLong MARKET_BUYS = new AtomicLong();
	public static final AtomicLong SIEGE_REGS = new AtomicLong();
	public static final AtomicLong SIEGE_JOINS = new AtomicLong();
	public static final AtomicLong SEAL_ATTEMPTS = new AtomicLong();
	public static final AtomicLong OLY_REGS = new AtomicLong();
	
	private static final List<RaidGroup> RAIDS_ACTIVE = new java.util.concurrent.CopyOnWriteArrayList<>();
	private static final Map<Integer, Long> MARKET_TRIED = new ConcurrentHashMap<>();
	private static volatile boolean _started;
	
	private PhantomEndgame()
	{
	}
	
	static synchronized void start()
	{
		if (_started)
		{
			return;
		}
		_started = true;
		ThreadPool.scheduleAtFixedRate(() -> safe(() -> raidTick(false, 0)), 120_000L, RAID_CHECK_SEC * 1000L);
		ThreadPool.scheduleAtFixedRate(() -> safe(() -> marketTick(false)), 75_000L, 60_000L);
		ThreadPool.scheduleAtFixedRate(() -> safe(PhantomEndgame::siegeTick), 100_000L, 60_000L);
		ThreadPool.scheduleAtFixedRate(() -> safe(() -> olympiadTick(false)), 110_000L, 120_000L);
	}
	
	private static void safe(Runnable r)
	{
		if (!PhantomManager.getInstance().isInitialized())
		{
			return;
		}
		try
		{
			r.run();
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: endgame tick error: " + e);
		}
	}
	
	public static String stats()
	{
		return "Endgame: raids=" + RAIDS.get() + " (active " + RAIDS_ACTIVE.size() + ", kills " + RAID_KILLS.get() + ", wipes " + RAID_WIPES.get() + ", epics " + EPICS.get() + ") marketBuys=" + MARKET_BUYS.get() + " siegeRegs=" + SIEGE_REGS.get() + " siegeJoins=" + SIEGE_JOINS.get() + " sealAttempts=" + SEAL_ATTEMPTS.get() + " olyRegs=" + OLY_REGS.get();
	}
	
	public static List<String> raidSummary()
	{
		final List<String> list = new ArrayList<>();
		for (RaidGroup g : RAIDS_ACTIVE)
		{
			list.add(g.describe());
		}
		return list;
	}
	
	private static List<PhantomBrain> freeBrains()
	{
		final List<PhantomBrain> list = new ArrayList<>();
		for (PhantomBrain b : PhantomManager.getInstance().getActive())
		{
			if (b.isFree())
			{
				list.add(b);
			}
		}
		Collections.shuffle(list);
		return list;
	}
	
	private static boolean isHealer(Player p)
	{
		return "healer".equals(PhantomGear.archetype(p));
	}
	
	// ================================================================== raids
	
	/**
	 * Form raid parties for bosses of their level.
	 * @param force GM test: ignore the chance
	 * @param onlyBoss GM test: only this npc id (0 = any)
	 * @return what happened
	 */
	public static String raidTick(boolean force, int onlyBoss)
	{
		if (!RAID_ENABLED && !force)
		{
			return "raids off";
		}
		RAIDS_ACTIVE.removeIf(RaidGroup::isOver);
		if ((RAIDS_ACTIVE.size() >= RAID_MAX_GROUPS) && !force)
		{
			return "max groups";
		}
		if (!force && (Rnd.get(100) >= RAID_CHANCE_PERCENT))
		{
			return "chance";
		}
		final List<Npc> bosses = new ArrayList<>();
		for (RaidBoss boss : RaidBossSpawnManager.getInstance().getBosses().values())
		{
			bosses.add(boss);
		}
		if (EPIC_ENABLED || (force && (onlyBoss != 0)))
		{
			for (int id : EPIC_BOSSES)
			{
				final Npc boss = GrandBossManager.getInstance().getBoss(id);
				if ((boss != null) && (GrandBossManager.getInstance().getStatus(id) == 0))
				{
					bosses.add(boss);
				}
			}
		}
		Collections.shuffle(bosses);
		final List<PhantomBrain> free = freeBrains();
		for (Npc boss : bosses)
		{
			if ((onlyBoss != 0) && (boss.getId() != onlyBoss))
			{
				continue;
			}
			if ((boss == null) || boss.isDead() || !boss.isSpawned() || boss.isInCombat() || (boss.getCurrentHp() < boss.getMaxHp()) || !isRaidStageOpen(boss) || isTargeted(boss))
			{
				continue;
			}
			final boolean epic = EPIC_BOSSES.contains(boss.getId());
			final int lvl = boss.getLevel();
			final List<PhantomBrain> pool = new ArrayList<>();
			for (PhantomBrain b : free)
			{
				final int pl = b.getPlayer().getLevel();
				if ((pl >= RAID_MIN_LEVEL) && (pl >= (lvl - RAID_LEVEL_BELOW)) && (pl <= (lvl + RAID_LEVEL_ABOVE)))
				{
					pool.add(b);
				}
			}
			final List<List<PhantomBrain>> parties = compose(pool, epic ? EPIC_PARTIES : RAID_PARTIES);
			if (parties.isEmpty() || (epic && (parties.size() < 2)))
			{
				continue;
			}
			final RaidGroup group = new RaidGroup(boss, parties, epic);
			if (group.members.size() < RAID_PARTY_MIN)
			{
				group.cancel();
				continue;
			}
			RAIDS_ACTIVE.add(group);
			RAIDS.incrementAndGet();
			if (epic)
			{
				EPICS.incrementAndGet();
			}
			free.removeAll(group.members);
			LOGGER.info("Phantoms: raid group of " + group.members.size() + " (" + parties.size() + " parties) -> " + boss.getName() + " lv" + lvl);
			return "raid " + boss.getName() + " lv" + lvl + " with " + group.members.size();
		}
		return "no boss/party match (free " + free.size() + ")";
	}

	private static boolean isRaidStageOpen(Npc boss)
	{
		return !ServerStage.isSealed(boss) && !ServerStage.isBossSealed(boss) && (ServerStage.isLocationClosed(boss.getX(), boss.getY(), boss.getZ()) == null);
	}
	
	private static boolean isTargeted(Npc boss)
	{
		for (RaidGroup g : RAIDS_ACTIVE)
		{
			if ((g.boss == boss) && !g.isOver())
			{
				return true;
			}
		}
		return false;
	}
	
	private static boolean isRaidBuffer(Player player)
	{
		final PlayerClass pc = player.getPlayerClass();
		return pc.equalsOrChildOf(PlayerClass.PROPHET) || pc.equalsOrChildOf(PlayerClass.WARCRYER) || pc.equalsOrChildOf(PlayerClass.OVERLORD) || pc.equalsOrChildOf(PlayerClass.SWORDSINGER) || pc.equalsOrChildOf(PlayerClass.BLADEDANCER);
	}

	/** Give each party a healer, a tank and a buffer when those roles are available. */
	private static List<List<PhantomBrain>> compose(List<PhantomBrain> pool, int partyCount)
	{
		final List<PhantomBrain> healers = new ArrayList<>();
		final List<PhantomBrain> tanks = new ArrayList<>();
		final List<PhantomBrain> buffers = new ArrayList<>();
		final List<PhantomBrain> dds = new ArrayList<>();
		for (PhantomBrain b : pool)
		{
			final String a = PhantomGear.archetype(b.getPlayer());
			if (a.equals("healer"))
			{
				healers.add(b);
			}
			else if (a.equals("tank"))
			{
				tanks.add(b);
			}
			else if (isRaidBuffer(b.getPlayer()))
			{
				buffers.add(b);
			}
			else
			{
				dds.add(b);
			}
		}
		final List<List<PhantomBrain>> parties = new ArrayList<>();
		for (int i = 0; i < partyCount; i++)
		{
			final List<PhantomBrain> party = new ArrayList<>();
			if (!healers.isEmpty())
			{
				party.add(healers.remove(0));
			}
			else if (RAID_REQUIRE_HEALER)
			{
				break;
			}
			if ((party.size() < RAID_PARTY_SIZE) && !tanks.isEmpty())
			{
				party.add(tanks.remove(0));
			}
			if ((party.size() < RAID_PARTY_SIZE) && !buffers.isEmpty())
			{
				party.add(buffers.remove(0));
			}
			if ((party.size() < RAID_PARTY_SIZE) && (healers.size() > (partyCount - i - 1)))
			{
				party.add(healers.remove(0));
			}
			while ((party.size() < RAID_PARTY_SIZE) && !dds.isEmpty())
			{
				party.add(dds.remove(0));
			}
			while ((party.size() < RAID_PARTY_SIZE) && (buffers.size() > (partyCount - i - 1)))
			{
				party.add(buffers.remove(0));
			}
			while ((party.size() < RAID_PARTY_SIZE) && (tanks.size() > (partyCount - i - 1)))
			{
				party.add(tanks.remove(0));
			}
			if (party.size() < RAID_PARTY_MIN)
			{
				break;
			}
			parties.add(party);
		}
		return parties;
	}
	
	/** One raid (or epic) attempt: parties gather at the boss, fight, loot, go home; retreat when wiped or out of time. */
	static final class RaidGroup
	{
		final Npc boss;
		final boolean epic;
		final List<PhantomBrain> members = new java.util.concurrent.CopyOnWriteArrayList<>();
		final List<List<PhantomBrain>> parties;
		final int initial;
		final long startedAt = System.currentTimeMillis();
		final Location gather;
		volatile boolean partiesMade;
		final Set<PhantomBrain> arrived = ConcurrentHashMap.newKeySet();
		volatile long engageAt;
		volatile long nextLog;
		volatile int deaths;
		volatile long lootUntil;
		volatile boolean over;
		volatile String result = "running";
		
		RaidGroup(Npc boss, List<List<PhantomBrain>> parties, boolean epic)
		{
			this.boss = boss;
			this.epic = epic;
			this.parties = parties;
			final Location base = boss.getSpawn() != null ? new Location(boss.getSpawn().getX(), boss.getSpawn().getY(), boss.getSpawn().getZ()) : new Location(boss.getX(), boss.getY(), boss.getZ());
			gather = PhantomManager.randomPointNear(base, 900);
			for (List<PhantomBrain> party : parties)
			{
				for (PhantomBrain b : party)
				{
					if (b.offerTask(new RaidTask(this)))
					{
						members.add(b);
					}
				}
			}
			initial = members.size();
		}

		Player tank()
		{
			for (PhantomBrain member : members)
			{
				final Player player = member.getPlayer();
				if (!player.isDead() && "tank".equals(PhantomGear.archetype(player)) && (player.getKnownSkill(PhantomGear.AGGRESSION_SKILL_ID) != null))
				{
					return player;
				}
			}
			return null;
		}

		Monster engagedMinion()
		{
			if (!(boss instanceof Monster monster) || !monster.hasMinions())
			{
				return null;
			}
			Monster weakest = null;
			for (Monster minion : monster.getMinionList().getSpawnedMinions())
			{
				if (minion.isSpawned() && !minion.isDead() && (minion.calculateDistance2D(boss) < 900) && (minion.getMostHated() instanceof Player) && ((weakest == null) || (minion.getCurrentHp() < weakest.getCurrentHp())))
				{
					weakest = minion;
				}
			}
			return weakest;
		}

		boolean isBeingHealed(Player ally)
		{
			for (PhantomBrain member : members)
			{
				final Player caster = member.getPlayer();
				final SkillUseHolder casting = caster.getCurrentSkill();
				if ((casting != null) && caster.isCastingNow() && (caster.getTarget() == ally) && casting.getSkill().hasEffectType(EffectType.HEAL))
				{
					return true;
				}
			}
			return false;
		}
		
		void cancel()
		{
			over = true;
			result = "cancelled";
		}
		
		boolean isOver()
		{
			return over;
		}
		
		String describe()
		{
			return boss.getName() + " lv" + boss.getLevel() + (epic ? " (epic)" : "") + ": " + members.size() + "/" + initial + " alive, boss HP " + (int) ((boss.getCurrentHp() * 100) / boss.getMaxHp()) + "%, " + ((System.currentTimeMillis() - startedAt) / 1000) + " s, " + result;
		}
		
		/** Run by the first member on the brain thread: parties are made there (no party changes from another thread). */
		void makeParties()
		{
			if (partiesMade)
			{
				return;
			}
			partiesMade = true;
			for (List<PhantomBrain> list : parties)
			{
				final List<PhantomBrain> in = new ArrayList<>();
				for (PhantomBrain b : list)
				{
					if (members.contains(b) && !b.getPlayer().isInParty())
					{
						in.add(b);
					}
				}
				if (in.size() < 2)
				{
					continue;
				}
				final Player leader = in.get(0).getPlayer();
				final Party party = new Party(leader, PartyDistributionType.RANDOM);
				leader.setParty(party);
				for (int i = 1; i < in.size(); i++)
				{
					in.get(i).getPlayer().joinParty(party);
				}
			}
			final PhantomBrain first = members.isEmpty() ? null : members.get(0);
			if (first != null)
			{
				PhantomParty.partyLine(first.getPlayer(), PhantomChat.has("raid_go") ? "raid_go" : "party_go");
			}
		}
		
		void update(long now)
		{
			if (over)
			{
				return;
			}
			if (epic && !isRaidStageOpen(boss))
			{
				lootUntil = 0;
				result = "stage sealed, retreat";
				over = true;
				LOGGER.info("Phantoms: epic raid on " + boss.getName() + " ended when the stage closed");
				return;
			}
			if (boss.isDead() || !boss.isSpawned())
			{
				if (lootUntil == 0)
				{
					lootUntil = now + 30_000;
					result = "boss killed";
					RAID_KILLS.incrementAndGet();
					LOGGER.info("Phantoms: raid " + boss.getName() + " killed by phantoms (" + members.size() + "/" + initial + " alive)");
					if (!members.isEmpty())
					{
						PhantomParty.partyLine(members.get(0).getPlayer(), "raid_win");
					}
				}
				else if (now > lootUntil)
				{
					over = true;
				}
				return;
			}
			if (now > nextLog)
			{
				nextLog = now + 20_000;
				final StringBuilder sb = new StringBuilder("Phantoms: raid ").append(describe()).append(" |");
				for (PhantomBrain m : members)
				{
					final Player mp = m.getPlayer();
					sb.append(' ').append(PhantomGear.archetype(mp).charAt(0)).append(mp.getLevel()).append(" hp").append((int) ((mp.getCurrentHp() * 100) / mp.getMaxHp())).append(" mp").append((int) ((mp.getCurrentMp() * 100) / Math.max(1, mp.getMaxMp()))).append(" d").append((int) mp.calculateDistance2D(boss)).append(' ').append(mp.getAI().getIntention()).append(mp.getTarget() == boss ? "@B" : (mp.getTarget() instanceof Npc n ? "@" + n.getId() : ""));
				}
				LOGGER.info(sb.toString());
			}
			if ((members.size() * 100) < (initial * RAID_WIPE_PERCENT))
			{
				over = true;
				result = "wiped, retreat";
				RAID_WIPES.incrementAndGet();
				LOGGER.info("Phantoms: raid on " + boss.getName() + " wiped (" + members.size() + "/" + initial + "), boss HP " + (int) ((boss.getCurrentHp() * 100) / boss.getMaxHp()) + "%, retreat");
				if (!members.isEmpty())
				{
					PhantomParty.partyLine(members.get(0).getPlayer(), "raid_wipe");
				}
			}
			else if ((now - startedAt) > (RAID_MAX_MINUTES * 60_000L))
			{
				over = true;
				result = "timeout, retreat";
			}
		}
	}
	
	static final class RaidTask extends PhantomTask
	{
		private final RaidGroup _group;
		private boolean _arrived;
		private long _teleportAt;
		
		RaidTask(RaidGroup group)
		{
			_group = group;
		}
		
		@Override
		public String name()
		{
			return (_group.epic ? "epic " : "raid ") + _group.boss.getName();
		}
		
		@Override
		public int thinkDelayMs()
		{
			return Rnd.get(400, 800);
		}
		
		@Override
		public boolean think(PhantomBrain b, long now)
		{
			final RaidGroup g = _group;
			g.makeParties();
			g.update(now);
			if (g.over && (g.lootUntil == 0))
			{
				return false; // wiped or timeout: escape
			}
			final Player p = b.getPlayer();
			if (!_arrived)
			{
				// Gatekeeper and a short run in real life; here a teleport to the gathering point, a little apart from each other.
				if (_teleportAt == 0)
				{
					_teleportAt = now + Rnd.get(1000, 8000);
					return true;
				}
				if (now < _teleportAt)
				{
					return true;
				}
				b.travelTo(PhantomManager.randomPointNear(g.gather, 150));
				_arrived = true;
				g.arrived.add(b);
				return true;
			}
			if ((p.calculateDistance2D(g.gather) > 6000) && (p.calculateDistance2D(g.boss) > 6000))
			{
				_arrived = false; // the teleport did not happen (busy at that moment): try again
				_teleportAt = 0;
				g.arrived.remove(b);
				return true;
			}
			b.survive();
			// Gather and buff for up to 45 s before the tank pulls.
			if (g.engageAt == 0)
			{
				if (((g.arrived.size() >= g.members.size()) && ((now - g.startedAt) > 35_000)) || ((now - g.startedAt) > 45_000))
				{
					g.engageAt = now + 5000;
				}
				else
				{
					// Buffs like a party before a boss: own self buffs, then party buffs, chants and buffs on each mate.
					if (!p.isCastingNow())
					{
						Skill buff = PhantomGear.missingSelfBuff(p);
						Player on = p;
						if (buff == null)
						{
							for (PhantomBrain m : g.members)
							{
								final Player mp = m.getPlayer();
								if ((mp.getParty() == p.getParty()) && (p.calculateDistance2D(mp) < 600))
								{
									buff = PhantomGear.missingBuffFor(p, mp);
									if (buff != null)
									{
										on = mp;
										break;
									}
								}
							}
						}
						if (buff != null)
						{
							p.setTarget(on);
							p.useMagic(buff, false, false);
						}
					}
					return true;
				}
			}
			final boolean mainTank = p == g.tank();
			if ((now < g.engageAt) && !mainTank && (b.attackerMob() == null))
			{
				return true;
			}
			if (g.lootUntil > 0)
			{
				if (now > g.lootUntil)
				{
					return false;
				}
				return loot(b) || true;
			}
			final Npc boss = g.boss;
			if (p.isCastingNow())
			{
				return true;
			}
			if (isHealer(p))
			{
				Player hurt = null;
				Skill heal = null;
				double low = 0.75;
				for (PhantomBrain m : g.members)
				{
					final Player mate = m.getPlayer();
					final double hp = mate.getCurrentHp() / mate.getMaxHp();
					if (!mate.isDead() && (hp < low))
					{
						final Skill available = PhantomGear.raidHeal(p, mate);
						if ((available != null) && ((hp < 0.3) || !g.isBeingHealed(mate)))
						{
							low = hp;
							hurt = mate;
							heal = available;
						}
					}
				}
				if (heal != null)
				{
					p.setTarget(hurt);
					if (p.useMagic(heal, false, true))
					{
						return true;
					}
				}
			}
			if (mainTank && (boss instanceof Attackable attackable) && (attackable.getMostHated() != p))
			{
				final Skill aggression = PhantomGear.raidAggression(p);
				if (aggression != null)
				{
					b.walker().clear();
					p.setTarget(boss);
					if (p.useMagic(aggression, false, false))
					{
						return true;
					}
				}
			}
			// The main tank holds the boss while the rest focus the same engaged minion.
			final Monster minion = mainTank ? null : g.engagedMinion();
			final Creature target = minion == null ? boss : minion;
			if (p.calculateDistance2D(target) > 900)
			{
				b.goTo(new Location(target.getX(), target.getY(), target.getZ()));
				return true;
			}
			b.walker().clear();
			if (isHealer(p) && ((p.getCurrentMp() / p.getMaxMp()) < 0.5))
			{
				return true; // healers keep their mana for heals
			}
			b.fight(target);
			return true;
		}
		
		private boolean loot(PhantomBrain b)
		{
			final Player p = b.getPlayer();
			if (p.getAI().getIntention() == org.l2jmobius.gameserver.ai.Intention.PICK_UP)
			{
				return true;
			}
			Item best = null;
			double bestDist = Double.MAX_VALUE;
			for (Item item : World.getVisibleObjectsInRange(p, Item.class, 1200))
			{
				if (item.isSpawned() && item.getDropProtection().tryPickUp(p))
				{
					final double d = p.calculateDistance2D(item);
					if (d < bestDist)
					{
						bestDist = d;
						best = item;
					}
				}
			}
			if (best == null)
			{
				return false;
			}
			b.countPickup();
			p.getAI().setIntentionPickUp(best);
			return true;
		}
		
		@Override
		public void onDeath(PhantomBrain b)
		{
			_group.deaths++;
			end(b);
		}
		
		@Override
		public void end(PhantomBrain b)
		{
			_group.members.remove(b);
			_group.arrived.remove(b);
			if (b.getPlayer().isInParty())
			{
				PhantomParty.leave(b.getPlayer(), _group.lootUntil > 0);
			}
		}
	}
	
	// ================================================================== market: phantoms buy from live players' stores

	private record MarketListing(Player seller, TradeItem item, PhantomEconomy.Category category)
	{
	}
	
	/**
	 * @param force GM test: every store, no chance roll
	 * @return what happened
	 */
	public static String marketTick(boolean force)
	{
		if (!MARKET_ENABLED && !force)
		{
			return "market off";
		}
		final long now = System.currentTimeMillis();
		MARKET_TRIED.values().removeIf(t -> t < now);
		final boolean compareWeaponOffers = PhantomConfig.LIFE_GOALS_ENABLED;
		final List<MarketListing> weaponOffers = compareWeaponOffers ? new ArrayList<>() : List.of();
		int offers = 0;
		for (Player store : World.getPlayers())
		{
			if (PhantomManager.isPhantom(store) || (store.getPrivateStoreType() != PrivateStoreType.SELL) || (store.getSellList() == null))
			{
				continue;
			}
			if (!force && (Rnd.get(100) >= MARKET_BUY_PERCENT))
			{
				continue;
			}
			for (TradeItem ti : store.getSellList().getItems())
			{
				final Long tried = MARKET_TRIED.get(ti.getObjectId());
				if ((tried != null) && !force)
				{
					continue;
				}
				final int itemId = ti.getItem().getId();
				if (ServerStage.isItemLocked(itemId))
				{
					continue;
				}
				final PhantomEconomy.Category cat = PhantomEconomy.category(itemId);
				final int maxPercent = switch (cat)
				{
					case CONSUMABLE -> MARKET_MAX_CONSUMABLE;
					case MATERIAL -> MARKET_MAX_MATERIAL;
					case GEAR -> MARKET_MAX_GEAR;
					default -> 0;
				};
				final long ref = PhantomEconomy.basePrice(itemId);
				if ((maxPercent <= 0) || ((ti.getPrice() * 100L) > (ref * maxPercent)))
				{
					MARKET_TRIED.put(ti.getObjectId(), now + 600_000);
					continue;
				}
				if (offerMarketListing(store, ti, cat, false, now))
				{
					offers++;
				}
				else if (compareWeaponOffers && (cat == PhantomEconomy.Category.GEAR))
				{
					weaponOffers.add(new MarketListing(store, ti, cat));
				}
			}
		}
		if (!weaponOffers.isEmpty())
		{
			weaponOffers.sort(Comparator.comparingInt(listing -> listing.item().getPrice()));
			for (MarketListing listing : weaponOffers)
			{
				if (offerMarketListing(listing.seller(), listing.item(), listing.category(), true, now))
				{
					offers++;
				}
			}
		}
		return "market offers " + offers;
	}

	private static boolean offerMarketListing(Player seller, TradeItem item, PhantomEconomy.Category category, boolean weaponGoal, long now)
	{
		for (PhantomBrain brain : PhantomManager.getInstance().getActive())
		{
			final Player buyer = brain.getPlayer();
			if (!brain.isFree() || (brain.getState() != PhantomBrain.State.TOWN) || (buyer.getInstanceId() != seller.getInstanceId())
				|| (buyer.calculateDistance2D(seller) > 4000))
			{
				continue;
			}
			final PhantomLifeGoals.Goal goal = currentWeaponGoal(buyer);
			final boolean saving = (goal != null) && goal.active();
			if ((saving != weaponGoal) || alreadyOwnsGoalItem(buyer, goal, item.getItem().getId()))
			{
				continue;
			}
			if (weaponGoal)
			{
				PhantomLifeGoals.getInstance().observePrice(buyer.getObjectId(), item.getItem().getId(), item.getPrice(), now);
			}
			final int count = wanted(buyer, item, category, saving ? goal : null);
			if ((count > 0) && brain.offerTask(new MarketTask(seller, item.getObjectId(), item.getItem().getId(), count, item.getPrice())))
			{
				MARKET_TRIED.put(item.getObjectId(), now + 300_000);
				return true;
			}
		}
		return false;
	}

	private static PhantomLifeGoals.Goal currentWeaponGoal(Player player)
	{
		final PhantomLifeGoals.Goal goal = PhantomConfig.LIFE_GOALS_ENABLED ? PhantomLifeGoals.getInstance().get(player.getObjectId()) : null;
		return (goal != null) && (goal.stage() == ServerStage.current()) && (goal.classId() == player.getPlayerClass().getId()) ? goal : null;
	}

	private static boolean alreadyOwnsGoalItem(Player player, PhantomLifeGoals.Goal goal, int itemId)
	{
		return (goal != null) && (goal.itemId() == itemId) && (player.getInventory().getItemByItemId(itemId) != null);
	}
	
	/** @return how many the phantom would buy (0 = not interested or cannot afford) */
	private static int wanted(Player p, TradeItem ti, PhantomEconomy.Category cat, PhantomLifeGoals.Goal goal)
	{
		if (goal != null)
		{
			return goal.permits(ti.getItem().getId(), ti.getPrice(), p.getAdena(), ((long) p.getAdena() * MARKET_KEEP_ADENA_PERCENT) / 100) ? 1 : 0;
		}
		final long spend = ((long) p.getAdena() * (100 - MARKET_KEEP_ADENA_PERCENT)) / 100;
		if (ti.getPrice() <= 0)
		{
			return 0;
		}
		final long affordable = spend / ti.getPrice();
		if (affordable <= 0)
		{
			return 0;
		}
		switch (cat)
		{
			case GEAR:
			{
				// Gear it can wear (grade of its level) or resell in its own store.
				final int grade = PhantomGear.gradeOf(ti.getItem().getCrystalType());
				final int own = Math.min(5, p.getLevel() / 20);
				final boolean merchant = PhantomManager.getInstance().getBrain(p).isMerchant();
				return ((grade <= own) && ((grade >= PhantomGear.gradeIndex(p)) || merchant)) ? 1 : 0;
			}
			case CONSUMABLE:
			{
				final int grade = PhantomGear.gradeOf(ti.getItem().getCrystalType());
				if (grade > Math.min(5, p.getLevel() / 20))
				{
					return 0;
				}
				return (int) Math.min(ti.getCount(), Math.min(affordable, 1000));
			}
			case MATERIAL:
			{
				return (int) Math.min(ti.getCount(), Math.min(affordable, 200));
			}
			default:
				return 0;
		}
	}
	
	static final class MarketTask extends PhantomTask
	{
		private final Player _store;
		private final int _objectId;
		private final int _itemId;
		private final int _count;
		private final int _price;
		private final long _until = System.currentTimeMillis() + 120_000;
		private Location _spot;
		
		MarketTask(Player store, int objectId, int itemId, int count, int price)
		{
			_store = store;
			_objectId = objectId;
			_itemId = itemId;
			_count = count;
			_price = price;
		}
		
		@Override
		public String name()
		{
			return "buy from " + _store.getName();
		}
		
		@Override
		public boolean think(PhantomBrain b, long now)
		{
			final Player p = b.getPlayer();
			if ((now > _until) || !_store.isOnline() || (_store.getPrivateStoreType() != PrivateStoreType.SELL))
			{
				return false;
			}
			if (_spot == null)
			{
				// The walker already stops short of its destination. An extra offset can leave it outside trade range.
				_spot = new Location(_store.getX(), _store.getY(), _store.getZ());
			}
			if (p.calculateDistance2D(_store) > 120)
			{
				b.goTo(_spot);
				return true;
			}
			b.walker().clear();
			final TradeList list = _store.getSellList();
			if ((list == null) || ServerStage.isItemLocked(_itemId) || (p.getInstanceId() != _store.getInstanceId()))
			{
				return false;
			}
			final PhantomLifeGoals.Goal goal = PhantomConfig.LIFE_GOALS_ENABLED ? PhantomLifeGoals.getInstance().get(p.getObjectId()) : null;
			if (alreadyOwnsGoalItem(p, goal, _itemId) || ((goal != null) && goal.active()
				&& ((goal.stage() != ServerStage.current()) || (goal.classId() != p.getPlayerClass().getId())
				|| !goal.permits(_itemId, (long) _count * _price, p.getAdena(), ((long) p.getAdena() * MARKET_KEEP_ADENA_PERCENT) / 100))))
			{
				return false;
			}
			final Set<RequestTrade> req = new java.util.HashSet<>();
			req.add(new RequestTrade(_objectId, _count, _price));
			final int res = list.privateStoreBuy(p, req);
			if (res == 0)
			{
				if ((goal != null) && goal.active() && (goal.itemId() == _itemId))
				{
					final PhantomLifeGoals.Goal purchased = PhantomLifeGoals.getInstance().get(p.getObjectId());
					if ((purchased != null) && (purchased.status() == PhantomLifeGoals.Status.PURCHASED))
					{
						PhantomGear.equipOwnedGoalWeapon(p, purchased);
					}
				}
				MARKET_BUYS.incrementAndGet();
				PhantomEconomy.ADENA_SPENT_STORES.addAndGet((long) _count * _price);
				LOGGER.info("Phantoms: " + p.getName() + " bought " + _count + " x " + PhantomEconomy.name(_itemId, false) + " (" + _itemId + ")" + " for " + _price + " from player store " + _store.getName());
				if (list.getItemCount() == 0)
				{
					_store.setPrivateStoreType(PrivateStoreType.NONE);
					_store.broadcastUserInfo();
				}
				if (PhantomConfig.CHAT_ENABLED && PhantomChat.has("market_thanks") && (Rnd.get(100) < 50))
				{
					PhantomChat.whisper(p, _store, PhantomChat.line("market_thanks", PhantomChat.persona(p), Map.of("name", _store.getName())));
				}
			}
			return false;
		}
		
		@Override
		public void end(PhantomBrain b)
		{
		}
	}
	
	// ================================================================== sieges
	
	private static int side(Siege siege, Clan clan)
	{
		if (clan == null)
		{
			return 0;
		}
		if (siege.checkIsAttacker(clan))
		{
			return 1;
		}
		if (siege.checkIsDefender(clan) || (siege.getCastle().getOwnerId() == clan.getId()))
		{
			return 2;
		}
		return 0;
	}
	
	/** A phantom clan takes part in at most one castle siege at a time. */
	private static boolean registeredAnywhere(Clan clan)
	{
		for (Castle c : CastleManager.getInstance().getCastles())
		{
			if (SiegeManager.getInstance().checkIsRegistered(clan, c.getResidenceId()))
			{
				return true;
			}
		}
		return false;
	}
	
	/** Registration for the next sieges, approval of defenders for castles of phantom clans, members sent to sieges in progress. */
	public static String siegeTick()
	{
		if (!SIEGE_ENABLED)
		{
			return "sieges off";
		}
		final StringBuilder sb = new StringBuilder();
		final int minLevel = SiegeManager.getInstance().getSiegeClanMinLevel();
		final List<Clan> clans = PhantomClans.phantomClans();
		for (Castle castle : CastleManager.getInstance().getCastles())
		{
			final Siege siege = castle.getSiege();
			if (siege == null)
			{
				continue;
			}
			if (!siege.isInProgress() && !siege.isRegistrationOver())
			{
				// A phantom lord approves every clan that asked to defend.
				final Clan owner = castle.getOwnerId() > 0 ? org.l2jmobius.gameserver.data.sql.ClanTable.getInstance().getClan(castle.getOwnerId()) : null;
				if ((owner != null) && PhantomManager.getInstance().isPhantomCharacter(owner.getLeaderId()))
				{
					for (org.l2jmobius.gameserver.mechanics.siege.SiegeClan sc : new ArrayList<>(siege.getDefenderWaitingClans()))
					{
						siege.approveSiegeDefenderClan(sc.getClanId());
					}
				}
				for (Clan clan : clans)
				{
					if ((clan.getLevel() < minLevel) || (clan.getCastleId() > 0) || registeredAnywhere(clan) || siege.checkIfAlreadyRegisteredForSameDay(clan))
					{
						continue;
					}
					final Player leader = clan.getLeader().getPlayer();
					if ((leader == null) || !PhantomManager.isPhantom(leader) || (Rnd.get(100) >= SIEGE_REGISTER_PERCENT))
					{
						continue;
					}
					final boolean defend = (owner != null) && (Rnd.get(100) < SIEGE_DEFEND_PERCENT);
					if (defend)
					{
						siege.registerDefender(leader);
					}
					else
					{
						siege.registerAttacker(leader);
					}
					if (SiegeManager.getInstance().checkIsRegistered(clan, castle.getResidenceId()))
					{
						SIEGE_REGS.incrementAndGet();
						sb.append(clan.getName()).append(defend ? " defends " : " attacks ").append(castle.getName()).append("; ");
						LOGGER.info("Phantoms: clan " + clan.getName() + " registered to " + (defend ? "defend " : "attack ") + castle.getName());
						PhantomChat.clan(leader, PhantomChat.line("clan", PhantomChat.persona(leader), Map.of("name", clan.getName(), "lvl", String.valueOf(leader.getLevel()))));
					}
				}
				continue;
			}
			if (!siege.isInProgress())
			{
				continue;
			}
			// Siege in progress: send online members of the registered phantom clans.
			int busy = 0;
			for (PhantomBrain b : PhantomManager.getInstance().getActive())
			{
				if ((b.getTask() instanceof SiegeTask st) && (st._siege == siege))
				{
					busy++;
				}
			}
			int sent = 0;
			for (PhantomBrain b : freeBrains())
			{
				if (busy >= SIEGE_MAX_PHANTOMS)
				{
					break;
				}
				final Player p = b.getPlayer();
				final int side = side(siege, p.getClan());
				if ((side == 0) || ((p.getLevel() < SIEGE_MIN_LEVEL) && !p.isClanLeader()))
				{
					continue;
				}
				if (b.offerTask(new SiegeTask(siege, side == 1)))
				{
					busy++;
					sent++;
					SIEGE_JOINS.incrementAndGet();
				}
			}
			if (sent > 0)
			{
				if (PhantomChat.has("siege_go"))
				{
					for (PhantomBrain b : PhantomManager.getInstance().getActive())
					{
						if ((b.getTask() instanceof SiegeTask) && b.getPlayer().isClanLeader())
						{
							PhantomChat.clan(b.getPlayer(), PhantomChat.line("siege_go", PhantomChat.persona(b.getPlayer()), Map.of()));
							break;
						}
					}
				}
				sb.append(sent).append(" to ").append(castle.getName()).append("; ");
			}
		}
		return sb.length() == 0 ? "nothing" : sb.toString();
	}
	
	/** Where the attackers gather: beyond the outer gate (the door farthest from the artifact). */
	private static final Map<Integer, Location> GATHER = new ConcurrentHashMap<>();
	
	private static Location artifact(Castle castle)
	{
		for (Artefact a : castle.getArtefacts())
		{
			return new Location(a.getX(), a.getY(), a.getZ());
		}
		return null;
	}
	
	private static Location attackerGather(Castle castle)
	{
		return GATHER.computeIfAbsent(castle.getResidenceId(), id ->
		{
			final Location a = artifact(castle);
			Door far = null;
			double best = -1;
			for (Door d : castle.getDoors())
			{
				final double dist = a == null ? 0 : Math.hypot(d.getX() - a.getX(), d.getY() - a.getY());
				if (!d.isWall() && (dist > best))
				{
					best = dist;
					far = d;
				}
			}
			if ((far == null) || (a == null))
			{
				return a;
			}
			final double len = Math.max(1, best);
			final int x = far.getX() + (int) (((far.getX() - a.getX()) / len) * 700);
			final int y = far.getY() + (int) (((far.getY() - a.getY()) / len) * 700);
			final int z = GeoEngine.getInstance().getHeight(x, y, far.getZMin());
			return new Location(x, y, z);
		});
	}
	
	static final class SiegeTask extends PhantomTask
	{
		final Siege _siege;
		private final boolean _attacker;
		private boolean _arrived;
		private long _arriveAt;
		private long _gatherUntil;
		private long _sealTry;
		
		SiegeTask(Siege siege, boolean attacker)
		{
			_siege = siege;
			_attacker = attacker;
		}
		
		@Override
		public int thinkDelayMs()
		{
			return Rnd.get(500, 900);
		}
		
		@Override
		public String name()
		{
			return "siege " + _siege.getCastle().getName() + (_attacker ? " attack" : " defend");
		}
		
		@Override
		public boolean think(PhantomBrain b, long now)
		{
			if (!_siege.isInProgress())
			{
				return false;
			}
			final Player p = b.getPlayer();
			final Castle castle = _siege.getCastle();
			final Location art = artifact(castle);
			if (art == null)
			{
				return false;
			}
			if (!_arrived)
			{
				if (_arriveAt == 0)
				{
					_arriveAt = now + Rnd.get(1000, 20000);
					_gatherUntil = now + 30_000;
					return true;
				}
				if (now < _arriveAt)
				{
					return true;
				}
				final Location to = _attacker ? attackerGather(castle) : art;
				b.travelTo(PhantomManager.randomPointNear(to, _attacker ? 400 : 300));
				_arrived = true;
				if (p.isClanLeader() && _attacker && (p.getSkillLevel(246) <= 0))
				{
					final Skill seal = SkillData.getInstance().getSkill(246, 1);
					if (seal != null)
					{
						p.addSkill(seal, false);
					}
				}
				return true;
			}
			b.survive();
			if (PhantomSiegeTactics.getInstance().executeTacticalStep(b, _siege, _attacker, art))
			{
				return true;
			}
			// Healers heal clan mates.
			if (isHealer(p) && !p.isCastingNow())
			{
				final Skill heal = PhantomGear.healSkill(p);
				if (heal != null)
				{
					for (Player m : World.getVisibleObjectsInRange(p, Player.class, 800))
					{
						if (!m.isDead() && (m.getClanId() == p.getClanId()) && ((m.getCurrentHp() / m.getMaxHp()) < 0.6))
						{
							p.setTarget(m);
							p.useMagic(heal, false, false);
							return true;
						}
					}
				}
			}
			if ((now < _gatherUntil) && (p.getCurrentHp() >= (p.getMaxHp() * 0.9)))
			{
				if (!p.isCastingNow())
				{
					castGatherBuff(p);
				}
				return true;
			}
			// Fight visible defenders before advancing, so guards behind closed gates do not draw us off the gate.
			final GeoEngine geo = GeoEngine.getInstance();
			final int mySide = _attacker ? 1 : 2;
			Creature enemy = null;
			double best = _attacker ? 600 : 1000;
			for (Player o : World.getVisibleObjectsInRange(p, Player.class, (int) best))
			{
				final int s = side(_siege, o.getClan());
				if (!o.isDead() && (s != 0) && (s != mySide) && geo.canSeeTarget(p, o))
				{
					if (o.isClanLeader())
					{
						enemy = o;
						break;
					}
					final double d = p.calculateDistance2D(o);
					if (d < best)
					{
						best = d;
						enemy = o;
					}
				}
			}
			if ((enemy == null) && _attacker)
			{
				for (Defender g : World.getVisibleObjectsInRange(p, Defender.class, 500))
				{
					if (!g.isDead() && geo.canSeeTarget(p, g))
					{
						enemy = g;
						break;
					}
				}
			}
			if (enemy != null)
			{
				b.walker().clear();
				if (!p.isCastingNow())
				{
					final Skill control = PhantomGear.siegeControlSkill(p, enemy);
					if (control != null)
					{
						p.setTarget(enemy);
						if (p.useMagic(control, false, false))
						{
							return true;
						}
					}
				}
				b.fight(enemy);
				return true;
			}
			if (!_attacker)
			{
				if (p.calculateDistance2D(art) > 700)
				{
					b.goTo(PhantomManager.randomPointNear(art, 300));
				}
				return true;
			}
			// Attackers: the leader goes for the artifact, the others break the doors on the way.
			final double toArt = p.calculateDistance2D(art);
			if (p.isClanLeader() && (toArt < 300))
			{
				final Skill seal = p.getKnownSkill(246);
				if ((seal != null) && !p.isCastingNow() && ((now - _sealTry) > 3000))
				{
					for (Artefact a : castle.getArtefacts())
					{
						_sealTry = now;
						b.walker().clear();
						p.setTarget(a);
						p.useMagic(seal, false, false);
						SEAL_ATTEMPTS.incrementAndGet();
						return true;
					}
				}
				return true;
			}
			Door door = null;
			double dd = 1200;
			for (Door d : castle.getDoors())
			{
				if (!d.isDead() && !d.isOpen() && !d.isWall() && (d.calculateDistance2D(art) < toArt))
				{
					final double dist = p.calculateDistance2D(d);
					if (dist < dd)
					{
						dd = dist;
						door = d;
					}
				}
			}
			if (door != null)
			{
				if (dd > 150)
				{
					b.goTo(new Location(door.getX(), door.getY(), door.getZMin()));
				}
				else
				{
					b.walker().clear();
					b.fight(door);
				}
				return true;
			}
			b.goTo(art);
			return true;
		}
		
		private static void castGatherBuff(Player player)
		{
			final Skill buff = PhantomGear.missingSelfBuff(player);
			if (buff != null)
			{
				player.setTarget(player);
				player.useMagic(buff, false, false);
				return;
			}
			for (Player ally : World.getVisibleObjectsInRange(player, Player.class, 700))
			{
				if (ally.isDead() || (ally.getClanId() != player.getClanId()))
				{
					continue;
				}
				final Skill allyBuff = PhantomGear.missingSiegeBuffFor(player, ally);
				if (allyBuff != null)
				{
					player.setTarget(ally);
					if (player.useMagic(allyBuff, false, false))
					{
						return;
					}
				}
			}
		}

		@Override
		public void end(PhantomBrain b)
		{
		}
	}
	
	// ================================================================== olympiad
	
	/**
	 * Noble phantoms of the level register during the competition hours.
	 * @param force GM test: no chance roll
	 * @return what happened
	 */
	public static String olympiadTick(boolean force)
	{
		if (!OLY_ENABLED && !force)
		{
			return "olympiad off";
		}
		if (!Olympiad.getInstance().inCompPeriod())
		{
			return "not competition time";
		}
		int n = 0;
		for (PhantomBrain b : freeBrains())
		{
			final Player p = b.getPlayer();
			if (!p.isNoble() || (p.getLevel() < OLY_MIN_LEVEL) || (p.getBaseClass() != p.getPlayerClass().getId()) || Olympiad.getInstance().isRegistered(p))
			{
				continue;
			}
			if ((force || (Rnd.get(100) < OLY_REGISTER_PERCENT)) && b.offerTask(new OlympiadTask()))
			{
				n++;
			}
		}
		return "olympiad offers " + n;
	}
	
	static final class OlympiadTask extends PhantomTask
	{
		private boolean _registered;
		private boolean _played;
		private final long _until = System.currentTimeMillis() + 3_600_000L;
		
		@Override
		public int thinkDelayMs()
		{
			return Rnd.get(400, 700);
		}
		
		@Override
		public String name()
		{
			return "olympiad";
		}
		
		@Override
		public boolean think(PhantomBrain b, long now)
		{
			final Player p = b.getPlayer();
			if (!_registered)
			{
				_registered = Olympiad.getInstance().registerNoble(p, Rnd.nextBoolean());
				if (_registered)
				{
					OLY_REGS.incrementAndGet();
				}
				return _registered;
			}
			if (p.isInOlympiadMode())
			{
				_played = true;
				if (!p.isOlympiadStart())
				{
					PhantomOlympiadTactics.getInstance().preparePreMatch(b);
					return true;
				}
				b.survive();
				for (Player o : World.getVisibleObjectsInRange(p, Player.class, 2500))
				{
					if ((o != p) && o.isInOlympiadMode() && (o.getOlympiadGameId() == p.getOlympiadGameId()) && !o.isDead())
					{
						PhantomOlympiadTactics.getInstance().executeArenaTick(b, o, now);
						return true;
					}
				}
				return true;
			}
			if (_played || (now > _until))
			{
				return false; // match over (back in town) or nobody to fight
			}
			return Olympiad.getInstance().isRegistered(p) || Olympiad.getInstance().isRegisteredInComp(p);
		}
		
		@Override
		public void end(PhantomBrain b)
		{
			final Player p = b.getPlayer();
			PhantomOlympiadTactics.getInstance().onMatchEnd(p);
			if (Olympiad.getInstance().isRegistered(p) && !p.isInOlympiadMode())
			{
				Olympiad.getInstance().unRegisterNoble(p);
			}
		}
	}
	
	// ================================================================== clan level-up (real requirements)
	
	/**
	 * The phantom leader raises the clan level like a player at the village master: SP and adena (levels 1-2), the clan quest tokens
	 * (Blood Mark, Alliance Manifesto, Seal of Aspiration - phantoms do not run quests, so with ClanQuestItems the leader "finishes" the quest
	 * when its level allows), reputation for 6+.
	 * @param clan the clan
	 * @return true if the level went up
	 */
	static boolean levelUp(Clan clan)
	{
		final Player leader = clan.getLeader().getPlayer();
		if ((leader == null) || !PhantomManager.isPhantom(leader))
		{
			return false;
		}
		final int level = clan.getLevel();
		if (CLAN_QUEST_ITEMS)
		{
			final int token = switch (level)
			{
				case 2 -> 1419; // Blood Mark
				case 3 -> 3874; // Alliance Manifesto
				case 4 -> 3870; // Seal of Aspiration
				default -> 0;
			};
			final int questLevel = 30;
			if ((token != 0) && (leader.getLevel() >= questLevel) && (leader.getInventory().getItemByItemId(token) == null) && (leader.getSp() >= spFor(level)))
			{
				leader.getInventory().addItem(org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.QUEST, token, 1, leader, null);
			}
		}
		return clan.levelUpClan(leader);
	}
	
	private static long spFor(int level)
	{
		return switch (level)
		{
			case 0 -> 30_000;
			case 1 -> 150_000;
			case 2 -> 500_000;
			case 3 -> 1_400_000;
			case 4 -> 3_500_000;
			default -> 0;
		};
	}
}
