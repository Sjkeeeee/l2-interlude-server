package org.l2jmobius.tools.controlpanel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.ControlPanelFiles;

final class PanelDatabase
{
	private static final String SCHEMA = "l2jmobiusinterlude";
	private static final Pattern LOGIN = Pattern.compile("[A-Za-z0-9]{3,14}");
	private static final Pattern PASSWORD = Pattern.compile("[!-~]{8,16}");
	private static final Pattern DUMP = Pattern.compile("l2jmobiusinterlude_\\d{8}_\\d{6}(?:_[0-9a-f]{32})?\\.sql");
	private final Path root;
	private final Path backups;

	PanelDatabase(Path root)
	{
		this.root = root;
		backups = root.resolve("backup");
	}

	List<Map<String, Object>> accounts(String term) throws Exception
	{
		if (!term.matches("[A-Za-z0-9]{0,14}"))
		{
			throw new IllegalArgumentException("Поиск по началу логина: латиница и цифры, до 14 символов.");
		}
		final List<Map<String, Object>> accounts = new ArrayList<>();
		verifyLocal();
		try (Connection connection = connection(SCHEMA, false);
			var statement = connection.prepareStatement("SELECT login, accessLevel FROM accounts WHERE login LIKE ? ORDER BY login LIMIT 100"))
		{
			statement.setString(1, term.toLowerCase(Locale.ROOT) + "%");
			try (var rows = statement.executeQuery())
			{
				while (rows.next())
				{
					accounts.add(Map.of("login", rows.getString(1), "access", rows.getInt(2)));
				}
			}
		}
		return accounts;
	}

	void createAccount(String name, String password) throws Exception
	{
		if (!LOGIN.matcher(name).matches() || !PASSWORD.matcher(password).matches())
		{
			throw new IllegalArgumentException("Логин: 3–14 латинских букв или цифр. Пароль: 8–16 печатных символов ASCII без пробела.");
		}
		verifyLocal();
		try (Connection connection = connection(SCHEMA, false);
			var statement = connection.prepareStatement("INSERT INTO accounts (login, password, accessLevel) VALUES (?, ?, 0)"))
		{
			statement.setString(1, name.toLowerCase(Locale.ROOT));
			statement.setString(2, passwordHash(password));
			statement.executeUpdate();
		}
		catch (SQLException e)
		{
			if (e.getErrorCode() == 1062)
			{
				throw new IllegalArgumentException("Аккаунт с таким логином уже существует.");
			}
			throw e;
		}
	}

	void access(String name, String action, String value) throws Exception
	{
		final int access;
		try
		{
			access = switch (action)
			{
				case "ban" -> -1;
				case "unban" -> 0;
				case "access" -> Integer.parseInt(value);
				default -> throw new IllegalArgumentException("Неизвестное действие с аккаунтом.");
			};
		}
		catch (NumberFormatException e)
		{
			throw new IllegalArgumentException("Уровень доступа должен быть целым числом от 0 до 127.");
		}
		if (!name.matches("[!-~]{1,45}") || (access > 127) || ((access < 0) && !action.equals("ban")))
		{
			throw new IllegalArgumentException("Проверьте логин и уровень доступа (0–127).");
		}
		verifyLocal();
		try (Connection connection = connection(SCHEMA, false);
			var statement = connection.prepareStatement("UPDATE accounts SET accessLevel = ? WHERE login = ?"))
		{
			statement.setInt(1, access);
			statement.setString(2, name.toLowerCase(Locale.ROOT));
			if (statement.executeUpdate() == 0)
			{
				throw new IllegalArgumentException("Аккаунт не найден.");
			}
		}
	}

	List<Map<String, Object>> list() throws IOException
	{
		final List<Map<String, Object>> result = new ArrayList<>();
		if (!Files.isDirectory(backups, LinkOption.NOFOLLOW_LINKS))
		{
			return result;
		}
		try (var files = Files.list(backups))
		{
			for (Path file : files.filter(path -> DUMP.matcher(path.getFileName().toString()).matches())
				.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
				.sorted(Comparator.comparing((Path path) -> path.toFile().lastModified()).reversed()).toList())
			{
				result.add(Map.of("name", file.getFileName().toString(), "size", Files.size(file),
					"modified", Instant.ofEpochMilli(file.toFile().lastModified()).toString()));
			}
		}
		return result;
	}

	Path backup() throws Exception
	{
		verifyLocal();
		final String output = execute(root, List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
			"-File", root.resolve("backup_db.ps1").toString()), null, 1800);
		final String prefix = "Backup saved to ";
		final String name = output.lines().filter(line -> line.startsWith(prefix))
			.map(line -> line.substring(Math.max(line.lastIndexOf('/'), line.lastIndexOf('\\')) + 1).strip())
			.findFirst().orElse("");
		return dump(name);
	}

	void restore(String name, PanelServers servers) throws Exception
	{
		servers.requireStopped();
		verifyLocal();
		final Path selected = dump(name);
		final Path work = Files.createTempDirectory(backups, ".restore-");
		final Path incoming = work.resolve("incoming.sql");
		final Path recovery = work.resolve("recovery.sql");
		boolean keepRecovery = false;
		try
		{
			Files.copy(selected, incoming);
			final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
			final String staging = "panel_stage_" + suffix;
			final String previous = "panel_previous_" + suffix;
			final String user = "panel_" + suffix;
			final String password = UUID.randomUUID().toString();
			try (Connection connection = connection("", true, 300000); Statement sql = connection.createStatement())
			{
				final Set<String> original = tables(connection, SCHEMA);
				try
				{
					createSchema(sql, staging);
					sql.executeUpdate("CREATE USER '" + user + "'@'127.0.0.1' IDENTIFIED BY '" + password + "'");
					grant(sql, staging, user);
					importDump(staging, user, password, incoming);
					final Set<String> validated = tables(connection, staging);
					if (!validated.containsAll(original) || !validated.containsAll(Set.of("accounts", "characters", "gameservers", "items")))
					{
						throw new IllegalArgumentException("В копии отсутствуют обязательные таблицы. База не изменена.");
					}
					Files.copy(backup(), recovery);
					servers.requireStopped();
					verifyLocal();
					createSchema(sql, previous);
					sql.executeUpdate("SET SESSION lock_wait_timeout = 30");
					keepRecovery = true;
					try
					{
						sql.executeUpdate(rename(original, validated, previous, staging));
						if (!tables(connection, SCHEMA).equals(validated) || !tables(connection, previous).equals(original))
						{
							throw new IOException("В восстановленной базе отличается набор таблиц.");
						}
						keepRecovery = false;
					}
					catch (Exception failure)
					{
						throw new IOException("Замена таблиц не подтверждена. Схемы " + previous + " и " + staging
							+ " сохранены. Страховочная копия находится в " + root.relativize(recovery), failure);
					}
				}
				finally
				{
					cleanRestore(user, staging, previous, keepRecovery);
				}
			}
		}
		finally
		{
			Files.deleteIfExists(incoming);
			if (!keepRecovery)
			{
				Files.deleteIfExists(recovery);
				Files.deleteIfExists(work);
			}
		}
	}

	static String rename(Set<String> original, Set<String> validated, String previous, String staging)
	{
		final List<String> moves = new ArrayList<>();
		for (String table : original)
		{
			moves.add(qualified(SCHEMA, table) + " TO " + qualified(previous, table));
		}
		for (String table : validated)
		{
			moves.add(qualified(staging, table) + " TO " + qualified(SCHEMA, table));
		}
		return "RENAME TABLE " + String.join(", ", moves);
	}

	private static String qualified(String schema, String table)
	{
		if (!schema.matches("[A-Za-z0-9_]{1,64}") || !table.matches("[A-Za-z0-9_]{1,64}"))
		{
			throw new IllegalArgumentException("Неизвестный формат имени таблицы или схемы.");
		}
		return "`" + schema + "`.`" + table + "`";
	}

	private void cleanRestore(String user, String staging, String previous, boolean keepRecovery) throws Exception
	{
		try (Connection connection = connection("", true, 300000); Statement sql = connection.createStatement())
		{
			sql.executeUpdate("DROP USER IF EXISTS '" + user + "'@'127.0.0.1'");
			if (!keepRecovery)
			{
				sql.executeUpdate("DROP DATABASE IF EXISTS `" + staging + "`");
				sql.executeUpdate("DROP DATABASE IF EXISTS `" + previous + "`");
			}
		}
		catch (SQLException cleanup)
		{
			System.err.println("Не удалось очистить временные данные восстановления. Код MariaDB: " + cleanup.getErrorCode());
		}
	}

	private static void createSchema(Statement sql, String schema) throws SQLException
	{
		sql.executeUpdate("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
	}

	private static void grant(Statement sql, String schema, String user) throws SQLException
	{
		sql.executeUpdate("GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, ALTER, INDEX, LOCK TABLES ON `"
			+ schema.replace("_", "\\_") + "`.* TO '" + user + "'@'127.0.0.1'");
	}

	private static Set<String> tables(Connection connection, String schema) throws SQLException
	{
		final Set<String> tables = new TreeSet<>();
		try (var statement = connection.prepareStatement("SELECT table_name, table_type, engine FROM information_schema.tables WHERE table_schema = ?"))
		{
			statement.setString(1, schema);
			try (var rows = statement.executeQuery())
			{
				while (rows.next())
				{
					if (!"BASE TABLE".equals(rows.getString(2)) || !"InnoDB".equalsIgnoreCase(rows.getString(3)))
					{
						throw new IllegalArgumentException("Для восстановления панели нужны обычные таблицы InnoDB.");
					}
					tables.add(rows.getString(1));
				}
			}
		}
		try (var statement = connection.prepareStatement("""
			SELECT 1 FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA = ? OR UNIQUE_CONSTRAINT_SCHEMA = ?
			UNION ALL SELECT 1 FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = ? LIMIT 1
			"""))
		{
			statement.setString(1, schema);
			statement.setString(2, schema);
			statement.setString(3, schema);
			try (var rows = statement.executeQuery())
			{
				if (rows.next())
				{
					throw new IllegalArgumentException("Восстановление схемы с триггерами или внешними ключами требует ручного переноса.");
				}
			}
		}
		return tables;
	}

	private void importDump(String schema, String user, String password, Path file) throws Exception
	{
		execute(root, List.of(root.resolve("runtime/mariadb/bin/mariadb.exe").toString(), "--no-defaults",
			"--protocol=tcp", "--host=127.0.0.1", "--port=" + port(), "--user=" + user, "--binary-mode",
			"--local-infile=0", "--default-character-set=utf8mb4", schema), file, 1800, Map.of("MYSQL_PWD", password), true);
	}

	private Path dump(String name) throws IOException
	{
		if (!DUMP.matcher(name).matches())
		{
			throw new IllegalArgumentException("Выберите резервную копию из списка.");
		}
		final Path file = backups.resolve(name);
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !file.toRealPath().equals(file) || (Files.size(file) == 0))
		{
			throw new IllegalArgumentException("Резервная копия недоступна.");
		}
		return file;
	}

	private void verifyLocal() throws Exception
	{
		try (Connection connection = connection("", true); Statement statement = connection.createStatement();
			var result = statement.executeQuery("SELECT @@datadir"))
		{
			if (!result.next() || !Path.of(result.getString(1)).toRealPath().equals(root.resolve("runtime/data").toRealPath()))
			{
				throw new IllegalArgumentException("Подключена чужая MariaDB. Нужна база из runtime/data этой установки.");
			}
		}
	}

	private Connection connection(String schema, boolean rootUser) throws Exception
	{
		return connection(schema, rootUser, 10000);
	}

	private Connection connection(String schema, boolean rootUser, int timeoutMillis) throws Exception
	{
		final Properties options = new Properties();
		final Path admin = root.resolve("runtime/db-admin.cnf");
		final Properties config = rootUser ? (Files.isRegularFile(admin) ? ControlPanelFiles.read(admin) : new Properties())
			: ControlPanelFiles.read(root.resolve("login/config/Database.ini"));
		options.setProperty("user", rootUser ? "root" : config.getProperty("Login", ""));
		options.setProperty("password", config.getProperty(rootUser ? "password" : "Password", ""));
		options.setProperty("connectTimeout", "3000");
		options.setProperty("socketTimeout", Integer.toString(timeoutMillis));
		options.setProperty("sslMode", "DISABLED");
		options.setProperty("allowPublicKeyRetrieval", "true");
		return DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + port() + "/" + schema, options);
	}

	private int port() throws IOException
	{
		final Path path = root.resolve("runtime/db.port");
		final String port = Files.exists(path) ? Files.readString(path).strip() : "3306";
		PanelIni.validate("DatabasePort", "port", port);
		return Integer.parseInt(port);
	}

	static String passwordHash(String password) throws Exception
	{
		return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(password.getBytes(StandardCharsets.UTF_8)));
	}

	static String execute(Path root, List<String> command, Path input, int timeoutSeconds) throws Exception
	{
		return execute(root, command, input, timeoutSeconds, Map.of(), true);
	}

	static void executeDetached(Path root, List<String> command, int timeoutSeconds) throws Exception
	{
		execute(root, command, null, timeoutSeconds, Map.of(), false);
	}

	private static String execute(Path root, List<String> command, Path input, int timeoutSeconds, Map<String, String> environment, boolean capture) throws Exception
	{
		final Path output = capture ? Files.createTempFile(root.resolve(ControlPanelFiles.DIRECTORY), "process-", ".tmp") : null;
		try
		{
			final ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile())
				.redirectErrorStream(true).redirectOutput(capture ? ProcessBuilder.Redirect.to(output.toFile()) : ProcessBuilder.Redirect.DISCARD);
			if (input != null)
			{
				builder.redirectInput(input.toFile());
			}
			builder.environment().remove("MYSQL_PWD");
			builder.environment().putAll(environment);
			final Process process = builder.start();
			try
			{
				if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS))
				{
					throw new IOException("Истекло время ожидания внешней команды.");
				}
				if (process.exitValue() != 0)
				{
					throw new IOException("Ошибка внешней команды (код " + process.exitValue() + ").");
				}
			}
			finally
			{
				if (process.isAlive())
				{
					process.descendants().forEach(ProcessHandle::destroyForcibly);
					process.destroyForcibly();
				}
			}
			if (capture)
			{
				try (var stream = Files.newInputStream(output))
				{
					return new String(stream.readNBytes(64 * 1024), StandardCharsets.UTF_8);
				}
			}
			return "";
		}
		finally
		{
			if (capture)
			{
				Files.deleteIfExists(output);
			}
		}
	}
}
