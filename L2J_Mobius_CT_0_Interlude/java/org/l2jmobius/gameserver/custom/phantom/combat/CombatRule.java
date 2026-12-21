/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.Arrays;

/**
 * One prioritized Strategy-Trigger-Action combat rule with per-rule cooldown, MP floor, and explicit skill ID manifest.
 */
public final class CombatRule implements Comparable<CombatRule>
{
	public static final int PRIORITY_EMERGENCY = 1000;
	public static final int PRIORITY_RESURRECT = 900;
	public static final int PRIORITY_HEAL_TRIAGE = 850;
	public static final int PRIORITY_DISPEL = 800;
	public static final int PRIORITY_INTERRUPT = 750;
	public static final int PRIORITY_DEFENSIVE = 700;
	public static final int PRIORITY_SUMMON_SUPPORT = 650;
	public static final int PRIORITY_POSITIONING = 600;
	public static final int PRIORITY_PARTY_BUFF = 550;
	public static final int PRIORITY_DEBUFF = 500;
	public static final int PRIORITY_BURST = 450;
	public static final int PRIORITY_PRIMARY_SKILL = 400;
	public static final int PRIORITY_SUSTAIN = 350;
	public static final int PRIORITY_SELF_BUFF = 300;
	public static final int PRIORITY_TOGGLE = 200;
	
	private final String _name;
	private final int _priority;
	private final long _cooldownMs;
	private final double _minMpPercent;
	private final boolean _microOnly;
	private final CombatTrigger _trigger;
	private final CombatAction _action;
	private final int[] _referencedSkillIds;
	
	public CombatRule(String name, int priority, long cooldownMs, double minMpPercent, boolean microOnly,
		CombatTrigger trigger, CombatAction action, int... referencedSkillIds)
	{
		_name = name;
		_priority = priority;
		_cooldownMs = Math.max(0L, cooldownMs);
		_minMpPercent = Math.max(0.0, minMpPercent);
		_microOnly = microOnly;
		_trigger = trigger;
		_action = action;
		_referencedSkillIds = referencedSkillIds != null ? Arrays.copyOf(referencedSkillIds, referencedSkillIds.length) : new int[0];
	}
	
	public static CombatRule of(String name, int priority, long cooldownMs, double minMpPercent,
		CombatTrigger trigger, CombatAction action, int... skillIds)
	{
		return new CombatRule(name, priority, cooldownMs, minMpPercent, false, trigger, action, skillIds);
	}
	
	public static CombatRule microOnly(String name, int priority, long cooldownMs, double minMpPercent,
		CombatTrigger trigger, CombatAction action, int... skillIds)
	{
		return new CombatRule(name, priority, cooldownMs, minMpPercent, true, trigger, action, skillIds);
	}
	
	public String name()
	{
		return _name;
	}
	
	public int priority()
	{
		return _priority;
	}
	
	public long cooldownMs()
	{
		return _cooldownMs;
	}
	
	public double minMpPercent()
	{
		return _minMpPercent;
	}
	
	public boolean isMicroOnly()
	{
		return _microOnly;
	}
	
	public CombatTrigger trigger()
	{
		return _trigger;
	}
	
	public CombatAction action()
	{
		return _action;
	}
	
	public int[] referencedSkillIds()
	{
		return Arrays.copyOf(_referencedSkillIds, _referencedSkillIds.length);
	}
	
	@Override
	public int compareTo(CombatRule other)
	{
		final int cmp = Integer.compare(other._priority, _priority);
		return cmp != 0 ? cmp : _name.compareTo(other._name);
	}
}
