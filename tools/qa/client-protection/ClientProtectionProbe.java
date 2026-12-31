package org.l2jmobius.commons.network;

import org.l2jmobius.gameserver.network.GameClient;

public final class ClientProtectionProbe
{
	public static void main(String[] args)
	{
		final long second = 1_000_000_000L;
		final int ex = ClientProtection.parseOpcode("0xD0/0x1234");
		check(ex == ClientProtection.extended(0x1234));
		check(ClientProtection.parseOpcode("0x38") == 0x38);

		final var guard = new PacketFloodGuard(3, 2, new int[] { 0x38, ex }, new int[] { 1, 2 });
		final var peer = new PacketFloodGuard(3, 2, new int[0], new int[0]);
		check(guard.receive(0x38, -second) == PacketFloodGuard.Decision.ALLOW);
		check(guard.receive(0x38, -second + 1) == PacketFloodGuard.Decision.DROP);
		check(guard.receive(ex, -second + 2) == PacketFloodGuard.Decision.ALLOW);
		check(guard.receive(ex, 0) == PacketFloodGuard.Decision.ALLOW);
		check(guard.receive(ex, 1) == PacketFloodGuard.Decision.ALLOW);
		check(guard.receive(ex, 2) == PacketFloodGuard.Decision.DROP);
		check(guard.receive(0x10, 3) == PacketFloodGuard.Decision.KICK);
		check(guard.receive(0x10, 2 * second) == PacketFloodGuard.Decision.DROP);
		check(peer.receive(0x10, 3) == PacketFloodGuard.Decision.ALLOW);

		final var signals = new ClientBehavior(2, 3, 1600);
		check(!signals.observeAction(10));
		check(!signals.observeAction(11));
		check(!signals.observeAction(12));
		check(!signals.observeAction(second + 10));
		check(!signals.observeAction(second + 11));
		check(signals.observeAction(second + 12));
		check(!signals.observeAction(second + 13));
		check(!signals.observePosition(0, 1000, 1000, false));
		check(!signals.observePosition(1, 1700, 0, false));
		check(!signals.observePosition(2, -1700, 0, false));
		check(!signals.observePosition(10 * second + 1, -1700, 0, false));
		check(!signals.observePosition(10 * second + 2, 0, -1700, false));
		check(signals.observePosition(10 * second + 3, 0, 0, true));
		check(!signals.observePosition(10 * second + 4, 0, 0, true));
		check(signals.getFlags() == (ClientBehavior.DENSE_ACTIONS | ClientBehavior.POSITION_MISMATCH));

		check(ClientProtection.settings().createPacketGuard() == null);
		check(ClientProtection.settings().createBehavior() == null);
		check(GameClient.getBehaviorFlags(null) == 0);
		System.out.println("Лимиты опкодов, сигналы и отсутствие сетевого клиента проверены.");
	}

	private static void check(boolean condition)
	{
		if (!condition)
		{
			throw new AssertionError("Регрессия сетевой защиты");
		}
	}
}
