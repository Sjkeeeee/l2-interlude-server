import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Access;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Assessment;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Dungeon;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Matchup;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Row;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Section;
import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Offline checks for the Dot endgame reference (config/phantom/kb/endgame). */
public class PhantomEndgameKbTest
{
	private static int passed;
	private static int failed;
	private static Path dir;
	private static Path tmp;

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

	private static List<List<String>> csv(String name) throws IOException
	{
		return new ArrayList<>(PhantomKnowledgeBase.parseCsv(Files.readString(tmp.resolve(name), StandardCharsets.UTF_8)));
	}

	private static void write(String name, List<List<String>> rows) throws IOException
	{
		final StringBuilder b = new StringBuilder();
		for (List<String> row : rows)
		{
			for (int i = 0; i < row.size(); i++)
			{
				if (i > 0)
				{
					b.append(',');
				}
				b.append('"').append(row.get(i).replace("\"", "\"\"")).append('"');
			}
			b.append('\n');
		}
		Files.writeString(tmp.resolve(name), b.toString(), StandardCharsets.UTF_8);
	}

	private static void reset() throws IOException
	{
		for (String f : new String[] { "sieges.csv", "olympiad.csv", "seven_signs.csv", "epics.csv", "validation.csv" })
		{
			Files.copy(dir.resolve(f), tmp.resolve(f), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static void enableAll()
	{
		PhantomConfig.ENDGAME_KB_ENABLED = true;
		PhantomConfig.ENDGAME_KB_SEVEN_SIGNS_ENABLED = true;
		PhantomConfig.ENDGAME_KB_SPOTS_ENABLED = true;
		PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED = true;
		PhantomConfig.ENDGAME_KB_OLYMPIAD_ENABLED = true;
		PhantomConfig.ENDGAME_KB_SIEGES_ENABLED = true;
		PhantomConfig.ENDGAME_KB_EPICS_ENABLED = true;
	}

	private static int count(PhantomEndgameKb kb)
	{
		int n = 0;
		for (Section s : Section.values())
		{
			n += kb.rows(s).size();
		}
		return n;
	}

	public static void main(String[] args) throws Exception
	{
		Path dist = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game");
		if (!Files.isDirectory(dist))
		{
			dist = Paths.get("dist/game");
		}
		dir = dist.resolve("config/phantom/kb/endgame");
		tmp = Files.createTempDirectory("endgamekb");
		try
		{
			reset();
			run(dist);
		}
		finally
		{
			enableAll();
			try (Stream<Path> files = Files.walk(tmp))
			{
				for (Path p : files.sorted(Comparator.reverseOrder()).toList())
				{
					Files.deleteIfExists(p);
				}
			}
		}
		System.out.println("PhantomEndgameKbTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}

	private static void run(Path dist) throws Exception
	{
		enableAll();
		final PhantomEndgameKb kb = new PhantomEndgameKb();
		kb.load(dir);
		final int[] totals = { 61, 54, 52, 63 };
		final int[] matched = { 35, 36, 39, 31 };
		final List<List<String>> validation = csv("validation.csv");
		final Set<String> allowed = new HashSet<>();
		for (int i = 1; i < validation.size(); i++)
		{
			final List<String> v = validation.get(i);
			if (v.get(2).equals("matched"))
			{
				allowed.add(v.get(0) + ":" + v.get(1));
			}
		}
		int index = 0;
		for (Section s : Section.values())
		{
			int rows = 0;
			final List<List<String>> data = csv(s.file + ".csv");
			for (int i = 1; i < data.size(); i++)
			{
				if (!((data.get(i).size() == 1) && data.get(i).get(0).isBlank()))
				{
					rows++;
				}
			}
			check(s.file + " source has " + totals[index] + " rows", rows == totals[index]);
			check(s.file + " loads " + matched[index] + " matched rows", kb.rows(s).size() == matched[index]);
			boolean only = true;
			for (Row r : kb.rows(s))
			{
				only &= allowed.contains(s.file + ":" + r.row());
			}
			check(s.file + " contains only matched rows", only);
			index++;
		}

		check("siege lookup by zone", !kb.siegesForZone("gludio_castle_battlefield_territory").isEmpty());
		check("unknown siege zone is empty", kb.siegesForZone("no_such_zone").isEmpty());
		boolean allEpics = true;
		for (String e : new String[] { "antharas", "valakas", "baium", "zaken", "queenant", "frintezza" })
		{
			allEpics &= !kb.epic(e).isEmpty();
		}
		check("all six epics have validated data", allEpics);
		check("unknown epic is empty", kb.epic("unknown").isEmpty());

		// Dungeon selection.
		check("14 dungeons loaded", kb.dungeons().size() == 14);
		check("six catacombs", kb.dungeons().stream().filter(d -> !d.necropolis()).count() == 6);
		check("eight necropolises", kb.dungeons().stream().filter(Dungeon::necropolis).count() == 8);
		boolean bands = true;
		final Set<String> seen = new HashSet<>();
		for (int level = 1; level <= 81; level++)
		{
			final List<Dungeon> got = kb.dungeonsForParty(List.of(level, level), d -> true);
			int expected = 0;
			for (Dungeon d : kb.dungeons())
			{
				if ((level >= d.minLevel()) && (level <= d.maxLevel()))
				{
					expected++;
				}
			}
			bands &= got.size() == expected;
			for (Dungeon d : got)
			{
				bands &= d.inBand(level) && (kb.dungeon(d.spot().key()) == d);
				seen.add(d.key());
			}
		}
		check("dungeon candidates respect every level band", bands && (seen.size() == 14));
		check("no dungeon for starting players", kb.dungeonsForParty(List.of(1, 1), d -> true).isEmpty());
		check("solo players get no dungeon", kb.dungeonsForParty(List.of(45), d -> true).isEmpty());
		check("mixed-level party excludes unsuitable dungeons", kb.dungeonsForParty(List.of(25, 80), d -> true).isEmpty());
		final Dungeon branded = kb.dungeon("cata-branded");
		check("Branded inclusive boundaries", (branded != null) && !branded.inBand(branded.minLevel() - 1) && branded.inBand(branded.minLevel()) && branded.inBand(branded.maxLevel()) && !branded.inBand(branded.maxLevel() + 1));
		check("access predicate filters candidates", kb.dungeonsForParty(List.of(45, 45), d -> false).isEmpty());

		final int dawn = SevenSigns.CABAL_DAWN;
		final int dusk = SevenSigns.CABAL_DUSK;
		final int none = SevenSigns.CABAL_NULL;
		final Access competition = new Access(SevenSigns.PERIOD_COMPETITION, none, none, none, false, false);
		check("registered cabals enter during competition", PhantomEndgameKb.canEnter(competition, dawn, false) && PhantomEndgameKb.canEnter(competition, dusk, true));
		check("unregistered player cannot enter", !PhantomEndgameKb.canEnter(competition, none, false));
		check("recruiting period is closed", !PhantomEndgameKb.canEnter(new Access(SevenSigns.PERIOD_COMP_RECRUITING, none, none, none, false, false), dawn, false));
		check("results period is closed", !PhantomEndgameKb.canEnter(new Access(SevenSigns.PERIOD_COMP_RESULTS, dawn, dawn, dawn, false, false), dawn, true));
		final Access seal = new Access(SevenSigns.PERIOD_SEAL_VALIDATION, dawn, none, dawn, false, false);
		check("winner with Gnosis enters catacombs", PhantomEndgameKb.canEnter(seal, dawn, false));
		check("Avarice is required for necropolises", !PhantomEndgameKb.canEnter(seal, dawn, true));
		check("loser cannot enter during seal validation", !PhantomEndgameKb.canEnter(seal, dusk, false));
		check("tie admits registered players", PhantomEndgameKb.canEnter(new Access(SevenSigns.PERIOD_SEAL_VALIDATION, none, none, none, false, false), dusk, true));
		check("configured open catacombs do not open necropolises", PhantomEndgameKb.canEnter(new Access(SevenSigns.PERIOD_COMPETITION, none, none, none, true, false), none, false) && !PhantomEndgameKb.canEnter(new Access(SevenSigns.PERIOD_COMPETITION, none, none, none, true, false), none, true));

		check("seal stones and Ancient Adena recognized", kb.isSevenSignsCurrency(6360) && kb.isSevenSignsCurrency(6361) && kb.isSevenSignsCurrency(6362) && kb.isSevenSignsCurrency(5575));
		check("ordinary Adena is not Seven Signs currency", !kb.isSevenSignsCurrency(57));

		// Olympiad hints.
		int classes = 0;
		for (Row r : kb.rows(Section.OLYMPIAD))
		{
			if (r.value("kind").equals("matchup"))
			{
				classes++;
			}
		}
		check("31 profession matchups", classes == 31);
		final Matchup m = kb.matchup(PlayerClass.DUELIST, PlayerClass.TREASURE_HUNTER);
		check("favorable opponent matchup", (m != null) && (m.assessment() == Assessment.FAVORABLE));
		check("second profession uses its Duelist-line data", (kb.matchup(PlayerClass.GLADIATOR, PlayerClass.TREASURE_HUNTER) != null) && (kb.matchup(PlayerClass.GLADIATOR, PlayerClass.TREASURE_HUNTER).classId() == 88));
		check("mixed opponent matchup", kb.matchup(PlayerClass.DUELIST, PlayerClass.NECROMANCER).assessment() == Assessment.MIXED);
		check("unlisted opponent is unspecified", kb.matchup(PlayerClass.DUELIST, PlayerClass.DUELIST).assessment() == Assessment.UNSPECIFIED);
		check("starting class has no matchup", kb.matchup(PlayerClass.FIGHTER, PlayerClass.DUELIST) == null);
		check("null matchup classes", kb.matchup(null, PlayerClass.DUELIST) == null && kb.matchup(PlayerClass.DUELIST, null) == null);
		boolean difficult = false;
		for (PlayerClass pc : PlayerClass.values())
		{
			final Matchup h = kb.matchup(PlayerClass.DUELIST, pc);
			difficult |= (h != null) && (h.assessment() == Assessment.DIFFICULT);
		}
		check("difficult opponent matchup", difficult);
		final PhantomEndgameKb global = PhantomEndgameKb.getInstance();
		global.load(dir);
		check("combat meta exposes matchup", PhantomCombatMeta.getInstance().getOlympiadMatchup(PlayerClass.DUELIST, PlayerClass.TREASURE_HUNTER) != null);

		// Filtering a modified copy.
		final List<List<String>> v = csv("validation.csv");
		final int key = v.get(0).indexOf("key");
		int changed = 0;
		for (int i = 1; i < v.size(); i++)
		{
			final List<String> r = new ArrayList<>(v.get(i));
			if (r.size() > key)
			{
				if (r.get(0).equals("seven_signs") && r.get(key).equals("cata-branded"))
				{
					r.set(2, "mismatched");
					changed++;
				}
				else if (r.get(0).equals("seven_signs") && r.get(key).equals("necro-patriots"))
				{
					r.set(2, "unknown");
					changed++;
				}
				else if (r.get(0).equals("olympiad") && r.get(key).equals("olympiad-88"))
				{
					r.set(2, "unknown");
					changed++;
				}
				v.set(i, r);
			}
		}
		check("test fixture changed three rows", changed == 3);
		write("validation.csv", v);
		kb.load(tmp);
		check("filter drops mismatched and unknown rows", count(kb) == 138);
		boolean excluded = true;
		for (int level = 1; level <= 80; level++)
		{
			for (Dungeon d : kb.dungeonsForParty(List.of(level, level), x -> true))
			{
				excluded &= !d.key().equals("cata-branded") && !d.key().equals("necro-patriots");
			}
		}
		check("unvalidated dungeons are never party candidates", excluded && (kb.dungeons().size() == 12) && (kb.dungeon("kb7s_cata-branded") == null));
		check("unvalidated matchup is unavailable", kb.matchup(PlayerClass.DUELIST, PlayerClass.TREASURE_HUNTER) == null);

		// A row changed after validation must not be trusted.
		reset();
		final List<List<String>> ss = csv("seven_signs.csv");
		for (int i = 1; i < ss.size(); i++)
		{
			if ((i + 1) == 44)
			{
				final List<String> r = new ArrayList<>(ss.get(i));
				r.set(0, r.get(0) + " changed");
				ss.set(i, r);
			}
		}
		write("seven_signs.csv", ss);
		kb.load(tmp);
		check("changed source row is ignored", (kb.dungeon("cata-branded") == null) && (count(kb) == 140));

		reset();
		final List<List<String>> dup = csv("validation.csv");
		for (List<String> r : new ArrayList<>(dup))
		{
			if ((r.size() > key) && r.get(0).equals("seven_signs") && r.get(key).equals("cata-branded"))
			{
				dup.add(r);
				break;
			}
		}
		write("validation.csv", dup);
		kb.load(tmp);
		check("duplicate validation entries are ignored", kb.dungeon("cata-branded") == null);

		reset();
		Files.delete(tmp.resolve("validation.csv"));
		kb.load(tmp);
		check("missing validation loads nothing", (count(kb) == 0) && kb.dungeons().isEmpty());

		reset();
		Files.writeString(tmp.resolve("epics.csv"), "bad,header\n", StandardCharsets.UTF_8);
		kb.load(tmp);
		check("broken data set loads nothing", (count(kb) == 0) && kb.dungeons().isEmpty());

		// Switches.
		PhantomConfig.ENDGAME_KB_SIEGES_ENABLED = false;
		PhantomConfig.ENDGAME_KB_EPICS_ENABLED = false;
		kb.load(dir);
		check("sieges and epics can be disabled independently", kb.sieges().isEmpty() && kb.epics().isEmpty() && (kb.dungeons().size() == 14));
		enableAll();
		kb.load(dir);
		PhantomConfig.ENDGAME_KB_SPOTS_ENABLED = false;
		check("spot switch removes candidates", kb.dungeonsForParty(List.of(45, 45), d -> true).isEmpty());
		PhantomConfig.ENDGAME_KB_OLYMPIAD_ENABLED = false;
		check("Olympiad switch removes matchups", kb.matchup(PlayerClass.DUELIST, PlayerClass.TREASURE_HUNTER) == null);
		PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED = false;
		check("currency switch disables currency handling", !kb.isSevenSignsCurrency(6360));
		PhantomConfig.ENDGAME_KB_ENABLED = false;
		kb.load(dir);
		check("master switch loads nothing", (count(kb) == 0) && kb.dungeons().isEmpty());
		enableAll();

		final List<String> ini = Files.readAllLines(dist.resolve("config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		boolean defaults = true;
		for (String k : new String[] { "EndgameKbEnabled", "EndgameKbSevenSignsEnabled", "EndgameKbSpotsEnabled", "EndgameKbCurrencyEnabled", "EndgameKbOlympiadEnabled", "EndgameKbSiegesEnabled", "EndgameKbEpicsEnabled" })
		{
			defaults &= ini.stream().anyMatch(l -> l.trim().matches(k + "\\s*=\\s*True"));
		}
		check("all endgame switches default to True", defaults);
	}
}
