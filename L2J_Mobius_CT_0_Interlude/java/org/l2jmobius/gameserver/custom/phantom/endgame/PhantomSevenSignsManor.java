/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.endgame;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.CastleManorManager;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/**
 * Seven Signs (Dawn/Dusk registration, Catacomb & Necropolis level/stage-filtered hunting spots, Seal Stone
 * awareness) and Castle Manor telemetry/chatter participation for phantoms.
 */
public final class PhantomSevenSignsManor
{
	public record CataSpot(String key, String nameRu, int minLevel, int maxLevel, int minGrade, Location location, boolean necropolis)
	{
	}
	
	public record ManorSnapshot(boolean active, boolean underMaintenance, String modeName, int activeCastlesWithSeeds, int totalSeedTypes)
	{
	}
	
	/** Authentic Interlude Catacombs & Necropolises (interior entrance coordinates). */
	private static final List<CataSpot> CATACOMBS = List.of(
		new CataSpot("necro-sacrifice", "Некрополь Жертвоприношений", 20, 30, 1, new Location(-41572, 209731, -5087), true),
		new CataSpot("necro-pilgrims", "Некрополь Пилигримов", 30, 40, 1, new Location(45256, 123906, -5411), true),
		new CataSpot("cata-heretic", "Катакомбы Еретиков", 30, 40, 1, new Location(42950, 143934, -5381), false),
		new CataSpot("necro-worshipers", "Некрополь Поклонников", 40, 50, 2, new Location(111273, 174015, -5437), true),
		new CataSpot("cata-branded", "Катакомбы Отлучённых", 40, 50, 2, new Location(46192, 170290, -4981), false),
		new CataSpot("necro-patriots", "Некрополь Патриотов", 50, 60, 3, new Location(-21726, 77385, -5171), true),
		new CataSpot("cata-apostate", "Катакомбы Отступников", 50, 60, 3, new Location(77695, 78379, -5125), false),
		new CataSpot("necro-devotion", "Некрополь Аскетов", 60, 70, 4, new Location(-52251, 79100, -4741), true),
		new CataSpot("cata-witch", "Катакомбы Ведьм", 60, 70, 4, new Location(140405, 79679, -5427), false),
		new CataSpot("necro-martyrs", "Некрополь Мучеников", 60, 70, 4, new Location(118311, 132797, -4829), true),
		new CataSpot("necro-saints", "Некрополь Святых", 70, 78, 4, new Location(83000, 209213, -5439), true),
		new CataSpot("cata-dark-omens", "Катакомбы Тёмных Пророчеств", 70, 78, 5, new Location(-19500, 13508, -4901), false),
		new CataSpot("cata-forbidden-path", "Катакомбы Запретного Пути", 70, 78, 5, new Location(113865, 84543, -6541), false),
		new CataSpot("necro-disciples", "Некрополь Апостолов", 70, 80, 5, new Location(172258, -17601, -4901), true)
	);
	
	private static final class SingletonHolder
	{
		static final PhantomSevenSignsManor INSTANCE = new PhantomSevenSignsManor();
	}
	
	public static PhantomSevenSignsManor getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	/** objectId -> assigned cabal (CABAL_DAWN or CABAL_DUSK). */
	private final Map<Integer, Integer> _registeredCabal = new ConcurrentHashMap<>();
	/** objectId -> active catacomb key when hunting in 7S dungeon. */
	private final Set<Integer> _inCatacombs = ConcurrentHashMap.newKeySet();
	private final AtomicInteger _dawnCount = new AtomicInteger();
	private final AtomicInteger _duskCount = new AtomicInteger();
	private volatile ManorSnapshot _lastManor = new ManorSnapshot(false, false, "UNKNOWN", 0, 0);
	
	private PhantomSevenSignsManor()
	{
	}
	
	public static List<CataSpot> catacombs()
	{
		return CATACOMBS;
	}
	
	/**
	 * Choose Dawn or Dusk coherently by clanId (so an entire clan fights for the same cabal),
	 * or deterministically by objectId when clanless (~55% Dawn, ~45% Dusk).
	 */
	public static int chooseCabalFor(int objectId, int clanId)
	{
		final int seed = (clanId > 0) ? (clanId * 31 + 17) : (objectId * 37 + 13);
		final int bucket = Math.floorMod(seed, 100);
		return (bucket < 55) ? SevenSigns.CABAL_DAWN : SevenSigns.CABAL_DUSK;
	}
	
	/** Choose Avarice / Gnosis / Strife seal matching persona playstyle. */
	public static int chooseSealFor(int objectId, PhantomPersona persona)
	{
		if (persona != null)
		{
			return switch (persona.archetype())
			{
				case TRADER_CRAFTER -> SevenSigns.SEAL_AVARICE;
				case PVP_HUNTER -> SevenSigns.SEAL_STRIFE;
				case PARTY_SOCIAL -> SevenSigns.SEAL_GNOSIS;
				default -> ((objectId & 1) == 0) ? SevenSigns.SEAL_AVARICE : SevenSigns.SEAL_GNOSIS;
			};
		}
		final int mod = Math.floorMod(objectId, 3);
		return (mod == 0) ? SevenSigns.SEAL_AVARICE : ((mod == 1) ? SevenSigns.SEAL_GNOSIS : SevenSigns.SEAL_STRIFE);
	}
	
	/**
	 * Filter Catacomb / Necropolis spots by phantom level and active stage max grade (1=D, 2=C, 3=B, 4=A, 5=S).
	 */
	public static List<CataSpot> eligibleCatacombs(int playerLevel, int maxStageGrade)
	{
		final List<CataSpot> out = new ArrayList<>();
		for (CataSpot spot : CATACOMBS)
		{
			if ((spot.minGrade() <= maxStageGrade) && (playerLevel >= (spot.minLevel() - 3)) && (playerLevel <= (spot.maxLevel() + 4)))
			{
				out.add(spot);
			}
		}
		return out;
	}
	
	/** Pick a stage- and level-appropriate Catacomb/Necropolis spot, or null if none eligible. */
	public CataSpot pickCatacombSpot(int playerLevel, int maxStageGrade)
	{
		final List<CataSpot> eligible = eligibleCatacombs(playerLevel, maxStageGrade);
		if (eligible.isEmpty())
		{
			return null;
		}
		return eligible.get(Rnd.get(eligible.size()));
	}
	
	/** Convert a CataSpot into a PhantomSpots.Spot for seamless hunting integration. */
	public static PhantomSpots.Spot toHuntingSpot(CataSpot cata)
	{
		return new PhantomSpots.Spot(cata.key(), cata.nameRu(), cata.location(), cata.minLevel(), cata.maxLevel());
	}
	
	/** Periodic Seven Signs registration + Manor status polling tick. */
	public void tick()
	{
		if (PhantomConfig.SEVEN_SIGNS_ENABLED)
		{
			registerEligiblePhantoms();
		}
		if (PhantomConfig.MANOR_ENABLED)
		{
			pollManorStatus();
		}
	}
	
	/** Register eligible lv20+ phantoms into Dawn/Dusk during Seven Signs competition period. */
	public void registerEligiblePhantoms()
	{
		try
		{
			final SevenSigns ss = SevenSigns.getInstance();
			if ((ss == null) || !ss.isCompetitionPeriod())
			{
				return;
			}
			for (PhantomBrain brain : PhantomManager.getInstance().getActive())
			{
				final Player p = brain.getPlayer();
				if ((p == null) || (p.getLevel() < 20))
				{
					continue;
				}
				final int objId = p.getObjectId();
				if (_registeredCabal.containsKey(objId))
				{
					continue;
				}
				final int existing = ss.getPlayerCabal(objId);
				if (existing != SevenSigns.CABAL_NULL)
				{
					recordRegistration(objId, existing);
					continue;
				}
				final int cabal = chooseCabalFor(objId, p.getClanId());
				final int seal = chooseSealFor(objId, brain.getPersona());
				ss.setPlayerInfo(objId, cabal, seal);
				recordRegistration(objId, cabal);
				if (Rnd.get(100) < 8)
				{
					final String line = PhantomChat.line("seven_signs_cata", PhantomChat.persona(p), Map.of());
					if ((line != null) && !line.isBlank())
					{
						PhantomChat.say(p, line);
					}
				}
			}
		}
		catch (Throwable t)
		{
			// Safe in partial/unit-test environments.
		}
	}
	
	private void recordRegistration(int objId, int cabal)
	{
		final Integer prev = _registeredCabal.put(objId, cabal);
		if (prev == null)
		{
			if (cabal == SevenSigns.CABAL_DAWN)
			{
				_dawnCount.incrementAndGet();
			}
			else if (cabal == SevenSigns.CABAL_DUSK)
			{
				_duskCount.incrementAndGet();
			}
		}
	}
	
	/** Poll CastleManorManager safely without modifying or exploiting live economy. */
	public ManorSnapshot pollManorStatus()
	{
		try
		{
			final CastleManorManager manor = CastleManorManager.getInstance();
			if (manor == null)
			{
				return _lastManor;
			}
			final boolean maint = manor.isUnderMaintenance();
			final boolean approved = manor.isManorApproved();
			final String mode = manor.getCurrentModeName();
			final int totalSeeds = manor.getSeedIds().size();
			int castlesWithSeeds = 0;
			for (int castleId = 1; castleId <= 9; castleId++)
			{
				if (!manor.getSeedsForCastle(castleId).isEmpty())
				{
					castlesWithSeeds++;
				}
			}
			final boolean active = approved && !maint && (totalSeeds > 0);
			_lastManor = new ManorSnapshot(active, maint, mode, castlesWithSeeds, totalSeeds);
			
			// Occasional authentic manor chatter from farming phantoms when manor is active.
			if (active && (Rnd.get(100) < 10))
			{
				for (PhantomBrain brain : PhantomManager.getInstance().getActive())
				{
					final Player p = brain.getPlayer();
					if ((p != null) && (p.getLevel() >= 20) && (Rnd.get(100) < 5))
					{
						final String line = PhantomChat.line("manor_chatter", PhantomChat.persona(p), Map.of());
						if ((line != null) && !line.isBlank())
						{
							PhantomChat.say(p, line);
							break;
						}
					}
				}
			}
		}
		catch (Throwable t)
		{
			// Safe in partial/unit-test environments.
		}
		return _lastManor;
	}
	
	public void markCatacombHunting(int objectId, boolean active)
	{
		if (active)
		{
			_inCatacombs.add(objectId);
		}
		else
		{
			_inCatacombs.remove(objectId);
		}
	}
	
	public ManorSnapshot lastManorSnapshot()
	{
		return _lastManor;
	}
	
	public int dawnCount()
	{
		return _dawnCount.get();
	}
	
	public int duskCount()
	{
		return _duskCount.get();
	}
	
	public int catacombHunterCount()
	{
		return _inCatacombs.size();
	}
	
	public void clear()
	{
		_registeredCabal.clear();
		_inCatacombs.clear();
		_dawnCount.set(0);
		_duskCount.set(0);
	}
	
	public String stats()
	{
		return "7s[dawn=" + _dawnCount.get()
			+ " dusk=" + _duskCount.get()
			+ " cata=" + _inCatacombs.size()
			+ " manor=" + (_lastManor.active() ? "on" : _lastManor.modeName()) + "]";
	}
}
