/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Branded route entry points retained for existing callers and QA. */
public final class PhantomBrandedRoute
{
	public enum Entry { MOVING, ENTERED, DENIED }

	public static Location room()
	{
		return PhantomCatacombRoute.BRANDED.room();
	}

	public static boolean isRoom(Location candidate)
	{
		return PhantomCatacombRoute.BRANDED.isRoom(candidate);
	}

	public static boolean canGather(Player actor)
	{
		return PhantomCatacombRoute.BRANDED.canGather(actor);
	}

	public static Entry approachEntry(Player actor, PhantomWalker walker)
	{
		return switch (PhantomCatacombRoute.BRANDED.approachEntry(actor, walker))
		{
			case MOVING -> Entry.MOVING;
			case ARRIVED -> Entry.ENTERED;
			case DENIED -> Entry.DENIED;
		};
	}

	private PhantomBrandedRoute()
	{
	}
}
