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
 * Combat profiles for all 5 Interlude Buffer & Bard classes:
 * Hierophant (Prophet), Spectral Dancer (Bladedancer), Sword Muse (Swordsinger), Dominator (Overlord), Doomcryer (Warcryer).
 */
public final class BufferBardProfiles
{
	private BufferBardProfiles()
	{
	}
	
	/** Hierophant (Prophet): full party/self buffs, Dryad Root, Mana Burn, Block Shield/WW, emergency heal, nuke/melee. */
	public static final CombatStrategy HIEROPHANT = new CombatStrategy("hierophant", "buffer", false, List.of(
		CombatRule.of("hierophant.emergency_heal", CombatRule.PRIORITY_HEAL_TRIAGE, 3000L, 10.0,
			ctx -> ctx.hpPercent < 50.0,
			ctx ->
			{
				if (CombatHelpers.castFirstOnSelf(ctx.phantom, 1217, 1015, 1011))
				{
					PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 1217, 1015, 1011),
		CombatRule.of("hierophant.pvp_control", CombatRule.PRIORITY_INTERRUPT, 8000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 1201, 1398, 1358, 1359),
			1201, 1398, 1358, 1359),
		CombatRule.of("hierophant.party_buffs", CombatRule.PRIORITY_PARTY_BUFF, 8000L, 20.0,
			ctx -> true,
			ctx -> CombatHelpers.castMissingSingleTargetPartyBuff(ctx.phantom, ctx.partyMembers,
				1356, 1086, 1085, 1204, 1068, 1040, 1077, 1242, 1045, 1048, 1062),
			1356, 1086, 1085, 1204, 1068, 1040, 1077, 1242, 1045, 1048, 1062),
		CombatRule.of("hierophant.solo_nuke", CombatRule.PRIORITY_PRIMARY_SKILL, 2500L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 1177), 1177)
	))
	{
	};
	
	/** Spectral Dancer (Bladedancer): 2-minute dance rotation + Medusa + Hex + Demonic Blade Dance. */
	public static final CombatStrategy SPECTRAL_DANCER = new CombatStrategy("spectral_dancer", "bard", false, List.of(
		CombatRule.of("bd.medusa", CombatRule.PRIORITY_INTERRUPT, 18000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150),
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 367), 367),
		CombatRule.of("bd.dance_rotation", CombatRule.PRIORITY_PARTY_BUFF + 20, 4500L, 20.0,
			ctx -> true,
			ctx ->
			{
				if (CombatHelpers.castMissingPartyAoEBuff(ctx.phantom, 274, 275, 271, 310, 276, 273, 365))
				{
					PhantomCombatEngine.getInstance().dancesSongsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 274, 275, 271, 310, 276, 273, 365),
		CombatRule.of("bd.hex_debuff", CombatRule.PRIORITY_DEBUFF, 8000L, 22.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 35.0),
			ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, 122, 115), 122, 115),
		CombatRule.of("bd.blade_dance", CombatRule.PRIORITY_PRIMARY_SKILL, 5000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 160),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 408, 70), 408, 70)
	))
	{
	};
	
	/** Sword Muse (Swordsinger): 2-minute song rotation + Song of Silence + Arrest + Entangle + Psycho Symphony. */
	public static final CombatStrategy SWORD_MUSE = new CombatStrategy("sword_muse", "bard", false, List.of(
		CombatRule.of("sws.silence_arrest", CombatRule.PRIORITY_INTERRUPT, 12000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 200),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 437, 402), 437, 402),
		CombatRule.of("sws.song_rotation", CombatRule.PRIORITY_PARTY_BUFF + 20, 4500L, 20.0,
			ctx -> true,
			ctx ->
			{
				if (CombatHelpers.castMissingPartyAoEBuff(ctx.phantom, 269, 264, 267, 268, 304, 349, 364, 363))
				{
					PhantomCombatEngine.getInstance().dancesSongsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 269, 264, 267, 268, 304, 349, 364, 363),
		CombatRule.of("sws.entangle", CombatRule.PRIORITY_DEBUFF, 10000L, 22.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 35.0),
			ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, 102), 102),
		CombatRule.of("sws.symphony", CombatRule.PRIORITY_PRIMARY_SKILL, 6000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 180),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 407, 98), 407, 98)
	))
	{
	};
	
	/** Dominator (Overlord): Heart/Honor of Pa'agrio CP/HP sustain, Seal debuffs, Victories of Pa'agrio, Steal Essence drain. */
	public static final CombatStrategy DOMINATOR = new CombatStrategy("dominator", "buffer", false, List.of(
		CombatRule.of("dominator.paagrio_sustain", CombatRule.PRIORITY_HEAL_TRIAGE, 5000L, 12.0,
			ctx -> (ctx.hpPercent < 65.0) || (ctx.cpPercent < 65.0) || (ctx.hasParty() && (ctx.lowestPartyHpPercent < 68.0)),
			ctx ->
			{
				if (CombatHelpers.castFirstOnSelf(ctx.phantom, 1256, 1305, 1306))
				{
					PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 1256, 1305, 1306),
		CombatRule.of("dominator.seal_debuffs", CombatRule.PRIORITY_DEBUFF + 15, 7000L, 20.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.isPvp || (ctx.targetHpPercent > 40.0)),
			ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, 1246, 1208, 1099, 1210, 1096, 1366),
			1246, 1208, 1099, 1210, 1096, 1366),
		CombatRule.of("dominator.paagrio_buffs", CombatRule.PRIORITY_PARTY_BUFF, 12000L, 25.0,
			ctx -> true,
			ctx -> CombatHelpers.castMissingPartyAoEBuff(ctx.phantom, 1414, 1365, 1261, 1008),
			1414, 1365, 1261, 1008),
		CombatRule.of("dominator.steal_essence", CombatRule.PRIORITY_PRIMARY_SKILL, 2200L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 1245, 1244), 1245, 1244),
		CombatRule.of("dominator.soul_cry", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 1001, ctx.mpPercent > 30.0), 1001)
	))
	{
	};
	
	/** Doomcryer (Warcryer / Orc Shaman / Orc Mage): Chant of Victory/Fire/Fury/Vampire party buffs, Soul Cry, Steal Essence, Freezing Flame, Dreaming Spirit. */
	public static final CombatStrategy DOOMCRYER = new CombatStrategy("doomcryer", "buffer", false, List.of(
		CombatRule.of("doomcryer.chant_of_life", CombatRule.PRIORITY_HEAL_TRIAGE, 6000L, 15.0,
			ctx -> (ctx.hpPercent < 60.0) || (ctx.hasParty() && (ctx.lowestPartyHpPercent < 65.0)),
			ctx ->
			{
				if (CombatHelpers.castOnSelf(ctx.phantom, 1229))
				{
					PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 1229),
		CombatRule.of("doomcryer.pvp_sleep", CombatRule.PRIORITY_INTERRUPT, 10000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 1097), 1097),
		CombatRule.of("doomcryer.chants", CombatRule.PRIORITY_PARTY_BUFF + 10, 8000L, 20.0,
			ctx -> true,
			ctx -> CombatHelpers.castMissingPartyAoEBuff(ctx.phantom, 1363, 1413, 1006, 1251, 1310, 1007, 1009, 1253, 1308, 1309),
			1363, 1413, 1006, 1251, 1310, 1007, 1009, 1253, 1308, 1309),
		CombatRule.of("doomcryer.steal_essence", CombatRule.PRIORITY_PRIMARY_SKILL, 2200L, 15.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 1245, 1244), 1245, 1244),
		CombatRule.of("doomcryer.soul_cry", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.mpPercent > 35.0) || (ctx.mpPercent < 15.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 1001, ctx.mpPercent > 30.0), 1001)
	))
	{
	};
}
