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
package org.l2jmobius.gameserver.network.clientpackets;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.UniqueItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.managers.CastleManorManager;
import org.l2jmobius.gameserver.mechanics.siege.manor.CropProcure;
import org.l2jmobius.gameserver.mechanics.siege.manor.Seed;
import org.l2jmobius.gameserver.network.ClientDialog;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.ActionFailed;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/**
 * @author l3x
 */
public class RequestProcureCropList extends ClientPacket
{
	private static final int BATCH_LENGTH = 16; // length of the one item
	private static final long OVER_MAX_LOAD = (long) Integer.MAX_VALUE + 1;
	
	private List<CropHolder> _items = null;
	
	@Override
	protected void readImpl()
	{
		final int count = readInt();
		if ((count <= 0) || (count > PlayerConfig.MAX_ITEM_IN_PACKET) || ((count * (long) BATCH_LENGTH) != remaining()))
		{
			return;
		}
		
		_items = new ArrayList<>(count);
		for (int i = 0; i < count; i++)
		{
			final int objId = readInt();
			final int itemId = readInt();
			final int manorId = readInt();
			int cnt = readInt();
			if (cnt > Integer.MAX_VALUE)
			{
				cnt = Integer.MAX_VALUE;
			}
			
			if ((objId < 1) || (itemId < 1) || (manorId < 0) || (cnt < 0))
			{
				_items = null;
				return;
			}
			
			_items.add(new CropHolder(objId, itemId, cnt, manorId));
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
		
		final CastleManorManager manor = CastleManorManager.getInstance();
		if (!manor.withCurrentTrade(() -> processTrade(player, manor)))
		{
			player.sendPacket(ActionFailed.STATIC_PACKET);
		}
	}

	private void processTrade(Player player, CastleManorManager manor)
	{
		
		final ClientDialog dialog = player.getClientDialog(ClientDialog.Type.MANOR_CROPS);
		if ((dialog == null) || !(dialog.source() instanceof Merchant manager))
		{
			player.sendPacket(ActionFailed.STATIC_PACKET);
			return;
		}
		
		final int castleId = manager.getCastle().getResidenceId();
		if (manager.getTemplate().getParameters().getInt("manor_id", -1) != castleId)
		{
			player.sendPacket(ActionFailed.STATIC_PACKET);
			return;
		}
		
		long slots = 0;
		long weight = 0;
		final Set<Integer> newStacks = new HashSet<>();
		final List<ProcureEntry> entries = new ArrayList<>(_items.size());
		for (CropHolder i : _items)
		{
			final Item item = player.getInventory().getItemByObjectId(i.getObjectId());
			if ((item == null) || (item.getCount() < i.getCount()) || (item.getId() != i.getId()))
			{
				player.sendPacket(ActionFailed.STATIC_PACKET);
				return;
			}
			
			final CropProcure cp = i.getCropProcure();
			if ((cp == null) || (cp.getPrice() <= 0) || (cp.getAmount() < i.getCount()))
			{
				player.sendPacket(ActionFailed.STATIC_PACKET);
				return;
			}
			
			final Seed seed = manor.getSeedByCrop(cp.getId());
			final int rewardId = (seed == null) ? 0 : seed.getReward(cp.getReward());
			final ItemTemplate template = ItemData.getInstance().getTemplate(rewardId);
			if ((template == null) || (template.getWeight() < 0))
			{
				player.sendPacket(ActionFailed.STATIC_PACKET);
				return;
			}

			final long price = (long) i.getCount() * cp.getPrice();
			final int rewardCount = (template.getReferencePrice() > 0) ? (int) Math.min(Integer.MAX_VALUE, price / template.getReferencePrice()) : 0;
			final int fee = (castleId == i.getManorId()) ? 0 : (int) Math.min(Integer.MAX_VALUE, price / 20);
			entries.add(new ProcureEntry(i, cp, rewardId, rewardCount, fee));
			if (rewardCount < 1)
			{
				continue;
			}

			// Preflight the same output amount that will be granted. Saturate above any player's max load.
			weight = Math.min(OVER_MAX_LOAD, weight + ((long) rewardCount * template.getWeight()));
			if (!template.isStackable())
			{
				slots += rewardCount;
			}
			else if ((player.getInventory().getItemByItemId(rewardId) == null) && newStacks.add(rewardId))
			{
				slots++;
			}
		}
		
		if (!player.getInventory().validateWeight(weight))
		{
			player.sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT);
			return;
		}
		else if (!player.getInventory().validateCapacity(slots))
		{
			player.sendPacket(SystemMessageId.YOUR_INVENTORY_IS_FULL);
			return;
		}
		
		// Used when Config.ALT_MANOR_SAVE_ALL_ACTIONS == true.
		final Map<Integer, List<CropProcure>> updatesByManor = GeneralConfig.ALT_MANOR_SAVE_ALL_ACTIONS ? new TreeMap<>() : null;
		
		// Complete the preflighted exchanges in the same order.
		for (ProcureEntry entry : entries)
		{
			final CropHolder i = entry.crop();
			final int rewardItemCount = entry.rewardCount();
			if (rewardItemCount < 1)
			{
				final SystemMessage sm = new SystemMessage(SystemMessageId.FAILED_IN_TRADING_S2_OF_CROP_S1);
				sm.addItemName(i.getId());
				sm.addInt(i.getCount());
				player.sendPacket(sm);
				continue;
			}
			
			// Fee for selling to other manors.
			final int fee = entry.fee();
			if ((fee != 0) && (player.getAdena() < fee))
			{
				SystemMessage sm = new SystemMessage(SystemMessageId.FAILED_IN_TRADING_S2_OF_CROP_S1);
				sm.addItemName(i.getId());
				sm.addInt(i.getCount());
				player.sendPacket(sm);
				
				sm = new SystemMessage(SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA);
				player.sendPacket(sm);
				continue;
			}
			
			final CropProcure cp = entry.procure();
			// Order: fee, then the crop, then the procure amount. The amount was decreased first, so a failed fee or crop
			// destroy used up the castle purchase limit for nothing. Each later failure gives back what was already taken.
			if ((fee > 0) && !player.reduceAdena(ItemProcessType.FEE, fee, manager, true))
			{
				continue;
			}
			
			if (!player.destroyItem(ItemProcessType.FEE, i.getObjectId(), i.getCount(), manager, true))
			{
				if (fee > 0)
				{
					player.addAdena(ItemProcessType.REFUND, fee, manager, false);
				}
				continue;
			}
			
			if (!cp.decreaseAmount(i.getCount()))
			{
				// Another player filled the purchase limit in the meantime: the crop and the fee are given back.
				player.addItem(ItemProcessType.REFUND, i.getId(), i.getCount(), manager, true);
				if (fee > 0)
				{
					player.addAdena(ItemProcessType.REFUND, fee, manager, false);
				}
				continue;
			}
			
			player.addItem(ItemProcessType.REWARD, entry.rewardId(), rewardItemCount, manager, true);
			if (updatesByManor != null)
			{
				updatesByManor.computeIfAbsent(i.getManorId(), id -> new ArrayList<>()).add(cp);
			}
		}
		
		if ((updatesByManor != null) && !updatesByManor.isEmpty())
		{
			manor.updateCurrentProcure(updatesByManor);
		}
	}
	
	private record ProcureEntry(CropHolder crop, CropProcure procure, int rewardId, int rewardCount, int fee)
	{
	}

	private static class CropHolder extends UniqueItemHolder
	{
		private final int _manorId;
		private CropProcure _cp;
		
		public CropHolder(int objectId, int id, int count, int manorId)
		{
			super(id, objectId, count);
			_manorId = manorId;
		}
		
		public int getManorId()
		{
			return _manorId;
		}
		
		public CropProcure getCropProcure()
		{
			if (_cp == null)
			{
				_cp = CastleManorManager.getInstance().getCropProcure(_manorId, getId(), false);
			}
			
			return _cp;
		}
		
	}
}
