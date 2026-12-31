/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 * Port of the phantom mod written for aCis by the server owner (phase 1: core).
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.l2jmobius.commons.util.ConfigReader;
import org.l2jmobius.gameserver.entity.Location;

/**
 * Settings from config/Custom/Phantom.ini. Everything is off by default (Enabled = False).
 */
public final class PhantomConfig
{
	private static final String FILE = "./config/Custom/Phantom.ini";
	
	public static boolean ENABLED;
	public static int MAX_COUNT;
	public static int AUTO_SPAWN_COUNT;
	public static int AUTO_SPAWN_DELAY_SEC;
	public static boolean RESUME_STORED;
	public static String ACCOUNT;
	public static int SPAWN_INTERVAL_MS;
	public static int TICK_PERIOD_MS;
	public static int THINK_MIN_MS;
	public static int THINK_MAX_MS;
	public static int FARM_PERCENT;
	// Fresh start (opening day).
	public static boolean PURGE_LEGACY;
	public static int OPENING_RAMP_MINUTES;
	public static int OPENING_RAMP_PERCENT;
	public static int OPENING_TRICKLE_MINUTES;
	public static final Map<org.l2jmobius.gameserver.entity.actor.enums.creature.Race, Integer> RACE_WEIGHTS = new LinkedHashMap<>();
	public static int MYSTIC_PERCENT;
	public static int GUIDE_VISIT_PERCENT;
	// Buff system.
	public static boolean BUFF_SYSTEM_ENABLED = true;
	// Dot knowledge base (config/phantom/kb): validated rows only.
	public static boolean KNOWLEDGE_BASE_ENABLED = true;
	public static boolean KNOWLEDGE_BASE_CHAT_ENABLED = true;
	public static int KNOWLEDGE_BASE_CHAT_PERCENT = 15;
	public static boolean KNOWLEDGE_BASE_SPOTS_ENABLED = true;
	public static boolean KNOWLEDGE_BASE_PARTY_BUFFS_ENABLED = true;
	// Dot endgame reference (config/phantom/kb/endgame): validated rows only.
	public static boolean ENDGAME_KB_ENABLED = true;
	public static boolean ENDGAME_KB_SEVEN_SIGNS_ENABLED = true;
	public static boolean ENDGAME_KB_SPOTS_ENABLED = true;
	public static boolean ENDGAME_KB_CURRENCY_ENABLED = true;
	public static boolean ENDGAME_KB_OLYMPIAD_ENABLED = true;
	public static boolean ENDGAME_KB_SIEGES_ENABLED = true;
	public static boolean ENDGAME_KB_EPICS_ENABLED = true;
	// Dot craft and economy reference (config/phantom/kb/economy): validated rows only.
	public static boolean CRAFT_ECONOMY_ENABLED = true;
	public static boolean GEAR_PROGRESSION_ENABLED = true;
	// Dot loot, trade and farm routine reference (config/phantom/kb/loot).
	public static boolean LOOT_ROUTINE_ENABLED = true;
	public static boolean LOOT_DECISIONS_ENABLED = true;
	public static boolean LOOT_FARM_ROUTINE_ENABLED = true;
	public static boolean LOOT_WAREHOUSE_ENABLED = true;
	public static boolean LOOT_BUDGET_ENABLED = true;
	public static boolean LOOT_ENCHANT_ENABLED = true;
	public static boolean LOOT_SPOT_INCOME_ENABLED = true;
	public static int LOOT_TOWN_WEIGHT_PERCENT = 50;
	public static boolean GEAR_NPC_TRADE_ENABLED = true;
	public static boolean GEAR_SKILL_LEARNING_ENABLED = true;
	public static boolean GEAR_LEARN_SKIP_SKILLS = false;
	public static boolean GEAR_PROGRESSION_SETS_ENABLED = true;
	public static boolean GEAR_CONSUMABLES_ENABLED = true;
	public static boolean GEAR_BUFF_DATA_ENABLED = true;
	public static boolean GEAR_MIN_KIT_GATE_ENABLED = true;
	public static int GEAR_BOOK_RESERVE_ADENA;
	public static int GEAR_SESSION_MINUTES;
	public static int GEAR_RESERVE_PERCENT;
	public static boolean DWARVEN_CRAFTING_ENABLED = true;
	public static boolean ECONOMY_PRICES_ENABLED = true;
	public static boolean TRADER_BEHAVIOR_ENABLED = true;
	public static int ECONOMY_PRICE_FALLBACK_PERCENT = 100;
	public static int ECONOMY_PRICE_MIN_PERCENT = 50;
	public static int ECONOMY_PRICE_MAX_PERCENT = 1000;
	public static int ECONOMY_BUY_PRICE_PERCENT = 80;
	public static int CRAFT_SHOT_RESERVE = 300;
	public static int CRAFT_MAX_PER_VISIT = 7;
	// A dwarf crafter in a party hands its crafted/spare shots to party members who are low (native trade, reserve kept).
	public static boolean CRAFT_PARTY_SHOT_SHARE_ENABLED = true;
	// Shots a party member gets from the crafter when it is low (topped up to this count).
	public static int CRAFT_PARTY_SHOT_TARGET = 200;
	// Chance (percent) that a phantom opens a private store in a town other than the trade towns (Giran, Dion, Gludio, Gludin).
	public static int STORE_OTHER_TOWN_PERCENT = 25;
	// Dot leveling plan (config/phantom/kb/leveling): validated rows only.
	public static boolean LEVELING_PLAN_ENABLED = true;
	public static boolean LEVELING_PLAN_SPOTS_ENABLED = true;
	public static boolean LEVELING_PLAN_COMBAT_META_ENABLED = true;
	public static int LEVELING_PLAN_MAX_SPOT_CANDIDATES = 4;
	// Dot personas and event-driven chat (config/phantom/kb/personas).
	public static boolean PERSONAS_ENABLED = true;
	public static boolean EVENT_CHAT_ENABLED = true;
	public static int EVENT_CHAT_PHANTOM_COOLDOWN_SEC = 60;
	public static int EVENT_CHAT_GLOBAL_COOLDOWN_SEC = 5;
	public static int EVENT_CHAT_GLOBAL_MAX_PER_MIN = 6;
	public static int EVENT_CHAT_MAX_PER_10MIN = 3;
	public static int EVENT_CHAT_ANTI_REPEAT_MIN = 30;
	public static int EVENT_CHAT_GENERAL_PERCENT = 10;
	public static int EVENT_CHAT_RARE_DROP_MIN_PRICE = 100000;
	public static boolean NEWBIE_HELPER_BUFFS_ENABLED = true;
	public static boolean NEWBIE_HELPER_TREAT_PHANTOMS_AS_NOVICES = true;
	public static boolean SELF_BUFFS_ENABLED = true;
	public static boolean PARTY_BUFFS_ENABLED = true;
	public static boolean BUFF_POTIONS_ENABLED = true;
	public static int BUFF_REFRESH_SECONDS = 120;
	public static int BUFF_TOWN_RADIUS = 3000;
	public static int BUFF_POTION_STOCK = 3;
	public static long BUFF_POTION_RESERVE_ADENA = 2000;
	public static boolean NEVER_FIGHT_UNBUFFED = true;
	public static boolean BUFFER_PAIRING_ENABLED = true;
	public static boolean BUFFER_ALTS_ENABLED = true;
	public static boolean BUFFER_ALTS_COUNT_TOWARD_POPULATION = true;
	public static boolean BUFFER_LFP_ENABLED = true;
	public static int BUFFER_ALT_CREATE_LEVEL = 15;
	public static int MAIN_TOWN_LEVEL;
	public static int WALK_MAX_DISTANCE;
	public static int NEWBIE_SPOT_MAX_PHANTOMS;
	public static int SHOP_MIN_LEVEL;
	public static long SHOP_MIN_WEALTH;
	public static int DEBUG_TRACE_COUNT;
	public static int STUCK_SECONDS;
	public static int BAD_PLACE_HOURS;
	public static int DEBUG_TRACE_SEC;
	public static final Map<String, Location> TOWNS = new LinkedHashMap<>();
	public static int TOWN_RADIUS;
	public static int TOWN_MIN_SEC;
	public static int TOWN_MAX_SEC;
	public static int TOWN_PAUSE_MIN_SEC = 5;
	public static int TOWN_PAUSE_MAX_SEC = 15;
	public static int TOWN_TRIP_MAX_SEC = 180;
	public static int FARM_MIN_MINUTES;
	public static int FARM_MAX_MINUTES;
	public static int FARM_RADIUS;
	public static int FARM_LEVEL_BELOW;
	public static int FARM_LEVEL_ABOVE;
	public static int SPOT_MAX_PHANTOMS;
	public static boolean WALK_TO_SPOT;
	public static int ARRIVAL_MIN_DISTANCE;
	public static int ARRIVAL_MAX_DISTANCE;
	public static int MOVE_PATHS_PER_SECOND;
	public static int REST_HP_PERCENT;
	public static int REST_MP_PERCENT;
	public static int REST_UNTIL_PERCENT;
	public static int POTION_HP_PERCENT;
	public static int REVIVE_DELAY_SEC;
	public static boolean PICKUP_LOOT;
	public static int PICKUP_RADIUS;
	public static boolean USE_SHOTS;
	public static int SUPPLY_SHOTS;
	public static int SUPPLY_POTIONS;
	public static int SUPPLY_ARROWS;
	public static int SELL_LOOT_PERCENT;
	public static int CLASS_CHANGE_SECOND_LEVEL;
	public static int CLASS_CHANGE_THIRD_LEVEL;
	public static int TITLE_PERCENT;
	public static int STATS_LOG_MINUTES;
	public static final List<String> TITLES = new ArrayList<>();
	public static final Map<String, TreeMap<Integer, int[]>> GEAR = new LinkedHashMap<>();
	
	// Chat (templates).
	public static boolean CHAT_ENABLED;
	public static String CHAT_FILE;
	public static String CHAT_RU_FILE;
	public static int CHAT_TICK_SEC;
	public static int CHAT_LOCAL_PER_MINUTE;
	public static int CHAT_SHOUT_PER_MINUTE;
	public static int CHAT_TRADE_PER_MINUTE;
	public static int CHAT_EVENT_PERCENT;
	public static int CHAT_REPLY_MIN_MS;
	public static int CHAT_REPLY_MAX_MS;
	public static int CHAT_MENTION_RADIUS;
	public static int CHAT_REPLY_COOLDOWN_SEC;
	
	// Chat brain seam (phase 2: Grok). Only a live player's direct address may reach the LLM.
	public static String CHAT_BRAIN;
	public static String GROK_API_KEY;
	public static String GROK_API_URL;
	public static String GROK_MODEL;
	public static int GROK_TIMEOUT_MS;
	public static int GROK_MAX_PER_PHANTOM_PER_MINUTE;
	public static int GROK_MAX_PER_PLAYER_PER_MINUTE;
	public static int GROK_HOURLY_BUDGET;
	public static int GROK_HISTORY_LINES;
	public static int GROK_MAX_REPLY_CHARS;
	
	// Economy: real adena flow with a safety floor.
	public static boolean STRICT_X1_ECONOMY = true;
	public static int BOOTSTRAP_ADENA_PER_LEVEL = 250;
	public static int GEAR_PRICE_PERCENT;
	public static int FLOOR_POTIONS;
	public static int FLOOR_SOE;
	
	// Private stores.
	public static boolean SHOP_ENABLED;
	public static int SHOP_PERCENT;
	public static int SHOP_MAX_PER_TOWN;
	public static int SHOP_MIN_MINUTES;
	public static int SHOP_MAX_MINUTES;
	public static int SHOP_BUY_STORE_PERCENT;
	public static int SHOP_STOCK_BUDGET_PERCENT;
	public static int SHOP_GEAR_STOCK_COST_PERCENT;
	public static int[] SHOP_PRICE_CONSUMABLE;
	public static int[] SHOP_PRICE_MATERIAL;
	public static int[] SHOP_PRICE_GEAR;
	public static int[] SHOP_BUY_PRICE_MATERIAL;
	public static int SHOP_TRADE_CHAT_STORE_PERCENT;
	
	// Party.
	public static int PARTY_INVITE_ACCEPT_PERCENT;
	public static int PARTY_MAX_LEVEL_GAP;
	public static int PARTY_MIN_MINUTES;
	public static int PARTY_MAX_MINUTES;
	public static int PARTY_CHAT_PER_MINUTE;
	public static int GROUP_PERCENT;
	public static int GROUP_SIZE_MAX;
	
	// Clans.
	public static boolean CLAN_ENABLED;
	public static int CLAN_COUNT;
	public static int CLAN_JOIN_PERCENT;
	public static int CLAN_CHAT_PER_MINUTE;
	public static int CLAN_MAX_LEVEL;
	
	// Human-like AI (personas, diurnal curve, town errands, social reactions, combat kiting, loot/typing delays).
	public static boolean DIURNAL_ENABLED = true;
	public static int DIURNAL_NIGHT_MIN_PERCENT = 25;
	public static int DIURNAL_DAY_BASE_PERCENT = 70;
	public static int DIURNAL_PRIME_PEAK_PERCENT = 100;
	public static int DIURNAL_PRIME_START_HOUR = 18;
	public static int DIURNAL_PRIME_END_HOUR = 23;
	public static int DIURNAL_CHECK_MINUTES = 5;
	public static int TOWN_ERRAND_WAIT_MIN_SEC = 8;
	public static int TOWN_ERRAND_WAIT_MAX_SEC = 35;
	public static int TOWN_AFK_MIN_SEC = 20;
	public static int TOWN_AFK_MAX_SEC = 90;
	public static boolean SOCIAL_REACTION_ENABLED = true;
	public static int SOCIAL_REACTION_COOLDOWN_SEC = 45;
	public static int LOOT_DELAY_MIN_MS = 350;
	public static int LOOT_DELAY_MAX_MS = 1400;
	public static boolean RANGED_KITE_ENABLED = true;
	public static int RANGED_KITE_MIN_DIST = 175;
	public static int RANGED_KITE_STEP_DIST = 260;
	public static boolean GEAR_VARIANCE_ENABLED = true;
	public static int CHAT_TYPING_MIN_MS = 2000;
	public static int CHAT_TYPING_MAX_MS = 6000;
	
	// Proximity LOD (Phase 2).
	public static boolean LOD_ENABLED = true;
	public static int LOD_MICRO_RADIUS = 3000;
	public static int LOD_MESO_RADIUS = 9000;
	public static double LOD_MESO_TICK_MULTIPLIER = 2.5;
	public static double LOD_MACRO_TICK_MULTIPLIER = 5.5;
	
	// Phase 3: Social, Relationship Memory, Constant Parties, Crests, Path Curvature, TuringGuard.
	public static boolean RELATIONSHIP_ENABLED = true;
	public static int RELATIONSHIP_MAX_PAIRS = 16384;
	public static boolean INTERACTIONS_ENABLED = true;
	public static int INTERACTION_DELAY_MIN_MS = 1500;
	public static int INTERACTION_DELAY_MAX_MS = 4500;
	public static boolean CP_ENABLED = true;
	public static int CP_MIN_SIZE = 4;
	public static int CP_MAX_SIZE = 9;
	public static int CP_LEVEL_GAP = 9;
	public static int CP_MAX_ACTIVE = 20;
	public static boolean CLAN_CREST_ENABLED = true;
	public static boolean PATH_HUMANIZER_ENABLED = true;
	public static boolean TURING_GUARD_ENABLED = true;
	public static int TURING_SYNC_BUCKET_MAX = 6;
	public static int TURING_CHAT_DEDUP_WINDOW_SEC = 45;
	// Phase 4: Dynamic economy, dwarf craft shops, clan politics, seven signs & manor.
	public static boolean DYNAMIC_ECONOMY_ENABLED = true;
	public static boolean CRAFT_SHOP_ENABLED = true;
	public static boolean POLITICS_ENABLED = true;
	public static boolean POLITICS_ALLOW_WAR_ON_LIVE_CLANS = false;
	public static int POLITICS_WAR_THRESHOLD = 60;
	public static int POLITICS_MAX_WARS = 4;
	public static int POLITICS_WAR_DURATION_MIN = 45;
	public static int POLITICS_WAR_COOLDOWN_MIN = 30;
	public static boolean SEVEN_SIGNS_ENABLED = true;
	public static int SEVEN_SIGNS_CATA_PERCENT = 18;
	public static boolean MANOR_ENABLED = true;
	// Phase 5: Living world (progression ceremonies, RB coordinator, event director, memory persistence).
	public static boolean PROGRESSION_CEREMONY_ENABLED = true;
	public static boolean RAID_COORD_ENABLED = true;
	public static int RAID_COORD_SCAN_SEC = 60;
	public static int RAID_COORD_MAX_ACTIVE = 2;
	public static int RAID_COORD_MIN_LEVEL = 20;
	public static int RAID_COORD_MAX_LEVEL = 75;
	public static int RAID_COORD_LEVEL_MARGIN = 8;
	public static boolean EVENT_DIRECTOR_ENABLED = true;
	public static double EVENT_DIRECTOR_COOLDOWN_MULT = 1.0;
	public static boolean MEMORY_PERSISTENCE_ENABLED = true;
	public static String MEMORY_PERSISTENCE_FILE = "data/phantom/state/phantom_memory.json";
	public static int MEMORY_PERSISTENCE_FLUSH_SEC = 180;
	
	// Phase 6: Cognitive & tactical AI + stage-aware world populator.
	public static boolean COGNITIVE_AI_ENABLED = true;
	public static int UTILITY_COMMITMENT_SEC = 90;
	public static boolean TACTICAL_PVP_FOCUS_ENABLED = true;
	public static boolean SPOT_INTELLIGENCE_ENABLED = true;
	public static String POPULATION_PRESET = "starter";
	public static boolean REAL_CLASS_QUESTS_ENABLED = true;

	// Side quests: newbie shot quests (lv6, lv9-12) and repeatable village adena quests (lv21-30).
	public static boolean SIDE_QUESTS_ENABLED = true;
	public static final java.util.Map<Integer, Boolean> SIDE_QUEST_TOGGLES = new java.util.HashMap<>();
	public static int SIDE_QUEST_ADENA_MIN_LEVEL = 21;
	public static int SIDE_QUEST_ADENA_MAX_LEVEL = 30;
	public static long SIDE_QUEST_ADENA_LOW_ADENA = 20000;
	public static int SIDE_QUEST_ADENA_INTERVAL_MIN = 40;
	public static int SIDE_QUEST_ADENA_TURNINS_PER_SESSION = 3;
	public static int SIDE_QUEST_ADENA_COOLDOWN_MIN = 20;
	
	public static boolean NEWBIE_COUPONS_ENABLED = true;
	public static boolean SHADOW_WEAPONS_ENABLED = true;

	/** Q317 and Q324 are optional fallbacks; both races already have their lv21 one-time adena quest. */
	public static boolean sideQuestDefault(int questId)
	{
		return (questId != 317) && (questId != 324);
	}
	
	public static boolean sideQuestEnabled(int questId)
	{
		final Boolean b = SIDE_QUEST_TOGGLES.get(questId);
		return (b == null) ? sideQuestDefault(questId) : b.booleanValue();
	}
	
	// Phase 7: Action-driven chat, live /trade negotiation & 3D spatial choreography.
	public static boolean CHAT_ACTIONS_ENABLED = true;
	public static boolean TRADE_NEGOTIATOR_ENABLED = true;
	public static long TRADE_NEGOTIATOR_MAX_ADENA_PER_DEAL = 500_000L;
	public static int TRADE_NEGOTIATOR_COOLDOWN_SEC = 30;
	public static boolean SPATIAL_CHOREOGRAPHY_ENABLED = true;
	
	// Phase 8: Self-learning adaptive AI, full D-S atlas & 7 epic boss tactics.
	public static boolean LEARNING_ENABLED = true;
	public static boolean PEER_LEARNING_OBSERVATIONS_ENABLED;
	public static boolean PEER_LEARNING_TRIALS_ENABLED;
	public static boolean FINISHER_LEARNING_ENABLED;
	public static boolean FINISHER_TRIALS_ENABLED;
	public static boolean LIFE_GOALS_ENABLED;
	// Phase 9: Destroyer/Warlord AoE train farming & Dynamic role-based LFP recruitment.
	public static boolean TRAIN_FARMING_ENABLED = true;
	public static int TRAIN_MAX_PULL_SIZE = 7;
	public static boolean DYNAMIC_LFP_ENABLED = true;
	public static int DYNAMIC_LFP_MAX_OPEN = 3;
	// Phase 12: Psychology, Attention, Fatigue, Individual Traits & Emotional State.
	public static boolean PSYCHOLOGY_ENABLED = true;
	public static double PSYCHOLOGY_FATIGUE_RATE_MULT = 1.0;
	public static int PSYCHOLOGY_REACTION_DELAY_CAP_MS = 650;
	public static double LEARNING_RATE = 0.15;
	public static double LEARNING_EXPLORE_C = 1.2;
	// Stage 2: In-game Episode Journal & Tactic/Route Evolution.
	public static boolean EPISODE_LEARNING_ENABLED = true;
	public static double EPISODE_EXPLORATION_RATE = 1.2;
	public static int EPISODE_JOURNAL_MAX_SIZE = 4096;
	public static int EPISODE_FLUSH_BATCH_SIZE = 64;
	public static int EPISODE_FLUSH_INTERVAL_SEC = 30;
	// Stage 2, Part 2: Imitation Learning (//phantom record).
	public static boolean IMITATION_LEARNING_ENABLED = true;
	public static int IMITATION_AFK_TIMEOUT_SEC = 45;
	public static double IMITATION_DOUGLAS_PEUCKER_EPSILON = 120.0;
	public static double IMITATION_PRIOR_WEIGHT = 12.0;
	public static int IMITATION_DECAY_HALF_LIFE_EPISODES = 40;
	
	// Server stages (Erica style).
	public static boolean STAGE_ENABLED;
	public static String STAGE_MODE;
	public static String STAGE_START_DATE;
	public static int STAGE_DEFAULT;
	public static int[] STAGE_DAYS;
	public static String[] STAGE_NAMES;
	public static int[] STAGE_LEVEL_CAPS;
	public static int[] STAGE_CLAN_LEVEL_CAPS;
	public static final Map<String, Integer> STAGE_ZONE_OPEN = new LinkedHashMap<>();
	
	private PhantomConfig()
	{
	}
	
	public static void load()
	{
		final ConfigReader c = new ConfigReader(FILE);
		ENABLED = c.getBoolean("Enabled", false);
		MAX_COUNT = c.getInt("MaxCount", 500);
		AUTO_SPAWN_COUNT = c.getInt("AutoSpawnCount", 0);
		AUTO_SPAWN_DELAY_SEC = c.getInt("AutoSpawnDelaySec", 30);
		RESUME_STORED = c.getBoolean("ReuseStoredPhantoms", true);
		ACCOUNT = c.getString("Account", "#phantoms");
		SPAWN_INTERVAL_MS = Math.max(10, c.getInt("SpawnIntervalMs", 100));
		TICK_PERIOD_MS = Math.max(50, c.getInt("TickPeriodMs", 250));
		THINK_MIN_MS = c.getInt("ThinkMinMs", 900);
		THINK_MAX_MS = Math.max(THINK_MIN_MS + 1, c.getInt("ThinkMaxMs", 2200));
		FARM_PERCENT = c.getInt("FarmPercent", 90);
		PURGE_LEGACY = c.getBoolean("PurgeLegacyPhantoms", true);
		OPENING_RAMP_MINUTES = Math.max(1, c.getInt("OpeningRampMinutes", 5));
		OPENING_RAMP_PERCENT = Math.max(0, Math.min(100, c.getInt("OpeningRampPercent", 75)));
		OPENING_TRICKLE_MINUTES = Math.max(0, c.getInt("OpeningTrickleMinutes", 40));
		RACE_WEIGHTS.clear();
		for (String t : c.getString("RaceWeights", "HUMAN:30,ELF:18,DARK_ELF:18,ORC:17,DWARF:17").split(","))
		{
			final String[] kv = t.trim().split(":");
			if (kv.length == 2)
			{
				try
				{
					RACE_WEIGHTS.put(org.l2jmobius.gameserver.entity.actor.enums.creature.Race.valueOf(kv[0].trim().toUpperCase()), Math.max(0, Integer.parseInt(kv[1].trim())));
				}
				catch (Exception e)
				{
					// Skip a broken entry.
				}
			}
		}
		MYSTIC_PERCENT = c.getInt("MysticPercent", 40);
		GUIDE_VISIT_PERCENT = c.getInt("NewbieGuidePercent", 35);
		BUFF_SYSTEM_ENABLED = c.getBoolean("BuffSystemEnabled", true);
		KNOWLEDGE_BASE_ENABLED = c.getBoolean("KnowledgeBaseEnabled", true);
		KNOWLEDGE_BASE_CHAT_ENABLED = c.getBoolean("KnowledgeBaseChatEnabled", true);
		KNOWLEDGE_BASE_CHAT_PERCENT = Math.max(0, Math.min(100, c.getInt("KnowledgeBaseChatPercent", 15)));
		KNOWLEDGE_BASE_SPOTS_ENABLED = c.getBoolean("KnowledgeBaseSpotsEnabled", true);
		KNOWLEDGE_BASE_PARTY_BUFFS_ENABLED = c.getBoolean("KnowledgeBasePartyBuffsEnabled", true);
		ENDGAME_KB_ENABLED = c.getBoolean("EndgameKbEnabled", true);
		ENDGAME_KB_SEVEN_SIGNS_ENABLED = c.getBoolean("EndgameKbSevenSignsEnabled", true);
		ENDGAME_KB_SPOTS_ENABLED = c.getBoolean("EndgameKbSpotsEnabled", true);
		ENDGAME_KB_CURRENCY_ENABLED = c.getBoolean("EndgameKbCurrencyEnabled", true);
		ENDGAME_KB_OLYMPIAD_ENABLED = c.getBoolean("EndgameKbOlympiadEnabled", true);
		ENDGAME_KB_SIEGES_ENABLED = c.getBoolean("EndgameKbSiegesEnabled", true);
		ENDGAME_KB_EPICS_ENABLED = c.getBoolean("EndgameKbEpicsEnabled", true);
		CRAFT_ECONOMY_ENABLED = c.getBoolean("CraftEconomyEnabled", true);
		GEAR_PROGRESSION_ENABLED = c.getBoolean("GearProgressionEnabled", true);
		LOOT_ROUTINE_ENABLED = c.getBoolean("LootRoutineEnabled", true);
		LOOT_DECISIONS_ENABLED = c.getBoolean("LootDecisionsEnabled", true);
		LOOT_FARM_ROUTINE_ENABLED = c.getBoolean("LootFarmRoutineEnabled", true);
		LOOT_WAREHOUSE_ENABLED = c.getBoolean("LootWarehouseEnabled", true);
		LOOT_BUDGET_ENABLED = c.getBoolean("LootBudgetEnabled", true);
		LOOT_ENCHANT_ENABLED = c.getBoolean("LootEnchantEnabled", true);
		LOOT_SPOT_INCOME_ENABLED = c.getBoolean("LootSpotIncomeEnabled", true);
		LOOT_TOWN_WEIGHT_PERCENT = Math.max(20, Math.min(90, c.getInt("LootTownWeightPercent", 50)));
		GEAR_NPC_TRADE_ENABLED = c.getBoolean("GearNpcTradeEnabled", true);
		GEAR_SKILL_LEARNING_ENABLED = c.getBoolean("GearSkillLearningEnabled", true);
		GEAR_LEARN_SKIP_SKILLS = c.getBoolean("GearLearnSkipSkills", false);
		GEAR_PROGRESSION_SETS_ENABLED = c.getBoolean("GearProgressionSetsEnabled", true);
		GEAR_CONSUMABLES_ENABLED = c.getBoolean("GearConsumablesEnabled", true);
		GEAR_BUFF_DATA_ENABLED = c.getBoolean("GearBuffDataEnabled", true);
		GEAR_MIN_KIT_GATE_ENABLED = c.getBoolean("GearMinKitGateEnabled", true);
		GEAR_BOOK_RESERVE_ADENA = c.getInt("GearBookReserveAdena", 2000);
		GEAR_SESSION_MINUTES = c.getInt("GearSessionMinutes", 60);
		GEAR_RESERVE_PERCENT = c.getInt("GearReservePercent", 30);
		DWARVEN_CRAFTING_ENABLED = c.getBoolean("DwarvenCraftingEnabled", true);
		ECONOMY_PRICES_ENABLED = c.getBoolean("EconomyPricesEnabled", true);
		TRADER_BEHAVIOR_ENABLED = c.getBoolean("TraderBehaviorEnabled", true);
		ECONOMY_PRICE_FALLBACK_PERCENT = Math.max(10, Math.min(1000, c.getInt("EconomyPriceFallbackPercent", 100)));
		ECONOMY_PRICE_MIN_PERCENT = Math.max(1, Math.min(100, c.getInt("EconomyPriceMinPercent", 50)));
		ECONOMY_PRICE_MAX_PERCENT = Math.max(100, Math.min(10000, c.getInt("EconomyPriceMaxPercent", 1000)));
		ECONOMY_BUY_PRICE_PERCENT = Math.max(10, Math.min(100, c.getInt("EconomyBuyPricePercent", 80)));
		CRAFT_SHOT_RESERVE = Math.max(0, c.getInt("CraftShotReserve", 300));
		CRAFT_MAX_PER_VISIT = Math.max(1, Math.min(50, c.getInt("CraftMaxPerVisit", 7)));
		CRAFT_PARTY_SHOT_SHARE_ENABLED = c.getBoolean("CraftPartyShotShareEnabled", true);
		CRAFT_PARTY_SHOT_TARGET = Math.max(1, c.getInt("CraftPartyShotTarget", 200));
		STORE_OTHER_TOWN_PERCENT = Math.max(0, Math.min(100, c.getInt("StoreOtherTownPercent", 25)));
		LEVELING_PLAN_ENABLED = c.getBoolean("LevelingPlanEnabled", true);
		LEVELING_PLAN_SPOTS_ENABLED = c.getBoolean("LevelingPlanSpotsEnabled", true);
		LEVELING_PLAN_COMBAT_META_ENABLED = c.getBoolean("LevelingPlanCombatMetaEnabled", true);
		LEVELING_PLAN_MAX_SPOT_CANDIDATES = Math.max(0, Math.min(12, c.getInt("LevelingPlanMaxSpotCandidates", 4)));
		PERSONAS_ENABLED = c.getBoolean("PersonasEnabled", true);
		EVENT_CHAT_ENABLED = c.getBoolean("EventChatEnabled", true);
		EVENT_CHAT_PHANTOM_COOLDOWN_SEC = Math.max(0, c.getInt("EventChatPhantomCooldownSec", 60));
		EVENT_CHAT_GLOBAL_COOLDOWN_SEC = Math.max(0, c.getInt("EventChatGlobalCooldownSec", 5));
		EVENT_CHAT_GLOBAL_MAX_PER_MIN = Math.max(0, c.getInt("EventChatGlobalMaxPerMin", 6));
		EVENT_CHAT_MAX_PER_10MIN = Math.max(0, c.getInt("EventChatMaxPer10Min", 3));
		EVENT_CHAT_ANTI_REPEAT_MIN = Math.max(0, c.getInt("EventChatAntiRepeatMin", 30));
		EVENT_CHAT_GENERAL_PERCENT = Math.max(0, Math.min(100, c.getInt("EventChatGeneralPercent", 10)));
		EVENT_CHAT_RARE_DROP_MIN_PRICE = Math.max(0, c.getInt("EventChatRareDropMinPrice", 100000));
		NEWBIE_HELPER_BUFFS_ENABLED = c.getBoolean("NewbieHelperBuffsEnabled", true);
		NEWBIE_HELPER_TREAT_PHANTOMS_AS_NOVICES = c.getBoolean("NewbieHelperTreatPhantomsAsNovices", true);
		SELF_BUFFS_ENABLED = c.getBoolean("SelfBuffsEnabled", true);
		PARTY_BUFFS_ENABLED = c.getBoolean("PartyBuffsEnabled", true);
		BUFF_POTIONS_ENABLED = c.getBoolean("BuffPotionsEnabled", true);
		BUFF_REFRESH_SECONDS = c.getInt("BuffRefreshSeconds", 120);
		BUFF_TOWN_RADIUS = c.getInt("BuffTownRadius", 3000);
		BUFF_POTION_STOCK = c.getInt("BuffPotionStock", 3);
		BUFF_POTION_RESERVE_ADENA = c.getLong("BuffPotionReserveAdena", 2000);
		NEVER_FIGHT_UNBUFFED = c.getBoolean("NeverFightUnbuffed", true);
		BUFFER_PAIRING_ENABLED = c.getBoolean("BufferPairingEnabled", true);
		BUFFER_ALTS_ENABLED = c.getBoolean("BufferAltsEnabled", true);
		BUFFER_ALTS_COUNT_TOWARD_POPULATION = c.getBoolean("BufferAltsCountTowardPopulation", true);
		BUFFER_LFP_ENABLED = c.getBoolean("BufferLfpEnabled", true);
		BUFFER_ALT_CREATE_LEVEL = c.getInt("BufferAltCreateLevel", 15);
		MAIN_TOWN_LEVEL = c.getInt("MainTownLevel", 20);
		WALK_MAX_DISTANCE = c.getInt("WalkMaxDistance", 9000);
		NEWBIE_SPOT_MAX_PHANTOMS = c.getInt("NewbieSpotMaxPhantoms", 10);
		SHOP_MIN_LEVEL = c.getInt("ShopMinLevel", 20);
		SHOP_MIN_WEALTH = c.getLong("ShopMinWealth", 30000);
		DEBUG_TRACE_COUNT = c.getInt("DebugTraceCount", 0);
		STUCK_SECONDS = Math.max(3, c.getInt("StuckSeconds", 8));
		BAD_PLACE_HOURS = Math.max(1, c.getInt("BadPlaceHours", 6));
		DEBUG_TRACE_SEC = Math.max(1, c.getInt("DebugTraceSec", 3));
		TOWN_RADIUS = c.getInt("TownRadius", 700);
		TOWN_MIN_SEC = c.getInt("TownMinSec", 30);
		TOWN_MAX_SEC = Math.max(TOWN_MIN_SEC + 1, c.getInt("TownMaxSec", 150));
		TOWN_PAUSE_MIN_SEC = Math.max(1, c.getInt("TownPauseMinSec", 5));
		TOWN_PAUSE_MAX_SEC = Math.max(TOWN_PAUSE_MIN_SEC, Math.min(30, c.getInt("TownPauseMaxSec", 15)));
		TOWN_TRIP_MAX_SEC = Math.max(60, c.getInt("TownTripMaxSec", 180));
		FARM_MIN_MINUTES = c.getInt("FarmMinMinutes", 15);
		FARM_MAX_MINUTES = Math.max(FARM_MIN_MINUTES + 1, c.getInt("FarmMaxMinutes", 45));
		FARM_RADIUS = c.getInt("FarmRadius", 1400);
		FARM_LEVEL_BELOW = c.getInt("FarmLevelBelow", 6);
		FARM_LEVEL_ABOVE = c.getInt("FarmLevelAbove", 2);
		SPOT_MAX_PHANTOMS = c.getInt("SpotMaxPhantoms", 6);
		WALK_TO_SPOT = c.getBoolean("WalkToSpot", true);
		ARRIVAL_MIN_DISTANCE = c.getInt("ArrivalMinDistance", 800);
		ARRIVAL_MAX_DISTANCE = Math.max(ARRIVAL_MIN_DISTANCE, c.getInt("ArrivalMaxDistance", 1800));
		MOVE_PATHS_PER_SECOND = c.getInt("MovePathsPerSecond", 40);
		REST_HP_PERCENT = c.getInt("RestHpPercent", 45);
		REST_MP_PERCENT = c.getInt("RestMpPercent", 20);
		REST_UNTIL_PERCENT = c.getInt("RestUntilPercent", 90);
		POTION_HP_PERCENT = c.getInt("PotionHpPercent", 50);
		REVIVE_DELAY_SEC = c.getInt("ReviveDelaySec", 10);
		PICKUP_LOOT = c.getBoolean("PickupLoot", true);
		PICKUP_RADIUS = c.getInt("PickupRadius", 500);
		USE_SHOTS = c.getBoolean("UseShots", true);
		SUPPLY_SHOTS = c.getInt("SupplyShots", 500);
		SUPPLY_POTIONS = c.getInt("SupplyPotions", 20);
		SUPPLY_ARROWS = c.getInt("SupplyArrows", 1000);
		SELL_LOOT_PERCENT = c.getInt("SellLootPercent", 100);
		CLASS_CHANGE_SECOND_LEVEL = c.getInt("SecondClassLevel", 20);
		CLASS_CHANGE_THIRD_LEVEL = c.getInt("ThirdClassLevel", 40);
		TITLE_PERCENT = c.getInt("TitlePercent", 10);
		STATS_LOG_MINUTES = c.getInt("StatsLogMinutes", 10);
		TITLES.clear();
		for (String t : c.getString("Titles", "").split(";"))
		{
			if (!t.isBlank())
			{
				TITLES.add(t.trim());
			}
		}
		
		TOWNS.clear();
		for (String t : c.getString("Towns", "").split(";"))
		{
			final String[] kv = t.trim().split("=");
			if (kv.length != 2)
			{
				continue;
			}
			final String[] xyz = kv[1].trim().split(",");
			if (xyz.length == 3)
			{
				TOWNS.put(kv[0].trim().toLowerCase(), new Location(Integer.parseInt(xyz[0].trim()), Integer.parseInt(xyz[1].trim()), Integer.parseInt(xyz[2].trim())));
			}
		}
		if (TOWNS.isEmpty())
		{
			TOWNS.put("giran", new Location(83400, 147943, -3404));
		}
		
		GEAR.clear();
		for (String key : c.getStringPropertyNames())
		{
			if (!key.startsWith("Gear."))
			{
				continue;
			}
			final String[] parts = key.split("\\.");
			if (parts.length != 3)
			{
				continue;
			}
			final List<Integer> ids = new ArrayList<>();
			for (String s : c.getString(key, "").split(","))
			{
				if (!s.isBlank())
				{
					ids.add(Integer.parseInt(s.trim()));
				}
			}
			GEAR.computeIfAbsent(parts[1].toUpperCase(), k -> new TreeMap<>()).put(Integer.parseInt(parts[2]), ids.stream().mapToInt(Integer::intValue).toArray());
		}
		
		CHAT_ENABLED = c.getBoolean("ChatEnabled", true);
		CHAT_FILE = c.getString("ChatFile", "./data/phantom/phantom_chat.txt");
		CHAT_RU_FILE = c.getString("ChatRuFile", "./data/phantom/phantom_chat_ru.txt");
		CHAT_TICK_SEC = Math.max(1, c.getInt("ChatTickSec", 5));
		CHAT_LOCAL_PER_MINUTE = c.getInt("ChatLocalPerMinute", 12);
		CHAT_SHOUT_PER_MINUTE = c.getInt("ChatShoutPerMinute", 2);
		CHAT_TRADE_PER_MINUTE = c.getInt("ChatTradePerMinute", 1);
		CHAT_EVENT_PERCENT = c.getInt("ChatEventPercent", 30);
		CHAT_REPLY_MIN_MS = c.getInt("ChatReplyMinMs", 2500);
		CHAT_REPLY_MAX_MS = Math.max(CHAT_REPLY_MIN_MS + 1, c.getInt("ChatReplyMaxMs", 7000));
		CHAT_MENTION_RADIUS = c.getInt("ChatMentionRadius", 1500);
		CHAT_REPLY_COOLDOWN_SEC = c.getInt("ChatReplyCooldownSec", 4);
		
		CHAT_BRAIN = c.getString("ChatBrain", "template").trim().toLowerCase();
		GROK_API_KEY = c.getString("GrokApiKey", "").trim();
		GROK_API_URL = c.getString("GrokApiUrl", "https://api.x.ai/v1/chat/completions").trim();
		GROK_MODEL = c.getString("GrokModel", "grok-4.20-0309-non-reasoning").trim();
		GROK_TIMEOUT_MS = c.getInt("GrokTimeoutMs", 6000);
		GROK_MAX_PER_PHANTOM_PER_MINUTE = c.getInt("GrokMaxCallsPerPhantomPerMinute", 2);
		GROK_MAX_PER_PLAYER_PER_MINUTE = c.getInt("GrokMaxCallsPerPlayerPerMinute", 3);
		GROK_HOURLY_BUDGET = c.getInt("GrokHourlyBudget", 300);
		GROK_HISTORY_LINES = c.getInt("GrokHistoryLines", 4);
		GROK_MAX_REPLY_CHARS = c.getInt("GrokMaxReplyChars", 90);
		
		STRICT_X1_ECONOMY = c.getBoolean("StrictX1Economy", true);
		BOOTSTRAP_ADENA_PER_LEVEL = Math.max(0, c.getInt("BootstrapAdenaPerLevel", 250));
		GEAR_PRICE_PERCENT = c.getInt("GearPricePercent", 50);
		FLOOR_POTIONS = c.getInt("FloorPotions", 5);
		FLOOR_SOE = c.getInt("FloorScrollsOfEscape", 1);
		
		SHOP_ENABLED = c.getBoolean("ShopEnabled", true);
		SHOP_PERCENT = c.getInt("ShopPercent", 12);
		SHOP_MAX_PER_TOWN = c.getInt("ShopMaxPerTown", 6);
		SHOP_MIN_MINUTES = c.getInt("ShopMinMinutes", 10);
		SHOP_MAX_MINUTES = Math.max(SHOP_MIN_MINUTES + 1, c.getInt("ShopMaxMinutes", 40));
		SHOP_BUY_STORE_PERCENT = c.getInt("ShopBuyStorePercent", 30);
		SHOP_STOCK_BUDGET_PERCENT = c.getInt("ShopStockBudgetPercent", 60);
		SHOP_GEAR_STOCK_COST_PERCENT = c.getInt("ShopGearStockCostPercent", 60);
		SHOP_PRICE_CONSUMABLE = range(c.getString("ShopPriceConsumable", "100,125"));
		SHOP_PRICE_MATERIAL = range(c.getString("ShopPriceMaterial", "150,250"));
		SHOP_PRICE_GEAR = range(c.getString("ShopPriceGear", "75,100"));
		SHOP_BUY_PRICE_MATERIAL = range(c.getString("ShopBuyPriceMaterial", "60,90"));
		SHOP_TRADE_CHAT_STORE_PERCENT = c.getInt("ShopTradeChatStorePercent", 70);
		
		PARTY_INVITE_ACCEPT_PERCENT = c.getInt("PartyInviteAcceptPercent", 60);
		PARTY_MAX_LEVEL_GAP = c.getInt("PartyMaxLevelGap", 8);
		PARTY_MIN_MINUTES = c.getInt("PartyMinMinutes", 15);
		PARTY_MAX_MINUTES = Math.max(PARTY_MIN_MINUTES + 1, c.getInt("PartyMaxMinutes", 40));
		PARTY_CHAT_PER_MINUTE = c.getInt("PartyChatPerMinute", 2);
		GROUP_PERCENT = c.getInt("GroupPercent", 10);
		GROUP_SIZE_MAX = Math.max(2, Math.min(9, c.getInt("GroupSizeMax", 3)));
		
		CLAN_ENABLED = c.getBoolean("ClanEnabled", true);
		CLAN_COUNT = c.getInt("ClanCount", 4);
		CLAN_JOIN_PERCENT = c.getInt("ClanJoinPercent", 35);
		CLAN_CHAT_PER_MINUTE = c.getInt("ClanChatPerMinute", 2);
		CLAN_MAX_LEVEL = c.getInt("ClanMaxLevel", 5);
		
		STAGE_ENABLED = c.getBoolean("StageEnabled", false);
		STAGE_MODE = c.getString("StageMode", "manual").trim().toLowerCase();
		STAGE_START_DATE = c.getString("StageStartDate", "").trim();
		STAGE_DEFAULT = c.getInt("StageDefault", 1);
		STAGE_DAYS = ints(c.getString("StageDays", "21,21,21,28"));
		STAGE_NAMES = c.getString("StageNames", "C,B,Low A,Top A,S").split(",");
		for (int i = 0; i < STAGE_NAMES.length; i++)
		{
			STAGE_NAMES[i] = STAGE_NAMES[i].trim();
		}
		STAGE_LEVEL_CAPS = ints(c.getString("StageLevelCaps", "51,60,68,76,0"));
		STAGE_CLAN_LEVEL_CAPS = ints(c.getString("StageClanLevelCaps", "4,5,6,8,8"));
		STAGE_ZONE_OPEN.clear();
		for (String t : c.getString("StageZoneOpen", "").split("[,;]"))
		{
			final String[] kv = t.trim().split(":");
			if (kv.length == 2)
			{
				try
				{
					STAGE_ZONE_OPEN.put(kv[0].trim(), Integer.parseInt(kv[1].trim()));
				}
				catch (NumberFormatException e)
				{
					// Skip a broken entry.
				}
			}
		}
		// Human-like AI settings.
		DIURNAL_ENABLED = c.getBoolean("DiurnalEnabled", true);
		DIURNAL_NIGHT_MIN_PERCENT = Math.max(5, Math.min(100, c.getInt("DiurnalNightMinPercent", 25)));
		DIURNAL_DAY_BASE_PERCENT = Math.max(DIURNAL_NIGHT_MIN_PERCENT, Math.min(100, c.getInt("DiurnalDayBasePercent", 70)));
		DIURNAL_PRIME_PEAK_PERCENT = Math.max(DIURNAL_DAY_BASE_PERCENT, Math.min(100, c.getInt("DiurnalPrimePeakPercent", 100)));
		DIURNAL_PRIME_START_HOUR = Math.max(0, Math.min(23, c.getInt("DiurnalPrimeStartHour", 18)));
		DIURNAL_PRIME_END_HOUR = Math.max(DIURNAL_PRIME_START_HOUR, Math.min(23, c.getInt("DiurnalPrimeEndHour", 23)));
		DIURNAL_CHECK_MINUTES = Math.max(1, c.getInt("DiurnalCheckMinutes", 5));
		TOWN_ERRAND_WAIT_MIN_SEC = Math.max(2, c.getInt("TownErrandWaitMinSec", 8));
		TOWN_ERRAND_WAIT_MAX_SEC = Math.max(TOWN_ERRAND_WAIT_MIN_SEC, c.getInt("TownErrandWaitMaxSec", 35));
		TOWN_AFK_MIN_SEC = Math.max(5, c.getInt("TownAfkMinSec", 20));
		TOWN_AFK_MAX_SEC = Math.max(TOWN_AFK_MIN_SEC, c.getInt("TownAfkMaxSec", 90));
		SOCIAL_REACTION_ENABLED = c.getBoolean("SocialReactionEnabled", true);
		SOCIAL_REACTION_COOLDOWN_SEC = Math.max(5, c.getInt("SocialReactionCooldownSec", 45));
		LOOT_DELAY_MIN_MS = Math.max(50, c.getInt("LootDelayMinMs", 350));
		LOOT_DELAY_MAX_MS = Math.max(LOOT_DELAY_MIN_MS, c.getInt("LootDelayMaxMs", 1400));
		RANGED_KITE_ENABLED = c.getBoolean("RangedKiteEnabled", true);
		RANGED_KITE_MIN_DIST = Math.max(60, c.getInt("RangedKiteMinDist", 175));
		RANGED_KITE_STEP_DIST = Math.max(100, c.getInt("RangedKiteStepDist", 260));
		GEAR_VARIANCE_ENABLED = c.getBoolean("GearVarianceEnabled", true);
		CHAT_TYPING_MIN_MS = Math.max(500, c.getInt("ChatTypingMinMs", 2000));
		CHAT_TYPING_MAX_MS = Math.max(CHAT_TYPING_MIN_MS, c.getInt("ChatTypingMaxMs", 6000));
		LOD_ENABLED = c.getBoolean("LodEnabled", true);
		LOD_MICRO_RADIUS = Math.max(500, c.getInt("LodMicroRadius", 3000));
		LOD_MESO_RADIUS = Math.max(LOD_MICRO_RADIUS + 500, c.getInt("LodMesoRadius", 9000));
		LOD_MESO_TICK_MULTIPLIER = Math.max(1.0, c.getDouble("LodMesoTickMultiplier", 2.5));
		LOD_MACRO_TICK_MULTIPLIER = Math.max(LOD_MESO_TICK_MULTIPLIER, c.getDouble("LodMacroTickMultiplier", 5.5));
		RELATIONSHIP_ENABLED = c.getBoolean("RelationshipEnabled", true);
		RELATIONSHIP_MAX_PAIRS = Math.max(128, c.getInt("RelationshipMaxPairs", 16384));
		INTERACTIONS_ENABLED = c.getBoolean("InteractionsEnabled", true);
		INTERACTION_DELAY_MIN_MS = Math.max(1500, c.getInt("InteractionDelayMinMs", 1500));
		INTERACTION_DELAY_MAX_MS = Math.max(INTERACTION_DELAY_MIN_MS, c.getInt("InteractionDelayMaxMs", 4500));
		CP_ENABLED = c.getBoolean("CpEnabled", true);
		CP_MIN_SIZE = Math.max(3, c.getInt("CpMinSize", 4));
		CP_MAX_SIZE = Math.min(9, Math.max(CP_MIN_SIZE, c.getInt("CpMaxSize", 9)));
		CP_LEVEL_GAP = Math.max(3, c.getInt("CpLevelGap", 9));
		CP_MAX_ACTIVE = Math.max(1, c.getInt("CpMaxActive", 20));
		CLAN_CREST_ENABLED = c.getBoolean("ClanCrestEnabled", true);
		PATH_HUMANIZER_ENABLED = c.getBoolean("PathHumanizerEnabled", true);
		TURING_GUARD_ENABLED = c.getBoolean("TuringGuardEnabled", true);
		TURING_SYNC_BUCKET_MAX = Math.max(2, c.getInt("TuringSyncBucketMax", 6));
		TURING_CHAT_DEDUP_WINDOW_SEC = Math.max(5, c.getInt("TuringChatDedupWindowSec", 45));
		// Phase 4: Dynamic economy, dwarf craft shops, clan politics, seven signs & manor.
		DYNAMIC_ECONOMY_ENABLED = c.getBoolean("DynamicEconomyEnabled", true);
		CRAFT_SHOP_ENABLED = c.getBoolean("CraftShopEnabled", true);
		POLITICS_ENABLED = c.getBoolean("PoliticsEnabled", true);
		POLITICS_ALLOW_WAR_ON_LIVE_CLANS = c.getBoolean("PoliticsAllowWarOnLiveClans", false);
		POLITICS_WAR_THRESHOLD = Math.max(15, c.getInt("PoliticsWarThreshold", 60));
		POLITICS_MAX_WARS = Math.max(1, c.getInt("PoliticsMaxWars", 4));
		POLITICS_WAR_DURATION_MIN = Math.max(5, c.getInt("PoliticsWarDurationMin", 45));
		POLITICS_WAR_COOLDOWN_MIN = Math.max(5, c.getInt("PoliticsWarCooldownMin", 30));
		SEVEN_SIGNS_ENABLED = c.getBoolean("SevenSignsEnabled", true);
		SEVEN_SIGNS_CATA_PERCENT = Math.max(0, Math.min(80, c.getInt("SevenSignsCataPercent", 18)));
		MANOR_ENABLED = c.getBoolean("ManorEnabled", true);
		PROGRESSION_CEREMONY_ENABLED = c.getBoolean("ProgressionCeremonyEnabled", true);
		RAID_COORD_ENABLED = c.getBoolean("RaidCoordinatorEnabled", true);
		RAID_COORD_SCAN_SEC = Math.max(15, c.getInt("RaidCoordinatorScanSec", 60));
		RAID_COORD_MAX_ACTIVE = Math.max(1, Math.min(8, c.getInt("RaidCoordinatorMaxActive", 2)));
		RAID_COORD_MIN_LEVEL = Math.max(10, c.getInt("RaidCoordinatorMinLevel", 20));
		RAID_COORD_MAX_LEVEL = Math.max(RAID_COORD_MIN_LEVEL, c.getInt("RaidCoordinatorMaxLevel", 75));
		RAID_COORD_LEVEL_MARGIN = Math.max(2, Math.min(15, c.getInt("RaidCoordinatorLevelMargin", 8)));
		EVENT_DIRECTOR_ENABLED = c.getBoolean("EventDirectorEnabled", true);
		EVENT_DIRECTOR_COOLDOWN_MULT = Math.max(0.25, c.getDouble("EventDirectorCooldownMult", 1.0));
		MEMORY_PERSISTENCE_ENABLED = c.getBoolean("MemoryPersistenceEnabled", true);
		MEMORY_PERSISTENCE_FILE = c.getString("MemoryPersistenceFile", "data/phantom/state/phantom_memory.json").trim();
		MEMORY_PERSISTENCE_FLUSH_SEC = Math.max(30, c.getInt("MemoryPersistenceFlushSec", 180));
		COGNITIVE_AI_ENABLED = c.getBoolean("CognitiveAiEnabled", true);
		UTILITY_COMMITMENT_SEC = Math.max(15, c.getInt("UtilityCommitmentSec", 90));
		TACTICAL_PVP_FOCUS_ENABLED = c.getBoolean("TacticalPvpFocusEnabled", true);
		SPOT_INTELLIGENCE_ENABLED = c.getBoolean("SpotIntelligenceEnabled", true);
		POPULATION_PRESET = c.getString("PopulationPreset", "starter").trim().toLowerCase();
		REAL_CLASS_QUESTS_ENABLED = c.getBoolean("RealClassQuestsEnabled", true);
		SIDE_QUESTS_ENABLED = c.getBoolean("SideQuestsEnabled", true);
		NEWBIE_COUPONS_ENABLED = c.getBoolean("NewbieCouponsEnabled", true);
		SHADOW_WEAPONS_ENABLED = c.getBoolean("ShadowWeaponsEnabled", true);
		SIDE_QUEST_TOGGLES.clear();
		for (int qid : new int[] { 257, 260, 265, 273, 293, 101, 102, 103, 104, 105, 106, 107, 108, 164, 170, 317, 324 })
		{
			SIDE_QUEST_TOGGLES.put(qid, c.getBoolean("SideQuest" + qid + "Enabled", sideQuestDefault(qid)));
		}
		SIDE_QUEST_ADENA_MIN_LEVEL = c.getInt("SideQuestAdenaMinLevel", 21);
		SIDE_QUEST_ADENA_MAX_LEVEL = c.getInt("SideQuestAdenaMaxLevel", 30);
		SIDE_QUEST_ADENA_LOW_ADENA = c.getLong("SideQuestAdenaLowAdena", 20000L);
		SIDE_QUEST_ADENA_INTERVAL_MIN = Math.max(1, c.getInt("SideQuestAdenaIntervalMin", 40));
		SIDE_QUEST_ADENA_TURNINS_PER_SESSION = Math.max(1, c.getInt("SideQuestAdenaTurnInsPerSession", 3));
		SIDE_QUEST_ADENA_COOLDOWN_MIN = Math.max(0, c.getInt("SideQuestAdenaCooldownMin", 20));
		CHAT_ACTIONS_ENABLED = c.getBoolean("ChatActionsEnabled", true);
		TRADE_NEGOTIATOR_ENABLED = c.getBoolean("TradeNegotiatorEnabled", true);
		TRADE_NEGOTIATOR_MAX_ADENA_PER_DEAL = Math.max(1_000L, c.getLong("TradeNegotiatorMaxAdenaPerDeal", 500_000L));
		TRADE_NEGOTIATOR_COOLDOWN_SEC = Math.max(5, c.getInt("TradeNegotiatorCooldownSec", 30));
		SPATIAL_CHOREOGRAPHY_ENABLED = c.getBoolean("SpatialChoreographyEnabled", true);
		LEARNING_ENABLED = c.getBoolean("LearningEnabled", true);
		PEER_LEARNING_OBSERVATIONS_ENABLED = c.getBoolean("PeerLearningObservationsEnabled", false);
		PEER_LEARNING_TRIALS_ENABLED = PEER_LEARNING_OBSERVATIONS_ENABLED && c.getBoolean("PeerLearningTrialsEnabled", false);
		FINISHER_LEARNING_ENABLED = c.getBoolean("FinisherLearningEnabled", false);
		FINISHER_TRIALS_ENABLED = FINISHER_LEARNING_ENABLED && c.getBoolean("FinisherTrialsEnabled", false);
		LIFE_GOALS_ENABLED = c.getBoolean("LifeGoalsEnabled", false);
		// Phase 9: Destroyer/Warlord AoE train farming & Dynamic LFP recruitment.
		TRAIN_FARMING_ENABLED = c.getBoolean("TrainFarmingEnabled", true);
		TRAIN_MAX_PULL_SIZE = Math.max(3, Math.min(10, c.getInt("TrainMaxPullSize", 7)));
		DYNAMIC_LFP_ENABLED = c.getBoolean("DynamicLfpEnabled", true);
		DYNAMIC_LFP_MAX_OPEN = Math.max(1, Math.min(8, c.getInt("DynamicLfpMaxOpen", 3)));
		// Phase 12: Psychology, Attention, Fatigue, Individual Traits & Emotional State.
		PSYCHOLOGY_ENABLED = c.getBoolean("PsychologyEnabled", true);
		PSYCHOLOGY_FATIGUE_RATE_MULT = Math.max(0.1, Math.min(5.0, c.getDouble("PsychologyFatigueRateMult", 1.0)));
		PSYCHOLOGY_REACTION_DELAY_CAP_MS = Math.max(100, Math.min(2000, c.getInt("PsychologyReactionDelayCapMs", 650)));
		LEARNING_RATE = Math.max(0.02, Math.min(0.50, c.getDouble("LearningRate", 0.15)));
		LEARNING_EXPLORE_C = Math.max(0.1, Math.min(5.0, c.getDouble("LearningExploreC", 1.2)));
		EPISODE_LEARNING_ENABLED = c.getBoolean("EpisodeLearningEnabled", true);
		EPISODE_EXPLORATION_RATE = Math.max(0.15, Math.min(5.0, c.getDouble("EpisodeExplorationRate", 1.2)));
		EPISODE_JOURNAL_MAX_SIZE = Math.max(64, Math.min(65536, c.getInt("EpisodeJournalMaxSize", 4096)));
		EPISODE_FLUSH_BATCH_SIZE = Math.max(1, Math.min(512, c.getInt("EpisodeFlushBatchSize", 64)));
		EPISODE_FLUSH_INTERVAL_SEC = Math.max(5, Math.min(600, c.getInt("EpisodeFlushIntervalSec", 30)));
		IMITATION_LEARNING_ENABLED = c.getBoolean("ImitationLearningEnabled", true);
		IMITATION_AFK_TIMEOUT_SEC = Math.max(5, Math.min(600, c.getInt("ImitationAfkTimeoutSec", 45)));
		IMITATION_DOUGLAS_PEUCKER_EPSILON = Math.max(10.0, Math.min(1000.0, c.getDouble("ImitationDouglasPeuckerEpsilon", 120.0)));
		IMITATION_PRIOR_WEIGHT = Math.max(0.5, Math.min(100.0, c.getDouble("ImitationPriorWeight", 12.0)));
		IMITATION_DECAY_HALF_LIFE_EPISODES = Math.max(5, Math.min(1000, c.getInt("ImitationDecayHalfLifeEpisodes", 40)));
		
				PhantomEndgame.load(c);
	}
	
	private static int[] ints(String value)
	{
		final List<Integer> list = new ArrayList<>();
		for (String s : value.split(","))
		{
			try
			{
				list.add(Integer.parseInt(s.trim()));
			}
			catch (NumberFormatException e)
			{
				// Skip.
			}
		}
		return list.stream().mapToInt(Integer::intValue).toArray();
	}
	
	/** "min,max" percent range. */
	private static int[] range(String value)
	{
		final int[] v = ints(value);
		final int min = v.length > 0 ? v[0] : 100;
		final int max = v.length > 1 ? Math.max(min, v[1]) : min;
		return new int[]
		{
			min,
			max
		};
	}
	
	/**
	 * @param kind gear kind (FIGHTER, MYSTIC, ARCHER, DAGGER)
	 * @param level the player level
	 * @return the item ids of the highest band at or below the level, or an empty array
	 */
	public static int[] gearFor(String kind, int level)
	{
		final TreeMap<Integer, int[]> bands = GEAR.getOrDefault(kind, GEAR.get("FIGHTER"));
		if (bands == null)
		{
			return new int[0];
		}
		final Map.Entry<Integer, int[]> e = bands.floorEntry(level);
		return e == null ? new int[0] : e.getValue();
	}
	
	public static List<String> townNames()
	{
		return Collections.unmodifiableList(new ArrayList<>(TOWNS.keySet()));
	}
}
