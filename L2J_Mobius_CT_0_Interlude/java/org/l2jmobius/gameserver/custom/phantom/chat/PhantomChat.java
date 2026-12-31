/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;

/**
 * Chat templates of the phantoms (the owner's corpora: data/phantom/phantom_chat.txt and phantom_chat_ru.txt, "[section]" headers, one line per
 * message) and the output side: nearby say, shout, trade and whispers.
 */
public final class PhantomChat
{
	private static final Logger LOGGER = Logger.getLogger(PhantomChat.class.getName());
	private static final String[] PERSONAS =
	{
		"polite",
		"toxic",
		"school",
		"veteran"
	};
	
	private static volatile Map<String, List<String>> _sections = Map.of();
	
	private PhantomChat()
	{
	}
	
	public static void load()
	{
		final Map<String, List<String>> map = new HashMap<>();
		read(Paths.get(PhantomConfig.CHAT_FILE), map);
		read(Paths.get(PhantomConfig.CHAT_RU_FILE), map);
		_sections = map;
		int lines = 0;
		for (List<String> l : map.values())
		{
			lines += l.size();
		}
		LOGGER.info("Phantoms: loaded " + lines + " chat lines in " + map.size() + " sections.");
	}
	
	private static void read(Path path, Map<String, List<String>> map)
	{
		if (!Files.exists(path))
		{
			LOGGER.warning("Phantoms: missing chat file " + path);
			return;
		}
		try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8))
		{
			String section = null;
			String line;
			while ((line = r.readLine()) != null)
			{
				line = line.strip();
				if (line.isEmpty() || line.startsWith("#"))
				{
					continue;
				}
				if (line.startsWith("[") && line.endsWith("]"))
				{
					section = line.substring(1, line.length() - 1).trim().toLowerCase();
					continue;
				}
				if (section != null)
				{
					map.computeIfAbsent(section, k -> new ArrayList<>()).add(line);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: couldn't read " + path + ": " + e.getMessage());
		}
	}
	
	/** @return the persona of a phantom (stable per character): polite, toxic, school or veteran. */
	public static String persona(Player phantom)
	{
		return PERSONAS[Math.floorMod(phantom.getObjectId() * 31, PERSONAS.length)];
	}
	
	public static boolean has(String section)
	{
		return _sections.containsKey(section);
	}
	
	/**
	 * A random line of the section (the persona variant "section.persona" when it exists, sometimes the plain one), with %placeholders% filled.
	 * Lines whose placeholders cannot be filled are skipped.
	 * @param section the section name
	 * @param persona the persona, or null
	 * @param vars placeholder values (without the % signs)
	 * @return the line, or null if the section has no usable line
	 */
	public static String line(String section, String persona, Map<String, String> vars)
	{
		List<String> list = null;
		if ((persona != null) && (Rnd.get(100) < 75))
		{
			list = _sections.get(section + "." + persona);
		}
		if (list == null)
		{
			list = _sections.get(section);
		}
		if ((list == null) || list.isEmpty())
		{
			return null;
		}
		for (int attempt = 0; attempt < 12; attempt++)
		{
			final String raw = list.get(Rnd.get(list.size()));
			final String filled = fill(raw, vars);
			if (filled != null)
			{
				return org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.getInstance().maybeCultureLine(section, filled);
			}
		}
		return null;
	}
	
	private static String fill(String raw, Map<String, String> vars)
	{
		String s = raw;
		int start;
		while ((start = s.indexOf('%')) >= 0)
		{
			final int end = s.indexOf('%', start + 1);
			if (end < 0)
			{
				break;
			}
			final String key = s.substring(start + 1, end);
			final String value = vars == null ? null : vars.get(key);
			if ((value == null) || value.isEmpty())
			{
				return null;
			}
			s = s.substring(0, start) + value + s.substring(end + 1);
		}
		return s;
	}
	
	private static String cut(String text)
	{
		final String t = text.replace('\n', ' ').strip();
		return t.length() > 100 ? t.substring(0, 100) : t;
	}
	
	private static String applyMood(Player phantom, String text)
	{
		if (!PhantomConfig.PSYCHOLOGY_ENABLED || (phantom == null) || (text == null))
		{
			return text;
		}
		final PhantomPsychologyEngine.PsychologyState psych = PhantomPsychologyEngine.getInstance().get(phantom.getObjectId());
		if (psych == null)
		{
			return text;
		}
		return PhantomPsychologyEngine.modulateChatTone(text, psych.getMood(), psych.getTraits());
	}
	
	/** Nearby ("general") chat: everybody who sees the phantom. */
	public static void say(Player phantom, String text)
	{
		if ((text == null) || text.isBlank() || !phantom.isSpawned())
		{
			return;
		}
		final String trimmed = cut(applyMood(phantom, text));
		if (!PhantomTuringGuard.getInstance().allowChatLine(trimmed, System.currentTimeMillis()))
		{
			return;
		}
		phantom.broadcastPacket(new CreatureSay(phantom, ChatType.GENERAL, phantom.getName(), trimmed));
	}
	
	/** Shout / trade: live players within the region range (Interlude regions are big; 30000 units keeps it local to the area). */
	public static void shout(Player phantom, ChatType type, String text)
	{
		if ((text == null) || text.isBlank() || !phantom.isSpawned())
		{
			return;
		}
		final String trimmed = cut(text);
		if (!PhantomTuringGuard.getInstance().allowChatLine(trimmed, System.currentTimeMillis()))
		{
			return;
		}
		final CreatureSay cs = new CreatureSay(phantom, type, phantom.getName(), trimmed);
		for (Player p : World.getPlayers())
		{
			if ((p.getClient() != null) && (p.calculateDistance2D(phantom) < 30000))
			{
				p.sendPacket(cs);
			}
		}
	}
	
	/** Party chat. */
	public static void party(Player phantom, String text)
	{
		if ((text == null) || text.isBlank() || (phantom.getParty() == null))
		{
			return;
		}
		phantom.getParty().broadcastPacket(new CreatureSay(phantom, ChatType.PARTY, phantom.getName(), cut(applyMood(phantom, text))));
	}
	
	/** Clan chat. */
	public static void clan(Player phantom, String text)
	{
		if ((text == null) || text.isBlank() || (phantom.getClan() == null))
		{
			return;
		}
		phantom.getClan().broadcastToOnlineMembers(new CreatureSay(phantom, ChatType.CLAN, phantom.getName(), cut(text)));
	}
	
	/** A private message from the phantom to a player. */
	public static void whisper(Player phantom, Player target, String text)
	{
		if ((text == null) || text.isBlank() || (target == null) || !target.isOnline())
		{
			return;
		}
		target.sendPacket(new CreatureSay(phantom, ChatType.WHISPER, phantom.getName(), cut(applyMood(phantom, text))));
	}
}
