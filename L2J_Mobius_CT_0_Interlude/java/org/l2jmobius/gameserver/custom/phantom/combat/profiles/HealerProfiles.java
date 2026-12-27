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
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;

/**
 * Combat profiles for all 3 Interlude Healer classes:
 * Cardinal (Bishop), Eva's Saint (EE), Shillien Saint (SE).
 * Strict triage priority: Self-heal <45% -> Resurrect dead ally -> Party heal <70% -> Dispel/Cleanse -> Recharge -> PvP CC -> Solo nuke.
 */
public final class HealerProfiles
{
	private HealerProfiles()
	{
	}
	
	private static int countInjuredPartyMembers(org.l2jmobius.gameserver.custom.phantom.combat.CombatContext ctx)
	{
		if ((ctx == null) || (ctx.phantom == null) || (ctx.partyMembers == null) || ctx.partyMembers.isEmpty())
		{
			return 0;
		}
		int injured = 0;
		for (var member : ctx.partyMembers)
		{
			if ((member == null) || !member.isOnline() || member.isDead() || (ctx.phantom.calculateDistance2D(member) > 1000))
			{
				continue;
			}
			final double hpPct = (member.getCurrentHp() * 100.0) / Math.max(1.0, member.getMaxHp());
			if ((hpPct < 72.0) && !PhantomTrainFarmer.getInstance().shouldHoldHealForLimitPrep(member))
			{
				injured++;
			}
		}
		return injured;
	}
	
	private static List<CombatRule> buildHealerRules(String prefix, boolean isBishop, boolean hasRecharge, int[] partyBuffs, int[] pvpCc, int[] soloNukes)
	{
		final List<CombatRule> rules = new ArrayList<>();
		// 1. Self-heal emergency (< 60% HP)
		rules.add(CombatRule.of(prefix + ".self_heal_emergency", CombatRule.PRIORITY_HEAL_TRIAGE + 40, 600L, 5.0,
			ctx -> ctx.hpPercent < 60.0,
			ctx ->
			{
				if (CombatHelpers.castFirstOnSelf(ctx.phantom, 1401, 1218, 1217, 1015, 1011))
				{
					PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 1401, 1218, 1217, 1015, 1011));
		
		// 2. Resurrect dead party member
		rules.add(CombatRule.of(prefix + ".resurrect_ally", CombatRule.PRIORITY_RESURRECT, 5000L, 15.0,
			ctx -> ctx.hasDeadPartyMember() && (ctx.hpPercent >= 45.0),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.deadPartyMember, 1016, 1254), 1016, 1254));
		
		// 3. Party triage heal (< 70% HP; Bishop also uses Balance Life / Group Heals)
		if (isBishop)
		{
			rules.add(CombatRule.of(prefix + ".balance_life", CombatRule.PRIORITY_HEAL_TRIAGE + 25, 15000L, 15.0,
				ctx -> ctx.hasParty() && (ctx.lowestPartyHpPercent < 55.0) && (countInjuredPartyMembers(ctx) >= 2)
					&& !PhantomTrainFarmer.getInstance().shouldHoldHealForLimitPrep(ctx.lowestPartyMember),
				ctx ->
				{
					if (CombatHelpers.castFirstOnSelf(ctx.phantom, 1402, 1219))
					{
						PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
						return true;
					}
					return false;
				}, 1402, 1219));
		}
		
		rules.add(CombatRule.of(prefix + ".party_heal", CombatRule.PRIORITY_HEAL_TRIAGE, 600L, 8.0,
			ctx -> ctx.hasParty() && (ctx.lowestPartyHpPercent < 82.0) && !PhantomTrainFarmer.getInstance().shouldHoldHealForLimitPrep(ctx.lowestPartyMember),
			ctx ->
			{
				if (CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.lowestPartyMember, 1401, 1218, 1217, 1015, 1011))
				{
					PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
					return true;
				}
				return false;
			}, 1401, 1218, 1217, 1015, 1011));
		
		// 4. Cleanse / Purify debuffed party member (only when party HP is stable)
		rules.add(CombatRule.of(prefix + ".dispel_debuff", CombatRule.PRIORITY_DISPEL, 4000L, 12.0,
			ctx -> ctx.hasDebuffedPartyMember() && (ctx.lowestPartyHpPercent >= 85.0),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.debuffedPartyMember, 1409, 1018, 1020),
			1409, 1018, 1020));
		
		// 5. Recharge low-MP caster/healer in party (EE / SE)
		if (hasRecharge)
		{
			rules.add(CombatRule.of(prefix + ".recharge_ally", CombatRule.PRIORITY_PARTY_BUFF + 30, 3500L, 30.0,
				ctx -> ctx.hasParty() && (ctx.lowestMpPartyPercent < 55.0) && (ctx.mpPercent > 35.0),
				ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.lowestMpPartyMember, 1013), 1013));
		}
		
		// 6. PvP Mana Burn / Trance / Sleep / Root
		rules.add(CombatRule.of(prefix + ".pvp_control", CombatRule.PRIORITY_INTERRUPT, 7000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, pvpCc), pvpCc));
		
		// 7. Support party buffs (EE / SE)
		if (partyBuffs.length > 0)
		{
			rules.add(CombatRule.of(prefix + ".party_buffs", CombatRule.PRIORITY_PARTY_BUFF, 12000L, 25.0,
				ctx -> (ctx.lowestPartyHpPercent >= 75.0),
				ctx -> CombatHelpers.castMissingSingleTargetPartyBuff(ctx.phantom, ctx.partyMembers, partyBuffs), partyBuffs));
		}
		
		// 8. Solo grinding nuke (Turn Undead / Might of Heaven / Wind Strike; avoid nuking in 7s dungeon parties)
		rules.add(CombatRule.of(prefix + ".solo_nuke", CombatRule.PRIORITY_PRIMARY_SKILL, 1200L, 12.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (!ctx.hasParty() || (!ctx.phantom.isIn7sDungeon() && (ctx.lowestPartyHpPercent >= 85.0))),
			ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, soloNukes), soloNukes));
		
		return rules;
	}
	
	/** Cardinal (Bishop / Cleric). */
	public static final CombatStrategy CARDINAL = new CombatStrategy("cardinal", "healer", true,
		buildHealerRules("cardinal", true, false,
			new int[0],
			new int[] { 1398, 1394, 1069 },
			new int[] { 1400, 1028, 1177 }))
	{
	};
	
	/** Eva's Saint (Elven Elder / Oracle). */
	public static final CombatStrategy EVA_SAINT = new CombatStrategy("eva_saint", "healer", true,
		buildHealerRules("eva_saint", false, true,
			new int[] { 1355, 1397, 1303, 1204, 1040, 1078, 1035 },
			new int[] { 1398, 1394, 1395 },
			new int[] { 1400, 1028, 1177 }))
	{
	};
	
	/** Shillien Saint (Shillien Elder / Shillien Oracle). */
	public static final CombatStrategy SHILLIEN_SAINT = new CombatStrategy("shillien_saint", "healer", true,
		buildHealerRules("shillien_saint", false, true,
			new int[] { 1357, 1059, 1268, 1242, 1077, 1068, 1040, 1204 },
			new int[] { 1398, 1394, 1201 },
			new int[] { 1177 }))
	{
	};
}
