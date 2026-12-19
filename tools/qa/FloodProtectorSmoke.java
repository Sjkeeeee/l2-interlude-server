package org.l2jmobius.gameserver.util;

import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.config.FloodProtectorConfig;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

public class FloodProtectorSmoke
{
	public static void main(String[] args)
	{
		FloodProtectorConfig.load();
		check(FloodProtectorConfig.FLOOD_PROTECTOR_ENCHANT_ITEM.getProtectionInterval() == 15, "packaged enchant interval is loaded");
		check(FloodProtectorConfig.FLOOD_PROTECTOR_CHAT.getProtectionInterval() == 5, "packaged chat interval is loaded");
		check(FloodProtectorConfig.FLOOD_PROTECTOR_TRADE_REQUEST.getProtectionInterval() == 10, "packaged trade invitation interval is loaded");
		check(FloodProtectorConfig.FLOOD_PROTECTOR_USE_ITEM.getProtectionInterval() == 0, "packaged use-item cadence is preserved");

		final GameClient client = new GameClient(new Connection<GameClient>(null, null, null, null)
		{
			@Override
			public boolean isOpen()
			{
				return true;
			}

			@Override
			public String getRemoteAddress()
			{
				return "127.0.0.1";
			}
		});
		final FloodProtectorSettings settings = new FloodProtectorSettings("offline-test");
		settings.setProtectionInterval(2);
		settings.setPunishmentLimit(2);
		settings.setPunishmentType("offline-test");
		final long interval = TimeUnit.MILLISECONDS.toNanos(2L * GameTimeTaskManager.MILLIS_IN_TICK);
		final long[] clock = { Long.MAX_VALUE - (interval / 2) };
		final FloodProtectorAction protection = new FloodProtectorAction(client, settings, () -> clock[0]);
		final int[] punishments = { 0 };
		final Logger logger = Logger.getLogger(FloodProtectorAction.class.getName());
		final Handler handler = new Handler()
		{
			@Override
			public void publish(LogRecord record)
			{
				if (record.getMessage().startsWith("FloodProtector: Unknown punishment type configured"))
				{
					punishments[0]++;
				}
			}

			@Override
			public void flush()
			{
			}

			@Override
			public void close()
			{
			}
		};
		final boolean parentHandlers = logger.getUseParentHandlers();
		logger.setUseParentHandlers(false);
		logger.addHandler(handler);
		try
		{
			check(protection.canPerformAction(), "first operation is accepted");
			clock[0] += interval - 1;
			for (int i = 0; i < 20; i++)
			{
				check(!protection.canPerformAction(), "cooldown rejects repeated actions");
			}
			check(punishments[0] == 1, "threshold is handled once");
			clock[0]++;
			check(protection.canPerformAction(), "exact boundary permits another operation");
			check(!protection.canPerformAction() && !protection.canPerformAction(), "counter resets after an accepted operation");
			check(punishments[0] == 2, "next interval has a separate threshold");
		}
		finally
		{
			logger.removeHandler(handler);
			logger.setUseParentHandlers(parentHandlers);
		}
		System.out.println("FloodProtectorSmoke OK");
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}
}
