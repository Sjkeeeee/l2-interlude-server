/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.PhantomWorld;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomEpicTactics;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager.ConstantParty;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager.Role;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.managers.RaidBossSpawnManager;
import org.l2jmobius.gameserver.network.enums.ChatType;

/**
 * Phase 5: Constant-Party Raid Boss coordinator with a clean 4-state lifecycle:
 * {@link RaidState#GATHERING} -&gt; {@link RaidState#MARCHING} -&gt; {@link RaidState#ENGAGING} -&gt; {@link RaidState#DISPERSING}.
 * <p>
 * Scans live, stage- and level-appropriate {@link RaidBoss} spawns (never touching GrandBosses in locked quest lairs),
 * matches them to an available Constant Party (&gt;= 4 members with Tank + Healer within {@code bossLevel +- 8}),
 * coordinates authentic LFP/RB shouts via {@link PhantomTuringGuard}, and drives tactical CP combat via {@link PhantomCombatEngine}.
 */
public final class PhantomRaidBossCoordinator
{
	public static final int DEFAULT_MIN_CP_SIZE = 4;
	public static final int DEFAULT_LEVEL_MARGIN = 8;
	public static final long GATHER_DURATION_MS = 22_000L;
	public static final long MARCH_TIMEOUT_MS = 40_000L;
	public static final long ENGAGE_TIMEOUT_MS = 15 * 60_000L;
	public static final long DISPERSE_DURATION_MS = 10_000L;
	public static final double WIPE_ALIVE_THRESHOLD = 0.40;
	
	public enum RaidState
	{
		GATHERING,
		MARCHING,
		ENGAGING,
		DISPERSING
	}
	
	public enum DisperseReason
	{
		NONE,
		BOSS_KILLED,
		WIPE,
		BOSS_STOLEN_OR_UNAVAILABLE,
		TIMEOUT,
		BOSS_UNAVAILABLE
	}
	
	public record BossCandidate(int bossId, String name, int level, int x, int y, int z, boolean grandBoss, boolean sealed)
	{
	}
	
	public record CpSnapshot(int cpId, int leaderId, int mainAssistId, List<Integer> memberIds, int averageLevel, boolean hasTank, boolean hasHealer)
	{
	}
	
	public static final class RaidExpedition
	{
		private final int _expeditionId;
		private final int _cpId;
		private final int _leaderId;
		private final int _mainAssistId;
		private final List<Integer> _memberIds;
		private final BossCandidate _boss;
		private final String _townHub;
		private final long _startedMs;
		private volatile RaidState _state;
		private volatile long _stateEnteredMs;
		private volatile DisperseReason _disperseReason = DisperseReason.NONE;
		private volatile boolean _gatherShoutSent;
		private volatile boolean _victoryRemarkSent;
		private volatile boolean _engagedBoss;
		
		RaidExpedition(int expeditionId, int cpId, int leaderId, int mainAssistId, List<Integer> memberIds, BossCandidate boss, String townHub, long nowMs)
		{
			_expeditionId = expeditionId;
			_cpId = cpId;
			_leaderId = leaderId;
			_mainAssistId = mainAssistId;
			_memberIds = new ArrayList<>(memberIds);
			_boss = boss;
			_townHub = townHub;
			_startedMs = nowMs;
			_state = RaidState.GATHERING;
			_stateEnteredMs = nowMs;
		}
		
		public int getExpeditionId()
		{
			return _expeditionId;
		}
		
		public int getCpId()
		{
			return _cpId;
		}
		
		public int getLeaderId()
		{
			return _leaderId;
		}
		
		public int getMainAssistId()
		{
			return _mainAssistId;
		}
		
		public List<Integer> getMemberIds()
		{
			return Collections.unmodifiableList(_memberIds);
		}
		
		public BossCandidate getBoss()
		{
			return _boss;
		}
		
		public String getTownHub()
		{
			return _townHub;
		}
		
		public long getStartedMs()
		{
			return _startedMs;
		}
		
		public RaidState getState()
		{
			return _state;
		}
		
		public long getStateEnteredMs()
		{
			return _stateEnteredMs;
		}
		
		public DisperseReason getDisperseReason()
		{
			return _disperseReason;
		}
		
		public boolean hasEngagedBoss()
		{
			return _engagedBoss;
		}
		
		public void markEngagedBoss()
		{
			_engagedBoss = true;
		}
		
		void transition(RaidState next, long nowMs)
		{
			_state = next;
			_stateEnteredMs = nowMs;
		}
		
		void beginDisperse(DisperseReason reason, long nowMs)
		{
			_disperseReason = reason;
			transition(RaidState.DISPERSING, nowMs);
		}
	}
	
	private final Map<Integer, RaidExpedition> _expeditionsByCp = new ConcurrentHashMap<>();
	private final Set<Integer> _targetedBossIds = ConcurrentHashMap.newKeySet();
	private final AtomicInteger _nextExpeditionId = new AtomicInteger(1);
	private final AtomicLong _raidsStarted = new AtomicLong();
	private final AtomicLong _raidsSucceeded = new AtomicLong();
	private final AtomicLong _raidsAborted = new AtomicLong();
	private volatile long _lastScanMs;
	
	private PhantomRaidBossCoordinator()
	{
	}
	
	/**
	 * Pure-logic filter selecting stage- and level-appropriate world RaidBoss candidates.
	 * Never selects GrandBosses or sealed bosses.
	 */
	public static List<BossCandidate> filterStageEligibleBosses(Collection<BossCandidate> allBosses, int stageLevelCap, int minLevel, int maxLevel)
	{
		if ((allBosses == null) || allBosses.isEmpty())
		{
			return Collections.emptyList();
		}
		final int effectiveMax = (stageLevelCap > 0) ? Math.min(maxLevel, stageLevelCap + 6) : maxLevel;
		final List<BossCandidate> out = new ArrayList<>();
		for (BossCandidate b : allBosses)
		{
			if ((b == null) || b.grandBoss() || b.sealed())
			{
				continue;
			}
			if ((b.level() >= minLevel) && (b.level() <= effectiveMax))
			{
				out.add(b);
			}
		}
		return out;
	}
	
	/**
	 * Pure-logic selector picking the best available Constant Party for a raid boss:
	 * requires &gt;= {@link #DEFAULT_MIN_CP_SIZE} members, Tank + Healer, not busy, and average level within {@code bossLevel +- levelMargin}.
	 */
	public static CpSnapshot selectEligibleCp(BossCandidate boss, Collection<CpSnapshot> cps, Set<Integer> busyCpIds, int levelMargin)
	{
		if ((boss == null) || (cps == null) || cps.isEmpty())
		{
			return null;
		}
		CpSnapshot best = null;
		int bestDelta = Integer.MAX_VALUE;
		for (CpSnapshot cp : cps)
		{
			if ((cp == null) || (cp.memberIds().size() < DEFAULT_MIN_CP_SIZE) || !cp.hasTank() || !cp.hasHealer())
			{
				continue;
			}
			if ((busyCpIds != null) && busyCpIds.contains(cp.cpId()))
			{
				continue;
			}
			if (!PhantomEpicTactics.isLevelSafeForEpic(boss.bossId(), cp.averageLevel()))
			{
				continue;
			}
			final int delta = Math.abs(cp.averageLevel() - boss.level());
			if ((delta <= levelMargin) && (delta < bestDelta))
			{
				bestDelta = delta;
				best = cp;
			}
		}
		return best;
	}
	
	/**
	 * Pure-logic state transition evaluator for deterministic unit testing and live supervision.
	 */
	public static RaidState evaluateTransition(RaidExpedition exp, long nowMs, boolean membersGathered, boolean bossAlive, double aliveRatio)
	{
		if (exp == null)
		{
			return null;
		}
		final long elapsed = nowMs - exp.getStateEnteredMs();
		return switch (exp.getState())
		{
			case GATHERING ->
			{
				if (!bossAlive)
				{
					exp.beginDisperse(DisperseReason.BOSS_UNAVAILABLE, nowMs);
					yield RaidState.DISPERSING;
				}
				if (elapsed >= GATHER_DURATION_MS)
				{
					exp.transition(RaidState.MARCHING, nowMs);
					yield RaidState.MARCHING;
				}
				yield RaidState.GATHERING;
			}
			case MARCHING ->
			{
				if (!bossAlive)
				{
					exp.beginDisperse(DisperseReason.BOSS_UNAVAILABLE, nowMs);
					yield RaidState.DISPERSING;
				}
				if (membersGathered)
				{
					exp.markEngagedBoss();
					exp.transition(RaidState.ENGAGING, nowMs);
					yield RaidState.ENGAGING;
				}
				if (elapsed >= MARCH_TIMEOUT_MS)
				{
					exp.transition(RaidState.ENGAGING, nowMs);
					yield RaidState.ENGAGING;
				}
				yield RaidState.MARCHING;
			}
			case ENGAGING ->
			{
				if (membersGathered && bossAlive)
				{
					exp.markEngagedBoss();
				}
				if (!bossAlive)
				{
					// Phase 10: Only attribute BOSS_KILLED if this CP actually gathered & engaged the boss!
					exp.beginDisperse(exp.hasEngagedBoss() ? DisperseReason.BOSS_KILLED : DisperseReason.BOSS_STOLEN_OR_UNAVAILABLE, nowMs);
					yield RaidState.DISPERSING;
				}
				if (aliveRatio < WIPE_ALIVE_THRESHOLD)
				{
					exp.beginDisperse(DisperseReason.WIPE, nowMs);
					yield RaidState.DISPERSING;
				}
				if (elapsed >= ENGAGE_TIMEOUT_MS)
				{
					exp.beginDisperse(DisperseReason.TIMEOUT, nowMs);
					yield RaidState.DISPERSING;
				}
				yield RaidState.ENGAGING;
			}
			case DISPERSING -> RaidState.DISPERSING;
		};
	}
	
	/** Periodic supervisor tick wired into {@link PhantomManager}. */
	public void tick()
	{
		if (!PhantomConfig.RAID_COORD_ENABLED)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		
		// 1. Advance existing expeditions.
		for (RaidExpedition exp : new ArrayList<>(_expeditionsByCp.values()))
		{
			advanceLiveExpedition(exp, now);
		}
		
		// 2. Periodically scan for a new raid expedition if under concurrency cap.
		if ((_expeditionsByCp.size() < PhantomConfig.RAID_COORD_MAX_ACTIVE) && ((now - _lastScanMs) >= (PhantomConfig.RAID_COORD_SCAN_SEC * 1000L)))
		{
			_lastScanMs = now;
			tryLaunchExpedition(now);
		}
	}
	
	private void tryLaunchExpedition(long now)
	{
		final List<BossCandidate> liveBosses = scanLiveRaidBosses();
		final int stageCap = PhantomProgressionEngine.resolveEffectiveLevelCap();
		final List<BossCandidate> eligibleBosses = filterStageEligibleBosses(liveBosses, stageCap, PhantomConfig.RAID_COORD_MIN_LEVEL, PhantomConfig.RAID_COORD_MAX_LEVEL);
		if (eligibleBosses.isEmpty())
		{
			return;
		}
		final List<CpSnapshot> cpSnapshots = buildLiveCpSnapshots();
		Collections.shuffle(eligibleBosses);
		for (BossCandidate boss : eligibleBosses)
		{
			if (_targetedBossIds.contains(boss.bossId()))
			{
				continue;
			}
			final CpSnapshot cp = selectEligibleCp(boss, cpSnapshots, _expeditionsByCp.keySet(), PhantomConfig.RAID_COORD_LEVEL_MARGIN);
			if (cp != null)
			{
				final Player leader = World.getPlayer(cp.leaderId());
				final String townHub = (leader != null) ? PhantomWorld.nearestTown(leader.getRace(), leader.getLevel(), boss.x(), boss.y()) : "giran";
				final RaidExpedition exp = new RaidExpedition(_nextExpeditionId.getAndIncrement(), cp.cpId(), cp.leaderId(), cp.mainAssistId(), cp.memberIds(), boss, townHub, now);
				_expeditionsByCp.put(cp.cpId(), exp);
				_targetedBossIds.add(boss.bossId());
				_raidsStarted.incrementAndGet();
				onEnterGathering(exp, now);
				return;
			}
			// Phase 9: No idle CP matched -> open dynamic role-based LFP recruitment for this Raid Boss.
			if (PhantomConfig.DYNAMIC_LFP_ENABLED && (PhantomPartyRecruiter.getInstance().tryOpenRaidSession(boss) != null))
			{
				return;
			}
		}
	}
	
	/** Phase 9: Lists stage-eligible live World Raid Bosses not currently targeted by an expedition. */
	public List<BossCandidate> findAvailableRaidBossesForLfp()
	{
		final List<BossCandidate> liveBosses = scanLiveRaidBosses();
		final int stageCap = PhantomProgressionEngine.resolveEffectiveLevelCap();
		final List<BossCandidate> eligible = filterStageEligibleBosses(liveBosses, stageCap, PhantomConfig.RAID_COORD_MIN_LEVEL, PhantomConfig.RAID_COORD_MAX_LEVEL);
		final List<BossCandidate> out = new ArrayList<>();
		for (BossCandidate b : eligible)
		{
			if (!_targetedBossIds.contains(b.bossId()))
			{
				out.add(b);
			}
		}
		return out;
	}
	
	/** Phase 9: Launches a Raid Expedition for a dynamically recruited ad-hoc party from {@link PhantomPartyRecruiter}. */
	public RaidExpedition launchAdHocExpedition(int leaderId, List<Integer> memberIds, BossCandidate boss)
	{
		if ((boss == null) || (memberIds == null) || memberIds.isEmpty() || _targetedBossIds.contains(boss.bossId()))
		{
			return null;
		}
		final long now = System.currentTimeMillis();
		final int adHocKey = -_nextExpeditionId.getAndIncrement();
		final Player leader = World.getPlayer(leaderId);
		final String townHub = (leader != null) ? PhantomWorld.nearestTown(leader.getRace(), leader.getLevel(), boss.x(), boss.y()) : "giran";
		final RaidExpedition exp = new RaidExpedition(-adHocKey, adHocKey, leaderId, leaderId, memberIds, boss, townHub, now);
		_expeditionsByCp.put(adHocKey, exp);
		_targetedBossIds.add(boss.bossId());
		_raidsStarted.incrementAndGet();
		onEnterGathering(exp, now);
		return exp;
	}
	
	private void onEnterGathering(RaidExpedition exp, long now)
	{
		if (exp._gatherShoutSent)
		{
			return;
		}
		exp._gatherShoutSent = true;
		final Player leader = World.getPlayer(exp.getLeaderId());
		if ((leader == null) || !leader.isOnline() || !PhantomChat.has("rb_gather"))
		{
			return;
		}
		final String line = PhantomChat.line("rb_gather", PhantomChat.persona(leader), Map.of("boss", exp.getBoss().name(), "level", String.valueOf(exp.getBoss().level())));
		if ((line != null) && !line.isEmpty() && PhantomTuringGuard.getInstance().allowChatLine(line, now))
		{
			PhantomChat.shout(leader, ChatType.SHOUT, line);
		}
	}
	
	private void advanceLiveExpedition(RaidExpedition exp, long now)
	{
		final RaidBoss boss = findLiveBoss(exp.getBoss().bossId());
		final boolean bossAlive = (boss != null) && !boss.isDead() && boss.isSpawned();
		
		final List<Player> members = new ArrayList<>();
		int alive = 0;
		int nearBoss = 0;
		for (int memberId : exp.getMemberIds())
		{
			final Player p = World.getPlayer(memberId);
			if ((p != null) && p.isOnline())
			{
				members.add(p);
				if (!p.isDead())
				{
					alive++;
					if ((boss != null) && (p.calculateDistance2D(boss) <= 750))
					{
						nearBoss++;
					}
				}
			}
		}
		final double aliveRatio = members.isEmpty() ? 0.0 : ((double) alive / members.size());
		final boolean gathered = !members.isEmpty() && (nearBoss >= Math.max(2, (int) Math.ceil(members.size() * 0.6)));
		
		final RaidState before = exp.getState();
		final RaidState after = evaluateTransition(exp, now, gathered, bossAlive, aliveRatio);
		
		if ((before != RaidState.MARCHING) && (after == RaidState.MARCHING) && (boss != null))
		{
			moveCpToApproach(exp, members, boss);
		}
		if ((after == RaidState.ENGAGING) && (boss != null) && bossAlive)
		{
			driveEngagement(exp, members, boss, now);
		}
		if (after == RaidState.DISPERSING)
		{
			if ((exp.getDisperseReason() == DisperseReason.BOSS_KILLED) && !exp._victoryRemarkSent)
			{
				exp._victoryRemarkSent = true;
				_raidsSucceeded.incrementAndGet();
				postVictoryRemark(exp, now);
				PhantomEventDirector.getInstance().notifyRaidBossKilled(exp.getBoss().name(), now);
				if (PhantomConfig.EPISODE_LEARNING_ENABLED && (exp.getBoss() != null))
				{
					final int lvl = exp.getBoss().level();
					final int memberCount = (members != null) ? members.size() : 0;
					final PhantomEpisodeJournal.EpisodeContext rc = new PhantomEpisodeJournal.EpisodeContext(lvl, PhantomLearningEngine.levelBracket(lvl), 0, "PARTY", "C", 8, true, "CP_RAID", Math.max(2, memberCount), "CP_RAID", "RB_" + exp.getBoss().bossId(), exp.getBoss().name(), String.valueOf(exp.getBoss().bossId()), "DIRECT", "RAID", "DAY", memberCount);
					final PhantomEpisodeJournal.EpisodeOutcome ro = new PhantomEpisodeJournal.EpisodeOutcome(lvl * 3000.0, lvl * 900.0, 0, 0, 0, Math.max(1000L, now - exp.getStateEnteredMs()), true, "");
					PhantomEpisodeJournal.getInstance().record(0, PhantomEpisodeJournal.EpisodeType.RAID_ATTEMPT, rc, ro, now);
				}
			}
			else if ((before != RaidState.DISPERSING) && (exp.getDisperseReason() != DisperseReason.BOSS_KILLED))
			{
				_raidsAborted.incrementAndGet();
				if (PhantomConfig.EPISODE_LEARNING_ENABLED && (exp.getBoss() != null))
				{
					final int lvl = exp.getBoss().level();
					final int memberCount = (members != null) ? members.size() : 0;
					final PhantomEpisodeJournal.EpisodeContext rc = new PhantomEpisodeJournal.EpisodeContext(lvl, PhantomLearningEngine.levelBracket(lvl), 0, "PARTY", "C", 6, true, "CP_RAID", Math.max(2, memberCount), "CP_RAID", "RB_" + exp.getBoss().bossId(), exp.getBoss().name(), String.valueOf(exp.getBoss().bossId()), "DIRECT", "RAID", "DAY", memberCount);
					final PhantomEpisodeJournal.EpisodeOutcome ro = new PhantomEpisodeJournal.EpisodeOutcome(0.0, 0.0, 1, 0, 0, Math.max(1000L, now - exp.getStateEnteredMs()), false, "MOB:" + exp.getBoss().bossId());
					PhantomEpisodeJournal.getInstance().record(0, PhantomEpisodeJournal.EpisodeType.RAID_ATTEMPT, rc, ro, now);
				}
			}
			if ((now - exp.getStateEnteredMs()) >= DISPERSE_DURATION_MS)
			{
				_expeditionsByCp.remove(exp.getCpId());
				_targetedBossIds.remove(exp.getBoss().bossId());
			}
		}
	}
	
	/**
	 * Phase 11: Hard invariant guard — AI coordinators may NEVER issue movement, teleport, target,
	 * or combat commands to a live player, even when they belong to a mixed party!
	 */
	public static boolean canAiCommandPlayer(boolean isPhantom, boolean isDead)
	{
		return isPhantom && !isDead;
	}
	
	private void moveCpToApproach(RaidExpedition exp, List<Player> members, RaidBoss boss)
	{
		final Location hubLoc = PhantomConfig.TOWNS.get(exp.getTownHub());
		for (Player p : members)
		{
			if (!canAiCommandPlayer(PhantomManager.isPhantom(p), p.isDead()))
			{
				continue;
			}
			final double dist = p.calculateDistance2D(boss);
			final int ox = Rnd.get(-220, 220);
			final int oy = Rnd.get(-220, 220);
			final Location approach = new Location(boss.getX() + ox, boss.getY() + oy, boss.getZ());
			// Phase 10: No direct blink-teleport onto the Raid Boss!
			// If in a far territory (> 12000), use legitimate Gatekeeper travel to the nearest town hub, then march on foot.
			if ((dist > 12000) && (hubLoc != null) && (p.calculateDistance2D(hubLoc) > 3000))
			{
				final Location gkSpot = new Location(hubLoc.getX() + Rnd.get(-150, 150), hubLoc.getY() + Rnd.get(-150, 150), hubLoc.getZ());
				p.teleToLocation(gkSpot, false);
			}
			p.getAI().setIntentionMoveTo(approach);
		}
	}
	
	private void driveEngagement(RaidExpedition exp, List<Player> members, RaidBoss boss, long now)
	{
		final PhantomManager manager = PhantomManager.getInstance();
		for (Player p : members)
		{
			if (!canAiCommandPlayer(PhantomManager.isPhantom(p), p.isDead()))
			{
				continue;
			}
			final PhantomBrain brain = manager.getBrain(p);
			final PhantomPersona persona = (brain != null) ? brain.getPersona() : PhantomPersona.of(p);
			final var lod = (brain != null) ? brain.getLodTier() : org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier.MICRO;
			if (p.calculateDistance2D(boss) <= 900)
			{
				exp.markEngagedBoss();
			}
			final org.l2jmobius.gameserver.entity.actor.Creature epicTarget = PhantomEpicTactics.resolveTacticalTarget(p, boss);
			p.setTarget(epicTarget);
			PhantomCombatEngine.getInstance().execute(p, epicTarget, persona, lod, false, now);
		}
	}
	
	private void postVictoryRemark(RaidExpedition exp, long now)
	{
		final Player leader = World.getPlayer(exp.getLeaderId());
		if ((leader == null) || !leader.isOnline() || !PhantomChat.has("rb_victory"))
		{
			return;
		}
		final String line = PhantomChat.line("rb_victory", PhantomChat.persona(leader), Map.of("boss", exp.getBoss().name()));
		if ((line != null) && !line.isEmpty() && PhantomTuringGuard.getInstance().allowChatLine(line, now))
		{
			PhantomChat.say(leader, line);
		}
	}
	
	private static List<BossCandidate> scanLiveRaidBosses()
	{
		final Map<Integer, RaidBoss> bosses = RaidBossSpawnManager.getInstance().getBosses();
		if ((bosses == null) || bosses.isEmpty())
		{
			return Collections.emptyList();
		}
		final List<BossCandidate> out = new ArrayList<>();
		for (RaidBoss boss : bosses.values())
		{
			if ((boss == null) || boss.isDead() || !boss.isSpawned())
			{
				continue;
			}
			final boolean isGrand = org.l2jmobius.gameserver.managers.GrandBossManager.getInstance().getBoss(boss.getId()) != null;
			final boolean sealed = ServerStage.enabled() && (ServerStage.isBossSealed(boss) || (ServerStage.isLocationClosed(boss.getX(), boss.getY(), boss.getZ()) != null));
			out.add(new BossCandidate(boss.getId(), boss.getName(), boss.getLevel(), boss.getX(), boss.getY(), boss.getZ(), isGrand, sealed));
		}
		return out;
	}
	
	private static RaidBoss findLiveBoss(int bossId)
	{
		final Map<Integer, RaidBoss> bosses = RaidBossSpawnManager.getInstance().getBosses();
		return (bosses == null) ? null : bosses.get(bossId);
	}
	
	private static List<CpSnapshot> buildLiveCpSnapshots()
	{
		final Collection<ConstantParty> cps = PhantomConstantPartyManager.getInstance().getActiveConstantParties();
		if (cps.isEmpty())
		{
			return Collections.emptyList();
		}
		final List<CpSnapshot> out = new ArrayList<>();
		for (ConstantParty cp : cps)
		{
			final List<Integer> memberIds = new ArrayList<>();
			int levelSum = 0;
			boolean hasTank = false;
			boolean hasHealer = false;
			for (int id : cp.getMemberIds())
			{
				final Player p = World.getPlayer(id);
				if ((p != null) && p.isOnline() && !p.isDead())
				{
					memberIds.add(id);
					levelSum += p.getLevel();
					final Role role = PhantomConstantPartyManager.classifyRole(p.getPlayerClass());
					if (role == Role.TANK)
					{
						hasTank = true;
					}
					else if (role == Role.HEALER)
					{
						hasHealer = true;
					}
				}
			}
			if (memberIds.size() >= DEFAULT_MIN_CP_SIZE)
			{
				out.add(new CpSnapshot(cp.getCpId(), cp.getLeaderId(), cp.getMainAssistId(), memberIds, levelSum / memberIds.size(), hasTank, hasHealer));
			}
		}
		return out;
	}
	
	// --- Test & inspection helpers ---
	
	public RaidExpedition createExpeditionForTest(int cpId, int leaderId, int mainAssistId, List<Integer> memberIds, BossCandidate boss, String townHub, long nowMs)
	{
		final RaidExpedition exp = new RaidExpedition(_nextExpeditionId.getAndIncrement(), cpId, leaderId, mainAssistId, memberIds, boss, townHub, nowMs);
		_expeditionsByCp.put(cpId, exp);
		_targetedBossIds.add(boss.bossId());
		_raidsStarted.incrementAndGet();
		return exp;
	}
	
	public int getActiveExpeditionCount()
	{
		return _expeditionsByCp.size();
	}
	
	public Collection<RaidExpedition> getActiveExpeditions()
	{
		return Collections.unmodifiableCollection(_expeditionsByCp.values());
	}
	
	public boolean isCpOnRaid(int cpId)
	{
		return _expeditionsByCp.containsKey(cpId);
	}
	
	public long getRaidsStarted()
	{
		return _raidsStarted.get();
	}
	
	public long getRaidsSucceeded()
	{
		return _raidsSucceeded.get();
	}
	
	public long getRaidsAborted()
	{
		return _raidsAborted.get();
	}
	
	public void clear()
	{
		_expeditionsByCp.clear();
		_targetedBossIds.clear();
		_raidsStarted.set(0);
		_raidsSucceeded.set(0);
		_raidsAborted.set(0);
		_lastScanMs = 0L;
	}
	
	public String stats()
	{
		return "rbcoord[active=" + _expeditionsByCp.size() + " started=" + _raidsStarted.get() + " killed=" + _raidsSucceeded.get() + " aborted=" + _raidsAborted.get() + "]";
	}
	
	public static PhantomRaidBossCoordinator getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomRaidBossCoordinator INSTANCE = new PhantomRaidBossCoordinator();
	}
}
