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
package handlers.skill.effects;

import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.item.enums.ShotType;
import org.l2jmobius.gameserver.mechanics.conditions.Condition;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Heal effect implementation.
 * @author UnAfraid
 */
public class Heal extends AbstractEffect
{
	private final double _power;
	
	public Heal(Condition attachCond, Condition applyCond, StatSet set, StatSet params)
	{
		super(attachCond, applyCond, set, params);
		
		_power = params.getDouble("power", 0);
	}
	
	// Interlude spiritshot heal bonus, from aCis rev 409 healSps.xml: { skill magic level, correction, needed M.Atk }.
	private static final int[][] HEAL_SPS_BY_MAGIC_LEVEL =
	{
		{ 1, 17, 6 },
		{ 7, 27, 20 },
		{ 14, 42, 30 },
		{ 35, 103, 120 },
		{ 40, 120, 180 },
		{ 44, 135, 230 },
		{ 48, 152, 280 },
		{ 52, 170, 350 },
		{ 56, 188, 430 },
		{ 58, 197, 470 },
		{ 60, 207, 520 },
		{ 62, 216, 560 },
		{ 64, 227, 605 },
		{ 66, 238, 650 },
		{ 68, 248, 700 },
		{ 70, 259, 750 },
		{ 72, 270, 800 },
		{ 74, 281, 850 },
		{ 76, 292, 900 },
		{ 77, 298, 925 },
		{ 78, 305, 950 },
		{ 79, 310, 975 },
		{ 80, 316, 1000 },
		{ 81, 322, 1025 },
		{ 82, 328, 1050 },
		{ 83, 334, 1075 },
		{ 84, 340, 1100 },
		{ 85, 346, 1125 }
	};
	
	/**
	 * Spiritshot bonus for heals (aCis rev 409 HealSpsData#calculateHealSps): the correction of the highest table magic level not above the skill magic level,
	 * reduced by half the M.Atk deficit when the caster is below the needed M.Atk. Skill 1401 level 11 has its own entry.
	 */
	private static double calcHealSps(Skill skill, double mAtk)
	{
		int[] row = null;
		if ((skill.getId() == 1401) && (skill.getLevel() == 11))
		{
			row = new int[]
			{
				0, 286, 875
			};
		}
		if ((row == null) && (skill.getMagicLevel() > 0))
		{
			for (int[] entry : HEAL_SPS_BY_MAGIC_LEVEL)
			{
				if ((entry[0] <= skill.getMagicLevel()) && ((row == null) || (entry[0] > row[0])))
				{
					row = entry;
				}
			}
		}
		
		if (row == null)
		{
			return 0;
		}
		
		final double mAtkDiff = row[2] - mAtk;
		return (mAtkDiff <= 0) ? row[1] : (row[1] - (mAtkDiff / 2d));
	}

	@Override
	public EffectType getEffectType()
	{
		return EffectType.HEAL;
	}
	
	@Override
	public boolean isInstant()
	{
		return true;
	}
	
	@Override
	public void onStart(Creature effector, Creature effected, Skill skill)
	{
		if ((effected == null) || effected.isDead() || effected.isDoor() || effected.isInvul())
		{
			return;
		}
		
		double amount = _power;
		double staticShotBonus = 0;
		int mAtkMul = 1;
		final boolean sps = skill.isMagic() && effector.isChargedShot(ShotType.SPIRITSHOTS);
		final boolean bss = skill.isMagic() && effector.isChargedShot(ShotType.BLESSED_SPIRITSHOTS);
		
		// Player mage or summon using Spiritshots.
		if ((sps || bss) && (((effector.isPlayer() && effector.asPlayer().isMageClass())) || effector.isSummon()))
		{
			// Interlude (aCis rev 409 calcHealAmount): the shot bonus comes from the healSps table, and spiritshots give 41% of it.
			staticShotBonus = calcHealSps(skill, effector.getMAtk(effector, null));
			if (sps)
			{
				staticShotBonus *= 0.41;
			}
			mAtkMul = bss ? 4 : 2;
		}
		else if ((sps || bss) && effector.isNpc()) // NPC using Spiritshots.
		{
			staticShotBonus = calcHealSps(skill, effector.getMAtk(effector, null));
			if (sps)
			{
				staticShotBonus *= 0.41;
			}
			mAtkMul = 4;
		}
		else if (sps || bss)
		{
			mAtkMul = bss ? mAtkMul * 4 : mAtkMul + 1;
		}
		
		if (!skill.isStatic())
		{
			amount += staticShotBonus + Math.sqrt(mAtkMul * effector.getMAtk(effector, null));
			amount = effected.calcStat(Stat.HEAL_EFFECT, amount, null, null);
			
			if (effector.isPlayable() && (skill.getItemConsumeCount() <= 0))
			{
				amount *= ClassBalanceConfig.PLAYER_HEALING_SKILL_MULTIPLIERS[effector.asPlayer().getPlayerClass().getId()];
			}
		}
		
		// Prevent overheal and negative amount.
		amount = Math.max(Math.min(amount, effected.getMaxRecoverableHp() - effected.getCurrentHp()), 0);
		if (amount != 0)
		{
			effected.setCurrentHp(amount + effected.getCurrentHp());
		}
		
		if (effected.isPlayer())
		{
			if (skill.getId() == 4051)
			{
				effected.sendPacket(SystemMessageId.REJUVENATING_HP);
			}
			else
			{
				if (effector.isPlayer() && (effector != effected))
				{
					final SystemMessage sm = new SystemMessage(SystemMessageId.S2_HP_HAS_BEEN_RESTORED_BY_S1);
					sm.addString(effector.getName());
					sm.addInt((int) amount);
					effected.sendPacket(sm);
				}
				else
				{
					final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HP_HAS_BEEN_RESTORED);
					sm.addInt((int) amount);
					effected.sendPacket(sm);
				}
			}
		}
	}
}
