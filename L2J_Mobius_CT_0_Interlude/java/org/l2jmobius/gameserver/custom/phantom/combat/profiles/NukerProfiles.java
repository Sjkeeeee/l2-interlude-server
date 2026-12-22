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
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomFinisherLearning;
import org.l2jmobius.gameserver.entity.Location;

/**
 * Combat profiles for all 4 Interlude Nuker classes:
 * Archmage (Sorcerer), Soultaker (Necromancer), Mystic Muse (Spellsinger), Storm Screamer (Spellhowler).
 */
public final class NukerProfiles
{
	private NukerProfiles()
	{
	}
	
	private static List<CombatRule> baseNukerRules(String prefix, int[] openerDebuffs, int[] mainNukes, int[] pvpControl, int[] closeNukes, boolean isNecro)
	{
		final List<CombatRule> rules = new ArrayList<>();
		// MICRO LOD: kite away when melee target closes in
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
		
		// Necro summon + Transfer Pain + Corpse Life Drain
		if (isNecro)
		{
			rules.add(CombatRule.of(prefix + ".summon_undead", CombatRule.PRIORITY_SUMMON_SUPPORT, 30000L, 35.0,
				ctx -> !ctx.hasLiveSummon(),
				ctx ->
				{
					if (CombatHelpers.castFirstOnSelf(ctx.phantom, 1334, 1154, 1129))
					{
						PhantomCombatEngine.getInstance().summonsCast.incrementAndGet();
						return true;
					}
					return false;
				}, 1334, 1154, 1129));
			
			rules.add(CombatRule.of(prefix + ".transfer_pain", CombatRule.PRIORITY_TOGGLE + 50, 8000L, 0.0,
				ctx -> ctx.hasLiveSummon() && ((ctx.mpPercent > 25.0) || (ctx.mpPercent < 12.0)),
				ctx -> CombatHelpers.ensureToggle(ctx.phantom, 1262, ctx.mpPercent > 20.0), 1262));
			
			rules.add(CombatRule.of(prefix + ".vampiric_sustain", CombatRule.PRIORITY_SUSTAIN + 20, 4000L, 15.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.hpPercent < 70.0),
				ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, 1234, 1147), 1234, 1147));
			
			rules.add(CombatRule.of(prefix + ".corpse_life_drain", CombatRule.PRIORITY_SUSTAIN + 30, 5000L, 10.0,
				ctx -> (ctx.target != null) && ctx.isTargetDead && (ctx.hpPercent < 80.0),
				ctx -> CombatHelpers.castOnTarget(ctx.phantom, ctx.target, 1151), 1151));
		}
		
		// PvP control: Cancel / Sleep / Silence / Anchor / Slow / Fear
		rules.add(CombatRule.of(prefix + ".pvp_control", CombatRule.PRIORITY_INTERRUPT, 9000L, 20.0,
			ctx -> ctx.isPvp && (ctx.target != null) && !ctx.isTargetDead,
			ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, pvpControl), pvpControl));
		
		// Body to Mind when MP is low and HP is safe
		rules.add(CombatRule.of(prefix + ".body_to_mind", CombatRule.PRIORITY_SUSTAIN, 4000L, 0.0,
			ctx -> (ctx.mpPercent < 42.0) && (ctx.hpPercent > 58.0),
			ctx -> CombatHelpers.castOnSelf(ctx.phantom, 1157), 1157));
		
		// Opener debuff (Surrender / Curse Gloom) on high-HP target
		rules.add(CombatRule.of(prefix + ".opener_debuff", CombatRule.PRIORITY_DEBUFF, 8000L, 25.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.targetHpPercent > 65.0),
			ctx -> CombatHelpers.castMissingDebuff(ctx.phantom, ctx.target, openerDebuffs), openerDebuffs));
		
		// Close-range Aura Flash / Aura Flare burst
		if (closeNukes.length > 0)
		{
			rules.add(CombatRule.of(prefix + ".close_flare", CombatRule.PRIORITY_BURST, 3500L, 18.0,
				ctx -> (ctx.target != null) && !ctx.isTargetDead && (ctx.distance <= 150),
				ctx -> CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, closeNukes), closeNukes));
		}
		
		// Primary elemental nuke chain
		rules.add(CombatRule.of(prefix + ".main_nuke", CombatRule.PRIORITY_PRIMARY_SKILL, 900L, 8.0,
			ctx -> (ctx.target != null) && !ctx.isTargetDead,
			ctx -> PhantomFinisherLearning.cast(ctx, mainNukes), mainNukes));
		
		// Arcane Power toggle (ON while HP > 65% and MP > 35%)
		rules.add(CombatRule.of(prefix + ".arcane_power", CombatRule.PRIORITY_TOGGLE, 8000L, 0.0,
			ctx -> (ctx.hpPercent > 65.0) || (ctx.hpPercent < 45.0),
			ctx -> CombatHelpers.ensureToggle(ctx.phantom, 337, (ctx.hpPercent > 60.0) && (ctx.mpPercent > 30.0)), 337));
		
		return rules;
	}
	
	/** Archmage (Sorcerer / Wizard / Human Mage). */
	public static final CombatStrategy ARCHMAGE = new CombatStrategy("archmage", "nuker", true,
		baseNukerRules("archmage",
			new int[] { 1083, 1338 },
			new int[] { 1339, 1230, 1220, 1177 },
			new int[] { 1056, 1069, 1160 },
			new int[] { 1417, 1231 },
			false))
	{
	};
	
	/** Soultaker (Necromancer). */
	public static final CombatStrategy SOULTAKER = new CombatStrategy("soultaker", "nuker", true,
		baseNukerRules("soultaker",
			new int[] { 1263, 1336, 1337 },
			new int[] { 1343, 1148, 1234, 1147, 1177 },
			new int[] { 1064, 1170, 1169, 1160 },
			new int[0],
			true))
	{
	};
	
	/** Mystic Muse (Spellsinger / Elven Wizard / Elven Mage). */
	public static final CombatStrategy MYSTIC_MUSE = new CombatStrategy("mystic_muse", "nuker", true,
		baseNukerRules("mystic_muse",
			new int[] { 1071 },
			new int[] { 1340, 1235, 1265, 1175, 1177 },
			new int[] { 1056, 1069, 1236 },
			new int[] { 1417, 1231 },
			false))
	{
	};
	
	/** Storm Screamer (Spellhowler / Dark Wizard / Dark Mage). */
	public static final CombatStrategy STORM_SCREAMER = new CombatStrategy("storm_screamer", "nuker", true,
		baseNukerRules("storm_screamer",
			new int[] { 1074 },
			new int[] { 1341, 1239, 1267, 1178, 1234, 1177 },
			new int[] { 1064, 1160, 1169 },
			new int[] { 1231 },
			false))
	{
	};
}
