/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Phase 9: Authentic Interlude Destroyer/Titan & Warlord/Dreadnought AoE train ("парики") farming engine.
 * <p>
 * Drives the full 5-state train lifecycle in Catacombs/Necropolises and AoE hunting spots:
 * <ol>
 * <li>{@link TrainState#PULLING}: sweeps nearby non-boss, non-raid mobs (4-8 adaptive via {@link PhantomLearningEngine})
 * using {@code Provoke} (Warlord) or body-pull/quick hits (Destroyer) while strictly skipping any mob engaged by a live player (anti-KS).</li>
 * <li>{@link TrainState#CORNERING}: leads the pulled pack to a wall/corner anchor so mobs stack cleanly in front arc for polearm cleave.</li>
 * <li>{@link TrainState#LIMIT_PREP} (Destroyer/Titan only): holds off early heals while dipping into the authentic limit window
 * ({@code <= 30%} HP, or up to {@code 35%} if {@link PhantomLearningEngine} raised survival thresholds after train deaths),
 * pops {@code Frenzy} (176) / {@code Zealot} (420) / {@code Guts} (139) + {@code Rage} (94), then transitions to {@link TrainState#AOE_BURN}.</li>
 * <li>{@link TrainState#AOE_BURN}: burns stacked mobs with polearm swings + AoE skills ({@code Whirlwind} 36, {@code Thunder Storm} 48,
 * {@code Shock Blast} 361, {@code Earthquake} 347) and emergency {@code Revival} (181) / {@code Battle Roar} (121).</li>
 * <li>{@link TrainState#LOOT_REST}: finishes looting, lets healers top off, and feeds train results into {@link PhantomLearningEngine}
 * so bots shrink pull size after deaths and grow pull size after smooth clears.</li>
 * </ol>
 */
public final class PhantomTrainFarmer
{
	// Authentic Interlude skill IDs (verified against server XML)
	public static final int SKILL_WHIRLWIND = 36;
	public static final int SKILL_THUNDER_STORM = 48;
	public static final int SKILL_RAGE = 94;
	public static final int SKILL_BATTLE_ROAR = 121;
	public static final int SKILL_GUTS = 139;
	public static final int SKILL_FRENZY = 176;
	public static final int SKILL_REVIVAL = 181;
	public static final int SKILL_PROVOKE = 286;
	public static final int SKILL_CRUSH_OF_DOOM = 315;
	public static final int SKILL_EARTHQUAKE = 347;
	public static final int SKILL_SHOCK_BLAST = 361;
	public static final int SKILL_ARMOR_CRUSH = 362;
	public static final int SKILL_ZEALOT = 420;
	
	/** Emergency HP floor during LIMIT_PREP: healers may NOT heal above this, but MUST save at/below it. */
	public static final double LIMIT_PREP_EMERGENCY_HP_PCT = 16.0;
	public static final int MIN_TRAIN_PULL_SIZE = 3;
	public static final int MAX_TRAIN_PULL_SIZE_CAP = 10;
	public static final int PULL_SCAN_RADIUS = 800;
	public static final int CORNER_ARRIVAL_DIST = 150;
	
	public static final long PULL_TIMEOUT_MS = 12_000L;
	public static final long CORNER_TIMEOUT_MS = 6_000L;
	public static final long LIMIT_PREP_TIMEOUT_MS = 10_000L;
	public static final long AOE_BURN_TIMEOUT_MS = 35_000L;
	public static final long LOOT_REST_DURATION_MS = 4_000L;
	
	public enum TrainState
	{
		PULLING,
		CORNERING,
		LIMIT_PREP,
		AOE_BURN,
		LOOT_REST
	}
	
	public static final class TrainSession
	{
		private final int _phantomId;
		private final String _archetype;
		private final boolean _destroyer;
		private final int _targetPullSize;
		private final Location _cornerAnchor;
		private final long _startedMs;
		private final Set<Integer> _pulledMobIds = ConcurrentHashMap.newKeySet();
		private volatile TrainState _state;
		private volatile long _stateEnteredMs;
		private volatile int _mobsCleared;
		private volatile boolean _limitsPopped;
		
		public TrainSession(int phantomId, String archetype, boolean destroyer, int targetPullSize, Location cornerAnchor, long nowMs)
		{
			_phantomId = phantomId;
			_archetype = archetype;
			_destroyer = destroyer;
			_targetPullSize = Math.max(MIN_TRAIN_PULL_SIZE, Math.min(MAX_TRAIN_PULL_SIZE_CAP, targetPullSize));
			_cornerAnchor = cornerAnchor;
			_startedMs = nowMs;
			_state = TrainState.PULLING;
			_stateEnteredMs = nowMs;
		}
		
		public int getPhantomId()
		{
			return _phantomId;
		}
		
		public String getArchetype()
		{
			return _archetype;
		}
		
		public boolean isDestroyer()
		{
			return _destroyer;
		}
		
		public int getTargetPullSize()
		{
			return _targetPullSize;
		}
		
		public Location getCornerAnchor()
		{
			return _cornerAnchor;
		}
		
		public long getStartedMs()
		{
			return _startedMs;
		}
		
		public Set<Integer> getPulledMobIds()
		{
			return Collections.unmodifiableSet(_pulledMobIds);
		}
		
		public boolean addPulledMob(int mobObjectId)
		{
			return _pulledMobIds.add(mobObjectId);
		}
		
		public int pulledCount()
		{
			return _pulledMobIds.size();
		}
		
		public TrainState getState()
		{
			return _state;
		}
		
		public long getStateEnteredMs()
		{
			return _stateEnteredMs;
		}
		
		public int getMobsCleared()
		{
			return _mobsCleared;
		}
		
		public void setMobsCleared(int count)
		{
			_mobsCleared = Math.max(0, count);
		}
		
		public boolean isLimitsPopped()
		{
			return _limitsPopped;
		}
		
		public void markLimitsPopped()
		{
			_limitsPopped = true;
		}
		
		public void transition(TrainState next, long nowMs)
		{
			_state = next;
			_stateEnteredMs = nowMs;
		}
	}
	
	private final Map<Integer, TrainSession> _sessions = new ConcurrentHashMap<>();
	
	public final AtomicLong trainsStarted = new AtomicLong();
	public final AtomicLong trainsCleared = new AtomicLong();
	public final AtomicLong trainsAborted = new AtomicLong();
	public final AtomicLong mobsPulled = new AtomicLong();
	
	private PhantomTrainFarmer()
	{
	}
	
	/** @return {@code true} if the class is an Interlude Destroyer/Titan or Warlord/Dreadnought train farmer. */
	public static boolean isTrainEligible(PlayerClass cls)
	{
		return isDestroyerClass(cls) || isWarlordClass(cls);
	}
	
	public static boolean isDestroyerClass(PlayerClass cls)
	{
		return (cls == PlayerClass.ORC_RAIDER) || (cls == PlayerClass.DESTROYER) || (cls == PlayerClass.TITAN);
	}
	
	public static boolean isWarlordClass(PlayerClass cls)
	{
		return (cls == PlayerClass.WARLORD) || (cls == PlayerClass.DREADNOUGHT);
	}
	
	public static String resolveTrainArchetype(PlayerClass cls)
	{
		return isDestroyerClass(cls) ? "DESTROYER" : "WARLORD";
	}
	
	/**
	 * Pure anti-KS predicate for train pulling (testable without live server).
	 * Rejects mobs that are dead, raid/minion, already targeting a live player or outsider, or claimed by another phantom.
	 */
	public static boolean isMobEligibleForTrain(boolean alive, boolean isRaidOrMinion, boolean targetable, int mobTargetObjectId, boolean mobTargetIsLivePlayer, int phantomId, Set<Integer> partyMemberIds, boolean claimedByOther)
	{
		if (!alive || isRaidOrMinion || !targetable || claimedByOther)
		{
			return false;
		}
		if (mobTargetIsLivePlayer && ((partyMemberIds == null) || !partyMemberIds.contains(mobTargetObjectId)))
		{
			return false;
		}
		if ((mobTargetObjectId != 0) && (mobTargetObjectId != phantomId) && ((partyMemberIds == null) || !partyMemberIds.contains(mobTargetObjectId)))
		{
			return false;
		}
		return true;
	}
	
	/**
	 * Pure 5-state train transition evaluator (deterministic & unit-testable).
	 * @return next {@link TrainState}, or {@code null} when the train session has completed {@code LOOT_REST} or should abort.
	 */
	public static TrainState evaluateNextState(TrainSession session, long nowMs, int alivePulledCount, boolean atCorner, double hpPercent, boolean hasLimitSkillReady, double limitPrepThresholdPct)
	{
		final long elapsed = nowMs - session.getStateEnteredMs();
		return switch (session.getState())
		{
			case PULLING ->
			{
				if (session.pulledCount() >= session.getTargetPullSize())
				{
					yield TrainState.CORNERING;
				}
				if (elapsed >= PULL_TIMEOUT_MS)
				{
					yield (alivePulledCount >= 2) ? TrainState.CORNERING : null;
				}
				yield TrainState.PULLING;
			}
			case CORNERING ->
			{
				if (alivePulledCount <= 0)
				{
					yield TrainState.LOOT_REST;
				}
				if (atCorner || (elapsed >= CORNER_TIMEOUT_MS))
				{
					if (session.isDestroyer() && hasLimitSkillReady && !session.isLimitsPopped())
					{
						yield TrainState.LIMIT_PREP;
					}
					yield TrainState.AOE_BURN;
				}
				yield TrainState.CORNERING;
			}
			case LIMIT_PREP ->
			{
				if (alivePulledCount <= 0)
				{
					yield TrainState.LOOT_REST;
				}
				if (session.isLimitsPopped() || (hpPercent <= limitPrepThresholdPct) || (elapsed >= LIMIT_PREP_TIMEOUT_MS))
				{
					yield TrainState.AOE_BURN;
				}
				yield TrainState.LIMIT_PREP;
			}
			case AOE_BURN ->
			{
				if ((alivePulledCount <= 0) || (elapsed >= AOE_BURN_TIMEOUT_MS))
				{
					yield TrainState.LOOT_REST;
				}
				yield TrainState.AOE_BURN;
			}
			case LOOT_REST ->
			{
				if ((elapsed >= LOOT_REST_DURATION_MS) || (hpPercent >= 82.0))
				{
					yield null; // finished
				}
				yield TrainState.LOOT_REST;
			}
		};
	}
	
	/**
	 * Healer coordination hook: returns {@code true} when a Destroyer/Titan is intentionally dipping HP in {@link TrainState#LIMIT_PREP}
	 * to activate {@code Frenzy} / {@code Zealot} / {@code Guts}, so party healers do NOT sabotage limits with premature heals.
	 * Always returns {@code false} if HP drops to or below {@link #LIMIT_PREP_EMERGENCY_HP_PCT} (16%) so healers save the Destroyer!
	 */
	public boolean shouldHoldHealForLimitPrep(Player target)
	{
		if ((target == null) || target.isDead() || (target.getMaxHp() <= 0))
		{
			return false;
		}
		final double hpPct = (target.getCurrentHp() * 100.0) / target.getMaxHp();
		return shouldHoldHealForLimitPrep(target.getObjectId(), hpPct);
	}
	
	/** Pure overload for testing and numeric checks. */
	public boolean shouldHoldHealForLimitPrep(int phantomObjectId, double hpPercent)
	{
		if (!PhantomConfig.TRAIN_FARMING_ENABLED)
		{
			return false;
		}
		final TrainSession session = _sessions.get(phantomObjectId);
		if ((session == null) || !session.isDestroyer() || (session.getState() != TrainState.LIMIT_PREP) || session.isLimitsPopped())
		{
			return false;
		}
		return hpPercent > LIMIT_PREP_EMERGENCY_HP_PCT;
	}
	
	/** Starts or retrieves a train session (also usable directly in tests). */
	public TrainSession startSession(int phantomId, PlayerClass cls, Location cornerAnchor, long nowMs)
	{
		final String arch = resolveTrainArchetype(cls);
		final int targetSize = PhantomLearningEngine.getInstance().getRecommendedTrainSize(arch, PhantomConfig.TRAIN_MAX_PULL_SIZE);
		final TrainSession session = new TrainSession(phantomId, arch, isDestroyerClass(cls), targetSize, cornerAnchor, nowMs);
		_sessions.put(phantomId, session);
		trainsStarted.incrementAndGet();
		return session;
	}
	
	public TrainSession getSession(int phantomId)
	{
		return _sessions.get(phantomId);
	}
	
	/**
	 * Live world train tick called from {@link org.l2jmobius.gameserver.custom.phantom.PhantomBrain} for eligible classes.
	 * @return {@code true} if the train engine handled this tick; {@code false} to fall back to normal single-target hunting.
	 */
	public boolean tickTrain(Player phantom, Location spotAnchor, long now)
	{
		if (!PhantomConfig.TRAIN_FARMING_ENABLED || (phantom == null) || phantom.isDead() || !isTrainEligible(phantom.getPlayerClass()))
		{
			return false;
		}
		if (phantom.getLevel() < 20)
		{
			return false;
		}
		
		TrainSession session = _sessions.get(phantom.getObjectId());
		if (session == null)
		{
			// Only start a train if at least 3 eligible mobs are within pull range.
			final List<Monster> candidates = scanEligibleMobs(phantom, PULL_SCAN_RADIUS);
			if (candidates.size() < MIN_TRAIN_PULL_SIZE)
			{
				return false;
			}
			final Location corner = computeCornerAnchor(phantom, spotAnchor);
			session = startSession(phantom.getObjectId(), phantom.getPlayerClass(), corner, now);
		}
		
		final List<Monster> alivePulled = resolveAlivePulledMobs(phantom, session);
		final double hpPct = (phantom.getMaxHp() > 0) ? ((phantom.getCurrentHp() * 100.0) / phantom.getMaxHp()) : 100.0;
		final boolean atCorner = (session.getCornerAnchor() == null) || (phantom.calculateDistance2D(session.getCornerAnchor()) <= CORNER_ARRIVAL_DIST);
		final boolean hasLimitReady = hasLimitSkillReady(phantom);
		final double limitThreshold = PhantomLearningEngine.getInstance().getLimitPrepHpThresholdPct(session.getArchetype());
		
		final TrainState prev = session.getState();
		final TrainState next = evaluateNextState(session, now, alivePulled.size(), atCorner, hpPct, hasLimitReady, limitThreshold);
		
		if (next == null)
		{
			// Session completed or aborted.
			_sessions.remove(phantom.getObjectId());
			final long durationMs = Math.max(1L, now - session.getStartedMs());
			if (prev == TrainState.LOOT_REST)
			{
				final int cleared = Math.max(session.getMobsCleared(), session.pulledCount());
				trainsCleared.incrementAndGet();
				PhantomLearningEngine.getInstance().recordTrainOutcome(session.getArchetype(), session.getTargetPullSize(), cleared, durationMs, false);
			}
			else
			{
				trainsAborted.incrementAndGet();
			}
			return false;
		}
		
		if (next != prev)
		{
			if ((prev == TrainState.LIMIT_PREP) && (next == TrainState.AOE_BURN) && !session.isLimitsPopped())
			{
				popDestroyerLimits(phantom, session);
			}
			session.transition(next, now);
		}
		
		switch (session.getState())
		{
			case PULLING -> executePulling(phantom, session);
			case CORNERING -> executeCornering(phantom, session);
			case LIMIT_PREP -> executeLimitPrep(phantom, session, hpPct, limitThreshold);
			case AOE_BURN -> executeAoeBurn(phantom, session, alivePulled, hpPct);
			case LOOT_REST -> executeLootRest(phantom);
		}
		return true;
	}
	
	/** Called when a phantom dies so any active train is aborted and recorded as a learning mistake. */
	public void onPhantomDeath(Player phantom)
	{
		if (phantom == null)
		{
			return;
		}
		final TrainSession session = _sessions.remove(phantom.getObjectId());
		if (session != null)
		{
			trainsAborted.incrementAndGet();
			final long durationMs = Math.max(1L, System.currentTimeMillis() - session.getStartedMs());
			PhantomLearningEngine.getInstance().recordTrainOutcome(session.getArchetype(), session.getTargetPullSize(), session.getMobsCleared(), durationMs, true);
		}
	}
	
	public void completeSessionForTest(int phantomId, int mobsCleared, long durationMs, boolean died)
	{
		final TrainSession session = _sessions.remove(phantomId);
		if (session == null)
		{
			return;
		}
		if (died)
		{
			trainsAborted.incrementAndGet();
		}
		else
		{
			trainsCleared.incrementAndGet();
		}
		PhantomLearningEngine.getInstance().recordTrainOutcome(session.getArchetype(), session.getTargetPullSize(), mobsCleared, durationMs, died);
	}
	
	private void executePulling(Player phantom, TrainSession session)
	{
		final List<Monster> candidates = scanEligibleMobs(phantom, PULL_SCAN_RADIUS);
		// Warlord uses Provoke (286) to pull room packs quickly.
		if (!session.isDestroyer())
		{
			final Skill provoke = phantom.getKnownSkill(SKILL_PROVOKE);
			if ((provoke != null) && !phantom.isSkillDisabled(provoke) && !phantom.isCastingNow() && !candidates.isEmpty())
			{
				phantom.setTarget(candidates.get(0));
				phantom.useMagic(provoke, false, false);
				for (Monster m : candidates)
				{
					if (session.pulledCount() >= session.getTargetPullSize())
					{
						break;
					}
					if ((phantom.calculateDistance2D(m) <= 600) && session.addPulledMob(m.getObjectId()))
					{
						mobsPulled.incrementAndGet();
					}
				}
				return;
			}
		}
		// Tag next untagged mob by quick hit / body-pull.
		for (Monster m : candidates)
		{
			if (session.pulledCount() >= session.getTargetPullSize())
			{
				break;
			}
			if (!session.getPulledMobIds().contains(m.getObjectId()))
			{
				if (session.addPulledMob(m.getObjectId()))
				{
					mobsPulled.incrementAndGet();
				}
				phantom.setTarget(m);
				phantom.getAI().setIntentionAttack(m);
				return;
			}
		}
	}
	
	private void executeCornering(Player phantom, TrainSession session)
	{
		final Location corner = session.getCornerAnchor();
		if ((corner != null) && (phantom.calculateDistance2D(corner) > CORNER_ARRIVAL_DIST))
		{
			phantom.getAI().setIntentionMoveTo(corner);
		}
	}
	
	private void executeLimitPrep(Player phantom, TrainSession session, double hpPct, double limitThreshold)
	{
		// Stand at corner absorbing hits until HP reaches limit window, then immediately pop Frenzy/Zealot/Guts + Rage.
		if (hpPct <= limitThreshold)
		{
			popDestroyerLimits(phantom, session);
			session.transition(TrainState.AOE_BURN, System.currentTimeMillis());
		}
	}
	
	private void popDestroyerLimits(Player phantom, TrainSession session)
	{
		session.markLimitsPopped();
		if (phantom.isCastingNow())
		{
			return;
		}
		// Pop Frenzy (176), Zealot (420), or Guts (139), plus Rage (94) if ready.
		if (!CombatHelpers.castFirstOnSelf(phantom, SKILL_FRENZY, SKILL_ZEALOT, SKILL_GUTS))
		{
			CombatHelpers.castFirstOnSelf(phantom, SKILL_RAGE);
		}
	}
	
	private void executeAoeBurn(Player phantom, TrainSession session, List<Monster> alivePulled, double hpPct)
	{
		if (alivePulled.isEmpty())
		{
			return;
		}
		// Emergency survival inside AoE burn.
		if ((hpPct < 22.0) && !phantom.isCastingNow())
		{
			if (CombatHelpers.castFirstOnSelf(phantom, SKILL_REVIVAL, SKILL_BATTLE_ROAR, SKILL_GUTS))
			{
				return;
			}
		}
		// Pick closest alive mob in the stacked train.
		Monster nearest = alivePulled.get(0);
		double bestDist = phantom.calculateDistance2D(nearest);
		for (int i = 1; i < alivePulled.size(); i++)
		{
			final Monster m = alivePulled.get(i);
			final double d = phantom.calculateDistance2D(m);
			if (d < bestDist)
			{
				bestDist = d;
				nearest = m;
			}
		}
		phantom.setTarget(nearest);
		if (!phantom.isCastingNow())
		{
			if (session.isDestroyer())
			{
				// Pop Rage if not active, then AoE / heavy polearm skills.
				if (CombatHelpers.castFirstOnTarget(phantom, nearest, SKILL_EARTHQUAKE, SKILL_WHIRLWIND, SKILL_CRUSH_OF_DOOM, SKILL_ARMOR_CRUSH))
				{
					return;
				}
			}
			else
			{
				if (CombatHelpers.castFirstOnTarget(phantom, nearest, SKILL_WHIRLWIND, SKILL_THUNDER_STORM, SKILL_SHOCK_BLAST))
				{
					return;
				}
			}
		}
		phantom.getAI().setIntentionAttack(nearest);
	}
	
	private void executeLootRest(Player phantom)
	{
		// Stand/recover briefly so party healers can top off and loot completes cleanly.
		if (!phantom.isInCombat() && !phantom.isSitting() && (phantom.getCurrentHp() < (phantom.getMaxHp() * 0.70)))
		{
			phantom.sitDown();
		}
	}
	
	private boolean hasLimitSkillReady(Player phantom)
	{
		for (int id : new int[] { SKILL_FRENZY, SKILL_ZEALOT, SKILL_GUTS })
		{
			final Skill sk = phantom.getKnownSkill(id);
			if ((sk != null) && !phantom.isSkillDisabled(sk))
			{
				return true;
			}
		}
		return false;
	}
	
	private List<Monster> scanEligibleMobs(Player phantom, int radius)
	{
		final Set<Integer> partyIds = partyMemberIds(phantom);
		final int minLv = Math.max(1, phantom.getLevel() - PhantomConfig.FARM_LEVEL_BELOW);
		final int maxLv = phantom.getLevel() + PhantomConfig.FARM_LEVEL_ABOVE;
		final List<Monster> out = new ArrayList<>();
		for (Monster mob : World.getVisibleObjectsInRange(phantom, Monster.class, radius))
		{
			if ((mob.getLevel() < minLv) || (mob.getLevel() > maxLv))
			{
				continue;
			}
			final Creature target = (mob.getTarget() instanceof Creature c) ? c : null;
			final int targetObjId = (target != null) ? target.getObjectId() : 0;
			final boolean targetIsLive = (target instanceof Player tp) && !PhantomManager.getInstance().isPhantom(tp);
			final boolean claimed = PhantomManager.getInstance().isClaimedByOther(mob, phantom);
			if (isMobEligibleForTrain(!mob.isDead() && mob.isSpawned(), mob.isRaid() || mob.isRaidMinion(), mob.isTargetable() && mob.isAutoAttackable(phantom), targetObjId, targetIsLive, phantom.getObjectId(), partyIds, claimed))
			{
				out.add(mob);
			}
		}
		return out;
	}
	
	private List<Monster> resolveAlivePulledMobs(Player phantom, TrainSession session)
	{
		final List<Monster> alive = new ArrayList<>();
		int deadCount = 0;
		for (int mobId : session.getPulledMobIds())
		{
			final var obj = World.findObject(mobId);
			if (obj instanceof Monster mob)
			{
				if (!mob.isDead() && mob.isSpawned() && (phantom.calculateDistance2D(mob) <= 1400))
				{
					alive.add(mob);
				}
				else
				{
					deadCount++;
				}
			}
			else
			{
				deadCount++;
			}
		}
		if (deadCount > session.getMobsCleared())
		{
			session.setMobsCleared(deadCount);
		}
		return alive;
	}
	
	private static Set<Integer> partyMemberIds(Player phantom)
	{
		final Party party = phantom.getParty();
		if (party == null)
		{
			return Collections.singleton(phantom.getObjectId());
		}
		final Set<Integer> ids = ConcurrentHashMap.newKeySet();
		for (Player m : party.getMembers())
		{
			ids.add(m.getObjectId());
		}
		return ids;
	}
	
	private static Location computeCornerAnchor(Player phantom, Location spotAnchor)
	{
		final Location base = (spotAnchor != null) ? spotAnchor : phantom.getLocation();
		// Pick an offset point 220..360 units from center so pulled mobs stack in a tight front arc.
		for (int attempt = 0; attempt < 6; attempt++)
		{
			final double angle = Rnd.nextDouble() * Math.PI * 2.0;
			final int dist = 220 + Rnd.get(140);
			final Location candidate = new Location(base.getX() + (int) (Math.cos(angle) * dist), base.getY() + (int) (Math.sin(angle) * dist), base.getZ());
			if (PhantomSpots.pointOpen(candidate))
			{
				return candidate;
			}
		}
		return base;
	}
	
	public int getActiveCount()
	{
		return _sessions.size();
	}
	
	public String stats()
	{
		return "trains[active=" + _sessions.size()
			+ " started=" + trainsStarted.get()
			+ " cleared=" + trainsCleared.get()
			+ " aborted=" + trainsAborted.get()
			+ " mobsPulled=" + mobsPulled.get() + "]";
	}
	
	public void clear()
	{
		_sessions.clear();
		trainsStarted.set(0);
		trainsCleared.set(0);
		trainsAborted.set(0);
		mobsPulled.set(0);
	}
	
	public static PhantomTrainFarmer getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomTrainFarmer INSTANCE = new PhantomTrainFarmer();
	}
}
