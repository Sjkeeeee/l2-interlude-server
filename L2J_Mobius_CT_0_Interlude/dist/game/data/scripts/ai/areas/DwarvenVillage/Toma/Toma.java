/*
 * Copyright (c) 2013 L2jMobius
 * 
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * 
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * 
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package ai.areas.DwarvenVillage.Toma;

import java.util.concurrent.ScheduledFuture;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.mechanics.script.Script;

/**
 * Master Toma (NPC 30556) teleport lifecycle.
 * <ul>
 * <li>Initial spawn after restart: Mithril Mines entrance ({@code 178834, -184336, -355, 41400}).</li>
 * <li>Teleport period: 1800 seconds (30 minutes), no special reaction on player approach.</li>
 * <li>Selection roll: {@code Rnd.get(90)} — {@code > 60} Mithril Mines, {@code 30..60} North Island, {@code < 30} Coal Mines; repeating current location is allowed.</li>
 * <li>Region sleep: if Toma's {@link WorldRegion} is inactive when the timer expires, teleport is deferred until the region wakes up, firing one overdue teleport immediately upon wake.</li>
 * </ul>
 * @author Mobius
 */
public class Toma extends Script
{
	// NPC
	public static final int TOMA = 30556;
	
	// Locations
	public static final Location LOCATION_NORTH_ISLAND = new Location(151680, -174891, -1782);
	public static final Location LOCATION_COAL_MINES = new Location(154153, -220105, -3402);
	public static final Location LOCATION_MITHRIL_MINES = new Location(178834, -184336, -355, 41400);
	
	// Misc
	public static final long TELEPORT_DELAY_MS = 1800000L; // 30 minutes (1800s)
	public static final int ROLL_BOUND = 90;
	
	private final LongSupplier _clockMs;
	private final IntSupplier _rollSupplier;
	private Npc _toma;
	private ScheduledFuture<?> _teleportTask;
	private long _nextTeleportAtMs;
	private boolean _teleportOverdue;
	private boolean _overdueDispatched;
	
	private Toma()
	{
		this(System::currentTimeMillis, () -> Rnd.get(ROLL_BOUND), true);
	}
	
	Toma(LongSupplier clockMs, IntSupplier rollSupplier, boolean spawnNow)
	{
		_clockMs = clockMs;
		_rollSupplier = rollSupplier;
		addFirstTalkId(TOMA);
		if (spawnNow)
		{
			spawnInitialToma();
		}
	}
	
	/**
	 * PTS {@code master_toma} location selection for {@code Rand(90)} ({@code 0..89}).
	 * @param roll random integer in {@code [0, 89]}
	 * @return selected destination {@link Location}
	 */
	public static Location selectLocationForRoll(int roll)
	{
		if (roll > 60)
		{
			return LOCATION_MITHRIL_MINES;
		}
		if (roll >= 30)
		{
			return LOCATION_NORTH_ISLAND;
		}
		return LOCATION_COAL_MINES;
	}
	
	private synchronized void spawnInitialToma()
	{
		if (_toma != null)
		{
			_toma.setRegionWakeListener(null);
			_toma.deleteMe();
		}
		
		// Always spawn at Mithril Mines entrance after restart; permanent NPC (despawnDelay = 0).
		_toma = addSpawn(TOMA, LOCATION_MITHRIL_MINES, false, 0);
		if (_toma != null)
		{
			_toma.setRegionWakeListener(this::onRegionActivated);
			scheduleNextTeleportLocked(_clockMs.getAsLong());
		}
	}
	
	private void scheduleNextTeleportLocked(long nowMs)
	{
		if (_teleportTask != null)
		{
			_teleportTask.cancel(false);
			_teleportTask = null;
		}
		_teleportOverdue = false;
		_overdueDispatched = false;
		_nextTeleportAtMs = nowMs + TELEPORT_DELAY_MS;
		_teleportTask = ThreadPool.schedule(this::onTeleportTimerExpired, TELEPORT_DELAY_MS);
	}
	
	private void onTeleportTimerExpired()
	{
		final Npc toma;
		final Location target;
		synchronized (this)
		{
			_teleportTask = null;
			toma = _toma;
			if ((toma == null) || !toma.isSpawned())
			{
				return;
			}
			
			final WorldRegion region = toma.getWorldRegion();
			if ((region == null) || !region.isActive())
			{
				// Region is sleeping: defer expired teleport until region wakes up.
				_teleportOverdue = true;
				return;
			}
			
			target = selectLocationForRoll(_rollSupplier.getAsInt());
			scheduleNextTeleportLocked(_clockMs.getAsLong());
		}
		
		moveToma(toma, target);
	}
	
	void onRegionActivated()
	{
		synchronized (this)
		{
			if ((_toma == null) || !_toma.isSpawned())
			{
				return;
			}
			
			final long nowMs = _clockMs.getAsLong();
			if (!_teleportOverdue && (nowMs < _nextTeleportAtMs))
			{
				// Woken before deadline: keep existing schedule without duplicating timers.
				return;
			}
			
			if (_overdueDispatched)
			{
				return;
			}
			
			if (_teleportTask != null)
			{
				_teleportTask.cancel(false);
				_teleportTask = null;
			}
			_overdueDispatched = true;
		}
		
		ThreadPool.execute(this::runOverdueTeleport);
	}
	
	private void runOverdueTeleport()
	{
		final Npc toma;
		final Location target;
		synchronized (this)
		{
			_overdueDispatched = false;
			toma = _toma;
			if ((toma == null) || !toma.isSpawned())
			{
				return;
			}
			
			final WorldRegion region = toma.getWorldRegion();
			if ((region == null) || !region.isActive())
			{
				_teleportOverdue = true;
				return;
			}
			
			target = selectLocationForRoll(_rollSupplier.getAsInt());
			scheduleNextTeleportLocked(_clockMs.getAsLong());
		}
		
		moveToma(toma, target);
	}
	
	private static void moveToma(Npc toma, Location target)
	{
		final Spawn spawn = toma.getSpawn();
		if (spawn != null)
		{
			spawn.setLocation(target);
		}
		
		if ((toma.getX() != target.getX()) || (toma.getY() != target.getY()) || (toma.getZ() != target.getZ()))
		{
			toma.teleToLocation(target, false);
		}
		else if (target.getHeading() != 0)
		{
			toma.setHeading(target.getHeading());
		}
	}
	
	@Override
	public String onFirstTalk(Npc npc, Player player)
	{
		return "30556.htm";
	}
	
	@Override
	public void unload(boolean removeFromList)
	{
		synchronized (this)
		{
			if (_teleportTask != null)
			{
				_teleportTask.cancel(false);
				_teleportTask = null;
			}
			if (_toma != null)
			{
				_toma.setRegionWakeListener(null);
			}
		}
		super.unload(removeFromList);
	}
	
	public static void main(String[] args)
	{
		new Toma();
	}
}
