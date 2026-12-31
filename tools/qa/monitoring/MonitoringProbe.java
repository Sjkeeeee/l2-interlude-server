package org.l2jmobius.commons.monitoring;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

public final class MonitoringProbe
{
	public static void main(String[] args) throws Exception
	{
		final PrometheusMetrics.Timer timer = new PrometheusMetrics.Timer();
		timer.observe(12_000);
		timer.observe(200_000_000L);
		final var server = Monitoring.listen(0, metrics ->
		{
			metrics.gauge("test_players", 42);
			timer.append(metrics, "test_query_seconds");
		});
		try (HttpClient client = HttpClient.newHttpClient())
		{
			final String ip = server.getAddress().getAddress().getHostAddress();
			if (!"127.0.0.1".equals(ip))
			{
				throw new AssertionError(ip);
			}
			final URI path = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/metrics");
			final var response = client.send(HttpRequest.newBuilder(path).GET().build(), HttpResponse.BodyHandlers.ofString());
			if ((response.statusCode() != 200) || !response.body().contains("test_players 42\n")
				|| !response.body().contains("test_query_seconds_bucket{le=\"+Inf\"} 2\n")
				|| !response.body().contains("test_query_seconds_count 2\n"))
			{
				throw new AssertionError("Invalid metrics response");
			}
			final var denied = client.send(HttpRequest.newBuilder(path).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
			if (denied.statusCode() != 405)
			{
				throw new AssertionError("Metrics must be read-only");
			}
			final var notFound = client.send(HttpRequest.newBuilder(URI.create(path + "/other")).GET().build(), HttpResponse.BodyHandlers.discarding());
			if (notFound.statusCode() != 404)
			{
				throw new AssertionError("Unexpected metrics path");
			}
		}
		finally
		{
			server.stop(0);
		}
		System.out.println("Экспортёр, histogram и loopback проверены.");
	}
}
