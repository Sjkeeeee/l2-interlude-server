package org.l2jmobius.gameserver.network.clientpackets;

import java.util.concurrent.TimeUnit;

import org.l2jmobius.gameserver.entity.item.enchant.EnchantResultType;
import org.l2jmobius.gameserver.handler.AdminConfirmation;
import org.l2jmobius.gameserver.network.ClientCommandInput;

final class ClientSecurityChecks
{
	public static void main(String[] args)
	{
		check(ClientCommandInput.isValid("npc_42_chat 0"), "Обычная команда NPC");
		check(!ClientCommandInput.isValid("строка\nв журнале"), "Управляющие символы отклонены");
		check("admin_help".equals(ClientCommandInput.adminName("admin_help example")), "Разбор имени админ-команды");
		check(ClientCommandInput.adminName("admin_") == null, "Пустое имя команды");
		final var history = ClientCommandInput.heroHistory("_match?class=88&page=2");
		check(history.fights() && (history.classId() == 88) && (history.page() == 2), "Штатная страница истории");
		check(ClientCommandInput.historyPageStart(2, 20, 30) == 20
			&& ClientCommandInput.historyPageStart(0, 20, 30) == -1
			&& ClientCommandInput.historyPageStart(Integer.MAX_VALUE, 20, 30) == -1, "Границы истории");

		final AdminConfirmation confirmation = new AdminConfirmation();
		final int first = confirmation.request("admin_example a", 100);
		final int second = confirmation.request("admin_example b", 110);
		check(AdminConfirmation.isRequestId(second), "ID относится к админ-подтверждениям");
		check(confirmation.answer(first, 1, 115) == null, "Предыдущий запрос не подтверждает новую команду");
		check(confirmation.answer(second, 2, 115) == null, "Ответ вне протокола отклонён");
		check("admin_example b".equals(confirmation.answer(second, 1, 115)), "Совпавшее подтверждение выполняется один раз");
		check(confirmation.answer(second, 1, 116) == null, "Повтор подтверждения отклонён");
		final int expired = confirmation.request("admin_example c", 120);
		check(confirmation.answer(expired, 1, 120 + TimeUnit.MILLISECONDS.toNanos(AdminConfirmation.TIMEOUT_MILLIS)) == null,
			"Просроченное подтверждение отклонено");

		check(SendWareHouseDepositList.unusedFee(90, 30, 2) == 30, "Склад удерживает пошлину только за два внесения");
		check(SendWareHouseDepositList.unusedFee(90, 30, 0) == 90, "Полный отказ склада не удерживает пошлину");
		check(SendWareHouseDepositList.unusedFee(90, 30, 3) == 0, "Обычная пошлина сохранена");
		check(MultiSellChoose.hasAllIngredients(3, 3) && !MultiSellChoose.hasAllIngredients(3, 2), "Мультиселл требует весь набор");
		check(!RequestEnchantItem.hasEnchantOutcome(EnchantResultType.ERROR)
			&& RequestEnchantItem.hasEnchantOutcome(EnchantResultType.SUCCESS)
			&& RequestEnchantItem.hasEnchantOutcome(EnchantResultType.FAILURE), "При ошибке свиток не оплачивается");
		System.out.println("Проверки обработчиков и подтверждений пройдены.");
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}
}
