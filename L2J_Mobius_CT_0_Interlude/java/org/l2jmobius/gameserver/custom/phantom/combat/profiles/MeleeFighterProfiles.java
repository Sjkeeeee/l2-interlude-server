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
 * Combat profiles for all 5 Interlude Melee Fighter / Bruiser classes:
 * Duelist (Gladiator), Dreadnought (Warlord), Titan (Destroyer), Grand Khavatari (Tyrant), Maestro (Warsmith).
 */
public final class MeleeFighterProfiles
{
	private MeleeFighterProfiles()
	{
	}
	
	/** Duelist (Gladiator / Warrior / Fighter): Sonic Focus charges + Sonic Buster / Triple Sonic Slash / Sonic Blaster / Duelist Spirit. */
	public static final CombatStrategy DUELIST = new CombatStrategy("duelist", "warrior", false, List.of(
		CombatRule.of("duelist.sonic_barrier", CombatRule.PRIORITY_DEFENSIVE, 30000L, 15.0,
			ctx -> ctx.hpPercent < 30.0,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 442, 287), 442, 287),
		CombatRule.of("duelist.sonic_focus", CombatRule.PRIORITY_BURST + 10, 3000L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.charges < 3),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 345) || CombatHelpers.castOnSelf(ctx.phantom, 8),
			345, 8),
		CombatRule.of("duelist.sonic_burst", CombatRule.PRIORITY_PRIMARY_SKILL, 2500L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.charges >= 2),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 261, 9, 6, 7, 5, 1),
			261, 9, 6, 7, 5, 1),
		CombatRule.of("duelist.basic_slash", CombatRule.PRIORITY_PRIMARY_SKILL - 20, 3000L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 130),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 1, 5), 1, 5),
		CombatRule.of("duelist.buffs", CombatRule.PRIORITY_SELF_BUFF, 15000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 297, 78, 451), 297, 78, 451),
		CombatRule.of("duelist.toggles", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 340, ctx.isPvp && (ctx.mpPercent > 30.0))
				|| CombatHelpers.ensureToggle(ctx.phantom, 424, ctx.mpPercent > 35.0),
			340, 424)
	))
	{
	};
	
	/** Dreadnought (Warlord): Provoke, Thunder Storm, Whirlwind, Revival, Battle Roar, Shock Blast. */
	public static final CombatStrategy DREADNOUGHT = new CombatStrategy("dreadnought", "warrior", false, List.of(
		CombatRule.of("dreadnought.revival", CombatRule.PRIORITY_EMERGENCY - 10, 60000L, 5.0,
			ctx -> ctx.hpPercent < 18.0,
			ctx -> CombatHelpers.castOnSelf(ctx.phantom, 181), 181),
		CombatRule.of("dreadnought.battle_roar", CombatRule.PRIORITY_DEFENSIVE, 25000L, 10.0,
			ctx -> ctx.hpPercent < 55.0,
			ctx -> CombatHelpers.castOnSelf(ctx.phantom, 121), 121),
		CombatRule.of("dreadnought.stun_aoe", CombatRule.PRIORITY_INTERRUPT, 6000L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 180),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 452, 48, 361),
			452, 48, 361),
		CombatRule.of("dreadnought.provoke", CombatRule.PRIORITY_DEBUFF, 12000L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && ctx.isTargetMonster && (ctx.targetHpPercent > 80.0),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 286, 116), 286, 116),
		CombatRule.of("dreadnought.pole_aoe", CombatRule.PRIORITY_PRIMARY_SKILL, 3500L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 180),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 347, 36, 320),
			347, 36, 320),
		CombatRule.of("dreadnought.buffs", CombatRule.PRIORITY_SELF_BUFF, 15000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 421, 130, 287), 421, 130, 287),
		CombatRule.of("dreadnought.war_frenzy", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 424, ctx.mpPercent > 30.0), 424)
	))
	{
	};
	
	/** Titan (Destroyer / Orc Raider): Distinct Zealot (420), Frenzy (176), and Guts (139) limit rules so Zealot+Frenzy can stack sequentially. */
	public static final CombatStrategy TITAN = new CombatStrategy("titan", "warrior", false, List.of(
		CombatRule.of("titan.zealot", CombatRule.PRIORITY_DEFENSIVE + 25, 10000L, 5.0,
			ctx -> ctx.hpPercent <= 30.0,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 420), 420),
		CombatRule.of("titan.frenzy", CombatRule.PRIORITY_DEFENSIVE + 22, 10000L, 5.0,
			ctx -> (ctx.hpPercent <= 30.0) && !ctx.phantom.isAffectedBySkill(139),
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 176), 176),
		CombatRule.of("titan.guts", CombatRule.PRIORITY_DEFENSIVE + 15, 15000L, 5.0,
			ctx -> (ctx.hpPercent <= 25.0) && ctx.isPvp && !ctx.phantom.isAffectedBySkill(176),
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 139), 139),
		CombatRule.of("titan.battle_roar", CombatRule.PRIORITY_DEFENSIVE, 25000L, 10.0,
			ctx -> (ctx.hpPercent < 55.0) && (ctx.hpPercent > 30.0),
			ctx -> CombatHelpers.castFirstOnSelf(ctx.phantom, 121, 440), 121, 440),
		CombatRule.of("titan.armor_crush", CombatRule.PRIORITY_INTERRUPT, 6000L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150),
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 362), 362),
		CombatRule.of("titan.heavy_strike", CombatRule.PRIORITY_PRIMARY_SKILL, 3500L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 315, 190, 347),
			315, 190, 347),
		CombatRule.of("titan.rage_buff", CombatRule.PRIORITY_SELF_BUFF, 15000L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 94, 287), 94, 287),
		CombatRule.of("titan.toggles", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 312, ctx.mpPercent > 30.0)
				|| CombatHelpers.ensureToggle(ctx.phantom, 424, ctx.mpPercent > 35.0),
			312, 424)
	))
	{
	};
	
	/** Grand Khavatari (Tyrant / Orc Monk): Spirit Totems + Focused Force charges + Force Blaster / Hurricane Assault / Cripple. */
	public static final CombatStrategy GRAND_KHAVATARI = new CombatStrategy("grand_khavatari", "warrior", false, List.of(
		CombatRule.of("khavatari.force_barrier", CombatRule.PRIORITY_DEFENSIVE, 30000L, 15.0,
			ctx -> ctx.hpPercent < 30.0,
			ctx -> CombatHelpers.castFirstOnSelf(ctx.phantom, 443, 420), 443, 420),
		CombatRule.of("khavatari.bison_totem", CombatRule.PRIORITY_DEFENSIVE - 5, 20000L, 15.0,
			ctx -> ctx.hpPercent <= 35.0,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 292), 292),
		CombatRule.of("khavatari.focused_force", CombatRule.PRIORITY_BURST + 10, 3000L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.charges < 3),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 346) || CombatHelpers.castOnSelf(ctx.phantom, 50),
			346, 50),
		CombatRule.of("khavatari.cripple_stun", CombatRule.PRIORITY_DEBUFF, 8000L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.isPvp || ctx.isTargetCasting) && (ctx.distance <= 140),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 95, 120), 95, 120),
		CombatRule.of("khavatari.force_skills", CombatRule.PRIORITY_PRIMARY_SKILL, 2500L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 284, 54, 17, 35, 280, 281, 81),
			284, 54, 17, 35, 280, 281, 81),
		CombatRule.of("khavatari.totems", CombatRule.PRIORITY_SELF_BUFF, 15000L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingSelfBuff(ctx.phantom, 282, 109, 76, 425, 298, 83),
			282, 109, 76, 425, 298, 83),
		CombatRule.of("khavatari.fist_fury", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.hpPercent > 45.0) || (ctx.hpPercent < 25.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 222, ctx.hpPercent > 40.0), 222)
	))
	{
	};
	
	/** Maestro (Warsmith / Artisan): Mechanic Golem / Big Boom, Hammer Crush / Stun Attack, Whirlwind, Battle Roar. */
	public static final CombatStrategy MAESTRO = new CombatStrategy("maestro", "warsmith", false, List.of(
		CombatRule.of("maestro.battle_roar", CombatRule.PRIORITY_DEFENSIVE, 25000L, 10.0,
			ctx -> ctx.hpPercent < 55.0,
			ctx -> CombatHelpers.castFirstOnSelf(ctx.phantom, 121, 34), 121, 34),
		CombatRule.of("maestro.summon_golem", CombatRule.PRIORITY_SUMMON_SUPPORT, 35000L, 30.0,
			ctx -> !ctx.hasLiveSummon(),
			ctx ->
			{
				if (CombatHelpers.castFirstOnSelf(ctx.phantom, 25, 301))
				{
					PhantomCombatEngine.getInstance().summonsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 25, 301),
		CombatRule.of("maestro.stun_crush", CombatRule.PRIORITY_INTERRUPT, 5500L, 18.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 140),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 260, 100), 260, 100),
		CombatRule.of("maestro.whirlwind", CombatRule.PRIORITY_PRIMARY_SKILL, 4000L, 22.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 347, 36), 347, 36),
		CombatRule.of("maestro.war_frenzy", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 424, ctx.mpPercent > 30.0), 424)
	))
	{
	};
}
