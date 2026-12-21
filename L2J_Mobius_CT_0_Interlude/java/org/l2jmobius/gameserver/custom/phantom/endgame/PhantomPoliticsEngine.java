/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.endgame;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomClans;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.network.enums.ChatType;

/**
 * Organic Interlude clan politics and rivalry engine.<br>
 * Tracks inter-clan rivalry scores driven by PvP kills, KS clashes, and contested hunting spots. When rivalry
 * between two phantom clans crosses threshold, declares bilateral phantom-vs-phantom clan wars with cooldowns
 * and peace treaties. NEVER declares war on a live-player clan unless {@code PoliticsAllowWarOnLiveClans = True}.
 */
public final class PhantomPoliticsEngine
{
	public enum RivalryReason
	{
		PVP_KILL(15),
		KS_CLASH(6),
		SPOT_CONTEST(10),
		BOSS_CONTEST(20);
		
		private final int _defaultPoints;
		
		RivalryReason(int defaultPoints)
		{
			_defaultPoints = defaultPoints;
		}
		
		public int defaultPoints()
		{
			return _defaultPoints;
		}
	}
	
	public record ClanPair(int lowId, int highId)
	{
		public static ClanPair of(int clanA, int clanB)
		{
			return (clanA <= clanB) ? new ClanPair(clanA, clanB) : new ClanPair(clanB, clanA);
		}
	}
	
	public static final class RivalryState
	{
		private int _score;
		private long _lastEventMs;
		private boolean _warActive;
		private long _warStartedMs;
		private long _lastWarEndedMs;
		
		synchronized void addScore(int delta, long nowMs)
		{
			_score = Math.max(0, Math.min(200, _score + delta));
			_lastEventMs = nowMs;
		}
		
		synchronized void decay(int amount)
		{
			if (!_warActive && (_score > 0))
			{
				_score = Math.max(0, _score - amount);
			}
		}
		
		synchronized void startWar(long nowMs)
		{
			_warActive = true;
			_warStartedMs = nowMs;
		}
		
		synchronized void endWar(long nowMs)
		{
			_warActive = false;
			_lastWarEndedMs = nowMs;
			_score = Math.max(0, _score / 3);
		}
		
		public synchronized int score()
		{
			return _score;
		}
		
		public synchronized boolean warActive()
		{
			return _warActive;
		}
		
		public synchronized long warStartedMs()
		{
			return _warStartedMs;
		}
		
		public synchronized long lastWarEndedMs()
		{
			return _lastWarEndedMs;
		}
		
		public synchronized long lastEventMs()
		{
			return _lastEventMs;
		}
	}
	
	private static final class SingletonHolder
	{
		static final PhantomPoliticsEngine INSTANCE = new PhantomPoliticsEngine();
	}
	
	public static PhantomPoliticsEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private final Map<ClanPair, RivalryState> _rivalries = new ConcurrentHashMap<>();
	private final AtomicInteger _warsDeclaredTotal = new AtomicInteger();
	private final AtomicInteger _peaceTreatiesTotal = new AtomicInteger();
	
	private PhantomPoliticsEngine()
	{
	}
	
	/** Record a rivalry incident between two distinct clans. */
	public void recordEvent(int clanIdA, int clanIdB, RivalryReason reason)
	{
		recordEvent(clanIdA, clanIdB, reason, reason == null ? 5 : reason.defaultPoints(), System.currentTimeMillis());
	}
	
	public void recordEvent(int clanIdA, int clanIdB, RivalryReason reason, int points, long nowMs)
	{
		if ((clanIdA <= 0) || (clanIdB <= 0) || (clanIdA == clanIdB) || (points <= 0))
		{
			return;
		}
		final ClanPair pair = ClanPair.of(clanIdA, clanIdB);
		final RivalryState state = _rivalries.computeIfAbsent(pair, k -> new RivalryState());
		state.addScore(points, nowMs);
	}
	
	/**
	 * Evaluate whether war may be declared between two clans.
	 * Hard safety rule: NEVER declares war on a live-player clan unless PoliticsAllowWarOnLiveClans = True.
	 */
	public boolean canDeclareWar(int clanIdA, int clanIdB, boolean aIsPhantom, boolean bIsPhantom, long nowMs)
	{
		if (!PhantomConfig.POLITICS_ENABLED || (clanIdA <= 0) || (clanIdB <= 0) || (clanIdA == clanIdB))
		{
			return false;
		}
		if ((!aIsPhantom || !bIsPhantom) && !PhantomConfig.POLITICS_ALLOW_WAR_ON_LIVE_CLANS)
		{
			return false;
		}
		final ClanPair pair = ClanPair.of(clanIdA, clanIdB);
		final RivalryState state = _rivalries.get(pair);
		if ((state == null) || state.warActive())
		{
			return false;
		}
		if (state.score() < PhantomConfig.POLITICS_WAR_THRESHOLD)
		{
			return false;
		}
		final long cooldownMs = PhantomConfig.POLITICS_WAR_COOLDOWN_MIN * 60_000L;
		if ((state.lastWarEndedMs() > 0L) && ((nowMs - state.lastWarEndedMs()) < cooldownMs))
		{
			return false;
		}
		if (activeWarCount() >= PhantomConfig.POLITICS_MAX_WARS)
		{
			return false;
		}
		return true;
	}
	
	/** Mark war active in internal state (used both by live tick and standalone unit tests). */
	public boolean markWarStarted(int clanIdA, int clanIdB, boolean aIsPhantom, boolean bIsPhantom, long nowMs)
	{
		if (!canDeclareWar(clanIdA, clanIdB, aIsPhantom, bIsPhantom, nowMs))
		{
			return false;
		}
		final RivalryState state = _rivalries.get(ClanPair.of(clanIdA, clanIdB));
		if (state == null)
		{
			return false;
		}
		state.startWar(nowMs);
		_warsDeclaredTotal.incrementAndGet();
		return true;
	}
	
	/** Mark war ended in internal state. */
	public void markWarEnded(int clanIdA, int clanIdB, long nowMs)
	{
		final RivalryState state = _rivalries.get(ClanPair.of(clanIdA, clanIdB));
		if ((state != null) && state.warActive())
		{
			state.endWar(nowMs);
			_peaceTreatiesTotal.incrementAndGet();
		}
	}
	
	/** Periodic politics tick: decays old rivalry, declares phantom-vs-phantom wars, and signs peace treaties. */
	public void tick()
	{
		if (!PhantomConfig.POLITICS_ENABLED || !PhantomConfig.CLAN_ENABLED)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final List<Clan> phantomClans = PhantomClans.phantomClans();
		// Gentle background tension between existing phantom clans so politics stays alive even on quiet hours.
		if ((phantomClans.size() >= 2) && (Rnd.get(100) < 20))
		{
			final Clan a = phantomClans.get(Rnd.get(phantomClans.size()));
			final Clan b = phantomClans.get(Rnd.get(phantomClans.size()));
			if ((a != b) && (a.getId() != b.getId()))
			{
				recordEvent(a.getId(), b.getId(), RivalryReason.SPOT_CONTEST, Rnd.get(3, 8), now);
			}
		}
		
		final long maxWarDurationMs = PhantomConfig.POLITICS_WAR_DURATION_MIN * 60_000L;
		for (Map.Entry<ClanPair, RivalryState> entry : _rivalries.entrySet())
		{
			final ClanPair pair = entry.getKey();
			final RivalryState state = entry.getValue();
			state.decay(2);
			
			final Clan c1 = ClanTable.getInstance().getClan(pair.lowId());
			final Clan c2 = ClanTable.getInstance().getClan(pair.highId());
			if ((c1 == null) || (c2 == null))
			{
				state.endWar(now);
				continue;
			}
			final boolean c1Phantom = isPhantomClan(c1);
			final boolean c2Phantom = isPhantomClan(c2);
			
			if (state.warActive())
			{
				if ((now - state.warStartedMs()) >= maxWarDurationMs)
				{
					try
					{
						ClanTable.getInstance().deleteClanWars(c1.getId(), c2.getId());
						ClanTable.getInstance().deleteClanWars(c2.getId(), c1.getId());
					}
					catch (Throwable t)
					{
						// Ignore if already ended.
					}
					markWarEnded(c1.getId(), c2.getId(), now);
				}
				continue;
			}
			
			if ((c1.getLevel() < 3) || (c2.getLevel() < 3))
			{
				continue;
			}
			if (canDeclareWar(c1.getId(), c2.getId(), c1Phantom, c2Phantom, now))
			{
				if (markWarStarted(c1.getId(), c2.getId(), c1Phantom, c2Phantom, now))
				{
					try
					{
						ClanTable.getInstance().storeClanWars(c1.getId(), c2.getId());
						ClanTable.getInstance().storeClanWars(c2.getId(), c1.getId());
					}
					catch (Throwable t)
					{
						// Safe guard if DB/table rejects.
					}
					announceWar(c1, c2);
				}
			}
		}
	}
	
	private static void announceWar(Clan c1, Clan c2)
	{
		final Player leader = (c1.getLeader() != null) ? c1.getLeader().getPlayer() : null;
		if ((leader != null) && PhantomManager.isPhantom(leader))
		{
			final String line = PhantomChat.line("clan_war_declare", PhantomChat.persona(leader), Map.of("name", c2.getName(), "clan", c1.getName()));
			if ((line != null) && !line.isBlank())
			{
				PhantomChat.clan(leader, line);
				if (Rnd.get(100) < 35)
				{
					PhantomChat.shout(leader, ChatType.SHOUT, line);
				}
			}
		}
	}
	
	public static boolean isPhantomClan(Clan clan)
	{
		if ((clan == null) || (clan.getLeader() == null))
		{
			return false;
		}
		final Player leader = clan.getLeader().getPlayer();
		if (leader != null)
		{
			return PhantomManager.isPhantom(leader);
		}
		for (Clan pc : PhantomClans.phantomClans())
		{
			if (pc.getId() == clan.getId())
			{
				return true;
			}
		}
		return false;
	}
	
	/** Snapshot of all current clan rivalries for persistence. */
	public java.util.List<Map.Entry<ClanPair, RivalryState>> snapshotRivalries()
	{
		return new java.util.ArrayList<>(_rivalries.entrySet());
	}
	
	/** Restores a persisted rivalry/war entry cleanly. */
	public void restoreRivalry(int clanIdA, int clanIdB, int score, boolean warActive, long warStartedMs, long lastWarEndedMs, long lastEventMs)
	{
		if ((clanIdA <= 0) || (clanIdB <= 0) || (clanIdA == clanIdB))
		{
			return;
		}
		final ClanPair pair = ClanPair.of(clanIdA, clanIdB);
		final RivalryState state = new RivalryState();
		synchronized (state)
		{
			state._score = Math.max(0, Math.min(200, score));
			state._warActive = warActive;
			state._warStartedMs = warStartedMs;
			state._lastWarEndedMs = lastWarEndedMs;
			state._lastEventMs = lastEventMs;
		}
		_rivalries.put(pair, state);
	}
	
	public RivalryState rivalry(int clanIdA, int clanIdB)
	{
		return _rivalries.get(ClanPair.of(clanIdA, clanIdB));
	}
	
	public int activeWarCount()
	{
		int count = 0;
		for (RivalryState s : _rivalries.values())
		{
			if (s.warActive())
			{
				count++;
			}
		}
		return count;
	}
	
	public int warsDeclaredTotal()
	{
		return _warsDeclaredTotal.get();
	}
	
	public void clear()
	{
		_rivalries.clear();
		_warsDeclaredTotal.set(0);
		_peaceTreatiesTotal.set(0);
	}
	
	public String stats()
	{
		return "pol[wars=" + activeWarCount() + " rivalries=" + _rivalries.size() + " declared=" + _warsDeclaredTotal.get() + "]";
	}
}
