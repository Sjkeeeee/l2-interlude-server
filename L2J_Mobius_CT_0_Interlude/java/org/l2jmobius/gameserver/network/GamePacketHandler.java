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
package org.l2jmobius.gameserver.network;

import org.l2jmobius.commons.network.buffer.ReadBuffer;
import org.l2jmobius.commons.network.ClientProtection;
import org.l2jmobius.commons.network.packet.PacketHandler;
import org.l2jmobius.commons.network.packet.ReadablePacket;

/**
 * @author Mobius
 */
public class GamePacketHandler implements PacketHandler<GameClient>
{
	@Override
	public ReadablePacket<GameClient> handle(ReadBuffer buffer, GameClient client)
	{
		// Read packet id.
		if (buffer.remaining() < Byte.BYTES)
		{
			client.closeNow();
			return null;
		}
		
		final int packetId = Byte.toUnsignedInt(buffer.readByte());
		switch (packetId)
		{
			case 0xD0: // Ex client packet.
			{
				if (buffer.remaining() < Short.BYTES)
				{
					client.closeNow();
					return null;
				}

				// Check if packet id is within valid range.
				final int exPacketId = Short.toUnsignedInt(buffer.readShort());
				if (!client.acceptPacketOpcode(ClientProtection.extended(exPacketId)))
				{
					return null;
				}
				if (exPacketId >= ExClientPackets.PACKET_ARRAY.length)
				{
					return null;
				}
				
				// Find packet enum.
				final ExClientPackets packetEnum = ExClientPackets.PACKET_ARRAY[exPacketId];
				if (packetEnum == null)
				{
					return null;
				}
				
				// Check connection state.
				if (!packetEnum.getConnectionStates().contains(client.getConnectionState()))
				{
					return null;
				}
				
				// Create new ClientPacket.
				return packetEnum.newPacket();
			}
			default: // Normal client packet.
			{
				if (!client.acceptPacketOpcode(packetId))
				{
					return null;
				}
				// Check if packet id is within valid range.
				if (packetId >= ClientPackets.PACKET_ARRAY.length)
				{
					return null;
				}
				
				// Find packet enum.
				final ClientPackets packetEnum = ClientPackets.PACKET_ARRAY[packetId];
				if (packetEnum == null)
				{
					return null;
				}
				
				// Check connection state.
				if (!packetEnum.getConnectionStates().contains(client.getConnectionState()))
				{
					return null;
				}
				
				client.observeAction(packetEnum);
				// Create new ClientPacket.
				return packetEnum.newPacket();
			}
		}
	}
}
