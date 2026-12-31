/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.chat.ChatEvent;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatRouter;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomOlympiadTactics;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomInteractionHandler;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomProgressionEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSpotIntelligence;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomEpicTactics;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomConversationMemory;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomCrestFactory;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomPathHumanizer;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.InitialEquipmentData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.InitialEquipment;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import java.time.LocalTime;

import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.OnPlayerChat;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/**
 * Phantom players: real {@link Player} objects without a network client (the same kind of Player Mobius restores for offline play), stored as
 * normal characters on the account "#phantoms" (an account name the login server never accepts). Spawning, despawning, the registry of stored
 * phantoms, monster claims, spot occupancy, the movement budget and the chat hooks.
 */
public final class PhantomManager
{
	private static final Logger LOGGER = Logger.getLogger(PhantomManager.class.getName());
	
	/** Character variable set on every phantom made by the fresh-start code (version 2). */
	public static final String GEN_VAR = "PHANTOM_GEN";
	
	private static final Map<String, String> TOWN_RU = Map.ofEntries(Map.entry("talkingisland", "Говорящий остров"), Map.entry("gludin", "Глудин"), Map.entry("gludio", "Глудио"), Map.entry("dion", "Дион"), Map.entry("giran", "Гиран"), Map.entry("oren", "Орен"), Map.entry("aden", "Аден"), Map.entry("hunters", "Деревня охотников"), Map.entry("heine", "Хейн"), Map.entry("goddard", "Годдард"), Map.entry("rune", "Руна"), Map.entry("schuttgart", "Шутгарт"), Map.entry("elven", "Эльфийская деревня"), Map.entry("darkelven", "Деревня тёмных эльфов"), Map.entry("orc", "Деревня орков"), Map.entry("dwarven", "Деревня гномов"));
	
	private static final String[] SYL_A =
	{
		"Ka", "Ra", "Le", "Mi", "Sa", "Do", "Ta", "Vi", "Ze", "No", "El", "Ar", "Gor", "Ny", "Lu", "Fa", "Br", "Ke", "Ma", "Ri", "Thal", "Ser", "Ul", "Ae", "Mor", "Dra", "Is", "Ve", "Ol", "Han"
	};
	private static final String[] SYL_B =
	{
		"ri", "na", "ven", "dor", "las", "mir", "ka", "ra", "th", "el", "zo", "rin", "go", "ia", "nn", "sta", "dan", "ius", "vi", "nor", "e", "ok", "ul", "en"
	};
	private static final String[] SYL_C =
	{
		"", "", "", "x", "n", "s", "r", "a", "o", "is", "on", "el", "ar", "92", "77", "Pro", "Lt", "XD", "Kun", "007"
	};
	private static final String[] WORD_A =
	{
		"Dark", "Shadow", "Blood", "Silent", "Night", "Storm", "Ice", "Fire", "Holy", "Wild", "Lucky", "Crazy", "Mad", "Iron", "Black", "White", "Red", "Sweet", "Evil", "Little", "Big", "Lord", "Sir", "Lady", "Killer", "Super", "Mega"
	};
	private static final String[] WORD_B =
	{
		"Blade", "Wolf", "Hunter", "Mage", "Archer", "Knight", "Rose", "Angel", "Demon", "Fox", "Bear", "Arrow", "Soul", "Heart", "Fang", "Rain", "Star", "Dragon", "Tank", "Healer", "Elf", "Orc", "Dwarf", "Boss", "Cat", "Owl"
	};
	private static final String[] NICKS =
	{
		"Vasya", "Dimon", "Kostik", "Lexa", "Sanya", "Vovan", "Serega", "Tolik", "Maks", "Zheka", "Artem",
		"Nastya", "Katya", "Lena", "Olya", "Masha", "Tanya", "Dasha", "Alina", "Vika", "Ksenia", "Yulia",
		"Ivan", "Igor", "Oleg", "Pavel", "Roma", "Kirill", "Denis", "Nikita", "Andrey", "Anton", "Vlad", "Egor",
		"Kolyan", "Sanek", "Pechenka", "Medved", "Valera", "Grisha", "Stas", "Gleb", "Timur", "Ruslan", "Slava",
		"Kira", "Mila", "Nika", "Lera", "Rina", "Sava", "Misha", "Borya", "Zahar", "Fedor", "Semen"
	};
	private static final String[] INTERLUDE_HANDLES =
	{
		"Kain", "Frey", "Vex", "Nox", "Riven", "Kael", "Soren", "Lyra", "Talia", "Dante", "Orin", "Bram",
		"Korsar", "Buran", "Sokol", "Volk", "Tuman", "Veter", "Grom", "Luch", "Rys", "Bars", "Klen", "Yastreb",
		"Zefir", "Kaktus", "Shaman", "Balkon", "Kefir", "Pelmen", "Kotyara", "Liska", "Puma", "Kobra",
		"Valkyrie", "Templar", "Reaper", "Phantom", "Warden", "Nomad", "Vagrant", "Corsair", "Paladin", "Strider"
	};
	
	/** objectId -> brain of every phantom in the world. */
	private final Map<Integer, PhantomBrain> _active = new ConcurrentHashMap<>();
	/** lower-case name -> brain, for name mentions in shout / trade. */
	private final Map<String, PhantomBrain> _byName = new ConcurrentHashMap<>();
	/** Stored phantom characters (account #phantoms) that are not in the world. */
	private final Deque<Integer> _stored = new ArrayDeque<>();
	/** monster objectId -> phantom objectId fighting it. */
	private final Map<Integer, Integer> _claims = new ConcurrentHashMap<>();
	/** spot anchor key -> phantoms there. */
	private final Map<String, Set<Integer>> _spots = new ConcurrentHashMap<>();
	private final Map<Integer, String> _spotOf = new ConcurrentHashMap<>();
	private final AtomicInteger _pending = new AtomicInteger();
	private final AtomicInteger _created = new AtomicInteger();
	private final AtomicInteger _restored = new AtomicInteger();
	private final AtomicInteger _failed = new AtomicInteger();
	// Movement budget (path searches are the main CPU cost with many phantoms).
	private final AtomicInteger _moveBudget = new AtomicInteger();
	private volatile long _moveSecond;
	public final AtomicLong movesDeferred = new AtomicLong();
	private volatile int _targetPopulation;
	private boolean _initialized;
	
	private PhantomManager()
	{
	}
	
	/** Called on clean server shutdown to persist phantom relationship and politics state atomically. */
	public synchronized void shutdown()
	{
		if (!_initialized)
		{
			return;
		}
		despawn(-1);
		PhantomMemoryPersistence.getInstance().flushIfEnabled();
		if (PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			PhantomEpisodeJournal.getInstance().flush();
		}
	}
	
	/** Called once at server start when Enabled = True. */
	public synchronized void init()
	{
		if (_initialized)
		{
			return;
		}
		_initialized = true;
		PhantomKnowledgeBase.getInstance().load(java.nio.file.Paths.get(PhantomKnowledgeBase.DEFAULT_DIR));
		PhantomLevelingPlan.getInstance().load(java.nio.file.Paths.get(PhantomLevelingPlan.DEFAULT_DIR));
		PhantomEndgameKb.getInstance().load(java.nio.file.Paths.get(PhantomEndgameKb.DEFAULT_DIR));
		PhantomSpots.load();
		org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.getInstance().load();
		PhantomChat.load();
		if (PhantomConfig.PERSONAS_ENABLED)
		{
			org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.getInstance().load(java.nio.file.Paths.get(org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.DEFAULT_DIR));
		}
		PhantomEconomy.load();
		PhantomEconomyKb.getInstance().load(java.nio.file.Paths.get(PhantomEconomyKb.DEFAULT_DIR));
		loadStored();
		purgeLegacy();
		
		// Chat hook: a live player writing a phantom's name nearby (or in shout / trade) is a direct address.
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_PLAYER_CHAT, (OnPlayerChat event) -> onPlayerChat(event), this));
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_SKILL_USE, (OnCreatureSkillUse event) -> onCreatureSkillUse(event), this));
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_DAMAGE_RECEIVED, (OnCreatureDamageReceived event) -> onCreatureDamageReceived(event), this));
		
		PhantomTaskManager.getInstance().start();
		ThreadPool.scheduleAtFixedRate(this::chatTick, 20_000L, PhantomConfig.CHAT_TICK_SEC * 1000L);
		ThreadPool.scheduleAtFixedRate(PhantomClans::tick, 35_000L, 60_000L);
		ThreadPool.scheduleAtFixedRate(PhantomConstantPartyManager.getInstance()::tick, 25_000L, 45_000L);
		ThreadPool.scheduleAtFixedRate(PhantomMarketPricing.getInstance()::tick, 30_000L, 60_000L);
		ThreadPool.scheduleAtFixedRate(PhantomPoliticsEngine.getInstance()::tick, 45_000L, 90_000L);
		ThreadPool.scheduleAtFixedRate(PhantomSevenSignsManor.getInstance()::tick, 40_000L, 120_000L);
		PhantomMemoryPersistence.getInstance().loadIfEnabled();
		if (PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			PhantomEpisodeJournal.getInstance().init();
			if (PhantomConfig.IMITATION_LEARNING_ENABLED)
			{
				PhantomImitationRecorder.getInstance().init();
			}
			final long epFlushMs = Math.max(5, PhantomConfig.EPISODE_FLUSH_INTERVAL_SEC) * 1000L;
			ThreadPool.scheduleAtFixedRate(PhantomEpisodeJournal.getInstance()::flush, epFlushMs, epFlushMs);
		}
		if (PhantomConfig.LEARNING_ENABLED)
		{
			// Restore history first, then discount it once on an actual stage change.
			ServerStage.addStageListener(stage -> PhantomLearningEngine.getInstance().onStageChanged(ServerStage.name(stage)));
		}
		ThreadPool.scheduleAtFixedRate(PhantomProgressionEngine.getInstance()::tick, 10_000L, 5_000L);
		ThreadPool.scheduleAtFixedRate(PhantomRaidBossCoordinator.getInstance()::tick, 35_000L, 15_000L);
		ThreadPool.scheduleAtFixedRate(PhantomPartyRecruiter.getInstance()::tick, 25_000L, 5_000L);
		ThreadPool.scheduleAtFixedRate(PhantomEventDirector.getInstance()::tick, 50_000L, 30_000L);
		if (PhantomConfig.MEMORY_PERSISTENCE_ENABLED)
		{
			final long flushMs = Math.max(30, PhantomConfig.MEMORY_PERSISTENCE_FLUSH_SEC) * 1000L;
			ThreadPool.scheduleAtFixedRate(PhantomMemoryPersistence.getInstance()::flushIfEnabled, flushMs, flushMs);
		}
		if (PhantomConfig.DIURNAL_ENABLED)
		{
			final long diurnalMs = Math.max(1, PhantomConfig.DIURNAL_CHECK_MINUTES) * 60_000L;
			ThreadPool.scheduleAtFixedRate(this::diurnalTick, diurnalMs, diurnalMs);
		}
		PhantomEndgame.start();
		
		if (PhantomConfig.STATS_LOG_MINUTES > 0)
		{
			final long period = PhantomConfig.STATS_LOG_MINUTES * 60_000L;
			ThreadPool.scheduleAtFixedRate(() ->
			{
				if (!_active.isEmpty())
				{
					for (String line : summary())
					{
						LOGGER.info(line);
					}
				}
			}, period, period);
		}
		
		if (PhantomConfig.DEBUG_TRACE_COUNT > 0)
		{
			ThreadPool.scheduleAtFixedRate(this::trace, 5000L, PhantomConfig.DEBUG_TRACE_SEC * 1000L);
		}
		
		LOGGER.info("Phantoms: enabled, " + _stored.size() + " stored phantom characters (account " + PhantomConfig.ACCOUNT + ").");
		PhantomBuffEngine.getInstance().selfCheckNewbieGuides();
		if (PhantomConfig.AUTO_SPAWN_COUNT > 0)
		{
			ThreadPool.schedule(() -> openingWave(PhantomConfig.AUTO_SPAWN_COUNT), PhantomConfig.AUTO_SPAWN_DELAY_SEC * 1000L);
		}
	}
	
	/**
	 * Characters of the phantom account made by the old code (random level and town, no {@link #GEN_VAR} mark) are not real progress: they are
	 * deleted once so the server starts fresh (PurgeLegacyPhantoms).
	 */
	private void purgeLegacy()
	{
		if (!PhantomConfig.PURGE_LEGACY)
		{
			return;
		}
		int legacy = 0;
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM characters c WHERE c.account_name=? AND NOT EXISTS (SELECT 1 FROM character_variables v WHERE v.charId=c.charId AND v.var=?)"))
		{
			ps.setString(1, PhantomConfig.ACCOUNT);
			ps.setString(2, GEN_VAR);
			try (ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					legacy = rs.getInt(1);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: legacy check failed: " + e.getMessage());
			return;
		}
		if (legacy > 0)
		{
			final int n = purge();
			LOGGER.info("Phantoms: " + legacy + " phantoms of the old version (random levels and towns) found: " + n + " phantom characters deleted, the server starts fresh.");
		}
	}
	
	/**
	 * Server opening: phantoms log in like players on launch day. Stored ones (earlier days) come back where they logged out; the rest are new
	 * level 1 characters at their race start. Most arrive within OpeningRampMinutes (more at the beginning), the rest trickle in over
	 * OpeningTrickleMinutes.
	 * @param count how many
	 * @return how many were queued
	 */
	public int openingWave(int count)
	{
		_targetPopulation = Math.max(_targetPopulation, Math.min(count, PhantomConfig.MAX_COUNT));
		final int room = Math.max(0, PhantomConfig.MAX_COUNT - _active.size() - _pending.get());
		final int n = Math.min(count, room);
		final long ramp = Math.max(10_000L, PhantomConfig.OPENING_RAMP_MINUTES * 60_000L);
		final long trickle = Math.max(0L, PhantomConfig.OPENING_TRICKLE_MINUTES * 60_000L);
		final int rampCount = trickle > 0 ? (int) Math.round(n * (PhantomConfig.OPENING_RAMP_PERCENT / 100.0)) : n;
		final List<Long> delays = new ArrayList<>(n);
		for (int i = 0; i < n; i++)
		{
			if (i < rampCount)
			{
				// Front-loaded: many right at the start, fewer towards the end of the ramp.
				delays.add((long) (ramp * Math.pow(Rnd.nextDouble(), 1.8)));
			}
			else
			{
				delays.add(ramp + (long) (trickle * Rnd.nextDouble()));
			}
		}
		Collections.sort(delays);
		if (PhantomWorldPopulator.isStageLivingPreset() && _stored.isEmpty())
		{
			final List<PhantomWorldPopulator.SpawnSpec> specs = PhantomWorldPopulator.getInstance().planForCurrentStage(n);
			for (int i = 0; i < specs.size(); i++)
			{
				queueSpec(specs.get(i), delays.get(i));
			}
			LOGGER.info("Phantoms: stage_living populator planned " + specs.size() + " phantoms (cap=" + PhantomStage.levelCap() + ").");
		}
		else
		{
			for (long delay : delays)
			{
				queue(null, 0, delay);
			}
		}
		LOGGER.info("Phantoms: opening wave of " + n + " (" + rampCount + " within " + (ramp / 60_000) + " min, the rest over the next " + (trickle / 60_000) + " min).");
		return n;
	}
	
	private void queueSpec(PhantomWorldPopulator.SpawnSpec spec, long delay)
	{
		_pending.incrementAndGet();
		ThreadPool.schedule(() ->
		{
			try
			{
				spawnFromSpec(spec);
			}
			catch (Exception e)
			{
				_failed.incrementAndGet();
				LOGGER.log(Level.WARNING, "Phantoms: stage_living spawn failed: " + e, e);
			}
			finally
			{
				_pending.decrementAndGet();
			}
		}, delay);
	}
	
	private void spawnFromSpec(PhantomWorldPopulator.SpawnSpec spec)
	{
		final String townKey = (spec.townKey() != null) && PhantomConfig.TOWNS.containsKey(spec.townKey()) ? spec.townKey() : randomTown();
		final Player player = create(spec.level(), spec.preferCrafter());
		if (player == null)
		{
			_failed.incrementAndGet();
			return;
		}
		_created.incrementAndGet();
		PhantomWorldPopulator.getInstance().recordSpawned(spec);
		final Location center = PhantomConfig.TOWNS.get(townKey);
		final Location loc = randomPointNear(center, PhantomConfig.TOWN_RADIUS / 2);
		player.setXYZInvisible(loc.getX(), loc.getY(), loc.getZ());
		enterWorld(player, townKey, false);
		PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(player, true);
		if (spec.openShopOnSpawn())
		{
			final int objId = player.getObjectId();
			ThreadPool.schedule(() ->
			{
				final PhantomBrain b = _active.get(objId);
				if (b != null)
				{
					b.openLivingShop(System.currentTimeMillis());
				}
			}, Rnd.get(4000, 12000));
		}
	}
	
	private void queue(String town, int level, long delay)
	{
		_pending.incrementAndGet();
		ThreadPool.schedule(() ->
		{
			try
			{
				spawnOne(town, level);
			}
			catch (Exception e)
			{
				_failed.incrementAndGet();
				LOGGER.log(Level.WARNING, "Phantoms: spawn failed: " + e, e);
			}
			finally
			{
				_pending.decrementAndGet();
			}
		}, delay);
	}
	
	/** Debug (DebugTraceCount): positions of the first phantoms (by object id) every DebugTraceSec, to check their paths. */
	private void trace()
	{
		final List<Integer> ids = new ArrayList<>(_active.keySet());
		Collections.sort(ids);
		for (int i = 0; (i < ids.size()) && (i < PhantomConfig.DEBUG_TRACE_COUNT); i++)
		{
			final PhantomBrain b = _active.get(ids.get(i));
			if (b != null)
			{
				final Player p = b.getPlayer();
				LOGGER.info("Phantoms: trace " + p.getName() + " lv" + p.getLevel() + " " + b.getState() + " " + p.getX() + "," + p.getY() + "," + p.getZ() + (p.isMoving() ? " moving" : "") + (p.isSitting() ? " sitting" : "") + b.debug());
			}
		}
	}
	
	public boolean isInitialized()
	{
		return _initialized;
	}
	
	private void loadStored()
	{
		synchronized (_stored)
		{
			_stored.clear();
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT charId FROM characters WHERE account_name=? ORDER BY charId"))
			{
				ps.setString(1, PhantomConfig.ACCOUNT);
				try (ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						_stored.add(rs.getInt(1));
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.warning("Phantoms: couldn't load stored phantoms: " + e.getMessage());
			}
		}
	}
	
	// ------------------------------------------------------------------ queries
	
	public static boolean isPhantom(Player player)
	{
		return (player != null) && (player.getClient() == null) && getInstance()._active.containsKey(player.getObjectId());
	}
	
	/** @return true for any character of the phantom account (online or stored). */
	public boolean isPhantomCharacter(int objectId)
	{
		if (_active.containsKey(objectId))
		{
			return true;
		}
		synchronized (_stored)
		{
			return _stored.contains(objectId);
		}
	}
	
	/** Observation only; native inventory processing remains authoritative. */
	public static void onFarmExperienceReceipt(Player player, long received)
	{
		if ((received > 0) && isPhantom(player))
		{
			final PhantomBrain brain = getInstance().getBrain(player);
			if (brain != null)
			{
				brain.recordConfirmedFarmExperience(received);
			}
		}
	}

	public static void onFarmInventoryReceipt(Player player, int itemId, int count)
	{
		if (isPhantom(player) && (count > 0))
		{
			final PhantomBrain brain = getInstance().getBrain(player);
			if (brain != null)
			{
				brain.recordConfirmedFarmReceipt(itemId, count);
			}
			if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED && org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.isRareDrop(itemId))
			{
				org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(player, null, org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.RARE_DROP);
			}
		}
	}

	public static void onFarmSupplyConsumed(Player player, int itemId, int count)
	{
		if (isPhantom(player) && (count > 0) && PhantomGear.isFarmSupply(itemId))
		{
			final PhantomBrain brain = getInstance().getBrain(player);
			if (brain != null)
			{
				brain.recordFarmSupplyConsumed(itemId, count);
			}
		}
	}

	/**
	 * Buffer companion ("second window"): a new level 1 character of the given mystic base class on the phantom account, made exactly like a
	 * fresh player character (no level, gear or adena boosts). It levels by itself and through real class quests.
	 * @return the brain of the new companion, or null
	 */
	public PhantomBrain createBufferCompanion(PlayerClass base)
	{
		if (_active.size() >= PhantomConfig.MAX_COUNT)
		{
			return null;
		}
		final PlayerTemplate template = PlayerTemplateData.getInstance().getTemplate(base);
		if (template == null)
		{
			return null;
		}
		final String name = generateName();
		if (name == null)
		{
			return null;
		}
		final boolean female = Rnd.nextBoolean();
		final PlayerAppearance app = new PlayerAppearance((byte) Rnd.get(3), (byte) Rnd.get(4), (byte) Rnd.get(female ? 7 : 5), female);
		final Player player;
		synchronized (CharInfoTable.getInstance())
		{
			if (CharInfoTable.getInstance().doesCharNameExist(name))
			{
				return null;
			}
			player = Player.create(template, PhantomConfig.ACCOUNT, name, app);
		}
		if (player == null)
		{
			return null;
		}
		World.addObject(player);
		final Location creation = template.getCreationPoint();
		player.setXYZInvisible(creation.getX(), creation.getY(), creation.getZ());
		final Collection<InitialEquipment> equipment = InitialEquipmentData.getInstance().getClassEquipment(player.getPlayerClass());
		if (equipment != null)
		{
			for (InitialEquipment eq : equipment)
			{
				if (eq.getCount() > 0)
				{
					final Item item = player.getInventory().addItem(ItemProcessType.REWARD, eq.getId(), eq.getCount(), player, null);
					if ((item != null) && item.isEquipable() && eq.isEquipped())
					{
						player.getInventory().equipItem(item);
					}
				}
			}
		}
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		player.getVariables().set(GEN_VAR, 2);
		_created.incrementAndGet();
		// Same as create(): the character is in the world after Player.create/addObject, so store it, leave the world and
		// log in again from the database; otherwise enterWorld's spawnMe adds it a second time and World disconnects both copies.
		final int objectId = player.getObjectId();
		player.setOnlineStatus(true, false);
		Disconnection.of(player).storeAndDelete();
		final Player loaded = Player.load(objectId);
		if (loaded == null)
		{
			return null;
		}
		final String home = PhantomWorld.nearestTown(loaded.getRace(), loaded.getLevel(), loaded.getX(), loaded.getY());
		enterWorld(loaded, home, true);
		LOGGER.info("Phantoms: buffer companion " + loaded.getName() + " (" + base + ", lv1) created.");
		return getBrain(loaded);
	}

	/**
	 * Brings a stored phantom character back into the world (used to restore a buffer companion after a restart).
	 * @return its brain, or null
	 */
	private final Set<Integer> _restoring = ConcurrentHashMap.newKeySet();
	
	public PhantomBrain restoreStoredPhantom(int objectId)
	{
		final PhantomBrain online = _active.get(objectId);
		if (online != null)
		{
			return online;
		}
		if (!PhantomConfig.RESUME_STORED || (_active.size() >= PhantomConfig.MAX_COUNT))
		{
			return null;
		}
		// Already in the world (e.g. spawned by the normal stored-phantom resume): never load it a second time,
		// otherwise World disconnects both copies ("Duplicate character") and the phantom disappears.
		final Player alreadyOnline = org.l2jmobius.gameserver.entity.World.getPlayer(objectId);
		if (alreadyOnline != null)
		{
			synchronized (_stored)
			{
				_stored.remove(Integer.valueOf(objectId));
			}
			return getBrain(alreadyOnline);
		}
		boolean stored;
		synchronized (_stored)
		{
			stored = _stored.remove(Integer.valueOf(objectId));
		}
		if (!stored)
		{
			return null;
		}
		if (!_restoring.add(objectId))
		{
			return null; // another thread is already loading this character
		}
		final Player player;
		try
		{
			final Player nowOnline = World.getPlayer(objectId);
			if (nowOnline != null)
			{
				return getBrain(nowOnline);
			}
			player = Player.load(objectId);
			if (player == null)
			{
				return null;
			}
			_restored.incrementAndGet();
			final String home = PhantomWorld.nearestTown(player.getRace(), player.getLevel(), player.getX(), player.getY());
			enterWorld(player, home, false);
		}
		finally
		{
			_restoring.remove(objectId);
		}
		return getBrain(player);
	}

	public boolean isStoredPhantom(int objectId)
	{
		synchronized (_stored)
		{
			return _stored.contains(objectId);
		}
	}

	public PhantomBrain getBrain(Player player)
	{
		return player == null ? null : _active.get(player.getObjectId());
	}
	
	public Collection<PhantomBrain> getActive()
	{
		return _active.values();
	}
	
	public int getActiveCount()
	{
		return _active.size();
	}
	
	public int getStoredCount()
	{
		synchronized (_stored)
		{
			return _stored.size();
		}
	}
	
	public int getPending()
	{
		return _pending.get();
	}
	
	public String stats()
	{
		return "active=" + _active.size() + " pending=" + _pending.get() + " stored(offline)=" + getStoredCount() + " created=" + _created.get() + " restored=" + _restored.get() + " failed=" + _failed.get() + " claims=" + _claims.size() + " spots=" + _spots.size() + " movesDeferred=" + movesDeferred.get();
	}
	
	/**
	 * @return human readable counters: registry, states and totals, decision CPU, chat.
	 */
	public List<String> summary()
	{
		final Map<PhantomBrain.State, Integer> states = new EnumMap<>(PhantomBrain.State.class);
		long kills = 0;
		long deaths = 0;
		long pickups = 0;
		long potions = 0;
		long trips = 0;
		for (PhantomBrain b : _active.values())
		{
			states.merge(b.getState(), 1, Integer::sum);
			kills += b.getKills();
			deaths += b.getDeaths();
			pickups += b.getPickups();
			potions += b.getPotions();
			trips += b.getTrips();
		}
		final PhantomTaskManager tm = PhantomTaskManager.getInstance();
		final PhantomChatRouter r = PhantomChatRouter.getInstance();
		final List<String> lines = new ArrayList<>(9);
		final World.OnlineBreakdown ob = World.getOnlineBreakdown();
		final Map<PhantomPersona.Archetype, Integer> personas = new EnumMap<>(PhantomPersona.Archetype.class);
		for (PhantomBrain b : _active.values())
		{
			personas.merge(b.getPersona().archetype(), 1, Integer::sum);
		}
		lines.add("Phantoms: " + stats());
		lines.add("Phantoms: onlineBreakdown livePlayers=" + ob.livePlayers() + " liveGm=" + ob.liveGmPlayers() + " phantoms=" + ob.phantoms() + " offlineTraders=" + ob.offlineTraders() + " total=" + ob.total() + " personas=" + personas);
		lines.add("Phantoms: states=" + states + " kills=" + kills + " deaths=" + deaths + " pickups=" + pickups + " potions=" + potions + " trips=" + trips);
		lines.add(String.format("Phantoms: decisions=%d, decision CPU %.2f%% of one core", tm.thinks.get(), tm.thinkLoad() * 100));
		lines.add("Phantoms: chat ambient=" + r.ambientLines.get() + " template=" + r.templateReplies.get() + " llm=" + r.llmCalls.get() + " llmFallback=" + r.llmFallbacks.get() + " llmDenied=" + r.llmDenied.get() + " brain=" + PhantomConfig.CHAT_BRAIN + " (" + r.getLlmBrain().name() + " available=" + r.getLlmBrain().isAvailable() + ")");
		lines.add("Phantoms: " + PhantomEconomy.stats());
		lines.add("Phantoms: " + PhantomStores.stats());
		lines.add("Phantoms: " + PhantomParty.stats());
		lines.add("Phantoms: " + PhantomClans.stats());
		lines.add("Phantoms: " + PhantomStage.status());
		lines.add("Phantoms: " + PhantomEndgame.stats());
		lines.add("Phantoms: " + PhantomLodManager.getInstance().stats());
		lines.add("Phantoms: " + PhantomCombatEngine.getInstance().stats());
		lines.add("Phantoms: " + PhantomTuringGuard.getInstance().stats() + " " + PhantomConstantPartyManager.getInstance().stats() + " " + PhantomRelationshipMemory.getInstance().stats() + " " + PhantomCrestFactory.stats() + " " + PhantomInteractionHandler.stats() + " " + PhantomPathHumanizer.stats());
		lines.add("Phantoms: " + PhantomMarketPricing.getInstance().stats() + " " + PhantomPoliticsEngine.getInstance().stats() + " " + PhantomSevenSignsManor.getInstance().stats());
		lines.add("Phantoms: " + PhantomProgressionEngine.getInstance().stats() + " " + PhantomRaidBossCoordinator.getInstance().stats() + " " + PhantomEventDirector.getInstance().stats() + " " + PhantomMemoryPersistence.getInstance().stats());
		lines.add("Phantoms: " + PhantomUtilityPlanner.getInstance().stats() + " " + PhantomThreatAssessor.getInstance().stats() + " " + PhantomSpotIntelligence.getInstance().stats() + " " + PhantomTacticalBrain.getInstance().stats() + " " + PhantomSupplyManager.getInstance().stats() + " " + PhantomConversationMemory.getInstance().stats() + " " + PhantomWorldPopulator.getInstance().stats());
		lines.add("Phantoms: " + PhantomChatActionBridge.getInstance().stats() + " " + PhantomTradeNegotiator.getInstance().stats() + " " + PhantomSpatialChoreography.getInstance().stats());
		lines.add("Phantoms: " + PhantomLearningEngine.getInstance().stats() + " " + PhantomInterludeAtlas.stats() + " " + PhantomEpicTactics.stats());
		lines.add("Phantoms: psychology " + PhantomPsychologyEngine.getInstance().compactSummary());
		lines.add("Phantoms: " + PhantomTrainFarmer.getInstance().stats() + " " + PhantomPartyRecruiter.getInstance().stats());
		for (String raid : PhantomEndgame.raidSummary())
		{
			lines.add("Phantoms: raid " + raid);
		}
		final Map<String, Integer> homes = new java.util.TreeMap<>();
		final Map<Integer, Integer> levels = new java.util.TreeMap<>();
		final Map<String, Integer> races = new java.util.TreeMap<>();
		int stores = 0;
		for (PhantomBrain b : _active.values())
		{
			final Player p = b.getPlayer();
			homes.merge(b.getHomeTown(), 1, Integer::sum);
			levels.merge(p.getLevel(), 1, Integer::sum);
			races.merge(p.getRace() + (p.getPlayerClass().isMage() ? "/M" : "/F"), 1, Integer::sum);
			if (p.isInStoreMode())
			{
				stores++;
			}
		}
		lines.add("Phantoms: homes=" + homes + " stores=" + stores + " stuck=" + PhantomWorld.STUCK_COUNT.get() + " badPlaces=" + PhantomWorld.badCount());
		lines.add("Phantoms: levels=" + levels);
		lines.add("Phantoms: races=" + races);
		return lines;
	}
	
	public static String townRu(String key)
	{
		return key == null ? "" : TOWN_RU.getOrDefault(key, key);
	}
	
	// ------------------------------------------------------------------ spawn / despawn
	
	/**
	 * Bring phantoms into the world, one every SpawnIntervalMs: stored ones first (where they logged out), then new level 1 characters at their race
	 * start - like players joining.
	 * @param count how many
	 * @param town ignored unless level &gt; 0
	 * @return how many were queued
	 */
	public int spawn(int count, String town)
	{
		return spawn(count, town, 0);
	}
	
	/**
	 * GM test spawn: with level &gt; 0, NEW characters of that level are created in the given (or a random) town; with level 0 it is the normal
	 * join (stored first, then fresh newbies).
	 * @param count how many
	 * @param town a town key from Towns (only with a level), or null
	 * @param level 0 for a normal join, otherwise the test level
	 * @return how many were queued
	 */
	public int spawn(int count, String town, int level)
	{
		final int room = Math.max(0, PhantomConfig.MAX_COUNT - _active.size() - _pending.get());
		final int n = Math.min(count, room);
		for (int i = 0; i < n; i++)
		{
			queue(town, level, (long) i * PhantomConfig.SPAWN_INTERVAL_MS);
		}
		return n;
	}
	
	private void spawnOne(String town, int level)
	{
		if (level > 0)
		{
			// GM test: a new character of that level in a town.
			final String townKey = (town != null) && PhantomConfig.TOWNS.containsKey(town) ? town : randomTown();
			final Player player = create(level);
			if (player == null)
			{
				_failed.incrementAndGet();
				return;
			}
			_created.incrementAndGet();
			final Location center = PhantomConfig.TOWNS.get(townKey);
			final Location loc = randomPointNear(center, PhantomConfig.TOWN_RADIUS / 2);
			player.setXYZInvisible(loc.getX(), loc.getY(), loc.getZ());
			enterWorld(player, townKey, false);
			return;
		}
		
		Integer storedId = null;
		if (PhantomConfig.RESUME_STORED)
		{
			synchronized (_stored)
			{
				while (!_stored.isEmpty() && (storedId == null))
				{
					final Integer id = _stored.pollFirst();
					if (World.getPlayer(id) == null)
					{
						storedId = id;
					}
				}
			}
		}
		Player player = null;
		boolean fresh = false;
		if (storedId != null)
		{
			if (_restoring.add(storedId))
			{
				player = (World.getPlayer(storedId) == null) ? Player.load(storedId) : null;
				if (player != null)
				{
					_restored.incrementAndGet();
				}
				else
				{
					_restoring.remove(storedId);
				}
			}
			if ((player == null) && (World.getPlayer(storedId) != null))
			{
				return; // restored concurrently as a buffer companion
			}
		}
		if (player == null)
		{
			player = create(1);
			if (player == null)
			{
				_failed.incrementAndGet();
				return;
			}
			_created.incrementAndGet();
			fresh = true;
		}
		// Logs in where the character is (a new one at its race start point), home is the nearest town it may use.
		final String home = PhantomWorld.nearestTown(player.getRace(), player.getLevel(), player.getX(), player.getY());
		try
		{
			enterWorld(player, home, fresh);
		}
		finally
		{
			if (storedId != null)
			{
				_restoring.remove(storedId);
			}
		}
	}
	
	private static String randomTown()
	{
		final List<String> names = PhantomConfig.townNames();
		return names.get(Rnd.get(names.size()));
	}
	
	/** @return a starting class by the race weights (RaceWeights) and MysticPercent; dwarves are fighters only. */
	private static PlayerClass pickStartingClass()
	{
		final List<PlayerClass> bases = new ArrayList<>();
		for (PlayerClass pc : PlayerClass.values())
		{
			if ((pc.level() == 0) && (PlayerTemplateData.getInstance().getTemplate(pc) != null))
			{
				bases.add(pc);
			}
		}
		int total = 0;
		for (int w : PhantomConfig.RACE_WEIGHTS.values())
		{
			total += w;
		}
		org.l2jmobius.gameserver.entity.actor.enums.creature.Race race = null;
		if (total > 0)
		{
			int roll = Rnd.get(total);
			for (Map.Entry<org.l2jmobius.gameserver.entity.actor.enums.creature.Race, Integer> e : PhantomConfig.RACE_WEIGHTS.entrySet())
			{
				roll -= e.getValue();
				if (roll < 0)
				{
					race = e.getKey();
					break;
				}
			}
		}
		final boolean mystic = Rnd.get(100) < PhantomConfig.MYSTIC_PERCENT;
		final List<PlayerClass> fit = new ArrayList<>();
		for (PlayerClass pc : bases)
		{
			if (((race == null) || (pc.getRace() == race)) && (pc.isMage() == mystic))
			{
				fit.add(pc);
			}
		}
		if (fit.isEmpty())
		{
			for (PlayerClass pc : bases)
			{
				if ((race == null) || (pc.getRace() == race))
				{
					fit.add(pc);
				}
			}
		}
		final List<PlayerClass> from = fit.isEmpty() ? bases : fit;
		return from.get(Rnd.get(from.size()));
	}
	
	/**
	 * A new character on the phantom account, made like CharacterCreate makes a player's: starting class (race weights), random name and look,
	 * the race start point, the initial equipment, starting adena and skills of the template. Level 1 for normal spawns; a GM test level also
	 * gets professions, gear and supplies for that level.
	 * @param level 1, or a GM test level
	 * @return the loaded character (offline, not in the world yet), or null
	 */
	private Player create(int level)
	{
		return create(level, false);
	}
	
	private Player create(int level, boolean preferCrafter)
	{
		final PlayerClass base = preferCrafter ? PlayerClass.DWARVEN_FIGHTER : pickStartingClass();
		final PlayerTemplate template = PlayerTemplateData.getInstance().getTemplate(base);
		final String name = generateName();
		if (name == null)
		{
			return null;
		}
		final boolean female = Rnd.nextBoolean();
		final PlayerAppearance app = new PlayerAppearance((byte) Rnd.get(3), (byte) Rnd.get(4), (byte) Rnd.get(female ? 7 : 5), female);
		final Player player;
		synchronized (CharInfoTable.getInstance())
		{
			if (CharInfoTable.getInstance().doesCharNameExist(name))
			{
				return null;
			}
			player = Player.create(template, PhantomConfig.ACCOUNT, name, app);
		}
		if (player == null)
		{
			return null;
		}
		World.addObject(player);
		if (org.l2jmobius.gameserver.config.PlayerConfig.STARTING_ADENA > 0)
		{
			player.addAdena(ItemProcessType.REWARD, org.l2jmobius.gameserver.config.PlayerConfig.STARTING_ADENA, null, false);
		}
		final Location creation = template.getCreationPoint();
		player.setXYZInvisible(creation.getX(), creation.getY(), creation.getZ());
		
		final Collection<InitialEquipment> equipment = InitialEquipmentData.getInstance().getClassEquipment(player.getPlayerClass());
		if (equipment != null)
		{
			for (InitialEquipment eq : equipment)
			{
				final Item item = player.getInventory().addItem(ItemProcessType.REWARD, eq.getId(), eq.getCount(), player, null);
				if ((item != null) && item.isEquipable() && eq.isEquipped())
				{
					player.getInventory().equipItem(item);
				}
			}
		}
		
		if (level > 1)
		{
			// Stage-living or GM test spawn: advance level, class transfers, skills, gear & auto-soulshots.
			player.addExpAndSp(ExperienceData.getInstance().getExpForLevel(level) - player.getExp(), 0);
			if (preferCrafter && (level >= 20))
			{
				final int crafterClassId = level >= 76 ? PlayerClass.MAESTRO.getId() : (level >= 40 ? PlayerClass.WARSMITH.getId() : PlayerClass.ARTISAN.getId());
				player.setPlayerClass(crafterClassId);
				player.setBaseClass(crafterClassId);
			}
			else
			{
				PhantomGear.changeClassForBootstrap(player);
				PhantomGear.changeClassForBootstrap(player);
			}
			PhantomGear.learnSkills(player);
			PhantomGear.equipForLevel(player, false);
			final int bootstrapAdena = PhantomConfig.STRICT_X1_ECONOMY ? (level * PhantomConfig.BOOTSTRAP_ADENA_PER_LEVEL) : (level * 4000);
			if (bootstrapAdena > 0)
			{
				player.addAdena(ItemProcessType.REWARD, bootstrapAdena, null, false);
			}
			PhantomGear.restock(player);
			PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(player, true);
		}
		else
		{
			PhantomGear.learnSkills(player);
		}
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		player.setCurrentCp(player.getMaxCp());
		player.getVariables().set(GEN_VAR, 2);
		// Same as CharacterCreate: store, leave the world, and log in again from the database.
		final int objectId = player.getObjectId();
		player.setOnlineStatus(true, false);
		Disconnection.of(player).storeAndDelete();
		return Player.load(objectId);
	}
	
	private static String generateName()
	{
		for (int attempt = 0; attempt < 80; attempt++)
		{
			String name;
			final int style = Rnd.get(100);
			if (style < 34)
			{
				// Natural fantasy syllable name.
				name = SYL_A[Rnd.get(SYL_A.length)] + SYL_B[Rnd.get(SYL_B.length)] + (Rnd.get(3) == 0 ? SYL_B[Rnd.get(SYL_B.length)] : "") + (Rnd.get(3) == 0 ? SYL_C[Rnd.get(SYL_C.length)] : "");
			}
			else if (style < 62)
			{
				// Authentic Interlude handle with optional short suffix.
				final String base = INTERLUDE_HANDLES[Rnd.get(INTERLUDE_HANDLES.length)];
				final int mod = Rnd.get(100);
				if (mod < 45)
				{
					name = base;
				}
				else if (mod < 75)
				{
					name = base + Rnd.get(10, 99);
				}
				else
				{
					name = base + SYL_B[Rnd.get(SYL_B.length)];
				}
			}
			else if (style < 82)
			{
				// Two-word compound player nick.
				name = WORD_A[Rnd.get(WORD_A.length)] + WORD_B[Rnd.get(WORD_B.length)] + (Rnd.get(5) == 0 ? String.valueOf(Rnd.get(1, 99)) : "");
			}
			else
			{
				// Human Russian/CIS nickname with subtle suffix (avoiding 4-digit bot years).
				final String nick = NICKS[Rnd.get(NICKS.length)];
				final int mod = Rnd.get(100);
				name = mod < 35 ? nick : (mod < 75 ? nick + Rnd.get(10, 99) : nick + SYL_C[Rnd.get(SYL_C.length)]);
			}
			name = name.replaceAll("[^A-Za-z0-9]", "");
			if ((name.length() < 3) || (name.length() > 16) || CharInfoTable.getInstance().doesCharNameExist(name))
			{
				continue;
			}
			return name;
		}
		return null;
	}
	
	private void enterWorld(Player player, String town, boolean fresh)
	{
		if (player.isDead())
		{
			// Logged out dead: "to village".
			player.doRevive();
			final Location loc = randomPointNear(PhantomConfig.TOWNS.get(town), PhantomConfig.TOWN_RADIUS / 2);
			player.setXYZInvisible(loc.getX(), loc.getY(), loc.getZ());
		}
		player.setOnlineStatus(true, false);
		player.setRunning();
		player.standUp();
		player.spawnMe(player.getX(), player.getY(), player.getZ());
		org.l2jmobius.gameserver.mechanics.script.Quest.playerEnter(player);
		player.setOnlineStatus(true, true);
		// Like EnterWorld.notifyClanMembers: the clan sees the member online (leader actions, online lists, clan chat).
		final org.l2jmobius.gameserver.entity.clan.Clan clan = player.getClan();
		if ((clan != null) && (clan.getClanMember(player.getObjectId()) != null))
		{
			clan.getClanMember(player.getObjectId()).setPlayer(player);
		}
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		player.setCurrentCp(player.getMaxCp());
		if (player.getVariables().getInt(GEN_VAR, 0) < 2)
		{
			player.getVariables().set(GEN_VAR, 2);
		}
		if (!fresh)
		{
			PhantomGear.restock(player);
		}
		final boolean farmer = Rnd.get(100) < PhantomConfig.FARM_PERCENT;
		final PhantomBrain brain = new PhantomBrain(player, town, farmer, fresh);
		_active.put(player.getObjectId(), brain);
		_byName.put(player.getName().toLowerCase(), brain);
	}
	
	/**
	 * Remove phantoms from the world (stored, not deleted): they log in again on the next spawn.
	 * @param count how many, or a negative number for all
	 * @return how many were removed
	 */
	public int despawn(int count)
	{
		int done = 0;
		for (PhantomBrain brain : new ArrayList<>(_active.values()))
		{
			if ((count >= 0) && (done >= count))
			{
				break;
			}
			despawn(brain);
			done++;
		}
		return done;
	}
	
	public void despawn(PhantomBrain brain)
	{
		brain.stop();
		final Player p = brain.getPlayer();
		if (_active.remove(p.getObjectId()) == null)
		{
			return;
		}
		_byName.remove(p.getName().toLowerCase());
		_claims.values().removeIf(v -> v == p.getObjectId());
		PhantomChatRouter.getInstance().forget(p.getObjectId());
		PhantomSpatialChoreography.getInstance().forget(p.getObjectId());
		PhantomLodManager.getInstance().remove(p.getObjectId());
		PhantomCombatEngine.getInstance().remove(p.getObjectId());
		PhantomBuffEngine.getInstance().remove(p.getObjectId());
		PhantomUtilityPlanner.getInstance().forget(p.getObjectId());
		PhantomThreatAssessor.getInstance().forget(p.getObjectId());
		try
		{
			if (p.isSitting())
			{
				p.standUp();
			}
			Disconnection.of(p).storeAndDelete();
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: despawn of " + p.getName() + " failed: " + e);
		}
		synchronized (_stored)
		{
			_stored.addLast(p.getObjectId());
		}
	}
	
	/**
	 * Despawn every phantom and delete all characters of the phantom account (items, skills, quests... via the normal character deletion).
	 * @return how many characters were deleted
	 */
	public int purge()
	{
		despawn(-1);
		PhantomLodManager.getInstance().clear();
		PhantomCombatEngine.getInstance().clear();
		PhantomConstantPartyManager.getInstance().clear();
		PhantomRelationshipMemory.getInstance().clear();
		PhantomTuringGuard.getInstance().clear();
		PhantomUtilityPlanner.getInstance().clear();
		PhantomSpotIntelligence.getInstance().clear();
		PhantomConversationMemory.getInstance().clear();
		PhantomMarketPricing.getInstance().clear();
		PhantomCraftShopManager.getInstance().clear();
		PhantomPoliticsEngine.getInstance().clear();
		PhantomOlympiadTactics.getInstance().clear();
		PhantomSevenSignsManor.getInstance().clear();
		PhantomProgressionEngine.getInstance().clear();
		PhantomRaidBossCoordinator.getInstance().clear();
		PhantomTrainFarmer.getInstance().clear();
		PhantomPartyRecruiter.getInstance().clear();
		PhantomEventDirector.getInstance().clear();
		PhantomMemoryPersistence.getInstance().clear();
		loadStored();
		final int clans = PhantomClans.destroyAll();
		if (clans > 0)
		{
			LOGGER.info("Phantoms: purge disbanded " + clans + " phantom clans.");
		}
		final List<Integer> ids;
		synchronized (_stored)
		{
			ids = new ArrayList<>(_stored);
			_stored.clear();
		}
		for (int id : ids)
		{
			CharInfoTable.getInstance().removeName(id);
			GameClient.deleteCharByObjId(id);
		}
		return ids.size();
	}
	
	// ------------------------------------------------------------------ claims, spots, movement
	
	public boolean claim(Monster mob, Player phantom)
	{
		final Integer owner = _claims.putIfAbsent(mob.getObjectId(), phantom.getObjectId());
		return (owner == null) || (owner == phantom.getObjectId());
	}
	
	public boolean isClaimedByOther(Monster mob, Player phantom)
	{
		final Integer owner = _claims.get(mob.getObjectId());
		return (owner != null) && (owner != phantom.getObjectId()) && _active.containsKey(owner);
	}
	
	public void release(Monster mob, Player phantom)
	{
		_claims.remove(mob.getObjectId(), phantom.getObjectId());
	}
	
	private static String spotKey(PhantomSpots.Spot spot)
	{
		return (spot.anchor().getX() / 1500) + ":" + (spot.anchor().getY() / 1500);
	}
	
	/** @return false if the spot already has SpotMaxPhantoms phantoms (the crowd spreads). */
	public boolean joinSpot(PhantomBrain brain, PhantomSpots.Spot spot)
	{
		return joinSpot(brain, spot, PhantomConfig.SPOT_MAX_PHANTOMS);
	}
	
	/** @return false if the spot already has max phantoms (the crowd spreads). */
	public boolean joinSpot(PhantomBrain brain, PhantomSpots.Spot spot, int max)
	{
		leaveSpot(brain);
		final String key = spotKey(spot);
		final Set<Integer> set = _spots.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet());
		if (set.size() >= max)
		{
			return false;
		}
		set.add(brain.getPlayer().getObjectId());
		_spotOf.put(brain.getPlayer().getObjectId(), key);
		return true;
	}
	
	public void leaveSpot(PhantomBrain brain)
	{
		final String key = _spotOf.remove(brain.getPlayer().getObjectId());
		if (key != null)
		{
			final Set<Integer> set = _spots.get(key);
			if (set != null)
			{
				set.remove(brain.getPlayer().getObjectId());
				if (set.isEmpty())
				{
					_spots.remove(key, set);
				}
			}
		}
	}
	
	/**
	 * CPU guard: a long move whose straight line is blocked needs a path search; at most MovePathsPerSecond of them for all phantoms, the rest
	 * wait for their next think.
	 * @param player the phantom
	 * @param loc the destination
	 * @return true if the move may go now
	 */
	public boolean allowMove(Player player, Location loc)
	{
		if ((PhantomConfig.MOVE_PATHS_PER_SECOND <= 0) || ((Math.abs(loc.getX() - player.getX()) + Math.abs(loc.getY() - player.getY())) < 300) || GeoEngine.getInstance().canMoveToTarget(player.getX(), player.getY(), player.getZ(), loc.getX(), loc.getY(), loc.getZ(), player.getInstanceId()))
		{
			return true;
		}
		final long sec = System.currentTimeMillis() / 1000;
		if (sec != _moveSecond)
		{
			_moveSecond = sec;
			_moveBudget.set(0);
		}
		if (_moveBudget.incrementAndGet() > PhantomConfig.MOVE_PATHS_PER_SECOND)
		{
			movesDeferred.incrementAndGet();
			return false;
		}
		return true;
	}
	
	/**
	 * CPU guard for the phantoms' own path searches (PhantomWalker): at most MovePathsPerSecond per second for all phantoms.
	 * @return true if a path search may run now
	 */
	public boolean takePathBudget()
	{
		if (PhantomConfig.MOVE_PATHS_PER_SECOND <= 0)
		{
			return true;
		}
		final long sec = System.currentTimeMillis() / 1000;
		if (sec != _moveSecond)
		{
			_moveSecond = sec;
			_moveBudget.set(0);
		}
		if (_moveBudget.incrementAndGet() > PhantomConfig.MOVE_PATHS_PER_SECOND)
		{
			movesDeferred.incrementAndGet();
			return false;
		}
		return true;
	}
	
	public static Location randomPointNear(Location center, int radius)
	{
		for (int i = 0; i < 8; i++)
		{
			final double angle = Rnd.nextDouble() * Math.PI * 2;
			final int r = Rnd.get(Math.max(1, radius));
			final int x = center.getX() + (int) (Math.cos(angle) * r);
			final int y = center.getY() + (int) (Math.sin(angle) * r);
			final int z = GeoEngine.getInstance().getHeight(x, y, center.getZ());
			if ((Math.abs(z - center.getZ()) < 250) && GeoEngine.getInstance().canMoveToTarget(center.getX(), center.getY(), center.getZ(), x, y, z, 0))
			{
				return new Location(x, y, z);
			}
		}
		return new Location(center.getX(), center.getY(), center.getZ());
	}
	
	// ------------------------------------------------------------------ chat
	
	/** Background chatter: a few phantoms talk nearby, rarely shout or trade (lines from the corpora, per-minute rates from the config). */
	private void chatTick()
	{
		if (!PhantomConfig.CHAT_ENABLED || _active.isEmpty())
		{
			return;
		}
		try
		{
			final List<PhantomBrain> list = new ArrayList<>(_active.values());
			Collections.shuffle(list);
			final double perTick = PhantomConfig.CHAT_TICK_SEC / 60.0;
			final int local = chance(PhantomConfig.CHAT_LOCAL_PER_MINUTE * perTick);
			final int shout = chance(PhantomConfig.CHAT_SHOUT_PER_MINUTE * perTick);
			final int trade = chance(PhantomConfig.CHAT_TRADE_PER_MINUTE * perTick);
			int i = 0;
			for (int n = 0; (n < local) && (i < list.size()); n++, i++)
			{
				final PhantomBrain b = list.get(i);
				final boolean inTown = b.getState() == PhantomBrain.State.TOWN;
				PhantomChatRouter.getInstance().ambient(new ChatEvent(ChatEvent.Kind.AMBIENT, b.getPlayer(), null, inTown ? (Rnd.nextBoolean() ? "amb_town" : "town") : (Rnd.nextBoolean() ? "train" : "amb_train")));
			}
			for (int n = 0; (n < shout) && (i < list.size()); n++, i++)
			{
				final Player p = list.get(i).getPlayer();
				final String line = PhantomChat.line(Rnd.nextBoolean() ? "amb_shout" : "shout", PhantomChat.persona(p), Map.of("lvl", String.valueOf(p.getLevel())));
				PhantomChat.shout(p, ChatType.SHOUT, line);
			}
			for (int n = 0; (n < trade) && (i < list.size()); n++, i++)
			{
				final Player p = list.get(i).getPlayer();
				final String line = PhantomChat.line(Rnd.nextBoolean() ? "amb_trade" : "trade", PhantomChat.persona(p), Map.of());
				PhantomChat.shout(p, ChatType.TRADE, line);
			}
			// Store owners advertise what their store really sells / buys.
			final int adverts = chance(PhantomConfig.CHAT_TRADE_PER_MINUTE * perTick * PhantomConfig.SHOP_TRADE_CHAT_STORE_PERCENT / 100.0);
			if (adverts > 0)
			{
				int n = 0;
				for (PhantomBrain b : list)
				{
					if ((n < adverts) && PhantomStores.isOpen(b.getPlayer()))
					{
						final String line = PhantomStores.advertWithTradeAd(b.getPlayer());
						if (line != null)
						{
							PhantomChat.shout(b.getPlayer(), ChatType.TRADE, line);
							n++;
						}
					}
				}
			}
			// Party chat (groups and live parties) and clan chat.
			final int party = chance(PhantomConfig.PARTY_CHAT_PER_MINUTE * perTick);
			final int clan = chance(PhantomConfig.CLAN_CHAT_PER_MINUTE * perTick);
			int np = 0;
			int nc = 0;
			for (PhantomBrain b : list)
			{
				if ((np >= party) && (nc >= clan))
				{
					break;
				}
				final Player p = b.getPlayer();
				if ((np < party) && b.isFollowing() && p.isInParty())
				{
					PhantomParty.partyLine(p, Rnd.nextBoolean() ? "group_banter" : "amb_group_banter");
					np++;
				}
				else if ((nc < clan) && (p.getClan() != null))
				{
					PhantomClans.chat(p);
					nc++;
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: chat tick error: " + e);
		}
	}
	
	private static int chance(double expected)
	{
		int n = (int) expected;
		if (Rnd.nextDouble() < (expected - n))
		{
			n++;
		}
		return n;
	}
	
	/** Hook from ChatWhisper: a player whispered to a phantom. */
	public void onWhisper(Player sender, Player phantom, String text)
	{
		if (isPhantom(sender))
		{
			return;
		}
		if (PhantomPartyRecruiter.getInstance().onLivePlayerChat(sender, ChatType.WHISPER, text, phantom.getObjectId()))
		{
			return;
		}
		PhantomChatRouter.getInstance().direct(new ChatEvent(ChatEvent.Kind.WHISPER, phantom, sender, text));
	}
	
	/** Hook from RequestJoinParty: a player invited a phantom; it accepts within reason (level gap, current activity) or declines with a chat answer. */
	public void onPartyInvite(Player requestor, Player phantom)
	{
		PhantomInteractionHandler.onPartyInvite(requestor, phantom);
	}
	
	/**
	 * Smooth 24-hour diurnal online curve: staggers organic logins and logouts so online count rises in prime-time
	 * and tapers naturally at night, respecting character session durations and avoiding mid-combat despawns.
	 */
	private void diurnalTick()
	{
		if (!PhantomConfig.DIURNAL_ENABLED || (_targetPopulation <= 0))
		{
			return;
		}
		final int hour = LocalTime.now().getHour();
		final int desired = PhantomPersona.targetOnlineCount(_targetPopulation, hour);
		final int current = _active.size();
		final int pending = _pending.get();
		final long now = System.currentTimeMillis();
		if (current > (desired + 2))
		{
			final int toDrop = Math.min(3, current - desired);
			final List<PhantomBrain> candidates = new ArrayList<>();
			for (PhantomBrain b : _active.values())
			{
				final PhantomBrain.State st = b.getState();
				if (((st == PhantomBrain.State.TOWN) || (st == PhantomBrain.State.REST)) && !b.getPlayer().isInCombat() && !b.getPlayer().isInParty())
				{
					candidates.add(b);
				}
			}
			// Prefer session-expired or lowest hour-affinity phantoms first.
			candidates.sort((a, b) ->
			{
				final boolean ea = a.isSessionExpired(now);
				final boolean eb = b.isSessionExpired(now);
				if (ea != eb)
				{
					return ea ? -1 : 1;
				}
				return Double.compare(a.getPersona().activityAffinity(hour), b.getPersona().activityAffinity(hour));
			});
			int dropped = 0;
			for (PhantomBrain b : candidates)
			{
				if (dropped >= toDrop)
				{
					break;
				}
				// Trader personas occasionally transition to a private store in town instead of logging out.
				if ((b.getPersona().archetype() == PhantomPersona.Archetype.TRADER_CRAFTER) && PhantomConfig.SHOP_ENABLED && !b.getPlayer().isInStoreMode() && (Rnd.get(100) < 35))
				{
					continue;
				}
				despawn(b);
				dropped++;
			}
		}
		else if ((current + pending) < (desired - 2))
		{
			final int toAdd = Math.min(3, desired - (current + pending));
			for (int i = 0; i < toAdd; i++)
			{
				queue(null, 0, PhantomPersona.humanDelayMs(5_000L, 45_000L));
			}
		}
	}
	
	/** Detects when a live player buffs, heals, or resurrects a phantom and triggers a human-like thank-you reaction. */
	private void onCreatureSkillUse(OnCreatureSkillUse event)
	{
		if (!PhantomConfig.SOCIAL_REACTION_ENABLED || _active.isEmpty())
		{
			return;
		}
		final Creature caster = event.getCaster();
		if (!(caster instanceof Player realPlayer) || isPhantom(realPlayer))
		{
			return;
		}
		final Skill skill = event.getSkill();
		if ((skill == null) || skill.isDebuff())
		{
			return;
		}
		final boolean helpful = skill.hasEffectType(EffectType.HEAL, EffectType.CPHEAL, EffectType.MANAHEAL_BY_LEVEL, EffectType.MANAHEAL_PERCENT, EffectType.RESURRECTION, EffectType.RESURRECTION_SPECIAL, EffectType.BUFF);
		if (!helpful)
		{
			return;
		}
		final Creature primary = event.getTarget();
		if ((primary instanceof Player p) && isPhantom(p))
		{
			final PhantomBrain brain = _active.get(p.getObjectId());
			if (brain != null)
			{
				brain.onHelpfulSkillFromPlayer(realPlayer, skill);
			}
			return;
		}
		final Collection<WorldObject> targets = event.getTargets();
		if (targets != null)
		{
			for (WorldObject obj : targets)
			{
				if ((obj instanceof Player p) && isPhantom(p))
				{
					final PhantomBrain brain = _active.get(p.getObjectId());
					if (brain != null)
					{
						brain.onHelpfulSkillFromPlayer(realPlayer, skill);
						return;
					}
				}
			}
		}
	}
	
	/** Detects live player PvP attacks on phantoms and KS hits on a phantom's claimed monster. */
	private void onCreatureDamageReceived(OnCreatureDamageReceived event)
	{
		if (_active.isEmpty())
		{
			return;
		}
		final Creature attacker = event.getAttacker();
		if (!(attacker instanceof Player realPlayer) || isPhantom(realPlayer))
		{
			return;
		}
		final Creature target = event.getTarget();
		if ((target instanceof Player victim) && isPhantom(victim))
		{
			final PhantomBrain brain = _active.get(victim.getObjectId());
			if (brain != null)
			{
				brain.onPlayerAttackedMe(realPlayer);
			}
		}
		else if (target instanceof Monster mob)
		{
			final Integer ownerId = _claims.get(mob.getObjectId());
			if (ownerId != null)
			{
				final PhantomBrain brain = _active.get(ownerId);
				if (brain != null)
				{
					brain.onPlayerHitMyTarget(realPlayer, mob);
				}
			}
		}
	}
	
	/** Global chat listener: a live player wrote a nearby phantom's name in general chat, or any phantom's name in shout / trade. */
	private void onPlayerChat(OnPlayerChat event)
	{
		final Player sender = event.getPlayer();
		if ((sender == null) || isPhantom(sender) || _active.isEmpty())
		{
			return;
		}
		final ChatType type = event.getChatType();
		if (type == ChatType.PARTY)
		{
			// A live player talking in a party with phantoms: one phantom member may answer (only when addressed by name or with a question).
			final org.l2jmobius.gameserver.entity.groups.Party party = sender.getParty();
			final String text = event.getText();
			if ((party == null) || (text == null) || (text.length() < 2))
			{
				return;
			}
			final String lower = text.toLowerCase();
			for (Player p : party.getMembers())
			{
				if (isPhantom(p) && (lower.contains(p.getName().toLowerCase()) || lower.contains("?")))
				{
					PhantomChatRouter.getInstance().direct(new ChatEvent(ChatEvent.Kind.PARTY_MENTION, p, sender, text));
					return;
				}
			}
			return;
		}
		if ((type != ChatType.GENERAL) && (type != ChatType.SHOUT) && (type != ChatType.TRADE))
		{
			return;
		}
		final String text = event.getText();
		if (text == null)
		{
			return;
		}
		if (PhantomPartyRecruiter.getInstance().onLivePlayerChat(sender, type, text))
		{
			return;
		}
		if (text.length() < 3)
		{
			return;
		}
		final String lower = text.toLowerCase();
		if (type == ChatType.GENERAL)
		{
			for (Player p : World.getVisibleObjectsInRange(sender, Player.class, PhantomConfig.CHAT_MENTION_RADIUS))
			{
				if (isPhantom(p) && lower.contains(p.getName().toLowerCase()))
				{
					PhantomChatRouter.getInstance().direct(new ChatEvent(ChatEvent.Kind.MENTION, p, sender, text));
					return;
				}
			}
			return;
		}
		// Shout / trade: only a word that is exactly a phantom name (cheap lookup).
		for (String word : lower.split("[^a-z0-9]+"))
		{
			if (word.length() >= 3)
			{
				final PhantomBrain b = _byName.get(word);
				if (b != null)
				{
					PhantomChatRouter.getInstance().direct(new ChatEvent(ChatEvent.Kind.WHISPER, b.getPlayer(), sender, text));
					return;
				}
			}
		}
	}
	
	public static PhantomManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomManager INSTANCE = new PhantomManager();
	}
}
