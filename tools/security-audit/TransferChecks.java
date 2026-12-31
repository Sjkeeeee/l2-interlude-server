package org.l2jmobius.gameserver.entity.itemcontainer;

final class TransferChecks
{
	public static void main(String[] args)
	{
		check(ItemContainer.transferCount(5, 7, true) == 5, "Перевод согласованного числа предметов");
		check(ItemContainer.transferCount(5, 4, true) == 0, "Нехватка отменяет точный перевод");
		check(ItemContainer.transferCount(5, 4, false) == 4, "Прочие вызовы сохраняют частичную выдачу");
		check(ItemContainer.transferCount(-1, 4, true) == 0, "Недопустимое количество отклоняется");
		System.out.println("Точный перевод предметов проверен.");
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}
}
