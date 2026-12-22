import org.l2jmobius.gameserver.custom.phantom.ai.PhantomCombatReceipt;

public final class PhantomPhase14CombatReceiptTest
{
	private static int checks;

	private static void check(boolean ok, String name)
	{
		if (!ok)
		{
			throw new AssertionError(name);
		}
		checks++;
		System.out.println("PASS: " + name);
	}

	public static void main(String[] args)
	{
		final long now = 5000;
		final var a = new PhantomCombatReceipt(11, new int[] {30, 31}, "WARRIOR", "native_hit", "PVE", now);
		check(a.damage(11, 30, 0, now + 50) == null && a.kill(11, now + 100) == null, "requested or blocked cast cannot earn combat reward");
		check(a.damage(13, 30, 90, now + 110) == null && a.damage(11, 99, 90, now + 120) == null, "other target or unassociated skill is not evidence");
		final var outcome = a.damage(11, 31, 90, now + 130);
		check(outcome != null && "native_hit".equals(outcome.rule()), "synchronous kill can be reported before the final HP delta");
		check(a.kill(11, now + 140) == null && a.damage(11, 31, 5, now + 150) == null, "receipt is consumed only once");
		final var b = new PhantomCombatReceipt(12, new int[] {40}, "MAGE", "damage", "PVE", now);
		check(b.damage(12, 40, 100, now + 100) == null && b.kill(13, now + 200) == null, "damage without a matching native kill yields nothing");
		check(b.kill(12, now + 400) != null, "damage before kill also qualifies");
		final var late = new PhantomCombatReceipt(14, new int[] {40}, "MAGE", "damage", "PVE", now);
		check(late.damage(14, 40, 10, now + 100) == null && late.kill(14, now + 15_001) == null, "prior encounter ages out");
		System.out.println("Phase 14 combat receipt: " + checks + " passed, 0 failed");
	}
}
