package org.l2jmobius.gameserver.network.holders;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Reverses successful transfers in the opposite order if the rest of the exchange is refused. */
final class TradeRollback
{
	private static final Logger LOGGER = Logger.getLogger(TradeRollback.class.getName());
	private final Deque<BooleanSupplier> _reversals = new ArrayDeque<>();

	void record(BooleanSupplier reverse)
	{
		_reversals.push(reverse);
	}

	boolean restore()
	{
		boolean restored = true;
		while (!_reversals.isEmpty())
		{
			try
			{
				restored &= _reversals.pop().getAsBoolean();
			}
			catch (RuntimeException e)
			{
				restored = false;
				LOGGER.log(Level.SEVERE, "Failed reversing a trade transfer.", e);
			}
		}
		return restored;
	}
}
