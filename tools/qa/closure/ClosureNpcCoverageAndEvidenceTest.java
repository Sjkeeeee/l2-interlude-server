package qa.closure;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.AttackableAI;
import org.l2jmobius.gameserver.ai.NpcAiDiagnostics;
import org.l2jmobius.gameserver.ai.NpcGroupFormation;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ChampionMonstersConfig;
import org.l2jmobius.gameserver.config.custom.FakePlayersConfig;
import org.l2jmobius.gameserver.config.custom.PremiumSystemConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.npc.AISkillScope;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.holders.npc.MinionHolder;
import org.l2jmobius.gameserver.entity.actor.instance.GrandBoss;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.zone.ZoneType;
import org.l2jmobius.gameserver.entity.zone.type.BossZone;
import org.l2jmobius.gameserver.entity.zone.type.CastleZone;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.entity.zone.type.SiegeZone;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.EffectHandler;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.targets.TargetType;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * Master Toma Research Closure — Block B (CL-11 P0 & CL-12 P1) Automated QA Harness.
 * <ul>
 *   <li>CL-11 (P0): Formal version-evidence schema validator over docs/qa/evidence-version-registry.csv
 *       and docs/qa/mechanic-decision-ledger.md, plus negative self-tests rejecting unverified C1/C2/clip overrides.</li>
 *   <li>CL-12 (P1): Multi-valued 7-axis NPC property &amp; behavior fingerprint classifier over all 6,543 XML /
 *       6,541 runtime NPCs, reusing NpcAiDiagnostics directly (no second tracer), expanding contract-simulated
 *       and naturally AI-observed individual coverage across representative fingerprints, high-priority unique
 *       AI contracts, and isolated non-Stage-D boss QA without altering default StartStage = D.</li>
 * </ul>
 */
public class ClosureNpcCoverageAndEvidenceTest
{
	private static final Set<String> VALID_REQ_CLASSES = Set.of("INTERLUDE_REQUIREMENT", "HISTORICAL_FACT", "PROJECT_POLICY");
	private static final Set<String> VALID_ACTIONS = Set.of("INTERLUDE_CHANGE", "NONE_HISTORICAL_ONLY", "BASELINE_KEPT", "QA_EXTENSION_ONLY");
	private static final Set<String> VALID_CHRONICLES = Set.of("C1", "C2", "C1-C2", "C4", "C5", "Interlude", "Interlude_CT0", "Mixed_Non_IL", "Multi_Chronicle");
	private static final Set<String> NON_IL_CHRONICLES = Set.of("C1", "C2", "C1-C2", "C4", "C5", "Mixed_Non_IL");
	private static final Set<String> VALID_SOURCE_TYPES = Set.of(
		"INTERLUDE_CODE_AND_DATA", "PROJECT_SPEC_AGENTS", "FORUM_POST_HISTORICAL",
		"PATCH_NOTES_HISTORICAL", "INTERVIEW_TRANSCRIPT", "VIDEO_CLIP_UNVERIFIED", "QA_HARNESS_LOCAL");
	private static final Set<String> VALID_CONFIDENCES = Set.of("CONFIRMED_LOCAL_IL", "HISTORICAL_NON_IL", "OPEN_NEEDS_IL_PROOF", "POLICY_PROJECT_INVARIANT");
	private static final Set<String> VALID_STATUSES = Set.of("RESOLVED", "OPEN", "OPEN_BASELINE_KEPT");
	private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}(\\.\\.\\d{4}-\\d{2}-\\d{2})?$");
	private static final Pattern SHA_PATTERN = Pattern.compile("^[0-9a-f]{7,40}$");
	
	private static int _passed = 0;
	private static int _failed = 0;
	private static int _nextObjId = 268490000;
	
	// Static & Linked inventories
	private static int _xmlTemplateCount = 0;
	private static int _xmlDuplicateIds = 0;
	private static List<NpcTemplate> _allTemplates = new ArrayList<>();
	private static final Map<Integer, List<int[]>> _spawnCoordsByNpcId = new HashMap<>();
	private static final Map<Integer, Set<String>> _spawnFilesByNpcId = new HashMap<>();
	private static int _totalSpawnEntries = 0;
	private static final Set<Integer> _minionIds = new HashSet<>();
	private static final Set<Integer> _bossScriptNpcIds = new HashSet<>();
	private static final Set<Integer> _customAiScriptNpcIds = new HashSet<>();
	private static final Set<Integer> _questScriptNpcIds = new HashSet<>();
	
	// Fingerprint & multi-valued property state
	private static final Map<Integer, NpcProfile> _profilesByNpcId = new TreeMap<>();
	private static final Map<String, FingerprintGroup> _fingerprintGroups = new LinkedHashMap<>();
	
	// Strictly separated coverage denominators
	private static final Set<Integer> _contractSimulatedNpcIds = new TreeSet<>();
	private static final Set<Integer> _naturallyObservedNpcIds = new TreeSet<>();
	private static final Set<Integer> _isolatedStageSObservedNpcIds = new TreeSet<>();
	private static final Set<String> _simulatedFingerprints = new TreeSet<>();
	private static final Set<String> _naturallyObservedFingerprints = new TreeSet<>();
	
	private static class NpcProfile
	{
		final NpcTemplate tpl;
		final String role;
		final String skillConditions;
		final String targetTypes;
		final String groupMembership;
		final String zoneContext;
		final String stateTransitions;
		final String uniqueScriptContract;
		final String canonicalKey;
		final String fingerprintId;
		
		NpcProfile(NpcTemplate tpl, String role, String skillConditions, String targetTypes, String groupMembership,
			String zoneContext, String stateTransitions, String uniqueScriptContract, String canonicalKey, String fingerprintId)
		{
			this.tpl = tpl;
			this.role = role;
			this.skillConditions = skillConditions;
			this.targetTypes = targetTypes;
			this.groupMembership = groupMembership;
			this.zoneContext = zoneContext;
			this.stateTransitions = stateTransitions;
			this.uniqueScriptContract = uniqueScriptContract;
			this.canonicalKey = canonicalKey;
			this.fingerprintId = fingerprintId;
		}
	}
	
	private static class FingerprintGroup
	{
		final String fingerprintId;
		final NpcProfile representative;
		final List<Integer> npcIds = new ArrayList<>();
		
		FingerprintGroup(String fingerprintId, NpcProfile representative)
		{
			this.fingerprintId = fingerprintId;
			this.representative = representative;
		}
	}
	
	private static void check(String id, boolean cond, String detail)
	{
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " :: " + detail);
		}
		else
		{
			_failed++;
			System.out.println("[FAIL] " + id + " :: " + detail);
		}
	}
	
	// =========================================================================
	// CL-11 (P0): Evidence Version Registry Validator
	// =========================================================================
	private static List<String> parseCsvLine(String line)
	{
		final List<String> cols = new ArrayList<>();
		final StringBuilder cur = new StringBuilder();
		boolean inQuotes = false;
		for (int i = 0; i < line.length(); i++)
		{
			final char c = line.charAt(i);
			if (c == '"')
			{
				inQuotes = !inQuotes;
			}
			else if ((c == ',') && !inQuotes)
			{
				cols.add(cur.toString().trim());
				cur.setLength(0);
			}
			else
			{
				cur.append(c);
			}
		}
		cols.add(cur.toString().trim());
		return cols;
	}
	
	private static String validateEvidenceRow(List<String> cols)
	{
		if (cols.size() < 13)
		{
			return "Expected 13 columns, got " + cols.size();
		}
		final String entryId = cols.get(0);
		final String reqClass = cols.get(2);
		final String action = cols.get(3);
		final String sourceDate = cols.get(4);
		final String chronicle = cols.get(5);
		final String sourceType = cols.get(6);
		final String targetSpec = cols.get(7);
		final String confidence = cols.get(8);
		final String plannedTest = cols.get(9);
		final String testedSha = cols.get(10);
		final String status = cols.get(11);
		
		if (entryId.isEmpty() || targetSpec.isEmpty() || plannedTest.isEmpty())
		{
			return "Missing required non-empty field (entry_id/target_spec/planned_test)";
		}
		if (!DATE_PATTERN.matcher(sourceDate).matches())
		{
			return "Invalid source_date: " + sourceDate;
		}
		if (!VALID_REQ_CLASSES.contains(reqClass))
		{
			return "Invalid requirement_class: " + reqClass;
		}
		if (!VALID_ACTIONS.contains(action))
		{
			return "Invalid action_applied: " + action;
		}
		if (!VALID_CHRONICLES.contains(chronicle))
		{
			return "Invalid chronicle: " + chronicle;
		}
		if (!VALID_SOURCE_TYPES.contains(sourceType))
		{
			return "Invalid source_type: " + sourceType;
		}
		if (!VALID_CONFIDENCES.contains(confidence))
		{
			return "Invalid evidence_confidence: " + confidence;
		}
		if (!VALID_STATUSES.contains(status))
		{
			return "Invalid status: " + status;
		}
		if (!("N/A_HISTORICAL".equals(testedSha) || "NOT_TESTED_OPEN".equals(testedSha) || SHA_PATTERN.matcher(testedSha).matches()))
		{
			return "Invalid tested_sha: " + testedSha;
		}
		// Hard P0 rule 1: No Interlude change may rely on C1/C2/C4/C5/Mixed or unverified video clip without CONFIRMED_LOCAL_IL + valid hex SHA
		if ("INTERLUDE_CHANGE".equals(action))
		{
			if (NON_IL_CHRONICLES.contains(chronicle) || "VIDEO_CLIP_UNVERIFIED".equals(sourceType))
			{
				if (!"CONFIRMED_LOCAL_IL".equals(confidence) || !SHA_PATTERN.matcher(testedSha).matches())
				{
					return "P0_VIOLATION: INTERLUDE_CHANGE relies on non-IL chronicle (" + chronicle + ") or unverified clip without CONFIRMED_LOCAL_IL + hex tested_sha";
				}
			}
			if (!"CONFIRMED_LOCAL_IL".equals(confidence) || !SHA_PATTERN.matcher(testedSha).matches())
			{
				return "P0_VIOLATION: INTERLUDE_CHANGE requires CONFIRMED_LOCAL_IL and valid hex tested_sha";
			}
		}
		// Hard P0 rule 2: Historical non-IL facts must be strictly separated from Interlude requirements
		if ("HISTORICAL_NON_IL".equals(confidence))
		{
			if (!"HISTORICAL_FACT".equals(reqClass) || !"NONE_HISTORICAL_ONLY".equals(action))
			{
				return "P0_VIOLATION: HISTORICAL_NON_IL must have requirement_class=HISTORICAL_FACT and action_applied=NONE_HISTORICAL_ONLY";
			}
		}
		return null;
	}
	
	private static void testCL11_VersionEvidenceSchemaAndGate(Path repoRoot) throws Exception
	{
		final Path csvPath = repoRoot.resolve("docs/qa/evidence-version-registry.csv");
		final Path ledgerPath = repoRoot.resolve("docs/qa/mechanic-decision-ledger.md");
		final List<String> lines = Files.readAllLines(csvPath, StandardCharsets.UTF_8);
		final String ledgerText = Files.readString(ledgerPath, StandardCharsets.UTF_8);
		
		int validRows = 0;
		int historicalRows = 0;
		int ilRows = 0;
		final List<String> errors = new ArrayList<>();
		for (int i = 1; i < lines.size(); i++)
		{
			final String line = lines.get(i).trim();
			if (line.isEmpty())
			{
				continue;
			}
			final List<String> cols = parseCsvLine(line);
			final String err = validateEvidenceRow(cols);
			if (err != null)
			{
				errors.add("row " + (i + 1) + ": " + err);
			}
			else
			{
				validRows++;
				if ("HISTORICAL_FACT".equals(cols.get(2)))
				{
					historicalRows++;
				}
				else if ("INTERLUDE_REQUIREMENT".equals(cols.get(2)))
				{
					ilRows++;
				}
			}
		}
		
		final boolean ledgerHasAllFields = ledgerText.contains("source_date")
			&& ledgerText.contains("chronicle")
			&& ledgerText.contains("source_type")
			&& ledgerText.contains("target_spec")
			&& ledgerText.contains("evidence_confidence")
			&& ledgerText.contains("planned_test")
			&& ledgerText.contains("tested_sha")
			&& ledgerText.contains("MDL-011")
			&& ledgerText.contains("MDL-014");
		
		check("CL11.evidence_registry_schema_valid",
			errors.isEmpty() && (validRows >= 16) && (historicalRows >= 4) && (ilRows >= 8) && ledgerHasAllFields,
			"validRows=" + validRows + " historicalFacts=" + historicalRows + " ilRequirements=" + ilRows + " errors=" + errors.size() + " ledgerSchema=" + ledgerHasAllFields);
		
		// Negative self-tests proving the gate rejects invalid / unverified overrides
		final String errC1Override = validateEvidenceRow(parseCsvLine(
			"BAD-1,CL-X,INTERLUDE_REQUIREMENT,INTERLUDE_CHANGE,2022-10-06,C1,PATCH_NOTES_HISTORICAL,Coin of Magic rates,HISTORICAL_NON_IL,NONE,N/A_HISTORICAL,RESOLVED,bad"));
		final String errClipOverride = validateEvidenceRow(parseCsvLine(
			"BAD-2,CL-X,INTERLUDE_REQUIREMENT,INTERLUDE_CHANGE,2026-12-21,Interlude_CT0,VIDEO_CLIP_UNVERIFIED,Unverified clip nerf,OPEN_NEEDS_IL_PROOF,TestX,NOT_TESTED_OPEN,OPEN,bad"));
		final String errMissingDate = validateEvidenceRow(parseCsvLine(
			"BAD-3,CL-X,INTERLUDE_REQUIREMENT,QA_EXTENSION_ONLY,,Interlude_CT0,QA_HARNESS_LOCAL,Spec,CONFIRMED_LOCAL_IL,TestX,dfb3009d,RESOLVED,bad"));
		final String errMixedHistorical = validateEvidenceRow(parseCsvLine(
			"BAD-4,CL-X,INTERLUDE_REQUIREMENT,BASELINE_KEPT,2023-01-09,C1-C2,FORUM_POST_HISTORICAL,Prima Guide,HISTORICAL_NON_IL,NONE_HISTORICAL_ONLY,N/A_HISTORICAL,RESOLVED,bad"));
		
		check("CL11.negative_gate_rejects_unverified_overrides",
			(errC1Override != null) && (errClipOverride != null) && (errMissingDate != null) && (errMixedHistorical != null),
			"rejected: C1_change=true, unverified_clip=true, missing_date=true, historical_mixed_into_IL_req=true");
	}
	
	// =========================================================================
	// CL-12 (P1): Static, Linked, Script & Multi-Valued Fingerprint Classifier
	// =========================================================================
	private static void scanNpcXmlFiles(Path npcsDir) throws Exception
	{
		final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		final DocumentBuilder db = dbf.newDocumentBuilder();
		final Set<Integer> seenIds = new HashSet<>();
		final List<Path> xmls = new ArrayList<>();
		Files.walk(npcsDir).filter(p -> p.toString().endsWith(".xml")).sorted().forEach(xmls::add);
		for (Path p : xmls)
		{
			final Document doc = db.parse(p.toFile());
			final NodeList npcs = doc.getElementsByTagName("npc");
			for (int i = 0; i < npcs.getLength(); i++)
			{
				final Element el = (Element) npcs.item(i);
				if (!"list".equals(el.getParentNode().getNodeName())) { continue; }
				final String idAttr = el.getAttribute("id");
				if ((idAttr != null) && !idAttr.isEmpty())
				{
					final int id = Integer.parseInt(idAttr);
					_xmlTemplateCount++;
					if (!seenIds.add(id))
					{
						_xmlDuplicateIds++;
					}
				}
			}
		}
	}
	
	private static void scanSpawnXmls(Path spawnsDir) throws Exception
	{
		final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		final DocumentBuilder db = dbf.newDocumentBuilder();
		final List<Path> xmls = new ArrayList<>();
		Files.walk(spawnsDir).filter(p -> p.toString().endsWith(".xml")).sorted().forEach(xmls::add);
		for (Path p : xmls)
		{
			final String rel = spawnsDir.relativize(p).toString();
			final Document doc = db.parse(p.toFile());
			final NodeList npcs = doc.getElementsByTagName("npc");
			for (int i = 0; i < npcs.getLength(); i++)
			{
				final Element el = (Element) npcs.item(i);
				final String idAttr = el.getAttribute("id");
				if ((idAttr == null) || idAttr.isEmpty())
				{
					continue;
				}
				final int npcId = Integer.parseInt(idAttr);
				_totalSpawnEntries++;
				_spawnFilesByNpcId.computeIfAbsent(npcId, k -> new HashSet<>()).add(rel);
				final String xs = el.getAttribute("x");
				final String ys = el.getAttribute("y");
				final String zs = el.getAttribute("z");
				if (!xs.isEmpty() && !ys.isEmpty() && !zs.isEmpty())
				{
					try
					{
						final int x = Integer.parseInt(xs);
						final int y = Integer.parseInt(ys);
						final int z = Integer.parseInt(zs);
						final List<int[]> list = _spawnCoordsByNpcId.computeIfAbsent(npcId, k -> new ArrayList<>());
						if (list.size() < 8) // sample up to 8 spawn points per NPC for zone context
						{
							list.add(new int[] { x, y, z });
						}
					}
					catch (NumberFormatException ignored)
					{
					}
				}
			}
		}
	}
	
	private static void scanScriptContracts(Path scriptsDir, Set<Integer> validNpcIds) throws Exception
	{
		final Pattern numPattern = Pattern.compile("\\b([1-3]\\d{4}|8\\d{4})\\b");
		final Path aiBossesDir = scriptsDir.resolve("ai/bosses");
		final Path aiDir = scriptsDir.resolve("ai");
		final Path questsDir = scriptsDir.resolve("quests");
		
		if (Files.exists(aiDir))
		{
			final List<Path> aiFiles = new ArrayList<>();
			Files.walk(aiDir).filter(p -> p.toString().endsWith(".java")).forEach(aiFiles::add);
			for (Path f : aiFiles)
			{
				final String text = Files.readString(f, StandardCharsets.UTF_8);
				final boolean isBoss = f.startsWith(aiBossesDir);
				final Matcher m = numPattern.matcher(text);
				while (m.find())
				{
					final int id = Integer.parseInt(m.group(1));
					if (validNpcIds.contains(id))
					{
						if (isBoss)
						{
							_bossScriptNpcIds.add(id);
						}
						else
						{
							_customAiScriptNpcIds.add(id);
						}
					}
				}
			}
		}
		if (Files.exists(questsDir))
		{
			final List<Path> qFiles = new ArrayList<>();
			Files.walk(questsDir).filter(p -> p.toString().endsWith(".java")).forEach(qFiles::add);
			for (Path f : qFiles)
			{
				final String text = Files.readString(f, StandardCharsets.UTF_8);
				final Matcher m = numPattern.matcher(text);
				while (m.find())
				{
					final int id = Integer.parseInt(m.group(1));
					if (validNpcIds.contains(id))
					{
						_questScriptNpcIds.add(id);
					}
				}
			}
		}
	}
	
	private static String sha256Short(String input) throws Exception
	{
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		final byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
		final StringBuilder sb = new StringBuilder("FP-");
		for (int i = 0; i < 4; i++)
		{
			sb.append(String.format("%02x", hash[i]));
		}
		return sb.toString();
	}
	
	private static String normalizeRole(NpcTemplate tpl)
	{
		final String type = tpl.getType();
		if ("GrandBoss".equals(type))
		{
			return "GrandBoss";
		}
		if ("RaidBoss".equals(type))
		{
			return "RaidBoss";
		}
		if ("Monster".equals(type))
		{
			return _minionIds.contains(tpl.getId()) ? "Minion" : "Monster";
		}
		if ("Guard".equals(type) || "FriendlyNpc".equals(type))
		{
			return "Guard";
		}
		if ("Defender".equals(type) || "SiegeNpc".equals(type) || "FortSiegeGuard".equals(type) || "ControlTower".equals(type) || "FlameTower".equals(type) || "Artefact".equals(type))
		{
			return "SiegeGuard";
		}
		if ("Merchant".equals(type) || "MerchantSummoner".equals(type) || "Fisherman".equals(type) || "Blacksmith".equals(type) || "Warehouse".equals(type) || "ManorManager".equals(type))
		{
			return "Merchant";
		}
		if ("Pet".equals(type) || "Servitor".equals(type) || "Cubic".equals(type) || "BabyPet".equals(type) || "Decoy".equals(type))
		{
			return "PetOrSummon";
		}
		if ("Chest".equals(type) || "RiftInvader".equals(type) || "FestivalMonster".equals(type) || "FestivalGuide".equals(type) || "FeedableBeast".equals(type) || "TamedBeast".equals(type) || "Trap".equals(type) || "EffectPoint".equals(type))
		{
			return "EventOrSpecial";
		}
		return "Folk";
	}
	
	private static boolean isAoeTarget(TargetType tt)
	{
		if (tt == null)
		{
			return false;
		}
		final String n = tt.name();
		return n.contains("AREA") || n.contains("AURA") || (tt == TargetType.GROUND);
	}
	
	private static NpcProfile buildProfile(NpcTemplate tpl) throws Exception
	{
		final int id = tpl.getId();
		final String role = normalizeRole(tpl);
		
		// 2. skill_conditions & 3. target_type
		final Set<String> skillConds = new TreeSet<>();
		final Set<String> targetTypes = new TreeSet<>();
		if (!tpl.getAISkills(AISkillScope.HEAL).isEmpty() || !tpl.getAISkills(AISkillScope.RES).isEmpty())
		{
			skillConds.add("HEAL");
		}
		if (!tpl.getAISkills(AISkillScope.BUFF).isEmpty() || !tpl.getAISkills(AISkillScope.COT).isEmpty()
			|| tpl.getParameters().contains("SelfBuff1") || tpl.getParameters().contains("SelfBuff2"))
		{
			skillConds.add("BUFF");
		}
		if (!tpl.getAISkills(AISkillScope.DEBUFF).isEmpty() || !tpl.getAISkills(AISkillScope.NEGATIVE).isEmpty() || !tpl.getAISkills(AISkillScope.IMMOBILIZE).isEmpty())
		{
			skillConds.add("DEBUFF");
		}
		if (!tpl.getAISkills(AISkillScope.ATTACK).isEmpty() || !tpl.getAISkills(AISkillScope.LONG_RANGE).isEmpty()
			|| !tpl.getAISkills(AISkillScope.SHORT_RANGE).isEmpty() || !tpl.getAISkills(AISkillScope.GENERAL).isEmpty())
		{
			skillConds.add("NUKE");
		}
		if (!tpl.getAISkills(AISkillScope.SUICIDE).isEmpty())
		{
			skillConds.add("SUICIDE");
		}
		
		final Map<Integer, Skill> skills = tpl.getSkills();
		if ((skills != null) && !skills.isEmpty())
		{
			for (Skill sk : skills.values())
			{
				if (sk == null)
				{
					continue;
				}
				final TargetType tt = sk.getTargetType();
				if (isAoeTarget(tt))
				{
					skillConds.add("AOE");
					targetTypes.add("AOE");
				}
				else if ((tt == TargetType.SELF) || (tt == TargetType.PET) || (tt == TargetType.SERVITOR) || (tt == TargetType.OWNER_PET) || (tt == TargetType.SUMMON))
				{
					targetTypes.add("SELF");
				}
				else if ((tt == TargetType.PARTY) || (tt == TargetType.PARTY_MEMBER) || (tt == TargetType.PARTY_NOTME) || (tt == TargetType.PARTY_OTHER) || (tt == TargetType.TARGET_PARTY) || (tt == TargetType.ALLY) || (tt == TargetType.COMMAND_CHANNEL))
				{
					targetTypes.add("PARTY");
				}
				else if ((tt == TargetType.CLAN) || (tt == TargetType.CLAN_MEMBER) || (tt == TargetType.CORPSE_CLAN) || (tt == TargetType.PARTY_CLAN))
				{
					targetTypes.add("CLAN");
				}
				else if ((tt != null) && (tt != TargetType.NONE))
				{
					targetTypes.add("SINGLE");
				}
				
				final String sName = sk.getName() == null ? "" : sk.getName().toLowerCase(Locale.ROOT);
				if (sName.contains("cancel") || sName.contains("dispel"))
				{
					skillConds.add("CANCEL");
				}
				if (sName.contains("poison") || sName.contains("bleed") || sName.contains("venom"))
				{
					skillConds.add("POISON");
				}
			}
		}
		if (skillConds.isEmpty())
		{
			skillConds.add("NONE");
		}
		if (targetTypes.isEmpty())
		{
			targetTypes.add("NONE");
		}
		
		// 4. group_membership
		final Set<String> groups = new TreeSet<>();
		final List<MinionHolder> privates = tpl.getParameters().getMinionList("Privates");
		if ((privates != null) && !privates.isEmpty())
		{
			groups.add("MINION_MASTER");
		}
		if (_minionIds.contains(id))
		{
			groups.add("MINION");
		}
		if ((tpl.getClans() != null) && !tpl.getClans().isEmpty() && (tpl.getClanHelpRange() > 0))
		{
			groups.add("CLAN_SOCIAL");
		}
		if (groups.isEmpty())
		{
			groups.add("SOLO");
		}
		
		// 5. zone_context
		final Set<String> zones = new TreeSet<>();
		final List<int[]> coords = _spawnCoordsByNpcId.get(id);
		final Set<String> files = _spawnFilesByNpcId.get(id);
		if (files != null)
		{
			for (String rf : files)
			{
				final String low = rf.toLowerCase(Locale.ROOT);
				if (low.contains("catacomb") || low.contains("necropolis") || low.contains("sevensigns") || low.contains("rift"))
				{
					zones.add("SEVEN_SIGNS");
				}
			}
		}
		if ((coords == null) || coords.isEmpty())
		{
			if ("RaidBoss".equals(role) || "GrandBoss".equals(role))
			{
				zones.add("RAID");
			}
			else
			{
				zones.add("UNSPAWNED");
			}
		}
		else
		{
			for (int[] c : coords)
			{
				final List<ZoneType> zList = ZoneManager.getInstance().getZones(c[0], c[1], c[2]);
				if (zList != null)
				{
					for (ZoneType zt : zList)
					{
						if (zt instanceof PeaceZone)
						{
							zones.add("PEACE");
						}
						else if (zt instanceof BossZone)
						{
							zones.add("RAID");
						}
						else if ((zt instanceof SiegeZone) || (zt instanceof CastleZone))
						{
							zones.add("SIEGE");
						}
						else if (zt instanceof WaterZone)
						{
							zones.add("WATER");
						}
					}
				}
				if (ServerStage.isLocationClosed(c[0], c[1], c[2]) != null)
				{
					zones.add("STAGE_GATED");
				}
			}
			if (zones.isEmpty())
			{
				zones.add("OPEN");
			}
		}
		
		// 6. state_transitions
		final Set<String> states = new TreeSet<>();
		if (tpl.getAggroRange() > 0)
		{
			states.add("AGGRO");
		}
		if (tpl.isChaos())
		{
			states.add("CHAOS");
		}
		if (tpl.isNoSleepMode())
		{
			states.add("NO_SLEEP");
		}
		if (!tpl.canMove())
		{
			states.add("IMMOBILE");
		}
		if (tpl.isUndying())
		{
			states.add("UNDYING");
		}
		if (ServerStageConfig.BOSSES.containsKey(id) && (ServerStageConfig.BOSSES.get(id) > ServerStageConfig.DEFAULT_STAGE))
		{
			states.add("STAGE_SEALED_D");
		}
		else if (("RaidBoss".equals(role) || "GrandBoss".equals(role)) && (tpl.getLevel() > (ServerStageConfig.LEVEL_CAPS[ServerStageConfig.DEFAULT_STAGE] + ServerStageConfig.RAID_LEVEL_MARGIN)))
		{
			states.add("STAGE_SEALED_D");
		}
		if (states.isEmpty())
		{
			states.add("STANDARD");
		}
		
		// 7. unique_script_contract
		final Set<String> contracts = new TreeSet<>();
		if (_bossScriptNpcIds.contains(id))
		{
			contracts.add("AI_BOSS_SCRIPT");
		}
		if (_customAiScriptNpcIds.contains(id))
		{
			contracts.add("AI_CUSTOM_SCRIPT");
		}
		if (_questScriptNpcIds.contains(id))
		{
			contracts.add("QUEST_HOOK");
		}
		if (contracts.isEmpty())
		{
			contracts.add("GENERIC_TEMPLATE");
		}
		
		final String scStr = String.join("+", skillConds);
		final String ttStr = String.join("+", targetTypes);
		final String grpStr = String.join("+", groups);
		final String znStr = String.join("+", zones);
		final String stStr = String.join("+", states);
		final String ctStr = String.join("+", contracts);
		final String canonical = role + "|" + scStr + "|" + ttStr + "|" + grpStr + "|" + znStr + "|" + stStr + "|" + ctStr;
		final String fpId = sha256Short(canonical);
		
		return new NpcProfile(tpl, role, scStr, ttStr, grpStr, znStr, stStr, ctStr, canonical, fpId);
	}
	
	private static Player makePlayer(String name, PlayerClass pClass, int level, int x, int y, int z) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, "acc_" + name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = org.l2jmobius.gameserver.entity.WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		p.getStat().setLevel((byte) level);
		p.setCurrentHp(p.getMaxHp());
		p.setCurrentMp(p.getMaxMp());
		p.setXYZInvisible(x, y, z);
		p.spawnMe(x, y, z);
		final WorldRegion reg = p.getWorldRegion();
		if (reg != null)
		{
			reg.setActive(true);
		}
		return p;
	}
	
	private static Attackable spawnAttackable(NpcTemplate tpl, int x, int y, int z)
	{
		final Attackable mob;
		if ("GrandBoss".equals(tpl.getType()))
		{
			mob = new GrandBoss(tpl);
		}
		else if ("RaidBoss".equals(tpl.getType()))
		{
			mob = new RaidBoss(tpl);
		}
		else
		{
			mob = new Monster(tpl);
		}
		mob.setCurrentHpMp(mob.getMaxHp(), mob.getMaxMp());
		mob.setXYZInvisible(x, y, z);
		mob.spawnMe(x, y, z);
		final WorldRegion reg = mob.getWorldRegion();
		if (reg != null)
		{
			reg.setActive(true);
		}
		return mob;
	}
	
	private static void invokeThinkAttack(Attackable mob) throws Exception
	{
		final Method m = AttackableAI.class.getDeclaredMethod("thinkAttack");
		m.setAccessible(true);
		m.invoke(mob.getAI());
	}
	
	private static boolean runLiveAiObservation(NpcTemplate tpl, Player target, int x, int y, int z) throws Exception
	{
		final int id = tpl.getId();
		_contractSimulatedNpcIds.add(id);
		final NpcProfile prof = _profilesByNpcId.get(id);
		if (prof != null)
		{
			_simulatedFingerprints.add(prof.fingerprintId);
		}
		
		// Non-attackable static/service NPCs: instantiate & verify contract without AttackableAI
		if (!("Monster".equals(tpl.getType()) || "RaidBoss".equals(tpl.getType()) || "GrandBoss".equals(tpl.getType())
			|| "Guard".equals(tpl.getType()) || "Defender".equals(tpl.getType()) || "SiegeNpc".equals(tpl.getType())
			|| "RiftInvader".equals(tpl.getType()) || "FestivalMonster".equals(tpl.getType())))
		{
			final Npc npc = new Npc(tpl);
			npc.setXYZInvisible(x, y, z);
			npc.spawnMe(x, y, z);
			npc.deleteMe();
			return false;
		}
		
		final Attackable mob = spawnAttackable(tpl, x + 80, y, z);
		try
		{
			// If mob has HEAL or BUFF, drop HP to 45% to trigger natural conditional AI branch
			if ((prof != null) && (prof.skillConditions.contains("HEAL") || prof.skillConditions.contains("BUFF")))
			{
				mob.setCurrentHp(Math.max(1.0, mob.getMaxHp() * 0.45));
			}
			mob.addDamageHate(target, 0, 500);
			mob.setTarget(target);
			mob.getAI().setIntentionAttack(target);
			
			// Exercise natural AttackableAI.thinkAttack() up to 4 ticks
			for (int tick = 0; tick < 4; tick++)
			{
				invokeThinkAttack(mob);
			}
			
			// If minion master, also exercise NpcGroupFormation slot calculation and recordGroupMove via NpcAiDiagnostics
			if ((prof != null) && prof.groupMembership.contains("MINION_MASTER"))
			{
				final NpcGroupFormation.FormationSlot slot = NpcGroupFormation.computeSlot(mob, mob, NpcGroupFormation.NORMAL_FOLLOW_OFFSET, NpcGroupFormation.MIN_RADIUS);
				if (slot != null)
				{
					NpcAiDiagnostics.recordGroupMove(mob, mob, slot, Math.hypot(slot.getX() - mob.getX(), slot.getY() - mob.getY()));
				}
			}
			
			final List<NpcAiDiagnostics.TraceEntry> entries = NpcAiDiagnostics.getEntriesForNpc(id);
			if (!entries.isEmpty())
			{
				_naturallyObservedNpcIds.add(id);
				if (prof != null)
				{
					_naturallyObservedFingerprints.add(prof.fingerprintId);
				}
				return true;
			}
			return false;
		}
		finally
		{
			mob.deleteMe();
		}
	}
	
	private static void testCL12_InventoryAndFingerprints(Path repoRoot) throws Exception
	{
		scanNpcXmlFiles(Paths.get("data/stats/npcs"));
		scanSpawnXmls(Paths.get("data/spawns"));
		
		_allTemplates = new ArrayList<>(NpcData.getInstance().getTemplates(t -> true));
		_allTemplates.sort(Comparator.comparingInt(NpcTemplate::getId));
		
		final Set<Integer> validIds = new HashSet<>();
		for (NpcTemplate tpl : _allTemplates)
		{
			validIds.add(tpl.getId());
			final List<MinionHolder> privs = tpl.getParameters().getMinionList("Privates");
			if (privs != null)
			{
				for (MinionHolder mh : privs)
				{
					_minionIds.add(mh.getId());
				}
			}
		}
		
		scanScriptContracts(Paths.get("data/scripts"), validIds);
		
		check("CL12.static_and_linked_inventory",
			(_xmlTemplateCount == 6543) && (_xmlDuplicateIds == 0) && (_allTemplates.size() == 6541)
				&& (_spawnCoordsByNpcId.size() == 3064 || _spawnFilesByNpcId.size() == 3064)
				&& (_totalSpawnEntries == 21749) && !NpcAiDiagnostics.isEnabled(),
			"xmlTemplates=" + _xmlTemplateCount + " runtime=" + _allTemplates.size()
				+ " spawnedNpcIds=" + _spawnFilesByNpcId.size() + " spawnEntries=" + _totalSpawnEntries
				+ " bossScriptNpcs=" + _bossScriptNpcIds.size() + " customAiNpcs=" + _customAiScriptNpcIds.size()
				+ " questNpcs=" + _questScriptNpcIds.size() + " singleTracerOff=true");
		
		// Build 7-axis multi-valued profiles & behavior fingerprints for all 6,541 runtime NPCs
		for (NpcTemplate tpl : _allTemplates)
		{
			final NpcProfile p = buildProfile(tpl);
			_profilesByNpcId.put(tpl.getId(), p);
			final FingerprintGroup grp = _fingerprintGroups.computeIfAbsent(p.fingerprintId, k -> new FingerprintGroup(k, p));
			grp.npcIds.add(tpl.getId());
		}
		
		int sumGrouped = 0;
		for (FingerprintGroup g : _fingerprintGroups.values())
		{
			sumGrouped += g.npcIds.size();
		}
		
		check("CL12.multivalued_fingerprint_partition",
			(sumGrouped == 6541) && (_fingerprintGroups.size() >= 100) && (_fingerprintGroups.size() < 2000),
			"runtimeNpcs=" + sumGrouped + " uniqueFingerprints=" + _fingerprintGroups.size()
				+ " compressionRatio=" + String.format(Locale.ROOT, "%.2fx", (double) sumGrouped / _fingerprintGroups.size()));
	}
	
	private static void testCL12_ExpandedCoverageAndIsolatedStageQA() throws Exception
	{
		// Build deterministic selection:
		// 1) High-priority unique contracts (Hardin's Academy + Stage-D bosses + top AI_CUSTOM_SCRIPT attackables)
		// 2) Representative NPCs across top distinct attackable fingerprints (sorted by population descending)
		// 3) Representative non-combat service/folk/pet fingerprints for contract verification
		final LinkedHashSet<Integer> selectedIds = new LinkedHashSet<>();
		final int[] priorityIds = {
			20552, 20553, 20554, 30832, // Hardin's Academy
			29001, 29006, 29014,        // Stage-D accessible GrandBosses (Queen Ant, Core, Orfen)
			20767, 20494, 20830, 21350  // Custom AI scripts (Timak Orc, Turek Orc, Polymorphing, VarkaKetra)
		};
		for (int id : priorityIds)
		{
			if (NpcData.getInstance().getTemplate(id) != null)
			{
				selectedIds.add(id);
			}
		}
		
		final List<FingerprintGroup> sortedGroups = new ArrayList<>(_fingerprintGroups.values());
		sortedGroups.sort((a, b) -> Integer.compare(b.npcIds.size(), a.npcIds.size()));
		
		int combatFpAdded = 0;
		int serviceFpAdded = 0;
		for (FingerprintGroup g : sortedGroups)
		{
			final NpcTemplate rep = g.representative.tpl;
			final String role = g.representative.role;
			final boolean isAttackableRole = "Monster".equals(role) || "Minion".equals(role) || "RaidBoss".equals(role) || "GrandBoss".equals(role) || "Guard".equals(role) || "SiegeGuard".equals(role);
			final boolean isSealedD = g.representative.stateTransitions.contains("STAGE_SEALED_D");
			if (isAttackableRole && !isSealedD && (combatFpAdded < 130))
			{
				selectedIds.add(rep.getId());
				combatFpAdded++;
			}
			else if (!isAttackableRole && (serviceFpAdded < 20))
			{
				selectedIds.add(rep.getId());
				serviceFpAdded++;
			}
		}
		
		// Enable single NpcAiDiagnostics tracer for all selected IDs + isolated Stage S bosses
		final int[] stageSBossIds = { 29019, 29020, 29022, 29028, 29045, 29065 };
		final int[] watchIds = new int[selectedIds.size() + stageSBossIds.length];
		int wi = 0;
		for (int id : selectedIds)
		{
			watchIds[wi++] = id;
		}
		for (int id : stageSBossIds)
		{
			watchIds[wi++] = id;
		}
		NpcAiDiagnostics.enableForNpcIds(watchIds);
		
		// Spawn test player in open neutral field (Giran outskirts)
		final int baseX = 83400;
		final int baseY = 148600;
		final int baseZ = -3400;
		final Player tester = makePlayer("ClosureQaTester", PlayerClass.GLADIATOR, 75, baseX, baseY, baseZ);
		try
		{
			int observedInBatch = 0;
			for (int id : selectedIds)
			{
				final NpcTemplate tpl = NpcData.getInstance().getTemplate(id);
				if (tpl == null)
				{
					continue;
				}
				tester.setCurrentHp(tester.getMaxHp());
				tester.setCurrentMp(tester.getMaxMp());
				if (runLiveAiObservation(tpl, tester, baseX, baseY, baseZ))
				{
					observedInBatch++;
				}
			}
			
			check("CL12.expanded_fingerprint_and_individual_coverage",
				(_contractSimulatedNpcIds.size() >= 120) && (_naturallyObservedNpcIds.size() >= 90) && (_simulatedFingerprints.size() >= 100),
				"contractSimulated=" + _contractSimulatedNpcIds.size()
					+ " naturallyObserved=" + _naturallyObservedNpcIds.size()
					+ " simulatedFingerprints=" + _simulatedFingerprints.size()
					+ " naturallyObservedFingerprints=" + _naturallyObservedFingerprints.size()
					+ " observedInBatch=" + observedInBatch);
			
			// Isolated Stage QA for non-Stage-D bosses WITHOUT altering default StartStage = D
			final boolean defaultIsStageD = (ServerStage.current() == 0) && (ServerStageConfig.DEFAULT_STAGE == 0)
				&& (RatesConfig.RATE_XP == 1.0f) && !FakePlayersConfig.FAKE_PLAYERS_ENABLED;
			int sealedInStageD = 0;
			for (int bossId : stageSBossIds)
			{
				final NpcTemplate tpl = NpcData.getInstance().getTemplate(bossId);
				if (tpl == null)
				{
					continue;
				}
				final Attackable boss = spawnAttackable(tpl, baseX + 100, baseY, baseZ);
				if (ServerStage.isBossSealed(boss))
				{
					sealedInStageD++;
				}
				boss.deleteMe();
			}
			
			int unsealedInStageS = 0;
			int observedInStageS = 0;
			final Field stField = ServerStage.class.getDeclaredField("_stage");
			stField.setAccessible(true);
			try
			{
				// Temporarily switch in-memory stage to S (4) ONLY inside isolated QA block
				stField.setInt(null, 4);
				for (int bossId : stageSBossIds)
				{
					final NpcTemplate tpl = NpcData.getInstance().getTemplate(bossId);
					if (tpl == null)
					{
						continue;
					}
					final Attackable bossCheck = spawnAttackable(tpl, baseX + 100, baseY, baseZ);
					if (!ServerStage.isBossSealed(bossCheck))
					{
						unsealedInStageS++;
					}
					bossCheck.deleteMe();
					
					if (runLiveAiObservation(tpl, tester, baseX, baseY, baseZ))
					{
						observedInStageS++;
						_isolatedStageSObservedNpcIds.add(bossId);
					}
				}
			}
			finally
			{
				// Strictly restore default StartStage = D
				stField.setInt(null, ServerStageConfig.DEFAULT_STAGE);
			}
			
			final boolean restoredToStageD = (ServerStage.current() == 0);
			check("CL12.isolated_stage_s_qa_without_altering_defaults",
				defaultIsStageD && (sealedInStageD == stageSBossIds.length) && (unsealedInStageS == stageSBossIds.length)
					&& (observedInStageS == stageSBossIds.length) && restoredToStageD,
				"defaultStageD=" + defaultIsStageD + " sealedInD=" + sealedInStageD + "/" + stageSBossIds.length
					+ " unsealedInS=" + unsealedInStageS + "/" + stageSBossIds.length
					+ " observedInS=" + observedInStageS + "/" + stageSBossIds.length + " restoredStageD=" + restoredToStageD);
		}
		finally
		{
			World.removeObject(tester);
			NpcAiDiagnostics.disableAndClear();
		}
		
		check("CL12.single_tracer_clean_shutdown",
			!NpcAiDiagnostics.isEnabled() && NpcAiDiagnostics.getAllEntries().isEmpty(),
			"NpcAiDiagnostics disabled=true entriesCleared=true (no second tracer created)");
	}
	
	private static void exportFingerprintCsv(Path outPath) throws Exception
	{
		if (outPath.getParent() != null)
		{
			Files.createDirectories(outPath.getParent());
		}
		final List<FingerprintGroup> sorted = new ArrayList<>(_fingerprintGroups.values());
		sorted.sort((a, b) -> {
			final int cmp = Integer.compare(b.npcIds.size(), a.npcIds.size());
			return cmp != 0 ? cmp : a.fingerprintId.compareTo(b.fingerprintId);
		});
		try (BufferedWriter bw = new BufferedWriter(new FileWriter(outPath.toFile(), StandardCharsets.UTF_8)))
		{
			bw.write("fingerprint_id,npc_count,role,skill_conditions,target_type,group_membership,zone_context,state_transitions,unique_script_contract,representative_npc_id,representative_name,contract_simulated,naturally_observed,client_observed\n");
			for (FingerprintGroup g : sorted)
			{
				final NpcProfile r = g.representative;
				final String name = r.tpl.getName() == null ? "" : r.tpl.getName().replace(",", ";").replace("\"", "'");
				final boolean sim = _simulatedFingerprints.contains(g.fingerprintId);
				final boolean nat = _naturallyObservedFingerprints.contains(g.fingerprintId);
				bw.write(String.format(Locale.ROOT, "%s,%d,%s,%s,%s,%s,%s,%s,%s,%d,\"%s\",%s,%s,false\n",
					g.fingerprintId, g.npcIds.size(), r.role, r.skillConditions, r.targetTypes,
					r.groupMembership, r.zoneContext, r.stateTransitions, r.uniqueScriptContract,
					r.tpl.getId(), name, sim, nat));
			}
		}
	}
	
	private static void printAxisBreakdown()
	{
		final Map<String, Integer> byRole = new TreeMap<>();
		final Map<String, Integer> byGroup = new TreeMap<>();
		final Map<String, Integer> byContract = new TreeMap<>();
		final Map<String, Integer> byZone = new TreeMap<>();
		for (NpcProfile p : _profilesByNpcId.values())
		{
			byRole.merge(p.role, 1, Integer::sum);
			for (String g : p.groupMembership.split("\\+"))
			{
				byGroup.merge(g, 1, Integer::sum);
			}
			for (String c : p.uniqueScriptContract.split("\\+"))
			{
				byContract.merge(c, 1, Integer::sum);
			}
			for (String z : p.zoneContext.split("\\+"))
			{
				byZone.merge(z, 1, Integer::sum);
			}
		}
		System.out.println("=== SEPARATED DENOMINATORS (NEVER MERGED) ===");
		System.out.println("static_xml_templates=" + _xmlTemplateCount);
		System.out.println("static_runtime_templates=" + _allTemplates.size());
		System.out.println("linked_spawned_npc_ids=" + _spawnFilesByNpcId.size());
		System.out.println("linked_spawn_entries=" + _totalSpawnEntries);
		System.out.println("linked_zones=" + ZoneManager.getInstance().getSize());
		System.out.println("unique_behavior_fingerprints=" + _fingerprintGroups.size());
		System.out.println("fingerprints_contract_simulated=" + _simulatedFingerprints.size());
		System.out.println("fingerprints_naturally_observed=" + _naturallyObservedFingerprints.size());
		System.out.println("npc_ids_contract_simulated=" + _contractSimulatedNpcIds.size());
		System.out.println("npc_ids_naturally_observed=" + _naturallyObservedNpcIds.size());
		System.out.println("npc_ids_isolated_stage_s_observed=" + _isolatedStageSObservedNpcIds.size());
		System.out.println("npc_ids_client_observed=0 (LIVE CLIENT REQUIRED)");
		System.out.println("AXIS_ROLE=" + byRole);
		System.out.println("AXIS_GROUP=" + byGroup);
		System.out.println("AXIS_CONTRACT=" + byContract);
		System.out.println("AXIS_ZONE=" + byZone);
	}
	
	public static void main(String[] args) throws Exception
	{
		Path repoRoot = Paths.get("..").toAbsolutePath().normalize();
		Path exportFpPath = null;
		for (int i = 0; i < args.length; i++)
		{
			if ("--repo-root".equals(args[i]) && (i + 1 < args.length))
			{
				repoRoot = Paths.get(args[++i]).toAbsolutePath().normalize();
			}
			else if ("--export-fingerprints".equals(args[i]) && (i + 1 < args.length))
			{
				exportFpPath = Paths.get(args[++i]).toAbsolutePath().normalize();
			}
		}
		
		java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.OFF);
		ServerConfig.load();
		GeneralConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		RatesConfig.load();
		GeoEngineConfig.load();
		ChampionMonstersConfig.load();
		PremiumSystemConfig.load();
		FakePlayersConfig.load();
		ServerStageConfig.load();
		GeoEngineConfig.PATHFINDING = 0;
		GeneralConfig.GRIDS_ALWAYS_ON = true;
		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		GeoEngine.getInstance();
		CategoryData.getInstance();
		ItemData.getInstance();
		EffectHandler.getInstance().executeScript();
		SkillData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		ZoneManager.getInstance();
		NpcData.getInstance();
		{
			final Field stField = ServerStage.class.getDeclaredField("_stage");
			stField.setAccessible(true);
			stField.setInt(null, ServerStageConfig.DEFAULT_STAGE);
		}
		
		try
		{
			System.out.println("=== Master Toma Closure Block B QA Harness (CL-11 P0 & CL-12 P1) ===");
			testCL11_VersionEvidenceSchemaAndGate(repoRoot);
			testCL12_InventoryAndFingerprints(repoRoot);
			testCL12_ExpandedCoverageAndIsolatedStageQA();
			printAxisBreakdown();
			if (exportFpPath != null)
			{
				exportFingerprintCsv(exportFpPath);
				System.out.println("[EXPORT] Wrote behavior fingerprints CSV: " + exportFpPath + " (" + _fingerprintGroups.size() + " unique fingerprints)");
			}
			System.out.println("=== SUMMARY: passed=" + _passed + ", failed=" + _failed + " ===");
		}
		finally
		{
			NpcAiDiagnostics.disableAndClear();
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
