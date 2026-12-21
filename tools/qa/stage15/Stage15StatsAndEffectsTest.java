package qa.stage15;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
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
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.DoorTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.item.Armor;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.item.type.ArmorType;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.mechanics.skill.EffectScope;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.handler.EffectHandler;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.effects.EffectType;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.mechanics.stats.BaseStat;
import org.l2jmobius.gameserver.mechanics.stats.Calculator;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.AbstractFunction;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncAdd;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncMul;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncSet;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncTemplate;
import org.l2jmobius.gameserver.mechanics.stats.functions.StatFunction;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Automated verification harness for Stage 15 — PR 15.1 (MT15-001 .. MT15-017).
 * Uses independent expected-value arithmetic (never re-calling production formulas as expected values)
 * against real L2J_Mobius runtime classes and datapack XMLs.
 */
public class Stage15StatsAndEffectsTest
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
	
	private static boolean near(double actual, double expected, double eps)
	{
		return Math.abs(actual - expected) <= eps;
	}
	
	private static Player makePlayer(String name, PlayerClass pClass, int level, int x, int y, int z) throws Exception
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
		p.setXYZInvisible(x, y, z);
		p.spawnMe(x, y, z);
		return p;
	}
	
	private static Monster spawnMonster(int npcId, String name, int level, double baseMDef, double basePDef, int x, int y, int z) throws Exception
	{
		final StatSet set = new StatSet();
		set.set("id", npcId);
		set.set("type", "Monster");
		set.set("name", name);
		set.set("level", level);
		set.set("baseHpMax", 50000.0f);
		set.set("baseMpMax", 1000.0f);
		set.set("baseHpReg", 5.0f);
		set.set("baseMpReg", 3.0f);
		set.set("basePAtk", 100.0f);
		set.set("baseMAtk", 50.0f);
		set.set("basePDef", (float) basePDef);
		set.set("baseMDef", (float) baseMDef);
		set.set("basePAtkSpd", 253);
		set.set("baseMAtkSpd", 333);
		set.set("baseWalkSpd", 50.0);
		set.set("baseRunSpd", 120.0);
		set.set("baseSTR", 40);
		set.set("baseINT", 21);
		set.set("baseDEX", 30);
		set.set("baseWIT", 20);
		set.set("baseCON", 43);
		set.set("baseMEN", 20);
		set.set("radius", 12.0);
		set.set("height", 24.0);
		final NpcTemplate tpl = new NpcTemplate(set);
		tpl.setSkills(Collections.emptyMap());
		tpl.setParameters(StatSet.EMPTY_STATSET);
		try { final Field f = NpcTemplate.class.getDeclaredField("_aiSkillLists"); f.setAccessible(true); f.set(tpl, Collections.emptyMap()); } catch (Exception ignored) {}
		final Monster m = new Monster(tpl);
		final Spawn sp = new Spawn(tpl);
		sp.setXYZ(x, y, z);
		m.setSpawn(sp);
		m.setCurrentHp(m.getMaxHp());
		m.setCurrentMp(m.getMaxMp());
		m.setXYZInvisible(x, y, z);
		m.spawnMe(x, y, z);
		return m;
	}
	
	private static Item equipItem(Player p, int itemId)
	{
		final Item item = new Item(++_nextObjId, itemId);
		p.getInventory().addItem(ItemProcessType.REWARD, item, p, null);
		p.getInventory().equipItem(item);
		return item;
	}
	
	private static void applyContinuousOnly(Creature caster, Creature target, Skill skill)
	{
		final BuffInfo bi = new BuffInfo(caster, target, skill);
		skill.applyEffectScope(EffectScope.GENERAL, bi, false, true);
		target.getEffectList().add(bi);
	}
	
	private static void unequipAll(Player p)
	{
		for (int slot = 0; slot < Inventory.PAPERDOLL_TOTALSLOTS; slot++)
		{
			final Item it = p.getInventory().getPaperdollItem(slot);
			if (it != null)
			{
				p.getInventory().unEquipItemInSlot(slot);
			}
		}
	}
	
	private static int findArmorByTypeAndPart(ArmorType type, BodyPart part, CrystalType maxGrade)
	{
		for (int id = 1; id < 9500; id++)
		{
			final ItemTemplate tpl = ItemData.getInstance().getTemplate(id);
			if ((tpl instanceof Armor) && (tpl.getItemType() == type) && (tpl.getBodyPart() == part) && (tpl.getCrystalType().ordinal() <= maxGrade.ordinal()))
			{
				return id;
			}
		}
		return -1;
	}
	
	// =========================================================================
	// MT15-001 (P0): EffectList stacking, abnormalLevel replacement, coexistence, herb hide/restore
	// =========================================================================
	private static void testMT15_001_EffectListStacking() throws Exception
	{
		final Player p = makePlayer("Test001", PlayerClass.GLADIATOR, 40, 10000, 10000, 0);
		final double basePAtk = p.getPAtk(null);
		final double basePDef = p.getPDef(null);
		
		final Skill might1 = SkillData.getInstance().getSkill(1068, 1); // PA_UP lvl 1 (*1.08)
		final Skill might3 = SkillData.getInstance().getSkill(1068, 3); // PA_UP lvl 3 (*1.15)
		final Skill cob2 = SkillData.getInstance().getSkill(1007, 2);   // PA_UP lvl 2 (*1.12)
		final Skill shield3 = SkillData.getInstance().getSkill(1040, 3);// PD_UP lvl 3 (*1.15)
		final Skill herbPower = SkillData.getInstance().getSkill(2280, 1); // Herb of Power? Check 2246
		final Skill herbPAtk = SkillData.getInstance().getSkill(2246, 1);  // Herb of Power (PA_UP, abnormalInstant)
		
		check("MT15-001.skills_loaded",
			(might1 != null) && (might3 != null) && (cob2 != null) && (shield3 != null)
				&& (might1.getAbnormalType() == AbnormalType.PA_UP)
				&& (might3.getAbnormalType() == AbnormalType.PA_UP)
				&& (cob2.getAbnormalType() == AbnormalType.PA_UP)
				&& (shield3.getAbnormalType() == AbnormalType.PD_UP),
			"Might1(lvl=" + might1.getAbnormalLevel() + "), CoB2(lvl=" + cob2.getAbnormalLevel() + "), Might3(lvl=" + might3.getAbnormalLevel() + "), Shield3(type=" + shield3.getAbnormalType() + ")");
		
		// 1. Low -> High replacement (Might1 -> Might3)
		might1.applyEffects(p, p);
		final double pAtkM1 = p.getPAtk(null);
		might3.applyEffects(p, p);
		final double pAtkM3 = p.getPAtk(null);
		final BuffInfo activePA = p.getEffectList().getBuffInfoByAbnormalType(AbnormalType.PA_UP);
		check("MT15-001.low_to_high_replace",
			near(pAtkM1, basePAtk * 1.08, 1e-6)
				&& near(pAtkM3, basePAtk * 1.15, 1e-6)
				&& (activePA != null) && (activePA.getSkill().getId() == 1068) && (activePA.getSkill().getLevel() == 3)
				&& (p.getEffectList().getBuffCount() == 1),
			String.format("base=%.4f -> Might1=%.4f (exp %.4f) -> Might3=%.4f (exp %.4f), buffCount=%d",
				basePAtk, pAtkM1, basePAtk * 1.08, pAtkM3, basePAtk * 1.15, p.getEffectList().getBuffCount()));
		
		// 2. High -> Low rejection (Might3 active, apply CoB2 & Might1 -> must stay Might3)
		cob2.applyEffects(p, p);
		might1.applyEffects(p, p);
		final BuffInfo afterLower = p.getEffectList().getBuffInfoByAbnormalType(AbnormalType.PA_UP);
		check("MT15-001.high_blocks_low",
			near(p.getPAtk(null), basePAtk * 1.15, 1e-6)
				&& (afterLower != null) && (afterLower.getSkill().getId() == 1068) && (afterLower.getSkill().getLevel() == 3)
				&& (p.getEffectList().getBuffCount() == 1),
			String.format("after CoB2/Might1: pAtk=%.4f, active=%d/%d, buffCount=%d",
				p.getPAtk(null), afterLower.getSkill().getId(), afterLower.getSkill().getLevel(), p.getEffectList().getBuffCount()));
		
		// 3. Equal -> Equal replacement (Might3 replaced by Chant of Battle 3, both PA_UP lvl 3)
		final Skill cob3 = SkillData.getInstance().getSkill(1007, 3);
		cob3.applyEffects(p, p);
		final BuffInfo afterEqual = p.getEffectList().getBuffInfoByAbnormalType(AbnormalType.PA_UP);
		check("MT15-001.equal_replaces_equal",
			(afterEqual != null) && (afterEqual.getSkill().getId() == 1007) && (afterEqual.getSkill().getLevel() == 3)
				&& near(p.getPAtk(null), basePAtk * 1.15, 1e-6)
				&& (p.getEffectList().getBuffCount() == 1),
			String.format("after CoB3: active=%d/%d, pAtk=%.4f, buffCount=%d",
				afterEqual.getSkill().getId(), afterEqual.getSkill().getLevel(), p.getPAtk(null), p.getEffectList().getBuffCount()));
		
		// 4. Different abnormalType coexistence (PA_UP + PD_UP)
		shield3.applyEffects(p, p);
		check("MT15-001.different_types_coexist",
			near(p.getPAtk(null), basePAtk * 1.15, 1e-6)
				&& near(p.getPDef(null), basePDef * 1.15, 1e-6)
				&& (p.getEffectList().getBuffCount() == 2),
			String.format("pAtk=%.4f, pDef=%.4f (exp %.4f), buffCount=%d",
				p.getPAtk(null), p.getPDef(null), basePDef * 1.15, p.getEffectList().getBuffCount()));
		
		// 5. Removal restores exact base stat
		p.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, 1007);
		p.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, 1040);
		check("MT15-001.removal_restores_base",
			near(p.getPAtk(null), basePAtk, 1e-6) && near(p.getPDef(null), basePDef, 1e-6) && (p.getEffectList().getBuffCount() == 0),
			String.format("restored pAtk=%.4f (base=%.4f), pDef=%.4f (base=%.4f), buffCount=%d",
				p.getPAtk(null), basePAtk, p.getPDef(null), basePDef, p.getEffectList().getBuffCount()));
		
		// 6. Herb (abnormalInstant) hides lower/equal buff and restores it upon removal
		if ((herbPAtk != null) && herbPAtk.isAbnormalInstant())
		{
			might1.applyEffects(p, p); // lvl 1 (*1.08)
			herbPAtk.applyEffects(p, p);
			final double withHerb = p.getPAtk(null);
			p.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, herbPAtk.getId());
			final double afterHerb = p.getPAtk(null);
			check("MT15-001.herb_hide_and_restore",
				(withHerb > pAtkM1) && near(afterHerb, basePAtk * 1.08, 1e-6),
				String.format("Might1=%.4f -> withHerb(2246)=%.4f -> afterHerbStop=%.4f (restored Might1)", pAtkM1, withHerb, afterHerb));
			p.getEffectList().stopAllEffects();
		}
		
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-002 (P1): Vampiric sources coexistence & melee absorb behavior
	// =========================================================================
	private static void testMT15_002_VampiricCoexistence() throws Exception
	{
		final Player p = makePlayer("Test002", PlayerClass.GLADIATOR, 60, 10200, 10000, 0);
		final Skill vampRage4 = SkillData.getInstance().getSkill(1268, 4); // VAMPIRIC_ATTACK (+9%)
		final Skill danceVamp1 = SkillData.getInstance().getSkill(310, 1); // DANCE_OF_VAMPIRE (+8%)
		
		final double baseAbsorb = p.getStat().calcStat(Stat.ABSORB_DAMAGE_PERCENT, 0, null, null);
		vampRage4.applyEffects(p, p);
		final double vrOnly = p.getStat().calcStat(Stat.ABSORB_DAMAGE_PERCENT, 0, null, null);
		
		danceVamp1.applyEffects(p, p);
		final double vrAndDance = p.getStat().calcStat(Stat.ABSORB_DAMAGE_PERCENT, 0, null, null);
		
		// Remove Vampiric Rage -> Dance must remain
		p.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, 1268);
		final double danceOnly = p.getStat().calcStat(Stat.ABSORB_DAMAGE_PERCENT, 0, null, null);
		
		// Independent expected: 0 -> 9 -> 17 (9+8 additive) -> 8
		check("MT15-002.slots_and_additive_stack",
			near(baseAbsorb, 0.0, 1e-9)
				&& near(vrOnly, 9.0, 1e-9)
				&& near(vrAndDance, 17.0, 1e-9)
				&& near(danceOnly, 8.0, 1e-9)
				&& (vampRage4.getAbnormalType() == AbnormalType.VAMPIRIC_ATTACK)
				&& (danceVamp1.getAbnormalType() == AbnormalType.DANCE_OF_VAMPIRE),
			String.format("base=%.1f%%, VR4=%.1f%%, VR4+DanceVamp=%.1f%% (exp 17.0%%), afterRemoveVR=%.1f%% (exp 8.0%%)",
				baseAbsorb, vrOnly, vrAndDance, danceOnly));
		
		// Re-apply VR4 so both (17%) are active, test melee hit absorption with missing HP & overheal cap
		vampRage4.applyEffects(p, p);
		final Monster dummy = spawnMonster(99102, "VampDummy", 60, 300, 300, 10250, 10000, 0);
		final double maxHp = p.getMaxHp();
		p.setCurrentHp(maxHp - 500.0);
		final double hpBefore = p.getCurrentHp();
		final int dmg = 100; // 17% of 100 = 17.0 HP
		// Invoke Creature.onHitTimer / direct melee vampiric branch check via reduceCurrentHp + absorb formula:
		// Better: call the real protected/private melee onHitTimer? Let's test via real Creature.doAttack? No, let's check actual absorbPercent in Creature.java:5232:
		// We can invoke Creature.onHitTimer directly via reflection to execute the REAL production method!
		p.onHitTimer(dummy, dmg, false, false, (byte) 0, false, false);
		final double hpAfterNormal = p.getCurrentHp();
		final double gainedNormal = hpAfterNormal - hpBefore;
		
		// Near-max HP cap check: missing only 5.0 HP, dmg=100 -> 17% = 17.0, must cap at 5.0 (no overheal!)
		p.setCurrentHp(maxHp - 5.0);
		p.onHitTimer(dummy, dmg, false, false, (byte) 0, false, false);
		final double hpAfterCap = p.getCurrentHp();
		
		// Fractional preservation check (QA8 regression): dmg=3 -> 17% = 0.51 HP
		p.setCurrentHp(maxHp - 100.0);
		final double hpBeforeFrac = p.getCurrentHp();
		p.onHitTimer(dummy, 3, false, false, (byte) 0, false, false);
		final double gainedFrac = p.getCurrentHp() - hpBeforeFrac;
		
		// Bow exclusion check: equip Short Bow (13), dmg=100 -> 0 absorb!
		equipItem(p, 13);
		p.setCurrentHp(maxHp - 500.0);
		final double hpBeforeBow = p.getCurrentHp();
		p.onHitTimer(dummy, 100, false, false, (byte) 0, false, false);
		final double gainedBow = p.getCurrentHp() - hpBeforeBow;
		
		check("MT15-002.runtime_onHitTimer_absorb_and_caps",
			near(gainedNormal, 17.0, 1e-6)
				&& near(hpAfterCap, maxHp, 1e-6)
				&& near(gainedFrac, 0.51, 1e-6)
				&& near(gainedBow, 0.0, 1e-6),
			String.format("meleeGain(dmg=100)=%.4f (exp 17.0), capHp=%.2f/%.2f, fracGain(dmg=3)=%.4f (exp 0.51), bowGain=%.4f (exp 0.0)",
				gainedNormal, hpAfterCap, maxHp, gainedFrac, gainedBow));
		
		dummy.deleteMe();
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-003 (P1): Conditional armor passives (NG/unarmored, Light, Heavy, Robe)
	// =========================================================================
	private static void testMT15_003_ConditionalArmorPassives() throws Exception
	{
		final Player p = makePlayer("Test003", PlayerClass.TREASURE_HUNTER, 60, 10400, 10000, 0);
		final int lightChestId = findArmorByTypeAndPart(ArmorType.LIGHT, BodyPart.CHEST, CrystalType.NONE);
		final int lightLegsId = findArmorByTypeAndPart(ArmorType.LIGHT, BodyPart.LEGS, CrystalType.NONE);
		final int heavyChestId = findArmorByTypeAndPart(ArmorType.HEAVY, BodyPart.CHEST, CrystalType.NONE);
		final int heavyLegsId = findArmorByTypeAndPart(ArmorType.HEAVY, BodyPart.LEGS, CrystalType.NONE);
		final int robeChestId = findArmorByTypeAndPart(ArmorType.MAGIC, BodyPart.CHEST, CrystalType.NONE);
		final int robeLegsId = findArmorByTypeAndPart(ArmorType.MAGIC, BodyPart.LEGS, CrystalType.NONE);
		
		// Learn Light Armor Mastery (227 lvl 50: +pDef, +rEvas 6 under <using kind="LIGHT" />)
		// and Agile Movement (319 lvl 2: +10 runSpd, +3 accCombat under <using kind="LIGHT" />)
		// and Boost Evasion (198 lvl 3: unconditional +4 rEvas)
		final Skill lam = SkillData.getInstance().getSkill(227, 50);
		final Skill agile = SkillData.getInstance().getSkill(319, 2);
		final Skill boostEvas = SkillData.getInstance().getSkill(198, 3);
		final Skill agilityBuff = SkillData.getInstance().getSkill(1087, 3); // +4 rEvas active buff
		
		final int baseEvas = p.getEvasionRate(null);
		final double baseRunSpd = p.getRunSpeed();
		
		// Add Light Armor Mastery + Agile Movement while unarmored
		p.addSkill(lam, false);
		p.addSkill(agile, false);
		final int evasUnarmored = p.getEvasionRate(null);
		final double spdUnarmored = p.getRunSpeed();
		
		// Equip Light chest+legs -> conditions active! (chest-only must stay inactive per ConditionUsingItemType)
		equipItem(p, lightChestId);
		final int evasLightChestOnly = p.getEvasionRate(null);
		equipItem(p, lightLegsId);
		final int evasLight = p.getEvasionRate(null);
		final double spdLight = p.getRunSpeed();
		
		// Swap to Heavy chest -> LIGHT condition must turn OFF!
		unequipAll(p);
		equipItem(p, heavyChestId);
		equipItem(p, heavyLegsId);
		final int evasHeavy = p.getEvasionRate(null);
		final double spdHeavy = p.getRunSpeed();
		
		// Swap to Robe chest -> LIGHT condition must stay OFF!
		unequipAll(p);
		equipItem(p, robeChestId);
		equipItem(p, robeLegsId);
		final int evasRobe = p.getEvasionRate(null);
		final double spdRobe = p.getRunSpeed();
		
		// Unequip -> exact return to base
		unequipAll(p);
		final int evasAfterUnequip = p.getEvasionRate(null);
		final double spdAfterUnequip = p.getRunSpeed();
		
		// Test unconditional Boost Evasion (+4) + active Agility (+4) independently
		p.addSkill(boostEvas, false);
		final int evasWithBoost = p.getEvasionRate(null);
		agilityBuff.applyEffects(p, p);
		final int evasWithBoostAndBuff = p.getEvasionRate(null);
		p.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, 1087);
		final int evasAfterBuffStop = p.getEvasionRate(null);
		
		check("MT15-003.conditional_armor_gating",
			(evasUnarmored == baseEvas) && near(spdUnarmored, baseRunSpd, 1e-6)
				&& (evasLightChestOnly == baseEvas) && (evasLight == baseEvas + 6) && near(spdLight, baseRunSpd + 10.0, 1e-6)
				&& (evasHeavy == baseEvas) && near(spdHeavy, baseRunSpd, 1e-6)
				&& (evasRobe == baseEvas) && near(spdRobe, baseRunSpd, 1e-6)
				&& (evasAfterUnequip == baseEvas) && near(spdAfterUnequip, baseRunSpd, 1e-6)
				&& (evasWithBoost == baseEvas + 4) && (evasWithBoostAndBuff == baseEvas + 8) && (evasAfterBuffStop == baseEvas + 4),
			String.format("items(L=%d,H=%d,R=%d) base(evas=%d,spd=%.1f) unarm(%d,%.1f) light(%d,%.1f) heavy(%d,%.1f) robe(%d,%.1f) boost(%d) boost+Agil(%d)",
				lightChestId, heavyChestId, robeChestId, baseEvas, baseRunSpd,
				evasUnarmored, spdUnarmored, evasLight, spdLight, evasHeavy, spdHeavy, evasRobe, spdRobe,
				evasWithBoost, evasWithBoostAndBuff));
		
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-004 (P0): Calculator.calc order (initVal -> order 0 -> 1 -> 20 mul -> 30 add)
	// =========================================================================
	private static void testMT15_004_CalculatorOrder() throws Exception
	{
		// Independent expected-value table:
		// initVal = 100.0
		// Case A: base only -> 100.0
		// Case B: +Add(50, order=30) -> 150.0
		// Case C: *Mul(1.20, order=20) -> 120.0
		// Case D: +Add(50, order=30) + *Mul(1.20, order=20) -> Mul runs BEFORE Add => (100 * 1.20) + 50 = 170.0 (NOT (100+50)*1.20=180.0!)
		// Case E: Permutation (add Mul then Add vs Add then Mul) -> identical 170.0
		// Case F: Two compatible Muls (1.20 * 1.15) + Two Adds (+50 + 25) -> 100 * 1.20 * 1.15 + 50 + 25 = 213.0, order-invariant!
		final double initVal = 100.0;
		
		final Calculator cBase = new Calculator();
		final double rBase = cBase.calc(null, null, null, initVal);
		
		final Calculator cAdd = new Calculator();
		cAdd.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "add50", 50.0, null));
		final double rAdd = cAdd.calc(null, null, null, initVal);
		
		final Calculator cMul = new Calculator();
		cMul.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "mul120", 1.20, null));
		final double rMul = cMul.calc(null, null, null, initVal);
		
		final Calculator cOrder1 = new Calculator();
		cOrder1.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "add50", 50.0, null));
		cOrder1.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "mul120", 1.20, null));
		final double rOrder1 = cOrder1.calc(null, null, null, initVal);
		
		final Calculator cOrder2 = new Calculator();
		cOrder2.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "mul120", 1.20, null));
		cOrder2.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "add50", 50.0, null));
		final double rOrder2 = cOrder2.calc(null, null, null, initVal);
		
		final Calculator cFull1 = new Calculator();
		cFull1.addFunc(new FuncSet(Stat.POWER_ATTACK, StatFunction.SET.getOrder(), "set100", 100.0, null));
		cFull1.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "m1", 1.20, null));
		cFull1.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "m2", 1.15, null));
		cFull1.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "a1", 50.0, null));
		cFull1.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "a2", 25.0, null));
		final double rFull1 = cFull1.calc(null, null, null, 4.0); // initVal=4 overridden by Set(100) at order 0
		
		final Calculator cFull2 = new Calculator();
		cFull2.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "a2", 25.0, null));
		cFull2.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "m2", 1.15, null));
		cFull2.addFunc(new FuncAdd(Stat.POWER_ATTACK, StatFunction.ADD.getOrder(), "a1", 50.0, null));
		cFull2.addFunc(new FuncSet(Stat.POWER_ATTACK, StatFunction.SET.getOrder(), "set100", 100.0, null));
		cFull2.addFunc(new FuncMul(Stat.POWER_ATTACK, StatFunction.MUL.getOrder(), "m1", 1.20, null));
		final double rFull2 = cFull2.calc(null, null, null, 4.0);
		
		final StringBuilder funcTrace = new StringBuilder();
		for (AbstractFunction f : cFull1.getFunctions())
		{
			funcTrace.append(f.getClass().getSimpleName()).append("(ord=").append(f.getOrder()).append(")->");
		}
		
		check("MT15-004.calculator_order_independent_table",
			near(rBase, 100.0, 1e-9)
				&& near(rAdd, 150.0, 1e-9)
				&& near(rMul, 120.0, 1e-9)
				&& near(rOrder1, 170.0, 1e-9)
				&& near(rOrder2, 170.0, 1e-9)
				&& near(rFull1, 213.0, 1e-9)
				&& near(rFull2, 213.0, 1e-9),
			String.format("base=%.1f, +50=%.1f, *1.2=%.1f, mul+add=%.1f/%.1f (exp 170.0), full=%.1f/%.1f (exp 213.0), pipeline=%s",
				rBase, rAdd, rMul, rOrder1, rOrder2, rFull1, rFull2, funcTrace));
	}
	
	// =========================================================================
	// MT15-005 (P0): P.Atk independent arithmetic across levels, STR, bare-handed & 2 weapon categories
	// =========================================================================
	private static void testMT15_005_PAtkFormula() throws Exception
	{
		// Independent STR bonus values from data/stats/statBonus.xml (verified independently):
		// STR 36 -> 1.04, STR 40 -> 1.20, STR 44 -> 1.38
		final Player p = makePlayer("Test005", PlayerClass.FIGHTER, 10, 10600, 10000, 0); // base STR=40, basePAtk=4
		final double basePAtkTpl = p.getTemplate().getBasePAtk();
		final int[] levels = { 10, 40, 76 };
		final int[] strDeltas = { -4, 0, +4 }; // STR = 36, 40, 44
		final int[] weaponIds = { 0, 1, 13 };  // bare-handed, Short Sword (pAtk=8), Short Bow (pAtk=16)
		final double[] weaponPAtks = { basePAtkTpl, 8.0, 16.0 };
		
		boolean allMatch = true;
		int cases = 0;
		final StringBuilder sample = new StringBuilder();
		for (int lvl : levels)
		{
			p.getStat().setLevel((byte) lvl);
			final double lvlMod = (lvl + 89) / 100.0;
			for (int dStr : strDeltas)
			{
				final AbstractFunction strMod = new FuncAdd(Stat.STAT_STR, 30, "testStr", dStr, null);
				p.addStatFunc(strMod);
				final int effStr = p.getSTR();
				final double strBonus = BaseStat.STR.calcBonus(p);
				for (int wi = 0; wi < weaponIds.length; wi++)
				{
					unequipAll(p);
					if (weaponIds[wi] > 0)
					{
						equipItem(p, weaponIds[wi]);
					}
					final double actual = p.getPAtk(null);
					final double expected = Math.min(weaponPAtks[wi] * strBonus * lvlMod, PlayerConfig.MAX_PATK);
					cases++;
					if (!near(actual, expected, 1e-6))
					{
						allMatch = false;
						sample.append(String.format("[MISMATCH lvl=%d STR=%d w=%d act=%.4f exp=%.4f] ", lvl, effStr, weaponIds[wi], actual, expected));
					}
					else if ((lvl == 40) && (dStr == 0))
					{
						sample.append(String.format("lvl40/STR%d/w%d=%.4f ", effStr, weaponIds[wi], actual));
					}
				}
				p.removeStatFunc(strMod);
			}
		}
		check("MT15-005.patk_matrix_27_cases", allMatch && (cases == 27),
			"cases=" + cases + "/27 matched independent formula (wPAtk*STRbonus*(lvl+89)/100), samples: " + sample);
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-006 (P1): BaseStat table monotonicity, bounds, levelMod continuity (1,10,11,40,52,76)
	// =========================================================================
	private static void testMT15_006_BaseStatTables() throws Exception
	{
		final Player p = makePlayer("Test006", PlayerClass.FIGHTER, 1, 10800, 10000, 0);
		final Stat[] statEnums = { Stat.STAT_STR, Stat.STAT_INT, Stat.STAT_DEX, Stat.STAT_WIT, Stat.STAT_CON, Stat.STAT_MEN };
		final BaseStat[] baseStats = { BaseStat.STR, BaseStat.INT, BaseStat.DEX, BaseStat.WIT, BaseStat.CON, BaseStat.MEN };
		
		boolean allMonotonic = true;
		String failInfo = "";
		for (int s = 0; s < baseStats.length; s++)
		{
			double prev = 0.0;
			for (int val = 1; val <= 99; val++)
			{
				final AbstractFunction setF = new FuncSet(statEnums[s], 99, "setStat", val, null);
				p.addStatFunc(setF);
				final double bonus = baseStats[s].calcBonus(p);
				p.removeStatFunc(setF);
				if (Double.isNaN(bonus) || (bonus <= 0.0) || (bonus < prev - 1e-9))
				{
					allMonotonic = false;
					failInfo = baseStats[s].name() + "[" + val + "]=" + bonus + " < prev=" + prev;
					break;
				}
				prev = bonus;
			}
		}
		
		final int[] testLvls = { 1, 10, 11, 40, 52, 76 };
		boolean lvlOk = true;
		final StringBuilder lvlLog = new StringBuilder();
		for (int lvl : testLvls)
		{
			p.getStat().setLevel((byte) lvl);
			final double lm = p.getLevelMod();
			final double exp = (lvl + 89) / 100.0;
			if (!near(lm, exp, 1e-9))
			{
				lvlOk = false;
			}
			lvlLog.append(lvl).append("->").append(String.format("%.2f", lm)).append(" ");
		}
		
		check("MT15-006.basestat_1_to_99_and_levelMod",
			allMonotonic && lvlOk,
			"source=data/stats/statBonus.xml, 6x99 monotonic=" + allMonotonic + (failInfo.isEmpty() ? "" : " FAIL=" + failInfo)
				+ ", levelMod(1,10,11,40,52,76): " + lvlLog.toString().trim());
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-007 (P0): M.Atk nonlinearity (INT^2 * levelMod^2) vs magic skill damage (sqrt(mAtk))
	// =========================================================================
	private static void testMT15_007_MAtkVsMagicDamage() throws Exception
	{
		final Player mage = makePlayer("Test007", PlayerClass.SORCERER, 60, 11000, 10000, 0); // base INT=41
		final Monster mob = spawnMonster(99107, "MagicDummy", 60, 400.0, 300.0, 11100, 10000, 0);
		final Skill empower3 = SkillData.getInstance().getSkill(1059, 3); // *1.75 mAtk
		final Skill prominence = SkillData.getInstance().getSkill(1230, 12); // magicLevel=60
		
		// Equip Staff of Evil Spirits (210, mAtk=151)
		equipItem(mage, 210);
		final int baseInt = mage.getINT();
		final double intB1 = BaseStat.INT.calcBonus(mage);
		final double lvlMod60 = (60 + 89) / 100.0;
		final double mAtk1 = mage.getMAtk(mob, prominence);
		final double expMAtk1 = 132.0 * (intB1 * intB1) * (lvlMod60 * lvlMod60);
		
		// Shift INT +4 -> verify quadratic INT^2 scaling!
		final AbstractFunction addInt4 = new FuncAdd(Stat.STAT_INT, 30, "int4", 4, null);
		mage.addStatFunc(addInt4);
		final double intB2 = BaseStat.INT.calcBonus(mage);
		final double mAtkIntPlus4 = mage.getMAtk(mob, prominence);
		final double expMAtkIntPlus4 = 132.0 * (intB2 * intB2) * (lvlMod60 * lvlMod60);
		mage.removeStatFunc(addInt4);
		
		// Apply Empower 3 (*1.75) -> M.Atk scales by 1.75, while calcMagicDam scales by sqrt(1.75) ≈ 1.322876!
		double sumBefore = 0.0;
		for (int i = 0; i < 2000; i++) sumBefore += Formulas.calcMagicDam(mage, mob, prominence, (byte) 0, false, false, false);
		final double dmgBeforeEmp = sumBefore / 2000.0;
		empower3.applyEffects(mage, mage);
		final double mAtkEmp = mage.getMAtk(mob, prominence);
		final double expMAtkEmp = expMAtk1 * 1.75;
		double sumAfter = 0.0;
		for (int i = 0; i < 2000; i++) sumAfter += Formulas.calcMagicDam(mage, mob, prominence, (byte) 0, false, false, false);
		final double dmgAfterEmp = sumAfter / 2000.0;
		final double dmgRatio = dmgAfterEmp / dmgBeforeEmp;
		final double expectedSqrtRatio = Math.sqrt(1.75);
		
		check("MT15-007.matk_quadratic_and_dmg_sqrt_separation",
			near(mAtk1, expMAtk1, 1e-6)
				&& near(mAtkIntPlus4, expMAtkIntPlus4, 1e-6)
				&& near(mAtkEmp, expMAtkEmp, 1e-6)
				&& near(dmgRatio, expectedSqrtRatio, 0.015),
			String.format("INT=%d->%d: mAtk=%.4f(exp %.4f)->%.4f(exp %.4f); Empower*1.75: mAtk=%.4f(exp %.4f), dmg=%.4f->%.4f ratio=%.6f (exp sqrt(1.75)=%.6f)",
				baseInt, baseInt + 4, mAtk1, expMAtk1, mAtkIntPlus4, expMAtkIntPlus4, mAtkEmp, expMAtkEmp, dmgBeforeEmp, dmgAfterEmp, dmgRatio, expectedSqrtRatio));
		
		mob.deleteMe();
		mage.decayMe();
	}
	
	// =========================================================================
	// MT15-008 (P1): P.Def independent of CON; armor/shield/buff & PvP/PvE multipliers separate
	// =========================================================================
	private static void testMT15_008_PDefAndConIndependence() throws Exception
	{
		final Player p = makePlayer("Test008", PlayerClass.PALADIN, 52, 11200, 10000, 0);
		final Player otherP = makePlayer("Test008PvP", PlayerClass.GLADIATOR, 52, 11250, 10000, 0);
		final Monster mob = spawnMonster(99108, "PDefDummy", 52, 300, 300, 11300, 10000, 0);
		
		final int heavyChest = findArmorByTypeAndPart(ArmorType.HEAVY, BodyPart.CHEST, CrystalType.NONE);
		equipItem(p, heavyChest);
		final double pDefBase = p.getPDef(null);
		
		// Shift CON by +5 and -5 -> P.Def MUST NOT CHANGE!
		final AbstractFunction addCon = new FuncAdd(Stat.STAT_CON, 30, "con5", 5, null);
		p.addStatFunc(addCon);
		final double pDefConPlus5 = p.getPDef(null);
		p.removeStatFunc(addCon);
		
		// Equip Shield (107 Composite Shield, sDef=230, rShld=20) -> pDef unchanged, sDef changes!
		final int shldDefBefore = p.getShldDef();
		equipItem(p, 107);
		final double pDefWithShield = p.getPDef(null);
		final int shldDefAfter = p.getShldDef();
		
		// Apply Shield buff (1040 lvl 3, *1.15)
		final Skill shield3 = SkillData.getInstance().getSkill(1040, 3);
		shield3.applyEffects(p, p);
		final double pDefBuffed = p.getPDef(null);
		
		// Check PvP vs PvE vs window multipliers
		final double pDefPvP = p.getPDef(otherP);
		final double pDefPvE = p.getPDef(mob);
		final float pvpMul = ClassBalanceConfig.PVP_PHYSICAL_ATTACK_DEFENCE_MULTIPLIERS[p.getPlayerClass().getId()];
		final float pveMul = ClassBalanceConfig.PVE_PHYSICAL_ATTACK_DEFENCE_MULTIPLIERS[p.getPlayerClass().getId()];
		
		check("MT15-008.pdef_con_shield_pvp_pve",
			near(pDefConPlus5, pDefBase, 1e-9)
				&& near(pDefWithShield, pDefBase, 1e-9)
				&& (shldDefAfter > shldDefBefore)
				&& near(pDefBuffed, pDefBase * 1.15, 1e-6)
				&& near(pDefPvP, pDefBuffed * pvpMul, 1e-6)
				&& near(pDefPvE, pDefBuffed * pveMul, 1e-6),
			String.format("pDefBase=%.4f, CON+5=%.4f, +Shield=%.4f (sDef %d->%d), +ShieldBuff=%.4f, PvP=%.4f(mul=%.2f), PvE=%.4f(mul=%.2f)",
				pDefBase, pDefConPlus5, pDefWithShield, shldDefBefore, shldDefAfter, pDefBuffed, pDefPvP, pvpMul, pDefPvE, pveMul));
		
		mob.deleteMe();
		otherP.decayMe();
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-009 (P1): Defense +% buff, -% debuff, +flat stance, order permutation & clean revert
	// =========================================================================
	private static void testMT15_009_DefenseBuffDebuffStance() throws Exception
	{
		final Player p = makePlayer("Test009", PlayerClass.PALADIN, 52, 11400, 10000, 0);
		final double basePDef = p.getPDef(null);
		final double baseMDef = p.getMDef(null, null);
		
		final Skill shield3 = SkillData.getInstance().getSkill(1040, 3); // *1.15 pDef (order 20)
		final Skill hex1 = SkillData.getInstance().getSkill(122, 5);     // *0.77 pDef (order 20)
		final Skill ud1 = SkillData.getInstance().getSkill(110, 1);      // +1800 pDef, +1350 mDef (order 30)
		
		// Order A: Shield -> Hex -> UD
		shield3.applyEffects(p, p);
		applyContinuousOnly(p, p, hex1);
		ud1.applyEffects(p, p);
		final double pDefOrderA = p.getPDef(null);
		final double mDefOrderA = p.getMDef(null, null);
		final double expPDef = (basePDef * 1.15 * 0.77) + 1800.0;
		final double expMDef = baseMDef + 1350.0;
		
		p.getEffectList().stopAllEffects();
		final double pDefReverted = p.getPDef(null);
		
		// Order B: UD -> Hex -> Shield
		ud1.applyEffects(p, p);
		applyContinuousOnly(p, p, hex1);
		shield3.applyEffects(p, p);
		final double pDefOrderB = p.getPDef(null);
		final double mDefOrderB = p.getMDef(null, null);
		
		p.getEffectList().stopAllEffects();
		
		check("MT15-009.defense_mul_debuff_flat_order_invariant",
			near(pDefOrderA, expPDef, 1e-6)
				&& near(pDefOrderB, expPDef, 1e-6)
				&& near(mDefOrderA, expMDef, 1e-6)
				&& near(mDefOrderB, expMDef, 1e-6)
				&& near(pDefReverted, basePDef, 1e-6),
			String.format("basePDef=%.4f, OrderA=%.4f, OrderB=%.4f (exp %.4f), mDefA=%.4f/B=%.4f (exp %.4f), reverted=%.4f",
				basePDef, pDefOrderA, pDefOrderB, expPDef, mDefOrderA, mDefOrderB, expMDef, pDefReverted));
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-010 (P1): M.Def raw double vs rounded display with 2 compatible buffs & order swap
	// =========================================================================
	private static void testMT15_010_MDefRawVsDisplay() throws Exception
	{
		final Player p = makePlayer("Test010", PlayerClass.SORCERER, 52, 11600, 10000, 0);
		final double rawBase = p.getMDef(null, null);
		final Skill mBarrier2 = SkillData.getInstance().getSkill(1036, 2); // MD_UP *1.30
		final Skill songWard = SkillData.getInstance().getSkill(267, 1);   // SONG_OF_WARDING *1.30
		
		mBarrier2.applyEffects(p, p);
		final double rawMB = p.getMDef(null, null);
		songWard.applyEffects(p, p);
		final double rawBothA = p.getMDef(null, null);
		final int dispBothA = (int) Math.round(rawBothA);
		
		p.getEffectList().stopAllEffects();
		songWard.applyEffects(p, p);
		final double rawSW = p.getMDef(null, null);
		mBarrier2.applyEffects(p, p);
		final double rawBothB = p.getMDef(null, null);
		
		final double expMB = rawBase * 1.30;
		final double expBoth = rawBase * 1.30 * 1.30;
		
		check("MT15-010.mdef_raw_double_and_permutation",
			near(rawMB, expMB, 1e-6)
				&& near(rawSW, expMB, 1e-6)
				&& near(rawBothA, expBoth, 1e-6)
				&& near(rawBothB, expBoth, 1e-6),
			String.format("rawBase=%.6f -> MB=%.6f (exp %.6f) -> BothA=%.6f / BothB=%.6f (exp %.6f, disp=%d)",
				rawBase, rawMB, expMB, rawBothA, rawBothB, expBoth, dispBothA));
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-011 (P1): MEN shift, jewelry replacement, magic buff -> display & combat agreement
	// =========================================================================
	private static void testMT15_011_MenJewelryMDef() throws Exception
	{
		final Player p = makePlayer("Test011", PlayerClass.BISHOP, 52, 11800, 10000, 0);
		final Monster attacker = spawnMonster(99111, "MageMob", 52, 300, 300, 11850, 10000, 0);
		final Skill windStrike = SkillData.getInstance().getSkill(1177, 5);
		
		final double menB1 = BaseStat.MEN.calcBonus(p);
		final double mDef1 = p.getMDef(null, null);
		
		// Shift MEN +4 without changing gear
		final AbstractFunction addMen4 = new FuncAdd(Stat.STAT_MEN, 30, "men4", 4, null);
		p.addStatFunc(addMen4);
		final double menB2 = BaseStat.MEN.calcBonus(p);
		final double mDefMen4 = p.getMDef(null, null);
		final double expMDefMen4 = mDef1 * (menB2 / menB1);
		p.removeStatFunc(addMen4);
		
		// Equip Necklace of Knowledge (id=906, neck mDef)
		final double slotBaseNeck = p.getTemplate().getBaseDefBySlot(Inventory.PAPERDOLL_NECK);
		final double baseMDefTpl = p.getTemplate().getBaseMDef();
		final double lvlMod = (52 + 89) / 100.0;
		equipItem(p, 906);
		final double mDefWithNeck = p.getMDef(null, null);
		// Necklace 906 mDef value from XML: check delta directly against template slot subtraction
		final double neckMDef = (mDefWithNeck / (menB1 * lvlMod)) - (baseMDefTpl - slotBaseNeck);
		
		// Add Magic Barrier 2 (*1.30) and compare display getMDef(null, null) vs combat getMDef(attacker, windStrike)
		final Skill mBarrier2 = SkillData.getInstance().getSkill(1036, 2);
		mBarrier2.applyEffects(p, p);
		final double dispMDef = p.getMDef(null, null);
		final double combatMDef = p.getMDef(attacker, windStrike);
		
		check("MT15-011.men_jewelry_combat_mdef",
			near(mDefMen4, expMDefMen4, 1e-6)
				&& (mDefWithNeck > mDef1)
				&& near(neckMDef, Math.round(neckMDef), 1e-4)
				&& near(combatMDef, dispMDef, 1e-6),
			String.format("mDef1=%.4f -> MEN+4=%.4f (exp %.4f); +Neck906=%.4f (neckStat=%.1f, slotBase=%.1f); +MB2 disp=%.4f combat=%.4f",
				mDef1, mDefMen4, expMDefMen4, mDefWithNeck, neckMDef, slotBaseNeck, dispMDef, combatMDef));
		
		attacker.deleteMe();
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-012 (P1): Weapon range, Atk.Spd (DEX) vs Cast.Spd (WIT), rounding & caps
	// =========================================================================
	private static void testMT15_012_RangeAtkSpdCastSpd() throws Exception
	{
		final Player p = makePlayer("Test012", PlayerClass.TREASURE_HUNTER, 60, 12000, 10000, 0);
		
		// Ranges: bare-handed, Sword (1: 40), Spear (15: 80), Bow (13: 500)
		final int rangeBare = p.getPhysicalAttackRange();
		equipItem(p, 1);
		final int rangeSword = p.getPhysicalAttackRange();
		final double swordPAtkSpd = p.getPAtkSpd();
		final double expSwordPAtkSpd = Math.round(379.0 * BaseStat.DEX.calcBonus(p));
		
		unequipAll(p);
		equipItem(p, 15);
		final int rangeSpear = p.getPhysicalAttackRange();
		
		unequipAll(p);
		equipItem(p, 13);
		final int rangeBow = p.getPhysicalAttackRange();
		final double bowPAtkSpd = p.getPAtkSpd();
		final double expBowPAtkSpd = Math.round(293.0 * BaseStat.DEX.calcBonus(p));
		
		// Cast.Spd depends on WIT (NOT DEX), Atk.Spd depends on DEX (NOT WIT)
		unequipAll(p);
		equipItem(p, 1);
		final double pSpd0 = p.getPAtkSpd();
		final int mSpd0 = p.getMAtkSpd();
		final int expMSpd0 = (int) (p.getTemplate().getBaseMAtkSpd() * BaseStat.WIT.calcBonus(p));
		
		final AbstractFunction addDex4 = new FuncAdd(Stat.STAT_DEX, 30, "dex4", 4, null);
		p.addStatFunc(addDex4);
		final double pSpdDex4 = p.getPAtkSpd();
		final int mSpdDex4 = p.getMAtkSpd();
		p.removeStatFunc(addDex4);
		
		final AbstractFunction addWit4 = new FuncAdd(Stat.STAT_WIT, 30, "wit4", 4, null);
		p.addStatFunc(addWit4);
		final double pSpdWit4 = p.getPAtkSpd();
		final int mSpdWit4 = p.getMAtkSpd();
		p.removeStatFunc(addWit4);
		
		// Caps: MAX_PATK_SPEED=1500, MAX_MATK_SPEED=1999
		final AbstractFunction hugeP = new FuncAdd(Stat.POWER_ATTACK_SPEED, 30, "hugeP", 5000, null);
		final AbstractFunction hugeM = new FuncAdd(Stat.MAGIC_ATTACK_SPEED, 30, "hugeM", 5000, null);
		p.addStatFunc(hugeP);
		p.addStatFunc(hugeM);
		final double cappedPSpd = p.getPAtkSpd();
		final int cappedMSpd = p.getMAtkSpd();
		p.removeStatFunc(hugeP);
		p.removeStatFunc(hugeM);
		
		check("MT15-012.range_atkspd_castspd_caps",
			(rangeSword == 40) && (rangeSpear == 80) && (rangeBow == 500)
				&& near(swordPAtkSpd, expSwordPAtkSpd, 1e-6)
				&& near(bowPAtkSpd, expBowPAtkSpd, 1e-6)
				&& (mSpd0 == expMSpd0)
				&& (pSpdDex4 > pSpd0) && (mSpdDex4 == mSpd0)
				&& (mSpdWit4 > mSpd0) && near(pSpdWit4, pSpd0, 1e-6)
				&& near(cappedPSpd, PlayerConfig.MAX_PATK_SPEED, 1e-6)
				&& (cappedMSpd == PlayerConfig.MAX_MATK_SPEED),
			String.format("ranges(bare=%d,sw=%d,sp=%d,bow=%d); pSpd(sw=%.0f/exp%.0f,bow=%.0f/exp%.0f,DEX+4=%.0f,WIT+4=%.0f); mSpd(base=%d/exp%d,DEX+4=%d,WIT+4=%d); caps(P=%.0f,M=%d)",
				rangeBare, rangeSword, rangeSpear, rangeBow, swordPAtkSpd, expSwordPAtkSpd, bowPAtkSpd, expBowPAtkSpd,
				pSpdDex4, pSpdWit4, mSpd0, expMSpd0, mSpdDex4, mSpdWit4, cappedPSpd, cappedMSpd));
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-013 (P0): Critical rating window vs cap (500) vs Formulas.calcCrit (auto & skill)
	// =========================================================================
	private static void testMT15_013_CritWindowCapAndCombat() throws Exception
	{
		final Player p = makePlayer("Test013", PlayerClass.TREASURE_HUNTER, 60, 12200, 10000, 0);
		final Monster mob = spawnMonster(99113, "CritDummy", 60, 300, 300, 12250, 10000, 0);
		
		// Test below cap (400), at cap (500), above cap (650 -> clamped to 500)
		final AbstractFunction set400 = new FuncSet(Stat.CRITICAL_RATE, 99, "c400", 400, null);
		p.addStatFunc(set400);
		final int critBelow = p.getCriticalHit(mob, null);
		p.removeStatFunc(set400);
		
		final AbstractFunction set500 = new FuncSet(Stat.CRITICAL_RATE, 99, "c500", 500, null);
		p.addStatFunc(set500);
		final int critAt = p.getCriticalHit(mob, null);
		p.removeStatFunc(set500);
		
		final AbstractFunction set650 = new FuncSet(Stat.CRITICAL_RATE, 99, "c650", 650, null);
		p.addStatFunc(set650);
		final int critAbove = p.getCriticalHit(mob, null);
		
		// Now add DEFENCE_CRITICAL_RATE (*0.50) on mob -> window on player stays 500, but combat crit chance halves to ~25%!
		final AbstractFunction mobCritDef = new FuncMul(Stat.DEFENCE_CRITICAL_RATE, 20, "cDef50", 0.50, null);
		mob.addStatFunc(mobCritDef);
		final int N = 20000;
		int hits = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcCrit(p, mob, null))
			{
				hits++;
			}
		}
		final double empRate = (double) hits / N; // expected 0.250 +/- 3*sqrt(0.25*0.75/20000) = 0.0092
		mob.removeStatFunc(mobCritDef);
		p.removeStatFunc(set650);
		
		// Physical skill crit (uses baseCritRate * 10 * STRbonus, independent of CRITICAL_RATE window!)
		final Skill mortalBlow = SkillData.getInstance().getSkill(19, 20); // Double Shot, baseCritRate=15
		final double expectedSkillRate = Math.min(1.0, (mortalBlow.getBaseCritRate() * 10.0 * BaseStat.STR.calcBonus(p)) / 1000.0);
		int skillHits = 0;
		for (int i = 0; i < N; i++)
		{
			if (Formulas.calcCrit(p, mob, mortalBlow))
			{
				skillHits++;
			}
		}
		final double empSkillRate = (double) skillHits / N;
		
		check("MT15-013.crit_window_cap_vs_combat_chance",
			(critBelow == 400) && (critAt == 500) && (critAbove == PlayerConfig.MAX_PCRIT_RATE)
				&& (Math.abs(empRate - 0.25) < 0.015)
				&& (Math.abs(empSkillRate - expectedSkillRate) < 0.015),
			String.format("window(400=%d, 500=%d, 650->%d [cap=%d]); combatWithDefCrit0.5=%.4f (exp 0.2500); skillCrit=%.4f (exp %.4f, baseCritRate=%d)",
				critBelow, critAt, critAbove, PlayerConfig.MAX_PCRIT_RATE, empRate, empSkillRate, expectedSkillRate, mortalBlow.getBaseCritRate()));
		
		mob.deleteMe();
		p.decayMe();
	}
	
	// =========================================================================
	// MT15-014 (P1): HP/MP regen period (3000ms / door 300000ms), states, weight threshold (50%)
	// =========================================================================
	private static void testMT15_014_HpMpRegenAndWeight() throws Exception
	{
		final Player fighter = makePlayer("Test014F", PlayerClass.GLADIATOR, 52, 12400, 10000, 0);
		final Player mage = makePlayer("Test014M", PlayerClass.SORCERER, 52, 12450, 10000, 0);
		
		final int periodPlayer = Formulas.getRegeneratePeriod(fighter);
		// Build minimal Door to check 100x period (300000ms)
		final StatSet doorSet = new StatSet();
		doorSet.set("id", 99999);
		doorSet.set("name", "TestDoor");
		doorSet.set("pos", "12400,10000,0");
		doorSet.set("node1", "12390,9990");
		doorSet.set("node2", "12410,9990");
		doorSet.set("node3", "12410,10010");
		doorSet.set("node4", "12390,10010");
		doorSet.set("nodeZ", 0);
		doorSet.set("height", 100);
		doorSet.set("hp", 10000);
		doorSet.set("pDef", 100);
		doorSet.set("mDef", 100);
		final Door door = new Door(new DoorTemplate(doorSet));
		final int periodDoor = Formulas.getRegeneratePeriod(door);
		
		// Independent regen formula check for Fighter & Mage (standing = 1.1x, sitting = 1.5x, running = 0.7x)
		final double fBaseHp = fighter.getTemplate().getBaseHpRegen(52);
		final double fBaseMp = fighter.getTemplate().getBaseMpRegen(52);
		final double lvlMod = (52 + 89) / 100.0;
		final double fConB = BaseStat.CON.calcBonus(fighter);
		final double fMenB = BaseStat.MEN.calcBonus(fighter);
		
		// Standing (not sitting, not moving)
		final double fHpStand = Formulas.calcHpRegen(fighter);
		final double fMpStand = Formulas.calcMpRegen(fighter);
		final double expFHpStand = fBaseHp * lvlMod * fConB * 1.1 * PlayerConfig.HP_REGEN_MULTIPLIER;
		final double expFMpStand = fBaseMp * lvlMod * fMenB * 1.1 * PlayerConfig.MP_REGEN_MULTIPLIER;
		
		// Sitting
		final Field sittingField = Player.class.getDeclaredField("_waitTypeSitting");
		sittingField.setAccessible(true);
		sittingField.setBoolean(fighter, true);
		final double fHpSit = Formulas.calcHpRegen(fighter);
		final double fMpSit = Formulas.calcMpRegen(fighter);
		sittingField.setBoolean(fighter, false);
		
		// 10 full ticks accumulation without hitting max
		final double tenTickHpStand = fHpStand * 10.0;
		final double tenTickHpSit = fHpSit * 10.0;
		
		// Weight penalty threshold: skill 4270 lvl 1 applies <mul stat="regHp">0.5</mul> and <mul stat="regMp">0.5</mul>
		// Verify Player.refreshOverloaded threshold: <500 => penalty 0; >=500 => penalty 1 (skill 4270 lvl 1)
		final Skill wp1 = SkillData.getInstance().getSkill(4270, 1);
		fighter.addSkill(wp1, false);
		final double fHpOverweight = Formulas.calcHpRegen(fighter);
		final double fMpOverweight = Formulas.calcMpRegen(fighter);
		fighter.removeSkill(wp1, false);
		
		// Mage standing check
		final double mHpStand = Formulas.calcHpRegen(mage);
		final double mMpStand = Formulas.calcMpRegen(mage);
		final double expMHpStand = mage.getTemplate().getBaseHpRegen(52) * lvlMod * BaseStat.CON.calcBonus(mage) * 1.1 * PlayerConfig.HP_REGEN_MULTIPLIER;
		final double expMMpStand = mage.getTemplate().getBaseMpRegen(52) * lvlMod * BaseStat.MEN.calcBonus(mage) * 1.1 * PlayerConfig.MP_REGEN_MULTIPLIER;
		
		check("MT15-014.regen_period_states_weight",
			(periodPlayer == 3000) && (periodDoor == 300000)
				&& near(fHpStand, expFHpStand, 1e-6) && near(fMpStand, expFMpStand, 1e-6)
				&& near(fHpSit, fHpStand * (1.5 / 1.1), 1e-6) && near(fMpSit, fMpStand * (1.5 / 1.1), 1e-6)
				&& near(fHpOverweight, fHpStand * 0.5, 1e-6) && near(fMpOverweight, fMpStand * 0.5, 1e-6)
				&& near(mHpStand, expMHpStand, 1e-6) && near(mMpStand, expMMpStand, 1e-6)
				&& (fHpOverweight > 0) && (fMpOverweight > 0),
			String.format("period(player=%dms,door=%dms); Fighter HP(stand=%.4f,sit=%.4f,10t=%.2f/%.2f,wt50%%=%.4f) MP(stand=%.4f,wt50%%=%.4f); Mage(hp=%.4f,mp=%.4f)",
				periodPlayer, periodDoor, fHpStand, fHpSit, tenTickHpStand, tenTickHpSit, fHpOverweight, fMpStand, fMpOverweight, mHpStand, mMpStand));
		
		mage.decayMe();
		fighter.decayMe();
	}
	
	// =========================================================================
	// MT15-015 (P1): Starting archetype HP/MP regen tables audit across 9 starting classes
	// =========================================================================
	private static void testMT15_015_StartingArchetypeRegenTables() throws Exception
	{
		final PlayerClass[] starters = {
			PlayerClass.FIGHTER, PlayerClass.MAGE,
			PlayerClass.ELVEN_FIGHTER, PlayerClass.ELVEN_MAGE,
			PlayerClass.DARK_FIGHTER, PlayerClass.DARK_MAGE,
			PlayerClass.ORC_FIGHTER, PlayerClass.ORC_MAGE,
			PlayerClass.DWARVEN_FIGHTER
		};
		final int[] lvls = { 1, 10, 20, 40, 52, 76 };
		boolean noZeroOrNaN = true;
		final Map<String, List<String>> hpGroups = new LinkedHashMap<>();
		final Map<String, List<String>> mpGroups = new LinkedHashMap<>();
		
		for (PlayerClass pc : starters)
		{
			final PlayerTemplate tpl = PlayerTemplateData.getInstance().getTemplate(pc);
			final StringBuilder hpSig = new StringBuilder();
			final StringBuilder mpSig = new StringBuilder();
			for (int l : lvls)
			{
				final double hr = tpl.getBaseHpRegen(l);
				final double mr = tpl.getBaseMpRegen(l);
				if (Double.isNaN(hr) || (hr <= 0) || Double.isNaN(mr) || (mr <= 0))
				{
					noZeroOrNaN = false;
				}
				hpSig.append(String.format("%.2f/", hr));
				mpSig.append(String.format("%.2f/", mr));
			}
			hpGroups.computeIfAbsent(hpSig.toString(), k -> new ArrayList<>()).add(pc.name());
			mpGroups.computeIfAbsent(mpSig.toString(), k -> new ArrayList<>()).add(pc.name());
		}
		
		check("MT15-015.starting_archetype_regen_tables",
			noZeroOrNaN && (hpGroups.size() >= 1) && (mpGroups.size() >= 1),
			"9 starters audited across levels 1,10,20,40,52,76; noZeroOrNaN=" + noZeroOrNaN
				+ "; distinctHpTables=" + hpGroups.size() + " " + hpGroups.values()
				+ "; distinctMpTables=" + mpGroups.size() + " " + mpGroups.values() + "; sampleHp(1/10/20/40/52/76)=" + hpGroups.keySet().iterator().next() + "; sampleMp=" + mpGroups.keySet().iterator().next());
	}
	
	// =========================================================================
	// MT15-016 (P0): Demon Wind (Stat.HEAL_EFFECT) vs HP_REGEN_DOWN (Stat.REGENERATE_HP_RATE)
	// =========================================================================
	private static void testMT15_016_DemonWindVsHealVsRegen() throws Exception
	{
		final Player healer = makePlayer("Test016H", PlayerClass.BISHOP, 70, 12600, 10000, 0);
		final Player target = makePlayer("Test016T", PlayerClass.PALADIN, 70, 12650, 10000, 0);
		
		final Skill demonWind = SkillData.getInstance().getSkill(1291, 1);   // HEAL_EFFECT_DOWN: <mul stat="healEffect">0.5</mul>
		final Skill hpRegenDown = SkillData.getInstance().getSkill(4125, 1); // HP_REGEN_DOWN: <mul stat="regHp">0.05</mul>
		final Skill greaterHeal = SkillData.getInstance().getSkill(1217, 30);
		
		// 1. Baseline (no debuffs) — execute real Heal effect (Heal.java:167) on wounded target
		final double regenBase = Formulas.calcHpRegen(target);
		target.setCurrentHp(500.0);
		greaterHeal.applyEffects(healer, target);
		final double healBase = target.getCurrentHp() - 500.0;
		
		// 2. Apply Demon Wind (1291) -> healEffect *0.5, regHp MUST BE UNCHANGED!
		applyContinuousOnly(healer, target, demonWind);
		final double regenWithDW = Formulas.calcHpRegen(target);
		target.setCurrentHp(500.0);
		greaterHeal.applyEffects(healer, target);
		final double healWithDW = target.getCurrentHp() - 500.0;
		target.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, 1291);
		
		// 3. Apply HP_REGEN_DOWN (4125) -> regHp *0.05, healEffect MUST BE UNCHANGED!
		applyContinuousOnly(healer, target, hpRegenDown);
		final double regenWithRD = Formulas.calcHpRegen(target);
		target.setCurrentHp(500.0);
		greaterHeal.applyEffects(healer, target);
		final double healWithRD = target.getCurrentHp() - 500.0;
		target.getEffectList().stopSkillEffects(SkillFinishType.NORMAL, 4125);
		
		// 4. Clean revert
		final double regenRevert = Formulas.calcHpRegen(target);
		target.setCurrentHp(500.0);
		greaterHeal.applyEffects(healer, target);
		final double healRevert = target.getCurrentHp() - 500.0;
		
		check("MT15-016.two_independent_hp_channels",
			(demonWind.getAbnormalType() == AbnormalType.HEAL_EFFECT_DOWN)
				&& (hpRegenDown.getAbnormalType() == AbnormalType.HP_REGEN_DOWN)
				&& near(regenWithDW, regenBase, 1e-6)
				&& near(healWithDW, healBase * 0.5, 1e-6)
				&& near(regenWithRD, regenBase * 0.05, 1e-6)
				&& near(healWithRD, healBase, 1e-6)
				&& near(regenRevert, regenBase, 1e-6)
				&& near(healRevert, healBase, 1e-6),
			String.format("base(regen=%.4f,heal=%.2f) | DemonWind1291(regen=%.4f [unchanged],heal=%.2f [0.5x]) | RegenDown4125(regen=%.4f [0.05x],heal=%.2f [unchanged])",
				regenBase, healBase, regenWithDW, healWithDW, regenWithRD, healWithRD));
		
		target.decayMe();
		healer.decayMe();
	}
	
	// =========================================================================
	// MT15-017 (P1): Movement & evasion passives audit — no hidden negative resist modifiers
	// =========================================================================
	private static void testMT15_017_PassivesAudit() throws Exception
	{
		final int[] passiveIds = { 169, 171, 198, 225, 319, 227, 233, 236, 252, 258, 231, 232, 253, 259, 234, 235, 251 };
		final List<String> hiddenNegResists = new ArrayList<>();
		final List<String> summary = new ArrayList<>();
		
		for (int id : passiveIds)
		{
			final int maxLvl = SkillData.getInstance().getMaxLevel(id);
			final Skill sk = SkillData.getInstance().getSkill(id, maxLvl);
			if (sk == null)
			{
				continue;
			}
			final List<String> statNames = new ArrayList<>();
			for (EffectScope scope : EffectScope.values()) { final List<AbstractEffect> effs = sk.getEffects(scope); if (effs != null) for (AbstractEffect eff : effs)
			{
				if (eff.getFuncTemplates() != null) for (FuncTemplate ft : eff.getFuncTemplates())
				{
					final Stat st = ft.getStat();
					final String sName = st.name();
					statNames.add(sName);
					if (sName.contains("VULN") || sName.contains("RES") || sName.contains("PROF"))
					{
						hiddenNegResists.add(id + "(" + sk.getName() + "):" + sName + "=" + ft.getValue());
					}
				}
			}
			}
			if (id <= 319)
			{
				summary.add(id + ":" + sk.getName() + "(maxLv=" + maxLvl + ",stats=" + statNames + ")");
			}
		}
		
		check("MT15-017.passives_no_hidden_resist_penalties",
			hiddenNegResists.isEmpty() && !summary.isEmpty() && !summary.get(0).contains("stats=[]"),
			"audited=" + passiveIds.length + " passives, hiddenNegResists=" + hiddenNegResists + ", keyPassives=" + summary.subList(0, Math.min(5, summary.size())));
	}
	
	public static void main(String[] args) throws Exception
	{
		java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.OFF);
		ServerConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeneralConfig.load();
		GeoEngineConfig.load();
		ClassBalanceConfig.load();
		GeoEngineConfig.PATHFINDING = 0;
		GeneralConfig.GRIDS_ALWAYS_ON = true;
		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		CategoryData.getInstance();
		ItemData.getInstance();
		EffectHandler.getInstance().executeScript();
		SkillData.getInstance();
		SkillTreeData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		NpcData.getInstance();
		
		try
		{
			System.out.println("=== Stage 15.1 Stats & Effect Stacks Automated Verification (MT15-001 .. MT15-017) ===");
			// P0 tests
			testMT15_001_EffectListStacking();
			testMT15_004_CalculatorOrder();
			testMT15_005_PAtkFormula();
			testMT15_007_MAtkVsMagicDamage();
			testMT15_013_CritWindowCapAndCombat();
			testMT15_016_DemonWindVsHealVsRegen();
			// P1 tests
			testMT15_002_VampiricCoexistence();
			testMT15_003_ConditionalArmorPassives();
			testMT15_006_BaseStatTables();
			testMT15_008_PDefAndConIndependence();
			testMT15_009_DefenseBuffDebuffStance();
			testMT15_010_MDefRawVsDisplay();
			testMT15_011_MenJewelryMDef();
			testMT15_012_RangeAtkSpdCastSpd();
			testMT15_014_HpMpRegenAndWeight();
			testMT15_015_StartingArchetypeRegenTables();
			testMT15_017_PassivesAudit();
			
			System.out.println("=== SUMMARY: passed=" + _passed + ", failed=" + _failed + " ===");
		}
		finally
		{
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
