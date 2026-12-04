/*
 * Copyright (c) 2013 L2jMobius
 * 
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * 
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * 
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package ai.areas.ImperialTomb.HallKeeperSuicidalSoldier;

import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.script.Script;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillHolder;

/**
 * Hall Keeper Suicidal Soldier (18340, 18341) in Frintezza's Imperial Tomb.<br>
 * Interlude behaviour ported from aCis 409 WarriorTimerBomb (L2OFF hall_timer_bomb):
 * <ul>
 * <li>Blows itself up with NPC Dispel Bomb (5042 lv. 9) 10-58 seconds after it appears.</li>
 * <li>Blows itself up as soon as it is hit by someone closer than 200.</li>
 * <li>Keeps switching between walking and running every 3-8 seconds.</li>
 * <li>Dies once the explosion has been cast.</li>
 * </ul>
 */
public class HallKeeperSuicidalSoldier extends Script
{
	private static final int[] SUICIDAL_SOLDIERS =
	{
		18340,
		18341
	};
	
	private static final SkillHolder SELF_DESTRUCT = new SkillHolder(5042, 9); // NPC Dispel Bomb.
	private static final int CLOSE_HIT_RANGE = 200;
	
	private static final String TIMER_EXPLODE = "SUICIDE_EXPLODE";
	private static final String TIMER_WALK_RUN = "SUICIDE_WALK_RUN";
	private static final String TIMER_DIE = "SUICIDE_DIE";
	private static final long DIE_CHECK_DELAY = 300;
	
	private HallKeeperSuicidalSoldier()
	{
		addSpawnId(SUICIDAL_SOLDIERS);
		addAttackId(SUICIDAL_SOLDIERS);
	}
	
	@Override
	public void onSpawn(Npc npc)
	{
		int explodeSeconds = getRandom(59);
		if (explodeSeconds < 10)
		{
			explodeSeconds += 10;
		}
		
		startQuestTimer(TIMER_EXPLODE, explodeSeconds * 1000L, npc, null);
		startQuestTimer(TIMER_WALK_RUN, (getRandom(9) + 1) * 1000L, npc, null);
	}
	
	@Override
	public void onAttack(Npc npc, Player attacker, int damage, boolean isSummon, Skill skill)
	{
		if (npc.calculateDistance2D(attacker) < CLOSE_HIT_RANGE)
		{
			explode(npc);
		}
	}
	
	@Override
	public String onEvent(String event, Npc npc, Player player)
	{
		if ((npc == null) || npc.isDead())
		{
			return null;
		}
		
		switch (event)
		{
			case TIMER_EXPLODE:
			{
				explode(npc);
				break;
			}
			case TIMER_WALK_RUN:
			{
				if (npc.isRunning())
				{
					npc.setWalking();
				}
				else
				{
					npc.setRunning();
				}
				
				int nextSeconds = getRandom(9);
				if (nextSeconds <= 2)
				{
					nextSeconds += 3;
				}
				
				startQuestTimer(TIMER_WALK_RUN, nextSeconds * 1000L, npc, null);
				break;
			}
			case TIMER_DIE:
			{
				// The explosion was cast successfully: the soldier dies with it.
				if (npc.isCastingNow())
				{
					startQuestTimer(TIMER_DIE, DIE_CHECK_DELAY, npc, null);
				}
				else
				{
					cancelQuestTimers(npc);
					npc.doDie(npc);
				}
				break;
			}
		}
		
		return null;
	}
	
	private void explode(Npc npc)
	{
		if (npc.isDead() || (getQuestTimer(TIMER_DIE, npc, null) != null))
		{
			return;
		}
		
		final Skill skill = SELF_DESTRUCT.getSkill();
		if ((skill == null) || npc.isCastingNow() || !npc.checkDoCastConditions(skill))
		{
			return;
		}
		
		npc.setTarget(npc);
		npc.doCast(skill);
		if (npc.isCastingNow())
		{
			startQuestTimer(TIMER_DIE, DIE_CHECK_DELAY, npc, null);
		}
		else
		{
			// Instant cast (no hit time): it has already gone off.
			cancelQuestTimers(npc);
			npc.doDie(npc);
		}
	}
	
	private void cancelQuestTimers(Npc npc)
	{
		cancelQuestTimer(TIMER_EXPLODE, npc, null);
		cancelQuestTimer(TIMER_WALK_RUN, npc, null);
	}
	
	public static void main(String[] args)
	{
		new HallKeeperSuicidalSoldier();
	}
}
