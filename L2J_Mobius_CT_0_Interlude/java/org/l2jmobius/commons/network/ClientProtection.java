package org.l2jmobius.commons.network;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.ConfigReader;

/** Settings shared by game and login listeners. Each process reads its own config. */
public final class ClientProtection
{
	private static final Logger LOGGER = Logger.getLogger(ClientProtection.class.getName());
	private static final Path FILE = Path.of("config", "ClientProtection.ini");

	public static Settings settings()
	{
		return Holder.SETTINGS;
	}

	private static Settings read()
	{
		if (!Files.isRegularFile(FILE))
		{
			return new Settings(0, 20, new int[0], new int[0], 0, 0, 0);
		}
		final ConfigReader config = new ConfigReader(FILE.toString());
		final boolean limitPackets = config.getBoolean("PacketFloodEnabled", false);
		final boolean trackBehavior = config.getBoolean("BehaviorSignalsEnabled", false);
		final var overrides = new TreeMap<Integer, Integer>();
		if (limitPackets)
		{
			for (String rule : config.getString("OpcodeLimits", "").split(","))
			{
				if (rule.isBlank())
				{
					continue;
				}
				try
				{
					final String[] parts = rule.strip().split(":", -1);
					if (parts.length != 2)
					{
						throw new IllegalArgumentException();
					}
					final int limit = Integer.parseInt(parts[1].strip());
					if ((limit < 1) || (limit > 100_000))
					{
						throw new IllegalArgumentException();
					}
					final int opcode = parseOpcode(parts[0].strip());
					if (overrides.putIfAbsent(opcode, limit) != null)
					{
						LOGGER.warning("ClientProtection.ini: повтор опкода в OpcodeLimits.");
					}
				}
				catch (IllegalArgumentException e)
				{
					LOGGER.warning("ClientProtection.ini: пропущено неверное правило OpcodeLimits.");
				}
			}
		}
		return new Settings(limitPackets ? Math.clamp(config.getInt("PacketsPerSecond", 120), 1, 100_000) : 0,
			Math.clamp(config.getInt("FloodViolationsBeforeKick", 20), 1, 10_000),
			overrides.keySet().stream().mapToInt(Integer::intValue).toArray(), overrides.values().stream().mapToInt(Integer::intValue).toArray(),
			trackBehavior ? Math.clamp(config.getInt("SuspiciousActionsPerSecond", 24), 1, 100_000) : 0,
			trackBehavior ? Math.clamp(config.getInt("PositionReportsBeforeFlag", 3), 2, 100) : 0,
			Math.clamp(config.getInt("SuspiciousPositionDifference", 1600), 600, 100_000));
	}

	static int parseOpcode(String value)
	{
		if (value.matches("(?i)0x[0-9a-f]{1,2}"))
		{
			return Integer.parseInt(value.substring(2), 16);
		}
		if (value.matches("(?i)0xd0/0x[0-9a-f]{1,4}"))
		{
			return extended(Integer.parseInt(value.substring(7), 16));
		}
		throw new IllegalArgumentException("Опкод");
	}

	public static int extended(int subOpcode)
	{
		return 0x100 + subOpcode;
	}

	public static String formatOpcode(int opcode)
	{
		return opcode < 0x100 ? "0x" + Integer.toHexString(opcode) : "0xd0/0x" + Integer.toHexString(opcode - 0x100);
	}

	private static final class Holder
	{
		private static final Settings SETTINGS = read();
	}

	public static final class Settings
	{
		private final int _total;
		private final int _kickAfter;
		private final int[] _opcodes;
		private final int[] _limits;
		private final int _actions;
		private final int _positionReports;
		private final int _positionDifference;

		Settings(int total, int kickAfter, int[] opcodes, int[] limits, int actions, int positionReports, int positionDifference)
		{
			_total = total;
			_kickAfter = kickAfter;
			_opcodes = opcodes;
			_limits = limits;
			_actions = actions;
			_positionReports = positionReports;
			_positionDifference = positionDifference;
		}

		PacketFloodGuard createPacketGuard()
		{
			return _total == 0 ? null : new PacketFloodGuard(_total, _kickAfter, _opcodes, _limits);
		}

		public ClientBehavior createBehavior()
		{
			return _actions == 0 ? null : new ClientBehavior(_actions, _positionReports, _positionDifference);
		}
	}
}
