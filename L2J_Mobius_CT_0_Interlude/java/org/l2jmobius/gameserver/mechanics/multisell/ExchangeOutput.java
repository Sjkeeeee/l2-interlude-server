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
package org.l2jmobius.gameserver.mechanics.multisell;

import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/**
 * Bounded, side-effect-free arithmetic for the result of a prepared MultiSell exchange.
 */
public final class ExchangeOutput
{
	private ExchangeOutput()
	{
	}

	/**
	 * @param itemId credited item template
	 * @param current current stack size
	 * @param added total quantity of all output rows for that stack
	 * @return whether the credited quantity fits without truncation
	 */
	public static boolean canCreditStack(int itemId, int current, long added)
	{
		final long limit = (itemId == Inventory.ADENA_ID) ? Inventory.MAX_ADENA : Integer.MAX_VALUE;
		return (current >= 0) && (added >= 0) && (added <= (limit - current));
	}

	/**
	 * The inventory's weight and load limit are ints. Retain one over-limit sentinel,
	 * so the normal weight check (including diet mode) never receives a wrapped sum.
	 * @param current accumulated weight
	 * @param count checked quantity in the product row
	 * @param unitWeight the product's weight per unit
	 * @return accumulated weight, capped at an unambiguously too heavy value
	 */
	public static long accumulateWeight(long current, int count, int unitWeight)
	{
		final long overweight = (long) Integer.MAX_VALUE + 1;
		if ((current < 0) || (current >= overweight) || (count < 0) || (unitWeight < 0))
		{
			return overweight;
		}

		return Math.min(overweight, current + ((long) count * unitWeight));
	}
}
