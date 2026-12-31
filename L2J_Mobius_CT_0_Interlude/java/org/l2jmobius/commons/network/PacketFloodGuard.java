package org.l2jmobius.commons.network;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

final class PacketFloodGuard
{
	enum Decision
	{
		ALLOW, DROP, KICK
	}

	private final int _maxPackets;
	private final int _kickAfter;
	private final int[] _opcodes;
	private final int[] _limits;
	private final int[] _received;
	private long _windowStart;
	private boolean _started;
	private boolean _kicked;
	private int _packets;
	private int _violations;

	PacketFloodGuard(int maxPackets, int kickAfter, int[] opcodes, int[] limits)
	{
		_maxPackets = maxPackets;
		_kickAfter = kickAfter;
		_opcodes = opcodes;
		_limits = limits;
		_received = new int[opcodes.length];
	}

	synchronized Decision receive(int opcode, long now)
	{
		if (_kicked)
		{
			return Decision.DROP;
		}
		if (!_started || (now - _windowStart >= TimeUnit.SECONDS.toNanos(1)))
		{
			_started = true;
			_windowStart = now;
			_packets = 0;
			_violations = 0;
			Arrays.fill(_received, 0);
		}
		final int slot = Arrays.binarySearch(_opcodes, opcode);
		if ((++_packets <= _maxPackets) && ((slot < 0) || (++_received[slot] <= _limits[slot])))
		{
			return Decision.ALLOW;
		}
		if (++_violations < _kickAfter)
		{
			return Decision.DROP;
		}
		_kicked = true;
		return Decision.KICK;
	}
}
