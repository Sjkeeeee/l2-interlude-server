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

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Incoming packet queue of one client.<br>
 * Packets of a client are executed one at a time and in the order they were received, as in aCis rev 409 (GameClient packet queue drained by one task).
 * Before, every packet was submitted to the pool on its own, so two packets of the same client could run at the same time on two threads
 * (for example a warehouse withdraw and a craft working on the same items).<br>
 * The queue does not block any thread: the drain task is claimed with a compare-and-set flag and only one task per client exists at a time.
 */
public class ClientPacketQueue
{
	private final ConcurrentLinkedQueue<ReadablePacket<?>> _queue = new ConcurrentLinkedQueue<>();
	private final AtomicInteger _size = new AtomicInteger();
	private final AtomicBoolean _scheduled = new AtomicBoolean();
	private final AtomicBoolean _closed = new AtomicBoolean();
	private final AtomicInteger _overflows = new AtomicInteger();
	
	/**
	 * Adds a packet at the end of the queue.
	 * @param packet the packet
	 * @param limit the maximum number of waiting packets, 0 or less for no limit
	 * @return false if the queue is full and the packet was not added
	 */
	public boolean offer(ReadablePacket<?> packet, int limit)
	{
		if (isClosed())
		{
			return false;
		}

		if ((_size.incrementAndGet() > limit) && (limit > 0))
		{
			_size.decrementAndGet();
			_overflows.incrementAndGet();
			return false;
		}
		
		_queue.offer(packet);
		if (isClosed())
		{
			clear();
			return false;
		}
		return true;
	}

	public boolean isClosed()
	{
		return _closed.get();
	}

	public void close()
	{
		_closed.set(true);
		clear();
	}
	
	/**
	 * @return the next packet or null if the queue is empty
	 */
	public ReadablePacket<?> poll()
	{
		final ReadablePacket<?> packet = _queue.poll();
		if (packet != null)
		{
			_size.decrementAndGet();
		}
		
		return packet;
	}
	
	/**
	 * Claims the right to run the drain task of this client.
	 * @return true if the caller must start the drain task, false if a task is already scheduled or running
	 */
	public boolean tryClaim()
	{
		return _scheduled.compareAndSet(false, true);
	}
	
	/**
	 * Gives back the right to run the drain task.
	 */
	public void release()
	{
		_scheduled.set(false);
	}
	
	public boolean isEmpty()
	{
		return _queue.isEmpty();
	}

	void clear()
	{
		while (poll() != null)
		{
			// Keep the queue size consistent with concurrent offers.
		}
	}
	
	public int size()
	{
		return _size.get();
	}
	
	/**
	 * @return the number of packets refused because the queue was full
	 */
	public int getOverflows()
	{
		return _overflows.get();
	}
}
