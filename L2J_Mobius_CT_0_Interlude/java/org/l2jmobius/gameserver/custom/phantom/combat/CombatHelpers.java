/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Safe Interlude skill casting, toggle upkeep, potion usage, and geodata-validated positioning helpers.
 */
public final class CombatHelpers
{
	private static final int[] CP_POTIONS =
	{
		5592, // Greater CP Potion
		5591  // CP Potion
	};
	
	private static final int[] MP_POTIONS =
	{
		728 // Mana Potion (if present)
	};
	
	private CombatHelpers()
	{
	}
	
	/** @return true if the player knows the skill, it is not on cooldown, and MP/HP are sufficient. */
	public static boolean canCast(Player player, int skillId)
	{
		if ((player == null) || player.isCastingNow() || player.isDead() || player.isAllSkillsDisabled())
		{
			return false;
		}
		final Skill skill = player.getKnownSkill(skillId);
		if ((skill == null) || skill.isPassive() || player.isSkillDisabled(skill))
		{
			return false;
		}
		if (skill.isMagic() ? player.isMuted() : player.isPhysicalMuted())
		{
			return false;
		}
		final int totalMp = skill.getMpConsume() + skill.getMpInitialConsume();
		if ((totalMp > 0) && (player.getCurrentMp() < totalMp))
		{
			return false;
		}
		if ((skill.getHpConsume() > 0) && (player.getCurrentHp() <= (skill.getHpConsume() + 50)))
		{
			return false;
		}
		if ((skill.getItemConsumeId() > 0) && (skill.getItemConsumeCount() > 0))
		{
			if ((player.getInventory() == null) || (player.getInventory().getInventoryItemCount(skill.getItemConsumeId(), -1) < skill.getItemConsumeCount()))
			{
				return false;
			}
		}
		return true;
	}
	
	/** Casts a single skill on a target if known and ready. */
	public static boolean castOnTarget(Player player, Creature target, int skillId)
	{
		if ((player == null) || (target == null) || !canCast(player, skillId))
		{
			return false;
		}
		final Skill skill = player.getKnownSkill(skillId);
		if (skill == null)
		{
			return false;
		}
		if (player.getTarget() != target)
		{
			player.setTarget(target);
		}
		return player.useMagic(skill, false, false);
	}
	
	/** Casts a single skill on self if known and ready. */
	public static boolean castOnSelf(Player player, int skillId)
	{
		if ((player == null) || !canCast(player, skillId))
		{
			return false;
		}
		final Skill skill = player.getKnownSkill(skillId);
		if (skill == null)
		{
			return false;
		}
		if (player.getTarget() != player)
		{
			player.setTarget(player);
		}
		return player.useMagic(skill, false, false);
	}
	
	/** Tries each skill ID in priority order on the target and returns true on the first cast. */
	public static boolean castFirstOnTarget(Player player, Creature target, int... skillIds)
	{
		if ((player == null) || (target == null) || (skillIds == null))
		{
			return false;
		}
		for (int id : skillIds)
		{
			if (castOnTarget(player, target, id))
			{
				return true;
			}
		}
		return false;
	}
	
	/** Tries each skill ID in priority order on self and returns true on the first cast. */
	public static boolean castFirstOnSelf(Player player, int... skillIds)
	{
		if ((player == null) || (skillIds == null))
		{
			return false;
		}
		for (int id : skillIds)
		{
			if (castOnSelf(player, id))
			{
				return true;
			}
		}
		return false;
	}
	
	/** Casts the first known self-buff from the list that is not currently active on the player. */
	public static boolean castMissingSelfBuff(Player player, int... skillIds)
	{
		if ((player == null) || (skillIds == null))
		{
			return false;
		}
		for (int id : skillIds)
		{
			if (!player.isAffectedBySkill(id) && castOnSelf(player, id))
			{
				return true;
			}
		}
		return false;
	}
	
	/** Casts the first known debuff from the list that is not yet active on the target. */
	public static boolean castMissingDebuff(Player player, Creature target, int... skillIds)
	{
		if ((player == null) || (target == null) || (skillIds == null))
		{
			return false;
		}
		for (int id : skillIds)
		{
			if (!target.isAffectedBySkill(id) && castOnTarget(player, target, id))
			{
				return true;
			}
		}
		return false;
	}
	
	/** Casts the first known party buff/dance/song missing on self (party AoE buffs apply to self too). */
	public static boolean castMissingPartyAoEBuff(Player player, int... skillIds)
	{
		return castMissingSelfBuff(player, skillIds);
	}
	
	/** Casts a single-target buff on the first party member missing it (or self if solo). */
	public static boolean castMissingSingleTargetPartyBuff(Player player, List<Player> party, int... skillIds)
	{
		if ((player == null) || (skillIds == null))
		{
			return false;
		}
		if ((party != null) && (party.size() > 1))
		{
			for (int id : skillIds)
			{
				if (!canCast(player, id))
				{
					continue;
				}
				for (Player m : party)
				{
					if ((m != null) && !m.isDead() && !m.isAffectedBySkill(id) && (player.calculateDistance2D(m) <= 900))
					{
						if (castOnTarget(player, m, id))
						{
							return true;
						}
					}
				}
			}
			return false;
		}
		return castMissingSelfBuff(player, skillIds);
	}
	
	/** Ensures a toggle skill is ON (when wantActive) or OFF (when !wantActive). */
	public static boolean ensureToggle(Player player, int skillId, boolean wantActive)
	{
		if ((player == null) || player.isDead())
		{
			return false;
		}
		final Skill skill = player.getKnownSkill(skillId);
		if ((skill == null) || !skill.isToggle())
		{
			return false;
		}
		final boolean active = player.isAffectedBySkill(skillId);
		if (active == wantActive)
		{
			return false;
		}
		if (wantActive && (player.getCurrentMp() < Math.max(20, skill.getMpConsume())))
		{
			return false;
		}
		return player.useMagic(skill, false, false);
	}
	
	/** Uses an HP potion if available. */
	public static boolean useHpPotion(Player player)
	{
		return (player != null) && PhantomGear.usePotion(player);
	}
	
	/** Uses a CP potion if present in inventory. */
	public static boolean useCpPotion(Player player)
	{
		return useFirstItem(player, CP_POTIONS);
	}
	
	/** Uses a Mana potion if present in inventory. */
	public static boolean useMpPotion(Player player)
	{
		return useFirstItem(player, MP_POTIONS);
	}
	
	private static boolean useFirstItem(Player player, int[] itemIds)
	{
		if (player == null)
		{
			return false;
		}
		for (int id : itemIds)
		{
			final Item item = player.getInventory().getItemByItemId(id);
			if ((item != null) && (item.getCount() > 0))
			{
				final IItemHandler handler = ItemHandler.getInstance().getHandler(item.getEtcItem());
				if ((handler != null) && handler.onItemUse(player, item, false))
				{
					return true;
				}
			}
		}
		return false;
	}
	
	/**
	 * Pure-math check: returns true if (ax, ay) lies in the 120-degree rear cone behind a target at (tx, ty) facing {@code targetHeading} (L2 0..65535 heading).
	 */
	public static boolean isBehindCoords(int ax, int ay, int tx, int ty, int targetHeading)
	{
		final double dx = ax - tx;
		final double dy = ay - ty;
		final double len = Math.hypot(dx, dy);
		if (len < 1.0)
		{
			return false;
		}
		final double headingRad = (targetHeading * 2.0 * Math.PI) / 65536.0;
		final double fx = Math.cos(headingRad);
		final double fy = Math.sin(headingRad);
		// Dot product of forward vector and vector from target to attacker: < -0.5 means > 120 deg from front (rear 120-deg cone).
		final double dot = ((dx * fx) + (dy * fy)) / len;
		return dot <= -0.5;
	}
	
	/** @return true if attacker is standing behind target's facing direction. */
	public static boolean isBehind(Creature attacker, Creature target)
	{
		if ((attacker == null) || (target == null))
		{
			return false;
		}
		return isBehindCoords(attacker.getX(), attacker.getY(), target.getX(), target.getY(), target.getHeading());
	}
	
	/**
	 * Pure-math behind-target coordinates: {@code offsetDist} units directly behind (tx, ty) opposite to {@code targetHeading}.
	 * @return int[]{x, y}
	 */
	public static int[] computeBehindCoords(int tx, int ty, int targetHeading, int offsetDist)
	{
		final double headingRad = (targetHeading * 2.0 * Math.PI) / 65536.0;
		final int bx = tx - (int) Math.round(Math.cos(headingRad) * offsetDist);
		final int by = ty - (int) Math.round(Math.sin(headingRad) * offsetDist);
		return new int[]
		{
			bx,
			by
		};
	}
	
	/**
	 * Computes a geodata-validated behind-target location for dagger backstab repositioning (MICRO LOD).
	 * Tries exact rear (180 deg) and +/-25 deg rear-flank offsets.
	 */
	public static Location computeBehindTargetLocation(Player phantom, Creature target, int offsetDist)
	{
		if ((phantom == null) || (target == null) || (offsetDist <= 0))
		{
			return null;
		}
		final double headingRad = (target.getHeading() * 2.0 * Math.PI) / 65536.0;
		final double rearAngle = headingRad + Math.PI;
		final double[] offsets =
		{
			0.0,
			0.43,
			-0.43
		};
		final GeoEngine geo = GeoEngine.getInstance();
		final int px = phantom.getX();
		final int py = phantom.getY();
		final int pz = phantom.getZ();
		final int tzBase = target.getZ();
		for (double off : offsets)
		{
			final int bx = target.getX() + (int) Math.round(Math.cos(rearAngle + off) * offsetDist);
			final int by = target.getY() + (int) Math.round(Math.sin(rearAngle + off) * offsetDist);
			final int bz = geo.getHeight(bx, by, tzBase);
			if ((Math.abs(bz - tzBase) <= 180) && geo.canMoveToTarget(px, py, pz, bx, by, bz, phantom.getInstanceId()))
			{
				return new Location(bx, by, bz);
			}
		}
		return null;
	}
}
