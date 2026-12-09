/*
 * Server stages (D -> C -> B -> A -> S) for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.entity.zone.type;

import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.zone.ZoneType;

/**
 * A plain area with no effect of its own (data/zones/stage_zones.xml).<br>
 * It only gives a shape to hunting grounds and lairs that config/Custom/ServerStage.ini (ZoneStages) closes until a stage;
 * ServerStage listens to the zone enter event.
 */
public class StageZone extends ZoneType
{
	public StageZone(int id)
	{
		super(id);
	}
	
	@Override
	protected void onEnter(Creature creature)
	{
	}
	
	@Override
	protected void onExit(Creature creature)
	{
	}
}
