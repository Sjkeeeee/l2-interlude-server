/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomParty;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.PhantomStage;
import org.l2jmobius.gameserver.custom.phantom.PhantomStores;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Grok (xAI) answers for a live player's direct address, through the OpenAI-compatible chat completions endpoint (GrokApiUrl, default
 * https://api.x.ai/v1/chat/completions) with model GrokModel (default grok-4.20-0309-non-reasoning: the cheapest non-reasoning model, fast replies).
 * <ul>
 * <li>Available only when GrokApiKey is set: with an empty key nothing is ever sent and the router stays on templates.</li>
 * <li>The router ({@link PhantomChatRouter}) calls it only for direct addresses of live players and inside every limit (per phantom, per player,
 * hourly budget); timeout, HTTP error, bad JSON or an empty answer complete with null and the router silently uses the template answer.</li>
 * <li>Prompt: the phantom's persona and facts (name, level, class, place, town, clan, store, party decision, a KB hunting zone for the asker's
 * level, the server stage) and the last GrokHistoryLines lines of this conversation.</li>
 * <li>Non-blocking: java.net.http.HttpClient.sendAsync on a small daemon pool; game threads never wait for the network.</li>
 * </ul>
 */
public class GrokBrain implements PhantomChatBrain
{
	private static final Logger LOGGER = Logger.getLogger(GrokBrain.class.getName());
	
	/** HTTP transport (replaced by a mock in tests). */
	public interface Transport
	{
		CompletableFuture<Response> post(String url, String apiKey, String jsonBody, Duration timeout);
	}
	
	public record Response(int status, String body)
	{
	}
	
	/** What the model knows about the phantom (built from the game objects, or directly in tests). */
	public record Facts(String name, int level, String className, String persona, String place, String town, String clan, String activity, String store, String party, String senderName, int senderLevel, String spotForSender, String stage, String relationshipSummary, String senderGearSummary)
	{
		public Facts(String name, int level, String className, String persona, String place, String town, String clan, String activity, String store, String party, String senderName, int senderLevel, String spotForSender, String stage)
		{
			this(name, level, className, persona, place, town, clan, activity, store, party, senderName, senderLevel, spotForSender, stage, "", "");
		}
	}
	
	private final Transport _transport;
	
	public GrokBrain()
	{
		this(new HttpTransport());
	}
	
	public GrokBrain(Transport transport)
	{
		_transport = transport;
	}
	
	@Override
	public String name()
	{
		return "grok";
	}
	
	@Override
	public boolean isAvailable()
	{
		return (PhantomConfig.GROK_API_KEY != null) && !PhantomConfig.GROK_API_KEY.isBlank();
	}
	
	@Override
	public CompletableFuture<String> reply(ChatEvent event, List<String> history)
	{
		if (!isAvailable() || !event.kind().isDirectAddress())
		{
			return CompletableFuture.completedFuture(null);
		}
		final Facts facts;
		try
		{
			facts = facts(event);
		}
		catch (Exception e)
		{
			return CompletableFuture.completedFuture(null);
		}
		return reply(facts, history);
	}
	
	/** The call itself (also the entry point of the unit test). */
	public CompletableFuture<String> reply(Facts facts, List<String> history)
	{
		if (!isAvailable())
		{
			return CompletableFuture.completedFuture(null);
		}
		final String body = requestJson(facts, history);
		final CompletableFuture<Response> call;
		try
		{
			call = _transport.post(PhantomConfig.GROK_API_URL, PhantomConfig.GROK_API_KEY, body, Duration.ofMillis(PhantomConfig.GROK_TIMEOUT_MS));
		}
		catch (Exception e)
		{
			return CompletableFuture.completedFuture(null);
		}
		return call.thenApply(r ->
		{
			if ((r == null) || (r.status() != 200))
			{
				if (r != null)
				{
					LOGGER.fine("Phantoms: Grok HTTP " + r.status());
				}
				return (String) null;
			}
			return clean(parseContent(r.body()), facts.name());
		}).completeOnTimeout(null, PhantomConfig.GROK_TIMEOUT_MS, TimeUnit.MILLISECONDS).exceptionally(e -> null);
	}
	
	// ------------------------------------------------------------------ prompt
	
	static Facts facts(ChatEvent event)
	{
		final Player me = event.phantom();
		final Player other = event.sender();
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(me);
		String activity = "стоишь в городе";
		String place = "";
		String town = "";
		if (brain != null)
		{
			place = brain.placeRu();
			town = PhantomManager.townRu(brain.getHomeTown());
			activity = switch (brain.getState())
			{
				case FARM, REST, TRAVEL -> "качаешься на споте";
				case SHOP -> "сидишь в личной лавке";
				case FOLLOW -> "в пати, идёшь за лидером";
				case DEAD -> "тебя только что убили, ждёшь воскрешения";
				case RETURN -> "возвращаешься в город по свитку";
				default -> "стоишь в городе";
			};
			if (PhantomConfig.COGNITIVE_AI_ENABLED)
			{
				final String goalRu = PhantomUtilityPlanner.getInstance().describeCurrentGoalRu(me.getObjectId(), PhantomCraftShopManager.isCrafterClass(me.getPlayerClass()));
				if ((goalRu != null) && !goalRu.isBlank())
				{
					activity = activity + " (цель: " + goalRu + ")";
				}
			}
		}
		String party = "";
		if (event.kind() == ChatEvent.Kind.PARTY_INVITE)
		{
			party = switch (event.text())
			{
				case PhantomParty.ACCEPT -> "ты принял приглашение в пати";
				case PhantomParty.HIGH -> "ты отказался от пати: приглашающий намного выше тебя по уровню";
				case PhantomParty.LOW -> "ты отказался от пати: приглашающий намного ниже тебя по уровню";
				case PhantomParty.FULL -> "ты отказался: пати полная";
				case PhantomParty.BUSY -> "ты отказался от пати: сейчас занят";
				default -> "ты отказался от пати, без особой причины";
			};
		}
		String spot = "";
		if (other != null)
		{
			final PhantomSpots.Spot s = PhantomSpots.pick(Math.max(1, other.getLevel()), "any");
			if ((s != null) && (s.nameRu() != null))
			{
				spot = s.nameRu();
			}
		}
		final String store = PhantomStores.priceFacts(me);
		final String stage = PhantomStage.enabled() ? PhantomStage.name(PhantomStage.current()) + (PhantomStage.levelCap() > 0 ? ", кап " + PhantomStage.levelCap() + " лвл" : "") : "";
		final String rel = (PhantomConfig.RELATIONSHIP_ENABLED && (other != null)) ? PhantomRelationshipMemory.getInstance().describeRelationshipRu(me.getObjectId(), other.getObjectId()) : "";
		final String gear = (PhantomConfig.RELATIONSHIP_ENABLED && (other != null)) ? PhantomRelationshipMemory.inspectPlayerGearSummary(other) : "";
		return new Facts(me.getName(), me.getLevel(), me.getPlayerClass().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ("MYSTIC".equals(PhantomGear.kind(me)) ? " (маг)" : ""), PhantomChat.persona(me), place, town, me.getClan() == null ? "" : me.getClan().getName(), activity, store == null ? "" : store, party, other == null ? "" : other.getName(), other == null ? 0 : other.getLevel(), spot, stage, rel, gear);
	}
	
	static String personaRu(String persona)
	{
		return switch (persona == null ? "" : persona)
		{
			case "polite" -> "вежливый и дружелюбный, пишешь аккуратно";
			case "toxic" -> "дерзкий, любишь подколоть, но без мата и без оскорблений";
			case "school" -> "школьник, пишешь коротко, с ошибками и \"лол\"";
			case "veteran" -> "олдфаг, играешь с хроник C1, немного ворчишь";
			default -> "обычный игрок";
		};
	}
	
	public static String systemPrompt(Facts f)
	{
		final StringBuilder sb = new StringBuilder(600);
		sb.append("Ты игрок Lineage 2 Interlude на русском сервере, ник ").append(f.name()).append(", ").append(f.level()).append(" уровень, класс ").append(f.className()).append(". ");
		sb.append("Характер: ").append(personaRu(f.persona())).append(". ");
		sb.append("Сейчас ты ").append(f.activity());
		if (!f.place().isEmpty())
		{
			sb.append(" (").append(f.place()).append(")");
		}
		sb.append(". ");
		if (!f.town().isEmpty())
		{
			sb.append("Твой город: ").append(f.town()).append(". ");
		}
		if (!f.clan().isEmpty())
		{
			sb.append("Твой клан: ").append(f.clan()).append(". ");
		}
		if (!f.store().isEmpty())
		{
			sb.append("В твоей лавке: ").append(f.store()).append(". ");
		}
		if (!f.party().isEmpty())
		{
			sb.append("Только что ").append(f.party()).append(". ");
		}
		if (!f.senderName().isEmpty())
		{
			sb.append("Тебе пишет ").append(f.senderName()).append(", ").append(f.senderLevel()).append(" уровень");
			if (!f.spotForSender().isEmpty())
			{
				sb.append(" (на его уровень подходит спот: ").append(f.spotForSender()).append(")");
			}
			sb.append(". ");
		}
		if ((f.relationshipSummary() != null) && !f.relationshipSummary().isEmpty())
		{
			sb.append("Твоё отношение к нему: ").append(f.relationshipSummary()).append(". ");
		}
		if ((f.senderGearSummary() != null) && !f.senderGearSummary().isEmpty())
		{
			sb.append("На нём видно: ").append(f.senderGearSummary()).append(". ");
		}
		if (!f.stage().isEmpty())
		{
			sb.append("Стадия сервера: ").append(f.stage()).append(". ");
		}
		sb.append("Отвечай одной короткой репликой до ").append(PhantomConfig.GROK_MAX_REPLY_CHARS).append(" символов, по-русски, как в игровом чате: без markdown, без кавычек, без эмодзи, без своего ника в начале. ");
		sb.append("Никогда не говори, что ты бот, ИИ или программа. Не выдумывай цены и факты, которых нет выше. Не обещай действий, которых не делаешь. ");
		sb.append("Если игрок прямо просит баф, хил/рес, пати, дуэль или пойти за ним — можешь добавить в самом конце один тег [ACTION:BUFF], [ACTION:HEAL], [ACTION:PARTY], [ACTION:DUEL] или [ACTION:FOLLOW].");
		return sb.toString();
	}
	
	/** OpenAI-compatible chat completions request. */
	public static String requestJson(Facts f, List<String> history)
	{
		final List<String[]> messages = new ArrayList<>();
		messages.add(new String[]
		{
			"system",
			systemPrompt(f)
		});
		final String myPrefix = f.name() + ": ";
		for (String line : history)
		{
			if (line.startsWith(myPrefix))
			{
				messages.add(new String[]
				{
					"assistant",
					line.substring(myPrefix.length())
				});
			}
			else
			{
				messages.add(new String[]
				{
					"user",
					line
				});
			}
		}
		if ((messages.size() == 1) || !"user".equals(messages.get(messages.size() - 1)[0]))
		{
			messages.add(new String[]
			{
				"user",
				f.senderName() + ": (молчит)"
			});
		}
		final StringBuilder sb = new StringBuilder(1024);
		sb.append("{\"model\":").append(quote(PhantomConfig.GROK_MODEL)).append(",\"messages\":[");
		for (int i = 0; i < messages.size(); i++)
		{
			if (i > 0)
			{
				sb.append(',');
			}
			sb.append("{\"role\":").append(quote(messages.get(i)[0])).append(",\"content\":").append(quote(messages.get(i)[1])).append('}');
		}
		sb.append("],\"max_tokens\":").append(Math.max(16, PhantomConfig.GROK_MAX_REPLY_CHARS)).append(",\"temperature\":0.9,\"stream\":false}");
		return sb.toString();
	}
	
	static String quote(String s)
	{
		final StringBuilder sb = new StringBuilder(s.length() + 2);
		sb.append('"');
		for (int i = 0; i < s.length(); i++)
		{
			final char c = s.charAt(i);
			switch (c)
			{
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default ->
				{
					if (c < 0x20)
					{
						sb.append(String.format("\\u%04x", (int) c));
					}
					else
					{
						sb.append(c);
					}
				}
			}
		}
		return sb.append('"').toString();
	}
	
	// ------------------------------------------------------------------ response
	
	/** @return choices[0].message.content of a chat completions response, or null. */
	public static String parseContent(String json)
	{
		if (json == null)
		{
			return null;
		}
		final int choices = json.indexOf("\"choices\"");
		if (choices < 0)
		{
			return null;
		}
		final int message = json.indexOf("\"message\"", choices);
		if (message < 0)
		{
			return null;
		}
		int i = json.indexOf("\"content\"", message);
		if (i < 0)
		{
			return null;
		}
		i += 9;
		while ((i < json.length()) && (Character.isWhitespace(json.charAt(i)) || (json.charAt(i) == ':')))
		{
			i++;
		}
		if ((i >= json.length()) || (json.charAt(i) != '"'))
		{
			return null; // null content
		}
		final StringBuilder sb = new StringBuilder();
		for (i++; i < json.length(); i++)
		{
			final char c = json.charAt(i);
			if (c == '"')
			{
				return sb.toString();
			}
			if (c == '\\')
			{
				if (++i >= json.length())
				{
					return null;
				}
				final char e = json.charAt(i);
				switch (e)
				{
					case 'n' -> sb.append('\n');
					case 't' -> sb.append('\t');
					case 'r' -> sb.append('\r');
					case 'b' -> sb.append('\b');
					case 'f' -> sb.append('\f');
					case 'u' ->
					{
						if ((i + 4) >= json.length())
						{
							return null;
						}
						try
						{
							sb.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
						}
						catch (NumberFormatException ex)
						{
							return null;
						}
						i += 4;
					}
					default -> sb.append(e);
				}
			}
			else
			{
				sb.append(c);
			}
		}
		return null; // unterminated
	}
	
	/** One chat line: no line breaks, no quotes or markdown, no own name prefix, at most GrokMaxReplyChars. */
	public static String clean(String text, String myName)
	{
		if (text == null)
		{
			return null;
		}
		String s = text.replace('\n', ' ').replace('\r', ' ').replaceAll("[*_`#]", "").replaceAll("\\s+", " ").strip();
		if ((myName != null) && s.regionMatches(true, 0, myName + ":", 0, myName.length() + 1))
		{
			s = s.substring(myName.length() + 1).strip();
		}
		if ((s.length() >= 2) && (((s.charAt(0) == '"') && s.endsWith("\"")) || ((s.charAt(0) == '«') && s.endsWith("»"))))
		{
			s = s.substring(1, s.length() - 1).strip();
		}
		if (s.length() > PhantomConfig.GROK_MAX_REPLY_CHARS)
		{
			s = s.substring(0, PhantomConfig.GROK_MAX_REPLY_CHARS).strip();
		}
		return s.isEmpty() ? null : s;
	}
	
	// ------------------------------------------------------------------ HTTP
	
	/** java.net.http client on two daemon threads; one shared instance. */
	public static class HttpTransport implements Transport
	{
		private static volatile HttpClient _client;
		
		private static HttpClient client()
		{
			HttpClient c = _client;
			if (c == null)
			{
				synchronized (HttpTransport.class)
				{
					c = _client;
					if (c == null)
					{
						final ExecutorService pool = Executors.newFixedThreadPool(2, r ->
						{
							final Thread t = new Thread(r, "PhantomGrok");
							t.setDaemon(true);
							return t;
						});
						c = HttpClient.newBuilder().executor(pool).connectTimeout(Duration.ofSeconds(3)).build();
						_client = c;
					}
				}
			}
			return c;
		}
		
		@Override
		public CompletableFuture<Response> post(String url, String apiKey, String jsonBody, Duration timeout)
		{
			final HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("Content-Type", "application/json").header("Authorization", "Bearer " + apiKey).POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8)).build();
			return client().sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).thenApply(r -> new Response(r.statusCode(), r.body()));
		}
	}
}
