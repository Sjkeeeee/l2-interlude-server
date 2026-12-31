package org.l2jmobius.tools.controlpanel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class PanelChecks
{
	public static void main(String[] args) throws Exception
	{
		final Path root = Files.createTempDirectory("panel-check").toRealPath();
		final Path directory = Files.createDirectories(root.resolve("game/config"));
		final Path source = directory.resolve("Rates.ini");
		final Path backup = directory.resolve("Rates.ini.bak");
		final String text = "# Опыт\r\nRateXp = 1\r\nEnabled = False\r\nGrokApiKey = private\r\nOther = words\\\r\n    continued\r\n";
		try
		{
			Files.writeString(source, text);
			final PanelIni ini = new PanelIni(root);
			final var config = ini.read("rates");
			final String revision = (String) config.get("version");
			check(!config.toString().contains("private"), "Редактор не выдаёт значение ключа");
			check(!config.toString().contains("continued"), "Многострочные параметры скрыты");
			rejects(() -> ini.save("rates", revision, Map.of("GrokApiKey", "new")));
			rejects(() -> ini.save("rates", revision, Map.of("RateXp", "-7")));
			rejects(() -> ini.save("rates", "old", Map.of("RateXp", "3")));
			rejects(() -> ini.save("rates", revision, Map.of("Enabled", "True\nTest = False")));
			rejects(() -> PanelIni.validate("LoginPort", "port", "65536"));
			rejects(() -> ControlPanel.parse("role=login&role=game"));
			ini.save("rates", revision, Map.of("RateXp", "3", "Enabled", "True"));
			check(Files.readString(source).equals(text.replace(" = 1", " = 3").replace(" = False", " = True")), "Сохранены CRLF и комментарии");
			check(Files.readString(backup).equals(text), "Копия содержит исходный файл");
			final String log = "обрывок\n[01] INFO: запись\n[02] WARNING: предупреждение\nстрока стека\n[03] SEVERE: ошибка";
			check(PanelServers.filterLog(log, true, "WARNING").equals(List.of("[02] WARNING: предупреждение", "строка стека")), "Фильтр WARNING");
			check(PanelServers.filterLog(log, true, "SEVERE").equals(List.of("[03] SEVERE: ошибка")), "Фильтр SEVERE");
			check(PanelJson.encode(Map.of("test", "\"\n")).equals("{\"test\":\"\\\"\\u000a\"}"), "Экранирование JSON");
			check(PanelDatabase.passwordHash("abc").equals("qZk+NkcGgWq6PiVxeFDCbJzQ2J0="), "Хеш совместим с LoginServer");
			check(PanelDatabase.rename(java.util.Set.of("accounts"), java.util.Set.of("accounts"), "old_data", "stage").equals(
				"RENAME TABLE `l2jmobiusinterlude`.`accounts` TO `old_data`.`accounts`, `stage`.`accounts` TO `l2jmobiusinterlude`.`accounts`"),
				"Восстановление меняет штатные и подготовленные таблицы одной командой");
			System.out.println("Проверки панели пройдены.");
		}
		finally
		{
			Files.deleteIfExists(backup);
			Files.deleteIfExists(source);
			Files.deleteIfExists(directory);
			Files.deleteIfExists(directory.getParent());
			Files.deleteIfExists(root);
		}
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}

	private static void rejects(Check test) throws Exception
	{
		try
		{
			test.run();
			throw new AssertionError("Ожидался отказ валидации");
		}
		catch (IllegalArgumentException expected)
		{
		}
	}

	@FunctionalInterface
	private interface Check
	{
		void run() throws Exception;
	}
}
