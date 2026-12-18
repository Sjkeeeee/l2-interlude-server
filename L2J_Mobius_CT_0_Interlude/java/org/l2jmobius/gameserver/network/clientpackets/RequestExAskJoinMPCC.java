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

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.CommandChannel;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.ExAskJoinMPCC;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/**
 * Format: (ch) S<br>
 * D0 0D 00 5A 00 77 00 65 00 72 00 67 00 00 00
 * @author chris_00
 */
public class RequestExAskJoinMPCC extends ClientPacket
{
	private String _name;
	
	@Override
	protected void readImpl()
	{
		_name = readString();
	}
	
	@Override
	protected void runImpl()
	{
		final Player player = getPlayer();
		if ((player == null) || player.isTeleporting() || player.inObserverMode() || player.isProcessingRequest())
		{
			return;
		}
		
		final Player target = World.getPlayer(_name);
		if (target == null)
		{
			return;
		}
		
		final Party party = player.getParty();
		final Party targetParty = target.getParty();
		if ((party == null) || (party == targetParty))
		{
			return;
		}

		final CommandChannel channel = party.getCommandChannel();
		if (!party.isLeader(player) || ((channel != null) && (channel.getLeader() != player)))
		{
			player.sendPacket(SystemMessageId.YOU_DO_NOT_HAVE_AUTHORITY_TO_INVITE_SOMEONE_TO_THE_COMMAND_CHANNEL);
			return;
		}

		if (targetParty == null)
		{
			player.sendMessage(target.getName() + " doesn't have party and cannot be invited to Command Channel.");
			return;
		}
		if (targetParty.isInCommandChannel())
		{
			final SystemMessage sm = new SystemMessage(SystemMessageId.S1_S_PARTY_IS_ALREADY_A_MEMBER_OF_THE_COMMAND_CHANNEL);
			sm.addString(target.getName());
			player.sendPacket(sm);
			return;
		}

		if (!canInvite(player))
		{
			player.sendPacket(SystemMessageId.COMMAND_CHANNELS_CAN_ONLY_BE_FORMED_BY_A_PARTY_LEADER_WHO_IS_ALSO_THE_LEADER_OF_A_LEVEL_5_CLAN);
			return;
		}

		final Player targetLeader = targetParty.getLeader();
		if ((targetLeader == null) || (targetLeader.isOnlineInt() != 1) || targetLeader.isTeleporting() || targetLeader.inObserverMode())
		{
			return;
		}
		if (!player.offerCommandChannelInvitation(targetLeader, party, targetParty))
		{
			final SystemMessage sm = new SystemMessage(SystemMessageId.S1_IS_BUSY_PLEASE_TRY_AGAIN_LATER);
			sm.addString(targetLeader.getName());
			player.sendPacket(sm);
			return;
		}

		final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_INVITED_YOU_TO_JOIN_A_COMMAND_CHANNEL_DO_YOU_WISH_TO_ACCEPT);
		sm.addString(player.getName());
		targetLeader.sendPacket(sm);
		targetLeader.sendPacket(new ExAskJoinMPCC(player.getName()));
		player.sendMessage("You invited " + targetLeader.getName() + " to your Command Channel.");
	}

	static boolean canInvite(Player player)
	{
		final Clan clan = player.getClan();
		return ((clan != null) && player.isClanLeader() && (clan.getLevel() >= 5)) || (player.getInventory().getItemByItemId(8871) != null) || ((player.getPledgeClass() >= 5) && (player.getKnownSkill(391) != null));
	}
}
