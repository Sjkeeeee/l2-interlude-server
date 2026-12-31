package org.l2jmobius.gameserver.network;

import java.util.concurrent.TimeUnit;

/** Keeps explicit inventory refreshes from filling the client's write queue. */
final class ItemListRequestGate
{
	private static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
	private long _nextAllowed;

	ItemListRequestGate(long now)
	{
		_nextAllowed = now;
	}

	synchronized boolean tryAcquire(long now)
	{
		if (now - _nextAllowed < 0)
		{
			return false;
		}
		_nextAllowed = now + INTERVAL_NANOS;
		return true;
	}
}
