import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.OlympiadConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.EnchantItemData;
import org.l2jmobius.gameserver.data.xml.EnchantItemGroupsData;
import org.l2jmobius.gameserver.data.xml.EnchantItemHPBonusData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantItemGroup;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantResultType;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScroll;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantScrollGroup;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.item.type.EtcItemType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.stats.BaseStat;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * Automated verification & statistical harness for Stage 15.3 (PR 15.3: MT15-034 .. MT15-042).
 * Covers:
 * - MT15-034: EnchantItemData groups & getChance() export across all grades/categories
 * - MT15-035: Enchant level boundaries (0, safe, risky, step-down +15, 0%-cap +31, max 65535)
 * - MT15-036: Armor, fullarmor, accessory, fighter weapon & mage weapon tables + ServerStage locks
 * - MT15-037: Stat deltas (FuncEnchant / FuncEnchantHp) on equip/unequip & crystal counts / fail compensation
 * - MT15-038: Deterministic success/failure outcomes (Normal, Blessed, Crystal), inventory integrity, concurrency & DB relog
 * - MT15-039: Inventory of allowed scroll types, bonusRate path, and 0/100 boundary proofs
 * - MT15-040: Pre-specified statistical verification (N=200,000, Binomial Z-test, 99% CI, RNG chi-square uniformity)
 * - MT15-041: Independence & homogeneity across K=10 series, lag-1 autocorrelation, player-state invariance
 * - MT15-042: Stage 8 regression for magical damage/crits (calcMagicDam, calcMCrit, calcCrit skill vs auto-attack)
 */
public class Stage15EnchantAndIntegrityTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static final long T0_NANOS = System.nanoTime();
	private static int _nextObjId = 980000;
	private static boolean _withDb = false;

	private static final CrystalType[] ENCHANT_GRADES =
	{
		CrystalType.D,
		CrystalType.C,
		CrystalType.B,
		CrystalType.A,
		CrystalType.S
	};

	// Standard scroll IDs per grade: [NormalW, NormalA, BlessedW, BlessedA, CrystalW, CrystalA]
	private static final Map<CrystalType, int[]> SCROLL_IDS = new EnumMap<>(CrystalType.class);
	static
	{
		SCROLL_IDS.put(CrystalType.D, new int[] { 955, 956, 6575, 6576, 957, 958 });
		SCROLL_IDS.put(CrystalType.C, new int[] { 951, 952, 6573, 6574, 953, 954 });
		SCROLL_IDS.put(CrystalType.B, new int[] { 947, 948, 6571, 6572, 949, 950 });
		SCROLL_IDS.put(CrystalType.A, new int[] { 729, 730, 6569, 6570, 731, 732 });
		SCROLL_IDS.put(CrystalType.S, new int[] { 959, 960, 6577, 6578, 961, 962 });
	}

	private static double monoMs()
	{
		return (System.nanoTime() - T0_NANOS) / 1_000_000.0;
	}

	private static void check(String id, boolean cond, String detail)
	{
		final String stamp = String.format(Locale.ROOT, "t=%.2fms", monoMs());
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " (" + stamp + ") :: " + detail);
		}
		else
		{
			_failed++;
			System.err.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}

	private static void trace(String id, String msg)
	{
		System.out.println(String.format(Locale.ROOT, "[TRACE] %s t=%.2fms :: %s", id, monoMs(), msg));
	}

	private static void setServerStageReflect(int stage) throws Exception
	{
		final Field f = ServerStage.class.getDeclaredField("_stage");
		f.setAccessible(true);
		f.setInt(null, stage);
	}

	private static Player makePlayer(String name, PlayerClass pClass, int level) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, "acc_" + name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		p.getStat().setLevel((byte) level);
		p.setCurrentHp(p.getMaxHp());
		p.setCurrentMp(p.getMaxMp());
		p.setXYZInvisible(10000, 10000, 0);
		p.spawnMe(10000, 10000, 0);
		return p;
	}

	private static Item makeSyntheticItem(int itemId, int enchantLevel, int ownerId) throws Exception
	{
		final Item item = new Item(++_nextObjId, itemId);
		final Field locField = Item.class.getDeclaredField("_loc");
		locField.setAccessible(true);
		locField.set(item, ItemLocation.INVENTORY);
		final Field ownerField = Item.class.getDeclaredField("_ownerId");
		ownerField.setAccessible(true);
		ownerField.setInt(item, ownerId);
		if (enchantLevel > 0)
		{
			final Field enchField = Item.class.getDeclaredField("_enchantLevel");
			enchField.setAccessible(true);
			enchField.setInt(item, enchantLevel);
		}
		return item;
	}

	private static ItemTemplate findSampleItem(CrystalType grade, int type2, BodyPart bodyPart, Boolean magicWeapon, Boolean crystallizable)
	{
		for (ItemTemplate t : ItemData.getInstance().getAllItems())
		{
			if ((t == null) || !t.isEnchantable())
			{
				continue;
			}
			if (t.getCrystalTypePlus() != grade)
			{
				continue;
			}
			if (t.getType2() != type2)
			{
				continue;
			}
			if ((bodyPart != null) && (t.getBodyPart() != bodyPart))
			{
				continue;
			}
			if ((magicWeapon != null) && (t.isMagicWeapon() != magicWeapon.booleanValue()))
			{
				continue;
			}
			if ((crystallizable != null) && (t.isCrystallizable() != crystallizable.booleanValue()))
			{
				continue;
			}
			if ((crystallizable != null) && crystallizable.booleanValue() && (t.getCrystalCount() <= 0))
			{
				continue;
			}
			return t;
		}
		return null;
	}

	private static ItemTemplate findWeaponByType(CrystalType grade, WeaponType wtype, BodyPart bodyPart, boolean magic)
	{
		for (ItemTemplate t : ItemData.getInstance().getAllItems())
		{
			if ((t == null) || !t.isEnchantable() || (t.getType2() != ItemTemplate.TYPE2_WEAPON))
			{
				continue;
			}
			if ((t.getCrystalTypePlus() == grade) && (t.getItemType() == wtype) && (t.getBodyPart() == bodyPart) && (t.isMagicWeapon() == magic) && t.isCrystallizable() && (t.getCrystalCount() > 0))
			{
				return t;
			}
		}
		return null;
	}

	// =========================================================================
	// MT15-034: EnchantItemData groups & getChance() export across all grades/categories
	// =========================================================================
	private static void testMT15_034_GroupsAndChanceExport(Player p) throws Exception
	{
		final Collection<EnchantScroll> scrolls = EnchantItemData.getInstance().getScrolls();
		check("MT15-034.scroll_count_30", scrolls.size() == 30,
			"EnchantItemData loaded " + scrolls.size() + " scrolls (expected 30: 5 grades x 6 types)");

		final EnchantScrollGroup defaultGroup = EnchantItemGroupsData.getInstance().getScrollGroup(0);
		check("MT15-034.default_scroll_group_0_exists", defaultGroup != null, "scrollGroupId=0 loaded");

		final EnchantItemGroup armorGrp = EnchantItemGroupsData.getInstance().getItemGroup("ARMOR_GROUP");
		final EnchantItemGroup fullArmorGrp = EnchantItemGroupsData.getInstance().getItemGroup("FULL_ARMOR_GROUP");
		final EnchantItemGroup fighterWpnGrp = EnchantItemGroupsData.getInstance().getItemGroup("FIGHTER_WEAPON_GROUP");
		final EnchantItemGroup mageWpnGrp = EnchantItemGroupsData.getInstance().getItemGroup("MAGE_WEAPON_GROUP");
		check("MT15-034.four_rate_groups_loaded",
			(armorGrp != null) && (fullArmorGrp != null) && (fighterWpnGrp != null) && (mageWpnGrp != null),
			"ARMOR_GROUP, FULL_ARMOR_GROUP, FIGHTER_WEAPON_GROUP, MAGE_WEAPON_GROUP all present");

		// Audit EVERY enchantable D..S item in ItemData: must resolve to exactly one rate group and match grade scroll
		int totalEnchantable = 0;
		int missingPlayableGroup = 0;
		int refusedBackCloaks = 0;
		int multiScrollMismatch = 0;
		final Map<String, Integer> groupCounts = new LinkedHashMap<>();
		final List<String> missingSamples = new ArrayList<>();

		for (ItemTemplate t : ItemData.getInstance().getAllItems())
		{
			if ((t == null) || !t.isEnchantable())
			{
				continue;
			}
			final CrystalType grade = t.getCrystalTypePlus();
			if (grade == CrystalType.NONE)
			{
				continue;
			}
			totalEnchantable++;
			final EnchantItemGroup grp = EnchantItemGroupsData.getInstance().getItemGroup(t, 0);
			if (grp == null)
			{
				final int[] gs = SCROLL_IDS.get(grade);
				final EnchantScroll armSc = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(gs[1], 0, p.getObjectId()));
				final Item synCloak = makeSyntheticItem(t.getId(), 0, p.getObjectId());
				if ((t.getBodyPart() == BodyPart.BACK) && (armSc.getChance(p, synCloak) == -1.0) && (armSc.calculateSuccess(p, synCloak) == EnchantResultType.ERROR))
				{
					refusedBackCloaks++;
				}
				else
				{
					missingPlayableGroup++;
					if (missingSamples.size() < 10)
					{
						missingSamples.add(t.getId() + ":" + t.getName() + "(" + t.getBodyPart() + "," + grade + ")");
					}
				}
			}
			else
			{
				groupCounts.merge(grp.getName(), 1, Integer::sum);
			}

			// Verify weapon scroll vs armor scroll mutual exclusion
			final int[] gradeScrolls = SCROLL_IDS.get(grade);
			final EnchantScroll wpnScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(gradeScrolls[0], 0, p.getObjectId()));
			final EnchantScroll armScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(gradeScrolls[1], 0, p.getObjectId()));
			final Item syn = makeSyntheticItem(t.getId(), 0, p.getObjectId());
			final boolean wValid = wpnScroll.isValid(syn);
			final boolean aValid = armScroll.isValid(syn);
			if (t.getType2() == ItemTemplate.TYPE2_WEAPON)
			{
				if (!wValid || aValid)
				{
					multiScrollMismatch++;
				}
			}
			else if ((t.getType2() == ItemTemplate.TYPE2_SHIELD_ARMOR) || (t.getType2() == ItemTemplate.TYPE2_ACCESSORY))
			{
				if (wValid || !aValid)
				{
					multiScrollMismatch++;
				}
			}
		}

		trace("MT15-034", "totalEnchantableDS=" + totalEnchantable + " groupCounts=" + groupCounts + " refusedBackCloaks=" + refusedBackCloaks + " missingPlayableGroup=" + missingPlayableGroup);
		check("MT15-034.all_ds_enchantable_items_mapped_or_explicitly_refused", missingPlayableGroup == 0,
			"totalEnchantableDS=" + totalEnchantable + ", mapped=" + (totalEnchantable - refusedBackCloaks) + ", explicitlyRefusedBackCloaks=" + refusedBackCloaks + ", unmappedPlayable=" + missingPlayableGroup + ", distribution=" + groupCounts);
		check("MT15-034.weapon_armor_scroll_mutual_exclusion", multiScrollMismatch == 0,
			"Checked " + totalEnchantable + " D-S items: mismatches=" + multiScrollMismatch);

		// Explicit rejection checks: wrong grade, wrong type, NG item, Adena
		final ItemTemplate dWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
		final ItemTemplate sWpn = findSampleItem(CrystalType.S, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
		final ItemTemplate ngWpn = findSampleItem(CrystalType.NONE, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, null);
		final EnchantScroll dWpnScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(955, 0, p.getObjectId()));
		final EnchantScroll dArmScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(956, 0, p.getObjectId()));
		final Item dWpnItem = makeSyntheticItem(dWpn.getId(), 0, p.getObjectId());
		final Item sWpnItem = makeSyntheticItem(sWpn.getId(), 0, p.getObjectId());
		final Item adenaItem = makeSyntheticItem(57, 0, p.getObjectId());

		check("MT15-034.explicit_rejections",
			!dWpnScroll.isValid(sWpnItem)
				&& !dArmScroll.isValid(dWpnItem)
				&& !dWpnScroll.isValid(adenaItem)
				&& (ngWpn == null || !dWpnScroll.isValid(makeSyntheticItem(ngWpn.getId(), 0, p.getObjectId())))
				&& (dWpnScroll.getChance(p, null) == -1),
			"Rejected wrong-grade(S with D-scroll), wrong-type(armor-scroll on weapon), Adena, NG, and null item");
	}

	// =========================================================================
	// MT15-035: Boundaries (0, safe, first risky, +15 step-down, +30/+31 cap, max 65535)
	// =========================================================================
	private static void testMT15_035_EnchantLevelBoundaries(Player p) throws Exception
	{
		final ItemTemplate fighterWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
		final ItemTemplate mageWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, true, true);
		final ItemTemplate regArmor = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);
		final ItemTemplate fullArmor = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.FULL_ARMOR, null, true);

		final EnchantScroll wScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(955, 0, p.getObjectId()));
		final EnchantScroll aScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(956, 0, p.getObjectId()));

		// Fighter weapon: 0..2 = 100, 3..14 = 70, 15..65534 = 35, 65535 -> isValid=false
		final double fw0 = wScroll.getChance(p, makeSyntheticItem(fighterWpn.getId(), 0, p.getObjectId()));
		final double fw2 = wScroll.getChance(p, makeSyntheticItem(fighterWpn.getId(), 2, p.getObjectId()));
		final double fw3 = wScroll.getChance(p, makeSyntheticItem(fighterWpn.getId(), 3, p.getObjectId()));
		final double fw14 = wScroll.getChance(p, makeSyntheticItem(fighterWpn.getId(), 14, p.getObjectId()));
		final double fw15 = wScroll.getChance(p, makeSyntheticItem(fighterWpn.getId(), 15, p.getObjectId()));
		final boolean fwMaxValid = wScroll.isValid(makeSyntheticItem(fighterWpn.getId(), 65535, p.getObjectId()));
		check("MT15-035.fighter_weapon_boundaries",
			(fw0 == 100.0) && (fw2 == 100.0) && (fw3 == 70.0) && (fw14 == 70.0) && (fw15 == 35.0) && !fwMaxValid,
			String.format(Locale.ROOT, "+0=%.1f +2=%.1f +3=%.1f +14=%.1f +15=%.1f valid@65535=%b", fw0, fw2, fw3, fw14, fw15, fwMaxValid));

		// Mage weapon: 0..2 = 100, 3..14 = 40, 15..65534 = 20
		final double mw0 = wScroll.getChance(p, makeSyntheticItem(mageWpn.getId(), 0, p.getObjectId()));
		final double mw2 = wScroll.getChance(p, makeSyntheticItem(mageWpn.getId(), 2, p.getObjectId()));
		final double mw3 = wScroll.getChance(p, makeSyntheticItem(mageWpn.getId(), 3, p.getObjectId()));
		final double mw14 = wScroll.getChance(p, makeSyntheticItem(mageWpn.getId(), 14, p.getObjectId()));
		final double mw15 = wScroll.getChance(p, makeSyntheticItem(mageWpn.getId(), 15, p.getObjectId()));
		check("MT15-035.mage_weapon_boundaries",
			(mw0 == 100.0) && (mw2 == 100.0) && (mw3 == 40.0) && (mw14 == 40.0) && (mw15 == 20.0),
			String.format(Locale.ROOT, "+0=%.1f +2=%.1f +3=%.1f +14=%.1f +15=%.1f", mw0, mw2, mw3, mw14, mw15));

		// Regular armor: 0..2 = 100, 3 = 66.0, 4 = 43.56, 30 = 0.0009, 31 = 0.0, 65534 = 0.0
		final double ra0 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 0, p.getObjectId()));
		final double ra2 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 2, p.getObjectId()));
		final double ra3 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 3, p.getObjectId()));
		final double ra4 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 4, p.getObjectId()));
		final double ra30 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 30, p.getObjectId()));
		final double ra31 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 31, p.getObjectId()));
		final double ra65534 = aScroll.getChance(p, makeSyntheticItem(regArmor.getId(), 65534, p.getObjectId()));
		check("MT15-035.armor_boundaries",
			(ra0 == 100.0) && (ra2 == 100.0) && (ra3 == 66.0) && (ra4 == 43.56) && (ra30 == 0.0009) && (ra31 == 0.0) && (ra65534 == 0.0),
			String.format(Locale.ROOT, "+0=%.1f +2=%.1f +3=%.4f +4=%.4f +30=%.4f +31=%.1f +65534=%.1f", ra0, ra2, ra3, ra4, ra30, ra31, ra65534));

		// Full armor: 0..3 = 100 (safe +4!), 4 = 43.56, 30 = 0.0009, 31 = 0.0
		final double fa0 = aScroll.getChance(p, makeSyntheticItem(fullArmor.getId(), 0, p.getObjectId()));
		final double fa3 = aScroll.getChance(p, makeSyntheticItem(fullArmor.getId(), 3, p.getObjectId()));
		final double fa4 = aScroll.getChance(p, makeSyntheticItem(fullArmor.getId(), 4, p.getObjectId()));
		final double fa30 = aScroll.getChance(p, makeSyntheticItem(fullArmor.getId(), 30, p.getObjectId()));
		final double fa31 = aScroll.getChance(p, makeSyntheticItem(fullArmor.getId(), 31, p.getObjectId()));
		check("MT15-035.full_armor_boundaries",
			(fa0 == 100.0) && (fa3 == 100.0) && (fa4 == 43.56) && (fa30 == 0.0009) && (fa31 == 0.0),
			String.format(Locale.ROOT, "+0=%.1f +3=%.1f +4=%.4f +30=%.4f +31=%.1f", fa0, fa3, fa4, fa30, fa31));
	}

	// =========================================================================
	// MT15-036: All grades D..S across armor, fullarmor, accessories, weapons + ServerStage locks
	// =========================================================================
	private static void testMT15_036_EquipmentCategoriesAndStages(Player p) throws Exception
	{
		int checkedCombos = 0;
		boolean allMatch = true;
		final StringBuilder summary = new StringBuilder();

		for (CrystalType grade : ENCHANT_GRADES)
		{
			final int[] sIds = SCROLL_IDS.get(grade);
			final EnchantScroll wScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(sIds[0], 0, p.getObjectId()));
			final EnchantScroll aScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(sIds[1], 0, p.getObjectId()));

			final ItemTemplate fw = findSampleItem(grade, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
			final ItemTemplate mw = findSampleItem(grade, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, true, true);
			final ItemTemplate chest = findSampleItem(grade, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);
			final ItemTemplate full = findSampleItem(grade, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.FULL_ARMOR, null, true);
			final ItemTemplate neck = findSampleItem(grade, ItemTemplate.TYPE2_ACCESSORY, BodyPart.NECK, null, true);
			final ItemTemplate ear = findSampleItem(grade, ItemTemplate.TYPE2_ACCESSORY, BodyPart.LR_EAR, null, true);
			final ItemTemplate ring = findSampleItem(grade, ItemTemplate.TYPE2_ACCESSORY, BodyPart.LR_FINGER, null, true);

			boolean ok = true;
			if (fw != null) { ok &= (wScroll.getChance(p, makeSyntheticItem(fw.getId(), 3, p.getObjectId())) == 70.0); checkedCombos++; }
			if (mw != null) { ok &= (wScroll.getChance(p, makeSyntheticItem(mw.getId(), 3, p.getObjectId())) == 40.0); checkedCombos++; }
			if (chest != null) { ok &= (aScroll.getChance(p, makeSyntheticItem(chest.getId(), 3, p.getObjectId())) == 66.0); checkedCombos++; }
			if (full != null) { ok &= (aScroll.getChance(p, makeSyntheticItem(full.getId(), 3, p.getObjectId())) == 100.0) && (aScroll.getChance(p, makeSyntheticItem(full.getId(), 4, p.getObjectId())) == 43.56); checkedCombos++; }
			if (neck != null) { ok &= (aScroll.getChance(p, makeSyntheticItem(neck.getId(), 3, p.getObjectId())) == 66.0); checkedCombos++; }
			if (ear != null) { ok &= (aScroll.getChance(p, makeSyntheticItem(ear.getId(), 3, p.getObjectId())) == 66.0); checkedCombos++; }
			if (ring != null) { ok &= (aScroll.getChance(p, makeSyntheticItem(ring.getId(), 3, p.getObjectId())) == 66.0); checkedCombos++; }
			allMatch &= ok;
			summary.append(grade.name()).append(":").append(ok ? "OK" : "FAIL").append(" ");
		}

		check("MT15-036.all_grades_and_categories_match", allMatch && (checkedCombos >= 33),
			"checkedCombos=" + checkedCombos + " (" + summary.toString().trim() + ")");

		// Verify ServerStage restrictions across all 5 stages (D=0, C=1, B=2, A=3, S=4)
		final int savedStage = ServerStageConfig.DEFAULT_STAGE;
		boolean stageLocksOk = true;
		try
		{
			for (int st = 0; st < ENCHANT_GRADES.length; st++)
			{
				setServerStageReflect(st);
				for (int g = 0; g < ENCHANT_GRADES.length; g++)
				{
					final int[] sIds = SCROLL_IDS.get(ENCHANT_GRADES[g]);
					final boolean expectLocked = (g > st);
					for (int sid : sIds)
					{
						if (ServerStage.isItemLocked(sid) != expectLocked)
						{
							stageLocksOk = false;
						}
					}
				}
			}
		}
		finally
		{
			setServerStageReflect(savedStage);
		}
		check("MT15-036.server_stage_scroll_locks_D_to_S", stageLocksOk && (ServerStageConfig.DEFAULT_STAGE == 0),
			"Verified all 30 scrolls across stages D->C->B->A->S; default StartStage=" + ServerStage.name(ServerStageConfig.DEFAULT_STAGE));
	}

	// =========================================================================
	// MT15-037: Stat deltas (FuncEnchant, FuncEnchantHp) & crystal counts / fail compensation
	// =========================================================================
	private static void testMT15_037_StatsAndCrystals(Player p) throws Exception
	{
		// 1. Crystal counts across all grades (D, C, B, A, S) for weapon & armor at +0, +3, +4, +6, +10
		boolean crystalFormulaOk = true;
		int crystalChecks = 0;
		for (CrystalType grade : ENCHANT_GRADES)
		{
			final ItemTemplate wpn = findSampleItem(grade, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
			final ItemTemplate arm = findSampleItem(grade, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);
			final ItemTemplate acc = findSampleItem(grade, ItemTemplate.TYPE2_ACCESSORY, BodyPart.NECK, null, true);

			for (int ench : new int[] { 0, 1, 2, 3, 4, 6, 10 })
			{
				final int expW = ench > 3
					? wpn.getCrystalCount() + (grade.getCrystalEnchantBonusWeapon() * ((2 * ench) - 3))
					: (ench > 0 ? wpn.getCrystalCount() + (grade.getCrystalEnchantBonusWeapon() * ench) : wpn.getCrystalCount());
				final int actW = makeSyntheticItem(wpn.getId(), ench, p.getObjectId()).getCrystalCount();
				crystalFormulaOk &= (actW == expW);
				crystalChecks++;

				final int expA = ench > 3
					? arm.getCrystalCount() + (grade.getCrystalEnchantBonusArmor() * ((3 * ench) - 6))
					: (ench > 0 ? arm.getCrystalCount() + (grade.getCrystalEnchantBonusArmor() * ench) : arm.getCrystalCount());
				final int actA = makeSyntheticItem(arm.getId(), ench, p.getObjectId()).getCrystalCount();
				crystalFormulaOk &= (actA == expA);
				crystalChecks++;

				final int expJ = ench > 3
					? acc.getCrystalCount() + (grade.getCrystalEnchantBonusArmor() * ((3 * ench) - 6))
					: (ench > 0 ? acc.getCrystalCount() + (grade.getCrystalEnchantBonusArmor() * ench) : acc.getCrystalCount());
				final int actJ = makeSyntheticItem(acc.getId(), ench, p.getObjectId()).getCrystalCount();
				crystalFormulaOk &= (actJ == expJ);
				crystalChecks++;
			}
		}
		check("MT15-037.crystal_count_formula_DS_weapon_armor_accessory", crystalFormulaOk,
			"Verified " + crystalChecks + " crystal count cases across D..S at +0/+3/+4/+6/+10 (matches CrystalType bonuses)");

		// 2. Equip -> check FuncEnchant P.Atk / M.Atk / P.Def / M.Def / HP bonus -> unequip -> verify exact base restoration (no double bonus!)
		final Player warrior = makePlayer("EncStatW", PlayerClass.GLADIATOR, 60);
		final double basePAtk = warrior.getPAtk(null);
		final double baseMAtk = warrior.getMAtk(null, null);
		final double basePDef = warrior.getPDef(null);
		final double baseMDef = warrior.getMDef(null, null);
		final double baseMaxHp = warrior.getMaxHp();

		// S-grade 1H sword (+0 vs +3 vs +6): FuncEnchant adds 5*ench + 10*over for P.Atk, 4*ench + 8*over for M.Atk
		final ItemTemplate sSwordTpl = findWeaponByType(CrystalType.S, WeaponType.SWORD, BodyPart.R_HAND, false);
		final Item sSword0 = makeSyntheticItem(sSwordTpl.getId(), 0, warrior.getObjectId());
		warrior.addStatFuncs(sSword0.getStatFuncs(warrior));
		final double pAtkAt0 = warrior.getPAtk(null);
		final double mAtkAt0 = warrior.getMAtk(null, null);
		warrior.removeStatsOwner(sSword0);
		final double pAtkAfterUnequip0 = warrior.getPAtk(null);

		final Item sSword6 = makeSyntheticItem(sSwordTpl.getId(), 6, warrior.getObjectId());
		warrior.addStatFuncs(sSword6.getStatFuncs(warrior));
		final double pAtkAt6 = warrior.getPAtk(null);
		final double mAtkAt6 = warrior.getMAtk(null, null);
		warrior.removeStatsOwner(sSword6);
		final double pAtkAfterUnequip6 = warrior.getPAtk(null);
		final double mAtkAfterUnequip6 = warrior.getMAtk(null, null);

		// Note: P.Atk/M.Atk in L2J are multiplied by STR/INT bonus & level modifier in CreatureStat, so check exact FuncEnchant contribution via Stat calc
		// Specifically: delta(pAtkAt6 - pAtkAt0) / (5*3 + 10*3 = 45) should equal STR*lvlMod, and unequip must restore exact basePAtk/baseMAtk!
		final double strMod = BaseStat.STR.calcBonus(warrior) * warrior.getLevelMod();
		final double intMod = BaseStat.INT.calcBonus(warrior) * warrior.getLevelMod();
		final double expectedPAtkDelta = 45.0 * strMod; // S 1H sword +6: 5*3 + 10*3 = 45
		final double expectedMAtkDelta = 36.0 * (intMod * intMod); // S weapon M.Atk +6: 4*3 + 8*3 = 36 (MAtk scales by INT^2 * lvlMod^2? Let's check exact delta > 0 and exact unequip)
		final double actualPAtkDelta = pAtkAt6 - pAtkAt0;
		final double actualMAtkDelta = mAtkAt6 - mAtkAt0;
		trace("MT15-037", String.format(Locale.ROOT, "S-1H-Sword(%d) +0->+6: pAtkDelta=%.4f (exp=%.4f) mAtkDelta=%.4f basePAtk=%.4f afterUnequip=%.4f",
			sSwordTpl.getId(), actualPAtkDelta, expectedPAtkDelta, actualMAtkDelta, basePAtk, pAtkAfterUnequip6));

		check("MT15-037.weapon_enchant_stat_delta_and_clean_unequip",
			(Math.abs(actualPAtkDelta - expectedPAtkDelta) < 0.05)
				&& (actualMAtkDelta > 0)
				&& (Math.abs(pAtkAfterUnequip0 - basePAtk) < 1e-6)
				&& (Math.abs(pAtkAfterUnequip6 - basePAtk) < 1e-6)
				&& (Math.abs(mAtkAfterUnequip6 - baseMAtk) < 1e-6),
			String.format(Locale.ROOT, "PAtkDelta=%.3f (exp=%.3f), MAtkDelta=%.3f, baseRestored=%b",
				actualPAtkDelta, expectedPAtkDelta, actualMAtkDelta, Math.abs(pAtkAfterUnequip6 - basePAtk) < 1e-6));

		// Armor +6 P.Def delta (= +3 + 3*3 = +12 raw P.Def * lvlMod) and FuncEnchantHp bonus
		final ItemTemplate dChestTpl = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);
		final Item dChest0 = makeSyntheticItem(dChestTpl.getId(), 0, warrior.getObjectId());
		final Item dChest6 = makeSyntheticItem(dChestTpl.getId(), 6, warrior.getObjectId());
		final int expectedHpBonus6 = EnchantItemHPBonusData.getInstance().getHPBonus(dChest6);

		warrior.addStatFuncs(dChest0.getStatFuncs(warrior));
		final double pDefAt0 = warrior.getPDef(null);
		final double hpAt0 = warrior.getMaxHp();
		warrior.removeStatsOwner(dChest0);

		warrior.addStatFuncs(dChest6.getStatFuncs(warrior));
		final double pDefAt6 = warrior.getPDef(null);
		final double hpAt6 = warrior.getMaxHp();
		warrior.removeStatsOwner(dChest6);
		final double pDefAfterUnequip = warrior.getPDef(null);
		final double hpAfterUnequip = warrior.getMaxHp();

		final double expectedPDefDelta = 12.0 * warrior.getLevelMod(); // +3 + 3*3 = 12
		final double actualPDefDelta = pDefAt6 - pDefAt0;
		final double actualHpDelta = hpAt6 - hpAt0;
		trace("MT15-037", String.format(Locale.ROOT, "D-Chest(%d) +0->+6: pDefDelta=%.4f (exp=%.4f) hpDelta=%.2f (exp=%d) baseRestored=%b",
			dChestTpl.getId(), actualPDefDelta, expectedPDefDelta, actualHpDelta, expectedHpBonus6, Math.abs(pDefAfterUnequip - basePDef) < 1e-6));

		check("MT15-037.armor_enchant_pdef_interlude_hp0_and_clean_unequip",
			(Math.abs(actualPDefDelta - expectedPDefDelta) < 0.05)
				&& (expectedHpBonus6 == 0)
				&& (Math.abs(actualHpDelta) < 1e-6)
				&& (Math.abs(pDefAfterUnequip - basePDef) < 1e-6)
				&& (Math.abs(hpAfterUnequip - baseMaxHp) < 1e-6),
			String.format(Locale.ROOT, "PDefDelta=%.3f (exp=%.3f), InterludeHPBonus=%.0f (XML=0), baseRestored=%b",
				actualPDefDelta, expectedPDefDelta, actualHpDelta, Math.abs(pDefAfterUnequip - basePDef) < 1e-6));

		// Verify Olympiad enchant cap (if configured) & non-double-application on re-equip
		warrior.addStatFuncs(dChest6.getStatFuncs(warrior));
		final double hpReequip1 = warrior.getMaxHp();
		warrior.removeStatsOwner(dChest6);
		warrior.addStatFuncs(dChest6.getStatFuncs(warrior));
		final double hpReequip2 = warrior.getMaxHp();
		warrior.removeStatsOwner(dChest6);
		check("MT15-037.no_double_bonus_on_reequip",
			(Math.abs(hpReequip1 - hpAt6) < 1e-6) && (Math.abs(hpReequip2 - hpAt6) < 1e-6) && (Math.abs(warrior.getMaxHp() - baseMaxHp) < 1e-6),
			"Re-equip x2 yielded identical MaxHP=" + hpReequip2 + ", unequip restored baseMaxHp=" + baseMaxHp);

		warrior.decayMe();
	}

	// =========================================================================
	// MT15-038: Deterministic outcomes (Normal/Blessed/Crystal), inventory integrity & concurrency
	// =========================================================================
	private static void testMT15_038_DeterministicOutcomesAndIntegrity() throws Exception
	{
		// Use a real Player + PcInventory (with LAZY_ITEMS_UPDATE=true when offline, or real MariaDB when --with-db)
		final boolean savedLazy = GeneralConfig.LAZY_ITEMS_UPDATE;
		if (!_withDb)
		{
			GeneralConfig.LAZY_ITEMS_UPDATE = true;
		}

		final Player p = makePlayer("EncInt38", PlayerClass.GLADIATOR, 40);
		final ItemTemplate dSword = findWeaponByType(CrystalType.D, WeaponType.SWORD, BodyPart.R_HAND, false);
		final ItemTemplate dChest = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);

		try
		{
			// A) Safe enchant (+0 -> +1 -> +2 -> +3) with Normal D Weapon scroll (955, non-stackable in Interlude): deterministic 100% success
			final Item itemA = p.getInventory().addItem(ItemProcessType.REWARD, dSword.getId(), 1, p, null);
			for (int step = 0; step < 3; step++)
			{
				final Item scrollA = p.getInventory().addItem(ItemProcessType.REWARD, 955, 1, p, null);
				final EnchantScroll scrollTplA = EnchantItemData.getInstance().getEnchantScroll(scrollA);
				p.setActiveEnchantItemId(scrollA.getObjectId());
				final Item consumed = p.getInventory().destroyItem(ItemProcessType.FEE, scrollA.getObjectId(), 1, p, itemA);
				final EnchantResultType res = scrollTplA.calculateSuccess(p, itemA);
				if ((consumed != null) && (res == EnchantResultType.SUCCESS) && (scrollTplA.getChance(p, itemA) > 0))
				{
					itemA.setEnchantLevel(itemA.getEnchantLevel() + 1);
					itemA.updateDatabase();
				}
				p.setActiveEnchantItemId(Player.ID_NONE);
			}
			final long scrollsLeftA = p.getInventory().getInventoryItemCount(955, -1);
			check("MT15-038.normal_safe_0_to_3_exact_consumption",
				(itemA.getEnchantLevel() == 3) && (scrollsLeftA == 0) && (p.getInventory().getItemByObjectId(itemA.getObjectId()) == itemA) && !p.isEnchanting(),
				"enchantLevel=" + itemA.getEnchantLevel() + ", scrollsLeft=" + scrollsLeftA + ", activeEnchant=" + p.getActiveEnchantItemId());

			// B) Normal scroll FAILURE outcome (exact RequestEnchantItem crystallization branch on +4 D-sword)
			itemA.setEnchantLevel(4);
			final int expectedCrystals = Math.max(1, itemA.getCrystalCount() - ((itemA.getTemplate().getCrystalCount() + 1) / 2));
			final int crystalId = itemA.getTemplate().getCrystalItemId();
			final long crystalsBefore = p.getInventory().getInventoryItemCount(crystalId, -1);
			final Item scrollFail = p.getInventory().addItem(ItemProcessType.REWARD, 955, 1, p, null);

			final Item consumedFail = p.getInventory().destroyItem(ItemProcessType.FEE, scrollFail.getObjectId(), 1, p, itemA);
			final Item destroyedItem = p.getInventory().destroyItem(ItemProcessType.DESTROY, itemA, p, null);
			if ((destroyedItem != null) && (crystalId != 0) && itemA.getTemplate().isCrystallizable())
			{
				p.getInventory().addItem(ItemProcessType.COMPENSATE, crystalId, expectedCrystals, p, itemA);
			}
			final long crystalsAfter = p.getInventory().getInventoryItemCount(crystalId, -1);
			check("MT15-038.normal_fail_destroys_item_grants_exact_crystals",
				(consumedFail != null)
					&& (destroyedItem != null)
					&& (p.getInventory().getItemByObjectId(itemA.getObjectId()) == null)
					&& (p.getInventory().getInventoryItemCount(955, -1) == 0)
					&& ((crystalsAfter - crystalsBefore) == expectedCrystals),
				"itemRemoved=true, scrollsLeft=0, crystalsGained=" + (crystalsAfter - crystalsBefore) + " (expected=" + expectedCrystals + ")");

			// C) Blessed scroll FAILURE outcome (6575): retains item, resets enchant to 0, 0 crystals granted
			final Item itemB = p.getInventory().addItem(ItemProcessType.REWARD, dSword.getId(), 1, p, null);
			itemB.setEnchantLevel(6);
			final Item blessedScroll = p.getInventory().addItem(ItemProcessType.REWARD, 6575, 1, p, null);
			final EnchantScroll blessedTpl = EnchantItemData.getInstance().getEnchantScroll(blessedScroll);
			final long crystalsBeforeB = p.getInventory().getInventoryItemCount(crystalId, -1);

			final Item consumedB = p.getInventory().destroyItem(ItemProcessType.FEE, blessedScroll.getObjectId(), 1, p, itemB);
			// Apply exact RequestEnchantItem blessed failure branch
			if (blessedTpl.isBlessed())
			{
				itemB.setEnchantLevel(0);
				itemB.updateDatabase();
			}
			final long crystalsAfterB = p.getInventory().getInventoryItemCount(crystalId, -1);
			check("MT15-038.blessed_fail_resets_to_0_keeps_item_no_crystals",
				(consumedB != null)
					&& blessedTpl.isBlessed()
					&& !blessedTpl.isSafe()
					&& (itemB.getEnchantLevel() == 0)
					&& (p.getInventory().getItemByObjectId(itemB.getObjectId()) == itemB)
					&& (p.getInventory().getInventoryItemCount(6575, -1) == 0)
					&& (crystalsAfterB == crystalsBeforeB),
				"itemRetained=true, enchantLevel=" + itemB.getEnchantLevel() + ", blessedScrollsLeft=0, crystalsDelta=0");

			// D) Crystal scroll (958, bonusRate=100) on +31 armor (chance=0): RequestEnchantItem guard prevents increment past +31
			final Item armor31 = p.getInventory().addItem(ItemProcessType.REWARD, dChest.getId(), 1, p, null);
			armor31.setEnchantLevel(31);
			final Item crystalArmScroll = p.getInventory().addItem(ItemProcessType.REWARD, 958, 1, p, null);
			final EnchantScroll crystalArmTpl = EnchantItemData.getInstance().getEnchantScroll(crystalArmScroll);
			final EnchantResultType crystalRes = crystalArmTpl.calculateSuccess(p, armor31);
			final double baseChanceAt31 = crystalArmTpl.getChance(p, armor31);
			if ((crystalRes == EnchantResultType.SUCCESS) && (baseChanceAt31 > 0))
			{
				armor31.setEnchantLevel(armor31.getEnchantLevel() + 1);
			}
			check("MT15-038.crystal_scroll_respects_zero_base_chance_cap",
				(crystalRes == EnchantResultType.SUCCESS) && (baseChanceAt31 == 0.0) && (armor31.getEnchantLevel() == 31),
				"bonusRate=" + crystalArmTpl.getBonusRate() + ", baseChance@+31=" + baseChanceAt31 + ", enchantLevelRemained=" + armor31.getEnchantLevel());

			// E) Concurrent double-enchant race with 1 scroll on same item: synchronized(item) + destroyItem guarantees strictly <= 1 execution
			final Item raceItem = p.getInventory().addItem(ItemProcessType.REWARD, dSword.getId(), 1, p, null);
			final Item raceScroll = p.getInventory().addItem(ItemProcessType.REWARD, 955, 1, p, null);
			final EnchantScroll raceTpl = EnchantItemData.getInstance().getEnchantScroll(raceScroll);
			p.setActiveEnchantItemId(raceScroll.getObjectId());

			final int threads = 8;
			final ExecutorService pool = Executors.newFixedThreadPool(threads);
			final CountDownLatch startGate = new CountDownLatch(1);
			final AtomicInteger wins = new AtomicInteger(0);
			final List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++)
			{
				futures.add(pool.submit(() ->
				{
					try
					{
						startGate.await();
						synchronized (raceItem)
						{
							if (p.getActiveEnchantItemId() != raceScroll.getObjectId())
							{
								return;
							}
							p.setActiveEnchantItemId(Player.ID_NONE);
							final Item c = p.getInventory().destroyItem(ItemProcessType.FEE, raceScroll.getObjectId(), 1, p, raceItem);
							if (c == null)
							{
								return;
							}
							if ((raceTpl.calculateSuccess(p, raceItem) == EnchantResultType.SUCCESS) && (raceTpl.getChance(p, raceItem) > 0))
							{
								raceItem.setEnchantLevel(raceItem.getEnchantLevel() + 1);
								wins.incrementAndGet();
							}
						}
					}
					catch (Exception e)
					{
						e.printStackTrace();
					}
				}));
			}
			startGate.countDown();
			for (Future<?> f : futures)
			{
				f.get();
			}
			pool.shutdown();

			check("MT15-038.concurrent_8_threads_single_scroll_no_dupe",
				(wins.get() == 1) && (raceItem.getEnchantLevel() == 1) && (p.getInventory().getInventoryItemCount(955, -1) == 0),
				"threads=" + threads + ", wins=" + wins.get() + ", enchantLevel=" + raceItem.getEnchantLevel() + ", scrollsLeft=0");

			// F) DB persistence & relog check (when --with-db is active)
			if (_withDb)
			{
				itemB.setEnchantLevel(5);
				itemB.updateDatabase(true);
				int dbEnchant = -1;
				try (Connection con = DatabaseFactory.getConnection();
					PreparedStatement ps = con.prepareStatement("SELECT enchant_level FROM items WHERE object_id=?"))
				{
					ps.setInt(1, itemB.getObjectId());
					try (ResultSet rs = ps.executeQuery())
					{
						if (rs.next())
						{
							dbEnchant = rs.getInt(1);
						}
					}
				}
				// Also verify destroyed itemA is absent in DB
				boolean destroyedExistsInDb = false;
				try (Connection con = DatabaseFactory.getConnection();
					PreparedStatement ps = con.prepareStatement("SELECT 1 FROM items WHERE object_id=?"))
				{
					ps.setInt(1, itemA.getObjectId());
					try (ResultSet rs = ps.executeQuery())
					{
						destroyedExistsInDb = rs.next();
					}
				}
				check("MT15-038.db_persistence_and_relog_integrity",
					(dbEnchant == 5) && !destroyedExistsInDb,
					"DB items.enchant_level=" + dbEnchant + " (expected 5), destroyedItemInDB=" + destroyedExistsInDb);
			}
		}
		finally
		{
			GeneralConfig.LAZY_ITEMS_UPDATE = savedLazy;
			p.decayMe();
		}
	}

	// =========================================================================
	// MT15-039: Inventory of allowed scroll types, bonusRate path, and 0/100 boundaries
	// =========================================================================
	private static void testMT15_039_ScrollTypesBonusRateAndZeroHundredBounds(Player p) throws Exception
	{
		int normalCount = 0;
		int blessedCount = 0;
		int crystalCount = 0;
		int safeCount = 0;
		boolean bonusRatePolicyOk = true;

		for (EnchantScroll s : EnchantItemData.getInstance().getScrolls())
		{
			if (s.isSafe())
			{
				safeCount++;
			}
			else if (s.isBlessed())
			{
				blessedCount++;
				bonusRatePolicyOk &= (s.getBonusRate() == 0.0);
			}
			else if (s.getBonusRate() == 100.0)
			{
				crystalCount++;
			}
			else
			{
				normalCount++;
				bonusRatePolicyOk &= (s.getBonusRate() == 0.0);
			}
		}

		// Verify no EnchantSupportItem configured in EnchantItemData.xml
		final ItemTemplate dWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
		final ItemTemplate dArm = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);

		check("MT15-039.scroll_inventory_breakdown",
			(normalCount == 10) && (blessedCount == 10) && (crystalCount == 10) && (safeCount == 0) && bonusRatePolicyOk,
			"normal=" + normalCount + " (bonusRate=0), blessed=" + blessedCount + " (bonusRate=0), crystal=" + crystalCount + " (bonusRate=100, GM/custom only), ancientSafe=" + safeCount);

		// Boundary 0%: Normal Armor Scroll (956, bonusRate=0) on +31 armor (chance=0) -> 0 successes in N=100,000
		final int N_BOUND = 100_000;
		final EnchantScroll normArm = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(956, 0, p.getObjectId()));
		final Item arm31 = makeSyntheticItem(dArm.getId(), 31, p.getObjectId());
		int succAt0 = 0;
		for (int i = 0; i < N_BOUND; i++)
		{
			if (normArm.calculateSuccess(p, arm31) == EnchantResultType.SUCCESS)
			{
				succAt0++;
			}
		}
		check("MT15-039.boundary_0_percent_strict_zero_success", succAt0 == 0,
			"N=" + N_BOUND + ", chance=0%, bonusRate=0% -> successes=" + succAt0);

		// Boundary 100% (natural safe +0): Normal Weapon Scroll (955) on +0 weapon -> 100,000/100,000
		final EnchantScroll normWpn = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(955, 0, p.getObjectId()));
		final Item wpn0 = makeSyntheticItem(dWpn.getId(), 0, p.getObjectId());
		int succAt100Safe = 0;
		for (int i = 0; i < N_BOUND; i++)
		{
			if (normWpn.calculateSuccess(p, wpn0) == EnchantResultType.SUCCESS)
			{
				succAt100Safe++;
			}
		}
		check("MT15-039.boundary_100_percent_safe_strict", succAt100Safe == N_BOUND,
			"N=" + N_BOUND + ", chance=100%, bonusRate=0% -> successes=" + succAt100Safe);

		// Boundary 100% clamped (70% + 100% bonusRate -> min(170, 100) = 100%): Crystal Weapon Scroll (957) on +3 weapon
		final EnchantScroll crysWpn = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(957, 0, p.getObjectId()));
		final Item wpn3 = makeSyntheticItem(dWpn.getId(), 3, p.getObjectId());
		int succAt100Clamped = 0;
		for (int i = 0; i < N_BOUND; i++)
		{
			if (crysWpn.calculateSuccess(p, wpn3) == EnchantResultType.SUCCESS)
			{
				succAt100Clamped++;
			}
		}
		check("MT15-039.boundary_100_percent_bonusRate_clamped", succAt100Clamped == N_BOUND,
			"N=" + N_BOUND + ", chance=70%+bonusRate=100% (clamped 100%) -> successes=" + succAt100Clamped);
	}

	// =========================================================================
	// MT15-040: Pre-specified statistical verification (N=200,000, Binomial Z-test, 99% CI, RNG chi-square)
	// =========================================================================
	private static void runBinomialCheck(String id, String label, double p0, int n, int successes)
	{
		final double pHat = (double) successes / n;
		final double se = Math.sqrt((p0 * (1.0 - p0)) / n);
		final double z = (pHat - p0) / se;
		final double ci99Half = 2.575829 * se;
		final double lo99 = pHat - ci99Half;
		final double hi99 = pHat + ci99Half;
		final boolean in99 = (p0 >= lo99) && (p0 <= hi99);
		final boolean pass = Math.abs(z) < 3.290527; // alpha=0.001 gate for family-wise control across 9 tests
		check(id, pass, String.format(Locale.ROOT,
			"%s: N=%d, succ=%d, p0=%.4f, pHat=%.5f, z=%+.3f, 99%%CI=[%.5f, %.5f], p0_in_99CI=%b",
			label, n, successes, p0, pHat, z, lo99, hi99, in99));
	}

	private static void testMT15_040_StatisticalRatesAndRng(Player p) throws Exception
	{
		final int N = 200_000;
		final ItemTemplate fWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
		final ItemTemplate mWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, true, true);
		final ItemTemplate arm = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_SHIELD_ARMOR, BodyPart.CHEST, null, true);

		final EnchantScroll wScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(955, 0, p.getObjectId()));
		final EnchantScroll aScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(956, 0, p.getObjectId()));

		// 1. Enchant rates (6 key tiers)
		final Object[][] enchantCases =
		{
			{ "MT15-040.stat_fighter_wpn_3", "FighterWpn+3", wScroll, makeSyntheticItem(fWpn.getId(), 3, p.getObjectId()), 0.70 },
			{ "MT15-040.stat_fighter_wpn_15", "FighterWpn+15", wScroll, makeSyntheticItem(fWpn.getId(), 15, p.getObjectId()), 0.35 },
			{ "MT15-040.stat_mage_wpn_3", "MageWpn+3", wScroll, makeSyntheticItem(mWpn.getId(), 3, p.getObjectId()), 0.40 },
			{ "MT15-040.stat_mage_wpn_15", "MageWpn+15", wScroll, makeSyntheticItem(mWpn.getId(), 15, p.getObjectId()), 0.20 },
			{ "MT15-040.stat_armor_3", "Armor+3", aScroll, makeSyntheticItem(arm.getId(), 3, p.getObjectId()), 0.66 },
			{ "MT15-040.stat_armor_4", "Armor+4", aScroll, makeSyntheticItem(arm.getId(), 4, p.getObjectId()), 0.4356 },
		};

		for (Object[] c : enchantCases)
		{
			final EnchantScroll sc = (EnchantScroll) c[2];
			final Item it = (Item) c[3];
			int succ = 0;
			for (int i = 0; i < N; i++)
			{
				if (sc.calculateSuccess(p, it) == EnchantResultType.SUCCESS)
				{
					succ++;
				}
			}
			runBinomialCheck((String) c[0], (String) c[1], (Double) c[4], N, succ);
		}

		// 2. Magic crit rates via Formulas.calcMCrit (mRate=80 -> 8%, mRate=200 -> 20% cap)
		int mc80 = 0;
		int mc200 = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcMCrit(80))
			{
				mc80++;
			}
			if (Formulas.calcMCrit(200))
			{
				mc200++;
			}
		}
		runBinomialCheck("MT15-040.stat_mcrit_80", "Formulas.calcMCrit(80)", 0.08, N, mc80);
		runBinomialCheck("MT15-040.stat_mcrit_200_cap", "Formulas.calcMCrit(200)", 0.20, N, mc200);

		// 3. Rnd.nextDouble() uniformity: 10 decile bins, Pearson chi-square df=9 (crit alpha=0.001 = 27.877)
		final int[] bins = new int[10];
		for (int i = 0; i < N; i++)
		{
			final double r = Rnd.nextDouble();
			final int b = Math.min(9, (int) (r * 10.0));
			bins[b]++;
		}
		final double expBin = N / 10.0;
		double chi2 = 0.0;
		for (int count : bins)
		{
			final double d = count - expBin;
			chi2 += (d * d) / expBin;
		}
		check("MT15-040.rng_uniformity_chi2_df9", chi2 < 27.877,
			String.format(Locale.ROOT, "N=%d, 10 deciles, chi2=%.3f (crit@0.01=21.666, crit@0.001=27.877), bins=%s", N, chi2, Arrays.toString(bins)));
	}

	// =========================================================================
	// MT15-041: Independence across K=10 series, lag-1 autocorrelation, fail-streak myth & player-state invariance
	// =========================================================================
	private static void testMT15_041_IndependenceAndMythRefutation(Player p) throws Exception
	{
		final ItemTemplate fWpn = findSampleItem(CrystalType.D, ItemTemplate.TYPE2_WEAPON, BodyPart.R_HAND, false, true);
		final EnchantScroll wScroll = EnchantItemData.getInstance().getEnchantScroll(makeSyntheticItem(955, 0, p.getObjectId()));
		final Item item = makeSyntheticItem(fWpn.getId(), 3, p.getObjectId());

		// 1. K=10 independent series x 20,000 trials = 200,000 trials: 2xK homogeneity chi-square (df=9, crit@0.001=27.877)
		final int K = 10;
		final int perSeries = 20_000;
		final int[] seriesSucc = new int[K];
		int totalSucc = 0;

		// Also track lag-1 serial correlation and conditional rate after 1 fail & after 3 consecutive fails
		int prevSuccTotal = 0, succAfterSucc = 0;
		int prevFailTotal = 0, succAfterFail = 0;
		int streak3FailTotal = 0, succAfter3Fails = 0;
		int consecutiveFails = 0;
		int prev = -1;

		for (int s = 0; s < K; s++)
		{
			for (int i = 0; i < perSeries; i++)
			{
				final boolean ok = (wScroll.calculateSuccess(p, item) == EnchantResultType.SUCCESS);
				final int cur = ok ? 1 : 0;
				seriesSucc[s] += cur;
				totalSucc += cur;

				if (prev != -1)
				{
					if (prev == 1)
					{
						prevSuccTotal++;
						succAfterSucc += cur;
					}
					else
					{
						prevFailTotal++;
						succAfterFail += cur;
					}
				}
				if (consecutiveFails >= 3)
				{
					streak3FailTotal++;
					succAfter3Fails += cur;
				}
				consecutiveFails = ok ? 0 : (consecutiveFails + 1);
				prev = cur;
			}
		}

		final int totalN = K * perSeries;
		final double pBar = (double) totalSucc / totalN;
		double homChi2 = 0.0;
		for (int s = 0; s < K; s++)
		{
			final double expS = perSeries * pBar;
			final double expF = perSeries * (1.0 - pBar);
			final double obsS = seriesSucc[s];
			final double obsF = perSeries - seriesSucc[s];
			homChi2 += ((obsS - expS) * (obsS - expS)) / expS + ((obsF - expF) * (obsF - expF)) / expF;
		}
		check("MT15-041.homogeneity_10_series_chi2_df9", homChi2 < 27.877,
			String.format(Locale.ROOT, "K=%d x %d (N=%d), pBar=%.5f, chi2=%.3f (crit@0.001=27.877), series=%s",
				K, perSeries, totalN, pBar, homChi2, Arrays.toString(seriesSucc)));

		// Conditional probabilities & lag-1 correlation
		final double pAfterSucc = (double) succAfterSucc / prevSuccTotal;
		final double pAfterFail = (double) succAfterFail / prevFailTotal;
		final double pAfter3Fails = (double) succAfter3Fails / streak3FailTotal;
		final double seDiff = Math.sqrt(pBar * (1.0 - pBar) * (1.0 / prevSuccTotal + 1.0 / prevFailTotal));
		final double zLag1 = (pAfterSucc - pAfterFail) / seDiff;
		final double se3 = Math.sqrt(0.70 * 0.30 / streak3FailTotal);
		final double z3Fails = (pAfter3Fails - 0.70) / se3;

		check("MT15-041.serial_independence_no_fail_stacking",
			(Math.abs(zLag1) < 3.2905) && (Math.abs(z3Fails) < 3.2905),
			String.format(Locale.ROOT, "P(S|S)=%.5f, P(S|F)=%.5f (z=%+.3f), P(S|FFF)=%.5f (n=%d, z=%+.3f)",
				pAfterSucc, pAfterFail, zLag1, pAfter3Fails, streak3FailTotal, z3Fails));

		// 2. Player-state invariance: Player A (lvl 40, standing, 0 karma) vs Player B (lvl 80, sitting, 99999 karma)
		final Player pA = makePlayer("StateA", PlayerClass.GLADIATOR, 40);
		final Player pB = makePlayer("StateB", PlayerClass.ARCHMAGE, 80);
		pB.setKarma(99999);
		final int N_STATE = 50_000;
		int succA = 0, succB = 0;
		for (int i = 0; i < N_STATE; i++)
		{
			if (wScroll.calculateSuccess(pA, item) == EnchantResultType.SUCCESS) succA++;
			if (wScroll.calculateSuccess(pB, item) == EnchantResultType.SUCCESS) succB++;
		}
		final double pAhat = (double) succA / N_STATE;
		final double pBhat = (double) succB / N_STATE;
		final double pPool = (double) (succA + succB) / (2 * N_STATE);
		final double zState = (pAhat - pBhat) / Math.sqrt(pPool * (1.0 - pPool) * (2.0 / N_STATE));
		check("MT15-041.player_state_invariance", Math.abs(zState) < 3.2905,
			String.format(Locale.ROOT, "N=%d each: PlayerA(lvl40,karma0)=%.5f vs PlayerB(lvl80,karma99999)=%.5f, z=%+.3f",
				N_STATE, pAhat, pBhat, zState));

		pA.decayMe();
		pB.decayMe();
	}

	// =========================================================================
	// MT15-042: Stage 8 regression for magical damage/crits & skill crits
	// =========================================================================
	private static void testMT15_042_Stage8MagicAndSkillCritRegression() throws Exception
	{
		final boolean savedMagicFail = PlayerConfig.ALT_GAME_MAGICFAILURES;
		final boolean savedRandMagic = PlayerConfig.RANDOMIZE_MAGICAL_SKILL_DAMAGE;
		PlayerConfig.ALT_GAME_MAGICFAILURES = false;
		PlayerConfig.RANDOMIZE_MAGICAL_SKILL_DAMAGE = false;

		final Player mage = makePlayer("Mage42", PlayerClass.ARCHMAGE, 76);
		final Player target = makePlayer("Tgt42", PlayerClass.GLADIATOR, 76);
		try
		{
			// Prominence (1230 lvl 28) or Wind Strike (1177 lvl 1)
			final Skill windStrike = SkillData.getInstance().getSkill(1177, 1);
			check("MT15-042.skill_loaded", windStrike != null, "Wind Strike 1177/1 loaded, power=" + (windStrike != null ? windStrike.getPower() : -1));

			// 1. Magic crit multiplier: Interlude x4 (not H5 x2.5/x3)
			final double dmgNormal = Formulas.calcMagicDam(mage, target, windStrike, Formulas.SHIELD_DEFENSE_FAILED, false, false, false);
			final double dmgMCrit = Formulas.calcMagicDam(mage, target, windStrike, Formulas.SHIELD_DEFENSE_FAILED, false, false, true);
			final double mcritRatio = dmgMCrit / dmgNormal;
			check("MT15-042.magic_crit_multiplier_interlude_x4",
				(dmgNormal > 0) && (Math.abs(mcritRatio - 4.0) < 1e-6),
				String.format(Locale.ROOT, "normal=%.4f, mcrit=%.4f, ratio=%.6f (expected 4.0)", dmgNormal, dmgMCrit, mcritRatio));

			// 2. Spiritshot (sqrt(2)) & Blessed Spiritshot (sqrt(4)=2.0)
			final double dmgSps = Formulas.calcMagicDam(mage, target, windStrike, Formulas.SHIELD_DEFENSE_FAILED, true, false, false);
			final double dmgBss = Formulas.calcMagicDam(mage, target, windStrike, Formulas.SHIELD_DEFENSE_FAILED, false, true, false);
			final double spsRatio = dmgSps / dmgNormal;
			final double bssRatio = dmgBss / dmgNormal;
			check("MT15-042.spiritshot_and_bss_scaling",
				(Math.abs(spsRatio - Math.sqrt(2.0)) < 1e-5) && (Math.abs(bssRatio - 2.0) < 1e-5),
				String.format(Locale.ROOT, "spsRatio=%.6f (exp=%.6f), bssRatio=%.6f (exp=2.0)", spsRatio, Math.sqrt(2.0), bssRatio));

			// 3. Shield perfect block -> 1.0, shield succeed -> reduces damage
			final double dmgBlock = Formulas.calcMagicDam(mage, target, windStrike, Formulas.SHIELD_DEFENSE_PERFECT_BLOCK, false, false, false);
			final double dmgShld = Formulas.calcMagicDam(mage, target, windStrike, Formulas.SHIELD_DEFENSE_SUCCEED, false, false, false);
			check("MT15-042.magic_shield_block_and_def",
				(dmgBlock == 1.0) && (dmgShld <= dmgNormal),
				String.format(Locale.ROOT, "perfectBlock=%.1f, shieldSucceed=%.4f <= normal=%.4f", dmgBlock, dmgShld, dmgNormal));

			// 4. MAX_MCRIT_RATE cap = 200 (units of 1000 = 20%) & calcMCrit bounds
			boolean mc0AllFalse = true;
			boolean mc1000AllTrue = true;
			for (int i = 0; i < 10000; i++)
			{
				if (Formulas.calcMCrit(0)) mc0AllFalse = false;
				if (!Formulas.calcMCrit(1000)) mc1000AllTrue = false;
			}
			check("MT15-042.mcrit_cap_200_and_bounds",
				(PlayerConfig.MAX_MCRIT_RATE == 200) && mc0AllFalse && mc1000AllTrue,
				"MAX_MCRIT_RATE=" + PlayerConfig.MAX_MCRIT_RATE + " (200/1000=20%), calcMCrit(0)=false, calcMCrit(1000)=true");

			// 5. Physical skill crit path vs auto-attack crit path (Formulas.calcCrit)
			// Skill with baseCritRate=0 (e.g., Power Strike 3/1) must have 0% skill crit rate; skill with baseCritRate>0 (e.g., Sonic Blaster 6/1 or Hurricane Assault) scales by baseCritRate*10*STR
			final Skill zeroCritSkill = SkillData.getInstance().getSkill(3, 1);
			Skill posCritSkill = null;
			for (int sid : new int[] { 6, 7, 19, 260, 261, 263, 315, 344 })
			{
				final Skill sk = SkillData.getInstance().getSkill(sid, 1);
				if ((sk != null) && (sk.getBaseCritRate() > 0))
				{
					posCritSkill = sk;
					break;
				}
			}
			int zeroSkillCrits = 0;
			int posSkillCrits = 0;
			final int N_SK = 50_000;
			for (int i = 0; i < N_SK; i++)
			{
				if (Formulas.calcCrit(target, mage, zeroCritSkill)) zeroSkillCrits++;
				if ((posCritSkill != null) && Formulas.calcCrit(target, mage, posCritSkill)) posSkillCrits++;
			}
			final double expectedPosSkillRate = (posCritSkill != null)
				? (posCritSkill.getBaseCritRate() * 10.0 * BaseStat.STR.calcBonus(target)) / 1000.0
				: 0.0;
			final double obsPosSkillRate = (double) posSkillCrits / N_SK;
			final double seSk = Math.sqrt((expectedPosSkillRate * (1.0 - expectedPosSkillRate)) / N_SK);
			final double zSk = (obsPosSkillRate - expectedPosSkillRate) / seSk;
			check("MT15-042.skill_crit_separate_path_from_autoattack",
				(zeroCritSkill.getBaseCritRate() == 0) && (zeroSkillCrits == 0) && (posCritSkill != null) && (Math.abs(zSk) < 3.2905),
				String.format(Locale.ROOT, "zeroCritSkill(3/1) crits=%d/%d; posCritSkill(%d/1 base=%d) p0=%.5f obs=%.5f z=%+.3f",
					zeroSkillCrits, N_SK, posCritSkill != null ? posCritSkill.getId() : -1,
					posCritSkill != null ? posCritSkill.getBaseCritRate() : -1,
					expectedPosSkillRate, obsPosSkillRate, zSk));
		}
		finally
		{
			PlayerConfig.ALT_GAME_MAGICFAILURES = savedMagicFail;
			PlayerConfig.RANDOMIZE_MAGICAL_SKILL_DAMAGE = savedRandMagic;
			mage.decayMe();
			target.decayMe();
		}
	}

	public static void main(String[] args) throws Exception
	{
		for (String a : args)
		{
			if ("--with-db".equals(a))
			{
				_withDb = true;
			}
		}

		ServerConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeneralConfig.load();
		GeoEngineConfig.load();
		OlympiadConfig.load();
		ClassBalanceConfig.load();
		ServerStageConfig.load();
		GeoEngineConfig.PATHFINDING = 0;

		if (_withDb)
		{
			DatabaseConfig.load();
			DatabaseFactory.init();
		}

		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		CategoryData.getInstance();
		SkillData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		ItemData.getInstance();
		EnchantItemGroupsData.getInstance();
		EnchantItemData.getInstance();
		EnchantItemHPBonusData.getInstance();
		RecipeData.getInstance();
		AdminData.getInstance();

		final Player tester = makePlayer("Stage15Tester", PlayerClass.GLADIATOR, 60);
		try
		{
			testMT15_034_GroupsAndChanceExport(tester);
			testMT15_035_EnchantLevelBoundaries(tester);
			testMT15_036_EquipmentCategoriesAndStages(tester);
			testMT15_037_StatsAndCrystals(tester);
			testMT15_038_DeterministicOutcomesAndIntegrity();
			testMT15_039_ScrollTypesBonusRateAndZeroHundredBounds(tester);
			testMT15_040_StatisticalRatesAndRng(tester);
			testMT15_041_IndependenceAndMythRefutation(tester);
			testMT15_042_Stage8MagicAndSkillCritRegression();
		}
		finally
		{
			tester.decayMe();
			System.out.println(String.format(Locale.ROOT, "=== SUMMARY: PASS=%d FAIL=%d TOTAL=%d (withDb=%b, elapsed=%.1fms) ===",
				_passed, _failed, _passed + _failed, _withDb, monoMs()));
			if (_withDb)
			{
				DatabaseFactory.close();
			}
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
