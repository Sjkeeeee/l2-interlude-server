package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Plans the shopping part of a town trip like a player: sell loot at the nearest merchant, then visit as few shops as possible
 * (greedy set cover, nearest first) that together sell the consumables, gear and skill books the phantom needs, then the class trainer.
 */
public final class PhantomTownRoute
{
	public static final int SELL = 1;
	public static final int BUY = 2;
	public static final int TRAIN = 3;
	
	public record Stop(int action, PhantomNpcShops.SpawnPoint npc)
	{
	}
	
	private PhantomTownRoute()
	{
	}
	
	public static List<Stop> plan(Player player, List<Integer> wanted, int maxBuyStops, int maxDistance)
	{
		if (player == null)
		{
			return new ArrayList<>();
		}
		return plan(player.getX(), player.getY(), player.getPlayerClass().getId(), wanted, maxBuyStops, maxDistance);
	}
	
	public static List<Stop> plan(int px, int py, int classId, List<Integer> wanted, int maxBuyStops, int maxDistance)
	{
		final List<Stop> out = new ArrayList<>();
		final PhantomNpcShops.SpawnPoint sell = PhantomNpcShops.nearestMerchant(px, py, maxDistance);
		int x = px;
		int y = py;
		final Set<Integer> remaining = new LinkedHashSet<>();
		for (int id : wanted)
		{
			if (PhantomNpcShops.soldByAnyNpc(id))
			{
				remaining.add(id);
			}
		}
		if (sell != null)
		{
			out.add(new Stop(SELL, sell));
			x = sell.x();
			y = sell.y();
			remaining.removeIf(id -> PhantomNpcShops.npcSells(sell.npcId(), id));
		}
		final Set<Integer> visited = new HashSet<>();
		if (sell != null)
		{
			visited.add(sell.npcId());
		}
		for (int stop = 0; (stop < maxBuyStops) && !remaining.isEmpty(); stop++)
		{
			PhantomNpcShops.SpawnPoint best = null;
			int bestCover = 0;
			double bestD = Double.MAX_VALUE;
			for (int npc : PhantomNpcShops.merchantIds())
			{
				if (visited.contains(npc))
				{
					continue;
				}
				int cover = 0;
				for (int id : remaining)
				{
					if (PhantomNpcShops.npcSells(npc, id))
					{
						cover++;
					}
				}
				if (cover == 0)
				{
					continue;
				}
				for (PhantomNpcShops.SpawnPoint p : PhantomNpcShops.spawnsOf(npc))
				{
					final double fromPlayer = Math.hypot(p.x() - px, p.y() - py);
					if (fromPlayer > maxDistance)
					{
						continue;
					}
					final double d = Math.hypot(p.x() - x, p.y() - y);
					if ((cover > bestCover) || ((cover == bestCover) && (d < bestD)))
					{
						best = p;
						bestCover = cover;
						bestD = d;
					}
				}
			}
			if (best == null)
			{
				break;
			}
			out.add(new Stop(BUY, best));
			visited.add(best.npcId());
			x = best.x();
			y = best.y();
			final int npcId = best.npcId();
			remaining.removeIf(id -> PhantomNpcShops.npcSells(npcId, id));
		}
		if (PhantomConfig.GEAR_PROGRESSION_ENABLED && PhantomConfig.GEAR_SKILL_LEARNING_ENABLED)
		{
			final PhantomNpcShops.SpawnPoint trainer = PhantomNpcShops.nearestTrainer(px, py, classId, maxDistance);
			if (trainer != null)
			{
				out.add(new Stop(TRAIN, trainer));
			}
			}
		return out;
	}
}
