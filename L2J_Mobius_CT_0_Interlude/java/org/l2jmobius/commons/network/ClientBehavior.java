package org.l2jmobius.commons.network;

import java.util.concurrent.TimeUnit;

/** Observations on one attached game connection. The first occurrence of each flag is logged. */
public final class ClientBehavior
{
	public static final int DENSE_ACTIONS = 1;
	public static final int POSITION_MISMATCH = 2;

	private final int _actionLimit;
	private final int _positionLimit;
	private final int _distance;
	private long _actionStart;
	private long _positionStart;
	private int _actions;
	private int _highActionWindows;
	private int _positions;
	private volatile int _flags;

	ClientBehavior(int actions, int positions, int distance)
	{
		_actionLimit = actions;
		_positionLimit = positions;
		_distance = distance;
	}

	public synchronized boolean observeAction(long now)
	{
		if ((_flags & DENSE_ACTIONS) != 0)
		{
			return false;
		}
		final long elapsed = now - _actionStart;
		if ((_actions == 0) || (elapsed >= TimeUnit.SECONDS.toNanos(1)))
		{
			_highActionWindows = (_actions > _actionLimit) && (elapsed < TimeUnit.SECONDS.toNanos(2)) ? _highActionWindows + 1 : 0;
			_actions = 0;
			_actionStart = now;
		}
		if ((++_actions > _actionLimit) && (_highActionWindows > 0))
		{
			_flags |= DENSE_ACTIONS;
			return true;
		}
		return false;
	}

	public synchronized boolean observePosition(long now, long dx, long dy, boolean invalidHeight)
	{
		if (((_flags & POSITION_MISMATCH) != 0) || (!invalidHeight && (Math.abs(dx) <= _distance) && (Math.abs(dy) <= _distance)))
		{
			return false;
		}
		if ((_positions == 0) || (now - _positionStart >= TimeUnit.SECONDS.toNanos(10)))
		{
			_positions = 0;
			_positionStart = now;
		}
		if (++_positions >= _positionLimit)
		{
			_flags |= POSITION_MISMATCH;
			return true;
		}
		return false;
	}

	public int getFlags()
	{
		return _flags;
	}
}
