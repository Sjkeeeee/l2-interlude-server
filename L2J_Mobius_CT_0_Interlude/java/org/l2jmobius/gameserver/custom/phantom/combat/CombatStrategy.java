/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Base class for class-specific Strategy-Trigger-Action combat profiles.
 */
public abstract class CombatStrategy
{
	private final String _id;
	private final String _archetype;
	private final boolean _prefersRangedKite;
	private final List<CombatRule> _rules;
	private final Set<Integer> _referencedSkillIds;
	
	protected CombatStrategy(String id, String archetype, boolean prefersRangedKite, List<CombatRule> rules)
	{
		_id = id;
		_archetype = archetype;
		_prefersRangedKite = prefersRangedKite;
		final List<CombatRule> sorted = new ArrayList<>(rules);
		Collections.sort(sorted);
		_rules = Collections.unmodifiableList(sorted);
		final Set<Integer> ids = new LinkedHashSet<>();
		for (CombatRule rule : _rules)
		{
			for (int sid : rule.referencedSkillIds())
			{
				ids.add(sid);
			}
		}
		_referencedSkillIds = Collections.unmodifiableSet(ids);
	}
	
	public String id()
	{
		return _id;
	}
	
	public String archetype()
	{
		return _archetype;
	}
	
	public boolean prefersRangedKite()
	{
		return _prefersRangedKite;
	}
	
	public List<CombatRule> rules()
	{
		return _rules;
	}
	
	public Set<Integer> referencedSkillIds()
	{
		return _referencedSkillIds;
	}
}
