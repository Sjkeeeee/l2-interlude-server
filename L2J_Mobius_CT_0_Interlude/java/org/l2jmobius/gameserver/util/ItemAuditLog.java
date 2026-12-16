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

package org.l2jmobius.gameserver.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.logging.FileHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/** Adds a local sink for the game's existing opt-in item log events. */
public final class ItemAuditLog
{
	private static final Logger LOGGER = Logger.getLogger(ItemAuditLog.class.getName());
	private static final Logger ITEMS = Logger.getLogger("item");

	private ItemAuditLog()
	{
	}

	public static synchronized void install(boolean enabled)
	{
		if (!enabled || (ITEMS.getHandlers().length != 0))
		{
			return;
		}

		// Keep item events out of the root server log.
		ITEMS.setUseParentHandlers(false);
		FileHandler handler = null;
		try
		{
			handler = new FileHandler("log/item%g.log", 100_000_000L, 20, true);
			handler.setEncoding(StandardCharsets.UTF_8.name());
			handler.setFormatter(new SimpleFormatter());
			handler.setLevel(Level.INFO);
			ITEMS.addHandler(handler);
		}
		catch (IOException | SecurityException e)
		{
			if (handler != null)
			{
				handler.close();
			}
			LOGGER.log(Level.WARNING, "Could not open the item audit log; item events will not be recorded.", e);
		}
	}
}
