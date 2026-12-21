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
import org.l2jmobius.gameserver.entity.Location;

/**
 * Combat profiles for all 3 Interlude Dagger classes: Adventurer (TH), Wind Rider (PW), Ghost Hunter (AW).
 */
public final class DaggerProfiles
{
	private DaggerProfiles()
	{
	}
	
	private static List<CombatRule> sharedDaggerRules(String prefix, int focusSkillId, int extraBuffId, int extraPvpDebuffId)
	{
		final List<CombatRule> rules = new ArrayList<>();
		// Defensive evasion at low HP
		rules.add(CombatRule.of(prefix + ".ultimate_evasion", CombatRule.PRIORITY_DEFENSIVE, 20000L, 10.0,
			ctx -> ctx.hpPercent < 42.0,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 111), 111));
		
		// PvP Bluff to turn target's back & stun
		rules.add(CombatRule.of(prefix + ".bluff", CombatRule.PRIORITY_INTERRUPT, 12000L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.isPvp || ctx.isTargetCasting) && (ctx.distance <= 120),
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 358), 358));
		
		// MICRO LOD: reposition behind target for Backstab when target is alive and we are in front
		rules.add(CombatRule.microOnly(prefix + ".reposition_behind", CombatRule.PRIORITY_POSITIONING, 4500L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && !ctx.isBehindTarget && (ctx.distance <= 180)
				&& (ctx.phantom == null || CombatHelpers.canCast(ctx.phantom, 30)),
			ctx ->
			{
				final Location behind = CombatHelpers.computeBehindTargetLocation(ctx.phantom, ctx.target, 45);
				if (behind != null)
				{
					ctx.phantom.getAI().setIntentionMoveTo(behind);
					PhantomCombatEngine.getInstance().backstabRepositions.incrementAndGet();
					return true;
				}
				return false;
			}, 30));
		
		// Backstab when behind target
		rules.add(CombatRule.of(prefix + ".backstab", CombatRule.PRIORITY_BURST, 2500L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && ctx.isBehindTarget && (ctx.distance <= 120),
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 30), 30));
		
		// Primary blow rotation: Lethal Blow -> Deadly Blow -> Blinding Blow -> Critical Blow -> Mortal Blow
		rules.add(CombatRule.of(prefix + ".blow_rotation", CombatRule.PRIORITY_PRIMARY_SKILL, 2200L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 130),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 344, 263, 321, 409, 16),
			344, 263, 321, 409, 16));
		
		// PvP Trick / Switch / Sand Bomb / Bleed
		rules.add(CombatRule.of(prefix + ".pvp_control", CombatRule.PRIORITY_DEBUFF, 8000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 200),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 11, 12, 412, 96),
			11, 12, 412, 96));
		
		if (extraPvpDebuffId > 0)
		{
			rules.add(CombatRule.of(prefix + ".class_debuff", CombatRule.PRIORITY_DEBUFF - 5, 10000L, 20.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 35.0),
				ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, extraPvpDebuffId), extraPvpDebuffId));
		}
		
		// Self buffs: Dash / Focus / Mirage
		if (extraBuffId > 0)
		{
			rules.add(CombatRule.of(prefix + ".class_buff", CombatRule.PRIORITY_SELF_BUFF, 15000L, 20.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead,
				ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, extraBuffId, focusSkillId, 4),
				extraBuffId, focusSkillId, 4));
		}
		else
		{
			rules.add(CombatRule.of(prefix + ".focus_buff", CombatRule.PRIORITY_SELF_BUFF, 15000L, 20.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead,
				ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, focusSkillId, 4),
				focusSkillId, 4));
		}
		
		// Vicious Stance toggle (ON while MP > 30%, OFF when MP < 15%)
		rules.add(CombatRule.of(prefix + ".vicious_stance", CombatRule.PRIORITY_TOGGLE, 6000L, 0.0,
			ctx -> (ctx.mpPercent > 30.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 312, ctx.mpPercent > 25.0), 312));
		
		return rules;
	}
	
	/** Adventurer (Treasure Hunter / Rogue). */
	public static final CombatStrategy ADVENTURER = new CombatStrategy("adventurer", "dagger", false,
		sharedDaggerRules("adventurer", 357, 445, 0))
	{
	};
	
	/** Wind Rider (Plains Walker / Elven Scout). */
	public static final CombatStrategy WIND_RIDER = new CombatStrategy("wind_rider", "dagger", false,
		sharedDaggerRules("wind_rider", 356, 0, 102))
	{
	};
	
	/** Ghost Hunter (Abyss Walker / Assassin). */
	public static final CombatStrategy GHOST_HUNTER = new CombatStrategy("ghost_hunter", "dagger", false,
		sharedDaggerRules("ghost_hunter", 355, 0, 122))
	{
	};
}
