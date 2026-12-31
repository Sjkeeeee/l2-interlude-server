/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

/**
 * An endgame activity a phantom does for a while instead of its levelling loop: a raid, a siege, the olympiad, a purchase from a player store.
 * Offered by {@link PhantomEndgame} (its own thread), run on the shared brain tick.
 */
public abstract class PhantomTask
{
	/** @return a short name for logs and //phantom_info */
	public abstract String name();
	
	/**
	 * One decision.
	 * @param brain the phantom
	 * @param now current time (ms)
	 * @return false when the activity is over (the phantom then goes home)
	 */
	public abstract boolean think(PhantomBrain brain, long now);
	
	/** @return the think period while fighting (ms), 0 = the normal one */
	public int thinkDelayMs()
	{
		return 0;
	}
	
	/** The phantom died during the activity (the activity is dropped, the phantom revives in town). */
	public void onDeath(PhantomBrain brain)
	{
		end(brain);
	}

	/** Tasks that keep running after the phantom dies and revives (class quests). */
	public boolean survivesDeath()
	{
		return false;
	}
	
	/** Clean up (leave the party, unregister...). Called once. */
	public void end(PhantomBrain brain)
	{
	}
}
