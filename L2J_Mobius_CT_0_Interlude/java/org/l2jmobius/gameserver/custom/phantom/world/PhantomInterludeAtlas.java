/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 8: Full Interlude D-S World Atlas).
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.Location;

/**
 * Structured Interlude world atlas covering all 9 major towns + 5 starter villages (14 hubs)
 * and 54 authentic lv 1-80 hunting spots spanning all 5 progression stages (D, C, B, A, S).
 */
public final class PhantomInterludeAtlas
{
	public enum Stage
	{
		D(1, 39),
		C(40, 51),
		B(52, 60),
		A(61, 75),
		S(76, 80);
		
		private final int _minLevel;
		private final int _maxLevel;
		
		Stage(int minLevel, int maxLevel)
		{
			_minLevel = minLevel;
			_maxLevel = maxLevel;
		}
		
		public int minLevel()
		{
			return _minLevel;
		}
		
		public int maxLevel()
		{
			return _maxLevel;
		}
		
		public static Stage parse(String raw)
		{
			if ((raw == null) || raw.isBlank())
			{
				return D;
			}
			final String s = raw.trim().toUpperCase();
			for (Stage st : values())
			{
				if (st.name().equals(s) || s.startsWith(st.name()))
				{
					return st;
				}
			}
			return D;
		}
		
		public static Stage forLevelCap(int levelCap)
		{
			if (levelCap <= 39)
			{
				return D;
			}
			if (levelCap <= 51)
			{
				return C;
			}
			if (levelCap <= 60)
			{
				return B;
			}
			if (levelCap <= 75)
			{
				return A;
			}
			return S;
		}
	}
	
	public record TownHub(
		String id,
		String name,
		boolean starterVillage,
		Location gatekeeper,
		Location warehouse,
		Location blacksmith,
		Location plazaCenter,
		Location townGate)
	{
	}
	
	public record AtlasSpot(
		String id,
		String name,
		int minLevel,
		int maxLevel,
		Stage stage,
		boolean partyRecommended,
		String preferredArchetype,
		String nearestTown,
		Location anchor)
	{
	}
	
	private static final Map<String, TownHub> TOWN_HUBS = new LinkedHashMap<>();
	private static final List<AtlasSpot> SPOTS = new ArrayList<>();
	
	static
	{
		// 9 Major Interlude Towns
		hub("giran", "Giran Castle Town", false,
			loc(83400, 147943, -3404), loc(83065, 146652, -3469), loc(79681, 150641, -3524), loc(82698, 148638, -3468), loc(82000, 142500, -3520));
		hub("dion", "Dion Castle Town", false,
			loc(15670, 142983, -2705), loc(16565, 142319, -2700), loc(18824, 145689, -3104), loc(18748, 145437, -3132), loc(19500, 140000, -3100));
		hub("gludio", "Town of Gludio", false,
			loc(-12672, 122776, -3116), loc(-14473, 123618, -3117), loc(-13669, 124438, -3116), loc(-14225, 123540, -3121), loc(-14500, 118500, -3160));
		hub("gludin", "Gludin Village", false,
			loc(-80826, 149775, -3043), loc(-81966, 151598, -3129), loc(-83118, 150922, -3129), loc(-82687, 150887, -3129), loc(-80600, 146200, -3040));
		hub("oren", "Town of Oren", false,
			loc(82956, 53162, -1495), loc(81650, 54443, -1525), loc(82913, 55832, -1525), loc(82321, 55139, -1529), loc(78800, 53600, -1550));
		hub("aden", "Town of Aden", false,
			loc(146783, 25808, -2012), loc(146867, 26780, -2200), loc(150086, 26395, -2260), loc(147450, 27064, -2208), loc(147400, 22600, -1985));
		hub("heine", "Heine", false,
			loc(111389, 219358, -3543), loc(109695, 220066, -3528), loc(113030, 218393, -3656), loc(111115, 219017, -3547), loc(111400, 214500, -3540));
		hub("goddard", "Town of Goddard", false,
			loc(147928, -55273, -2734), loc(149184, -56752, -2781), loc(146834, -56798, -2781), loc(147725, -56517, -2780), loc(147700, -52000, -2720));
		hub("rune", "Rune Township", false,
			loc(43799, -47727, -798), loc(43451, -48814, -796), loc(45247, -49725, -796), loc(43894, -48330, -797), loc(43800, -44000, -820));
		
		// 5 Starter Villages
		hub("talkingisland", "Talking Island Village", true,
			loc(-84169, 244693, -3729), loc(-83795, 242856, -3729), loc(-84402, 242862, -3729), loc(-84141, 243232, -3729), loc(-82500, 240500, -3720));
		hub("elven", "Elven Village", true,
			loc(46934, 51467, -2977), loc(47849, 50039, -2989), loc(45415, 50535, -3056), loc(45873, 49288, -3064), loc(48200, 52800, -2980));
		hub("darkelven", "Dark Elven Village", true,
			loc(9745, 15606, -4574), loc(13479, 17325, -4546), loc(11260, 17752, -4584), loc(12428, 16551, -4588), loc(12400, 13200, -4560));
		hub("orc", "Orc Village", true,
			loc(-45186, -112459, -236), loc(-43248, -113517, -216), loc(-44148, -115350, -240), loc(-44133, -113911, -244), loc(-46800, -113500, -240));
		hub("dwarven", "Dwarven Village", true,
			loc(115113, -178212, -901), loc(114325, -179873, -875), loc(115946, -180909, -1248), loc(116551, -182493, -1525), loc(115200, -174800, -880));
		
		// ================= STAGE D (lv 1-39): 18 spots =================
		spot("ti_north", "Talking Island North", 1, 10, Stage.D, false, "ANY", "talkingisland", loc(-84500, 237500, -3500));
		spot("ti_elven_ruins", "Elven Ruins (TI)", 10, 18, Stage.D, false, "FIGHTER", "talkingisland", loc(-98500, 240000, -3500));
		spot("ev_forest", "Elven Forest", 1, 12, Stage.D, false, "ARCHER", "elven", loc(42500, 48000, -3000));
		spot("ev_fortress", "Elven Fortress", 12, 20, Stage.D, false, "NUKER", "elven", loc(28500, 74500, -3700));
		spot("dev_spider", "Spider Nest (DE)", 1, 14, Stage.D, false, "DAGGER", "darkelven", loc(21000, 14500, -3600));
		spot("dev_school", "School of Dark Arts", 14, 22, Stage.D, false, "NUKER", "darkelven", loc(-50000, 56000, -3600));
		spot("orc_plateau", "Immortal Plateau", 1, 15, Stage.D, false, "FIGHTER", "orc", loc(-48000, -109000, -240));
		spot("dwarf_mines", "Mithril Mines Entrance", 1, 16, Stage.D, false, "SPOILER", "dwarven", loc(171900, -173300, 3440));
		spot("gludio_ruins_agony", "Ruins of Agony", 15, 22, Stage.D, false, "ANY", "gludio", loc(-42500, 119000, -3500));
		spot("gludio_ruins_despair", "Ruins of Despair", 18, 25, Stage.D, false, "NUKER", "gludio", loc(-20000, 138000, -3900));
		spot("gludin_abandoned", "Abandoned Camp", 20, 28, Stage.D, false, "ARCHER", "gludin", loc(-47000, 140000, -2900));
		spot("gludin_orc_barracks", "Orc Barracks", 24, 32, Stage.D, false, "FIGHTER", "gludin", loc(-90000, 110000, -3500));
		spot("dion_execution_grounds", "Execution Grounds", 26, 35, Stage.D, false, "NUKER", "dion", loc(46500, 148500, -3500));
		spot("dion_plains_dion", "Plains of Dion", 22, 30, Stage.D, false, "ARCHER", "dion", loc(8500, 155000, -3400));
		spot("gludio_wasteland", "Wasteland", 28, 36, Stage.D, false, "ARCHER", "gludio", loc(-16500, 209000, -3650));
		spot("gludio_ant_nest", "Ant Nest", 30, 39, Stage.D, true, "SPOILER", "gludio", loc(-9990, 176400, -4150));
		spot("dion_cruma_marsh", "Cruma Marshlands", 32, 39, Stage.D, false, "NUKER", "dion", loc(12500, 114000, -3700));
		spot("cata_heretics", "Catacomb of the Heretics", 30, 39, Stage.D, true, "FIGHTER", "dion", loc(42600, 143900, -5380));
		
		// ================= STAGE C (lv 40-51): 10 spots =================
		spot("dion_cruma_tower_1f", "Cruma Tower 1F", 40, 48, Stage.C, true, "NUKER", "dion", loc(17724, 114004, -11672));
		spot("giran_breka", "Breka's Stronghold", 35, 44, Stage.C, false, "FIGHTER", "giran", loc(82000, 130000, -3600));
		spot("giran_death_pass", "Death Pass", 40, 48, Stage.C, false, "ARCHER", "giran", loc(70000, 116000, -3600));
		spot("giran_dragon_valley_entry", "Dragon Valley Entrance", 44, 51, Stage.C, true, "FIGHTER", "giran", loc(73000, 118500, -3700));
		spot("oren_sea_of_spores", "Sea of Spores", 40, 48, Stage.C, false, "NUKER", "oren", loc(64000, 26000, -3750));
		spot("oren_ivory_crater", "Ivory Tower Crater", 42, 50, Stage.C, false, "NUKER", "oren", loc(85300, 16100, -4280));
		spot("heine_alligator_island", "Alligator Island", 40, 46, Stage.C, false, "ARCHER", "heine", loc(115000, 192000, -3500));
		spot("cata_branded", "Catacomb of the Branded", 40, 50, Stage.C, true, "SPOILER", "giran", loc(46500, 170300, -4980));
		spot("necro_worshipers", "Necropolis of Worshipers", 40, 50, Stage.C, true, "FIGHTER", "heine", loc(111000, 174000, -5440));
		spot("oren_timak_outpost", "Timak Outpost", 43, 51, Stage.C, false, "DAGGER", "oren", loc(67000, 71000, -3750));
		
		// ================= STAGE B (lv 52-60): 9 spots =================
		spot("oren_enchanted_valley_low", "Enchanted Valley (Lower)", 48, 56, Stage.B, false, "NUKER", "oren", loc(124000, 45000, -4000));
		spot("oren_enchanted_valley_high", "Enchanted Valley (Upper)", 52, 60, Stage.B, true, "NUKER", "oren", loc(114000, 38000, -3600));
		spot("aden_forsaken_plains", "Forsaken Plains", 52, 58, Stage.B, false, "ARCHER", "aden", loc(183000, 20000, -3100));
		spot("aden_cemetary", "The Cemetery", 52, 59, Stage.B, false, "FIGHTER", "aden", loc(172000, 20000, -3300));
		spot("heine_field_whispers", "Field of Whispers", 52, 58, Stage.B, false, "ARCHER", "heine", loc(82000, 211000, -3650));
		spot("giran_loa_entrance", "Lair of Antharas (Entrance)", 55, 60, Stage.B, true, "FIGHTER", "giran", loc(131300, 114400, -3720));
		spot("aden_ancient_battleground", "Ancient Battleground", 55, 60, Stage.B, false, "DAGGER", "aden", loc(125000, -15000, -3600));
		spot("cata_apostate", "Catacomb of the Apostate", 50, 60, Stage.B, true, "SPOILER", "oren", loc(77700, 78400, -5120));
		spot("necro_patriots", "Patriots' Necropolis", 50, 60, Stage.B, true, "FIGHTER", "gludio", loc(-21700, 77300, -5170));
		
		// ================= STAGE A (lv 61-75): 10 spots =================
		spot("aden_toi_low", "Tower of Insolence (1-5F)", 61, 69, Stage.A, true, "NUKER", "aden", loc(114500, 16500, -5100));
		spot("aden_toi_high", "Tower of Insolence (6-10F)", 68, 75, Stage.A, true, "ARCHER", "aden", loc(114500, 16500, 900));
		spot("aden_silent_valley", "Silent Valley", 61, 68, Stage.A, false, "NUKER", "aden", loc(170000, 55000, -4500));
		spot("aden_blazing_swamp", "Blazing Swamp", 65, 74, Stage.A, false, "NUKER", "aden", loc(156000, -15000, -3300));
		spot("rune_forest_dead", "Forest of the Dead", 62, 70, Stage.A, false, "NUKER", "rune", loc(52000, -54000, -3150));
		spot("rune_valley_saints", "Valley of Saints", 60, 69, Stage.A, false, "ARCHER", "rune", loc(73000, -72000, -3700));
		spot("goddard_wall_argos", "Wall of Argos", 68, 75, Stage.A, true, "ARCHER", "goddard", loc(165000, -48000, -3500));
		spot("goddard_hot_springs", "Hot Springs", 70, 75, Stage.A, false, "NUKER", "goddard", loc(149500, -112500, -2065));
		spot("cata_dark_omens", "Catacomb of Dark Omens", 65, 75, Stage.A, true, "SPOILER", "darkelven", loc(-19500, 13500, -4900));
		spot("necro_saints", "Saint's Necropolis", 65, 75, Stage.A, true, "FIGHTER", "heine", loc(83000, 209000, -5440));
		
		// ================= STAGE S (lv 76-80): 7 spots =================
		spot("goddard_varka", "Varka Silenos Outpost", 76, 80, Stage.S, true, "ARCHER", "goddard", loc(125500, -40900, -3700));
		spot("goddard_ketra", "Ketra Orc Outpost", 76, 80, Stage.S, true, "NUKER", "goddard", loc(146900, -67100, -3650));
		spot("goddard_imperial_tomb", "Imperial Tomb", 76, 80, Stage.S, true, "FIGHTER", "goddard", loc(186600, -75300, -2820));
		spot("goddard_fog", "Forge of the Gods", 76, 80, Stage.S, true, "NUKER", "goddard", loc(169000, -116000, -2430));
		spot("rune_mos", "Monastery of Silence", 76, 80, Stage.S, true, "FIGHTER", "rune", loc(111000, -76000, -2950));
		spot("rune_primeval_isle", "Primeval Isle", 76, 80, Stage.S, true, "ARCHER", "rune", loc(10468, -24569, -3645));
		spot("rune_pagan_temple", "Pagan Temple", 76, 80, Stage.S, true, "NUKER", "rune", loc(-16350, -43000, -10720));
	}
	
	private PhantomInterludeAtlas()
	{
	}
	
	private static Location loc(int x, int y, int z)
	{
		return new Location(x, y, z);
	}
	
	private static void hub(String id, String name, boolean starter, Location gk, Location wh, Location bs, Location plaza, Location gate)
	{
		TOWN_HUBS.put(id, new TownHub(id, name, starter, gk, wh, bs, plaza, gate));
	}
	
	private static void spot(String id, String name, int minLv, int maxLv, Stage stage, boolean party, String arch, String town, Location anchor)
	{
		SPOTS.add(new AtlasSpot(id, name, minLv, maxLv, stage, party, arch, town, anchor));
	}
	
	public static TownHub getTownHub(String townId)
	{
		if (townId == null)
		{
			return null;
		}
		return TOWN_HUBS.get(townId.trim().toLowerCase());
	}
	
	public static Collection<TownHub> getAllTownHubs()
	{
		return Collections.unmodifiableCollection(TOWN_HUBS.values());
	}
	
	public static List<AtlasSpot> getAllSpots()
	{
		return Collections.unmodifiableList(SPOTS);
	}
	
	public static List<AtlasSpot> getSpotsForStage(String stageName)
	{
		final Stage ceiling = Stage.parse(stageName);
		final List<AtlasSpot> out = new ArrayList<>();
		for (AtlasSpot s : SPOTS)
		{
			if ((s.stage().ordinal() <= ceiling.ordinal()) && (s.maxLevel() <= ceiling.maxLevel()))
			{
				out.add(s);
			}
		}
		return out;
	}
	
	/**
	 * Returns hunting spots appropriate for {@code level} strictly bounded by {@code stageName}.
	 * Guarantees e.g. {@code stageName = "D"} never leaks lv 40+ or C/B/A/S spots.
	 */
	public static List<AtlasSpot> getSpotsForLevelAndStage(int level, String stageName)
	{
		final Stage ceiling = Stage.parse(stageName);
		final int clampedLv = Math.max(1, Math.min(level, ceiling.maxLevel()));
		final List<AtlasSpot> out = new ArrayList<>();
		for (AtlasSpot s : SPOTS)
		{
			if ((s.stage().ordinal() > ceiling.ordinal()) || (s.maxLevel() > ceiling.maxLevel()))
			{
				continue;
			}
			if ((clampedLv >= (s.minLevel() - 3)) && (clampedLv <= (s.maxLevel() + 3)))
			{
				out.add(s);
			}
		}
		return out;
	}
	
	public static TownHub getNearestTown(int x, int y)
	{
		TownHub best = null;
		double bestDistSq = Double.MAX_VALUE;
		for (TownHub hub : TOWN_HUBS.values())
		{
			final double dx = (double) x - hub.plazaCenter().getX();
			final double dy = (double) y - hub.plazaCenter().getY();
			final double d2 = (dx * dx) + (dy * dy);
			if (d2 < bestDistSq)
			{
				bestDistSq = d2;
				best = hub;
			}
		}
		return best;
	}
	
	public static String stats()
	{
		return "atlas[hubs=" + TOWN_HUBS.size() + " spots=" + SPOTS.size() + "]";
	}
}
