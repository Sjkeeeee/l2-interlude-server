/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.social;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine.ClanPair;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine.RivalryState;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory.MemoryEvent;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory.RelationshipEntry;

/**
 * Phase 5: Lightweight, zero-dependency, crash-safe atomic JSON persistence for:
 * <ul>
 * <li>{@link PhantomRelationshipMemory} (phantom-to-live-player sentiment, counters, recent 5 events)</li>
 * <li>{@link PhantomPoliticsEngine} (inter-clan rivalry scores and active phantom-vs-phantom wars)</li>
 * </ul>
 * Writes to {@code <file>.tmp} and atomically swaps via {@link StandardCopyOption#ATOMIC_MOVE} /
 * {@link StandardCopyOption#REPLACE_EXISTING}. Gracefully no-ops on missing, empty, or corrupt files
 * without ever emitting WARNING/SEVERE logs on fresh databases.
 */
public final class PhantomMemoryPersistence
{
	private static final Logger LOGGER = Logger.getLogger(PhantomMemoryPersistence.class.getName());
	public static final int SCHEMA_VERSION = 4;
	
	public record LoadResult(int relationshipsLoaded, int rivalriesLoaded, boolean fileFound, boolean valid)
	{
	}
	
	private final AtomicLong _savesCompleted = new AtomicLong();
	private final AtomicLong _lastSaveMs = new AtomicLong();
	private volatile int _lastLoadedRelationships;
	private volatile int _lastLoadedRivalries;
	private volatile int _lastLoadedLearningEntries;
	private volatile int _lastLoadedSchemaVersion;
	
	private PhantomMemoryPersistence()
	{
	}
	
	public Path resolveConfiguredPath()
	{
		final String raw = PhantomConfig.MEMORY_PERSISTENCE_FILE;
		return Path.of((raw == null) || raw.isBlank() ? "data/phantom/state/phantom_memory.json" : raw.trim());
	}
	
	/** Loads persisted memory if enabled in {@link PhantomConfig}. */
	public LoadResult loadIfEnabled()
	{
		if (!PhantomConfig.MEMORY_PERSISTENCE_ENABLED)
		{
			return new LoadResult(0, 0, false, true);
		}
		final LoadResult res = load(resolveConfiguredPath());
		if (res.fileFound() && res.valid())
		{
			LOGGER.info("Phantoms: restored memory snapshot v" + _lastLoadedSchemaVersion + " (relationships=" + res.relationshipsLoaded() + ", rivalries=" + res.rivalriesLoaded() + ", learning=" + _lastLoadedLearningEntries + ").");
		}
		return res;
	}
	
	/** Flushes memory snapshot if enabled in {@link PhantomConfig}. */
	public boolean flushIfEnabled()
	{
		if (!PhantomConfig.MEMORY_PERSISTENCE_ENABLED)
		{
			return false;
		}
		return save(resolveConfiguredPath());
	}
	
	/**
	 * Crash-safe atomic save of current {@link PhantomRelationshipMemory} and {@link PhantomPoliticsEngine} state.
	 */
	public synchronized boolean save(Path target)
	{
		if (target == null)
		{
			return false;
		}
		try
		{
			final Path parent = target.toAbsolutePath().getParent();
			if ((parent != null) && !Files.exists(parent))
			{
				Files.createDirectories(parent);
			}
			final String json = serializeCurrentState();
			final Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
			Files.writeString(tmp, json, StandardCharsets.UTF_8);
			try
			{
				Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			catch (AtomicMoveNotSupportedException e)
			{
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
			}
			_savesCompleted.incrementAndGet();
			_lastSaveMs.set(System.currentTimeMillis());
			return true;
		}
		catch (IOException e)
		{
			LOGGER.info("Phantoms: memory snapshot save skipped (" + e.getMessage() + ")");
			return false;
		}
	}
	
	/**
	 * Loads a JSON snapshot from {@code source} into {@link PhantomRelationshipMemory} and {@link PhantomPoliticsEngine}.
	 * Never throws unhandled exceptions or logs WARNING on missing/empty/corrupt files.
	 */
	public synchronized LoadResult load(Path source)
	{
		if ((source == null) || !Files.exists(source))
		{
			return new LoadResult(0, 0, false, true);
		}
		try
		{
			final String raw = Files.readString(source, StandardCharsets.UTF_8);
			if ((raw == null) || raw.isBlank())
			{
				return new LoadResult(0, 0, true, false);
			}
			final Object parsed = new JsonParser(raw).parseValue();
			if (!(parsed instanceof Map<?, ?> root))
			{
				return new LoadResult(0, 0, true, false);
			}
			int relLoaded = 0;
			final Object relObj = root.get("relationships");
			if (relObj instanceof List<?> relList)
			{
				final PhantomRelationshipMemory mem = PhantomRelationshipMemory.getInstance();
				for (Object item : relList)
				{
					if (!(item instanceof Map<?, ?> m))
					{
						continue;
					}
					final int phantomId = asInt(m.get("phantomId"), 0);
					final int targetId = asInt(m.get("targetId"), 0);
					if ((phantomId <= 0) || (targetId <= 0))
					{
						continue;
					}
					final double sentiment = asDouble(m.get("sentiment"), PhantomRelationshipMemory.DEFAULT_SENTIMENT);
					final int buffs = asInt(m.get("buffs"), 0);
					final int heals = asInt(m.get("heals"), 0);
					final int resses = asInt(m.get("resses"), 0);
					final int trades = asInt(m.get("trades"), 0);
					final int parties = asInt(m.get("parties"), 0);
					final int duels = asInt(m.get("duels"), 0);
					final int ks = asInt(m.get("ks"), 0);
					final int pvp = asInt(m.get("pvp"), 0);
					final int pks = asInt(m.get("pks"), 0);
					final int chats = asInt(m.get("chats"), 0);
					final long lastUpdated = asLong(m.get("lastUpdatedMs"), System.currentTimeMillis());
					final List<MemoryEvent> events = new ArrayList<>();
					if (m.get("events") instanceof List<?> evList)
					{
						for (Object evObj : evList)
						{
							if (evObj instanceof Map<?, ?> em)
							{
								final String tag = asString(em.get("tag"));
								final long ts = asLong(em.get("ts"), lastUpdated);
								if ((tag != null) && !tag.isEmpty())
								{
									events.add(new MemoryEvent(tag, ts));
								}
							}
						}
					}
					mem.restoreEntry(phantomId, targetId, sentiment, buffs, heals, resses, trades, parties, duels, ks, pvp, pks, chats, lastUpdated, events);
					relLoaded++;
				}
			}
			int rivLoaded = 0;
			final Object rivObj = root.get("rivalries");
			if (rivObj instanceof List<?> rivList)
			{
				final PhantomPoliticsEngine pol = PhantomPoliticsEngine.getInstance();
				for (Object item : rivList)
				{
					if (!(item instanceof Map<?, ?> m))
					{
						continue;
					}
					final int lowId = asInt(m.get("lowId"), 0);
					final int highId = asInt(m.get("highId"), 0);
					if ((lowId <= 0) || (highId <= 0) || (lowId == highId))
					{
						continue;
					}
					final int score = asInt(m.get("score"), 0);
					final boolean warActive = asBool(m.get("warActive"), false);
					final long warStartedMs = asLong(m.get("warStartedMs"), 0L);
					final long lastWarEndedMs = asLong(m.get("lastWarEndedMs"), 0L);
					final long lastEventMs = asLong(m.get("lastEventMs"), 0L);
					pol.restoreRivalry(lowId, highId, score, warActive, warStartedMs, lastWarEndedMs, lastEventMs);
					rivLoaded++;
				}
			}
			int learnLoaded = 0;
			final int schemaVer = asInt(root.get("version"), 1);
			final Object learnObj = root.get("learning");
			if (learnObj instanceof Map<?, ?> lm)
			{
				final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
				if (lm.get("counters") instanceof Map<?, ?> cm)
				{
					le.restoreCounters(
						asLong(cm.get("totalEpisodes"), 0L),
						asLong(cm.get("deathsAnalyzed"), 0L),
						asLong(cm.get("skillUpdates"), 0L),
						asLong(cm.get("spotUpdates"), 0L),
						asLong(cm.get("marketUpdates"), 0L),
						asLong(cm.get("navMistakes"), 0L));
				}
				if (lm.get("qTable") instanceof List<?> qList)
				{
					for (Object item : qList)
					{
						if (item instanceof Map<?, ?> qm)
						{
							final String key = asString(qm.get("k"));
							if ((key != null) && !key.isEmpty())
							{
								le.restoreQEntry(key, asDouble(qm.get("q"), 0.0), asLong(qm.get("u"), 0L), asLong(qm.get("ts"), System.currentTimeMillis()));
								learnLoaded++;
							}
						}
					}
				}
				if (lm.get("survival") instanceof List<?> sList)
				{
					for (Object item : sList)
					{
						if (item instanceof Map<?, ?> sm)
						{
							final String arch = asString(sm.get("arch"));
							if ((arch != null) && !arch.isEmpty())
							{
								le.restoreSurvivalProfile(
									arch,
									asDouble(sm.get("heal"), 55.0),
									asDouble(sm.get("defCd"), 42.0),
									asDouble(sm.get("retreat"), 26.0),
									asDouble(sm.get("agg"), 0.0),
									asLong(sm.get("deaths"), 0L),
									asLong(sm.get("wins"), 0L));
								learnLoaded++;
							}
						}
					}
				}
				if (lm.get("spots") instanceof List<?> spList)
				{
					for (Object item : spList)
					{
						if (item instanceof Map<?, ?> spm)
						{
							final String key = asString(spm.get("k"));
							// Old aggregate rewards have no provenance: do not feed synthetic scores back into UCB.
							if ((schemaVer >= 4) && "observed-v4".equals(asString(spm.get("source")))
								&& le.restoreSpotBandit(key, new PhantomLearningEngine.SpotSnapshot(asLong(spm.get("v"), 0L),
									asDouble(spm.get("w"), -1.0), asDouble(spm.get("xp"), -1.0),
									asDouble(spm.get("adena"), Double.NaN), asDouble(spm.get("dr"), -1.0), asLong(spm.get("ts"), 0L),
									Boolean.TRUE.equals(spm.get("measuredAdena")))))
							{
								learnLoaded++;
							}
						}
					}
				}
				if ((schemaVer >= 4) && (lm.get("trains") instanceof List<?> trains))
				{
					for (Object item : trains)
					{
						if ((item instanceof Map<?, ?> t) && le.restoreTrainProfile(asString(t.get("arch")),
							new PhantomLearningEngine.TrainSnapshot(asInt(t.get("size"), -1), asInt(t.get("streak"), -1),
								asLong(t.get("clears"), -1L), asLong(t.get("deaths"), -1L), asLong(t.get("partial"), -1L))))
						{
							learnLoaded++;
						}
					}
				}
				if (lm.get("market") instanceof List<?> mList)
				{
					for (Object item : mList)
					{
						if (item instanceof Map<?, ?> mm)
						{
							final int itemId = asInt(mm.get("id"), 0);
							if (itemId > 0)
							{
								le.restoreMarketMargin(
									itemId,
									asDouble(mm.get("bias"), 0.0),
									asLong(mm.get("quick"), 0L),
									asLong(mm.get("slow"), 0L),
									asLong(mm.get("ts"), System.currentTimeMillis()));
								learnLoaded++;
							}
						}
					}
				}
				if (lm.get("navAvoid") instanceof List<?> nList)
				{
					for (Object item : nList)
					{
						if (item instanceof Map<?, ?> nm)
						{
							le.restoreAvoidanceZone(
								asInt(nm.get("x"), 0),
								asInt(nm.get("y"), 0),
								asInt(nm.get("z"), 0),
								asInt(nm.get("r"), PhantomLearningEngine.DEFAULT_AVOIDANCE_RADIUS),
								asInt(nm.get("c"), 1),
								asLong(nm.get("ts"), System.currentTimeMillis()));
							learnLoaded++;
						}
					}
				}
			}
			// Phase 12: Schema v3 psychology state (backward-compatible: optional in v1/v2 snapshots).
			if (root.get("psychology") instanceof List<?> psychList)
			{
				final long savedAtMs = asLong(root.get("savedAtMs"), System.currentTimeMillis());
				final PhantomPsychologyEngine pe = PhantomPsychologyEngine.getInstance();
				for (Object item : psychList)
				{
					if (!(item instanceof Map<?, ?> pm))
					{
						continue;
					}
					final int pid = asInt(pm.get("id"), 0);
					if (pid <= 0)
					{
						continue;
					}
					final String pname = asString(pm.get("name"));
					PhantomPsychologyEngine.EmotionalState mood = null;
					final String moodStr = asString(pm.get("mood"));
					if (moodStr != null)
					{
						try
						{
							mood = PhantomPsychologyEngine.EmotionalState.valueOf(moodStr);
						}
						catch (IllegalArgumentException ignored)
						{
							mood = null;
						}
					}
					pe.restoreState(
						pid,
						pname,
						asDouble(pm.get("fatigue"), 0.0),
						asDouble(pm.get("focus"), 0.90),
						asDouble(pm.get("confidence"), 0.55),
						mood,
						asInt(pm.get("rDeaths"), 0),
						asInt(pm.get("rTrainSetbacks"), 0),
						asInt(pm.get("rKills"), 0),
						asInt(pm.get("rKs"), 0),
						asInt(pm.get("rDrops"), 0),
						asDouble(pm.get("sessMin"), 0.0),
						asLong(pm.get("ts"), savedAtMs));
				}
			}
			if (root.get("socialHistory") instanceof List<?> social)
			{
				final long now = System.currentTimeMillis();
				for (Object item : social)
				{
					if (item instanceof Map<?, ?> m)
					{
						final var pair = new PhantomSocialMemory.Pair(asInt(m.get("phantom"), 0), asInt(m.get("partner"), 0));
						final var history = new PhantomSocialMemory.History(asInt(m.get("clears"), 0), asInt(m.get("trades"), 0),
							asLong(m.get("clearAt"), 0L), asLong(m.get("tradeAt"), 0L), asLong(m.get("planUntil"), 0L), asLong(m.get("checkInAt"), 0L), asLong(m.get("seenAt"), 0L));
						PhantomSocialMemory.getInstance().restore(new PhantomSocialMemory.Snapshot(pair, history), now);
					}
				}
			}
			if (root.get("peerFarm") instanceof List<?> peerFarm)
			{
				final long now = System.currentTimeMillis();
				for (Object item : peerFarm)
				{
					if (item instanceof Map<?, ?> m && (m.get("spot") instanceof String spot))
					{
						final var context = new PhantomPeerLearning.Context(asInt(m.get("stage"), -1), asInt(m.get("class"), -1), asInt(m.get("level"), 0),
							asLong(m.get("gear"), 0L), asLong(m.get("buffs"), 0L));
						PhantomPeerLearning.getInstance().restore(new PhantomPeerLearning.Snapshot(asInt(m.get("learner"), 0), context, spot,
							asInt(m.get("n"), 0), asDouble(m.get("xp"), 0.0), asDouble(m.get("net"), 0.0), asInt(m.get("deaths"), 0),
							asLong(m.get("visit"), 0L), asLong(m.get("p1"), 0L), asLong(m.get("p2"), 0L), asDouble(m.get("peerXp"), 0.0),
							Boolean.TRUE.equals(m.get("peerDeath")), asLong(m.get("updated"), 0L)), now);
					}
				}
			}
			if (root.get("lifeGoals") instanceof List<?> lifeGoals)
			{
				final long now = System.currentTimeMillis();
				for (Object item : lifeGoals)
				{
					if (item instanceof Map<?, ?> m && (m.get("status") instanceof String state))
					{
						try
						{
							final var goal = new PhantomLifeGoals.Goal(asInt(m.get("item"), 0), asInt(m.get("class"), -1), asInt(m.get("stage"), -1),
								asLong(m.get("ceiling"), 0L), asLong(m.get("reserve"), 0L), asLong(m.get("started"), 0L),
								PhantomLifeGoals.Status.valueOf(state), asLong(m.get("paid"), 0L), asLong(m.get("quotedPrice"), 0L), asLong(m.get("quotedAt"), 0L));
							PhantomLifeGoals.getInstance().restore(new PhantomLifeGoals.Snapshot(asInt(m.get("actor"), 0), goal), now);
						}
						catch (IllegalArgumentException ignored)
						{
							// Discard an unknown goal state, not the rest of the snapshot.
						}
					}
				}
			}
			_lastLoadedRelationships = relLoaded;
			_lastLoadedRivalries = rivLoaded;
			_lastLoadedLearningEntries = learnLoaded;
			_lastLoadedSchemaVersion = schemaVer;
			return new LoadResult(relLoaded, rivLoaded, true, true);
		}
		catch (Exception e)
		{
			// Graceful no-op on corrupt/unreadable snapshot (never WARNING on fresh/corrupt file).
			return new LoadResult(0, 0, true, false);
		}
	}
	
	private static String serializeCurrentState()
	{
		final StringBuilder sb = new StringBuilder(2048);
		sb.append("{\n");
		sb.append("  \"version\": ").append(SCHEMA_VERSION).append(",\n");
		sb.append("  \"savedAtMs\": ").append(System.currentTimeMillis()).append(",\n");
		sb.append("  \"lifeGoals\": [");
		int goalIndex = 0;
		for (var snapshot : PhantomLifeGoals.getInstance().snapshot())
		{
			if (goalIndex++ > 0)
			{
				sb.append(',');
			}
			final var g = snapshot.goal();
			sb.append("{\"actor\":").append(snapshot.actorId()).append(",\"item\":").append(g.itemId())
				.append(",\"class\":").append(g.classId()).append(",\"stage\":").append(g.stage()).append(",\"ceiling\":").append(g.ceiling())
				.append(",\"reserve\":").append(g.supplyReserve()).append(",\"started\":").append(g.startedAt())
				.append(",\"status\":\"").append(g.status().name()).append('"').append(",\"paid\":").append(g.paid())
				.append(",\"quotedPrice\":").append(g.quotedPrice()).append(",\"quotedAt\":").append(g.quotedAt()).append('}');
		}
		sb.append("],\n");
		sb.append("  \"peerFarm\": [");
		int peerIndex = 0;
		for (var sample : PhantomPeerLearning.getInstance().snapshot(System.currentTimeMillis()))
		{
			if (peerIndex++ > 0)
			{
				sb.append(',');
			}
			final var context = sample.context();
			sb.append("{\"learner\":").append(sample.learner()).append(",\"stage\":").append(context.stage())
				.append(",\"class\":").append(context.classId()).append(",\"level\":").append(context.level())
				.append(",\"gear\":").append(context.gear()).append(",\"buffs\":").append(context.buffs())
				.append(",\"spot\":\"").append(escapeJson(sample.spot())).append('"')
				.append(",\"n\":").append(sample.windows()).append(",\"xp\":").append(sample.xp())
				.append(",\"net\":").append(sample.net()).append(",\"deaths\":").append(sample.deaths())
				.append(",\"visit\":").append(sample.lastVisit()).append(",\"p1\":").append(sample.firstPeer())
				.append(",\"p2\":").append(sample.secondPeer()).append(",\"peerXp\":").append(sample.peerXp())
				.append(",\"peerDeath\":").append(sample.peerDeath()).append(",\"updated\":").append(sample.updatedAt()).append('}');
		}
		sb.append("],\n");
		sb.append("  \"socialHistory\": [");
		int socialIndex = 0;
		for (PhantomSocialMemory.Snapshot snapshot : PhantomSocialMemory.getInstance().snapshot(System.currentTimeMillis()))
		{
			if (socialIndex++ > 0)
			{
				sb.append(',');
			}
			final var pair = snapshot.pair();
			final var history = snapshot.history();
			sb.append("{\"phantom\":").append(pair.phantomId()).append(",\"partner\":").append(pair.partnerId())
				.append(",\"clears\":").append(history.clears()).append(",\"trades\":").append(history.trades())
				.append(",\"clearAt\":").append(history.lastClearId()).append(",\"tradeAt\":").append(history.lastTradeAt()).append(",\"planUntil\":").append(history.partyPlanUntil())
				.append(",\"checkInAt\":").append(history.checkInAt()).append(",\"seenAt\":").append(history.lastEventAt()).append('}');
		}
		sb.append("],\n");
		sb.append("  \"relationships\": [\n");
		final List<RelationshipEntry> entries = PhantomRelationshipMemory.getInstance().snapshotEntries();
		for (int i = 0; i < entries.size(); i++)
		{
			final RelationshipEntry e = entries.get(i);
			sb.append("    {");
			sb.append("\"phantomId\":").append(e.getPhantomId());
			sb.append(",\"targetId\":").append(e.getTargetId());
			sb.append(",\"sentiment\":").append(String.format(Locale.ROOT, "%.4f", e.getSentiment()));
			sb.append(",\"buffs\":").append(e.getBuffsReceived());
			sb.append(",\"heals\":").append(e.getHealsReceived());
			sb.append(",\"resses\":").append(e.getRessesReceived());
			sb.append(",\"trades\":").append(e.getTradesCompleted());
			sb.append(",\"parties\":").append(e.getPartiesShared());
			sb.append(",\"duels\":").append(e.getDuelsFought());
			sb.append(",\"ks\":").append(e.getKsIncidents());
			sb.append(",\"pvp\":").append(e.getPvpAttacksReceived());
			sb.append(",\"pks\":").append(e.getPksReceived());
			sb.append(",\"chats\":").append(e.getChatsExchanged());
			sb.append(",\"lastUpdatedMs\":").append(e.getLastUpdatedMs());
			sb.append(",\"events\":[");
			final List<MemoryEvent> events = e.getRecentEvents();
			for (int j = 0; j < events.size(); j++)
			{
				final MemoryEvent ev = events.get(j);
				if (j > 0)
				{
					sb.append(',');
				}
				sb.append("{\"tag\":\"").append(escapeJson(ev.tag())).append("\",\"ts\":").append(ev.timestampMs()).append('}');
			}
			sb.append("]}");
			if ((i + 1) < entries.size())
			{
				sb.append(',');
			}
			sb.append('\n');
		}
		sb.append("  ],\n");
		sb.append("  \"rivalries\": [\n");
		final List<Map.Entry<ClanPair, RivalryState>> rivalries = PhantomPoliticsEngine.getInstance().snapshotRivalries();
		for (int i = 0; i < rivalries.size(); i++)
		{
			final Map.Entry<ClanPair, RivalryState> entry = rivalries.get(i);
			final ClanPair pair = entry.getKey();
			final RivalryState st = entry.getValue();
			sb.append("    {");
			sb.append("\"lowId\":").append(pair.lowId());
			sb.append(",\"highId\":").append(pair.highId());
			sb.append(",\"score\":").append(st.score());
			sb.append(",\"warActive\":").append(st.warActive());
			sb.append(",\"warStartedMs\":").append(st.warStartedMs());
			sb.append(",\"lastWarEndedMs\":").append(st.lastWarEndedMs());
			sb.append(",\"lastEventMs\":").append(st.lastEventMs());
			sb.append('}');
			if ((i + 1) < rivalries.size())
			{
				sb.append(',');
			}
			sb.append('\n');
		}
		sb.append("  ],\n");
		// Phase 8: Schema v2 online self-learning state.
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		sb.append("  \"learning\": {\n");
		sb.append("    \"counters\": {");
		sb.append("\"totalEpisodes\":").append(le.totalEpisodes.get());
		sb.append(",\"deathsAnalyzed\":").append(le.deathsAnalyzed.get());
		sb.append(",\"skillUpdates\":").append(le.skillUpdates.get());
		sb.append(",\"spotUpdates\":").append(le.spotUpdates.get());
		sb.append(",\"marketUpdates\":").append(le.marketUpdates.get());
		sb.append(",\"navMistakes\":").append(le.navMistakesRecorded.get());
		sb.append("},\n");
		
		sb.append("    \"qTable\": [");
		int idx = 0;
		for (Map.Entry<String, PhantomLearningEngine.QEntry> qe : le.snapshotQTable().entrySet())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			final var v = qe.getValue();
			sb.append("{\"k\":\"").append(escapeJson(qe.getKey())).append("\",\"q\":").append(String.format(Locale.ROOT, "%.4f", v.qValue())).append(",\"u\":").append(v.updates()).append(",\"ts\":").append(v.lastUpdatedMs()).append('}');
		}
		sb.append("],\n");
		
		sb.append("    \"survival\": [");
		idx = 0;
		for (Map.Entry<String, PhantomLearningEngine.SurvivalProfile> se : le.snapshotSurvivalProfiles().entrySet())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			final var p = se.getValue();
			sb.append("{\"arch\":\"").append(escapeJson(se.getKey())).append("\",\"heal\":").append(String.format(Locale.ROOT, "%.2f", p.healThresholdPct())).append(",\"defCd\":").append(String.format(Locale.ROOT, "%.2f", p.defensiveCdThresholdPct())).append(",\"retreat\":").append(String.format(Locale.ROOT, "%.2f", p.retreatThresholdPct())).append(",\"agg\":").append(String.format(Locale.ROOT, "%.4f", p.aggressionBias())).append(",\"deaths\":").append(p.deaths()).append(",\"wins\":").append(p.victories()).append('}');
		}
		sb.append("],\n");
		
		sb.append("    \"spots\": [");
		idx = 0;
		for (Map.Entry<String, PhantomLearningEngine.SpotBanditEntry> spe : le.snapshotSpotBandits().entrySet())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			final var sp = spe.getValue().snapshot();
			sb.append("{\"k\":\"").append(escapeJson(spe.getKey())).append("\",\"source\":\"observed-v4\",\"v\":")
				.append(sp.visits()).append(",\"w\":").append(sp.weight()).append(",\"xp\":").append(sp.xp())
				.append(",\"adena\":").append(sp.adena()).append(",\"measuredAdena\":").append(sp.measuredAdena())
				.append(",\"dr\":").append(sp.deathRate()).append(",\"ts\":").append(sp.updated()).append('}');
		}
		sb.append("],\n");
		
		sb.append("    \"trains\": [");
		idx = 0;
		for (var entry : le.snapshotTrainProfiles().entrySet())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			final var t = entry.getValue();
			sb.append("{\"arch\":\"").append(escapeJson(entry.getKey())).append("\",\"size\":").append(t.recommended())
				.append(",\"streak\":").append(t.consecutive()).append(",\"clears\":").append(t.cleared())
				.append(",\"deaths\":").append(t.deaths()).append(",\"partial\":").append(t.partial()).append('}');
		}
		sb.append("],\n");

		sb.append("    \"market\": [");
		idx = 0;
		for (Map.Entry<Integer, PhantomLearningEngine.MarketMarginEntry> me : le.snapshotMarketMargins().entrySet())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			final var mv = me.getValue();
			sb.append("{\"id\":").append(me.getKey()).append(",\"bias\":").append(String.format(Locale.ROOT, "%.4f", mv.marginBias())).append(",\"quick\":").append(mv.quickSales()).append(",\"slow\":").append(mv.slowListings()).append(",\"ts\":").append(mv.lastUpdatedMs()).append('}');
		}
		sb.append("],\n");
		
		sb.append("    \"navAvoid\": [");
		idx = 0;
		for (PhantomLearningEngine.AvoidanceZone z : le.snapshotAvoidanceZones())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			sb.append("{\"x\":").append(z.x()).append(",\"y\":").append(z.y()).append(",\"z\":").append(z.z()).append(",\"r\":").append(z.radius()).append(",\"c\":").append(z.failCount()).append(",\"ts\":").append(z.lastSeenMs()).append('}');
		}
		sb.append("]\n");
		sb.append("  },\n");
		// Phase 12: Schema v3 psychology & emotional state.
		sb.append("  \"psychology\": [");
		idx = 0;
		for (PhantomPsychologyEngine.StateSnapshot ps : PhantomPsychologyEngine.getInstance().snapshotStates())
		{
			if (idx++ > 0)
			{
				sb.append(',');
			}
			sb.append("{\"id\":").append(ps.phantomId());
			sb.append(",\"name\":\"").append(escapeJson(ps.characterName())).append('"');
			sb.append(",\"fatigue\":").append(String.format(Locale.ROOT, "%.4f", ps.fatigue()));
			sb.append(",\"focus\":").append(String.format(Locale.ROOT, "%.4f", ps.focus()));
			sb.append(",\"confidence\":").append(String.format(Locale.ROOT, "%.4f", ps.confidence()));
			sb.append(",\"mood\":\"").append(ps.mood().name()).append('"');
			sb.append(",\"rDeaths\":").append(ps.recentDeaths());
			sb.append(",\"rTrainSetbacks\":").append(ps.recentTrainSetbacks());
			sb.append(",\"rKills\":").append(ps.recentKills());
			sb.append(",\"rKs\":").append(ps.recentKsEvents());
			sb.append(",\"rDrops\":").append(ps.recentBigDrops());
			sb.append(",\"sessMin\":").append(String.format(Locale.ROOT, "%.2f", ps.activeSessionMinutes()));
			sb.append(",\"ts\":").append(ps.lastUpdatedMs());
			sb.append('}');
		}
		sb.append("]\n");
		sb.append("}\n");
		return sb.toString();
	}
	
	private static String escapeJson(String s)
	{
		if (s == null)
		{
			return "";
		}
		final StringBuilder out = new StringBuilder(s.length() + 4);
		for (int i = 0; i < s.length(); i++)
		{
			final char c = s.charAt(i);
			switch (c)
			{
				case '"' -> out.append("\\\"");
				case '\\' -> out.append("\\\\");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				case '\t' -> out.append("\\t");
				default ->
				{
					if (c >= 0x20)
					{
						out.append(c);
					}
				}
			}
		}
		return out.toString();
	}
	
	private static int asInt(Object o, int def)
	{
		return (o instanceof Number n) ? n.intValue() : def;
	}
	
	private static long asLong(Object o, long def)
	{
		return (o instanceof Number n) ? n.longValue() : def;
	}
	
	private static double asDouble(Object o, double def)
	{
		return (o instanceof Number n) ? n.doubleValue() : def;
	}
	
	private static boolean asBool(Object o, boolean def)
	{
		return (o instanceof Boolean b) ? b : def;
	}
	
	private static String asString(Object o)
	{
		return (o instanceof String s) ? s : null;
	}
	
	/** Minimal strict recursive-descent JSON parser (objects, arrays, strings, numbers, booleans, null). */
	private static final class JsonParser
	{
		private final String _src;
		private int _pos;
		
		JsonParser(String src)
		{
			_src = src;
		}
		
		Object parseValue()
		{
			skipWs();
			if (_pos >= _src.length())
			{
				throw new IllegalArgumentException("Unexpected end of JSON");
			}
			final char c = _src.charAt(_pos);
			return switch (c)
			{
				case '{' -> parseObject();
				case '[' -> parseArray();
				case '"' -> parseString();
				case 't' -> parseLiteral("true", Boolean.TRUE);
				case 'f' -> parseLiteral("false", Boolean.FALSE);
				case 'n' -> parseLiteral("null", null);
				default -> parseNumber();
			};
		}
		
		private Map<String, Object> parseObject()
		{
			expect('{');
			final Map<String, Object> map = new LinkedHashMap<>();
			skipWs();
			if (peek('}'))
			{
				_pos++;
				return map;
			}
			while (true)
			{
				skipWs();
				final String key = parseString();
				skipWs();
				expect(':');
				final Object val = parseValue();
				map.put(key, val);
				skipWs();
				if (peek(','))
				{
					_pos++;
				}
				else if (peek('}'))
				{
					_pos++;
					return map;
				}
				else
				{
					throw new IllegalArgumentException("Expected ',' or '}' at " + _pos);
				}
			}
		}
		
		private List<Object> parseArray()
		{
			expect('[');
			final List<Object> list = new ArrayList<>();
			skipWs();
			if (peek(']'))
			{
				_pos++;
				return list;
			}
			while (true)
			{
				list.add(parseValue());
				skipWs();
				if (peek(','))
				{
					_pos++;
				}
				else if (peek(']'))
				{
					_pos++;
					return list;
				}
				else
				{
					throw new IllegalArgumentException("Expected ',' or ']' at " + _pos);
				}
			}
		}
		
		private String parseString()
		{
			expect('"');
			final StringBuilder sb = new StringBuilder();
			while (_pos < _src.length())
			{
				final char c = _src.charAt(_pos++);
				if (c == '"')
				{
					return sb.toString();
				}
				if (c == '\\')
				{
					if (_pos >= _src.length())
					{
						throw new IllegalArgumentException("Unterminated escape");
					}
					final char esc = _src.charAt(_pos++);
					switch (esc)
					{
						case '"', '\\', '/' -> sb.append(esc);
						case 'n' -> sb.append('\n');
						case 'r' -> sb.append('\r');
						case 't' -> sb.append('\t');
						case 'b' -> sb.append('\b');
						case 'f' -> sb.append('\f');
						case 'u' ->
						{
							if ((_pos + 4) > _src.length())
							{
								throw new IllegalArgumentException("Invalid unicode escape");
							}
							sb.append((char) Integer.parseInt(_src.substring(_pos, _pos + 4), 16));
							_pos += 4;
						}
						default -> throw new IllegalArgumentException("Invalid escape: " + esc);
					}
				}
				else
				{
					sb.append(c);
				}
			}
			throw new IllegalArgumentException("Unterminated string");
		}
		
		private Number parseNumber()
		{
			final int start = _pos;
			if ((_pos < _src.length()) && (_src.charAt(_pos) == '-'))
			{
				_pos++;
			}
			boolean isDouble = false;
			while (_pos < _src.length())
			{
				final char c = _src.charAt(_pos);
				if ((c >= '0') && (c <= '9'))
				{
					_pos++;
				}
				else if ((c == '.') || (c == 'e') || (c == 'E') || (c == '+') || (c == '-'))
				{
					isDouble = true;
					_pos++;
				}
				else
				{
					break;
				}
			}
			final String token = _src.substring(start, _pos);
			return isDouble ? Double.parseDouble(token) : Long.parseLong(token);
		}
		
		private Object parseLiteral(String literal, Object value)
		{
			if (!_src.startsWith(literal, _pos))
			{
				throw new IllegalArgumentException("Expected " + literal + " at " + _pos);
			}
			_pos += literal.length();
			return value;
		}
		
		private void skipWs()
		{
			while ((_pos < _src.length()) && Character.isWhitespace(_src.charAt(_pos)))
			{
				_pos++;
			}
		}
		
		private boolean peek(char c)
		{
			return (_pos < _src.length()) && (_src.charAt(_pos) == c);
		}
		
		private void expect(char c)
		{
			if (!peek(c))
			{
				throw new IllegalArgumentException("Expected '" + c + "' at " + _pos);
			}
			_pos++;
		}
	}
	
	public long getSavesCompleted()
	{
		return _savesCompleted.get();
	}
	
	public long getLastSaveMs()
	{
		return _lastSaveMs.get();
	}
	
	public int getLastLoadedRelationships()
	{
		return _lastLoadedRelationships;
	}
	
	public int getLastLoadedRivalries()
	{
		return _lastLoadedRivalries;
	}
	
	public int getLastLoadedLearningEntries()
	{
		return _lastLoadedLearningEntries;
	}
	
	public int getLastLoadedSchemaVersion()
	{
		return _lastLoadedSchemaVersion;
	}
	
	public void clear()
	{
		_savesCompleted.set(0);
		_lastSaveMs.set(0);
		_lastLoadedRelationships = 0;
		_lastLoadedRivalries = 0;
		_lastLoadedLearningEntries = 0;
		_lastLoadedSchemaVersion = 0;
	}
	
	public String stats()
	{
		return "persist[v" + SCHEMA_VERSION + " saves=" + _savesCompleted.get() + " loadedRel=" + _lastLoadedRelationships + " loadedRiv=" + _lastLoadedRivalries + " loadedLearn=" + _lastLoadedLearningEntries + "]";
	}
	
	public static PhantomMemoryPersistence getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomMemoryPersistence INSTANCE = new PhantomMemoryPersistence();
	}
}
