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

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.CommandChannel;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.network.SystemMessageId;

/**
 * format: (ch) d
 * @author -Wooden-
 */
public class RequestExAcceptJoinMPCC extends ClientPacket
{
	private int _response;
	
	@Override
	protected void readImpl()
	{
		_response = readInt();
	}
	
	@Override
	protected void runImpl()
	{
		final Player player = getPlayer();
		if ((player == null) || ((_response != 0) && (_response != 1)))
		{
			return;
		}

		final Player.PartyInvitation invitation = player.takeCommandChannelInvitation();
		if (invitation == null)
		{
			return;
		}

		try
		{
			final Player requestor = invitation.requester();
			if (_response == 0)
			{
				requestor.sendMessage("The player declined to join your Command Channel.");
				return;
			}

			final Party party = invitation.party();
			final Party targetParty = invitation.targetParty();
			if ((requestor.isOnlineInt() != 1) || requestor.isTeleporting() || player.isTeleporting() || requestor.inObserverMode() || player.inObserverMode() || (requestor.getParty() != party) || (player.getParty() != targetParty) || !party.isLeader(requestor) || !targetParty.isLeader(player) || targetParty.isInCommandChannel() || !RequestExAskJoinMPCC.canInvite(requestor))
			{
				return;
			}

			final CommandChannel channel = party.getCommandChannel();
			if (channel == null)
			{
				new CommandChannel(requestor).addParty(targetParty);
				requestor.sendPacket(SystemMessageId.THE_COMMAND_CHANNEL_HAS_BEEN_FORMED);
			}
			else if (channel.getLeader() == requestor)
			{
				channel.addParty(targetParty);
				player.sendPacket(SystemMessageId.YOU_HAVE_JOINED_THE_COMMAND_CHANNEL);
			}
		}
		finally
		{
			invitation.finish();
		}
	}
}
