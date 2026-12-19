/*
 * Copyright (c) 2013 L2jMobius
 * 
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * 
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * 
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.l2jmobius.gameserver.entity.itemcontainer;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;

public class PlayerWarehouse extends Warehouse
{
	// private static final Logger LOGGER = Logger.getLogger(PcWarehouse.class.getName());
	
	private static final AtomicLong NEXT_MUTATION_ORDER = new AtomicLong();
	private final long _mutationOrder = NEXT_MUTATION_ORDER.getAndIncrement();
	private final Player _owner;
	// Protected by the same actor monitor as Player.store and Player.autoSave.
	private boolean _retired;

	public void runMutation(Runnable action)
	{
		withMutation(this, null, () ->
		{
			action.run();
			return null;
		});
	}

	static <T> T withMutation(ItemContainer source, ItemContainer target, Supplier<T> action)
	{
		final PlayerWarehouse a = source instanceof PlayerWarehouse house ? house : null;
		final PlayerWarehouse b = target instanceof PlayerWarehouse house ? house : null;
		if (a == null)
		{
			if (b == null)
			{
				return action.get();
			}
			synchronized (b._owner)
			{
				return b._retired ? null : action.get();
			}
		}
		if ((b == null) || (a._owner == b._owner))
		{
			synchronized (a._owner)
			{
				return (a._retired || ((b != null) && b._retired)) ? null : action.get();
			}
		}
		final int aId = a._owner.getObjectId();
		final int bId = b._owner.getObjectId();
		final PlayerWarehouse first = ((aId < bId) || ((aId == bId) && (a._mutationOrder < b._mutationOrder))) ? a : b;
		final PlayerWarehouse second = (first == a) ? b : a;
		synchronized (first._owner)
		{
			synchronized (second._owner)
			{
				return (a._retired || b._retired) ? null : action.get();
			}
		}
	}

	@Override
	public void restore()
	{
		runMutation(super::restore);
	}

	@Override
	public void updateDatabase()
	{
		runMutation(super::updateDatabase);
	}

	@Override
	public void deleteMe()
	{
		synchronized (_owner)
		{
			if (!_retired)
			{
				_retired = true;
				super.deleteMe();
			}
		}
	}

	@Override
	public Item addItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		return withMutation(this, null, () -> super.addItem(process, item, actor, reference));
	}

	@Override
	public Item addItem(ItemProcessType process, int itemId, int count, Player actor, Object reference)
	{
		return withMutation(this, null, () -> super.addItem(process, itemId, count, actor, reference));
	}

	@Override
	public Item destroyItem(ItemProcessType process, Item item, int count, Player actor, Object reference)
	{
		return withMutation(this, null, () -> super.destroyItem(process, item, count, actor, reference));
	}

	@Override
	public void destroyAllItems(ItemProcessType process, Player actor, Object reference)
	{
		runMutation(() -> super.destroyAllItems(process, actor, reference));
	}
	
	public PlayerWarehouse(Player owner)
	{
		_owner = owner;
	}
	
	@Override
	public String getName()
	{
		return "Warehouse";
	}
	
	@Override
	public Player getOwner()
	{
		return _owner;
	}
	
	@Override
	public ItemLocation getBaseLocation()
	{
		return ItemLocation.WAREHOUSE;
	}
	
	@Override
	public boolean validateCapacity(long slots)
	{
		return (slots >= 0) && (slots <= ((long) _owner.getWareHouseLimit() - _items.size()));
	}
}
