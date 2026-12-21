import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.CancelReturnConfig;
import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.EnchantSkillTreeData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.HitConditionBonusData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.item.Armor;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ArmorType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.handler.EffectHandler;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.mechanics.skill.holders.EnchantSkillLearn;
import org.l2jmobius.gameserver.mechanics.stats.BaseStat;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.AbstractFunction;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncAdd;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncSet;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Automated verification harness for Stage 15 — PR 15.2:
 * Combat contracts, critical hits, Blow/Backstab, Shield, Cancel, and EnchantSkillTree continuity (MT15-018 .. MT15-033).
 */
public class Stage15CombatCritsCancelTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static final long T0_NANOS = System.nanoTime();
	private static int _nextObjId = 960000;
	
	private static double monoMs()
	{
		return (System.nanoTime() - T0_NANOS) / 1_000_000.0;
	}
	
	private static void check(String id, boolean cond, String detail)
	{
		final String stamp = String.format("t=%.2fms", monoMs());
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " (" + stamp + ") :: " + detail);
		}
		else
		{
			_failed++;
			System.out.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}
	
	private static Player makePlayer(String name, PlayerClass pClass, int level, int x, int y, int z, int heading) throws Exception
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
		p.setHeading(heading);
		p.setXYZInvisible(x, y, z);
		p.spawnMe(x, y, z);
		return p;
	}
	
	private static Monster makeMonster(String name, int level, double pDef, int x, int y, int z, int heading) throws Exception
	{
		final StatSet set = new StatSet();
		set.set("id", 90001);
		set.set("type", "Monster");
		set.set("name", name);
		set.set("level", level);
		set.set("aggroRange", 0);
		set.set("isAggressive", false);
		set.set("baseHpMax", 50000.0f);
		set.set("baseMpMax", 5000.0f);
		set.set("baseHpReg", 5.0f);
		set.set("baseMpReg", 3.0f);
		set.set("baseSTR", 40);
		set.set("baseCON", 40);
		set.set("baseDEX", 30);
		set.set("baseINT", 20);
		set.set("baseWIT", 20);
		set.set("baseMEN", 20);
		set.set("basePAtk", 100.0f);
		set.set("baseMAtk", 100.0f);
		set.set("basePDef", (float) pDef);
		set.set("baseMDef", 100.0f);
		set.set("basePAtkSpd", 253);
		set.set("baseMAtkSpd", 333);
		set.set("baseWalkSpd", 50.0);
		set.set("baseRunSpd", 120.0);
		set.set("radius", 15.0);
		set.set("height", 25.0);
		final NpcTemplate tpl = new NpcTemplate(set);
		tpl.setSkills(Collections.emptyMap());
		tpl.setParameters(StatSet.EMPTY_STATSET);
		try
		{
			final Field f = NpcTemplate.class.getDeclaredField("_aiSkillLists");
			f.setAccessible(true);
			f.set(tpl, Collections.emptyMap());
		}
		catch (Exception ignored)
		{
		}
		final Monster m = new Monster(tpl);
		final Spawn sp = new Spawn(tpl);
		sp.setXYZ(x, y, z);
		m.setSpawn(sp);
		m.setCurrentHp(m.getMaxHp());
		m.setCurrentMp(m.getMaxMp());
		m.setHeading(heading);
		m.setXYZInvisible(x, y, z);
		m.spawnMe(x, y, z);
		return m;
	}
	
	private static void equipInMemory(Player p, int slot, Item item) throws Exception
	{
		final Field pdField = Inventory.class.getDeclaredField("_paperdoll");
		pdField.setAccessible(true);
		final Item[] pd = (Item[]) pdField.get(p.getInventory());
		final Item old = pd[slot];
		if (old != null)
		{
			p.removeStatsOwner(old);
		}
		pd[slot] = item;
		if (item != null)
		{
			p.addStatFuncs(item.getStatFuncs(p));
		}
		int mask = 0;
		for (Item eq : pd)
		{
			if (eq != null)
			{
				mask |= eq.getTemplate().getItemMask();
			}
		}
		final Field maskField = Inventory.class.getDeclaredField("_wearedMask");
		maskField.setAccessible(true);
		maskField.setInt(p.getInventory(), mask);
	}
	
	private static Weapon findWeaponByType(WeaponType type)
	{
		for (int id = 1; id <= 9000; id++)
		{
			final ItemTemplate tpl = ItemData.getInstance().getTemplate(id);
			if ((tpl instanceof Weapon) && (((Weapon) tpl).getItemType() == type) && (tpl.getBodyPart() != null))
			{
				// Prefer clean non-SA standard weapon
				if (!tpl.getName().contains("Shadow") && !tpl.getName().contains("Monster"))
				{
					return (Weapon) tpl;
				}
			}
		}
		return null;
	}
	
	private static Armor findShield()
	{
		for (int id = 18; id <= 2500; id++)
		{
			final ItemTemplate tpl = ItemData.getInstance().getTemplate(id);
			if ((tpl instanceof Armor) && (((Armor) tpl).getItemType() == ArmorType.SHIELD))
			{
				return (Armor) tpl;
			}
		}
		return null;
	}
	
	private static double statSigma(int n, double p)
	{
		return Math.sqrt((p * (1.0 - p)) / n);
	}
	
	// =========================================================================
	// MT15-018 (P0): Positional & height crit vs hit
	// =========================================================================
	private static void testMT15_018_PosHeightCritVsHit() throws Exception
	{
		// Target at (0,0,0) facing East (heading 0 -> +X).
		// Front: (+100, 0, 0), Side: (0, +100, 0), Back: (-100, 0, 0)
		final Player attacker = makePlayer("Atk18", PlayerClass.ADVENTURER, 78, 100, 0, 0, 32768);
		final Monster target = makeMonster("Tgt18", 78, 500.0, 0, 0, 0, 0);
		final Weapon dagger = findWeaponByType(WeaponType.DAGGER);
		equipInMemory(attacker, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, dagger));
		
		// HitConditionBonusData check: FRONT=0, SIDE=+5, BACK=+10, HIGH=+3 (diffZ>50), LOW=-3 (diffZ<-50)
		target.getLocation().setXYZ(0, 0, 0);
		attacker.getLocation().setXYZ(100, 0, 0); // front, flat
		final int bonusFrontFlat = HitConditionBonusData.getInstance().getConditionDiffBonus(attacker, target);
		attacker.getLocation().setXYZ(0, 100, 0); // side, flat
		final int bonusSideFlat = HitConditionBonusData.getInstance().getConditionDiffBonus(attacker, target);
		attacker.getLocation().setXYZ(-100, 0, 0); // back, flat
		final int bonusBackFlat = HitConditionBonusData.getInstance().getConditionDiffBonus(attacker, target);
		attacker.getLocation().setXYZ(100, 0, 100); // front, high (+100 > 50)
		final int bonusFrontHigh = HitConditionBonusData.getInstance().getConditionDiffBonus(attacker, target);
		attacker.getLocation().setXYZ(100, 0, -100); // front, low (-100 < -50)
		final int bonusFrontLow = HitConditionBonusData.getInstance().getConditionDiffBonus(attacker, target);
		
		check("MT15-018.hit_cond_bonuses",
			(bonusSideFlat - bonusFrontFlat == 5)
				&& (bonusBackFlat - bonusFrontFlat == 10)
				&& (bonusFrontHigh - bonusFrontFlat == 3)
				&& (bonusFrontLow - bonusFrontFlat == -3),
			String.format("front=%d side=%d back=%d high=%d low=%d (calcHitChance(0)=%d)",
				bonusFrontFlat, bonusSideFlat, bonusBackFlat, bonusFrontHigh, bonusFrontLow, Formulas.calcHitChance(0)));
		
		// Without positional crit buff, auto-attack calcCrit uses getCriticalHit (independent of direction & height)
		final int baseCrit = attacker.getStat().getCriticalHit(target, null);
		final int N = 20000;
		attacker.setXYZ(100, 0, 0);
		int cFront = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcCrit(attacker, target, null))
			{
				cFront++;
			}
		}
		attacker.setXYZ(-100, 0, 100); // back + high
		int cBackHigh = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcCrit(attacker, target, null))
			{
				cBackHigh++;
			}
		}
		final double expBaseP = baseCrit / 1000.0;
		final double tolBase = 4.5 * statSigma(N, expBaseP);
		check("MT15-018.crit_no_pos_buff_invariant",
			(Math.abs((cFront / (double) N) - expBaseP) <= tolBase)
				&& (Math.abs((cBackHigh / (double) N) - expBaseP) <= tolBase),
			String.format("baseCrit=%d/1000 exp=%.4f frontObs=%.4f backHighObs=%.4f tol=%.4f",
				baseCrit, expBaseP, cFront / (double) N, cBackHigh / (double) N, tolBase));
		
		// With Focus Chance (356): CRITICAL_RATE_POS = 0.7 front, 1.3 side, 1.6 back
		final Skill focusChance = SkillData.getInstance().getSkill(356, 1);
		focusChance.applyEffects(attacker, attacker);
		attacker.setXYZ(100, 0, 0);
		final double posFront = attacker.getStat().calcStat(Stat.CRITICAL_RATE_POS, baseCrit, target, null);
		attacker.setXYZ(0, 100, 0);
		final double posSide = attacker.getStat().calcStat(Stat.CRITICAL_RATE_POS, baseCrit, target, null);
		attacker.setXYZ(-100, 0, 0);
		final double posBack = attacker.getStat().calcStat(Stat.CRITICAL_RATE_POS, baseCrit, target, null);
		check("MT15-018.crit_pos_buff_sectors",
			(Math.abs(posFront - (baseCrit * 0.7)) < 0.01)
				&& (Math.abs(posSide - (baseCrit * 1.3)) < 0.01)
				&& (Math.abs(posBack - (baseCrit * 1.6)) < 0.01),
			String.format("base=%d FocusChance front=%.2f(exp %.2f) side=%.2f(exp %.2f) back=%.2f(exp %.2f)",
				baseCrit, posFront, baseCrit * 0.7, posSide, baseCrit * 1.3, posBack, baseCrit * 1.6));
		
		// Verify getPhysicalPositionMultiplier independently (normal vs crit)
		check("MT15-018.phys_pos_multipliers",
			(Formulas.getPhysicalPositionMultiplier(false, true, false) == 1.0)
				&& (Formulas.getPhysicalPositionMultiplier(false, false, false) == 1.05)
				&& (Formulas.getPhysicalPositionMultiplier(true, false, false) == 1.2)
				&& (Formulas.getPhysicalPositionMultiplier(false, true, true) == 1.0)
				&& (Formulas.getPhysicalPositionMultiplier(false, false, true) == 1.025)
				&& (Formulas.getPhysicalPositionMultiplier(true, false, true) == 1.1),
			"normal(F=1.0,S=1.05,B=1.2) crit(F=1.0,S=1.025,B=1.1)");
		
		attacker.getEffectList().stopAllEffects();
	}
	
	// =========================================================================
	// MT15-019 (P1): Weapon categories base critRate & unit consistency (1000=100%)
	// =========================================================================
	private static void testMT15_019_WeaponCritCategories() throws Exception
	{
		final Player p = makePlayer("Atk19", PlayerClass.GLADIATOR, 78, 0, 0, 0, 0);
		final Monster tgt = makeMonster("Tgt19", 78, 500.0, 100, 0, 0, 0);
		final int dexBefore = p.getDEX();
		final double dexBonus = BaseStat.DEX.calcBonus(p);
		
		final WeaponType[] types = {
			WeaponType.DAGGER, WeaponType.BOW, WeaponType.SWORD, WeaponType.DUAL,
			WeaponType.POLE, WeaponType.BLUNT, WeaponType.DUALFIST
		};
		final Map<WeaponType, Integer> expectedXmlCrit = new EnumMap<>(WeaponType.class);
		expectedXmlCrit.put(WeaponType.DAGGER, 12);
		expectedXmlCrit.put(WeaponType.BOW, 12);
		expectedXmlCrit.put(WeaponType.SWORD, 8);
		expectedXmlCrit.put(WeaponType.DUAL, 8);
		expectedXmlCrit.put(WeaponType.POLE, 8);
		expectedXmlCrit.put(WeaponType.BLUNT, 4);
		expectedXmlCrit.put(WeaponType.DUALFIST, 4);
		
		boolean allMatch = true;
		final StringBuilder sb = new StringBuilder();
		for (WeaponType wt : types)
		{
			final Weapon w = findWeaponByType(wt);
			equipInMemory(p, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, w));
			final int actual = p.getStat().getCriticalHit(tgt, null);
			final int xmlCrit = expectedXmlCrit.get(wt);
			final int expected = (int) (Math.min(xmlCrit * dexBonus * 10.0, PlayerConfig.MAX_PCRIT_RATE) + 0.5);
			final boolean ok = (actual == expected) && (p.getDEX() == dexBefore);
			if (!ok)
			{
				allMatch = false;
			}
			sb.append(wt.name()).append(":").append(actual).append("(exp ").append(expected).append(") ");
		}
		check("MT15-019.weapon_categories_crit", allMatch,
			String.format("DEX=%d dexBonus=%.4f MAX_PCRIT=%d :: %s", dexBefore, dexBonus, PlayerConfig.MAX_PCRIT_RATE, sb.toString().trim()));
	}
	
	// =========================================================================
	// MT15-020 (P1): Non-linear DEX growth + independent & combined crit buffs
	// =========================================================================
	private static void testMT15_020_DexNonlinearAndBuffs() throws Exception
	{
		final Player p = makePlayer("Atk20", PlayerClass.ADVENTURER, 78, 0, 0, 0, 0);
		final Monster tgt = makeMonster("Tgt20", 78, 500.0, 100, 0, 0, 0);
		final Weapon sword = findWeaponByType(WeaponType.SWORD);
		equipInMemory(p, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, sword));
		
		// Test 3 base DEX values (20, 30, 40) with same +5 delta -> verify strictly increasing non-linear delta
		final int[] bases = { 20, 30, 40 };
		final double[] deltas = new double[3];
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < bases.length; i++)
		{
			final Object owner1 = new Object();
			p.addStatFunc(new FuncSet(Stat.STAT_DEX, 0x10, owner1, bases[i], null));
			final double b1 = BaseStat.DEX.calcBonus(p);
			p.removeStatsOwner(owner1);
			
			final Object owner2 = new Object();
			p.addStatFunc(new FuncSet(Stat.STAT_DEX, 0x10, owner2, bases[i] + 5, null));
			final double b2 = BaseStat.DEX.calcBonus(p);
			p.removeStatsOwner(owner2);
			
			deltas[i] = b2 - b1;
			sb.append(String.format("DEX %d->%d: %.4f->%.4f (d=+%.4f); ", bases[i], bases[i] + 5, b1, b2, deltas[i]));
		}
		check("MT15-020.dex_nonlinear_growth", (deltas[0] > 0) && (deltas[1] > deltas[0]) && (deltas[2] > deltas[1]), sb.toString());
		
		// Buffs: individual Focus (1077 lv3 = x1.3), Song of Hunter (269 = x2.0), and combined (capped at MAX_PCRIT_RATE=500)
		final int baseCrit = p.getStat().getCriticalHit(tgt, null);
		final Skill focus3 = SkillData.getInstance().getSkill(1077, 3);
		final Skill songHunter = SkillData.getInstance().getSkill(269, 1);
		
		focus3.applyEffects(p, p);
		final int critFocus = p.getStat().getCriticalHit(tgt, null);
		p.getEffectList().stopAllEffects();
		
		songHunter.applyEffects(p, p);
		final int critHunter = p.getStat().getCriticalHit(tgt, null);
		
		focus3.applyEffects(p, p);
		final int critBoth = p.getStat().getCriticalHit(tgt, null);
		p.getEffectList().stopAllEffects();
		
		final double rawBase = 8.0 * BaseStat.DEX.calcBonus(p) * 10.0;
		final int expFocus = (int) (Math.min(rawBase * 1.3, PlayerConfig.MAX_PCRIT_RATE) + 0.5);
		final int expHunter = (int) (Math.min(rawBase * 2.0, PlayerConfig.MAX_PCRIT_RATE) + 0.5);
		final int expBoth = (int) (Math.min(rawBase * 2.0 * 1.3, PlayerConfig.MAX_PCRIT_RATE) + 0.5);
		check("MT15-020.crit_buffs_individual_and_combined",
			(critFocus == expFocus) && (critHunter == expHunter) && (critBoth == expBoth),
			String.format("base=%d focus=%d(exp %d) hunter=%d(exp %d) both=%d(exp %d)",
				baseCrit, critFocus, expFocus, critHunter, expHunter, critBoth, expBoth));
	}
	
	// =========================================================================
	// MT15-021 (P0): Blow/Backstab 6 QA8 IDs, valid/invalid weapon, 3 sectors, lethal
	// =========================================================================
	private static void testMT15_021_BlowSixIdsSectorsWeaponLethal() throws Exception
	{
		final int[] blowIds = { 16, 30, 263, 321, 344, 409 };
		final Player p = makePlayer("Dag21", PlayerClass.ADVENTURER, 78, -100, 0, 0, 0);
		final Monster tgt = makeMonster("Tgt21", 78, 500.0, 0, 0, 0, 0); // facing +X
		final Weapon dagger = findWeaponByType(WeaponType.DAGGER);
		final Weapon sword = findWeaponByType(WeaponType.SWORD);
		
		boolean allWeaponCondOk = true;
		final StringBuilder condLog = new StringBuilder();
		for (int id : blowIds)
		{
			final Skill sk = SkillData.getInstance().getSkill(id, SkillData.getInstance().getMaxLevel(id));
			equipInMemory(p, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, dagger));
			final boolean okDagger = sk.checkCondition(p, tgt, false);
			equipInMemory(p, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, sword));
			final boolean okSword = sk.checkCondition(p, tgt, false);
			if (!okDagger || okSword)
			{
				allWeaponCondOk = false;
			}
			condLog.append(id).append("(").append(sk.getName()).append(":dag=").append(okDagger).append(",sw=").append(okSword).append(") ");
		}
		check("MT15-021.six_blow_weapon_admission", allWeaponCondOk, condLog.toString().trim());
		
		// Re-equip dagger and verify 3 sectors for Backstab (30) and Deadly Blow (263)
		equipInMemory(p, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, dagger));
		final Skill backstab = SkillData.getInstance().getSkill(30, SkillData.getInstance().getMaxLevel(30));
		final Skill deadlyBlow = SkillData.getInstance().getSkill(263, SkillData.getInstance().getMaxLevel(263));
		final double dexMod = BaseStat.DEX.calcBonus(p);
		
		final int N = 20000;
		// Backstab from front -> flat 3.0%
		p.setXYZ(100, 0, 0);
		int bsFront = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcBlowSuccess(p, tgt, backstab))
			{
				bsFront++;
			}
		}
		// Backstab from back -> min(blowChance*2*dexMod*1.15, 100)
		p.setXYZ(-100, 0, 0);
		int bsBack = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcBlowSuccess(p, tgt, backstab))
			{
				bsBack++;
			}
		}
		// Deadly Blow from side -> min(blowChance*2*dexMod*1.1, 80)
		p.setXYZ(0, 100, 0);
		int dbSide = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcBlowSuccess(p, tgt, deadlyBlow))
			{
				dbSide++;
			}
		}
		final double expBsFront = 0.03;
		final double expBsBack = Formulas.calcBlowChance(backstab.getBlowChance(), dexMod, 1.0, true, false, true) / 100.0;
		final double expDbSide = Formulas.calcBlowChance(deadlyBlow.getBlowChance(), dexMod, 1.0, false, false, false) / 100.0;
		check("MT15-021.blow_3_sectors_statistical",
			(Math.abs((bsFront / (double) N) - expBsFront) <= 4.5 * statSigma(N, expBsFront))
				&& (Math.abs((bsBack / (double) N) - expBsBack) <= 4.5 * statSigma(N, expBsBack))
				&& (Math.abs((dbSide / (double) N) - expDbSide) <= 4.5 * statSigma(N, expDbSide)),
			String.format("BS_front=%.4f(exp %.4f) BS_back=%.4f(exp %.4f) DB_side=%.4f(exp %.4f)",
				bsFront / (double) N, expBsFront, bsBack / (double) N, expBsBack, dbSide / (double) N, expDbSide));
		
		// Verify skill crit uses STR (separate from blow chance DEX) and lethal rate branches
		final double lethalDeltaHigh = Formulas.getLethalRate(p, tgt, 5.0, 78); // delta = (78+78)/2 - 1 - 78 = -1 >= -3 -> 5*78/78*10 = 50
		final Monster tgtHigh = makeMonster("Tgt21H", 84, 500.0, 0, 0, 0, 0); // delta = 78 - 1 - 84 = -7 (-9..-4) -> (5 / -7)*-3*10 = 21.42857
		final Monster tgtVeryHigh = makeMonster("Tgt21VH", 90, 500.0, 0, 0, 0, 0); // delta = 78 - 1 - 90 = -13 (< -9) -> (5/15)*10 = 3.3333
		final double lethalDeltaMid = Formulas.getLethalRate(p, tgtHigh, 5.0, 78);
		final double lethalDeltaLow = Formulas.getLethalRate(p, tgtVeryHigh, 5.0, 78);
		check("MT15-021.lethal_rate_branches",
			(Math.abs(lethalDeltaHigh - 50.0) < 0.01)
				&& (Math.abs(lethalDeltaMid - ((5.0 / -7.0) * -3.0 * 10.0)) < 0.01)
				&& (Math.abs(lethalDeltaLow - ((5.0 / 15.0) * 10.0)) < 0.01),
			String.format("delta=-1:%.2f(exp 50.00) delta=-7:%.2f(exp 21.43) delta=-13:%.2f(exp 3.33)",
				lethalDeltaHigh, lethalDeltaMid, lethalDeltaLow));
	}
	
	// =========================================================================
	// MT15-022 (P1): Normal hit vs Crit vs Blow vs 3 shield outcomes & spread bounds
	// =========================================================================
	private static void testMT15_022_DamagePathsAndShield() throws Exception
	{
		final Player atk = makePlayer("Atk22", PlayerClass.ADVENTURER, 78, 100, 0, 0, 32768);
		final Monster tgt = makeMonster("Tgt22", 78, 500.0, 0, 0, 0, 0);
		final Weapon dagger = findWeaponByType(WeaponType.DAGGER);
		equipInMemory(atk, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, dagger));
		final Skill db = SkillData.getInstance().getSkill(263, SkillData.getInstance().getMaxLevel(263));
		
		// Fix realistic P.Atk on attacker and shldDef on target for deterministic damage & shield spread test
		atk.addStatFunc(new FuncAdd(Stat.POWER_ATTACK, 0x10, atk, 500.0, null));
		tgt.addStatFunc(new FuncAdd(Stat.SHIELD_DEFENCE, 0x10, tgt, 200.0, null));
		
		final double pAtk = atk.getPAtk(tgt);
		final double pDef = tgt.getPDef(atk);
		final double shldDef = tgt.getShldDef();
		final int samples = 1000;
		double minNorm = Double.MAX_VALUE, maxNorm = 0;
		double minCrit = Double.MAX_VALUE, maxCrit = 0;
		double minBlow = Double.MAX_VALUE, maxBlow = 0;
		for (int i = 0; i < samples; i++)
		{
			final double dn = Formulas.calcPhysDam(atk, tgt, null, Formulas.SHIELD_DEFENSE_FAILED, false, false);
			final double dc = Formulas.calcPhysDam(atk, tgt, null, Formulas.SHIELD_DEFENSE_FAILED, true, false);
			final double dbd = Formulas.calcBlowDamage(atk, tgt, db, Formulas.SHIELD_DEFENSE_FAILED, false);
			minNorm = Math.min(minNorm, dn);
			maxNorm = Math.max(maxNorm, dn);
			minCrit = Math.min(minCrit, dc);
			maxCrit = Math.max(maxCrit, dc);
			minBlow = Math.min(minBlow, dbd);
			maxBlow = Math.max(maxBlow, dbd);
		}
		final double expNormMid = (77.0 * pAtk) / pDef;
		final double expCritMid = (77.0 * 2.0 * pAtk) / pDef;
		final double expBlowMid = ((pAtk + db.getPower(false, true)) * 77.0) / pDef;
		
		final double normPerfect = Formulas.calcPhysDam(atk, tgt, null, Formulas.SHIELD_DEFENSE_PERFECT_BLOCK, false, false);
		final double blowPerfect = Formulas.calcBlowDamage(atk, tgt, db, Formulas.SHIELD_DEFENSE_PERFECT_BLOCK, false);
		
		// Shield succeed adds shldDef to defence
		double sumShldNorm = 0;
		for (int i = 0; i < samples; i++)
		{
			sumShldNorm += Formulas.calcPhysDam(atk, tgt, null, Formulas.SHIELD_DEFENSE_SUCCEED, false, false);
		}
		final double avgShldNorm = sumShldNorm / samples;
		final double expShldNorm = (77.0 * pAtk) / (pDef + shldDef);
		
		check("MT15-022.damage_paths_spread_and_shield",
			(minNorm >= expNormMid * 0.90) && (maxNorm <= expNormMid * 1.10)
				&& (minCrit >= expCritMid * 0.90) && (maxCrit <= expCritMid * 1.10)
				&& (minBlow >= expBlowMid * 0.94) && (maxBlow <= expBlowMid * 1.06)
				&& (normPerfect == 1.0) && (blowPerfect == 1.0)
				&& (Math.abs(avgShldNorm - expShldNorm) / expShldNorm < 0.03),
			String.format("norm=[%.1f..%.1f](mid %.1f) crit=[%.1f..%.1f](mid %.1f) blow=[%.1f..%.1f](mid %.1f) shldAvg=%.1f(exp %.1f) perf=%.0f/%.0f",
				minNorm, maxNorm, expNormMid, minCrit, maxCrit, expCritMid, minBlow, maxBlow, expBlowMid, avgShldNorm, expShldNorm, normPerfect, blowPerfect));
	}
	
	// =========================================================================
	// MT15-023 (P0): Flat CRITICAL_DAMAGE_ADD vs % CRITICAL_DAMAGE at 2 P.Def levels
	// =========================================================================
	private static void testMT15_023_CritAddVsMulSeparation() throws Exception
	{
		final Player atk = makePlayer("Atk23", PlayerClass.ADVENTURER, 78, 100, 0, 0, 32768);
		final Monster tgtLow = makeMonster("Tgt23L", 78, 400.0, 0, 0, 0, 0);
		final Monster tgtHigh = makeMonster("Tgt23H", 78, 800.0, 0, 0, 0, 0);
		final Weapon dagger = findWeaponByType(WeaponType.DAGGER);
		equipInMemory(atk, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, dagger));
		final Skill db = SkillData.getInstance().getSkill(263, SkillData.getInstance().getMaxLevel(263));
		
		final Skill vicious20 = SkillData.getInstance().getSkill(312, 20); // +609 critDmgAdd
		final Skill deathWhisper3 = SkillData.getInstance().getSkill(1242, 3); // x1.35 critDmg
		
		final int N = 2000;
		final double pAtk = atk.getPAtk(tgtLow);
		final double pDefL = tgtLow.getPDef(atk);
		final double pDefH = tgtHigh.getPDef(atk);
		final double skPow = db.getPower(false, true);
		
		// (a) Base crit auto + blow on both PDef
		double avgCritL_base = 0, avgCritH_base = 0, avgBlowL_base = 0;
		for (int i = 0; i < N; i++)
		{
			avgCritL_base += Formulas.calcPhysDam(atk, tgtLow, null, (byte) 0, true, false);
			avgCritH_base += Formulas.calcPhysDam(atk, tgtHigh, null, (byte) 0, true, false);
			avgBlowL_base += Formulas.calcBlowDamage(atk, tgtLow, db, (byte) 0, false);
		}
		avgCritL_base /= N;
		avgCritH_base /= N;
		avgBlowL_base /= N;
		
		// (b) +Flat Vicious Stance (+609) + % Death Whisper (x1.35) combined
		vicious20.applyEffects(atk, atk);
		deathWhisper3.applyEffects(atk, atk);
		final double critAdd = atk.calcStat(Stat.CRITICAL_DAMAGE_ADD, 0, tgtLow, null);
		final double critMul = atk.calcStat(Stat.CRITICAL_DAMAGE, 1, tgtLow, null);
		
		double avgCritL_both = 0, avgCritH_both = 0, avgBlowL_both = 0;
		for (int i = 0; i < N; i++)
		{
			avgCritL_both += Formulas.calcPhysDam(atk, tgtLow, null, (byte) 0, true, false);
			avgCritH_both += Formulas.calcPhysDam(atk, tgtHigh, null, (byte) 0, true, false);
			avgBlowL_both += Formulas.calcBlowDamage(atk, tgtLow, db, (byte) 0, false);
		}
		avgCritL_both /= N;
		avgCritH_both /= N;
		avgBlowL_both /= N;
		atk.getEffectList().stopAllEffects();
		
		// Independent expected formulas:
		// Auto crit: ((pAtk * 2 * critMul) + critAdd) * 77 / pDef  (NOTE: critAdd is NOT multiplied by critMul!)
		final double expCritL_both = (((pAtk * 2.0 * critMul) + critAdd) * 77.0) / pDefL;
		final double expCritH_both = (((pAtk * 2.0 * critMul) + critAdd) * 77.0) / pDefH;
		// Blow: (((pAtk + skPow) * critMul) + critAdd * 6) * 77 / pDefL
		final double expBlowL_both = ((((pAtk + skPow) * critMul) + (critAdd * 6.0)) * 77.0) / pDefL;
		
		check("MT15-023.crit_add_vs_mul_separation",
			(Math.abs(avgCritL_both - expCritL_both) / expCritL_both < 0.02)
				&& (Math.abs(avgCritH_both - expCritH_both) / expCritH_both < 0.02)
				&& (Math.abs(avgBlowL_both - expBlowL_both) / expBlowL_both < 0.02)
				&& (Math.abs((avgCritL_both / avgCritH_both) - (pDefH / pDefL)) < 0.04),
			String.format("critAdd=%.0f critMul=%.2f autoL=%.1f(exp %.1f) autoH=%.1f(exp %.1f) blowL=%.1f(exp %.1f) ratioPDef=%.3f(exp %.3f)",
				critAdd, critMul, avgCritL_both, expCritL_both, avgCritH_both, expCritH_both, avgBlowL_both, expBlowL_both,
				avgCritL_both / avgCritH_both, pDefH / pDefL));
	}
	
	// =========================================================================
	// MT15-024 (P1): Soulshot & positional buff (Focus Power 357) on Blow vs Auto
	// =========================================================================
	private static void testMT15_024_BlowSsAndPosBuffs() throws Exception
	{
		final Player atk = makePlayer("Atk24", PlayerClass.ADVENTURER, 78, -100, 0, 0, 0); // behind target
		final Monster tgt = makeMonster("Tgt24", 78, 500.0, 0, 0, 0, 0); // facing +X
		final Weapon dagger = findWeaponByType(WeaponType.DAGGER);
		equipInMemory(atk, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, dagger));
		final Skill db = SkillData.getInstance().getSkill(263, SkillData.getInstance().getMaxLevel(263));
		
		final int N = 2000;
		double avgBlowNoSs = 0, avgBlowSs = 0, avgAutoNormBase = 0;
		for (int i = 0; i < N; i++)
		{
			avgBlowNoSs += Formulas.calcBlowDamage(atk, tgt, db, (byte) 0, false);
			avgBlowSs += Formulas.calcBlowDamage(atk, tgt, db, (byte) 0, true);
			avgAutoNormBase += Formulas.calcPhysDam(atk, tgt, null, (byte) 0, false, false);
		}
		avgBlowNoSs /= N;
		avgBlowSs /= N;
		avgAutoNormBase /= N;
		
		// Apply Focus Power (357): behind critDmgPos = 1.6 -> Blow uses ((1.6-1)/2)+1 = 1.3; normal auto unaffected!
		final Skill focusPower = SkillData.getInstance().getSkill(357, 1);
		focusPower.applyEffects(atk, atk);
		double avgBlowFp = 0, avgAutoNormFp = 0;
		for (int i = 0; i < N; i++)
		{
			avgBlowFp += Formulas.calcBlowDamage(atk, tgt, db, (byte) 0, false);
			avgAutoNormFp += Formulas.calcPhysDam(atk, tgt, null, (byte) 0, false, false);
		}
		avgBlowFp /= N;
		avgAutoNormFp /= N;
		atk.getEffectList().stopAllEffects();
		
		final double pAtk = atk.getPAtk(tgt);
		final double skPow = db.getPower(false, true);
		final double expSsRatio = ((pAtk * 2.0) + (db.getSsBoost() > 0 ? skPow * db.getSsBoost() : skPow)) / (pAtk + skPow);
		final double obsSsRatio = avgBlowSs / avgBlowNoSs;
		final double obsFpBlowRatio = avgBlowFp / avgBlowNoSs;
		final double obsFpAutoRatio = avgAutoNormFp / avgAutoNormBase;
		
		check("MT15-024.blow_ss_and_pos_buff",
			(Math.abs(obsSsRatio - expSsRatio) < 0.02)
				&& (Math.abs(obsFpBlowRatio - 1.30) < 0.02)
				&& (Math.abs(obsFpAutoRatio - 1.00) < 0.02),
			String.format("ssBoost=%.2f ssRatio=%.3f(exp %.3f) FocusPowerBehind blowRatio=%.3f(exp 1.300) normalAutoRatio=%.3f(exp 1.000)",
				db.getSsBoost(), obsSsRatio, expSsRatio, obsFpBlowRatio, obsFpAutoRatio));
	}
	
	// =========================================================================
	// MT15-025 (P1): Critical buff XML config & abnormalType stacking
	// =========================================================================
	private static void testMT15_025_CritBuffConfigAndStacking() throws Exception
	{
		final Player p = makePlayer("Atk25", PlayerClass.ADVENTURER, 78, 0, 0, 0, 0);
		final Monster tgt = makeMonster("Tgt25", 78, 500.0, 100, 0, 0, 0);
		final Skill dw1 = SkillData.getInstance().getSkill(1242, 1);
		final Skill dw3 = SkillData.getInstance().getSkill(1242, 3);
		final Skill dof = SkillData.getInstance().getSkill(274, 1);
		final Skill fd = SkillData.getInstance().getSkill(355, 1);
		final Skill fp = SkillData.getInstance().getSkill(357, 1);
		
		// Death Whisper lv3 (1.35) + Dance of Fire (1.35) -> different abnormalTypes -> stack to 1.8225
		dw3.applyEffects(p, p);
		final double mDw3 = p.calcStat(Stat.CRITICAL_DAMAGE, 1, tgt, null);
		dof.applyEffects(p, p);
		final double mDw3Dof = p.calcStat(Stat.CRITICAL_DAMAGE, 1, tgt, null);
		
		// Focus Death + Focus Power share abnormalType FOCUS_DAGGER -> replace, do NOT stack
		fd.applyEffects(p, p);
		final boolean hasFdBefore = p.getEffectList().isAffectedBySkill(355);
		fp.applyEffects(p, p);
		final boolean hasFdAfter = p.getEffectList().isAffectedBySkill(355);
		final boolean hasFpAfter = p.getEffectList().isAffectedBySkill(357);
		p.getEffectList().stopAllEffects();
		
		check("MT15-025.crit_buff_config_and_stacking",
			(dw1.getAbnormalType() == AbnormalType.CRITICAL_DMG_UP)
				&& (dof.getAbnormalType() == AbnormalType.DANCE_OF_FIRE)
				&& (fd.getAbnormalType() == AbnormalType.FOCUS_DAGGER)
				&& (fp.getAbnormalType() == AbnormalType.FOCUS_DAGGER)
				&& (Math.abs(mDw3 - 1.35) < 0.001)
				&& (Math.abs(mDw3Dof - (1.35 * 1.35)) < 0.001)
				&& hasFdBefore && !hasFdAfter && hasFpAfter,
			String.format("DW3=%.3f DW3+DoF=%.4f(exp %.4f) FocusDagger replace: fdBefore=%b fdAfter=%b fpAfter=%b",
				mDw3, mDw3Dof, 1.35 * 1.35, hasFdBefore, hasFdAfter, hasFpAfter));
	}
	
	// =========================================================================
	// MT15-026 (P1): Shield 3 outcomes (fail/succeed/perfect), bow x3, crit x3, angle
	// =========================================================================
	private static void testMT15_026_ShieldThreeOutcomes() throws Exception
	{
		check("MT15-026.shield_rate_multipliers",
			(Formulas.getShieldRateMultiplier(false, false) == 1.0)
				&& (Formulas.getShieldRateMultiplier(true, false) == 3.0)
				&& (Formulas.getShieldRateMultiplier(false, true) == 3.0)
				&& (Formulas.getShieldRateMultiplier(true, true) == 9.0),
			"normal=1 bow=3 crit=3 bow+crit=9");
		
		final Player atk = makePlayer("Atk26", PlayerClass.GLADIATOR, 78, 100, 0, 0, 32768);
		final Player def = makePlayer("Def26", PlayerClass.PHOENIX_KNIGHT, 78, 0, 0, 0, 0); // facing +X
		final Weapon sword = findWeaponByType(WeaponType.SWORD);
		final Armor shield = findShield();
		equipInMemory(atk, Inventory.PAPERDOLL_RHAND, new Item(++_nextObjId, sword));
		equipInMemory(def, Inventory.PAPERDOLL_LHAND, new Item(++_nextObjId, shield));
		
		// Expected shldRate = SHIELD_RATE * DEXbonus
		final double shldRate = def.calcStat(Stat.SHIELD_RATE, 0, atk, null) * BaseStat.DEX.calcBonus(def);
		final int perfRate = PlayerConfig.ALT_PERFECT_SHLD_BLOCK;
		final int N = 20000;
		int cntFail = 0, cntSucc = 0, cntPerf = 0;
		for (int i = 0; i < N; i++)
		{
			final byte r = Formulas.calcShldUse(atk, def, null, false, false);
			if (r == Formulas.SHIELD_DEFENSE_FAILED)
			{
				cntFail++;
			}
			else if (r == Formulas.SHIELD_DEFENSE_SUCCEED)
			{
				cntSucc++;
			}
			else if (r == Formulas.SHIELD_DEFENSE_PERFECT_BLOCK)
			{
				cntPerf++;
			}
		}
		final double expPerfP = perfRate / 100.0;
		final double expSuccP = Math.max(0, (Math.min(100.0, shldRate) - perfRate) / 100.0);
		
		// From behind -> must ALWAYS return 0
		atk.setXYZ(-100, 0, 0);
		int behindBlocks = 0;
		for (int i = 0; i < 500; i++)
		{
			if (Formulas.calcShldUse(atk, def, null, false, false) != 0)
			{
				behindBlocks++;
			}
		}
		// Without shield -> must ALWAYS return 0
		atk.setXYZ(100, 0, 0);
		equipInMemory(def, Inventory.PAPERDOLL_LHAND, null);
		int noShieldBlocks = 0;
		for (int i = 0; i < 500; i++)
		{
			if (Formulas.calcShldUse(atk, def, null, false, false) != 0)
			{
				noShieldBlocks++;
			}
		}
		
		check("MT15-026.shield_three_outcomes_and_guards",
			(Math.abs((cntPerf / (double) N) - expPerfP) <= 4.5 * statSigma(N, expPerfP))
				&& (Math.abs((cntSucc / (double) N) - expSuccP) <= 4.5 * statSigma(N, expSuccP))
				&& (behindBlocks == 0) && (noShieldBlocks == 0),
			String.format("shldRate=%.2f perfCfg=%d%% obsPerf=%.4f(exp %.4f) obsSucc=%.4f(exp %.4f) behind=%d noShld=%d",
				shldRate, perfRate, cntPerf / (double) N, expPerfP, cntSucc / (double) N, expSuccP, behindBlocks, noShieldBlocks));
	}
	
	// =========================================================================
	// MT15-027 (P0): Inventory of active Cancel & NPC-cancel skills + Touch of Death
	// =========================================================================
	private static void testMT15_027_CancelInventory() throws Exception
	{
		final Skill cancel1056 = SkillData.getInstance().getSkill(1056, 12);
		final Skill tod342 = SkillData.getInstance().getSkill(342, 1);
		final Skill npc4094 = SkillData.getInstance().getSkill(4094, 12);
		final Skill boss4177 = SkillData.getInstance().getSkill(4177, 12);
		final Skill ssq4334 = SkillData.getInstance().getSkill(4334, 1);
		final Skill sailren5118 = SkillData.getInstance().getSkill(5118, 1);
		final Skill cleanse1409 = SkillData.getInstance().getSkill(1409, 1);
		
		check("MT15-027.cancel_skill_inventory",
			(cancel1056 != null) && (cancel1056.getPower() == 80.0) && (cancel1056.getReuseDelay() == 120000)
				&& (tod342 != null) && (tod342.getReuseDelay() == 600000)
				&& (npc4094 != null) && (boss4177 != null) && (ssq4334 != null)
				&& (sailren5118 != null) && (cleanse1409 != null),
			String.format("1056(pow=%.0f,reuse=%d) 342(reuse=%d) 4094=%s 4177=%s 4334=%s 5118=%s 1409=%s",
				cancel1056.getPower(), cancel1056.getReuseDelay(), tod342.getReuseDelay(),
				npc4094.getName(), boss4177.getName(), ssq4334.getName(), sailren5118.getName(), cleanse1409.getName()));
	}
	
	// =========================================================================
	// MT15-028 (P0): Probabilistic cancel: skill branch (1056) vs effect branch (342)
	// =========================================================================
	private static void testMT15_028_CancelProbabilisticBranches() throws Exception
	{
		final Player caster = makePlayer("Cas28", PlayerClass.ARCHMAGE, 78, 0, 0, 0, 0);
		final Player target = makePlayer("Tgt28", PlayerClass.ADVENTURER, 70, 100, 0, 0, 0);
		
		// Single stealable buff on target: Wind Walk lv2 (id 1204, magicLevel 30)
		final Skill ww2 = SkillData.getInstance().getSkill(1204, 2);
		ww2.applyEffects(caster, target);
		
		// Branch 1: Cancellation 1056 lv1 (magicLvl 48, power 80) vs lv12 (magicLvl 74, power 80) on target lv70
		// lv1: diff = 48 - 70 = -22 -> (2*-22 + 80 + 1/120) = 36.0083%
		// lv12: diff = 74 - 70 = +4 -> (2*4 + 80 + 1/120) = 88.0083 -> clamped 75%
		final Skill cancelLv1 = SkillData.getInstance().getSkill(1056, 1);
		final Skill cancelLv12 = SkillData.getInstance().getSkill(1056, 12);
		final int N = 15000;
		int remLv1 = 0, remLv12 = 0;
		for (int i = 0; i < N; i++)
		{
			if (!Formulas.calcCancelEffects(caster, target, cancelLv1, "buff", 5, 5).isEmpty())
			{
				remLv1++;
			}
			if (!Formulas.calcCancelEffects(caster, target, cancelLv12, "buff", 5, 5).isEmpty())
			{
				remLv12++;
			}
		}
		final double expLv1 = 0.360083;
		final double expLv12 = 0.75;
		
		// Branch 2: Touch of Death 342 (magicLvl 78, effect rate 80) uses diff = cancelMagicLvl - buff.getMagicLevel()
		// With rate=40 and low-lvl buff (magicLvl 30): diff = 78 - 30 = +48 -> clamped 75%
		// With rate=40 and high-lvl buff (Focus Death 355, magicLvl 78): diff = 78 - 78 = 0 -> 40.0083%
		final Skill tod = SkillData.getInstance().getSkill(342, 1);
		int remTodLowBuff = 0;
		for (int i = 0; i < N; i++)
		{
			if (!Formulas.calcCancelEffects(caster, target, tod, "buff", 40, 5).isEmpty())
			{
				remTodLowBuff++;
			}
		}
		target.getEffectList().stopAllEffects();
		final Skill highBuff = SkillData.getInstance().getSkill(355, 1); // magicLvl 78
		highBuff.applyEffects(target, target);
		int remTodHighBuff = 0;
		for (int i = 0; i < N; i++)
		{
			if (!Formulas.calcCancelEffects(caster, target, tod, "buff", 40, 5).isEmpty())
			{
				remTodHighBuff++;
			}
		}
		target.getEffectList().stopAllEffects();
		
		check("MT15-028.cancel_skill_vs_effect_branches",
			(Math.abs((remLv1 / (double) N) - expLv1) <= 4.5 * statSigma(N, expLv1))
				&& (Math.abs((remLv12 / (double) N) - expLv12) <= 4.5 * statSigma(N, expLv12))
				&& (Math.abs((remTodLowBuff / (double) N) - 0.75) <= 4.5 * statSigma(N, 0.75))
				&& (Math.abs((remTodHighBuff / (double) N) - 0.400083) <= 4.5 * statSigma(N, 0.400083)),
			String.format("1056_lv1=%.4f(exp %.4f) 1056_lv12=%.4f(exp %.4f) ToD_lowBuff=%.4f(exp 0.75) ToD_highBuff=%.4f(exp 0.4001)",
				remLv1 / (double) N, expLv1, remLv12 / (double) N, expLv12, remTodLowBuff / (double) N, remTodHighBuff / (double) N));
	}
	
	// =========================================================================
	// MT15-029 (P0): Cancel duration independence vs diffLevel/baseRate/vuln + clamp [25,75]
	// =========================================================================
	private static void testMT15_029_CancelDurationAndFormula() throws Exception
	{
		final int N = 15000;
		// Floor clamp (25%), mid (50.0083%), ceiling clamp (75%), and vuln scaling (0.5 -> 50% -> 25%)
		int cFloor = 0, cMid = 0, cCeil = 0, cVuln = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcCancelSuccess(-30, 50, 1.0))
			{
				cFloor++;
			}
			if (Formulas.calcCancelSuccess(0, 50, 1.0))
			{
				cMid++;
			}
			if (Formulas.calcCancelSuccess(20, 80, 1.0))
			{
				cCeil++;
			}
			if (Formulas.calcCancelSuccess(0, 60, 0.6)) // 60.0083 * 0.6 = 36.005%
			{
				cVuln++;
			}
		}
		
		// Verify BuffInfo remaining time does NOT change calcCancelEffects probability
		final Player caster = makePlayer("Cas29", PlayerClass.ARCHMAGE, 78, 0, 0, 0, 0);
		final Player target = makePlayer("Tgt29", PlayerClass.ADVENTURER, 70, 100, 0, 0, 0);
		final Skill cancelLv1 = SkillData.getInstance().getSkill(1056, 1); // exp 36.0083% on lv70
		final Skill ww2 = SkillData.getInstance().getSkill(1204, 2);
		ww2.applyEffects(caster, target);
		final BuffInfo bi = target.getEffectList().getBuffInfoBySkillId(1204);
		
		// Set abnormalTime to 10s vs 1190s
		final Field timeField = BuffInfo.class.getDeclaredField("_abnormalTime");
		timeField.setAccessible(true);
		timeField.setInt(bi, 10);
		int remShort = 0;
		for (int i = 0; i < N; i++)
		{
			if (!Formulas.calcCancelEffects(caster, target, cancelLv1, "buff", 5, 5).isEmpty())
			{
				remShort++;
			}
		}
		timeField.setInt(bi, 1190);
		int remLong = 0;
		for (int i = 0; i < N; i++)
		{
			if (!Formulas.calcCancelEffects(caster, target, cancelLv1, "buff", 5, 5).isEmpty())
			{
				remLong++;
			}
		}
		target.getEffectList().stopAllEffects();
		
		check("MT15-029.cancel_formula_clamps_and_duration_independence",
			(Math.abs((cFloor / (double) N) - 0.25) <= 4.5 * statSigma(N, 0.25))
				&& (Math.abs((cMid / (double) N) - 0.500083) <= 4.5 * statSigma(N, 0.500083))
				&& (Math.abs((cCeil / (double) N) - 0.75) <= 4.5 * statSigma(N, 0.75))
				&& (Math.abs((cVuln / (double) N) - 0.36005) <= 4.5 * statSigma(N, 0.36005))
				&& (Math.abs((remShort / (double) N) - 0.360083) <= 4.5 * statSigma(N, 0.360083))
				&& (Math.abs((remLong / (double) N) - 0.360083) <= 4.5 * statSigma(N, 0.360083)),
			String.format("floor=%.4f(0.25) mid=%.4f(0.5001) ceil=%.4f(0.75) vuln=%.4f(0.3601) short10s=%.4f long1190s=%.4f(both exp 0.3601)",
				cFloor / (double) N, cMid / (double) N, cCeil / (double) N, cVuln / (double) N, remShort / (double) N, remLong / (double) N));
	}
	
	// =========================================================================
	// MT15-030 (P0): Protected slots, toggles, buffs vs debuffs isolation
	// =========================================================================
	private static void testMT15_030_ProtectedSlotsAndCategories() throws Exception
	{
		final Player caster = makePlayer("Cas30", PlayerClass.ARCHMAGE, 78, 0, 0, 0, 0);
		final Player target = makePlayer("Tgt30", PlayerClass.ADVENTURER, 78, 100, 0, 0, 0);
		
		// Apply regular buffs (1204, 1040, 1068), dance (274), protected (1323 Noblesse, 1325 Fortune, 5182 BoP), toggle (312), debuff (1160 Slow)
		final int[] regularIds = { 1204, 1040, 1068, 274 };
		final int[] protectedIds = { 1323, 1325, 5182, 312 };
		final int debuffId = 1160;
		for (int id : regularIds)
		{
			SkillData.getInstance().getSkill(id, 1).applyEffects(caster, target);
		}
		for (int id : protectedIds)
		{
			SkillData.getInstance().getSkill(id, 1).applyEffects(caster, target);
		}
		target.getEffectList().add(new BuffInfo(caster, target, SkillData.getInstance().getSkill(debuffId, 1)));
		
		final Skill cancel1056 = SkillData.getInstance().getSkill(1056, 12);
		final Set<Integer> seenBuffSlot = new HashSet<>();
		boolean violatedProtected = false;
		for (int i = 0; i < 200; i++)
		{
			for (BuffInfo bi : Formulas.calcCancelEffects(caster, target, cancel1056, "buff", 5, 5))
			{
				final int sid = bi.getSkill().getId();
				seenBuffSlot.add(sid);
				if ((sid == 1323) || (sid == 1325) || (sid == 5182) || (sid == 312) || (sid == debuffId))
				{
					violatedProtected = true;
				}
			}
		}
		
		// Debuff slot (Cleanse 1409)
		final Skill cleanse1409 = SkillData.getInstance().getSkill(1409, 1);
		final List<BuffInfo> dispDebuffs = Formulas.calcCancelEffects(caster, target, cleanse1409, "debuff", 100, 10);
		final Set<Integer> seenDebuffSlot = new HashSet<>();
		for (BuffInfo bi : dispDebuffs)
		{
			seenDebuffSlot.add(bi.getSkill().getId());
		}
		target.getEffectList().stopAllEffects();
		
		check("MT15-030.protected_slots_and_categories",
			!violatedProtected
				&& seenBuffSlot.containsAll(Arrays.asList(1204, 1040, 1068, 274))
				&& (seenBuffSlot.size() == 4)
				&& (seenDebuffSlot.size() == 1) && seenDebuffSlot.contains(debuffId),
			"buffSlotCanceled=" + seenBuffSlot + " debuffSlotCanceled=" + seenDebuffSlot + " violatedProtected=" + violatedProtected);
	}
	
	// =========================================================================
	// MT15-031 (P1): Summon cleanse (4704 Cure of Seraphim, 1301 Servitor Blessing)
	// =========================================================================
	private static void testMT15_031_SummonCleanseIsolation() throws Exception
	{
		final Player caster = makePlayer("Cas31", PlayerClass.ELEMENTAL_MASTER, 78, 0, 0, 0, 0);
		final Player target = makePlayer("Tgt31", PlayerClass.ADVENTURER, 78, 100, 0, 0, 0);
		
		// Cure of Seraphim (4704 lv13, rate=100) dispels: SLEEP;ROOT_MAGICALLY;STUN;PARALYZE;SILENCE
		// Apply 1 allowed debuff (1069 Sleep -> SLEEP) + 1 disallowed debuff (1160 Slow -> SPEED_DOWN)
		final Skill sleep = SkillData.getInstance().getSkill(1069, SkillData.getInstance().getMaxLevel(1069));
		final Skill slow = SkillData.getInstance().getSkill(1160, 1);
		final Skill cureSeraphimMax = SkillData.getInstance().getSkill(4704, 13);
		
		target.getEffectList().add(new BuffInfo(caster, target, sleep));
		target.getEffectList().add(new BuffInfo(caster, target, slow));
		final boolean beforeSleep = target.getEffectList().isAffectedBySkill(1069);
		final boolean beforeSlow = target.getEffectList().isAffectedBySkill(1160);
		
		// Apply Cure of Seraphim lv13 (100% DispelBySlotProbability)
		cureSeraphimMax.applyEffects(caster, target);
		final boolean afterSleep = target.getEffectList().isAffectedBySkill(1069);
		final boolean afterSlow = target.getEffectList().isAffectedBySkill(1160);
		
		// Clean target with no debuffs -> must safely no-op without exception
		target.getEffectList().stopAllEffects();
		cureSeraphimMax.applyEffects(caster, target);
		final boolean emptySafe = target.getEffectList().getDebuffs().isEmpty();
		
		check("MT15-031.summon_cleanse_dispel_by_slot_isolation",
			beforeSleep && beforeSlow && !afterSleep && afterSlow && emptySafe,
			String.format("4704_lv13(rate=100): sleep %b->%b (dispelled), slow %b->%b (kept), emptySafe=%b",
				beforeSleep, afterSleep, beforeSlow, afterSlow, emptySafe));
	}
	
	// =========================================================================
	// MT15-032 (P0): Cancellation 1056 max=5 attempts vs removals & reuseDelay=120000
	// =========================================================================
	private static void testMT15_032_CancellationMaxAttemptsVsRemovals() throws Exception
	{
		final Player caster = makePlayer("Cas32", PlayerClass.ARCHMAGE, 78, 0, 0, 0, 0);
		final Player target = makePlayer("Tgt32", PlayerClass.ADVENTURER, 70, 100, 0, 0, 0);
		final Skill cancel12 = SkillData.getInstance().getSkill(1056, 12); // magicLvl 74, power 80, reuse 120000 -> 75% per examined buff
		
		// Apply 10 distinct stealable buffs + 3 protected buffs
		final int[] tenBuffs = { 1204, 1040, 1068, 1077, 1086, 1045, 1048, 1036, 1035, 1242 };
		for (int id : tenBuffs)
		{
			SkillData.getInstance().getSkill(id, 1).applyEffects(caster, target);
		}
		SkillData.getInstance().getSkill(1323, 1).applyEffects(caster, target);
		SkillData.getInstance().getSkill(1325, 1).applyEffects(caster, target);
		SkillData.getInstance().getSkill(5182, 1).applyEffects(caster, target);
		
		final int N = 5000;
		int maxSeen = 0;
		long totalRemoved = 0;
		int countExactly5 = 0;
		for (int i = 0; i < N; i++)
		{
			final List<BuffInfo> res = Formulas.calcCancelEffects(caster, target, cancel12, "buff", 5, 5);
			maxSeen = Math.max(maxSeen, res.size());
			totalRemoved += res.size();
			if (res.size() == 5)
			{
				countExactly5++;
			}
		}
		final double avgRemoved = totalRemoved / (double) N;
		// Because max=5 limits EXAMINED eligible buffs (protected buffs are continue-skipped!), expected avg = 5 * 0.75 = 3.75
		// (If max limited removals instead of attempts, avg on 10 buffs would be ~4.98!)
		final double expAvg = 5.0 * 0.75;
		target.getEffectList().stopAllEffects();
		
		check("MT15-032.cancellation_max_attempts_vs_removals",
			(cancel12.getReuseDelay() == 120000)
				&& (maxSeen <= 5)
				&& (Math.abs(avgRemoved - expAvg) < 0.08)
				&& (countExactly5 < N),
			String.format("reuse=%dms maxSeen=%d avgRemoved=%.3f(exp %.3f = 5*0.75) exact5=%d/%d",
				cancel12.getReuseDelay(), maxSeen, avgRemoved, expAvg, countExactly5, N));
	}
	
	// =========================================================================
	// MT15-033 (P1): EnchantSkillTreeData full continuity & SkillData cross-check
	// =========================================================================
	@SuppressWarnings("unchecked")
	private static void testMT15_033_EnchantSkillTreeContinuity() throws Exception
	{
		final Field f = EnchantSkillTreeData.class.getDeclaredField("_enchantSkillTrees");
		f.setAccessible(true);
		final List<EnchantSkillLearn> all = (List<EnchantSkillLearn>) f.get(EnchantSkillTreeData.getInstance());
		
		final Map<String, List<EnchantSkillLearn>> routes = new TreeMap<>();
		final List<String> errors = new ArrayList<>();
		int nonMonotonicCharLvlRates = 0;
		
		for (EnchantSkillLearn e : all)
		{
			final int id = e.getId();
			final int lvl = e.getLevel();
			final int base = e.getBaseLevel();
			final int minLvl = e.getMinSkillLevel();
			final Skill sk = SkillData.getInstance().getSkill(id, lvl);
			final int maxBase = SkillData.getInstance().getMaxLevel(id);
			
			if (sk == null)
			{
				errors.add("NULL_SKILL: id=" + id + " lvl=" + lvl);
			}
			if (base != maxBase)
			{
				errors.add("BASE_MISMATCH: id=" + id + " lvl=" + lvl + " base=" + base + " maxBase=" + maxBase);
			}
			final int route;
			if ((lvl >= 101) && (lvl <= 130))
			{
				route = 1;
			}
			else if ((lvl >= 141) && (lvl <= 170))
			{
				route = 2;
			}
			else
			{
				route = 0;
				errors.add("BAD_RANGE: id=" + id + " lvl=" + lvl);
			}
			if ((e.getSpCost() < 0) || (e.getExp() < 0))
			{
				errors.add("NEG_COST: id=" + id + " lvl=" + lvl);
			}
			final byte[] rates = new byte[5];
			final String[] rNames = { "_rate76", "_rate77", "_rate78", "_rate79", "_rate80" };
			for (int ri = 0; ri < 5; ri++)
			{
				final Field rf = EnchantSkillLearn.class.getDeclaredField(rNames[ri]);
				rf.setAccessible(true);
				rates[ri] = rf.getByte(e);
			}
			for (byte r : rates)
			{
				if ((r < 0) || (r > 100))
				{
					errors.add("BAD_RATE: id=" + id + " lvl=" + lvl + " rate=" + r);
				}
			}
			if (!((rates[0] <= rates[1]) && (rates[1] <= rates[2]) && (rates[2] <= rates[3]) && (rates[3] <= rates[4])))
			{
				nonMonotonicCharLvlRates++;
			}
			routes.computeIfAbsent(id + ":R" + route, k -> new ArrayList<>()).add(e);
		}
		
		for (Map.Entry<String, List<EnchantSkillLearn>> entry : routes.entrySet())
		{
			final List<EnchantSkillLearn> list = entry.getValue();
			list.sort((a, b) -> Integer.compare(a.getLevel(), b.getLevel()));
			for (int i = 0; i < list.size(); i++)
			{
				final EnchantSkillLearn cur = list.get(i);
				final int expMin = (i == 0) ? cur.getBaseLevel() : list.get(i - 1).getLevel();
				if (cur.getMinSkillLevel() != expMin)
				{
					errors.add("CHAIN_BREAK: " + entry.getKey() + " lvl=" + cur.getLevel() + " min=" + cur.getMinSkillLevel() + " exp=" + expMin);
				}
				if ((i > 0) && (cur.getLevel() != (list.get(i - 1).getLevel() + 1)))
				{
					errors.add("RANK_GAP: " + entry.getKey() + " lvl=" + cur.getLevel());
				}
			}
		}
		
		check("MT15-033.enchant_skill_tree_continuity",
			errors.isEmpty(),
			String.format("totalRows=%d routes=%d structuralErrors=%d retailNonMonotonicRateRows=%d%s",
				all.size(), routes.size(), errors.size(), nonMonotonicCharLvlRates,
				errors.isEmpty() ? "" : " firstErrors=" + errors.subList(0, Math.min(8, errors.size()))));
	}
	
	public static void main(String[] args) throws Exception
	{
		ServerConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeneralConfig.load();
		GeoEngineConfig.load();
		ClassBalanceConfig.load();
		CancelReturnConfig.load();
		GeoEngineConfig.PATHFINDING = 0;
		GeneralConfig.GRIDS_ALWAYS_ON = true;
		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		CategoryData.getInstance();
		EffectHandler.getInstance().executeScript();
		EnchantSkillTreeData.getInstance();
		SkillData.getInstance();
		ItemData.getInstance();
		HitConditionBonusData.getInstance();
		SkillTreeData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		NpcData.getInstance();
		
		try
		{
			System.out.println("=== Stage 15.2 Combat, Crits, Blow, Shield & Cancel Verification (MT15-018 .. MT15-033) ===");
			testMT15_018_PosHeightCritVsHit();
			testMT15_019_WeaponCritCategories();
			testMT15_020_DexNonlinearAndBuffs();
			testMT15_021_BlowSixIdsSectorsWeaponLethal();
			testMT15_022_DamagePathsAndShield();
			testMT15_023_CritAddVsMulSeparation();
			testMT15_024_BlowSsAndPosBuffs();
			testMT15_025_CritBuffConfigAndStacking();
			testMT15_026_ShieldThreeOutcomes();
			testMT15_027_CancelInventory();
			testMT15_028_CancelProbabilisticBranches();
			testMT15_029_CancelDurationAndFormula();
			testMT15_030_ProtectedSlotsAndCategories();
			testMT15_031_SummonCleanseIsolation();
			testMT15_032_CancellationMaxAttemptsVsRemovals();
			testMT15_033_EnchantSkillTreeContinuity();
			System.out.println("=== SUMMARY: passed=" + _passed + ", failed=" + _failed + " ===");
		}
		finally
		{
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
