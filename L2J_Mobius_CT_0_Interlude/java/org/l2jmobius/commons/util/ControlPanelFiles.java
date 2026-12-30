package org.l2jmobius.commons.util;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Local, filesystem-only bridge between an installed server and its control panel. */
public final class ControlPanelFiles
{
	public static final String DIRECTORY = "runtime/control-panel";
	private static final long PID = ProcessHandle.current().pid();

	private ControlPanelFiles()
	{
	}

	public static void atomicWrite(Path target, String value) throws IOException
	{
		final Path temp = Files.createTempFile(target.getParent(), ".panel-", ".tmp");
		try
		{
			Files.writeString(temp, value, StandardCharsets.UTF_8);
			Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		finally
		{
			Files.deleteIfExists(temp);
		}
	}

	public static Properties read(Path path) throws IOException
	{
		final Properties properties = new Properties();
		if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
		{
			try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8))
			{
				properties.load(reader);
			}
		}
		return properties;
	}

	public static void write(Path path, Properties properties) throws IOException
	{
		final StringWriter text = new StringWriter();
		properties.store(text, null);
		atomicWrite(path, text.toString());
	}

	public static Runnable bridge(String service, Supplier<Properties> status, Runnable shutdown)
	{
		final Path directory = Path.of("..").resolve(DIRECTORY).toAbsolutePath().normalize();
		final Path heartbeat = directory.resolve(service + ".status");
		final Path request = directory.resolve(service + ".stop");
		final String instance = UUID.randomUUID().toString();
		final AtomicBoolean stopping = new AtomicBoolean();
		return () ->
		{
			if (stopping.get() || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
			{
				return;
			}
			try
			{
				if (Files.isRegularFile(request, LinkOption.NOFOLLOW_LINKS) && (Files.size(request) <= 128))
				{
					final String target = Files.readString(request, StandardCharsets.UTF_8).strip();
					Files.deleteIfExists(request);
					if (instance.equals(target))
					{
						stopping.set(true);
						Files.deleteIfExists(heartbeat);
						Thread.ofPlatform().name("ControlPanelShutdown").start(shutdown);
						return;
					}
				}
				final Properties snapshot = status.get();
				snapshot.setProperty("pid", Long.toString(PID));
				snapshot.setProperty("instance", instance);
				snapshot.setProperty("at", Long.toString(System.currentTimeMillis()));
				write(heartbeat, snapshot);
			}
			catch (IOException ignored)
			{
				// A missing or stale heartbeat is visible in the panel. Normal game service remains independent.
			}
		};
	}
}
