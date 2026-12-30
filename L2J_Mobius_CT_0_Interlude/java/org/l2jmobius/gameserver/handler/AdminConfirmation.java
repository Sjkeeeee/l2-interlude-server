package org.l2jmobius.gameserver.handler;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** One expiring confirmation, identified by the requester field of ConfirmDlg. */
public final class AdminConfirmation
{
	public static final int TIMEOUT_MILLIS = 30000;
	private static final int FIRST_ID = -1000000000;
	private static final AtomicInteger IDS = new AtomicInteger(FIRST_ID);
	private Pending _pending;

	public synchronized int request(String command, long now)
	{
		final int id = IDS.getAndUpdate(current -> current == Integer.MIN_VALUE ? FIRST_ID : current - 1);
		_pending = new Pending(id, now, command);
		return id;
	}

	public static boolean isRequestId(int id)
	{
		return id <= FIRST_ID;
	}

	public synchronized String answer(int requestId, int answer, long now)
	{
		if ((_pending == null) || (_pending.id() != requestId) || ((answer != 0) && (answer != 1)))
		{
			return null;
		}
		final Pending answered = _pending;
		_pending = null;
		return (answer == 1) && ((now - answered.createdAt()) < TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MILLIS))
			? answered.command() : null;
	}

	private record Pending(int id, long createdAt, String command)
	{
	}
}
