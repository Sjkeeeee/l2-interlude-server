package org.l2jmobius.commons.database;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.commons.network.ConnectionConfig;
import org.l2jmobius.commons.network.packet.PacketExecutor;
import org.l2jmobius.commons.network.packet.ReadablePacket;
import org.l2jmobius.gameserver.network.GameClient;

/** Offline regression for shutdown admission and the JDBC transaction boundary. */
public class ShutdownPersistenceSmoke
{
	public static void main(String[] args) throws Exception
	{
		final List<String> calls = new ArrayList<>();
		final Connection connection = fakeConnection(calls, false);
		DatabaseFactory.writeTransaction(connection, _ -> calls.add("write"));
		require(calls.equals(List.of("autocommit:false", "write", "commit")), "The complete snapshot commits once");

		calls.clear();
		final SQLException failedWrite = new SQLException("fixture write failure");
		try
		{
			DatabaseFactory.writeTransaction(connection, _ ->
			{
				calls.add("write");
				throw failedWrite;
			});
			throw new AssertionError("Expected a failed transaction");
		}
		catch (SQLException e)
		{
			require(e == failedWrite && calls.equals(List.of("autocommit:false", "write", "rollback")), "A failed snapshot rolls back");
		}

		calls.clear();
		try
		{
			DatabaseFactory.writeTransaction(fakeConnection(calls, true), _ -> { throw failedWrite; });
			throw new AssertionError("Expected a failed transaction with failed rollback");
		}
		catch (SQLException e)
		{
			require((e == failedWrite) && (e.getSuppressed().length == 1), "Rollback failure preserves the original cause");
		}

		testNetworkDrain();
		System.out.println("Shutdown persistence smoke: commit, rollback, and packet quiescence PASS");
	}

	private static Connection fakeConnection(List<String> calls, boolean failRollback)
	{
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] { Connection.class }, (_, method, args) ->
		{
			final String name = method.getName();
			calls.add(name.equals("setAutoCommit") ? "autocommit:" + args[0] : name);
			if (failRollback && name.equals("rollback"))
			{
				throw new SQLException("fixture rollback failure");
			}
			return null;
		});
	}

	private static void testNetworkDrain() throws InterruptedException
	{
		final ConnectionConfig config = new ConnectionConfig(new InetSocketAddress("127.0.0.1", 0));
		config.threadPoolSize = 1;
		final PacketExecutor<GameClient> executor = new PacketExecutor<>(config);
		final CountDownLatch started = new CountDownLatch(1);
		final CountDownLatch finish = new CountDownLatch(1);
		final AtomicInteger writes = new AtomicInteger();
		try
		{
			executor.execute(packet(() ->
			{
				started.countDown();
				try
				{
					finish.await();
					writes.incrementAndGet();
				}
				catch (InterruptedException e)
				{
					Thread.currentThread().interrupt();
				}
			}));
			require(started.await(5, TimeUnit.SECONDS), "In-flight work started");
			executor.execute(packet(writes::incrementAndGet));
			require(!executor.stopAndAwait(1), "Stop waits for an in-flight write");
			executor.execute(packet(writes::incrementAndGet));
		}
		finally
		{
			finish.countDown();
			require(executor.stopAndAwait(5000), "Workers terminated before persistence");
		}
		require(writes.get() == 1, "Only the original in-flight write could finish");
	}

	private static ReadablePacket<GameClient> packet(Runnable action)
	{
		return new ReadablePacket<>()
		{
			@Override
			public boolean read()
			{
				return true;
			}

			@Override
			public void run()
			{
				action.run();
			}
		};
	}

	private static void require(boolean condition, String label)
	{
		if (!condition)
		{
			throw new AssertionError(label);
		}
	}
}
