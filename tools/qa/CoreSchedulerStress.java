import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Delayed;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.CreatureAI;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.templates.CreatureTemplate;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.mechanics.effects.AbstractEffect;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.AbstractFunction;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncAdd;
import org.l2jmobius.gameserver.taskmanagers.AttackStanceTaskManager;
import org.l2jmobius.gameserver.taskmanagers.CreatureFollowTaskManager;
import org.l2jmobius.gameserver.taskmanagers.DecayTaskManager;
import org.l2jmobius.gameserver.util.StatSet;

/** Run on Java 27 with GameServer.jar and its libraries, from a test game directory. */
public class CoreSchedulerStress
{
	private static final int WORKERS = 6;
	private static final int CYCLES_PER_WORKER = 768;
	private static final int PASSES = 2;
	private static final int FIRST_TEST_ID = 1_500_000;
	private static final int MIB = 1024 * 1024;
	private static final CreatureTemplate TEMPLATE = new CreatureTemplate(new StatSet());
	private static final Skill SKILL = timedSkill();
	private static final Queue<WeakReference<Object>> RETIRED = new ConcurrentLinkedQueue<>();
	private static final AtomicLong PEAK_HEAP = new AtomicLong();
	private static final AtomicLong PEAK_THREADS = new AtomicLong();

	public static void main(String[] args) throws Exception
	{
		NpcConfig.DEFAULT_CORPSE_TIME = 300;
		PlayerConfig.EFFECT_TICK_RATIO = 60_000;
		org.l2jmobius.gameserver.config.GeneralConfig.GRID_NEIGHBOR_TURNON_TIME = 60;
		org.l2jmobius.gameserver.config.GeneralConfig.GRID_NEIGHBOR_TURNOFF_TIME = 60;
		ThreadPool.init();
		try
		{
			final var decay = DecayTaskManager.getInstance();
			final var stance = AttackStanceTaskManager.getInstance();
			final var followers = CreatureFollowTaskManager.getInstance();
			final var anchor = new TestCreature(FIRST_TEST_ID - 1);
			anchor.setSpawned(true);

			final WorldRegion left = new WorldRegion(0, 0, 0);
			final WorldRegion right = new WorldRegion(1, 0, 0);
			left.setSurroundingRegions(new WorldRegion[]
			{
				left,
				right
			});
			right.setSurroundingRegions(new WorldRegion[]
			{
				right,
				left
			});
			final ScheduledThreadPoolExecutor timerPool = scheduler();
			testDecayFailure(decay);
			testEffectRemovalDuringStart(timerPool);
			testEffectRemovalBeforePublication(timerPool);
			testDeactivationSuperseded();
			final long heapBefore = collectHeap();
			final int threadsBefore = threads();
			final long timersBefore = longTimers(timerPool);
			require(left.isSurroundingRegion(right), "Adjacent regions were not recognized");
			for (int pass = 0; pass < PASSES; pass++)
			{
				stressPass(pass, left, right, anchor, decay, stance, followers);
				require(ManagementFactory.getThreadMXBean().findDeadlockedThreads() == null, "A JVM deadlock was detected");
				require(left.getVisibleObjects().isEmpty() && right.getVisibleObjects().isEmpty(), "A region retained despawned actors");
			}
			final long heapAfter = collectHeap();
			final int threadsAfter = threads();
			final long retained = RETIRED.stream().filter(reference -> reference.get() != null).count();
			final long timersAfter = longTimers(timerPool);
			require(retained == 0, "Sampled actors or remote regions remained reachable: " + retained);
			require(timersAfter <= timersBefore, "The scheduled queue retained long-lived tasks: " + timersBefore + " -> " + timersAfter);
			require(heapAfter <= heapBefore + (16L * MIB), "Post-GC heap grew by more than 16 MiB");
			require(threadsAfter <= threadsBefore + 4, "Worker threads remained after the last cycle");
			System.out.printf("Core scheduler stress PASS: cycles=%d, sampled=%d, retained=%d, long-lived timers=%d/%d, heap bytes before/peak/after=%d/%d/%d, threads before/peak/after=%d/%d/%d%n",
				WORKERS * CYCLES_PER_WORKER * PASSES, RETIRED.size(), retained, timersBefore, timersAfter,
				heapBefore, PEAK_HEAP.get(), heapAfter, threadsBefore, PEAK_THREADS.get(), threadsAfter);
		}
		finally
		{
			ThreadPool.shutdown();
		}
		final var retired = ThreadPool.schedule(() ->
		{
			throw new AssertionError("Task submitted after shutdown was executed");
		}, 1);
		require((retired == null) || retired.isCancelled(), "A rejected task left a future that never completes");
	}

	private static void stressPass(int pass, WorldRegion left, WorldRegion right, Creature anchor, DecayTaskManager decay, AttackStanceTaskManager stance, CreatureFollowTaskManager followers) throws Exception
	{
		final var executor = Executors.newFixedThreadPool(WORKERS, Thread.ofPlatform().daemon().factory());
		try
		{
			final List<java.util.concurrent.Future<?>> workers = new ArrayList<>();
			final var start = new CountDownLatch(1);
			for (int worker = 0; worker < WORKERS; worker++)
			{
				final int workerId = worker;
				workers.add(executor.submit(() ->
				{
					await(start);
					for (int i = 0; i < CYCLES_PER_WORKER; i++)
					{
						final int id = FIRST_TEST_ID + (((pass * WORKERS) + workerId) * CYCLES_PER_WORKER) + i;
						final var creature = new TestCreature(id);
						creature.setSpawned(true);
						World.addObject(creature);
						creature.setWorldRegion(left);
						left.addVisibleObject(creature);
						creature.getAI().startFollow(anchor);
						stance.addAttackStanceTask(creature);
						decay.add(creature);
						final BuffInfo buff = new BuffInfo(creature, creature, SKILL);
						buff.addEffect(new TimedEffect(null, null));
						creature.getEffectList().add(buff);
						require(!creature.getEffectList().getBuffs().isEmpty(), "An active effect was not added");

						left.removeVisibleObject(creature);
						creature.setWorldRegion(right);
						right.addVisibleObject(creature);
						final WorldRegion distant = new WorldRegion(id, 0, 0);
						require(!left.isSurroundingRegion(distant), "A distant region was accepted as adjacent");
						if ((i % 64) == 0)
						{
							left.setActive(true);
							left.setActive(false);
							RETIRED.add(new WeakReference<>(creature));
							RETIRED.add(new WeakReference<>(distant));
							PEAK_HEAP.accumulateAndGet(heap(), Math::max);
							PEAK_THREADS.accumulateAndGet(threads(), Math::max);
						}

						creature.deleteMe();
						World.removeObject(creature);
						creature.setSpawned(false);
						require(World.findObject(id) == null, "World lookup retained a departed actor");
						require(decay.getRemainingTime(creature) == Long.MAX_VALUE, "Decay retained a despawned actor");
						require(!stance.hasAttackStanceTask(creature) && !followers.isFollowing(creature), "AI retained a despawned actor");
						require(creature.getEffectList().getBuffs().isEmpty(), "An effect survived actor cleanup");
					}
				}));
			}
			start.countDown();
			for (var worker : workers)
			{
				worker.get(40, TimeUnit.SECONDS);
			}
		}
		finally
		{
			executor.shutdownNow();
			require(executor.awaitTermination(5, TimeUnit.SECONDS), "Stress workers did not terminate");
		}
	}

	private static void testEffectRemovalDuringStart(ScheduledThreadPoolExecutor timerPool) throws Exception
	{
		final long before = longTimers(timerPool);
		final var creature = new TestCreature(FIRST_TEST_ID - 2);
		creature.setSpawned(true);
		final var entered = new CountDownLatch(1);
		final var resume = new CountDownLatch(1);
		final var buff = new BuffInfo(creature, creature, SKILL);
		buff.addEffect(new TimedEffect(entered, resume));
		try (var executor = Executors.newSingleThreadExecutor())
		{
			final var application = executor.submit(() -> creature.getEffectList().add(buff));
			try
			{
				await(entered);
				creature.getEffectList().remove(SkillFinishType.REMOVED, buff);
			}
			finally
			{
				resume.countDown();
			}
			application.get(10, TimeUnit.SECONDS);
		}
		require(creature.getEffectList().getBuffs().isEmpty(), "A removed effect was listed after application resumed");
		require(longTimers(timerPool) <= before, "The removed effect scheduled a new tick");
	}

	private static void testEffectRemovalBeforePublication(ScheduledThreadPoolExecutor timerPool) throws Exception
	{
		final long before = longTimers(timerPool);
		final var statPublications = new AtomicLong();
		final var creature = new TestCreature(FIRST_TEST_ID - 4)
		{
			@Override
			public void addStatFunc(AbstractFunction func)
			{
				statPublications.incrementAndGet();
				super.addStatFunc(func);
			}
		};
		creature.setSpawned(true);
		final var entered = new CountDownLatch(1);
		final var resume = new CountDownLatch(1);
		final var buff = new BuffInfo(creature, creature, SKILL);
		buff.addEffect(new TimedEffect(null, null)
		{
			@Override
			public List<AbstractFunction> getStatFuncs(Creature effector, Creature effected, Skill skill)
			{
				entered.countDown();
				await(resume);
				return List.of(new FuncAdd(Stat.POWER_ATTACK_SPEED, 0x40, this, 12, null));
			}
		});
		try (var executor = Executors.newSingleThreadExecutor())
		{
			final var application = executor.submit(() -> creature.getEffectList().add(buff));
			try
			{
				await(entered);
				creature.getEffectList().remove(SkillFinishType.REMOVED, buff);
			}
			finally
			{
				resume.countDown();
			}
			application.get(10, TimeUnit.SECONDS);
		}
		require(statPublications.get() == 0, "A removed buff published stats");
		require(creature.getAbnormalVisualEffects() == 0, "A removed buff published visuals");
		require(longTimers(timerPool) <= before, "A removed buff retained a timer");
		final var ordinary = new BuffInfo(creature, creature, SKILL);
		ordinary.addEffect(new TimedEffect(null, null)
		{
			@Override
			public List<AbstractFunction> getStatFuncs(Creature effector, Creature effected, Skill skill)
			{
				return List.of(new FuncAdd(Stat.POWER_ATTACK_SPEED, 0x40, this, 12, null));
			}
		});
		creature.getEffectList().add(ordinary);
		require(statPublications.get() == 1, "An ordinary buff did not publish stats");
		require(creature.getAbnormalVisualEffects() != 0, "An ordinary buff did not publish visuals");
		creature.getEffectList().remove(SkillFinishType.REMOVED, ordinary);
		require(creature.getAbnormalVisualEffects() == 0, "An ordinary buff left stale visuals");
		System.out.println("Buff apply/removal order PASS");
	}

	private static void testDeactivationSuperseded() throws Exception
	{
		final var region = new WorldRegion(World.OFFSET_X, World.OFFSET_Y, 8);
		final var neighbor = new WorldRegion(World.OFFSET_X + 1, World.OFFSET_Y, 8);
		region.setSurroundingRegions(new WorldRegion[] { region, neighbor });
		neighbor.setSurroundingRegions(new WorldRegion[] { neighbor, region });
		// Isolate one real World lookup slot without allocating the whole server grid.
		final var gridField = World.class.getDeclaredField("_worldRegions");
		gridField.setAccessible(true);
		final var grid = (WorldRegion[][][]) gridField.get(null);
		final int z = -World.WORLD_Z_MIN / World.Z_REGION_SIZE;
		require(grid[World.OFFSET_X][World.OFFSET_Y][z] == null, "Fixture expected an unloaded grid");
		grid[World.OFFSET_X][World.OFFSET_Y][z] = region;
		final var entered = new CountDownLatch(1);
		final var resume = new CountDownLatch(1);
		final var armed = new AtomicBoolean();
		final var teardownCalls = new AtomicLong();
		final var visibilityCalls = new AtomicLong();
		final var object = new WorldObject(FIRST_TEST_ID - 5)
		{
			@Override
			public boolean isAutoAttackable(Creature attacker)
			{
				return false;
			}

			@Override
			public void sendInfo(Player player)
			{
				visibilityCalls.incrementAndGet();
			}

			@Override
			public boolean isAttackable()
			{
				if (armed.compareAndSet(true, false))
				{
					entered.countDown();
					await(resume);
					return true;
				}
				return false;
			}

			@Override
			public Attackable asAttackable()
			{
				teardownCalls.incrementAndGet();
				throw new AssertionError("Stale teardown reached an actor");
			}
		};
		object.setWorldRegion(region);
		region.addVisibleObject(object);
		final var monsterActivations = new AtomicLong();
		final var monster = new TestCreature(FIRST_TEST_ID - 7)
		{
			@Override
			public boolean isMonster()
			{
				return true;
			}
		};
		monster.setAI(new CreatureAI(monster)
		{
			@Override
			public void setIntentionActive()
			{
				monsterActivations.incrementAndGet();
			}

			@Override
			public void describeStateToPlayer(Player player)
			{
			}
		});
		monster.setXYZ(0, 0, 0);
		monster.setSpawned(true);
		monster.setWorldRegion(region);
		region.addVisibleObject(monster);
		region.setActive(true);
		awaitRegionIdle(region);
		require(region.isActive(), "Region failed normal activation");
		armed.set(true);
		region.setActive(false);
		final var entrant = new WorldObject(FIRST_TEST_ID - 6)
		{
			@Override
			public boolean isPlayer()
			{
				return true;
			}

			@Override
			public boolean isPlayable()
			{
				return true;
			}

			@Override
			public boolean isAutoAttackable(Creature attacker)
			{
				return false;
			}

			@Override
			public void sendInfo(Player player)
			{
			}
		};
		entrant.setXYZ(0, 0, 0);
		entrant.setWorldRegion(region);
		try
		{
			await(entered);
			region.addVisibleObject(entrant);
			require(region.isActive(), "Visibility did not reactivate immediately for the entrant");
			require(!region.isAIActive(), "Region AI became active while prior teardown was still in-flight");
			World.addVisibleObject(entrant, region);
			require(visibilityCalls.get() == 1, "The returning player was not sent its nearby object");
			require(monsterActivations.get() == 0, "Visibility started monster AI before old teardown returned");
			require(region.areNeighborsActive() && neighbor.areNeighborsActive(), "The entrant lost immediate geodata coverage while AI was pending");
			require(!region.areNeighborsEmpty() && !neighbor.areNeighborsEmpty(), "A region with a pending activation looked empty");
		}
		finally
		{
			resume.countDown();
		}
		awaitRegionIdle(region);
		require(region.isActive() && region.isAIActive(), "Region lost a newer activation request");
		require(region.areNeighborsActive(), "Neighbor count did not reflect activation");
		require(teardownCalls.get() == 0, "Superseded region teardown reached the actor");
		require(monsterActivations.get() == 1, "Deferred visibility activation was not replayed exactly once");
		region.removeVisibleObject(object);
		region.removeVisibleObject(monster);
		region.removeVisibleObject(entrant);
		region.setActive(false);
		awaitRegionIdle(region);
		require(!region.isActive() && !region.areNeighborsActive(), "Region failed normal deactivation");
		grid[World.OFFSET_X][World.OFFSET_Y][z] = null;
		System.out.println("Region deactivation/reactivation order PASS");
	}

	private static void awaitRegionIdle(WorldRegion region) throws Exception
	{
		final var field = WorldRegion.class.getDeclaredField("_aiUpdateScheduled");
		field.setAccessible(true);
		final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline)
		{
			synchronized (region)
			{
				if (!field.getBoolean(region))
				{
					return;
				}
			}
			Thread.sleep(1);
		}
		throw new AssertionError("Region AI worker did not settle");
	}

	private static void testDecayFailure(DecayTaskManager decay)
	{
		final var observed = new CountDownLatch(1);
		final var failing = new TestCreature(FIRST_TEST_ID - 3)
		{
			@Override
			public void onDecay()
			{
				throw new IllegalStateException("Expected test decay failure");
			}
		};
		final var healthy = new TestCreature(FIRST_TEST_ID - 4)
		{
			@Override
			public void onDecay()
			{
				observed.countDown();
			}
		};
		NpcConfig.DEFAULT_CORPSE_TIME = -1;
		try
		{
			decay.add(failing);
			awaitDecay(decay, failing);
			decay.add(healthy);
			await(observed);
			require(decay.getRemainingTime(healthy) == Long.MAX_VALUE, "A processed timer still retained its actor");
		}
		finally
		{
			NpcConfig.DEFAULT_CORPSE_TIME = 300;
		}
	}

	private static void awaitDecay(DecayTaskManager decay, Creature creature)
	{
		final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while ((decay.getRemainingTime(creature) != Long.MAX_VALUE) && (System.nanoTime() < end))
		{
			try
			{
				Thread.sleep(10);
			}
			catch (InterruptedException e)
			{
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
		}
		require(decay.getRemainingTime(creature) == Long.MAX_VALUE, "The failing decay timer remained registered");
	}

	private static Skill timedSkill()
	{
		final var settings = new StatSet();
		settings.set("skill_id", 1_000_001);
		settings.set("level", 1);
		settings.set("operateType", "A2");
		settings.set("abnormalTime", 300);
		settings.set("abnormalVisualEffect", "DOT_POISON");
		return new Skill(settings);
	}

	private static ScheduledThreadPoolExecutor scheduler() throws ReflectiveOperationException
	{
		final var field = ThreadPool.class.getDeclaredField("SCHEDULED_POOL");
		field.setAccessible(true);
		return (ScheduledThreadPoolExecutor) field.get(null);
	}

	private static long longTimers(ScheduledThreadPoolExecutor pool)
	{
		// Periodic server heartbeats can be absent from the queue while running.
		// A tick leaked by this fixture would remain queued for roughly a minute.
		return pool.getQueue().stream().filter(task -> ((Delayed) task).getDelay(TimeUnit.SECONDS) > 5).count();
	}

	private static long heap()
	{
		return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
	}

	private static long collectHeap() throws InterruptedException
	{
		for (int i = 0; i < 3; i++)
		{
			System.gc();
			Thread.sleep(60);
		}
		return heap();
	}

	private static int threads()
	{
		return ManagementFactory.getThreadMXBean().getThreadCount();
	}

	private static void await(CountDownLatch latch)
	{
		try
		{
			require(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for the concurrent operation");
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			throw new AssertionError(e);
		}
	}

	private static void require(boolean condition, String message)
	{
		if (!condition)
		{
			throw new AssertionError(message);
		}
	}

	private static class TestCreature extends Creature
	{
		TestCreature(int id)
		{
			super(id, TEMPLATE);
		}

		@Override
		public int getLevel()
		{
			return 1;
		}

		@Override
		public boolean isAutoAttackable(Creature attacker)
		{
			return false;
		}

		@Override
		public void sendInfo(Player player)
		{
		}

		@Override
		public void updateAbnormalEffect()
		{
		}

		@Override
		public Item getActiveWeaponInstance()
		{
			return null;
		}

		@Override
		public Weapon getActiveWeaponItem()
		{
			return null;
		}

		@Override
		public Item getSecondaryWeaponInstance()
		{
			return null;
		}

		@Override
		public ItemTemplate getSecondaryWeaponItem()
		{
			return null;
		}
	}

	private static class TimedEffect extends AbstractEffect
	{
		private final CountDownLatch _entered;
		private final CountDownLatch _resume;

		private TimedEffect(CountDownLatch entered, CountDownLatch resume)
		{
			super(null, null, effectSettings(), new StatSet());
			_entered = entered;
			_resume = resume;
		}

		@Override
		public void onStart(Creature effector, Creature effected, Skill skill)
		{
			if (_entered != null)
			{
				_entered.countDown();
				await(_resume);
			}
		}

		private static StatSet effectSettings()
		{
			final var settings = new StatSet();
			settings.set("name", "Lifecycle fixture");
			settings.set("ticks", 1);
			return settings;
		}
	}
}
