/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package org.l2jmobius.gameserver.network;

import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;

/** An interaction window issued by the server for a particular source and list. */
public record ClientDialog(Type type, WorldObject source, int listId, boolean applyMerchantTax)
{
	public ClientDialog(Type type, WorldObject source, int listId)
	{
		this(type, source, listId, true);
	}

	public enum Type
	{
		MERCHANT_BUY,
		MERCHANT_SELL,
		WAREHOUSE_DEPOSIT,
		WAREHOUSE_WITHDRAW,
		PRIVATE_BUY,
		PRIVATE_SELL,
		REFINE,
		REFINE_CANCEL,
		FREIGHT_TARGET,
		FREIGHT_SEND,
		RECIPE_SHOP,
		MANOR_SEEDS,
		MANOR_CROPS,
		MANOR_SEED_SETTINGS,
		MANOR_CROP_SETTINGS
	}

	public boolean canUse(Player player)
	{
		if (!player.canUseClientInteraction() || player.isInStoreMode())
		{
			return false;
		}
		if (source == null)
		{
			return true; // A server-issued window without a world object, such as Community Board sell.
		}
		return (source != player) && canReach(player, source);
	}

	public static boolean canReach(Player player, WorldObject source)
	{
		if (source instanceof Npc npc)
		{
			return npc.canInteract(player);
		}
		return (source != null) && source.isSpawned() && (source.getInstanceId() == player.getInstanceId()) && player.isInsideRadius3D(source, Npc.INTERACTION_DISTANCE);
	}
}
