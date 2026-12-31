package org.l2jmobius.gameserver.network;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public final class ItemListRequestGateProbe
{
	public static void main(String[] args) throws InterruptedException
	{
		final long first = Long.MAX_VALUE - 100;
		final ItemListRequestGate gate = new ItemListRequestGate(first);
		check(gate.tryAcquire(first));
		check(!gate.tryAcquire(first + 249_999_999));
		check(gate.tryAcquire(first + 250_000_000));
		check(new ItemListRequestGate(first).tryAcquire(first));

		final long now = 10;
		final ItemListRequestGate concurrent = new ItemListRequestGate(now);
		final AtomicInteger accepted = new AtomicInteger();
		final CountDownLatch start = new CountDownLatch(1);
		final Thread[] threads = new Thread[16];
		for (int i = 0; i < threads.length; ++i)
		{
			threads[i] = Thread.ofVirtual().start(() ->
			{
				try
				{
					start.await();
				}
				catch (InterruptedException e)
				{
					throw new AssertionError(e);
				}
				if (concurrent.tryAcquire(now))
				{
					accepted.incrementAndGet();
				}
			});
		}
		start.countDown();
		for (Thread thread : threads)
		{
			thread.join();
		}
		check(accepted.get() == 1);
		System.out.println("Inventory request gate OK");
	}

	private static void check(boolean condition)
	{
		if (!condition)
		{
			throw new AssertionError("Inventory request gate");
		}
	}
}
