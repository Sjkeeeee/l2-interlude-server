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
 * Combat profiles for all 3 Interlude Summoner classes:
 * Arcana Lord (Warlock), Elemental Master (Elemental Summoner), Spectral Master (Phantom Summoner).
 */
public final class SummonerProfiles
{
	private SummonerProfiles()
	{
	}
	
	private static CombatStrategy buildSummoner(String id, int[] servitorIds, int cubicId, int finalServitorBuffId, int[] nukeAssistIds)
	{
		return new CombatStrategy(id, "summoner", true, List.of(
			// Heal servitor when HP < 65%
			CombatRule.of(id + ".servitor_heal", CombatRule.PRIORITY_HEAL_TRIAGE, 2500L, 10.0,
				ctx -> ctx.hasLiveSummon() && (ctx.summonHpPercent < 65.0),
				ctx ->
				{
					if (CombatHelpers.castOnTarget(ctx.phantom, ctx.summon, 1127))
					{
						PhantomCombatEngine.getInstance().healsCast.incrementAndGet();
						return true;
					}
					return false;
				}, 1127),
			// Maintain class servitor
			CombatRule.of(id + ".summon_servitor", CombatRule.PRIORITY_SUMMON_SUPPORT, 30000L, 30.0,
				ctx -> !ctx.hasLiveSummon(),
				ctx ->
				{
					if (CombatHelpers.castFirstOnSelf(ctx.phantom, servitorIds))
					{
						PhantomCombatEngine.getInstance().summonsCast.incrementAndGet();
						return true;
					}
					return false;
				}, servitorIds),
			// Maintain class cubic
			CombatRule.of(id + ".summon_cubic", CombatRule.PRIORITY_SUMMON_SUPPORT - 10, 30000L, 30.0,
				ctx -> ctx.activeCubicCount < 1,
				ctx -> CombatHelpers.castOnSelf(ctx.phantom, cubicId), cubicId),
			// PvP Warrior Bane / Mage Bane / Betray
			CombatRule.of(id + ".pvp_banes", CombatRule.PRIORITY_DEBUFF, 10000L, 20.0,
				ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead,
				ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 1350, 1351, 1380),
				1350, 1351, 1380),
			// Buff servitor: Haste, Physical Shield, Magic Shield, Wind Walk, class Servitor buff
			CombatRule.of(id + ".servitor_buffs", CombatRule.PRIORITY_SELF_BUFF, 12000L, 25.0,
				ctx -> ctx.hasLiveSummon(),
				ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.summon, finalServitorBuffId, 1349, 1141, 1140, 1139, 1144),
				finalServitorBuffId, 1349, 1141, 1140, 1139, 1144),
			// Nuke assist while servitor tanks
			CombatRule.of(id + ".nuke_assist", CombatRule.PRIORITY_PRIMARY_SKILL, 2200L, 25.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead,
				ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, nukeAssistIds), nukeAssistIds),
			// Transfer Pain toggle
			CombatRule.of(id + ".transfer_pain", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
				ctx -> ctx.hasLiveSummon() && ((ctx.mpPercent > 25.0) || (ctx.mpPercent < 12.0)),
				ctx -> CombatHelpers.ensureToggle(ctx.phantom, 1262, ctx.mpPercent > 20.0), 1262)
		))
		{
		};
	}
	
	/** Arcana Lord (Warlock). */
	public static final CombatStrategy ARCANA_LORD = buildSummoner("arcana_lord",
		new int[] { 1406, 1331, 1276, 1225, 1111 }, 1279, 1346, new int[] { 1220, 1177 });
	
	/** Elemental Master (Elemental Summoner). */
	public static final CombatStrategy ELEMENTAL_MASTER = buildSummoner("elemental_master",
		new int[] { 1407, 1332, 1277, 1227, 1226 }, 1280, 1347, new int[] { 1175, 1177 });
	
	/** Spectral Master (Phantom Summoner). */
	public static final CombatStrategy SPECTRAL_MASTER = buildSummoner("spectral_master",
		new int[] { 1408, 1333, 1278, 1228, 1128 }, 1281, 1348, new int[] { 1178, 1177 });
}
