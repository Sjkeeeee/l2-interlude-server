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
package handlers.skill.effects;

import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.mechanics.conditions.Condition;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Lethal effect implementation.
 * @author Adry_85, BazookaRpm
 */
/**
 * Interlude lethal strike, ported from aCis rev 409 (Formulas#calcLethalHit and #calcLethalRate).<br>
 * {@code halfLethal} is the aCis {@code lethal1} chance: CP to 1 on a player, half of the current HP on an NPC.<br>
 * {@code fullLethal} is the aCis {@code lethal2} chance: HP and CP to 1 on a player, HP to 1 on an NPC.<br>
 * The second effect is rolled first; the first one is rolled only if it fails. Both chances scale with the level difference (see {@link Formulas#calcLethalRate}).<br>
 * Raid bosses, their minions, invulnerable and non-lethalable targets are immune; summons are not affected (aCis applies lethal to NPCs and players only).
 */
public class Lethal extends AbstractEffect
{
	private final int _fullLethal;
	private final int _halfLethal;
	
	public Lethal(Condition attachCond, Condition applyCond, StatSet set, StatSet params)
	{
		super(attachCond, applyCond, set, params);
		_fullLethal = params.getInt("fullLethal", params.getInt("lethal2", 0));
		_halfLethal = params.getInt("halfLethal", params.getInt("lethal1", 0));
	}
	
	@Override
	public boolean isInstant()
	{
		return true;
	}
	
	@Override
	public void onStart(Creature effector, Creature effected, Skill skill)
	{
		if (effector.isPlayer() && !effector.getAccessLevel().canGiveDamage())
		{
			return;
		}
		
		if ((effected == null) || effected.isDead() || effected.isInvul() || effected.isRaid() || effected.isRaidMinion() || !effected.isLethalable())
		{
			return;
		}
		
		if (!effected.isPlayer() && !effected.isNpc())
		{
			return;
		}
		
		final int magicLevel = (skill != null) ? skill.getMagicLevel() : 0;
		
		// Second lethal effect: HP to 1 for an NPC, CP and HP to 1 for a player.
		if ((_fullLethal > 0) && Formulas.calcLethalRate(effector, effected, _fullLethal, magicLevel))
		{
			if (effected.isPlayer())
			{
				effected.notifyDamageReceived(effected.getCurrentHp() - 1, effector, skill, true, false);
				effected.setCurrentCp(1);
				effected.setCurrentHp(1);
				effected.sendPacket(SystemMessageId.LETHAL_STRIKE);
			}
			else
			{
				effected.reduceCurrentHp(effected.getCurrentHp() - 1, effector, skill);
			}
			effector.sendPacket(SystemMessageId.YOUR_LETHAL_STRIKE_WAS_SUCCESSFUL);
		}
		// First lethal effect: half of the HP for an NPC, CP to 1 for a player.
		else if ((_halfLethal > 0) && Formulas.calcLethalRate(effector, effected, _halfLethal, magicLevel))
		{
			if (effected.isPlayer())
			{
				effected.setCurrentCp(1);
				effected.sendPacket(SystemMessageId.LETHAL_STRIKE);
			}
			else
			{
				effected.reduceCurrentHp(effected.getCurrentHp() / 2, effector, skill);
			}
			effector.sendPacket(SystemMessageId.YOUR_LETHAL_STRIKE_WAS_SUCCESSFUL);
		}
	}
}
