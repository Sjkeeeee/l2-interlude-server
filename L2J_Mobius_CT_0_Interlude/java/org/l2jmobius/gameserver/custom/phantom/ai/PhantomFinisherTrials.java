/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded, per-actor A/B state for one matched solo-PvE finishing decision. */
public final class PhantomFinisherTrials
{
	public static final long TTL_MS = 20 * 60_000L;
	private static final int CAP = 512;

	public enum Arm { USUAL, PEER }

	public record Context(int stage, int playerClass, int level, int npcId, int targetHpBand, int distanceBand,
		int hpBand, int mpBand, String loadout)
	{
	}

	public record Result(long millis, double mpCost, double hpLoss)
	{
		boolean valid()
		{
			return (millis > 0) && (millis <= 6_000) && Double.isFinite(mpCost) && (mpCost >= 0)
				&& Double.isFinite(hpLoss) && (hpLoss >= 0);
		}
	}

	private record Key(int actor, Context context)
	{
	}

	private static final class State
	{
		final Map<Integer, Long> sources = new LinkedHashMap<>();
		final Result[] usual = new Result[2];
		final Result[] peer = new Result[2];
		int usualCount;
		int peerCount;
		long expires;
		long retryUntil;
	}

	private final LinkedHashMap<Key, State> states = new LinkedHashMap<>(CAP, 0.75f, true);

	public synchronized void observe(int actor, int source, Context context, long now)
	{
		if ((actor <= 0) || (source <= 0) || (actor == source) || (context == null))
		{
			return;
		}
		final Key key = new Key(actor, context);
		State s = active(key, now);
		if (s == null)
		{
			if (states.size() >= CAP)
			{
				states.pollFirstEntry();
			}
			s = new State();
			s.expires = now + TTL_MS;
			states.put(key, s);
		}
		s.sources.entrySet().removeIf(entry -> entry.getValue() <= now);
		if ((s.sources.size() < 4) || s.sources.containsKey(source))
		{
			s.sources.put(source, now + TTL_MS);
		}
	}

	/** Null means observe only: no experiment is warranted for this actor/context. */
	public synchronized Arm next(int actor, Context context, long now)
	{
		final State s = active(new Key(actor, context), now);
		if (s == null || s.retryUntil > now)
		{
			return null;
		}
		s.sources.entrySet().removeIf(entry -> entry.getValue() <= now);
		if (s.sources.size() < 2)
		{
			return null;
		}
		if ((s.usualCount == 2) && (s.peerCount == 2))
		{
			return better(s) ? Arm.PEER : null;
		}
		return s.usualCount <= s.peerCount ? Arm.USUAL : Arm.PEER;
	}

	public synchronized void finish(int actor, Context context, Arm arm, Result result, long now)
	{
		if (arm == null)
		{
			return;
		}
		final State s = active(new Key(actor, context), now);
		if (s == null || s.retryUntil > now)
		{
			return;
		}
		if (result == null || !result.valid())
		{
			s.usualCount = 0;
			s.peerCount = 0;
			s.retryUntil = now + 5 * 60_000L;
			return;
		}
		if ((arm == Arm.USUAL) && (s.usualCount < 2))
		{
			s.usual[s.usualCount++] = result;
		}
		else if ((arm == Arm.PEER) && (s.peerCount < 2))
		{
			s.peer[s.peerCount++] = result;
		}
	}

	private State active(Key key, long now)
	{
		final State s = states.get(key);
		if ((s != null) && (s.expires <= now))
		{
			states.remove(key);
			return null;
		}
		return s;
	}

	private static boolean better(State s)
	{
		for (int i = 0; i < 2; i++)
		{
			final Result a = s.usual[i];
			final Result b = s.peer[i];
			final boolean faster = (b.millis() <= a.millis() * 0.90) && (b.mpCost() <= a.mpCost());
			final boolean cheaper = (b.mpCost() < a.mpCost()) && (b.mpCost() <= a.mpCost() * 0.80) && (b.millis() <= a.millis() * 1.10);
			if ((b.hpLoss() > a.hpLoss()) || !(faster || cheaper))
			{
				return false;
			}
		}
		return true;
	}
}
