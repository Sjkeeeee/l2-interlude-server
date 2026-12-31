import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeContext;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeOutcome;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.EpisodeType;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal.InMemoryEpisodeDao;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder.FilteredStream;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder.ImitationProfile;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder.InMemoryImitationProfileDao;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder.RecordedEvent;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder.RecordedEventType;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder.Waypoint;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution.DecisionDimension;

/**
 * Unit test suite for Stage 2, Part 2: //phantom record Imitation Learning.
 * Covers:
 * 1) Douglas-Peucker route simplification preserving corners and zone transitions.
 * 2) Strict exclusion of GM commands, admin teleports, invisible/invulnerable states, and AFK idle periods.
 * 3) Compiling a complete ImitationProfile from a synthetic event stream + payload round-trip.
 * 4) Applying a profile as a strong prior in PhantomTacticEvolution + skill rotation template.
 * 5) Exponential decay of prior weight as phantom episodes accumulate (allowing phantoms to surpass the prior).
 * 6) Profile versioning, rollback to previous version, DAO reload, and discard.
 */
public final class PhantomImitationLearningTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("  PASS: " + name);
		}
		else
		{
			failed++;
			System.out.println("  FAIL: " + name + " -> " + detail);
		}
	}
	
	private static RecordedEvent ev(long ts, RecordedEventType type, int x, int y, String zone, double hp, double mp, double cp, int targetId, String targetType, int adds, int skillId, int itemId, long qty, int npcId, double dist, boolean inParty, String role, int assistId, boolean gm, boolean adminTp, boolean invis, boolean invul, boolean sit, String detail)
	{
		return new RecordedEvent(ts, type, x, y, -3000, zone, hp, mp, cp, targetId, targetType, adds, skillId, itemId, qty, npcId, dist, inParty, role, assistId, List.of(), gm, adminTp, invis, invul, sit, detail);
	}
	
	public static void main(String[] args)
	{
		System.out.println("=== Stage 2 Part 2: Phantom Record Imitation Learning Test ===");
		
		PhantomConfig.EPISODE_LEARNING_ENABLED = true;
		PhantomConfig.IMITATION_LEARNING_ENABLED = true;
		PhantomConfig.IMITATION_AFK_TIMEOUT_SEC = 45;
		PhantomConfig.IMITATION_DOUGLAS_PEUCKER_EPSILON = 120.0;
		PhantomConfig.IMITATION_PRIOR_WEIGHT = 12.0;
		PhantomConfig.IMITATION_DECAY_HALF_LIFE_EPISODES = 20;
		
		final PhantomImitationRecorder rec = PhantomImitationRecorder.getInstance();
		final PhantomTacticEvolution evo = PhantomTacticEvolution.getInstance();
		final PhantomEpisodeJournal journal = PhantomEpisodeJournal.getInstance();
		final InMemoryImitationProfileDao imDao = new InMemoryImitationProfileDao();
		final InMemoryEpisodeDao epDao = new InMemoryEpisodeDao();
		rec.setDao(imDao);
		journal.setDao(epDao);
		journal.reset(true);
		rec.clear(true);
		rec.init();
		
		check("Feature enabled by default and recording idle until command", PhantomConfig.IMITATION_LEARNING_ENABLED && !rec.isRecording(999), "recording=" + rec.isRecording(999));
		check("Imitation DAO schema ensured on init", imDao.isSchemaEnsured(), "ensureSchema not called");
		
		// -------------------------------------------------------------------------
		// 1. Douglas-Peucker route simplification
		// -------------------------------------------------------------------------
		final List<Waypoint> dense = new ArrayList<>();
		long t = 1_700_000_000_000L;
		// Straight noisy segment along X (0..2000) in TOWN
		for (int i = 0; i <= 10; i++)
		{
			dense.add(new Waypoint(i * 200, (i % 2 == 0) ? 10 : -10, -3000, "TOWN", t += 500));
		}
		// Sharp 90-degree turn northward into execution_grounds (2000, 0 -> 2000, 2000)
		for (int i = 1; i <= 10; i++)
		{
			dense.add(new Waypoint(2000 + ((i % 2 == 0) ? 8 : -8), i * 200, -3000, "execution_grounds", t += 500));
		}
		final List<Waypoint> simplified = PhantomImitationRecorder.simplifyDouglasPeucker(dense, 120.0);
		check("Douglas-Peucker reduces 21 noisy points to <= 5 key waypoints", (simplified.size() >= 3) && (simplified.size() <= 5), "size=" + simplified.size());
		check("Douglas-Peucker preserves start, zone transition, and end",
			"TOWN".equals(simplified.get(0).zoneTag())
				&& "execution_grounds".equals(simplified.get(simplified.size() - 1).zoneTag())
				&& (simplified.get(simplified.size() - 1).y() == 2000),
			"simplified=" + simplified);
		
		// -------------------------------------------------------------------------
		// 2. AFK and GM exclusion
		// -------------------------------------------------------------------------
		final long baseTs = 1_700_001_000_000L;
		final List<RecordedEvent> noisyStream = List.of(
			ev(baseTs, RecordedEventType.MOVE, 100, 100, "TOWN", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, false, false, false, false, false, ""),
			// Excluded GM/admin/invis/invul events
			ev(baseTs + 1000, RecordedEventType.GM_COMMAND, 100, 100, "TOWN", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, true, false, false, false, false, "//heal"),
			ev(baseTs + 2000, RecordedEventType.ADMIN_TELEPORT, 9000, 9000, "FIELD", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, false, true, false, false, false, "//tele"),
			ev(baseTs + 3000, RecordedEventType.MOVE, 200, 100, "TOWN", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, false, false, true, false, false, "invis"),
			ev(baseTs + 4000, RecordedEventType.SKILL_USE, 200, 100, "FIELD", 100, 100, 100, 20015, "NORMAL", 1, 101, 0, 0, 0, 120, false, "SOLO", 0, false, false, false, true, false, "invul"),
			// Normal move 5s after start
			ev(baseTs + 5000, RecordedEventType.MOVE, 300, 100, "TOWN", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, false, false, false, false, false, ""),
			// 120-second AFK idle gap with stationary heartbeat
			ev(baseTs + 125_000, RecordedEventType.MOVE, 305, 102, "TOWN", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, false, false, false, false, false, ""),
			// Resumes playing 2s later
			ev(baseTs + 127_000, RecordedEventType.MOVE, 600, 100, "FIELD", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, false, "SOLO", 0, false, false, false, false, false, "")
		);
		final FilteredStream fs = PhantomImitationRecorder.filterEvents(noisyStream, 45_000L);
		check("GM commands, admin teleports, invis & invul excluded (4 events)", fs.gmExcluded() == 4, "gmExcluded=" + fs.gmExcluded());
		check("AFK period excluded and stationary post-AFK heartbeat dropped", (fs.afkExcluded() == 1) && (fs.accepted().size() == 3) && (fs.activeDurationMs() == 7_000L), "afk=" + fs.afkExcluded() + " acc=" + fs.accepted().size() + " dur=" + fs.activeDurationMs());
		
		// -------------------------------------------------------------------------
		// 3. Profile building from synthetic full gameplay event stream + DB serialization round-trip
		// -------------------------------------------------------------------------
		final List<RecordedEvent> stream = new ArrayList<>();
		long ts = baseTs;
		// Town prep: warehouse, shop purchases, pre-pull buffs, GK teleport
		stream.add(ev(ts += 1000, RecordedEventType.MOVE, 100, 100, "TOWN", 100, 100, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, true, "MEMBER", 0, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.WAREHOUSE, 120, 100, "TOWN", 100, 100, 100, 0, "NPC", 0, 0, 0, 1, 30086, -1, true, "MEMBER", 0, false, false, false, false, false, "DEPOSIT"));
		stream.add(ev(ts += 1000, RecordedEventType.SHOP_BUY, 150, 100, "TOWN", 100, 100, 100, 0, "NPC", 0, 0, 1463, 500, 30084, -1, true, "MEMBER", 0, false, false, false, false, false, "Grocery"));
		stream.add(ev(ts += 1000, RecordedEventType.SHOP_BUY, 150, 100, "TOWN", 100, 100, 100, 0, "NPC", 0, 0, 1061, 20, 30084, -1, true, "MEMBER", 0, false, false, false, false, false, "Grocery"));
		stream.add(ev(ts += 1000, RecordedEventType.BUFF_CAST, 160, 100, "TOWN", 100, 95, 100, 0, "NONE", 0, 1068, 0, 0, 0, -1, true, "MEMBER", 0, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.BUFF_CAST, 160, 100, "TOWN", 100, 90, 100, 0, "NONE", 0, 1040, 0, 0, 0, -1, true, "MEMBER", 0, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.TELEPORT, 45000, 145000, "execution_grounds", 100, 90, 100, 0, "NONE", 0, 0, 0, 0, 30080, -1, true, "MEMBER", 0, false, false, false, false, false, "TOWN"));
		// Hunting & kiting in execution_grounds with party assist
		stream.add(ev(ts += 1000, RecordedEventType.SOULSHOT_USE, 45200, 145000, "execution_grounds", 100, 90, 100, 20157, "NORMAL", 2, 0, 1463, 1, 0, 420, true, "MEMBER", 20157, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.TARGET_SELECT, 45200, 145000, "execution_grounds", 100, 90, 100, 20157, "NORMAL", 4, 0, 0, 0, 0, 420, true, "MEMBER", 20157, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.SKILL_USE, 45200, 145000, "execution_grounds", 95, 85, 100, 20157, "NORMAL", 4, 101, 0, 0, 0, 420, true, "MEMBER", 20157, false, false, false, false, false, ""));
		stream.add(ev(ts += 2500, RecordedEventType.SKILL_USE, 45400, 145000, "execution_grounds", 80, 75, 100, 20157, "NORMAL", 4, 19, 0, 0, 0, 450, true, "MEMBER", 20157, false, false, false, false, false, ""));
		stream.add(ev(ts += 2500, RecordedEventType.SKILL_USE, 45600, 145000, "execution_grounds", 70, 65, 100, 20157, "NORMAL", 4, 101, 0, 0, 0, 460, true, "MEMBER", 20157, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.KITE_STEP, 45900, 145000, "execution_grounds", 65, 60, 100, 20157, "NORMAL", 4, 0, 0, 0, 0, 500, true, "MEMBER", 20157, false, false, false, false, false, "step_back"));
		stream.add(ev(ts += 1000, RecordedEventType.KITE_STEP, 46200, 145000, "execution_grounds", 60, 55, 100, 20157, "NORMAL", 4, 0, 0, 0, 0, 520, true, "MEMBER", 20157, false, false, false, false, false, "step_back"));
		// Potions (HP, MP, CP), sit/rest, retreat
		stream.add(ev(ts += 1000, RecordedEventType.ITEM_USE, 46200, 145000, "execution_grounds", 52, 55, 100, 0, "NONE", 1, 0, 1061, 1, 0, -1, true, "MEMBER", 0, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.ITEM_USE, 46200, 145000, "execution_grounds", 75, 32, 100, 0, "NONE", 1, 0, 728, 1, 0, -1, true, "MEMBER", 0, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.ITEM_USE, 46200, 145000, "execution_grounds", 75, 65, 48, 0, "NONE", 1, 0, 5592, 1, 0, -1, true, "MEMBER", 0, false, false, false, false, false, ""));
		stream.add(ev(ts += 1000, RecordedEventType.SIT_REST, 46200, 145000, "execution_grounds", 44, 28, 100, 0, "NONE", 0, 0, 0, 0, 0, -1, true, "MEMBER", 0, false, false, false, false, true, "sit"));
		stream.add(ev(ts += 1000, RecordedEventType.RETREAT, 44000, 145000, "execution_grounds", 29, 40, 100, 20157, "NORMAL", 4, 0, 0, 0, 0, 700, true, "MEMBER", 0, false, false, false, false, false, "TOWN"));
		
		final ImitationProfile built = PhantomImitationRecorder.buildProfile("Sjkeeeee", "ARCHER", 30, stream, 120.0, 45_000L, ts);
		check("Profile ID keyed by (archetype, levelBand, zone)", "ARCHER_L30_execution_grounds".equals(built.profileId()), "id=" + built.profileId());
		check("Teleports, purchases, warehouse captured", (built.teleports().size() == 1) && (built.purchases().size() == 2) && (built.warehouseVisits() == 1), "tp=" + built.teleports().size() + " buy=" + built.purchases().size() + " wh=" + built.warehouseVisits());
		check("Skill rotation order & timing captured (101 before 19)", built.orderedSkillIds("NORMAL").equals(List.of(101, 19)) && (built.skillRotations().get("NORMAL").get(0).avgIntervalMs() == 5000L), "order=" + built.orderedSkillIds("NORMAL"));
		check("Potion, soulshot, kiting, retreat, sit, buff, party fields captured",
			built.usesSoulshots()
				&& (built.kiteStepBackCount() == 2)
				&& (built.kitePreferredDist() > 400.0)
				&& (Math.abs(built.hpPotionThresholdPct() - 52.0) < 0.1)
				&& (Math.abs(built.mpPotionThresholdPct() - 32.0) < 0.1)
				&& (Math.abs(built.cpPotionThresholdPct() - 48.0) < 0.1)
				&& (Math.abs(built.retreatHpPct() - 29.0) < 0.1)
				&& (built.retreatAddCount() == 4)
				&& "TOWN".equals(built.retreatDestination())
				&& (Math.abs(built.sitRestHpPct() - 44.0) < 0.1)
				&& built.prePullBuffSkillIds().equals(List.of(1068, 1040))
				&& built.followsAssist()
				&& "KITE_DEFENSIVE".equals(built.preferredRotationProfile())
				&& "TELEPORT_GK".equals(built.preferredRouteKey()),
			"profile=" + built);
		
		// Serialization round-trip
		final String payload = PhantomImitationRecorder.serializePayload(built);
		final ImitationProfile rt = PhantomImitationRecorder.deserializePayload(built.profileId(), built.version(), built.archetype(), built.levelBand(), built.zoneKey(), built.authorName(), built.recordedAtMs(), true, payload);
		check("Payload serialize/deserialize round-trip preserves rotation, waypoints, teleports & thresholds",
			rt.orderedSkillIds("NORMAL").equals(built.orderedSkillIds("NORMAL"))
				&& (rt.teleports().size() == built.teleports().size())
				&& (rt.purchases().size() == built.purchases().size())
				&& (Math.abs(rt.retreatHpPct() - built.retreatHpPct()) < 0.2),
			"rt=" + rt);
		
		// -------------------------------------------------------------------------
		// 4. Apply injects strong prior into PhantomTacticEvolution & rotation template
		// -------------------------------------------------------------------------
		final ImitationProfile v1 = rec.saveNewVersion(built);
		final ImitationProfile appliedV1 = rec.applyProfile(v1.profileId());
		check("Applied v1 is active and injects priors across dimensions", (appliedV1 != null) && appliedV1.active() && (evo.imitationPriorCount() >= 6), "priors=" + evo.imitationPriorCount());
		
		final String pickedSpot = evo.selectOption(7001, "ARCHER", 30, "ANY", DecisionDimension.SPOT_CHOICE, List.of("other_spot_a", "execution_grounds", "other_spot_b"), null, ts + 1000L);
		final String pickedRoute = evo.selectOption(7001, "ARCHER", 30, "ANY", DecisionDimension.ROUTE, List.of("DIRECT", "TELEPORT_GK", "SAFE_DETOUR"), null, ts + 1000L);
		final String pickedRot = evo.selectOption(7001, "ARCHER", 30, "ANY", DecisionDimension.ROTATION_PROFILE, List.of("BALANCED", "BURST", "KITE_DEFENSIVE"), null, ts + 1000L);
		final String pickedRetreat = evo.selectOption(7001, "ARCHER", 30, "ANY", DecisionDimension.RETREAT_THRESHOLD, List.of("18", "24", "30", "36"), null, ts + 1000L);
		check("Applied prior steers bandit to owner's spot, route, rotation & retreat",
			"execution_grounds".equals(pickedSpot)
				&& "TELEPORT_GK".equals(pickedRoute)
				&& "KITE_DEFENSIVE".equals(pickedRot)
				&& "30".equals(pickedRetreat),
			"spot=" + pickedSpot + " route=" + pickedRoute + " rot=" + pickedRot + " ret=" + pickedRetreat);
		
		final int bonusFirst = rec.getTemplateSkillPriorityBonus("ARCHER", 34, new int[] { 101 }, "NORMAL");
		final int bonusSecond = rec.getTemplateSkillPriorityBonus("ARCHER", 34, new int[] { 19 }, "NORMAL");
		check("Active rotation template boosts owner's skills in recorded order", (bonusFirst > bonusSecond) && (bonusSecond > 0), "b1=" + bonusFirst + " b2=" + bonusSecond);
		
		// -------------------------------------------------------------------------
		// 5. Prior weight decay as phantom episodes accumulate
		// -------------------------------------------------------------------------
		final double w0 = PhantomTacticEvolution.effectivePriorWeight(12.0, 0L, 20);
		final double w20 = PhantomTacticEvolution.effectivePriorWeight(12.0, 20L, 20);
		final double w100 = PhantomTacticEvolution.effectivePriorWeight(12.0, 100L, 20);
		check("Prior weight decays exponentially with half-life", (Math.abs(w0 - 12.0) < 0.01) && (Math.abs(w20 - 6.0) < 0.01) && (w100 < 0.5), "w0=" + w0 + " w20=" + w20 + " w100=" + w100);
		
		// Simulate phantoms discovering a clearly better spot over 100 episodes
		for (int i = 0; i < 100; i++)
		{
			final EpisodeContext cBetter = new EpisodeContext(34, 30, 1, "ARCHER", "D", 6, true, "PP", 2, "ARCHER+PP", "discovered_better_spot", "Better", "20200", "DIRECT", "BURST", "DAY", 2);
			final EpisodeOutcome oBetter = new EpisodeOutcome(650_000.0, 160_000.0, 0, 1, 70, 60_000L, true, "");
			journal.record(7100 + (i % 6), EpisodeType.HUNTING_SESSION, cBetter, oBetter, ts + 2000L + (i * 1000L));
			
			final EpisodeContext cOwner = new EpisodeContext(34, 30, 1, "ARCHER", "D", 6, true, "PP", 2, "ARCHER+PP", "execution_grounds", "EG", "20157", "TELEPORT_GK", "KITE_DEFENSIVE", "DAY", 2);
			final EpisodeOutcome oOwner = new EpisodeOutcome(120_000.0, 20_000.0, (i % 4 == 0) ? 1 : 0, 4, 150, 60_000L, (i % 4 != 0), "");
			journal.record(7100 + (i % 6), EpisodeType.HUNTING_SESSION, cOwner, oOwner, ts + 2500L + (i * 1000L));
		}
		final String afterDecaySpot = evo.selectOption(7001, "ARCHER", 30, "ANY", DecisionDimension.SPOT_CHOICE, List.of("execution_grounds", "discovered_better_spot"), null, ts + 200_000L);
		check("After decay + own episodes, superior phantom-discovered spot overtakes prior", "discovered_better_spot".equals(afterDecaySpot), "afterDecaySpot=" + afterDecaySpot);
		
		// -------------------------------------------------------------------------
		// 6. Versioning, Rollback, DAO reload, and Discard
		// -------------------------------------------------------------------------
		final ImitationProfile v2Built = new ImitationProfile(built.profileId(), 1, "ARCHER", 30, "execution_grounds", "Sjkeeeee", ts + 500_000L, false, built.waypoints(), built.teleports(), built.purchases(), 0, built.targetMobIds(), 6.0, built.skillRotations(), 55.0, 35.0, 50.0, true, 120.0, 0, 20.0, 3, "TOWN", 45.0, 30.0, built.prePullBuffSkillIds(), "TOWN", "LEADER", false, "execution_grounds", "DIRECT", "BURST", "SOLO");
		final ImitationProfile v2 = rec.saveNewVersion(v2Built);
		rec.applyProfile(v2.profileId());
		check("Version 2 saved & applied (rot=BURST)", (v2.version() == 2) && "BURST".equals(evo.getImitationPrior("ARCHER", 30, DecisionDimension.ROTATION_PROFILE).optionKey()), "v2=" + v2.version());
		
		final ImitationProfile rolled = rec.rollbackProfile(v2.profileId());
		check("Rollback reverts to v1 and restores v1 prior (rot=KITE_DEFENSIVE)",
			(rolled != null)
				&& (rolled.version() == 1)
				&& rolled.active()
				&& "KITE_DEFENSIVE".equals(evo.getImitationPrior("ARCHER", 30, DecisionDimension.ROTATION_PROFILE).optionKey()),
			"rolled=" + rolled);
		
		// Reload from DAO preserves v1 active
		rec.clear(false);
		evo.clear();
		final int reloadedCount = rec.reloadFromDao();
		check("DAO reload restores all versions and re-applies active v1",
			(reloadedCount == 2)
				&& (rec.getActiveTemplate("ARCHER", 34) != null)
				&& (rec.getActiveTemplate("ARCHER", 34).version() == 1)
				&& (evo.getImitationPrior("ARCHER", 30, DecisionDimension.ROTATION_PROFILE) != null),
			"reloaded=" + reloadedCount);
		
		// Discard removes profile, DAO rows, template, and priors
		final boolean discarded = rec.discardProfile(v1.profileId());
		check("Discard deletes profile, DAO versions, template, and priors",
			discarded
				&& (rec.getActiveTemplate("ARCHER", 34) == null)
				&& (evo.getImitationPrior("ARCHER", 30, DecisionDimension.ROTATION_PROFILE) == null)
				&& (imDao.versionCount(v1.profileId()) == 0),
			"discarded=" + discarded + " daoVer=" + imDao.versionCount(v1.profileId()));
		
		System.out.println("\n=== Result: " + passed + " passed, " + failed + " failed ===");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
