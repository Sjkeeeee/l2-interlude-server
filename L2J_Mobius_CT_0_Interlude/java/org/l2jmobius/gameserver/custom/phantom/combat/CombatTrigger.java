/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

/**
 * Predicate evaluated against a per-tick {@link CombatContext} to decide if a {@link CombatRule} should fire.
 */
@FunctionalInterface
public interface CombatTrigger
{
	boolean test(CombatContext ctx);
}
