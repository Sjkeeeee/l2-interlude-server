package org.l2jmobius.commons.monitoring;

import java.util.concurrent.atomic.LongAdder;

/** Formats the Prometheus text exposition and aggregates elapsed time without retaining samples. */
public final class PrometheusMetrics
{
	private final StringBuilder _output = new StringBuilder(4096);

	public void gauge(String name, long value)
	{
		type(name, "gauge");
		sample(name, "", Long.toString(value));
	}

	public void type(String name, String type)
	{
		_output.append("# TYPE ").append(name).append(' ').append(type).append('\n');
	}

	public void sample(String name, String labels, Number value)
	{
		sample(name, labels, value.toString());
	}

	private void sample(String name, String labels, String value)
	{
		_output.append(name).append(labels).append(' ').append(value).append('\n');
	}

	@Override
	public String toString()
	{
		return _output.toString();
	}

	public static final class Timer
	{
		private static final long[] BOUNDS = { 100_000, 500_000, 1_000_000, 5_000_000, 10_000_000, 25_000_000, 50_000_000, 100_000_000, 250_000_000, 500_000_000, 1_000_000_000 };
		private final LongAdder[] _buckets = new LongAdder[BOUNDS.length + 1];
		private final LongAdder _totalNanos = new LongAdder();

		public Timer()
		{
			for (int i = 0; i < _buckets.length; ++i)
			{
				_buckets[i] = new LongAdder();
			}
		}

		public void observe(long elapsed)
		{
			int bucket = 0;
			while ((bucket < BOUNDS.length) && (elapsed > BOUNDS[bucket]))
			{
				++bucket;
			}
			_buckets[bucket].increment();
			_totalNanos.add(elapsed);
		}

		public void append(PrometheusMetrics metrics, String name)
		{
			metrics.type(name, "histogram");
			long count = 0;
			for (int i = 0; i < BOUNDS.length; ++i)
			{
				count += _buckets[i].sum();
				metrics.sample(name + "_bucket", "{le=\"" + (BOUNDS[i] / 1e9) + "\"}", count);
			}
			count += _buckets[BOUNDS.length].sum();
			metrics.sample(name + "_bucket", "{le=\"+Inf\"}", count);
			metrics.sample(name + "_count", "", count);
			metrics.sample(name + "_sum", "", _totalNanos.sum() / 1e9);
		}
	}
}
