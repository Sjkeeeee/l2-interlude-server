/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 3: Real Constant Parties / CPs).
 */
package org.l2jmobius.gameserver.custom.phantom.social;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.network.enums.ChatType;

/**
 * Forms and coordinates authentic Interlude Constant Parties (CPs) of 5-9 members
 * (scaling gracefully down to 3-4 for smaller ZBT spawns) with balanced archetypes
 * (Tank, Healer, Buffer, Bard, DD), a designated Main Assist (MA), and occasional LFP shouts.
 */
public final class PhantomConstantPartyManager
{
	private static final Logger LOGGER = Logger.getLogger(PhantomConstantPartyManager.class.getName());
	
	public enum Role
	{
		TANK,
		HEALER,
		BUFFER,
		BARD,
		DD_MELEE,
		DD_ARCHER,
		DD_NUKER,
		SUMMONER,
		SPOILER
	}
	
	/** Lightweight candidate descriptor used both at runtime and in unit tests. */
	public record MemberCandidate(int objectId, int level, PlayerClass playerClass, Role role)
	{
		public MemberCandidate(int objectId, int level, PlayerClass playerClass)
		{
			this(objectId, level, playerClass, classifyRole(playerClass));
		}
	}
	
	public static final class ConstantParty
	{
		private final int _cpId;
		private final int _leaderId;
		private volatile int _mainAssistId;
		private final Set<Integer> _memberIds = ConcurrentHashMap.newKeySet();
		private final long _createdAt;
		private volatile long _lastRecruitShoutAt;
		
		ConstantParty(int cpId, int leaderId, int mainAssistId, Collection<Integer> members, long now)
		{
			_cpId = cpId;
			_leaderId = leaderId;
			_mainAssistId = mainAssistId;
			_memberIds.addAll(members);
			_createdAt = now;
			_lastRecruitShoutAt = now;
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
		
		public Set<Integer> getMemberIds()
		{
			return Collections.unmodifiableSet(_memberIds);
		}
		
		public int size()
		{
			return _memberIds.size();
		}
		
		public long getCreatedAt()
		{
			return _createdAt;
		}
	}
	
	private final Map<Integer, ConstantParty> _cps = new ConcurrentHashMap<>();
	private final Map<Integer, Integer> _playerToCp = new ConcurrentHashMap<>();
	private final AtomicInteger _nextCpId = new AtomicInteger(1);
	private final AtomicLong _formedTotal = new AtomicLong();
	private final AtomicLong _lfpShouts = new AtomicLong();
	
	private PhantomConstantPartyManager()
	{
	}
	
	/**
	 * Classifies any Interlude {@link PlayerClass} into its CP archetype role.
	 */
	public static Role classifyRole(PlayerClass pc)
	{
		if (pc == null)
		{
			return Role.DD_MELEE;
		}
		return switch (pc)
		{
			case PALADIN, PHOENIX_KNIGHT, DARK_AVENGER, HELL_KNIGHT, TEMPLE_KNIGHT, EVA_TEMPLAR, SHILLIEN_KNIGHT, SHILLIEN_TEMPLAR, KNIGHT, ELVEN_KNIGHT, PALUS_KNIGHT -> Role.TANK;
			case BISHOP, CARDINAL, ELDER, EVA_SAINT, SHILLIEN_ELDER, SHILLIEN_SAINT, CLERIC, ORACLE, SHILLIEN_ORACLE -> Role.HEALER;
			case PROPHET, HIEROPHANT, OVERLORD, DOMINATOR, WARCRYER, DOOMCRYER, ORC_MAGE, ORC_SHAMAN -> Role.BUFFER;
			case SWORDSINGER, SWORD_MUSE, BLADEDANCER, SPECTRAL_DANCER -> Role.BARD;
			case HAWKEYE, SAGITTARIUS, SILVER_RANGER, MOONLIGHT_SENTINEL, PHANTOM_RANGER, GHOST_SENTINEL -> Role.DD_ARCHER;
			case SORCERER, ARCHMAGE, NECROMANCER, SOULTAKER, SPELLSINGER, MYSTIC_MUSE, SPELLHOWLER, STORM_SCREAMER, WIZARD, ELVEN_WIZARD, DARK_WIZARD, MAGE, ELVEN_MAGE, DARK_MAGE -> Role.DD_NUKER;
			case WARLOCK, ARCANA_LORD, ELEMENTAL_SUMMONER, ELEMENTAL_MASTER, PHANTOM_SUMMONER, SPECTRAL_MASTER -> Role.SUMMONER;
			case SCAVENGER, BOUNTY_HUNTER, FORTUNE_SEEKER, DWARVEN_FIGHTER -> Role.SPOILER;
			default -> Role.DD_MELEE;
		};
	}
	
	/**
	 * Scores a CP's role composition (0..100). Rewards balanced Interlude setups:
	 * Tank + Healer + Buffer + Bard + DDs, with diminishing returns on redundant duplicates.
	 */
	public static int scoreComposition(Collection<Role> roles)
	{
		if ((roles == null) || roles.isEmpty())
		{
			return 0;
		}
		int score = Math.min(30, roles.size() * 4);
		final Set<Role> distinct = EnumSet.noneOf(Role.class);
		int tanks = 0;
		int healers = 0;
		int buffers = 0;
		int bards = 0;
		int dds = 0;
		for (Role r : roles)
		{
			distinct.add(r);
			switch (r)
			{
				case TANK -> tanks++;
				case HEALER -> healers++;
				case BUFFER -> buffers++;
				case BARD -> bards++;
				default -> dds++;
			}
		}
		if (tanks >= 1)
		{
			score += 18;
		}
		if (healers >= 1)
		{
			score += 20;
		}
		if (buffers >= 1)
		{
			score += 14;
		}
		if (bards >= 1)
		{
			score += 12;
		}
		if (dds >= 2)
		{
			score += 14;
		}
		else if (dds == 1)
		{
			score += 7;
		}
		score += Math.min(10, distinct.size() * 2);
		// Slight penalty for over-stacking >2 healers or >2 tanks in one CP.
		if (tanks > 2)
		{
			score -= (tanks - 2) * 8;
		}
		if (healers > 2)
		{
			score -= (healers - 2) * 8;
		}
		return Math.max(0, Math.min(100, score));
	}
	
	/**
	 * Selects the Main Assist (MA) from CP members:
	 * 1) Tank (highest level)
	 * 2) Melee DD / Spoiler (highest level)
	 * 3) Archer / Nuker / Summoner (highest level)
	 * 4) Fallback: highest-level member.
	 */
	public static MemberCandidate selectMainAssist(List<MemberCandidate> members)
	{
		if ((members == null) || members.isEmpty())
		{
			return null;
		}
		return members.stream().max(Comparator.comparingInt((MemberCandidate m) -> maRolePriority(m.role())).thenComparingInt(MemberCandidate::level).thenComparingInt(MemberCandidate::objectId)).orElse(members.get(0));
	}
	
	private static int maRolePriority(Role role)
	{
		return switch (role)
		{
			case TANK -> 5;
			case DD_MELEE, SPOILER -> 4;
			case DD_ARCHER -> 3;
			case DD_NUKER, SUMMONER -> 2;
			case BARD, BUFFER -> 1;
			case HEALER -> 0;
		};
	}
	
	/**
	 * Groups candidate phantoms into level-bracketed CPs (target 5..9 members, scaling down to minSize
	 * for smaller populations) while optimizing role balance within each bracket.
	 */
	public static List<List<MemberCandidate>> groupByLevelBracket(List<MemberCandidate> candidates, int maxLevelGap, int minSize, int maxSize)
	{
		if ((candidates == null) || (candidates.size() < Math.max(2, minSize)))
		{
			return List.of();
		}
		final int clampedMin = Math.max(2, minSize);
		final int clampedMax = Math.max(clampedMin, Math.min(9, maxSize));
		final int gap = Math.max(1, maxLevelGap);
		
		final List<MemberCandidate> sorted = new ArrayList<>(candidates);
		sorted.sort(Comparator.comparingInt(MemberCandidate::level).thenComparingInt(MemberCandidate::objectId));
		
		final List<List<MemberCandidate>> groups = new ArrayList<>();
		final List<MemberCandidate> pool = new ArrayList<>(sorted);
		
		while (pool.size() >= clampedMin)
		{
			final MemberCandidate anchor = pool.get(0);
			final List<MemberCandidate> bracket = new ArrayList<>();
			for (MemberCandidate c : pool)
			{
				if ((c.level() - anchor.level()) <= gap)
				{
					bracket.add(c);
				}
			}
			if (bracket.size() < clampedMin)
			{
				pool.remove(0);
				continue;
			}
			// Pick up to clampedMax members maximizing role diversity.
			final int targetSize = Math.min(clampedMax, bracket.size() >= 5 ? Math.min(clampedMax, Math.max(5, bracket.size())) : bracket.size());
			final List<MemberCandidate> chosen = new ArrayList<>(targetSize);
			final Set<Role> covered = EnumSet.noneOf(Role.class);
			final List<MemberCandidate> remaining = new ArrayList<>(bracket);
			
			// Pass 1: pick one of each key archetype (Tank, Healer, Buffer, Bard, DD).
			final Role[] priorityOrder =
			{
				Role.TANK,
				Role.HEALER,
				Role.BUFFER,
				Role.BARD,
				Role.DD_MELEE,
				Role.DD_ARCHER,
				Role.DD_NUKER,
				Role.SPOILER,
				Role.SUMMONER
			};
			for (Role want : priorityOrder)
			{
				if (chosen.size() >= targetSize)
				{
					break;
				}
				for (int i = 0; i < remaining.size(); i++)
				{
					if (remaining.get(i).role() == want)
					{
						chosen.add(remaining.remove(i));
						covered.add(want);
						break;
					}
				}
			}
			// Pass 2: fill remaining slots with DDs / any remaining bracket members.
			while ((chosen.size() < targetSize) && !remaining.isEmpty())
			{
				chosen.add(remaining.remove(0));
			}
			groups.add(chosen);
			pool.removeAll(chosen);
		}
		return groups;
	}
	
	/**
	 * Periodic tick scheduled by {@link PhantomManager}: cleans up dissolved CPs, forms new balanced
	 * CPs from free active phantoms, and occasionally shouts authentic LFP recruitment lines.
	 */
	public void tick()
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.CP_ENABLED)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		try
		{
			cleanup(now);
			formNewCps(now);
			maybeShoutRecruit(now);
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: CP tick error: " + e.getMessage());
		}
	}
	
	private void cleanup(long now)
	{
		for (ConstantParty cp : new ArrayList<>(_cps.values()))
		{
			final Player leader = World.getPlayer(cp.getLeaderId());
			if ((leader == null) || !leader.isOnline() || !leader.isInParty() || (leader.getParty().getMemberCount() < 2))
			{
				dissolve(cp);
				continue;
			}
			// Refresh member set from live Party.
			cp._memberIds.removeIf(id ->
			{
				final Player m = World.getPlayer(id);
				final boolean gone = (m == null) || !m.isOnline() || (m.getParty() != leader.getParty());
				if (gone)
				{
					_playerToCp.remove(id);
				}
				return gone;
			});
			if (cp._memberIds.size() < 2)
			{
				dissolve(cp);
				continue;
			}
			// Re-verify Main Assist is still online in the CP.
			if (!cp._memberIds.contains(cp._mainAssistId))
			{
				cp._mainAssistId = cp._leaderId;
			}
		}
	}
	
	private void formNewCps(long now)
	{
		final int maxCps = Math.max(1, PhantomConfig.CP_MAX_ACTIVE);
		if (_cps.size() >= maxCps)
		{
			return;
		}
		final List<PhantomBrain> eligibleBrains = new ArrayList<>();
		final List<MemberCandidate> candidates = new ArrayList<>();
		final Map<Integer, PhantomBrain> byId = new ConcurrentHashMap<>();
		
		for (PhantomBrain b : PhantomManager.getInstance().getActive())
		{
			final Player p = b.getPlayer();
			if ((p == null) || !p.isOnline() || p.isDead() || p.isInParty() || p.isInStoreMode() || b.isFollowing() || b.isMerchant() || _playerToCp.containsKey(p.getObjectId())
				|| (p.getLevel() < PhantomConfig.MAIN_TOWN_LEVEL)
				|| org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.boundToCompanion(org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.isCompanion(p), p.getVariables().getInt(org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.VAR_BUFFER_ALT, 0) > 0))
			{
				continue;
			}
			if ((b.getState() == PhantomBrain.State.RETURN) || (b.getState() == PhantomBrain.State.SHOP) || (b.getState() == PhantomBrain.State.TASK))
			{
				continue;
			}
			if (PhantomPartyRecruiter.getInstance().shouldWaitAtCatacomb(p, now))
			{
				continue;
			}
			eligibleBrains.add(b);
			candidates.add(new MemberCandidate(p.getObjectId(), p.getLevel(), p.getPlayerClass()));
			byId.put(p.getObjectId(), b);
		}
		
		final int minSize = Math.max(3, PhantomConfig.CP_MIN_SIZE);
		final int maxSize = Math.min(9, Math.max(minSize, PhantomConfig.CP_MAX_SIZE));
		final List<List<MemberCandidate>> brackets = groupByLevelBracket(candidates, PhantomConfig.CP_LEVEL_GAP, minSize, maxSize);
		
		for (List<MemberCandidate> group : brackets)
		{
			if (_cps.size() >= maxCps)
			{
				break;
			}
			final MemberCandidate ma = selectMainAssist(group);
			final PhantomBrain leaderBrain = byId.get(ma.objectId());
			if ((leaderBrain == null) || (leaderBrain.getPlayer() == null) || leaderBrain.getPlayer().isInParty())
			{
				continue;
			}
			final Player leader = leaderBrain.getPlayer();
			final Party party = new Party(leader, PartyDistributionType.FINDERS_KEEPERS);
			leader.setParty(party);
			leaderBrain.setGroupLeader(true);
			
			final List<Integer> joinedIds = new ArrayList<>();
			joinedIds.add(leader.getObjectId());
			final long until = now + (Rnd.get(PhantomConfig.PARTY_MIN_MINUTES, PhantomConfig.PARTY_MAX_MINUTES) * 60_000L);
			
			for (MemberCandidate mc : group)
			{
				if (mc.objectId() == leader.getObjectId())
				{
					continue;
				}
				final PhantomBrain mb = byId.get(mc.objectId());
				if ((mb == null) || (mb.getPlayer() == null) || mb.getPlayer().isInParty() || mb.getPlayer().isDead())
				{
					continue;
				}
				final Player member = mb.getPlayer();
				member.joinParty(party);
				mb.followLeader(leader, until);
				joinedIds.add(member.getObjectId());
			}
			
			if (joinedIds.size() >= 2)
			{
				final int cpId = _nextCpId.getAndIncrement();
				final ConstantParty cp = new ConstantParty(cpId, leader.getObjectId(), ma.objectId(), joinedIds, now);
				_cps.put(cpId, cp);
				for (int id : joinedIds)
				{
					_playerToCp.put(id, cpId);
				}
				_formedTotal.incrementAndGet();
			}
		}
	}
	
	private void maybeShoutRecruit(long now)
	{
		if (!PhantomConfig.CHAT_ENABLED)
		{
			return;
		}
		for (ConstantParty cp : _cps.values())
		{
			if ((cp.size() >= 9) || ((now - cp._lastRecruitShoutAt) < 180_000L))
			{
				continue;
			}
			if (Rnd.get(100) >= 25)
			{
				continue;
			}
			final Player leader = World.getPlayer(cp.getLeaderId());
			if ((leader == null) || !leader.isSpawned() || leader.isDead())
			{
				continue;
			}
			final PhantomBrain brain = PhantomManager.getInstance().getBrain(leader);
			final String spot = (brain != null) && (brain.getSpot() != null) && (brain.getSpot().nameRu() != null) ? brain.getSpot().nameRu() : "кач";
			final String line = PhantomChat.line("cp_lfp_recruit", PhantomChat.persona(leader), Map.of("spot", spot, "level", String.valueOf(leader.getLevel())));
			if (line != null)
			{
				PhantomChat.shout(leader, ChatType.SHOUT, line);
				cp._lastRecruitShoutAt = now;
				_lfpShouts.incrementAndGet();
			}
		}
	}
	
	private void dissolve(ConstantParty cp)
	{
		_cps.remove(cp.getCpId());
		for (int id : cp._memberIds)
		{
			_playerToCp.remove(id);
		}
	}
	
	/**
	 * @return the live Main Assist {@link Player} for this phantom's CP, or null if not in a CP.
	 */
	public Player getMainAssist(Player phantom)
	{
		if (phantom == null)
		{
			return null;
		}
		final Integer cpId = _playerToCp.get(phantom.getObjectId());
		if (cpId == null)
		{
			return null;
		}
		final ConstantParty cp = _cps.get(cpId);
		if (cp == null)
		{
			return null;
		}
		return World.getPlayer(cp.getMainAssistId());
	}
	
	public Collection<ConstantParty> getActiveConstantParties()
	{
		return Collections.unmodifiableCollection(_cps.values());
	}
	
	public ConstantParty getConstantParty(int playerId)
	{
		final Integer cpId = _playerToCp.get(playerId);
		return (cpId == null) ? null : _cps.get(cpId);
	}
	
	public boolean isInConstantParty(int playerId)
	{
		return _playerToCp.containsKey(playerId);
	}
	
	public void removePhantom(int playerId)
	{
		final Integer cpId = _playerToCp.remove(playerId);
		if (cpId != null)
		{
			final ConstantParty cp = _cps.get(cpId);
			if (cp != null)
			{
				cp._memberIds.remove(playerId);
				if (cp._memberIds.size() < 2)
				{
					dissolve(cp);
				}
			}
		}
	}
	
	public int getActiveCpCount()
	{
		return _cps.size();
	}
	
	public int getActiveCpMemberCount()
	{
		int total = 0;
		for (ConstantParty cp : _cps.values())
		{
			total += cp.size();
		}
		return total;
	}
	
	public void clear()
	{
		_cps.clear();
		_playerToCp.clear();
		_formedTotal.set(0);
		_lfpShouts.set(0);
	}
	
	public String stats()
	{
		return "cp[count=" + getActiveCpCount() + " members=" + getActiveCpMemberCount() + " formed=" + _formedTotal.get() + " lfp=" + _lfpShouts.get() + "]";
	}
	
	public static PhantomConstantPartyManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomConstantPartyManager INSTANCE = new PhantomConstantPartyManager();
	}
}
