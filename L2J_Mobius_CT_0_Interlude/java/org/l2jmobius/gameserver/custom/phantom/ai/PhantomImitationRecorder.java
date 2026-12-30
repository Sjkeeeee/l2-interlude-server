/*
 * Phantom players for L2J Mobius CT_0 Interlude (Stage 2, Part 2: Imitation Learning via //phantom record).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.zone.ZoneId;

/**
 * Captures real player/GM gameplay when {@code //phantom record on} is active and compiles it into
 * versioned {@link ImitationProfile}s stored in the database.
 * <p>
 * <ul>
 * <li>Captures movement routes (simplified via Douglas-Peucker with zone tags), GK teleports, NPC/shop
 * purchases, warehouse visits, combat target selection &amp; pull counts, skill rotation order &amp; timing
 * per target type, HP/MP/CP potion thresholds, soulshot usage, kiting distance &amp; step-backs, retreat
 * triggers &amp; destination, sit/rest thresholds, pre-pull buffs &amp; rebuff location, and party assist/role.</li>
 * <li>Strictly excludes GM commands, admin teleports, invisible/invulnerable states, and AFK idle periods.</li>
 * <li>{@code apply} injects a strong decaying prior into {@link PhantomTacticEvolution} and registers a
 * live route/rotation template for phantoms of matching {@code (archetype, levelBand)}.</li>
 * <li>Supports versioned {@code rollback} and {@code discard}; all JDBC writes execute off the game thread.</li>
 * </ul>
 */
public final class PhantomImitationRecorder
{
	private static final Logger LOGGER = Logger.getLogger(PhantomImitationRecorder.class.getName());
	
	public static final int MAX_RAW_EVENTS_PER_SESSION = 8192;
	public static final long SAMPLE_PERIOD_MS = 500L;
	
	public enum RecordedEventType
	{
		MOVE,
		TELEPORT,
		NPC_VISIT,
		SHOP_BUY,
		WAREHOUSE,
		TARGET_SELECT,
		SKILL_USE,
		ITEM_USE,
		SOULSHOT_USE,
		KITE_STEP,
		RETREAT,
		SIT_REST,
		BUFF_CAST,
		PARTY_ACTION,
		GM_COMMAND,
		ADMIN_TELEPORT
	}
	
	public record Waypoint(int x, int y, int z, String zoneTag, long tsMs)
	{
	}
	
	public record TeleportHop(int gkNpcId, String fromZone, int destX, int destY, int destZ, String destZone)
	{
	}
	
	public record ShopPurchase(int npcId, String shopName, int itemId, long quantity)
	{
	}
	
	public record SkillTiming(int skillId, String targetType, int orderIndex, long avgIntervalMs, int castCount)
	{
	}
	
	/** One raw captured gameplay event before filtering and compilation. */
	public record RecordedEvent(
		long tsMs,
		RecordedEventType type,
		int x,
		int y,
		int z,
		String zoneTag,
		double hpPct,
		double mpPct,
		double cpPct,
		int targetNpcId,
		String targetType,
		int addCount,
		int skillId,
		int itemId,
		long quantity,
		int npcId,
		double distanceToTarget,
		boolean inParty,
		String partyRole,
		int assistTargetId,
		List<Integer> buffIds,
		boolean isGmCommand,
		boolean isAdminTeleport,
		boolean isInvisible,
		boolean isInvul,
		boolean isSitting,
		String detail)
	{
		public RecordedEvent
		{
			type = type == null ? RecordedEventType.MOVE : type;
			zoneTag = zoneTag == null ? "UNKNOWN" : zoneTag;
			targetType = targetType == null ? "NORMAL" : targetType;
			partyRole = partyRole == null ? "SOLO" : partyRole;
			buffIds = buffIds == null ? List.of() : List.copyOf(buffIds);
			detail = detail == null ? "" : detail;
		}
	}
	
	/** Result of filtering raw events (excluding GM, admin teleports, invis/invul, and AFK idle periods). */
	public record FilteredStream(List<RecordedEvent> accepted, int gmExcluded, int afkExcluded, long activeDurationMs)
	{
	}
	
	/** Versioned imitation profile compiled from a recording, keyed by (archetype, levelBand, zoneKey). */
	public record ImitationProfile(
		String profileId,
		int version,
		String archetype,
		int levelBand,
		String zoneKey,
		String authorName,
		long recordedAtMs,
		boolean active,
		List<Waypoint> waypoints,
		List<TeleportHop> teleports,
		List<ShopPurchase> purchases,
		int warehouseVisits,
		List<Integer> targetMobIds,
		double avgPullCount,
		Map<String, List<SkillTiming>> skillRotations,
		double hpPotionThresholdPct,
		double mpPotionThresholdPct,
		double cpPotionThresholdPct,
		boolean usesSoulshots,
		double kitePreferredDist,
		int kiteStepBackCount,
		double retreatHpPct,
		int retreatAddCount,
		String retreatDestination,
		double sitRestHpPct,
		double sitRestMpPct,
		List<Integer> prePullBuffSkillIds,
		String rebuffZoneTag,
		String partyRole,
		boolean followsAssist,
		String preferredSpotKey,
		String preferredRouteKey,
		String preferredRotationProfile,
		String preferredPartyMode)
	{
		public ImitationProfile withVersionAndActive(int newVersion, boolean newActive)
		{
			return new ImitationProfile(profileId, newVersion, archetype, levelBand, zoneKey, authorName, recordedAtMs, newActive, waypoints, teleports, purchases, warehouseVisits, targetMobIds, avgPullCount, skillRotations, hpPotionThresholdPct, mpPotionThresholdPct, cpPotionThresholdPct, usesSoulshots, kitePreferredDist, kiteStepBackCount, retreatHpPct, retreatAddCount, retreatDestination, sitRestHpPct, sitRestMpPct, prePullBuffSkillIds, rebuffZoneTag, partyRole, followsAssist, preferredSpotKey, preferredRouteKey, preferredRotationProfile, preferredPartyMode);
		}
		
		/** Ordered skill IDs for a target type (falls back to NORMAL or first available). */
		public List<Integer> orderedSkillIds(String targetType)
		{
			if ((skillRotations == null) || skillRotations.isEmpty())
			{
				return List.of();
			}
			List<SkillTiming> list = targetType != null ? skillRotations.get(targetType) : null;
			if ((list == null) || list.isEmpty())
			{
				list = skillRotations.get("NORMAL");
			}
			if ((list == null) || list.isEmpty())
			{
				list = skillRotations.values().iterator().next();
			}
			final List<Integer> ids = new ArrayList<>(list.size());
			for (SkillTiming st : list)
			{
				ids.add(st.skillId());
			}
			return ids;
		}
	}
	
	/** Live recording session for one character. */
	public static final class RecordingSession
	{
		private final int _playerId;
		private final String _authorName;
		private final String _archetype;
		private final int _levelBand;
		private final long _startedAtMs;
		private final List<RecordedEvent> _events = new ArrayList<>();
		private int _lastX;
		private int _lastY;
		private int _lastZ;
		private double _lastTargetDist = -1.0;
		private int _lastTargetId;
		private boolean _wasSitting;
		private String _lastZone = "UNKNOWN";
		private int _gmExcludedLive;
		
		public RecordingSession(int playerId, String authorName, String archetype, int levelBand, long startedAtMs, int x, int y, int z, String zone)
		{
			_playerId = playerId;
			_authorName = authorName;
			_archetype = archetype;
			_levelBand = levelBand;
			_startedAtMs = startedAtMs;
			_lastX = x;
			_lastY = y;
			_lastZ = z;
			_lastZone = zone == null ? "UNKNOWN" : zone;
		}
		
		public synchronized void addEvent(RecordedEvent ev)
		{
			if (ev == null)
			{
				return;
			}
			if (ev.isGmCommand() || ev.isAdminTeleport() || ev.isInvisible() || ev.isInvul() || (ev.type() == RecordedEventType.GM_COMMAND) || (ev.type() == RecordedEventType.ADMIN_TELEPORT))
			{
				_gmExcludedLive++;
				return;
			}
			if (_events.size() < MAX_RAW_EVENTS_PER_SESSION)
			{
				_events.add(ev);
			}
		}
		
		public synchronized List<RecordedEvent> snapshotEvents()
		{
			return new ArrayList<>(_events);
		}
		
		public synchronized int eventCount()
		{
			return _events.size();
		}
		
		public synchronized int gmExcludedLive()
		{
			return _gmExcludedLive;
		}
		
		public int playerId()
		{
			return _playerId;
		}
		
		public String authorName()
		{
			return _authorName;
		}
		
		public String archetype()
		{
			return _archetype;
		}
		
		public int levelBand()
		{
			return _levelBand;
		}
		
		public long startedAtMs()
		{
			return _startedAtMs;
		}
	}
	
	/** DAO abstraction for versioned imitation profiles. */
	public interface ImitationProfileDao
	{
		boolean ensureSchema();
		
		void saveProfile(ImitationProfile profile);
		
		void setActiveVersion(String profileId, int activeVersion);
		
		void deleteProfile(String profileId);
		
		List<ImitationProfile> loadAll();
		
		void clearAll();
	}
	
	/** In-memory DAO for unit tests. */
	public static final class InMemoryImitationProfileDao implements ImitationProfileDao
	{
		private final Map<String, List<ImitationProfile>> _store = new LinkedHashMap<>();
		private boolean _schemaEnsured;
		
		@Override
		public synchronized boolean ensureSchema()
		{
			_schemaEnsured = true;
			return true;
		}
		
		@Override
		public synchronized void saveProfile(ImitationProfile profile)
		{
			final List<ImitationProfile> versions = _store.computeIfAbsent(profile.profileId(), k -> new ArrayList<>());
			versions.removeIf(p -> p.version() == profile.version());
			versions.add(profile);
			versions.sort(Comparator.comparingInt(ImitationProfile::version));
		}
		
		@Override
		public synchronized void setActiveVersion(String profileId, int activeVersion)
		{
			final List<ImitationProfile> versions = _store.get(profileId);
			if (versions == null)
			{
				return;
			}
			for (int i = 0; i < versions.size(); i++)
			{
				final ImitationProfile p = versions.get(i);
				versions.set(i, p.withVersionAndActive(p.version(), p.version() == activeVersion));
			}
		}
		
		@Override
		public synchronized void deleteProfile(String profileId)
		{
			_store.remove(profileId);
		}
		
		@Override
		public synchronized List<ImitationProfile> loadAll()
		{
			final List<ImitationProfile> out = new ArrayList<>();
			for (List<ImitationProfile> vs : _store.values())
			{
				out.addAll(vs);
			}
			return out;
		}
		
		@Override
		public synchronized void clearAll()
		{
			_store.clear();
		}
		
		public synchronized boolean isSchemaEnsured()
		{
			return _schemaEnsured;
		}
		
		public synchronized int versionCount(String profileId)
		{
			final List<ImitationProfile> vs = _store.get(profileId);
			return vs == null ? 0 : vs.size();
		}
	}
	
	/** Production MariaDB JDBC DAO (all writes offloaded off the game thread by the caller). */
	public static final class JdbcImitationProfileDao implements ImitationProfileDao
	{
		private static final String DDL = "CREATE TABLE IF NOT EXISTS phantom_imitation_profiles ("
			+ "profile_id VARCHAR(128) NOT NULL,"
			+ "version INT UNSIGNED NOT NULL,"
			+ "archetype VARCHAR(24) NOT NULL,"
			+ "level_band SMALLINT UNSIGNED NOT NULL,"
			+ "zone_key VARCHAR(64) NOT NULL,"
			+ "author_name VARCHAR(48) NOT NULL DEFAULT '',"
			+ "recorded_at BIGINT NOT NULL DEFAULT 0,"
			+ "active TINYINT(1) NOT NULL DEFAULT 0,"
			+ "payload MEDIUMTEXT NOT NULL,"
			+ "PRIMARY KEY (profile_id, version),"
			+ "KEY idx_pip_lookup (archetype, level_band, active)"
			+ ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
		
		@Override
		public boolean ensureSchema()
		{
			try (Connection con = DatabaseFactory.getConnection();
				Statement st = con.createStatement())
			{
				st.execute(DDL);
				return true;
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: imitation profile schema ensure skipped (" + e.getMessage() + ")");
				return false;
			}
		}
		
		@Override
		public void saveProfile(ImitationProfile p)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("REPLACE INTO phantom_imitation_profiles (profile_id, version, archetype, level_band, zone_key, author_name, recorded_at, active, payload) VALUES (?,?,?,?,?,?,?,?,?)"))
			{
				ps.setString(1, p.profileId());
				ps.setInt(2, p.version());
				ps.setString(3, p.archetype());
				ps.setInt(4, p.levelBand());
				ps.setString(5, p.zoneKey());
				ps.setString(6, p.authorName());
				ps.setLong(7, p.recordedAtMs());
				ps.setInt(8, p.active() ? 1 : 0);
				ps.setString(9, serializePayload(p));
				ps.executeUpdate();
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: imitation profile save skipped (" + e.getMessage() + ")");
			}
		}
		
		@Override
		public void setActiveVersion(String profileId, int activeVersion)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps1 = con.prepareStatement("UPDATE phantom_imitation_profiles SET active=0 WHERE profile_id=?");
				PreparedStatement ps2 = con.prepareStatement("UPDATE phantom_imitation_profiles SET active=1 WHERE profile_id=? AND version=?"))
			{
				ps1.setString(1, profileId);
				ps1.executeUpdate();
				if (activeVersion > 0)
				{
					ps2.setString(1, profileId);
					ps2.setInt(2, activeVersion);
					ps2.executeUpdate();
				}
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: imitation profile activate skipped (" + e.getMessage() + ")");
			}
		}
		
		@Override
		public void deleteProfile(String profileId)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("DELETE FROM phantom_imitation_profiles WHERE profile_id=?"))
			{
				ps.setString(1, profileId);
				ps.executeUpdate();
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: imitation profile delete skipped (" + e.getMessage() + ")");
			}
		}
		
		@Override
		public List<ImitationProfile> loadAll()
		{
			final List<ImitationProfile> out = new ArrayList<>();
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT profile_id, version, archetype, level_band, zone_key, author_name, recorded_at, active, payload FROM phantom_imitation_profiles ORDER BY profile_id, version"))
			{
				try (ResultSet rs = ps.executeQuery())
				{
					while (rs.next())
					{
						final ImitationProfile p = deserializePayload(
							rs.getString("profile_id"),
							rs.getInt("version"),
							rs.getString("archetype"),
							rs.getInt("level_band"),
							rs.getString("zone_key"),
							rs.getString("author_name"),
							rs.getLong("recorded_at"),
							rs.getInt("active") != 0,
							rs.getString("payload"));
						if (p != null)
						{
							out.add(p);
						}
					}
				}
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: imitation profiles load skipped (" + e.getMessage() + ")");
			}
			return out;
		}
		
		@Override
		public void clearAll()
		{
			try (Connection con = DatabaseFactory.getConnection();
				Statement st = con.createStatement())
			{
				st.executeUpdate("DELETE FROM phantom_imitation_profiles");
			}
			catch (Exception e)
			{
				LOGGER.info("Phantoms: imitation profiles clear skipped (" + e.getMessage() + ")");
			}
		}
	}
	
	private final Map<Integer, RecordingSession> _activeSessions = new ConcurrentHashMap<>();
	/** profileId -> sorted list of versions (v1, v2, ...). */
	private final Map<String, List<ImitationProfile>> _profiles = new ConcurrentHashMap<>();
	/** "archetype|levelBand" -> currently applied ImitationProfile template. */
	private final Map<String, ImitationProfile> _appliedTemplates = new ConcurrentHashMap<>();
	private volatile ImitationProfileDao _dao = new JdbcImitationProfileDao();
	private volatile ScheduledFuture<?> _samplerTask;
	private volatile String _lastAppliedProfileId;
	
	public final AtomicLong totalRecordingsCompleted = new AtomicLong();
	
	private PhantomImitationRecorder()
	{
	}
	
	public void setDao(ImitationProfileDao dao)
	{
		if (dao != null)
		{
			_dao = dao;
		}
	}
	
	public ImitationProfileDao getDao()
	{
		return _dao;
	}
	
	/** Initializes schema and restores saved/active profiles on server startup. */
	public synchronized void init()
	{
		if (!PhantomConfig.IMITATION_LEARNING_ENABLED)
		{
			return;
		}
		_dao.ensureSchema();
		reloadFromDao();
	}
	
	public synchronized int reloadFromDao()
	{
		_profiles.clear();
		_appliedTemplates.clear();
		final List<ImitationProfile> loaded = _dao.loadAll();
		for (ImitationProfile p : loaded)
		{
			final List<ImitationProfile> vs = _profiles.computeIfAbsent(p.profileId(), k -> new ArrayList<>());
			vs.add(p);
			vs.sort(Comparator.comparingInt(ImitationProfile::version));
			if (p.active())
			{
				injectProfileIntoEvolution(p);
			}
		}
		return loaded.size();
	}
	
	// =========================================================================
	// Live Recording Lifecycle (//phantom record on|off|status)
	// =========================================================================
	
	public synchronized boolean startRecording(Player player)
	{
		if (!PhantomConfig.IMITATION_LEARNING_ENABLED || (player == null))
		{
			return false;
		}
		if (_activeSessions.containsKey(player.getObjectId()))
		{
			return false;
		}
		final String arch = PhantomLearningEngine.resolveArchetype(player);
		final int band = PhantomLearningEngine.levelBracket(player.getLevel());
		final String zone = resolveZoneTag(player);
		final RecordingSession session = new RecordingSession(player.getObjectId(), player.getName(), arch, band, System.currentTimeMillis(), player.getX(), player.getY(), player.getZ(), zone);
		_activeSessions.put(player.getObjectId(), session);
		ensureSamplerRunning();
		return true;
	}
	
	public synchronized ImitationProfile stopRecording(Player player)
	{
		if (player == null)
		{
			return null;
		}
		final RecordingSession session = _activeSessions.remove(player.getObjectId());
		if (session == null)
		{
			return null;
		}
		stopSamplerIfIdle();
		final ImitationProfile built = buildProfile(session.authorName(), session.archetype(), session.levelBand(), session.snapshotEvents(), PhantomConfig.IMITATION_DOUGLAS_PEUCKER_EPSILON, PhantomConfig.IMITATION_AFK_TIMEOUT_SEC * 1000L, System.currentTimeMillis());
		final ImitationProfile saved = saveNewVersion(built);
		totalRecordingsCompleted.incrementAndGet();
		return saved;
	}
	
	public boolean isRecording(int playerId)
	{
		return _activeSessions.containsKey(playerId);
	}
	
	public RecordingSession getSession(int playerId)
	{
		return _activeSessions.get(playerId);
	}
	
	private synchronized void ensureSamplerRunning()
	{
		if ((_samplerTask == null) || _samplerTask.isCancelled())
		{
			_samplerTask = ThreadPool.scheduleAtFixedRate(this::sampleActiveSessions, SAMPLE_PERIOD_MS, SAMPLE_PERIOD_MS);
		}
	}
	
	private synchronized void stopSamplerIfIdle()
	{
		if (_activeSessions.isEmpty() && (_samplerTask != null))
		{
			_samplerTask.cancel(false);
			_samplerTask = null;
		}
	}
	
	private void sampleActiveSessions()
	{
		if (_activeSessions.isEmpty())
		{
			stopSamplerIfIdle();
			return;
		}
		final long now = System.currentTimeMillis();
		for (RecordingSession session : _activeSessions.values())
		{
			final Player p = World.getPlayer(session.playerId());
			if ((p == null) || !p.isOnline())
			{
				continue;
			}
			final boolean invis = p.isInvisible();
			final boolean invul = p.isInvul();
			if (invis || invul)
			{
				session._gmExcludedLive++;
				continue;
			}
			final int x = p.getX();
			final int y = p.getY();
			final int z = p.getZ();
			final double hpPct = p.getMaxHp() > 0 ? (p.getCurrentHp() * 100.0) / p.getMaxHp() : 100.0;
			final double mpPct = p.getMaxMp() > 0 ? (p.getCurrentMp() * 100.0) / p.getMaxMp() : 100.0;
			final double cpPct = p.getMaxCp() > 0 ? (p.getCurrentCp() * 100.0) / p.getMaxCp() : 100.0;
			final String zone = resolveZoneTag(p);
			final boolean inParty = p.isInParty();
			final Party party = p.getParty();
			final String partyRole = inParty ? (party.isLeader(p) ? "LEADER" : "MEMBER") : "SOLO";
			final WorldObject targetObj = p.getTarget();
			final Creature target = (targetObj instanceof Creature c) ? c : null;
			final int targetNpcId = (target instanceof Npc n) ? n.getId() : 0;
			final String targetType = classifyTargetType(target);
			final double distToTarget = (target != null) ? p.calculateDistance2D(target) : -1.0;
			final int addCount = countNearbyAggroMobs(p, 450);
			final boolean sitting = p.isSitting();
			
			final double moved = Math.hypot(x - session._lastX, y - session._lastY);
			if (moved >= 35.0)
			{
				// Detect kiting step-back: moved away while keeping an alive mob targeted
				if ((target instanceof Monster m) && !m.isDead() && (session._lastTargetId == m.getId()) && (session._lastTargetDist > 0.0) && (distToTarget > (session._lastTargetDist + 45.0)))
				{
					session.addEvent(new RecordedEvent(now, RecordedEventType.KITE_STEP, x, y, z, zone, hpPct, mpPct, cpPct, targetNpcId, targetType, addCount, 0, 0, 0, 0, distToTarget, inParty, partyRole, 0, List.of(), false, false, false, false, sitting, "step_back"));
				}
				// Detect retreat: low HP or high adds and moving away / entering peace zone
				else if (((hpPct < 38.0) || (addCount >= 3)) && (p.isInsideZone(ZoneId.PEACE) || ((session._lastTargetDist > 0.0) && (distToTarget > (session._lastTargetDist + 140.0)))))
				{
					session.addEvent(new RecordedEvent(now, RecordedEventType.RETREAT, x, y, z, zone, hpPct, mpPct, cpPct, targetNpcId, targetType, addCount, 0, 0, 0, 0, distToTarget, inParty, partyRole, 0, List.of(), false, false, false, false, sitting, zone));
				}
				else
				{
					session.addEvent(new RecordedEvent(now, RecordedEventType.MOVE, x, y, z, zone, hpPct, mpPct, cpPct, targetNpcId, targetType, addCount, 0, 0, 0, 0, distToTarget, inParty, partyRole, 0, List.of(), false, false, false, false, sitting, ""));
				}
				session._lastX = x;
				session._lastY = y;
				session._lastZ = z;
			}
			if (sitting && !session._wasSitting)
			{
				session.addEvent(new RecordedEvent(now, RecordedEventType.SIT_REST, x, y, z, zone, hpPct, mpPct, cpPct, 0, "NONE", 0, 0, 0, 0, 0, -1.0, inParty, partyRole, 0, List.of(), false, false, false, false, true, "sit"));
			}
			session._wasSitting = sitting;
			if ((target instanceof Monster) && (targetNpcId != session._lastTargetId))
			{
				final int assistId = (inParty && (party != null) && (party.getLeader() != null) && (party.getLeader().getTarget() instanceof Npc ln)) ? ln.getId() : 0;
				session.addEvent(new RecordedEvent(now, RecordedEventType.TARGET_SELECT, x, y, z, zone, hpPct, mpPct, cpPct, targetNpcId, targetType, Math.max(1, addCount), 0, 0, 0, 0, distToTarget, inParty, partyRole, assistId, List.of(), false, false, false, false, sitting, ""));
			}
			session._lastTargetId = targetNpcId;
			session._lastTargetDist = distToTarget;
			session._lastZone = zone;
		}
	}
	
	// =========================================================================
	// Fast O(1) Live Hooks (zero overhead when recording is OFF)
	// =========================================================================
	
	public void onPlayerSkillUse(Player player, int skillId, boolean isBuff, Creature target)
	{
		if (player == null)
		{
			return;
		}
		final RecordingSession session = _activeSessions.get(player.getObjectId());
		if (session == null)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final int targetNpcId = (target instanceof Npc n) ? n.getId() : 0;
		final String targetType = classifyTargetType(target);
		final double dist = (target != null) ? player.calculateDistance2D(target) : -1.0;
		final RecordedEventType evType = isBuff ? RecordedEventType.BUFF_CAST : RecordedEventType.SKILL_USE;
		session.addEvent(new RecordedEvent(now, evType, player.getX(), player.getY(), player.getZ(), resolveZoneTag(player), hpPct(player), mpPct(player), cpPct(player), targetNpcId, targetType, countNearbyAggroMobs(player, 450), skillId, 0, 0, 0, dist, player.isInParty(), player.isInParty() ? "MEMBER" : "SOLO", 0, isBuff ? List.of(skillId) : List.of(), false, false, player.isInvisible(), player.isInvul(), player.isSitting(), ""));
	}
	
	public void onPlayerItemUse(Player player, int itemId, boolean isSoulshot)
	{
		if (player == null)
		{
			return;
		}
		final RecordingSession session = _activeSessions.get(player.getObjectId());
		if (session == null)
		{
			return;
		}
		final RecordedEventType evType = isSoulshot ? RecordedEventType.SOULSHOT_USE : RecordedEventType.ITEM_USE;
		session.addEvent(new RecordedEvent(System.currentTimeMillis(), evType, player.getX(), player.getY(), player.getZ(), resolveZoneTag(player), hpPct(player), mpPct(player), cpPct(player), 0, "NONE", 0, 0, itemId, 1, 0, -1.0, player.isInParty(), player.isInParty() ? "MEMBER" : "SOLO", 0, List.of(), false, false, player.isInvisible(), player.isInvul(), player.isSitting(), ""));
	}
	
	public void onPlayerShopBuy(Player player, int npcId, String shopName, int itemId, long count)
	{
		if (player == null)
		{
			return;
		}
		final RecordingSession session = _activeSessions.get(player.getObjectId());
		if (session == null)
		{
			return;
		}
		session.addEvent(new RecordedEvent(System.currentTimeMillis(), RecordedEventType.SHOP_BUY, player.getX(), player.getY(), player.getZ(), resolveZoneTag(player), hpPct(player), mpPct(player), cpPct(player), 0, "NPC", 0, 0, itemId, count, npcId, -1.0, player.isInParty(), "SOLO", 0, List.of(), false, false, player.isInvisible(), player.isInvul(), false, shopName == null ? "" : shopName));
	}
	
	public void onPlayerWarehouse(Player player, int npcId, String action)
	{
		if (player == null)
		{
			return;
		}
		final RecordingSession session = _activeSessions.get(player.getObjectId());
		if (session == null)
		{
			return;
		}
		session.addEvent(new RecordedEvent(System.currentTimeMillis(), RecordedEventType.WAREHOUSE, player.getX(), player.getY(), player.getZ(), resolveZoneTag(player), hpPct(player), mpPct(player), cpPct(player), 0, "NPC", 0, 0, 0, 1, npcId, -1.0, player.isInParty(), "SOLO", 0, List.of(), false, false, player.isInvisible(), player.isInvul(), false, action == null ? "WH" : action));
	}
	
	public void onPlayerTeleport(Player player, int gkNpcId, int destX, int destY, int destZ, boolean isAdminTeleport)
	{
		if (player == null)
		{
			return;
		}
		final RecordingSession session = _activeSessions.get(player.getObjectId());
		if (session == null)
		{
			return;
		}
		final RecordedEventType evType = isAdminTeleport ? RecordedEventType.ADMIN_TELEPORT : RecordedEventType.TELEPORT;
		session.addEvent(new RecordedEvent(System.currentTimeMillis(), evType, destX, destY, destZ, resolveZoneTag(player), hpPct(player), mpPct(player), cpPct(player), 0, "NONE", 0, 0, 0, 0, gkNpcId, -1.0, player.isInParty(), "SOLO", 0, List.of(), false, isAdminTeleport, player.isInvisible(), player.isInvul(), false, session._lastZone));
	}
	
	public void onPlayerAdminCommand(Player player, String command)
	{
		if (player == null)
		{
			return;
		}
		final RecordingSession session = _activeSessions.get(player.getObjectId());
		if (session == null)
		{
			return;
		}
		session.addEvent(new RecordedEvent(System.currentTimeMillis(), RecordedEventType.GM_COMMAND, player.getX(), player.getY(), player.getZ(), resolveZoneTag(player), hpPct(player), mpPct(player), cpPct(player), 0, "NONE", 0, 0, 0, 0, 0, -1.0, false, "SOLO", 0, List.of(), true, false, player.isInvisible(), player.isInvul(), false, command == null ? "" : command));
	}
	
	// =========================================================================
	// Pure Filtering, Douglas-Peucker Simplification & Profile Compilation
	// =========================================================================
	
	/**
	 * Filters out GM commands, admin teleports, invisible/invulnerable states, and AFK idle periods.
	 */
	public static FilteredStream filterEvents(List<RecordedEvent> rawEvents, long afkTimeoutMs)
	{
		if ((rawEvents == null) || rawEvents.isEmpty())
		{
			return new FilteredStream(List.of(), 0, 0, 0L);
		}
		final long afkLimit = Math.max(5_000L, afkTimeoutMs);
		final List<RecordedEvent> sorted = new ArrayList<>(rawEvents);
		sorted.sort(Comparator.comparingLong(RecordedEvent::tsMs));
		
		final List<RecordedEvent> accepted = new ArrayList<>(sorted.size());
		int gmExcluded = 0;
		int afkExcluded = 0;
		long activeDurationMs = 0L;
		long prevActiveTs = -1L;
		RecordedEvent prevAccepted = null;
		
		for (RecordedEvent ev : sorted)
		{
			if (ev == null)
			{
				continue;
			}
			if (ev.isGmCommand() || ev.isAdminTeleport() || ev.isInvisible() || ev.isInvul()
				|| (ev.type() == RecordedEventType.GM_COMMAND) || (ev.type() == RecordedEventType.ADMIN_TELEPORT))
			{
				gmExcluded++;
				continue;
			}
			if (prevActiveTs > 0L)
			{
				final long gap = ev.tsMs() - prevActiveTs;
				if (gap > afkLimit)
				{
					// Exclude AFK gap and stationary heartbeat MOVE event right after AFK.
					afkExcluded++;
					prevActiveTs = ev.tsMs();
					if ((ev.type() == RecordedEventType.MOVE) && (prevAccepted != null) && (Math.hypot(ev.x() - prevAccepted.x(), ev.y() - prevAccepted.y()) < 25.0))
					{
						continue;
					}
				}
				else
				{
					activeDurationMs += Math.max(0L, gap);
					prevActiveTs = ev.tsMs();
				}
			}
			else
			{
				prevActiveTs = ev.tsMs();
			}
			accepted.add(ev);
			prevAccepted = ev;
		}
		return new FilteredStream(accepted, gmExcluded, afkExcluded, activeDurationMs);
	}
	
	/**
	 * Simplifies a polyline of 2D/3D waypoints using the Ramer-Douglas-Peucker algorithm while
	 * preserving endpoints and zone-boundary transition points.
	 */
	public static List<Waypoint> simplifyDouglasPeucker(List<Waypoint> points, double epsilon)
	{
		if ((points == null) || (points.size() <= 2))
		{
			return points == null ? List.of() : new ArrayList<>(points);
		}
		final double eps = Math.max(1.0, epsilon);
		final boolean[] keep = new boolean[points.size()];
		keep[0] = true;
		keep[points.size() - 1] = true;
		// Preserve zone transitions so zone tags are never lost.
		for (int i = 1; i < (points.size() - 1); i++)
		{
			if (!points.get(i).zoneTag().equals(points.get(i - 1).zoneTag()))
			{
				keep[i] = true;
			}
		}
		dpRecurse(points, 0, points.size() - 1, eps, keep);
		final List<Waypoint> out = new ArrayList<>();
		for (int i = 0; i < points.size(); i++)
		{
			if (keep[i])
			{
				out.add(points.get(i));
			}
		}
		return out;
	}
	
	private static void dpRecurse(List<Waypoint> pts, int start, int end, double eps, boolean[] keep)
	{
		if ((end - start) <= 1)
		{
			return;
		}
		double maxDist = -1.0;
		int maxIdx = -1;
		final Waypoint a = pts.get(start);
		final Waypoint b = pts.get(end);
		for (int i = start + 1; i < end; i++)
		{
			final double d = perpendicularDistance2D(pts.get(i), a, b);
			if (d > maxDist)
			{
				maxDist = d;
				maxIdx = i;
			}
		}
		if ((maxDist > eps) && (maxIdx > start) && (maxIdx < end))
		{
			keep[maxIdx] = true;
			dpRecurse(pts, start, maxIdx, eps, keep);
			dpRecurse(pts, maxIdx, end, eps, keep);
		}
	}
	
	private static double perpendicularDistance2D(Waypoint p, Waypoint a, Waypoint b)
	{
		final double dx = b.x() - a.x();
		final double dy = b.y() - a.y();
		final double lenSq = (dx * dx) + (dy * dy);
		if (lenSq < 1e-6)
		{
			return Math.hypot(p.x() - a.x(), p.y() - a.y());
		}
		final double t = Math.max(0.0, Math.min(1.0, (((p.x() - a.x()) * dx) + ((p.y() - a.y()) * dy)) / lenSq));
		final double projX = a.x() + (t * dx);
		final double projY = a.y() + (t * dy);
		return Math.hypot(p.x() - projX, p.y() - projY);
	}
	
	/** Compiles a raw recorded event stream into an {@link ImitationProfile}. */
	public static ImitationProfile buildProfile(String authorName, String archetype, int levelBand, List<RecordedEvent> rawEvents, double dpEpsilon, long afkTimeoutMs, long nowMs)
	{
		final String arch = (archetype == null || archetype.isBlank()) ? "MELEE" : archetype.trim().toUpperCase(Locale.ROOT);
		final int band = Math.max(1, levelBand);
		final FilteredStream filtered = filterEvents(rawEvents, afkTimeoutMs);
		final List<RecordedEvent> events = filtered.accepted();
		
		final List<Waypoint> rawWaypoints = new ArrayList<>();
		final List<TeleportHop> teleports = new ArrayList<>();
		final Map<String, ShopPurchase> purchaseAgg = new LinkedHashMap<>();
		int warehouseVisits = 0;
		final Set<Integer> targetMobs = new LinkedHashSet<>();
		int pullSamples = 0;
		double pullSum = 0.0;
		final Map<String, Map<Integer, List<Long>>> skillCastTimestamps = new LinkedHashMap<>();
		final Map<String, List<Integer>> skillOrderSeen = new LinkedHashMap<>();
		
		double hpPotSum = 0.0;
		int hpPotCount = 0;
		double mpPotSum = 0.0;
		int mpPotCount = 0;
		double cpPotSum = 0.0;
		int cpPotCount = 0;
		boolean usesSoulshots = false;
		
		double kiteDistSum = 0.0;
		int kiteDistCount = 0;
		int kiteStepBackCount = 0;
		
		double retreatHpSum = 0.0;
		int retreatAddSum = 0;
		int retreatCount = 0;
		String retreatDest = "TOWN";
		
		double sitHpSum = 0.0;
		double sitMpSum = 0.0;
		int sitCount = 0;
		
		final Set<Integer> prePullBuffs = new LinkedHashSet<>();
		String rebuffZone = "";
		
		final Map<String, Integer> zoneCounts = new LinkedHashMap<>();
		int partyEvents = 0;
		int assistMatches = 0;
		int assistChecks = 0;
		String partyRole = "SOLO";
		
		for (RecordedEvent ev : events)
		{
			if (!ev.zoneTag().isBlank() && !"UNKNOWN".equals(ev.zoneTag()))
			{
				zoneCounts.merge(ev.zoneTag(), 1, Integer::sum);
			}
			if (ev.inParty())
			{
				partyEvents++;
				if (!"SOLO".equals(ev.partyRole()))
				{
					partyRole = ev.partyRole();
				}
			}
			switch (ev.type())
			{
				case MOVE -> rawWaypoints.add(new Waypoint(ev.x(), ev.y(), ev.z(), ev.zoneTag(), ev.tsMs()));
				case TELEPORT ->
				{
					teleports.add(new TeleportHop(ev.npcId(), ev.detail().isEmpty() ? "TOWN" : ev.detail(), ev.x(), ev.y(), ev.z(), ev.zoneTag()));
					rawWaypoints.add(new Waypoint(ev.x(), ev.y(), ev.z(), ev.zoneTag(), ev.tsMs()));
				}
				case SHOP_BUY ->
				{
					final String key = ev.npcId() + ":" + ev.itemId();
					final ShopPurchase prev = purchaseAgg.get(key);
					final long qty = Math.max(1L, ev.quantity()) + (prev == null ? 0L : prev.quantity());
					purchaseAgg.put(key, new ShopPurchase(ev.npcId(), ev.detail(), ev.itemId(), qty));
				}
				case WAREHOUSE -> warehouseVisits++;
				case TARGET_SELECT ->
				{
					if (ev.targetNpcId() > 0)
					{
						targetMobs.add(ev.targetNpcId());
					}
					if (ev.addCount() > 0)
					{
						pullSum += ev.addCount();
						pullSamples++;
					}
					if (ev.inParty() && (ev.assistTargetId() > 0))
					{
						assistChecks++;
						if (ev.assistTargetId() == ev.targetNpcId())
						{
							assistMatches++;
						}
					}
				}
				case SKILL_USE ->
				{
					if (ev.skillId() > 0)
					{
						final String tt = ev.targetType();
						skillCastTimestamps.computeIfAbsent(tt, k -> new LinkedHashMap<>()).computeIfAbsent(ev.skillId(), k -> new ArrayList<>()).add(ev.tsMs());
						final List<Integer> order = skillOrderSeen.computeIfAbsent(tt, k -> new ArrayList<>());
						if (!order.contains(ev.skillId()))
						{
							order.add(ev.skillId());
						}
					}
					if (ev.distanceToTarget() > 0.0)
					{
						kiteDistSum += ev.distanceToTarget();
						kiteDistCount++;
					}
				}
				case ITEM_USE ->
				{
					if (isMpPotion(ev.itemId()))
					{
						mpPotSum += ev.mpPct();
						mpPotCount++;
					}
					else if (isCpPotion(ev.itemId()))
					{
						cpPotSum += ev.cpPct();
						cpPotCount++;
					}
					else
					{
						hpPotSum += ev.hpPct();
						hpPotCount++;
					}
				}
				case SOULSHOT_USE -> usesSoulshots = true;
				case KITE_STEP ->
				{
					kiteStepBackCount++;
					if (ev.distanceToTarget() > 0.0)
					{
						kiteDistSum += ev.distanceToTarget();
						kiteDistCount++;
					}
					rawWaypoints.add(new Waypoint(ev.x(), ev.y(), ev.z(), ev.zoneTag(), ev.tsMs()));
				}
				case RETREAT ->
				{
					retreatHpSum += ev.hpPct();
					retreatAddSum += Math.max(1, ev.addCount());
					retreatCount++;
					if (!ev.detail().isEmpty())
					{
						retreatDest = ev.detail();
					}
				}
				case SIT_REST ->
				{
					sitHpSum += ev.hpPct();
					sitMpSum += ev.mpPct();
					sitCount++;
				}
				case BUFF_CAST ->
				{
					if (ev.skillId() > 0)
					{
						prePullBuffs.add(ev.skillId());
					}
					prePullBuffs.addAll(ev.buffIds());
					if (rebuffZone.isEmpty() && !ev.zoneTag().isEmpty())
					{
						rebuffZone = ev.zoneTag();
					}
				}
				case PARTY_ACTION ->
				{
					if (!ev.partyRole().isEmpty())
					{
						partyRole = ev.partyRole();
					}
					if ((ev.assistTargetId() > 0) && (ev.assistTargetId() == ev.targetNpcId()))
					{
						assistChecks++;
						assistMatches++;
					}
				}
				default ->
				{
					// NPC_VISIT etc.
				}
			}
		}
		
		final List<Waypoint> simplified = simplifyDouglasPeucker(rawWaypoints, dpEpsilon);
		final String primaryZone = resolvePrimaryZone(zoneCounts);
		final String profileId = buildProfileId(arch, band, primaryZone);
		
		// Compile skill rotations per target type
		final Map<String, List<SkillTiming>> rotations = new LinkedHashMap<>();
		for (Map.Entry<String, List<Integer>> e : skillOrderSeen.entrySet())
		{
			final String tt = e.getKey();
			final Map<Integer, List<Long>> tsMap = skillCastTimestamps.getOrDefault(tt, Map.of());
			final List<SkillTiming> timings = new ArrayList<>();
			int orderIdx = 0;
			for (Integer sid : e.getValue())
			{
				final List<Long> casts = tsMap.getOrDefault(sid, List.of());
				long avgInterval = 0L;
				if (casts.size() >= 2)
				{
					long sumDiff = 0L;
					for (int i = 1; i < casts.size(); i++)
					{
						sumDiff += Math.max(0L, casts.get(i) - casts.get(i - 1));
					}
					avgInterval = sumDiff / (casts.size() - 1);
				}
				timings.add(new SkillTiming(sid, tt, orderIdx++, avgInterval, casts.size()));
			}
			rotations.put(tt, timings);
		}
		
		final double avgPull = pullSamples > 0 ? (pullSum / pullSamples) : 1.0;
		final double hpPotThresh = hpPotCount > 0 ? (hpPotSum / hpPotCount) : 55.0;
		final double mpPotThresh = mpPotCount > 0 ? (mpPotSum / mpPotCount) : 35.0;
		final double cpPotThresh = cpPotCount > 0 ? (cpPotSum / cpPotCount) : 50.0;
		final double kiteDist = kiteDistCount > 0 ? (kiteDistSum / kiteDistCount) : 0.0;
		final double retreatHp = retreatCount > 0 ? (retreatHpSum / retreatCount) : 24.0;
		final int retreatAdds = retreatCount > 0 ? Math.max(1, (int) Math.round((double) retreatAddSum / retreatCount)) : 3;
		final double sitHp = sitCount > 0 ? (sitHpSum / sitCount) : 45.0;
		final double sitMp = sitCount > 0 ? (sitMpSum / sitCount) : 30.0;
		final boolean followsAssist = (assistChecks > 0) && (((double) assistMatches / assistChecks) >= 0.5);
		
		final String preferredRoute = !teleports.isEmpty() ? "TELEPORT_GK" : (simplified.size() >= 3 ? "VIA_WAYPOINTS" : "DIRECT");
		final String preferredRot = kiteStepBackCount >= 2 ? "KITE_DEFENSIVE" : (avgPull >= 3.0 ? "AOE_FOCUS" : "BURST");
		final String preferredParty = partyEvents > (events.size() / 3) ? "FULL_PARTY" : "SOLO";
		
		return new ImitationProfile(
			profileId,
			1,
			arch,
			band,
			primaryZone,
			authorName == null ? "GM" : authorName,
			nowMs > 0L ? nowMs : System.currentTimeMillis(),
			false,
			simplified,
			teleports,
			new ArrayList<>(purchaseAgg.values()),
			warehouseVisits,
			new ArrayList<>(targetMobs),
			avgPull,
			rotations,
			hpPotThresh,
			mpPotThresh,
			cpPotThresh,
			usesSoulshots,
			kiteDist,
			kiteStepBackCount,
			retreatHp,
			retreatAdds,
			retreatDest,
			sitHp,
			sitMp,
			new ArrayList<>(prePullBuffs),
			rebuffZone.isEmpty() ? primaryZone : rebuffZone,
			partyRole,
			followsAssist,
			primaryZone,
			preferredRoute,
			preferredRot,
			preferredParty);
	}
	
	// =========================================================================
	// Versioning, Apply, Rollback, Discard & Template Lookup
	// =========================================================================
	
	public synchronized ImitationProfile saveNewVersion(ImitationProfile profile)
	{
		final List<ImitationProfile> vs = _profiles.computeIfAbsent(profile.profileId(), k -> new ArrayList<>());
		final int nextVer = vs.isEmpty() ? 1 : (vs.get(vs.size() - 1).version() + 1);
		final ImitationProfile versioned = profile.withVersionAndActive(nextVer, false);
		vs.add(versioned);
		persistAsync(() -> _dao.saveProfile(versioned));
		return versioned;
	}
	
	/** Applies the latest version of {@code profileId} as an active prior &amp; template. */
	public synchronized ImitationProfile applyProfile(String profileId)
	{
		final List<ImitationProfile> vs = _profiles.get(profileId);
		if ((vs == null) || vs.isEmpty())
		{
			return null;
		}
		final ImitationProfile latest = vs.get(vs.size() - 1);
		return activateVersion(profileId, latest.version());
	}
	
	/** Reverts {@code profileId} (or last applied profile if null) to its previous version. */
	public synchronized ImitationProfile rollbackProfile(String profileId)
	{
		final String targetId = (profileId == null || profileId.isBlank()) ? _lastAppliedProfileId : profileId;
		if ((targetId == null) || targetId.isBlank())
		{
			return null;
		}
		final List<ImitationProfile> vs = _profiles.get(targetId);
		if ((vs == null) || (vs.size() < 2))
		{
			return null;
		}
		int activeIdx = -1;
		for (int i = 0; i < vs.size(); i++)
		{
			if (vs.get(i).active())
			{
				activeIdx = i;
				break;
			}
		}
		final int prevIdx = (activeIdx > 0) ? (activeIdx - 1) : (vs.size() - 2);
		return activateVersion(targetId, vs.get(prevIdx).version());
	}
	
	/** Deletes a profile and all its versions, removing any injected priors and templates. */
	public synchronized boolean discardProfile(String profileId)
	{
		final List<ImitationProfile> removed = _profiles.remove(profileId);
		if (removed == null)
		{
			return false;
		}
		PhantomTacticEvolution.getInstance().clearImitationPriorsForProfile(profileId);
		_appliedTemplates.entrySet().removeIf(e -> profileId.equals(e.getValue().profileId()));
		if (profileId.equals(_lastAppliedProfileId))
		{
			_lastAppliedProfileId = null;
		}
		persistAsync(() -> _dao.deleteProfile(profileId));
		return true;
	}
	
	private ImitationProfile activateVersion(String profileId, int version)
	{
		final List<ImitationProfile> vs = _profiles.get(profileId);
		if (vs == null)
		{
			return null;
		}
		ImitationProfile activated = null;
		for (int i = 0; i < vs.size(); i++)
		{
			final ImitationProfile p = vs.get(i);
			final boolean isTarget = p.version() == version;
			final ImitationProfile updated = p.withVersionAndActive(p.version(), isTarget);
			vs.set(i, updated);
			if (isTarget)
			{
				activated = updated;
			}
		}
		if (activated != null)
		{
			PhantomTacticEvolution.getInstance().clearImitationPriorsForProfile(profileId);
			injectProfileIntoEvolution(activated);
			_lastAppliedProfileId = profileId;
			final int vNum = version;
			persistAsync(() -> _dao.setActiveVersion(profileId, vNum));
		}
		return activated;
	}
	
	private void injectProfileIntoEvolution(ImitationProfile p)
	{
		final PhantomTacticEvolution evo = PhantomTacticEvolution.getInstance();
		final double weight = PhantomConfig.IMITATION_PRIOR_WEIGHT;
		final double priorReward = 1.15;
		if (!p.preferredSpotKey().isEmpty())
		{
			evo.setImitationPrior(p.archetype(), p.levelBand(), PhantomTacticEvolution.DecisionDimension.SPOT_CHOICE, p.preferredSpotKey(), priorReward, weight, p.profileId(), p.version());
		}
		if (!p.preferredRouteKey().isEmpty())
		{
			evo.setImitationPrior(p.archetype(), p.levelBand(), PhantomTacticEvolution.DecisionDimension.ROUTE, p.preferredRouteKey(), priorReward, weight, p.profileId(), p.version());
		}
		if (!p.preferredRotationProfile().isEmpty())
		{
			evo.setImitationPrior(p.archetype(), p.levelBand(), PhantomTacticEvolution.DecisionDimension.ROTATION_PROFILE, p.preferredRotationProfile(), priorReward, weight, p.profileId(), p.version());
		}
		final String retreatBucket = nearestRetreatBucket(p.retreatHpPct());
		evo.setImitationPrior(p.archetype(), p.levelBand(), PhantomTacticEvolution.DecisionDimension.RETREAT_THRESHOLD, retreatBucket, priorReward, weight, p.profileId(), p.version());
		final int pullBucket = Math.max(3, Math.min(8, (int) Math.round(Math.max(3.0, p.avgPullCount()))));
		evo.setImitationPrior(p.archetype(), p.levelBand(), PhantomTacticEvolution.DecisionDimension.PULL_SIZE, String.valueOf(pullBucket), priorReward, weight, p.profileId(), p.version());
		if (!p.preferredPartyMode().isEmpty())
		{
			evo.setImitationPrior(p.archetype(), p.levelBand(), PhantomTacticEvolution.DecisionDimension.PARTY_VS_SOLO, p.preferredPartyMode(), priorReward, weight, p.profileId(), p.version());
		}
		_appliedTemplates.put(p.archetype() + "|" + p.levelBand(), p);
	}
	
	/** Returns the active applied {@link ImitationProfile} template for a phantom's (archetype, level), or null. */
	public ImitationProfile getActiveTemplate(String archetype, int level)
	{
		if (!PhantomConfig.IMITATION_LEARNING_ENABLED || (archetype == null))
		{
			return null;
		}
		return _appliedTemplates.get(archetype.toUpperCase(Locale.ROOT) + "|" + PhantomLearningEngine.levelBracket(level));
	}
	
	/** Skill priority bonus for {@link org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine} from an active imitation template. */
	public int getTemplateSkillPriorityBonus(String archetype, int level, int[] referencedSkillIds, String targetType)
	{
		if ((referencedSkillIds == null) || (referencedSkillIds.length == 0))
		{
			return 0;
		}
		final ImitationProfile tpl = getActiveTemplate(archetype, level);
		if (tpl == null)
		{
			return 0;
		}
		final List<Integer> ordered = tpl.orderedSkillIds(targetType);
		if (ordered.isEmpty())
		{
			return 0;
		}
		for (int sid : referencedSkillIds)
		{
			final int idx = ordered.indexOf(sid);
			if (idx >= 0)
			{
				// Earlier skills in the owner's rotation get up to +12 priority, tapering to +4.
				return Math.max(4, 12 - (idx * 2));
			}
		}
		return 0;
	}
	
	public List<ImitationProfile> listLatestProfiles()
	{
		final List<ImitationProfile> out = new ArrayList<>();
		for (List<ImitationProfile> vs : _profiles.values())
		{
			if (!vs.isEmpty())
			{
				ImitationProfile active = null;
				for (ImitationProfile p : vs)
				{
					if (p.active())
					{
						active = p;
						break;
					}
				}
				out.add(active != null ? active : vs.get(vs.size() - 1));
			}
		}
		out.sort(Comparator.comparing(ImitationProfile::profileId));
		return out;
	}
	
	public List<ImitationProfile> getVersions(String profileId)
	{
		final List<ImitationProfile> vs = _profiles.get(profileId);
		return vs == null ? List.of() : new ArrayList<>(vs);
	}
	
	public synchronized void clear(boolean clearDb)
	{
		_activeSessions.clear();
		stopSamplerIfIdle();
		_profiles.clear();
		_appliedTemplates.clear();
		_lastAppliedProfileId = null;
		totalRecordingsCompleted.set(0L);
		if (clearDb)
		{
			persistAsync(_dao::clearAll);
		}
	}
	
	private void persistAsync(Runnable task)
	{
		if (_dao instanceof JdbcImitationProfileDao)
		{
			ThreadPool.execute(task);
		}
		else
		{
			task.run();
		}
	}
	
	// =========================================================================
	// Serialization & Helpers
	// =========================================================================
	
	public static String buildProfileId(String archetype, int levelBand, String zoneKey)
	{
		final String cleanZone = (zoneKey == null || zoneKey.isBlank()) ? "general" : zoneKey.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
		return archetype.toUpperCase(Locale.ROOT) + "_L" + levelBand + "_" + cleanZone;
	}
	
	private static String nearestRetreatBucket(double hpPct)
	{
		if (hpPct <= 21.0)
		{
			return "18";
		}
		if (hpPct <= 27.0)
		{
			return "24";
		}
		if (hpPct <= 33.0)
		{
			return "30";
		}
		return "36";
	}
	
	private static String resolvePrimaryZone(Map<String, Integer> counts)
	{
		String best = "general";
		int max = 0;
		for (Map.Entry<String, Integer> e : counts.entrySet())
		{
			if (e.getValue() > max)
			{
				max = e.getValue();
				best = e.getKey();
			}
		}
		return best;
	}
	
	private static boolean isMpPotion(int itemId)
	{
		return (itemId == 728) || (itemId == 726);
	}
	
	private static boolean isCpPotion(int itemId)
	{
		return (itemId == 5591) || (itemId == 5592);
	}
	
	private static double hpPct(Player p)
	{
		return p.getMaxHp() > 0 ? (p.getCurrentHp() * 100.0) / p.getMaxHp() : 100.0;
	}
	
	private static double mpPct(Player p)
	{
		return p.getMaxMp() > 0 ? (p.getCurrentMp() * 100.0) / p.getMaxMp() : 100.0;
	}
	
	private static double cpPct(Player p)
	{
		return p.getMaxCp() > 0 ? (p.getCurrentCp() * 100.0) / p.getMaxCp() : 100.0;
	}
	
	private static String classifyTargetType(Creature target)
	{
		if (target == null)
		{
			return "NONE";
		}
		if (target instanceof Player)
		{
			return "PVP";
		}
		if (target instanceof Monster m)
		{
			return m.isRaid() ? "RAID" : "NORMAL";
		}
		return "NPC";
	}
	
	private static int countNearbyAggroMobs(Player p, int range)
	{
		int count = 0;
		final var mobs = World.getVisibleObjectsInRange(p, Monster.class, range);
		if (mobs == null)
		{
			return 0;
		}
		for (Monster m : mobs)
		{
			if ((m != null) && !m.isDead() && ((m.getTarget() == p) || (m.getMostHated() == p)))
			{
				count++;
			}
		}
		return count;
	}
	
	private static String resolveZoneTag(Player p)
	{
		if (p == null)
		{
			return "UNKNOWN";
		}
		if (p.isInsideZone(ZoneId.PEACE))
		{
			return "TOWN";
		}
		final PhantomSpots.Zone z = PhantomSpots.nearestZoneByCoords(p.getX(), p.getY());
		return (z != null && z.key() != null && !z.key().isBlank()) ? z.key() : "FIELD";
	}
	
	/** Compact line-based key=value payload serializer for zero-dependency DB persistence. */
	public static String serializePayload(ImitationProfile p)
	{
		final StringBuilder sb = new StringBuilder(1024);
		sb.append("avgPull=").append(String.format(Locale.ROOT, "%.2f", p.avgPullCount())).append('\n');
		sb.append("wh=").append(p.warehouseVisits()).append('\n');
		sb.append("hpPot=").append(String.format(Locale.ROOT, "%.1f", p.hpPotionThresholdPct())).append('\n');
		sb.append("mpPot=").append(String.format(Locale.ROOT, "%.1f", p.mpPotionThresholdPct())).append('\n');
		sb.append("cpPot=").append(String.format(Locale.ROOT, "%.1f", p.cpPotionThresholdPct())).append('\n');
		sb.append("shots=").append(p.usesSoulshots() ? 1 : 0).append('\n');
		sb.append("kiteDist=").append(String.format(Locale.ROOT, "%.1f", p.kitePreferredDist())).append('\n');
		sb.append("kiteSteps=").append(p.kiteStepBackCount()).append('\n');
		sb.append("retreatHp=").append(String.format(Locale.ROOT, "%.1f", p.retreatHpPct())).append('\n');
		sb.append("retreatAdds=").append(p.retreatAddCount()).append('\n');
		sb.append("retreatDest=").append(p.retreatDestination()).append('\n');
		sb.append("sitHp=").append(String.format(Locale.ROOT, "%.1f", p.sitRestHpPct())).append('\n');
		sb.append("sitMp=").append(String.format(Locale.ROOT, "%.1f", p.sitRestMpPct())).append('\n');
		sb.append("rebuffZone=").append(p.rebuffZoneTag()).append('\n');
		sb.append("partyRole=").append(p.partyRole()).append('\n');
		sb.append("assist=").append(p.followsAssist() ? 1 : 0).append('\n');
		sb.append("spot=").append(p.preferredSpotKey()).append('\n');
		sb.append("route=").append(p.preferredRouteKey()).append('\n');
		sb.append("rot=").append(p.preferredRotationProfile()).append('\n');
		sb.append("partyMode=").append(p.preferredPartyMode()).append('\n');
		sb.append("mobs=").append(joinInts(p.targetMobIds())).append('\n');
		sb.append("buffs=").append(joinInts(p.prePullBuffSkillIds())).append('\n');
		for (Waypoint w : p.waypoints())
		{
			sb.append("wp=").append(w.x()).append(',').append(w.y()).append(',').append(w.z()).append(',').append(w.zoneTag()).append(',').append(w.tsMs()).append('\n');
		}
		for (TeleportHop t : p.teleports())
		{
			sb.append("tp=").append(t.gkNpcId()).append(',').append(t.fromZone()).append(',').append(t.destX()).append(',').append(t.destY()).append(',').append(t.destZ()).append(',').append(t.destZone()).append('\n');
		}
		for (ShopPurchase sp : p.purchases())
		{
			sb.append("buy=").append(sp.npcId()).append(',').append(sp.itemId()).append(',').append(sp.quantity()).append(',').append(sp.shopName()).append('\n');
		}
		for (Map.Entry<String, List<SkillTiming>> e : p.skillRotations().entrySet())
		{
			for (SkillTiming st : e.getValue())
			{
				sb.append("sk=").append(e.getKey()).append(',').append(st.skillId()).append(',').append(st.orderIndex()).append(',').append(st.avgIntervalMs()).append(',').append(st.castCount()).append('\n');
			}
		}
		return sb.toString();
	}
	
	public static ImitationProfile deserializePayload(String profileId, int version, String archetype, int levelBand, String zoneKey, String authorName, long recordedAtMs, boolean active, String payload)
	{
		double avgPull = 1.0, hpPot = 55.0, mpPot = 35.0, cpPot = 50.0, kiteDist = 0.0, retreatHp = 24.0, sitHp = 45.0, sitMp = 30.0;
		int wh = 0, kiteSteps = 0, retreatAdds = 3;
		boolean shots = false, assist = false;
		String retreatDest = "TOWN", rebuffZone = zoneKey, partyRole = "SOLO", spot = zoneKey, route = "DIRECT", rot = "BALANCED", partyMode = "SOLO";
		final List<Integer> mobs = new ArrayList<>();
		final List<Integer> buffs = new ArrayList<>();
		final List<Waypoint> wps = new ArrayList<>();
		final List<TeleportHop> tps = new ArrayList<>();
		final List<ShopPurchase> buys = new ArrayList<>();
		final Map<String, List<SkillTiming>> rots = new LinkedHashMap<>();
		if (payload != null)
		{
			for (String line : payload.split("\n"))
			{
				final int eq = line.indexOf('=');
				if (eq <= 0)
				{
					continue;
				}
				final String k = line.substring(0, eq);
				final String v = line.substring(eq + 1);
				switch (k)
				{
					case "avgPull" -> avgPull = parseDouble(v, 1.0);
					case "wh" -> wh = parseInt(v, 0);
					case "hpPot" -> hpPot = parseDouble(v, 55.0);
					case "mpPot" -> mpPot = parseDouble(v, 35.0);
					case "cpPot" -> cpPot = parseDouble(v, 50.0);
					case "shots" -> shots = "1".equals(v);
					case "kiteDist" -> kiteDist = parseDouble(v, 0.0);
					case "kiteSteps" -> kiteSteps = parseInt(v, 0);
					case "retreatHp" -> retreatHp = parseDouble(v, 24.0);
					case "retreatAdds" -> retreatAdds = parseInt(v, 3);
					case "retreatDest" -> retreatDest = v;
					case "sitHp" -> sitHp = parseDouble(v, 45.0);
					case "sitMp" -> sitMp = parseDouble(v, 30.0);
					case "rebuffZone" -> rebuffZone = v;
					case "partyRole" -> partyRole = v;
					case "assist" -> assist = "1".equals(v);
					case "spot" -> spot = v;
					case "route" -> route = v;
					case "rot" -> rot = v;
					case "partyMode" -> partyMode = v;
					case "mobs" -> parseIntsInto(v, mobs);
					case "buffs" -> parseIntsInto(v, buffs);
					case "wp" ->
					{
						final String[] p = v.split(",", 5);
						if (p.length >= 5)
						{
							wps.add(new Waypoint(parseInt(p[0], 0), parseInt(p[1], 0), parseInt(p[2], 0), p[3], parseLong(p[4], 0L)));
						}
					}
					case "tp" ->
					{
						final String[] p = v.split(",", 6);
						if (p.length >= 6)
						{
							tps.add(new TeleportHop(parseInt(p[0], 0), p[1], parseInt(p[2], 0), parseInt(p[3], 0), parseInt(p[4], 0), p[5]));
						}
					}
					case "buy" ->
					{
						final String[] p = v.split(",", 4);
						if (p.length >= 4)
						{
							buys.add(new ShopPurchase(parseInt(p[0], 0), p[3], parseInt(p[1], 0), parseLong(p[2], 1L)));
						}
					}
					case "sk" ->
					{
						final String[] p = v.split(",", 5);
						if (p.length >= 5)
						{
							rots.computeIfAbsent(p[0], key -> new ArrayList<>()).add(new SkillTiming(parseInt(p[1], 0), p[0], parseInt(p[2], 0), parseLong(p[3], 0L), parseInt(p[4], 1)));
						}
					}
					default ->
					{
					}
				}
			}
		}
		return new ImitationProfile(profileId, version, archetype, levelBand, zoneKey, authorName, recordedAtMs, active, wps, tps, buys, wh, mobs, avgPull, rots, hpPot, mpPot, cpPot, shots, kiteDist, kiteSteps, retreatHp, retreatAdds, retreatDest, sitHp, sitMp, buffs, rebuffZone, partyRole, assist, spot, route, rot, partyMode);
	}
	
	private static String joinInts(List<Integer> list)
	{
		if ((list == null) || list.isEmpty())
		{
			return "";
		}
		final StringBuilder sb = new StringBuilder();
		for (Integer v : list)
		{
			if (sb.length() > 0)
			{
				sb.append(',');
			}
			sb.append(v);
		}
		return sb.toString();
	}
	
	private static void parseIntsInto(String raw, List<Integer> out)
	{
		if ((raw == null) || raw.isBlank())
		{
			return;
		}
		for (String tok : raw.split(","))
		{
			final int val = parseInt(tok, -1);
			if (val > 0)
			{
				out.add(val);
			}
		}
	}
	
	private static int parseInt(String s, int def)
	{
		try
		{
			return Integer.parseInt(s.trim());
		}
		catch (Exception e)
		{
			return def;
		}
	}
	
	private static long parseLong(String s, long def)
	{
		try
		{
			return Long.parseLong(s.trim());
		}
		catch (Exception e)
		{
			return def;
		}
	}
	
	private static double parseDouble(String s, double def)
	{
		try
		{
			return Double.parseDouble(s.trim());
		}
		catch (Exception e)
		{
			return def;
		}
	}
	
	public String stats()
	{
		return "imitation[recording=" + _activeSessions.size() + " profiles=" + _profiles.size() + " applied=" + _appliedTemplates.size() + "]";
	}
	
	public static PhantomImitationRecorder getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomImitationRecorder INSTANCE = new PhantomImitationRecorder();
	}
}
