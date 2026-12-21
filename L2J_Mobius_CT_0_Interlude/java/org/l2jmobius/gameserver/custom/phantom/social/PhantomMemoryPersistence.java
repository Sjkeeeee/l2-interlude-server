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
	private static final int SCHEMA_VERSION = 1;
	
	public record LoadResult(int relationshipsLoaded, int rivalriesLoaded, boolean fileFound, boolean valid)
	{
	}
	
	private final AtomicLong _savesCompleted = new AtomicLong();
	private final AtomicLong _lastSaveMs = new AtomicLong();
	private volatile int _lastLoadedRelationships;
	private volatile int _lastLoadedRivalries;
	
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
			LOGGER.info("Phantoms: restored memory snapshot (relationships=" + res.relationshipsLoaded() + ", rivalries=" + res.rivalriesLoaded() + ").");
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
			_lastLoadedRelationships = relLoaded;
			_lastLoadedRivalries = rivLoaded;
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
		sb.append("  ]\n");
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
	
	public void clear()
	{
		_savesCompleted.set(0);
		_lastSaveMs.set(0);
		_lastLoadedRelationships = 0;
		_lastLoadedRivalries = 0;
	}
	
	public String stats()
	{
		return "persist[saves=" + _savesCompleted.get() + " loadedRel=" + _lastLoadedRelationships + " loadedRiv=" + _lastLoadedRivalries + "]";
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
