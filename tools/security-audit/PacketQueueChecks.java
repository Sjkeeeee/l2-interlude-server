package org.l2jmobius.commons.network.packet;

import java.util.concurrent.CountDownLatch;

import org.l2jmobius.gameserver.network.GameClient;

final class PacketQueueChecks
{
	public static void main(String[] args) throws InterruptedException
	{
		final ClientPacketQueue queue = new ClientPacketQueue();
		final CheckPacket packet = new CheckPacket();
		check(queue.offer(packet, 1), "Штатный пакет принимается");
		check(!queue.offer(packet, 1) && (queue.getOverflows() == 1), "Очередь ограничена");
		final CountDownLatch start = new CountDownLatch(1);
		final Thread producer = Thread.ofPlatform().start(() ->
		{
			try
			{
				start.await();
				for (int i = 0; i < 64; i++)
				{
					queue.offer(packet, 64);
				}
			}
			catch (InterruptedException e)
			{
				Thread.currentThread().interrupt();
			}
		});
		start.countDown();
		queue.close();
		producer.join();
		check(queue.isClosed() && queue.isEmpty() && (queue.size() == 0), "Отключение очищает очередь при параллельной подаче");
		check(!queue.offer(packet, 64) && (queue.poll() == null), "Закрытая очередь отклоняет следующие пакеты");
		System.out.println("Очередь пакетов проверена.");
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}

	private static final class CheckPacket extends ReadablePacket<GameClient>
	{
		@Override
		public boolean read()
		{
			return true;
		}

		@Override
		public void run()
		{
		}
	}
}
