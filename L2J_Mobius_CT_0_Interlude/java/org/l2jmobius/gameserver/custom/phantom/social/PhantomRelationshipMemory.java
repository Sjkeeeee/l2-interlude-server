/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 3: Social & Relationship Memory).
 */
package org.l2jmobius.gameserver.custom.phantom.social;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/**
 * Thread-safe bounded per-(phantomObjectId, targetPlayerObjectId) relationship memory.
 * Tracks sentiment (0.0 hostile .. 0.50 neutral .. 1.0 trusted ally), interaction counters,
 * and a bounded 5-event memory ring buffer. Also provides null-safe live-player gear inspection
 * for natural Russian chat &amp; GrokBrain context.
 */
public final class PhantomRelationshipMemory
{
	public static final double DEFAULT_SENTIMENT = 0.50;
	public static final int MAX_RECENT_EVENTS = 5;
	
	public enum RelationshipTier
	{
		ENEMY,
		COLD,
		NEUTRAL,
		FRIENDLY,
		ALLY;
		
		public static RelationshipTier fromSentiment(double sentiment)
		{
			final double s = clamp(sentiment);
			if (s < 0.25)
			{
				return ENEMY;
			}
			if (s < 0.42)
			{
				return COLD;
			}
			if (s < 0.60)
			{
				return NEUTRAL;
			}
			if (s < 0.80)
			{
				return FRIENDLY;
			}
			return ALLY;
		}
	}
	
	public record MemoryEvent(String tag, long timestampMs)
	{
	}
	
	public static final class RelationshipEntry
	{
		private final int _phantomId;
		private final int _targetId;
		private double _sentiment = DEFAULT_SENTIMENT;
		private int _buffsReceived;
		private int _healsReceived;
		private int _ressesReceived;
		private int _tradesCompleted;
		private int _partiesShared;
		private int _duelsFought;
		private int _ksIncidents;
		private int _pvpAttacksReceived;
		private int _pksReceived;
		private int _chatsExchanged;
		private long _lastUpdatedMs = System.currentTimeMillis();
		private final Deque<MemoryEvent> _recentEvents = new ArrayDeque<>(MAX_RECENT_EVENTS);
		
		RelationshipEntry(int phantomId, int targetId)
		{
			_phantomId = phantomId;
			_targetId = targetId;
		}
		
		public int getPhantomId()
		{
			return _phantomId;
		}
		
		public int getTargetId()
		{
			return _targetId;
		}
		
		public synchronized double getSentiment()
		{
			return _sentiment;
		}
		
		public synchronized RelationshipTier getTier()
		{
			return RelationshipTier.fromSentiment(_sentiment);
		}
		
		public synchronized int getBuffsReceived()
		{
			return _buffsReceived;
		}
		
		public synchronized int getHealsReceived()
		{
			return _healsReceived;
		}
		
		public synchronized int getRessesReceived()
		{
			return _ressesReceived;
		}
		
		public synchronized int getTradesCompleted()
		{
			return _tradesCompleted;
		}
		
		public synchronized int getPartiesShared()
		{
			return _partiesShared;
		}
		
		public synchronized int getDuelsFought()
		{
			return _duelsFought;
		}
		
		public synchronized int getKsIncidents()
		{
			return _ksIncidents;
		}
		
		public synchronized int getPvpAttacksReceived()
		{
			return _pvpAttacksReceived;
		}
		
		public synchronized int getPksReceived()
		{
			return _pksReceived;
		}
		
		public synchronized int getChatsExchanged()
		{
			return _chatsExchanged;
		}
		
		public synchronized long getLastUpdatedMs()
		{
			return _lastUpdatedMs;
		}
		
		public synchronized List<MemoryEvent> getRecentEvents()
		{
			return new ArrayList<>(_recentEvents);
		}
		
		synchronized void adjust(double delta, String eventTag, long now)
		{
			_sentiment = clamp(_sentiment + delta);
			_lastUpdatedMs = now;
			if ((eventTag != null) && !eventTag.isEmpty())
			{
				while (_recentEvents.size() >= MAX_RECENT_EVENTS)
				{
					_recentEvents.pollFirst();
				}
				_recentEvents.addLast(new MemoryEvent(eventTag, now));
			}
		}
		
		synchronized void incBuff(long now)
		{
			_buffsReceived++;
			adjust(+0.08, "buffed_me", now);
		}
		
		synchronized void incHeal(long now)
		{
			_healsReceived++;
			adjust(+0.10, "healed_me", now);
		}
		
		synchronized void incRes(long now)
		{
			_ressesReceived++;
			adjust(+0.15, "ressed_me", now);
		}
		
		synchronized void incParty(long now)
		{
			_partiesShared++;
			adjust(+0.10, "partied_together", now);
		}
		
		synchronized void incTrade(long now)
		{
			_tradesCompleted++;
			adjust(+0.06, "traded", now);
		}
		
		synchronized void incDuel(long now)
		{
			_duelsFought++;
			adjust(+0.04, "dueled", now);
		}
		
		synchronized void incChat(long now)
		{
			_chatsExchanged++;
			adjust(+0.02, "chatted", now);
		}
		
		synchronized void incKs(long now)
		{
			_ksIncidents++;
			adjust(-0.08, "ks_my_mob", now);
		}
		
		synchronized void incPvpAttack(long now)
		{
			_pvpAttacksReceived++;
			adjust(-0.18, "attacked_me", now);
		}
		
		synchronized void incPk(long now)
		{
			_pksReceived++;
			adjust(-0.30, "pked_me", now);
		}
	}
	
	private final Map<Long, RelationshipEntry> _entries = new ConcurrentHashMap<>();
	private volatile int _maxPairs = 16_384;
	private final AtomicLong _eventsRecorded = new AtomicLong();
	private final AtomicLong _evictions = new AtomicLong();
	
	private PhantomRelationshipMemory()
	{
	}
	
	public static double clamp(double value)
	{
		if (Double.isNaN(value))
		{
			return DEFAULT_SENTIMENT;
		}
		return Math.max(0.0, Math.min(1.0, value));
	}
	
	public static long pairKey(int phantomId, int targetId)
	{
		return (((long) phantomId) << 32) | (targetId & 0xFFFFFFFFL);
	}
	
	public void setMaxPairs(int maxPairs)
	{
		_maxPairs = Math.max(16, maxPairs);
	}
	
	public int getMaxPairs()
	{
		final int cfg = PhantomConfig.RELATIONSHIP_MAX_PAIRS;
		return cfg > 0 ? Math.min(_maxPairs, cfg) : _maxPairs;
	}
	
	private RelationshipEntry getOrCreate(int phantomId, int targetId)
	{
		final long key = pairKey(phantomId, targetId);
		final RelationshipEntry existing = _entries.get(key);
		if (existing != null)
		{
			return existing;
		}
		enforceCap();
		return _entries.computeIfAbsent(key, k -> new RelationshipEntry(phantomId, targetId));
	}
	
	private void enforceCap()
	{
		final int cap = getMaxPairs();
		if (_entries.size() < cap)
		{
			return;
		}
		// Evict oldest 10% (at least 1) entries to stay bounded without O(N) on every write.
		final int toRemove = Math.max(1, cap / 10);
		final List<Map.Entry<Long, RelationshipEntry>> snapshot = new ArrayList<>(_entries.entrySet());
		snapshot.sort(Comparator.comparingLong(e -> e.getValue().getLastUpdatedMs()));
		int removed = 0;
		for (Map.Entry<Long, RelationshipEntry> e : snapshot)
		{
			if (removed >= toRemove)
			{
				break;
			}
			if (_entries.remove(e.getKey()) != null)
			{
				removed++;
				_evictions.incrementAndGet();
			}
		}
	}
	
	public RelationshipEntry get(int phantomId, int targetId)
	{
		return _entries.get(pairKey(phantomId, targetId));
	}
	
	public double getSentiment(int phantomId, int targetId)
	{
		final RelationshipEntry e = get(phantomId, targetId);
		return e == null ? DEFAULT_SENTIMENT : e.getSentiment();
	}
	
	public RelationshipTier getTier(int phantomId, int targetId)
	{
		return RelationshipTier.fromSentiment(getSentiment(phantomId, targetId));
	}
	
	public RelationshipEntry recordBuff(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incBuff(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordHeal(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incHeal(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordRes(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incRes(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordParty(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incParty(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordTrade(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incTrade(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordTradeCompleted(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		final long now = System.currentTimeMillis();
		e.incTrade(now);
		e.incTrade(now);
		return e;
	}
	
	public RelationshipEntry recordDuel(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incDuel(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordChat(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incChat(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordKs(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incKs(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordPvpAttack(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incPvpAttack(System.currentTimeMillis());
		return e;
	}
	
	public RelationshipEntry recordPk(int phantomId, int targetId)
	{
		_eventsRecorded.incrementAndGet();
		final RelationshipEntry e = getOrCreate(phantomId, targetId);
		e.incPk(System.currentTimeMillis());
		return e;
	}
	
	/**
	 * Builds a concise human-readable Russian summary of how this phantom feels about the target player.
	 */
	public String describeRelationshipRu(int phantomId, int targetId)
	{
		final RelationshipEntry e = get(phantomId, targetId);
		if (e == null)
		{
			return "";
		}
		final RelationshipTier tier = e.getTier();
		final String tierRu = switch (tier)
		{
			case ENEMY -> "враг";
			case COLD -> "настороженное отношение";
			case NEUTRAL -> "нейтральное отношение";
			case FRIENDLY -> "дружелюбное отношение";
			case ALLY -> "близкий союзник";
		};
		final List<MemoryEvent> events = e.getRecentEvents();
		if (events.isEmpty())
		{
			return tierRu;
		}
		final StringBuilder reasons = new StringBuilder();
		for (int i = Math.max(0, events.size() - 2); i < events.size(); i++)
		{
			if (reasons.length() > 0)
			{
				reasons.append(", ");
			}
			reasons.append(eventTagRu(events.get(i).tag()));
		}
		return tierRu + " (" + reasons + ")";
	}
	
	private static String eventTagRu(String tag)
	{
		return switch (tag)
		{
			case "buffed_me" -> "бафал тебя";
			case "healed_me" -> "хилил тебя";
			case "ressed_me" -> "ресал тебя";
			case "partied_together" -> "бегали в пати";
			case "traded" -> "торговали";
			case "dueled" -> "дуэлились";
			case "ks_my_mob" -> "подрезал твоих мобов";
			case "attacked_me" -> "бил тебя в ПвП";
			case "pked_me" -> "ПКшил тебя";
			default -> "общались";
		};
	}
	
	/**
	 * Null-safe gear and status inspection of a live player for chat / GrokBrain context.
	 * @param target the inspected player
	 * @return concise Russian summary (class, level, weapon + enchant, armor grade, clan, PvP/PK/Karma), or empty string if null
	 */
	public static String inspectPlayerGearSummary(Player target)
	{
		if (target == null)
		{
			return "";
		}
		final StringBuilder sb = new StringBuilder(160);
		final String className = target.getPlayerClass() != null ? target.getPlayerClass().name().toLowerCase(Locale.ROOT).replace('_', ' ') : "unknown";
		sb.append(className).append(" ").append(target.getLevel()).append(" лвл");
		
		final Inventory inv = target.getInventory();
		if (inv != null)
		{
			final Item weapon = inv.getPaperdollItem(Inventory.PAPERDOLL_RHAND);
			if ((weapon != null) && (weapon.getTemplate() != null))
			{
				sb.append(", пуха: ").append(weapon.getTemplate().getName());
				if (weapon.getEnchantLevel() > 0)
				{
					sb.append(" +").append(weapon.getEnchantLevel());
				}
			}
			final Item chest = inv.getPaperdollItem(Inventory.PAPERDOLL_CHEST);
			if ((chest != null) && (chest.getTemplate() != null))
			{
				final CrystalType grade = chest.getTemplate().getCrystalType();
				final String gradeLabel = (grade != null) && (grade != CrystalType.NONE) ? grade.name() + "-грейд " : "";
				sb.append(", броня: ").append(gradeLabel).append(chest.getTemplate().getName());
				if (chest.getEnchantLevel() > 0)
				{
					sb.append(" +").append(chest.getEnchantLevel());
				}
			}
		}
		final Clan clan = target.getClan();
		if ((clan != null) && (clan.getName() != null) && !clan.getName().isEmpty())
		{
			sb.append(", клан ").append(clan.getName());
		}
		if (target.getKarma() > 0)
		{
			sb.append(", ПК (карма ").append(target.getKarma()).append(")");
		}
		else if (target.getPvpFlag() > 0)
		{
			sb.append(", флаганутый");
		}
		if ((target.getPvpKills() > 0) || (target.getPkKills() > 0))
		{
			sb.append(", PvP/PK ").append(target.getPvpKills()).append("/").append(target.getPkKills());
		}
		return sb.toString();
	}
	
	/** Snapshot of all current relationship entries for persistence. */
	public List<RelationshipEntry> snapshotEntries()
	{
		return new ArrayList<>(_entries.values());
	}
	
	/** Restores a persisted relationship entry cleanly. */
	public void restoreEntry(int phantomId, int targetId, double sentiment, int buffs, int heals, int resses, int trades, int parties, int duels, int ks, int pvp, int pks, int chats, long lastUpdatedMs, List<MemoryEvent> events)
	{
		if ((phantomId <= 0) || (targetId <= 0))
		{
			return;
		}
		final long key = pairKey(phantomId, targetId);
		final RelationshipEntry entry = new RelationshipEntry(phantomId, targetId);
		synchronized (entry)
		{
			entry._sentiment = clamp(sentiment);
			entry._buffsReceived = Math.max(0, buffs);
			entry._healsReceived = Math.max(0, heals);
			entry._ressesReceived = Math.max(0, resses);
			entry._tradesCompleted = Math.max(0, trades);
			entry._partiesShared = Math.max(0, parties);
			entry._duelsFought = Math.max(0, duels);
			entry._ksIncidents = Math.max(0, ks);
			entry._pvpAttacksReceived = Math.max(0, pvp);
			entry._pksReceived = Math.max(0, pks);
			entry._chatsExchanged = Math.max(0, chats);
			entry._lastUpdatedMs = lastUpdatedMs > 0 ? lastUpdatedMs : System.currentTimeMillis();
			entry._recentEvents.clear();
			if (events != null)
			{
				final int start = Math.max(0, events.size() - MAX_RECENT_EVENTS);
				for (int i = start; i < events.size(); i++)
				{
					entry._recentEvents.addLast(events.get(i));
				}
			}
		}
		_entries.put(key, entry);
	}
	
	/** Returns up to {@code limit} relationship entries for a phantom, ordered by most recently updated. */
	public List<RelationshipEntry> getRelationshipsForPhantom(int phantomId, int limit)
	{
		final List<RelationshipEntry> out = new ArrayList<>();
		for (RelationshipEntry e : _entries.values())
		{
			if (e.getPhantomId() == phantomId)
			{
				out.add(e);
			}
		}
		out.sort((a, b) -> Long.compare(b.getLastUpdatedMs(), a.getLastUpdatedMs()));
		if ((limit > 0) && (out.size() > limit))
		{
			return out.subList(0, limit);
		}
		return out;
	}
	
	public int pairCount()
	{
		return _entries.size();
	}
	
	public long eventsRecorded()
	{
		return _eventsRecorded.get();
	}
	
	public void removePhantom(int phantomId)
	{
		_entries.keySet().removeIf(k -> (int) (k >>> 32) == phantomId);
	}
	
	public void clear()
	{
		_entries.clear();
		_eventsRecorded.set(0);
		_evictions.set(0);
	}
	
	public String stats()
	{
		return "rel[pairs=" + _entries.size() + " events=" + _eventsRecorded.get() + " evictions=" + _evictions.get() + "]";
	}
	
	public static PhantomRelationshipMemory getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomRelationshipMemory INSTANCE = new PhantomRelationshipMemory();
	}
}
