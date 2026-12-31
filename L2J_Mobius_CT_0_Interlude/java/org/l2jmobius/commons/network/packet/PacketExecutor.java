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
package org.l2jmobius.commons.network.packet;

import java.lang.Thread.UncaughtExceptionHandler;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.network.Client;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.commons.network.ConnectionConfig;

/**
 * Thread-pool-based executor for incoming network packets.<br>
 * Received packets are submitted here after successful parsing so that their {@link ReadablePacket#run()} logic executes off the I/O thread.<br>
 * <br>
 * <b>Per-client order:</b> packets are not submitted to the pool one by one. Each client has a {@link ClientPacketQueue}; the first packet of an idle client
 * starts one drain task that runs the packets of that client one after the other, in the order they were received. Packets of one client never run
 * at the same time, packets of different clients still run in parallel. A drain task runs at most {@link ConnectionConfig#packetsPerRun} packets and then
 * goes back to the end of the pool queue, so one busy client cannot hold a pool thread. No thread ever waits for a lock here.
 * @param <T> the client type associated with the packets being executed
 * @author Mobius
 */
public class PacketExecutor<T extends Client<Connection<T>>>
{
	private static final Logger LOGGER = Logger.getLogger(PacketExecutor.class.getName());
	
	private final ThreadPoolExecutor _executor;
	private final int _queueLimit;
	private final int _packetsPerRun;
	
	/**
	 * Creates an executor sized according to {@link ConnectionConfig#threadPoolSize}.
	 * @param config the connection configuration supplying pool size and thread priority
	 */
	public PacketExecutor(ConnectionConfig config)
	{
		_executor = new ThreadPoolExecutor(config.threadPoolSize, Integer.MAX_VALUE, 1, TimeUnit.MINUTES, new LinkedBlockingQueue<>(), new PacketThreadFactory("PacketExecutor", config.threadPriority));
		_queueLimit = config.clientPacketQueueSize;
		_packetsPerRun = Math.max(1, config.packetsPerRun);
	}
	
	/**
	 * Adds a packet to the queue of its client and starts the drain task of that client if none is running.
	 * @param packet the packet to execute
	 */
	public void execute(ReadablePacket<T> packet)
	{
		if (_executor.isShutdown())
		{
			return;
		}

		final T client = packet.getClient();
		if (client == null)
		{
			submit(new SinglePacketTask(packet));
			return;
		}
		
		final ClientPacketQueue queue = client.getPacketQueue();
		if (!queue.offer(packet, _queueLimit))
		{
			if (queue.isClosed())
			{
				return;
			}
			// Same reaction as aCis on a queue overflow: the packet is dropped.
			final int overflows = queue.getOverflows();
			if ((overflows == 1) || ((overflows % 100) == 0))
			{
				LOGGER.warning("Packet queue of " + client + " is full (" + _queueLimit + " packets), dropped " + packet.getClass().getSimpleName() + " (" + overflows + " dropped so far).");
			}
			return;
		}

		if (_executor.isShutdown())
		{
			queue.clear();
			return;
		}
		
		if (queue.tryClaim())
		{
			if (!submit(new DrainTask(queue)))
			{
				queue.clear();
				queue.release();
			}
		}
	}

	public boolean stopAndAwait(long timeoutMillis)
	{
		_executor.shutdown();
		try
		{
			return _executor.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			return false;
		}
	}
	
	private boolean submit(Runnable task)
	{
		try
		{
			_executor.execute(task);
			return true;
		}
		catch (RejectedExecutionException e)
		{
			if (!_executor.isShutdown())
			{
				LOGGER.log(Level.WARNING, "Failed to submit packet task.", e);
			}
			return false;
		}
	}
	
	private static void runPacket(ReadablePacket<?> packet)
	{
		try
		{
			packet.run();
		}
		catch (Throwable t)
		{
			final Thread currentThread = Thread.currentThread();
			final UncaughtExceptionHandler handler = currentThread.getUncaughtExceptionHandler();
			if (handler != null)
			{
				handler.uncaughtException(currentThread, t);
			}
			else
			{
				LOGGER.log(Level.SEVERE, "Uncaught exception in " + packet.getClass().getSimpleName(), t);
			}
		}
	}
	
	/**
	 * Runs the packets of one client in order. Only one instance per client exists at a time (claimed with {@link ClientPacketQueue#tryClaim()}).
	 */
	private class DrainTask implements Runnable
	{
		private final ClientPacketQueue _queue;
		
		public DrainTask(ClientPacketQueue queue)
		{
			_queue = queue;
		}
		
		@Override
		public void run()
		{
			int processed = 0;
			while (true)
			{
				if (_executor.isShutdown() || _queue.isClosed())
				{
					_queue.clear();
					_queue.release();
					return;
				}

				final ReadablePacket<?> packet = _queue.poll();
				if (packet == null)
				{
					_queue.release();
					
					// A packet added between poll() and release() found the task still claimed and did not start a new one: take it over here.
					if (_queue.isEmpty() || !_queue.tryClaim())
					{
						return;
					}
					continue;
				}
				
				if (!_queue.isClosed())
				{
					runPacket(packet);
				}
				
				// Fairness: after a batch the task goes to the end of the pool queue, still claimed, so the order of this client is kept.
				if (++processed >= _packetsPerRun)
				{
					if (!_queue.isEmpty())
					{
						if (!submit(this))
						{
						_queue.clear();
							_queue.release();
						}
						return;
					}
					processed = 0;
				}
			}
		}
	}
	
	private class SinglePacketTask implements Runnable
	{
		private final ReadablePacket<?> _packet;
		
		public SinglePacketTask(ReadablePacket<?> packet)
		{
			_packet = packet;
		}
		
		@Override
		public void run()
		{
			if (!_executor.isShutdown())
			{
				runPacket(_packet);
			}
		}
	}
}
