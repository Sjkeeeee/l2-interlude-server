/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;

/**
 * Equipment by level, supplies (shots, potions, arrows, escape scrolls), class changes and skill choice for phantoms.
 */
public final class PhantomGear
{
	public static final int ADENA = 57;
	public static final int SOE = 736;
	static final int[] SOULSHOTS =
	{
		1835,
		1463,
		1464,
		1465,
		1466,
		1467
	};
	static final int[] BLESSED_SPIRITSHOTS =
	{
		3947,
		3948,
		3949,
		3950,
		3951,
		3952
	};
	static final int[] ARROWS =
	{
		17,
		1341,
		1342,
		1343,
		1344,
		1345
	};
	static final int[] HP_POTIONS =
	{
		1060,
		1061,
		1539
	};
	
	private static final int[][] FARM_SUPPLY_GROUPS = { SOULSHOTS, BLESSED_SPIRITSHOTS, ARROWS, HP_POTIONS };

	public static final int NEWBIE_SOULSHOT = 5789;
	public static final int NEWBIE_SPIRITSHOT = 5790;

	public static int preferredShotFor(Player player, int grade)
	{
		final boolean mystic = player.getPlayerClass().isMage();
		if (grade == 0)
		{
			final int beginner = mystic ? NEWBIE_SPIRITSHOT : NEWBIE_SOULSHOT;
			if (player.getInventory().getItemByItemId(beginner) != null)
			{
				return beginner;
			}
		}
		return mystic ? BLESSED_SPIRITSHOTS[grade] : SOULSHOTS[grade];
	}

	public static void enableBestAutoShot(Player player)
	{
		if (!PhantomConfig.USE_SHOTS || (player == null))
		{
			return;
		}
		final int grade = gradeIndex(player);
		final int shot = preferredShotFor(player, grade);
		if ((player.getInventory().getItemByItemId(shot) != null) && !player.getAutoSoulShot().contains(shot))
		{
			player.getAutoSoulShot().clear();
			player.addAutoSoulShot(shot);
			player.rechargeShots(true, true);
		}
	}

	static boolean isFarmSupply(int itemId)
	{
		if ((itemId == SOE) || (itemId == NEWBIE_SOULSHOT) || (itemId == NEWBIE_SPIRITSHOT))
		{
			return true;
		}
		for (int[] supplies : FARM_SUPPLY_GROUPS)
		{
			for (int id : supplies)
			{
				if (id == itemId)
				{
					return true;
				}
			}
		}
		return false;
	}

	private static final Set<PlayerClass> ARCHER_LINES = Set.of(PlayerClass.HAWKEYE, PlayerClass.SILVER_RANGER, PlayerClass.PHANTOM_RANGER);
	private static final Set<PlayerClass> DAGGER_LINES = Set.of(PlayerClass.ROGUE, PlayerClass.ELVEN_SCOUT, PlayerClass.ASSASSIN, PlayerClass.TREASURE_HUNTER, PlayerClass.PLAINS_WALKER, PlayerClass.ABYSS_WALKER);
	private static final Set<PlayerClass> DUAL_LINES = Set.of(PlayerClass.GLADIATOR, PlayerClass.BLADEDANCER);
	private static final Set<PlayerClass> POLE_LINES = Set.of(PlayerClass.WARLORD, PlayerClass.ORC_RAIDER, PlayerClass.DESTROYER);
	private static final Set<PlayerClass> FIST_LINES = Set.of(PlayerClass.ORC_MONK, PlayerClass.TYRANT);
	private static final Set<PlayerClass> BLUNT_LINES = Set.of(PlayerClass.DWARVEN_FIGHTER, PlayerClass.SCAVENGER, PlayerClass.BOUNTY_HUNTER, PlayerClass.ARTISAN, PlayerClass.WARSMITH);
	private static final Set<PlayerClass> TANK_SHIELD_LINES = Set.of(PlayerClass.KNIGHT, PlayerClass.PALADIN, PlayerClass.DARK_AVENGER, PlayerClass.ELVEN_KNIGHT, PlayerClass.TEMPLE_KNIGHT, PlayerClass.SWORDSINGER, PlayerClass.PALUS_KNIGHT, PlayerClass.SHILLIEN_KNIGHT);
	static final int AGGRESSION_SKILL_ID = 28;
	private static final int[] RAID_HEALS = {1217, 1015, 1011}; // Greater Heal, Battle Heal, Heal
	
	private PhantomGear()
	{
	}
	
	/** @return authentic Interlude gear kind for the player's class (MYSTIC, ARCHER, DAGGER, DUAL, POLE, FIST, BLUNT, TANK_SHIELD, or FIGHTER). */
	public static String kind(Player player)
	{
		return (player == null) ? "FIGHTER" : kind(player.getPlayerClass());
	}
	
	/** Pure class-to-gear-kind mapping (verified for all 89 Interlude PlayerClass values). */
	public static String kind(PlayerClass pc)
	{
		if (pc == null)
		{
			return "FIGHTER";
		}
		if (pc.isMage())
		{
			return "MYSTIC";
		}
		for (PlayerClass a : ARCHER_LINES)
		{
			if ((pc == a) || pc.equalsOrChildOf(a))
			{
				return "ARCHER";
			}
		}
		for (PlayerClass d : DAGGER_LINES)
		{
			if ((pc == d) || pc.equalsOrChildOf(d))
			{
				return "DAGGER";
			}
		}
		// Check DUAL before TANK_SHIELD because Bladedancer descends from Palus Knight.
		for (PlayerClass dual : DUAL_LINES)
		{
			if ((pc == dual) || pc.equalsOrChildOf(dual))
			{
				return "DUAL";
			}
		}
		for (PlayerClass pole : POLE_LINES)
		{
			if ((pc == pole) || pc.equalsOrChildOf(pole))
			{
				return "POLE";
			}
		}
		for (PlayerClass fist : FIST_LINES)
		{
			if ((pc == fist) || pc.equalsOrChildOf(fist))
			{
				return "FIST";
			}
		}
		for (PlayerClass blunt : BLUNT_LINES)
		{
			if ((pc == blunt) || pc.equalsOrChildOf(blunt))
			{
				return "BLUNT";
			}
		}
		for (PlayerClass tank : TANK_SHIELD_LINES)
		{
			if ((pc == tank) || pc.equalsOrChildOf(tank))
			{
				return "TANK_SHIELD";
			}
		}
		return "FIGHTER";
	}
	
	/** @return the combat archetype used by the KB spot table (tank, warrior, dagger, archer, nuker, healer, summoner, spoiler, warsmith). */
	public static String archetype(Player player)
	{
		final String k = kind(player);
		if (k.equals("ARCHER"))
		{
			return "archer";
		}
		if (k.equals("DAGGER"))
		{
			return "dagger";
		}
		final String n = player.getPlayerClass().name();
		if (k.equals("MYSTIC"))
		{
			if (player.getPlayerClass().isSummoner())
			{
				return "summoner";
			}
			if (n.contains("CLERIC") || n.contains("BISHOP") || n.contains("ORACLE") || n.contains("ELDER") || n.contains("SAINT") || n.contains("CARDINAL"))
			{
				return "healer";
			}
			return "nuker";
		}
		if (n.contains("KNIGHT") || n.contains("PALADIN") || n.contains("AVENGER") || n.contains("TEMPLAR"))
		{
			return "tank";
		}
		if (n.contains("SCAVENGER") || n.contains("BOUNTY") || n.contains("FORTUNE"))
		{
			return "spoiler";
		}
		if (n.contains("ARTISAN") || n.contains("WARSMITH") || n.contains("MAESTRO"))
		{
			return "warsmith";
		}
		return "warrior";
	}
	
	/** Pick a random next class (1st profession at 20, 2nd at 40). Refuses to shortcut when RealClassQuestsEnabled is True. */
	public static boolean changeClassIfDue(Player player)
	{
		if (PhantomConfig.REAL_CLASS_QUESTS_ENABLED)
		{
			return false;
		}
		return changeClassForBootstrap(player);
	}
	
	/** Internal helper for optional stage_living / GM leveled test spawns only. */
	static boolean changeClassForBootstrap(Player player)
	{
		final int level = player.getLevel();
		final PlayerClass pc = player.getPlayerClass();
		final boolean due = ((pc.level() == 0) && (level >= PhantomConfig.CLASS_CHANGE_SECOND_LEVEL)) || ((pc.level() == 1) && (level >= PhantomConfig.CLASS_CHANGE_THIRD_LEVEL));
		if (!due)
		{
			return false;
		}
		final List<PlayerClass> next = new ArrayList<>(pc.getNextClasses());
		if (next.isEmpty())
		{
			return false;
		}
		final PlayerClass chosen = next.get(Rnd.get(next.size()));
		player.setPlayerClass(chosen.getId());
		player.setBaseClass(player.getActiveClass());
		player.giveAvailableSkills(false, true, true);
		player.broadcastUserInfo();
		return true;
	}
	
	/** Learn every skill available for the level (as if bought at the trainer). */
	public static void learnSkills(Player player)
	{
		if (PhantomGearProgression.skillLearningEnabled())
		{
			PhantomGearProgression.learnSkills(player);
			return;
		}
		player.giveAvailableSkills(false, true, true);
	}
	
	static int gradeIndex(Player player)
	{
		final Weapon weapon = player.getActiveWeaponItem();
		return weapon == null ? 0 : gradeOf(weapon.getCrystalType());
	}
	
	/** @return 0 (no grade) .. 5 (S). */
	static int gradeOf(CrystalType ct)
	{
		return switch (ct)
		{
			case D -> 1;
			case C -> 2;
			case B -> 3;
			case A -> 4;
			case S -> 5;
			default -> 0;
		};
	}
	
	/**
	 * Equip the gear band of the level (FIGHTER/MYSTIC/ARCHER/DAGGER), removing pieces of older bands.
	 * @param player the phantom
	 * @param pay true to pay for the new pieces (GearPricePercent of the NPC price, bought "from players"); a phantom that cannot pay keeps its
	 *            old gear, unless it has no weapon at all (safety floor)
	 * @return true if something new was equipped
	 */
	public static boolean equipForLevel(Player player, boolean pay)
	{
		if (pay && PhantomGearProgression.gearEnabled())
		{
			return PhantomGearProgression.upgradeGear(player, true);
		}
		// Items above the grade of the server stage are never bought or worn.
		final int[] band = java.util.Arrays.stream(PhantomConfig.gearFor(kind(player), player.getLevel())).filter(id -> !org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(id)).toArray();
		if (band.length == 0)
		{
			return false;
		}
		final Set<Integer> wanted = new HashSet<>();
		final Set<Integer> preserved = new HashSet<>();
		final List<Integer> missing = new ArrayList<>();
		long cost = 0;
		for (int id : band)
		{
			wanted.add(id);
			if (org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.keepCurrentWeapon(player, id))
			{
				preserved.add(id);
				continue;
			}
			final Item item = player.getInventory().getItemByItemId(id);
			if ((item == null) || !item.isEquipped())
			{
				if (item == null)
				{
					missing.add(id);
					final int pricePct = PhantomConfig.STRICT_X1_ECONOMY ? Math.max(100, PhantomConfig.GEAR_PRICE_PERCENT) : PhantomConfig.GEAR_PRICE_PERCENT;
					cost += ((long) PhantomEconomy.basePrice(id) * pricePct) / 100;
				}
			}
		}
		if (pay && !missing.isEmpty())
		{
			if (!PhantomEconomy.pay(player, cost))
			{
				if (player.getActiveWeaponItem() != null)
				{
					PhantomEconomy.GEAR_DEFERRED.incrementAndGet();
					return false; // keeps the old gear and farms for it
				}
				PhantomEconomy.FLOOR_GRANTS.incrementAndGet();
			}
		}
		boolean changed = false;
		for (int id : band)
		{
			if (preserved.contains(id))
			{
				continue;
			}
			Item item = player.getInventory().getItemByItemId(id);
			if ((item != null) && item.isEquipped())
			{
				continue;
			}
			if (item == null)
			{
				item = player.getInventory().addItem(ItemProcessType.BUY, id, 1, player, null);
			}
			if ((item != null) && item.isEquipable())
			{
				applyGearVariance(player, item);
				player.getInventory().equipItem(item);
				changed = true;
			}
		}
		if (changed)
		{
			// Old gear that is no longer worn is sold to an NPC.
			for (Item item : new ArrayList<>(player.getInventory().getItems()))
			{
				if (item.isEquipable() && !item.isEquipped() && !wanted.contains(item.getId()) && !item.isStackable() && !org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.protect(player, item))
				{
					final long gain = item.getReferencePrice() / 2;
					player.getInventory().destroyItem(ItemProcessType.SELL, item, player, null);
					if (gain > 0)
					{
						player.addAdena(ItemProcessType.SELL, (int) gain, null, false);
						PhantomEconomy.ADENA_EARNED_NPC.addAndGet(gain);
					}
				}
			}
			player.broadcastUserInfo();
		}
		return changed;
	}
	
	/**
	 * Subtle, realistic gear enchant variance so phantoms of the same level do not all look identically +0.
	 * Bounded strictly to safe Interlude x1 values (0..+3 for lv20+ weapons/armor, 0 for newbies).
	 * @param player the phantom
	 * @param item newly equipped item
	 */
	public static void applyGearVariance(Player player, Item item)
	{
		if (PhantomConfig.STRICT_X1_ECONOMY || !PhantomConfig.GEAR_VARIANCE_ENABLED || (item == null) || !item.isEnchantable() || (player.getLevel() < PhantomConfig.MAIN_TOWN_LEVEL))
		{
			return;
		}
		if (item.getEnchantLevel() > 0)
		{
			return;
		}
		final int offset = PhantomPersona.of(player).gearVarianceOffset();
		if (offset <= 0)
		{
			return;
		}
		final int enchant = item.isWeapon() ? Math.min(3, offset) : Math.min(2, Math.max(0, offset - 1));
		if (enchant > 0)
		{
			item.setEnchantLevel(enchant);
		}
	}
	
	private static void topUp(Player player, int itemId, int wanted)
	{
		if ((wanted <= 0) || org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(itemId))
		{
			return;
		}
		final int have = PhantomEconomy.count(player, itemId);
		if (have >= (wanted / 3))
		{
			return;
		}
		// Real purchase at the NPC price; what cannot be paid is not bought (the safety floor covers potions and escape scrolls).
		PhantomEconomy.buy(player, itemId, wanted - have, Long.MAX_VALUE);
	}
	
	/** @return the healing potion for the level. */
	public static int potionFor(Player player)
	{
		final int level = player.getLevel();
		return level < 20 ? HP_POTIONS[0] : (level < 40 ? HP_POTIONS[1] : HP_POTIONS[2]);
	}
	
	/** Potions, escape scrolls, shots and arrows, bought in town with adena. Shots are put on auto use. */
	public static void restock(Player player)
	{
		if (PhantomGearProgression.consumablesEnabled())
		{
			PhantomGearProgression.restock(player);
			return;
		}
		final int grade = gradeIndex(player);
		final boolean mystic = player.getPlayerClass().isMage();
		// Potions and escape scrolls first (they matter most), then shots and arrows.
		final int potion = potionFor(player);
		topUp(player, potion, PhantomConfig.SUPPLY_POTIONS);
		topUp(player, SOE, 2);
		PhantomEconomy.floor(player, potion, PhantomConfig.FLOOR_POTIONS, PhantomConfig.FLOOR_SOE);
		if (PhantomConfig.USE_SHOTS)
		{
			player.getAutoSoulShot().clear();
			final int pref = preferredShotFor(player, grade);
			if ((pref != NEWBIE_SOULSHOT) && (pref != NEWBIE_SPIRITSHOT))
			{
				topUp(player, pref, PhantomConfig.SUPPLY_SHOTS);
			}
			if (player.getInventory().getItemByItemId(pref) != null)
			{
				player.addAutoSoulShot(pref);
				player.rechargeShots(true, true);
			}
		}
		final Weapon weapon = player.getActiveWeaponItem();
		if ((weapon != null) && (weapon.getItemType() == WeaponType.BOW))
		{
			topUp(player, ARROWS[grade], PhantomConfig.SUPPLY_ARROWS);
			final Item arrows = player.getInventory().getItemByItemId(ARROWS[grade]);
			if ((arrows != null) && !arrows.isEquipped())
			{
				player.getInventory().equipItem(arrows);
			}
		}
	}
	
	/**
	 * Loot that is not gear or supplies is sold to a merchant at the NPC price (half the reference price). A store keeper keeps materials and gear
	 * (its store stock).
	 * @param player the phantom
	 * @param keepMaterials true to keep materials (store keepers)
	 * @return how many stacks were sold
	 */
	/**
	 * Sell loot like a player: only to a merchant next to the phantom (GearNpcTradeEnabled), at the NPC sell price.
	 * @return how many stacks were sold
	 */
	public static int sellLoot(Player player, boolean keepMaterials)
	{
		return sellLootTo(player, keepMaterials, null);
	}
	
	private static int sellLootTo(Player player, boolean keepMaterials, org.l2jmobius.gameserver.entity.actor.instance.Merchant merchant)
	{
		if ((player != null) && PhantomLootRoutine.decisionsEnabled())
		{
			// Dot loot decisions: sell NPC loot, keep craft/quest/store items, discard worthless junk when overloaded.
			// With NPC trade on, the sale goes through the merchant next to the phantom.
			if (PhantomConfig.GEAR_NPC_TRADE_ENABLED && PhantomGearProgression.gearProgressionOn())
			{
				final org.l2jmobius.gameserver.entity.actor.instance.Merchant near = PhantomGearProgression.nearbyMerchant(player);
				if (near == null)
				{
					return 0;
				}
				merchant = near;
			}
			final org.l2jmobius.gameserver.entity.actor.instance.Merchant shop = merchant;
			return PhantomLootRoutine.sellDecided(player, keepMaterials, item ->
			{
				if (!item.isSellable())
				{
					return false;
				}
				if (item.isWeapon() && (gradeOf(item.getTemplate().getCrystalType()) == 0) && (PhantomGearProgression.weaponGrade(player) > 0) && !PhantomNpcShops.soldByAnyNpc(PhantomBuffEngine.expectedShot(player)))
				{
					return false;
				}
				if (shop != null)
				{
					return PhantomNpcShops.sell(player, shop, item, item.getCount());
				}
				final long gain = ((long) item.getReferencePrice() * item.getCount() * PhantomConfig.SELL_LOOT_PERCENT) / 200;
				if (player.getInventory().destroyItem(ItemProcessType.SELL, item, player, null) == null)
				{
					return false;
				}
				if (gain > 0)
				{
					final int g = (int) Math.min(gain, 50_000_000);
					player.getInventory().addItem(ItemProcessType.SELL, ADENA, g, player, null);
					PhantomEconomy.ADENA_EARNED_NPC.addAndGet(g);
				}
				return true;
			});
		}
		final Set<Integer> keep = new HashSet<>();
		for (int[] list : new int[][]
		{
			SOULSHOTS,
			BLESSED_SPIRITSHOTS,
			ARROWS,
			HP_POTIONS
		})
		{
			for (int id : list)
			{
				keep.add(id);
			}
		}
		keep.add(SOE);
		keep.add(ADENA);
		if (PhantomConfig.ENDGAME_KB_ENABLED && PhantomConfig.ENDGAME_KB_SEVEN_SIGNS_ENABLED && PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED)
		{
			final PhantomEndgameKb kb = PhantomEndgameKb.getInstance();
			kb.ensureLoaded();
			for (int id : new int[] { 6360, 6361, 6362, 5575 })
			{
				if (kb.isSevenSignsCurrency(id))
				{
					keep.add(id);
				}
			}
		}
		final PhantomLifeGoals.Goal goal = PhantomConfig.LIFE_GOALS_ENABLED ? PhantomLifeGoals.getInstance().get(player.getObjectId()) : null;
		if ((goal != null) && (goal.status() != PhantomLifeGoals.Status.EXPIRED) && (goal.classId() == player.getPlayerClass().getId()))
		{
			keep.add(goal.itemId());
		}
		long gain = 0;
		int sold = 0;
		for (Item item : new ArrayList<>(player.getInventory().getItems()))
		{
			if (item.isEquipped() || keep.contains(item.getId()) || item.isQuestItem() || org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.protect(player, item) || PhantomCrafting.keepMaterial(player, item.getId()) || (keepMaterials && (PhantomEconomy.category(item.getId()) != PhantomEconomy.Category.OTHER)))
			{
				continue; // store stock: materials and gear
			}
			if (merchant != null)
			{
				if (PhantomNpcShops.sell(player, merchant, item, item.getCount()))
				{
					sold++;
				}
				continue;
			}
			gain += ((long) item.getReferencePrice() * item.getCount() * PhantomConfig.SELL_LOOT_PERCENT) / 200;
			player.getInventory().destroyItem(ItemProcessType.SELL, item, player, null);
			sold++;
		}
		if (gain > 0)
		{
			final int g = (int) Math.min(gain, 50_000_000);
			player.getInventory().addItem(ItemProcessType.SELL, ADENA, g, player, null);
			PhantomEconomy.ADENA_EARNED_NPC.addAndGet(g);
		}
		return sold;
	}
	
	static boolean keepEndgameCurrency(int id)
	{
		if (!PhantomConfig.ENDGAME_KB_ENABLED || !PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED
			|| ((id != 6360) && (id != 6361) && (id != 6362) && (id != 5575)))
		{
			return false;
		}
		PhantomEndgameKb.getInstance().ensureLoaded();
		return PhantomEndgameKb.getInstance().isSevenSignsCurrency(id);
	}

	static void equipOwnedGoalWeapon(Player player, PhantomLifeGoals.Goal goal)
	{
		if ((goal == null) || (goal.status() == PhantomLifeGoals.Status.EXPIRED)
			|| (goal.classId() != player.getPlayerClass().getId()) || org.l2jmobius.gameserver.custom.stage.ServerStage.isItemLocked(goal.itemId()))
		{
			return;
		}
		final Item item = player.getInventory().getItemByItemId(goal.itemId());
		if ((item != null) && !item.isEquipped() && (item.getTemplate() instanceof Weapon)
			&& (gradeOf(item.getTemplate().getCrystalType()) >= gradeIndex(player)))
		{
			player.getInventory().equipItem(item);
			player.broadcastUserInfo();
		}
	}

	public static int weaponGrade(Object itemOrTemplate)
	{
		final org.l2jmobius.gameserver.entity.item.ItemTemplate t = (itemOrTemplate instanceof Item it) ? it.getTemplate() : (org.l2jmobius.gameserver.entity.item.ItemTemplate) itemOrTemplate;
		return gradeOf(t.getCrystalType());
	}

	/** After changing weapons, use the shots and arrows already owned for the new weapon. */
	public static void refreshWeaponAmmo(Player player)
	{
		final int grade = gradeIndex(player);
		if (PhantomConfig.USE_SHOTS)
		{
			player.getAutoSoulShot().clear();
			final Item shot = player.getInventory().getItemByItemId(preferredShotFor(player, grade));
			if (shot != null)
			{
				player.addAutoSoulShot(shot.getId());
				player.rechargeShots(true, true);
			}
		}
		final Weapon weapon = player.getActiveWeaponItem();
		if ((weapon != null) && (weapon.getItemType() == WeaponType.BOW))
		{
			final Item arrows = player.getInventory().getItemByItemId(ARROWS[grade]);
			if ((arrows != null) && !arrows.isEquipped())
			{
				player.getInventory().equipItem(arrows);
			}
		}
	}

	/** Drink a healing potion if one is ready. */
	public static boolean usePotion(Player player)
	{
		for (int i = HP_POTIONS.length - 1; i >= 0; i--)
		{
			final Item item = player.getInventory().getItemByItemId(HP_POTIONS[i]);
			if (item == null)
			{
				continue;
			}
			final int reuse = item.getReuseDelay();
			if ((reuse > 0) && (player.getItemRemainingReuseTime(item.getObjectId()) > 0))
			{
				return false;
			}
			final IItemHandler handler = ItemHandler.getInstance().getHandler(item.getEtcItem());
			if ((handler != null) && handler.onItemUse(player, item, false))
			{
				if (reuse > 0)
				{
					player.addTimeStampItem(item, reuse);
				}
				return true;
			}
		}
		return false;
	}
	
	private static boolean usable(Player player, Skill skill)
	{
		return skill.isActive() && !skill.isToggle() && !player.isSkillDisabled(skill) && (skill.getMpConsume() < player.getCurrentMp()) && (skill.getItemConsumeId() == 0) && (skill.getHpConsume() < (player.getCurrentHp() * 0.5));
	}
	
	/** @return a single-target damage skill ready to use, or null. */
	public static Skill attackSkill(Player player)
	{
		final List<Skill> list = new ArrayList<>();
		for (Skill s : player.getAllSkills())
		{
			if (usable(player, s) && s.isDamage() && (s.getTargetType() == TargetType.ONE) && !s.isSuicideAttack() && (s.getReuseDelay() <= 60_000))
			{
				list.add(s);
			}
		}
		return list.isEmpty() ? null : list.get(Rnd.get(list.size()));
	}
	
	static Skill siegeControlSkill(Player player, Creature target)
	{
		final double distance = player.calculateDistance3D(target);
		for (Skill skill : player.getAllSkills())
		{
			if ((skill.getTargetType() == TargetType.ONE) && ((skill.getCastRange() + 100) >= distance) && (skill.hasEffectType(EffectType.STUN) || skill.hasEffectType(EffectType.ROOT)) && usable(player, skill) && !target.isAffectedBySkill(skill.getId()))
			{
				return skill;
			}
		}
		return null;
	}

	/** @return a self buff that is not active, or null. */
	public static Skill missingSelfBuff(Player player)
	{
		for (Skill s : player.getAllSkills())
		{
			if (usable(player, s) && (s.getTargetType() == TargetType.SELF) && s.isContinuous() && !s.isDebuff() && !s.isDamage() && (s.getReuseDelay() <= 60_000) && (s.getAbnormalTime() >= 60) && !player.isAffectedBySkill(s.getId()))
			{
				return s;
			}
		}
		return null;
	}
	
	/**
	 * @param player the phantom
	 * @param mate a party member (or the phantom itself)
	 * @return a buff of the phantom (party buff, chant, or a buff cast on one ally) that the mate does not have, or null
	 */
	public static Skill missingBuffFor(Player player, Player mate)
	{
		return missingBuffFor(player, mate, true);
	}

	static Skill missingSiegeBuffFor(Player player, Player mate)
	{
		return missingBuffFor(player, mate, (player.getParty() != null) && (player.getParty() == mate.getParty()));
	}

	private static Skill missingBuffFor(Player player, Player mate, boolean includePartyBuffs)
	{
		for (Skill s : player.getAllSkills())
		{
			final TargetType tt = s.getTargetType();
			final boolean targetsClan = (tt == TargetType.PARTY_CLAN) || (tt == TargetType.CLAN);
			final boolean targetsParty = includePartyBuffs && ((tt == TargetType.PARTY) || (tt == TargetType.PARTY_MEMBER) || ((tt == TargetType.PARTY_NOTME) && (mate != player)));
			final boolean targetsAlly = (tt == TargetType.ONE) && (mate != player);
			if ((targetsClan || targetsParty || targetsAlly) && usable(player, s) && s.isContinuous() && !s.isDebuff() && !s.isDamage() && !s.hasEffectType(EffectType.HEAL) && (s.getReuseDelay() <= 60_000) && (s.getAbnormalTime() >= 60) && !mate.isAffectedBySkill(s.getId()))
			{
				return s;
			}
		}
		return null;
	}

	static Skill raidAggression(Player tank)
	{
		final Skill skill = tank.getKnownSkill(AGGRESSION_SKILL_ID);
		return (skill != null) && usable(tank, skill) ? skill : null;
	}

	/** A direct heal already learned by the phantom, with the ally in cast range. */
	static Skill raidHeal(Player healer, Player ally)
	{
		final double distance = healer.calculateDistance2D(ally);
		for (int skillId : RAID_HEALS)
		{
			final Skill skill = healer.getKnownSkill(skillId);
			if ((skill != null) && (distance <= skill.getCastRange()) && usable(healer, skill))
			{
				return skill;
			}
		}
		return null;
	}
	
	/** @return a heal skill usable on oneself, or null. */
	public static Skill healSkill(Player player)
	{
		for (Skill s : player.getAllSkills())
		{
			if (usable(player, s) && s.hasEffectType(EffectType.HEAL) && ((s.getTargetType() == TargetType.SELF) || (s.getTargetType() == TargetType.ONE)))
			{
				return s;
			}
		}
		return null;
	}
}
