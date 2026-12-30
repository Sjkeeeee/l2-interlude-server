package org.l2jmobius.gameserver.network.holders;

import java.util.ArrayList;
import java.util.List;

final class TradeRollbackChecks
{
	public static void main(String[] args)
	{
		final TradeRollback rollback = new TradeRollback();
		final List<Integer> reversed = new ArrayList<>();
		final int[] balance = { 7, 3 };
		balance[0] -= 2;
		balance[1] += 2;
		rollback.record(() ->
		{
			balance[0] += 2;
			balance[1] -= 2;
			reversed.add(1);
			return true;
		});
		balance[0] -= 1;
		balance[1] += 1;
		rollback.record(() ->
		{
			balance[0]++;
			balance[1]--;
			reversed.add(2);
			return true;
		});
		check(rollback.restore() && (balance[0] == 7) && (balance[1] == 3) && reversed.equals(List.of(2, 1)),
			"Восстановление исходных остатков в обратном порядке");
		rollback.record(() ->
		{
			reversed.add(3);
			return true;
		});
		rollback.record(() -> false);
		check(!rollback.restore() && reversed.equals(List.of(2, 1, 3)), "Ошибка одного возврата не останавливает другие");
		System.out.println("Возврат предметов при отказе обмена проверен.");
	}

	private static void check(boolean condition, String description)
	{
		if (!condition)
		{
			throw new AssertionError(description);
		}
	}
}
