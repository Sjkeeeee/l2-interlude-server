/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

/**
 * Action executed when a {@link CombatRule}'s trigger matches. Returns {@code true} if an action was taken this tick.
 */
@FunctionalInterface
public interface CombatAction
{
	boolean execute(CombatContext ctx);
}
