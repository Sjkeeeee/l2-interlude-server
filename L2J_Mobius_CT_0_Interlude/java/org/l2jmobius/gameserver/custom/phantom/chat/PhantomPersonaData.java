/*
 * Phantom players for L2J Mobius CT_0_Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase;

/**
 * Dot persona data (config/phantom/kb/personas): 28 chat archetypes, 364 event-bound lines and 50 "bad -> good" style pairs.
 * Lines are filtered at load with the existing culture filter (profanity, ethnic slurs, links, RMT) and the {@link PhantomStyleFilter}.
 */
public final class PhantomPersonaData
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPersonaData.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb/personas";
	
	/** Game events a phantom may talk about. */
	public enum Event
	{
		DEATH,
		PK,
		RARE_DROP,
		PARTY_INVITE,
		PARTY_REFUSED,
		LEVEL_UP,
		CLASS_TRANSFER,
		TRADE_REQUEST,
		WHISPER,
		HELP_REQUEST,
		INSULT,
		BOT_QUESTION
	}
	
	public enum Channel
	{
		GENERAL,
		PARTY,
		WHISPER,
		TRADE,
		CLAN
	}
	
	public record Archetype(String id, String name, String writingStyle, String frequency, int maxPer10Min, Map<String, String> reactions)
	{
	}
	
	public record Line(String archetypeId, String situation, Event event, Channel channel, String text, String condition)
	{
	}
	
	public record StylePair(int number, String situation, String bad, String good, String rule)
	{
	}
	
	private static final Map<String, Event> SITUATIONS = new LinkedHashMap<>();
	static
	{
		SITUATIONS.put("Смерть", Event.DEATH);
		SITUATIONS.put("PK рядом или нападение", Event.PK);
		SITUATIONS.put("Ценный дроп", Event.RARE_DROP);
		SITUATIONS.put("Инвайт в пати", Event.PARTY_INVITE);
		SITUATIONS.put("Отказ / нет места", Event.PARTY_REFUSED);
		SITUATIONS.put("Просьба о помощи", Event.HELP_REQUEST);
		SITUATIONS.put("Трейд / покупка / продажа", Event.TRADE_REQUEST);
		SITUATIONS.put("Оскорбление / спор", Event.INSULT);
		SITUATIONS.put("Прямой вопрос «ты бот?»", Event.BOT_QUESTION);
		SITUATIONS.put("Level up", Event.LEVEL_UP);
	}
	
	private volatile Map<String, Archetype> _archetypes = Map.of();
	private volatile List<Line> _lines = List.of();
	private volatile List<StylePair> _rules = List.of();
	private volatile int _archetypeRows;
	private volatile int _reactionRows;
	private volatile int _ruleRows;
	private volatile int _rejectedLines;
	private volatile boolean _loaded;
	
	private PhantomPersonaData()
	{
	}
	
	public synchronized void load(Path dir)
	{
		final Map<String, Archetype> archetypes = new LinkedHashMap<>();
		final List<Line> lines = new ArrayList<>();
		final List<StylePair> rules = new ArrayList<>();
		int rejected = 0;
		try
		{
			final List<List<String>> a = read(dir.resolve("archetypes.csv"));
			_archetypeRows = Math.max(0, a.size() - 1);
			for (int i = 1; i < a.size(); i++)
			{
				final List<String> r = a.get(i);
				if (r.size() < 16)
				{
					continue;
				}
				final Map<String, String> reactions = new LinkedHashMap<>();
				final String[] keys =
				{
					"death", "pk", "drop", "invite", "refusal", "help", "trade", "insult", "bot"
				};
				for (int k = 0; k < keys.length; k++)
				{
					reactions.put(keys[k], r.get(7 + k).strip());
				}
				archetypes.put(r.get(0).strip(), new Archetype(r.get(0).strip(), r.get(1).strip(), r.get(4).strip(), r.get(5).strip(), parseMaxPer10Min(r.get(5)), Collections.unmodifiableMap(reactions)));
			}
			
			final List<List<String>> l = read(dir.resolve("reactions.csv"));
			_reactionRows = Math.max(0, l.size() - 1);
			for (int i = 1; i < l.size(); i++)
			{
				final List<String> r = l.get(i);
				if (r.size() < 5)
				{
					continue;
				}
				final String arch = r.get(0).strip();
				final String id = arch.length() >= 3 ? arch.substring(0, 3) : arch;
				final String situation = r.get(1).strip();
				final String text = r.get(3).strip();
				final Event event = SITUATIONS.get(situation);
				if ((event == null) || text.isEmpty() || !archetypes.containsKey(id))
				{
					continue;
				}
				if (!isAllowed(text))
				{
					rejected++;
					continue;
				}
				lines.add(new Line(id, situation, event, channel(r.get(2)), text, r.get(4).strip()));
			}
			
			final List<List<String>> p = read(dir.resolve("rules.csv"));
			_ruleRows = Math.max(0, p.size() - 1);
			for (int i = 1; i < p.size(); i++)
			{
				final List<String> r = p.get(i);
				if (r.size() < 5)
				{
					continue;
				}
				rules.add(new StylePair(Integer.parseInt(r.get(0).strip()), r.get(1).strip(), r.get(2).strip(), r.get(3).strip(), r.get(4).strip()));
			}
			_archetypes = Collections.unmodifiableMap(archetypes);
			_lines = Collections.unmodifiableList(lines);
			_rules = Collections.unmodifiableList(rules);
			_rejectedLines = rejected;
			_loaded = true;
			LOGGER.info("Phantom personas: " + archetypes.size() + " archetypes, " + _reactionRows + " reaction rows (" + lines.size() + " usable event lines, " + rejected + " filtered), " + rules.size() + " style pairs.");
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom personas: couldn't load " + dir + ": " + e.getMessage());
		}
	}
	
	public void ensureLoaded()
	{
		if (!_loaded)
		{
			load(Path.of(DEFAULT_DIR));
		}
	}
	
	private static List<List<String>> read(Path path) throws IOException
	{
		return PhantomKnowledgeBase.parseCsv(Files.readString(path, StandardCharsets.UTF_8));
	}
	
	/** Existing profanity/slur/link/RMT filter, plus the style filter. In-game prices ("цена", WTS/WTB) are not RMT. */
	public static boolean isAllowed(String text)
	{
		if (!PhantomKnowledgeBase.isCleanCultureText(text.replaceAll("(?i)\\b(wts|wtb|wtt)\\b", "лот").replaceAll("(?i)цен[аыуе]\\w*", "стоимость").replaceAll("(?i)\\bпм\\b", "лс2"), false)
			&& !softClean(text))
		{
			return false;
		}
		return PhantomStyleFilter.isHumanStyle(text);
	}
	
	/** Slurs and links only (the culture filter's RMT/contact/ad rules reject normal trade slang such as "цена" or "пм"). */
	private static boolean softClean(String text)
	{
		final String t = text.toLowerCase(Locale.ROOT).replace('ё', 'е');
		if (Pattern.compile("(https?://|www\\.|\\.(ru|com|net|org)\\b|discord|telegram)").matcher(t).find())
		{
			return false;
		}
		if (Pattern.compile("(руб\\b|рубл|\\$|долл|webmoney|qiwi|\\bcol\\b|донат)").matcher(t).find())
		{
			return false;
		}
		for (String s : new String[]
		{
			"хуй", "хуе", "пизд", "ебат", "ебан", "блят", "бляд", "сука", "мудак", "пидор", "гандон", "залуп", "жоп", "говно", "дерьм", "шлюх", "мраз", "ублюд", "дебил", "даун", "идиот",
			"нигер", "ниггер", "хач", "чурк", "хохол", "fuck", "shit", "bitch", "nigg"
		})
		{
			if (t.contains(s))
			{
				return false;
			}
		}
		return !Pattern.compile("(?<![\\p{L}])жид").matcher(t).find();
	}
	
	static int parseMaxPer10Min(String frequency)
	{
		final Matcher m = Pattern.compile("(\\d+)\\s*[–-]\\s*(\\d+)").matcher(frequency == null ? "" : frequency);
		if (m.find())
		{
			return Integer.parseInt(m.group(2));
		}
		if ((frequency != null) && frequency.startsWith("очень низкая"))
		{
			return 1;
		}
		return 2;
	}
	
	static Channel channel(String ru)
	{
		switch (ru == null ? "" : ru.strip().toLowerCase(Locale.ROOT))
		{
			case "пати":
				return Channel.PARTY;
			case "шепот":
				return Channel.WHISPER;
			case "трейд":
				return Channel.TRADE;
			case "клан":
				return Channel.CLAN;
			default:
				return Channel.GENERAL;
		}
	}
	
	public Map<String, Archetype> getArchetypes()
	{
		ensureLoaded();
		return _archetypes;
	}
	
	public List<Line> getLines()
	{
		ensureLoaded();
		return _lines;
	}
	
	public List<StylePair> getStylePairs()
	{
		ensureLoaded();
		return _rules;
	}
	
	public int archetypeRows()
	{
		ensureLoaded();
		return _archetypeRows;
	}
	
	public int reactionRows()
	{
		ensureLoaded();
		return _reactionRows;
	}
	
	public int ruleRows()
	{
		ensureLoaded();
		return _ruleRows;
	}
	
	public int rejectedLines()
	{
		return _rejectedLines;
	}
	
	public static PhantomPersonaData getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomPersonaData INSTANCE = new PhantomPersonaData();
	}
}
