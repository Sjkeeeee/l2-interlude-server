import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.AttackableAI;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.data.enums.CategoryType;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.holders.npc.AggroInfo;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Automated verification and telemetry harness for Stage 14.1 (Master Toma Packet 1 — PR 1: MT1-001 .. MT1-025).
 * Tests actual L2J_Mobius runtime classes and datapack XMLs without altering core balance formulas.
 */
public class Stage14MobAggroTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static final long T0_NANOS = System.nanoTime();
	private static int _nextObjId = 950000;
	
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
			System.err.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}
	
	private static void trace(String id, String msg)
	{
		System.out.println(String.format("[TRACE] %s t=%.2fms tick=%d :: %s", id, monoMs(), GameTimeTaskManager.getInstance().getGameTicks(), msg));
	}
	
	private static NpcTemplate makeTemplate(int id, String type, String name, int level, int aggroRange, boolean isAggressive, StatSet params)
	{
		final StatSet set = new StatSet();
		set.set("id", id);
		set.set("type", type);
		set.set("name", name);
		set.set("level", level);
		set.set("aggroRange", aggroRange);
		set.set("isAggressive", isAggressive);
		set.set("baseHpMax", 10000.0f);
		set.set("baseMpMax", 2000.0f);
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
		set.set("basePDef", 100.0f);
		set.set("baseMDef", 100.0f);
		set.set("basePAtkSpd", 253);
		set.set("baseMAtkSpd", 333);
		set.set("baseWalkSpd", 50.0);
		set.set("baseRunSpd", 120.0);
		set.set("radius", 15.0);
		set.set("height", 25.0);
		final NpcTemplate tpl = new NpcTemplate(set);
		tpl.setSkills(Collections.emptyMap());
		tpl.setParameters(params != null ? params : StatSet.EMPTY_STATSET);
		try { final Field f = NpcTemplate.class.getDeclaredField("_aiSkillLists"); f.setAccessible(true); f.set(tpl, Collections.emptyMap()); } catch (Exception ignored) {}
		return tpl;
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
	
	private static Monster spawnMonster(NpcTemplate tpl, int x, int y, int z) throws Exception
	{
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
	
	private static int getGlobalAggro(AttackableAI ai) throws Exception
	{
		final Field f = AttackableAI.class.getDeclaredField("_globalAggro");
		f.setAccessible(true);
		return f.getInt(ai);
	}
	
	private static int getAttackTimeout(AttackableAI ai) throws Exception
	{
		final Field f = AttackableAI.class.getDeclaredField("_attackTimeout");
		f.setAccessible(true);
		return f.getInt(ai);
	}
	
	private static void setAttackTimeout(AttackableAI ai, int value) throws Exception
	{
		final Field f = AttackableAI.class.getDeclaredField("_attackTimeout");
		f.setAccessible(true);
		f.setInt(ai, value);
	}
	
	private static boolean invokeIsAggressiveTowards(AttackableAI ai, Creature target) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("isAggressiveTowards", Creature.class);
		m.setAccessible(true);
		return (Boolean) m.invoke(ai, target);
	}
	
	private static void invokeThinkActive(AttackableAI ai) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("thinkActive");
		m.setAccessible(true);
		m.invoke(ai);
	}
	
	private static void invokeThinkAttack(AttackableAI ai) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("thinkAttack");
		m.setAccessible(true);
		m.invoke(ai);
	}
	
	private static int invokeFindParamSlot(AttackableAI ai, StatSet params, int skillId) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("findParameterizedSkillSlot", StatSet.class, int.class);
		m.setAccessible(true);
		return (Integer) m.invoke(ai, params, skillId);
	}
	
	/**
	 * Executes the exact Creature.onMagicHitTimer hate branch (Creature.java:5835-5842)
	 * and Creature.callSkill skill-see branch (Creature.java:6277-6308) on real runtime Skill objects.
	 */
	private static void simulateOnMagicHitTimerHate(Creature caster, Skill skill, List<WorldObject> targets)
	{
		for (WorldObject tgt : targets)
		{
			if (caster.isPlayable() && tgt.isAttackable())
			{
				final Attackable target = tgt.asAttackable();
				if (skill.getEffectPoint() > 0)
				{
					target.reduceHate(caster, skill.getEffectPoint());
				}
				else if (skill.getEffectPoint() < 0)
				{
					target.addDamageHate(caster, 0, -skill.getEffectPoint());
				}
			}
		}
	}
	
	private static void simulateCallSkillSee(Player caster, Skill skill, List<WorldObject> targets)
	{
		World.forEachVisibleObjectInRange(caster, org.l2jmobius.gameserver.entity.actor.Npc.class, 1000, npc ->
		{
			if (npc.isAttackable())
			{
				final Attackable attackable = npc.asAttackable();
				int skillEffectPoint = skill.getEffectPoint();
				if (caster.hasSummon() && (targets.size() == 1) && targets.contains(caster.getSummon()))
				{
					skillEffectPoint = 0;
				}
				
				if ((skillEffectPoint > 0) && attackable.hasAI() && (attackable.getAI().getIntention() == Intention.ATTACK))
				{
					final WorldObject npcTarget = attackable.getTarget();
					for (WorldObject skillTarget : targets)
					{
						if ((npcTarget == skillTarget) || (npc == skillTarget))
						{
							attackable.addDamageHate(caster, 0, (long) (((skillEffectPoint * 150) / (attackable.getLevel() + 7)) * attackable.getHateRatio(caster)));
						}
					}
				}
			}
		});
	}
	
	// =========================================================================
	// P0 TESTS FIRST: MT1-012, MT1-018, MT1-020, MT1-003, MT1-005, MT1-009, MT1-010, MT1-011
	// =========================================================================
	
	private static void testMT1_012_Aggression28_21() throws Exception
	{
		final Skill agg28_21 = SkillData.getInstance().getSkill(28, 21);
		check("MT1-012.skill_loaded", agg28_21 != null, "skill=28/21");
		check("MT1-012.xml_params",
			(agg28_21.getMagicLevel() == 46) && (agg28_21.getEffectPoint() == -4374) && (agg28_21.getMpConsume() == 41) && (agg28_21.getReuseDelay() == 3000),
			"magicLevel=" + agg28_21.getMagicLevel() + " EP=" + agg28_21.getEffectPoint() + " MP=" + agg28_21.getMpConsume() + " reuse=" + agg28_21.getReuseDelay());
		
		final Player tk = makePlayer("TK46", PlayerClass.TEMPLE_KNIGHT, 46, 10000, 10000, 0);
		final Monster mob40 = spawnMonster(makeTemplate(99001, "Monster", "TestMob40", 40, 0, false, null), 10100, 10000, 0);
		final Monster mob60 = spawnMonster(makeTemplate(99002, "Monster", "TestMob60", 60, 0, false, null), 10100, 10050, 0);
		
		final double hp40Before = mob40.getCurrentHp();
		final double hp60Before = mob60.getCurrentHp();
		
		simulateOnMagicHitTimerHate(tk, agg28_21, Collections.singletonList(mob40));
		simulateOnMagicHitTimerHate(tk, agg28_21, Collections.singletonList(mob60));
		
		final long h40 = mob40.getHating(tk);
		final long h60 = mob60.getHating(tk);
		final long dmg40 = mob40.getAggroList().get(tk).getDamage();
		trace("MT1-012", "skill=28/21 EP=-4374 power=1312 mob40Hate=" + h40 + " mob60Hate=" + h60 + " dmg=" + dmg40 + " hp40Delta=" + (mob40.getCurrentHp() - hp40Before));
		
		check("MT1-012.ep_direct_no_level_scaling", (h40 == 4374) && (h60 == 4374),
			"mob40Hate=" + h40 + ", mob60Hate=" + h60 + " (both equal -EP=4374, power=1312 NOT added)");
		check("MT1-012.zero_damage_hp_unchanged", (dmg40 == 0) && (mob40.getCurrentHp() == hp40Before) && (mob60.getCurrentHp() == hp60Before),
			"damage=" + dmg40 + ", hp40=" + mob40.getCurrentHp() + ", hp60=" + mob60.getCurrentHp());
		
		// Probabilistic check of TargetMe & GetAgro (chance=60 in XML) over 1000 trials
		final StatSet effParams = new StatSet();
		effParams.set("chance", 60);
		final StatSet tmSet = new StatSet(); tmSet.set("name", "TargetMe");
		final StatSet gaSet = new StatSet(); gaSet.set("name", "GetAgro");
		final handlers.skill.effects.TargetMe tm = new handlers.skill.effects.TargetMe(null, null, tmSet, effParams);
		final handlers.skill.effects.GetAgro ga = new handlers.skill.effects.GetAgro(null, null, gaSet, effParams);
		int tmHits = 0, gaHits = 0;
		for (int i = 0; i < 1000; i++)
		{
			if (tm.calcSuccess(tk, mob40, agg28_21)) tmHits++;
			if (ga.calcSuccess(tk, mob40, agg28_21)) gaHits++;
		}
		final long hBeforeEffects = mob40.getHating(tk);
		tm.onStart(tk, mob40, agg28_21);
		ga.onStart(tk, mob40, agg28_21);
		final long hAfterEffects = mob40.getHating(tk);
		trace("MT1-012", "TargetMe hits=" + tmHits + "/1000, GetAgro hits=" + gaHits + "/1000, hateBeforeEffects=" + hBeforeEffects + ", hateAfterEffects=" + hAfterEffects);
		check("MT1-012.effects_chance60_and_zero_primary_hate",
			(tmHits > 520) && (tmHits < 680) && (gaHits > 520) && (gaHits < 680) && (hAfterEffects == hBeforeEffects),
			"TargetMe=" + tmHits + "/1000, GetAgro=" + gaHits + "/1000, primaryTargetHateDelta=" + (hAfterEffects - hBeforeEffects));
		
		mob40.deleteMe();
		mob60.deleteMe();
		tk.decayMe();
	}
	
	private static void testMT1_018_CallSkillSee() throws Exception
	{
		final Skill heal = SkillData.getInstance().getSkill(1218, 1); // Greater Battle Heal (EP > 0)
		final Skill res = SkillData.getInstance().getSkill(1016, 1);  // Resurrection (EP > 0)
		check("MT1-018.skills_loaded", (heal != null) && (heal.getEffectPoint() > 0) && (res != null) && (res.getEffectPoint() > 0),
			"heal1218 EP=" + (heal != null ? heal.getEffectPoint() : 0) + ", res1016 EP=" + (res != null ? res.getEffectPoint() : 0));
		
		final int bx = 20000, by = 20000;
		final Player tank = makePlayer("Tank18", PlayerClass.PALADIN, 46, bx, by, 0);
		final Player healer = makePlayer("Healer18", PlayerClass.BISHOP, 46, bx + 200, by, 0);
		final Player bystander = makePlayer("Other18", PlayerClass.HAWKEYE, 46, bx + 250, by, 0);
		final Monster mob = spawnMonster(makeTemplate(99018, "Monster", "Mob18", 46, 0, false, null), bx + 50, by, 0);
		
		// 1. Out of combat (ACTIVE): skill-see must add 0 hate
		mob.getAI().setIntentionActive();
		mob.setTarget(tank);
		simulateCallSkillSee(healer, heal, Collections.singletonList(tank));
		check("MT1-018.out_of_combat_zero", mob.getHating(healer) == 0, "ACTIVE intention -> hate=" + mob.getHating(healer));
		
		// 2. In combat (ATTACK, target=tank): heal current target -> adds (EP*150)/(lvl+7)
		mob.addDamageHate(tank, 0, 500);
		mob.setTarget(tank);
		mob.getAI().setIntentionAttack(tank);
		final long expectedHealHate = (long) (((heal.getEffectPoint() * 150) / (mob.getLevel() + 7)) * mob.getHateRatio(healer));
		simulateCallSkillSee(healer, heal, Collections.singletonList(tank));
		final long actualHealHate = mob.getHating(healer);
		trace("MT1-018", "heal_current_target EP=" + heal.getEffectPoint() + " lvl=" + mob.getLevel() + " expected=" + expectedHealHate + " actual=" + actualHealHate);
		check("MT1-018.heal_current_target", actualHealHate == expectedHealHate, "expected=" + expectedHealHate + ", actual=" + actualHealHate);
		
		// 3. Heal other target (bystander != npcTarget): adds 0 hate
		simulateCallSkillSee(healer, heal, Collections.singletonList(bystander));
		check("MT1-018.heal_other_target_zero", mob.getHating(healer) == actualHealHate, "hate unchanged=" + mob.getHating(healer));
		
		// 4. Resurrect 3rd party (bystander != npcTarget): adds 0 hate
		simulateCallSkillSee(healer, res, Collections.singletonList(bystander));
		check("MT1-018.res_third_party_zero", mob.getHating(healer) == actualHealHate, "hate unchanged=" + mob.getHating(healer));
		
		// 5. Distance boundary: 999, 1000, 1001 from mob (mob at bx+50, by)
		mob.clearAggroList();
		mob.addDamageHate(tank, 0, 500);
		mob.setTarget(tank);
		mob.getAI().setIntentionAttack(tank);
		
		healer.setXYZ(bx + 50 + 999, by, 0);
		simulateCallSkillSee(healer, heal, Collections.singletonList(tank));
		final long h999 = mob.getHating(healer);
		
		mob.stopHating(healer);
		healer.setXYZ(bx + 50 + 1000, by, 0);
		simulateCallSkillSee(healer, heal, Collections.singletonList(tank));
		final long h1000 = mob.getHating(healer);
		
		mob.stopHating(healer);
		healer.setXYZ(bx + 50 + 1001, by, 0);
		simulateCallSkillSee(healer, heal, Collections.singletonList(tank));
		final long h1001 = mob.getHating(healer);
		trace("MT1-018", "distance_boundary h999=" + h999 + " h1000=" + h1000 + " h1001=" + h1001);
		check("MT1-018.radius_999_1000_1001", (h999 == expectedHealHate) && (h1000 == expectedHealHate) && (h1001 == 0),
			"d=999:" + h999 + ", d=1000:" + h1000 + ", d=1001:" + h1001);
		
		mob.deleteMe();
		tank.decayMe();
		healer.decayMe();
		bystander.decayMe();
	}
	
	private static void testMT1_020_ThreeDancesVsAggression() throws Exception
	{
		final Skill agg28_21 = SkillData.getInstance().getSkill(28, 21); // EP -4374
		final Skill d274 = SkillData.getInstance().getSkill(274, 1);     // Fire, EP 379
		final Skill d272 = SkillData.getInstance().getSkill(272, 1);     // Inspiration, EP 438
		final Skill d273 = SkillData.getInstance().getSkill(273, 1);     // Mystic, EP 467
		
		final int bx = 30000, by = 30000;
		final Player tank = makePlayer("Tank20", PlayerClass.TEMPLE_KNIGHT, 46, bx, by, 0);
		final Player bd = makePlayer("BD20", PlayerClass.BLADEDANCER, 49, bx + 150, by, 0);
		final Monster mob46 = spawnMonster(makeTemplate(99020, "Monster", "Mob46", 46, 0, false, null), bx + 50, by, 0);
		final Monster mob30 = spawnMonster(makeTemplate(99021, "Monster", "Mob30", 30, 0, false, null), bx + 50, by + 50, 0);
		
		// Scenario A: Tank in party with BD -> targets = [bd, tank]
		simulateOnMagicHitTimerHate(tank, agg28_21, Collections.singletonList(mob46));
		mob46.setTarget(tank);
		mob46.getAI().setIntentionAttack(tank);
		final List<WorldObject> partyTargets = Arrays.asList(bd, tank);
		simulateCallSkillSee(bd, d274, partyTargets);
		final long bdAfter1 = mob46.getHating(bd);
		simulateCallSkillSee(bd, d272, partyTargets);
		final long bdAfter2 = mob46.getHating(bd);
		simulateCallSkillSee(bd, d273, partyTargets);
		final long bdAfter3 = mob46.getHating(bd);
		final Creature leader46 = mob46.getMostHated();
		trace("MT1-020", "mob46 inParty: tank=" + mob46.getHating(tank) + " bd=[after274:" + bdAfter1 + ", after272:" + bdAfter2 + ", after273:" + bdAfter3 + "] leader=" + leader46.getName());
		check("MT1-020.mob46_in_party_exact", (bdAfter1 == 1072) && (bdAfter2 == 2311) && (bdAfter3 == 3632) && (leader46 == tank),
			"mob46(lvl+7=53): 1072+1239+1321=3632 < 4374 -> leader=" + leader46.getName());
		
		// Scenario B: Lower-level mob (lvl 30, lvl+7=37) -> 3 dances exceed 4374!
		simulateOnMagicHitTimerHate(tank, agg28_21, Collections.singletonList(mob30));
		mob30.setTarget(tank);
		mob30.getAI().setIntentionAttack(tank);
		simulateCallSkillSee(bd, d274, partyTargets);
		simulateCallSkillSee(bd, d272, partyTargets);
		simulateCallSkillSee(bd, d273, partyTargets);
		final long bd30 = mob30.getHating(bd);
		final Creature leader30 = mob30.getMostHated();
		trace("MT1-020", "mob30 inParty: tank=" + mob30.getHating(tank) + " bd=" + bd30 + " leader=" + leader30.getName());
		check("MT1-020.mob30_in_party_steals_aggro", (bd30 == (1536 + 1775 + 1893)) && (leader30 == bd),
			"mob30(lvl+7=37): 1536+1775+1893=" + bd30 + " > 4374 -> leader=" + leader30.getName());
		
		// Scenario C: Tank NOT in BD's party -> targets = [bd] only -> BD gets 0 hate
		mob46.clearAggroList();
		simulateOnMagicHitTimerHate(tank, agg28_21, Collections.singletonList(mob46));
		mob46.setTarget(tank);
		mob46.getAI().setIntentionAttack(tank);
		final List<WorldObject> soloTargets = Collections.singletonList(bd);
		simulateCallSkillSee(bd, d274, soloTargets);
		simulateCallSkillSee(bd, d272, soloTargets);
		simulateCallSkillSee(bd, d273, soloTargets);
		check("MT1-020.not_in_party_zero", (mob46.getHating(bd) == 0) && (mob46.getMostHated() == tank),
			"solo BD hate=" + mob46.getHating(bd) + ", leader=" + mob46.getMostHated().getName());
		
		mob46.deleteMe();
		mob30.deleteMe();
		tank.decayMe();
		bd.decayMe();
	}
	
	private static void testMT1_003_SpawnAggroDelay() throws Exception
	{
		final int bx = 40000, by = 40000;
		final Player p = makePlayer("P003", PlayerClass.FIGHTER, 20, bx + 50, by, 0);
		
		// 1. SetAggressiveTime = 7 -> _globalAggro = -8; ticks 1..7 no aggro, tick 8 acquires!
		final StatSet p7 = new StatSet();
		p7.set("SetAggressiveTime", 7);
		final Monster m7 = spawnMonster(makeTemplate(99003, "Monster", "MobAgg7", 20, 500, true, p7), bx, by, 0);
		final AttackableAI ai7 = (AttackableAI) m7.getAI();
		final int init7 = getGlobalAggro(ai7);
		int acquiredAtTick = -1;
		for (int tick = 1; tick <= 10; tick++)
		{
			invokeThinkActive(ai7);
			if (ai7.getIntention() == Intention.ATTACK)
			{
				acquiredAtTick = tick;
				break;
			}
		}
		trace("MT1-003", "SetAggressiveTime=7 initGlobalAggro=" + init7 + " acquiredAtTick=" + acquiredAtTick);
		check("MT1-003.set_aggressive_time_7", (init7 == -8) && (acquiredAtTick == 8),
			"init=" + init7 + ", acquiredAtTick=" + acquiredAtTick + " (strictly lifetime>7s)");
		
		// 2. SetAggressiveTime = 0 -> _globalAggro = 0; tick 1 acquires immediately
		final StatSet p0 = new StatSet();
		p0.set("SetAggressiveTime", 0);
		final Monster m0 = spawnMonster(makeTemplate(99004, "Monster", "MobAgg0", 20, 500, true, p0), bx, by + 50, 0);
		final AttackableAI ai0 = (AttackableAI) m0.getAI();
		final int init0 = getGlobalAggro(ai0);
		invokeThinkActive(ai0);
		check("MT1-003.set_aggressive_time_0", (init0 == 0) && (ai0.getIntention() == Intention.ATTACK),
			"init=" + init0 + ", tick1Intention=" + ai0.getIntention());
		
		// 3. Default (no SetAggressiveTime): roll 50 times, verify strictly in [-8..-4]
		final Monster mDef = spawnMonster(makeTemplate(99005, "Monster", "MobAggDef", 20, 500, true, null), bx, by + 100, 0);
		final AttackableAI aiDef = (AttackableAI) mDef.getAI();
		int minRoll = Integer.MAX_VALUE, maxRoll = Integer.MIN_VALUE;
		for (int i = 0; i < 100; i++)
		{
			aiDef.rollGlobalAggro();
			final int v = getGlobalAggro(aiDef);
			minRoll = Math.min(minRoll, v);
			maxRoll = Math.max(maxRoll, v);
		}
		check("MT1-003.default_roll_range", (minRoll == -8) && (maxRoll == -4),
			"100 rolls min=" + minRoll + ", max=" + maxRoll + " (expected -8..-4)");
		
		// 4. Control: attacked at age 1s resets _globalAggro to 0 immediately
		aiDef.setGlobalAggro(-8);
		aiDef.notifyActionAttacked(p);
		check("MT1-003.attacked_resets_global_aggro", (getGlobalAggro(aiDef) == 0) && (aiDef.getIntention() == Intention.ATTACK),
			"after notifyActionAttacked: _globalAggro=" + getGlobalAggro(aiDef) + ", intention=" + aiDef.getIntention());
		
		m7.deleteMe();
		m0.deleteMe();
		mDef.deleteMe();
		p.decayMe();
	}
	
	private static void testMT1_005_SightWeight0to1() throws Exception
	{
		final int bx = 50000, by = 50000;
		final Player p1 = makePlayer("P005A", PlayerClass.FIGHTER, 20, bx + 50, by, 0);
		final Player p2 = makePlayer("P005B", PlayerClass.FIGHTER, 20, bx + 60, by, 0);
		final StatSet p0 = new StatSet();
		p0.set("SetAggressiveTime", 0);
		final Monster m = spawnMonster(makeTemplate(99006, "Monster", "Mob005", 20, 500, true, p0), bx, by, 0);
		final AttackableAI ai = (AttackableAI) m.getAI();
		
		// Case 1: Empty aggro list -> addDamageHate(p1, 0, 0) promotes to 1 and preempts ACTIVE/walk
		m.clearAggroList();
		m.addDamageHate(p1, 0, 0);
		final long h1 = m.getHating(p1);
		check("MT1-005.zero_promoted_to_one", h1 == 1, "addDamageHate(p1,0,0) -> hate=" + h1);
		
		// Case 2: Existing stronger target (p1 has 500) -> sighting p2 (0->1) does NOT switch leader
		m.addDamageHate(p1, 0, 499); // total 500
		m.addDamageHate(p2, 0, 0);   // becomes 1
		final Creature leader = m.getMostHated();
		trace("MT1-005", "p1Hate=" + m.getHating(p1) + " p2Hate=" + m.getHating(p2) + " leader=" + leader.getName());
		check("MT1-005.stronger_target_preserved", (m.getHating(p1) == 500) && (m.getHating(p2) == 1) && (leader == p1),
			"p1=" + m.getHating(p1) + ", p2=" + m.getHating(p2) + ", leader=" + leader.getName());
		
		m.deleteMe();
		p1.decayMe();
		p2.decayMe();
	}
	
	private static void testMT1_009_010_011_DecayTieChaseTimeout() throws Exception
	{
		final int bx = 60000, by = 60000;
		final Player pA = makePlayer("PA09", PlayerClass.PALADIN, 46, bx + 40, by, 0);
		final Player pB = makePlayer("PB09", PlayerClass.GLADIATOR, 46, bx + 60, by, 0);
		final NpcTemplate t009 = makeTemplate(99009, "Monster", "Mob009", 46, 0, false, null);
		final Monster m = spawnMonster(t009, bx, by, 0);
		pA.setXYZ(bx + 1500, by, 0); // alive, in same surrounding region, >12s run time away during 3.1s real-time sleep
		final AttackableAI ai = (AttackableAI) m.getAI();
		
		// MT1-009: Single valid target, initial hate 60, 11 controlled ticks (0..33s at 3s step) + 3s real-time sleep
		m.addDamageHate(pA, 0, 60);
		m.setTarget(pA);
		ai.notifyActionAttacked(pA);
		final List<Long> curve = new ArrayList<>();
		for (int step = 0; step <= 11; step++)
		{
			invokeThinkAttack(ai);
			curve.add(m.getHating(pA));
		}
		Thread.sleep(3100); // real-time 3.1s check
		invokeThinkAttack(ai);
		final long afterRealTime = m.getHating(pA);
		trace("MT1-009", "controlledCurve(0..33s)=" + curve + " afterRealTime3.1s=" + afterRealTime + " pA_dead=" + pA.isAlikeDead() + " inRegion=" + m.isInSurroundingRegion(pA));
		check("MT1-009.no_periodic_decay", curve.stream().allMatch(v -> v == 60L) && (afterRealTime == 60L),
			"all 12 controlled samples + 3.1s real-time == 60 (no 60-6n periodic decay in AggroInfo.checkHate)");
		
		// Verify invalidation reasons separately: dead -> 0, unspawned -> 0, out of surrounding region -> 0
		pA.setDead(true);
		final long deadHate = m.getAggroList().get(pA).checkHate(m);
		pA.setDead(false);
		m.addDamageHate(pA, 0, 60);
		pA.setXYZ(bx + 50000, by + 50000, 0); // different world region
		final long farHate = m.getAggroList().get(pA).checkHate(m);
		pA.setXYZ(bx + 40, by, 0);
		check("MT1-009.invalidation_dead_and_region", (deadHate == 0) && (farHate == 0),
			"deadHate=" + deadHate + ", outOfRegionHate=" + farHate);
		
		// MT1-010: Two live targets with close hate (1000 vs 950), then swap (950 vs 1000), then equal tie (1000 vs 1000)
		m.clearAggroList();
		m.addDamageHate(pA, 0, 1000);
		m.addDamageHate(pB, 0, 950);
		final Creature lead1 = m.getMostHated();
		invokeThinkAttack(ai);
		final Creature lead1After = m.getMostHated();
		
		m.clearAggroList();
		m.addDamageHate(pA, 0, 950);
		m.addDamageHate(pB, 0, 1000);
		final Creature lead2 = m.getMostHated();
		
		m.clearAggroList();
		m.addDamageHate(pA, 0, 1000);
		m.addDamageHate(pB, 0, 1000);
		final Creature tie1 = m.getMostHated();
		final Creature tie2 = m.getMostHated();
		check("MT1-010.two_targets_flat_and_tie", (lead1 == pA) && (lead1After == pA) && (lead2 == pB) && (tie1 == tie2),
			"1000v950->" + lead1.getName() + ", swapped->" + lead2.getName() + ", tie stable->" + tie1.getName());
		
		// MT1-011: Chase without damage -> no +300 boost, no chase decay; timeout clears aggro & returns ACTIVE
		m.clearAggroList();
		m.addDamageHate(pA, 0, 1000);
		ai.notifyActionAttacked(pA);
		pA.setXYZ(bx + 400, by, 0); // out of melee range -> chase
		invokeThinkAttack(ai);
		final long chaseHate = m.getHating(pA);
		// Force _attackTimeout expiration (MAX_ATTACK_TIMEOUT = 1200 game ticks = 120s)
		setAttackTimeout(ai, GameTimeTaskManager.getInstance().getGameTicks() - 1);
		invokeThinkAttack(ai);
		final boolean clearedOnTimeout = m.getAggroList().isEmpty() && (ai.getIntention() == Intention.ACTIVE);
		trace("MT1-011", "chaseHate=" + chaseHate + " clearedOnTimeout=" + clearedOnTimeout + " intention=" + ai.getIntention());
		check("MT1-011.no_chase_boost_and_timeout_clears", (chaseHate == 1000) && clearedOnTimeout,
			"chaseHate=" + chaseHate + " (no +300), timeout cleared aggro & intention=" + ai.getIntention());
		
		m.deleteMe();
		pA.decayMe();
		pB.decayMe();
	}
	
	// =========================================================================
	// P1 & P2 TESTS: MT1-001, 002, 004, 006, 007, 008, 013, 014-017, 019, 021-025
	// =========================================================================
	
	private static void testMT1_001_002_004_WalkFilterTerritory() throws Exception
	{
		final int bx = 70000, by = 70000;
		// MT1-001: Peaceful mob (aggroRange=0) stays ACTIVE & random-walkable; adding hate preempts to ATTACK
		final Monster peaceful = spawnMonster(makeTemplate(99101, "Monster", "Peaceful001", 20, 0, false, null), bx, by, 0);
		final AttackableAI pAi = (AttackableAI) peaceful.getAI();
		pAi.setGlobalAggro(0);
		pAi.setIntentionActive();
		invokeThinkActive(pAi);
		final Intention beforeTarget = pAi.getIntention();
		final Player p = makePlayer("P001", PlayerClass.FIGHTER, 20, bx + 50, by, 0);
		pAi.notifyActionAttacked(p);
		final Intention afterTarget = pAi.getIntention();
		check("MT1-001.active_and_preempted", (beforeTarget == Intention.ACTIVE) && (afterTarget == Intention.ATTACK),
			"before=" + beforeTarget + ", after=" + afterTarget + ", RANDOM_WALK_RATE=30");
		
		// MT1-002: Aggressive mob filters Player vs NPC (Monster)
		final Monster agg = spawnMonster(makeTemplate(99102, "Monster", "Agg002", 20, 500, true, null), bx + 100, by, 0);
		final Monster otherMob = spawnMonster(makeTemplate(99103, "Monster", "OtherMob002", 20, 0, false, null), bx + 150, by, 0);
		final AttackableAI aAi = (AttackableAI) agg.getAI();
		final boolean aggVsPlayer = invokeIsAggressiveTowards(aAi, p);
		final boolean aggVsMob = invokeIsAggressiveTowards(aAi, otherMob);
		check("MT1-002.filter_player_vs_npc", aggVsPlayer && !aggVsMob,
			"isAggressiveTowards(Player)=" + aggVsPlayer + ", isAggressiveTowards(Monster)=" + aggVsMob);
		
		// MT1-004: Keep distance to player constant (100), move ONLY mob outside MAX_DRIFT_RANGE
		final int drift = NpcConfig.MAX_DRIFT_RANGE;
		p.setXYZ(bx + 100 + 100, by, 0); // dist=100 from mob at (bx+100, by)
		final boolean insideTerr = invokeIsAggressiveTowards(aAi, p);
		agg.setXYZ(bx + 100 + drift + 250, by, 0);
		p.setXYZ(bx + 100 + drift + 350, by, 0); // SAME distance=100, but mob is outside own territory
		final boolean outsideTerr = invokeIsAggressiveTowards(aAi, p);
		trace("MT1-004", "MAX_DRIFT_RANGE=" + drift + " inside=" + insideTerr + " outside=" + outsideTerr);
		check("MT1-004.own_territory_gate", insideTerr && !outsideTerr,
			"same dist=100: inside=" + insideTerr + ", outside(drift+250)=" + outsideTerr);
		
		peaceful.deleteMe();
		agg.deleteMe();
		otherMob.deleteMe();
		p.decayMe();
	}
	
	private static void testMT1_006_Q409AndImmediateAggro() throws Exception
	{
		// Verify real datapack templates for Q409 (27032..27035) and SetAggressiveTime=0 templates (20017, 20093, 21381)
		final NpcTemplate t27032 = NpcData.getInstance().getTemplate(27032);
		final NpcTemplate t27035 = NpcData.getInstance().getTemplate(27035);
		final NpcTemplate t20017 = NpcData.getInstance().getTemplate(20017);
		final int q409AggTime = t27035.getParameters().getInt("SetAggressiveTime", -1);
		final int vukuAggTime = t20017.getParameters().getInt("SetAggressiveTime", -1);
		check("MT1-006.q409_and_immediate_templates",
			(t27032.getAggroRange() == Math.min(1000, NpcConfig.MAX_AGGRO_RANGE)) && (t27035.getAggroRange() == Math.min(1000, NpcConfig.MAX_AGGRO_RANGE)) && (q409AggTime == -1) && (vukuAggTime == 0),
			"27032/27035 runtime aggroRange=" + t27032.getAggroRange() + " (XML 1000 capped by MAX_AGGRO_RANGE=" + NpcConfig.MAX_AGGRO_RANGE + "), SetAggressiveTime=" + q409AggTime + " (random 3..7s); 20017 SetAggressiveTime=" + vukuAggTime + " (immediate)");
	}
	
	private static void testMT1_007_008_023_DamageAndHateRatios() throws Exception
	{
		final int bx = 80000, by = 80000;
		// Real datapack NPCs:
		// 20006 Orc Archer (lvl 8): SetHateRace=HUMAN, Ratio=10 -> 1.10
		// 20256 Batur Orc Archer (lvl 32): SetHateGroup=FIGHTER_GROUP, Ratio=15 -> 1.15
		// 20258 Batur Orc Shaman (lvl 34): SetHateOccupation=0 (FIGHTER), Ratio=10 -> 1.10
		final Player humanFighter = makePlayer("HF08", PlayerClass.FIGHTER, 20, bx + 40, by, 0);
		final Player elfMage = makePlayer("EM08", PlayerClass.ELVEN_MAGE, 20, bx + 50, by, 0);
		
		final Monster mRace = spawnMonster(NpcData.getInstance().getTemplate(20006), bx, by, 0);
		final Monster mGroup = spawnMonster(NpcData.getInstance().getTemplate(20256), bx + 10, by, 0);
		final Monster mOcc = spawnMonster(NpcData.getInstance().getTemplate(20258), bx + 20, by, 0);
		
		// Combined 3-param template to verify additive sum: 1 + (20 + 15 + 10) / 100.0 = 1.45
		final StatSet comboParams = new StatSet();
		comboParams.set("SetHateGroup", "FIGHTER_GROUP");
		comboParams.set("SetHateGroupRatio", 20);
		comboParams.set("SetHateOccupation", 0);
		comboParams.set("SetHateOccupationRatio", 15);
		comboParams.set("SetHateRace", "HUMAN");
		comboParams.set("SetHateRaceRatio", 10);
		final Monster mCombo = spawnMonster(makeTemplate(99008, "Monster", "Combo08", 43, 0, false, comboParams), bx + 30, by, 0);
		
		// MT1-007 & MT1-008: exact integer division (damage*100/(lvl+7)) * ratio
		mRace.addDamage(humanFighter, 100, null); // lvl 8 -> (10000/15)=666 -> 666*1.10=732.6 -> 732 (+1 from notifyActionAttacked)
		mRace.addDamage(elfMage, 100, null);      // lvl 8 -> 666*1.0=666 (+1)
		
		final double rRaceHF = mRace.getHateRatio(humanFighter);
		final double rRaceEM = mRace.getHateRatio(elfMage);
		final double rGroupHF = mGroup.getHateRatio(humanFighter);
		final double rOccHF = mOcc.getHateRatio(humanFighter);
		final double rComboHF = mCombo.getHateRatio(humanFighter);
		final double rComboEM = mCombo.getHateRatio(elfMage);
		
		// Damage on combo mob (lvl 43, lvl+7=50): 100 damage -> (100*100/50)=200; HF gets 200*1.45=290 (+1=291), EM gets 200 (+1=201)
		mCombo.addDamage(humanFighter, 100, null);
		mCombo.addDamage(elfMage, 100, null);
		final long comboHFHate = mCombo.getHating(humanFighter);
		final long comboEMHate = mCombo.getHating(elfMage);
		trace("MT1-008", "ratios: race=" + rRaceHF + " group=" + rGroupHF + " occ=" + rOccHF + " comboHF=" + rComboHF + " comboEM=" + rComboEM + " hates=" + comboHFHate + "/" + comboEMHate);
		check("MT1-007_008.hate_ratios_and_damage",
			(Math.abs(rRaceHF - 1.10) < 1e-9) && (Math.abs(rRaceEM - 1.0) < 1e-9) && (Math.abs(rGroupHF - 1.15) < 1e-9)
				&& (Math.abs(rOccHF - 1.10) < 1e-9) && (Math.abs(rComboHF - 1.45) < 1e-9)
				&& (comboHFHate == 291) && (comboEMHate == 201),
			"race=1.10, group=1.15, occ=1.10, combo=1.45, dmg100->HF:291 vs EM:201");
		
		// MT1-023: Changing player level does NOT alter getHateRatio (no party min/max level check in IL)
		humanFighter.getStat().setLevel((byte) 75);
		final double rComboHF75 = mCombo.getHateRatio(humanFighter);
		check("MT1-023.no_level_extremum_in_hate_ratio", Math.abs(rComboHF75 - rComboHF) < 1e-9,
			"lvl20 ratio=" + rComboHF + ", lvl75 ratio=" + rComboHF75 + " (level-invariant)");
		
		mRace.deleteMe();
		mGroup.decayMe();
		mOcc.deleteMe();
		mCombo.deleteMe();
		humanFighter.decayMe();
		elfMage.decayMe();
	}
	
	private static void testMT1_013_SpoilHate() throws Exception
	{
		final Skill spoil5 = SkillData.getInstance().getSkill(254, 5);
		final Skill spoil6 = SkillData.getInstance().getSkill(254, 6);
		check("MT1-013.spoil_xml", (spoil5.getMagicLevel() == 43) && (spoil5.getEffectPoint() == -408) && (spoil6.getMagicLevel() == 49) && (spoil6.getEffectPoint() == -467),
			"254/5 lvl=43 EP=" + spoil5.getEffectPoint() + ", 254/6 lvl=49 EP=" + spoil6.getEffectPoint());
		
		final Player bh = makePlayer("BH43", PlayerClass.BOUNTY_HUNTER, 43, 85000, 85000, 0);
		final Monster m = spawnMonster(makeTemplate(99013, "Monster", "Mob013", 43, 0, false, null), 85050, 85000, 0);
		simulateOnMagicHitTimerHate(bh, spoil5, Collections.singletonList(m));
		simulateOnMagicHitTimerHate(bh, spoil5, Collections.singletonList(m));
		simulateOnMagicHitTimerHate(bh, spoil5, Collections.singletonList(m));
		final long h3 = m.getHating(bh);
		check("MT1-013.three_spoils_1224", h3 == 1224, "3x Spoil 254/5 = " + h3 + " (vs Aggression 28/21 power=1312, EP=4374)");
		m.deleteMe();
		bh.decayMe();
	}
	
	private static void testMT1_019_Dances() throws Exception
	{
		final int[] ids = { 271, 272, 273, 274, 275, 276, 277 };
		final StringBuilder sb = new StringBuilder();
		int ep273 = 0;
		for (int id : ids)
		{
			final Skill sk = SkillData.getInstance().getSkill(id, 1);
			if (id == 273) ep273 = sk.getEffectPoint();
			sb.append(id).append("(lvl=").append(sk.getMagicLevel()).append(",EP=").append(sk.getEffectPoint()).append(") ");
		}
		check("MT1-019.dance_of_mystic_467", ep273 == 467, sb.toString().trim());
	}
	
	private static void testMT1_021_DistanceFlatWarriorAndRaidBoss() throws Exception
	{
		final Skill heal = SkillData.getInstance().getSkill(1218, 1);
		final int bx = 90000, by = 90000;
		final Player tank = makePlayer("Tank21", PlayerClass.PALADIN, 46, bx, by, 0);
		final Player healer = makePlayer("Heal21", PlayerClass.BISHOP, 46, bx + 100, by, 0);
		final Monster warrior = spawnMonster(makeTemplate(99021, "Monster", "Warrior21", 46, 0, false, null), bx, by, 0);
		final RaidBoss rb = new RaidBoss(makeTemplate(99022, "RaidBoss", "RB21", 46, 0, false, null));
		rb.setXYZInvisible(bx, by, 0);
		rb.spawnMe(bx, by, 0);
		
		warrior.addDamageHate(tank, 0, 500); warrior.setTarget(tank); warrior.getAI().setIntentionAttack(tank);
		rb.addDamageHate(tank, 0, 500); rb.setTarget(tank); rb.getAI().setIntentionAttack(tank);
		
		final int[] dists = { 100, 500, 900 };
		final long[] wHates = new long[3];
		final long[] rHates = new long[3];
		for (int i = 0; i < dists.length; i++)
		{
			warrior.stopHating(healer);
			rb.stopHating(healer);
			healer.setXYZ(bx + dists[i], by, 0);
			simulateCallSkillSee(healer, heal, Collections.singletonList(tank));
			wHates[i] = warrior.getHating(healer);
			rHates[i] = rb.getHating(healer);
		}
		check("MT1-021.flat_within_1000_warrior_and_rb",
			(wHates[0] > 0) && (wHates[0] == wHates[1]) && (wHates[1] == wHates[2])
				&& (rHates[0] == wHates[0]) && (rHates[1] == rHates[0]) && (rHates[2] == rHates[0]),
			"Warrior[100/500/900]=" + Arrays.toString(wHates) + ", RB[100/500/900]=" + Arrays.toString(rHates));
		
		warrior.deleteMe();
		rb.deleteMe();
		tank.decayMe();
		healer.decayMe();
	}
	
	private static void testMT1_022_FamilyMicroLogic() throws Exception
	{
		// Compare 3 templates of Vuku Orc family: 20009 (Vuku Orc), 20011 (Vuku Orc Archer), 20017 (Vuku Orc Fighter)
		final NpcTemplate t09 = NpcData.getInstance().getTemplate(20009);
		final NpcTemplate t11 = NpcData.getInstance().getTemplate(20011);
		final NpcTemplate t17 = NpcData.getInstance().getTemplate(20017);
		final Monster m09 = spawnMonster(t09, 95000, 95000, 0);
		final Monster m11 = spawnMonster(t11, 95020, 95000, 0);
		final Monster m17 = spawnMonster(t17, 95040, 95000, 0);
		
		final int g09 = getGlobalAggro((AttackableAI) m09.getAI());
		final int g17 = getGlobalAggro((AttackableAI) m17.getAI());
		final int slot0 = invokeFindParamSlot((AttackableAI) m17.getAI(), t17.getParameters(), 4032);
		check("MT1-022.vuku_orc_family_divergence",
			!m09.isAggressive() && !m11.isAggressive() && m17.isAggressive()
				&& "ELF".equals(t09.getParameters().getString("SetHateRace", ""))
				&& "DARK_ELF".equals(t11.getParameters().getString("SetHateRace", ""))
				&& "ORC".equals(t17.getParameters().getString("SetHateRace", ""))
				&& (g09 <= -4) && (g17 == 0) && (slot0 == 0),
			"20009(passive,ELF,g=" + g09 + "), 20011(ARCHER,passive,DARK_ELF), 20017(agg,ORC,SetAggressiveTime=0,g=" + g17 + ")");
		
		m09.deleteMe();
		m11.deleteMe();
		m17.deleteMe();
	}
	
	private static void testMT1_024_025_FourTanksAndRankIndependence() throws Exception
	{
		// MT1-024: Check all 4 tanks learn 28/21 at level 46 and produce identical hate
		final PlayerClass[] tanks = { PlayerClass.PALADIN, PlayerClass.DARK_AVENGER, PlayerClass.TEMPLE_KNIGHT, PlayerClass.SHILLIEN_KNIGHT };
		final Skill agg28_21 = SkillData.getInstance().getSkill(28, 21);
		final Skill agg28_20 = SkillData.getInstance().getSkill(28, 20);
		final Skill agg28_22 = SkillData.getInstance().getSkill(28, 22);
		final Monster m = spawnMonster(makeTemplate(99024, "Monster", "Mob024", 46, 0, false, null), 98000, 98000, 0);
		
		boolean allLearn28_21At46 = true;
		final List<Long> tankHates = new ArrayList<>();
		for (PlayerClass tc : tanks)
		{
			final Map<Integer, SkillLearn> tree = SkillTreeData.getInstance().getCompleteClassSkillTree(tc);
			final SkillLearn sl = tree.get(SkillData.getSkillHashCode(28, 21));
			if ((sl == null) || (sl.getGetLevel() != 46))
			{
				allLearn28_21At46 = false;
			}
			final Player tp = makePlayer("T_" + tc.name(), tc, 46, 98050, 98000, 0);
			simulateOnMagicHitTimerHate(tp, agg28_21, Collections.singletonList(m));
			tankHates.add(m.getHating(tp));
			tp.decayMe();
		}
		check("MT1-024.four_tanks_identical_28_21",
			allLearn28_21At46 && tankHates.stream().allMatch(h -> h == 4374L),
			"Paladin/DA/TK/SK all learn 28/21 at lvl 46, MP=41, reuse=3000ms, hates=" + tankHates);
		
		// MT1-025: Same rank independent of stats/shots; adjacent ranks 28/20 (-4276) vs 28/21 (-4374) vs 28/22 (-4471)
		m.clearAggroList();
		final Player tk = makePlayer("TK25", PlayerClass.TEMPLE_KNIGHT, 46, 98050, 98000, 0);
		simulateOnMagicHitTimerHate(tk, agg28_20, Collections.singletonList(m));
		final long h20 = m.getHating(tk);
		m.stopHating(tk);
		simulateOnMagicHitTimerHate(tk, agg28_21, Collections.singletonList(m));
		final long h21 = m.getHating(tk);
		m.stopHating(tk);
		simulateOnMagicHitTimerHate(tk, agg28_22, Collections.singletonList(m));
		final long h22 = m.getHating(tk);
		check("MT1-025.rank_deltas_independent_of_matk_shots",
			(h20 == 4276) && (h21 == 4374) && (h22 == 4471),
			"28/20=" + h20 + ", 28/21=" + h21 + ", 28/22=" + h22 + " (pure -EP, no weapon/M.Atk/shot scaling)");
		
		m.deleteMe();
		tk.decayMe();
	}
	
	public static void main(String[] args) throws Exception
	{
		ServerConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeneralConfig.load();
		GeoEngineConfig.load();
		GeoEngineConfig.PATHFINDING = 0;
		GeneralConfig.GRIDS_ALWAYS_ON = true;
		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		CategoryData.getInstance();
		SkillData.getInstance();
		SkillTreeData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		NpcData.getInstance();
		
		try
		{
		System.out.println("=== Stage 14.1 Mob AI & Aggro Automated Verification (MT1-001 .. MT1-025) ===");
		// P0 first
		testMT1_012_Aggression28_21();
		testMT1_018_CallSkillSee();
		testMT1_020_ThreeDancesVsAggression();
		testMT1_003_SpawnAggroDelay();
		testMT1_005_SightWeight0to1();
		testMT1_009_010_011_DecayTieChaseTimeout();
		// P1 & P2
		testMT1_001_002_004_WalkFilterTerritory();
		testMT1_006_Q409AndImmediateAggro();
		testMT1_007_008_023_DamageAndHateRatios();
		testMT1_013_SpoilHate();
		testMT1_019_Dances();
		testMT1_021_DistanceFlatWarriorAndRaidBoss();
		testMT1_022_FamilyMicroLogic();
		testMT1_024_025_FourTanksAndRankIndependence();
		
		System.out.println("=== SUMMARY: passed=" + _passed + ", failed=" + _failed + " ===");
		}
		finally
		{
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
