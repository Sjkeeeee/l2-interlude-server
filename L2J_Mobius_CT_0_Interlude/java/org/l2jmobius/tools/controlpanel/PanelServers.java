package org.l2jmobius.tools.controlpanel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.ControlPanelFiles;

final class PanelServers
{
	private final Path root;
	private final Path state;
	private final Map<String, Observed> observed = new ConcurrentHashMap<>();

	PanelServers(Path root, Path state)
	{
		this.root = root;
		this.state = state;
	}

	Map<String, Object> status() throws IOException
	{
		final Properties login = heartbeat("login");
		final Properties game = heartbeat("game");
		return Map.of("login", serverStatus("login", login), "game", serverStatus("game", game),
			"online", count(game, "online", -1), "phantoms", count(game, "phantoms", -1),
			"stage", game.getProperty("stage", ""), "levels", distribution(game, "level."),
			"classes", distribution(game, "class."));
	}

	void control(String role, String action) throws Exception
	{
		role(role);
		switch (action)
		{
			case "start" -> start(role);
			case "stop" -> stop(role);
			case "restart" ->
			{
				stop(role);
				start(role);
				restartEvent(role);
			}
			default -> throw new IllegalArgumentException("Неизвестная команда сервера.");
		}
	}

	List<String> logs(String role, String level) throws IOException
	{
		role(role);
		if (!List.of("all", "WARNING", "SEVERE").contains(level))
		{
			throw new IllegalArgumentException("Неизвестный фильтр журнала.");
		}
		final Path dir = root.resolve(role + "/log");
		if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
		{
			return List.of();
		}
		final List<String> lines = new ArrayList<>();
		try (var files = Files.list(dir))
		{
			final Path current = files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
				.filter(path -> path.getFileName().toString().matches("java\\d*\\.log(?:\\.\\d+)?"))
				.max(java.util.Comparator.comparing(path -> path.toFile().lastModified())).orElse(null);
			if (current == null)
			{
				return lines;
			}
			try (var file = new java.io.RandomAccessFile(current.toFile(), "r"))
			{
				final long length = file.length();
				final int read = (int) Math.min(length, 256 * 1024);
				file.seek(length - read);
				final byte[] bytes = new byte[read];
				final int count = file.read(bytes);
				final String data = new String(bytes, 0, Math.max(count, 0), java.nio.charset.StandardCharsets.UTF_8);
				return filterLog(data, length > read, level);
			}
		}
	}

	static List<String> filterLog(String data, boolean startsPartial, String level)
	{
		final List<String> lines = new ArrayList<>();
		boolean include = level.equals("all");
		final Pattern severity = Pattern.compile("(?<![\\p{Alnum}_])(SEVERE|WARNING|INFO|CONFIG|FINE|FINER|FINEST)(?=[:\\s\\]]|$)");
		final List<String> input = data.lines().toList();
		for (int i = startsPartial ? 1 : 0; i < input.size(); i++)
		{
			final String line = input.get(i);
			final var marker = severity.matcher(line);
			if (marker.find())
			{
				include = level.equals("all") || marker.group(1).equals(level);
			}
			if (include)
			{
				lines.add(line);
			}
		}
		return lines.subList(Math.max(0, lines.size() - 300), lines.size());
	}

	void requireStopped() throws Exception
	{
		for (String role : List.of("login", "game"))
		{
			if (!heartbeat(role).isEmpty() || !discover(role).isEmpty() || supervisor(role))
			{
				throw new IllegalArgumentException("Для восстановления остановите LoginServer и GameServer, включая окна их автозапуска.");
			}
		}
	}

	private String serverStatus(String role, Properties heartbeat)
	{
		if (!heartbeat.isEmpty())
		{
			return "true".equals(heartbeat.getProperty("ready")) ? "ready" : "starting";
		}
		if (supervisor(role))
		{
			return "waiting";
		}
		return observed.compute(role, (key, previous) ->
		{
			final long now = System.nanoTime();
			if ((previous != null) && ((now - previous.at()) < TimeUnit.SECONDS.toNanos(10)))
			{
				return previous;
			}
			try
			{
				return new Observed(now, discover(role).isEmpty() ? "stopped" : "unavailable");
			}
			catch (Exception e)
			{
				return new Observed(now, "unavailable");
			}
		}).status();
	}

	private void start(String role) throws Exception
	{
		if (!heartbeat(role).isEmpty() || !discover(role).isEmpty() || supervisor(role))
		{
			throw new IllegalArgumentException("Сервер или его автозапуск уже работает.");
		}
		if (role.equals("game") && !"true".equals(heartbeat("login").getProperty("ready")))
		{
			throw new IllegalArgumentException("Сначала запустите LoginServer.");
		}
		final String launcher = launch(role);
		final Properties properties = new Properties();
		properties.setProperty("pid", launcher.strip());
		ControlPanelFiles.write(state.resolve(role + ".supervisor"), properties);
		final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
		while (System.nanoTime() < deadline)
		{
			if ("true".equals(heartbeat(role).getProperty("ready")))
			{
				return;
			}
			if (!supervisor(role))
			{
				throw new IOException("Автозапуск завершился до готовности сервера. Проверьте журнал.");
			}
			Thread.sleep(500);
		}
		throw new IOException("Сервер не подтвердил готовность за пять минут. Проверьте журнал.");
	}

	private void stop(String role) throws Exception
	{
		final Properties heartbeat = heartbeat(role);
		final List<String> processes = discover(role);
		if (heartbeat.isEmpty())
		{
			if (processes.isEmpty() && !supervisor(role))
			{
				return;
			}
			throw new IOException("Процесс найден, но сервер не отвечает панели. Дождитесь запуска или используйте штатный stop_all.bat.");
		}
		final String pid = heartbeat.getProperty("pid");
		if (!processes.equals(List.of(pid)))
		{
			throw new IOException("Не удалось однозначно определить процесс сервера.");
		}
		final var process = ProcessHandle.of(Long.parseLong(pid));
		if (process.isPresent())
		{
			ControlPanelFiles.atomicWrite(state.resolve(role + ".stop"), heartbeat.getProperty("instance"));
			process.get().onExit().get(180, TimeUnit.SECONDS);
		}
		for (int attempt = 0; supervisor(role) && (attempt < 20); attempt++)
		{
			Thread.sleep(250);
		}
	}

	private Properties heartbeat(String role) throws IOException
	{
		final Properties properties = ControlPanelFiles.read(state.resolve(role + ".status"));
		try
		{
			final long age = System.currentTimeMillis() - Long.parseLong(properties.getProperty("at", "0"));
			final long pid = Long.parseLong(properties.getProperty("pid", "0"));
			if ((age >= 0) && (age < 8000) && (pid > 0) && ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isPresent())
			{
				return properties;
			}
		}
		catch (NumberFormatException ignored)
		{
		}
		return new Properties();
	}

	private boolean supervisor(String role)
	{
		try
		{
			final Path marker = state.resolve(role + ".supervisor");
			final long pid = Long.parseLong(ControlPanelFiles.read(marker).getProperty("pid", "0"));
			return (pid > 0) && ProcessHandle.of(pid).filter(ProcessHandle::isAlive).filter(process ->
				process.info().startInstant().map(start ->
					start.toEpochMilli() <= marker.toFile().lastModified()).orElse(false)).isPresent();
		}
		catch (IOException | NumberFormatException ignored)
		{
			return false;
		}
	}

	private List<String> discover(String role) throws Exception
	{
		return PanelDatabase.execute(root, script("list", role), null, 20).lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
	}

	private String launch(String role) throws Exception
	{
		final Path result = Files.createTempFile(state, "launch-", ".pid");
		try
		{
			final List<String> command = new ArrayList<>(script("start", role));
			command.add(result.toString());
			// The long-running Windows children can inherit stdout. They must not hold a temporary output file open.
			PanelDatabase.executeDetached(root, command, 120);
			final String pid = Files.readString(result).strip();
			if (!pid.matches("[1-9]\\d*"))
			{
				throw new IOException("Автозапуск не сообщил PID.");
			}
			return pid;
		}
		finally
		{
			Files.deleteIfExists(result);
		}
	}

	private List<String> script(String mode, String role)
	{
		return List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
			"-File", root.resolve("control_panel_process.ps1").toString(), mode, role);
	}

	private void restartEvent(String role) throws IOException
	{
		final Path directory = state.resolve("events");
		Files.createDirectories(directory);
		// One atomic file per event allows a local Discord agent to retry independently.
		final String id = UUID.randomUUID().toString();
		ControlPanelFiles.atomicWrite(directory.resolve(id + ".json"), PanelJson.encode(Map.of(
			"id", id, "type", "restart", "component", role, "at", Instant.now().toString())));
	}

	private static void role(String role)
	{
		if (!List.of("login", "game").contains(role))
		{
			throw new IllegalArgumentException("Неизвестный сервер.");
		}
	}

	private static int count(Properties properties, String key, int fallback)
	{
		try
		{
			return Integer.parseInt(properties.getProperty(key, Integer.toString(fallback)));
		}
		catch (NumberFormatException ignored)
		{
			return fallback;
		}
	}

	private static Map<String, Integer> distribution(Properties properties, String prefix)
	{
		final Map<Integer, Integer> sorted = new TreeMap<>();
		for (String key : properties.stringPropertyNames())
		{
			if (key.startsWith(prefix) && key.substring(prefix.length()).matches("\\d{1,5}"))
			{
				sorted.put(Integer.parseInt(key.substring(prefix.length())), count(properties, key, 0));
			}
		}
		final Map<String, Integer> result = new LinkedHashMap<>();
		sorted.forEach((id, count) -> result.put(id.toString(), count));
		return result;
	}

	private record Observed(long at, String status)
	{
	}
}
