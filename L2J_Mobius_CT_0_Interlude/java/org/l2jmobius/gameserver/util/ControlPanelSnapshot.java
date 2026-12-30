package org.l2jmobius.gameserver.util;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.World;

/** Read-only aggregate for the local operator; no names or account data leave the world. */
public final class ControlPanelSnapshot
{
	private ControlPanelSnapshot()
	{
	}

	public static Properties capture()
	{
		final Properties snapshot = new Properties();
		final Map<Integer, Integer> levels = new HashMap<>();
		final Map<Integer, Integer> classes = new HashMap<>();
		int online = 0;
		for (var player : World.getPlayers())
		{
			if (player.isOnlineInt() == 1)
			{
				online++;
			}
		}
		int phantoms = 0;
		for (var brain : PhantomManager.getInstance().getActive())
		{
			final var player = brain.getPlayer();
			if (player.isOnline() && player.isSpawned())
			{
				phantoms++;
				levels.merge((int) player.getLevel(), 1, Integer::sum);
				classes.merge(player.getPlayerClass().getId(), 1, Integer::sum);
			}
		}
		snapshot.setProperty("online", Integer.toString(online));
		snapshot.setProperty("phantoms", Integer.toString(phantoms));
		snapshot.setProperty("stage", ServerStage.currentName());
		snapshot.setProperty("ready", Boolean.toString(LoginServerThread.getInstance().getServerName() != null));
		levels.forEach((key, value) -> snapshot.setProperty("level." + key, value.toString()));
		classes.forEach((key, value) -> snapshot.setProperty("class." + key, value.toString()));
		return snapshot;
	}
}
