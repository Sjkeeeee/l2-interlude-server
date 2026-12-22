/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Encounter-local accounting. A mob ObjectId can be reused; identity AND spawn generation must match. */
public final class PhantomTrainEvidence
{
	public enum End { NORMAL, TIMEOUT, RETREAT, LEADER_DEATH, PARTY_CHANGED, MEMBER_DEATH }
	public enum Outcome { FULL_CLEAR, PARTIAL_CLEAR, LOST_TARGETS, FOREIGN_KILL, TIMEOUT, RETREAT, LEADER_DEATH, PARTY_CHANGED, MEMBER_DEATH }

	public record Result(Outcome outcome, End endedBy, int pulled, int killed, int foreign, int unconfirmed)
	{
		public boolean fullClear()
		{
			return outcome == Outcome.FULL_CLEAR;
		}
	}

	private static final class Entry
	{
		final Object identity;
		final long generation;
		boolean pulled;
		boolean dead;
		boolean partyKill;

		Entry(Object identity, long generation)
		{
			this.identity = identity;
			this.generation = generation;
		}
	}

	private final Map<Integer, Entry> _targets = new LinkedHashMap<>();
	private Result _result;

	public synchronized boolean watch(int id, Object identity, long generation, int cap)
	{
		if ((_result != null) || (id <= 0) || (identity == null) || (generation < 0) || (_targets.size() >= cap) || _targets.containsKey(id))
		{
			return false;
		}
		_targets.put(id, new Entry(identity, generation));
		return true;
	}

	public synchronized boolean watched(int id)
	{
		return _targets.containsKey(id);
	}

	public synchronized boolean matches(int id, Object identity, long generation)
	{
		return entry(id, identity, generation) != null;
	}

	public synchronized Set<Integer> ids()
	{
		return Set.copyOf(_targets.keySet());
	}

	public synchronized Set<Integer> pulledIds()
	{
		return _targets.entrySet().stream().filter(e -> e.getValue().pulled).map(Map.Entry::getKey).collect(Collectors.toUnmodifiableSet());
	}

	public synchronized boolean confirmAggro(int id, Object identity, long generation)
	{
		final Entry e = entry(id, identity, generation);
		if ((_result != null) || (e == null) || e.dead || e.pulled)
		{
			return false;
		}
		e.pulled = true;
		return true;
	}

	public synchronized boolean nativeDeath(int id, Object identity, long generation, boolean byParty)
	{
		final Entry e = entry(id, identity, generation);
		if ((_result != null) || (e == null) || e.dead)
		{
			return false;
		}
		// Native finishing hit also proves actual contact when it precedes the next aggro poll.
		e.pulled |= byParty;
		e.dead = true;
		e.partyKill = byParty;
		return true;
	}

	private Entry entry(int id, Object identity, long generation)
	{
		final Entry e = _targets.get(id);
		return (e != null) && (e.identity == identity) && (e.generation == generation) ? e : null;
	}

	public synchronized int partyKills()
	{
		return (int) _targets.values().stream().filter(e -> e.partyKill).count();
	}

	public synchronized boolean allPulledKilled()
	{
		final int pulled = pulledIds().size();
		return (pulled >= PhantomTrainFarmer.MIN_TRAIN_PULL_SIZE) && (partyKills() == pulled);
	}

	/** Null on duplicate finish: caller must never record a second episode. */
	public synchronized Result finish(End end)
	{
		if (_result != null)
		{
			return null;
		}
		final int pulled = pulledIds().size();
		final int kills = partyKills();
		final int foreign = (int) _targets.values().stream().filter(e -> e.pulled && e.dead && !e.partyKill).count();
		final Outcome outcome = switch (end)
		{
			case NORMAL -> allPulledKilled() ? Outcome.FULL_CLEAR
				: (foreign > 0 ? Outcome.FOREIGN_KILL : (kills > 0 ? Outcome.PARTIAL_CLEAR : Outcome.LOST_TARGETS));
			case TIMEOUT -> Outcome.TIMEOUT;
			case RETREAT -> Outcome.RETREAT;
			case LEADER_DEATH -> Outcome.LEADER_DEATH;
			case PARTY_CHANGED -> Outcome.PARTY_CHANGED;
			case MEMBER_DEATH -> Outcome.MEMBER_DEATH;
		};
		_result = new Result(outcome, end, pulled, kills, foreign, pulled - kills - foreign);
		return _result;
	}

	public synchronized Result result()
	{
		return _result;
	}
}
