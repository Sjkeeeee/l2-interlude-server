/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.threads.ThreadPool;

/**
 * One shared fixed-rate task for all phantoms (no thread or scheduled task per phantom): every TickPeriodMs it runs the brains whose next
 * think time has come. Each brain thinks every ThinkMinMs..ThinkMaxMs (slower in town, resting or dead).
 */
public final class PhantomTaskManager implements Runnable
{
	private long _nextBufferPairingAt;
	private ScheduledFuture<?> _task;
	private volatile boolean _running;
	
	// CPU accounting for //phantom_info: nanoseconds spent in brains.
	public final AtomicLong thinkNanos = new AtomicLong();
	public final AtomicLong thinks = new AtomicLong();
	private final long _startedAt = System.nanoTime();
	
	private PhantomTaskManager()
	{
	}
	
	public synchronized void start()
	{
		if (_task == null)
		{
			_task = ThreadPool.scheduleAtFixedRate(this, PhantomConfig.TICK_PERIOD_MS, PhantomConfig.TICK_PERIOD_MS);
		}
	}
	
	@Override
	public void run()
	{
		if (_running)
		{
			return; // previous round still busy: skip, never pile up
		}
		_running = true;
		try
		{
			final long now = System.currentTimeMillis();
			PhantomLodManager.getInstance().refreshIfStale(now, 1500L);
			if (now >= _nextBufferPairingAt)
			{
				_nextBufferPairingAt = now + 15_000L;
				PhantomBuffEngine.getInstance().assignBuffers(now);
			}
			for (PhantomBrain brain : PhantomManager.getInstance().getActive())
			{
				if (now >= brain._nextThink)
				{
					final long t0 = System.nanoTime();
					brain.tick(now);
					thinkNanos.addAndGet(System.nanoTime() - t0);
					thinks.incrementAndGet();
				}
			}
		}
		finally
		{
			_running = false;
		}
	}
	
	/** @return share of one core used by phantom decisions since start (0..1). Monster AI, movement and combat run elsewhere. */
	public double thinkLoad()
	{
		final long elapsed = System.nanoTime() - _startedAt;
		return elapsed <= 0 ? 0 : (double) thinkNanos.get() / elapsed;
	}
	
	public static PhantomTaskManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomTaskManager INSTANCE = new PhantomTaskManager();
	}
}
