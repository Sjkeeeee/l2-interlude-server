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

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldRegion;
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

	private static final class TimedEffect extends AbstractEffect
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
