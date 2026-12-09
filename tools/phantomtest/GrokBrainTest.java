import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.chat.GrokBrain;

/**
 * Unit test of the phantom Grok brain with a mocked HTTP transport (no network, no game server).
 * Run: tools/phantomtest/run.sh
 */
public class GrokBrainTest
{
	private static int _failed;
	private static int _passed;
	
	private static void check(String name, boolean ok)
	{
		if (ok)
		{
			_passed++;
			System.out.println("PASS " + name);
		}
		else
		{
			_failed++;
			System.out.println("FAIL " + name);
		}
	}
	
	private static final class Mock implements GrokBrain.Transport
	{
		final AtomicInteger calls = new AtomicInteger();
		String url;
		String key;
		String body;
		Duration timeout;
		final GrokBrain.Response response;
		final boolean hang;
		final boolean fail;
		
		Mock(GrokBrain.Response response, boolean hang, boolean fail)
		{
			this.response = response;
			this.hang = hang;
			this.fail = fail;
		}
		
		@Override
		public CompletableFuture<GrokBrain.Response> post(String u, String k, String b, Duration t)
		{
			calls.incrementAndGet();
			url = u;
			key = k;
			body = b;
			timeout = t;
			if (hang)
			{
				return new CompletableFuture<>(); // never completes
			}
			if (fail)
			{
				return CompletableFuture.failedFuture(new java.io.IOException("connection refused"));
			}
			return CompletableFuture.completedFuture(response);
		}
	}
	
	private static String ok(String content)
	{
		return "{\"id\":\"x\",\"object\":\"chat.completion\",\"model\":\"grok-4.20-0309-non-reasoning\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":" + content + ",\"refusal\":null},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":9,\"total_tokens\":129}}";
	}
	
	private static String run(GrokBrain brain, GrokBrain.Facts f, List<String> history) throws Exception
	{
		return brain.reply(f, history).get(5, TimeUnit.SECONDS);
	}
	
	public static void main(String[] args) throws Exception
	{
		PhantomConfig.GROK_API_URL = "https://api.x.ai/v1/chat/completions";
		PhantomConfig.GROK_MODEL = "grok-4.20-0309-non-reasoning";
		PhantomConfig.GROK_TIMEOUT_MS = 300;
		PhantomConfig.GROK_MAX_REPLY_CHARS = 90;
		
		final GrokBrain.Facts f = new GrokBrain.Facts("Vasya\"Pupkin", 34, "elven knight", "school", "Пасека", "Глудио", "DarkLegion", "качаешься на споте", "Soulshot: No Grade 15, Animal Bone 200", "ты принял приглашение в пати", "Tester", 33, "Пасека", "C, кап 51 лвл");
		final List<String> history = new ArrayList<>(List.of("Tester: привет, ты где качаешься?", "Vasya\"Pupkin: на пасеке", "Tester: можно с тобой?\nновая строка"));
		
		// 1. No key: never calls the transport, completes with null (router uses templates).
		PhantomConfig.GROK_API_KEY = "";
		Mock m = new Mock(new GrokBrain.Response(200, ok("\"да\"")), false, false);
		GrokBrain b = new GrokBrain(m);
		check("no key -> not available", !b.isAvailable());
		check("no key -> null answer", run(b, f, history) == null);
		check("no key -> no HTTP call", m.calls.get() == 0);
		
		// 2. Normal answer.
		PhantomConfig.GROK_API_KEY = "test-key-not-real";
		m = new Mock(new GrokBrain.Response(200, ok("\"Vasya\\\"Pupkin: го, кидай пати \\u0021\\nя на пасеке\"")), false, false);
		b = new GrokBrain(m);
		final String a = run(b, f, history);
		check("available with a key", b.isAvailable());
		check("one HTTP call", m.calls.get() == 1);
		check("endpoint", "https://api.x.ai/v1/chat/completions".equals(m.url));
		check("bearer key passed to transport", "test-key-not-real".equals(m.key));
		check("timeout passed", m.timeout.toMillis() == 300);
		check("model in body", m.body.contains("\"model\":\"grok-4.20-0309-non-reasoning\""));
		check("system prompt has persona and facts", m.body.contains("\"role\":\"system\"") && m.body.contains("школьник") && m.body.contains("Пасека") && m.body.contains("DarkLegion") && m.body.contains("Animal Bone 200") && m.body.contains("кап 51"));
		check("history: own line is assistant", m.body.contains("{\"role\":\"assistant\",\"content\":\"на пасеке\"}"));
		check("history: player lines are user", m.body.contains("{\"role\":\"user\",\"content\":\"Tester: привет, ты где качаешься?\"}"));
		check("json escaping (quote, newline)", m.body.contains("Vasya\\\"Pupkin") && m.body.contains("можно с тобой?\\nновая строка"));
		check("max_tokens and no stream", m.body.contains("\"max_tokens\":90") && m.body.contains("\"stream\":false"));
		check("answer cleaned (own name prefix, newline, \\u escape)", "го, кидай пати ! я на пасеке".equals(a));
		System.out.println("     answer: " + a);
		
		// 3. Long answer capped, markdown and quotes stripped.
		m = new Mock(new GrokBrain.Response(200, ok("\"\\\"**" + "а".repeat(200) + "**\\\"\"")), false, false);
		final String longA = run(new GrokBrain(m), f, history);
		check("capped to GrokMaxReplyChars", (longA != null) && (longA.length() == 90) && !longA.contains("*"));
		
		// 4. Errors -> null (template fallback).
		check("HTTP 500 -> null", run(new GrokBrain(new Mock(new GrokBrain.Response(500, "{\"error\":\"x\"}"), false, false)), f, history) == null);
		check("HTTP 429 -> null", run(new GrokBrain(new Mock(new GrokBrain.Response(429, "rate limited"), false, false)), f, history) == null);
		check("malformed JSON -> null", run(new GrokBrain(new Mock(new GrokBrain.Response(200, "{\"choices\":[{\"message\":{\"content\":\"unterminated"), false, false)), f, history) == null);
		check("no choices -> null", run(new GrokBrain(new Mock(new GrokBrain.Response(200, "{\"error\":{\"message\":\"bad\"}}"), false, false)), f, history) == null);
		check("null content -> null", run(new GrokBrain(new Mock(new GrokBrain.Response(200, ok("null")), false, false)), f, history) == null);
		check("empty content -> null", run(new GrokBrain(new Mock(new GrokBrain.Response(200, ok("\"   \"")), false, false)), f, history) == null);
		check("transport exception -> null", run(new GrokBrain(new Mock(null, false, true)), f, history) == null);
		final long t0 = System.nanoTime();
		final String hung = run(new GrokBrain(new Mock(null, true, false)), f, history);
		final long ms = (System.nanoTime() - t0) / 1_000_000;
		check("timeout -> null after ~GrokTimeoutMs (" + ms + " ms)", (hung == null) && (ms >= 250) && (ms < 2000));
		
		// 5. Empty history still ends with a user message.
		m = new Mock(new GrokBrain.Response(200, ok("\"ку\"")), false, false);
		run(new GrokBrain(m), f, List.of());
		check("empty history -> a user turn", m.body.contains("{\"role\":\"user\",\"content\":\"Tester: (молчит)\"}"));
		
		System.out.println(_passed + " passed, " + _failed + " failed");
		System.exit(_failed == 0 ? 0 : 1);
	}
}
