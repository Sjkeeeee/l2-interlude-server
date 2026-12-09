/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;

/**
 * Server stages like a progressive (Erica style) server: C -> B -> Low A -> Top A -> S.<br>
 * Each stage sets a level cap for every player (experience stops at the end of the cap level) and which hunting zones are open: a zone is open
 * when its minimum level is not above the cap and its opening stage (StageZoneOpen) is reached. Phantoms only farm open zones and are created
 * under the cap.<br>
 * The stage is set by //phantom_stage (stored in global variables, manual mode) or computed from StageStartDate and StageDays (calendar mode).
 * Off by default (StageEnabled = False): no cap, every zone open.
 */
public final class PhantomStage
{
	private static final Logger LOGGER = Logger.getLogger(PhantomStage.class.getName());
	private static final String VAR = "PHANTOM_STAGE";
	
	private PhantomStage()
	{
	}
	
	/** @return true when the server-wide stage (custom/stage, ServerStage.ini) is on: then every method here delegates to it. */
	private static boolean server()
	{
		return ServerStage.enabled();
	}
	
	public static boolean enabled()
	{
		return server() || PhantomConfig.STAGE_ENABLED;
	}
	
	public static int count()
	{
		if (server())
		{
			return ServerStage.count();
		}
		return Math.max(1, PhantomConfig.STAGE_NAMES.length);
	}
	
	/** @return the current stage, 1-based. */
	public static int current()
	{
		if (server())
		{
			return ServerStage.current() + 1;
		}
		if ("calendar".equals(PhantomConfig.STAGE_MODE) && !PhantomConfig.STAGE_START_DATE.isEmpty())
		{
			try
			{
				long days = ChronoUnit.DAYS.between(LocalDate.parse(PhantomConfig.STAGE_START_DATE), LocalDate.now());
				int stage = 1;
				for (int d : PhantomConfig.STAGE_DAYS)
				{
					if ((days < d) || (stage >= count()))
					{
						break;
					}
					days -= d;
					stage++;
				}
				return stage;
			}
			catch (Exception e)
			{
				LOGGER.warning("Phantoms: bad StageStartDate " + PhantomConfig.STAGE_START_DATE + ", using the manual stage.");
			}
		}
		final int stage = GlobalVariablesManager.getInstance().getInt(VAR, PhantomConfig.STAGE_DEFAULT);
		return Math.max(1, Math.min(count(), stage));
	}
	
	public static void set(int stage)
	{
		if (server())
		{
			ServerStage.set(stage - 1, true);
			return;
		}
		GlobalVariablesManager.getInstance().set(VAR, Math.max(1, Math.min(count(), stage)));
	}
	
	public static String name(int stage)
	{
		if (server())
		{
			return ServerStage.name(stage - 1);
		}
		return ((stage >= 1) && (stage <= PhantomConfig.STAGE_NAMES.length)) ? PhantomConfig.STAGE_NAMES[stage - 1] : String.valueOf(stage);
	}
	
	private static int pick(int[] values, int stage)
	{
		if (values.length == 0)
		{
			return 0;
		}
		return values[Math.min(values.length, stage) - 1];
	}
	
	/** @return the level cap of the current stage, 0 = none (also when stages are off). */
	public static int levelCap()
	{
		if (server())
		{
			return ServerStage.levelCap();
		}
		return enabled() ? pick(PhantomConfig.STAGE_LEVEL_CAPS, current()) : 0;
	}
	
	/** @return the clan level cap of the current stage, 0 = none. */
	public static int clanLevelCap()
	{
		return enabled() ? pick(PhantomConfig.STAGE_CLAN_LEVEL_CAPS, current()) : 0;
	}
	
	/**
	 * @param zoneKey a zones.tsv key
	 * @param zoneMinLevel the zone minimum level
	 * @return true if phantoms may farm there in the current stage
	 */
	public static boolean zoneOpen(String zoneKey, int zoneMinLevel)
	{
		if (!enabled())
		{
			return true;
		}
		final int cap = levelCap();
		if ((cap > 0) && (zoneMinLevel > cap))
		{
			return false;
		}
		final Integer opens = PhantomConfig.STAGE_ZONE_OPEN.get(zoneKey);
		return (opens == null) || (opens <= current());
	}
	
	/**
	 * Experience hook (PlayerStat.addExp): cut the gain at the end of the cap level.
	 * @param player the player
	 * @param value the experience to add
	 * @return the experience that may be added (0 = none)
	 */
	public static long capExp(Player player, long value)
	{
		if (server())
		{
			return ServerStage.capExp(player, value);
		}
		if ((value <= 0) || !enabled())
		{
			return value;
		}
		final int cap = levelCap();
		if ((cap <= 0) || (cap >= ExperienceData.getInstance().getMaxLevel()))
		{
			return value;
		}
		final long max = ExperienceData.getInstance().getExpForLevel(cap + 1) - 1;
		final long exp = player.getExp();
		return exp >= max ? 0 : Math.min(value, max - exp);
	}
	
	public static String status()
	{
		if (server())
		{
			return ServerStage.status();
		}
		if (!enabled())
		{
			return "Stages: off (StageEnabled = False).";
		}
		final int stage = current();
		final int cap = levelCap();
		return "Stage " + stage + "/" + count() + " (" + name(stage) + "), mode " + PhantomConfig.STAGE_MODE + ", level cap " + (cap > 0 ? cap : "none") + ", clan level cap " + clanLevelCap() + ".";
	}
}
