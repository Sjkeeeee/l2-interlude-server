/*
 * Phantom players for L2J Mobius CT_0 Interlude (Stage 2, Part 3: Interlude Combat Meta).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLevelingPlan;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Data-driven Lineage 2 Interlude (C6) Combat Meta registry loaded from {@code config/phantom/meta/*.json}.
 * <p>
 * Provides:
 * <ul>
 * <li>Datapack-verified buff sets per level band and party type (fighter, mage, Destroyer train).</li>
 * <li>Party composition templates ({@code WARRIOR_PARTY}, {@code MAGE_PARTY}, {@code DESTROYER_TRAIN},
 * {@code LEVELING_DUO}, {@code LEVELING_TRIO}) with role slots and acceptable substitutes.</li>
 * <li>2nd/3rd class skill rotations (opener, single-target, AoE, buff upkeep, mana management &amp; SE/EE Recharge).</li>
 * <li>Optimal hunting spots per grade and level band tagged with the party types they fit, integrated with
 * {@link PhantomTacticEvolution} bandit arms.</li>
 * </ul>
 * Strictly fair x1: only selects compositions, spots, and skill priorities; never grants stats, items, or buffs.
 */
public final class PhantomCombatMeta
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCombatMeta.class.getName());
	
	public record BuffSpec(int skillId, int skillLevel, int minCharLevel, String casterClass, int priority, String name)
	{
	}
	
	public record BuffBand(String band, int minLevel, int maxLevel, Map<String, List<BuffSpec>> partyTypes)
	{
	}
	
	public record PartySlot(String role, boolean required, int count, List<String> classes, List<String> substitutes)
	{
		public boolean matchesPrimary(String className)
		{
			return (className != null) && classes.contains(className.toUpperCase(Locale.ROOT));
		}
		
		public boolean matchesSubstitute(String className)
		{
			return (className != null) && substitutes.contains(className.toUpperCase(Locale.ROOT));
		}
	}
	
	public record PartyTemplate(String id, int minSize, int maxSize, int minLevel, List<PartySlot> slots)
	{
	}
	
	/** Candidate player/phantom descriptor for pure, deterministic party assembly. */
	public record PartyCandidate(int objectId, String name, PlayerClass playerClass, int level, boolean buffed)
	{
	}
	
	public record AssembledParty(String templateId, List<PartyCandidate> members, Map<String, List<PartyCandidate>> byRole, boolean complete, String missingRequiredRole)
	{
	}
	
	public record ClassRotation(String className, int classId, int checkLevel, List<Integer> opener, List<Integer> singleTarget, List<Integer> aoe, List<Integer> buffUpkeep, int manaConservePct, int rechargeRequestPct)
	{
	}
	
	public record SpotMeta(String spotId, String grade, int minLevel, int maxLevel, List<String> partyTypes)
	{
	}
	
	private final List<BuffBand> _buffBands = new ArrayList<>();
	private final Map<String, PartyTemplate> _templates = new LinkedHashMap<>();
	private final Map<String, ClassRotation> _rotationsByName = new LinkedHashMap<>();
	private final Map<Integer, ClassRotation> _rotationsById = new LinkedHashMap<>();
	private final List<SpotMeta> _spots = new ArrayList<>();
	private volatile boolean _loaded;
	
	private PhantomCombatMeta()
	{
	}
	
	public synchronized void load()
	{
		load(resolveMetaDir());
	}
	
	public synchronized void load(Path metaDir)
	{
		_buffBands.clear();
		_templates.clear();
		_rotationsByName.clear();
		_rotationsById.clear();
		_spots.clear();
		if ((metaDir == null) || !Files.isDirectory(metaDir))
		{
			LOGGER.warning("Phantoms: combat meta directory not found: " + metaDir);
			return;
		}
		try
		{
			parseBuffSets(metaDir.resolve("buff_sets.json"));
			parsePartyTemplates(metaDir.resolve("party_templates.json"));
			parseClassRotations(metaDir.resolve("class_rotations.json"));
			parseSpotsMeta(metaDir.resolve("spots_meta.json"));
			_loaded = true;
			LOGGER.info("Phantoms: loaded Interlude combat meta (buffBands=" + _buffBands.size() + ", templates=" + _templates.size() + ", rotations=" + _rotationsByName.size() + ", spots=" + _spots.size() + ").");
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: failed loading combat meta (" + e.getMessage() + ")");
		}
	}
	
	private void ensureLoaded()
	{
		if (!_loaded)
		{
			load();
		}
	}
	
	public static Path resolveMetaDir()
	{
		final Path[] candidates =
		{
			Path.of("config/phantom/meta"),
			Path.of("dist/game/config/phantom/meta"),
			Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/meta")
		};
		for (Path p : candidates)
		{
			if (Files.isDirectory(p))
			{
				return p;
			}
		}
		return candidates[0];
	}
	
	// =========================================================================
	// Queries: Buff Sets, Party Templates, Rotations, Spots & Mage Coordination
	// =========================================================================
	
	public List<BuffBand> getAllBuffBands()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_buffBands);
	}
	
	public List<BuffSpec> getBuffSet(int level, String partyType)
	{
		ensureLoaded();
		final String pt = (partyType == null || partyType.isBlank()) ? "WARRIOR_PARTY" : partyType.toUpperCase(Locale.ROOT);
		for (BuffBand b : _buffBands)
		{
			if ((level >= b.minLevel()) && (level <= b.maxLevel()))
			{
				final List<BuffSpec> list = b.partyTypes().get(pt);
				return list == null ? List.of() : Collections.unmodifiableList(list);
			}
		}
		return List.of();
	}
	
	public Map<String, PartyTemplate> getAllPartyTemplates()
	{
		ensureLoaded();
		return Collections.unmodifiableMap(_templates);
	}
	
	public PartyTemplate getPartyTemplate(String id)
	{
		ensureLoaded();
		return id == null ? null : _templates.get(id.toUpperCase(Locale.ROOT));
	}
	
	/**
	 * Assembles a party from a mixed pool of candidates according to a {@link PartyTemplate},
	 * matching primary classes first and acceptable substitutes second, respecting level gap.
	 */
	public AssembledParty assembleParty(String templateId, List<PartyCandidate> pool, int targetLevel, int maxLevelGap)
	{
		ensureLoaded();
		final PartyTemplate tpl = getPartyTemplate(templateId);
		if ((tpl == null) || (pool == null) || pool.isEmpty())
		{
			return new AssembledParty(templateId, List.of(), Map.of(), false, "TEMPLATE_OR_POOL_MISSING");
		}
		final int gap = Math.max(1, maxLevelGap);
		final List<PartyCandidate> eligible = new ArrayList<>();
		for (PartyCandidate c : pool)
		{
			if ((c != null) && (c.playerClass() != null) && (c.level() >= tpl.minLevel()) && (Math.abs(c.level() - targetLevel) <= gap))
			{
				eligible.add(c);
			}
		}
		// Prefer highest-level candidates closest to targetLevel.
		eligible.sort(Comparator.comparingInt((PartyCandidate c) -> Math.abs(c.level() - targetLevel)).thenComparingInt(c -> -c.level()));
		
		final Set<Integer> usedIds = new LinkedHashSet<>();
		final List<PartyCandidate> members = new ArrayList<>();
		final Map<String, List<PartyCandidate>> byRole = new LinkedHashMap<>();
		String missingRequired = "";
		
		for (PartySlot slot : tpl.slots())
		{
			final List<PartyCandidate> assigned = new ArrayList<>();
			// Pass 1: primary classes
			for (PartyCandidate c : eligible)
			{
				if ((assigned.size() >= slot.count()) || (members.size() >= tpl.maxSize()))
				{
					break;
				}
				if (!usedIds.contains(c.objectId()) && slot.matchesPrimary(c.playerClass().name()))
				{
					usedIds.add(c.objectId());
					assigned.add(c);
					members.add(c);
				}
			}
			// Pass 2: acceptable substitutes
			for (PartyCandidate c : eligible)
			{
				if ((assigned.size() >= slot.count()) || (members.size() >= tpl.maxSize()))
				{
					break;
				}
				if (!usedIds.contains(c.objectId()) && slot.matchesSubstitute(c.playerClass().name()))
				{
					usedIds.add(c.objectId());
					assigned.add(c);
					members.add(c);
				}
			}
			byRole.put(slot.role(), assigned);
			if (slot.required() && assigned.isEmpty() && missingRequired.isEmpty())
			{
				missingRequired = slot.role();
			}
		}
		final boolean complete = missingRequired.isEmpty() && (members.size() >= tpl.minSize());
		return new AssembledParty(tpl.id(), members, byRole, complete, complete ? "" : (missingRequired.isEmpty() ? "BELOW_MIN_SIZE" : missingRequired));
	}
	
	public Collection<ClassRotation> getAllRotations()
	{
		ensureLoaded();
		return Collections.unmodifiableCollection(_rotationsByName.values());
	}
	
	public ClassRotation getRotation(PlayerClass pc)
	{
		ensureLoaded();
		if (pc == null)
		{
			return null;
		}
		final ClassRotation byId = _rotationsById.get(pc.getId());
		if (byId != null)
		{
			return byId;
		}
		return _rotationsByName.get(normalizeClassName(pc.name()));
	}
	
	public ClassRotation getRotation(String className)
	{
		ensureLoaded();
		return className == null ? null : _rotationsByName.get(normalizeClassName(className));
	}
	
	/**
	 * Computes a bounded priority bonus for {@link PhantomCombatEngine} based on the class's Interlude meta
	 * rotation (opener, AoE vs single-target, buff upkeep, and mana conservation).
	 */
	public int selectRotationPriorityBonus(PlayerClass pc, int[] skillIds, int nearbyEnemyCount, double mpPercent, boolean isOpener)
	{
		if ((pc == null) || (skillIds == null) || (skillIds.length == 0))
		{
			return 0;
		}
		final ClassRotation rot = getRotation(pc);
		if (rot == null)
		{
			return 0;
		}
		final boolean useAoe = (nearbyEnemyCount >= 3) && !rot.aoe().isEmpty();
		final List<Integer> primary = isOpener && !rot.opener().isEmpty() ? rot.opener() : (useAoe ? rot.aoe() : rot.singleTarget());
		for (int sid : skillIds)
		{
			final int idx = primary.indexOf(sid);
			if (idx >= 0)
			{
				// Conserve mana below manaConservePct on secondary nukes
				if ((mpPercent < rot.manaConservePct()) && (idx > 0))
				{
					return -6;
				}
				return Math.max(4, 14 - (idx * 3));
			}
			if (rot.buffUpkeep().contains(sid))
			{
				return 6;
			}
		}
		return 0;
	}
	
	/** Mage party coordination: returns true when a nuker/healer should receive SE/EE Recharge (skill 1013). */
	public boolean needsManaRecharge(PlayerClass pc, double mpPercent)
	{
		final ClassRotation rot = getRotation(pc);
		if ((rot == null) || (rot.rechargeRequestPct() <= 0))
		{
			return false;
		}
		return mpPercent <= rot.rechargeRequestPct();
	}
	
	/** Mage party mana cycling: returns true when the party should pause pulls to regenerate MP. */
	public static boolean shouldMagePartyRegenCycle(double avgNukerMpPct, double rechargerMpPct)
	{
		return (avgNukerMpPct < 22.0) && (rechargerMpPct < 30.0);
	}
	
	/**
	 * Dot KB party/buff scenarios usable as data for the meta templates: validated rows whose skill ids all exist in the
	 * combat meta buff sets. Data only; party assembly is unchanged.
	 */
	public List<org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.PartyBuffScenario> getKnowledgeBasePartyBuffScenarios()
	{
		ensureLoaded();
		final java.util.Set<Integer> metaSkills = new java.util.HashSet<>();
		for (BuffBand band : _buffBands)
		{
			for (List<BuffSpec> specs : band.partyTypes().values())
			{
				for (BuffSpec b : specs)
				{
					metaSkills.add(b.skillId());
				}
			}
		}
		final List<org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.PartyBuffScenario> out = new ArrayList<>();
		for (org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.PartyBuffScenario sc : org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.getInstance().getPartyBuffScenarios())
		{
			if (!sc.skillIds().isEmpty() && metaSkills.containsAll(sc.skillIds()))
			{
				out.add(sc);
			}
		}
		return out;
	}
	
	// ------------------------------------------------------------------
	// Dot leveling plan: per-band data (validated rows only).
	// ------------------------------------------------------------------
	
	/** Plan skills the class has learned by {@code level} (never skills the class does not have at that level). */
	public List<Integer> getLevelingPlanSkills(PlayerClass pc, int level)
	{
		if ((pc == null) || !PhantomConfig.LEVELING_PLAN_ENABLED || !PhantomConfig.LEVELING_PLAN_COMBAT_META_ENABLED)
		{
			return List.of();
		}
		return PhantomLevelingPlan.getInstance().skillsFor(pc.getId(), level);
	}
	
	/** Buff skill ids recommended by the plan for the class and level band (data for buff selection). */
	public List<Integer> getLevelingPlanBuffs(PlayerClass pc, int level)
	{
		if ((pc == null) || !PhantomConfig.LEVELING_PLAN_ENABLED || !PhantomConfig.LEVELING_PLAN_COMBAT_META_ENABLED)
		{
			return List.of();
		}
		return PhantomLevelingPlan.getInstance().buffsFor(pc.getId(), level);
	}
	
	/** Consumable item ids recommended by the plan for the class and level band. */
	public List<Integer> getLevelingPlanConsumables(PlayerClass pc, int level)
	{
		if ((pc == null) || !PhantomConfig.LEVELING_PLAN_ENABLED || !PhantomConfig.LEVELING_PLAN_COMBAT_META_ENABLED)
		{
			return List.of();
		}
		return PhantomLevelingPlan.getInstance().consumablesFor(pc.getId(), level);
	}
	
	/** Existing party template ids mapped from the plan's party composition for the class and level band. */
	public List<String> getLevelingPlanPartyTemplates(PlayerClass pc, int level)
	{
		if ((pc == null) || !PhantomConfig.LEVELING_PLAN_ENABLED || !PhantomConfig.LEVELING_PLAN_COMBAT_META_ENABLED)
		{
			return List.of();
		}
		ensureLoaded();
		final List<String> out = new ArrayList<>();
		for (String id : PhantomLevelingPlan.getInstance().partyTemplatesFor(pc.getId(), level))
		{
			if (_templates.containsKey(id))
			{
				out.add(id);
			}
		}
		return out;
	}
	
	/** Small priority bonus when a combat rule uses a skill recommended by the plan for this class at this level. */
	public int levelingPlanPriorityBonus(PlayerClass pc, int level, int[] skillIds)
	{
		if ((skillIds == null) || (skillIds.length == 0))
		{
			return 0;
		}
		final List<Integer> plan = getLevelingPlanSkills(pc, level);
		if (plan.isEmpty())
		{
			return 0;
		}
		for (int sid : skillIds)
		{
			if (plan.contains(sid))
			{
				return 3;
			}
		}
		return 0;
	}
	
	/** Qualitative Olympiad hint for this opponent; does not register phantoms for the Olympiad or change combat rules. */
	public org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.Matchup getOlympiadMatchup(PlayerClass own, PlayerClass opponent)
	{
		final org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb kb = org.l2jmobius.gameserver.custom.phantom.PhantomEndgameKb.getInstance();
		kb.ensureLoaded();
		return kb.matchup(own, opponent);
	}

	public List<SpotMeta> getAllSpotsMeta()
	{
		ensureLoaded();
		return Collections.unmodifiableList(_spots);
	}
	
	public List<SpotMeta> getSpotsForPartyType(String partyType, int level, String gradeFilter)
	{
		ensureLoaded();
		final String pt = (partyType == null || partyType.isBlank()) ? "WARRIOR_PARTY" : partyType.toUpperCase(Locale.ROOT);
		final List<SpotMeta> out = new ArrayList<>();
		for (SpotMeta s : _spots)
		{
			if (!s.partyTypes().contains(pt))
			{
				continue;
			}
			if ((level > 0) && ((level < (s.minLevel() - 3)) || (level > (s.maxLevel() + 3))))
			{
				continue;
			}
			if ((gradeFilter != null) && !gradeFilter.isBlank() && !gradeFilter.equalsIgnoreCase(s.grade()))
			{
				continue;
			}
			out.add(s);
		}
		return out;
	}
	
	/**
	 * Selects the optimal hunting spot for a party type and level, bounded by server stage and
	 * tuned by {@link PhantomTacticEvolution}'s {@code SPOT_CHOICE} bandit arm.
	 */
	public PhantomInterludeAtlas.AtlasSpot selectOptimalSpotForParty(int leaderId, String partyType, int avgLevel, String stageName, long nowMs)
	{
		ensureLoaded();
		final List<SpotMeta> matching = getSpotsForPartyType(partyType, avgLevel, null);
		if (matching.isEmpty())
		{
			return null;
		}
		final List<PhantomInterludeAtlas.AtlasSpot> stageSpots = PhantomInterludeAtlas.getSpotsForStage(stageName);
		final Map<String, PhantomInterludeAtlas.AtlasSpot> atlasById = new LinkedHashMap<>();
		for (PhantomInterludeAtlas.AtlasSpot a : stageSpots)
		{
			atlasById.put(a.id(), a);
		}
		final List<String> candidateIds = new ArrayList<>();
		for (SpotMeta m : matching)
		{
			if (atlasById.containsKey(m.spotId()))
			{
				candidateIds.add(m.spotId());
			}
		}
		if (candidateIds.isEmpty())
		{
			return null;
		}
		final String chosenId;
		if (PhantomConfig.EPISODE_LEARNING_ENABLED && (candidateIds.size() > 1))
		{
			final int band = PhantomLearningEngine.levelBracket(avgLevel);
			chosenId = PhantomTacticEvolution.getInstance().selectOption(leaderId, partyType.toUpperCase(Locale.ROOT), band, "PARTY", PhantomTacticEvolution.DecisionDimension.SPOT_CHOICE, candidateIds, null, nowMs);
		}
		else
		{
			chosenId = candidateIds.get(0);
		}
		return atlasById.get(chosenId);
	}
	
	// =========================================================================
	// Lightweight Zero-Dependency JSON Parsers for config/phantom/meta/*.json
	// =========================================================================
	
	private void parseBuffSets(Path file) throws Exception
	{
		if (!Files.exists(file))
		{
			return;
		}
		final String json = Files.readString(file, StandardCharsets.UTF_8);
		final Pattern bandPat = Pattern.compile("\"band\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"minLevel\"\\s*:\\s*(\\d+)\\s*,\\s*\"maxLevel\"\\s*:\\s*(\\d+)\\s*,\\s*\"partyTypes\"\\s*:\\s*\\{");
		final Matcher bm = bandPat.matcher(json);
		while (bm.find())
		{
			final String bandName = bm.group(1);
			final int minL = Integer.parseInt(bm.group(2));
			final int maxL = Integer.parseInt(bm.group(3));
			final String block = extractBalancedBlock(json, bm.end() - 1, '{', '}');
			final Map<String, List<BuffSpec>> ptMap = new LinkedHashMap<>();
			final Pattern ptPat = Pattern.compile("\"(WARRIOR_PARTY|MAGE_PARTY|DESTROYER_TRAIN)\"\\s*:\\s*\\[");
			final Matcher ptm = ptPat.matcher(block);
			while (ptm.find())
			{
				final String ptName = ptm.group(1);
				final String arr = extractBalancedBlock(block, ptm.end() - 1, '[', ']');
				final List<BuffSpec> specs = new ArrayList<>();
				final Pattern itemPat = Pattern.compile("\"skillId\"\\s*:\\s*(\\d+).*?\"skillLevel\"\\s*:\\s*(\\d+).*?\"minCharLevel\"\\s*:\\s*(\\d+).*?\"casterClass\"\\s*:\\s*\"([^\"]+)\".*?\"priority\"\\s*:\\s*(\\d+).*?\"name\"\\s*:\\s*\"([^\"]+)\"", Pattern.DOTALL);
				final Matcher im = itemPat.matcher(arr);
				while (im.find())
				{
					specs.add(new BuffSpec(Integer.parseInt(im.group(1)), Integer.parseInt(im.group(2)), Integer.parseInt(im.group(3)), im.group(4), Integer.parseInt(im.group(5)), im.group(6)));
				}
				ptMap.put(ptName, specs);
			}
			_buffBands.add(new BuffBand(bandName, minL, maxL, ptMap));
		}
	}
	
	private void parsePartyTemplates(Path file) throws Exception
	{
		if (!Files.exists(file))
		{
			return;
		}
		final String json = Files.readString(file, StandardCharsets.UTF_8);
		final Pattern tplPat = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"minSize\"\\s*:\\s*(\\d+)\\s*,\\s*\"maxSize\"\\s*:\\s*(\\d+)\\s*,\\s*\"minLevel\"\\s*:\\s*(\\d+)\\s*,\\s*\"slots\"\\s*:\\s*\\[");
		final Matcher tm = tplPat.matcher(json);
		while (tm.find())
		{
			final String id = tm.group(1).toUpperCase(Locale.ROOT);
			final int minS = Integer.parseInt(tm.group(2));
			final int maxS = Integer.parseInt(tm.group(3));
			final int minL = Integer.parseInt(tm.group(4));
			final String arr = extractBalancedBlock(json, tm.end() - 1, '[', ']');
			final List<PartySlot> slots = new ArrayList<>();
			final Pattern slotPat = Pattern.compile("\"role\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"required\"\\s*:\\s*(true|false)\\s*,\\s*\"count\"\\s*:\\s*(\\d+)\\s*,\\s*\"classes\"\\s*:\\s*(\\[[^\\]]*\\])\\s*,\\s*\"substitutes\"\\s*:\\s*(\\[[^\\]]*\\])", Pattern.DOTALL);
			final Matcher sm = slotPat.matcher(arr);
			while (sm.find())
			{
				slots.add(new PartySlot(sm.group(1), Boolean.parseBoolean(sm.group(2)), Integer.parseInt(sm.group(3)), parseStringArray(sm.group(4)), parseStringArray(sm.group(5))));
			}
			_templates.put(id, new PartyTemplate(id, minS, maxS, minL, slots));
		}
	}
	
	private void parseClassRotations(Path file) throws Exception
	{
		if (!Files.exists(file))
		{
			return;
		}
		final String json = Files.readString(file, StandardCharsets.UTF_8);
		final Pattern rotPat = Pattern.compile("\"className\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"classId\"\\s*:\\s*(\\d+)\\s*,\\s*\"checkLevel\"\\s*:\\s*(\\d+)\\s*,\\s*\"opener\"\\s*:\\s*(\\[[^\\]]*\\])\\s*,\\s*\"singleTarget\"\\s*:\\s*(\\[[^\\]]*\\])\\s*,\\s*\"aoe\"\\s*:\\s*(\\[[^\\]]*\\])\\s*,\\s*\"buffUpkeep\"\\s*:\\s*(\\[[^\\]]*\\])\\s*,\\s*\"manaConservePct\"\\s*:\\s*(\\d+)\\s*,\\s*\"rechargeRequestPct\"\\s*:\\s*(\\d+)", Pattern.DOTALL);
		final Matcher rm = rotPat.matcher(json);
		while (rm.find())
		{
			final ClassRotation rot = new ClassRotation(
				rm.group(1),
				Integer.parseInt(rm.group(2)),
				Integer.parseInt(rm.group(3)),
				parseIntArray(rm.group(4)),
				parseIntArray(rm.group(5)),
				parseIntArray(rm.group(6)),
				parseIntArray(rm.group(7)),
				Integer.parseInt(rm.group(8)),
				Integer.parseInt(rm.group(9)));
			_rotationsByName.put(normalizeClassName(rot.className()), rot);
			_rotationsById.put(rot.classId(), rot);
		}
	}
	
	private void parseSpotsMeta(Path file) throws Exception
	{
		if (!Files.exists(file))
		{
			return;
		}
		final String json = Files.readString(file, StandardCharsets.UTF_8);
		final Pattern spotPat = Pattern.compile("\"spotId\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"grade\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"minLevel\"\\s*:\\s*(\\d+)\\s*,\\s*\"maxLevel\"\\s*:\\s*(\\d+)\\s*,\\s*\"partyTypes\"\\s*:\\s*(\\[[^\\]]*\\])", Pattern.DOTALL);
		final Matcher sm = spotPat.matcher(json);
		while (sm.find())
		{
			_spots.add(new SpotMeta(sm.group(1), sm.group(2), Integer.parseInt(sm.group(3)), Integer.parseInt(sm.group(4)), parseStringArray(sm.group(5))));
		}
	}
	
	private static String extractBalancedBlock(String src, int openIdx, char openCh, char closeCh)
	{
		int depth = 0;
		for (int i = openIdx; i < src.length(); i++)
		{
			final char c = src.charAt(i);
			if (c == openCh)
			{
				depth++;
			}
			else if (c == closeCh)
			{
				depth--;
				if (depth == 0)
				{
					return src.substring(openIdx, i + 1);
				}
			}
		}
		return src.substring(openIdx);
	}
	
	private static List<String> parseStringArray(String arr)
	{
		final List<String> out = new ArrayList<>();
		final Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(arr);
		while (m.find())
		{
			out.add(m.group(1).toUpperCase(Locale.ROOT));
		}
		return out;
	}
	
	private static List<Integer> parseIntArray(String arr)
	{
		final List<Integer> out = new ArrayList<>();
		final Matcher m = Pattern.compile("\\d+").matcher(arr);
		while (m.find())
		{
			out.add(Integer.parseInt(m.group()));
		}
		return out;
	}
	
	private static String normalizeClassName(String raw)
	{
		return raw == null ? "" : raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
	}
	
	public static PhantomCombatMeta getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomCombatMeta INSTANCE = new PhantomCombatMeta();
	}
}
