package org.l2jmobius.gameserver.network;

import java.util.regex.Pattern;

/** Checks textual commands before dispatch or logging. */
public final class ClientCommandInput
{
	private static final Pattern HERO_HISTORY = Pattern.compile("_(match|diary)\\?class=([0-9]{1,9})&page=([1-9][0-9]{0,8})");
	private ClientCommandInput()
	{
	}

	public static boolean isValid(String command)
	{
		return (command != null) && !command.isBlank() && command.chars().noneMatch(Character::isISOControl);
	}

	public static String adminName(String command)
	{
		if (!isValid(command) || !command.startsWith("admin_"))
		{
			return null;
		}
		final int space = command.indexOf(' ');
		final String name = space < 0 ? command : command.substring(0, space);
		return name.length() > "admin_".length() ? name : null;
	}

	public static HeroHistory heroHistory(String command)
	{
		if (command == null)
		{
			return null;
		}
		final var match = HERO_HISTORY.matcher(command);
		return match.matches() ? new HeroHistory(match.group(1).equals("match"), Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3))) : null;
	}

	public static int historyPageStart(int page, int perPage, int entries)
	{
		final long start = ((long) page - 1) * perPage;
		return ((start < 0) || (start >= Math.max(1, entries))) ? -1 : (int) start;
	}

	public record HeroHistory(boolean fights, int classId, int page)
	{
	}
}
