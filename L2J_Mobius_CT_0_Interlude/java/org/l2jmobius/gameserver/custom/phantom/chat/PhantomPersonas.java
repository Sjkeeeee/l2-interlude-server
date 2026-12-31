/*
 * Phantom players for L2J Mobius CT_0_Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Archetype;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Channel;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Line;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * Persona assignment and event-driven template chat (no LLM).
 * <ul>
 * <li>Each phantom gets one Dot archetype, chosen once by weighted hash (class-aware) and stored in its character variables, so it survives restarts.</li>
 * <li>A line is only produced for an event that really happened to the phantom; lines with unfilled placeholders are never used.</li>
 * <li>Archetype frequency (max lines per 10 min), per-phantom and global cooldowns, and a global anti-repeat window apply.</li>
 * <li>General chat is quiet: general lines go to party/whisper when possible, otherwise only with a small chance.</li>
 * <li>"ты бот?" is answered by archetype, never confessing.</li>
 * </ul>
 */
public final class PhantomPersonas
{
	public static final String VAR_ARCHETYPE = "phantom_archetype";
	
	/** Base weights (sum 100) for the 28 archetypes A01..A28. */
	private static final int[] WEIGHTS =
	{
		8, 8, 7, 4, 4, 3, 4, 3, 2, 2, 3, 3, 3, 3, 2, 5, 3, 4, 4, 4, 3, 5, 3, 4, 4, 2, 1, 3
	};
	
	/** Archetype-flavoured answers to "ты бот?": deflections, never a confession, never robotic. */
	private static final Map<String, String[]> BOT_ANSWERS = new HashMap<>();
	static
	{
		BOT_ANSWERS.put("A01", new String[] { "а? не, просто туплю иногда)", "с чего вдруг? я просто нуб" });
		BOT_ANSWERS.put("A02", new String[] { "не мешай фармить", "ага, и фармлю лучше тебя" });
		BOT_ANSWERS.put("A03", new String[] { "не, соло качаюсь", "?" });
		BOT_ANSWERS.put("A04", new String[] { "ага, паровоз-бот)", "сам такой, ассист давай" });
		BOT_ANSWERS.put("A05", new String[] { "проверь на дуэли)", "давай 1х1, увидишь" });
		BOT_ANSWERS.put("A06", new String[] { "ща флаг дам и узнаешь", "меньше болтай" });
		BOT_ANSWERS.put("A07", new String[] { "бот не торгуется, а я торгуюсь", "по делу пиши, че надо?" });
		BOT_ANSWERS.put("A08", new String[] { "спойл сам себя не сделает)", "не, гном я" });
		BOT_ANSWERS.put("A09", new String[] { "крафт руками делаю)", "рец нужен?" });
		BOT_ANSWERS.put("A10", new String[] { "в клан зови, там узнаешь", "смешно" });
		BOT_ANSWERS.put("A11", new String[] { "пл бот? ну ты даешь", "ассист по мне, проверишь" });
		BOT_ANSWERS.put("A12", new String[] { "бот бы тебя не отхилил)", "занят, хилю" });
		BOT_ANSWERS.put("A13", new String[] { "баф нужен или поболтать?", "не, бафер" });
		BOT_ANSWERS.put("A14", new String[] { "танк я, не бот", "агр держу, не отвлекай" });
		BOT_ANSWERS.put("A15", new String[] { "песни сам пою)", "дс дать?" });
		BOT_ANSWERS.put("A16", new String[] { "не", "?", "нет" });
		BOT_ANSWERS.put("A17", new String[] { "ага, и щас станцую)", "боты не шутят, а я шучу" });
		BOT_ANSWERS.put("A18", new String[] { "не, а помочь чем?", "если что надо, спрашивай" });
		BOT_ANSWERS.put("A19", new String[] { "в 2007 такого не спрашивали)", "олд я, а не бот" });
		BOT_ANSWERS.put("A20", new String[] { "квест делаю, некогда", "не, а ты?" });
		BOT_ANSWERS.put("A21", new String[] { "по дпс не похоже)", "докажи" });
		BOT_ANSWERS.put("A22", new String[] { "не, на часик зашел", "хз, может ты?)" });
		BOT_ANSWERS.put("A23", new String[] { "наша кп так не думает)", "спроси у нашего ПЛ" });
		BOT_ANSWERS.put("A24", new String[] { "неее, я живее всех)", "обижаешь!" });
		BOT_ANSWERS.put("A25", new String[] { "странно спрашиваешь", "не думаю" });
		BOT_ANSWERS.put("A26", new String[] { "nope, why?", "lol no" });
		BOT_ANSWERS.put("A27", new String[] { "окна вожу, не бот", "мейн занят, тут я" });
		BOT_ANSWERS.put("A28", new String[] { "на РБ проверь)", "рейд собираю, некогда" });
	}
	
	public record Decision(String archetypeId, Event event, Channel channel, String text)
	{
	}
	
	private final Map<Integer, String> _assigned = new ConcurrentHashMap<>();
	private final Map<Integer, Deque<Long>> _phantomTimes = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _phantomLast = new ConcurrentHashMap<>();
	private final Map<String, Long> _recentLines = new LinkedHashMap<>();
	private final Deque<Long> _globalTimes = new ArrayDeque<>();
	private volatile long _globalLast;
	
	private PhantomPersonas()
	{
	}
	
	// ------------------------------------------------------------------
	// Assignment
	// ------------------------------------------------------------------
	
	/** Weighted, deterministic archetype for an identity; class hints raise matching archetypes. */
	public static String chooseArchetype(int objectId, String name, String classHint)
	{
		final Map<String, Archetype> all = PhantomPersonaData.getInstance().getArchetypes();
		final List<String> ids = new ArrayList<>(all.keySet());
		if (ids.isEmpty())
		{
			return null;
		}
		ids.sort(null);
		final int[] w = new int[ids.size()];
		int total = 0;
		for (int i = 0; i < ids.size(); i++)
		{
			final int idx = indexOf(ids.get(i));
			w[i] = (idx >= 0) && (idx < WEIGHTS.length) ? WEIGHTS[idx] : 2;
			if (boosted(ids.get(i), classHint))
			{
				w[i] *= 3;
			}
			total += w[i];
		}
		long h = mix64(((long) objectId << 32) ^ ((name == null ? "" : name).hashCode() & 0xFFFFFFFFL) ^ 0xA24BAED4963EE407L);
		int roll = (int) Long.remainderUnsigned(h, total);
		for (int i = 0; i < ids.size(); i++)
		{
			roll -= w[i];
			if (roll < 0)
			{
				return ids.get(i);
			}
		}
		return ids.get(ids.size() - 1);
	}
	
	private static boolean boosted(String id, String hint)
	{
		if ((hint == null) || hint.isEmpty())
		{
			return false;
		}
		switch (hint)
		{
			case "spoiler":
				return id.equals("A08");
			case "crafter":
				return id.equals("A09") || id.equals("A07");
			case "buffer":
				return id.equals("A13");
			case "bard":
				return id.equals("A15");
			case "healer":
				return id.equals("A12");
			case "tank":
				return id.equals("A14");
			case "destroyer":
				return id.equals("A04");
			case "mage":
				return id.equals("A03") || id.equals("A21");
			case "dagger":
				return id.equals("A05") || id.equals("A06");
			default:
				return false;
		}
	}
	
	private static int indexOf(String id)
	{
		try
		{
			return Integer.parseInt(id.substring(1)) - 1;
		}
		catch (Exception e)
		{
			return -1;
		}
	}
	
	private static long mix64(long z)
	{
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
	
	public static String classHint(Player p)
	{
		if ((p == null) || (p.getPlayerClass() == null))
		{
			return "";
		}
		final String n = p.getPlayerClass().name().toUpperCase(Locale.ROOT);
		if (n.contains("SCAVENGER") || n.contains("BOUNTY"))
		{
			return "spoiler";
		}
		if (n.contains("ARTISAN") || n.contains("WARSMITH") || n.contains("MAESTRO"))
		{
			return "crafter";
		}
		if (n.contains("ORACLE") || n.contains("PROPHET") || n.contains("HIEROPHANT") || n.contains("OVERLORD") || n.contains("WARCRYER") || n.contains("DOMINATOR") || n.contains("DOOMCRYER") || n.contains("ELDER") || n.contains("SHILLIEN_ELDER") || n.contains("SHILLIEN_SAINT"))
		{
			return "buffer";
		}
		if (n.contains("SINGER") || n.contains("DANCER") || n.contains("SWORD_MUSE") || n.contains("SPECTRAL"))
		{
			return "bard";
		}
		if (n.contains("BISHOP") || n.contains("CARDINAL") || n.contains("CLERIC"))
		{
			return "healer";
		}
		if (n.contains("KNIGHT") || n.contains("TEMPLAR") || n.contains("AVENGER") || n.contains("PALADIN") || n.contains("HELL_KNIGHT") || n.contains("PHOENIX") || n.contains("DARK_AVENGER") || n.contains("SHILLIEN_KNIGHT"))
		{
			return "tank";
		}
		if (n.contains("DESTROYER") || n.contains("TITAN") || n.contains("WARLORD") || n.contains("DREADNOUGHT") || n.contains("ORC_RAIDER"))
		{
			return "destroyer";
		}
		if (n.contains("HAWKEYE") || n.contains("SILVER_RANGER") || n.contains("PHANTOM_RANGER") || n.contains("SAGITTARIUS") || n.contains("MOONLIGHT") || n.contains("GHOST_SENTINEL") || n.contains("ASSASSIN") || n.contains("WALKER") || n.contains("BLADEDANCER"))
		{
			return n.contains("BLADEDANCER") ? "bard" : "dagger";
		}
		if (p.isMageClass())
		{
			return "mage";
		}
		return "";
	}
	
	/** The phantom's archetype id; assigned once and stored in the character variables (persistent). */
	public String archetypeOf(Player phantom)
	{
		if (phantom == null)
		{
			return null;
		}
		final int id = phantom.getObjectId();
		String a = _assigned.get(id);
		if (a != null)
		{
			return a;
		}
		try
		{
			a = phantom.getVariables().getString(VAR_ARCHETYPE, null);
		}
		catch (Exception e)
		{
			a = null;
		}
		if ((a == null) || !PhantomPersonaData.getInstance().getArchetypes().containsKey(a))
		{
			a = chooseArchetype(id, phantom.getName(), classHint(phantom));
			if (a != null)
			{
				try
				{
					phantom.getVariables().set(VAR_ARCHETYPE, a);
				}
				catch (Exception e)
				{
					// keep in memory
				}
			}
		}
		if (a != null)
		{
			_assigned.put(id, a);
		}
		return a;
	}
	
	/** Test helper: remember an assignment without a Player. */
	public void remember(int objectId, String archetype)
	{
		_assigned.put(objectId, archetype);
	}
	
	public String remembered(int objectId)
	{
		return _assigned.get(objectId);
	}
	
	// ------------------------------------------------------------------
	// Selection
	// ------------------------------------------------------------------
	
	/**
	 * Picks a line for an event. Pure decision: does not deliver.
	 * @param phantomId phantom object id
	 * @param archetypeId archetype
	 * @param event the event that happened
	 * @param inParty phantom is in a party
	 * @param inClan phantom is in a clan
	 * @param hasRealSender a real player is the counterpart (whisper target)
	 * @param now current time ms
	 * @param rnd random
	 * @return decision or null (stay silent)
	 */
	public synchronized Decision decide(int phantomId, String archetypeId, Event event, boolean inParty, boolean inClan, boolean hasRealSender, long now, Random rnd)
	{
		if (!PhantomConfig.PERSONAS_ENABLED || !PhantomConfig.EVENT_CHAT_ENABLED || (event == null) || (archetypeId == null))
		{
			return null;
		}
		final Archetype arch = PhantomPersonaData.getInstance().getArchetypes().get(archetypeId);
		if (arch == null)
		{
			return null;
		}
		if (!rateAllows(phantomId, arch, now))
		{
			return null;
		}
		
		String text = null;
		Channel channel = Channel.WHISPER;
		if (event == Event.BOT_QUESTION)
		{
			if (!hasRealSender)
			{
				return null;
			}
			final String[] opts = BOT_ANSWERS.getOrDefault(archetypeId, new String[] { "?" });
			text = opts[rnd.nextInt(opts.length)];
			channel = Channel.WHISPER;
		}
		else
		{
			final List<Line> fit = new ArrayList<>();
			for (Line l : PhantomPersonaData.getInstance().getLines())
			{
				if (l.archetypeId().equals(archetypeId) && (l.event() == event) && !l.text().contains("["))
				{
					fit.add(l);
				}
			}
			// Level-up lines exist only for one archetype; others stay quiet rather than borrow another event's line.
			if (fit.isEmpty())
			{
				return null;
			}
			final Line pick = fit.get(rnd.nextInt(fit.size()));
			text = pick.text();
			channel = pick.channel();
		}
		
		channel = routeChannel(channel, event, inParty, inClan, hasRealSender, rnd);
		if (channel == null)
		{
			return null;
		}
		if ((channel == Channel.WHISPER) && !hasRealSender)
		{
			if (inParty)
			{
				channel = Channel.PARTY;
			}
			else
			{
				return null;
			}
		}
		if ((channel == Channel.PARTY) && !inParty)
		{
			if (hasRealSender)
			{
				channel = Channel.WHISPER;
			}
			else
			{
				return null;
			}
		}
		if ((channel == Channel.CLAN) && !inClan)
		{
			channel = inParty ? Channel.PARTY : (hasRealSender ? Channel.WHISPER : null);
			if (channel == null)
			{
				return null;
			}
		}
		if (!PhantomStyleFilter.isHumanStyle(text) || ((event == Event.BOT_QUESTION) && PhantomStyleFilter.confessesBot(text)))
		{
			return null;
		}
		if (repeated(text, now))
		{
			return null;
		}
		record(phantomId, text, now);
		return new Decision(archetypeId, event, channel, text);
	}
	
	/**
	 * Trade ad for a phantom with an open store, from the Dot trader examples. Uses the same per-phantom and global cooldowns,
	 * per-10-minute caps, anti-repeat window and style filter as event chat. Only ads that match the store are used:
	 * sale ads for sell stores, purchase ads for buy stores, craft ads for manufacture shops; an ad naming a grade is used only
	 * when the store lists an item of that grade.
	 * @return the ad text, or null to keep the default advert
	 */
	public synchronized String tradeAd(int phantomId, String archetypeId, org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.AdKind kind, Set<String> storeGrades, long now, Random rnd)
	{
		if (!PhantomConfig.PERSONAS_ENABLED || !PhantomConfig.EVENT_CHAT_ENABLED || !PhantomConfig.CRAFT_ECONOMY_ENABLED || !PhantomConfig.TRADER_BEHAVIOR_ENABLED || (kind == null))
		{
			return null;
		}
		final PhantomPersonaData.Archetype arch = PhantomPersonaData.getInstance().getArchetypes().get(archetypeId);
		if ((arch == null) || !rateAllows(phantomId, arch, now))
		{
			return null;
		}
		final List<String> fit = new ArrayList<>();
		for (org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.Ad ad : org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.getInstance().tradeAds())
		{
			if ((ad.kind() == kind) && gradeFits(ad.text(), storeGrades))
			{
				fit.add(ad.text());
			}
		}
		if (fit.isEmpty())
		{
			return null;
		}
		Collections.shuffle(fit, rnd);
		for (String text : fit)
		{
			if (PhantomStyleFilter.isHumanStyle(text) && !repeated(text, now))
			{
				record(phantomId, text, now);
				return text;
			}
		}
		return null;
	}
	
	/** Grade named in an ad (D/C/B/A/S, Cyrillic Д/С/Б/А), or null. */
	public static String adGrade(String text)
	{
		final java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(?<![\\p{L}])([DCBASДСБ])(?:[- ]?(?:grade|грейд)|(?=\\s|$))").matcher(text.replace("Д", "D").replace("С", "C").replace("Б", "B"));
		return m.find() ? m.group(1).toUpperCase(Locale.ROOT) : null;
	}
	
	static boolean gradeFits(String text, Set<String> storeGrades)
	{
		final String g = adGrade(text);
		return (g == null) || ((storeGrades != null) && storeGrades.contains(g));
	}
	
	private Channel routeChannel(Channel channel, Event event, boolean inParty, boolean inClan, boolean hasRealSender, Random rnd)
	{
		if (channel == Channel.GENERAL)
		{
			if (inParty)
			{
				return Channel.PARTY;
			}
			if (hasRealSender)
			{
				return Channel.WHISPER;
			}
			return rnd.nextInt(100) < PhantomConfig.EVENT_CHAT_GENERAL_PERCENT ? Channel.GENERAL : null;
		}
		if (channel == Channel.TRADE)
		{
			// Trade chat is regional shout; keep it only for trade events and rarely.
			if ((event == Event.TRADE_REQUEST) && (rnd.nextInt(100) < PhantomConfig.EVENT_CHAT_GENERAL_PERCENT))
			{
				return Channel.TRADE;
			}
			return hasRealSender ? Channel.WHISPER : null;
		}
		return channel;
	}
	
	private boolean rateAllows(int phantomId, Archetype arch, long now)
	{
		final Long last = _phantomLast.get(phantomId);
		if ((last != null) && ((now - last) < (PhantomConfig.EVENT_CHAT_PHANTOM_COOLDOWN_SEC * 1000L)))
		{
			return false;
		}
		if ((_globalLast != 0) && ((now - _globalLast) < (PhantomConfig.EVENT_CHAT_GLOBAL_COOLDOWN_SEC * 1000L)))
		{
			return false;
		}
		final Deque<Long> times = _phantomTimes.computeIfAbsent(phantomId, k -> new ArrayDeque<>());
		while (!times.isEmpty() && ((now - times.peekFirst()) > 600_000L))
		{
			times.removeFirst();
		}
		final int cap = Math.max(0, Math.min(arch.maxPer10Min(), PhantomConfig.EVENT_CHAT_MAX_PER_10MIN));
		if (times.size() >= cap)
		{
			return false;
		}
		while (!_globalTimes.isEmpty() && ((now - _globalTimes.peekFirst()) > 60_000L))
		{
			_globalTimes.removeFirst();
		}
		return _globalTimes.size() < PhantomConfig.EVENT_CHAT_GLOBAL_MAX_PER_MIN;
	}
	
	private boolean repeated(String text, long now)
	{
		final long window = PhantomConfig.EVENT_CHAT_ANTI_REPEAT_MIN * 60_000L;
		final Iterator<Map.Entry<String, Long>> it = _recentLines.entrySet().iterator();
		while (it.hasNext())
		{
			if ((now - it.next().getValue()) > window)
			{
				it.remove();
			}
		}
		final Long t = _recentLines.get(normalize(text));
		return (t != null) && ((now - t) <= window);
	}
	
	private void record(int phantomId, String text, long now)
	{
		_phantomLast.put(phantomId, now);
		_phantomTimes.computeIfAbsent(phantomId, k -> new ArrayDeque<>()).addLast(now);
		_globalLast = now;
		_globalTimes.addLast(now);
		_recentLines.put(normalize(text), now);
	}
	
	private static String normalize(String text)
	{
		return text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
	}
	
	public synchronized void resetForTests()
	{
		_phantomTimes.clear();
		_phantomLast.clear();
		_recentLines.clear();
		_globalTimes.clear();
		_globalLast = 0;
	}
	
	// ------------------------------------------------------------------
	// Runtime hooks
	// ------------------------------------------------------------------
	
	/** Called from game hooks when something really happened to a phantom. */
	public void onEvent(Player phantom, Player other, Event event)
	{
		try
		{
			if (!PhantomConfig.ENABLED || !PhantomConfig.CHAT_ENABLED || !PhantomConfig.PERSONAS_ENABLED || !PhantomConfig.EVENT_CHAT_ENABLED || (phantom == null) || !phantom.isSpawned())
			{
				return;
			}
			if ((other != null) && PhantomManager.isPhantom(other) && (event != Event.DEATH))
			{
				// Phantom-to-phantom chatter is not driven by personas (keeps chat for real players).
				if ((event == Event.WHISPER) || (event == Event.INSULT) || (event == Event.BOT_QUESTION) || (event == Event.HELP_REQUEST) || (event == Event.TRADE_REQUEST) || (event == Event.PARTY_INVITE) || (event == Event.PARTY_REFUSED))
				{
					return;
				}
			}
			final String arch = archetypeOf(phantom);
			final boolean realSender = (other != null) && (other.getClient() != null) && !PhantomManager.isPhantom(other);
			final Decision d = decide(phantom.getObjectId(), arch, event, phantom.getParty() != null, phantom.getClan() != null, realSender, System.currentTimeMillis(), new Random(Rnd.nextInt()));
			if (d != null)
			{
				deliver(phantom, other, d);
			}
		}
		catch (Exception e)
		{
			// Chat must never break gameplay.
		}
	}
	
	private static void deliver(Player phantom, Player other, Decision d)
	{
		switch (d.channel())
		{
			case PARTY -> PhantomChat.party(phantom, d.text());
			case CLAN -> PhantomChat.clan(phantom, d.text());
			case TRADE -> PhantomChat.shout(phantom, org.l2jmobius.gameserver.network.enums.ChatType.TRADE, d.text());
			case WHISPER -> PhantomChat.whisper(phantom, other, d.text());
			default -> PhantomChat.say(phantom, d.text());
		}
	}
	
	/** Classifies a real player's message to a phantom. */
	public static Event classifyDirect(String text)
	{
		final String t = text == null ? "" : text.toLowerCase(Locale.ROOT).replace('ё', 'е');
		if (t.matches(".*(?<![\\p{L}])(бот\\w*|bot|робот|живой[?]?|человек[?]?|ai|ии)(?![\\p{L}]).*") && (t.contains("ты") || t.contains("вы") || t.contains("bot") || t.contains("бот") || t.contains("you")))
		{
			return Event.BOT_QUESTION;
		}
		final String section = TemplateBrain.classify(text);
		if ("ru_bot".equals(section))
		{
			return Event.BOT_QUESTION;
		}
		if ("ru_insult".equals(section))
		{
			return Event.INSULT;
		}
		if ("ru_help_no".equals(section))
		{
			return Event.HELP_REQUEST;
		}
		return Event.WHISPER;
	}
	
	/** Rare drop: a picked up / looted / swept monster drop that is equipment of grade C or better, or worth a lot of adena. */
	public static boolean isRareDrop(int itemId)
	{
		if (itemId == 57)
		{
			return false;
		}
		final Item template = null;
		final var t = ItemData.getInstance().getTemplate(itemId);
		if (t == null)
		{
			return false;
		}
		final int grade = t.getCrystalType() == null ? 0 : t.getCrystalType().getLevel();
		if (t.isEquipable() && (grade >= 2))
		{
			return true;
		}
		return PhantomEconomyPrice(itemId) >= PhantomConfig.EVENT_CHAT_RARE_DROP_MIN_PRICE;
	}
	
	private static int PhantomEconomyPrice(int itemId)
	{
		try
		{
			return org.l2jmobius.gameserver.custom.phantom.PhantomEconomy.basePrice(itemId);
		}
		catch (Exception e)
		{
			return 0;
		}
	}
	
	public static PhantomPersonas getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomPersonas INSTANCE = new SingletonHolder().create();
		
		private PhantomPersonas create()
		{
			return new PhantomPersonas();
		}
	}
}
