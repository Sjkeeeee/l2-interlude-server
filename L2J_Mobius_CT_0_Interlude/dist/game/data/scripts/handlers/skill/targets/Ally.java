/*
 * This file is part of the L2J Mobius project.
 * 
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package handlers.skill.targets;

import java.util.ArrayList;
import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.ITargetTypeHandler;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;

/**
 * Interlude ALLY target (aCis rev 409 TargetAlly): the caster, its summon, and nearby clan and alliance members with their summons.
 */
public class Ally implements ITargetTypeHandler
{
	@Override
	public List<WorldObject> getTargetList(Skill skill, Creature creature, boolean onlyFirst, Creature target)
	{
		final List<WorldObject> targetList = new ArrayList<>();
		final Player player = creature.asPlayer();
		if (player == null)
		{
			return targetList;
		}
		
		targetList.add(player);
		
		if (onlyFirst)
		{
			return targetList;
		}
		
		// aCis rev 409 TargetAlly: in Olympiad only the caster is affected.
		if (player.isInOlympiadMode())
		{
			return targetList;
		}
		
		final int radius = skill.getAffectRange();
		if (Skill.addSummon(creature, player, radius, false))
		{
			targetList.add(player.getSummon());
		}
		
		final int clanId = player.getClanId();
		final int allyId = player.getAllyId();
		if ((clanId == 0) && (allyId == 0))
		{
			return targetList;
		}
		
		final int maxTargets = skill.getAffectLimit();
		for (Player obj : World.getVisibleObjectsInRange(creature, Player.class, radius))
		{
			if ((obj == null) || (obj == player))
			{
				continue;
			}
			
			// Target isn't a clan or alliance member, ignore it.
			if (!(((clanId != 0) && (obj.getClanId() == clanId)) || ((allyId != 0) && (obj.getAllyId() == allyId))))
			{
				continue;
			}
			
			if (player.isInDuel() && ((player.getDuelId() != obj.getDuelId()) || (player.getTeam() != obj.getTeam())))
			{
				continue;
			}
			
			// Don't add this target if this is a Pc->Pc pvp casting and pvp condition not met
			if (!player.checkPvpSkill(obj, skill))
			{
				continue;
			}
			
			if (player.isOnEvent() && !player.isOnSoloEvent() && obj.isOnEvent() && (player.getTeam() != obj.getTeam()))
			{
				continue;
			}
			
			if (Skill.addSummon(creature, obj, radius, false))
			{
				targetList.add(obj.getSummon());
			}
			
			if (!Skill.addCharacter(creature, obj, radius, false))
			{
				continue;
			}
			
			targetList.add(obj);
			
			if ((maxTargets > 0) && (targetList.size() >= maxTargets))
			{
				break;
			}
		}
		
		return targetList;
	}
	
	@Override
	public Enum<TargetType> getTargetType()
	{
		return TargetType.ALLY;
	}
}
