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
package org.l2jmobius.gameserver.network.clientpackets;

import static org.l2jmobius.gameserver.entity.itemcontainer.Inventory.ADENA_ID;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.ClanWarehouse;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.entity.itemcontainer.PlayerWarehouse;
import org.l2jmobius.gameserver.network.PacketLogger;
import org.l2jmobius.gameserver.network.ClientDialog;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.ActionFailed;
import org.l2jmobius.gameserver.network.serverpackets.EnchantResult;
import org.l2jmobius.gameserver.network.serverpackets.InventoryUpdate;
import org.l2jmobius.gameserver.network.serverpackets.StatusUpdate;

/**
 * SendWareHouseDepositList client packet class.
 */
public class SendWareHouseDepositList extends ClientPacket
{
	private static final int BATCH_LENGTH = 8;
	
	private List<ItemHolder> _items = null;
	
	@Override
	protected void readImpl()
	{
		final int size = readInt();
		if ((size <= 0) || (size > PlayerConfig.MAX_ITEM_IN_PACKET) || ((size * (long) BATCH_LENGTH) != remaining()))
		{
			return;
		}
		
		_items = new ArrayList<>(size);
		final Set<Integer> seen = new HashSet<>();
		for (int i = 0; i < size; i++)
		{
			final int objId = readInt();
			final int count = readInt();
			if ((count > Integer.MAX_VALUE) || (objId < 1) || (count < 1) || !seen.add(objId))
			{
				_items = null;
				return;
			}
			
			_items.add(new ItemHolder(objId, count));
		}
	}
	
	@Override
	protected void runImpl()
	{
		if (_items == null)
		{
			return;
		}
		
		final Player player = getPlayer();
		if (player == null)
		{
			return;
		}
		
		if (!getClient().getFloodProtectors().canPerformTransaction())
		{
			player.sendMessage("You are depositing items too fast.");
			return;
		}
		
		// An active trade is refused before the fee is taken (the later check came after it: fee lost, nothing stored).
		final ItemContainer warehouse = player.getActiveWarehouse();
		if ((warehouse == null) || (player.getActiveTradeList() != null))
		{
			return;
		}

		if (warehouse instanceof ClanWarehouse clanWarehouse)
		{
			clanWarehouse.runMutation(() ->
			{
				if (player.getActiveWarehouse() == warehouse)
				{
					deposit(player, warehouse);
				}
			});
		}
		else if (warehouse instanceof PlayerWarehouse personal)
		{
			personal.runMutation(() ->
			{
				if ((personal.getOwner() == player) && (player.getActiveWarehouse() == personal))
				{
					deposit(player, personal);
				}
			});
		}
		else
		{
			deposit(player, warehouse);
		}
	}

	private void deposit(Player player, ItemContainer warehouse)
	{
		if (player.getActiveTradeList() != null)
		{
			return;
		}
		
		// No warehouse while a private store is open or dead (items of the store list could be moved away).
		if (player.isInStoreMode() || player.isAlikeDead())
		{
			player.sendPacket(ActionFailed.STATIC_PACKET);
			return;
		}
		
		final ClientDialog dialog = player.getClientDialog(ClientDialog.Type.WAREHOUSE_DEPOSIT);
		if ((dialog == null) || !(dialog.source() instanceof Npc manager) || !manager.isWarehouse())
		{
			player.sendPacket(SystemMessageId.YOU_FAILED_AT_SENDING_THE_PACKAGE_BECAUSE_YOU_ARE_TOO_FAR_FROM_THE_WAREHOUSE);
			return;
		}
		
		final boolean isPrivate = warehouse instanceof PlayerWarehouse;
		if (!isPrivate && !player.getAccessLevel().allowTransaction())
		{
			player.sendMessage("Transactions are disabled for your Access Level.");
			return;
		}
		
		if (player.getActiveEnchantItemId() != Player.ID_NONE)
		{
			player.sendPacket(SystemMessageId.YOU_HAVE_CANCELLED_THE_ENCHANTING_PROCESS);
			player.sendPacket(new EnchantResult(0));
			player.setActiveEnchantItemId(Player.ID_NONE);
			return;
		}
		
		// Alt game - Karma punishment.
		if (!PlayerConfig.ALT_GAME_KARMA_PLAYER_CAN_USE_WAREHOUSE && (player.getKarma() > 0))
		{
			return;
		}
		
		// NPC warehouse deposit charges per accepted selection.
		final int feePerItem = 30;
		long currentAdena = player.getAdena();
		long slots = 0;
		final Map<Integer, Long> stackCredits = new HashMap<>();
		final List<ItemHolder> accepted = new ArrayList<>(_items.size());
		for (ItemHolder itemHolder : _items)
		{
			final Item item = player.checkItemManipulation(itemHolder.getId(), itemHolder.getCount(), "deposit");
			if (item == null)
			{
				PacketLogger.warning("Error depositing a warehouse object for char " + player.getName() + " (validity check)");
				return;
			}
			if (!item.isDepositable(isPrivate) || !item.isAvailable(player, true, isPrivate))
			{
				continue; // Not included in the priced deposit plan.
			}
			accepted.add(itemHolder);
			
			// Calculate needed adena and slots.
			if (item.getId() == ADENA_ID)
			{
				currentAdena -= itemHolder.getCount();
			}
			
			if (!item.isStackable())
			{
				slots += itemHolder.getCount();
			}
			else
			{
				stackCredits.merge(item.getId(), (long) itemHolder.getCount(), Long::sum);
			}
		}

		// Check the complete credit to each stack before charging the deposit fee.
		for (Map.Entry<Integer, Long> credit : stackCredits.entrySet())
		{
			final Item destination = warehouse.getItemByItemId(credit.getKey());
			if (ItemContainer.isStackOverflow(credit.getKey(), destination == null ? 0 : destination.getCount(), credit.getValue()))
			{
				player.sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_THE_QUANTITY_THAT_CAN_BE_INPUTTED);
				return;
			}
			if (destination == null)
			{
				slots++;
			}
		}
		
		// Item Max Limit Check.
		if (!warehouse.validateCapacity(slots))
		{
			player.sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_THE_QUANTITY_THAT_CAN_BE_INPUTTED);
			return;
		}
		
		if (accepted.isEmpty())
		{
			return;
		}

		// The clan or its warehouse can change after the NPC opens the dialog.
		if ((warehouse instanceof ClanWarehouse clanWarehouse) && !clanWarehouse.isCurrentMemberWarehouse(player))
		{
			player.sendPacket(SystemMessageId.YOU_DO_NOT_HAVE_THE_RIGHT_TO_USE_THE_CLAN_WAREHOUSE);
			return;
		}

		final long fee = (long) accepted.size() * feePerItem;
		// A fee that fits the player's balance also fits the inventory's int count.
		if ((currentAdena < fee) || !player.reduceAdena(ItemProcessType.FEE, (int) fee, manager, false))
		{
			player.sendPacket(SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA);
			return;
		}
		
		// Proceed to the transfer.
		final InventoryUpdate playerIU = new InventoryUpdate();
		int transferred = 0;
		try
		{
			for (ItemHolder itemHolder : accepted)
			{
				final Item oldItem = player.checkItemManipulation(itemHolder.getId(), itemHolder.getCount(), "deposit");
				if ((oldItem == null) || !oldItem.isDepositable(isPrivate) || !oldItem.isAvailable(player, true, isPrivate))
				{
					continue;
				}

				final Item newItem = player.getInventory().transferItemExact(ItemProcessType.TRANSFER, itemHolder.getId(), itemHolder.getCount(), warehouse, player, manager);
				if (newItem == null)
				{
					PacketLogger.warning("Error depositing a warehouse object for char " + player.getName() + " (newitem == null)");
					continue;
				}
				transferred++;
				if ((oldItem.getCount() > 0) && (oldItem != newItem))
				{
					playerIU.addModifiedItem(oldItem);
				}
				else
				{
					playerIU.addRemovedItem(oldItem);
				}
			}
		}
		finally
		{
			final int refund = unusedFee((int) fee, feePerItem, transferred);
			if (refund > 0)
			{
				player.addAdena(ItemProcessType.REFUND, refund, manager, false);
			}
		}
		
		// Send updated item list to the player.
		player.sendInventoryUpdate(playerIU);
		
		// Update current load status on player.
		final StatusUpdate su = new StatusUpdate(player);
		su.addAttribute(StatusUpdate.CUR_LOAD, player.getCurrentLoad());
		player.sendPacket(su);
	}

	static int unusedFee(int reserved, int feePerItem, int transferred)
	{
		return reserved - (feePerItem * transferred);
	}
}
