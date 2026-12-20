package handlers.chat.commands.voiced;

import java.net.InetAddress;
import java.util.HashSet;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

public final class PlayerMenu implements IVoicedCommandHandler
{
	private static final String[] COMMANDS = { "menu" };
	private record Online(int ips, int characters, int unknown, int traders) { }

	private static Online online()
	{
		final Set<InetAddress> addresses = new HashSet<>();
		int characters = 0;
		int unknown = 0;
		int traders = 0;
		for (Player p : World.getPlayers())
		{
			if (!p.isOnline() || !p.isSpawned() || p.isOfflinePlay() || ((PhantomConfig.ACCOUNT != null) && PhantomConfig.ACCOUNT.equalsIgnoreCase(p.getAccountName())))
			{
				continue;
			}
			final var client = p.getClient();
			if ((client == null) || client.isDetached())
			{
				switch (p.getPrivateStoreType())
				{
					case BUY, SELL, PACKAGE_SELL, MANUFACTURE -> traders++;
					default -> { }
				}
				continue;
			}
			if ((client.getPlayer() != p) || (client.getConnectionState() != ConnectionState.IN_GAME) || !client.isConnected() || !p.hasEnteredWorld())
			{
				continue;
			}
			characters++;
			final String remote = client.getHostAddress();
			if ((remote == null) || remote.isEmpty())
			{
				unknown++;
				continue;
			}
			try
			{
				addresses.add(InetAddress.ofLiteral(remote));
			}
			catch (IllegalArgumentException ignored)
			{
				unknown++;
			}
		}
		return new Online(addresses.size(), characters, unknown, traders);
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if (!"menu".equals(command) || (player == null))
		{
			return false;
		}
		switch (params == null ? "" : params.strip())
		{
			case "xp_off" -> player.disableExpGain();
			case "xp_on" -> player.enableExpGain();
			case "" -> { }
			default -> { return false; }
		}
		final Online count = online();
		final boolean blocked = player.isExpGainDisabled();
		final String html = "<html><body><center><font color=LEVEL>L2Dex Menu</font><br>" +
			"Активные уникальные IP: " + count.ips() + "<br>" +
			"Активные персонажи: " + count.characters() + "<br>" +
			"Активные без определённого IP: " + count.unknown() + "<br>" +
			"Офлайн-торговцы: " + count.traders() + "<br><br>" +
			"Получение EXP: " + (blocked ? "выключено" : "включено") + "<br>" +
			"<a action=\"bypass -h voice .menu " + (blocked ? "xp_on" : "xp_off") + "\">" +
			(blocked ? "Включить получение EXP" : "Выключить получение EXP") + "</a><br>" +
			"<a action=\"bypass -h voice .menu\">Обновить</a></center></body></html>";
		player.sendPacket(new NpcHtmlMessage(html));
		return true;
	}

	@Override
	public String[] getCommandList()
	{
		return COMMANDS;
	}
}
