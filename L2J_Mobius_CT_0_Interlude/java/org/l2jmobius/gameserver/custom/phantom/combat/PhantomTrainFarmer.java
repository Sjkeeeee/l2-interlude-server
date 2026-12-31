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
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainEvidence.End;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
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
	public static final long AOE_BURN_TIMEOUT_MS = 90_000L;
	public static final long LOOT_REST_DURATION_MS = 4_000L;
	private static final long DEATH_EVENT_SETTLE_MS = 500L;
	
	/** Authentic Interlude HP threshold (<= 30% HP) required to activate Frenzy, Guts, or Zealot. */
	public static final double LIMIT_SKILL_MAX_HP_PCT = 30.0;
	
	public enum HealerTrainAction
	{
		HOLD_FOR_LIMITS,
		EMERGENCY_HEAL,
		MAINTAIN_BAND,
		NORMAL_HEAL
	}
	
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
		private final PhantomTrainEvidence _evidence = new PhantomTrainEvidence();
		private volatile Player _owner;
		private Party _party;
		private Player _partyLeader;
		private Set<Integer> _members = Set.of();
		private long _emptySince = -1;
		private final Set<Integer> _pulledMobIds = ConcurrentHashMap.newKeySet();
		private final Set<Integer> _killedMobIds = ConcurrentHashMap.newKeySet();
		private volatile TrainState _state;
		private volatile long _stateEnteredMs;
		private volatile int _mobsCleared;
		private volatile boolean _limitsPopped;
		private volatile boolean _timedOut;
		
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
			return (_owner == null) ? Collections.unmodifiableSet(_pulledMobIds) : _evidence.pulledIds();
		}
		
		public boolean addPulledMob(int mobObjectId)
		{
			return _pulledMobIds.add(mobObjectId);
		}
		
		public int pulledCount()
		{
			return getPulledMobIds().size();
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
			return (_owner == null) ? Math.max(_mobsCleared, _killedMobIds.size()) : _evidence.partyKills();
		}
		
		public void setMobsCleared(int count)
		{
			_mobsCleared = Math.max(0, count);
		}
		
		/** Phase 11: Records a confirmed mob death (never inferred from distance or timeout). */
		public boolean recordMobKilled(int mobObjectId)
		{
			final boolean added = _killedMobIds.add(mobObjectId);
			if (_killedMobIds.size() > _mobsCleared)
			{
				_mobsCleared = _killedMobIds.size();
			}
			return added;
		}
		
		public int confirmedKillCount()
		{
			return (_owner == null) ? _killedMobIds.size() : _evidence.partyKills();
		}
		
		public PhantomTrainEvidence.Result result()
		{
			return _evidence.result();
		}

		private void bind(Player actor)
		{
			_party = actor.getParty();
			_partyLeader = (_party == null) ? null : _party.getLeader();
			_members = Set.copyOf(partyMemberIds(actor));
			_owner = actor;
		}

		private boolean isParticipant(Player actor)
		{
			return (actor != null) && _members.contains(actor.getObjectId()) && (actor.getParty() == _party)
				&& ((_party == null) ? (actor == _owner) : _party.containsPlayer(actor));
		}

		private End participantIssue(Player actor)
		{
			if ((actor.getParty() != _party) || !partyMemberIds(actor).equals(_members)
				|| ((_party != null) && (_party.getLeader() != _partyLeader)))
			{
				return End.PARTY_CHANGED;
			}
			if ((_party != null) && _party.getMembers().stream().anyMatch(p -> !p.isOnline()))
			{
				return End.PARTY_CHANGED;
			}
			if ((_party != null) && _party.getMembers().stream().anyMatch(Player::isDead))
			{
				return End.MEMBER_DEATH;
			}
			return null;
		}

		private void watch(Monster mob)
		{
			_evidence.watch(mob.getObjectId(), mob, mob.getSpawnGeneration(), _targetPullSize);
		}

		private boolean waitingForDeathEvent(int alive, long now)
		{
			if ((alive != 0) || _evidence.allPulledKilled())
			{
				_emptySince = -1;
				return false;
			}
			if ((_state != TrainState.CORNERING) && (_state != TrainState.LIMIT_PREP) && (_state != TrainState.AOE_BURN))
			{
				return false;
			}
			if (_emptySince == -1)
			{
				_emptySince = now;
			}
			return now - _emptySince < DEATH_EVENT_SETTLE_MS;
		}

		public boolean isTimedOut()
		{
			return _timedOut;
		}
		
		public void markTimedOut()
		{
			_timedOut = true;
		}
		
		public boolean isLimitsPopped()
		{
			return _limitsPopped;
		}
		
		public void observeLimitEffect(boolean frenzy, boolean guts, boolean zealot)
		{
			_limitsPopped |= frenzy || guts || zealot;
		}
		
		public void transition(TrainState next, long nowMs)
		{
			_state = next;
			_stateEnteredMs = nowMs;
		}
	}
	
	private final Map<Integer, TrainSession> _sessions = new ConcurrentHashMap<>();
	private final Map<Integer, PhantomPsychologyEngine.SetbackDecision> _pendingSetbacks = new ConcurrentHashMap<>();
	
	public final AtomicLong trainsStarted = new AtomicLong();
	public final AtomicLong trainsCleared = new AtomicLong();
	public final AtomicLong trainsAborted = new AtomicLong();
	public final AtomicLong trainsPartial = new AtomicLong();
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
	public static TrainState evaluateNextState(TrainSession session, long nowMs, int alivePulledCount, boolean atCorner, double hpPercent, boolean hasLimitSkillReady)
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
				if ((alivePulledCount >= MIN_TRAIN_PULL_SIZE) && ((hpPercent < 65.0) || (elapsed >= 4_000L)))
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
					yield (session.getMobsCleared() > 0) ? TrainState.LOOT_REST : null;
				}
				// HP permits a cast, but is not evidence that the effect landed.
				if (session.isLimitsPopped() || (hpPercent <= LIMIT_PREP_EMERGENCY_HP_PCT) || (elapsed >= LIMIT_PREP_TIMEOUT_MS))
				{
					yield TrainState.AOE_BURN;
				}
				yield TrainState.LIMIT_PREP;
			}
			case AOE_BURN ->
			{
				if (alivePulledCount <= 0)
				{
					yield (session.getMobsCleared() > 0) ? TrainState.LOOT_REST : null;
				}
				// Phase 11: Timeout with mobs still alive is an ABORT/FAILURE, NEVER a successful LOOT_REST clear!
				if (elapsed >= AOE_BURN_TIMEOUT_MS)
				{
					session.markTimedOut();
					yield null;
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
	/**
	 * Authentic Interlude skill condition check: Frenzy (176), Guts (139), and Zealot (420) may only be
	 * activated by a Destroyer/Titan when current HP is at or below 30%.
	 */
	public static boolean canActivateLimitSkill(int skillId, double hpPercent, boolean isDestroyer)
	{
		if (!isDestroyer)
		{
			return false;
		}
		if ((skillId == SKILL_FRENZY) || (skillId == SKILL_GUTS) || (skillId == SKILL_ZEALOT))
		{
			return hpPercent <= LIMIT_SKILL_MAX_HP_PCT;
		}
		return true;
	}
	
	/** Pure healer HP-band decision for keeping a Destroyer safely in the low-HP limit band. */
	public static HealerTrainAction evaluateHealerBand(TrainState state, double hpPercent, boolean limitsPopped)
	{
		if (hpPercent <= LIMIT_PREP_EMERGENCY_HP_PCT)
		{
			return HealerTrainAction.EMERGENCY_HEAL;
		}
		if ((state == TrainState.LIMIT_PREP) && !limitsPopped)
		{
			return HealerTrainAction.HOLD_FOR_LIMITS;
		}
		if ((state == TrainState.AOE_BURN) && limitsPopped && (hpPercent < 55.0))
		{
			return HealerTrainAction.MAINTAIN_BAND;
		}
		return HealerTrainAction.NORMAL_HEAL;
	}
	
	/** Returns true when active adds exceed train capacity or healer is lost under heavy pressure. */
	public static boolean shouldRetreatFromExcessAdds(int activeAdds, int targetPullSize, double hpPercent, boolean healerAlive)
	{
		final int safeCap = Math.max(MIN_TRAIN_PULL_SIZE, targetPullSize) + 3;
		if (activeAdds > safeCap)
		{
			return true;
		}
		return !healerAlive && (activeAdds >= 3) && (hpPercent < 45.0);
	}
	
	/**
	 * Fair x1 polearm swap: if the Destroyer/Warlord owns a polearm in its real inventory and is not
	 * currently wielding one, equips it for AoE burn. Never creates or grants items.
	 */
	public static boolean equipOwnedPolearmForAoe(Player phantom)
	{
		if ((phantom == null) || (phantom.getInventory() == null))
		{
			return false;
		}
		final var active = phantom.getActiveWeaponItem();
		if ((active != null) && (active.getItemType() == org.l2jmobius.gameserver.entity.item.type.WeaponType.POLE))
		{
			return true;
		}
		for (org.l2jmobius.gameserver.entity.item.instance.Item item : phantom.getInventory().getItems())
		{
			if ((item != null) && (item.getTemplate() instanceof org.l2jmobius.gameserver.entity.item.Weapon w) && (w.getItemType() == org.l2jmobius.gameserver.entity.item.type.WeaponType.POLE))
			{
				phantom.useEquippableItem(item, true);
				return true;
			}
		}
		return false;
	}
	
	public boolean shouldHoldHealForLimitPrep(Player target)
	{
		if ((target == null) || target.isDead() || (target.getMaxHp() <= 0)
			|| (target.getCurrentHp() <= target.getMaxHp() * LIMIT_PREP_EMERGENCY_HP_PCT / 100.0))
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
		return startSession(phantomId, cls, cornerAnchor, nowMs, null);
	}

	private TrainSession startSession(int phantomId, PlayerClass cls, Location cornerAnchor, long nowMs, Player actor)
	{
		final String arch = resolveTrainArchetype(cls);
		int targetSize = PhantomLearningEngine.getInstance().getRecommendedTrainSize(arch, PhantomConfig.TRAIN_MAX_PULL_SIZE);
		if (PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			final int lvl = actor != null ? actor.getLevel() : 52;
			final int evolvedPull = PhantomTacticEvolution.getInstance().choosePullSize(phantomId, arch, lvl, "AOE_TRAIN", MIN_TRAIN_PULL_SIZE, Math.max(MIN_TRAIN_PULL_SIZE, PhantomConfig.TRAIN_MAX_PULL_SIZE), null, nowMs);
			targetSize = (int) Math.round((targetSize + evolvedPull) / 2.0);
		}
		if (PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			final PhantomPsychologyEngine.PsychologyState psych = PhantomPsychologyEngine.getInstance().get(phantomId);
			if (psych != null)
			{
				targetSize += PhantomPsychologyEngine.computePsychPullSizeModifier(psych);
			}
		}
		if ((actor != null) && actor.isIn7sDungeon())
		{
			targetSize = Math.min(targetSize, (actor.getLevel() >= 60) ? MIN_TRAIN_PULL_SIZE : 4);
		}
		targetSize = Math.max(MIN_TRAIN_PULL_SIZE, Math.min(MAX_TRAIN_PULL_SIZE_CAP, targetSize));
		final TrainSession session = new TrainSession(phantomId, arch, isDestroyerClass(cls), targetSize, cornerAnchor, nowMs);
		if (actor != null)
		{
			session.bind(actor);
		}
		final TrainSession current = _sessions.putIfAbsent(phantomId, session);
		if (current != null)
		{
			return current;
		}
		trainsStarted.incrementAndGet();
		return session;
	}
	
	/** Retrieves and clears any pending Phase 12 setback decision (e.g. {@code SWITCH_SPOT} or {@code SEEK_HEALER}) for {@code PhantomBrain}. */
	public PhantomPsychologyEngine.SetbackDecision pollPendingSetbackDecision(int phantomId)
	{
		return _pendingSetbacks.remove(phantomId);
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
			session = startSession(phantom.getObjectId(), phantom.getPlayerClass(), corner, now, phantom);
		}

		final End participantIssue = session.participantIssue(phantom);
		if (participantIssue != null)
		{
			finish(session, participantIssue, now);
			return false;
		}
		final List<Monster> alivePulled = resolveAlivePulledMobs(phantom, session);
		if (session.waitingForDeathEvent(alivePulled.size(), now))
		{
			return true;
		}
		final double hpPct = (phantom.getMaxHp() > 0) ? ((phantom.getCurrentHp() * 100.0) / phantom.getMaxHp()) : 100.0;
		final boolean atCorner = (session.getCornerAnchor() == null) || (phantom.calculateDistance2D(session.getCornerAnchor()) <= CORNER_ARRIVAL_DIST);
		final boolean hasLimitReady = hasLimitSkillReady(phantom);
		final double limitThreshold = PhantomLearningEngine.getInstance().getLimitPrepHpThresholdPct(session.getArchetype());
		
		final TrainState prev = session.getState();
		if (prev == TrainState.LIMIT_PREP)
		{
			session.observeLimitEffect(phantom.isAffectedBySkill(SKILL_FRENZY), phantom.isAffectedBySkill(SKILL_GUTS), phantom.isAffectedBySkill(SKILL_ZEALOT));
		}
		final TrainState next = evaluateNextState(session, now, alivePulled.size(), atCorner, hpPct, hasLimitReady);
		
		if (next == null)
		{
			finish(session, session.isTimedOut() ? End.TIMEOUT : End.NORMAL, now);
			return false;
		}

		if (next != prev)
		{
			session.transition(next, now);
		}
		
		switch (session.getState())
		{
			case PULLING -> executePulling(phantom, session);
			case CORNERING -> executeCornering(phantom, session);
			case LIMIT_PREP -> executeLimitPrep(phantom, hpPct, limitThreshold);
			case AOE_BURN -> executeAoeBurn(phantom, session, alivePulled, hpPct);
			case LOOT_REST -> executeLootRest(phantom);
		}
		return true;
	}
	
	/** Dispatch a successful native death to the session that was watching this exact life. */
	public void onNativeMobDeath(Monster mob, Creature killer)
	{
		if (_sessions.isEmpty())
		{
			return;
		}
		final Player player = (killer == null) ? null : killer.asPlayer();
		for (TrainSession session : _sessions.values())
		{
			if ((session._owner != null) && session._evidence.watched(mob.getObjectId()))
			{
				session._evidence.nativeDeath(mob.getObjectId(), mob, mob.getSpawnGeneration(), session.isParticipant(player));
			}
		}
	}

	private void finish(TrainSession session, End end, long now)
	{
		if (!_sessions.remove(session.getPhantomId(), session))
		{
			return;
		}
		final PhantomTrainEvidence.Result result = session._evidence.finish(end);
		final boolean died = end == End.LEADER_DEATH;
		if (result.fullClear())
		{
			trainsCleared.incrementAndGet();
		}
		else
		{
			trainsAborted.incrementAndGet();
			if (result.killed() > 0)
			{
				trainsPartial.incrementAndGet();
			}
		}
		final long trainDurMs = Math.max(1L, now - session.getStartedMs());
		PhantomLearningEngine.getInstance().recordTrainOutcome(session.getArchetype(), session.getTargetPullSize(),
			result.killed(), trainDurMs, died, !result.fullClear());
		if (PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			final int lvl = session._owner != null ? session._owner.getLevel() : 52;
			final int bracket = PhantomLearningEngine.levelBracket(lvl);
			final double estExpH = (result.killed() * (2200.0 + (lvl * 90.0))) / Math.max(0.01, trainDurMs / 3_600_000.0);
			final double estAdenaH = (result.killed() * (320.0 + (lvl * 15.0))) / Math.max(0.01, trainDurMs / 3_600_000.0);
			final PhantomEpisodeJournal.EpisodeOutcome epOut = new PhantomEpisodeJournal.EpisodeOutcome(estExpH, estAdenaH, died ? 1 : 0, 0, 0, trainDurMs, result.fullClear(), died ? "TRAIN_WIPE" : "");
			final double reward = PhantomTacticEvolution.computeReward(lvl, epOut);
			PhantomTacticEvolution.getInstance().observeDecision(session.getArchetype(), bracket, "AOE_TRAIN", PhantomTacticEvolution.DecisionDimension.PULL_SIZE, String.valueOf(session.getTargetPullSize()), reward, died ? 1 : 0, now);
			PhantomEpisodeJournal.getInstance().recordDimensionAggregate(session.getArchetype(), bracket, "AOE_TRAIN", PhantomTacticEvolution.DecisionDimension.PULL_SIZE.name(), String.valueOf(session.getTargetPullSize()), reward, epOut, now);
		}
		if (PhantomConfig.PSYCHOLOGY_ENABLED && (session._owner != null) && (end != End.RETREAT))
		{
			final PhantomPsychologyEngine pe = PhantomPsychologyEngine.getInstance();
			if (result.fullClear())
			{
				pe.recordTrainClear(session.getPhantomId(), session._owner.getName(), result.killed(), now);
			}
			else
			{
				if (died)
				{
					pe.recordDeath(session.getPhantomId(), session._owner.getName(), true, now);
				}
				else
				{
					pe.recordTrainAbort(session.getPhantomId(), session._owner.getName(), now);
				}
				final var decision = pe.evaluateTrainSetback(pe.get(session.getPhantomId()), session.getTargetPullSize());
				if (decision != null)
				{
					_pendingSetbacks.put(session.getPhantomId(), decision);
				}
			}
		}
	}

	/** External cancellation (for example, lost healer); do not record a death or a clear. */
	public void cancelActiveTrain(int phantomId, long now)
	{
		final TrainSession session = _sessions.get(phantomId);
		if (session != null)
		{
			finish(session, End.RETREAT, now);
		}
	}

	/**
	 * Called after the leader's native death. Return whether this was deliberate limit preparation.
	 */
	public boolean onPhantomDeath(Player phantom)
	{
		final TrainSession session = (phantom == null) ? null : _sessions.get(phantom.getObjectId());
		if (session == null)
		{
			return false;
		}
		final boolean limitPrep = session.isDestroyer() && (session.getState() == TrainState.LIMIT_PREP) && !session.isLimitsPopped();
		finish(session, End.LEADER_DEATH, System.currentTimeMillis());
		return limitPrep;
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
		for (Monster mob : candidates)
		{
			if (session.isParticipant(asPlayer(mob.getMostHated())))
			{
				session.watch(mob);
				observeAggro(session, mob);
			}
		}
		if ((session.pulledCount() >= session.getTargetPullSize()) || phantom.isCastingNow())
		{
			return;
		}
		if (!session.isDestroyer())
		{
			final List<Monster> provokeRangeMobs = scanEligibleMobs(phantom, 950);
			final Skill provoke = phantom.getKnownSkill(SKILL_PROVOKE);
			if ((provoke != null) && !phantom.isSkillDisabled(provoke) && !candidates.isEmpty() && (provokeRangeMobs.size() <= session.getTargetPullSize()))
			{
				final Monster first = candidates.stream().filter(m -> !session._evidence.watched(m.getObjectId())).findFirst().orElse(null);
				if (first != null)
				{
					phantom.setTarget(first);
					if (phantom.useMagic(provoke, false, false))
					{
						session.watch(first);
						for (Monster mob : provokeRangeMobs)
						{
							session.watch(mob);
						}
						return;
					}
				}
			}
		}
		for (Monster mob : candidates)
		{
			if (!session._evidence.watched(mob.getObjectId()))
			{
				session.watch(mob);
				if (org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.getInstance().checkBeforePull(phantom) != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
				{
					return; // never pull unbuffed
				}
				phantom.setTarget(mob);
				phantom.getAI().setIntentionAttack(mob);
				return;
			}
		}
		for (Monster mob : candidates)
		{
			if (!session.isParticipant(asPlayer(mob.getMostHated())))
			{
				phantom.setTarget(mob);
				phantom.getAI().setIntentionAttack(mob);
				return;
			}
		}
	}

	private void observeAggro(TrainSession session, Monster mob)
	{
		if (session.isParticipant(asPlayer(mob.getMostHated()))
			&& session._evidence.confirmAggro(mob.getObjectId(), mob, mob.getSpawnGeneration()))
		{
			mobsPulled.incrementAndGet();
		}
	}

	private static Player asPlayer(Creature creature)
	{
		return (creature == null) ? null : creature.asPlayer();
	}

	private void executeCornering(Player phantom, TrainSession session)
	{
		final Location corner = session.getCornerAnchor();
		if ((corner != null) && (phantom.calculateDistance2D(corner) > CORNER_ARRIVAL_DIST))
		{
			phantom.getAI().setIntentionMoveTo(corner);
		}
	}
	
	/**
	 * Phase 11: Authentic Interlude Destroyer limit selector.
	 * <ul>
	 * <li>All three limit skills ({@code Frenzy}=176, {@code Guts}=139, {@code Zealot}=420) require {@code HP <= 30%}.</li>
	 * <li>{@code Frenzy} (176) and {@code Guts} (139) share {@code abnormalType=PINCH} and replace each other: NEVER cast one while the other is active!</li>
	 * <li>{@code Zealot} (420, {@code PD_UP_SPECIAL}) stacks with {@code Frenzy} (and {@code Guts}).</li>
	 * </ul>
	 * @return the skill ID to cast ({@code 176}, {@code 420}, {@code 139}), or {@code 0} if none should be cast.
	 */
	public static int selectDestroyerLimitSkill(double hpPercent, boolean frenzyActive, boolean gutsActive, boolean zealotActive, boolean frenzyReady, boolean zealotReady, boolean gutsReady, boolean emergencyDefense)
	{
		if (hpPercent > 30.0)
		{
			return 0;
		}
		if (emergencyDefense)
		{
			if (!frenzyActive && !gutsActive && gutsReady)
			{
				return SKILL_GUTS;
			}
			if (!zealotActive && zealotReady)
			{
				return SKILL_ZEALOT;
			}
			return 0;
		}
		// Offensive train burn: Frenzy first (if Guts not active), then stack Zealot, Guts only as fallback when Frenzy unavailable.
		if (!frenzyActive && !gutsActive && frenzyReady)
		{
			return SKILL_FRENZY;
		}
		if (!zealotActive && zealotReady)
		{
			return SKILL_ZEALOT;
		}
		if (!frenzyActive && !gutsActive && !frenzyReady && gutsReady)
		{
			return SKILL_GUTS;
		}
		return 0;
	}
	
	private void executeLimitPrep(Player phantom, double hpPct, double limitThreshold)
	{
		// Stand at corner absorbing hits until HP reaches <= 30% Interlude limit window, then attempt an eligible native limit skill.
		if (hpPct <= Math.min(30.0, limitThreshold))
		{
			tryDestroyerLimits(phantom);
		}
	}
	
	private void tryDestroyerLimits(Player phantom)
	{
		if (phantom.isCastingNow())
		{
			return;
		}
		final double hpPct = (phantom.getMaxHp() > 0) ? ((phantom.getCurrentHp() * 100.0) / phantom.getMaxHp()) : 100.0;
		final Skill frenzy = phantom.getKnownSkill(SKILL_FRENZY);
		final Skill zealot = phantom.getKnownSkill(SKILL_ZEALOT);
		final Skill guts = phantom.getKnownSkill(SKILL_GUTS);
		final int chosen = selectDestroyerLimitSkill(
			hpPct,
			phantom.isAffectedBySkill(SKILL_FRENZY),
			phantom.isAffectedBySkill(SKILL_GUTS),
			phantom.isAffectedBySkill(SKILL_ZEALOT),
			(frenzy != null) && !phantom.isSkillDisabled(frenzy),
			(zealot != null) && !phantom.isSkillDisabled(zealot),
			(guts != null) && !phantom.isSkillDisabled(guts),
			false);
		if (chosen > 0)
		{
			// A refused or interrupted cast leaves LIMIT_PREP unresolved and may be retried.
			CombatHelpers.castFirstOnSelf(phantom, chosen);
		}
	}
	
	private void executeAoeBurn(Player phantom, TrainSession session, List<Monster> alivePulled, double hpPct)
	{
		if (alivePulled.isEmpty())
		{
			return;
		}
		// Emergency survival inside AoE burn (never overwrite active Frenzy with Guts!).
		if ((hpPct < 22.0) && !phantom.isCastingNow())
		{
			if (CombatHelpers.castFirstOnSelf(phantom, SKILL_REVIVAL, SKILL_BATTLE_ROAR))
			{
				return;
			}
			if (!phantom.isAffectedBySkill(SKILL_FRENZY) && CombatHelpers.castFirstOnSelf(phantom, SKILL_GUTS))
			{
				return;
			}
		}
		// Stack Zealot alongside Frenzy if still <= 30% HP during AoE burn.
		if (session.isDestroyer() && (hpPct <= 30.0) && !phantom.isCastingNow() && !phantom.isAffectedBySkill(SKILL_ZEALOT))
		{
			if (CombatHelpers.castFirstOnSelf(phantom, SKILL_ZEALOT))
			{
				return;
			}
		}
		// Warlord peel: if any pulled or nearby mob turned onto another party member (e.g. healer), watch and peel it back without over-pulling extra room mobs.
		Monster peelTarget = null;
		if (!session.isDestroyer())
		{
			for (Monster m : scanEligibleMobs(phantom, 650))
			{
				final Player hated = asPlayer(m.getMostHated());
				final Player targetPlayer = asPlayer((m.getTarget() instanceof Creature c) ? c : null);
				final Player victim = ((hated != null) && (hated != phantom) && session.isParticipant(hated)) ? hated
					: (((targetPlayer != null) && (targetPlayer != phantom) && session.isParticipant(targetPlayer)) ? targetPlayer : null);
				if (victim != null)
				{
					session.watch(m);
					observeAggro(session, m);
					if ((peelTarget == null) || "healer".equals(PhantomClassRegistry.strategyFor(victim.getPlayerClass()).archetype()))
					{
						peelTarget = m;
					}
				}
			}
			if ((peelTarget != null) && !phantom.isCastingNow() && CombatHelpers.canCast(phantom, SKILL_PROVOKE))
			{
				final boolean safeProvoke = scanEligibleMobs(phantom, 950).stream()
					.allMatch(m -> session._evidence.watched(m.getObjectId()));
				if (safeProvoke && CombatHelpers.castOnTarget(phantom, peelTarget, SKILL_PROVOKE))
				{
					return;
				}
			}
		}
		// Pick focus target: peeled mob first, otherwise lowest-HP mob in melee/cleave reach so the party burns mobs down sequentially.
		Monster nearest = peelTarget;
		if (nearest == null)
		{
			nearest = alivePulled.get(0);
			double bestHp = nearest.getCurrentHp();
			double bestDist = phantom.calculateDistance2D(nearest);
			for (int i = 1; i < alivePulled.size(); i++)
			{
				final Monster m = alivePulled.get(i);
				final double d = phantom.calculateDistance2D(m);
				final double hp = m.getCurrentHp();
				final boolean mClose = d <= 200.0;
				final boolean bestClose = bestDist <= 200.0;
				if ((mClose && !bestClose) || ((mClose == bestClose) && ((hp < bestHp) || ((hp == bestHp) && (d < bestDist)))))
				{
					bestHp = hp;
					bestDist = d;
					nearest = m;
				}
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
				if (CombatHelpers.castFirstOnTarget(phantom, nearest, SKILL_THUNDER_STORM, SKILL_SHOCK_BLAST, SKILL_WHIRLWIND))
				{
					return;
				}
			}
		}
		if (org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.getInstance().checkBeforePull(phantom) != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
		{
			return;
		}
		phantom.getAI().setIntentionAttack(nearest);
		// Chase a pulled mob that fled or drifted out of melee reach instead of standing idle while it regenerates.
		if (!phantom.isCastingNow() && !phantom.isAttackingNow() && !phantom.isMoving() && (phantom.calculateDistance2D(nearest) > 150)
			&& !nearest.isDead() && nearest.isSpawned())
		{
			phantom.getAI().setIntentionMoveTo(new Location(nearest.getX(), nearest.getY(), nearest.getZ()));
		}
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
		out.sort((a, b) -> Double.compare(phantom.calculateDistance2D(a), phantom.calculateDistance2D(b)));
		return out;
	}
	
	private List<Monster> resolveAlivePulledMobs(Player phantom, TrainSession session)
	{
		// Native death is the only source of kills. Missing, despawned or reused objects are not positive evidence.
		for (int mobId : session._evidence.ids())
		{
			if ((World.findObject(mobId) instanceof Monster mob) && !mob.isDead() && mob.isSpawned())
			{
				observeAggro(session, mob);
			}
		}
		final List<Monster> alive = new ArrayList<>();
		for (int mobId : session.getPulledMobIds())
		{
			if ((World.findObject(mobId) instanceof Monster mob) && !mob.isDead() && mob.isSpawned()
				&& session._evidence.matches(mobId, mob, mob.getSpawnGeneration()) && (phantom.calculateDistance2D(mob) <= 1400))
			{
				alive.add(mob);
			}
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
		if ((phantom != null) && phantom.isIn7sDungeon() && phantom.isInParty())
		{
			return base;
		}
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
			+ " partial=" + trainsPartial.get()
			+ " mobsPulled=" + mobsPulled.get() + "]";
	}
	
	public void clear()
	{
		_sessions.clear();
		_pendingSetbacks.clear();
		trainsStarted.set(0);
		trainsCleared.set(0);
		trainsAborted.set(0);
		trainsPartial.set(0);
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
