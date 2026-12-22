/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.social;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded, directional memory of witnessed cooperation. No chat or account/network data. */
public final class PhantomSocialMemory
{
	private static final int CAP = 4096;
	private static final long HALF_LIFE_MS = 7L * 24 * 60 * 60 * 1000;
	private static final long RETAIN_MS = 4L * HALF_LIFE_MS;
	private static final long PARTY_PLAN_MS = 15L * 60_000L;
	private static final long CHECK_IN_GRACE_MS = 2L * 60_000L;
	private static final PhantomSocialMemory INSTANCE = new PhantomSocialMemory(CAP);

	public record Pair(int phantomId, int partnerId)
	{
		boolean valid()
		{
			return (phantomId > 0) && (partnerId > 0) && (phantomId != partnerId);
		}
	}

	public record History(int clears, int trades, long lastClearId, long lastTradeAt, long partyPlanUntil, long checkInAt, long lastEventAt)
	{
	}

	public record Snapshot(Pair pair, History history)
	{
	}

	private final int _capacity;
	private final Map<Pair, History> _entries = new LinkedHashMap<>();

	public PhantomSocialMemory(int capacity)
	{
		_capacity = Math.clamp(capacity, 1, CAP);
	}

	public static PhantomSocialMemory getInstance()
	{
		return INSTANCE;
	}

	private void put(Pair pair, History history)
	{
		_entries.remove(pair);
		_entries.put(pair, history);
		while (_entries.size() > _capacity)
		{
			_entries.remove(_entries.keySet().iterator().next());
		}
	}

	private History onRecord(Pair pair, long now)
	{
		final History h = _entries.get(pair);
		return ((h == null) || (now - h.lastEventAt() >= RETAIN_MS)) ? new History(0, 0, 0L, 0L, 0L, 0L, now) : h;
	}

	/** Native party membership records a short plan, not an earned reputation point. */
	public synchronized void recordPartyJoined(Pair pair, long now)
	{
		if (!pair.valid() || (now <= 0))
		{
			return;
		}
		final History h = onRecord(pair, now);
		if (h.partyPlanUntil() <= now)
		{
			put(pair, new History(h.clears(), h.trades(), h.lastClearId(), h.lastTradeAt(), now + PARTY_PLAN_MS, 0L, now));
		}
	}

	public synchronized boolean hasPartyPlan(Pair pair, long now)
	{
		final History h = _entries.get(pair);
		return (h != null) && (h.partyPlanUntil() > now);
	}

	/** Only called for actual participants at both ends of a confirmed clear. */
	public synchronized boolean recordSharedClear(Pair pair, long trainStartedAt, long now)
	{
		if (!pair.valid() || (trainStartedAt <= 0) || (trainStartedAt > now))
		{
			return false;
		}
		final History h = onRecord(pair, now);
		if (trainStartedAt <= h.lastClearId())
		{
			return false;
		}
		final int previousClears = now - h.lastClearId() >= RETAIN_MS ? 0 : h.clears();
		put(pair, new History(Math.min(1000, previousClears + 1), h.trades(), trainStartedAt, h.lastTradeAt(), 0, h.checkInAt(), now));
		return true;
	}

	/** Call only from the post-commit observer for a delivered, nonempty transaction. */
	public synchronized void recordCompletedTrade(Pair pair, long now)
	{
		if (!pair.valid() || (now <= 0))
		{
			return;
		}
		final History h = onRecord(pair, now);
		final int previous = now - h.lastTradeAt() >= RETAIN_MS ? 0 : h.trades();
		put(pair, new History(h.clears(), Math.min(1000, previous + 1), h.lastClearId(), now, h.partyPlanUntil(), h.checkInAt(), now));
	}

	public synchronized int recentCompletedTrades(Pair pair, long now)
	{
		final History h = _entries.get(pair);
		return ((h == null) || (h.lastTradeAt() <= 0) || (now - h.lastTradeAt() >= RETAIN_MS)) ? 0 : h.trades();
	}

	public enum CheckIn
	{
		NONE, EARLY, READY
	}

	/** A later check-in is not a reservation and sends no automatic invitation. */
	public synchronized boolean scheduleCheckIn(Pair pair, int minutes, long now)
	{
		if (!pair.valid() || (minutes < 1) || (minutes > 3) || (now <= 0))
		{
			return false;
		}
		final History h = onRecord(pair, now);
		put(pair, new History(h.clears(), h.trades(), h.lastClearId(), h.lastTradeAt(), h.partyPlanUntil(), now + minutes * 60_000L, now));
		return true;
	}

	public synchronized CheckIn checkInStatus(Pair pair, long now)
	{
		final History h = _entries.get(pair);
		if ((h == null) || (h.checkInAt() <= 0) || (now - h.checkInAt() >= CHECK_IN_GRACE_MS))
		{
			return CheckIn.NONE;
		}
		return (now < h.checkInAt()) ? CheckIn.EARLY : CheckIn.READY;
	}

	public synchronized void clearCheckIn(Pair pair)
	{
		final History h = _entries.get(pair);
		if (h != null)
		{
			put(pair, new History(h.clears(), h.trades(), h.lastClearId(), h.lastTradeAt(), h.partyPlanUntil(), 0, h.lastEventAt()));
		}
	}

	public synchronized double preference(Pair pair, long now)
	{
		final History h = _entries.get(pair);
		if ((h == null) || (h.lastClearId() == 0) || (now - h.lastClearId() >= RETAIN_MS))
		{
			return 0.0;
		}
		return Math.min(1.0, h.clears() / 4.0) * Math.pow(0.5, (double) Math.max(0L, now - h.lastClearId()) / HALF_LIFE_MS);
	}

	public synchronized List<Snapshot> snapshot(long now)
	{
		final List<Snapshot> result = new ArrayList<>();
		for (var e : _entries.entrySet())
		{
			final History h = e.getValue();
			if ((now - h.lastEventAt() < RETAIN_MS) && ((h.clears() > 0) || (h.trades() > 0) || (h.partyPlanUntil() > now) || (checkInStatus(e.getKey(), now) != CheckIn.NONE)))
			{
				result.add(new Snapshot(e.getKey(), h));
			}
		}
		return result;
	}

	public synchronized void restore(Snapshot s, long now)
	{
		final Pair pair = s.pair();
		final History h = s.history();
		if (!pair.valid() || (h.lastEventAt() <= 0) || (h.lastEventAt() > now) || (now - h.lastEventAt() >= RETAIN_MS)
			|| (h.lastClearId() < 0) || (h.lastClearId() > h.lastEventAt()) || (h.lastTradeAt() < 0) || (h.lastTradeAt() > h.lastEventAt()))
		{
			return;
		}
		final long pending = (h.partyPlanUntil() > now) && (h.partyPlanUntil() - now <= PARTY_PLAN_MS) ? h.partyPlanUntil() : 0L;
		final long checkInAt = (h.checkInAt() > 0) && (h.checkInAt() - now <= 3L * 60_000L)
			&& (now - h.checkInAt() < CHECK_IN_GRACE_MS) ? h.checkInAt() : 0L;
		final History old = _entries.get(pair);
		if ((old == null) || (h.lastEventAt() >= old.lastEventAt()))
		{
			put(pair, new History(Math.clamp(h.clears(), 0, 1000), Math.clamp(h.trades(), 0, 1000), h.lastClearId(), h.lastTradeAt(), pending, checkInAt, h.lastEventAt()));
		}
	}
}
