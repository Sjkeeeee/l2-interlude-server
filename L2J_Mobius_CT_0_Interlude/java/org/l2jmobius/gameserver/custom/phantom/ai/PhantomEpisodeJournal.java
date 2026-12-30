/*
 * Phantom players for L2J Mobius CT_0 Interlude (Stage 2: Episode Journal & Tactic Evolution).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;

/**
 * In-game Episode Journal for Phantom Players.
 * <p>
 * Records structured gameplay episodes (hunting sessions, deaths, retreats, raid attempts, PvP fights,
 * quest steps, and party sessions) with full context and real measured outcomes.
 * <ul>
 * <li>Thread-safe, bounded in-memory ring buffer ({@code PhantomConfig.EPISODE_JOURNAL_MAX_SIZE}).</li>
 * <li>Evicted episodes are automatically rolled up into persistent statistical aggregates so long-term
 * learning signal is never lost while memory and table size remain strictly bounded.</li>
 * <li>Batched DB writes via a pluggable {@link EpisodeDao} (JDBC auto-creating schema in production,
 * in-memory DAO for unit tests).</li>
 * <li>Zero LLM calls at runtime; strictly changes choices only (never stats, EXP, adena, or items).</li>
 * </ul>
 */
public final class PhantomEpisodeJournal
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEpisodeJournal.class.getName());
	
	public static final int MAX_AGGREGATES = 8192;
	public static final String DEFAULT_EXPORT_PATH = "data/phantom/state/phantom_episode_export.json";
	
	public enum EpisodeType
	{
		HUNTING_SESSION,
		DEATH,
		RETREAT,
		RAID_ATTEMPT,
		PVP_FIGHT,
		QUEST_STEP,
		PARTY_SESSION
	}
	
	/** Context snapshot describing the situation in which an episode occurred. */
	public record EpisodeContext(
		int level,
		int levelBand,
		int classId,
		String archetype,
		String gearGrade,
		int buffCount,
		boolean bufferPresent,
		String buffSummary,
		int partySize,
		String partyComposition,
		String spotKey,
		String zoneName,
		String mobIds,
		String routeKey,
		String tacticProfile,
		String timeOfDay,
		int nearbyPopulation)
	{
		public EpisodeContext
		{
			level = Math.max(1, level);
			levelBand = levelBand > 0 ? levelBand : PhantomLearningEngine.levelBracket(level);
			archetype = sanitize(archetype, "MELEE", 24);
			gearGrade = sanitize(gearGrade, "NG", 8);
			buffCount = Math.max(0, buffCount);
			buffSummary = sanitize(buffSummary, "", 128);
			partySize = Math.max(1, partySize);
			partyComposition = sanitize(partyComposition, partySize > 1 ? "PARTY" : "SOLO", 96);
			spotKey = sanitize(spotKey, "", 96);
			zoneName = sanitize(zoneName, "", 96);
			mobIds = sanitize(mobIds, "", 128);
			routeKey = sanitize(routeKey, "DIRECT", 64);
			tacticProfile = sanitize(tacticProfile, "BALANCED", 48);
			timeOfDay = sanitize(timeOfDay, "DAY", 16);
			nearbyPopulation = Math.max(0, nearbyPopulation);
		}
		
		/** Compact context tag grouping similar situations (buffed/unbuffed + party/solo + grade). */
		public String contextTag()
		{
			final String partyTag = partySize >= 4 ? "FULL" : (partySize > 1 ? "DUO" : "SOLO");
			final String buffTag = bufferPresent ? "BUF" : (buffCount >= 3 ? "NB" : "LOWB");
			return partyTag + "_" + buffTag + "_" + gearGrade;
		}
	}
	
	/** Measured outcome of an episode. */
	public record EpisodeOutcome(
		double expPerHour,
		double adenaPerHour,
		int deaths,
		int potionsSpent,
		int shotsSpent,
		long durationMs,
		boolean success,
		String causeOfDeath)
	{
		public EpisodeOutcome
		{
			expPerHour = Double.isFinite(expPerHour) ? Math.max(0.0, expPerHour) : 0.0;
			adenaPerHour = Double.isFinite(adenaPerHour) ? adenaPerHour : 0.0;
			deaths = Math.max(0, deaths);
			potionsSpent = Math.max(0, potionsSpent);
			shotsSpent = Math.max(0, shotsSpent);
			durationMs = Math.max(0L, durationMs);
			causeOfDeath = sanitize(causeOfDeath, "", 128);
		}
	}
	
	/** One complete immutable episode record. */
	public record Episode(
		long recordedAtMs,
		int phantomId,
		EpisodeType type,
		EpisodeContext context,
		EpisodeOutcome outcome,
		double reward)
	{
		public Episode
		{
			type = type == null ? EpisodeType.HUNTING_SESSION : type;
			reward = Double.isFinite(reward) ? reward : 0.0;
		}
	}
	
	/** Rolled-up statistical aggregate for a (archetype, levelBand, contextTag, dimension, optionKey) bucket. */
	public static final class EpisodeAggregate
	{
		private final String _aggKey;
		private final String _archetype;
		private final int _levelBand;
		private final String _contextTag;
		private final String _dimension;
		private final String _optionKey;
		private long _episodes;
		private double _sumReward;
		private double _sumRewardSq;
		private double _sumExpPerHour;
		private double _sumAdenaPerHour;
		private long _totalDeaths;
		private long _successes;
		private long _updatedAtMs;
		
		public EpisodeAggregate(String aggKey, String archetype, int levelBand, String contextTag, String dimension, String optionKey)
		{
			_aggKey = aggKey;
			_archetype = archetype;
			_levelBand = levelBand;
			_contextTag = contextTag;
			_dimension = dimension;
			_optionKey = optionKey;
		}
		
		public EpisodeAggregate(String aggKey, String archetype, int levelBand, String contextTag, String dimension, String optionKey, long episodes, double sumReward, double sumRewardSq, double sumExpPerHour, double sumAdenaPerHour, long totalDeaths, long successes, long updatedAtMs)
		{
			_aggKey = aggKey;
			_archetype = archetype;
			_levelBand = levelBand;
			_contextTag = contextTag;
			_dimension = dimension;
			_optionKey = optionKey;
			_episodes = Math.max(0L, episodes);
			_sumReward = sumReward;
			_sumRewardSq = Math.max(0.0, sumRewardSq);
			_sumExpPerHour = Math.max(0.0, sumExpPerHour);
			_sumAdenaPerHour = sumAdenaPerHour;
			_totalDeaths = Math.max(0L, totalDeaths);
			_successes = Math.max(0L, successes);
			_updatedAtMs = updatedAtMs;
		}
		
		public synchronized void merge(double reward, double expPerHour, double adenaPerHour, int deaths, boolean success, long nowMs)
		{
			_episodes++;
			_sumReward += reward;
			_sumRewardSq += reward * reward;
			_sumExpPerHour += Math.max(0.0, expPerHour);
			_sumAdenaPerHour += adenaPerHour;
			_totalDeaths += Math.max(0, deaths);
			if (success)
			{
				_successes++;
			}
			_updatedAtMs = nowMs;
		}
		
		public String aggKey()
		{
			return _aggKey;
		}
		
		public String archetype()
		{
			return _archetype;
		}
		
		public int levelBand()
		{
			return _levelBand;
		}
		
		public String contextTag()
		{
			return _contextTag;
		}
		
		public String dimension()
		{
			return _dimension;
		}
		
		public String optionKey()
		{
			return _optionKey;
		}
		
		public synchronized long episodes()
		{
			return _episodes;
		}
		
		public synchronized double sumReward()
		{
			return _sumReward;
		}
		
		public synchronized double sumRewardSq()
		{
			return _sumRewardSq;
		}
		
		public synchronized double meanReward()
		{
			return _episodes > 0L ? (_sumReward / _episodes) : 0.0;
		}
		
		public synchronized double varianceReward()
		{
			if (_episodes <= 1L)
			{
				return 0.25;
			}
			final double mean = _sumReward / _episodes;
			final double var = (_sumRewardSq / _episodes) - (mean * mean);
			return Math.max(0.01, var);
		}
		
		public synchronized double sumExpPerHour()
		{
			return _sumExpPerHour;
		}
		
		public synchronized double meanExpPerHour()
		{
			return _episodes > 0L ? (_sumExpPerHour / _episodes) : 0.0;
		}
		
		public synchronized double sumAdenaPerHour()
		{
			return _sumAdenaPerHour;
		}
		
		public synchronized double meanAdenaPerHour()
		{
			return _episodes > 0L ? (_sumAdenaPerHour / _episodes) : 0.0;
		}
		
		public synchronized long totalDeaths()
		{
			return _totalDeaths;
		}
		
		public synchronized double deathRate()
		{
			return _episodes > 0L ? ((double) _totalDeaths / _episodes) : 0.0;
		}
		
		public synchronized long successes()
		{
			return _successes;
		}
		
		public synchronized long updatedAtMs()
		{
			return _updatedAtMs;
		}
		
		public synchronized EpisodeAggregate copy()
		{
			return new EpisodeAggregate(_aggKey, _archetype, _levelBand, _contextTag, _dimension, _optionKey, _episodes, _sumReward, _sumRewardSq, _sumExpPerHour, _sumAdenaPerHour, _totalDeaths, _successes, _updatedAtMs);
		}
	}
	
	/** Persistence abstraction so production uses MariaDB JDBC while unit tests use an in-memory or mock DAO. */
	public interface EpisodeDao
	{
		boolean ensureSchema();
		
		int insertEpisodesBatch(List<Episode> episodes);
		
		int upsertAggregatesBatch(List<EpisodeAggregate> aggregates);
		
		List<Episode> loadRecentEpisodes(int limit);
		
		List<EpisodeAggregate> loadAggregates();
		
		int pruneOldEpisodes(int maxRowsToKeep);
		
		void clearAll();
	}
	
	/** In-memory DAO implementation for unit tests and offline/dry-run mode. */
	public static final class InMemoryEpisodeDao implements EpisodeDao
	{
		private final List<Episode> _episodes = new ArrayList<>();
		private final Map<String, EpisodeAggregate> _aggregates = new LinkedHashMap<>();
		private final AtomicLong _batchWrites = new AtomicLong();
		private boolean _schemaEnsured;
		
		@Override
		public synchronized boolean ensureSchema()
		{
			_schemaEnsured = true;
			return true;
		}
		
		@Override
		public synchronized int insertEpisodesBatch(List<Episode> episodes)
		{
			if ((episodes == null) || episodes.isEmpty())
			{
				return 0;
			}
			_episodes.addAll(episodes);
			_batchWrites.incrementAndGet();
			return episodes.size();
		}
		
		@Override
		public synchronized int upsertAggregatesBatch(List<EpisodeAggregate> aggregates)
		{
			if ((aggregates == null) || aggregates.isEmpty())
			{
				return 0;
			}
			for (EpisodeAggregate agg : aggregates)
			{
				_aggregates.put(agg.aggKey(), agg.copy());
			}
			return aggregates.size();
		}
		
		@Override
		public synchronized List<Episode> loadRecentEpisodes(int limit)
		{
			if (_episodes.isEmpty() || (limit <= 0))
			{
				return List.of();
			}
			final int from = Math.max(0, _episodes.size() - limit);
			return new ArrayList<>(_episodes.subList(from, _episodes.size()));
		}
		
		@Override
		public synchronized List<EpisodeAggregate> loadAggregates()
		{
			final List<EpisodeAggregate> out = new ArrayList<>(_aggregates.size());
			for (EpisodeAggregate a : _aggregates.values())
			{
				out.add(a.copy());
			}
			return out;
		}
		
		@Override
		public synchronized int pruneOldEpisodes(int maxRowsToKeep)
		{
			final int keep = Math.max(0, maxRowsToKeep);
			if (_episodes.size() <= keep)
			{
				return 0;
			}
			final int drop = _episodes.size() - keep;
			_episodes.subList(0, drop).clear();
			return drop;
		}
		
		@Override
		public synchronized void clearAll()
		{
			_episodes.clear();
			_aggregates.clear();
		}
		
		public synchronized int storedEpisodeCount()
		{
			return _episodes.size();
		}
		
		public synchronized int storedAggregateCount()
		{
			return _aggregates.size();
		}
		
		public long batchWriteCount()
		{
			return _batchWrites.get();
		}
		
		public synchronized boolean isSchemaEnsured()
		{
			return _schemaEnsured;
		}
	}
	
	/** Production MariaDB/MySQL JDBC DAO using {@link DatabaseFactory} with auto-create tables and batched writes. */
	public static final class JdbcEpisodeDao implements EpisodeDao
	{
		private static final String DDL_JOURNAL = "CREATE TABLE IF NOT EXISTS phantom_episode_journal ("
			+ "id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,"
			+ "recorded_at BIGINT NOT NULL,"
			+ "phantom_id INT NOT NULL DEFAULT 0,"
			+ "episode_type VARCHAR(24) NOT NULL,"
			+ "level SMALLINT UNSIGNED NOT NULL DEFAULT 1,"
			+ "level_band SMALLINT UNSIGNED NOT NULL DEFAULT 1,"
			+ "class_id SMALLINT NOT NULL DEFAULT 0,"
			+ "archetype VARCHAR(24) NOT NULL DEFAULT 'MELEE',"
			+ "gear_grade VARCHAR(8) NOT NULL DEFAULT 'NG',"
			+ "buff_count SMALLINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "buffer_present TINYINT(1) NOT NULL DEFAULT 0,"
			+ "buff_summary VARCHAR(128) NOT NULL DEFAULT '',"
			+ "party_size TINYINT UNSIGNED NOT NULL DEFAULT 1,"
			+ "party_comp VARCHAR(96) NOT NULL DEFAULT 'SOLO',"
			+ "spot_key VARCHAR(96) NOT NULL DEFAULT '',"
			+ "zone_name VARCHAR(96) NOT NULL DEFAULT '',"
			+ "mob_ids VARCHAR(128) NOT NULL DEFAULT '',"
			+ "route_key VARCHAR(64) NOT NULL DEFAULT 'DIRECT',"
			+ "tactic_profile VARCHAR(48) NOT NULL DEFAULT 'BALANCED',"
			+ "time_of_day VARCHAR(16) NOT NULL DEFAULT 'DAY',"
			+ "nearby_pop SMALLINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "exp_per_hour DOUBLE NOT NULL DEFAULT 0,"
			+ "adena_per_hour DOUBLE NOT NULL DEFAULT 0,"
			+ "deaths SMALLINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "potions_spent INT UNSIGNED NOT NULL DEFAULT 0,"
			+ "shots_spent INT UNSIGNED NOT NULL DEFAULT 0,"
			+ "duration_ms BIGINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "success TINYINT(1) NOT NULL DEFAULT 1,"
			+ "cause_of_death VARCHAR(128) NOT NULL DEFAULT '',"
			+ "reward DOUBLE NOT NULL DEFAULT 0,"
			+ "PRIMARY KEY (id),"
			+ "KEY idx_pej_recorded_at (recorded_at),"
			+ "KEY idx_pej_arch_band_type (archetype, level_band, episode_type),"
			+ "KEY idx_pej_spot (spot_key)"
			+ ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
		
		private static final String DDL_AGGREGATES = "CREATE TABLE IF NOT EXISTS phantom_episode_aggregates ("
			+ "agg_key VARCHAR(191) NOT NULL,"
			+ "archetype VARCHAR(24) NOT NULL,"
			+ "level_band SMALLINT UNSIGNED NOT NULL,"
			+ "context_tag VARCHAR(48) NOT NULL,"
			+ "dimension VARCHAR(32) NOT NULL,"
			+ "option_key VARCHAR(96) NOT NULL,"
			+ "episodes BIGINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "sum_reward DOUBLE NOT NULL DEFAULT 0,"
			+ "sum_reward_sq DOUBLE NOT NULL DEFAULT 0,"
			+ "sum_exp_h DOUBLE NOT NULL DEFAULT 0,"
			+ "sum_adena_h DOUBLE NOT NULL DEFAULT 0,"
			+ "total_deaths BIGINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "successes BIGINT UNSIGNED NOT NULL DEFAULT 0,"
			+ "updated_at BIGINT NOT NULL DEFAULT 0,"
			+ "PRIMARY KEY (agg_key),"
			+ "KEY idx_pea_lookup (archetype, level_band, dimension)"
			+ ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
		
		private static final String INSERT_EPISODE = "INSERT INTO phantom_episode_journal "
			+ "(recorded_at, phantom_id, episode_type, level, level_band, class_id, archetype, gear_grade, "
			+ "buff_count, buffer_present, buff_summary, party_size, party_comp, spot_key, zone_name, mob_ids, "
			+ "route_key, tactic_profile, time_of_day, nearby_pop, exp_per_hour, adena_per_hour, deaths, "
			+ "potions_spent, shots_spent, duration_ms, success, cause_of_death, reward) "
			+ "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
		
		private static final String UPSERT_AGGREGATE = "INSERT INTO phantom_episode_aggregates "
			+ "(agg_key, archetype, level_band, context_tag, dimension, option_key, episodes, sum_reward, sum_reward_sq, "
			+ "sum_exp_h, sum_adena_h, total_deaths, successes, updated_at) "
			+ "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
			+ "ON DUPLICATE KEY UPDATE episodes=VALUES(episodes), sum_reward=VALUES(sum_reward), sum_reward_sq=VALUES(sum_reward_sq), "
			+ "sum_exp_h=VALUES(sum_exp_h), sum_adena_h=VALUES(sum_adena_h), total_deaths=VALUES(total_deaths), "
			+ "successes=VALUES(successes), updated_at=VALUES(updated_at)";
		
		@Override
		public boolean ensureSchema()
		{
			try (Connection con = DatabaseFactory.getConnection();
				Statement st = con.createStatement())
			{
				st.execute(DDL_JOURNAL);
				st.execute(DDL_AGGREGATES);
				return true;
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: episode journal schema ensure skipped (" + e.getMessage() + ")");
				return false;
			}
		}
		
		@Override
		public int insertEpisodesBatch(List<Episode> episodes)
		{
			if ((episodes == null) || episodes.isEmpty())
			{
				return 0;
			}
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement(INSERT_EPISODE))
			{
				for (Episode ep : episodes)
				{
					final EpisodeContext c = ep.context();
					final EpisodeOutcome o = ep.outcome();
					int idx = 1;
					ps.setLong(idx++, ep.recordedAtMs());
					ps.setInt(idx++, ep.phantomId());
					ps.setString(idx++, ep.type().name());
					ps.setInt(idx++, c.level());
					ps.setInt(idx++, c.levelBand());
					ps.setInt(idx++, c.classId());
					ps.setString(idx++, c.archetype());
					ps.setString(idx++, c.gearGrade());
					ps.setInt(idx++, c.buffCount());
					ps.setInt(idx++, c.bufferPresent() ? 1 : 0);
					ps.setString(idx++, c.buffSummary());
					ps.setInt(idx++, c.partySize());
					ps.setString(idx++, c.partyComposition());
					ps.setString(idx++, c.spotKey());
					ps.setString(idx++, c.zoneName());
					ps.setString(idx++, c.mobIds());
					ps.setString(idx++, c.routeKey());
					ps.setString(idx++, c.tacticProfile());
					ps.setString(idx++, c.timeOfDay());
					ps.setInt(idx++, c.nearbyPopulation());
					ps.setDouble(idx++, o.expPerHour());
					ps.setDouble(idx++, o.adenaPerHour());
					ps.setInt(idx++, o.deaths());
					ps.setInt(idx++, o.potionsSpent());
					ps.setInt(idx++, o.shotsSpent());
					ps.setLong(idx++, o.durationMs());
					ps.setInt(idx++, o.success() ? 1 : 0);
					ps.setString(idx++, o.causeOfDeath());
					ps.setDouble(idx, ep.reward());
					ps.addBatch();
				}
				ps.executeBatch();
				return episodes.size();
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: episode journal batch insert skipped (" + e.getMessage() + ")");
				return 0;
			}
		}
		
		@Override
		public int upsertAggregatesBatch(List<EpisodeAggregate> aggregates)
		{
			if ((aggregates == null) || aggregates.isEmpty())
			{
				return 0;
			}
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement(UPSERT_AGGREGATE))
			{
				for (EpisodeAggregate a : aggregates)
				{
					final EpisodeAggregate snap = a.copy();
					int idx = 1;
					ps.setString(idx++, snap.aggKey());
					ps.setString(idx++, snap.archetype());
					ps.setInt(idx++, snap.levelBand());
					ps.setString(idx++, snap.contextTag());
					ps.setString(idx++, snap.dimension());
					ps.setString(idx++, snap.optionKey());
					ps.setLong(idx++, snap.episodes());
					ps.setDouble(idx++, snap.sumReward());
					ps.setDouble(idx++, snap.sumRewardSq());
					ps.setDouble(idx++, snap.sumExpPerHour());
					ps.setDouble(idx++, snap.sumAdenaPerHour());
					ps.setLong(idx++, snap.totalDeaths());
					ps.setLong(idx++, snap.successes());
					ps.setLong(idx, snap.updatedAtMs());
					ps.addBatch();
				}
				ps.executeBatch();
				return aggregates.size();
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: episode aggregates upsert skipped (" + e.getMessage() + ")");
				return 0;
			}
		}
		
		@Override
		public List<Episode> loadRecentEpisodes(int limit)
		{
			if (limit <= 0)
			{
				return List.of();
			}
			final List<Episode> reversed = new ArrayList<>();
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT recorded_at, phantom_id, episode_type, level, level_band, class_id, archetype, gear_grade, buff_count, buffer_present, buff_summary, party_size, party_comp, spot_key, zone_name, mob_ids, route_key, tactic_profile, time_of_day, nearby_pop, exp_per_hour, adena_per_hour, deaths, potions_spent, shots_spent, duration_ms, success, cause_of_death, reward FROM phantom_episode_journal ORDER BY id DESC LIMIT ?"))
			{
				ps.setInt(1, limit);
				try (ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						EpisodeType type;
						try
						{
							type = EpisodeType.valueOf(rs.getString("episode_type"));
						}
						catch (Exception ignored)
						{
							type = EpisodeType.HUNTING_SESSION;
						}
						final EpisodeContext ctx = new EpisodeContext(
							rs.getInt("level"),
							rs.getInt("level_band"),
							rs.getInt("class_id"),
							rs.getString("archetype"),
							rs.getString("gear_grade"),
							rs.getInt("buff_count"),
							rs.getInt("buffer_present") != 0,
							rs.getString("buff_summary"),
							rs.getInt("party_size"),
							rs.getString("party_comp"),
							rs.getString("spot_key"),
							rs.getString("zone_name"),
							rs.getString("mob_ids"),
							rs.getString("route_key"),
							rs.getString("tactic_profile"),
							rs.getString("time_of_day"),
							rs.getInt("nearby_pop"));
						final EpisodeOutcome out = new EpisodeOutcome(
							rs.getDouble("exp_per_hour"),
							rs.getDouble("adena_per_hour"),
							rs.getInt("deaths"),
							rs.getInt("potions_spent"),
							rs.getInt("shots_spent"),
							rs.getLong("duration_ms"),
							rs.getInt("success") != 0,
							rs.getString("cause_of_death"));
						reversed.add(new Episode(rs.getLong("recorded_at"), rs.getInt("phantom_id"), type, ctx, out, rs.getDouble("reward")));
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: episode journal load skipped (" + e.getMessage() + ")");
			}
			Collections.reverse(reversed);
			return reversed;
		}
		
		@Override
		public List<EpisodeAggregate> loadAggregates()
		{
			final List<EpisodeAggregate> out = new ArrayList<>();
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT agg_key, archetype, level_band, context_tag, dimension, option_key, episodes, sum_reward, sum_reward_sq, sum_exp_h, sum_adena_h, total_deaths, successes, updated_at FROM phantom_episode_aggregates LIMIT ?"))
			{
				ps.setInt(1, MAX_AGGREGATES);
				try (ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						out.add(new EpisodeAggregate(
							rs.getString("agg_key"),
							rs.getString("archetype"),
							rs.getInt("level_band"),
							rs.getString("context_tag"),
							rs.getString("dimension"),
							rs.getString("option_key"),
							rs.getLong("episodes"),
							rs.getDouble("sum_reward"),
							rs.getDouble("sum_reward_sq"),
							rs.getDouble("sum_exp_h"),
							rs.getDouble("sum_adena_h"),
							rs.getLong("total_deaths"),
							rs.getLong("successes"),
							rs.getLong("updated_at")));
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: episode aggregates load skipped (" + e.getMessage() + ")");
			}
			return out;
		}
		
		@Override
		public int pruneOldEpisodes(int maxRowsToKeep)
		{
			final int keep = Math.max(100, maxRowsToKeep);
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("DELETE FROM phantom_episode_journal WHERE id < (SELECT min_id FROM (SELECT id AS min_id FROM phantom_episode_journal ORDER BY id DESC LIMIT 1 OFFSET ?) t)"))
			{
				ps.setInt(1, keep);
				return ps.executeUpdate();
			}
			catch (Exception e)
			{
				return 0;
			}
		}
		
		@Override
		public void clearAll()
		{
			try (Connection con = DatabaseFactory.getConnection();
				Statement st = con.createStatement())
			{
				st.executeUpdate("DELETE FROM phantom_episode_journal");
				st.executeUpdate("DELETE FROM phantom_episode_aggregates");
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: episode journal DB clear skipped (" + e.getMessage() + ")");
			}
		}
	}
	
	private final Deque<Episode> _recentEpisodes = new ArrayDeque<>();
	private final ConcurrentLinkedQueue<Episode> _pendingEpisodes = new ConcurrentLinkedQueue<>();
	private final Map<String, EpisodeAggregate> _aggregates = new ConcurrentHashMap<>();
	private final Map<String, Boolean> _dirtyAggregates = new ConcurrentHashMap<>();
	private final AtomicBoolean _initialized = new AtomicBoolean(false);
	private final AtomicBoolean _flushScheduled = new AtomicBoolean(false);
	
	private volatile EpisodeDao _dao = new JdbcEpisodeDao();
	private volatile int _maxSizeOverride = -1;
	private volatile int _batchSizeOverride = -1;
	
	public final AtomicLong totalRecorded = new AtomicLong();
	public final AtomicLong totalRolledUp = new AtomicLong();
	public final AtomicLong totalPersisted = new AtomicLong();
	
	private PhantomEpisodeJournal()
	{
	}
	
	/** Replaces the DAO (primarily for unit tests with {@link InMemoryEpisodeDao} or a mock). */
	public void setDao(EpisodeDao dao)
	{
		if (dao != null)
		{
			_dao = dao;
		}
	}
	
	public EpisodeDao getDao()
	{
		return _dao;
	}
	
	/** Optional override for bounded in-memory size (used in tests; <= 0 uses {@link PhantomConfig#EPISODE_JOURNAL_MAX_SIZE}). */
	public void setMaxSizeOverride(int maxSize)
	{
		_maxSizeOverride = maxSize;
	}
	
	public void setBatchSizeOverride(int batchSize)
	{
		_batchSizeOverride = batchSize;
	}
	
	public int maxJournalSize()
	{
		return _maxSizeOverride > 0 ? _maxSizeOverride : Math.max(64, PhantomConfig.EPISODE_JOURNAL_MAX_SIZE);
	}
	
	public int flushBatchSize()
	{
		return _batchSizeOverride > 0 ? _batchSizeOverride : Math.max(1, PhantomConfig.EPISODE_FLUSH_BATCH_SIZE);
	}
	
	/** Ensures DB tables exist and loads persisted aggregates + recent episodes into memory and {@link PhantomTacticEvolution}. */
	public synchronized void init()
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			return;
		}
		_dao.ensureSchema();
		reloadFromDao();
		_initialized.set(true);
	}
	
	/** Reloads aggregates and recent episodes from the active {@link EpisodeDao}. */
	public synchronized int reloadFromDao()
	{
		final List<EpisodeAggregate> aggs = _dao.loadAggregates();
		_aggregates.clear();
		for (EpisodeAggregate a : aggs)
		{
			_aggregates.put(a.aggKey(), a.copy());
		}
		final List<Episode> recent = _dao.loadRecentEpisodes(maxJournalSize());
		synchronized (_recentEpisodes)
		{
			_recentEpisodes.clear();
			for (Episode ep : recent)
			{
				_recentEpisodes.addLast(ep);
			}
		}
		PhantomTacticEvolution.getInstance().restoreFromAggregates(_aggregates.values());
		return recent.size() + aggs.size();
	}
	
	/**
	 * Records a new gameplay episode, updates rolled-up aggregates, feeds {@link PhantomTacticEvolution},
	 * enforces the bounded ring buffer, and triggers a batch flush when the pending buffer reaches threshold.
	 */
	public Episode record(int phantomId, EpisodeType type, EpisodeContext context, EpisodeOutcome outcome, long nowMs)
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED || (context == null) || (outcome == null))
		{
			return null;
		}
		final double reward = PhantomTacticEvolution.computeReward(context.level(), outcome);
		final Episode ep = new Episode(nowMs > 0L ? nowMs : System.currentTimeMillis(), phantomId, type, context, outcome, reward);
		
		Episode evicted = null;
		final int limit = maxJournalSize();
		synchronized (_recentEpisodes)
		{
			_recentEpisodes.addLast(ep);
			while (_recentEpisodes.size() > limit)
			{
				evicted = _recentEpisodes.removeFirst();
				if (evicted != null)
				{
					totalRolledUp.incrementAndGet();
				}
			}
		}
		totalRecorded.incrementAndGet();
		
		// Always fold into aggregates immediately so peer learning & eviction rollups stay exact and bounded.
		rollupEpisodeIntoAggregates(ep);
		
		// Feed evolution bandit & death-cause avoidance.
		PhantomTacticEvolution.getInstance().observeEpisode(ep);
		
		_pendingEpisodes.add(ep);
		if (_pendingEpisodes.size() >= flushBatchSize())
		{
			scheduleFlush();
		}
		return ep;
	}
	
	private void rollupEpisodeIntoAggregates(Episode ep)
	{
		final EpisodeContext c = ep.context();
		final EpisodeOutcome o = ep.outcome();
		final String ctxTag = c.contextTag();
		final long ts = ep.recordedAtMs();
		
		if (!c.spotKey().isEmpty())
		{
			mergeAggregate(c.archetype(), c.levelBand(), ctxTag, PhantomTacticEvolution.DecisionDimension.SPOT_CHOICE.name(), c.spotKey(), ep.reward(), o, ts);
		}
		if (!c.routeKey().isEmpty())
		{
			mergeAggregate(c.archetype(), c.levelBand(), ctxTag, PhantomTacticEvolution.DecisionDimension.ROUTE.name(), c.routeKey(), ep.reward(), o, ts);
		}
		if (!c.tacticProfile().isEmpty())
		{
			mergeAggregate(c.archetype(), c.levelBand(), ctxTag, PhantomTacticEvolution.DecisionDimension.ROTATION_PROFILE.name(), c.tacticProfile(), ep.reward(), o, ts);
		}
		final String partyOpt = c.partySize() >= 4 ? "FULL_PARTY" : (c.partySize() > 1 ? "DUO_BUFFER" : "SOLO");
		mergeAggregate(c.archetype(), c.levelBand(), ctxTag, PhantomTacticEvolution.DecisionDimension.PARTY_VS_SOLO.name(), partyOpt, ep.reward(), o, ts);
	}
	
	/** Records an aggregate update for an explicit decision dimension (e.g. PULL_SIZE or RETREAT_THRESHOLD). */
	public void recordDimensionAggregate(String archetype, int levelBand, String contextTag, String dimension, String optionKey, double reward, EpisodeOutcome outcome, long nowMs)
	{
		if ((archetype == null) || (dimension == null) || (optionKey == null) || optionKey.isBlank())
		{
			return;
		}
		mergeAggregate(sanitize(archetype, "MELEE", 24), Math.max(1, levelBand), sanitize(contextTag, "GEN", 48), sanitize(dimension, "OTHER", 32), sanitize(optionKey, "DEFAULT", 96), reward, outcome, nowMs);
	}
	
	private void mergeAggregate(String archetype, int levelBand, String contextTag, String dimension, String optionKey, double reward, EpisodeOutcome o, long nowMs)
	{
		final String key = buildAggregateKey(archetype, levelBand, contextTag, dimension, optionKey);
		if (!_aggregates.containsKey(key) && (_aggregates.size() >= MAX_AGGREGATES))
		{
			evictOldestAggregate();
		}
		final EpisodeAggregate agg = _aggregates.computeIfAbsent(key, k -> new EpisodeAggregate(k, archetype, levelBand, contextTag, dimension, optionKey));
		agg.merge(reward, o == null ? 0.0 : o.expPerHour(), o == null ? 0.0 : o.adenaPerHour(), o == null ? 0 : o.deaths(), o == null || o.success(), nowMs);
		_dirtyAggregates.put(key, Boolean.TRUE);
	}
	
	private void evictOldestAggregate()
	{
		String oldestKey = null;
		long oldestTs = Long.MAX_VALUE;
		for (Map.Entry<String, EpisodeAggregate> e : _aggregates.entrySet())
		{
			final long ts = e.getValue().updatedAtMs();
			if (ts < oldestTs)
			{
				oldestTs = ts;
				oldestKey = e.getKey();
			}
		}
		if (oldestKey != null)
		{
			_aggregates.remove(oldestKey);
			_dirtyAggregates.remove(oldestKey);
		}
	}
	
	public static String buildAggregateKey(String archetype, int levelBand, String contextTag, String dimension, String optionKey)
	{
		final String raw = archetype + "|" + levelBand + "|" + contextTag + "|" + dimension + "|" + optionKey;
		return raw.length() <= 191 ? raw : raw.substring(0, 191);
	}
	
	/** Schedules a batch flush off the game thread when using JDBC, or flushes synchronously for in-memory test DAOs. */
	public void scheduleFlush()
	{
		if (!(_dao instanceof JdbcEpisodeDao))
		{
			flush();
			return;
		}
		if (_flushScheduled.compareAndSet(false, true))
		{
			ThreadPool.execute(() ->
			{
				try
				{
					flush();
				}
				finally
				{
					_flushScheduled.set(false);
				}
			});
		}
	}
	
	/** Flushes pending episodes and dirty rolled-up aggregates in batches to the active DAO, and prunes excess DB rows. */
	public synchronized int flush()
	{
		final List<Episode> batch = new ArrayList<>();
		Episode ep;
		while ((ep = _pendingEpisodes.poll()) != null)
		{
			batch.add(ep);
		}
		int written = 0;
		if (!batch.isEmpty())
		{
			written = _dao.insertEpisodesBatch(batch);
			totalPersisted.addAndGet(written);
			_dao.pruneOldEpisodes(maxJournalSize());
		}
		if (!_dirtyAggregates.isEmpty())
		{
			final List<EpisodeAggregate> dirty = new ArrayList<>(_dirtyAggregates.size());
			for (String k : new ArrayList<>(_dirtyAggregates.keySet()))
			{
				_dirtyAggregates.remove(k);
				final EpisodeAggregate agg = _aggregates.get(k);
				if (agg != null)
				{
					dirty.add(agg.copy());
				}
			}
			if (!dirty.isEmpty())
			{
				_dao.upsertAggregatesBatch(dirty);
			}
		}
		return written;
	}
	
	/** Resets in-memory journal, aggregates, evolution state, and persisted DB tables (for //phantom learn reset). */
	public synchronized void reset(boolean clearDb)
	{
		synchronized (_recentEpisodes)
		{
			_recentEpisodes.clear();
		}
		_pendingEpisodes.clear();
		_aggregates.clear();
		_dirtyAggregates.clear();
		totalRecorded.set(0L);
		totalRolledUp.set(0L);
		totalPersisted.set(0L);
		PhantomTacticEvolution.getInstance().clear();
		if (clearDb)
		{
			if (_dao instanceof JdbcEpisodeDao)
			{
				final EpisodeDao daoRef = _dao;
				ThreadPool.execute(daoRef::clearAll);
			}
			else
			{
				_dao.clearAll();
			}
		}
	}
	
	public int recentEpisodeCount()
	{
		synchronized (_recentEpisodes)
		{
			return _recentEpisodes.size();
		}
	}
	
	public int pendingFlushCount()
	{
		return _pendingEpisodes.size();
	}
	
	public int aggregateCount()
	{
		return _aggregates.size();
	}
	
	public List<Episode> snapshotRecentEpisodes(int maxCount)
	{
		synchronized (_recentEpisodes)
		{
			final List<Episode> all = new ArrayList<>(_recentEpisodes);
			if ((maxCount <= 0) || (all.size() <= maxCount))
			{
				return all;
			}
			return new ArrayList<>(all.subList(all.size() - maxCount, all.size()));
		}
	}
	
	public Map<String, EpisodeAggregate> snapshotAggregates()
	{
		final Map<String, EpisodeAggregate> out = new LinkedHashMap<>();
		for (Map.Entry<String, EpisodeAggregate> e : _aggregates.entrySet())
		{
			out.put(e.getKey(), e.getValue().copy());
		}
		return out;
	}
	
	/** Exports journal summary, aggregates, and recent episodes as a JSON string. */
	public String exportJson()
	{
		final StringBuilder sb = new StringBuilder(4096);
		sb.append("{\n");
		sb.append("  \"totalRecorded\": ").append(totalRecorded.get()).append(",\n");
		sb.append("  \"totalRolledUp\": ").append(totalRolledUp.get()).append(",\n");
		sb.append("  \"totalPersisted\": ").append(totalPersisted.get()).append(",\n");
		sb.append("  \"inMemoryEpisodes\": ").append(recentEpisodeCount()).append(",\n");
		sb.append("  \"aggregateCount\": ").append(_aggregates.size()).append(",\n");
		sb.append("  \"aggregates\": [");
		boolean first = true;
		for (EpisodeAggregate a : snapshotAggregates().values())
		{
			if (!first)
			{
				sb.append(',');
			}
			first = false;
			sb.append("\n    {\"key\":\"").append(escapeJson(a.aggKey()))
				.append("\",\"archetype\":\"").append(escapeJson(a.archetype()))
				.append("\",\"levelBand\":").append(a.levelBand())
				.append(",\"contextTag\":\"").append(escapeJson(a.contextTag()))
				.append("\",\"dimension\":\"").append(escapeJson(a.dimension()))
				.append("\",\"option\":\"").append(escapeJson(a.optionKey()))
				.append("\",\"episodes\":").append(a.episodes())
				.append(",\"meanReward\":").append(String.format(Locale.ROOT, "%.4f", a.meanReward()))
				.append(",\"meanExpH\":").append(String.format(Locale.ROOT, "%.1f", a.meanExpPerHour()))
				.append(",\"meanAdenaH\":").append(String.format(Locale.ROOT, "%.1f", a.meanAdenaPerHour()))
				.append(",\"deaths\":").append(a.totalDeaths())
				.append(",\"successes\":").append(a.successes())
				.append('}');
		}
		sb.append("\n  ],\n  \"recentEpisodes\": [");
		first = true;
		for (Episode ep : snapshotRecentEpisodes(200))
		{
			if (!first)
			{
				sb.append(',');
			}
			first = false;
			final EpisodeContext c = ep.context();
			final EpisodeOutcome o = ep.outcome();
			sb.append("\n    {\"ts\":").append(ep.recordedAtMs())
				.append(",\"phantomId\":").append(ep.phantomId())
				.append(",\"type\":\"").append(ep.type().name())
				.append("\",\"level\":").append(c.level())
				.append(",\"archetype\":\"").append(escapeJson(c.archetype()))
				.append("\",\"spot\":\"").append(escapeJson(c.spotKey()))
				.append("\",\"route\":\"").append(escapeJson(c.routeKey()))
				.append("\",\"tactic\":\"").append(escapeJson(c.tacticProfile()))
				.append("\",\"partySize\":").append(c.partySize())
				.append(",\"expH\":").append(String.format(Locale.ROOT, "%.1f", o.expPerHour()))
				.append(",\"adenaH\":").append(String.format(Locale.ROOT, "%.1f", o.adenaPerHour()))
				.append(",\"deaths\":").append(o.deaths())
				.append(",\"success\":").append(o.success())
				.append(",\"causeOfDeath\":\"").append(escapeJson(o.causeOfDeath()))
				.append("\",\"reward\":").append(String.format(Locale.ROOT, "%.4f", ep.reward()))
				.append('}');
		}
		sb.append("\n  ]\n}\n");
		return sb.toString();
	}
	
	/** Exports the journal JSON to disk (creating parent directories if needed). */
	public Path exportToFile(Path target) throws IOException
	{
		final Path dest = target == null ? Path.of(DEFAULT_EXPORT_PATH) : target;
		final Path parent = dest.toAbsolutePath().getParent();
		if ((parent != null) && !Files.exists(parent))
		{
			Files.createDirectories(parent);
		}
		Files.writeString(dest, exportJson(), StandardCharsets.UTF_8);
		return dest;
	}
	
	public String stats()
	{
		return "episodes[recorded=" + totalRecorded.get() + " mem=" + recentEpisodeCount() + "/" + maxJournalSize() + " rolledUp=" + totalRolledUp.get() + " aggs=" + _aggregates.size() + " persisted=" + totalPersisted.get() + "]";
	}
	
	private static String sanitize(String s, String fallback, int maxLen)
	{
		if ((s == null) || s.isBlank())
		{
			return fallback;
		}
		final String trimmed = s.trim();
		return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
	}
	
	private static String escapeJson(String s)
	{
		if (s == null)
		{
			return "";
		}
		return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
	}
	
	public static PhantomEpisodeJournal getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomEpisodeJournal INSTANCE = new PhantomEpisodeJournal();
	}
}
