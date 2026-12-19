import java.lang.management.ManagementFactory;
import java.util.Arrays;

import com.sun.management.ThreadMXBean;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Allocation and equivalence fixture for the two World scan APIs used by CreatureAI.canParty. No DB or network. */
public class PartySkillScanPerf
{
	private static final int RANGE = 512;
	private static final int OPS = 150_000;
	private static volatile int sink;

	public static void main(String[] args) throws Exception
	{
		final var field = World.class.getDeclaredField("_worldRegions");
		field.setAccessible(true);
		final var grid = (WorldRegion[][][]) field.get(null);
		final int z = -World.WORLD_Z_MIN / World.Z_REGION_SIZE;
		final var region = new WorldRegion(World.OFFSET_X, World.OFFSET_Y, z);
		region.setSurroundingRegions(new WorldRegion[] { region });
		grid[World.OFFSET_X][World.OFFSET_Y][z] = region;
		final var actor = new Probe(1, true, true, false, 0, 7);
		region.addVisibleObject(actor); // Must not count the actor itself.
		for (Probe extra : new Probe[]
		{
			new Probe(2, true, true, false, RANGE + 1, 7), // Too far.
			new Probe(3, true, true, false, 100, 8), // Far instance.
			new Probe(4, false, true, false, 100, 7), // Blocked LoS.
			new Probe(5, true, false, false, 100, 7), // Another faction.
			new Probe(6, true, true, true, 100, 7) // Buff already present.
		})
		{
			region.addVisibleObject(extra);
		}
		check(actor, false);
		final Probe eligible = new Probe(7, true, true, false, RANGE, 7);
		region.addVisibleObject(eligible);
		check(actor, true); // Range inclusive; at least one recipient despite other exclusions.
		region.removeVisibleObject(eligible);
		check(actor, false);
		if (legacy(null, RANGE) || first(null, RANGE))
		{
			throw new AssertionError("Null actor should not have a recipient");
		}

		// 64 nearby actors that require a full scan because they already have the buff.
		for (int i = 0; i < 64; i++)
		{
			region.addVisibleObject(new Probe(100 + i, true, true, true, 100 + i, 7));
		}
		final ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
		if (!bean.isThreadAllocatedMemorySupported())
		{
			throw new AssertionError("HotSpot allocation counter is unavailable");
		}
		bean.setThreadAllocatedMemoryEnabled(true);
		warmup(actor);
		measure("full-scan/no recipient", actor, false, bean);
		region.addVisibleObject(eligible);
		warmup(actor);
		measure("one eligible recipient", actor, true, bean);
	}

	private static void warmup(Probe actor)
	{
		run(actor, PartySkillScanPerf::legacy, 35_000);
		run(actor, PartySkillScanPerf::first, 35_000);
	}

	private static void check(Probe actor, boolean expected)
	{
		if ((legacy(actor, RANGE) != expected) || (first(actor, RANGE) != expected))
		{
			throw new AssertionError("Unexpected recipient result: " + expected);
		}
	}

	private static boolean legacy(Probe actor, int range)
	{
		int total = 0;
		int affected = 0;
		for (Probe target : World.getVisibleObjectsInRange(actor, Probe.class, range))
		{
			if (!target.lineOfSight)
			{
				continue;
			}
			if (target.sameClan)
			{
				total++;
				if (target.hasEffect)
				{
					affected++;
				}
			}
		}
		return affected < total;
	}

	private static boolean first(Probe actor, int range)
	{
		return World.getFirstVisibleObjectInRange(actor, Probe.class, range, p -> p.lineOfSight && p.sameClan && !p.hasEffect) != null;
	}

	private interface Scan
	{
		boolean test(Probe actor, int range);
	}

	private static int run(Probe actor, Scan scan, int n)
	{
		int hits = 0;
		for (int i = 0; i < n; i++)
		{
			hits += scan.test(actor, RANGE) ? 1 : 0;
		}
		sink = hits;
		return hits;
	}

	private static void measure(String name, Probe actor, boolean expected, ThreadMXBean bean)
	{
		final Scan[] modes = { PartySkillScanPerf::legacy, PartySkillScanPerf::first };
		final long[][] alloc = new long[2][5];
		final long[][] time = new long[2][5];
		final long tid = Thread.currentThread().threadId();
		for (int round = 0; round < 5; round++)
		{
			for (int slot = 0; slot < 2; slot++)
			{
				final int mode = (round + slot) % 2;
				final long allocatedBefore = bean.getThreadAllocatedBytes(tid);
				final long before = System.nanoTime();
				final int hits = run(actor, modes[mode], OPS);
				time[mode][round] = (System.nanoTime() - before) / OPS;
				alloc[mode][round] = (bean.getThreadAllocatedBytes(tid) - allocatedBefore) / OPS;
				if (hits != (expected ? OPS : 0))
				{
					throw new AssertionError("Unexpected benchmark result");
				}
			}
		}
		for (int mode = 0; mode < 2; mode++)
		{
			Arrays.sort(time[mode]);
			Arrays.sort(alloc[mode]);
			System.out.printf("%s %s: median %d bytes/op, %d ns/op%n", name, mode == 0 ? "list" : "first", alloc[mode][2], time[mode][2]);
		}
	}

	private static final class Probe extends WorldObject
	{
		final boolean lineOfSight;
		final boolean sameClan;
		final boolean hasEffect;
		final int instanceId;

		Probe(int id, boolean lineOfSight, boolean sameClan, boolean hasEffect, int x, int instanceId)
		{
			super(id);
			this.lineOfSight = lineOfSight;
			this.sameClan = sameClan;
			this.hasEffect = hasEffect;
			this.instanceId = instanceId;
			setXYZ(x, 0, 0);
		}

		@Override
		public int getInstanceId()
		{
			return instanceId;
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
	}
}
