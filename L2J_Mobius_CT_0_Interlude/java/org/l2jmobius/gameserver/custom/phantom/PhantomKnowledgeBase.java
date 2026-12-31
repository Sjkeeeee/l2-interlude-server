/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.Location;

/**
 * Dot research knowledge base (config/phantom/kb/*.csv): community-sourced Interlude notes, validated against the datapack
 * (kb/validation.csv, written by tools/qa/phantom/validate_kb.py). Only rows whose status is "matched" are ever used at runtime;
 * mismatched and unknown rows stay in the files for reference but are kept out of runtime use.
 * <ul>
 * <li>Culture lines and terms feed the template chat phrase pool (filtered again at load: slurs, links, RMT, ads, contacts, names).</li>
 * <li>Validated location rows become extra hunting spot candidates in {@link PhantomSpots}, tried only when the tuned spots found nothing.</li>
 * <li>Validated party/buff scenarios are exposed as data for the combat meta templates (skill ids that exist in the datapack).</li>
 * </ul>
 */
public final class PhantomKnowledgeBase
{
	private static final Logger LOGGER = Logger.getLogger(PhantomKnowledgeBase.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb";
	
	public static final String[] FILES =
	{
		"1_locations.csv",
		"2_raid_bosses.csv",
		"3_party_buffs.csv",
		"4_professions.csv",
		"5_pvp.csv",
		"6_economy.csv",
		"7_chat_culture.csv"
	};
	public static final String[] SECTIONS =
	{
		"locations",
		"raid_bosses",
		"party_buffs",
		"professions",
		"pvp",
		"economy",
		"chat_culture"
	};
	
	public record KbSpot(int row, String name, int minLevel, int maxLevel, int npcId, Location anchor, String zoneKey)
	{
	}
	
	public record PartyBuffScenario(int row, String levelBand, String groupType, String composition, List<Integer> skillIds)
	{
	}
	
	public record CultureEntry(int row, String situation, String text, boolean term)
	{
	}
	
	private static final PhantomKnowledgeBase INSTANCE = new PhantomKnowledgeBase();
	
	private final Map<String, List<List<String>>> _rows = new LinkedHashMap<>();
	private final Map<String, Map<Integer, String[]>> _status = new HashMap<>(); // section -> row -> [status, npc, x, y, z, zone, skills, kind]
	private final List<KbSpot> _spots = new ArrayList<>();
	private final List<PartyBuffScenario> _partyBuffs = new ArrayList<>();
	private final List<CultureEntry> _lines = new ArrayList<>();
	private final List<CultureEntry> _terms = new ArrayList<>();
	private volatile boolean _loaded = false;
	
	private PhantomKnowledgeBase()
	{
	}
	
	public static PhantomKnowledgeBase getInstance()
	{
		return INSTANCE;
	}
	
	public synchronized void ensureLoaded()
	{
		if (!_loaded)
		{
			load(Paths.get(DEFAULT_DIR));
		}
	}
	
	/** Loads every KB file and validation.csv from the directory. Missing files leave the KB empty (nothing changes at runtime). */
	public synchronized void load(Path dir)
	{
		_rows.clear();
		_status.clear();
		_spots.clear();
		_partyBuffs.clear();
		_lines.clear();
		_terms.clear();
		_loaded = true;
		if (!PhantomConfig.KNOWLEDGE_BASE_ENABLED)
		{
			LOGGER.info("Phantom KB: disabled (KnowledgeBaseEnabled = False).");
			return;
		}
		try
		{
			for (int i = 0; i < FILES.length; i++)
			{
				final Path f = dir.resolve(FILES[i]);
				final List<List<String>> rows = Files.exists(f) ? parseCsv(Files.readString(f, StandardCharsets.UTF_8)) : new ArrayList<>();
				if (!rows.isEmpty())
				{
					rows.remove(0); // header
				}
				_rows.put(SECTIONS[i], rows);
			}
			final Path vf = dir.resolve("validation.csv");
			if (Files.exists(vf))
			{
				final List<List<String>> v = parseCsv(Files.readString(vf, StandardCharsets.UTF_8));
				for (int i = 1; i < v.size(); i++)
				{
					final List<String> r = v.get(i);
					if (r.size() < 11)
					{
						continue;
					}
					_status.computeIfAbsent(r.get(0), k -> new HashMap<>()).put(Integer.parseInt(r.get(1).trim()), new String[]
					{
						r.get(2).trim(),
						r.get(4).trim(),
						r.get(5).trim(),
						r.get(6).trim(),
						r.get(7).trim(),
						r.get(8).trim(),
						r.get(9).trim(),
						r.get(10).trim()
					});
				}
			}
			else
			{
				LOGGER.warning("Phantom KB: missing " + vf + "; no KB row is treated as validated.");
			}
			buildSpots();
			buildPartyBuffs();
			buildCulture();
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom KB: couldn't load " + dir + ": " + e.getMessage());
		}
		LOGGER.info("Phantom KB: locations " + rowCount("locations") + ", raid bosses " + rowCount("raid_bosses") + ", party/buffs " + rowCount("party_buffs") + ", professions " + rowCount("professions") + ", pvp " + rowCount("pvp") + ", economy " + rowCount("economy") + ", culture " + rowCount("chat_culture") + "; runtime: " + _spots.size() + " validated spots, " + _partyBuffs.size() + " party/buff scenarios, " + _lines.size() + " chat lines, " + _terms.size() + " terms.");
	}
	
	private void buildSpots()
	{
		final List<List<String>> rows = _rows.getOrDefault("locations", List.of());
		for (int i = 0; i < rows.size(); i++)
		{
			final int row = i + 1;
			if (!"matched".equals(status("locations", row)))
			{
				continue;
			}
			final String[] s = _status.get("locations").get(row);
			if (s[2].isEmpty() || s[3].isEmpty() || s[4].isEmpty())
			{
				continue;
			}
			final List<String> r = rows.get(i);
			final int[] band = parseBand(r.isEmpty() ? "" : r.get(0));
			if (band == null)
			{
				continue;
			}
			try
			{
				final String name = (r.size() > 2) && !r.get(2).isBlank() && !r.get(2).trim().equals("?") ? r.get(2).trim() : r.get(1).trim();
				_spots.add(new KbSpot(row, name, band[0], band[1], s[1].isEmpty() ? 0 : Integer.parseInt(s[1]), new Location(Integer.parseInt(s[2]), Integer.parseInt(s[3]), Integer.parseInt(s[4])), s[5]));
			}
			catch (NumberFormatException e)
			{
				// Skip a broken validation row.
			}
		}
	}
	
	private void buildPartyBuffs()
	{
		final List<List<String>> rows = _rows.getOrDefault("party_buffs", List.of());
		for (int i = 0; i < rows.size(); i++)
		{
			final int row = i + 1;
			if (!"matched".equals(status("party_buffs", row)))
			{
				continue;
			}
			final String ids = _status.get("party_buffs").get(row)[6];
			final List<Integer> skills = new ArrayList<>();
			for (String id : ids.split(";"))
			{
				try
				{
					if (!id.isBlank())
					{
						skills.add(Integer.parseInt(id.trim()));
					}
				}
				catch (NumberFormatException e)
				{
					// Skip.
				}
			}
			if (skills.isEmpty())
			{
				continue; // only scenarios that map to existing skill ids
			}
			final List<String> r = rows.get(i);
			_partyBuffs.add(new PartyBuffScenario(row, r.get(0), r.size() > 1 ? r.get(1) : "", r.size() > 2 ? r.get(2) : "", Collections.unmodifiableList(skills)));
		}
	}
	
	private void buildCulture()
	{
		final List<List<String>> rows = _rows.getOrDefault("chat_culture", List.of());
		for (int i = 0; i < rows.size(); i++)
		{
			final int row = i + 1;
			if (!"matched".equals(status("chat_culture", row)))
			{
				continue;
			}
			final List<String> r = rows.get(i);
			if (r.size() < 4)
			{
				continue;
			}
			final String text = r.get(1).replace('\n', ' ').strip();
			final boolean term = "term".equals(_status.get("chat_culture").get(row)[7]);
			if (text.isEmpty() || !isCleanCultureText(text, term))
			{
				continue;
			}
			(term ? _terms : _lines).add(new CultureEntry(row, r.get(0), text, term));
		}
	}
	
	// ------------------------------------------------------------------
	// Content filter for culture lines (defence in depth on top of validation.csv).
	// ------------------------------------------------------------------
	private static final String[] SLURS =
	{
		"хуй", "хуе", "хуё", "пизд", "ебат", "ебан", "ёбан", "ебал", "блят", "бляд", "сука", "суки", "мудак", "мудил", "пидор", "пидар", "пидр", "гандон", "залуп",
		"жоп", "сран", "срать", "дерьм", "говно", "говна", "долбо", "уеб", "уёб", "шлюх", "мраз", "ублюд", "чмо", "дебил", "даун", "идиот", "тупор", "сыкун", "позорищ",
		"negr", "нигер", "ниггер", "хач", "чурк", "хохол", "хохл", "fag", "fuck", "shit", "bitch", "dick", "cunt", "retard", "nigg"
	};
	private static final Pattern LINK = Pattern.compile("(https?://|www\\.|\\.(ru|com|net|org|ua|info)\\b|discord|skype|icq|telegram|vk\\.com)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern RMT = Pattern.compile("(кол[ыа]?\\b|\\bcol\\b|\\bews\\b|вебмани|webmoney|qiwi|киви|руб\\b|рубл|\\$|долл|реал|донат|платн|за вознагражд|цена|\\bцены\\b|оплат|аккаунт|\\d+\\s*(кк|ккк)\\b)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern CONTACT = Pattern.compile("(\\bпм\\b|\\bлс\\b|\\bpm\\b|в приват|пиши|пишите|писать|обращ|тимспик|\\bтс\\d?\\b|teamspeak|форум)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern FORUM = Pattern.compile("(^ап\\b|^up\\b|ап ап|сабж|актуальн|топик|закрыт|~~|=>|#|\\?\\?\\?|подписк)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern AD = Pattern.compile("(набор в|открыт набор|вед[её]тся набор|продолжается набор|набор продолж|приглаша|требуется|требуются|распродаж|гарантированно|получите|велком|продам|куплю|\\bwtb\\b|\\bwts\\b|\\bwtt\\b)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern NICK = Pattern.compile("\\b(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{4,}\\b");
	private static final String[] NAMES =
	{
		"mas0ns", "asgard", "skyrim", "enclave", "mugivars", "mercenaries", "destiny", "desteny", "winter", "delirium", "mephistodreams", "lastmemories",
		"dark riders", "overgods", "3dtex", "renaissance", "utopia", "river sharks", "redline", "blackforest", "eagleheart", "cerberus", "mirinda", "mighty",
		"bella", "ryzen", "figar0", "twoface", "mars1", "duncanthetall", "gembala", "st1morol", "newcomb", "kolipso", "crompus", "porthos", "blacksepia", "negrone"
	};
	
	/**
	 * @param text a culture line or term
	 * @param term true for dictionary terms (only slurs and links disqualify a term)
	 * @return true if the text may enter the chat phrase pool
	 */
	public static boolean isCleanCultureText(String text, boolean term)
	{
		if ((text == null) || text.isBlank())
		{
			return false;
		}
		final String t = text.toLowerCase(Locale.ROOT).replace('ё', 'е').strip();
		for (String s : SLURS)
		{
			if (t.contains(s.replace('ё', 'е')))
			{
				return false;
			}
		}
		if (Pattern.compile("(?<![\\p{L}])жид").matcher(t).find() || LINK.matcher(text).find())
		{
			return false;
		}
		if (term)
		{
			return true;
		}
		if (RMT.matcher(t).find() || CONTACT.matcher(t).find() || FORUM.matcher(t).find() || AD.matcher(t).find() || NICK.matcher(text).find())
		{
			return false;
		}
		for (String n : NAMES)
		{
			if (t.contains(n))
			{
				return false;
			}
		}
		return (t.length() >= 2) && (t.length() <= 90) && !t.endsWith(":") && !text.contains("\\") && !text.contains("|");
	}
	
	// ------------------------------------------------------------------
	// Runtime accessors
	// ------------------------------------------------------------------
	
	/** @return validated KB hunting spots whose level band fits the level (empty when disabled). */
	public List<KbSpot> spotsForLevel(int level)
	{
		ensureLoaded();
		if (!PhantomConfig.KNOWLEDGE_BASE_ENABLED || !PhantomConfig.KNOWLEDGE_BASE_SPOTS_ENABLED)
		{
			return List.of();
		}
		final List<KbSpot> out = new ArrayList<>();
		for (KbSpot s : _spots)
		{
			if ((level >= (s.minLevel() - 1)) && (level <= (s.maxLevel() + 1)))
			{
				out.add(s);
			}
		}
		return out;
	}
	
	public List<KbSpot> getValidatedSpots()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_spots);
	}
	
	/** Validated party/buff scenarios (data for the combat meta templates). */
	public List<PartyBuffScenario> getPartyBuffScenarios()
	{
		ensureLoaded();
		if (!PhantomConfig.KNOWLEDGE_BASE_ENABLED || !PhantomConfig.KNOWLEDGE_BASE_PARTY_BUFFS_ENABLED)
		{
			return List.of();
		}
		return Collections.unmodifiableList(_partyBuffs);
	}
	
	public List<CultureEntry> getChatLines()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_lines);
	}
	
	public List<CultureEntry> getTerms()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_terms);
	}
	
	/**
	 * Occasionally replaces a template chat line with a KB culture line of a matching situation (or a term for class questions).
	 * Returns the original line when the KB is disabled, the section has no KB mapping, or by chance.
	 */
	public String maybeCultureLine(String section, String original)
	{
		if ((section == null) || !PhantomConfig.KNOWLEDGE_BASE_ENABLED || !PhantomConfig.KNOWLEDGE_BASE_CHAT_ENABLED)
		{
			return original;
		}
		ensureLoaded();
		if (Rnd.get(100) >= PhantomConfig.KNOWLEDGE_BASE_CHAT_PERCENT)
		{
			return original;
		}
		final String sec = section.toLowerCase(Locale.ROOT);
		if (sec.equals("ru_class") && !_terms.isEmpty() && (Rnd.get(100) < 50))
		{
			final CultureEntry t = _terms.get(Rnd.get(_terms.size()));
			return original == null ? t.text() : original;
		}
		final List<CultureEntry> fit = new ArrayList<>();
		for (CultureEntry e : _lines)
		{
			if (fitsSection(e.situation(), sec))
			{
				fit.add(e);
			}
		}
		return fit.isEmpty() ? original : fit.get(Rnd.get(fit.size())).text();
	}
	
	public static boolean fitsSection(String situation, String section)
	{
		switch (situation)
		{
			case "Приветствие/ответ":
				return section.startsWith("ru_greet") || section.startsWith("amb_greet") || section.startsWith("ru_thanks") || section.startsWith("ru_bye") || section.startsWith("ru_casual");
			case "Пати/КП":
				return section.startsWith("ru_party") || section.equals("party_yes") || section.startsWith("amb_group_banter");
			case "Клан/академия":
				return section.startsWith("ru_clan") || section.startsWith("amb_town");
			case "Координация боя":
				return section.startsWith("amb_party_yes") || section.startsWith("amb_train");
			case "Общение/бантер":
				return section.startsWith("amb_group_banter") || section.startsWith("ru_casual") || section.startsWith("ru_joke");
			case "РБ/эпик":
				return section.startsWith("amb_shout");
			default:
				return false;
		}
	}
	
	public int rowCount(String section)
	{
		final List<List<String>> r = _rows.get(section);
		return r == null ? 0 : r.size();
	}
	
	public String status(String section, int row)
	{
		final Map<Integer, String[]> m = _status.get(section);
		final String[] s = m == null ? null : m.get(row);
		return s == null ? "unknown" : s[0];
	}
	
	public int countStatus(String section, String status)
	{
		int n = 0;
		for (int row = 1; row <= rowCount(section); row++)
		{
			if (status.equals(status(section, row)))
			{
				n++;
			}
		}
		return n;
	}
	
	static int[] parseBand(String s)
	{
		final String t = s.replace('\u2013', '-').replace('\u2014', '-').trim();
		final String[] p = t.split("-");
		try
		{
			if (p.length == 1)
			{
				final int v = (int) Double.parseDouble(p[0].trim());
				return new int[]
				{
					v,
					v
				};
			}
			return new int[]
			{
				Integer.parseInt(p[0].trim()),
				Integer.parseInt(p[1].trim())
			};
		}
		catch (Exception e)
		{
			return null;
		}
	}
	
	/** RFC 4180 CSV parser (quoted fields, doubled quotes, newlines inside quotes, CRLF). */
	public static List<List<String>> parseCsv(String text) throws IOException
	{
		final List<List<String>> rows = new ArrayList<>();
		List<String> row = new ArrayList<>();
		final StringBuilder cell = new StringBuilder();
		boolean quoted = false;
		final String s = text.startsWith("\uFEFF") ? text.substring(1) : text;
		for (int i = 0; i < s.length(); i++)
		{
			final char c = s.charAt(i);
			if (quoted)
			{
				if (c == '"')
				{
					if (((i + 1) < s.length()) && (s.charAt(i + 1) == '"'))
					{
						cell.append('"');
						i++;
					}
					else
					{
						quoted = false;
					}
				}
				else
				{
					cell.append(c);
				}
			}
			else if (c == '"')
			{
				quoted = true;
			}
			else if (c == ',')
			{
				row.add(cell.toString());
				cell.setLength(0);
			}
			else if ((c == '\n') || (c == '\r'))
			{
				if ((c == '\r') && ((i + 1) < s.length()) && (s.charAt(i + 1) == '\n'))
				{
					i++;
				}
				row.add(cell.toString());
				cell.setLength(0);
				rows.add(row);
				row = new ArrayList<>();
			}
			else
			{
				cell.append(c);
			}
		}
		if ((cell.length() > 0) || !row.isEmpty())
		{
			row.add(cell.toString());
			rows.add(row);
		}
		if (quoted)
		{
			throw new IOException("Unclosed quoted field in CSV");
		}
		return rows;
	}
}
