import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.ListenersContainer;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;

/** Run with the built GameServer.jar on the Java 27 classpath. */
public class CoreLifecycleSmoke
{
	public static void main(String[] args) throws Exception
	{
		final int objectId = 1000001;
		final WorldObject stale = new TestObject(objectId);
		final WorldObject current = new TestObject(objectId);
		World.addObject(current);
		World.removeObject(stale);
		require(World.findObject(objectId) == current, "Stale cleanup removed a replacement world object");
		World.removeObject(current);
		require(World.findObject(objectId) == null, "The current world object was retained");

		final int rounds = 2048;
		final ListenersContainer container = new ListenersContainer();
		final EventType event = EventType.ON_PLAYER_LOGOUT;
		try (var executor = Executors.newFixedThreadPool(2))
		{
			for (int i = 0; i < rounds; i++)
			{
				final var previous = container.addListener(new ConsumerEventListener(container, event, _ -> { }, null));
				final var replacement = new ConsumerEventListener(container, event, _ -> { }, null);
				final CountDownLatch ready = new CountDownLatch(1);
				final var remove = executor.submit(() ->
				{
					ready.await();
					return container.removeListener(previous);
				});
				final var add = executor.submit(() ->
				{
					ready.await();
					return container.addListener(replacement);
				});
				ready.countDown();
				remove.get(10, TimeUnit.SECONDS);
				add.get(10, TimeUnit.SECONDS);
				require(container.getListeners(event).contains(replacement), "Concurrent removal lost an event listener");
				replacement.unregisterMe();
				require(!container.hasListener(event), "The removed listener's queue was retained");
			}
		}
		System.out.println("Core lifecycle smoke: world ownership and " + rounds + " listener rounds PASS");
	}

	private static void require(boolean condition, String message)
	{
		if (!condition)
		{
			throw new AssertionError(message);
		}
	}

	private static final class TestObject extends WorldObject
	{
		private TestObject(int objectId)
		{
			super(objectId);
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
