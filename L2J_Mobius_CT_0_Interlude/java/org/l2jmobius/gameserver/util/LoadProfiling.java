package org.l2jmobius.gameserver.util;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;

import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Flight Recorder counters enabled explicitly by the isolated load-test JVM. */
public final class LoadProfiling
{
	public static final boolean ENABLED = System.getProperty("l2dex.loadTestId") != null;
	private static long lastHeapSample;

	private LoadProfiling()
	{
	}

	public static Tick begin(long intervalNanos)
	{
		if (!Recording.TICK_EVENT.isEnabled())
		{
			return null;
		}
		final Tick event = new Tick();
		event.intervalNanos = intervalNanos;
		event.begin();
		return event;
	}

	public static void end(Tick tick)
	{
		tick.commit();
		final long now = System.nanoTime();
		if ((now - lastHeapSample) >= 1_000_000_000L)
		{
			lastHeapSample = now;
			final Heap event = new Heap();
			if (event.isEnabled())
			{
				final var heap = Recording.MEMORY.getHeapMemoryUsage();
				event.used = heap.getUsed();
				event.committed = heap.getCommitted();
				event.commit();
			}
		}
	}

	@Name("l2dex.GameTimeTick")
	@StackTrace(false)
	public static final class Tick extends Event
	{
		private long intervalNanos;
	}

	@Name("l2dex.LoadHeap")
	@StackTrace(false)
	private static final class Heap extends Event
	{
		private long used;
		private long committed;
	}

	private static final class Recording
	{
		private static final EventType TICK_EVENT = EventType.getEventType(Tick.class);
		private static final MemoryMXBean MEMORY = ManagementFactory.getMemoryMXBean();
	}
}
