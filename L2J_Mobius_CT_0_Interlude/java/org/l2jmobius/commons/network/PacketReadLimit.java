/*
 * Copyright (c) 2026 L2Dex
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.l2jmobius.commons.network;

import java.util.concurrent.TimeUnit;

/** Per-connection budget checked at the header, before reserving a payload buffer. */
final class PacketReadLimit
{
	private static final int MAX_FRAMES = 256;
	private static final int MAX_BYTES = 256 * 1024;
	private static final long INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);

	private long _windowStart;
	private int _frames;
	private int _bytes;

	boolean tryAcquire(int size, long now)
	{
		if ((_frames == 0) || ((now - _windowStart) >= INTERVAL_NANOS))
		{
			_windowStart = now;
			_frames = 0;
			_bytes = 0;
		}

		if ((size <= 0) || (_frames >= MAX_FRAMES) || (size > (MAX_BYTES - _bytes)))
		{
			return false;
		}

		_frames++;
		_bytes += size;
		return true;
	}
}
