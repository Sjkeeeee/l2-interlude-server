/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Private per-phantom hypotheses: observation suggests a trial, never an automatic success. */
public final class PhantomPeerLearning
{
	private static final int CAP = 4096;
	private static final long EXPIRY_MS = 3L * 24 * 60 * 60 * 1000;
	private static final long MIN_WINDOW_MS = 60_000L;
	private static final PhantomPeerLearning INSTANCE = new PhantomPeerLearning();

	public record Context(int stage, int classId, int level, long gear, long buffs)
	{
	}

	public record Window(long visit, long durationMs, double xp, double netAdena, boolean died)
	{
		boolean usable()
		{
			return (visit > 0) && ((durationMs >= MIN_WINDOW_MS) || died) && Double.isFinite(xp) && Double.isFinite(netAdena) && (xp >= 0);
		}
	}

	public enum Recommendation
	{
		KEEP, PROBE, ADOPT
	}

	private record Key(int learner, Context context, String spot)
	{
	}

	private static final class Evidence
	{
		private long _firstPeer;
		private long _secondPeer;
		private double _peerXp;
		private boolean _peerDeath;
		private long _lastOwnVisit;
		private boolean _lastOwnDied;
		private int _ownWindows;
		private double _ownXp;
		private double _ownNet;
		private int _deaths;
		private long _updatedAt;

		void observe(int peer, Window sample, long now)
		{
			if ((_firstPeer == peer) || (_secondPeer == peer))
			{
				_peerDeath |= sample.died();
				return;
			}
			if (_secondPeer != 0)
			{
				return;
			}
			if (_firstPeer == 0)
			{
				_firstPeer = peer;
			}
			else
			{
				_secondPeer = peer;
			}
			_peerXp += sample.xp();
			_peerDeath |= sample.died();
			_updatedAt = now;
		}

		void own(Window sample, long now)
		{
			if (_lastOwnVisit == sample.visit())
			{
				if (sample.died() && !_lastOwnDied)
				{
					_deaths++;
					_lastOwnDied = true;
					_updatedAt = now;
				}
				return;
			}
			if ((_lastOwnVisit > sample.visit()) || (_ownWindows >= 64))
			{
				return;
			}
			_lastOwnVisit = sample.visit();
			_lastOwnDied = sample.died();
			_ownWindows++;
			_ownXp += sample.xp();
			_ownNet += sample.netAdena();
			_deaths += sample.died() ? 1 : 0;
			_updatedAt = now;
		}

		double xpPerMin()
		{
			return _ownXp / Math.max(1, _ownWindows);
		}

		double netPerMin()
		{
			return _ownNet / Math.max(1, _ownWindows);
		}
	}

	private final Map<Key, Evidence> _evidence = new LinkedHashMap<>();

	public static PhantomPeerLearning getInstance()
	{
		return INSTANCE;
	}

	private Evidence read(Key key, long now)
	{
		final Evidence e = _evidence.get(key);
		return ((e != null) && (now - e._updatedAt < EXPIRY_MS)) ? e : null;
	}

	private Evidence write(Key key, long now)
	{
		Evidence e = read(key, now);
		_evidence.remove(key);
		if (e == null)
		{
			e = new Evidence();
			e._updatedAt = now;
		}
		_evidence.put(key, e);
		while (_evidence.size() > CAP)
		{
			_evidence.remove(_evidence.keySet().iterator().next());
		}
		return e;
	}

	public synchronized void observePeer(int learner, int peer, Context observerContext, Context peerContext, String spot, Window sample, long now)
	{
		if ((learner > 0) && (peer > 0) && (learner != peer) && (observerContext != null) && observerContext.equals(peerContext)
			&& (spot != null) && !spot.isBlank() && sample.usable())
		{
			write(new Key(learner, observerContext, spot), now).observe(peer, sample, now);
		}
	}

	public synchronized void recordOwn(int learner, Context context, String spot, Window sample, long now)
	{
		if ((learner > 0) && (context != null) && (spot != null) && !spot.isBlank() && sample.usable())
		{
			write(new Key(learner, context, spot), now).own(sample, now);
		}
	}

	/** A death ends reliance on this spot even when expenses cannot be priced. */
	public synchronized void invalidateSpotEvidence(int learner, Context context, String spot)
	{
		_evidence.remove(new Key(learner, context, spot));
	}

	/** Persist stable evidence only, not the current trip or unfinished observations. */
	public record Snapshot(int learner, Context context, String spot, int windows, double xp, double net, int deaths,
		long lastVisit, long firstPeer, long secondPeer, double peerXp, boolean peerDeath, long updatedAt)
	{
	}

	public synchronized List<Snapshot> snapshot(long now)
	{
		final List<Snapshot> result = new java.util.ArrayList<>();
		for (var entry : _evidence.entrySet())
		{
			final Key key = entry.getKey();
			final Evidence e = entry.getValue();
			if ((e._ownWindows >= 2) && (now - e._updatedAt < EXPIRY_MS))
			{
				result.add(new Snapshot(key.learner(), key.context(), key.spot(), e._ownWindows, e._ownXp, e._ownNet, e._deaths,
					e._lastOwnVisit, e._firstPeer, e._secondPeer, e._peerXp, e._peerDeath, e._updatedAt));
			}
		}
		return result;
	}

	public synchronized void restore(Snapshot s, long now)
	{
		if ((s.learner() <= 0) || (s.context() == null) || (s.spot() == null) || s.spot().isBlank() || (s.spot().length() > 160)
			|| (s.windows() < 2) || (s.windows() > 64) || (s.deaths() < 0) || (s.deaths() > s.windows())
			|| (s.updatedAt() <= 0) || (s.updatedAt() > now) || (now - s.updatedAt() >= EXPIRY_MS)
			|| (s.lastVisit() <= 0) || (s.lastVisit() > s.updatedAt()) || !Double.isFinite(s.xp()) || (s.xp() < 0)
			|| !Double.isFinite(s.net()) || !Double.isFinite(s.peerXp()) || (s.peerXp() < 0)
			|| (s.firstPeer() < 0) || (s.secondPeer() < 0) || ((s.secondPeer() > 0) && ((s.firstPeer() == 0) || (s.firstPeer() == s.secondPeer())))
			|| (s.firstPeer() == s.learner()) || (s.secondPeer() == s.learner()))
		{
			return;
		}
		final Key key = new Key(s.learner(), s.context(), s.spot());
		final Evidence existing = read(key, now);
		if ((existing != null) && (existing._updatedAt > s.updatedAt()))
		{
			return;
		}
		final Evidence e = write(key, now);
		e._ownWindows = s.windows();
		e._ownXp = s.xp();
		e._ownNet = s.net();
		e._deaths = s.deaths();
		e._lastOwnVisit = s.lastVisit();
		e._firstPeer = s.firstPeer();
		e._secondPeer = s.secondPeer();
		e._peerXp = s.peerXp();
		e._peerDeath = s.peerDeath();
		e._updatedAt = s.updatedAt();
	}

	public record Decision(Recommendation kind, String spot)
	{
	}

	/** Match exact context, keep unique histories, and compare only against the learner's own baseline. */
	public synchronized Decision compare(int learner, Context context, String baselineSpot, List<String> eligible, long trip, long now)
	{
		final Decision keep = new Decision(Recommendation.KEEP, baselineSpot);
		if ((context == null) || (baselineSpot == null) || eligible.isEmpty())
		{
			return keep;
		}
		final Evidence base = read(new Key(learner, context, baselineSpot), now);
		if ((base == null) || (base._ownWindows < 2) || (base.xpPerMin() <= 0))
		{
			return keep;
		}
		Decision best = keep;
		double bestGain = 0.0;
		final long turn = Math.floorMod(learner + trip, 5L);
		if (turn == 1)
		{
			// Keep an unaffected conventional trip for each learner.
			return keep;
		}
		final boolean trialTurn = turn == 0;
		for (String spot : eligible)
		{
			if (baselineSpot.equals(spot))
			{
				continue;
			}
			final Evidence alt = read(new Key(learner, context, spot), now);
			if ((alt == null) || (alt._secondPeer == 0) || alt._peerDeath || (alt._deaths != 0))
			{
				continue;
			}
			if (alt._ownWindows >= 2)
			{
				final double gain = alt.xpPerMin() - base.xpPerMin();
				if ((gain >= Math.max(1.0, base.xpPerMin() * 0.10)) && (alt.netPerMin() >= base.netPerMin()) && ((best.kind() != Recommendation.ADOPT) || (gain > bestGain)))
				{
					best = new Decision(Recommendation.ADOPT, spot);
					bestGain = gain;
				}
			}
			else if (trialTurn && (best.kind() != Recommendation.ADOPT) && (alt._peerXp / 2.0 >= base.xpPerMin() * 1.10))
			{
				final double gain = alt._peerXp / 2.0 - base.xpPerMin();
				if (gain > bestGain)
				{
					best = new Decision(Recommendation.PROBE, spot);
					bestGain = gain;
				}
			}
		}
		return best;
	}
}
