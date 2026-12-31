import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Line;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.StylePair;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.Decision;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomStyleFilter;

/** Offline checks for Dot personas and event-driven phantom chat. */
public final class PhantomPersonasTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean condition)
	{
		if (condition)
		{
			passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			failed++;
			System.err.println("  [FAIL] " + name);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		Path dist = Paths.get(Files.isDirectory(Paths.get("L2J_Mobius_CT_0_Interlude/dist/game")) ? "L2J_Mobius_CT_0_Interlude/dist/game" : "dist/game");
		final PhantomPersonaData data = PhantomPersonaData.getInstance();
		data.load(dist.resolve("config/phantom/kb/personas"));
		PhantomConfig.PERSONAS_ENABLED = true;
		PhantomConfig.EVENT_CHAT_ENABLED = true;
		PhantomConfig.EVENT_CHAT_PHANTOM_COOLDOWN_SEC = 60;
		PhantomConfig.EVENT_CHAT_GLOBAL_COOLDOWN_SEC = 5;
		PhantomConfig.EVENT_CHAT_GLOBAL_MAX_PER_MIN = 6;
		PhantomConfig.EVENT_CHAT_MAX_PER_10MIN = 3;
		PhantomConfig.EVENT_CHAT_ANTI_REPEAT_MIN = 30;
		PhantomConfig.EVENT_CHAT_GENERAL_PERCENT = 10;
		
		// 1. Loader parses all rows.
		check("28 archetype rows (" + data.archetypeRows() + ")", data.archetypeRows() == 28);
		check("28 archetypes loaded (" + data.getArchetypes().size() + ")", data.getArchetypes().size() == 28);
		check("364 reaction rows (" + data.reactionRows() + ")", data.reactionRows() == 364);
		check("50 style pairs (" + data.ruleRows() + ")", data.ruleRows() == 50 && data.getStylePairs().size() == 50);
		check("total 442 rows", (data.archetypeRows() + data.reactionRows() + data.ruleRows()) == 442);
		final Map<Event, Integer> byEvent = new HashMap<>();
		boolean bound = true;
		for (Line l : data.getLines())
		{
			byEvent.merge(l.event(), 1, Integer::sum);
			bound &= l.event() != null && data.getArchetypes().containsKey(l.archetypeId());
		}
		System.out.println("  usable event lines: " + data.getLines().size() + " (filtered out " + data.rejectedLines() + ") by event " + byEvent);
		check("every usable line is bound to an event and a known archetype", bound && !data.getLines().isEmpty());
		for (Event e : new Event[] { Event.DEATH, Event.PK, Event.RARE_DROP, Event.PARTY_INVITE, Event.PARTY_REFUSED, Event.TRADE_REQUEST, Event.INSULT, Event.HELP_REQUEST })
		{
			check("lines exist for " + e + " (" + byEvent.getOrDefault(e, 0) + ")", byEvent.getOrDefault(e, 0) > 0);
		}
		boolean freqOk = true;
		for (PhantomPersonaData.Archetype a : data.getArchetypes().values())
		{
			freqOk &= (a.maxPer10Min() >= 1) && (a.maxPer10Min() <= 4) && (a.reactions().size() == 9);
		}
		check("archetype frequencies parsed and 9 reactions each", freqOk);
		
		// 2. Assignment stable and distributed.
		final Map<String, Integer> dist1 = new HashMap<>();
		boolean stable = true;
		final int n = 6000;
		for (int i = 0; i < n; i++)
		{
			final String a = PhantomPersonas.chooseArchetype(268480000 + i, "Ph" + i, "");
			final String b = PhantomPersonas.chooseArchetype(268480000 + i, "Ph" + i, "");
			stable &= (a != null) && a.equals(b);
			dist1.merge(a, 1, Integer::sum);
		}
		check("assignment is deterministic (stable across calls/restarts)", stable);
		check("all 28 archetypes are used (" + dist1.size() + ")", dist1.size() == 28);
		int max = 0;
		int min = Integer.MAX_VALUE;
		for (int v : dist1.values())
		{
			max = Math.max(max, v);
			min = Math.min(min, v);
		}
		System.out.println("  distribution over " + n + " identities: " + new java.util.TreeMap<>(dist1));
		check("no archetype dominates (max share " + (max * 100 / n) + "% <= 15%)", (max * 100 / n) <= 15);
		check("rare archetypes still appear (min count " + min + ")", min > 0);
		final PhantomPersonas p = PhantomPersonas.getInstance();
		p.remember(42, "A16");
		check("stored assignment is kept in memory", "A16".equals(p.remembered(42)));
		
		// 3. No line fires without its event.
		boolean eventBound = true;
		int spoken = 0;
		long now = 1_000_000_000L;
		final List<String> ids = new ArrayList<>(data.getArchetypes().keySet());
		for (Event e : Event.values())
		{
			for (String id : ids)
			{
				for (int k = 0; k < 5; k++)
				{
					p.resetForTests();
					final Decision d = p.decide(1000 + k, id, e, true, true, true, now, new Random(k));
					if (d == null)
					{
						continue;
					}
					spoken++;
					if (d.event() != e)
					{
						eventBound = false;
					}
					if (e == Event.BOT_QUESTION)
					{
						eventBound &= !PhantomStyleFilter.confessesBot(d.text());
						continue;
					}
					boolean found = false;
					for (Line l : data.getLines())
					{
						if (l.text().equals(d.text()) && (l.event() == e) && l.archetypeId().equals(id))
						{
							found = true;
						}
					}
					eventBound &= found;
				}
			}
		}
		check("every spoken line belongs to the event that happened and the phantom's archetype (" + spoken + " lines)", eventBound && (spoken > 0));
		p.resetForTests();
		check("no event -> no line", p.decide(5, "A01", null, true, true, true, now, new Random(1)) == null);
		boolean classSilent = true;
		for (String id : ids)
		{
			p.resetForTests();
			classSilent &= p.decide(7, id, Event.CLASS_TRANSFER, true, true, true, now, new Random(2)) == null;
		}
		check("class transfer has no Dot lines, so nobody claims one", classSilent);
		boolean placeholder = true;
		for (Line l : data.getLines())
		{
			placeholder &= !l.text().contains("[");
		}
		// placeholder lines are skipped by decide; verify none of the spoken trade lines contain '['
		p.resetForTests();
		final Decision tr = p.decide(8, "A07", Event.TRADE_REQUEST, false, false, true, now, new Random(3));
		check("lines with unfilled placeholders are never spoken", (tr == null) || !tr.text().contains("["));
		
		// bot question
		boolean botOk = true;
		int botAnswered = 0;
		for (String id : ids)
		{
			for (int k = 0; k < 6; k++)
			{
				p.resetForTests();
				final Decision d = p.decide(2000 + k, id, Event.BOT_QUESTION, false, false, true, now, new Random(k));
				if (d != null)
				{
					botAnswered++;
					botOk &= !PhantomStyleFilter.confessesBot(d.text()) && PhantomStyleFilter.isHumanStyle(d.text());
				}
			}
		}
		check("\"ты бот?\" answers by archetype never confess (" + botAnswered + " answers)", botOk && (botAnswered > 0));
		p.resetForTests();
		check("\"ты бот?\" from nobody (no real sender) is not answered", p.decide(9, "A01", Event.BOT_QUESTION, true, false, false, now, new Random(1)) == null);
		check("classifier: ты бот? -> BOT_QUESTION", PhantomPersonas.classifyDirect("ты бот?") == Event.BOT_QUESTION);
		check("classifier: ты бот ? -> BOT_QUESTION", PhantomPersonas.classifyDirect("Ты бот ?") == Event.BOT_QUESTION);
		check("classifier: insult -> INSULT", PhantomPersonas.classifyDirect("ты нуб") == Event.INSULT);
		check("classifier: plain whisper -> WHISPER", PhantomPersonas.classifyDirect("привет") == Event.WHISPER);
		
		// channels: general quiet
		int general = 0;
		int total = 0;
		for (int i = 0; i < 400; i++)
		{
			p.resetForTests();
			final Decision d = p.decide(3000 + i, ids.get(i % ids.size()), Event.LEVEL_UP, false, false, false, now, new Random(i));
			if (d != null)
			{
				total++;
				if (d.channel() == PhantomPersonaData.Channel.GENERAL)
				{
					general++;
				}
			}
		}
		int generalDeath = 0;
		int deathSpoken = 0;
		for (int i = 0; i < 600; i++)
		{
			p.resetForTests();
			final Decision d = p.decide(4000 + i, ids.get(i % ids.size()), Event.DEATH, false, false, false, now, new Random(i));
			if (d != null)
			{
				deathSpoken++;
				if (d.channel() == PhantomPersonaData.Channel.GENERAL)
				{
					generalDeath++;
				}
			}
			p.resetForTests();
			final Decision dp = p.decide(5000 + i, ids.get(i % ids.size()), Event.DEATH, true, false, false, now, new Random(i));
			if (dp != null)
			{
				deathSpoken++;
				check_silent_general(dp);
			}
		}
		check("solo death lines never go to general chat (" + generalDeath + " of " + deathSpoken + ")", generalDeath == 0);
		check("party death lines go to party chat", !generalInParty);
		
		// 4. Cooldowns and anti-repeat.
		PhantomConfig.EVENT_CHAT_GLOBAL_COOLDOWN_SEC = 0;
		PhantomConfig.EVENT_CHAT_GLOBAL_MAX_PER_MIN = 1000;
		p.resetForTests();
		final Decision first = p.decide(11, "A01", Event.DEATH, true, false, false, now, new Random(1));
		final Decision soon = p.decide(11, "A01", Event.PK, true, false, false, now + 10_000, new Random(1));
		check("per-phantom cooldown blocks a second line within 60 s", (first != null) && (soon == null));
		final Decision later = p.decide(11, "A01", Event.PK, true, false, false, now + 61_000, new Random(1));
		check("per-phantom cooldown expires", later != null);
		
		PhantomConfig.EVENT_CHAT_GLOBAL_COOLDOWN_SEC = 5;
		p.resetForTests();
		final Decision g1 = p.decide(21, "A01", Event.DEATH, true, false, false, now, new Random(1));
		final Decision g2 = p.decide(22, "A05", Event.DEATH, true, false, false, now + 2_000, new Random(1));
		final Decision g3 = p.decide(23, "A05", Event.DEATH, true, false, false, now + 6_000, new Random(1));
		check("global cooldown blocks another phantom within 5 s", (g1 != null) && (g2 == null));
		check("global cooldown expires", g3 != null);
		
		// anti-repeat: same phantom after cooldown saying same line, or another phantom
		PhantomConfig.EVENT_CHAT_GLOBAL_COOLDOWN_SEC = 0;
		PhantomConfig.EVENT_CHAT_PHANTOM_COOLDOWN_SEC = 0;
		PhantomConfig.EVENT_CHAT_MAX_PER_10MIN = 100;
		int repeats = 0;
		int attempts = 0;
		p.resetForTests();
		final Map<String, Long> seen = new HashMap<>();
		for (int i = 0; i < 300; i++)
		{
			final long t = now + (i * 1000L);
			final Decision d = p.decide(6000 + (i % 30), ids.get(i % ids.size()), Event.values()[i % 6], true, true, true, t, new Random(i));
			if (d != null)
			{
				attempts++;
				final String key = d.text().toLowerCase();
				final Long prev = seen.get(key);
				if ((prev != null) && ((t - prev) <= 30 * 60_000L))
				{
					repeats++;
				}
				seen.put(key, t);
			}
		}
		check("anti-repeat: no line repeated by anyone within 30 min (" + attempts + " lines, " + repeats + " repeats)", repeats == 0 && attempts > 0);
		
		// frequency: A16 max 1 per 10 min
		PhantomConfig.EVENT_CHAT_PHANTOM_COOLDOWN_SEC = 0;
		PhantomConfig.EVENT_CHAT_ANTI_REPEAT_MIN = 0;
		p.resetForTests();
		int count = 0;
		for (int i = 0; i < 20; i++)
		{
			final Event e = new Event[] { Event.DEATH, Event.PK, Event.RARE_DROP, Event.PARTY_INVITE }[i % 4];
			if (p.decide(77, "A16", e, true, false, true, now + i * 1000L, new Random(i)) != null)
			{
				count++;
			}
		}
		check("quiet archetype A16 speaks at most once per 10 min (" + count + ")", count <= 1);
		PhantomConfig.EVENT_CHAT_ANTI_REPEAT_MIN = 30;
		
		PhantomConfig.EVENT_CHAT_ENABLED = false;
		p.resetForTests();
		check("EventChatEnabled=False silences event chat", p.decide(11, "A01", Event.DEATH, true, false, false, now, new Random(1)) == null);
		PhantomConfig.EVENT_CHAT_ENABLED = true;
		
		// 5. Style filter.
		int badRejected = 0;
		int goodPassed = 0;
		for (StylePair sp : data.getStylePairs())
		{
			if (!PhantomStyleFilter.isHumanStyle(sp.bad()))
			{
				badRejected++;
			}
			else
			{
				System.out.println("  bad not rejected #" + sp.number() + ": " + sp.bad());
			}
			if (PhantomStyleFilter.isHumanStyle(sp.good()))
			{
				goodPassed++;
			}
			else
			{
				System.out.println("  good rejected #" + sp.number() + ": " + sp.good());
			}
		}
		check("style filter rejects all 50 bad examples (" + badRejected + ")", badRejected == 50);
		check("style filter passes all 50 good examples (" + goodPassed + ")", goodPassed == 50);
		check("existing filter still rejects profanity", !PhantomPersonaData.isAllowed("ты сука"));
		check("existing filter still rejects links", !PhantomPersonaData.isAllowed("зайди на https://x.ru"));
		check("existing filter still rejects RMT", !PhantomPersonaData.isAllowed("продам за рубли"));
		check("trade slang with price passes", PhantomPersonaData.isAllowed("цена за штуку какая?"));
		
		// 6. Defaults.
		final String ini = Files.readString(dist.resolve("config/Custom/Phantom.ini"));
		check("Phantom.ini PersonasEnabled = True", ini.contains("\nPersonasEnabled = True"));
		check("Phantom.ini EventChatEnabled = True", ini.contains("\nEventChatEnabled = True"));
		check("Phantom.ini keeps Enabled = True", ini.contains("\nEnabled = True"));
		check("Phantom.ini keeps AutoSpawnCount = 60", ini.contains("\nAutoSpawnCount = 60"));
		check("Phantom.ini keeps ChatBrain = template", ini.contains("ChatBrain = template"));
		
		System.out.println("========================================");
		System.out.println("PhantomPersonasTest: passed=" + passed + " failed=" + failed);
		if (failed > 0)
		{
			System.exit(1);
		}
	}
	
	private static boolean generalInParty = false;
	
	private static void check_silent_general(Decision d)
	{
		if (d.channel() == PhantomPersonaData.Channel.GENERAL)
		{
			generalInParty = true;
		}
	}
}
