/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: 31-Class Combat Profiles).
 */
package org.l2jmobius.gameserver.custom.phantom.combat.profiles;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatHelpers;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatRule;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatStrategy;
import org.l2jmobius.gameserver.entity.Location;

/**
 * Combat profiles for all 3 Interlude Archer classes: Sagittarius (HE), Moonlight Sentinel (SR), Ghost Sentinel (PR).
 */
public final class ArcherProfiles
{
	private ArcherProfiles()
	{
	}
	
	private static List<CombatRule> sharedArcherRules(String prefix, int signatureBuffId, int extraDebuffId)
	{
		final List<CombatRule> rules = new ArrayList<>();
		// Stun Shot interrupt or close-range peel
		rules.add(CombatRule.of(prefix + ".stunning_shot", CombatRule.PRIORITY_INTERRUPT, 8000L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.isTargetCasting || ctx.isPvp || (ctx.distance < 260)),
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 101), 101));
		
		// MICRO LOD: Geodata-validated kite when target closes into melee range
		rules.add(CombatRule.microOnly(prefix + ".kite_stepback", CombatRule.PRIORITY_POSITIONING, 3200L, 0.0,
			ctx -> PhantomConfig.RANGED_KITE_ENABLED && (ctx.target != null) && !ctx.isTargetDead
				&& (ctx.distance < PhantomConfig.RANGED_KITE_MIN_DIST),
			ctx ->
			{
				final Location kite = PhantomBrain.computeKiteLocation(ctx.phantom, ctx.target, PhantomConfig.RANGED_KITE_STEP_DIST);
				if (kite != null)
				{
					ctx.phantom.getAI().setIntentionMoveTo(kite);
					return true;
				}
				return false;
			}));
		
		// Hamstring Shot in PvP or against kiting targets
		rules.add(CombatRule.of(prefix + ".hamstring_shot", CombatRule.PRIORITY_DEBUFF, 10000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, 354), 354));
		
		if (extraDebuffId > 0)
		{
			rules.add(CombatRule.of(prefix + ".class_debuff", CombatRule.PRIORITY_DEBUFF - 5, 12000L, 20.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 40.0),
				ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, extraDebuffId), extraDebuffId));
		}
		
		// Primary shot burst: Lethal Shot -> Double Shot -> Power Shot
		rules.add(CombatRule.of(prefix + ".shot_rotation", CombatRule.PRIORITY_PRIMARY_SKILL, 3500L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 15.0),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 343, 19, 56),
			343, 19, 56));
		
		// Signature archer self-buffs: Rapid Shot + class signature (Snipe / Rapid Fire / Dead Eye) + Dash + Soul of Sagittarius
		rules.add(CombatRule.of(prefix + ".archer_buffs", CombatRule.PRIORITY_SELF_BUFF, 15000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 99, signatureBuffId, 303, 415, 416, 4),
			99, signatureBuffId, 303, 415, 416, 4));
		
		// Accuracy / Vicious Stance toggles
		rules.add(CombatRule.of(prefix + ".toggles", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 256, ctx.mpPercent > 30.0)
				|| CombatHelpers.ensureToggle(ctx.phantom, 312, ctx.mpPercent > 35.0),
			256, 312));
		
		return rules;
	}
	
	/** Sagittarius (Hawkeye). */
	public static final CombatStrategy SAGITTARIUS = new CombatStrategy("sagittarius", "archer", true,
		sharedArcherRules("sagittarius", 313, 0))
	{
	};
	
	/** Moonlight Sentinel (Silver Ranger). */
	public static final CombatStrategy MOONLIGHT_SENTINEL = new CombatStrategy("moonlight_sentinel", "archer", true,
		sharedArcherRules("moonlight_sentinel", 413, 102))
	{
	};
	
	/** Ghost Sentinel (Phantom Ranger). */
	public static final CombatStrategy GHOST_SENTINEL = new CombatStrategy("ghost_sentinel", "archer", true,
		sharedArcherRules("ghost_sentinel", 414, 122))
	{
	};
}
