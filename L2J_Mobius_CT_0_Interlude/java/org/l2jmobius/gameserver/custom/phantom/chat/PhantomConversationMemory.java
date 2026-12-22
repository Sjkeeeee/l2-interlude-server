/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe bounded rolling dialogue memory storing the last 6 conversation turns
 * per (phantomObjectId, livePlayerObjectId) pair with TTL expiry and max-capacity eviction.
 * Enriches both {@link GrokBrain} prompts and {@link TemplateBrain} replies with current Utility AI goal context.
 */
public final class PhantomConversationMemory
{
	public static final int MAX_TURNS = 6;
	public static final long DEFAULT_TTL_MS = 30L * 60_000L; // 30 minutes
	public static final int DEFAULT_MAX_CONVERSATIONS = 2048;
	
	private static final class Conversation
	{
		final Deque<String> turns = new ArrayDeque<>(MAX_TURNS + 1);
		volatile long lastTouchedMs;
		
		Conversation(long now)
		{
			lastTouchedMs = now;
		}
	}
	
	private final Map<String, Conversation> _conversations = new ConcurrentHashMap<>();
	private final int _maxConversations;
	private final long _ttlMs;
	
	public final AtomicLong turnsRecorded = new AtomicLong();
	public final AtomicLong evictions = new AtomicLong();
	public final AtomicLong templateEnrichments = new AtomicLong();
	
	public PhantomConversationMemory()
	{
		this(DEFAULT_MAX_CONVERSATIONS, DEFAULT_TTL_MS);
	}
	
	public PhantomConversationMemory(int maxConversations, long ttlMs)
	{
		_maxConversations = Math.max(16, maxConversations);
		_ttlMs = Math.max(1_000L, ttlMs);
	}
	
	private static String key(int phantomId, int playerId)
	{
		return phantomId + ":" + playerId;
	}
	
	/** Records a dialogue turn and returns the updated rolling history (max 6 turns). */
	public List<String> recordTurn(int phantomId, int playerId, String speaker, String text, long now)
	{
		if ((text == null) || text.isBlank())
		{
			return getHistory(phantomId, playerId, now);
		}
		final String k = key(phantomId, playerId);
		final String formatted = ((speaker == null) || speaker.isBlank()) ? text.trim() : (speaker.trim() + ": " + text.trim());
		
		if (!_conversations.containsKey(k) && (_conversations.size() >= _maxConversations))
		{
			evictExpiredOrOldest(now);
		}
		
		final Conversation conv = _conversations.computeIfAbsent(k, x -> new Conversation(now));
		synchronized (conv)
		{
			if ((now - conv.lastTouchedMs) > _ttlMs)
			{
				conv.turns.clear();
			}
			conv.lastTouchedMs = now;
			conv.turns.addLast(formatted);
			while (conv.turns.size() > MAX_TURNS)
			{
				conv.turns.removeFirst();
			}
			turnsRecorded.incrementAndGet();
			return new ArrayList<>(conv.turns);
		}
	}
	
	/** Returns the active rolling history for (phantomId, playerId), or empty if expired/absent. */
	public List<String> getHistory(int phantomId, int playerId, long now)
	{
		final String k = key(phantomId, playerId);
		final Conversation conv = _conversations.get(k);
		if (conv == null)
		{
			return List.of();
		}
		synchronized (conv)
		{
			if ((now - conv.lastTouchedMs) > _ttlMs)
			{
				_conversations.remove(k, conv);
				evictions.incrementAndGet();
				return List.of();
			}
			return new ArrayList<>(conv.turns);
		}
	}
	
	/**
	 * Formats a compact Russian cognitive context block combining Utility AI goal,
	 * relationship summary, gear inspection, and rolling dialogue turns.
	 */
	public String buildContextBlockRu(int phantomId, int playerId, String goalSummaryRu, String relationshipRu, String gearRu, long now)
	{
		final StringBuilder sb = new StringBuilder(256);
		if ((goalSummaryRu != null) && !goalSummaryRu.isBlank())
		{
			sb.append("Текущая цель: ").append(goalSummaryRu).append(". ");
		}
		if ((relationshipRu != null) && !relationshipRu.isBlank())
		{
			sb.append("Отношение: ").append(relationshipRu).append(". ");
		}
		if ((gearRu != null) && !gearRu.isBlank())
		{
			sb.append("Экипировка собеседника: ").append(gearRu).append(". ");
		}
		final List<String> hist = getHistory(phantomId, playerId, now);
		if (!hist.isEmpty())
		{
			sb.append("Последние реплики (").append(hist.size()).append("): ").append(String.join(" | ", hist));
		}
		return sb.toString().trim();
	}
	
	/**
	 * Enriches a {@link TemplateBrain} reply with the phantom's current Utility AI goal when relevant
	 * (e.g. "как дела", "где ты", or open-ended small talk when GrokApiKey is empty).
	 */
	public String enrichTemplateReply(String baseReply, String goalSummaryRu, String intentSection)
	{
		if ((baseReply == null) || baseReply.isBlank() || (goalSummaryRu == null) || goalSummaryRu.isBlank())
		{
			return baseReply;
		}
		final boolean relevant = "ru_how_are_you".equals(intentSection)
			|| "ru_where_you".equals(intentSection)
			|| "ru_other".equals(intentSection);
		if (!relevant)
		{
			return baseReply;
		}
		final String lower = baseReply.toLowerCase();
		if (lower.contains("фарм") || lower.contains("торг") || lower.contains("кп") || lower.contains("соск") || lower.contains("отдых"))
		{
			return baseReply;
		}
		templateEnrichments.incrementAndGet();
		return baseReply + " — сейчас " + goalSummaryRu;
	}
	
	public int size()
	{
		return _conversations.size();
	}
	
	public void clear()
	{
		_conversations.clear();
	}
	
	private void evictExpiredOrOldest(long now)
	{
		String oldestKey = null;
		long oldestTime = Long.MAX_VALUE;
		final Iterator<Map.Entry<String, Conversation>> it = _conversations.entrySet().iterator();
		while (it.hasNext())
		{
			final Map.Entry<String, Conversation> e = it.next();
			final long t = e.getValue().lastTouchedMs;
			if ((now - t) > _ttlMs)
			{
				it.remove();
				evictions.incrementAndGet();
				continue;
			}
			if (t < oldestTime)
			{
				oldestTime = t;
				oldestKey = e.getKey();
			}
		}
		if ((_conversations.size() >= _maxConversations) && (oldestKey != null))
		{
			if (_conversations.remove(oldestKey) != null)
			{
				evictions.incrementAndGet();
			}
		}
	}
	
	public String stats()
	{
		return "convMem[active=" + _conversations.size() + " turns=" + turnsRecorded.get() + " enriched=" + templateEnrichments.get() + "]";
	}
	
	public static PhantomConversationMemory getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomConversationMemory INSTANCE = new PhantomConversationMemory();
	}
}
