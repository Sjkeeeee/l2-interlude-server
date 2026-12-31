/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Dot endgame reference. Only rows validated against the datapack are retained. */
public final class PhantomEndgameKb
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEndgameKb.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb/endgame";
	public static final String SPOT_PREFIX = "kb7s_";

	public enum Section
	{
		SIEGES("sieges", 7),
		OLYMPIAD("olympiad", 8),
		SEVEN_SIGNS("seven_signs", 8),
		EPICS("epics", 8);

		public final String file;
		public final int columns;

		Section(String file, int columns)
		{
			this.file = file;
			this.columns = columns;
		}

		public boolean enabled()
		{
			if (!PhantomConfig.ENDGAME_KB_ENABLED)
			{
				return false;
			}
			return switch (this)
			{
				case SIEGES -> PhantomConfig.ENDGAME_KB_SIEGES_ENABLED;
				case OLYMPIAD -> PhantomConfig.ENDGAME_KB_OLYMPIAD_ENABLED;
				case SEVEN_SIGNS -> PhantomConfig.ENDGAME_KB_SEVEN_SIGNS_ENABLED;
				case EPICS -> PhantomConfig.ENDGAME_KB_EPICS_ENABLED;
			};
		}
	}

	public record Row(Section section, int row, String category, String subject, String sourceStatus, String sourceUrls,
		Map<String, String> cells, Map<String, String> resolved, List<Integer> npcIds, List<Integer> skillIds, List<Integer> itemIds)
	{
		public String cell(String name)
		{
			return cells.getOrDefault(name, "");
		}

		public int number(String name)
		{
			return Integer.parseInt(resolved.get(name));
		}

		public String value(String name)
		{
			return resolved.getOrDefault(name, "");
		}
	}

	public record Dungeon(String key, String name, boolean necropolis, int minLevel, int maxLevel, Location anchor,
		int minX, int maxX, int minY, int maxY, int entryNpc, int exitNpc, Location entry, Location landing,
		Location exit, Location surface, List<Integer> mobIds)
	{
		public boolean inBand(int level)
		{
			return (level >= minLevel) && (level <= maxLevel);
		}

		public boolean contains(int x, int y, int z)
		{
			return (x >= minX) && (x <= maxX) && (y >= minY) && (y <= maxY) && (Math.abs(z - landing.getZ()) <= 1200);
		}

		public String spotKey()
		{
			return SPOT_PREFIX + key;
		}

		public PhantomSpots.Spot spot()
		{
			return new PhantomSpots.Spot(spotKey(), name, anchor, minLevel, maxLevel);
		}
	}

	public enum Assessment
	{
		FAVORABLE,
		DIFFICULT,
		MIXED,
		UNSPECIFIED
	}

	/** Qualitative hint, not a measured win probability. */
	public record Matchup(int classId, int opponentClassId, Assessment assessment, String favorable, String difficult,
		String actions, String cautions, String sourceStatus, List<Integer> skillIds)
	{
	}

	/** Snapshot of the server state used by DungeonGatekeeper. */
	public record Access(int period, int winner, int avariceOwner, int gnosisOwner, boolean openCatacombs, boolean openNecropolises)
	{
	}

	private static final PhantomEndgameKb INSTANCE = new PhantomEndgameKb();
	private Map<Section, List<Row>> _rows = new EnumMap<>(Section.class);
	private List<Dungeon> _dungeons = List.of();
	private volatile boolean _loaded;

	public PhantomEndgameKb()
	{
	}

	public static PhantomEndgameKb getInstance()
	{
		return INSTANCE;
	}

	public void ensureLoaded()
	{
		if (!_loaded)
		{
			synchronized (this)
			{
				if (!_loaded)
				{
					load(Paths.get(DEFAULT_DIR));
				}
			}
		}
	}

	/** Atomic load: a missing or broken data set leaves this knowledge base empty. */
	public synchronized void load(Path dir)
	{
		_rows = new EnumMap<>(Section.class);
		_dungeons = List.of();
		_loaded = true;
		if (!PhantomConfig.ENDGAME_KB_ENABLED)
		{
			return;
		}
		try
		{
			final List<List<String>> validation = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve("validation.csv"), StandardCharsets.UTF_8));
			if (validation.isEmpty())
			{
				throw new IllegalArgumentException("empty validation.csv");
			}
			final Map<String, Map<String, String>> byRow = new HashMap<>();
			final Set<String> duplicates = new HashSet<>();
			for (int i = 1; i < validation.size(); i++)
			{
				final List<String> v = validation.get(i);
				if ((v.size() == 1) && v.get(0).isBlank())
				{
					continue;
				}
				if (v.size() != validation.get(0).size())
				{
					throw new IllegalArgumentException("invalid validation.csv record " + (i + 1));
				}
				final Map<String, String> m = map(validation.get(0), v);
				final String key = m.get("section") + ":" + m.get("row");
				if (byRow.put(key, m) != null)
				{
					duplicates.add(key);
				}
			}
			final Map<Section, List<Row>> loaded = new EnumMap<>(Section.class);
			final List<Dungeon> dungeons = new ArrayList<>();
			int total = 0;
			for (Section section : Section.values())
			{
				if (!section.enabled())
				{
					continue;
				}
				final List<List<String>> data = PhantomKnowledgeBase.parseCsv(Files.readString(dir.resolve(section.file + ".csv"), StandardCharsets.UTF_8));
				if (data.isEmpty() || (data.get(0).size() != section.columns + 1) || !"source_urls".equals(data.get(0).get(section.columns)) || !"Статус".equals(data.get(0).get(section.columns - 2)))
				{
					throw new IllegalArgumentException("invalid header in " + section.file + ".csv");
				}
				final List<String> header = data.get(0);
				final List<Row> rows = new ArrayList<>();
				for (int i = 1; i < data.size(); i++)
				{
					final List<String> cells = data.get(i);
					if ((cells.size() == 1) && cells.get(0).isBlank())
					{
						continue;
					}
					if (cells.size() != header.size())
					{
						throw new IllegalArgumentException("invalid " + section.file + ".csv record " + (i + 1));
					}
					final String key = section.file + ":" + (i + 1);
					final Map<String, String> v = byRow.get(key);
					if ((v == null) || duplicates.contains(key) || !"matched".equals(v.get("status")))
					{
						continue;
					}
					if (!digest(cells.subList(0, section.columns)).equals(v.get("sha256")))
					{
						LOGGER.warning("Phantom endgame KB: " + key + " changed since validation; ignored.");
						continue;
					}
					final Row row = new Row(section, i + 1, cells.get(0), cells.get(1), cells.get(section.columns - 2), cells.get(section.columns),
						map(header, cells), v, ints(v.get("npc_ids")), ints(v.get("skill_ids")), ints(v.get("item_ids")));
					if ((section == Section.SEVEN_SIGNS) && ("catacomb".equals(row.value("kind")) || "necropolis".equals(row.value("kind"))))
					{
						final Dungeon d = new Dungeon(row.value("key"), row.subject(), "necropolis".equals(row.value("kind")),
							row.number("min_level"), row.number("max_level"), new Location(row.number("x"), row.number("y"), row.number("z")),
							row.number("min_x"), row.number("max_x"), row.number("min_y"), row.number("max_y"),
							row.number("entry_npc"), row.number("exit_npc"), loc(row.value("entry_xyz")), loc(row.value("landing_xyz")),
							loc(row.value("exit_xyz")), loc(row.value("surface_xyz")), row.npcIds());
						if ((d.minLevel() < 1) || (d.maxLevel() > 80) || (d.minLevel() > d.maxLevel()) || !d.contains(d.anchor().getX(), d.anchor().getY(), d.anchor().getZ()))
						{
							throw new IllegalArgumentException("invalid dungeon " + d.key());
						}
						dungeons.add(d);
					}
					rows.add(row);
					total++;
				}
				loaded.put(section, List.copyOf(rows));
			}
			_rows = loaded;
			_dungeons = List.copyOf(dungeons);
			LOGGER.info("Phantom endgame KB: " + total + " validated rows, " + dungeons.size() + " Seven Signs dungeons.");
		}
		catch (Exception e)
		{
			_rows = new EnumMap<>(Section.class);
			_dungeons = List.of();
			LOGGER.warning("Phantom endgame KB: couldn't load " + dir + ": " + e);
		}
	}

	private static Map<String, String> map(List<String> header, List<String> values)
	{
		final Map<String, String> m = new LinkedHashMap<>();
		for (int i = 0; i < header.size(); i++)
		{
			m.put(header.get(i), values.get(i));
		}
		return Collections.unmodifiableMap(m);
	}

	private static List<Integer> ints(String value)
	{
		final List<Integer> out = new ArrayList<>();
		if ((value != null) && !value.isBlank())
		{
			for (String s : value.split(";"))
			{
				out.add(Integer.parseInt(s.trim()));
			}
		}
		return List.copyOf(out);
	}

	private static Location loc(String value)
	{
		final List<Integer> p = ints(value);
		if (p.size() != 3)
		{
			throw new IllegalArgumentException("invalid coordinates: " + value);
		}
		return new Location(p.get(0), p.get(1), p.get(2));
	}

	private static String digest(List<String> cells) throws Exception
	{
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		for (String c : cells)
		{
			final byte[] b = c.getBytes(StandardCharsets.UTF_8);
			md.update((b.length + ":").getBytes(StandardCharsets.US_ASCII));
			md.update(b);
		}
		return HexFormat.of().formatHex(md.digest());
	}

	public synchronized List<Row> rows(Section section)
	{
		return section.enabled() ? _rows.getOrDefault(section, List.of()) : List.of();
	}

	public List<Row> sieges()
	{
		return rows(Section.SIEGES);
	}

	public List<Row> epics()
	{
		return rows(Section.EPICS);
	}

	/** Epic scenario in sheet order. Names: antharas, valakas, baium, zaken, queenant, frintezza. */
	public List<Row> epic(String name)
	{
		final List<Row> out = new ArrayList<>();
		if (name != null)
		{
			for (Row r : epics())
			{
				if (r.value("key").equalsIgnoreCase(name))
				{
					out.add(r);
				}
			}
		}
		return List.copyOf(out);
	}

	/** Validated siege rows referring to a castle or clan-hall zone. */
	public List<Row> siegesForZone(String zone)
	{
		final List<Row> out = new ArrayList<>();
		if (zone != null)
		{
			for (Row r : sieges())
			{
				if (List.of(r.value("zone").split(";")).contains(zone))
				{
					out.add(r);
				}
			}
		}
		return List.copyOf(out);
	}

	public synchronized List<Dungeon> dungeons()
	{
		return Section.SEVEN_SIGNS.enabled() ? _dungeons : List.of();
	}

	public Dungeon dungeon(String key)
	{
		if (key != null)
		{
			final String k = key.startsWith(SPOT_PREFIX) ? key.substring(SPOT_PREFIX.length()) : key;
			for (Dungeon d : dungeons())
			{
				if (d.key().equals(k))
				{
					return d;
				}
			}
		}
		return null;
	}

	/** Every member must be inside the inclusive level band and allowed to enter. */
	public List<Dungeon> dungeonsForParty(List<Integer> levels, java.util.function.Predicate<Dungeon> allowed)
	{
		final List<Dungeon> out = new ArrayList<>();
		if (!PhantomConfig.ENDGAME_KB_SPOTS_ENABLED || (levels == null) || (levels.size() < 2))
		{
			return out;
		}
		for (Dungeon d : dungeons())
		{
			boolean ok = true;
			for (Integer level : levels)
			{
				if ((level == null) || !d.inBand(level))
				{
					ok = false;
					break;
				}
			}
			if (ok && ((allowed == null) || allowed.test(d)))
			{
				out.add(d);
			}
		}
		return out;
	}

	/**
	 * Mirrors DungeonGatekeeper. Unlike the native gate, transitional periods are also closed:
	 * phantoms do not start a new dungeon trip during recruiting or result calculation.
	 */
	public static boolean canEnter(Access a, int cabal, boolean necropolis)
	{
		if (a == null)
		{
			return false;
		}
		if ((a.period() != SevenSigns.PERIOD_COMPETITION) && (a.period() != SevenSigns.PERIOD_SEAL_VALIDATION))
		{
			return false;
		}
		if (necropolis ? a.openNecropolises() : a.openCatacombs())
		{
			return true;
		}
		if (cabal == SevenSigns.CABAL_NULL)
		{
			return false;
		}
		if (a.period() == SevenSigns.PERIOD_SEAL_VALIDATION)
		{
			final int seal = necropolis ? a.avariceOwner() : a.gnosisOwner();
			if (a.winner() == SevenSigns.CABAL_NULL)
			{
				return true;
			}
			return (cabal == a.winner()) && (seal == a.winner());
		}
		return true;
	}

	/** Seven Signs currency explicitly recorded in validated rows: seal stones and Ancient Adena. */
	public boolean isSevenSignsCurrency(int itemId)
	{
		if (!PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED)
		{
			return false;
		}
		if ((itemId != SevenSigns.SEAL_STONE_BLUE_ID) && (itemId != SevenSigns.SEAL_STONE_GREEN_ID) && (itemId != SevenSigns.SEAL_STONE_RED_ID) && (itemId != 5575))
		{
			return false;
		}
		for (Row r : rows(Section.SEVEN_SIGNS))
		{
			if (r.itemIds().contains(itemId))
			{
				return true;
			}
		}
		return false;
	}

	/** Hint for a second or third profession against the actual opponent class; null if unavailable. */
	public Matchup matchup(PlayerClass own, PlayerClass opponent)
	{
		if ((own == null) || (opponent == null) || !Section.OLYMPIAD.enabled())
		{
			return null;
		}
		Row selected = null;
		for (Row r : rows(Section.OLYMPIAD))
		{
			if ("matchup".equals(r.value("kind")) && ((r.number("class_id") == own.getId()) || (r.number("parent_class_id") == own.getId())))
			{
				selected = r;
				break;
			}
		}
		if (selected == null)
		{
			return null;
		}
		final List<Integer> fav = ints(selected.value("favorable"));
		final List<Integer> dif = ints(selected.value("difficult"));
		final boolean favorable = fav.contains(opponent.getId());
		final boolean difficult = dif.contains(opponent.getId());
		final Assessment assessment = favorable && difficult ? Assessment.MIXED : favorable ? Assessment.FAVORABLE : difficult ? Assessment.DIFFICULT : Assessment.UNSPECIFIED;
		return new Matchup(selected.number("class_id"), opponent.getId(), assessment,
			selected.cell("Благоприятные противники (условно)"), selected.cell("Сложные противники (условно)"),
			selected.cell("Действия / правило"), selected.cell("Ошибки / оговорки"), selected.sourceStatus(), selected.skillIds());
	}
}
