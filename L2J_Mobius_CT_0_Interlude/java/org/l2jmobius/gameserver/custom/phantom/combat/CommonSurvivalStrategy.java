/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;

/**
 * Shared survival rules evaluated alongside every class strategy (emergency HP/CP potions, PvP cast interrupt).
 */
public final class CommonSurvivalStrategy extends CombatStrategy
{
	public static final CommonSurvivalStrategy INSTANCE = new CommonSurvivalStrategy();
	
	private CommonSurvivalStrategy()
	{
		super("common_survival", "common", false, List.of(
			CombatRule.of("common.emergency_hp_potion", CombatRule.PRIORITY_EMERGENCY, 3000L, 0.0,
				ctx -> ctx.hpPercent < Math.max(25, PhantomConfig.POTION_HP_PERCENT),
				ctx ->
				{
					if (CombatHelpers.useHpPotion(ctx.phantom))
					{
						PhantomCombatEngine.getInstance().potionsUsed.incrementAndGet();
						return true;
					}
					return false;
				}),
			CombatRule.of("common.emergency_cp_potion", CombatRule.PRIORITY_EMERGENCY - 5, 2500L, 0.0,
				ctx -> ctx.isPvp && (ctx.cpPercent < 55.0),
				ctx ->
				{
					if (CombatHelpers.useCpPotion(ctx.phantom))
					{
						PhantomCombatEngine.getInstance().potionsUsed.incrementAndGet();
						return true;
					}
					return false;
				}),
			CombatRule.of("common.emergency_mp_potion", CombatRule.PRIORITY_SUSTAIN - 10, 5000L, 0.0,
				ctx -> ctx.mpPercent < 20.0,
				ctx ->
				{
					if (CombatHelpers.useMpPotion(ctx.phantom))
					{
						PhantomCombatEngine.getInstance().potionsUsed.incrementAndGet();
						return true;
					}
					return false;
				})
		));
	}
}
