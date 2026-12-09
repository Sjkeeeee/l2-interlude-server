/*
 * Server stages (D -> C -> B -> A -> S) for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.stage;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.ConfigReader;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;

/**
 * config/Custom/ServerStage.ini
 */
public final class ServerStageConfig
{
	private static final Logger LOGGER = Logger.getLogger(ServerStageConfig.class.getName());
	private static final String FILE = "./config/Custom/ServerStage.ini";
	
	public static boolean ENABLED;
	public static String[] NAMES;
	public static int DEFAULT_STAGE;
	public static int[] LEVEL_CAPS;
	public static CrystalType[] GRADES;
	public static final Map<Integer, LocalDateTime> DATES = new LinkedHashMap<>();
	public static int DATE_CHECK_MINUTES;
	public static boolean LOCK_SHOPS;
	public static boolean LOCK_MULTISELL;
	public static boolean LOCK_CRAFT;
	public static boolean LOCK_DROPS;
	public static boolean LOCK_ITEMS;
	public static boolean GM_ITEM_BYPASS;
	public static int RAID_LEVEL_MARGIN;
	public static final Map<Integer, Integer> BOSSES = new LinkedHashMap<>();
	public static final Map<String, Integer> ZONES = new LinkedHashMap<>();
	public static boolean LOGIN_MESSAGE;
	public static boolean ANNOUNCE_ON_SCREEN;
	
	private ServerStageConfig()
	{
	}
	
	public static void load()
	{
		final ConfigReader c = new ConfigReader(FILE);
		ENABLED = c.getBoolean("Enabled", true);
		NAMES = c.getString("Stages", "D,C,B,A,S").split(",");
		for (int i = 0; i < NAMES.length; i++)
		{
			NAMES[i] = NAMES[i].trim();
		}
		LEVEL_CAPS = new int[NAMES.length];
		final String[] caps = c.getString("LevelCaps", "39,51,60,75,80").split(",");
		GRADES = new CrystalType[NAMES.length];
		final String[] grades = c.getString("Grades", "D,C,B,A,S").split(",");
		for (int i = 0; i < NAMES.length; i++)
		{
			try
			{
				LEVEL_CAPS[i] = Integer.parseInt(caps[Math.min(i, caps.length - 1)].trim());
			}
			catch (Exception e)
			{
				LEVEL_CAPS[i] = 0;
			}
			try
			{
				final String g = grades[Math.min(i, grades.length - 1)].trim().toUpperCase();
				GRADES[i] = ("NG".equals(g) || "NO".equals(g)) ? CrystalType.NONE : CrystalType.valueOf(g);
			}
			catch (Exception e)
			{
				GRADES[i] = CrystalType.S;
			}
		}
		DEFAULT_STAGE = Math.max(0, indexOf(c.getString("StartStage", NAMES[0])));
		DATES.clear();
		for (String entry : c.getString("StageDates", "").split(","))
		{
			final int sep = entry.indexOf(':');
			if (sep <= 0)
			{
				continue;
			}
			final int stage = indexOf(entry.substring(0, sep));
			final String value = entry.substring(sep + 1).trim();
			try
			{
				DATES.put(stage, value.length() > 10 ? LocalDateTime.parse(value, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) : LocalDate.parse(value).atStartOfDay());
			}
			catch (Exception e)
			{
				LOGGER.warning("ServerStage: bad StageDates entry '" + entry.trim() + "' (use C:2027-01-10 or C:2027-01-10 18:00).");
			}
		}
		DATE_CHECK_MINUTES = Math.max(1, c.getInt("DateCheckMinutes", 5));
		LOCK_SHOPS = c.getBoolean("LockShops", true);
		LOCK_MULTISELL = c.getBoolean("LockMultisell", true);
		LOCK_CRAFT = c.getBoolean("LockCraft", true);
		LOCK_DROPS = c.getBoolean("LockDrops", true);
		LOCK_ITEMS = c.getBoolean("LockEquipAndUse", true);
		GM_ITEM_BYPASS = c.getBoolean("GmItemBypass", false);
		RAID_LEVEL_MARGIN = c.getInt("RaidLevelMargin", 3);
		BOSSES.clear();
		for (Map.Entry<String, Integer> e : stageLists(c.getString("BossStages", "")).entrySet())
		{
			try
			{
				BOSSES.put(Integer.parseInt(e.getKey()), e.getValue());
			}
			catch (NumberFormatException ex)
			{
				LOGGER.warning("ServerStage: bad npc id '" + e.getKey() + "' in BossStages.");
			}
		}
		ZONES.clear();
		ZONES.putAll(stageLists(c.getString("ZoneStages", "")));
		LOGIN_MESSAGE = c.getBoolean("LoginMessage", true);
		ANNOUNCE_ON_SCREEN = c.getBoolean("AnnounceOnScreen", true);
	}
	
	/**
	 * Parses "C:a,b;B:c" into {a=1, b=1, c=2}.
	 * @param value the config value
	 * @return value -> stage index
	 */
	private static Map<String, Integer> stageLists(String value)
	{
		final Map<String, Integer> result = new LinkedHashMap<>();
		for (String group : value.split(";"))
		{
			final int sep = group.indexOf(':');
			if (sep <= 0)
			{
				continue;
			}
			final int stage = indexOf(group.substring(0, sep));
			if (stage < 0)
			{
				LOGGER.warning("ServerStage: unknown stage '" + group.substring(0, sep).trim() + "'.");
				continue;
			}
			for (String v : group.substring(sep + 1).split(","))
			{
				if (!v.isBlank())
				{
					result.put(v.trim(), stage);
				}
			}
		}
		return result;
	}
	
	/**
	 * @param name a stage name (D) or number (1-based)
	 * @return the 0-based stage index, -1 if unknown
	 */
	public static int indexOf(String name)
	{
		final String n = name.trim();
		for (int i = 0; i < NAMES.length; i++)
		{
			if (NAMES[i].equalsIgnoreCase(n))
			{
				return i;
			}
		}
		try
		{
			final int i = Integer.parseInt(n) - 1;
			return (i >= 0) && (i < NAMES.length) ? i : -1;
		}
		catch (NumberFormatException e)
		{
			return -1;
		}
	}
}
