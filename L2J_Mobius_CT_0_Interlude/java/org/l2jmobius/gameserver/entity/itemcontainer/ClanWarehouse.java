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

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.mechanics.events.EventDispatcher;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.clanwh.OnPlayerClanWHItemAdd;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.clanwh.OnPlayerClanWHItemDestroy;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.clanwh.OnPlayerClanWHItemTransfer;

public class ClanWarehouse extends Warehouse
{
	// Acquire before item monitors; the transfer entry point also takes this gate
	// when either endpoint is a clan warehouse, including an existing target stack.
	private static final AtomicLong NEXT_MUTATION_ORDER = new AtomicLong();
	private final long _mutationOrder = NEXT_MUTATION_ORDER.getAndIncrement();
	private final Object _mutationGate = new Object();
	private final Clan _clan;
	private volatile boolean _retired;
	
	public ClanWarehouse(Clan clan)
	{
		_clan = clan;
	}

	/** Serializes a warehouse operation; acquire this before any item monitor. */
	public void runMutation(Runnable operation)
	{
		synchronized (_mutationGate)
		{
			if (!_retired)
			{
				operation.run();
			}
		}
	}

	/** Serializes only authority-state changes; member cleanup must still work after retirement. */
	public <T> T changeAuthority(Supplier<T> action)
	{
		synchronized (_mutationGate)
		{
			return action.get();
		}
	}

	/** The clan is disbanding. Destroy the registered contents before refusing further warehouse mutations. */
	public void retireAndDestroy(Player actor)
	{
		synchronized (_mutationGate)
		{
			if (!_retired)
			{
				super.destroyAllItems(ItemProcessType.DESTROY, actor, null);
				_retired = true;
			}
		}
	}

	/**
	 * Takes endpoint gates before item locks; uses the same order if two different
	 * clan warehouses participate. Re-entrant when the NPC already owns the gate.
	 */
	static <T> T withMutation(ItemContainer source, ItemContainer target, Supplier<T> action)
	{
		final ClanWarehouse a = source instanceof ClanWarehouse clan ? clan : null;
		final ClanWarehouse b = target instanceof ClanWarehouse clan ? clan : null;
		if (a == null)
		{
			if (b == null)
			{
				return action.get();
			}
			synchronized (b._mutationGate)
			{
				return b._retired ? null : action.get();
			}
		}
		if ((b == null) || (a == b))
		{
			synchronized (a._mutationGate)
			{
				return a._retired ? null : action.get();
			}
		}
		final ClanWarehouse first = a._mutationOrder < b._mutationOrder ? a : b;
		final ClanWarehouse second = (first == a) ? b : a;
		synchronized (first._mutationGate)
		{
			synchronized (second._mutationGate)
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
		synchronized (_mutationGate)
		{
			if (!_retired)
			{
				super.deleteMe();
				_retired = true;
			}
		}
	}

	@Override
	public void destroyAllItems(ItemProcessType process, Player actor, Object reference)
	{
		runMutation(() -> super.destroyAllItems(process, actor, reference));
	}

	@Override
	public Item destroyItemByItemId(ItemProcessType process, int itemId, int count, Player actor, Object reference)
	{
		return withMutation(this, null, () -> super.destroyItemByItemId(process, itemId, count, actor, reference));
	}
	
	@Override
	public String getName()
	{
		return "ClanWarehouse";
	}
	
	@Override
	public int getOwnerId()
	{
		return _clan.getId();
	}
	
	@Override
	public Player getOwner()
	{
		return _clan.getLeader().getPlayer();
	}
	
	/**
	 * Rechecks an already open NPC dialog against the currently registered clan/member.
	 * Use inside the warehouse mutation boundary for final NPC authorization.
	 */
	public boolean isCurrentMemberWarehouse(Player actor)
	{
		return !_retired && (actor.getActiveWarehouse() == this) && (actor.getClan() == _clan) && (_clan.getWarehouse() == this) && (ClanTable.getInstance().getClan(_clan.getId()) == _clan) && (_clan.getLevel() >= 1) && _clan.isMember(actor.getObjectId());
	}

	@Override
	public ItemLocation getBaseLocation()
	{
		return ItemLocation.CLANWH;
	}
	
	public String getLocationId()
	{
		return "0";
	}
	
	public int getLocationId(boolean dummy)
	{
		return 0;
	}
	
	public void setLocationId(Player dummy)
	{
	}
	
	@Override
	public boolean validateCapacity(long slots)
	{
		return (slots >= 0) && (slots <= ((long) PlayerConfig.WAREHOUSE_SLOTS_CLAN - _items.size()));
	}
	
	@Override
	public Item addItem(ItemProcessType process, int itemId, int count, Player actor, Object reference)
	{
		return withMutation(this, null, () -> addByTemplate(process, itemId, count, actor, reference));
	}

	private Item addByTemplate(ItemProcessType process, int itemId, int count, Player actor, Object reference)
	{
		final Item item = super.addItem(process, itemId, count, actor, reference);
		
		// Notify to scripts
		if ((item != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_CLAN_WH_ITEM_ADD, item.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerClanWHItemAdd(actor, item, this), item.getTemplate());
		}
		
		return item;
	}
	
	@Override
	public Item addItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		return withMutation(this, null, () -> addInstance(process, item, actor, reference));
	}

	private Item addInstance(ItemProcessType process, Item item, Player actor, Object reference)
	{
		final Item added = super.addItem(process, item, actor, reference);
		// Notify with the destination stack only after the operation is accepted.
		if ((added != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_CLAN_WH_ITEM_ADD, added.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerClanWHItemAdd(actor, added, this), added.getTemplate());
		}
		
		return added;
	}
	
	@Override
	public Item destroyItem(ItemProcessType process, Item item, int count, Player actor, Object reference)
	{
		return withMutation(this, null, () -> destroyInstance(process, item, count, actor, reference));
	}

	private Item destroyInstance(ItemProcessType process, Item item, int count, Player actor, Object reference)
	{
		final Item destroyed = super.destroyItem(process, item, count, actor, reference);
		// Rejected operations must not notify scripts.
		if ((destroyed != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_CLAN_WH_ITEM_DESTROY, item.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerClanWHItemDestroy(actor, item, count, this), item.getTemplate());
		}
		
		return destroyed;
	}
	
	@Override
	public Item transferItem(ItemProcessType process, int objectId, int count, ItemContainer target, Player actor, Object reference)
	{
		return withStorageMutation(this, target, () -> transferAndNotify(process, objectId, count, target, actor, reference));
	}

	private Item transferAndNotify(ItemProcessType process, int objectId, int count, ItemContainer target, Player actor, Object reference)
	{
		final Item item = getItemByObjectId(objectId);
		
		final Item transferred = super.transferItem(process, objectId, count, target, actor, reference);
		// Retain the source item in the event; emit only on accepted movement.
		if ((transferred != null) && (item != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_CLAN_WH_ITEM_TRANSFER, item.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerClanWHItemTransfer(actor, item, count, target), item.getTemplate());
		}
		
		return transferred;
	}
}
