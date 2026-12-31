/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.ai;

import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGearProgression;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * Real auto-soulshot, blessed spiritshot, arrow, and consumable supply manager for Phantom Players.
 * Ensures combat phantoms fire genuine glowing soulshot/spiritshot/arrow visuals in the 3D client
 * and reports supply depletion back to {@link PhantomUtilityPlanner}.
 */
public final class PhantomSupplyManager
{
	// Verified Interlude item IDs (NG, D, C, B, A, S).
	public static final int[] SOULSHOTS = { 1835, 1463, 1464, 1465, 1466, 1467 };
	public static final int[] SPIRITSHOTS = { 2509, 2510, 2511, 2512, 2513, 2514 };
	public static final int[] BLESSED_SPIRITSHOTS = { 3947, 3948, 3949, 3950, 3951, 3952 };
	public static final int[] ARROWS = { 17, 1341, 1342, 1343, 1344, 1345 };
	
	public static final int SOE_ID = 736;
	public static final int HP_POTION_LOW = 1061;
	public static final int HP_POTION_HIGH = 1539;
	public static final int CP_POTION_LOW = 5591;
	public static final int CP_POTION_HIGH = 5592;
	public static final int MP_POTION = 728;
	
	public final AtomicLong autoShotsEnabled = new AtomicLong();
	public final AtomicLong recharges = new AtomicLong();
	public final AtomicLong restocksTriggered = new AtomicLong();
	
	private PhantomSupplyManager()
	{
	}
	
	/** Converts a CrystalType to 0..5 grade index (NG=0, D=1, C=2, B=3, A=4, S=5). */
	public static int gradeIndex(CrystalType grade)
	{
		if (grade == null)
		{
			return 0;
		}
		return switch (grade)
		{
			case D -> 1;
			case C -> 2;
			case B -> 3;
			case A -> 4;
			case S -> 5;
			default -> 0;
		};
	}
	
	public static int soulshotForGrade(CrystalType grade)
	{
		return SOULSHOTS[gradeIndex(grade)];
	}
	
	public static int spiritshotForGrade(CrystalType grade)
	{
		return SPIRITSHOTS[gradeIndex(grade)];
	}
	
	public static int blessedSpiritshotForGrade(CrystalType grade)
	{
		return BLESSED_SPIRITSHOTS[gradeIndex(grade)];
	}
	
	public static int arrowForGrade(CrystalType grade)
	{
		return ARROWS[gradeIndex(grade)];
	}
	
	/** Determines the weapon grade for a player (falls back to level-based grade if unarmed). */
	public static CrystalType resolveWeaponGrade(Player player)
	{
		if (player == null)
		{
			return CrystalType.NONE;
		}
		final Weapon w = player.getActiveWeaponItem();
		if (w != null)
		{
			return w.getCrystalType();
		}
		final int lv = player.getLevel();
		if (lv >= 76)
		{
			return CrystalType.S;
		}
		if (lv >= 61)
		{
			return CrystalType.A;
		}
		if (lv >= 52)
		{
			return CrystalType.B;
		}
		if (lv >= 40)
		{
			return CrystalType.C;
		}
		if (lv >= 20)
		{
			return CrystalType.D;
		}
		return CrystalType.NONE;
	}
	
	/** Returns the primary shot item ID for a player, respecting ServerStage item locks. */
	public static int primaryShotFor(Player player)
	{
		final CrystalType grade = resolveWeaponGrade(player);
		int idx = gradeIndex(grade);
		final boolean mage = (player != null) && player.getPlayerClass().isMage();
		final int[] table = mage ? BLESSED_SPIRITSHOTS : SOULSHOTS;
		while ((idx > 0) && ServerStage.isItemLocked(table[idx]))
		{
			idx--;
		}
		return table[idx];
	}
	
	/**
	 * Ensures grade-appropriate shots, arrows (for bows), healing/CP potions, and SoE are present,
	 * enables {@code Player.addAutoSoulShot(int)}, and calls {@code Player.rechargeShots(true, true)}.
	 */
	public void ensureSuppliesAndEnableAutoShots(Player player, boolean grantInitialFloor)
	{
		if ((player == null) || !PhantomConfig.USE_SHOTS)
		{
			return;
		}
		if (PhantomGearProgression.consumablesEnabled())
		{
			PhantomGearProgression.restock(player);
			return;
		}
		final int shotId = primaryShotFor(player);
		final int wantedShots = Math.max(150, PhantomConfig.SUPPLY_SHOTS);
		topUpOrGrant(player, shotId, wantedShots, grantInitialFloor);
		
		if (player.getInventory().getItemByItemId(shotId) != null)
		{
			if (!player.getAutoSoulShot().contains(shotId))
			{
				player.getAutoSoulShot().clear();
				player.addAutoSoulShot(shotId);
				autoShotsEnabled.incrementAndGet();
			}
			player.rechargeShots(true, true);
			recharges.incrementAndGet();
		}
		
		final Weapon w = player.getActiveWeaponItem();
		if ((w != null) && (w.getItemType() == WeaponType.BOW))
		{
			int arrowIdx = gradeIndex(w.getCrystalType());
			while ((arrowIdx > 0) && ServerStage.isItemLocked(ARROWS[arrowIdx]))
			{
				arrowIdx--;
			}
			final int arrowId = ARROWS[arrowIdx];
			topUpOrGrant(player, arrowId, Math.max(200, PhantomConfig.SUPPLY_ARROWS), grantInitialFloor);
			final Item arrows = player.getInventory().getItemByItemId(arrowId);
			if ((arrows != null) && !arrows.isEquipped())
			{
				player.getInventory().equipItem(arrows);
			}
		}
		
		// Consumables: HP potions, CP potions (lv 20+), SoE.
		final int hpPot = PhantomGear.potionFor(player);
		topUpOrGrant(player, hpPot, Math.max(10, PhantomConfig.SUPPLY_POTIONS), grantInitialFloor);
		topUpOrGrant(player, SOE_ID, 2, grantInitialFloor);
		if (player.getLevel() >= 20)
		{
			final int cpPot = player.getLevel() >= 40 ? CP_POTION_HIGH : CP_POTION_LOW;
			if (!ServerStage.isItemLocked(cpPot))
			{
				topUpOrGrant(player, cpPot, 12, grantInitialFloor);
			}
		}
	}
	
	/** @return 0.0..1.0 remaining supply ratio (minimum across shots, arrows if bow, HP pots, SoE). */
	public double supplyRatio(Player player)
	{
		if (player == null)
		{
			return 1.0;
		}
		double minRatio = 1.0;
		if (PhantomConfig.USE_SHOTS)
		{
			final int shotId = primaryShotFor(player);
			final int have = PhantomEconomy.count(player, shotId);
			final int target = Math.max(100, PhantomConfig.SUPPLY_SHOTS);
			minRatio = Math.min(minRatio, Math.min(1.0, (double) have / target));
		}
		final Weapon w = player.getActiveWeaponItem();
		if ((w != null) && (w.getItemType() == WeaponType.BOW))
		{
			final int arrowId = arrowForGrade(w.getCrystalType());
			final int have = PhantomEconomy.count(player, arrowId);
			final int target = Math.max(100, PhantomConfig.SUPPLY_ARROWS);
			minRatio = Math.min(minRatio, Math.min(1.0, (double) have / target));
		}
		final int hpPot = PhantomGear.potionFor(player);
		final int havePot = PhantomEconomy.count(player, hpPot);
		minRatio = Math.min(minRatio, Math.min(1.0, (double) havePot / Math.max(5, PhantomConfig.SUPPLY_POTIONS)));
		return Math.max(0.0, Math.min(1.0, minRatio));
	}
	
	public boolean needsRestock(Player player)
	{
		final boolean low = supplyRatio(player) < 0.22;
		if (low)
		{
			restocksTriggered.incrementAndGet();
		}
		return low;
	}
	
	/** Human-readable shot & consumable summary for {@code //phantom inspect}. */
	public String describeShotStatus(Player player)
	{
		if (player == null)
		{
			return "-";
		}
		final int shotId = primaryShotFor(player);
		final int shotCount = PhantomEconomy.count(player, shotId);
		final boolean auto = player.getAutoSoulShot().contains(shotId);
		final int potId = PhantomGear.potionFor(player);
		final int potCount = PhantomEconomy.count(player, potId);
		final int soeCount = PhantomEconomy.count(player, SOE_ID);
		return (auto ? "AutoShot#" : "Shot#") + shotId + " (x" + shotCount + ") | Pot#" + potId + " (x" + potCount + ") | SoE x" + soeCount;
	}
	
	public int activeAutoShotCount()
	{
		int count = 0;
		for (PhantomBrain b : PhantomManager.getInstance().getActive())
		{
			final Player p = b.getPlayer();
			if ((p != null) && !p.getAutoSoulShot().isEmpty())
			{
				count++;
			}
		}
		return count;
	}
	
	public String stats()
	{
		return "supply[autoShots=" + activeAutoShotCount() + " enabled=" + autoShotsEnabled.get() + " recharges=" + recharges.get() + " restocks=" + restocksTriggered.get() + "]";
	}
	
	private static void topUpOrGrant(Player player, int itemId, int wanted, boolean grantFloor)
	{
		if ((wanted <= 0) || ServerStage.isItemLocked(itemId))
		{
			return;
		}
		final int have = PhantomEconomy.count(player, itemId);
		if (have >= (wanted / 2))
		{
			return;
		}
		final int missing = wanted - have;
		PhantomEconomy.buy(player, itemId, missing, Long.MAX_VALUE);
		if (grantFloor && !PhantomConfig.STRICT_X1_ECONOMY)
		{
			final int after = PhantomEconomy.count(player, itemId);
			final int floor = Math.max(2, wanted / 2);
			if (after < floor)
			{
				player.getInventory().addItem(ItemProcessType.REWARD, itemId, floor - after, player, null);
			}
		}
	}
	
	public static PhantomSupplyManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomSupplyManager INSTANCE = new PhantomSupplyManager();
	}
}
