package org.l2jmobius.gameserver.mechanics.siege.clanhalls;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Verifies the production delay calculation and that every empty-siege cancel path
 * reopens registration through the shared engine helper. Not siege combat.
 * Run from the repository root so the conquerable hall scripts can be read.
 */
public final class ClanHallScheduleSmoke
{
	private static final String[] HALL_SCRIPTS =
	{
		"BanditStronghold/BanditStronghold.java",
		"WildBeastReserve/WildBeastReserve.java",
		"RainbowSpringsChateau/RainbowSpringsChateau.java",
	};
	
	public static void main(String[] args) throws Exception
	{
		final long now = 1797448000000L;
		check(now + 3_720_000L, now, 120_000L);
		check(now + 3_600_000L, now, 1L);
		check(now + 1_000L, now, 1L);
		System.out.println("Clan hall preparation delay: 3/3 PASS");
		
		final Method helper = ClanHallSiegeEngine.class.getDeclaredMethod("reopenRegistration");
		if (!Modifier.isProtected(helper.getModifiers()) || Modifier.isStatic(helper.getModifiers()))
		{
			throw new AssertionError("reopenRegistration must be a protected instance method");
		}
		final Path scripts = Path.of("L2J_Mobius_CT_0_Interlude", "dist", "game", "data", "scripts", "conquerablehalls");
		for (String script : HALL_SCRIPTS)
		{
			final String cancelBranch = cancelBranch(Files.readString(scripts.resolve(script)));
			if (!cancelBranch.contains("reopenRegistration();"))
			{
				throw new AssertionError(script + ": empty-siege cancel does not reopen registration");
			}
			if (cancelBranch.contains("WAITING_BATTLE"))
			{
				throw new AssertionError(script + ": empty-siege cancel leaves WAITING_BATTLE");
			}
		}
		System.out.println("Clan hall registration reopened after empty cancel: " + HALL_SCRIPTS.length + "/" + HALL_SCRIPTS.length + " PASS");
	}
	
	/** Text of startSiege() from its cancel condition up to the early return. */
	private static String cancelBranch(String source)
	{
		final int start = source.indexOf("public void startSiege()");
		final int end = source.indexOf("return;", start);
		if ((start < 0) || (end < 0))
		{
			throw new AssertionError("startSiege cancel branch not found");
		}
		return source.substring(start, end);
	}
	
	private static void check(long nextSiege, long now, long expected)
	{
		final long actual = ClanHallSiegeEngine.preparationDelay(nextSiege, now);
		if (actual != expected)
		{
			throw new AssertionError("Expected " + expected + ", got " + actual);
		}
	}
}
