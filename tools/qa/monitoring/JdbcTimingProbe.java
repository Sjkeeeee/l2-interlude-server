package org.l2jmobius.commons.database;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class JdbcTimingProbe
{
	public static void main(String[] args) throws Exception
	{
		final AtomicBoolean closed = new AtomicBoolean();
		final SQLException expected = new SQLException("fixture");
		final var statement = (PreparedStatement) Proxy.newProxyInstance(JdbcTimingProbe.class.getClassLoader(), new Class<?>[] { PreparedStatement.class }, (proxy, method, input) ->
		{
			return switch (method.getName())
			{
				case "executeUpdate" -> 3;
				case "executeQuery" -> throw expected;
				default -> null;
			};
		});
		final var original = (Connection) Proxy.newProxyInstance(JdbcTimingProbe.class.getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, input) ->
		{
			if ("close".equals(method.getName()))
			{
				closed.set(true);
			}
			return "prepareStatement".equals(method.getName()) ? statement : null;
		});
		try (Connection connection = JdbcTiming.wrap(original);
			PreparedStatement prepared = connection.prepareStatement("SELECT 1"))
		{
			if ((JdbcTiming.original(connection) != original) || (prepared.getConnection() != connection) || (prepared.executeUpdate() != 3))
			{
				throw new AssertionError("JDBC delegation");
			}
			try
			{
				prepared.executeQuery();
				throw new AssertionError("Expected SQLException");
			}
			catch (SQLException error)
			{
				if (error != expected)
				{
					throw new AssertionError(error);
				}
			}
		}
		if (!closed.get())
		{
			throw new AssertionError("Connection not closed");
		}
		System.out.println("JDBC возвращает исходные результаты и ошибки, проброс close проверен.");
	}
}
