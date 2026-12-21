/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;

/**
 * Phase 5: Subtle, organic "living server" micro-event director on cooldowns (never spammy, strictly gated by {@link PhantomTuringGuard}).
 * <ul>
 * <li><b>Town Gate 1v1 Duels</b>: pairs two idle {@link PhantomPersona.Archetype#PVP_HUNTER} phantoms near Giran/Dion/Gludio outskirts while 1-3 nearby {@link PhantomPersona.Archetype#CASUAL_EXPLORER} phantoms briefly watch &amp; cheer.</li>
 * <li><b>Prime-Time Clan Plaza Gatherings</b>: during evening peak hours, a phantom clan briefly regroups near Giran/Aden plaza before moving out.</li>
 * <li><b>Spot Skirmishes</b>: when two rival phantom clans ({@link PhantomPoliticsEngine}) meet in the same hunting zone, coordinates a brief organic PvP clash.</li>
 * <li><b>Reactive World Pulse</b>: broadcasts occasional non-duplicate Russian ambient lines reacting to live server milestones (RB kills, prime-time onset, market buzz).</li>
 * </ul>
 */
public final class PhantomEventDirector
{
	public static final Set<String> DUEL_TOWNS = Set.of("giran", "dion", "gludio");
	public static final Set<String> PLAZA_TOWNS = Set.of("giran", "aden");
	public static final int MAX_DUEL_LEVEL_DIFF = 5;
	public static final int SKIRMISH_RIVALRY_MIN_SCORE = 30;
	
	public enum EventType
	{
		TOWN_DUEL(180_000L),
		CLAN_PLAZA_GATHERING(300_000L),
		SPOT_SKIRMISH(150_000L),
		WORLD_PULSE(120_000L);
		
		private final long _defaultCooldownMs;
		
		EventType(long defaultCooldownMs)
		{
			_defaultCooldownMs = defaultCooldownMs;
		}
		
		public long defaultCooldownMs()
		{
			return _defaultCooldownMs;
		}
	}
	
	public record DuelCandidate(int objectId, int level, String town, PhantomPersona.Archetype archetype, boolean idle)
	{
	}
	
	public record DuelPairing(int firstId, int secondId, List<Integer> spectatorIds, String town)
	{
	}
	
	public record SpotPresence(int phantomId, int clanId, String spotKey)
	{
	}
	
	public record SkirmishMatch(int clanA, int clanB, String spotKey, List<Integer> clanAMembers, List<Integer> clanBMembers)
	{
	}
	
	private final Map<EventType, Long> _lastTriggeredMs = new ConcurrentHashMap<>();
	private final AtomicLong _eventsTriggered = new AtomicLong();
	private final AtomicLong _duelsStarted = new AtomicLong();
	private final AtomicLong _gatheringsStarted = new AtomicLong();
	private final AtomicLong _skirmishesStarted = new AtomicLong();
	private final AtomicLong _pulsesSent = new AtomicLong();
	private volatile String _pendingMilestoneBoss;
	private volatile boolean _primeTimeAnnouncedToday;
	private volatile int _lastPrimeDay = -1;
	
	private PhantomEventDirector()
	{
	}
	
	/**
	 * Checks whether {@code hourOfDay} (0..23) falls within configured evening prime-time window.
	 */
	public static boolean isPrimeTimeHour(int hourOfDay, int primeStartHour, int primeEndHour)
	{
		final int h = ((hourOfDay % 24) + 24) % 24;
		if (primeStartHour <= primeEndHour)
		{
			return (h >= primeStartHour) && (h <= primeEndHour);
		}
		return (h >= primeStartHour) || (h <= primeEndHour);
	}
	
	/**
	 * Checks whether an event type is off cooldown at {@code nowMs}.
	 */
	public boolean canTrigger(EventType type, long nowMs)
	{
		if (type == null)
		{
			return false;
		}
		final long last = _lastTriggeredMs.getOrDefault(type, 0L);
		final long cooldown = Math.max(30_000L, (long) (type.defaultCooldownMs() * PhantomConfig.EVENT_DIRECTOR_COOLDOWN_MULT));
		return (last == 0L) || ((nowMs - last) >= cooldown);
	}
	
	public void markTriggered(EventType type, long nowMs)
	{
		if (type != null)
		{
			_lastTriggeredMs.put(type, nowMs);
			_eventsTriggered.incrementAndGet();
		}
	}
	
	/**
	 * Pure-logic matcher pairing two idle {@code PVP_HUNTER} phantoms in the same duel town (level diff &lt;= 5)
	 * and up to 3 nearby {@code CASUAL_EXPLORER} spectators.
	 */
	public static DuelPairing pairDuelists(Collection<DuelCandidate> candidates)
	{
		if ((candidates == null) || (candidates.size() < 2))
		{
			return null;
		}
		final Map<String, List<DuelCandidate>> huntersByTown = new HashMap<>();
		final Map<String, List<DuelCandidate>> explorersByTown = new HashMap<>();
		for (DuelCandidate c : candidates)
		{
			if ((c == null) || !c.idle() || (c.town() == null) || !DUEL_TOWNS.contains(c.town().toLowerCase()))
			{
				continue;
			}
			final String town = c.town().toLowerCase();
			if (c.archetype() == PhantomPersona.Archetype.PVP_HUNTER)
			{
				huntersByTown.computeIfAbsent(town, k -> new ArrayList<>()).add(c);
			}
			else if (c.archetype() == PhantomPersona.Archetype.CASUAL_EXPLORER)
			{
				explorersByTown.computeIfAbsent(town, k -> new ArrayList<>()).add(c);
			}
		}
		for (Map.Entry<String, List<DuelCandidate>> e : huntersByTown.entrySet())
		{
			final List<DuelCandidate> list = e.getValue();
			if (list.size() < 2)
			{
				continue;
			}
			for (int i = 0; i < list.size(); i++)
			{
				for (int j = i + 1; j < list.size(); j++)
				{
					final DuelCandidate a = list.get(i);
					final DuelCandidate b = list.get(j);
					if (Math.abs(a.level() - b.level()) <= MAX_DUEL_LEVEL_DIFF)
					{
						final List<Integer> specs = new ArrayList<>();
						for (DuelCandidate sp : explorersByTown.getOrDefault(e.getKey(), Collections.emptyList()))
						{
							if (specs.size() >= 3)
							{
								break;
							}
							specs.add(sp.objectId());
						}
						return new DuelPairing(a.objectId(), b.objectId(), specs, e.getKey());
					}
				}
			}
		}
		return null;
	}
	
	/**
	 * Pure-logic finder detecting two rival phantom clans present on the same hunting spot.
	 */
	public static SkirmishMatch findRivalSkirmish(Collection<SpotPresence> presences, PhantomPoliticsEngine politics)
	{
		if ((presences == null) || presences.isEmpty() || (politics == null))
		{
			return null;
		}
		final Map<String, Map<Integer, List<Integer>>> bySpotAndClan = new HashMap<>();
		for (SpotPresence sp : presences)
		{
			if ((sp == null) || (sp.clanId() <= 0) || (sp.spotKey() == null) || sp.spotKey().isEmpty())
			{
				continue;
			}
			bySpotAndClan.computeIfAbsent(sp.spotKey(), k -> new HashMap<>()).computeIfAbsent(sp.clanId(), k -> new ArrayList<>()).add(sp.phantomId());
		}
		for (Map.Entry<String, Map<Integer, List<Integer>>> e : bySpotAndClan.entrySet())
		{
			final List<Integer> clans = new ArrayList<>(e.getValue().keySet());
			if (clans.size() < 2)
			{
				continue;
			}
			for (int i = 0; i < clans.size(); i++)
			{
				for (int j = i + 1; j < clans.size(); j++)
				{
					final int c1 = clans.get(i);
					final int c2 = clans.get(j);
					final var rivalry = politics.rivalry(c1, c2);
					if ((rivalry != null) && (rivalry.warActive() || (rivalry.score() >= SKIRMISH_RIVALRY_MIN_SCORE)))
					{
						return new SkirmishMatch(c1, c2, e.getKey(), e.getValue().get(c1), e.getValue().get(c2));
					}
				}
			}
		}
		return null;
	}
	
	/** Notifies the director that a phantom CP killed a raid boss so a subtle world pulse can react. */
	public void notifyRaidBossKilled(String bossName, long nowMs)
	{
		if ((bossName != null) && !bossName.isEmpty())
		{
			_pendingMilestoneBoss = bossName;
		}
	}
	
	/** Periodic supervisor tick wired into {@link PhantomManager}. */
	public void tick()
	{
		if (!PhantomConfig.EVENT_DIRECTOR_ENABLED)
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final Collection<PhantomBrain> active = PhantomManager.getInstance().getActive();
		if (active.size() < 4)
		{
			return;
		}
		
		// 1. Town Gate 1v1 Duel
		if (canTrigger(EventType.TOWN_DUEL, now) && tryTriggerTownDuel(active, now))
		{
			return;
		}
		// 2. Prime-Time Clan Plaza Gathering
		final int hour = LocalTime.now().getHour();
		if (isPrimeTimeHour(hour, PhantomConfig.DIURNAL_PRIME_START_HOUR, PhantomConfig.DIURNAL_PRIME_END_HOUR) && canTrigger(EventType.CLAN_PLAZA_GATHERING, now) && tryTriggerClanPlazaGathering(active, now))
		{
			return;
		}
		// 3. Spot Skirmish between rival phantom clans
		if (canTrigger(EventType.SPOT_SKIRMISH, now) && tryTriggerSpotSkirmish(active, now))
		{
			return;
		}
		// 4. Reactive World Pulse
		if (canTrigger(EventType.WORLD_PULSE, now))
		{
			tryTriggerWorldPulse(active, hour, now);
		}
	}
	
	private boolean tryTriggerTownDuel(Collection<PhantomBrain> active, long now)
	{
		final List<DuelCandidate> candidates = new ArrayList<>();
		final Map<Integer, Player> byId = new HashMap<>();
		for (PhantomBrain b : active)
		{
			final Player p = b.getPlayer();
			if ((p == null) || !p.isOnline() || p.isDead() || p.isInCombat() || p.isInStoreMode())
			{
				continue;
			}
			final boolean idle = (b.getState() == PhantomBrain.State.TOWN);
			candidates.add(new DuelCandidate(p.getObjectId(), p.getLevel(), b.getHomeTown(), b.getPersona().archetype(), idle));
			byId.put(p.getObjectId(), p);
		}
		final DuelPairing pairing = pairDuelists(candidates);
		if (pairing == null)
		{
			return false;
		}
		final Player a = byId.get(pairing.firstId());
		final Player b = byId.get(pairing.secondId());
		if ((a == null) || (b == null))
		{
			return false;
		}
		// Face each other and perform friendly spar animation / social emote (safe even in peace zones).
		a.setTarget(b);
		b.setTarget(a);
		a.broadcastPacket(new SocialAction(a.getObjectId(), 7));
		b.broadcastPacket(new SocialAction(b.getObjectId(), 7));
		
		// Spectators pause near them and cheer.
		for (int specId : pairing.spectatorIds())
		{
			final Player sp = byId.get(specId);
			if (sp != null)
			{
				sp.setTarget(a);
				sp.broadcastPacket(new SocialAction(sp.getObjectId(), Rnd.nextBoolean() ? 3 : 11));
				if ((Rnd.get(100) < 55) && PhantomChat.has("town_duel_cheer"))
				{
					final String line = PhantomChat.line("town_duel_cheer", PhantomChat.persona(sp), Map.of("name", a.getName()));
					if ((line != null) && !line.isEmpty() && PhantomTuringGuard.getInstance().allowChatLine(line, now))
					{
						PhantomChat.say(sp, line);
					}
				}
			}
		}
		markTriggered(EventType.TOWN_DUEL, now);
		_duelsStarted.incrementAndGet();
		return true;
	}
	
	private boolean tryTriggerClanPlazaGathering(Collection<PhantomBrain> active, long now)
	{
		final Map<Integer, List<Player>> byClan = new HashMap<>();
		for (PhantomBrain b : active)
		{
			final Player p = b.getPlayer();
			if ((p == null) || !p.isOnline() || p.isDead() || p.isInStoreMode())
			{
				continue;
			}
			final Clan clan = p.getClan();
			if ((clan != null) && PhantomPoliticsEngine.isPhantomClan(clan) && PLAZA_TOWNS.contains(b.getHomeTown()))
			{
				byClan.computeIfAbsent(clan.getId(), k -> new ArrayList<>()).add(p);
			}
		}
		for (List<Player> members : byClan.values())
		{
			if (members.size() < 3)
			{
				continue;
			}
			final Player anchor = members.get(0);
			final Location plaza = anchor.getLocation();
			int rallied = 0;
			for (int i = 1; (i < members.size()) && (rallied < 6); i++)
			{
				final Player m = members.get(i);
				if (m.calculateDistance2D(plaza) <= 2500)
				{
					final Location stand = new Location(plaza.getX() + Rnd.get(-140, 140), plaza.getY() + Rnd.get(-140, 140), plaza.getZ());
					m.getAI().setIntentionMoveTo(stand);
					rallied++;
				}
			}
			if (rallied > 0)
			{
				if (PhantomChat.has("prime_time_gather"))
				{
					final String line = PhantomChat.line("prime_time_gather", PhantomChat.persona(anchor), Map.of("clan", anchor.getClan().getName()));
					if ((line != null) && !line.isEmpty() && PhantomTuringGuard.getInstance().allowChatLine(line, now))
					{
						PhantomChat.clan(anchor, line);
					}
				}
				markTriggered(EventType.CLAN_PLAZA_GATHERING, now);
				_gatheringsStarted.incrementAndGet();
				return true;
			}
		}
		return false;
	}
	
	private boolean tryTriggerSpotSkirmish(Collection<PhantomBrain> active, long now)
	{
		final List<SpotPresence> presences = new ArrayList<>();
		final Map<Integer, Player> byId = new HashMap<>();
		for (PhantomBrain b : active)
		{
			final Player p = b.getPlayer();
			if ((p == null) || !p.isOnline() || p.isDead() || (p.getClan() == null) || (b.getSpot() == null))
			{
				continue;
			}
			presences.add(new SpotPresence(p.getObjectId(), p.getClanId(), b.getSpot().key()));
			byId.put(p.getObjectId(), p);
		}
		final SkirmishMatch match = findRivalSkirmish(presences, PhantomPoliticsEngine.getInstance());
		if (match == null)
		{
			return false;
		}
		final Player a = byId.get(match.clanAMembers().get(0));
		final Player b = byId.get(match.clanBMembers().get(0));
		if ((a == null) || (b == null) || a.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE) || b.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE))
		{
			return false;
		}
		a.setTarget(b);
		b.setTarget(a);
		a.getAI().setIntentionAttack(b);
		b.getAI().setIntentionAttack(a);
		PhantomPoliticsEngine.getInstance().recordEvent(match.clanA(), match.clanB(), PhantomPoliticsEngine.RivalryReason.SPOT_CONTEST);
		markTriggered(EventType.SPOT_SKIRMISH, now);
		_skirmishesStarted.incrementAndGet();
		return true;
	}
	
	private boolean tryTriggerWorldPulse(Collection<PhantomBrain> active, int hour, long now)
	{
		final int day = java.time.LocalDate.now().getDayOfYear();
		if (day != _lastPrimeDay)
		{
			_lastPrimeDay = day;
			_primeTimeAnnouncedToday = false;
		}
		String section = null;
		Map<String, String> vars = Collections.emptyMap();
		if (_pendingMilestoneBoss != null)
		{
			section = "rb_victory";
			vars = Map.of("boss", _pendingMilestoneBoss);
			_pendingMilestoneBoss = null;
		}
		else if (!_primeTimeAnnouncedToday && isPrimeTimeHour(hour, PhantomConfig.DIURNAL_PRIME_START_HOUR, PhantomConfig.DIURNAL_PRIME_END_HOUR))
		{
			_primeTimeAnnouncedToday = true;
			section = "prime_time_gather";
		}
		if ((section == null) || !PhantomChat.has(section))
		{
			return false;
		}
		final List<PhantomBrain> pool = new ArrayList<>(active);
		final Player speaker = pool.get(Rnd.get(pool.size())).getPlayer();
		if ((speaker == null) || !speaker.isOnline())
		{
			return false;
		}
		final String line = PhantomChat.line(section, PhantomChat.persona(speaker), vars);
		if ((line == null) || line.isEmpty() || !PhantomTuringGuard.getInstance().allowChatLine(line, now))
		{
			return false;
		}
		PhantomChat.shout(speaker, ChatType.SHOUT, line);
		markTriggered(EventType.WORLD_PULSE, now);
		_pulsesSent.incrementAndGet();
		return true;
	}
	
	public long getEventsTriggered()
	{
		return _eventsTriggered.get();
	}
	
	public long getDuelsStarted()
	{
		return _duelsStarted.get();
	}
	
	public long getGatheringsStarted()
	{
		return _gatheringsStarted.get();
	}
	
	public long getSkirmishesStarted()
	{
		return _skirmishesStarted.get();
	}
	
	public long getPulsesSent()
	{
		return _pulsesSent.get();
	}
	
	public Map<EventType, Long> getCooldownSnapshot()
	{
		final Map<EventType, Long> copy = new EnumMap<>(EventType.class);
		copy.putAll(_lastTriggeredMs);
		return copy;
	}
	
	public void clear()
	{
		_lastTriggeredMs.clear();
		_eventsTriggered.set(0);
		_duelsStarted.set(0);
		_gatheringsStarted.set(0);
		_skirmishesStarted.set(0);
		_pulsesSent.set(0);
		_pendingMilestoneBoss = null;
		_primeTimeAnnouncedToday = false;
	}
	
	public String stats()
	{
		return "events[total=" + _eventsTriggered.get() + " duels=" + _duelsStarted.get() + " plaza=" + _gatheringsStarted.get() + " skirmish=" + _skirmishesStarted.get() + " pulse=" + _pulsesSent.get() + "]";
	}
	
	public static PhantomEventDirector getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomEventDirector INSTANCE = new PhantomEventDirector();
	}
}
