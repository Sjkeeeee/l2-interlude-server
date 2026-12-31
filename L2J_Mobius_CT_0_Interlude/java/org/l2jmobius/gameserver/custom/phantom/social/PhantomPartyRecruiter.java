/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.social;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombTask;
import org.l2jmobius.gameserver.custom.phantom.PhantomCatacombRoute;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor.CataSpot;
import org.l2jmobius.gameserver.custom.phantom.PhantomStage;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator.BossCandidate;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.AskJoinParty;

/**
 * Phase 9: Dynamic role-based random party recruitment from scratch for World Raid Bosses and Catacomb AoE trains.
 * <p>
 * Accepts BOTH live players (typing {@code +}, {@code +1}, {@code +биш}, {@code +танк}, {@code инвайт}, {@code inv}, {@code lfp}
 * in Shout/Trade/General/Whisper) AND solo phantoms joining with staggered human delays (2-12s).
 * Once minimum viable composition is reached, hands off directly to {@link PhantomRaidBossCoordinator} or {@link PhantomTrainFarmer}.
 */
public final class PhantomPartyRecruiter
{
	/** Authentic Interlude party XP/invite level gap cap. */
	public static final int MAX_PARTY_LEVEL_GAP = 19;
	public static final int MIN_VIABLE_PARTY_SIZE = 4;
	public static final int MAX_PARTY_SIZE = 9;
	public static final long SHOUT_COOLDOWN_MS = 28_000L;
	public static final long SOFT_LAUNCH_MS = 90_000L;
	public static final long RECRUIT_TIMEOUT_MS = 180_000L;
	public static final long PHANTOM_JOIN_MIN_DELAY_MS = 2_000L;
	public static final long PHANTOM_JOIN_MAX_DELAY_MS = 12_000L;
	/** Phase 11: Pending live party invite expiration window (20s). */
	public static final long PENDING_INVITE_TTL_MS = 20_000L;
	
	public enum RecruitmentGoal
	{
		RAID_BOSS,
		CATACOMB_TRAIN,
		/** Levelling party gathered by a phantom looking for a buffer (LFP). */
		LEVELING
	}
	
	public enum RecruitmentState
	{
		RECRUITING,
		LAUNCHING,
		ACTIVE,
		CANCELLED
	}
	
	public enum PartyRole
	{
		TANK("+танк", "+tank"),
		HEALER("+биш", "+healer"),
		BUFFER("+баф", "+buffer"),
		PULLER("+дестр/вл", "+puller"),
		DD("+дд", "+dd");
		
		private final String _ruTag;
		private final String _enTag;
		
		PartyRole(String ruTag, String enTag)
		{
			_ruTag = ruTag;
			_enTag = enTag;
		}
		
		public String ruTag()
		{
			return _ruTag;
		}
		
		public String enTag()
		{
			return _enTag;
		}
	}
	
	/** Parsed chat application intent from a live player. */
	public record ApplyIntent(boolean matched, PartyRole requestedRole)
	{
		public static final ApplyIntent NONE = new ApplyIntent(false, null);
	}
	
	/** Phase 11: Tracks an invited live player who has NOT yet accepted the party invite. */
	public record PendingLiveInvite(int playerId, PartyRole role, long invitedAtMs)
	{
	}
	
	public static final class RecruitmentSession
	{
		private final int _sessionId;
		private final RecruitmentGoal _goal;
		private final int _leaderId;
		private final String _leaderName;
		private final int _leaderLevel;
		private final String _targetName;
		private final int _targetLevel;
		private final BossCandidate _boss; // non-null for RAID_BOSS
		private final Location _targetLocation;
		private final long _createdMs;
		private final Map<PartyRole, Integer> _neededRoles = new EnumMap<>(PartyRole.class);
		private final Map<PartyRole, Integer> _filledRoles = new EnumMap<>(PartyRole.class);
		private final List<Integer> _memberIds = new ArrayList<>();
		private final Map<Integer, PartyRole> _memberRoles = new LinkedHashMap<>();
		private final Set<Integer> _liveMemberIds = ConcurrentHashMap.newKeySet();
		private final Map<Integer, Long> _invitedLiveIds = new ConcurrentHashMap<>();
		private final Map<Integer, PendingLiveInvite> _pendingLiveInvites = new ConcurrentHashMap<>();
		private volatile RecruitmentState _state = RecruitmentState.RECRUITING;
		private volatile long _lastShoutMs;
		private volatile long _nextPhantomJoinMs;
		private volatile long _stateEnteredMs;
		private volatile int _shoutsSent;
		
		public RecruitmentSession(int sessionId, RecruitmentGoal goal, int leaderId, String leaderName, int leaderLevel, PartyRole leaderRole, String targetName, int targetLevel, BossCandidate boss, Location targetLocation, Map<PartyRole, Integer> targetSlots, long nowMs)
		{
			_sessionId = sessionId;
			_goal = goal;
			_leaderId = leaderId;
			_leaderName = leaderName;
			_leaderLevel = leaderLevel;
			_targetName = targetName;
			_targetLevel = targetLevel;
			_boss = boss;
			_targetLocation = targetLocation;
			_createdMs = nowMs;
			_stateEnteredMs = nowMs;
			_nextPhantomJoinMs = nowMs + PHANTOM_JOIN_MIN_DELAY_MS + Rnd.get((int) (PHANTOM_JOIN_MAX_DELAY_MS - PHANTOM_JOIN_MIN_DELAY_MS));
			_neededRoles.putAll(targetSlots);
			for (PartyRole r : PartyRole.values())
			{
				_filledRoles.put(r, 0);
			}
			addMemberInternal(leaderId, leaderRole, false);
		}
		
		public int getSessionId()
		{
			return _sessionId;
		}
		
		public RecruitmentGoal getGoal()
		{
			return _goal;
		}
		
		public int getLeaderId()
		{
			return _leaderId;
		}
		
		public String getLeaderName()
		{
			return _leaderName;
		}
		
		public int getLeaderLevel()
		{
			return _leaderLevel;
		}
		
		public String getTargetName()
		{
			return _targetName;
		}
		
		public int getTargetLevel()
		{
			return _targetLevel;
		}
		
		public BossCandidate getBoss()
		{
			return _boss;
		}
		
		public Location getTargetLocation()
		{
			return _targetLocation;
		}
		
		public long getCreatedMs()
		{
			return _createdMs;
		}
		
		public RecruitmentState getState()
		{
			return _state;
		}
		
		public long getStateEnteredMs()
		{
			return _stateEnteredMs;
		}
		
		public int getShoutsSent()
		{
			return _shoutsSent;
		}
		
		public synchronized List<Integer> getMemberIds()
		{
			return List.copyOf(_memberIds);
		}
		
		public synchronized int memberCount()
		{
			return _memberIds.size();
		}
		
		public synchronized boolean hasMember(int objectId)
		{
			return _memberRoles.containsKey(objectId);
		}
		
		public synchronized int missingCountFor(PartyRole role)
		{
			final int need = _neededRoles.getOrDefault(role, 0);
			final int have = _filledRoles.getOrDefault(role, 0);
			return Math.max(0, need - have);
		}
		
		public synchronized Map<PartyRole, Integer> getMissingRoles()
		{
			final Map<PartyRole, Integer> out = new EnumMap<>(PartyRole.class);
			for (PartyRole role : PartyRole.values())
			{
				final int miss = missingCountFor(role);
				if (miss > 0)
				{
					out.put(role, miss);
				}
			}
			return out;
		}
		
		public synchronized boolean needsRole(PartyRole role)
		{
			if (_memberIds.size() >= MAX_PARTY_SIZE)
			{
				return false;
			}
			if (missingCountFor(role) > 0)
			{
				return true;
			}
			// Flex: DD slot can accept overflow DD/Puller/Tank if DD still needed.
			return (role != PartyRole.HEALER) && (missingCountFor(PartyRole.DD) > 0);
		}
		
		public synchronized boolean addMemberInternal(int objectId, PartyRole role, boolean isLive)
		{
			if (_memberRoles.containsKey(objectId) || (_memberIds.size() >= MAX_PARTY_SIZE))
			{
				return false;
			}
			final PartyRole assigned = (missingCountFor(role) > 0) ? role : (missingCountFor(PartyRole.DD) > 0 ? PartyRole.DD : role);
			_memberIds.add(objectId);
			_memberRoles.put(objectId, assigned);
			_filledRoles.merge(assigned, 1, Integer::sum);
			if (isLive)
			{
				_liveMemberIds.add(objectId);
			}
			return true;
		}
		
		/** Phase 11: Removes a member (e.g. a live player who left the party) and frees their role slot. */
		public synchronized boolean removeMemberInternal(int objectId)
		{
			final PartyRole removed = _memberRoles.remove(objectId);
			if (removed == null)
			{
				return false;
			}
			_memberIds.remove(Integer.valueOf(objectId));
			_liveMemberIds.remove(objectId);
			_filledRoles.compute(removed, (k, v) -> ((v == null) || (v <= 1)) ? 0 : (v - 1));
			return true;
		}
		
		/** Phase 11: Records a pending invite for a live player WITHOUT counting them as joined. */
		public synchronized boolean addPendingLiveInvite(int playerId, PartyRole role, long nowMs)
		{
			if (_memberRoles.containsKey(playerId) || _pendingLiveInvites.containsKey(playerId) || (_memberIds.size() >= MAX_PARTY_SIZE))
			{
				return false;
			}
			_pendingLiveInvites.put(playerId, new PendingLiveInvite(playerId, role, nowMs));
			return true;
		}
		
		/** Phase 11: Confirms a pending live player ONLY after verifying real Mobius Party membership. */
		public synchronized boolean confirmLiveMemberJoined(int playerId)
		{
			final PendingLiveInvite pending = _pendingLiveInvites.remove(playerId);
			if (pending == null)
			{
				return false;
			}
			return addMemberInternal(playerId, pending.role(), true);
		}
		
		public synchronized void cancelPendingLiveInvite(int playerId)
		{
			_pendingLiveInvites.remove(playerId);
		}
		
		public synchronized int pruneExpiredPendingInvites(long nowMs)
		{
			int removed = 0;
			final var it = _pendingLiveInvites.entrySet().iterator();
			while (it.hasNext())
			{
				if ((nowMs - it.next().getValue().invitedAtMs()) >= PENDING_INVITE_TTL_MS)
				{
					it.remove();
					removed++;
				}
			}
			return removed;
		}
		
		public synchronized boolean hasPendingLiveInvite(int playerId)
		{
			return _pendingLiveInvites.containsKey(playerId);
		}
		
		public synchronized int pendingLiveInviteCount()
		{
			return _pendingLiveInvites.size();
		}
		
		public synchronized Map<Integer, PendingLiveInvite> snapshotPendingLiveInvites()
		{
			return Map.copyOf(_pendingLiveInvites);
		}
		
		public synchronized boolean hasCoreComposition()
		{
			final boolean hasHealer = _filledRoles.getOrDefault(PartyRole.HEALER, 0) >= 1;
		if (_goal == RecruitmentGoal.LEVELING)
		{
			// A levelling party is viable as soon as it has a buffer.
			return (_memberIds.size() >= 2) && (_filledRoles.getOrDefault(PartyRole.BUFFER, 0) >= 1);
		}
			if (_goal == RecruitmentGoal.RAID_BOSS)
			{
				final boolean hasTank = _filledRoles.getOrDefault(PartyRole.TANK, 0) >= 1;
				return (_memberIds.size() >= MIN_VIABLE_PARTY_SIZE) && hasTank && hasHealer;
			}
			final boolean hasPuller = _filledRoles.getOrDefault(PartyRole.PULLER, 0) >= 1;
			final PhantomCatacombRoute route = PhantomCatacombRoute.forRoom(_targetLocation);
			final int minimum = route == null ? MIN_VIABLE_PARTY_SIZE : route.minimumPartySize();
			final int damage = _filledRoles.getOrDefault(PartyRole.DD, 0);
			return (_memberIds.size() >= minimum) && hasPuller && hasHealer
				&& ((route != PhantomCatacombRoute.BRANDED) || (damage >= 1))
				&& ((minimum < 5) || ((damage >= 2) && (_filledRoles.getOrDefault(PartyRole.BUFFER, 0) >= 1)));
		}
		
		public synchronized boolean isFullForGoal()
		{
			return getMissingRoles().isEmpty() || (_memberIds.size() >= MAX_PARTY_SIZE);
		}
		
		public Set<Integer> getLiveMemberIds()
		{
			return Collections.unmodifiableSet(_liveMemberIds);
		}
		
		void transition(RecruitmentState next, long nowMs)
		{
			_state = next;
			_stateEnteredMs = nowMs;
		}
	}
	
	private final Map<Integer, RecruitmentSession> _sessions = new ConcurrentHashMap<>();
	private final AtomicInteger _nextSessionId = new AtomicInteger(1);
	
	public final AtomicLong sessionsOpened = new AtomicLong();
	public final AtomicLong partiesFormed = new AtomicLong();
	public final AtomicLong sessionsCancelled = new AtomicLong();
	public final AtomicLong liveJoined = new AtomicLong();
	public final AtomicLong phantomJoined = new AtomicLong();
	
	private volatile long _lastOpenAttemptMs;
	
	private PhantomPartyRecruiter()
	{
	}
	
	/** Default role template for a World Raid Boss party (1 Tank, 1 Healer, 1 Buffer, 3 DD). */
	public static Map<PartyRole, Integer> defaultRaidSlots()
	{
		final Map<PartyRole, Integer> slots = new EnumMap<>(PartyRole.class);
		slots.put(PartyRole.TANK, 1);
		slots.put(PartyRole.HEALER, 1);
		slots.put(PartyRole.BUFFER, 1);
		slots.put(PartyRole.DD, 3);
		return slots;
	}
	
	/** Levelling LFP party: 1 buffer and up to 3 DD/tank. */
	public static Map<PartyRole, Integer> defaultLevelingSlots()
	{
		final Map<PartyRole, Integer> slots = new EnumMap<>(PartyRole.class);
		slots.put(PartyRole.BUFFER, 1);
		slots.put(PartyRole.DD, 3);
		return slots;
	}

	/** Default role template for a Catacomb AoE Train party (1 Puller, 1 Healer, 1 Buffer, 2 DD). */
	public static Map<PartyRole, Integer> defaultCatacombSlots()
	{
		final Map<PartyRole, Integer> slots = new EnumMap<>(PartyRole.class);
		slots.put(PartyRole.PULLER, 1);
		slots.put(PartyRole.HEALER, 1);
		slots.put(PartyRole.BUFFER, 1);
		slots.put(PartyRole.DD, 2);
		return slots;
	}
	
	/** Maps an Interlude {@link PlayerClass} to a recruitment {@link PartyRole}. */
	public static PartyRole classifyRole(PlayerClass cls, RecruitmentGoal goal)
	{
		if (cls == null)
		{
			return PartyRole.DD;
		}
		if ((goal == RecruitmentGoal.CATACOMB_TRAIN) && PhantomTrainFarmer.isTrainEligible(cls))
		{
			return PartyRole.PULLER;
		}
		return switch (PhantomConstantPartyManager.classifyRole(cls))
		{
			case TANK -> PartyRole.TANK;
			case HEALER -> PartyRole.HEALER;
			case BUFFER, BARD -> PartyRole.BUFFER;
			default -> PartyRole.DD;
		};
	}
	
	/**
	 * Parses a live player's chat message for LFP/join intent ({@code +}, {@code +1}, {@code +биш}, {@code + биш 52},
	 * {@code +танк}, {@code инвайт}, {@code возьми}, {@code inv}, {@code lfp}, etc.).
	 * <p>
	 * Phase 11 hardening:
	 * <ul>
	 * <li>Rejects negations ({@code не инвайт}, {@code не бери}, {@code не надо пати}, {@code no inv}, etc.).</li>
	 * <li>Rejects other players' LFM shouts ({@code +танк +биш на РБ 60+}, {@code собираем}, {@code нужны}, {@code lfm}).</li>
	 * <li>Normalizes spaces after {@code +} so {@code + биш 52} parses as {@link PartyRole#HEALER}, NOT {@link PartyRole#DD}.</li>
	 * <li>Rejects bare {@code го} without explicit LFP/party intent.</li>
	 * </ul>
	 */
	public static ApplyIntent parseApplyIntent(String rawText)
	{
		if (rawText == null)
		{
			return ApplyIntent.NONE;
		}
		final String raw = rawText.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
		if (raw.isEmpty() || (raw.length() > 64))
		{
			return ApplyIntent.NONE;
		}
		// 1. Negation guard: NEVER invite someone saying "не инвайт", "не бери", "не надо пати", "no inv", etc.
		if (raw.startsWith("не ") || raw.equals("нет") || raw.contains(" не ") || raw.contains("не инв") || raw.contains("не бер") || raw.contains("не над") || raw.contains("не хоч") || raw.contains("без пати") || raw.contains("отказ") || raw.contains("don't") || raw.contains("dont") || raw.contains("no inv") || raw.contains("no party") || raw.contains("not lfp"))
		{
			return ApplyIntent.NONE;
		}
		// Normalize spaces immediately after '+' so "+ биш 52" -> "+биш 52"
		final String t = raw.replaceAll("\\+\\s+", "+");
		// 2. Reject other PLs' recruitment shouts (LFM announcements or 2+ role tags like "+танк +биш на РБ 60+")
		if (t.contains("собира") || t.contains("нужн") || t.contains("на рб") || t.contains("на rb") || t.contains("lfm") || t.contains("need ") || t.contains("ищем") || t.contains("добор"))
		{
			return ApplyIntent.NONE;
		}
		int roleTagsMatched = 0;
		final boolean hasTank = t.contains("+танк") || t.contains("+tank") || t.equals("танк") || t.equals("tank");
		final boolean hasHealer = t.contains("+биш") || t.contains("+бп") || t.contains("+хил") || t.contains("+heal") || t.contains("+healer") || t.contains("+ее") || t.contains("+ше") || t.equals("биш") || t.equals("хил");
		final boolean hasBuffer = t.contains("+баф") || t.contains("+пп") || t.contains("+вк") || t.contains("+бд") || t.contains("+свс") || t.contains("+buf") || t.contains("+buff");
		final boolean hasPuller = t.contains("+дестр") || t.contains("+вл") || t.contains("+destr") || t.contains("+wl") || t.contains("+pull");
		final boolean hasDd = t.contains("+дд") || t.contains("+dd");
		if (hasTank)
		{
			roleTagsMatched++;
		}
		if (hasHealer)
		{
			roleTagsMatched++;
		}
		if (hasBuffer)
		{
			roleTagsMatched++;
		}
		if (hasPuller)
		{
			roleTagsMatched++;
		}
		if (hasDd)
		{
			roleTagsMatched++;
		}
		if (roleTagsMatched >= 2)
		{
			return ApplyIntent.NONE;
		}
		// 3. Exact short plus / invite tokens (bare "го" deliberately rejected!)
		if (t.equals("+") || t.equals("++") || t.equals("+1") || t.equals("инв") || t.equals("инвайт") || t.equals("inv") || t.equals("invite") || t.equals("lfp") || t.equals("пати") || t.equals("возьми") || t.equals("возьмите"))
		{
			return new ApplyIntent(true, null);
		}
		// 4. Single explicit role tag
		if (hasTank)
		{
			return new ApplyIntent(true, PartyRole.TANK);
		}
		if (hasHealer)
		{
			return new ApplyIntent(true, PartyRole.HEALER);
		}
		if (hasBuffer)
		{
			return new ApplyIntent(true, PartyRole.BUFFER);
		}
		if (hasPuller)
		{
			return new ApplyIntent(true, PartyRole.PULLER);
		}
		if (hasDd)
		{
			return new ApplyIntent(true, PartyRole.DD);
		}
		// 5. Explicit LFP / invite phrase without specific role (role resolved from applicant's actual class)
		if (t.startsWith("+") || t.contains("возьми") || t.contains("инвайт") || t.contains("lfp"))
		{
			return new ApplyIntent(true, null);
		}
		return ApplyIntent.NONE;
	}
	
	/** Validates Interlude party level gap ({@code <= 19}) between applicant and session leader/target. */
	public static boolean isLevelCompatible(int applicantLevel, int leaderLevel, int targetLevel)
	{
		return (Math.abs(applicantLevel - leaderLevel) <= MAX_PARTY_LEVEL_GAP) && (Math.abs(applicantLevel - targetLevel) <= MAX_PARTY_LEVEL_GAP);
	}
	
	/**
	 * Builds an authentic RU or EN recruitment shout naming the exact Raid Boss (with level) or Catacomb
	 * and the currently missing roles.
	 */
	public static String buildShoutText(RecruitmentSession session, boolean russian)
	{
		final Map<PartyRole, Integer> missing = session.getMissingRoles();
		final StringBuilder roles = new StringBuilder();
		for (Map.Entry<PartyRole, Integer> e : missing.entrySet())
		{
			if (roles.length() > 0)
			{
				roles.append(' ');
			}
			roles.append(russian ? e.getKey().ruTag() : e.getKey().enTag());
		}
		if (roles.length() == 0)
		{
			roles.append(russian ? "+дд" : "+dd");
		}
		if (session.getGoal() == RecruitmentGoal.LEVELING)
		{
			if (russian)
			{
				return "LFP " + session.getLeaderLevel() + "+ кач, нужны " + roles + ", пишите + в чат!";
			}
			return "LFP " + session.getLeaderLevel() + "+ leveling party: need " + roles + ", type +";
		}
		if (session.getGoal() == RecruitmentGoal.RAID_BOSS)
		{
			if (russian)
			{
				return "Собираем на RB " + session.getTargetName() + " (" + session.getTargetLevel() + "), нужны " + roles + ", пишите + в чат!";
			}
			return "LFM RB " + session.getTargetName() + " (" + session.getTargetLevel() + "): need " + roles + ", type +";
		}
		if (russian)
		{
			return "Собираем пати в " + session.getTargetName() + " (" + session.getTargetLevel() + ") на парики, нужны " + roles + ", пишите +!";
		}
		return "LFM " + session.getTargetName() + " (" + session.getTargetLevel() + ") AoE train: need " + roles + ", type +";
	}
	
	/** Evaluates whether a session should stay RECRUITING, transition to LAUNCHING, or CANCELLED. */
	public static RecruitmentState evaluateSessionState(RecruitmentSession session, long nowMs)
	{
		if (session.getState() != RecruitmentState.RECRUITING)
		{
			return session.getState();
		}
		final long elapsed = nowMs - session.getCreatedMs();
		if (session.isFullForGoal() || session.hasCoreComposition())
		{
			return RecruitmentState.LAUNCHING;
		}
		if ((elapsed >= SOFT_LAUNCH_MS) && (session.memberCount() >= MIN_VIABLE_PARTY_SIZE) && session.hasCoreComposition())
		{
			return RecruitmentState.LAUNCHING;
		}
		if (elapsed >= RECRUIT_TIMEOUT_MS)
		{
			return RecruitmentState.CANCELLED;
		}
		return RecruitmentState.RECRUITING;
	}
	
	/** Creates a recruitment session directly (used by both live logic and unit tests). */
	public RecruitmentSession openSession(RecruitmentGoal goal, int leaderId, String leaderName, int leaderLevel, PartyRole leaderRole, String targetName, int targetLevel, BossCandidate boss, Location targetLocation, long nowMs)
	{
		final Map<PartyRole, Integer> slots = (goal == RecruitmentGoal.RAID_BOSS) ? defaultRaidSlots() : (goal == RecruitmentGoal.LEVELING) ? defaultLevelingSlots() : defaultCatacombSlots();
		final RecruitmentSession session = new RecruitmentSession(_nextSessionId.getAndIncrement(), goal, leaderId, leaderName, leaderLevel, leaderRole, targetName, targetLevel, boss, targetLocation, slots, nowMs);
		_sessions.put(session.getSessionId(), session);
		sessionsOpened.incrementAndGet();
		return session;
	}
	
	/**
	 * Phase 12: Opens a focused healer-support recruitment session for a train farmer whose
	 * {@code SEEK_HEALER} coping style triggered after repeated train setbacks.
	 * Avoids duplicate open sessions for the same leader.
	 */
	public RecruitmentSession openHealerSupportSession(int leaderId, String leaderName, int leaderLevel, String zoneName, Location targetLocation, long nowMs)
	{
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED)
		{
			return null;
		}
		for (RecruitmentSession existing : _sessions.values())
		{
			if ((existing.getLeaderId() == leaderId) && (existing.getState() == RecruitmentState.RECRUITING))
			{
				return existing;
			}
		}
		if (_sessions.size() >= Math.max(1, PhantomConfig.DYNAMIC_LFP_MAX_OPEN))
		{
			return null;
		}
		final Map<PartyRole, Integer> slots = new EnumMap<>(PartyRole.class);
		slots.put(PartyRole.PULLER, 1);
		slots.put(PartyRole.HEALER, 2); // explicitly requests an additional healer
		slots.put(PartyRole.BUFFER, 1);
		final String target = ((zoneName != null) && !zoneName.isBlank()) ? zoneName : "Catacombs";
		final RecruitmentSession session = new RecruitmentSession(_nextSessionId.getAndIncrement(), RecruitmentGoal.CATACOMB_TRAIN, leaderId, leaderName, leaderLevel, PartyRole.PULLER, target, leaderLevel, null, targetLocation, slots, nowMs);
		_sessions.put(session.getSessionId(), session);
		sessionsOpened.incrementAndGet();
		return session;
	}
	
	/** Live wrapper for {@link #openHealerSupportSession} triggered by {@code PhantomBrain} on {@code SEEK_HEALER} setback. */
	public RecruitmentSession requestHealerSupport(Player leader, String zoneName, Location spotAnchor, long nowMs)
	{
		if ((leader == null) || !leader.isOnline() || leader.isDead())
		{
			return null;
		}
		return openHealerSupportSession(leader.getObjectId(), leader.getName(), leader.getLevel(), zoneName, spotAnchor != null ? spotAnchor : leader.getLocation(), nowMs);
	}
	
	/**
	 * Attempts to match a live player's {@code +} chat message against open recruitment sessions (pure + live safe).
	 * @return the matched {@link RecruitmentSession}, or {@code null} if none matched.
	 */
	public RecruitmentSession tryMatchLiveApplicant(int playerId, int playerLevel, PlayerClass playerClass, String text, long nowMs)
	{
		return tryMatchLiveApplicant(playerId, playerLevel, playerClass, text, nowMs, 0);
	}

	/** A positive recipient id scopes a private application to that exact leader. */
	public RecruitmentSession tryMatchLiveApplicant(int playerId, int playerLevel, PlayerClass playerClass, String text, long nowMs, int recipientLeaderId)
	{
		final ApplyIntent intent = parseApplyIntent(text);
		if (!intent.matched())
		{
			return null;
		}
		RecruitmentSession selected = null;
		PartyRole selectedRole = null;
		for (RecruitmentSession s : _sessions.values())
		{
			if (s.hasPendingLiveInvite(playerId) || s.hasMember(playerId))
			{
				return null;
			}
			if ((s.getState() != RecruitmentState.RECRUITING) || ((recipientLeaderId > 0) && (s.getLeaderId() != recipientLeaderId)) || !isLevelCompatible(playerLevel, s.getLeaderLevel(), s.getTargetLevel()))
			{
				continue;
			}
			final PartyRole role = classifyRole(playerClass, s.getGoal());
			if (((intent.requestedRole() != null) && (intent.requestedRole() != role)) || !s.needsRole(role))
			{
				continue;
			}
			final Long lastInv = s._invitedLiveIds.get(playerId);
			if ((lastInv != null) && ((nowMs - lastInv) < 15_000L))
			{
				continue;
			}
			if (selected != null)
			{
				// Ambiguous public application: never invite from an arbitrary group.
				return null;
			}
			selected = s;
			selectedRole = role;
		}
		return ((selected != null) && selected.addPendingLiveInvite(playerId, selectedRole, nowMs)) ? selected : null;
	}

	/**
	 * Live server chat hook called from {@link PhantomManager#onPlayerChat} and {@link PhantomManager#onWhisper}.
	 * Handles Shout, Trade, General, and Whisper {@code +} applications from live players and sends a real {@link Party} invite.
	 */
	public boolean onLivePlayerChat(Player sender, ChatType chatType, String text)
	{
		return onLivePlayerChat(sender, chatType, text, 0);
	}

	/** Narrow opt-in language; never persist message text or reinterpret a refusal. */
	private static final java.util.regex.Pattern CHECK_IN_DELAY = java.util.regex.Pattern.compile("(?:буду|готов(?:а)?) через ([1-3]) (?:мин|минуту|минуты|минут)[.!]?");

	public static int parseCheckInMinutes(String text)
	{
		if (text == null)
		{
			return 0;
		}
		final var m = CHECK_IN_DELAY.matcher(text.strip().toLowerCase(Locale.ROOT));
		return m.matches() ? Integer.parseInt(m.group(1)) : 0;
	}

	public boolean onLivePlayerChat(Player sender, ChatType chatType, String text, int recipientLeaderId)
	{
		if ((chatType == ChatType.WHISPER) && (recipientLeaderId <= 0))
		{
			return false;
		}
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED || (sender == null) || PhantomManager.getInstance().isPhantom(sender) || sender.isInParty() || sender.isProcessingRequest() || _sessions.isEmpty())
		{
			return false;
		}
		if ((chatType != ChatType.SHOUT) && (chatType != ChatType.TRADE) && (chatType != ChatType.GENERAL) && (chatType != ChatType.WHISPER))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final PhantomSocialMemory history = PhantomSocialMemory.getInstance();
		final var pair = new PhantomSocialMemory.Pair(recipientLeaderId, sender.getObjectId());
		PhantomSocialMemory.CheckIn pending = PhantomSocialMemory.CheckIn.NONE;
		if (PhantomConfig.RELATIONSHIP_ENABLED && (chatType == ChatType.WHISPER))
		{
			final Player recipient = World.getPlayer(recipientLeaderId);
			final int minutes = parseCheckInMinutes(text);
			if ((recipient != null) && recipient.isOnline() && PhantomManager.isPhantom(recipient) && !recipient.isDead())
			{
				if ((minutes > 0) && _sessions.values().stream().anyMatch(s -> (s.getLeaderId() == recipientLeaderId)
					&& (s.getState() == RecruitmentState.RECRUITING) && isLevelCompatible(sender.getLevel(), s.getLeaderLevel(), s.getTargetLevel())))
				{
					if (history.scheduleCheckIn(pair, minutes, now))
					{
						PhantomChat.whisper(recipient, sender, "ок, напиши «готов» когда освободишься. если ещё будет место, кину пати");
						return true;
					}
				}
				if ((text != null) && (text.strip().matches("(?iu)готов[а]?[.!]?")))
				{
					pending = history.checkInStatus(pair, now);
					if (pending == PhantomSocialMemory.CheckIn.EARLY)
					{
						PhantomChat.whisper(recipient, sender, "ещё рано, напиши чуть позже");
						return true;
					}
				}
			}
		}
		final String application = (pending == PhantomSocialMemory.CheckIn.READY) ? "инвайт" : text;
		final RecruitmentSession matched = tryMatchLiveApplicant(sender.getObjectId(), sender.getLevel(), sender.getPlayerClass(), application, now, recipientLeaderId);
		if (matched == null)
		{
			return false;
		}
		final Player leader = World.getPlayer(matched.getLeaderId());
		if ((leader == null) || !leader.isOnline() || leader.isDead() || !PhantomManager.isPhantom(leader))
		{
			matched.cancelPendingLiveInvite(sender.getObjectId());
			return false;
		}
		// Native request must actually be registered before any success message is sent.
		final Party existing = leader.getParty();
		final PartyDistributionType dist = (existing != null) ? existing.getDistributionType() : PartyDistributionType.RANDOM;
		if (((existing != null) && (!existing.isLeader(leader) || (existing.getMemberCount() >= MAX_PARTY_SIZE))) || !leader.offerPartyInvitation(sender, existing, dist))
		{
			matched.cancelPendingLiveInvite(sender.getObjectId());
			return false;
		}
		if (existing != null)
		{
			existing.setPendingInvitation(true);
		}
		else
		{
			leader.setPartyDistributionType(dist);
		}
		matched._invitedLiveIds.put(sender.getObjectId(), now);
		if (pending == PhantomSocialMemory.CheckIn.READY)
		{
			history.clearCheckIn(pair);
		}
		sender.sendPacket(new AskJoinParty(leader.getName(), dist));
		// Warm short reply naming remaining missing roles.
		final Map<PartyRole, Integer> missing = matched.getMissingRoles();
		final String reply;
		if (missing.isEmpty())
		{
			reply = "Кинул пати, комплект есть — выдвигаемся на " + matched.getTargetName() + "!";
		}
		else
		{
			final PartyRole nextNeed = missing.keySet().iterator().next();
			reply = "Кинул пати, собираем ещё " + nextNeed.ruTag() + " и летим!";
		}
		PhantomChat.whisper(leader, sender, reply);
		return true;
	}
	
	/** Opens a Raid Boss recruitment session from an available live boss (called by RaidBossCoordinator or tick). */
	public RecruitmentSession tryOpenRaidSession(BossCandidate boss)
	{
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED || (boss == null) || (getOpenCount() >= PhantomConfig.DYNAMIC_LFP_MAX_OPEN))
		{
			return null;
		}
		for (RecruitmentSession existing : _sessions.values())
		{
			if ((existing.getState() == RecruitmentState.RECRUITING) && (existing.getBoss() != null) && (existing.getBoss().bossId() == boss.bossId()))
			{
				return null;
			}
		}
		final Player leader = pickEligibleLeader(boss.level(), RecruitmentGoal.RAID_BOSS);
		if (leader == null)
		{
			return null;
		}
		final long now = System.currentTimeMillis();
		final RecruitmentSession s = openSession(RecruitmentGoal.RAID_BOSS, leader.getObjectId(), leader.getName(), leader.getLevel(), classifyRole(leader.getPlayerClass(), RecruitmentGoal.RAID_BOSS), boss.name(), boss.level(), boss, new Location(boss.x(), boss.y(), boss.z()), now);
		sendRecruitmentShout(s, leader, now);
		return s;
	}
	
	/** Opens a Catacomb AoE Train recruitment session led by a Destroyer/Warlord phantom. */
	public RecruitmentSession tryOpenCatacombTrainSession()
	{
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED || !PhantomConfig.TRAIN_FARMING_ENABLED || (getOpenCount() >= PhantomConfig.DYNAMIC_LFP_MAX_OPEN))
		{
			return null;
		}
		final int maxGrade = PhantomStage.levelCap() >= 76 ? 5 : (PhantomStage.levelCap() >= 61 ? 4 : (PhantomStage.levelCap() >= 52 ? 3 : (PhantomStage.levelCap() >= 40 ? 2 : 1)));
		for (PhantomBrain b : PhantomManager.getInstance().getActive())
		{
			final Player p = b.getPlayer();
			if ((p == null) || !b.isFree() || !p.isOnline() || (p.getLevel() < 20) || !PhantomTrainFarmer.isTrainEligible(p.getPlayerClass())
				|| !PhantomCatacombTask.hasStagePolearm(p))
			{
				continue;
			}
			if (isPlayerInAnySession(p.getObjectId()))
			{
				continue;
			}
			// Routes with a stock-gate definition can also gather on the surface.
			final List<CataSpot> catas = PhantomSevenSignsManor.eligibleCatacombs(p.getLevel(), maxGrade).stream()
				.filter(spot -> PhantomCatacombTask.isLocalRoom(p, catacombTarget(spot)))
				.toList();
			if (catas.isEmpty())
			{
				continue;
			}
			final CataSpot spot = catas.get(Rnd.get(catas.size()));
			final long now = System.currentTimeMillis();
			final RecruitmentSession s = openSession(RecruitmentGoal.CATACOMB_TRAIN, p.getObjectId(), p.getName(), p.getLevel(), PartyRole.PULLER, spot.nameRu(), p.getLevel(), null, catacombTarget(spot), now);
			sendRecruitmentShout(s, p, now);
			return s;
		}
		return null;
	}
	
	private static Location catacombTarget(CataSpot spot)
	{
		final PhantomCatacombRoute route = PhantomCatacombRoute.forSpot(spot.key());
		return route != null ? route.room() : spot.location();
	}

	/**
	 * Phase 11: Confirms a live player's membership in a recruitment session ONLY once they are verified
	 * inside the leader's real {@link Party} (also usable in deterministic tests).
	 */
	public boolean confirmLiveApplicantJoined(RecruitmentSession session, int playerId)
	{
		if (session == null)
		{
			return false;
		}
		if (session.confirmLiveMemberJoined(playerId))
		{
			liveJoined.incrementAndGet();
			if (PhantomConfig.RELATIONSHIP_ENABLED)
			{
				PhantomSocialMemory.getInstance().recordPartyJoined(new PhantomSocialMemory.Pair(session.getLeaderId(), playerId), System.currentTimeMillis());
			}
			return true;
		}
		return false;
	}
	
	/** Mirrors the result of the native invitation, after the server has applied it. */
	public boolean finishLiveInvitation(int leaderId, int applicantId, boolean joinedParty)
	{
		for (RecruitmentSession session : _sessions.values())
		{
			if ((session.getLeaderId() == leaderId) && session.hasPendingLiveInvite(applicantId))
			{
				if (joinedParty)
				{
					return confirmLiveApplicantJoined(session, applicantId);
				}
				session.cancelPendingLiveInvite(applicantId);
				return true;
			}
		}
		return false;
	}

	/** Phase 11: Reconciles pending live invites and active live members against the leader's actual {@link Party}. */
	private void syncLivePartyMembership(RecruitmentSession s, long now)
	{
		s.pruneExpiredPendingInvites(now);
		final Player leader = World.getPlayer(s.getLeaderId());
		final Party party = (leader != null) ? leader.getParty() : null;
		for (Map.Entry<Integer, PendingLiveInvite> e : s.snapshotPendingLiveInvites().entrySet())
		{
			final int liveId = e.getKey();
			final Player livePlayer = World.getPlayer(liveId);
			if ((livePlayer == null) || !livePlayer.isOnline())
			{
				s.cancelPendingLiveInvite(liveId);
				continue;
			}
			if ((party != null) && party.containsPlayer(livePlayer))
			{
				confirmLiveApplicantJoined(s, liveId);
			}
			else if (livePlayer.isInParty())
			{
				// Joined someone else's party — free pending reservation immediately.
				s.cancelPendingLiveInvite(liveId);
			}
		}
		for (int memberId : s.getMemberIds())
		{
			if (memberId == s.getLeaderId())
			{
				continue;
			}
			final Player member = World.getPlayer(memberId);
			if ((member == null) || !member.isOnline() || (party == null) || (member.getParty() != party) || !party.containsPlayer(member))
			{
				s.removeMemberInternal(memberId);
			}
		}
		// Levelling LFP: phantoms that are already in the leader's real party (e.g. a buffer paired by the buff engine,
		// which makes them no longer "free" for recruitment) count as session members, so the session can launch.
		if ((s.getGoal() == RecruitmentGoal.LEVELING) && (party != null) && (leader != null) && party.isLeader(leader))
		{
			for (Player m : party.getMembers())
			{
				if ((m == null) || (m == leader) || !m.isOnline() || m.isDead() || !PhantomManager.isPhantom(m) || s.hasMember(m.getObjectId()))
				{
					continue;
				}
				PartyRole role = classifyRole(m.getPlayerClass(), s.getGoal());
				if ((role == PartyRole.BUFFER) && !((PhantomBuffEngine.isBufferClass(m.getPlayerClass())) && (m.getLevel() >= 20)))
				{
					role = PartyRole.DD;
				}
				if (role != PartyRole.BUFFER)
				{
					role = PartyRole.DD;
				}
				s.addMemberInternal(m.getObjectId(), role, false);
			}
		}
	}
	
	/** Periodic supervisor tick wired into {@link PhantomManager}. */
	public void tick()
	{
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		
		// 1. Advance active recruitment sessions.
		for (RecruitmentSession s : new ArrayList<>(_sessions.values()))
		{
			if (s.getState() == RecruitmentState.ACTIVE)
			{
				// Clean up old active sessions after 20 minutes.
				if ((now - s.getStateEnteredMs()) > (20L * 60_000L))
				{
					_sessions.remove(s.getSessionId());
				}
				continue;
			}
			if (s.getState() == RecruitmentState.CANCELLED)
			{
				_sessions.remove(s.getSessionId());
				continue;
			}
			
			// A transferred leadership or vanished recruiter cannot authorize launch.
			final Player recruiter = World.getPlayer(s.getLeaderId());
			final Party recruitingParty = (recruiter != null) ? recruiter.getParty() : null;
			if ((recruiter == null) || !recruiter.isOnline() || !PhantomManager.isPhantom(recruiter) || ((recruitingParty != null) && !recruitingParty.isLeader(recruiter)))
			{
				s.transition(RecruitmentState.CANCELLED, now);
				sessionsCancelled.incrementAndGet();
				_sessions.remove(s.getSessionId());
				continue;
			}

			// Phase 11: Reconcile pending live invites & real Party membership before evaluating composition.
			syncLivePartyMembership(s, now);
			
			// Staggered organic join of solo phantoms matching missing roles.
			if ((s.getState() == RecruitmentState.RECRUITING) && (now >= s._nextPhantomJoinMs))
			{
				tryJoinSoloPhantom(s, now);
				s._nextPhantomJoinMs = now + PHANTOM_JOIN_MIN_DELAY_MS + Rnd.get((int) (PHANTOM_JOIN_MAX_DELAY_MS - PHANTOM_JOIN_MIN_DELAY_MS));
			}
			
			// Periodic anti-spam shout reminder.
			if ((s.getState() == RecruitmentState.RECRUITING) && ((now - s._lastShoutMs) >= SHOUT_COOLDOWN_MS))
			{
				final Player leader = World.getPlayer(s.getLeaderId());
				if ((leader != null) && leader.isOnline() && !leader.isDead())
				{
					sendRecruitmentShout(s, leader, now);
				}
			}
			
			final RecruitmentState next = evaluateSessionState(s, now);
			if (next == RecruitmentState.LAUNCHING)
			{
				launchSession(s, now);
			}
			else if (next == RecruitmentState.CANCELLED)
			{
				s.transition(RecruitmentState.CANCELLED, now);
				sessionsCancelled.incrementAndGet();
				_sessions.remove(s.getSessionId());
			}
		}
		
		// 2. Periodically open new RB or Catacomb LFP sessions when below cap.
		if ((getOpenCount() < PhantomConfig.DYNAMIC_LFP_MAX_OPEN) && ((now - _lastOpenAttemptMs) >= 40_000L))
		{
			_lastOpenAttemptMs = now;
			final List<BossCandidate> bosses = PhantomRaidBossCoordinator.getInstance().findAvailableRaidBossesForLfp();
			if (!bosses.isEmpty() && (Rnd.get(100) < 65))
			{
				tryOpenRaidSession(bosses.get(Rnd.get(bosses.size())));
			}
			else
			{
				tryOpenCatacombTrainSession();
			}
		}
	}
	
	public boolean isGatheringCatacombParty(int leaderId)
	{
		for (RecruitmentSession session : _sessions.values())
		{
			if ((session.getLeaderId() == leaderId) && (session.getGoal() == RecruitmentGoal.CATACOMB_TRAIN)
				&& ((session.getState() == RecruitmentState.RECRUITING) || (session.getState() == RecruitmentState.LAUNCHING)))
			{
				return true;
			}
		}
		return false;
	}

	/** Keeps eligible phantoms at a stock entrance while its local party forms. */
	public boolean shouldWaitAtCatacomb(Player player, long now)
	{
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED || !PhantomManager.isPhantom(player))
		{
			return false;
		}
		final Party party = player.getParty();
		final Player partyLeader = party == null ? null : party.getLeader();
		for (RecruitmentSession session : _sessions.values())
		{
			if ((session.getGoal() != RecruitmentGoal.CATACOMB_TRAIN) || (session.getState() != RecruitmentState.RECRUITING)
				|| (now - session.getCreatedMs() >= RECRUIT_TIMEOUT_MS)
				|| !isLevelCompatible(player.getLevel(), session.getLeaderLevel(), session.getTargetLevel()))
			{
				continue;
			}
			final boolean member = (session.getLeaderId() == player.getObjectId())
				|| ((partyLeader != null) && (partyLeader.getObjectId() == session.getLeaderId()));
			if (!member && ((party != null) || !session.needsRole(classifyRole(player.getPlayerClass(), RecruitmentGoal.CATACOMB_TRAIN))))
			{
				continue;
			}
			final PhantomCatacombRoute route = PhantomCatacombRoute.forRoom(session.getTargetLocation());
			if ((route != null) && route.canGather(player))
			{
				return true;
			}
		}
		return false;
	}

	private void tryJoinSoloPhantom(RecruitmentSession s, long now)
	{
		final Player leader = World.getPlayer(s.getLeaderId());
		if ((leader == null) || !leader.isOnline() || leader.isDead())
		{
			return;
		}
		final List<PhantomBrain> brains = new ArrayList<>(PhantomManager.getInstance().getActive());
		Collections.shuffle(brains);
		if (PhantomConfig.RELATIONSHIP_ENABLED && (Rnd.get(100) < 70))
		{
			final PhantomSocialMemory memory = PhantomSocialMemory.getInstance();
			final int leaderId = leader.getObjectId();
			final Map<Integer, Double> scores = new java.util.HashMap<>();
			for (PhantomBrain brain : brains)
			{
				final Player candidate = brain.getPlayer();
				if (candidate != null)
				{
					final int id = candidate.getObjectId();
					scores.put(id, memory.preference(new PhantomSocialMemory.Pair(leaderId, id), now));
				}
			}
			// Stable sort after shuffling: neutral ties stay random and 30% keeps exploration.
			brains.sort(java.util.Comparator.comparingDouble((PhantomBrain b) ->
				(b.getPlayer() != null) ? scores.getOrDefault(b.getPlayer().getObjectId(), 0.0) : 0.0).reversed());
		}
		for (PhantomBrain b : brains)
		{
			final Player cand = b.getPlayer();
			if ((cand == null) || !b.isFree() || !cand.isOnline() || (cand.getObjectId() == s.getLeaderId()))
			{
				continue;
			}
			if (isPlayerInAnySession(cand.getObjectId()) || !isLevelCompatible(cand.getLevel(), s.getLeaderLevel(), s.getTargetLevel()))
			{
				continue;
			}
			if ((s.getGoal() == RecruitmentGoal.CATACOMB_TRAIN) && !PhantomCatacombTask.isLocalRoom(cand, s.getTargetLocation()))
			{
				continue;
			}
			PartyRole role = classifyRole(cand.getPlayerClass(), s.getGoal());
			if (s.getGoal() == RecruitmentGoal.LEVELING)
			{
				if (PhantomBuffEngine.isCompanion(cand) || b.isMerchant())
				{
					continue;
				}
				final boolean canBuff = PhantomBuffEngine.isBufferClass(cand.getPlayerClass()) && (cand.getLevel() >= 20);
				if (role == PartyRole.BUFFER)
				{
					if (!canBuff)
					{
						continue;
					}
				}
				else if (s.missingCountFor(PartyRole.BUFFER) > 0)
				{
					continue; // buffer first
				}
				else if (role != PartyRole.BUFFER)
				{
					role = PartyRole.DD;
				}
			}
			if (!s.needsRole(role))
			{
				continue;
			}
			if (s.addMemberInternal(cand.getObjectId(), role, false))
			{
				Party party = leader.getParty();
				if (party == null)
				{
					party = new Party(leader, PartyDistributionType.RANDOM);
					leader.setParty(party);
				}
				if (!party.isLeader(leader) || (party.getMemberCount() >= MAX_PARTY_SIZE) || cand.isInParty())
				{
					s.removeMemberInternal(cand.getObjectId());
					continue;
				}
				// Native join updates both the real party list and the player's party reference.
				cand.joinParty(party);
				if ((cand.getParty() == party) && party.containsPlayer(cand))
				{
					if (s.getGoal() == RecruitmentGoal.CATACOMB_TRAIN)
					{
						b.followLeader(leader, now + 5 * 60_000L);
					}
					else if (s.getGoal() == RecruitmentGoal.LEVELING)
					{
						b.followLeader(leader, Long.MAX_VALUE);
					}
					if (PhantomConfig.RELATIONSHIP_ENABLED)
					{
						final PhantomSocialMemory memory = PhantomSocialMemory.getInstance();
						memory.recordPartyJoined(new PhantomSocialMemory.Pair(leader.getObjectId(), cand.getObjectId()), now);
						memory.recordPartyJoined(new PhantomSocialMemory.Pair(cand.getObjectId(), leader.getObjectId()), now);
					}
					phantomJoined.incrementAndGet();
					return;
				}
				s.removeMemberInternal(cand.getObjectId());
			}
		}
	}
	
	private void launchSession(RecruitmentSession s, long now)
	{
		final Player leader = World.getPlayer(s.getLeaderId());
		if (s.getGoal() == RecruitmentGoal.CATACOMB_TRAIN)
		{
			final PhantomBrain brain = (leader != null) ? PhantomManager.getInstance().getBrain(leader) : null;
			final Party party = (leader != null) ? leader.getParty() : null;
			final Player healer = (party != null) ? party.getMembers().stream()
				.filter(p -> (p != leader) && p.isOnline() && !p.isDead() && (p.getParty() == party) && (classifyRole(p.getPlayerClass(), s.getGoal()) == PartyRole.HEALER))
				.findFirst().orElse(null) : null;
			if ((brain == null) || !PhantomCatacombTask.isLocalRoom(leader, s.getTargetLocation()) || !brain.offerCatacombTrain(party, healer, s.getTargetLocation(), now))
			{
				s.transition(RecruitmentState.CANCELLED, now);
				sessionsCancelled.incrementAndGet();
				return;
			}
		}
		if (s.getGoal() == RecruitmentGoal.LEVELING)
		{
			// Levelling party: the leader keeps farming with its followers; the buff engine pairs the buffer.
			final Party party = (leader != null) ? leader.getParty() : null;
			if (party != null)
			{
				for (Player m : party.getMembers())
				{
					final PhantomBrain mb = (m != leader) ? PhantomManager.getInstance().getBrain(m) : null;
					if (mb != null)
					{
						mb.followLeader(leader, Long.MAX_VALUE);
					}
				}
			}
		}
		s.transition(RecruitmentState.LAUNCHING, now);
		partiesFormed.incrementAndGet();
		if ((leader != null) && leader.isOnline() && !leader.isDead())
		{
			if (leader.isInParty())
			{
				PhantomChat.party(leader, "Комплект собран, выдвигаемся на " + s.getTargetName() + "!");
			}
			if ((s.getGoal() == RecruitmentGoal.RAID_BOSS) && (s.getBoss() != null))
			{
				PhantomRaidBossCoordinator.getInstance().launchAdHocExpedition(s.getLeaderId(), s.getMemberIds(), s.getBoss());
			}
		}
		s.transition(RecruitmentState.ACTIVE, now);
		if (PhantomConfig.EPISODE_LEARNING_ENABLED && (leader != null) && (leader.getPlayerClass() != null))
		{
			final int lvl = leader.getLevel();
			final int pSize = Math.max(2, s.getMemberIds() != null ? s.getMemberIds().size() : 2);
			final PhantomEpisodeJournal.EpisodeContext pc = new PhantomEpisodeJournal.EpisodeContext(lvl, PhantomLearningEngine.levelBracket(lvl), leader.getPlayerClass().getId(), PhantomLearningEngine.resolveArchetype(leader), "NG", leader.getBuffCount(), true, "PARTY_LFP", pSize, s.getGoal().name(), s.getTargetName(), s.getTargetName(), "", "DIRECT", "BALANCED", "DAY", pSize);
			final PhantomEpisodeJournal.EpisodeOutcome po = new PhantomEpisodeJournal.EpisodeOutcome(lvl * 1800.0, lvl * 350.0, 0, 0, 0, Math.max(1000L, now - s.getCreatedMs()), true, "");
			PhantomEpisodeJournal.getInstance().record(leader.getObjectId(), PhantomEpisodeJournal.EpisodeType.PARTY_SESSION, pc, po, now);
		}
	}
	
	/** Returns true when evolution favors forming/joining a party over solo farming for this phantom. */
	/** Assembles an Interlude meta party (WARRIOR_PARTY, MAGE_PARTY, DESTROYER_TRAIN, LEVELING_DUO, LEVELING_TRIO) from a mixed candidate pool. */
	public static PhantomCombatMeta.AssembledParty assembleMetaParty(String templateId, List<PhantomCombatMeta.PartyCandidate> pool, int targetLevel)
	{
		return PhantomCombatMeta.getInstance().assembleParty(templateId, pool, targetLevel, MAX_PARTY_LEVEL_GAP);
	}
	
	/** Picks an optimal hunting spot fitting the assembled meta party type, bounded by server stage and tuned by PhantomTacticEvolution. */
	public static PhantomInterludeAtlas.AtlasSpot pickSpotForMetaParty(int leaderId, String templateId, int avgLevel, String stageName, long nowMs)
	{
		return PhantomCombatMeta.getInstance().selectOptimalSpotForParty(leaderId, templateId, avgLevel, stageName, nowMs);
	}
	
	public static boolean prefersPartyOverSolo(int phantomId, String archetype, int level, long nowMs)
	{
		if (!PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			return true;
		}
		final String mode = PhantomTacticEvolution.getInstance().choosePartyMode(phantomId, archetype, level, "ANY", null, nowMs);
		return !"SOLO".equals(mode);
	}
	
	private void sendRecruitmentShout(RecruitmentSession s, Player leader, long now)
	{
		final String line = buildShoutText(s, Rnd.get(100) < 80);
		if (PhantomTuringGuard.getInstance().allowChatLine(line, now))
		{
			PhantomChat.shout(leader, ChatType.SHOUT, line);
			s._lastShoutMs = now;
			s._shoutsSent++;
		}
	}
	
	private Player pickEligibleLeader(int targetLevel, RecruitmentGoal goal)
	{
		final List<PhantomBrain> brains = new ArrayList<>(PhantomManager.getInstance().getActive());
		Collections.shuffle(brains);
		for (PhantomBrain b : brains)
		{
			final Player p = b.getPlayer();
			if ((p == null) || !p.isOnline() || p.isDead() || p.isInParty() || p.isInStoreMode())
			{
				continue;
			}
			if (!isPlayerInAnySession(p.getObjectId()) && (Math.abs(p.getLevel() - targetLevel) <= Math.min(10, MAX_PARTY_LEVEL_GAP)))
			{
				return p;
			}
		}
		return null;
	}
	
	private boolean isPlayerInAnySession(int objectId)
	{
		for (RecruitmentSession s : _sessions.values())
		{
			if ((s.getState() != RecruitmentState.CANCELLED) && s.hasMember(objectId))
			{
				return true;
			}
		}
		return false;
	}
	
	public int getOpenCount()
	{
		int open = 0;
		for (RecruitmentSession s : _sessions.values())
		{
			if (s.getState() == RecruitmentState.RECRUITING)
			{
				open++;
			}
		}
		return open;
	}
	
	public String stats()
	{
		return "lfp[open=" + getOpenCount()
			+ " formed=" + partiesFormed.get()
			+ " cancelled=" + sessionsCancelled.get()
			+ " liveJoined=" + liveJoined.get()
			+ " phantomJoined=" + phantomJoined.get() + "]";
	}
	
	public void clear()
	{
		_sessions.clear();
		sessionsOpened.set(0);
		partiesFormed.set(0);
		sessionsCancelled.set(0);
		liveJoined.set(0);
		phantomJoined.set(0);
		_lastOpenAttemptMs = 0L;
	}
	
	public static PhantomPartyRecruiter getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomPartyRecruiter INSTANCE = new PhantomPartyRecruiter();
	}

	/** Opens (or returns the existing) levelling LFP session for a phantom that needs a buffer. */
	public RecruitmentSession openLevelingSession(Player leader, long nowMs)
	{
		if (!PhantomConfig.DYNAMIC_LFP_ENABLED || (leader == null) || !leader.isOnline() || leader.isDead() || leader.isInParty())
		{
			return null;
		}
		for (RecruitmentSession existing : _sessions.values())
		{
			if ((existing.getLeaderId() == leader.getObjectId()) && (existing.getState() != RecruitmentState.CANCELLED))
			{
				return existing;
			}
		}
		if (_sessions.size() >= Math.max(1, PhantomConfig.DYNAMIC_LFP_MAX_OPEN))
		{
			return null;
		}
		final RecruitmentSession session = new RecruitmentSession(_nextSessionId.getAndIncrement(), RecruitmentGoal.LEVELING, leader.getObjectId(), leader.getName(), leader.getLevel(), classifyRole(leader.getPlayerClass(), RecruitmentGoal.LEVELING), "levelling", leader.getLevel(), null, leader.getLocation(), defaultLevelingSlots(), nowMs);
		_sessions.put(session.getSessionId(), session);
		sessionsOpened.incrementAndGet();
		return session;
	}

	/** @return true if the player leads or belongs to a live levelling LFP session. */
	public boolean isInLevelingSession(int objectId)
	{
		for (RecruitmentSession s : _sessions.values())
		{
			if ((s.getGoal() == RecruitmentGoal.LEVELING) && (s.getState() != RecruitmentState.CANCELLED) && s.hasMember(objectId))
			{
				return true;
			}
		}
		return false;
	}
}
