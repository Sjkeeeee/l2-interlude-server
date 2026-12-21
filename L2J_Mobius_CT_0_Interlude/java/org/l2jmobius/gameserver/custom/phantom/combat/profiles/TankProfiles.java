/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: 31-Class Combat Profiles).
 */
package org.l2jmobius.gameserver.custom.phantom.combat.profiles;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.combat.CombatHelpers;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatRule;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatStrategy;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;

/**
 * Combat profiles for all 4 Interlude Tank classes: Phoenix Knight (Paladin), Hell Knight (DA), Eva's Templar (TK), Shillien Templar (SK).
 */
public final class TankProfiles
{
	private TankProfiles()
	{
	}
	
	private static List<CombatRule> baseTankRules(String prefix, int strikeSkillId, int[] defensiveIds, int[] extraDebuffs, int[] cubicOrSummonIds, boolean isDarkAvenger)
	{
		final List<CombatRule> rules = new ArrayList<>();
		// Emergency Ultimate Defense / Vengeance / Touch of Life / Angelic Icon
		rules.add(CombatRule.of(prefix + ".defensive_cd", CombatRule.PRIORITY_DEFENSIVE, 25000L, 10.0,
			ctx -> ctx.hpPercent < 38.0,
			ctx -> CombatHelpers.castFirstOnSelf(ctx.phantom, defensiveIds), defensiveIds));
		
		// Shield Stun / Shield Slam interrupt
		rules.add(CombatRule.of(prefix + ".shield_stun", CombatRule.PRIORITY_INTERRUPT, 6000L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150) && (ctx.isPvp || ctx.isTargetCasting || (ctx.targetHpPercent > 25.0)),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 353, 92), 353, 92));
		
		// Aggression / Aura of Hate in party or PvP
		rules.add(CombatRule.of(prefix + ".aggression", CombatRule.PRIORITY_DEBUFF + 25, 5000L, 10.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.hasParty() || ctx.isPvp),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 28, 18), 28, 18));
		
		// Summon Dark Panther (DA) or Class Cubics (TK/SK)
		if (cubicOrSummonIds.length > 0)
		{
			if (isDarkAvenger)
			{
				rules.add(CombatRule.of(prefix + ".summon_panther", CombatRule.PRIORITY_SUMMON_SUPPORT, 30000L, 30.0,
					ctx -> !ctx.hasLiveSummon(),
					ctx ->
					{
						if (CombatHelpers.castFirstOnSelf(ctx.phantom, cubicOrSummonIds))
						{
							PhantomCombatEngine.getInstance().summonsCast.incrementAndGet();
							return true;
						}
						return false;
					}, cubicOrSummonIds));
			}
			else
			{
				rules.add(CombatRule.of(prefix + ".summon_cubics", CombatRule.PRIORITY_SUMMON_SUPPORT, 25000L, 30.0,
					ctx -> ctx.activeCubicCount < 2,
					ctx -> CombatHelpers.castFirstOnSelf(ctx.phantom, cubicOrSummonIds), cubicOrSummonIds));
			}
		}
		
		// Class debuffs (Hex / Power Break / Lightning Strike / Horror / Touch of Death / Entangle)
		if (extraDebuffs.length > 0)
		{
			rules.add(CombatRule.of(prefix + ".debuffs", CombatRule.PRIORITY_DEBUFF, 8000L, 20.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 30.0),
				ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, extraDebuffs), extraDebuffs));
		}
		
		// Tribunal / Judgment primary strike
		rules.add(CombatRule.of(prefix + ".primary_strike", CombatRule.PRIORITY_PRIMARY_SKILL, 4000L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150),
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, strikeSkillId), strikeSkillId));
		
		// Tank self-buffs: Majesty, Deflect Arrow, Iron Will
		rules.add(CombatRule.of(prefix + ".tank_buffs", CombatRule.PRIORITY_SELF_BUFF, 15000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 82, 112, 72), 82, 112, 72));
		
		// Guard Stance / Shield Fortress toggle
		rules.add(CombatRule.of(prefix + ".guard_stance", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 30.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 288, ctx.mpPercent > 25.0)
				|| CombatHelpers.ensureToggle(ctx.phantom, 322, ctx.mpPercent > 35.0),
			288, 322));
		
		return rules;
	}
	
	/** Phoenix Knight (Paladin / Knight). */
	public static final CombatStrategy PHOENIX_KNIGHT = new CombatStrategy("phoenix_knight", "tank", false,
		baseTankRules("phoenix_knight", 400, new int[] { 341, 406, 110, 368 }, new int[] { 97 }, new int[0], false))
	{
	};
	
	/** Hell Knight (Dark Avenger). */
	public static final CombatStrategy HELL_KNIGHT = new CombatStrategy("hell_knight", "tank", false,
		baseTankRules("hell_knight", 401, new int[] { 110, 368 }, new int[] { 342, 65, 70 }, new int[] { 283 }, true))
	{
	};
	
	/** Eva's Templar (Temple Knight / Elven Knight). */
	public static final CombatStrategy EVA_TEMPLAR = new CombatStrategy("eva_templar", "tank", false,
		baseTankRules("eva_templar", 400, new int[] { 341, 110, 368 }, new int[] { 102 }, new int[] { 67, 10, 449 }, false))
	{
	};
	
	/** Shillien Templar (Shillien Knight / Palus Knight). */
	public static final CombatStrategy SHILLIEN_TEMPLAR = new CombatStrategy("shillien_templar", "tank", false,
		baseTankRules("shillien_templar", 401, new int[] { 110, 368 }, new int[] { 342, 279, 122, 115, 70 }, new int[] { 33, 22, 278 }, false))
	{
	};
}
