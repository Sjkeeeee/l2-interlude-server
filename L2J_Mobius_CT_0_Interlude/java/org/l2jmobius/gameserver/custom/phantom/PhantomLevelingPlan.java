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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Dot leveling plan (config/phantom/kb/leveling): 558 leveling rows (31 third-class professions x 18 level bands)
 * and 102 popular spots, validated against the datapack by tools/qa/phantom/validate_leveling.py (validation.csv).
 * Only rows whose status is "matched" are used at runtime.
 * <ul>
 * <li>Spots: validated spots for the phantom's current class and level band are extra candidates next to the tuned spots;
 * the existing spot scoring (crowding, PK danger, UCB1 / episode bandit) chooses among all candidates.</li>
 * <li>Per-band data: skills (with their learn level), buffs, consumables and party templates, exposed through {@link combat.PhantomCombatMeta}.</li>
 * </ul>
 */
public final class PhantomLevelingPlan
{
	private static final Logger LOGGER = Logger.getLogger(PhantomLevelingPlan.class.getName());
	public static final String DEFAULT_DIR = "./config/phantom/kb/leveling";
	public static final String SPOT_PREFIX = "dotlv_";
	public static final String POPULAR_PREFIX = "dotsp_";
	
	/** A skill of the plan with the level at which the class learns it. */
	public record PlanSkill(int skillId, int learnLevel)
	{
	}
	
	/** One validated leveling row (class x band). */
	public record PlanRow(int row, int targetClassId, int classId, int fromLevel, int toLevel, String spot, Location anchor, List<Integer> mobIds,
		List<PlanSkill> skills, List<Integer> buffSkillIds, List<Integer> itemIds, String partyMode, List<String> partyTemplates, double crowd,
		String altSpot, Location altAnchor)
	{
		public boolean inBand(int level)
		{
			return (level >= fromLevel) && ((level < toLevel) || ((toLevel >= 80) && (level <= toLevel)));
		}
	}
	
	/** A validated popular spot. */
	public record PopularSpot(int row, int fromLevel, int toLevel, String spot, Location anchor, List<Integer> mobIds, double crowd)
	{
	}
	
	/** A spot candidate for the picker. */
	public record Candidate(String key, String name, Location anchor, int minLevel, int maxLevel, double crowd)
	{
	}
	
	private static final PhantomLevelingPlan INSTANCE = new PhantomLevelingPlan();
	
	private final List<PlanRow> _rows = new ArrayList<>();
	private final List<PopularSpot> _popular = new ArrayList<>();
	private final Map<String, Double> _crowdByKey = new HashMap<>();
	private int _levelingRows = 0;
	private int _spotRows = 0;
	private volatile boolean _loaded = false;
	
	private PhantomLevelingPlan()
	{
	}
	
	public static PhantomLevelingPlan getInstance()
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
	
	/** Loads the plan and validation.csv. Missing files leave the plan empty (nothing changes at runtime). */
	public synchronized void load(Path dir)
	{
		_rows.clear();
		_popular.clear();
		_crowdByKey.clear();
		_levelingRows = 0;
		_spotRows = 0;
		_loaded = true;
		if (!PhantomConfig.LEVELING_PLAN_ENABLED)
		{
			LOGGER.info("Phantom leveling plan: disabled (LevelingPlanEnabled = False).");
			return;
		}
		try
		{
			final Path vf = dir.resolve("validation.csv");
			if (!Files.exists(vf))
			{
				LOGGER.warning("Phantom leveling plan: missing " + vf + "; no leveling row is treated as validated.");
				return;
			}
			final List<List<String>> v = PhantomKnowledgeBase.parseCsv(Files.readString(vf, StandardCharsets.UTF_8));
			if (v.isEmpty())
			{
				return;
			}
			final Map<String, Integer> col = new HashMap<>();
			for (int i = 0; i < v.get(0).size(); i++)
			{
				col.put(v.get(0).get(i).trim(), i);
			}
			for (int i = 1; i < v.size(); i++)
			{
				final List<String> r = v.get(i);
				final String section = cell(r, col, "section");
				if ("leveling".equals(section))
				{
					_levelingRows++;
				}
				else if ("spots".equals(section))
				{
					_spotRows++;
				}
				if (!"matched".equals(cell(r, col, "status")))
				{
					continue;
				}
				try
				{
					final int row = Integer.parseInt(cell(r, col, "row"));
					final int from = Integer.parseInt(cell(r, col, "from_lv"));
					final int to = Integer.parseInt(cell(r, col, "to_lv"));
					final String xs = cell(r, col, "x");
					if (xs.isEmpty())
					{
						continue;
					}
					final Location anchor = new Location(Integer.parseInt(xs), Integer.parseInt(cell(r, col, "y")), Integer.parseInt(cell(r, col, "z")));
					final double crowd = parseDouble(cell(r, col, "crowd"), 0.5);
					if ("leveling".equals(section))
					{
						final String cid = cell(r, col, "class_id");
						if (cid.isEmpty())
						{
							continue;
						}
						final String tid = cell(r, col, "target_class_id");
						final List<PlanSkill> skills = new ArrayList<>();
						for (String s : cell(r, col, "skill_ids").split(";"))
						{
							if (s.isBlank())
							{
								continue;
							}
							final String[] p = s.split(":");
							skills.add(new PlanSkill(Integer.parseInt(p[0].trim()), (p.length > 1) ? Integer.parseInt(p[1].trim()) : 1));
						}
						Location alt = null;
						if (!cell(r, col, "alt_x").isEmpty())
						{
							alt = new Location(Integer.parseInt(cell(r, col, "alt_x")), Integer.parseInt(cell(r, col, "alt_y")), Integer.parseInt(cell(r, col, "alt_z")));
						}
						_rows.add(new PlanRow(row, tid.isEmpty() ? -1 : Integer.parseInt(tid), Integer.parseInt(cid), from, to, cell(r, col, "spot"), anchor,
							ints(cell(r, col, "mob_ids")), Collections.unmodifiableList(skills), ints(cell(r, col, "buff_skill_ids")), ints(cell(r, col, "item_ids")),
							cell(r, col, "party_mode"), strings(cell(r, col, "party_templates")), crowd, cell(r, col, "alt_spot"), alt));
					}
					else if ("spots".equals(section))
					{
						_popular.add(new PopularSpot(row, from, to, cell(r, col, "spot"), anchor, ints(cell(r, col, "mob_ids")), crowd));
					}
				}
				catch (NumberFormatException e)
				{
					// Skip a broken validation row.
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom leveling plan: couldn't load " + dir + ": " + e.getMessage());
		}
		LOGGER.info("Phantom leveling plan: " + _levelingRows + " leveling rows, " + _spotRows + " popular spots; validated for runtime: " + _rows.size() + " rows, " + _popular.size() + " spots.");
	}
	
	private static String cell(List<String> r, Map<String, Integer> col, String name)
	{
		final Integer i = col.get(name);
		return ((i == null) || (i >= r.size())) ? "" : r.get(i).trim();
	}
	
	private static double parseDouble(String s, double def)
	{
		try
		{
			return s.isEmpty() ? def : Double.parseDouble(s);
		}
		catch (NumberFormatException e)
		{
			return def;
		}
	}
	
	private static List<Integer> ints(String s)
	{
		final List<Integer> out = new ArrayList<>();
		for (String p : s.split(";"))
		{
			try
			{
				if (!p.isBlank())
				{
					out.add(Integer.parseInt(p.trim()));
				}
			}
			catch (NumberFormatException e)
			{
				// Skip.
			}
		}
		return Collections.unmodifiableList(out);
	}
	
	private static List<String> strings(String s)
	{
		final List<String> out = new ArrayList<>();
		for (String p : s.split(";"))
		{
			if (!p.isBlank())
			{
				out.add(p.trim());
			}
		}
		return Collections.unmodifiableList(out);
	}
	
	// ------------------------------------------------------------------
	// Accessors
	// ------------------------------------------------------------------
	
	public List<PlanRow> getValidatedRows()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_rows);
	}
	
	public List<PopularSpot> getValidatedPopularSpots()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_popular);
	}
	
	public int getLevelingRowCount()
	{
		ensureLoaded();
		return _levelingRows;
	}
	
	public int getPopularSpotCount()
	{
		ensureLoaded();
		return _spotRows;
	}
	
	/** @return validated leveling rows whose current class is {@code classId} and whose band contains {@code level}. */
	public List<PlanRow> rowsFor(int classId, int level)
	{
		ensureLoaded();
		final List<PlanRow> out = new ArrayList<>();
		if (!PhantomConfig.LEVELING_PLAN_ENABLED)
		{
			return out;
		}
		for (PlanRow r : _rows)
		{
			if ((r.classId() == classId) && r.inBand(level))
			{
				out.add(r);
			}
		}
		return out;
	}
	
	/** Plan skills the class has at {@code level} (learn level <= level), deduplicated. */
	public List<Integer> skillsFor(int classId, int level)
	{
		final List<Integer> out = new ArrayList<>();
		for (PlanRow r : rowsFor(classId, level))
		{
			for (PlanSkill s : r.skills())
			{
				if ((s.learnLevel() <= level) && !out.contains(s.skillId()))
				{
					out.add(s.skillId());
				}
			}
		}
		return out;
	}
	
	public List<Integer> buffsFor(int classId, int level)
	{
		final List<Integer> out = new ArrayList<>();
		for (PlanRow r : rowsFor(classId, level))
		{
			for (int s : r.buffSkillIds())
			{
				if (!out.contains(s))
				{
					out.add(s);
				}
			}
		}
		return out;
	}
	
	public List<Integer> consumablesFor(int classId, int level)
	{
		final List<Integer> out = new ArrayList<>();
		for (PlanRow r : rowsFor(classId, level))
		{
			for (int s : r.itemIds())
			{
				if (!out.contains(s))
				{
					out.add(s);
				}
			}
		}
		return out;
	}
	
	public List<String> partyTemplatesFor(int classId, int level)
	{
		final List<String> out = new ArrayList<>();
		for (PlanRow r : rowsFor(classId, level))
		{
			for (String s : r.partyTemplates())
			{
				if (!out.contains(s))
				{
					out.add(s);
				}
			}
		}
		return out;
	}
	
	/**
	 * Validated Dot spot candidates for a phantom of {@code pc} at {@code level}: class-specific leveling spots (main and
	 * validated alternative) plus popular spots whose level range fits. Closed/blocked anchors are skipped.
	 */
	public List<Candidate> candidatesFor(PlayerClass pc, int level)
	{
		final List<Candidate> out = new ArrayList<>();
		if ((pc == null) || !PhantomConfig.LEVELING_PLAN_ENABLED || !PhantomConfig.LEVELING_PLAN_SPOTS_ENABLED)
		{
			return out;
		}
		ensureLoaded();
		final Set<String> seen = new HashSet<>();
		for (PlanRow r : rowsFor(pc.getId(), level))
		{
			addCandidate(out, seen, SPOT_PREFIX + r.row(), r.spot(), r.anchor(), r.fromLevel(), r.toLevel(), r.crowd());
			if (r.altAnchor() != null)
			{
				addCandidate(out, seen, SPOT_PREFIX + r.row() + "_alt", r.altSpot(), r.altAnchor(), r.fromLevel(), r.toLevel(), r.crowd());
			}
		}
		for (PopularSpot s : _popular)
		{
			if ((level >= (s.fromLevel() - 1)) && (level <= (s.toLevel() + 1)))
			{
				addCandidate(out, seen, POPULAR_PREFIX + s.row(), s.spot(), s.anchor(), s.fromLevel(), s.toLevel(), s.crowd());
			}
		}
		return out;
	}
	
	private void addCandidate(List<Candidate> out, Set<String> seen, String key, String name, Location anchor, int min, int max, double crowd)
	{
		if ((anchor == null) || PhantomWorld.isBad(anchor.getX(), anchor.getY()) || !PhantomSpots.pointOpen(anchor))
		{
			return;
		}
		final String pos = (anchor.getX() / 500) + ":" + (anchor.getY() / 500);
		if (!seen.add(pos))
		{
			return;
		}
		_crowdByKey.put(key, crowd);
		out.add(new Candidate(key, name, anchor, min, max, crowd));
	}
	
	public static boolean isLevelingPlanSpot(String key)
	{
		return (key != null) && (key.startsWith(SPOT_PREFIX) || key.startsWith(POPULAR_PREFIX));
	}
	
	/**
	 * Score adjustment for a Dot leveling spot: spreads load using the sheet's crowd rating and the live number of players
	 * (phantoms and real players) near the anchor. 0 for other spots or when disabled.
	 */
	public double crowdAdjustment(String key, Location anchor)
	{
		if (!PhantomConfig.LEVELING_PLAN_ENABLED || !PhantomConfig.LEVELING_PLAN_SPOTS_ENABLED || !isLevelingPlanSpot(key) || (anchor == null))
		{
			return 0.0;
		}
		final double crowd = _crowdByKey.getOrDefault(key, 0.5);
		int near = 0;
		try
		{
			for (Player p : World.getPlayers())
			{
				if ((p != null) && (Math.abs(p.getZ() - anchor.getZ()) < 1500) && (p.calculateDistance2D(anchor) <= 2500))
				{
					near++;
				}
			}
		}
		catch (Exception e)
		{
			near = 0;
		}
		// Popular spots and busy spots lose score as players gather there; quiet spots are unaffected.
		return -Math.min(0.9, near * (0.06 + (0.10 * crowd)));
	}
	
	/** Converts candidates to PhantomSpots.Spot objects. */
	public List<PhantomSpots.Spot> candidateSpots(PlayerClass pc, int level)
	{
		final List<PhantomSpots.Spot> out = new ArrayList<>();
		for (Candidate c : candidatesFor(pc, level))
		{
			out.add(new PhantomSpots.Spot(c.key(), c.name(), c.anchor(), c.minLevel(), c.maxLevel()));
		}
		return out;
	}
}
