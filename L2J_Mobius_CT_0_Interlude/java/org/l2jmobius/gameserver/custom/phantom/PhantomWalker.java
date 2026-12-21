/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomPathHumanizer;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.pathfinding.GeoLocation;
import org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding;

/**
 * One purposeful trip of a phantom: the route to the destination is planned once with the geodata path finder (legs of at most ~3000 units, the
 * path finder's range), then walked waypoint by waypoint. Every leg is a straight walkable line, so the phantom never runs into a wall, and the
 * next waypoint is ordered shortly before the current one is reached, so it runs on without stopping. No re-planning while it moves, no random
 * jitter: it re-plans only when it really got stuck.
 */
public final class PhantomWalker
{
	public enum Status
	{
		IDLE,
		MOVING,
		ARRIVED,
		FAILED
	}
	
	private static final int LEG = 2600;
	private static final int ARRIVE = 90;
	
	private final Player _player;
	private Location _dest;
	private final List<Location> _route = new ArrayList<>();
	private int _index;
	private int _lastX;
	private int _lastY;
	private int _stuck;
	private int _replans;
	private int _legs;
	private long _startedAt;
	private Location _ordered;
	private int _orderedStage;
	/** Intermediate waypoints (routes.tsv "via") still to pass before the destination. */
	private final java.util.ArrayDeque<Location> _via = new java.util.ArrayDeque<>();
	private Location _final;
	private double _best;
	private long _progressAt;
	private String _failReason = "";
	
	public PhantomWalker(Player player)
	{
		_player = player;
	}
	
	public boolean isActive()
	{
		return _dest != null;
	}
	
	/** @return the final destination of the trip (after the via points), or null */
	public Location getDestination()
	{
		return _final;
	}
	
	/** @return why the last trip failed: "no-path", "no-progress" or "timeout" */
	public String getFailReason()
	{
		return _failReason;
	}
	
	/** Stop the trip (the current move order is not cancelled). */
	public void clear()
	{
		_dest = null;
		_final = null;
		_via.clear();
		_route.clear();
		_ordered = null;
	}
	
	/**
	 * Start a trip.
	 * @param dest the destination
	 */
	public void walkTo(Location dest)
	{
		walkVia(java.util.List.of(), dest);
	}
	
	/**
	 * Start a trip over fixed waypoints (each leg is path-found) to the destination. Waypoints already behind (farther from the destination than
	 * we are) are skipped.
	 * @param via the waypoints
	 * @param dest the destination
	 */
	public void walkVia(java.util.List<Location> via, Location dest)
	{
		clear();
		final double own = Math.hypot(dest.getX() - _player.getX(), dest.getY() - _player.getY());
		for (Location v : via)
		{
			if (Math.hypot(dest.getX() - v.getX(), dest.getY() - v.getY()) < own)
			{
				_via.addLast(v);
			}
		}
		_final = dest;
		_dest = _via.isEmpty() ? dest : _via.pollFirst();
		_best = Double.MAX_VALUE;
		_progressAt = System.currentTimeMillis();
		_stuck = 0;
		_replans = 0;
		_legs = 0;
		_startedAt = System.currentTimeMillis();
		_lastX = _player.getX();
		_lastY = _player.getY();
	}
	
	/**
	 * Drive the trip; call on every think while it is active.
	 * @return the status
	 */
	public Status update()
	{
		if (_dest == null)
		{
			return Status.IDLE;
		}

		final int stage = ServerStage.enabled() ? ServerStage.current() : -1;
		if ((_ordered != null) && (_orderedStage != stage) && _player.isMoving())
		{
			_orderedStage = stage;
			if (ServerStage.isPathClosed(_player, _ordered))
			{
				return stopAtClosedZone();
			}
		}

		final int px = _player.getX();
		final int py = _player.getY();
		final double left = Math.hypot(_dest.getX() - px, _dest.getY() - py);
		if (left < ARRIVE)
		{
			if (!_via.isEmpty())
			{
				// Next section of the route.
				_dest = _via.pollFirst();
				_route.clear();
				_index = 0;
				_best = Double.MAX_VALUE;
				_progressAt = System.currentTimeMillis();
				return Status.MOVING;
			}
			clear();
			return Status.ARRIVED;
		}
		final long now = System.currentTimeMillis();
		if ((now - _startedAt) > 600_000)
		{
			return fail("timeout");
		}
		if (_player.isSitting())
		{
			_player.standUp();
			return Status.MOVING;
		}
		
		// Plan (or continue a long trip with its next section).
		if (_index >= _route.size())
		{
			if (_legs >= 25)
			{
				return fail("too-long");
			}
			final int planned = plan();
			if (planned < 0)
			{
				return fail("no-path");
			}
			if (planned == 0)
			{
				// Wait for the next tick without counting an unplanned section.
				return Status.MOVING;
			}
			_legs++;
			_best = Double.MAX_VALUE;
			_progressAt = now;
		}
		
		final Location wp = _route.get(_index);
		final double toWp = Math.hypot(wp.getX() - px, wp.getY() - py);
		// Progress towards the current waypoint: none for StuckSeconds -> new plan; still none after 3 plans -> give up.
		if ((toWp < (_best - 30)) || _player.isAttackingNow() || _player.isCastingNow())
		{
			_best = Math.min(_best, toWp);
			_progressAt = now;
		}
		else if ((now - _progressAt) > (PhantomConfig.STUCK_SECONDS * 1000L))
		{
			_progressAt = now;
			_best = Double.MAX_VALUE;
			if (++_replans > 3)
			{
				return fail("no-progress");
			}
			_route.clear();
			_index = 0;
			return Status.MOVING;
		}
		if (toWp < ARRIVE)
		{
			_index++;
			_best = Double.MAX_VALUE;
			_progressAt = now;
			_stuck = 0;
			if (_index < _route.size())
			{
				return order(_route.get(_index));
			}
			return Status.MOVING;
		}
		
		if (_player.isMoving() && (_ordered == wp))
		{
			_lastX = px;
			_lastY = py;
			_stuck = 0;
			return Status.MOVING;
		}
		
		// Not moving towards the waypoint: (re)issue the order; count it as stuck if we did not get anywhere.
		if ((_ordered == wp) && ((Math.abs(px - _lastX) + Math.abs(py - _lastY)) < 25))
		{
			if (++_stuck > 3)
			{
				_stuck = 0;
				if (++_replans > 3)
				{
					return fail("no-progress");
				}
				_route.clear();
				_index = 0;
				return Status.MOVING;
			}
		}
		_lastX = px;
		_lastY = py;
		return order(wp);
	}
	
	private Status fail(String reason)
	{
		_failReason = reason;
		final Location to = _final != null ? _final : _dest;
		PhantomWorld.markBad(_player.getName(), _player.getX(), _player.getY(), _player.getZ(), to, reason);
		clear();
		return Status.FAILED;
	}
	
	private Status stopAtClosedZone()
	{
		_failReason = "stage-closed";
		if ((_ordered != null) && _player.isMoving())
		{
			_player.getAI().clientStopMoving(null);
			_player.getAI().setIntentionActive();
		}
		clear();
		return Status.FAILED;
	}

	private Status order(Location wp)
	{
		final int stage = ServerStage.enabled() ? ServerStage.current() : -1;
		if (ServerStage.isPathClosed(_player, wp))
		{
			return stopAtClosedZone();
		}

		_ordered = wp;
		_orderedStage = stage;
		if (!_player.isAttackingNow() && !_player.isCastingNow())
		{
			_player.getAI().setIntentionMoveTo(wp);
		}
		return Status.MOVING;
	}
	
	/** @return 1 planned, 0 the path budget of this second is spent (try again later), -1 no way at all. */
	private int plan()
	{
		_route.clear();
		_index = 0;
		final GeoEngine geo = GeoEngine.getInstance();
		final int x = _player.getX();
		final int y = _player.getY();
		final int z = _player.getZ();
		final double dist = Math.hypot(_dest.getX() - x, _dest.getY() - y);
		
		// Without geodata a straight line is all anybody can do.
		if (!geo.hasGeo(x, y) || !geo.hasGeo(_dest.getX(), _dest.getY()))
		{
			_route.add(stepToward(x, y, z, dist));
			return 1;
		}
		if ((dist <= LEG) && geo.canMoveToTarget(x, y, z, _dest.getX(), _dest.getY(), _dest.getZ(), _player.getInstanceId()))
		{
			final PhantomBrain brain = PhantomManager.getInstance().getBrain(_player);
			final PhantomLodManager.LodTier tier = brain != null ? brain.getLodTier() : PhantomLodManager.LodTier.MACRO;
			final Location curved = PhantomPathHumanizer.humanizeWaypoint(_player, _dest, tier);
			if (curved != null)
			{
				_route.add(curved);
			}
			_route.add(_dest);
			return 1;
		}
		if (!PhantomManager.getInstance().takePathBudget())
		{
			return 0;
		}
		if (dist <= (LEG + 600))
		{
			if (addPath(x, y, z, _dest.getX(), _dest.getY(), _dest.getZ()))
			{
				return 1;
			}
		}
		
		// Long trip (or no direct path): the next section of about LEG units towards the destination, trying a few headings.
		final double base = Math.atan2(_dest.getY() - y, _dest.getX() - x);
		final double[] turns =
		{
			0,
			0.35,
			-0.35,
			0.7,
			-0.7,
			1.1,
			-1.1
		};
		final int step = (int) Math.min(LEG, Math.max(600, dist * 0.8));
		for (double turn : turns)
		{
			final int tx = x + (int) (Math.cos(base + turn) * step);
			final int ty = y + (int) (Math.sin(base + turn) * step);
			final int tz = geo.getHeight(tx, ty, z);
			if (Math.abs(tz - z) > 900)
			{
				continue;
			}
			if (addPath(x, y, z, tx, ty, tz))
			{
				return 1;
			}
		}
		// Nothing found: walk as far as the geodata lets us in a straight line (like a player clicking into the distance).
		final Location valid = geo.getValidLocation(x, y, z, _dest.getX(), _dest.getY(), _dest.getZ(), _player.getInstanceId());
		if (Math.hypot(valid.getX() - x, valid.getY() - y) > 100)
		{
			_route.add(valid);
			return 1;
		}
		return -1;
	}
	
	private boolean addPath(int x, int y, int z, int tx, int ty, int tz)
	{
		final List<GeoLocation> path = PathFinding.getInstance().findPath(x, y, z, tx, ty, tz, _player.getInstanceId(), true);
		if ((path == null) || path.isEmpty())
		{
			return false;
		}
		for (GeoLocation g : path)
		{
			_route.add(new Location(g.getX(), g.getY(), g.getZ()));
		}
		// The path finder ends on the geodata cell; finish on the exact point when it is in a straight line.
		final Location last = _route.get(_route.size() - 1);
		if (GeoEngine.getInstance().canMoveToTarget(last.getX(), last.getY(), last.getZ(), tx, ty, tz, _player.getInstanceId()))
		{
			_route.add(new Location(tx, ty, tz));
		}
		return true;
	}
	
	private Location stepToward(int x, int y, int z, double dist)
	{
		if (dist <= LEG)
		{
			return _dest;
		}
		final double f = LEG / dist;
		final int tx = x + (int) ((_dest.getX() - x) * f);
		final int ty = y + (int) ((_dest.getY() - y) * f);
		return new Location(tx, ty, GeoEngine.getInstance().getHeight(tx, ty, z));
	}
}
