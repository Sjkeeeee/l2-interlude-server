/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: 31-Class Combat Profiles).
 */
package org.l2jmobius.gameserver.custom.phantom.combat.profiles;

import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.combat.CombatHelpers;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatRule;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatStrategy;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;

/**
 * Combat profile for Fortune Seeker (Bounty Hunter / Scavenger / Dwarven Fighter):
 * Spoil / Spoil Festival on live monsters, Sweeper on dead spoiled monsters, Hammer Crush / Stun Attack, Fake Death on critical PvE HP.
 */
public final class SpoilerProfile
{
	private SpoilerProfile()
	{
	}
	
	public static final CombatStrategy FORTUNE_SEEKER = new CombatStrategy("fortune_seeker", "spoiler", false, List.of(
		CombatRule.of("spoiler.sweeper", CombatRule.PRIORITY_EMERGENCY - 5, 1000L, 5.0,
			ctx -> ctx.isTargetSweepable,
			ctx ->
			{
				if (CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 42))
				{
					PhantomCombatEngine.getInstance().sweepsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 42),
		CombatRule.of("spoiler.fake_death", CombatRule.PRIORITY_DEFENSIVE, 25000L, 10.0,
			ctx -> !ctx.isPvp && (ctx.hpPercent < 18.0),
			ctx -> CombatHelpers.castOnSelf(ctx.phantom, 60), 60),
		CombatRule.of("spoiler.spoil", CombatRule.PRIORITY_DEBUFF + 40, 3500L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && ctx.isTargetMonster && !ctx.isTargetSpoiled && (ctx.distance <= 200),
			ctx ->
			{
				if (CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 254, 302))
				{
					PhantomCombatEngine.getInstance().spoilsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 254, 302),
		CombatRule.of("spoiler.stun_crush", CombatRule.PRIORITY_INTERRUPT, 5500L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 140),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 362, 260, 100), 362, 260, 100),
		CombatRule.of("spoiler.spoil_crush", CombatRule.PRIORITY_PRIMARY_SKILL, 3500L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 140),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 348, 190), 348, 190),
		CombatRule.of("spoiler.war_frenzy", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 424, ctx.mpPercent > 30.0), 424)
	))
	{
	};
}
