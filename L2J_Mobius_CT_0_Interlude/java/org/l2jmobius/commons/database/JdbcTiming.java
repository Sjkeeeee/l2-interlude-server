package org.l2jmobius.commons.database;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;

import org.l2jmobius.commons.monitoring.Monitoring;

/** Optional instrumentation around JDBC execution. The original Hikari connection still owns the resource. */
final class JdbcTiming implements InvocationHandler
{
	private final Object _delegate;
	private final Connection _connection;

	private JdbcTiming(Object delegate, Connection connection)
	{
		_delegate = delegate;
		_connection = connection;
	}

	static Connection wrap(Connection delegate)
	{
		return proxy(Connection.class, delegate, null);
	}

	static Connection original(Connection connection)
	{
		if (Proxy.isProxyClass(connection.getClass()) && (Proxy.getInvocationHandler(connection) instanceof JdbcTiming timing))
		{
			return (Connection) timing._delegate;
		}
		return connection;
	}

	private static <T> T proxy(Class<T> type, T delegate, Connection connection)
	{
		return type.cast(Proxy.newProxyInstance(JdbcTiming.class.getClassLoader(), new Class<?>[] { type }, new JdbcTiming(delegate, connection)));
	}

	@Override
	public Object invoke(Object proxy, Method method, Object[] args) throws Throwable
	{
		final String name = method.getName();
		if ("equals".equals(name))
		{
			return proxy == args[0];
		}
		if ("getConnection".equals(name) && (_connection != null))
		{
			return _connection;
		}
		if (("unwrap".equals(name) || "isWrapperFor".equals(name)) && (args[0] instanceof Class<?> type) && type.isInstance(proxy))
		{
			return "unwrap".equals(name) ? proxy : true;
		}

		final boolean timed = (_connection != null) && name.startsWith("execute");
		final long start = timed ? System.nanoTime() : 0;
		try
		{
			final Object result = method.invoke(_delegate, args);
			if (proxy instanceof Connection connection)
			{
				return switch (result)
				{
					case CallableStatement statement -> proxy(CallableStatement.class, statement, connection);
					case PreparedStatement statement -> proxy(PreparedStatement.class, statement, connection);
					case Statement statement -> proxy(Statement.class, statement, connection);
					case null -> null;
					default -> result;
				};
			}
			return result;
		}
		catch (InvocationTargetException error)
		{
			throw error.getCause();
		}
		finally
		{
			if (timed)
			{
				Monitoring.observeQuery(System.nanoTime() - start);
			}
		}
	}
}
