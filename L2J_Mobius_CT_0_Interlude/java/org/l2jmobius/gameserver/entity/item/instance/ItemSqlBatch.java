/*
 * This file is part of the L2J Mobius project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.l2jmobius.gameserver.entity.item.instance;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Consumer;

/** Connection lifecycle for a standalone batch on a newly borrowed pool connection. */
final class ItemSqlBatch
{
	@FunctionalInterface
	interface Writes
	{
		void run() throws Exception;
	}

	static final class Failure extends SQLException
	{
		private static final long serialVersionUID = 1L;
		private final boolean _uncertain;
		private final boolean _discarded;
		private final boolean _writesStarted;

		Failure(Exception cause, boolean uncertain, boolean discarded, boolean writesStarted)
		{
			super(uncertain ? "Item batch outcome could not be confirmed." : "Item batch was rolled back.", cause);
			_uncertain = uncertain;
			_discarded = discarded;
			_writesStarted = writesStarted;
		}

		boolean wasDiscarded()
		{
			return _discarded;
		}

		boolean writesStarted()
		{
			return _writesStarted;
		}

		boolean isUncertain()
		{
			return _uncertain;
		}
	}

	private ItemSqlBatch()
	{
	}

	static void write(Connection connection, Writes writes, Consumer<Connection> discard) throws Failure
	{
		boolean begun = false;
		boolean commitAttempted = false;
		try
		{
			if (!connection.getAutoCommit())
			{
				throw new SQLException("Item batch requires a fresh pool connection.");
			}
			connection.setAutoCommit(false);
			begun = true;
			writes.run();
			commitAttempted = true;
			connection.commit();
		}
		catch (Exception problem)
		{
			boolean uncertain = !begun || commitAttempted;
			if (begun)
			{
				try
				{
					connection.rollback();
				}
				catch (Exception rollbackError)
				{
					problem.addSuppressed(rollbackError);
					uncertain = true;
				}
			}
			boolean discarded = false;
			if (uncertain)
			{
				try
				{
					discard.accept(connection);
					discarded = true;
				}
				catch (RuntimeException discardError)
				{
					problem.addSuppressed(discardError);
				}
			}
			throw new Failure(problem, uncertain, discarded, begun);
		}
		// The pool restores connection defaults on close after a confirmed commit or rollback.
	}
}
