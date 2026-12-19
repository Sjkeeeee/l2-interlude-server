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
package org.l2jmobius.gameserver.network.serverpackets;

import java.util.Collection;

import org.l2jmobius.commons.network.buffer.WriteBuffer;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.mechanics.buylist.BuyListHolder;
import org.l2jmobius.gameserver.mechanics.buylist.Product;
import org.l2jmobius.gameserver.network.ClientDialog;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.ServerPackets;

public class BuyList extends ServerPacket
{
	private final int _listId;
	private final Collection<Product> _list;
	private final int _money;
	private final Merchant _merchant;
	private final boolean _applyMerchantTax;
	private final double _taxRate;
	
	public BuyList(BuyListHolder list, int currentMoney, double taxRate)
	{
		this(list, currentMoney, taxRate, null, false);
	}

	public BuyList(BuyListHolder list, int currentMoney, double taxRate, Merchant merchant, boolean applyMerchantTax)
	{
		_listId = list.getListId();
		_merchant = merchant;
		_applyMerchantTax = applyMerchantTax;
		// Server stage: items above the open grade are hidden.
		_list = list.getProducts().stream().filter(p -> !ServerStage.isShopLocked(p.getItemId(), false)).toList();
		_money = currentMoney;
		_taxRate = taxRate;
	}
	
	@Override
	public void runImpl(Player player)
	{
		player.openClientDialog(new ClientDialog(ClientDialog.Type.MERCHANT_BUY, _merchant, _listId, _applyMerchantTax));
	}

	@Override
	public void writeImpl(GameClient client, WriteBuffer buffer)
	{
		ServerPackets.BUY_LIST.writeId(this, buffer); // writeC(7) ?
		buffer.writeInt(_money); // current money
		buffer.writeInt(_listId);
		buffer.writeShort(_list.size());
		for (Product product : _list)
		{
			if ((product.getCount() > 0) || !product.hasLimitedStock())
			{
				buffer.writeShort(product.getItem().getType1()); // item type1
				buffer.writeInt(0); // objectId
				buffer.writeInt(product.getItemId());
				buffer.writeInt(product.getCount() < 0 ? 0 : product.getCount());
				buffer.writeShort(product.getItem().getType2());
				buffer.writeShort(0); // isEquipped
				if (product.getItem().getType1() != ItemTemplate.TYPE1_ITEM_QUESTITEM_ADENA)
				{
					buffer.writeInt(product.getItem().getBodyPart().getMask());
					buffer.writeShort(0); // item enchant level
					buffer.writeShort(0); // ?
					buffer.writeShort(0);
				}
				else
				{
					buffer.writeInt(0);
					buffer.writeShort(0);
					buffer.writeShort(0);
					buffer.writeShort(0);
				}
				
				if ((product.getItemId() >= 3960) && (product.getItemId() <= 4026))
				{
					buffer.writeInt((int) (product.getPrice() * RatesConfig.RATE_SIEGE_GUARDS_PRICE * (1 + _taxRate)));
				}
				else
				{
					buffer.writeInt((int) (product.getPrice() * (1 + _taxRate)));
				}
			}
		}
	}
}
