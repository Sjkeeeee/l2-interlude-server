package org.l2jmobius.tools.controlpanel;

import java.awt.Desktop;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Base64;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.commons.util.ControlPanelFiles;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

public final class ControlPanel
{
	private static final int MAX_FORM = 64 * 1024;
	private final Path scheduleFile;
	private final PanelServers servers;
	private final PanelDatabase database;
	private final PanelIni ini;
	private final String token;
	private final String authority;
	private final HttpServer http;
	private final java.util.concurrent.ScheduledExecutorService operations = Executors.newSingleThreadScheduledExecutor();
	private volatile Map<String, Object> job = Map.of("busy", false, "message", "");
	private volatile Properties schedule;

	private ControlPanel(Path root, Path state, int port) throws IOException
	{
		scheduleFile = state.resolve("schedule.properties");
		schedule = ControlPanelFiles.read(scheduleFile);
		servers = new PanelServers(root, state);
		database = new PanelDatabase(root);
		ini = new PanelIni(root);
		final byte[] random = new byte[32];
		new SecureRandom().nextBytes(random);
		token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
		http = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 16);
		authority = "127.0.0.1:" + http.getAddress().getPort();
		http.createContext("/", this::handle);
		http.setExecutor(Executors.newFixedThreadPool(4));
	}

	public static void main(String[] args) throws Exception
	{
		final Path root = Path.of(".").toRealPath();
		if (!Files.isRegularFile(root.resolve("start_game.bat")) || !Files.isRegularFile(root.resolve("start_login.bat")))
		{
			throw new IOException("Запустите панель из папки распакованного Windows-пакета.");
		}
		final Path state = root.resolve(ControlPanelFiles.DIRECTORY);
		Files.createDirectories(state);
		if (!Files.isDirectory(state, LinkOption.NOFOLLOW_LINKS) || !state.toRealPath().equals(state))
		{
			throw new IOException("Недопустимый путь runtime/control-panel.");
		}
		try (var lockFile = FileChannel.open(state.resolve("panel.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			var lock = lockFile.tryLock())
		{
			if (lock == null)
			{
				throw new IOException("Панель этой установки уже запущена.");
			}
			final int port = args.length == 0 ? 8787 : Integer.parseInt(args[0]);
			final ControlPanel panel = new ControlPanel(root, state, port);
			panel.http.start();
			panel.operations.scheduleWithFixedDelay(panel::scheduledBackup, 10, 30, TimeUnit.SECONDS);
			final URI url = URI.create("http://" + panel.authority + "/#" + panel.token);
			System.out.println("Панель L2Dex открывается по адресу " + url);
			if (!Arrays.asList(args).contains("--no-browser") && Desktop.isDesktopSupported()
				&& Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
			{
				try
				{
					Desktop.getDesktop().browse(url);
				}
				catch (IOException ignored)
				{
					System.out.println("Откройте выведенный адрес в браузере.");
				}
			}
			new java.util.concurrent.CountDownLatch(1).await();
		}
	}

	private void handle(HttpExchange request) throws IOException
	{
		try (request)
		{
			final String host = request.getRequestHeaders().getFirst("Host");
			final String origin = request.getRequestHeaders().getFirst("Origin");
			if (!authority.equals(host) || ((origin != null) && !origin.equals("http://" + authority)))
			{
				json(request, 403, Map.of("error", "Доступ разрешён только из локальной панели."));
				return;
			}
			final String path = request.getRequestURI().getRawPath();
			final String method = request.getRequestMethod();
			try
			{
				if (!path.startsWith("/api/"))
				{
					staticFile(request, path, method);
					return;
				}
				final String authorization = request.getRequestHeaders().getFirst("Authorization");
				if ((authorization == null) || !MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.UTF_8),
					authorization.getBytes(StandardCharsets.UTF_8)) || (method.equals("POST") && (origin == null)))
				{
					json(request, 401, Map.of("error", "Откройте адрес с ключом из окна запуска панели."));
					return;
				}
				if (method.equals("GET"))
				{
					get(request, path, parse(request.getRequestURI().getRawQuery()));
				}
				else if (method.equals("POST"))
				{
					post(request, path, form(request));
				}
				else
				{
					json(request, 405, Map.of("error", "Метод не поддерживается."));
				}
			}
			catch (IllegalArgumentException e)
			{
				json(request, 400, Map.of("error", e.getMessage() == null ? "Неверные параметры." : e.getMessage()));
			}
			catch (Exception e)
			{
				json(request, 503, Map.of("error", message(e)));
			}
		}
	}

	private void get(HttpExchange request, String path, Map<String, String> query) throws Exception
	{
		switch (path)
		{
			case "/api/status" -> json(request, 200, Map.of("servers", servers.status(), "job", job));
			case "/api/logs" -> json(request, 200, servers.logs(query.getOrDefault("role", ""), query.getOrDefault("level", "all")));
			case "/api/ini" -> json(request, 200, ini.read(query.getOrDefault("file", "")));
			case "/api/accounts" -> json(request, 200, database.accounts(query.getOrDefault("prefix", "")));
			case "/api/backups" -> json(request, 200, Map.of("files", database.list(), "schedule", schedule.getProperty("time", ""),
				"last", schedule.getProperty("last", ""), "result", schedule.getProperty("result", "")));
			default -> json(request, 404, Map.of("error", "Страница не найдена."));
		}
	}

	private void post(HttpExchange request, String path, Map<String, String> form) throws Exception
	{
		final String action = form.getOrDefault("action", "");
		switch (path)
		{
			case "/api/process" -> submit(() ->
			{
				servers.control(form.getOrDefault("role", ""), action);
				return "Команда сервера выполнена.";
			});
			case "/api/ini" ->
			{
				final String file = form.remove("file");
				final String version = form.remove("version");
				ini.save(file == null ? "" : file, version, form);
			}
			case "/api/accounts" -> submit(() ->
			{
				final String name = form.getOrDefault("login", "");
				if (action.equals("create"))
				{
					database.createAccount(name, form.getOrDefault("password", ""));
				}
				else
				{
					database.access(name, action, form.getOrDefault("access", ""));
				}
				return "Учётная запись обновлена.";
			});
			case "/api/backups" -> submit(() ->
			{
				if (action.equals("create"))
				{
					return "Копия сохранена: " + database.backup().getFileName();
				}
				if (action.equals("restore") && "restore".equals(form.get("confirm")))
				{
					database.restore(form.getOrDefault("file", ""), servers);
					return "База восстановлена.";
				}
				throw new IllegalArgumentException("Подтвердите восстановление выбранной копии.");
			});
			case "/api/schedule" -> saveSchedule(form.getOrDefault("time", ""));
			default ->
			{
				json(request, 404, Map.of("error", "Страница не найдена."));
				return;
			}
		}
		json(request, 200, Map.of("ok", true));
	}

	private synchronized void submit(Operation operation)
	{
		if (Boolean.TRUE.equals(job.get("busy")))
		{
			throw new IllegalArgumentException("Дождитесь завершения текущей операции.");
		}
		job = Map.of("busy", true, "message", "Выполняется операция…");
		operations.execute(() ->
		{
			try
			{
				job = Map.of("busy", false, "message", operation.run());
			}
			catch (Exception e)
			{
				job = Map.of("busy", false, "error", true, "message", message(e));
			}
		});
	}

	private synchronized void saveSchedule(String time) throws IOException
	{
		if (!time.isEmpty() && !time.matches("(?:[01]\\d|2[0-3]):[0-5]\\d"))
		{
			throw new IllegalArgumentException("Укажите время от 00:00 до 23:59 или оставьте поле пустым.");
		}
		final Properties next = new Properties();
		next.putAll(schedule);
		next.setProperty("time", time);
		ControlPanelFiles.write(scheduleFile, next);
		schedule = next;
	}

	private synchronized void scheduledBackup()
	{
		final String time = schedule.getProperty("time", "");
		final String today = LocalDate.now().toString();
		if (time.isEmpty() || today.equals(schedule.getProperty("last"))
			|| Boolean.TRUE.equals(job.get("busy")))
		{
			return;
		}
		if (!time.matches("(?:[01]\\d|2[0-3]):[0-5]\\d") || LocalTime.now().isBefore(LocalTime.parse(time)))
		{
			return;
		}
		submit(() ->
		{
			String result = "Готово.";
			try
			{
				return "Копия по расписанию сохранена: " + database.backup().getFileName();
			}
			catch (Exception e)
			{
				result = message(e);
				throw e;
			}
			finally
			{
				synchronized (this)
				{
					final Properties next = new Properties();
					next.putAll(schedule);
					next.setProperty("last", today);
					next.setProperty("result", result);
					schedule = next;
					ControlPanelFiles.write(scheduleFile, next);
				}
			}
		});
	}

	private static Map<String, String> form(HttpExchange request) throws IOException
	{
		final String type = request.getRequestHeaders().getFirst("Content-Type");
		if ((type == null) || !type.split(";", 2)[0].equals("application/x-www-form-urlencoded"))
		{
			throw new IllegalArgumentException("Неверный формат формы.");
		}
		final byte[] data = request.getRequestBody().readNBytes(MAX_FORM + 1);
		if (data.length > MAX_FORM)
		{
			throw new IllegalArgumentException("Форма слишком большая.");
		}
		return parse(new String(data, StandardCharsets.UTF_8));
	}

	static Map<String, String> parse(String data)
	{
		final Map<String, String> result = new LinkedHashMap<>();
		if (data == null || data.isEmpty())
		{
			return result;
		}
		if (data.length() > MAX_FORM)
		{
			throw new IllegalArgumentException("Слишком большой запрос.");
		}
		for (String pair : data.split("&"))
		{
			final String[] sides = pair.split("=", 2);
			final String key = URLDecoder.decode(sides[0], StandardCharsets.UTF_8);
			if (sides.length != 2 || key.isEmpty() || result.putIfAbsent(key, URLDecoder.decode(sides[1], StandardCharsets.UTF_8)) != null)
			{
				throw new IllegalArgumentException("Неверные или повторяющиеся параметры запроса.");
			}
		}
		return result;
	}

	private static void staticFile(HttpExchange request, String path, String method) throws IOException
	{
		final String type = switch (path)
		{
			case "/" -> "text/html";
			case "/panel.css" -> "text/css";
			case "/panel.js" -> "text/javascript";
			default -> "";
		};
		if (!method.equals("GET") || type.isEmpty())
		{
			json(request, 404, Map.of("error", "Страница не найдена."));
			return;
		}
		try (var input = ControlPanel.class.getResourceAsStream("/control-panel" + (path.equals("/") ? "/index.html" : path)))
		{
			if (input == null)
			{
				throw new IOException("Ресурсы интерфейса отсутствуют в архиве.");
			}
			respond(request, 200, type, input.readAllBytes());
		}
	}

	private static void json(HttpExchange request, int status, Object object) throws IOException
	{
		respond(request, status, "application/json", PanelJson.encode(object).getBytes(StandardCharsets.UTF_8));
	}

	private static void respond(HttpExchange request, int status, String type, byte[] data) throws IOException
	{
		final var headers = request.getResponseHeaders();
		headers.set("Content-Type", type + "; charset=utf-8");
		headers.set("Cache-Control", "no-store");
		headers.set("X-Content-Type-Options", "nosniff");
		headers.set("Referrer-Policy", "no-referrer");
		headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
		request.sendResponseHeaders(status, data.length);
		request.getResponseBody().write(data);
	}

	private static String message(Exception e)
	{
		if (e instanceof IllegalArgumentException || e instanceof IOException)
		{
			return e.getMessage() == null ? "Локальная операция завершилась ошибкой." : e.getMessage();
		}
		if (e instanceof java.sql.SQLException sql)
		{
			return "Ошибка MariaDB (код " + sql.getErrorCode() + "). Проверьте запуск базы и настройки установки.";
		}
		if (e instanceof java.util.concurrent.TimeoutException)
		{
			return "Сервер ещё завершает работу. Проверьте состояние и журнал.";
		}
		return "Локальная операция завершилась ошибкой.";
	}

	@FunctionalInterface
	private interface Operation
	{
		String run() throws Exception;
	}
}
