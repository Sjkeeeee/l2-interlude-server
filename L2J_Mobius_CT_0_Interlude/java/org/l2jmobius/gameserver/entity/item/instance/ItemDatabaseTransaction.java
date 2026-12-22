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
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;

/**
 * Crash-atomicity for operations that change items of two players at once (player trade, private store buy/sell).<br>
 * While a transaction is active on the current thread, {@link Item#updateDatabase(boolean)} only records the item.
 * At the end every recorded item, plus every item of both inventories, is written on one JDBC connection with auto-commit off,
 * so either all item changes of the operation are committed or none of them is.
 */
public final class ItemDatabaseTransaction
{
	private static final Logger LOGGER = Logger.getLogger(ItemDatabaseTransaction.class.getName());
	private static final ThreadLocal<ItemDatabaseTransaction> ACTIVE = new ThreadLocal<>();
	private static final Map<Integer, ReentrantLock> PLAYER_LOCKS = new ConcurrentHashMap<>();
	
	private final Map<Item, Boolean> _items = new IdentityHashMap<>();
	private final List<Runnable> _confirmedObservers = new ArrayList<>();
	
	private ItemDatabaseTransaction()
	{
	}
	
	/**
	 * Runs an operation that touches the inventories of two players with deferred item writes, then commits them together.
	 * Inventories are locked by ascending player object id, so two opposite operations cannot deadlock.
	 * @param first one player
	 * @param second the other player
	 * @param firstInventory inventory of the first player, written at the end even if no item update was requested
	 * @param secondInventory inventory of the second player
	 * @param action the operation
	 */
	public static void run(Player first, Player second, ItemContainer firstInventory, ItemContainer secondInventory, Runnable action)
	{
		if (ACTIVE.get() != null)
		{
			// Already inside a transaction on this thread: join it.
			action.run();
			return;
		}
		
		final int firstId = first.getObjectId();
		final int secondId = second.getObjectId();
		final ReentrantLock lockA = lockFor(Math.min(firstId, secondId));
		final ReentrantLock lockB = (firstId == secondId) ? null : lockFor(Math.max(firstId, secondId));
		lockA.lock();
		if (lockB != null)
		{
			lockB.lock();
		}
		
		final ItemDatabaseTransaction transaction = new ItemDatabaseTransaction();
		ACTIVE.set(transaction);
		boolean completedAction = false;
		boolean confirmed = false;
		try
		{
			action.run();
			completedAction = true;
		}
		finally
		{
			ACTIVE.remove();
			try
			{
				confirmed = transaction.commit(firstInventory, secondInventory);
			}
			finally
			{
				if (lockB != null)
				{
					lockB.unlock();
				}
				lockA.unlock();
			}
			if (completedAction && confirmed)
			{
				for (Runnable observer : transaction._confirmedObservers)
				{
					try
					{
						observer.run();
					}
					catch (RuntimeException e)
					{
						LOGGER.log(Level.WARNING, "Trade observation failed after confirmed commit", e);
					}
				}
			}
		}
	}

	/** Observability only: drops the callback unless the enclosing item write is positively committed. */
	public static boolean afterConfirmedCommit(Runnable observer)
	{
		final ItemDatabaseTransaction transaction = ACTIVE.get();
		if ((transaction == null) || (observer == null))
		{
			return false;
		}
		transaction._confirmedObservers.add(observer);
		return true;
	}
	
	private static ReentrantLock lockFor(int objectId)
	{
		return PLAYER_LOCKS.computeIfAbsent(objectId, _ -> new ReentrantLock());
	}
	
	/**
	 * @param item the item whose database update was requested
	 * @param force the force flag of the update
	 * @return true if a transaction is active and the write was deferred
	 */
	static boolean defer(Item item, boolean force)
	{
		final ItemDatabaseTransaction transaction = ACTIVE.get();
		if (transaction == null)
		{
			return false;
		}
		
		transaction._items.merge(item, force, (oldForce, newForce) -> oldForce || newForce);
		return true;
	}
	
	private boolean commit(ItemContainer firstInventory, ItemContainer secondInventory)
	{
		final List<Item> items = new ArrayList<>(_items.keySet());
		final Map<Item, Boolean> forces = new IdentityHashMap<>(_items);
		for (ItemContainer inventory : new ItemContainer[]
		{
			firstInventory,
			secondInventory
		})
		{
			if (inventory == null)
			{
				continue;
			}
			
			for (Item item : inventory.getItems())
			{
				if (!forces.containsKey(item))
				{
					items.add(item);
				}
				// Items still in an inventory are saved with force, like ItemContainer.updateDatabase().
				forces.put(item, true);
			}
		}
		
		if (items.isEmpty())
		{
			return false;
		}
		
		// Deterministic order of item locks and row writes.
		items.sort((a, b) -> Integer.compare(a.getObjectId(), b.getObjectId()));
		
		int locked = 0;
		boolean confirmed = false;
		try
		{
			for (Item item : items)
			{
				item.lockDatabase();
				locked++;
			}
			
			final Connection con = DatabaseFactory.getConnection();
			if (con == null)
			{
				throw new SQLException("Item batch could not borrow a database connection.");
			}
			boolean discarded = false;
			try
			{
				ItemSqlBatch.write(con, () ->
				{
					for (Item item : items)
					{
						item.writeDatabase(con, Boolean.TRUE.equals(forces.get(item)));
					}
				}, DatabaseFactory::discardConnection);
				for (Item item : items)
				{
					item.markDatabaseCommitted();
				}
				confirmed = true;
			}
			catch (ItemSqlBatch.Failure failure)
			{
				discarded = failure.wasDiscarded();
				if (failure.writesStarted())
				{
					for (Item item : items)
					{
						item.markDatabaseNotStored();
					}
				}
				LOGGER.log(Level.SEVERE, failure.getMessage(), failure);
			}
			finally
			{
				// Eviction disposes the pool entry; do not close the detached proxy again.
				if (!discarded)
				{
					con.close();
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.SEVERE, "ItemDatabaseTransaction: could not save trade items: " + e.getMessage(), e);
		}
		finally
		{
			for (int i = locked - 1; i >= 0; i--)
			{
				items.get(i).unlockDatabase();
			}
		}
		return confirmed;
	}
}
