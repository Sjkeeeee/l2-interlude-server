import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.util.StatSet;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.instance.GrandBoss;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;

import ai.areas.DwarvenVillage.Toma.Toma;

/**
 * Reproducible automated verification harness for Stage 14 Block 14.2 (MT1-026 .. MT1-031).
 */
public class Stage14NpcLifecycleTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + name + " :: " + detail);
		}
		else
		{
			_failed++;
			System.err.println("[FAIL] " + name + " :: " + detail);
		}
	}
	
	private static class DummyPlayable extends WorldObject
	{
		DummyPlayable(int objectId)
		{
			super(objectId);
		}
		
		@Override
		public boolean isPlayable()
		{
			return true;
		}
		
		@Override
		public boolean isAutoAttackable(org.l2jmobius.gameserver.entity.actor.Creature attacker)
		{
			return false;
		}
		
		@Override
		public void sendInfo(org.l2jmobius.gameserver.entity.actor.Player player)
		{
		}
	}
	
	private static NpcTemplate makeTemplate(int id, String type, String name, double maxHp, double hpReg)
	{
		final StatSet set = new StatSet();
		set.set("id", id);
		set.set("type", type);
		set.set("name", name);
		set.set("level", 70);
		set.set("baseHpMax", (float) maxHp);
		set.set("baseMpMax", 1000.0f);
		set.set("baseHpReg", (float) hpReg);
		set.set("baseMpReg", 5.0f);
		set.set("baseSTR", 40);
		set.set("baseCON", 40);
		set.set("baseDEX", 30);
		set.set("baseINT", 20);
		set.set("baseWIT", 20);
		set.set("baseMEN", 20);
		set.set("pAtk", 100.0);
		set.set("mAtk", 100.0);
		set.set("pDef", 100.0);
		set.set("mDef", 100.0);
		set.set("pAtkSpd", 253);
		set.set("mAtkSpd", 333);
		set.set("walkSpeed", 50.0);
		set.set("runSpeed", 120.0);
		set.set("radius", 10.0);
		set.set("height", 20.0);
		final NpcTemplate tpl = new NpcTemplate(set);
		tpl.setSkills(java.util.Collections.emptyMap());
		return tpl;
	}
	
	private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException
	{
		final long end = System.currentTimeMillis() + timeoutMs;
		while (!cond.getAsBoolean() && (System.currentTimeMillis() < end))
		{
			Thread.sleep(25);
		}
	}
	
	private static void testMT1_026_and_028_TomaSelectionAndInitialSpawn()
	{
		// MT1-026: Initial spawn coordinate must be Mithril Mines entrance (178834, -184336, -355, 41400)
		final Location init = Toma.LOCATION_MITHRIL_MINES;
		check("MT1-026.initial_coords",
			(init.getX() == 178834) && (init.getY() == -184336) && (init.getZ() == -355) && (init.getHeading() == 41400),
			"Mithril Mines entrance=" + init);
		check("MT1-027.period_1800s",
			Toma.TELEPORT_DELAY_MS == 1_800_000L,
			"TELEPORT_DELAY_MS=" + Toma.TELEPORT_DELAY_MS);
		
		// MT1-028: Boundary table for Rnd(90) -> 0..29 Coal Mines, 30..60 North Island, 61..89 Mithril Mines
		check("MT1-028.roll_0", Toma.selectLocationForRoll(0).equals(Toma.LOCATION_COAL_MINES), "0 -> Coal Mines");
		check("MT1-028.roll_29", Toma.selectLocationForRoll(29).equals(Toma.LOCATION_COAL_MINES), "29 -> Coal Mines");
		check("MT1-028.roll_30", Toma.selectLocationForRoll(30).equals(Toma.LOCATION_NORTH_ISLAND), "30 -> North Island");
		check("MT1-028.roll_31", Toma.selectLocationForRoll(31).equals(Toma.LOCATION_NORTH_ISLAND), "31 -> North Island");
		check("MT1-028.roll_59", Toma.selectLocationForRoll(59).equals(Toma.LOCATION_NORTH_ISLAND), "59 -> North Island");
		check("MT1-028.roll_60", Toma.selectLocationForRoll(60).equals(Toma.LOCATION_NORTH_ISLAND), "60 -> North Island");
		check("MT1-028.roll_61", Toma.selectLocationForRoll(61).equals(Toma.LOCATION_MITHRIL_MINES), "61 -> Mithril Mines");
		check("MT1-028.roll_89", Toma.selectLocationForRoll(89).equals(Toma.LOCATION_MITHRIL_MINES), "89 -> Mithril Mines");
		
		int coal = 0, island = 0, mithril = 0;
		for (int r = 0; r < Toma.ROLL_BOUND; r++)
		{
			final Location loc = Toma.selectLocationForRoll(r);
			if (loc.equals(Toma.LOCATION_COAL_MINES)) coal++;
			else if (loc.equals(Toma.LOCATION_NORTH_ISLAND)) island++;
			else if (loc.equals(Toma.LOCATION_MITHRIL_MINES)) mithril++;
		}
		check("MT1-028.distribution_90", (coal == 30) && (island == 31) && (mithril == 29),
			"coal=" + coal + ", island=" + island + ", mithril=" + mithril);
	}
	
	private static void testMT1_029_WorldRegionLifecycle() throws Exception
	{
		GeneralConfig.GRIDS_ALWAYS_ON = false;
		GeneralConfig.GRID_NEIGHBOR_TURNON_TIME = 1;
		GeneralConfig.GRID_NEIGHBOR_TURNOFF_TIME = 1;
		
		final WorldRegion[][][] grid = World.getWorldRegions();
		final WorldRegion regA = grid[20][20][8];
		final WorldRegion regB = grid[21][20][8];
		final WorldRegion regC = grid[22][20][8];
		final DummyPlayable player = new DummyPlayable(900001);
		
		// Ensure clean inactive state
		regA.setActive(false);
		regB.setActive(false);
		regC.setActive(false);
		waitUntil(() -> !regA.isAIActive() && !regB.isAIActive() && !regC.isAIActive(), 2000);
		
		// 1. Enter A -> A active immediately, B active after TurnOnTime, C still inactive
		regA.addVisibleObject(player);
		check("MT1-029.enter_A_immediate", regA.isActive(), "regA active immediately");
		waitUntil(regB::isActive, 2500);
		check("MT1-029.neighbor_B_activated", regB.isActive() && !regC.isActive(),
			"regB=" + regB.isActive() + ", regC=" + regC.isActive());
		
		// 2. Walk A -> B (B is already active as neighbor of A) -> C MUST activate!
		regA.removeVisibleObject(player);
		regB.addVisibleObject(player);
		waitUntil(regC::isActive, 2500);
		check("MT1-029.walk_A_to_B_activates_C", regC.isActive(), "regC activated after walking into already-active regB");
		
		// 3. Walk B -> C -> A must go to sleep after TurnOffTime while B and C stay active!
		regB.removeVisibleObject(player);
		regC.addVisibleObject(player);
		waitUntil(() -> !regA.isActive(), 3000);
		check("MT1-029.walk_B_to_C_sleeps_A", !regA.isActive() && regB.isActive() && regC.isActive(),
			"regA=" + regA.isActive() + ", regB=" + regB.isActive() + ", regC=" + regC.isActive());
		
		// 4. Leave C and briefly return before TurnOffTime -> deactivation cancelled, C remains active!
		GeneralConfig.GRID_NEIGHBOR_TURNOFF_TIME = 2;
		regC.removeVisibleObject(player);
		Thread.sleep(400);
		regC.addVisibleObject(player);
		Thread.sleep(2200);
		check("MT1-029.return_cancels_deactivation", regC.isActive(), "regC remained active after return before TurnOffTime");
		
		// Cleanup
		GeneralConfig.GRID_NEIGHBOR_TURNOFF_TIME = 1;
		regC.removeVisibleObject(player);
		waitUntil(() -> !regC.isActive() && !regB.isActive(), 3000);
	}
	
	private static void testMT1_030_BossSleepExemptionAndRegen() throws Exception
	{
		final WorldRegion[][][] grid = World.getWorldRegions();
		final WorldRegion reg = grid[30][30][8];
		reg.setActive(true);
		waitUntil(reg::isAIActive, 2000);
		
		final Monster mob = new Monster(makeTemplate(20001, "Monster", "Gremlin", 1000.0, 50.0));
		final RaidBoss rb = new RaidBoss(makeTemplate(25001, "RaidBoss", "TestRaidBoss", 10000.0, 200.0));
		final GrandBoss baium = new GrandBoss(makeTemplate(29020, "GrandBoss", "Baium", 50000.0, 500.0));
		final GrandBoss orfen = new GrandBoss(makeTemplate(29014, "GrandBoss", "Orfen", 50000.0, 500.0));
		
		check("MT1-030.exemption_flags",
			!mob.isExemptFromRegionSleep() && rb.isExemptFromRegionSleep() && baium.isExemptFromRegionSleep() && orfen.isExemptFromRegionSleep(),
			"mob=" + mob.isExemptFromRegionSleep() + ", rb=" + rb.isExemptFromRegionSleep()
				+ ", baium=" + baium.isExemptFromRegionSleep() + ", orfen=" + orfen.isExemptFromRegionSleep());
		
		reg.addVisibleObject(mob);
		reg.addVisibleObject(rb);
		reg.addVisibleObject(baium);
		reg.addVisibleObject(orfen);
		mob.setWorldRegion(reg);
		rb.setWorldRegion(reg);
		baium.setWorldRegion(reg);
		orfen.setWorldRegion(reg);
		
		// Drop all 4 to 10% HP
		mob.getStatus().setCurrentHp(100.0, false);
		rb.getStatus().setCurrentHp(1000.0, false);
		baium.getStatus().setCurrentHp(5000.0, false);
		orfen.getStatus().setCurrentHp(5000.0, false);
		
		// Put region to sleep (no players)
		reg.setActive(false);
		waitUntil(() -> !reg.isAIActive(), 2000);
		Thread.sleep(200); // let switchAI(false) finish
		
		final double mobHpAfterSleep = mob.getCurrentHp();
		final double rbHpAfterSleep = rb.getCurrentHp();
		final double baiumHpAfterSleep = baium.getCurrentHp();
		final double orfenHpAfterSleep = orfen.getCurrentHp();
		
		// Wait > 1 regen tick (3000ms default creature regen period)
		Thread.sleep(3600);
		
		check("MT1-030.mob_paused_while_sleeping",
			mob.getCurrentHp() == mobHpAfterSleep,
			"mob HP before=" + mobHpAfterSleep + ", after=" + mob.getCurrentHp());
		check("MT1-030.raidboss_regens_without_players",
			rb.getCurrentHp() > rbHpAfterSleep,
			"rb HP before=" + rbHpAfterSleep + ", after=" + rb.getCurrentHp());
		check("MT1-030.baium_regens_without_players",
			baium.getCurrentHp() > baiumHpAfterSleep,
			"baium HP before=" + baiumHpAfterSleep + ", after=" + baium.getCurrentHp());
		check("MT1-030.orfen_regens_without_players",
			orfen.getCurrentHp() > orfenHpAfterSleep,
			"orfen HP before=" + orfenHpAfterSleep + ", after=" + orfen.getCurrentHp());
		
		// Wake region -> ordinary mob resumes HP regeneration
		reg.setActive(true);
		waitUntil(reg::isAIActive, 2000);
		Thread.sleep(3600);
		check("MT1-030.mob_resumes_regen_on_wake",
			mob.getCurrentHp() > mobHpAfterSleep,
			"mob HP after wake=" + mob.getCurrentHp());
		
		// Stop regen tasks cleanly
		mob.getStatus().stopHpMpRegeneration();
		rb.getStatus().stopHpMpRegeneration();
		baium.getStatus().stopHpMpRegeneration();
		orfen.getStatus().stopHpMpRegeneration();
		reg.removeVisibleObject(mob);
		reg.removeVisibleObject(rb);
		reg.removeVisibleObject(baium);
		reg.removeVisibleObject(orfen);
	}
	
	private static void testMT1_031_TomaOverdueTimerOnSleepAndWake() throws Exception
	{
		final AtomicLong clock = new AtomicLong(1_000_000L);
		final Queue<Integer> rolls = new ArrayDeque<>();
		rolls.add(45); // North Island (repeat if already on Island)
		rolls.add(75); // Mithril Mines
		rolls.add(10); // Coal Mines
		
		final Field fExec = org.l2jmobius.gameserver.scripting.ScriptEngine.class.getDeclaredField("SCRIPT_EXECUTOR");
		fExec.setAccessible(true);
		final Object exec = fExec.get(null);
		final Field fCur = exec.getClass().getDeclaredField("_currentExecutingScript");
		fCur.setAccessible(true);
		fCur.set(exec, java.nio.file.Paths.get("./data/scripts/ai/areas/DwarvenVillage/Toma/Toma.java"));
		
		final Constructor<Toma> ctor = Toma.class.getDeclaredConstructor(LongSupplier.class, IntSupplier.class, boolean.class);
		ctor.setAccessible(true);
		final Toma tomaScript = ctor.newInstance(
			(LongSupplier) clock::get,
			(IntSupplier) () -> rolls.isEmpty() ? 45 : rolls.poll(),
			false);
		
		// Create a real Npc for Toma on North Island in a sleeping region
		final AtomicInteger moveCount = new AtomicInteger();
		final Npc tomaNpc = new Npc(makeTemplate(Toma.TOMA, "Folk", "Toma", 1000.0, 10.0))
		{
			@Override
			public void teleToLocation(org.l2jmobius.gameserver.interfaces.ILocational loc, boolean randomOffset)
			{
				setXYZInvisible(loc.getX(), loc.getY(), loc.getZ());
				moveCount.incrementAndGet();
			}
			
			@Override
			public boolean isSpawned()
			{
				return true;
			}
		};
		tomaNpc.setXYZInvisible(Toma.LOCATION_NORTH_ISLAND.getX(), Toma.LOCATION_NORTH_ISLAND.getY(), Toma.LOCATION_NORTH_ISLAND.getZ());
		
		final WorldRegion[][][] grid = World.getWorldRegions();
		final WorldRegion islandReg = grid[40][40][8];
		islandReg.setActive(false);
		waitUntil(() -> !islandReg.isAIActive(), 2000);
		islandReg.addVisibleObject(tomaNpc);
		tomaNpc.setWorldRegion(islandReg);
		
		// Wire Toma script fields via reflection
		final Field fToma = Toma.class.getDeclaredField("_toma");
		fToma.setAccessible(true);
		fToma.set(tomaScript, tomaNpc);
		
		final Field fNext = Toma.class.getDeclaredField("_nextTeleportAtMs");
		fNext.setAccessible(true);
		fNext.setLong(tomaScript, clock.get() + Toma.TELEPORT_DELAY_MS);
		
		final Method mOnWake = Toma.class.getDeclaredMethod("onRegionActivated");
		mOnWake.setAccessible(true);
		final Method mOnTimer = Toma.class.getDeclaredMethod("onTeleportTimerExpired");
		mOnTimer.setAccessible(true);
		
		tomaNpc.setRegionWakeListener(() ->
		{
			try
			{
				mOnWake.invoke(tomaScript);
			}
			catch (Exception e)
			{
				throw new RuntimeException(e);
			}
		});
		
		// 1. Control before deadline (t = 1799s): wake region -> must NOT teleport early!
		clock.addAndGet(1_799_000L);
		islandReg.setActive(true);
		waitUntil(islandReg::isAIActive, 2000);
		Thread.sleep(150);
		check("MT1-031.control_before_1800s", moveCount.get() == 0,
			"moves=" + moveCount.get() + ", nextAt=" + fNext.getLong(tomaScript));
		
		// Put back to sleep
		islandReg.setActive(false);
		waitUntil(() -> !islandReg.isAIActive(), 2000);
		
		// 2. Experiment 1: Timer expires at t = 1801s while sleeping -> 0 teleports while asleep
		clock.addAndGet(2_000L); // now +1801s
		mOnTimer.invoke(tomaScript);
		check("MT1-031.deferred_while_asleep_1801s", moveCount.get() == 0,
			"0 teleports while region sleeping at 1801s");
		
		// Wake region -> 1 overdue callback fires (roll=45 -> North Island repeat, nextAt = now + 1800s)
		final long wakeTime1 = clock.get();
		islandReg.setActive(true);
		waitUntil(() -> {
			try { return fNext.getLong(tomaScript) == wakeTime1 + Toma.TELEPORT_DELAY_MS; }
			catch (Exception e) { return false; }
		}, 2000);
		check("MT1-031.overdue_fires_on_wake_1801s_repeat_allowed",
			fNext.getLong(tomaScript) == (wakeTime1 + Toma.TELEPORT_DELAY_MS),
			"overdue fired on wake (repeat roll=45 kept Island), nextAt=" + fNext.getLong(tomaScript));
		
		// 3. Experiment 2: Sleep for 3601s (> 1 hour) -> still 0 teleports while asleep; wake fires 1 overdue teleport (roll=75 -> Mithril Mines)
		islandReg.setActive(false);
		waitUntil(() -> !islandReg.isAIActive(), 2000);
		clock.addAndGet(3_601_000L);
		mOnTimer.invoke(tomaScript);
		check("MT1-031.deferred_while_asleep_3601s", moveCount.get() == 0,
			"0 teleports while sleeping for 3601s");
		
		final long wakeTime2 = clock.get();
		islandReg.setActive(true);
		waitUntil(() -> moveCount.get() == 1, 2000);
		check("MT1-031.overdue_fires_once_on_wake_3601s",
			(moveCount.get() == 1)
				&& (tomaNpc.getX() == Toma.LOCATION_MITHRIL_MINES.getX())
				&& (fNext.getLong(tomaScript) == (wakeTime2 + Toma.TELEPORT_DELAY_MS)),
			"moves=" + moveCount.get() + ", pos=(" + tomaNpc.getX() + "," + tomaNpc.getY() + "," + tomaNpc.getZ() + "), nextAt=" + fNext.getLong(tomaScript));
		
		tomaScript.unload(false);
		islandReg.removeVisibleObject(tomaNpc);
	}
	
	public static void main(String[] args) throws Exception
	{
		org.l2jmobius.gameserver.config.NpcConfig.RAID_HP_REGEN_MULTIPLIER = 1.0;
		org.l2jmobius.gameserver.config.NpcConfig.RAID_MP_REGEN_MULTIPLIER = 1.0;
		org.l2jmobius.gameserver.config.PlayerConfig.HP_REGEN_MULTIPLIER = 1.0;
		org.l2jmobius.gameserver.config.PlayerConfig.MP_REGEN_MULTIPLIER = 1.0;
		org.l2jmobius.gameserver.config.NpcConfig.MAX_DRIFT_RANGE = 300;
		org.l2jmobius.gameserver.config.ServerConfig.SCRIPT_ROOT = new java.io.File("./data/scripts");
		ThreadPool.init();
		World.init();
		try
		{
			testMT1_026_and_028_TomaSelectionAndInitialSpawn();
			testMT1_029_WorldRegionLifecycle();
			testMT1_030_BossSleepExemptionAndRegen();
			testMT1_031_TomaOverdueTimerOnSleepAndWake();
		}
		finally
		{
			ThreadPool.shutdown();
		}
		
		System.out.println("SUMMARY: passed=" + _passed + ", failed=" + _failed);
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
