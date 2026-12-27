/*
 * This file is part of the L2J Mobius project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayDeque;
import java.util.Deque;

/** FIFO acquisition prices for one stack. Unknown units carry no invented price. */
final class PhantomSupplyStock
{
	private static final int UNKNOWN = -1;
	private static final int MAX_LOTS = 32;
	private static final int MAX_SERIALIZED_LENGTH = 1024;
	private final int _stackId;
	private final Deque<Lot> _lots = new ArrayDeque<>();
	private int _count;
	private int _known;

	record Cost(long adena, int unknownUnits)
	{
	}

	private record Lot(int count, int unitPrice)
	{
	}

	private PhantomSupplyStock(int stackId)
	{
		_stackId = stackId;
	}

	static PhantomSupplyStock restore(String saved, int stackId, int before)
	{
		final PhantomSupplyStock stock = new PhantomSupplyStock(stackId);
		if (!saved.isEmpty() && (saved.length() <= MAX_SERIALIZED_LENGTH))
		{
			stock.read(saved);
		}
		if (stock._count > before)
		{
			// An unobserved loss does not identify which purchase lots are left.
			stock.clear();
		}
		stock.add(before - stock._count, UNKNOWN);
		return stock;
	}

	private void read(String saved)
	{
		try
		{
			final String[] fields = saved.split(":", -1);
			if ((fields.length > (MAX_LOTS + 1)) || (Integer.parseInt(fields[0]) != _stackId))
			{
				return;
			}
			for (int i = 1; i < fields.length; i++)
			{
				final int comma = fields[i].indexOf(',');
				final int count = Integer.parseInt(fields[i], 0, comma, 10);
				final int price = Integer.parseInt(fields[i], comma + 1, fields[i].length(), 10);
				if ((count <= 0) || (count > (Integer.MAX_VALUE - _count)) || (price < UNKNOWN))
				{
					clear();
					return;
				}
				add(count, price);
			}
		}
		catch (IllegalArgumentException | IndexOutOfBoundsException e)
		{
			clear();
		}
	}

	void add(int count, int unitPrice)
	{
		if (count <= 0)
		{
			return;
		}
		_count += count;
		if (unitPrice != UNKNOWN)
		{
			_known += count;
		}
		final Lot tail = _lots.peekLast();
		if ((tail != null) && (tail.unitPrice() == unitPrice))
		{
			_lots.removeLast();
			_lots.addLast(new Lot(tail.count() + count, unitPrice));
			return;
		}
		if (_lots.size() == MAX_LOTS)
		{
			// Bound the history. A merged price must never be reported as measured.
			final Lot first = _lots.removeFirst();
			final Lot second = _lots.removeFirst();
			_known -= (first.unitPrice() == UNKNOWN ? 0 : first.count()) + (second.unitPrice() == UNKNOWN ? 0 : second.count());
			_lots.addFirst(new Lot(first.count() + second.count(), UNKNOWN));
		}
		_lots.addLast(new Lot(count, unitPrice));
	}

	Cost remove(int count)
	{
		long adena = 0;
		int unknown = 0;
		_count -= count;
		while (count > 0)
		{
			final Lot lot = _lots.removeFirst();
			final int used = Math.min(count, lot.count());
			if (lot.unitPrice() == UNKNOWN)
			{
				unknown += used;
			}
			else
			{
				_known -= used;
				adena += (long) used * lot.unitPrice();
			}
			if (used < lot.count())
			{
				_lots.addFirst(new Lot(lot.count() - used, lot.unitPrice()));
			}
			count -= used;
		}
		return new Cost(adena, unknown);
	}

	String snapshot()
	{
		if (_known == 0)
		{
			return "";
		}
		final StringBuilder snapshot = new StringBuilder().append(_stackId);
		for (Lot lot : _lots)
		{
			snapshot.append(':').append(lot.count()).append(',').append(lot.unitPrice());
		}
		return snapshot.toString();
	}

	private void clear()
	{
		_lots.clear();
		_count = 0;
		_known = 0;
	}
}
