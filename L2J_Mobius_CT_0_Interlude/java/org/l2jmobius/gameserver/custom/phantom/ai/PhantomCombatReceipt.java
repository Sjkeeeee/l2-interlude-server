/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.Arrays;

/** Short-lived PvE evidence: an attempted rule must match real HP loss and a native kill. */
public final class PhantomCombatReceipt
{
	private static final long MAX_AGE_MS = 15_000L;
	public record Credit(String archetype, String rule, String matchup)
	{
	}
	private final int _victimId;
	private final int[] _skillIds;
	private final Credit _credit;
	private final long _started;
	private boolean _hit;
	private boolean _kill;
	private boolean _consumed;

	public PhantomCombatReceipt(int victimId, int[] skillIds, String archetype, String rule, String matchup, long now)
	{
		_victimId = victimId;
		_skillIds = skillIds.clone();
		_credit = new Credit(archetype, rule, matchup);
		_started = now;
	}

	public synchronized Credit damage(int victimId, int skillId, double hpLoss, long now)
	{
		if (!accepts(victimId, now) || !(hpLoss > 0) || !Double.isFinite(hpLoss) || Arrays.stream(_skillIds).noneMatch(id -> id == skillId))
		{
			return null;
		}
		_hit = true;
		return resolve();
	}

	public synchronized Credit kill(int victimId, long now)
	{
		if (!accepts(victimId, now))
		{
			return null;
		}
		_kill = true;
		return resolve();
	}

	public boolean expired(long now)
	{
		return (now < _started) || (now - _started > MAX_AGE_MS);
	}

	private boolean accepts(int victimId, long now)
	{
		return !_consumed && (_victimId > 0) && (_victimId == victimId) && !expired(now);
	}

	private Credit resolve()
	{
		if (_hit && _kill)
		{
			_consumed = true;
			return _credit;
		}
		return null;
	}
}
