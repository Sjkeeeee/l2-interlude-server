package org.l2jmobius.gameserver.monitoring;

import org.l2jmobius.commons.monitoring.PrometheusMetrics;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;

public final class GameMetrics
{
	private static final PrometheusMetrics.Timer WORK = new PrometheusMetrics.Timer();
	private static final PrometheusMetrics.Timer INTERVAL = new PrometheusMetrics.Timer();
	private static final PrometheusMetrics.Timer PLAYER_MOVEMENT = new PrometheusMetrics.Timer();
	private static final PrometheusMetrics.Timer NPC_MOVEMENT = new PrometheusMetrics.Timer();

	public static void observeTick(long work, long interval)
	{
		WORK.observe(work);
		if (interval > 0)
		{
			INTERVAL.observe(interval);
		}
	}

	public static void append(PrometheusMetrics metrics)
	{
		final long online = World.getPlayers().stream().filter(player ->
		{
			final var client = player.getClient();
			return player.isOnline() && (client != null) && !client.isDetached();
		}).count();
		metrics.gauge("l2dex_online_players", online);
		metrics.gauge("l2dex_world_npcs", World.getVisibleObjects().stream().filter(WorldObject::isNpc).count());
		metrics.gauge("l2dex_world_phantoms", PhantomConfig.ENABLED ? PhantomManager.getInstance().getActiveCount() : 0);
		WORK.append(metrics, "l2dex_game_tick_work_seconds");
		INTERVAL.append(metrics, "l2dex_game_tick_interval_seconds");
		PLAYER_MOVEMENT.append(metrics, "l2dex_player_movement_interval_seconds");
		NPC_MOVEMENT.append(metrics, "l2dex_creature_movement_interval_seconds");
	}

	public static void observeMovementInterval(boolean players, long duration)
	{
		(players ? PLAYER_MOVEMENT : NPC_MOVEMENT).observe(duration);
	}
}
