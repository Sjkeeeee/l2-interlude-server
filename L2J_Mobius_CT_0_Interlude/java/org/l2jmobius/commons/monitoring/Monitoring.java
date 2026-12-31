package org.l2jmobius.commons.monitoring;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.sun.net.httpserver.HttpServer;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.ConfigReader;

public final class Monitoring
{
	private static final Logger LOGGER = Logger.getLogger(Monitoring.class.getName());
	private static final Path CONFIG = Path.of("config", "Monitoring.ini");
	private static final PrometheusMetrics.Timer QUERIES = new PrometheusMetrics.Timer();
	private static volatile boolean _enabled;

	public static boolean isEnabled()
	{
		return _enabled;
	}

	public static void start(int defaultPort, Consumer<PrometheusMetrics> service)
	{
		if (!Files.isRegularFile(CONFIG))
		{
			return;
		}
		final ConfigReader config = new ConfigReader(CONFIG.toString());
		if (!config.getBoolean("MetricsEnabled", false))
		{
			return;
		}
		final int port = config.getInt("MetricsPort", defaultPort);
		if ((port < 1) || (port > 65535))
		{
			LOGGER.warning("Мониторинг не запущен: MetricsPort должен быть в диапазоне 1–65535.");
			return;
		}
		try
		{
			final HttpServer endpoint = listen(port, metrics ->
			{
				appendJvm(metrics);
				ThreadPool.appendMetrics(metrics);
				DatabaseFactory.appendMetrics(metrics);
				QUERIES.append(metrics, "l2dex_db_query_seconds");
				service.accept(metrics);
			});
			Runtime.getRuntime().addShutdownHook(new Thread(() -> endpoint.stop(0), "StopMetrics"));
			_enabled = true;
			LOGGER.info("Метрики Prometheus доступны на 127.0.0.1:" + port + "/metrics");
		}
		catch (IOException e)
		{
			LOGGER.log(Level.WARNING, "Не удалось запустить мониторинг на порту " + port, e);
		}
	}

	static HttpServer listen(int port, Consumer<PrometheusMetrics> collector) throws IOException
	{
		final HttpServer endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
		endpoint.createContext("/metrics", exchange ->
		{
			try (exchange)
			{
				if (!"/metrics".equals(exchange.getRequestURI().getPath()))
				{
					exchange.sendResponseHeaders(404, -1);
					return;
				}
				if (!"GET".equals(exchange.getRequestMethod()))
				{
					exchange.getResponseHeaders().set("Allow", "GET");
					exchange.sendResponseHeaders(405, -1);
					return;
				}
				final byte[] response;
				try
				{
					final PrometheusMetrics metrics = new PrometheusMetrics();
					collector.accept(metrics);
					response = metrics.toString().getBytes(StandardCharsets.UTF_8);
				}
				catch (RuntimeException error)
				{
					LOGGER.log(Level.WARNING, "Не удалось собрать метрики.", error);
					exchange.sendResponseHeaders(503, -1);
					return;
				}
				exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
				exchange.getResponseHeaders().set("Cache-Control", "no-store");
				exchange.sendResponseHeaders(200, response.length);
				exchange.getResponseBody().write(response);
			}
		});
		endpoint.start();
		return endpoint;
	}

	public static void observeQuery(long elapsed)
	{
		QUERIES.observe(elapsed);
	}

	private static void appendJvm(PrometheusMetrics metrics)
	{
		final var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
		metrics.gauge("l2dex_jvm_heap_used_bytes", memory.getUsed());
		metrics.gauge("l2dex_jvm_heap_committed_bytes", memory.getCommitted());
		metrics.gauge("l2dex_jvm_heap_max_bytes", memory.getMax());
		metrics.gauge("l2dex_jvm_live_threads", ManagementFactory.getThreadMXBean().getThreadCount());
		long collections = 0;
		long milliseconds = 0;
		for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans())
		{
			collections += Math.max(0, collector.getCollectionCount());
			milliseconds += Math.max(0, collector.getCollectionTime());
		}
		metrics.type("l2dex_jvm_gc_collections_total", "counter");
		metrics.sample("l2dex_jvm_gc_collections_total", "", collections);
		metrics.type("l2dex_jvm_gc_seconds_total", "counter");
		metrics.sample("l2dex_jvm_gc_seconds_total", "", milliseconds / 1000.0);
	}
}
