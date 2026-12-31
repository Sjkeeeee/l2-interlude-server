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

import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.matching.PartyMatchRoom;
import org.l2jmobius.gameserver.entity.groups.matching.PartyMatchRoomList;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.ExManagePartyRoomMember;
import org.l2jmobius.gameserver.network.serverpackets.JoinParty;

public class RequestAnswerJoinParty extends ClientPacket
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
		if ((player == null) || (_response < -1) || (_response > 1))
		{
			return;
		}
		
		final Player.PartyInvitation invitation = player.takePartyInvitation();
		if (invitation == null)
		{
			return;
		}
		
		try
		{
			respond(player, invitation);
		}
		finally
		{
			if (invitation.party() != null)
			{
				invitation.party().setPendingInvitation(false);
			}
			invitation.finish();
			final Player recruiter = invitation.requester();
			if (PhantomManager.isPhantom(recruiter) && !PhantomManager.isPhantom(player))
			{
				final Party actualParty = recruiter.getParty();
				final boolean joined = (_response == 1) && (actualParty != null) && (actualParty == player.getParty()) && actualParty.containsPlayer(player);
				PhantomPartyRecruiter.getInstance().finishLiveInvitation(recruiter.getObjectId(), player.getObjectId(), joined);
			}
		}
	}

	private void respond(Player player, Player.PartyInvitation invitation)
	{
		final Player requestor = invitation.requester();
		final Party party = invitation.party();
		if ((_response == 1) && !canAccept(player, requestor, party))
		{
			requestor.sendPacket(new JoinParty(0));
			return;
		}

		if ((_response == 1) && (party != null) && (party.getMemberCount() >= 9))
		{
			player.sendPacket(SystemMessageId.THE_PARTY_IS_FULL);
			requestor.sendPacket(SystemMessageId.THE_PARTY_IS_FULL);
			requestor.sendPacket(new JoinParty(0));
			return;
		}

		requestor.sendPacket(new JoinParty(_response));
		
		switch (_response)
		{
			case -1: // Party disable by player client config
			{
				requestor.sendMessage(player.getName() + " is set to refuse party requests and cannot receive a party request.");
				break;
			}
			case 0: // Party cancel by player
			{
				// requestor.sendPacket(SystemMessageId.PLAYER_DECLINED); FIXME: Done in client?
				break;
			}
			case 1: // Party accept by player
			{
				if (party != null)
				{
					player.joinParty(party);
				}
				else
				{
					final Party newParty = new Party(requestor, invitation.distribution());
					requestor.setParty(newParty);
					player.joinParty(newParty);
				}
				
				if (requestor.isInPartyMatchRoom() && player.isInPartyMatchRoom())
				{
					final PartyMatchRoomList list = PartyMatchRoomList.getInstance();
					if ((list != null) && (list.getPlayerRoomId(requestor) == list.getPlayerRoomId(player)))
					{
						final PartyMatchRoom room = list.getPlayerRoom(requestor);
						if (room != null)
						{
							final ExManagePartyRoomMember packet = new ExManagePartyRoomMember(player, room, 1);
							for (Player member : room.getPartyMembers())
							{
								if (member != null)
								{
									member.sendPacket(packet);
								}
							}
						}
					}
				}
				else if (requestor.isInPartyMatchRoom() && !player.isInPartyMatchRoom())
				{
					final PartyMatchRoomList list = PartyMatchRoomList.getInstance();
					if (list != null)
					{
						final PartyMatchRoom room = list.getPlayerRoom(requestor);
						if (room != null)
						{
							room.addMember(player);
							final ExManagePartyRoomMember packet = new ExManagePartyRoomMember(player, room, 1);
							for (Player member : room.getPartyMembers())
							{
								if (member != null)
								{
									member.sendPacket(packet);
								}
							}
							
							player.setPartyRoom(room.getId());
							// player.setPartyMatching(1);
							player.broadcastUserInfo();
						}
					}
				}
				break;
			}
		}
		
	}

	private static boolean canAccept(Player player, Player requestor, Party party)
	{
		final boolean inviterAvailable = PhantomManager.isPhantom(requestor) ? requestor.isOnline() && !requestor.isDead() : requestor.isOnlineInt() == 1;
		if (player.isInParty() || !inviterAvailable || player.isTeleporting() || requestor.isTeleporting() || player.inObserverMode() || requestor.inObserverMode() || (requestor.getParty() != party))
		{
			return false;
		}

		if ((party != null) && (!party.isLeader(requestor) || party.isInDimensionalRift()))
		{
			return false;
		}

		if (!player.isInOlympiadMode() && !requestor.isInOlympiadMode())
		{
			return true;
		}

		return player.isInOlympiadMode() && requestor.isInOlympiadMode() && (player.getOlympiadGameId() == requestor.getOlympiadGameId()) && (player.getOlympiadSide() == requestor.getOlympiadSide());
	}
}
