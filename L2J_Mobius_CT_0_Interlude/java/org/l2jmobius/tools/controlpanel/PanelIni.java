package org.l2jmobius.tools.controlpanel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.ControlPanelFiles;

final class PanelIni
{
	private static final Map<String, String> FILES = Map.of(
		"rates", "game/config/Rates.ini", "game", "game/config/Server.ini",
		"login", "login/config/Server.ini", "phantom", "game/config/Custom/Phantom.ini");
	private static final Pattern ENTRY = Pattern.compile("^(\\s*[\\w.]+\\s*=\\s*)(.*)$");
	private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");
	private static final Map<String, String> DESCRIPTIONS = Map.ofEntries(
		Map.entry("RateXp", "Опыт за убийство мобов"), Map.entry("RateSp", "Очки умений за убийство мобов"),
		Map.entry("RatePartyXp", "Опыт в группе"), Map.entry("RatePartySp", "Очки умений в группе"),
		Map.entry("RateQuestRewardXP", "Опыт за квесты"), Map.entry("RateQuestRewardSP", "Очки умений за квесты"),
		Map.entry("RateQuestRewardAdena", "Адена за квесты"), Map.entry("LoginHost", "Адрес связи с LoginServer"),
		Map.entry("LoginPort", "Внутренний порт связи LoginServer и GameServer"),
		Map.entry("LoginserverPort", "Порт входа игрового клиента"), Map.entry("GameserverPort", "Порт игрового мира"),
		Map.entry("LoginserverHostname", "Адрес привязки порта входа"), Map.entry("GameserverHostname", "Адрес привязки игрового порта"),
		Map.entry("LoginHostname", "Адрес привязки внутреннего порта"), Map.entry("MaximumOnlineUsers", "Лимит игроков"),
		Map.entry("AcceptNewGameServer", "Разрешить автоматическую регистрацию GameServer"),
		Map.entry("AutoCreateAccounts", "Создавать аккаунт при первом входе"),
		Map.entry("AllowedProtocolRevisions", "Разрешённые версии игрового протокола через запятую"),
		Map.entry("Enabled", "Включить фантомов"), Map.entry("MaxCount", "Максимум одновременно активных фантомов"),
		Map.entry("AutoSpawnCount", "Число фантомов при штатном запуске"),
		Map.entry("StrictX1Economy", "Применять ограничения экономики x1 для фантомов"));
	private final Path root;

	PanelIni(Path root)
	{
		this.root = root;
	}

	Map<String, Object> read(String id) throws IOException
	{
		final String source = Files.readString(path(id), StandardCharsets.UTF_8);
		final List<Map<String, Object>> fields = new ArrayList<>();
		entries(source).forEach((name, entry) -> fields.add(Map.of("name", name, "value", entry.value(),
			"description", DESCRIPTIONS.getOrDefault(name, description(name, entry.type())), "type", entry.type(),
			"comment", entry.comment())));
		return Map.of("version", hash(source), "fields", fields);
	}

	synchronized void save(String id, String version, Map<String, String> changes) throws IOException
	{
		final Path path = path(id);
		final String source = Files.readString(path, StandardCharsets.UTF_8);
		if (!hash(source).equals(version))
		{
			throw new IllegalArgumentException("Файл изменился. Откройте его снова перед сохранением.");
		}
		final Map<String, Entry> entries = entries(source);
		for (var change : changes.entrySet())
		{
			final Entry entry = entries.get(change.getKey());
			if (entry == null)
			{
				throw new IllegalArgumentException("Поле недоступно для редактирования.");
			}
			validate(change.getKey(), entry.type(), change.getValue());
		}
		final StringBuilder result = new StringBuilder(source);
		entries.entrySet().stream().filter(entry -> changes.containsKey(entry.getKey()))
			.sorted((a, b) -> Integer.compare(b.getValue().start(), a.getValue().start()))
			.forEach(entry -> result.replace(entry.getValue().start(), entry.getValue().end(), changes.get(entry.getKey())));
		if (!source.contentEquals(result))
		{
			ControlPanelFiles.atomicWrite(path.resolveSibling(path.getFileName() + ".bak"), source);
			ControlPanelFiles.atomicWrite(path, result.toString());
		}
	}

	private Path path(String id) throws IOException
	{
		final String relative = FILES.get(id);
		if (relative == null)
		{
			throw new IllegalArgumentException("Неизвестный файл конфигурации.");
		}
		final Path path = root.resolve(relative);
		if (!path.toRealPath().equals(path))
		{
			throw new IOException("Неподдерживаемый путь файла настроек.");
		}
		return path;
	}

	private static Map<String, Entry> entries(String source)
	{
		final Map<String, Entry> result = new LinkedHashMap<>();
		final List<String> duplicateNames = new ArrayList<>();
		final StringBuilder comments = new StringBuilder();
		boolean continuation = false;
		final Matcher lines = Pattern.compile("[^\\r\\n]+").matcher(source);
		while (lines.find())
		{
			final String line = lines.group();
			final boolean continued = continuation;
			int slashes = 0;
			for (int i = line.length() - 1; (i >= 0) && (line.charAt(i) == '\\'); i--)
			{
				slashes++;
			}
			continuation = (slashes % 2) == 1;
			final String trimmed = line.strip();
			if (trimmed.startsWith("#") && !trimmed.startsWith("# ---") && !continued)
			{
				if (comments.length() < 500)
				{
					comments.append(trimmed.substring(1).strip()).append(' ');
				}
				continuation = false;
				continue;
			}
			final Matcher match = ENTRY.matcher(line);
			if (match.matches())
			{
				final String name = match.group(1).split("=", 2)[0].strip();
				final String value = match.group(2).stripTrailing();
				final String folded = name.toLowerCase(Locale.ROOT);
				if (!continued && !continuation && !folded.matches(".*(password|secret|apikey|token|privatekey|credential|hexid).*"))
				{
					if (result.putIfAbsent(name, new Entry(lines.start() + match.start(2), lines.start() + match.start(2) + value.length(),
						value, type(name, value), comments.toString().strip())) != null)
					{
						duplicateNames.add(name);
					}
				}
			}
			comments.setLength(0);
		}
		duplicateNames.forEach(result::remove);
		return result;
	}

	private static String type(String name, String value)
	{
		if (name.endsWith("Port"))
		{
			return "port";
		}
		if (name.equals("AllowedProtocolRevisions"))
		{
			return "protocols";
		}
		if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false"))
		{
			return "boolean";
		}
		if (NUMBER.matcher(value).matches())
		{
			return name.startsWith("Rate") || name.endsWith("Multiplier") || value.contains(".") ? "number" : "integer";
		}
		return "text";
	}

	private static String description(String name, String type)
	{
		final String valueType = switch (type)
		{
			case "boolean" -> "Включение или отключение";
			case "integer", "number", "port" -> "Числовое значение";
			default -> "Значение";
		};
		return valueType + " параметра " + name;
	}

	static void validate(String name, String type, String value)
	{
		boolean valid = (value.length() <= 4096) && value.chars().noneMatch(Character::isISOControl) && !value.endsWith("\\");
		if (valid)
		{
			try
			{
				valid = switch (type)
				{
					case "boolean" -> value.equals("True") || value.equals("False");
					case "port" -> value.matches("\\d{1,5}") && (Integer.parseInt(value) > 0) && (Integer.parseInt(value) <= 65535);
					case "protocols" -> value.matches("\\d{1,5}(?:\\s*,\\s*\\d{1,5})*");
					case "integer" -> value.matches("-?\\d{1,10}") && (Integer.parseInt(value) >= -1);
					case "number" -> NUMBER.matcher(value).matches() && Float.isFinite(Float.parseFloat(value))
						&& (Float.parseFloat(value) >= (name.equals("RateKarmaLost") ? -1 : 0));
					default -> !name.toLowerCase(Locale.ROOT).endsWith("hostname") && !name.equals("LoginHost")
						|| value.matches("[a-zA-Z0-9.:%_\\-]+");
				};
			}
			catch (NumberFormatException ignored)
			{
				valid = false;
			}
		}
		if (!valid)
		{
			throw new IllegalArgumentException("Недопустимое значение параметра " + name + ".");
		}
	}

	private static String hash(String data)
	{
		try
		{
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e)
		{
			throw new IllegalStateException(e);
		}
	}

	private record Entry(int start, int end, String value, String type, String comment)
	{
	}
}
