/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.custom.phantom.chat.ChatEvent;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatRouter;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPeerLearning;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSpotIntelligence;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatEngine;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomFinisherLearning;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.actor.instance.Teleporter;
import org.l2jmobius.gameserver.entity.actor.instance.VillageMaster;
import org.l2jmobius.gameserver.entity.actor.instance.Warehouse;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.network.serverpackets.ValidateLocation;
import org.l2jmobius.gameserver.util.LocationUtil;

/**
 * Decisions of one phantom, called by the shared {@link PhantomTaskManager} tick (no thread or task per phantom).<br>
 * Loop of a levelling player: TOWN (errands at the NPCs: shop, sometimes the warehouse or the newbie guide) -> TRAVEL (walk to monsters of the
 * level nearby, or the gatekeeper and a teleport for far zones) -> FARM (nearest monster, fight, loot, potions, shots, self buffs; walk to the
 * next pack when the area is empty) <-> REST (sit) -> RETURN (walk back when close, escape scroll when far) -> TOWN. Death: revive in the
 * nearest town. Every move is one planned trip ({@link PhantomWalker}), never a random step.
 */
public class PhantomBrain
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBrain.class.getName());
	
	public enum State
	{
		TOWN,
		TRAVEL,
		FARM,
		REST,
		RETURN,
		DEAD,
		/** Sitting in a private store in town. */
		SHOP,
		/** In a party: following and assisting the leader. */
		FOLLOW,
		/** Busy with an endgame activity ({@link PhantomTask}: raid, siege, olympiad, a purchase from a player store). */
		TASK
	}
	
	private final Player _player;
	private volatile String _homeTown;
	private final boolean _farmer;
	private final PhantomWalker _walker;
	/** Town errands still to do: NPC standing points, the kind of NPC in the parallel deque. */
	private final Deque<Location> _errands = new ArrayDeque<>();
	private final Deque<PhantomWorld.Poi> _errandKinds = new ArrayDeque<>();
	private final Deque<Npc> _errandNpcs = new java.util.LinkedList<>();
	/** Shopping action of each errand (0 none, PhantomTownRoute SELL/BUY/TRAIN) and the NPC id to trade with. */
	private final Deque<Integer> _errandActions = new java.util.LinkedList<>();
	private final Deque<Integer> _errandNpcIds = new java.util.LinkedList<>();
	private boolean _routeQueued = false;
	private final PhantomPersona _persona;
	private volatile PhantomLodManager.LodTier _lodTier = PhantomLodManager.LodTier.MICRO;
	private long _sessionUntil;
	private long _townAfkUntil;
	/** Start of the current town trip (arrival in town); 0 when not in town. */
	private long _townTripSince;
	/** End of the short flavour pause after the town errands; 0 until the errands are done. */
	private long _townPauseUntil;
	private long _lootReadyAt;
	private long _nextKiteAt;
	private long _restStandAt;
	private long _restStartedAt;
	private long _nextSocialReactionAt;
	private volatile Player _pvpAttacker;
	private volatile long _pvpAttackerUntil;
	private long _errandWaitUntil;
	private boolean _prepared;
	/** Far trip: teleport target after the gatekeeper. */
	private Location _teleportTo;
	private long _teleportAt;
	private long _noPreySince;
	private int _emptySpotSwitches;
	private boolean _spotForGatekeeper;
	private long _lastAttackOrder;
	private int _travelFails;
	/** Places checked recently while looking for monsters (cell -> until). */
	private final Map<Long, Long> _visited = new HashMap<>();
	private boolean _walkingHome;
	private int _followAngle = Rnd.get(360);
	private final boolean _merchant;
	private volatile boolean _running = true;
	
	private State _state = State.TOWN;
	private long _stateUntil;
	private long _farmUntil;
	private long _deadSince;
	long _nextThink;
	
	private PhantomSpots.Spot _spot;
	private Monster _target;
	private long _targetSince;
	private double _targetHp;
	private final Map<Integer, Long> _ignore = new HashMap<>();
	private int _lastLevel;
	private int _lastClassLevel = -1;
	private boolean _wantTown;
	private boolean _wantQuestTown;
	private long _nextQuestTripAt;
	private long _nextUtilityEvalAt;
	/** Buff system: walking to the Newbie Guide for support magic before a hunting trip. */
	private Npc _buffGuide;
	private long _buffGuideSince;
	private long _buffGuideRequestedAt;
	
	// Store.
	private long _shopAdena;
	private int _shopStacks;
	
	// Party.
	private volatile Player _leader;
	private long _partyUntil;
	private volatile boolean _groupLeader;
	
	// Endgame activity: offered by the coordinator thread, adopted on the brain tick.
	private volatile PhantomEndgameKb.Dungeon _endgameDungeon;
	private Location _endgamePending = null;
	private long _endgameCurrencyAt = 0;
	private volatile PhantomTask _pendingTask;
	private PhantomTask _task;
	
	// Stats for //phantom_info.
	private int _kills;
	private int _deaths;
	private int _pickups;
	private int _potions;
	private int _trips;
	
	// Phase 11: Real per-spot profitability session counters (replaces synthetic level-only XP/adena formulas).
	private String _spotSessionKey;
	private long _spotSessionStartMs;
	private long _spotEarnedExp;
	private long _spotEarnedAdena;
	private int _spotSessionKills;
	private long _spotSpentAdena;
	private long _spotLootValueAdena;
	private int _spotPotionsSpent;
	private int _spotShotsSpent;
	private final java.util.Set<Integer> _spotMobIds = new java.util.LinkedHashSet<>();
	private String _spotRouteKey = "DIRECT";
	private long _pvpStartMs;
	private long _peerVisit;
	private PhantomPeerLearning.Context _peerFarmContext;
	private java.util.Set<Integer> _peerWitnesses = java.util.Set.of();
	
	/** Phase 11: Pure measured spot profitability sample (XP/min and net Adena/min). */
	public record SpotProfitabilitySample(double xpPerMin, double netAdenaPerMin)
	{
	}
	
	/**
	 * Phase 11: Computes real measured XP/min and net Adena/min (actual gained adena + loot value - expenses)
	 * over an elapsed farming window, replacing synthetic {@code 450 + 25*level} formulas.
	 */
	public static SpotProfitabilitySample computeSpotProfitability(long deltaExp, long deltaAdena, long lootValueAdena, long spentAdena, long elapsedMs)
	{
		final double elapsedMin = Math.max(0.1, elapsedMs / 60_000.0);
		final double xpPerMin = Math.max(0.0, deltaExp / elapsedMin);
		final double netAdena = (deltaAdena + Math.max(0L, lootValueAdena)) - Math.max(0L, spentAdena);
		final double netAdenaPerMin = netAdena / elapsedMin;
		return new SpotProfitabilitySample(xpPerMin, netAdenaPerMin);
	}
	
	/** Record earned monster XP only, after lock, caps and the actual award. */
	synchronized void recordConfirmedFarmExperience(long received)
	{
		if (PhantomConfig.LEARNING_ENABLED && (_spotSessionKey != null) && (received > 0))
		{
			_spotEarnedExp += received;
		}
	}

	/** Called only after an inventory receipt, on the actual recipient (including Party distribution). */
	synchronized void recordConfirmedFarmReceipt(int itemId, int count)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (_spotSessionKey == null) || (count <= 0))
		{
			return;
		}
		if (itemId == PhantomGear.ADENA)
		{
			_spotEarnedAdena += count;
		}
		else
		{
			_spotLootValueAdena += (long) Math.max(0, PhantomEconomy.basePrice(itemId)) * count;
		}
	}

	/** Charge supplies when consumed, never when bought; restocking cannot double-debit a sample. */
	synchronized void recordFarmSupplyConsumed(int itemId, int count)
	{
		if ((PhantomConfig.LEARNING_ENABLED || PhantomConfig.EPISODE_LEARNING_ENABLED) && (_spotSessionKey != null) && (count > 0) && PhantomGear.isFarmSupply(itemId))
		{
			_spotSpentAdena += (long) Math.max(0, PhantomEconomy.basePrice(itemId)) * count;
			if ((itemId == 1060) || (itemId == 1061) || (itemId == 1539) || (itemId == 1540) || (itemId == 728) || (itemId == 5591) || (itemId == 5592))
			{
				_spotPotionsSpent += count;
			}
			else
			{
				_spotShotsSpent += count;
			}
		}
	}

	private synchronized void beginSpotSession(PhantomSpots.Spot spot, long now)
	{
		if (spot == null)
		{
			_spotSessionKey = null;
			_spotSessionStartMs = 0L;
			return;
		}
		_spotSessionKey = spot.key();
		_spotSessionStartMs = now;
		_spotEarnedExp = 0L;
		_spotEarnedAdena = 0L;
		_spotSessionKills = 0;
		_spotSpentAdena = 0L;
		_spotLootValueAdena = 0L;
		_spotPotionsSpent = 0;
		_spotShotsSpent = 0;
		_spotMobIds.clear();
		_spotRouteKey = PhantomConfig.EPISODE_LEARNING_ENABLED ? PhantomTacticEvolution.getInstance().chooseRoute(_player.getObjectId(), PhantomLearningEngine.resolveArchetype(_player), _player.getLevel(), _player.isInParty() ? "PARTY" : "SOLO", (spot.via() != null && !spot.via().isEmpty()) ? java.util.List.of("VIA_WAYPOINTS", "DIRECT", "TELEPORT_GK") : java.util.List.of("DIRECT", "TELEPORT_GK", "SAFE_DETOUR"), _persona, now) : "DIRECT";
		_peerFarmContext = null;
		_peerWitnesses = java.util.Set.of();
		if (PhantomConfig.PEER_LEARNING_OBSERVATIONS_ENABLED)
		{
			_peerFarmContext = peerContext(_player);
			if (_peerFarmContext != null)
			{
				final java.util.Set<Integer> witnesses = new java.util.HashSet<>();
				for (Player other : World.getVisibleObjectsInRange(_player, Player.class, 850))
				{
					if ((other != _player) && PhantomManager.isPhantom(other) && _peerFarmContext.equals(peerContext(other)) && GeoEngine.getInstance().canSeeTarget(other, _player))
					{
						witnesses.add(other.getObjectId());
						if (witnesses.size() >= 4)
						{
							break;
						}
					}
				}
				_peerWitnesses = witnesses;
			}
			if (_peerVisit == 0L)
			{
				_peerVisit = now;
			}
		}
	}
	
	private static PhantomPeerLearning.Context peerContext(Player actor)
	{
		if (!actor.isOnline() || actor.isInParty() || actor.isGM() || (actor.getInstanceId() != 0))
		{
			return null;
		}
		final long gear = actor.getInventory().getPaperdollItems().stream()
			.mapToLong(i -> ((long) i.getId() << 32) | (i.getEnchantLevel() & 0xFFFFFFFFL)).sorted().reduce(1L, (h, value) -> 31L * h + value);
		final long buffs = actor.getEffectList().getBuffs().stream().mapToLong(info -> ((long) info.getSkill().getId() << 32) | (info.getSkill().getLevel() & 0xFFFFFFFFL))
			.sorted().reduce(1L, (h, value) -> 31L * h + value);
		return new PhantomPeerLearning.Context(ServerStage.current(), actor.getPlayerClass().getId(), actor.getLevel(), gear, buffs);
	}

	private void recordPeerWindow(SpotProfitabilitySample sample, long elapsed, boolean died, long now)
	{
		if (!PhantomConfig.PEER_LEARNING_OBSERVATIONS_ENABLED || (_peerFarmContext == null) || (!died && !_peerFarmContext.equals(peerContext(_player))))
		{
			return;
		}
		final PhantomPeerLearning learner = PhantomPeerLearning.getInstance();
		final int playerId = _player.getObjectId();
		final var window = new PhantomPeerLearning.Window(_peerVisit, elapsed, sample.xpPerMin(), sample.netAdenaPerMin(), died);
		learner.recordOwn(playerId, _peerFarmContext, _spotSessionKey, window, now);
		for (int observerId : _peerWitnesses)
		{
			final Player observer = World.getPlayer(observerId);
			if (PhantomManager.isPhantom(observer) && (_player.calculateDistance2D(observer) <= 850) && GeoEngine.getInstance().canSeeTarget(observer, _player))
			{
				learner.observePeer(observerId, playerId, peerContext(observer), _peerFarmContext, _spotSessionKey, window, now);
			}
		}
	}

	private synchronized void closeSpotSession(long now)
	{
		flushSpotSession(now, false);
		_spotSessionKey = null;
		_spotSessionStartMs = 0L;
	}

	private synchronized void flushSpotSession(long now, boolean died)
	{
		if (!PhantomConfig.LEARNING_ENABLED || (_spotSessionKey == null) || (_spotSessionStartMs <= 0L))
		{
			return;
		}
		final long elapsedMs = Math.max(1_000L, now - _spotSessionStartMs);
		final long deltaExp = _spotEarnedExp;
		final long deltaAdena = _spotEarnedAdena;
		if (!died && (_spotSessionKills <= 0) && (deltaExp <= 0L) && (deltaAdena <= 0L) && (_spotLootValueAdena <= 0L) && (_spotSpentAdena <= 0L))
		{
			return;
		}
		// Do not train on reference prices of stock we have not sold.
		final SpotProfitabilitySample sample = computeSpotProfitability(deltaExp, deltaAdena, 0, _spotSpentAdena, elapsedMs);
		recordPeerWindow(sample, elapsedMs, died, now);
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		final String arch = PhantomLearningEngine.resolveArchetype(_player);
		final int bracket = PhantomLearningEngine.levelBracket(_player.getLevel());
		le.recordSpotOutcome(arch, bracket, _spotSessionKey, sample.xpPerMin(), sample.netAdenaPerMin(), died);
		le.recordSpotOutcome("ANY", bracket, _spotSessionKey, sample.xpPerMin(), sample.netAdenaPerMin(), died);
		if (PhantomConfig.EPISODE_LEARNING_ENABLED)
		{
			final PhantomEpisodeJournal.EpisodeContext epCtx = buildEpisodeContext(_spotSessionKey, _spot != null ? _spot.nameRu() : _spotSessionKey, formatMobIds(_spotMobIds), _spotRouteKey, PhantomTacticEvolution.getInstance().getActiveRotationProfile(_player.getObjectId()));
			final PhantomEpisodeJournal.EpisodeOutcome epOut = new PhantomEpisodeJournal.EpisodeOutcome(sample.xpPerMin() * 60.0, sample.netAdenaPerMin() * 60.0, died ? 1 : 0, _spotPotionsSpent, _spotShotsSpent, elapsedMs, !died && (_spotSessionKills > 0), died ? resolveDeathCause() : "");
			PhantomEpisodeJournal.getInstance().record(_player.getObjectId(), PhantomEpisodeJournal.EpisodeType.HUNTING_SESSION, epCtx, epOut, now);
		}
		// Reset window for continued farming on the same spot.
		_spotSessionStartMs = now;
		_spotEarnedExp = 0L;
		_spotEarnedAdena = 0L;
		_spotSessionKills = 0;
		_spotSpentAdena = 0L;
		_spotLootValueAdena = 0L;
		_spotPotionsSpent = 0;
		_spotShotsSpent = 0;
		_spotMobIds.clear();
	}
	
	private PhantomEpisodeJournal.EpisodeContext buildEpisodeContext(String spotKey, String zoneName, String mobIds, String routeKey, String tacticProfile)
	{
		final int lvl = _player.getLevel();
		final String arch = PhantomLearningEngine.resolveArchetype(_player);
		final int bracket = PhantomLearningEngine.levelBracket(lvl);
		final var w = _player.getActiveWeaponItem();
		final String grade = (w != null && w.getCrystalType() != null) ? w.getCrystalType().name() : "NG";
		final int buffCount = _player.getBuffCount();
		final var party = _player.getParty();
		final var members = (party != null) ? party.getMembers() : null;
		final int partySize = (party != null) ? Math.max(1, party.getMemberCount()) : 1;
		boolean bufferPresent = false;
		final StringBuilder comp = new StringBuilder();
		if ((members != null) && !members.isEmpty())
		{
			for (Player m : members)
			{
				if (m == null)
				{
					continue;
				}
				if (comp.length() > 0)
				{
					comp.append('+');
				}
				comp.append(PhantomLearningEngine.resolveArchetype(m));
				if ((m.getPlayerClass() != null) && PhantomBuffEngine.isBufferClass(m.getPlayerClass()))
				{
					bufferPresent = true;
				}
			}
		}
		if (comp.length() == 0)
		{
			comp.append("SOLO");
			bufferPresent = (_player.getPlayerClass() != null) && PhantomBuffEngine.isBufferClass(_player.getPlayerClass());
		}
		final int hour = java.time.LocalTime.now().getHour();
		final String tod = (hour >= 18 && hour <= 23) ? "PRIME" : (hour < 6 ? "NIGHT" : (hour < 12 ? "MORNING" : "DAY"));
		final var visible = World.getVisibleObjectsInRange(_player, Player.class, 1200);
		final int nearby = visible != null ? visible.size() : 0;
		final int classId = _player.getPlayerClass() != null ? _player.getPlayerClass().getId() : 0;
		return new PhantomEpisodeJournal.EpisodeContext(lvl, bracket, classId, arch, grade, buffCount, bufferPresent, "buffs=" + buffCount, partySize, comp.toString(), spotKey == null ? "" : spotKey, zoneName == null ? "" : zoneName, mobIds == null ? "" : mobIds, routeKey == null ? "DIRECT" : routeKey, tacticProfile == null ? "BALANCED" : tacticProfile, tod, nearby);
	}
	
	private String resolveDeathCause()
	{
		if (_pvpAttacker != null)
		{
			return "PK:" + _pvpAttacker.getName();
		}
		if (_target != null)
		{
			return "MOB:" + _target.getId();
		}
		if (!_spotMobIds.isEmpty())
		{
			return "MOB:" + formatMobIds(_spotMobIds);
		}
		return "UNKNOWN";
	}
	
	private static String formatMobIds(java.util.Set<Integer> ids)
	{
		if ((ids == null) || ids.isEmpty())
		{
			return "";
		}
		final StringBuilder sb = new StringBuilder();
		int count = 0;
		for (Integer id : ids)
		{
			if (++count > 5)
			{
				break;
			}
			if (sb.length() > 0)
			{
				sb.append(',');
			}
			sb.append(id);
		}
		return sb.toString();
	}
	
	/**
	 * @param player the phantom
	 * @param homeTown the town it calls home now
	 * @param farmer false for the few who mostly hang around in town (only once out of the newbie levels)
	 * @param fresh a brand-new character at its race start point
	 */
	public PhantomBrain(Player player, String homeTown, boolean farmer, boolean fresh)
	{
		_player = player;
		if (PhantomConfig.NEWBIE_HELPER_TREAT_PHANTOMS_AS_NOVICES && !player.isNewbie())
		{
			player.setNewbie(true);
		}
		_homeTown = homeTown;
		_farmer = farmer;
		_walker = new PhantomWalker(player);
		_persona = PhantomPersona.of(player);
		_merchant = PhantomConfig.SHOP_ENABLED && (Rnd.get(100) < PhantomConfig.SHOP_PERCENT);
		_lastLevel = player.getLevel();
		_lastClassLevel = player.getPlayerClass().level();
		final long now = System.currentTimeMillis();
		_sessionUntil = now + (_persona.sessionMinutes() * 60_000L);
		_nextThink = now + PhantomPersona.humanDelayMs(200, PhantomConfig.THINK_MAX_MS);
		_state = State.TOWN;
		// A new character looks around for a moment; some go to the newbie guide first. Others just logged in and get going.
		_stateUntil = now + (fresh ? Rnd.get(4, 25) : Rnd.get(3, 15)) * 1000L;
		_prepared = true;
		if (fresh && (Rnd.get(100) < PhantomConfig.GUIDE_VISIT_PERCENT))
		{
			final Location guide = PhantomWorld.closest(homeTown, PhantomWorld.Poi.GUIDE, player.getX(), player.getY());
			if ((guide != null) && (player.calculateDistance2D(guide) < 6000))
			{
				addErrand(guide, PhantomWorld.Poi.GUIDE);
			}
		}
	}
	
	public Player getPlayer()
	{
		return _player;
	}
	
	public PhantomPersona getPersona()
	{
		return _persona;
	}
	
	public PhantomLodManager.LodTier getLodTier()
	{
		return _lodTier;
	}
	
	public boolean isSessionExpired(long now)
	{
		return now >= _sessionUntil;
	}
	
	public State getState()
	{
		return _state;
	}
	
	public String getHomeTown()
	{
		return _homeTown;
	}
	
	/** Pure helper: returns true if a Spoiler must cast Sweeper (42) on a dead mob before releasing target. */
	public static boolean shouldSweepCorpseBeforeRelease(boolean isDead, boolean sweepActive, int spoilerObjectId, int playerObjectId)
	{
		return isDead && sweepActive && (spoilerObjectId == playerObjectId) && (playerObjectId > 0);
	}
	
	/**
	 * Phase 10: Describes the phantom's ACTUAL physical location & current brain state in Russian.
	 * Never claims "торгую в Гиране" when outside town or in FARM state.
	 */
	public String describeActualActivityRu()
	{
		final org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass pc = _player.getPlayerClass();
		final boolean isCrafter = (pc == org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass.ARTISAN)
			|| (pc == org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass.WARSMITH)
			|| (pc == org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass.MAESTRO);
		final boolean inPeace = _player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE);
		final boolean inStore = _player.isInStoreMode();
		final String spotLabel = (_spot != null) ? _spot.key() : null;
		return describeActualActivityRu(_state, inPeace, inStore, isCrafter, _homeTown, spotLabel);
	}
	
	/** Pure testable activity formatter synchronized with physical state. */
	public static String describeActualActivityRu(State state, boolean inPeaceZone, boolean inStore, boolean isCrafter, String townName, String spotName)
	{
		final String town = ((townName == null) || townName.isBlank()) ? "городе" : townName;
		if (inStore || (state == State.SHOP))
		{
			return isCrafter ? ("крафчу в лавке (" + town + ")") : ("торгую в лавке (" + town + ")");
		}
		if (state == null)
		{
			return inPeaceZone ? ("отдыхаю в " + town) : "качаюсь на споте";
		}
		return switch (state)
		{
			case FARM -> ((spotName != null) && !spotName.isBlank()) ? ("фармлю на " + spotName) : "фармлю на споте";
			case FOLLOW -> "бегаю в пати";
			case TRAVEL -> "бегу на спот";
			case RETURN -> "возвращаюсь в " + town;
			case REST -> "сижу регенюсь";
			case TOWN -> "в городе (" + town + ")";
			case TASK -> "выполняю задачу";
			default -> inPeaceZone ? ("в городе (" + town + ")") : "качаюсь потихоньку";
		};
	}
	
	public PhantomSpots.Spot getSpot()
	{
		return _spot;
	}
	
	public int getKills()
	{
		return _kills;
	}
	
	public int getDeaths()
	{
		return _deaths;
	}
	
	public boolean isGearMilestoneDue()
	{
		return _wantTown;
	}
	
	/** Opens a town trade shop or Dwarven MANUFACTURE craft shop immediately (used by stage_living populator). */
	public boolean openLivingShop(long now)
	{
		if (_player.isDead() || _player.isInStoreMode())
		{
			return _player.isInStoreMode();
		}
		boolean opened = false;
		if (PhantomConfig.CRAFT_SHOP_ENABLED && PhantomCraftShopManager.isCrafterClass(_player.getPlayerClass()))
		{
			opened = PhantomCraftShopManager.getInstance().openCraftShop(this);
		}
		if (!opened)
		{
			opened = PhantomStores.open(this);
		}
		if (opened)
		{
			_state = State.SHOP;
			_stateUntil = now + (Rnd.get(PhantomConfig.SHOP_MIN_MINUTES, PhantomConfig.SHOP_MAX_MINUTES) * 60_000L);
			_shopAdena = _player.getAdena();
			_shopStacks = stacks();
		}
		return opened;
	}
	
	public int getPickups()
	{
		return _pickups;
	}
	
	public int getPotions()
	{
		return _potions;
	}
	
	public int getTrips()
	{
		return _trips;
	}
	
	public boolean isMerchant()
	{
		return _merchant;
	}
	
	/** @return true if the phantom may be given an activity: alive, not in a store, a party, a trip home or another activity. */
	public boolean isFree()
	{
		final State st = _state;
		return _running && (_task == null) && (_pendingTask == null) && (_leader == null) && !_groupLeader && !_player.isDead() && !_player.isInStoreMode() && !_player.isInParty() && !_player.isTeleporting() && ((st == State.TOWN) || (st == State.FARM) || (st == State.REST) || (st == State.TRAVEL));
	}
	
	/**
	 * Give the phantom an activity; it starts on its next tick.
	 * @param task the activity
	 * @return false if the phantom is busy
	 */
	public synchronized boolean offerTask(PhantomTask task)
	{
		final boolean questOrCoupon = (task != null) && (isQuestTask(task) || "weapon_coupons".equals(task.name()));
		if (questOrCoupon && (_player.getLevel() < 20) && !keepBuffPartyOnTownReturn())
		{
			if (_player.isInParty())
			{
				PhantomParty.leave(_player, false);
			}
			_groupLeader = false;
			_leader = null;
		}
		if (!isFree())
		{
			return false;
		}
		final long townLimitMs = questOrCoupon ? 90_000L : 40_000L;
		if ((_state == State.TOWN) && (_townTripSince > 0) && ((System.currentTimeMillis() - _townTripSince) > townLimitMs))
		{
			return false;
		}
		_pendingTask = task;
		_nextThink = Math.min(_nextThink, System.currentTimeMillis() + 300);
		return true;
	}
	
	/** Handoff for a confirmed recruitment party; unlike solo offers, membership is required. */
	public synchronized boolean offerCatacombTrain(org.l2jmobius.gameserver.entity.groups.Party party, Player healer, Location room, long now)
	{
		if (!_running || !PhantomManager.isPhantom(_player) || (_task != null) || (_pendingTask != null) || (_leader != null)
			|| _player.isDead() || _player.isInCombat() || _player.isInStoreMode() || _player.isTeleporting()
			|| (party == null) || (_player.getParty() != party) || !party.isLeader(_player) || (party.getMemberCount() < 3)
			|| (healer == null) || (healer.getParty() != party) || !party.containsPlayer(healer) || (room == null))
		{
			return false;
		}
		_pendingTask = new PhantomCatacombTask(party, healer, room, now);
		_nextThink = Math.min(_nextThink, now + 300L);
		return true;
	}

	/** GM test: come next to the GM and open a store there. */
	public boolean forceStore(Player gm)
	{
		if (!isFree())
		{
			return false;
		}
		releaseTarget();
		_walker.clear();
		PhantomManager.getInstance().leaveSpot(this);
		teleport(PhantomManager.randomPointNear(new Location(gm.getX(), gm.getY(), gm.getZ()), 250));
		if (!PhantomStores.open(this))
		{
			_state = State.TOWN;
			return false;
		}
		_state = State.SHOP;
		_stateUntil = System.currentTimeMillis() + (PhantomConfig.SHOP_MAX_MINUTES * 60_000L);
		_shopAdena = _player.getAdena();
		_shopStacks = stacks();
		return true;
	}
	
	public PhantomEndgameKb.Dungeon getEndgameDungeon()
	{
		return _endgameDungeon;
	}

	public void setEndgameDungeon(PhantomEndgameKb.Dungeon dungeon)
	{
		_endgameDungeon = dungeon;
	}

	/** Ends a knowledge-base dungeon trip when access, party membership or configuration changes. */
	private boolean checkEndgameDungeon(long now)
	{
		final PhantomEndgameKb.Dungeon d = _endgameDungeon;
		if (d == null)
		{
			return false;
		}
		if (!_player.isIn7sDungeon() || !d.contains(_player.getX(), _player.getY(), _player.getZ()))
		{
			// Already removed by the server (for example after a period change or respawn).
			if (_player.isIn7sDungeon())
			{
				_player.setIn7sDungeon(false);
			}
			_endgameDungeon = null;
			if (_leader != null)
			{
				stopFollow(now, true, false);
			}
			else
			{
				startReturn(now);
			}
			return true;
		}
		boolean ok = false;
		try
		{
			final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
			ok = PhantomConfig.ENDGAME_KB_SPOTS_ENABLED && PhantomEndgameKb.Section.SEVEN_SIGNS.enabled()
				&& (party != null) && (party.getMemberCount() >= 2) && d.inBand(_player.getLevel())
				&& PhantomEndgameTravel.allowed(_player, d, PhantomEndgameTravel.access());
			if (ok && (_leader != null))
			{
				final PhantomBrain lb = PhantomManager.getInstance().getBrain(_leader);
				ok = (lb != null) && (lb.getEndgameDungeon() != null) && lb.getEndgameDungeon().key().equals(d.key());
			}
			if (ok && (_leader == null))
			{
				ok = party.getLeader() == _player;
				if (ok)
				{
					final PhantomEndgameKb.Access a = PhantomEndgameTravel.access();
					for (Player m : party.getMembers())
					{
						if (!d.inBand(m.getLevel()) || !PhantomEndgameTravel.allowed(m, d, a))
						{
							ok = false;
							break;
						}
					}
				}
			}
		}
		catch (Exception e)
		{
			ok = false;
		}
		if (ok)
		{
			return false;
		}
		if (_leader != null)
		{
			PhantomEndgameTravel.exitMember(_player, d);
			stopFollow(now, true, false);
		}
		else
		{
			startReturn(now);
		}
		return true;
	}

	public PhantomTask getTask()
	{
		return _task != null ? _task : _pendingTask;
	}
	
	public boolean isFollowing()
	{
		return _leader != null;
	}
	
	public Player getLeader()
	{
		return _leader;
	}
	
	public void setGroupLeader(boolean value)
	{
		_groupLeader = value;
	}
	
	/**
	 * Join a party member role: follow and assist the leader until the time is over (live leader) or the leader goes back to town (phantom leader).
	 * @param leader the party leader
	 * @param until end time (ms)
	 */
	public synchronized void followLeader(Player leader, long until)
	{
		releaseTarget();
		_walker.clear();
		_teleportTo = null;
		PhantomManager.getInstance().leaveSpot(this);
		_leader = leader;
		_partyUntil = until;
		_state = State.FOLLOW;
		_nextThink = System.currentTimeMillis() + 500;
		if (_player.isSitting())
		{
			_player.standUp();
		}
	}
	
	/** Gatekeeper-style teleport next to another player. */
	/** Stop following the party leader but stay in the party (buffer companion doing its own class quest or catching up). */
	public void stopFollowingKeepParty()
	{
		_leader = null;
		releaseTarget();
		_walker.clear();
		_prepared = false;
		_state = State.TOWN;
		_stateUntil = System.currentTimeMillis() + 3000L;
	}

	/**
	 * A buffer companion that fell far behind its main must level on its own: if it is idle in town (or resting),
	 * send it to a level-appropriate hunting spot now instead of letting it sit in TOWN.
	 * @return true if a hunt was started
	 */
	public synchronized boolean huntToCatchUp(long now)
	{
		if (!_running || _player.isDead() || (_leader != null) || (_task != null) || (_pendingTask != null) || _player.isInCombat() || _player.isTeleporting())
		{
			return false;
		}
		if ((_state != State.TOWN) && (_state != State.REST))
		{
			return false; // travelling, farming, returning or busy: already doing something
		}
		if (_player.isSitting())
		{
			_player.standUp();
		}
		_townAfkUntil = 0;
		_errands.clear();
		_errandKinds.clear();
		_errandNpcs.clear();
		_errandActions.clear();
		_errandNpcIds.clear();
		_walker.clear();
		return goFarm(now);
	}
	
	/** @return true when the brain is idle in town (used by tests/metrics). */
	public static boolean isIdleTownState(State s)
	{
		return (s == State.TOWN) || (s == State.REST);
	}
	
	public void teleportNear(Player target)
	{
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2036, 1, 0, 0));
		teleport(PhantomManager.randomPointNear(new Location(target.getX(), target.getY(), target.getZ()), 200));
	}
	
	private static long visitKey(int x, int y)
	{
		return (((long) Math.floorDiv(x, 450)) << 32) ^ (Math.floorDiv(y, 450) & 0xffffffffL);
	}
	
	/** @return debug text for the trace: target and walk destination */
	public String debug()
	{
		final StringBuilder sb = new StringBuilder();
		final Monster t = _target;
		if (t != null)
		{
			sb.append(" tgt=").append(t.getId()).append('@').append((int) _player.calculateDistance2D(t)).append(t.isMoving() ? "m" : "").append(" hp=").append((int) t.getCurrentHp());
		}
		final Location d = _walker.getDestination();
		if (d != null)
		{
			sb.append(" walk=").append(d.getX()).append(',').append(d.getY());
		}
		if (_task != null)
		{
			sb.append(" task=").append(_task.name());
		}
		sb.append(" ai=").append(_player.getAI().getIntention());
		return sb.toString();
	}
	
	public boolean isRunning()
	{
		return _running;
	}
	
	public synchronized void stop()
	{
		_running = false;
		PhantomTrainFarmer.getInstance().cancelActiveTrain(_player.getObjectId(), System.currentTimeMillis());
		_pendingTask = null;
		final PhantomTask task = _task;
		_task = null;
		if (task != null)
		{
			try
			{
				task.end(this);
			}
			catch (Exception e)
			{
				// Despawn goes on.
			}
		}
		_walker.clear();
		releaseTarget();
		PhantomManager.getInstance().leaveSpot(this);
		PhantomStores.close(_player);
		if (_player.isInParty())
		{
			PhantomParty.leave(_player, false);
		}
		PhantomConstantPartyManager.getInstance().removePhantom(_player.getObjectId());
		PhantomTuringGuard.getInstance().removePhantom(_player.getObjectId());
		PhantomLearningEngine.getInstance().forgetPhantom(_player.getObjectId());
		PhantomTacticEvolution.getInstance().forgetPhantom(_player.getObjectId());
		_leader = null;
	}
	
	/** @return a short Russian place name for chat: the hunting zone or the town. */
	public String placeRu()
	{
		if (((_state == State.FARM) || (_state == State.REST) || (_state == State.TRAVEL)) && (_spot != null) && (_spot.nameRu() != null))
		{
			return _spot.nameRu();
		}
		return PhantomManager.townRu(_homeTown);
	}
	
	/** Called by the shared tick. */
	synchronized void tick(long now)
	{
		watchStuck(now);
		if (!_running)
		{
			return;
		}
		final boolean inPvp = (_pvpAttacker != null) && (now < _pvpAttackerUntil);
		_lodTier = PhantomLodManager.getInstance().evaluateAndRecord(_player, inPvp);
		if (PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			final PhantomPsychologyEngine.ActivityMode mode = switch (_state)
			{
				case FARM, TASK -> (PhantomTrainFarmer.getInstance().getSession(_player.getObjectId()) != null) ? PhantomPsychologyEngine.ActivityMode.TRAIN_FARM : PhantomPsychologyEngine.ActivityMode.COMBAT_GRIND;
				case REST -> PhantomPsychologyEngine.ActivityMode.REST_SIT;
				case SHOP -> PhantomPsychologyEngine.ActivityMode.SHOP_IDLE;
				default -> PhantomPsychologyEngine.ActivityMode.TOWN_REST;
			};
			final int nearbyMobs = (_state == State.FARM) ? World.getVisibleObjectsInRange(_player, Monster.class, 650).size() : 0;
			final int nearbyAllies = _player.isInParty() ? Math.max(0, _player.getParty().getMemberCount() - 1) : 0;
			PhantomPsychologyEngine.getInstance().tick(_player.getObjectId(), _player.getName(), mode, nearbyMobs, nearbyAllies, inPvp, now);
		}
		if (PhantomTuringGuard.getInstance().checkStuckOscillation(_player.getObjectId(), _player.getX(), _player.getY(), _walker.isActive(), _player.isInCombat(), now))
		{
			PhantomLearningEngine.getInstance().recordNavigationMistake(_player.getX(), _player.getY(), _player.getZ(), now);
			_walker.clear();
		}
		try
		{
			think(now);
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: tick error for " + _player.getName() + ": " + e + ((e.getStackTrace().length > 0) ? (" at " + e.getStackTrace()[0]) : ""));
		}
		long delay = PhantomPersona.humanDelayMs(PhantomConfig.THINK_MIN_MS, PhantomConfig.THINK_MAX_MS);
		if (_walker.isActive())
		{
			// Walking: cheap checks often, so the next waypoint is ordered before the current one is reached (no stop-and-go).
			delay = Rnd.get(300, 500);
		}
		else if ((_state == State.TASK) && (_task != null) && (_task.thinkDelayMs() > 0))
		{
			delay = _task.thinkDelayMs();
		}
		else if ((_state == State.TOWN) || (_state == State.REST) || (_state == State.DEAD) || (_state == State.SHOP))
		{
			delay *= 2;
		}
		final boolean activeTimedTask = (_state == State.TASK) && (_task != null) && (_task.thinkDelayMs() > 0);
		if (!_walker.isActive() && !activeTimedTask)
		{
			if (PhantomConfig.PSYCHOLOGY_ENABLED)
			{
				final double hpPct = (_player.getMaxHp() > 0) ? ((_player.getCurrentHp() * 100.0) / _player.getMaxHp()) : 100.0;
				final boolean emergencySurvival = inPvp || (hpPct < 35.0);
				delay = PhantomPsychologyEngine.computeReactionDelayMs(delay, PhantomPsychologyEngine.getInstance().get(_player.getObjectId()), emergencySurvival);
			}
			delay = PhantomLodManager.scaleDelayMs(delay, _lodTier);
		}
		_nextThink = now + delay + PhantomTuringGuard.getInstance().recordDecisionAndDesyncMs(now);
	}
	
	private long _nextShadowWeaponCheck;
	private long _nextWeaponCouponCheck;

	private void think(long now)
	{
		if (_player.isTeleporting())
		{
			_player.onTeleported();
			return;
		}
		
		if (_player.isDead())
		{
			thinkDead(now);
			return;
		}

		if (PhantomConfig.SHADOW_WEAPONS_ENABLED && (now >= _nextShadowWeaponCheck))
		{
			_nextShadowWeaponCheck = now + 3000L;
			org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.maintain(_player);
		}

		if ((_endgameDungeon != null) && checkEndgameDungeon(now))
		{
			return;
		}
		
		// Dwarf crafter in a party: hand crafted/spare shots to party members who are low (throttled inside).
		if ((_player.getParty() != null) && PhantomCrafting.enabled())
		{
			PhantomCrafting.sharePartyShots(_player);
		}
		
		final int classLevel = _player.getPlayerClass().level();
		if ((_lastClassLevel >= 0) && (classLevel > _lastClassLevel) && PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED)
		{
			org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(_player, null, org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.CLASS_TRANSFER);
		}
		_lastClassLevel = classLevel;
		
		final int level = _player.getLevel();
		if (level != _lastLevel)
		{
			if (level > _lastLevel)
			{
				PhantomGear.learnSkills(_player);
				if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED)
				{
					org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(_player, null, org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.LEVEL_UP);
				}
				else
				{
					ambient("levelup", "amb_levelup", PhantomConfig.CHAT_EVENT_PERCENT);
				}
				final int[] oldBand = PhantomConfig.gearFor(PhantomGear.kind(_player), _lastLevel);
				final int[] newBand = PhantomConfig.gearFor(PhantomGear.kind(_player), level);
				final boolean dueNewbieQuest = needsNewbieQuestTownTrip(now);
				if ((oldBand != newBand) || dueNewbieQuest || (level == PhantomConfig.CLASS_CHANGE_SECOND_LEVEL) || (level == PhantomConfig.CLASS_CHANGE_THIRD_LEVEL) || (PhantomConfig.REAL_CLASS_QUESTS_ENABLED && org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().needsClassQuest(_player)))
				{
					_wantTown = true;
					if (dueNewbieQuest)
					{
						_wantQuestTown = true;
						_nextQuestTripAt = now + 180_000L;
					}
				}
				else if ((_state == State.FARM) && (_spot != null) && (level > _spot.maxLevel()) && (_task == null) && (_pendingTask == null) && (_leader == null))
				{
					// Outleveled current spot: move directly to a fitting higher-level hunting ground instead of grinding low mobs.
					PhantomSpots.Spot nextSpot = null;
					for (int attempt = 0; (attempt < 4) && (nextSpot == null); attempt++)
					{
						final PhantomSpots.Spot s = PhantomSpots.pickNear(_homeTown, level, PhantomGear.archetype(_player), _player.getX(), _player.getY(), _player.getZ(), attempt);
						final int maxSwitchWalk = (level < 10) ? Math.min(PhantomConfig.WALK_MAX_DISTANCE, 5500) : PhantomConfig.WALK_MAX_DISTANCE;
						if ((s != null) && (s.maxLevel() >= level) && (_player.calculateDistance2D(s.anchor()) <= maxSwitchWalk) && PhantomManager.getInstance().joinSpot(this, s, level < 10 ? PhantomConfig.NEWBIE_SPOT_MAX_PHANTOMS : PhantomConfig.SPOT_MAX_PHANTOMS))
						{
							nextSpot = s;
						}
					}
					if (nextSpot != null)
					{
						PhantomManager.getInstance().leaveSpot(this);
						releaseTarget();
						_spot = nextSpot;
						startTravel(now);
					}
					else if (level > (_spot.maxLevel() + 2))
					{
						_wantTown = true;
					}
				}
			}
			_lastLevel = level;
		}
		
		final PhantomTask pending = _pendingTask;
		if (pending != null && _endgameDungeon != null)
		{
			// Dedicated tasks take precedence: leave the dungeon through its native exit first.
			if (_leader == null)
			{
				PhantomEndgameTravel.exitParty(_player, _endgameDungeon);
			}
			else
			{
				PhantomEndgameTravel.exitMember(_player, _endgameDungeon);
			}
		}
		if (pending != null)
		{
			_endgamePending = null;
			_pendingTask = null;
			releaseTarget();
			_walker.clear();
			_teleportTo = null;
			PhantomManager.getInstance().leaveSpot(this);
			_player.getAI().setIntentionIdle();
			if (_player.isSitting())
			{
				_player.standUp();
			}
			if (pending instanceof PhantomCatacombTask)
			{
				closeSpotSession(now);
			}
			_task = pending;
			_state = State.TASK;
		}
		
		if (PhantomConfig.COGNITIVE_AI_ENABLED && (now >= _nextUtilityEvalAt))
		{
			_nextUtilityEvalAt = now + 15_000L;
			final PhantomUtilityPlanner.GoalDecision gd = PhantomUtilityPlanner.getInstance().evaluate(this, now);
			if (gd != null)
			{
				switch (gd.goal())
				{
					case RESTOCK_SUPPLY ->
					{
						if ((_state == State.FARM) && (!_player.isInventoryUnder80(false) || PhantomBuffEngine.canAffordSupplies(_player)))
						{
							_wantTown = true;
						}
					}
					case TRADE_CRAFT, UPGRADE_GEAR ->
					{
						if ((_state == State.FARM) && (_player.getLevel() >= PhantomConfig.SHOP_MIN_LEVEL) && (_player.getAdena() >= PhantomConfig.SHOP_MIN_WEALTH) && !_player.isInCombat())
						{
							_wantTown = true;
						}
					}
					case SOCIAL_CP, REST_AFK ->
					{
						if ((_state == State.FARM) && !_player.isInCombat() && (now >= (_stateUntil - 60_000L)))
						{
							_wantTown = true;
						}
					}
					case GRIND_XP, PVP_HUNT ->
					{
						if ((_state == State.TOWN) && _prepared && (_stateUntil > (now + 5_000L)))
						{
							_stateUntil = now + 5_000L;
						}
					}
					default ->
					{
					}
				}
			}
		}
		
		keepBufferPartyCohesion();
		if (resumePartyFollow())
		{
			// handled below as FOLLOW
		}
		switch (_state)
		{
			case TASK -> thinkTask(now);
			case TOWN ->
			{
				PhantomSpatialChoreography.getInstance().maybeIdleMicroTurn(_player, now);
				thinkTown(now);
			}
			case TRAVEL -> thinkTravel(now);
			case FARM -> thinkFarm(now);
			case REST ->
			{
				PhantomSpatialChoreography.getInstance().maybeIdleMicroTurn(_player, now);
				thinkRest(now);
			}
			case RETURN -> thinkReturn(now);
			case SHOP -> thinkShop(now);
			case FOLLOW -> thinkFollow(now);
			default -> enterTown(now, 30);
		}
	}
	
	// ------------------------------------------------------------------ town
	
	private void enterTown(long now, int seconds)
	{
		_endgamePending = null;
		if (_endgameDungeon != null)
		{
			final PhantomEndgameKb.Dungeon d = _endgameDungeon;
			final boolean wasInside = d.contains(_player.getX(), _player.getY(), _player.getZ());
			if (_leader == null)
			{
				final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
				if (!_player.isDead())
				{
					PhantomEndgameTravel.exitParty(_player, d);
				}
				else if (party != null)
				{
					for (Player m : new java.util.ArrayList<>(party.getMembers()))
					{
						final PhantomBrain mb = PhantomManager.getInstance().getBrain(m);
						if ((m != _player) && (mb != null) && (mb.getEndgameDungeon() != null) && !m.isDead()
							&& mb.getEndgameDungeon().key().equals(d.key()))
						{
							PhantomEndgameTravel.exitMember(m, d);
						}
					}
				}
			}
			else if (!_player.isDead())
			{
				PhantomEndgameTravel.exitMember(_player, d);
			}
			_player.setIn7sDungeon(false);
			_endgameDungeon = null;
			if (wasInside && !_player.isDead())
			{
				startReturn(now);
				return;
			}
		}
		closeSpotSession(now);
		releaseTarget();
		_walker.clear();
		PhantomManager.getInstance().leaveSpot(this);
		if (_groupLeader)
		{
			_groupLeader = false;
			// A main leading its buffer companion, or the leader of a buffer party, keeps the party on a town trip;
			// disbanding here split main/companion pairs and leveling parties, which then joined unrelated groups.
			if (!keepBuffPartyOnTownReturn())
			{
				PhantomParty.leave(_player, true);
			}
		}
		if (!_spotForGatekeeper)
		{
			_spot = null;
		}
		_state = State.TOWN;
		_stateUntil = now + (seconds * 1000L);
		_townAfkUntil = 0;
		_townTripSince = now;
		_townPauseUntil = 0;
		_errands.clear();
		_errandKinds.clear();
		_errandNpcs.clear();
		_errandActions.clear();
		_errandNpcIds.clear();
		_routeQueued = true;
		_prepared = false;
		// Errands like a real player returning to town: visit nearby Merchant/Grocer/Blacksmith, Warehouse, Class Master / Guide.
		final boolean npcTrade = npcTrade();
		final boolean warehouse = Rnd.get(100) < (_persona.archetype() == PhantomPersona.Archetype.TRADER_CRAFTER ? 60 : 35);
		if (npcTrade)
		{
			// Like a player: sell loot at the nearest merchant, warehouse, buy consumables/gear/books at the shops that sell them, learn at the trainer.
			queueShoppingRoute(warehouse);
		}
		else
		{
			queueQuestTurnIns();
			if (!queueTownNpcErrand(PhantomWorld.Poi.SHOP))
			{
				prepareInTown();
			}
			if (warehouse)
			{
				queueTownNpcErrand(PhantomWorld.Poi.WAREHOUSE);
			}
		}
		if (PhantomBuffEngine.getInstance().needsNewbieBuff(_player))
		{
			queueNewbieGuideBuffErrand();
		}
	}

	/** Queue a visit to a real Newbie Guide (30598-30602, 31076, 31077) to get support magic. */
	private boolean queueNewbieGuideBuffErrand()
	{
		final Npc guide = PhantomBuffEngine.getInstance().findNearbyGuide(_player, 4000);
		if (guide != null)
		{
			addErrand(new Location(guide.getX(), guide.getY(), guide.getZ()), PhantomWorld.Poi.GUIDE, guide);
			return true;
		}
		return false;
	}

	/**
	 * Before a hunting trip: if the Newbie Guide buffs are missing and the guide is reachable in this town, walk to it first.
	 * @return true while the visit keeps the phantom busy
	 */
	private boolean visitNewbieGuideForBuffs(long now)
	{
		final PhantomBuffEngine buffs = PhantomBuffEngine.getInstance();
		if (_buffGuide == null)
		{
			if (!buffs.needsNewbieBuff(_player) || _player.isInCombat())
			{
				return false;
			}
			Npc guide = buffs.findNearbyGuide(_player, 4000);
			if (guide == null)
			{
				// Guide exists in this town but is outside the visible range: walk toward its known position first.
				final String town = PhantomWorld.nearestTown(_player.getRace(), _player.getLevel(), _player.getX(), _player.getY());
				final Location gp = PhantomWorld.closest(town, PhantomWorld.Poi.GUIDE, _player.getX(), _player.getY());
				if ((gp == null) || (_player.calculateDistance2D(gp) > 12000))
				{
					return false;
				}
				if (_player.calculateDistance2D(gp) > 300)
				{
					if (!_walker.isActive())
					{
						_walker.walkTo(PhantomWorld.standNear(gp));
					}
					_walker.update();
					return true;
				}
				guide = buffs.findNearbyGuide(_player, 1000);
				if (guide == null)
				{
					return false;
				}
			}
			_buffGuide = guide;
			_buffGuideSince = now;
			_buffGuideRequestedAt = 0;
		}
		if ((now - _buffGuideSince) > 120_000L)
		{
			// Could not get there: go hunting anyway.
			_buffGuide = null;
			_walker.clear();
			return false;
		}
		if (_buffGuideRequestedAt > 0)
		{
			// Wait for the guide's casts to land.
			if ((now - _buffGuideRequestedAt) < 6000L)
			{
				return true;
			}
			buffs.noteGuideResult(_player);
			_buffGuide = null;
			return false;
		}
		if (_player.calculateDistance2D(_buffGuide) > 200)
		{
			if (!_walker.isActive())
			{
				_walker.walkTo(PhantomWorld.standNear(_buffGuide.getLocation()));
			}
			if (_walker.update() == PhantomWalker.Status.MOVING)
			{
				return true;
			}
			if (_player.calculateDistance2D(_buffGuide) > 240)
			{
				_buffGuide = null;
				return false;
			}
		}
		_walker.clear();
		faceCreature(_buffGuide);
		buffs.requestNewbieSupport(_player, _buffGuide);
		_buffGuideRequestedAt = now;
		return true;
	}
	
	private boolean queueTownNpcErrand(PhantomWorld.Poi kind)
	{
		final Npc liveNpc = findNearbyTownNpc(kind);
		if (liveNpc != null)
		{
			addErrand(new Location(liveNpc.getX(), liveNpc.getY(), liveNpc.getZ()), kind, liveNpc);
			return true;
		}
		final Location fallback = PhantomWorld.closest(_homeTown, kind, _player.getX(), _player.getY());
		if (fallback != null)
		{
			addErrand(fallback, kind, null);
			return true;
		}
		return false;
	}
	
	/**
	 * Scans real visible town NPCs (Gatekeeper, Warehouse, Merchant/Grocer/Blacksmith, Class Master/Newbie Guide)
	 * via World.forEachVisibleObjectInRange so phantoms interact with actual NPCs instead of wandering empty coordinates.
	 */
	private Npc findNearbyTownNpc(PhantomWorld.Poi kind)
	{
		final java.util.List<Npc> candidates = new java.util.ArrayList<>();
		World.forEachVisibleObjectInRange(_player, Npc.class, 2600, npc ->
		{
			if ((npc == null) || npc.isDead() || !npc.isSpawned())
			{
				return;
			}
			if (matchesTownPoi(npc, kind))
			{
				candidates.add(npc);
			}
		});
		if (candidates.isEmpty())
		{
			return null;
		}
		return candidates.get(Rnd.get(candidates.size()));
	}
	
	private static boolean matchesTownPoi(Npc npc, PhantomWorld.Poi kind)
	{
		return switch (kind)
		{
			case GATEKEEPER -> npc instanceof Teleporter;
			case WAREHOUSE -> npc instanceof Warehouse;
			case SHOP -> (npc instanceof Merchant) && !(npc instanceof Teleporter);
			case GUIDE ->
			{
				if (npc instanceof VillageMaster)
				{
					yield true;
				}
				final String n = ((npc.getName() == null ? "" : npc.getName()) + " " + (npc.getTitle() == null ? "" : npc.getTitle())).toLowerCase();
				yield n.contains("guide") || n.contains("blacksmith") || n.contains("class master");
			}
		};
	}
	
	private void faceCreature(Creature target)
	{
		if ((target == null) || (target == _player))
		{
			return;
		}
		_player.setHeading(LocationUtil.calculateHeadingFrom(_player, target));
		_player.broadcastPacket(new ValidateLocation(_player));
	}
	
	private void addErrand(Location npc, PhantomWorld.Poi kind)
	{
		addErrand(npc, kind, null);
	}
	
	private void addErrand(Location npc, PhantomWorld.Poi kind, Npc npcObj)
	{
		_errands.addLast(PhantomWorld.standNear(npc));
		_errandKinds.addLast(kind);
		_errandNpcs.addLast(npcObj);
		_errandActions.addLast(0);
		_errandNpcIds.addLast(npcObj == null ? 0 : npcObj.getId());
	}
	
	private static boolean npcTrade()
	{
		return PhantomConfig.GEAR_NPC_TRADE_ENABLED && PhantomConfig.GEAR_PROGRESSION_ENABLED;
	}
	
	private void addActionErrand(Location loc, int action, int id)
	{
		addErrand(loc, PhantomWorld.Poi.SHOP, null);
		_errandActions.pollLast();
		_errandNpcIds.pollLast();
		_errandActions.addLast(action);
		_errandNpcIds.addLast(id);
	}

	/** Quest turn-ins go first: their adena pays for shopping, and the items are handed in before any warehouse visit. */
	private void queueQuestTurnIns()
	{
		for (org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.Visit v : org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.plan(_player))
		{
			final Npc live = org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.liveNpc(_player, v.npc().npcId());
			final Location loc = ((live != null) && org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.sameTown(_player.getX(), _player.getY(), live.getX(), live.getY()))
				? live.getLocation() : new Location(v.npc().x(), v.npc().y(), v.npc().z());
			addActionErrand(new Location(loc.getX(), loc.getY(), loc.getZ()), PhantomTownRoute.QUEST, v.questId());
		}
	}

	/** Queue sell stop, optional warehouse right after it, buy stops and the class trainer. */
	private void queueShoppingRoute(boolean warehouse)
	{
		final long lootVal = PhantomBuffEngine.sellableLootValue(_player);
		final boolean hasSell = lootVal > 0;
		final boolean canBuy = (_player.getAdena() + lootVal) >= 150;
		final boolean canTrain = (_player.getSp() > 0) && (_player.getLevel() >= 5);
		queueQuestTurnIns();
		if (!hasSell && !canBuy && !canTrain)
		{
			// Nothing to sell, buy, or learn (e.g. fresh lv1 with 0 adena and 0 SP): don't walk 5 shops empty-handed.
			return;
		}
		warehouse = warehouse && (hasSell || (_player.getAdena() >= 5000));
		final java.util.List<Integer> wanted = canBuy ? PhantomGearProgression.plannedPurchases(_player) : java.util.List.of();
		final int maxShops = ((_player.getAdena() + lootVal) < 2000) ? 1 : 3;
		final java.util.List<PhantomTownRoute.Stop> stops = PhantomTownRoute.plan(_player, wanted, maxShops, 6000);
		if (!canTrain)
		{
			stops.removeIf(s -> s.action() == PhantomTownRoute.TRAIN);
		}
		if (!hasSell)
		{
			stops.removeIf(s -> s.action() == PhantomTownRoute.SELL);
		}
		final java.util.List<Integer> scrolls = canBuy ? PhantomLootRoutine.plannedEnchantScrolls(_player) : java.util.List.of();
		PhantomTownRoute.addEnchantStops(_player, stops, scrolls, 6000);
		boolean wh = false;
		for (PhantomTownRoute.Stop st : stops)
		{
			final PhantomNpcShops.SpawnPoint p = st.npc();
			addErrand(new Location(p.x(), p.y(), p.z()), PhantomWorld.Poi.SHOP, null);
			_errandActions.pollLast();
			_errandNpcIds.pollLast();
			_errandActions.addLast(st.action());
			_errandNpcIds.addLast(p.npcId());
			if (warehouse && !wh && (st.action() == PhantomTownRoute.SELL))
			{
				queueTownNpcErrand(PhantomWorld.Poi.WAREHOUSE);
				wh = true;
			}
		}
		if (warehouse && !wh)
		{
			queueTownNpcErrand(PhantomWorld.Poi.WAREHOUSE);
		}
		final java.util.Set<Integer> covered = new java.util.HashSet<>();
		for (int scroll : PhantomLootRoutine.neededEnchantScrolls(_player))
		{
			if (scrolls.contains(scroll) && PhantomTownRoute.covered(stops, scroll))
			{
				covered.add(scroll);
			}
		}
		final Player store = PhantomLootRoutine.enchantStore(_player, covered);
		if (store != null)
		{
			addActionErrand(new Location(store.getX(), store.getY(), store.getZ()), PhantomTownRoute.ENCHANT_STORE, store.getObjectId());
		}
	}

	/** After selling loot the phantom may afford an enchant scroll that it could not afford when the trip was planned. */
	private void addEnchantStopsAfterSale()
	{
		if (PhantomLootRoutine.neededEnchantScrolls(_player).isEmpty())
		{
			return;
		}
		final java.util.List<PhantomTownRoute.Stop> remaining = new java.util.ArrayList<>();
		final java.util.Iterator<Integer> a = _errandActions.iterator();
		final java.util.Iterator<Integer> ids = _errandNpcIds.iterator();
		final java.util.Iterator<Location> locs = _errands.iterator();
		boolean storeQueued = false;
		int at = -1;
		int i = 0;
		while (a.hasNext() && ids.hasNext() && locs.hasNext())
		{
			final int action = a.next();
			final int id = ids.next();
			final Location l = locs.next();
			if (action == PhantomTownRoute.TRAIN)
			{
				if (at < 0)
				{
					at = i;
				}
			}
			else if ((action == PhantomTownRoute.BUY) || (action == PhantomTownRoute.SELL))
			{
				remaining.add(new PhantomTownRoute.Stop(action, new PhantomNpcShops.SpawnPoint(id, l.getX(), l.getY(), l.getZ())));
			}
			else if (action == PhantomTownRoute.ENCHANT_STORE)
			{
				storeQueued = true;
			}
			i++;
		}
		final int before = remaining.size();
		final java.util.List<Integer> scrolls = PhantomLootRoutine.plannedEnchantScrolls(_player);
		PhantomTownRoute.addEnchantStops(_player, remaining, scrolls, 6000);
		final java.util.List<PhantomTownRoute.Stop> extra = new java.util.ArrayList<>(remaining.subList(before, remaining.size()));
		final java.util.Set<Integer> covered = new java.util.HashSet<>();
		for (int scroll : scrolls)
		{
			if (PhantomTownRoute.covered(remaining, scroll))
			{
				covered.add(scroll);
			}
		}
		if (!storeQueued)
		{
			final Player store = PhantomLootRoutine.enchantStore(_player, covered);
			if (store != null)
			{
				extra.add(new PhantomTownRoute.Stop(PhantomTownRoute.ENCHANT_STORE, new PhantomNpcShops.SpawnPoint(store.getObjectId(), store.getX(), store.getY(), store.getZ())));
			}
		}
		if (extra.isEmpty())
		{
			return;
		}
		final java.util.List<Location> el = new java.util.ArrayList<>(_errands);
		final java.util.List<PhantomWorld.Poi> kl = new java.util.ArrayList<>(_errandKinds);
		final java.util.List<Npc> nl = new java.util.ArrayList<>(_errandNpcs);
		final java.util.List<Integer> al = new java.util.ArrayList<>(_errandActions);
		final java.util.List<Integer> il = new java.util.ArrayList<>(_errandNpcIds);
		int pos = at < 0 ? el.size() : at;
		for (PhantomTownRoute.Stop st : extra)
		{
			final PhantomNpcShops.SpawnPoint sp = st.npc();
			el.add(pos, PhantomWorld.standNear(new Location(sp.x(), sp.y(), sp.z())));
			kl.add(pos, PhantomWorld.Poi.SHOP);
			nl.add(pos, null);
			al.add(pos, st.action());
			il.add(pos, sp.npcId());
			pos++;
		}
		_errands.clear(); _errands.addAll(el);
		_errandKinds.clear(); _errandKinds.addAll(kl);
		_errandNpcs.clear(); _errandNpcs.addAll(nl);
		_errandActions.clear(); _errandActions.addAll(al);
		_errandNpcIds.clear(); _errandNpcIds.addAll(il);
	}
	
	/** At a shop or trainer the phantom walked to: trade only with that NPC, only while standing next to it. */
	private void doShoppingStop(int action, int npcId)
	{
		if (action == PhantomTownRoute.QUEST)
		{
			org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.visit(_player, npcId);
			return;
		}
		org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.turnInNearby(_player);
		if (action == PhantomTownRoute.ENCHANT_STORE)
		{
			PhantomLootRoutine.buyEnchantAtStore(_player, npcId);
			return;
		}
		if (action == PhantomTownRoute.TRAIN)
		{
			if (PhantomNpcShops.liveTrainer(_player, _player.getPlayerClass().getId()) != null)
			{
				// Books bought earlier at the shops are used here; a trainer that also sells books can sell the rest.
				final org.l2jmobius.gameserver.entity.actor.instance.Merchant tm = PhantomNpcShops.liveMerchant(_player, npcId);
				PhantomGearProgression.setCurrentMerchant(tm);
				try
				{
					PhantomGear.learnSkills(_player);
				}
				finally
				{
					PhantomGearProgression.setCurrentMerchant(null);
				}
			}
			return;
		}
		org.l2jmobius.gameserver.entity.actor.instance.Merchant m = PhantomNpcShops.liveMerchant(_player, npcId);
		if ((m == null) && (action == PhantomTownRoute.SELL))
		{
			m = PhantomNpcShops.liveAnyMerchant(_player);
		}
		if (m == null)
		{
			return;
		}
		PhantomGearProgression.setCurrentMerchant(m);
		try
		{
			if (action == PhantomTownRoute.SELL)
			{
				PhantomGear.sellLoot(_player, _merchant);
			}
			// Buy what this shop sells: consumables, gear, skill books, buff items.
			if (PhantomConfig.LIFE_GOALS_ENABLED)
			{
				PhantomGear.restock(_player);
				final PhantomLifeGoals.Goal goal = PhantomLifeGoals.getInstance().planWeapon(_player, System.currentTimeMillis());
				if ((goal == null) || !goal.active())
				{
					PhantomGear.equipOwnedGoalWeapon(_player, goal);
					PhantomGear.equipForLevel(_player, true);
				}
			}
			else
			{
				PhantomGear.equipForLevel(_player, true);
				PhantomGear.restock(_player);
			}
			PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(_player, true);
			PhantomGearProgression.buyMissingBooks(_player);
			PhantomBuffEngine.getInstance().buyBuffPotions(_player);
			PhantomGearProgression.buySoloBuffItems(_player);
			if (action == PhantomTownRoute.SELL)
			{
				// Replaced gear after equipping the new pieces.
				PhantomGear.equipForLevel(_player, true);
			}
			// Buy planned enchant scrolls at this merchant (only if it sells them) and enchant safely.
			for (int scroll : PhantomLootRoutine.plannedEnchantScrolls(_player))
			{
				if (PhantomNpcShops.npcSells(m.getId(), scroll))
				{
					PhantomLootRoutine.safeEnchant(_player);
					break;
				}
			}
		}
		finally
		{
			PhantomGearProgression.setCurrentMerchant(null);
		}
		if (action == PhantomTownRoute.SELL)
		{
			addEnchantStopsAfterSale();
		}
	}
	
	/** What a player does at the shop between hunts: sell, new class and skills, gear for the level, supplies. */
	private void prepareInTown()
	{
		_prepared = true;
		if (!npcTrade())
		{
			PhantomGear.sellLoot(_player, _merchant);
		}
		if (PhantomConfig.REAL_CLASS_QUESTS_ENABLED)
		{
			if (org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().needsClassQuest(_player))
			{
				org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().startOrResume(this);
			}
		}
		else if (PhantomConfig.PROGRESSION_CEREMONY_ENABLED)
		{
			org.l2jmobius.gameserver.custom.phantom.world.PhantomProgressionEngine.getInstance().scheduleOrAdvance(_player, _homeTown);
		}
		else
		{
			PhantomGear.changeClassIfDue(_player);
		}
		if (!npcTrade())
		{
			PhantomGear.learnSkills(_player);
		}
		if (!npcTrade() && PhantomConfig.LIFE_GOALS_ENABLED)
		{
			PhantomGear.restock(_player);
			final PhantomLifeGoals.Goal goal = PhantomLifeGoals.getInstance().planWeapon(_player, System.currentTimeMillis());
			if ((goal == null) || !goal.active())
			{
				PhantomGear.equipOwnedGoalWeapon(_player, goal);
				PhantomGear.equipForLevel(_player, true);
			}
			// While saving, keep the current kit instead of instantiating the sought weapon.
		}
		else if (!npcTrade())
		{
			PhantomGear.equipForLevel(_player, true);
			PhantomGear.restock(_player);
		}
		if (!npcTrade())
		{
			PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(_player, true);
			PhantomBuffEngine.getInstance().buyBuffPotions(_player);
		}
		PhantomCrafting.onTownVisit(_player);
		org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.turnInNearby(_player);
		// Dot budget: safe enchant up to +3 with real scrolls, after gear and supplies are bought.
		PhantomLootRoutine.safeEnchant(_player);
		if (PhantomLootRoutine.enabled() && PhantomConfig.LOOT_WAREHOUSE_ENABLED && (PhantomLootRoutine.nearbyWarehouse(_player) != null))
		{
			PhantomLootRoutine.warehouseVisit(_player);
		}
		if (!npcTrade())
		{
			PhantomGearProgression.buySoloBuffItems(_player);
		}
		else if (_townTripSince > 0)
		{
			LOGGER.info("Phantom town trip " + _player.getName() + ": " + ((System.currentTimeMillis() - _townTripSince) / 1000) + "s");
		}
		_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		_player.setCurrentCp(_player.getMaxCp());
		_wantTown = false;
		// A title comes later in life, not on a new character.
		if (((_player.getTitle() == null) || _player.getTitle().isEmpty()) && (_player.getLevel() >= PhantomConfig.MAIN_TOWN_LEVEL) && !PhantomConfig.TITLES.isEmpty() && (Rnd.get(100) < Math.max(1, PhantomConfig.TITLE_PERCENT / 4)))
		{
			_player.setTitle(PhantomConfig.TITLES.get(Rnd.get(PhantomConfig.TITLES.size())));
			_player.broadcastTitleInfo();
		}
	}
	
	/** A store only for a phantom that really earned something: past the newbie levels, in a big town (never a race village), with money. */
	private boolean canShop()
	{
		return _merchant && (_player.getLevel() >= PhantomConfig.SHOP_MIN_LEVEL) && !PhantomWorld.isRaceVillage(_homeTown) && (_trips >= 3) && (_player.getAdena() >= PhantomConfig.SHOP_MIN_WEALTH);
	}
	
	/** @return true while errands keep the phantom busy */
	private void completeCurrentErrand(long now)
	{
		// Arrived (or could not get there): face the NPC, do the errand, and pause naturally (2-5s for NPC trade stops).
		final PhantomWorld.Poi kind = _errandKinds.pollFirst();
		_errands.pollFirst();
		final Npc npcObj = _errandNpcs.pollFirst();
		final Integer actionI = _errandActions.pollFirst();
		final Integer npcIdI = _errandNpcIds.pollFirst();
		final int action = actionI == null ? 0 : actionI;
		if (npcObj != null)
		{
			faceCreature(npcObj);
		}
		if (action != 0)
		{
			doShoppingStop(action, npcIdI == null ? 0 : npcIdI);
		}
		else if ((kind == PhantomWorld.Poi.SHOP) && !_prepared && !npcTrade())
		{
			prepareInTown();
		}
		if (kind == PhantomWorld.Poi.WAREHOUSE)
		{
			// Dot routine: deposit keep-items and surplus adena at the warehouse keeper.
			PhantomLootRoutine.warehouseVisit(_player);
		}
		if (kind == PhantomWorld.Poi.GUIDE)
		{
			final PhantomBuffEngine buffs = PhantomBuffEngine.getInstance();
			Npc guide = ((npcObj != null) && PhantomBuffEngine.isNewbieGuide(npcObj.getId())) ? npcObj : buffs.findNearbyGuide(_player, 300);
			if ((guide != null) && buffs.needsNewbieBuff(_player))
			{
				faceCreature(guide);
				buffs.requestNewbieSupport(_player, guide);
			}
		}
		// Shopping stops are short (2-5s) so the whole town trip stays within about 3 minutes.
		final boolean shortStop = (action != 0) || (npcTrade() && (kind != PhantomWorld.Poi.GATEKEEPER));
		final long waitMin = kind == PhantomWorld.Poi.GATEKEEPER ? 3_000L : (shortStop ? 2_000L : Math.min(4_000L, PhantomConfig.TOWN_ERRAND_WAIT_MIN_SEC * 1000L));
		final long waitMax = kind == PhantomWorld.Poi.GATEKEEPER ? 8_000L : (shortStop ? 5_000L : Math.min(8_000L, PhantomConfig.TOWN_ERRAND_WAIT_MAX_SEC * 1000L));
		_errandWaitUntil = now + PhantomPersona.humanDelayMs(waitMin, waitMax);
	}

	private boolean doErrands(long now)
	{
		if (_walker.isActive())
		{
			final PhantomWalker.Status st = _walker.update();
			if (st == PhantomWalker.Status.MOVING)
			{
				return true;
			}
			completeCurrentErrand(now);
			return true;
		}
		if (now < _errandWaitUntil)
		{
			return true;
		}
		if (!_errands.isEmpty())
		{
			_walker.walkTo(_errands.peekFirst());
			// If already at the NPC (ARRIVED) or unreachable (FAILED), walker clears itself immediately:
			// complete the errand now instead of re-queuing the same walkTo forever.
			if (_walker.update() != PhantomWalker.Status.MOVING)
			{
				completeCurrentErrand(now);
			}
			return true;
		}
		if (!_prepared)
		{
			prepareInTown();
		}
		return false;
	}
	
	private void thinkTown(long now)
	{
		if ((now >= _endgameCurrencyAt) && PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED)
		{
			_endgameCurrencyAt = now + 30_000L;
			PhantomEndgameTravel.exchangeWithNearbyPriest(_player);
		}
		if (_player.isInCombat() && !_player.isInsideZone(ZoneId.PEACE))
		{
			// Somebody attacks us outside the town: fight like at the spot.
			_walker.clear();
			thinkFarm(now);
			return;
		}
		if (_townTripSince == 0)
		{
			_townTripSince = now;
		}
		final boolean tripCapped = (now - _townTripSince) >= (Math.min(PhantomConfig.TOWN_TRIP_MAX_SEC, 55) * 1000L);
		if (_teleportTo != null)
		{
			thinkGatekeeper(now);
			return;
		}
		if ((_task == null) && (_pendingTask == null) && _errands.isEmpty() && (PhantomBuffEngine.getInstance().checkBeforePull(_player) == PhantomBuffEngine.PullBlock.SHOTS))
		{
			final int neededShot = PhantomBuffEngine.expectedShot(_player);
			final PhantomNpcShops.SpawnPoint localSeller = PhantomNpcShops.nearestSeller(_player, neededShot, 6000);
			if (localSeller != null)
			{
				addActionErrand(new Location(localSeller.x(), localSeller.y(), localSeller.z()), PhantomTownRoute.BUY, localSeller.npcId());
			}
			else
			{
				final PhantomNpcShops.SpawnPoint remoteSeller = PhantomNpcShops.nearestSeller(_player, neededShot, Integer.MAX_VALUE);
				if (remoteSeller != null)
				{
					_homeTown = PhantomWorld.nearestTown(_player.getRace(), _player.getLevel(), remoteSeller.x(), remoteSeller.y());
					_teleportTo = new Location(remoteSeller.x(), remoteSeller.y(), remoteSeller.z());
					thinkGatekeeper(now);
					return;
				}
			}
		}
		if ((_spotForGatekeeper || _wantQuestTown || needsNewbieQuestTownTrip(now)) && (_task == null) && (_pendingTask == null) && !PhantomBuffEngine.getInstance().needsNewbieBuff(_player) && !PhantomLootRoutine.shouldReturnToTown(_player))
		{
			_errands.clear();
			_errandKinds.clear();
			_errandNpcs.clear();
			_errandActions.clear();
			_errandNpcIds.clear();
			_walker.clear();
			if (!_prepared)
			{
				prepareInTown();
			}
			if (goFarm(now))
			{
				return;
			}
		}
		if (tripCapped && (_task == null) && (_pendingTask == null))
		{
			// Whole town trip is capped (TownTripMaxSec, default 180 s): drop the remaining errands and pauses and go hunting.
			_errands.clear();
			_errandKinds.clear();
			_errandNpcs.clear();
			_errandActions.clear();
			_errandNpcIds.clear();
			_walker.clear();
			_townAfkUntil = 0;
			if (_player.isSitting())
			{
				_player.standUp();
			}
			if (!_prepared)
			{
				prepareInTown();
			}
			if (goFarm(now))
			{
				if ((_state == State.TOWN) && (_teleportTo == null) && (_task == null) && (_pendingTask == null))
				{
					if (_spot != null)
					{
						startTravel(now); // a spot was chosen but nothing started: travel there
					}
					else
					{
						_townTripSince = now; // nothing started: retry on the next cap window instead of spinning
					}
				}
				return;
			}
		}
		if (PhantomPartyRecruiter.getInstance().shouldWaitAtCatacomb(_player, now))
		{
			if (_walker.isActive())
			{
				_walker.clear();
				_player.stopMove(null);
			}
			return;
		}
		// Needs Newbie Guide buffs in town and standing still: walk straight to the guide (covers errands that never start walking).
		if (PhantomBuffEngine.getInstance().needsNewbieBuff(_player) && !_player.isInCombat() && !_player.isMoving() && !_walker.isActive())
		{
			final Npc fg = PhantomBuffEngine.getInstance().findNearbyGuide(_player, 12000);
			if (fg != null)
			{
				if (_player.calculateDistance2D(fg) <= 240)
				{
					if (_player.isSitting())
					{
						_player.standUp();
					}
					PhantomBuffEngine.getInstance().requestNewbieSupport(_player, fg);
					return;
				}
				if (_player.isSitting())
				{
					_player.standUp();
				}
				moveTo(PhantomWorld.standNear(fg.getLocation()));
			}
		}
		// Needs Newbie Guide buffs while in town: make sure a guide visit is queued (also when the phantom was already in town,
		// e.g. levelled up past 8 there), resolved from live spawns even if the guide is not visible.
		if (_errands.isEmpty() && !_walker.isActive() && PhantomBuffEngine.getInstance().needsNewbieBuff(_player) && !_player.isInCombat())
		{
			final Npc guideNpc = PhantomBuffEngine.getInstance().findNearbyGuide(_player, 12000);
			if (guideNpc != null)
			{
				addErrand(new Location(guideNpc.getX(), guideNpc.getY(), guideNpc.getZ()), PhantomWorld.Poi.GUIDE, guideNpc);
			}
		}
		// A fresh phantom starts in town without a town entry: do the shopping trip before the first hunt.
		if (npcTrade() && !_routeQueued && !_walker.isActive())
		{
			_routeQueued = true;
			_townTripSince = now;
			_townPauseUntil = 0;
			_prepared = false;
			// Shopping first, then whatever was already queued (e.g. the newbie guide buff).
			final java.util.List<Location> e0 = new java.util.ArrayList<>(_errands);
			final java.util.List<PhantomWorld.Poi> k0 = new java.util.ArrayList<>(_errandKinds);
			final java.util.List<Npc> n0 = new java.util.ArrayList<>(_errandNpcs);
			final java.util.List<Integer> a0 = new java.util.ArrayList<>(_errandActions);
			final java.util.List<Integer> i0 = new java.util.ArrayList<>(_errandNpcIds);
			_errands.clear();
			_errandKinds.clear();
			_errandNpcs.clear();
			_errandActions.clear();
			_errandNpcIds.clear();
			queueShoppingRoute(false);
			_errands.addAll(e0);
			_errandKinds.addAll(k0);
			_errandNpcs.addAll(n0);
			_errandActions.addAll(a0);
			_errandNpcIds.addAll(i0);
		}
		if (doErrands(now))
		{
			return;
		}
		if (visitNewbieGuideForBuffs(now))
		{
			return;
		}
		// Waiting for a buffer source: do something useful in town (sell loot) instead of sitting AFK for long.
		if (PhantomBuffEngine.getInstance().waitingForBuffer(_player) && !_player.isInCombat())
		{
			if (_player.isSitting())
			{
				_player.standUp();
			}
			_townAfkUntil = 0;
			final PhantomBuffEngine.WaitFallback fb = PhantomBuffEngine.getInstance().chooseWaitFallback(_player);
			if (fb == PhantomBuffEngine.WaitFallback.SAFE_FARM)
			{
				// Short safe activity: farm mobs 5+ levels below with own self-buffs and potions while the buffer is found.
				if (goFarm(now))
				{
					return;
				}
			}
			else if ((fb == PhantomBuffEngine.WaitFallback.SELL) && PhantomBuffEngine.getInstance().doWaitingTownActivity(_player))
			{
				_stateUntil = now + 5_000L;
				return;
			}
			else if ((fb == PhantomBuffEngine.WaitFallback.CRAFT) && openLivingShop(now))
			{
				return;
			}
		}
		// Town dwell = the errands themselves + a short flavour pause (TownPauseMinSec..TownPauseMaxSec, default 5..15 s).
		// The old random TownMinSec..TownMaxSec (30..150 s) of standing around after the errands was town-AFK.
		if (_townPauseUntil == 0)
		{
			_townPauseUntil = now + (Rnd.get(PhantomConfig.TOWN_PAUSE_MIN_SEC, PhantomConfig.TOWN_PAUSE_MAX_SEC) * 1000L);
		}
		final boolean waiting = waitingInTownForPartyOrBuffer();
		if (now < _townPauseUntil)
		{
			return;
		}
		if (waiting && !tripCapped)
		{
			// Waiting for the party or the buffer is a reason to stay, but only up to the trip cap.
			return;
		}
		if (!waiting && canShop() && (Rnd.get(100) < (_farmer ? 40 : 85)) && PhantomStores.open(this))
		{
			_state = State.SHOP;
			_stateUntil = now + (Rnd.get(PhantomConfig.SHOP_MIN_MINUTES, PhantomConfig.SHOP_MAX_MINUTES) * 60_000L);
			_shopAdena = _player.getAdena();
			_shopStacks = stacks();
			return;
		}
		if (goFarm(now))
		{
			if ((_state == State.TOWN) && (_teleportTo == null) && (_task == null) && (_pendingTask == null))
			{
				// Reported success but nothing was started: do not idle, retry shortly.
				_townPauseUntil = now + 10_000L;
			}
			return;
		}
		// No spot found: short pause, then try again.
		_townPauseUntil = now + (Rnd.get(PhantomConfig.TOWN_PAUSE_MIN_SEC, PhantomConfig.TOWN_PAUSE_MAX_SEC) * 1000L);
		return;
	}

	/** Standing at the gatekeeper: after a short pause, the teleport. */
	private long _gkIdleSince;
	private int _gkLastX;
	private int _gkLastY;
	private long _gkProgressAt;

	/** True when the phantom has not changed position by more than 100 units for 20 s (walker active but stuck). */
	private boolean gkNoProgress(long now)
	{
		if ((Math.abs(_player.getX() - _gkLastX) + Math.abs(_player.getY() - _gkLastY)) > 100)
		{
			_gkLastX = _player.getX();
			_gkLastY = _player.getY();
			_gkProgressAt = now;
			return false;
		}
		if (_gkProgressAt == 0)
		{
			_gkProgressAt = now;
		}
		return (now - _gkProgressAt) > 20_000L;
	}

	private void thinkGatekeeper(long now)
	{
		// Watchdog: a pending gatekeeper teleport must not wait forever (run 5: main stood in town with a pending
		// teleport and no active walker). If nothing progresses for 20 s, teleport to the destination directly.
		if (_gkIdleSince == 0)
		{
			_gkIdleSince = now;
		}
		else if ((_teleportTo != null) && ((((now - _gkIdleSince) > 20_000L) && (!_player.isMoving() || gkNoProgress(now))) || ((now - _gkIdleSince) > 25_000L) || ((_townTripSince > 0) && ((now - _townTripSince) > 55_000L))))
		{
			final Location to = _teleportTo;
			_teleportTo = null;
			_gkIdleSince = 0;
			_walker.clear();
			teleport(to);
			startTravel(now);
			return;
		}
		if (_walker.isActive())
		{
			if (_walker.update() == PhantomWalker.Status.MOVING)
			{
				return;
			}
			_teleportAt = now + Rnd.get(2000, 5000);
			return;
		}
		if (now < _teleportAt)
		{
			return;
		}
		final Location to = _teleportTo;
		_teleportTo = null;
		_gkIdleSince = 0;
		if (_endgamePending != null)
		{
			_endgamePending = null;
			final PhantomEndgameKb.Dungeon d = PhantomEndgameTravel.isSpot(_spot) ? PhantomEndgameKb.getInstance().dungeon(_spot.key()) : null;
			if ((d != null) && PhantomEndgameTravel.enter(_player, d))
			{
				startTravel(now);
			}
			else
			{
				PhantomManager.getInstance().leaveSpot(this);
				_spot = null;
				// Return to a safe place if the party was already outside town.
				if (_player.isInsideZone(ZoneId.PEACE))
				{
					_state = State.TOWN;
					_stateUntil = now + 3000L;
				}
				else
				{
					startReturn(now);
				}
			}
			return;
		}
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2036, 1, 0, 0));
		teleport(to);
		startTravel(now);
	}
	
	/**
	 * A reason to stay in town after the errands: the buffer companion / main is not with us yet, or a levelling
	 * phantom has no buffer source at all. Capped by TownTripMaxSec.
	 */
	private boolean waitingInTownForPartyOrBuffer()
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED)
		{
			return false;
		}
		final int altId = _player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0);
		if ((altId > 0) && !PhantomBuffEngine.isCompanion(_player))
		{
			final Player alt = org.l2jmobius.gameserver.entity.World.getPlayer(altId);
			// Run 9: the companion stayed behind farming while the main returned to town; waiting for it kept the main
			// in town until the trip cap. Wait only for a companion that is itself in town or on its way there.
			final PhantomBrain ab = (alt != null) ? PhantomManager.getInstance().getBrain(alt) : null;
			final boolean altComing = (ab != null) && ((ab.getState() == State.TOWN) || (ab.getState() == State.RETURN) || (ab.getState() == State.SHOP) || alt.isInsideZone(ZoneId.PEACE));
			if ((alt != null) && !alt.isDead() && altComing && ((_player.getParty() == null) || (_player.getParty() != alt.getParty()) || (_player.calculateDistance2D(alt) > 3000)))
			{
				return true;
			}
		}
		if (PhantomBuffEngine.isCompanion(_player))
		{
			final Player main = org.l2jmobius.gameserver.entity.World.getPlayer(_player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_MAIN, 0));
			if ((main != null) && !main.isDead() && ((_player.getParty() == null) || (_player.getParty() != main.getParty())))
			{
				return true;
			}
		}
		return (_player.getLevel() >= PhantomConfig.MAIN_TOWN_LEVEL) && PhantomBuffEngine.getInstance().waitingForBuffer(_player) && !_player.isInParty();
	}

	/** Levelling phantom (lv20+) that has a buffer source in its party or owns a buffer companion. */
	private boolean wantsToHuntWithBuffer()
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || (_player.getLevel() < PhantomConfig.MAIN_TOWN_LEVEL))
		{
			return false;
		}
		final boolean ownsCompanion = _player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0) > 0;
		final boolean partyBuffer = _player.isInParty() && (PhantomBuffEngine.getInstance().partyHasBuffer(_player) || PhantomBuffEngine.isBufferClass(_player.getPlayerClass()));
		return ownsCompanion || partyBuffer;
	}

	/** QA telemetry: a follower in town that is moving, or whose leader is moving or doing errands, is busy, not idle. */
	public boolean followBusyInTown()
	{
		if ((_state != State.FOLLOW) || (_leader == null))
		{
			return false;
		}
		if (_player.isMoving() || _leader.isMoving())
		{
			return true;
		}
		final PhantomBrain lb = PhantomManager.getInstance().getBrain(_leader);
		return (lb != null) && lb.townErrandInProgress();
	}

	/** QA telemetry: a town errand is queued, being walked, or paused at the NPC. */
	public boolean townErrandInProgress()
	{
		return (_state == State.TOWN) && (!_errands.isEmpty() || _walker.isActive() || (System.currentTimeMillis() < _errandWaitUntil) || (_buffGuide != null));
	}

	/** QA telemetry: seconds since this town trip started, or -1 when not in town. */
	public long townTripSeconds()
	{
		return ((_state != State.TOWN) && (_state != State.SHOP)) || (_townTripSince == 0) ? -1 : (System.currentTimeMillis() - _townTripSince) / 1000;
	}

	/** Short description of why a phantom is in town / idle, for QA telemetry. */
	public String idleReason()
	{
		final StringBuilder sb = new StringBuilder();
		sb.append("state=").append(_state).append(" spot=").append(_spot != null ? _spot.key() : "-").append(" farmer=").append(_farmer);
		sb.append(" gate=").append(PhantomBuffEngine.getInstance().checkBeforePull(_player));
		sb.append(" teleportPending=").append(_teleportTo != null).append(" walker=").append(_walker.isActive());
		sb.append(" task=").append(_task == null ? "-" : _task.name()).append(" pendingTask=").append(_pendingTask != null);
		sb.append(" leader=").append(_leader != null).append(" party=").append(_player.isInParty());
		sb.append(" huntWithBuffer=").append(wantsToHuntWithBuffer());
		sb.append(" stateUntilIn=").append((_stateUntil - System.currentTimeMillis()) / 1000).append("s");
		sb.append(" errands=").append(_errands.size()).append(" sitting=").append(_player.isSitting());
		sb.append(" townTrip=").append(_townTripSince == 0 ? -1 : (System.currentTimeMillis() - _townTripSince) / 1000).append("s");
		sb.append(" townPauseIn=").append(_townPauseUntil == 0 ? -1 : (_townPauseUntil - System.currentTimeMillis()) / 1000).append("s");
		return sb.toString();
	}

	private boolean needsNewbieQuestTownTrip(long now)
	{
		if ((_player.getLevel() < 6) || (_player.getLevel() >= 20) || (_task != null) || (_pendingTask != null) || ((_leader != null) && keepBuffPartyOnTownReturn()))
		{
			return false;
		}
		final boolean couponDue = PhantomConfig.NEWBIE_COUPONS_ENABLED && (org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.pending(_player) != null);
		final boolean shotsDue = PhantomConfig.SIDE_QUESTS_ENABLED && org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestEngine.getInstance().hasDueNewbieShotQuest(_player, now);
		return couponDue || shotsDue;
	}

	private boolean goFarm(long now)
	{
		_wantQuestTown = false;
		// Minimum kit gate (Dot min kit): restock first; if broke, take a cheaper spot. Never stay idle in town.
		final boolean cheaperSpot = PhantomGearProgression.checkKitBeforeFarm(_player) == PhantomGearProgression.KitDecision.CHEAPER_SPOT;
		// A new trip starts after leaving a knowledge-base dungeon.
		if (_endgameDungeon != null)
		{
			startReturn(now);
			return true;
		}
		// Never leave town for a hunt while the Newbie Guide buffs are missing and a guide stands in this town.
		if (PhantomBuffEngine.getInstance().needsNewbieBuff(_player) && !_player.isInCombat())
		{
			final String town = PhantomWorld.nearestTown(_player.getRace(), _player.getLevel(), _player.getX(), _player.getY());
			final Location gp = PhantomWorld.closest(town, PhantomWorld.Poi.GUIDE, _player.getX(), _player.getY());
			if ((gp != null) && (_player.calculateDistance2D(gp) <= 12000))
			{
				if (visitNewbieGuideForBuffs(now))
				{
					return true;
				}
				if (PhantomBuffEngine.getInstance().needsNewbieBuff(_player))
				{
					return true; // stay in town and retry the guide instead of hunting unbuffed
				}
			}
		}
		if (PhantomConfig.REAL_CLASS_QUESTS_ENABLED && org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().needsClassQuest(_player))
		{
			if (org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().startOrResume(this))
			{
				return true;
			}
		}
		// Weapon coupons are independent of side quests; class quests still go first.
		if (org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestEngine.getInstance().startWeaponCouponsIfDue(this, now))
		{
			return true;
		}
		// Side quests (newbie shot quests at lv6/lv9-12, village adena quests from lv21) only when no class quest is pending.
		if (PhantomConfig.SIDE_QUESTS_ENABLED && !org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().needsClassQuest(_player))
		{
			if (org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestEngine.getInstance().startIfDue(this, now))
			{
				return true;
			}
		}
		final String archetype = PhantomGear.archetype(_player);
		final int level = _player.getLevel();
		PhantomSpots.Spot spot = null;
		final int maxPerSpot = level < 10 ? PhantomConfig.NEWBIE_SPOT_MAX_PHANTOMS : PhantomConfig.SPOT_MAX_PHANTOMS;
		if (_spotForGatekeeper && (_spot != null) && (level >= _spot.minLevel()) && (level <= _spot.maxLevel()))
		{
			spot = _spot;
			_spotForGatekeeper = false;
		}
		else if (PhantomConfig.SPOT_INTELLIGENCE_ENABLED)
		{
			final java.util.List<PhantomSpots.Spot> candidates = new java.util.ArrayList<>(5);
			for (int i = 0; i < 5; i++)
			{
				final PhantomSpots.Spot s = PhantomSpots.pickNear(_homeTown, level, archetype, _player.getX(), _player.getY(), _player.getZ(), i);
				if (s != null)
				{
					candidates.add(s);
				}
			}
			// Dot leveling plan: validated spots for this class and level band join the candidates (tuned spots stay).
			if (PhantomConfig.LEVELING_PLAN_ENABLED && PhantomConfig.LEVELING_PLAN_SPOTS_ENABLED)
			{
				int added = 0;
				for (PhantomSpots.Spot s : PhantomLevelingPlan.getInstance().candidateSpots(_player.getPlayerClass(), level))
				{
					if (added >= PhantomConfig.LEVELING_PLAN_MAX_SPOT_CANDIDATES)
					{
						break;
					}
					final int lpMinLv = (level >= 4) ? Math.max(1, level - 2) : Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW);
					if (candidates.stream().noneMatch(c -> c.key().equals(s.key())) && PhantomSpots.hasLiveMonsterNear(s.anchor().getX(), s.anchor().getY(), s.anchor().getZ(), 900, lpMinLv, level + PhantomConfig.FARM_LEVEL_ABOVE))
					{
						candidates.add(s);
						added++;
					}
				}
			}
			// Endgame KB: validated Seven Signs dungeons for existing phantom parties.
			if (PhantomConfig.ENDGAME_KB_ENABLED && PhantomConfig.ENDGAME_KB_SPOTS_ENABLED && (_player.getParty() != null)
				&& (_player.isIn7sDungeon() || (Rnd.get(100) < PhantomConfig.SEVEN_SIGNS_CATA_PERCENT)))
			{
				for (PhantomSpots.Spot s : PhantomEndgameTravel.candidates(_player))
				{
					if (candidates.stream().noneMatch(c -> c.key().equals(s.key())))
					{
						candidates.add(s);
					}
				}
			}
			PhantomSpots.Spot preferred = PhantomSpotIntelligence.getInstance().selectBestSpot(_player.getObjectId(), level, candidates, now);
			if (cheaperSpot)
			{
				final PhantomSpots.Spot cheaper = PhantomGearProgression.cheaperSpot(_player, candidates);
				if (cheaper != null)
				{
					preferred = cheaper;
				}
			}
			if (PhantomConfig.PEER_LEARNING_TRIALS_ENABLED && (preferred != null))
			{
				final var decision = PhantomPeerLearning.getInstance().compare(_player.getObjectId(), peerContext(_player), preferred.key(),
					candidates.stream().map(PhantomSpots.Spot::key).distinct().toList(), _trips, now);
				if (decision.kind() != PhantomPeerLearning.Recommendation.KEEP)
				{
					preferred = candidates.stream().filter(c -> c.key().equals(decision.spot())).findFirst().orElse(preferred);
				}
			}
			if ((preferred != null) && PhantomManager.getInstance().joinSpot(this, preferred, maxPerSpot))
			{
				spot = preferred;
			}
			else
			{
				for (PhantomSpots.Spot c : candidates)
				{
					if (PhantomManager.getInstance().joinSpot(this, c, maxPerSpot))
					{
						spot = c;
						break;
					}
				}
			}
		}
		else
		{
			for (int i = 0; (i < 5) && (spot == null); i++)
			{
				final PhantomSpots.Spot s = PhantomSpots.pickNear(_homeTown, level, archetype, _player.getX(), _player.getY(), _player.getZ(), i);
				if ((s != null) && PhantomManager.getInstance().joinSpot(this, s, maxPerSpot))
				{
					spot = s;
				}
			}
		}
		if (spot == null)
		{
			return false;
		}
		_spot = spot;
		_peerVisit = now;
		_trips++;
		_farmUntil = now + (Rnd.get(PhantomConfig.FARM_MIN_MINUTES, PhantomConfig.FARM_MAX_MINUTES) * 60_000L);
		_noPreySince = 0;
		
		final Location anchor = spot.anchor();
		_endgamePending = null;
		if (PhantomEndgameTravel.isSpot(spot))
		{
			if (_endgameDungeon != null)
			{
				startTravel(now);
			}
			else
			{
				_endgamePending = anchor;
				_teleportTo = anchor;
				_state = State.TOWN;
				_walker.clear();
				_teleportAt = now + Rnd.get(1000, 3000);
			}
		}
		else if (_player.calculateDistance2D(anchor) <= ((level < 10) ? Math.min(PhantomConfig.WALK_MAX_DISTANCE, 5500) : PhantomConfig.WALK_MAX_DISTANCE))
		{
			// Close enough: walk there, like every newbie does.
			startTravel(now);
		}
		else
		{
			// Far: the gatekeeper of the town, then a teleport to the area and the last part on foot.
			_teleportTo = arrivalNear(anchor);
			final Location gk = PhantomWorld.closest(_homeTown, PhantomWorld.Poi.GATEKEEPER, _player.getX(), _player.getY());
			_state = State.TOWN;
			if ((gk != null) && (_player.calculateDistance2D(gk) < 3500))
			{
				_walker.walkTo(PhantomWorld.standNear(gk));
				_walker.update();
			}
			else
			{
				_teleportAt = now + Rnd.get(1000, 3000);
			}
		}
		if (Rnd.get(100) < PhantomConfig.GROUP_PERCENT)
		{
			PhantomParty.formGroup(this);
		}
		return true;
	}
	
	/** Where a teleport drops the phantom: some distance from the spot, with a walkable way to it. */
	private Location arrivalNear(Location anchor)
	{
		if (PhantomConfig.WALK_TO_SPOT)
		{
			for (int i = 0; i < 8; i++)
			{
				final double angle = Rnd.nextDouble() * Math.PI * 2;
				final int dist = Rnd.get(PhantomConfig.ARRIVAL_MIN_DISTANCE, PhantomConfig.ARRIVAL_MAX_DISTANCE);
				final int x = anchor.getX() + (int) (Math.cos(angle) * dist);
				final int y = anchor.getY() + (int) (Math.sin(angle) * dist);
				final int z = GeoEngine.getInstance().getHeight(x, y, anchor.getZ());
				if ((Math.abs(z - anchor.getZ()) < 300) && GeoEngine.getInstance().canMoveToTarget(x, y, z, anchor.getX(), anchor.getY(), anchor.getZ(), 0))
				{
					return new Location(x, y, z);
				}
			}
		}
		return PhantomManager.randomPointNear(anchor, 150);
	}
	
	private void startTravel(long now)
	{
		_townTripSince = 0;
		_townPauseUntil = 0;
		_state = State.TRAVEL;
		_stateUntil = now + ((_player.getLevel() < 10) ? 75_000L : 480_000L);
		if (_spot != null)
		{
			_walker.walkVia(_spot.via(), _spot.anchor());
		}
	}
	
	// ------------------------------------------------------------------ store
	
	private int stacks()
	{
		final int sell = _player.getSellList() == null ? 0 : _player.getSellList().getItemCount();
		final int buy = _player.getBuyList() == null ? 0 : _player.getBuyList().getItemCount();
		return sell + buy;
	}
	
	/** Count what live players bought from / sold to the store (adena change). */
	private void trackShop()
	{
		final long adena = _player.getAdena();
		final long diff = adena - _shopAdena;
		if (diff > 0)
		{
			PhantomEconomy.ADENA_EARNED_STORES.addAndGet(diff);
		}
		else if (diff < 0)
		{
			PhantomEconomy.ADENA_SPENT_STORES.addAndGet(-diff);
		}
		_shopAdena = adena;
		final int st = stacks();
		if ((diff != 0) || (st != _shopStacks))
		{
			ambient("store_done", "store_done", 50);
		}
		_shopStacks = st;
	}
	
	private void thinkShop(long now)
	{
		trackShop();
		if (!_player.isInStoreMode() || (now > _stateUntil))
		{
			PhantomStores.close(_player);
			enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
		}
	}
	
	// ------------------------------------------------------------------ party
	
	/** Leave the party role: back to town (by scroll when outside). */
	private void stopFollow(long now, boolean leaveParty, boolean polite)
	{
		_leader = null;
		releaseTarget();
		if (leaveParty)
		{
			PhantomParty.leave(_player, polite);
		}
		if (_player.isInsideZone(ZoneId.PEACE))
		{
			enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
		}
		else
		{
			_state = State.FARM;
			startReturn(now);
		}
	}
	
	/**
	 * A non-leader member of a phantom party that is not following (dropped follow, revived, restocked in town)
	 * goes back to following the party leader instead of farming on its own away from the buffer.
	 * @return true if following was resumed
	 */
	private boolean keepBuffPartyOnTownReturn()
	{
		final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
		if ((party == null) || !PhantomConfig.BUFF_SYSTEM_ENABLED)
		{
			return false;
		}
		final int ownAlt = _player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0);
		final Player alt = ownAlt > 0 ? org.l2jmobius.gameserver.entity.World.getPlayer(ownAlt) : null;
		final boolean ownCompanionInParty = (alt != null) && party.containsPlayer(alt);
		boolean bufferMember = false;
		for (Player m : party.getMembers())
		{
			if ((m != null) && PhantomBuffEngine.isBufferClass(m.getPlayerClass()) && (m.getLevel() >= 20))
			{
				bufferMember = true;
			}
		}
		return PhantomBuffEngine.keepPartyOnTownReturn(ownCompanionInParty, PhantomBuffEngine.isCompanion(_player), bufferMember, party.getMemberCount());
	}

	private static boolean isQuestTask(PhantomTask task)
	{
		if (task == null)
		{
			return false;
		}
		final String n = task.name();
		return (n != null) && (n.startsWith("class_quest:") || n.startsWith("side_quest:"));
	}

	/** Drop the current class/side quest task without going home, staying in the party. */
	private void dropQuestTaskKeepParty()
	{
		final PhantomTask task = _task;
		_task = null;
		if (task != null)
		{
			try
			{
				task.end(this);
			}
			catch (Exception e)
			{
				// keep going
			}
		}
		releaseTarget();
		_walker.clear();
	}

	/**
	 * Party cohesion in buffer parties:
	 * - a non-leader member busy with its own class/side quest drops it and follows the leader;
	 * - the leader on a first class-change quest at lv24+ (quest mobs lv12-19) pauses the quest and farms a level spot with the party.
	 */
	private void keepBufferPartyCohesion()
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || _player.isDead() || (_state != State.TASK) || !isQuestTask(_task))
		{
			return;
		}
		final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
		if (party == null)
		{
			return;
		}
		final Player leader = party.getLeader();
		if ((leader == null) || !PhantomManager.isPhantom(leader))
		{
			return;
		}
		boolean bufferMember = PhantomBuffEngine.isBufferClass(_player.getPlayerClass());
		for (Player m : party.getMembers())
		{
			if ((m != null) && PhantomBuffEngine.isBufferClass(m.getPlayerClass()) && (m.getLevel() >= 20))
			{
				bufferMember = true;
			}
		}
		final boolean isLeader = party.isLeader(_player);
		final boolean classQuest = _task.name().startsWith("class_quest:");
		if (PhantomBuffEngine.shouldDropQuestToFollowParty(true, isLeader, true, bufferMember, true))
		{
			dropQuestTaskKeepParty();
			followLeader(leader, Long.MAX_VALUE);
		}
		else if (PhantomBuffEngine.shouldDeferUnderleveledQuest(true, isLeader, bufferMember, party.getMemberCount(), _player.getLevel(), classQuest))
		{
			dropQuestTaskKeepParty();
			_state = State.FARM;
		}
	}

	private boolean resumePartyFollow()
	{
		if ((_state == State.FOLLOW) || (_state == State.TASK) || (_leader != null) || (_task != null) || (_pendingTask != null) || _player.isDead() || _player.isInStoreMode())
		{
			return false;
		}
		final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
		if ((party == null) || party.isLeader(_player))
		{
			return false;
		}
		final Player leader = party.getLeader();
		if ((leader == null) || (leader == _player) || !leader.isOnline() || !PhantomManager.isPhantom(leader))
		{
			return false;
		}
		// A main that owns a buffer companion leads its own pair; it must not start following another leader.
		final int ownAlt = _player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0);
		if ((ownAlt > 0) && party.containsPlayer(org.l2jmobius.gameserver.entity.World.getPlayer(ownAlt)) && !PhantomBuffEngine.isCompanion(_player))
		{
			return false;
		}
		final boolean bufferParty = PhantomBuffEngine.getInstance().partyHasBuffer(_player) || ((_player.getLevel() >= 20) && PhantomBuffEngine.isBufferClass(_player.getPlayerClass()));
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !bufferParty)
		{
			return false;
		}
		followLeader(leader, Long.MAX_VALUE);
		return true;
	}

	private void thinkFollow(long now)
	{
		// A main that owns a buffer companion in the same party leads its own pair instead of following another leader.
		if ((_leader != null) && (_player.getParty() != null) && !PhantomBuffEngine.isCompanion(_player))
		{
			final int ownAlt = _player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_ALT, 0);
			final Player alt = ownAlt > 0 ? org.l2jmobius.gameserver.entity.World.getPlayer(ownAlt) : null;
			if ((alt != null) && (_leader != alt) && _player.getParty().containsPlayer(alt) && !_player.isInCombat())
			{
				_leader = null;
				_walker.clear();
				_state = State.FARM;
				return;
			}
		}
		// A follower in town restocks its own supplies (e.g. a buffer companion that spent its Scroll of Escape);
		// otherwise its supply gate stays closed and the pair stands in town.
		if (PhantomConfig.BUFF_SYSTEM_ENABLED && !_player.isDead() && !_player.isInCombat() && _player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE)
			&& (!PhantomBuffEngine.shotsOk(_player) || !PhantomBuffEngine.potionsOk(_player)))
		{
			PhantomGear.sellLoot(_player, false);
			PhantomGear.restock(_player);
			org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(_player, false);
		}
		if (PhantomConfig.BUFF_SYSTEM_ENABLED && !_player.isCastingNow())
		{
			PhantomBuffEngine.getInstance().tickPartyBuffs(_player, now);
			// Followers (e.g. a young buffer companion) take the Newbie Helper buffs too while a guide is close.
			final PhantomBuffEngine nb = PhantomBuffEngine.getInstance();
			if (nb.needsNewbieBuff(_player) && !_player.isInCombat())
			{
				final org.l2jmobius.gameserver.entity.actor.Npc guide = nb.findNearbyGuide(_player, 300);
				if (guide != null)
				{
					nb.requestNewbieSupport(_player, guide);
				}
				else if (!_player.isInCombat() && (nb.findNearbyGuide(_player, 4000) != null))
				{
					// Guide is in this town but not next to us: walk over to it (a follower whose leader idles never gets buffs otherwise).
					if (visitNewbieGuideForBuffs(now))
					{
						return;
					}
				}
			}
			nb.maintainSelfBuffs(_player);
		}
		final Player leader = _leader;
		final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
		if ((leader == null) || !leader.isOnline() || (party == null) || !party.containsPlayer(leader))
		{
			stopFollow(now, party != null, false);
			return;
		}
		final boolean liveLeader = !PhantomManager.isPhantom(leader);
		final PhantomCatacombTask catacomb = (!liveLeader && party.isLeader(leader)) ? PhantomCatacombTask.forLeader(leader) : null;
		if ((catacomb != null) && (catacomb.route() != null))
		{
			if (catacomb.returning() && _player.isIn7sDungeon())
			{
				if (!_player.isInCombat() && (findMobAttacker() == null))
				{
					catacomb.route().approachExit(_player, _walker);
					return;
				}
			}
			else if (!catacomb.returning() && !_player.isIn7sDungeon())
			{
				if (catacomb.route().approachEntry(_player, _walker) == PhantomCatacombRoute.Passage.DENIED)
				{
					stopFollow(now, true, true);
				}
				return;
			}
			else if (catacomb.returning())
			{
				// Wait on the surface for the native party to finish leaving.
				return;
			}
		}
		final Monster attacker = findMobAttacker();
		if (liveLeader && (now > _partyUntil) && (attacker == null) && !_player.isInCombat())
		{
			stopFollow(now, true, true);
			return;
		}
		
		// Survival.
		final double hp = _player.getCurrentHp() / _player.getMaxHp();
		final PhantomTrainFarmer trains = PhantomTrainFarmer.getInstance();
		final boolean holdingOwnHeal = trains.shouldHoldHealForLimitPrep(_player);
		if (!holdingOwnHeal && ((hp * 100) < PhantomConfig.POTION_HP_PERCENT) && PhantomGear.usePotion(_player))
		{
			_potions++;
		}
		if (!_player.isCastingNow())
		{
			boolean healParty = false;
			for (Player member : party.getMembers())
			{
				if ((member != null) && member.isOnline() && !member.isDead()
					&& ((member.getCurrentHp() / Math.max(1.0, member.getMaxHp())) < 0.82)
					&& !trains.shouldHoldHealForLimitPrep(member)
					&& (_player.calculateDistance2D(member) < 900)
					&& ((member == _player) || GeoEngine.getInstance().canSeeTarget(_player, member)))
				{
					healParty = true;
					break;
				}
			}
			if (healParty && PhantomCombatEngine.getInstance().execute(_player, null, _persona, _lodTier, false, now))
			{
				return;
			}
			if ((hp < 0.55) && !holdingOwnHeal)
			{
				final Skill heal = PhantomGear.healSkill(_player);
				if (heal != null)
				{
					_player.setTarget(_player);
					if (_player.useMagic(heal, false, false))
					{
						return;
					}
				}
			}
		}
		
		final Location gather = (catacomb == null) ? null : catacomb.gatherPoint();
		if ((gather != null) && (attacker == null) && !_player.isInCombat() && !_player.isCastingNow()
			&& ((_player.calculateDistance2D(leader) > 320) || !GeoEngine.getInstance().canSeeTarget(_player, leader)))
		{
			if (!_walker.isActive() || !gather.equals(_walker.getDestination()))
			{
				_walker.walkTo(gather);
			}
			_walker.update();
			return;
		}
		if ((catacomb != null) && !catacomb.returning() && (gather == null) && (attacker == null) && !_player.isInCombat() && !_player.isCastingNow()
			&& ((_player.calculateDistance2D(leader) > 220) || !GeoEngine.getInstance().canSeeTarget(_player, leader)))
		{
			final Location leaderLoc = new Location(leader.getX(), leader.getY(), leader.getZ());
			final Location dest = _walker.getDestination();
			if (!_walker.isActive() || (dest == null) || (Math.hypot(dest.getX() - leaderLoc.getX(), dest.getY() - leaderLoc.getY()) > 180))
			{
				_walker.walkTo(leaderLoc);
			}
			_walker.update();
			return;
		}

		final double dist = _player.calculateDistance2D(leader);
		// Buffer companion far from its own main regroups even while fighting (run 9: Verasta kept farming alone
		// 31k away from its main, which had returned to town).
		if ((dist > 4000) && PhantomBuffEngine.isCompanion(_player) && (_player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_MAIN, 0) == leader.getObjectId()) && (_player.getParty() != null) && _player.getParty().containsPlayer(leader) && !_player.isCastingNow())
		{
			releaseTarget();
			PhantomBuffEngine.regroupCompanion(this, leader);
			return;
		}
		if (dist > 4000)
		{
			// Phase 10: No cheat blink-teleport directly onto party leader (e.g. deep in Catacombs).
			// Walk toward the leader on foot if reasonably close, or regroup/depart politely if unreachable.
			if (!_player.isInCombat())
			{
				if (dist <= 12000)
				{
					final Location leaderLoc = new Location(leader.getX(), leader.getY(), leader.getZ());
					final Location dest = _walker.getDestination();
					if ((dest == null) || (Math.hypot(dest.getX() - leaderLoc.getX(), dest.getY() - leaderLoc.getY()) > 450))
					{
						_walker.walkTo(leaderLoc);
					}
					_walker.update();
				}
				else if (_player.getParty() != null && _player.getParty().getLeader() == leader && PhantomManager.isPhantom(leader))
				{
					// Phantom party (buffer party / LFP): stay in the party and travel to the leader's town instead of
					// dropping out and farming alone, unbuffed, away from the buffer.
					final String leaderTown = PhantomWorld.nearestTown(leader.getRace(), leader.getLevel(), leader.getX(), leader.getY());
					final Location townLoc = PhantomConfig.TOWNS.get(leaderTown);
					if ((townLoc != null) && (_player.calculateDistance2D(townLoc) > 3000) && !_player.isTeleporting())
					{
						_player.teleToLocation(townLoc.getX() + 60, townLoc.getY() + 60, townLoc.getZ(), false);
					}
					else
					{
						final Location leaderLoc = new Location(leader.getX(), leader.getY(), leader.getZ());
						_walker.walkTo(leaderLoc);
						_walker.update();
					}
				}
				else if (PhantomBuffEngine.isCompanion(_player) && (_player.getVariables().getInt(PhantomBuffEngine.VAR_BUFFER_MAIN, 0) == leader.getObjectId()) && (_player.getParty() != null) && _player.getParty().containsPlayer(leader))
				{
					// Buffer companion far from its own main (e.g. the main party is led by someone else, or the companion
					// walked home without a Scroll of Escape): regroup with the main instead of leaving the party.
					// Run 7: Verasta left the party here and the pair stayed split for about 6 min while the main farmed unbuffered.
					PhantomBuffEngine.regroupCompanion(this, leader);
				}
				else
				{
					// Leader is in a distant territory; politely stop following rather than blinking across the map.
					stopFollow(now, true, true);
				}
			}
			return;
		}
		
		// Assist: our attacker first, then CP Main Assist's live target, then leader's target.
		Monster target = attacker;
		final Player ma = PhantomConstantPartyManager.getInstance().getMainAssist(_player);
		if ((target == null) && (ma != null) && (ma != _player) && ma.isOnline() && !ma.isDead() && (ma.getTarget() instanceof Monster maMob) && !maMob.isDead() && (ma.isInCombat() || maMob.isInCombat()) && (_player.calculateDistance2D(maMob) < 1500))
		{
			target = maMob;
		}
		if ((target == null) && (leader.getTarget() instanceof Monster mob) && !mob.isDead() && (leader.isInCombat() || mob.isInCombat()) && (_player.calculateDistance2D(mob) < 1500))
		{
			target = mob;
		}
		// Phase 9: Destroyer/Warlord AoE train farming cycle.
		if (PhantomConfig.TRAIN_FARMING_ENABLED && PhantomTrainFarmer.isTrainEligible(_player.getPlayerClass())
			&& !PhantomCatacombTask.isDriving(leader) && !PhantomPartyRecruiter.getInstance().isGatheringCatacombParty(leader.getObjectId())
			&& PhantomTrainFarmer.getInstance().tickTrain(_player, _spot != null ? _spot.anchor() : _player.getLocation(), now))
		{
			return;
		}
		
		if ((_target != null) && (_target.isDead() || !_target.isSpawned()))
		{
			if (_target.isDead())
			{
				if (_target.isSweepActive() && (_target.getSpoilerObjectId() == _player.getObjectId()))
				{
					PhantomCombatEngine.getInstance().execute(_player, _target, _persona, _lodTier, false, now);
				}
				_kills++;
				_lootReadyAt = now + computeLootDelayMs();
			}
			releaseTarget();
		}
		// Quest kill credit (and script spawns such as Actea/Luell in Q00217) goes only to the killer: a buffer companion
		// must not attack while its leader is doing a real class quest, otherwise it steals the kills.
		if ((target != null) && PhantomBuffEngine.isCompanion(_player) && PhantomConfig.REAL_CLASS_QUESTS_ENABLED
			&& org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().needsClassQuest(leader))
		{
			target = null;
			if (_player.isAttackingNow() || _player.isCastingNow() || (_target != null))
			{
				releaseTarget();
				_player.abortAttack();
				_player.abortCast();
				_player.getAI().setIntentionIdle();
			}
		}
		final boolean partyHealer = "healer".equals(org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry.strategyFor(_player.getPlayerClass()).archetype());
		if ((target != null) && !(partyHealer && (_player.isIn7sDungeon() || (trains.getSession(leader.getObjectId()) != null))))
		{
			if (target != _target)
			{
				releaseTarget();
				setTarget(target, now);
			}
			attack(target, _player.getPlayerClass().isMage());
			return;
		}
		if (dist > 400)
		{
			// Keep a fixed place beside the leader; a new trip only when the leader really moved on.
			final Location dest = _walker.getDestination();
			if ((dest == null) || (Math.hypot(dest.getX() - leader.getX(), dest.getY() - leader.getY()) > 350))
			{
				if (PhantomConfig.SPATIAL_CHOREOGRAPHY_ENABLED)
				{
					int slotIdx = Math.abs(_player.getObjectId()) % 8;
					if (_player.isInParty() && (_player.getParty() != null))
					{
						final int idx = _player.getParty().getMembers().indexOf(_player);
						if (idx >= 0)
						{
							slotIdx = idx;
						}
					}
					final Location formDest = PhantomSpatialChoreography.getInstance().computeCpFormationTarget(leader, _player, slotIdx);
					if (formDest != null)
					{
						_walker.walkTo(formDest);
					}
				}
				else
				{
					final double a = Math.toRadians(_followAngle);
					final int x = leader.getX() + (int) (Math.cos(a) * 120);
					final int y = leader.getY() + (int) (Math.sin(a) * 120);
					_walker.walkTo(new Location(x, y, GeoEngine.getInstance().getHeight(x, y, leader.getZ())));
				}
			}
			if (_walker.update() == PhantomWalker.Status.FAILED)
			{
				moveTo(new Location(leader.getX(), leader.getY(), leader.getZ()));
			}
			return;
		}
		_walker.clear();
		if (!PhantomCombatEngine.getInstance().execute(_player, null, _persona, _lodTier, false, now))
		{
			final Skill buff = PhantomGear.missingSelfBuff(_player);
			if ((buff != null) && !_player.isCastingNow())
			{
				_player.setTarget(_player);
				_player.useMagic(buff, false, false);
			}
		}
	}
	
	// ------------------------------------------------------------------ travel
	
	private void thinkTravel(long now)
	{
		if ((findMobAttacker() != null) || (_spot == null))
		{
			_walker.clear();
			_state = State.FARM;
			return;
		}
		final Location anchor = _spot.anchor();
		if ((_player.calculateDistance2D(anchor) < 350) || (now > _stateUntil))
		{
			_walker.clear();
			_travelFails = 0;
			_state = State.FARM;
			return;
		}
		// Monsters of the level on the way, close by: a player takes them (the hunt starts here).
		if (_player.calculateDistance2D(anchor) < (PhantomConfig.FARM_RADIUS * 1.5))
		{
			final Monster prey = findPrey(600);
			if (prey != null)
			{
				_walker.clear();
				_state = State.FARM;
				setTarget(prey, now);
				return;
			}
		}
		if (!_walker.isActive())
		{
			_walker.walkVia(_spot.via(), anchor);
		}
		if (_walker.update() == PhantomWalker.Status.FAILED)
		{
			if (_endgameDungeon != null)
			{
				_travelFails = 0;
				startReturn(now);
				return;
			}
			// Take another reachable spot when the current route cannot be walked.
			if (++_travelFails <= 2)
			{
				PhantomManager.getInstance().leaveSpot(this);
				final int level = _player.getLevel();
				_spot = null;
				for (int i = 1; (i < 5) && (_spot == null); i++)
				{
					final PhantomSpots.Spot s = PhantomSpots.pickNear(_homeTown, level, PhantomGear.archetype(_player), _player.getX(), _player.getY(), _player.getZ(), i);
					if ((s != null) && (_player.calculateDistance2D(s.anchor()) <= PhantomConfig.WALK_MAX_DISTANCE) && PhantomManager.getInstance().joinSpot(this, s, level < 10 ? PhantomConfig.NEWBIE_SPOT_MAX_PHANTOMS : PhantomConfig.SPOT_MAX_PHANTOMS))
					{
						_spot = s;
					}
				}
				if (_spot != null)
				{
					startTravel(now);
					return;
				}
			}
			// Nothing reachable on foot: back to town (gatekeeper next time).
			_travelFails = 0;
			_state = State.FARM;
			startReturn(now);
		}
	}
	
	// ------------------------------------------------------------------ farm
	
	private void thinkFarm(long now)
	{
		if (handlePvpThreat(now))
		{
			return;
		}
		final Monster attacker = findMobAttacker();
		final PhantomPsychologyEngine.PsychologyState psych = PhantomConfig.PSYCHOLOGY_ENABLED ? PhantomPsychologyEngine.getInstance().get(_player.getObjectId()) : null;
		if ((psych != null) && (attacker == null) && !_player.isInCombat())
		{
			final PhantomPsychologyEngine.SetbackDecision setback = PhantomTrainFarmer.getInstance().pollPendingSetbackDecision(_player.getObjectId());
			if (setback != null)
			{
				if (setback.shouldSwitchSpot())
				{
					PhantomManager.getInstance().leaveSpot(this);
					_spot = null;
					_noPreySince = 0;
				}
				if (setback.shouldSeekHealer())
				{
					PhantomPartyRecruiter.getInstance().requestHealerSupport(_player, _spot != null ? _spot.nameRu() : _homeTown, _player.getLocation(), now);
				}
			}
			if (!_wantTown && PhantomPsychologyEngine.getInstance().shouldTakeFatigueTownBreak(psych))
			{
				_wantTown = true;
			}
		}
		if (!_wantTown && (now >= _nextQuestTripAt) && (attacker == null) && !_player.isInCombat() && needsNewbieQuestTownTrip(now))
		{
			_wantTown = true;
			_wantQuestTown = true;
			_nextQuestTripAt = now + 180_000L;
		}
		PhantomGear.enableBestAutoShot(_player);
		final boolean needTown = _wantTown || !_player.isInventoryUnder80(false) || PhantomLootRoutine.shouldReturnToTown(_player);
		if (((now > _farmUntil) || needTown) && (attacker == null) && !_player.isInCombat())
		{
			startReturn(now);
			return;
		}
		
		if ((attacker == null) && !_player.isInCombat() && (now >= _nextWeaponCouponCheck))
		{
			_nextWeaponCouponCheck = now + 30_000L;
			if (org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestEngine.getInstance().startWeaponCouponsIfDue(this, now))
			{
				return;
			}
		}
		final boolean holdLimitHeal = PhantomTrainFarmer.getInstance().shouldHoldHealForLimitPrep(_player);
		final double hp = _player.getCurrentHp() / _player.getMaxHp();
		if (!holdLimitHeal && ((hp * 100) < PhantomConfig.POTION_HP_PERCENT))
		{
			if (PhantomGear.usePotion(_player))
			{
				_potions++;
			}
		}
		if (!holdLimitHeal && (hp < 0.55) && !_player.isCastingNow())
		{
			final Skill heal = PhantomGear.healSkill(_player);
			if (heal != null)
			{
				_player.setTarget(_player);
				_player.useMagic(heal, false, false);
				return;
			}
		}
		
		final boolean mystic = _player.getPlayerClass().isMage();
		final int restOffset = PhantomPsychologyEngine.computeRestThresholdOffsetPct(psych);
		final int effRestMp = Math.max(15, Math.min(85, PhantomConfig.REST_MP_PERCENT + restOffset));
		final int baseRestHp = Math.max(15, Math.min(85, PhantomConfig.REST_HP_PERCENT + restOffset));
		final int effRestHp = (_player.getLevel() < 10) ? Math.min(30, baseRestHp) : baseRestHp;
		final boolean lowMp = mystic && (_player.getLevel() >= 10) && (((_player.getCurrentMp() * 100) / _player.getMaxMp()) < effRestMp);
		final boolean restReady = (_player.getLevel() >= 10) || ((now - _restStartedAt) >= 45_000L);
		if (restReady && (attacker == null) && ((_target == null) || _target.isDead()) && (lowMp || ((hp * 100) < effRestHp)))
		{
			releaseTarget();
			_player.getAI().setIntentionIdle();
			_player.sitDown();
			_restStartedAt = now;
			_state = State.REST;
			return;
		}
		
		if ((_target != null) && (_target.isDead() || !_target.isSpawned()))
		{
			// Phase 10: Guarantee Spoiler Sweeper execution in solo FARM BEFORE releasing target or ground loot pickup.
			if (shouldSweepCorpseBeforeRelease(_target.isDead(), _target.isSweepActive(), _target.getSpoilerObjectId(), _player.getObjectId()))
			{
				final Skill sweeper = _player.getKnownSkill(42);
				if ((sweeper != null) && !_player.isSkillDisabled(sweeper) && (_player.calculateDistance2D(_target) <= 250))
				{
					_player.setTarget(_target);
					_player.useMagic(sweeper, false, false);
					return;
				}
				PhantomCombatEngine.getInstance().execute(_player, _target, _persona, _lodTier, false, now);
			}
			if (_target.isDead())
			{
				_kills++;
				if (_spot != null)
				{
					if ((_spotSessionKey == null) || !_spotSessionKey.equals(_spot.key()))
					{
						flushSpotSession(now, false);
						beginSpotSession(_spot, now);
					}
					_spotSessionKills++;
					if (_spotMobIds.size() < 8)
					{
						_spotMobIds.add(_target.getId());
					}
				}
				if (PhantomConfig.SPOT_INTELLIGENCE_ENABLED && (_spot != null))
				{
					PhantomSpotIntelligence.getInstance().recordKill(_spot.key());
				}
				if (PhantomConfig.PSYCHOLOGY_ENABLED)
				{
					PhantomPsychologyEngine.getInstance().recordKill(_player.getObjectId(), _player.getName(), now);
				}
				if (PhantomConfig.LEARNING_ENABLED)
				{
					if ((_spot != null) && (_spotSessionStartMs > 0L) && ((now - _spotSessionStartMs) >= 60_000L))
					{
						flushSpotSession(now, false);
					}
				}
			}
			releaseTarget();
		}
		
		// Keep the current target while it is alive and close; take the attacker only when we have none (no flipping between two mobs).
		if ((_target != null) && (_player.calculateDistance2D(_target) > 2200))
		{
			releaseTarget();
		}
		if ((attacker != null) && (_target == null))
		{
			_walker.clear();
			setTarget(attacker, now);
		}
		
		if (_target == null)
		{
			if (pickupLoot(now))
			{
				return;
			}
			if (PhantomConfig.BUFF_SYSTEM_ENABLED && (attacker == null) && !_player.isInCombat())
			{
				final PhantomBuffEngine buffs = PhantomBuffEngine.getInstance();
				// Buffs ran out (anywhere, also far from town): go back and get them before the next pull.
				final PhantomBuffEngine.PullBlock block = buffs.checkBeforePull(_player);
				if ((block == PhantomBuffEngine.PullBlock.BUFFS) || (block == PhantomBuffEngine.PullBlock.NO_BUFFER))
				{
					if (buffs.tickPartyBuffs(_player, now) || buffs.maintainSelfBuffs(_player))
					{
						return;
					}
					buffs.useBuffPotionIfUseful(_player, now);
					if ((buffs.checkBeforePull(_player) == PhantomBuffEngine.PullBlock.BUFFS) || (buffs.checkBeforePull(_player) == PhantomBuffEngine.PullBlock.NO_BUFFER))
					{
						if (buffs.sourceOf(_player) == PhantomBuffEngine.BuffSource.NEWBIE_GUIDE)
						{
							startReturn(now);
						}
						else if (!_player.isInParty() && !buffs.isSafeFallback(_player))
						{
							// No buffer source: wait in town for a buffer partner (pairing) instead of hunting unbuffed.
							startReturn(now);
						}
						return;
					}
				}
				if ((block == PhantomBuffEngine.PullBlock.SHOTS) || (block == PhantomBuffEngine.PullBlock.POTIONS))
				{
					// Supplies missing but affordable (or loot to sell): restock in town first.
					startReturn(now);
					return;
				}
				if (buffs.tickPartyBuffs(_player, now) || buffs.maintainSelfBuffs(_player))
				{
					return;
				}
				buffs.useBuffPotionIfUseful(_player, now);
			}
			final Skill buff = PhantomGear.missingSelfBuff(_player);
			if ((buff != null) && !_player.isCastingNow())
			{
				_player.setTarget(_player);
				_player.useMagic(buff, false, false);
				return;
			}
			final Monster prey = findPrey(PhantomConfig.FARM_RADIUS);
			if (prey == null)
			{
				roam(now);
				return;
			}
			_walker.clear();
			_noPreySince = 0;
			setTarget(prey, now);
		}
		
		// A target we cannot reach or hurt for a long time: give up on it for a while.
		if (((now - _targetSince) > 45_000) && (_target.getCurrentHp() >= _targetHp))
		{
			_ignore.put(_target.getObjectId(), now + 180_000);
			releaseTarget();
			return;
		}
		if (_target.getCurrentHp() < _targetHp)
		{
			_targetHp = _target.getCurrentHp();
			_targetSince = now;
		}
		attack(_target, mystic);
	}
	
	private void setTarget(Monster mob, long now)
	{
		_emptySpotSwitches = 0;
		_target = mob;
		_targetSince = now;
		_targetHp = mob.getCurrentHp();
		PhantomManager.getInstance().claim(mob, _player);
		PhantomTuringGuard.getInstance().registerSoloTarget(_player.getObjectId(), mob.getObjectId(), _player.isInParty());
	}
	
	private void attack(org.l2jmobius.gameserver.entity.actor.Creature mob, boolean mystic)
	{
		// Pre-pull gate: never start a fight unbuffed / without shots or potions (defending against an attacker is allowed).
		// The combat flag stays set for seconds after a kill, so it must not exempt the next pull: only a mob that is
		// attacking this phantom (defence) may be fought while the gate is closed.
		if ((mob instanceof Monster gateMob) && PhantomBuffEngine.gateAppliesToAttack(gateMob.getTarget() == _player, gateMob.isAttackingNow()) && !safeFallbackPullAllowed(gateMob))
		{
			releaseTarget();
			return;
		}
		if (_player.isSitting())
		{
			_player.standUp();
			return;
		}
		if (_player.isCastingNow())
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (PhantomCombatEngine.getInstance().execute(_player, mob, _persona, _lodTier, mob instanceof Player, now))
		{
			return;
		}
		if (_player.isInParty() && "healer".equals(org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry.strategyFor(_player.getPlayerClass()).archetype()))
		{
			return;
		}
		if ((_lodTier != PhantomLodManager.LodTier.MACRO) && PhantomConfig.RANGED_KITE_ENABLED && isRangedClass(_player) && (now >= _nextKiteAt) && (_player.calculateDistance2D(mob) < PhantomConfig.RANGED_KITE_MIN_DIST))
		{
			final double kiteDrift = PhantomConfig.PSYCHOLOGY_ENABLED
				? PhantomPsychologyEngine.computeKitePerceptionErrorRad(PhantomPsychologyEngine.getInstance().get(_player.getObjectId()), 1, now / 3000L)
				: 0.0;
			final Location kiteLoc = computeKiteLocation(_player, mob, PhantomConfig.RANGED_KITE_STEP_DIST, kiteDrift);
			if (kiteLoc != null)
			{
				_nextKiteAt = now + PhantomPersona.humanDelayMs(2500, 4500);
				moveTo(kiteLoc);
				return;
			}
		}
		if (_player.getTarget() != mob)
		{
			_player.setTarget(mob);
		}
		if (mystic || (Rnd.get(100) < 25))
		{
			final Skill skill = PhantomGear.attackSkill(_player);
			if (skill != null)
			{
				_player.useMagic(skill, false, false);
				return;
			}
		}
		if (!_player.isAttackingNow())
		{
			final boolean ordered = (_player.getAI().getIntention() == Intention.ATTACK) && (_player.getAI().getAttackTarget() == mob);
			if (!ordered || (!_player.isMoving() && ((now - _lastAttackOrder) > 2500)))
			{
				_lastAttackOrder = now;
				_player.getAI().setIntentionAttack(mob);
			}
		}
	}
	
	/** @return natural human reaction/loot delay in ms (350-1400ms by default, jittered). */
	public static long computeLootDelayMs()
	{
		final int minMs = Math.max(50, PhantomConfig.LOOT_DELAY_MIN_MS > 0 ? PhantomConfig.LOOT_DELAY_MIN_MS : 350);
		final int maxMs = Math.max(minMs, PhantomConfig.LOOT_DELAY_MAX_MS > 0 ? PhantomConfig.LOOT_DELAY_MAX_MS : 1400);
		return PhantomPersona.humanDelayMs(minMs, maxMs);
	}
	
	/** @return true for ranged archetypes (archers, nukers, summoners, healers) that should maintain distance. */
	public static boolean isRangedClass(Player player)
	{
		if (player == null)
		{
			return false;
		}
		final String arch = PhantomGear.archetype(player);
		return "archer".equals(arch) || "nuker".equals(arch) || "summoner".equals(arch) || "healer".equals(arch);
	}
	
	/**
	 * Computes a geodata-validated step-back kite location away from a melee threat.
	 * Tests straight-back and angled vectors (180 deg, +/-35 deg, +/-70 deg) via GeoEngine.
	 * @param player the ranged phantom
	 * @param threat the closing attacker
	 * @param stepDist desired step-back distance
	 * @return walkable Location or null if blocked
	 */
	public static Location computeKiteLocation(Player player, Creature threat, int stepDist)
	{
		return computeKiteLocation(player, threat, stepDist, 0.0);
	}
	
	/** Phase 12 overload: applies bounded situational perception drift (still GeoEngine validated). */
	public static Location computeKiteLocation(Player player, Creature threat, int stepDist, double perceptionDriftRad)
	{
		if ((player == null) || (threat == null) || (stepDist <= 0))
		{
			return null;
		}
		final int px = player.getX();
		final int py = player.getY();
		final int pz = player.getZ();
		final double awayAngle = Math.atan2(py - threat.getY(), px - threat.getX()) + perceptionDriftRad;
		final double[] offsets =
		{
			0.0,
			0.6,
			-0.6,
			1.2,
			-1.2
		};
		final GeoEngine geo = GeoEngine.getInstance();
		for (double off : offsets)
		{
			final int tx = px + (int) Math.round(Math.cos(awayAngle + off) * stepDist);
			final int ty = py + (int) Math.round(Math.sin(awayAngle + off) * stepDist);
			final int tz = geo.getHeight(tx, ty, pz);
			if ((Math.abs(tz - pz) <= 250) && geo.canMoveToTarget(px, py, pz, tx, ty, tz, player.getInstanceId()))
			{
				return new Location(tx, ty, tz);
			}
		}
		return null;
	}
	
	private boolean pickupLoot(long now)
	{
		if (!PhantomConfig.PICKUP_LOOT || !_player.isInventoryUnder80(false))
		{
			return false;
		}
		if (now < _lootReadyAt)
		{
			return false;
		}
		Item best = null;
		double bestDist = Double.MAX_VALUE;
		for (Item item : World.getVisibleObjectsInRange(_player, Item.class, PhantomConfig.PICKUP_RADIUS))
		{
			// Own loot only: no stealing from other players.
			if (!item.isSpawned() || (item.getDropProtection().getOwner() != _player))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(item);
			if (d < bestDist)
			{
				bestDist = d;
				best = item;
			}
		}
		if (best == null)
		{
			return false;
		}
		_pickups++;
		_player.getAI().setIntentionPickUp(best);
		return true;
	}
	
	private boolean isOnMe(Monster m)
	{
		return (m.getTarget() == _player) || (m.getMostHated() == _player);
	}
	
	private Monster findMobAttacker()
	{
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(_player, Monster.class, 900))
		{
			if (mob.isDead() || !isOnMe(mob))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(mob);
			if (d < bestDist)
			{
				bestDist = d;
				best = mob;
			}
		}
		return best;
	}
	
	/**
	 * Nearest monster of the level in a straight walkable line (or very close), not taken by somebody else.
	 * @param radius search radius
	 * @return the prey or null
	 */
	private Monster findPrey(int radius)
	{
		final int level = _player.getLevel();
		final Location base = _spot != null ? _spot.anchor() : new Location(_player.getX(), _player.getY(), _player.getZ());
		final long now = System.currentTimeMillis();
		_ignore.values().removeIf(t -> t < now);
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		// Broke and without shots/potions: farm cheaper (not above own level) mobs until supplies can be bought.
		final boolean careful = (level >= PhantomBuffEngine.NEWBIE_BUFF_MIN_LEVEL) && PhantomConfig.BUFF_SYSTEM_ENABLED && PhantomConfig.NEVER_FIGHT_UNBUFFED && (!PhantomBuffEngine.shotsOk(_player) || !PhantomBuffEngine.potionsOk(_player));
		final boolean safeFallback = PhantomBuffEngine.getInstance().isSafeFallback(_player);
		for (Monster mob : World.getVisibleObjectsInRange(_player, Monster.class, radius))
		{
			if (mob.isDead() || mob.isRaid() || mob.isRaidMinion() || !mob.isTargetable() || !mob.isAutoAttackable(_player) || _ignore.containsKey(mob.getObjectId()))
			{
				continue;
			}
			final int ml = mob.getLevel();
			if (safeFallback && !PhantomBuffEngine.safeFallbackMob(ml, level))
			{
				continue;
			}
			if (careful && (ml > level))
			{
				continue;
			}
			final int minPreyLv = ((level >= 4) && !safeFallback) ? (level - 2) : (level - PhantomConfig.FARM_LEVEL_BELOW - 2);
			final int maxPreyLv = (_player.getPlayerClass().isMage() && (level < PhantomBuffEngine.NEWBIE_BUFF_MIN_LEVEL)) ? level : (level + PhantomConfig.FARM_LEVEL_ABOVE);
			if ((ml > maxPreyLv) || (ml < minPreyLv))
			{
				continue;
			}
			if ((mob.getTarget() != null) && (mob.getTarget() != _player))
			{
				continue; // fighting somebody else
			}
			if ((mob.getCurrentHp() < mob.getMaxHp()) && !isOnMe(mob))
			{
				continue; // somebody else hit it
			}
			if (PhantomManager.getInstance().isClaimedByOther(mob, _player) || PhantomTuringGuard.getInstance().isTargetOverstacked(_player.getObjectId(), mob.getObjectId(), _player.isInParty()))
			{
				continue;
			}
			if ((Math.hypot(mob.getX() - base.getX(), mob.getY() - base.getY()) > (PhantomConfig.FARM_RADIUS * 1.5)) || (Math.abs(mob.getZ() - _player.getZ()) > 500))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(mob);
			final double score = d + (Math.max(0, level - ml - 1) * 400.0);
			if ((score < bestDist) && ((d < 250) || GeoEngine.getInstance().canMoveToTarget(_player, mob)) && GeoEngine.getInstance().canSeeTarget(_player, mob))
			{
				bestDist = score;
				best = mob;
			}
		}
		return best;
	}
	
	/**
	 * Nothing to hit in sight: walk over to the next monsters of the level in the area (one trip), or back to the spot; if the area stays empty, wait
	 * a little like a player waiting for the respawn, then move on to another spot.
	 */
	private void roam(long now)
	{
		if (_walker.isActive())
		{
			if (_walker.update() == PhantomWalker.Status.MOVING)
			{
				return;
			}
		}
		if (_noPreySince == 0)
		{
			_noPreySince = now;
		}
		if (_spot == null)
		{
			startReturn(now);
			return;
		}
		final Location anchor = _spot.anchor();
		final int level = _player.getLevel();
		if ((now - _noPreySince) > Rnd.get(25_000, 45_000))
		{
			// Area empty (or we outlevelled it): next spot nearby, or escape to a remote hunting zone via Gatekeeper after 2 empty switches.
			_noPreySince = 0;
			_emptySpotSwitches++;
			PhantomManager.getInstance().leaveSpot(this);
			final PhantomSpots.Spot old = _spot;
			_spot = null;
			if (_emptySpotSwitches >= 2)
			{
				_emptySpotSwitches = 0;
				final PhantomSpots.Spot remote = PhantomSpots.pickRemote(_homeTown, level, PhantomGear.archetype(_player), _player.getX(), _player.getY(), 0);
				if ((remote != null) && PhantomManager.getInstance().joinSpot(this, remote, level < 10 ? PhantomConfig.NEWBIE_SPOT_MAX_PHANTOMS : PhantomConfig.SPOT_MAX_PHANTOMS))
				{
					_spot = remote;
					_spotForGatekeeper = true;
				}
				else
				{
					_spot = null;
					_spotForGatekeeper = false;
				}
				startReturn(now);
				return;
			}
			for (int i = 1; (i < 5) && (_spot == null); i++)
			{
				final PhantomSpots.Spot s = PhantomSpots.pickNear(_homeTown, level, PhantomGear.archetype(_player), _player.getX(), _player.getY(), _player.getZ(), i);
				if ((s != null) && ((old == null) || (Math.hypot(s.anchor().getX() - old.anchor().getX(), s.anchor().getY() - old.anchor().getY()) > 900)) && PhantomManager.getInstance().joinSpot(this, s, level < 10 ? PhantomConfig.NEWBIE_SPOT_MAX_PHANTOMS : PhantomConfig.SPOT_MAX_PHANTOMS))
				{
					_spot = s;
				}
			}
			if (_spot == null)
			{
				_spot = old;
				startReturn(now);
				return;
			}
			if (_player.calculateDistance2D(_spot.anchor()) > ((level < 10) ? Math.min(PhantomConfig.WALK_MAX_DISTANCE, 5500) : PhantomConfig.WALK_MAX_DISTANCE))
			{
				_spotForGatekeeper = true;
				startReturn(now); // far: via town and the gatekeeper
				return;
			}
			startTravel(now);
			return;
		}
		if ((now - _noPreySince) < 2500)
		{
			return; // look around a moment first
		}
		// Next monsters of the level: live ones seen around us first, then the known monster places of the area. Never back to a place we just
		// checked (no walking to and fro between two empty places).
		_visited.values().removeIf(t -> t < now);
		final int minLv = Math.max(1, level - PhantomConfig.FARM_LEVEL_BELOW - 2);
		final int maxLv = level + PhantomConfig.FARM_LEVEL_ABOVE;
		Monster live = null;
		double liveDist = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(_player, Monster.class, 3500))
		{
			if (mob.isDead() || mob.isRaid() || mob.isRaidMinion() || !mob.isTargetable() || (mob.getLevel() < minLv) || (mob.getLevel() > maxLv) || ((mob.getTarget() != null) && (mob.getTarget() != _player)) || PhantomManager.getInstance().isClaimedByOther(mob, _player) || _visited.containsKey(visitKey(mob.getX(), mob.getY())) || (Math.hypot(mob.getX() - anchor.getX(), mob.getY() - anchor.getY()) > (PhantomConfig.FARM_RADIUS * 2.5)) || PhantomWorld.isBad(mob.getX(), mob.getY()) || !PhantomSpots.pointOpen(new Location(mob.getX(), mob.getY(), mob.getZ())))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(mob);
			if (d < liveDist)
			{
				liveDist = d;
				live = mob;
			}
		}
		Location next = live != null ? new Location(live.getX(), live.getY(), live.getZ()) : null;
		if (next == null)
		{
			for (PhantomWorld.Mob m : PhantomWorld.mobsNear(anchor.getX(), anchor.getY(), anchor.getZ(), (int) (PhantomConfig.FARM_RADIUS * 1.6), minLv, maxLv))
			{
				if ((Math.hypot(m.x() - _player.getX(), m.y() - _player.getY()) > 500) && !_visited.containsKey(visitKey(m.x(), m.y())) && !PhantomWorld.isBad(m.x(), m.y()))
				{
					next = new Location(m.x(), m.y(), m.z());
					break;
				}
			}
		}
		// The place we stand on is checked now.
		_visited.put(visitKey(_player.getX(), _player.getY()), now + 180_000);
		if (next != null)
		{
			_visited.put(visitKey(next.getX(), next.getY()), now + 180_000);
			_walker.walkTo(next);
			_walker.update();
			return;
		}
		if (_player.calculateDistance2D(anchor) > 600)
		{
			_walker.walkTo(anchor);
			_walker.update();
		}
	}
	
	private void releaseTarget()
	{
		if (_target != null)
		{
			PhantomTuringGuard.getInstance().releaseSoloTarget(_player.getObjectId(), _target.getObjectId());
			PhantomManager.getInstance().release(_target, _player);
			_target = null;
		}
	}
	
	// ------------------------------------------------------------------ rest
	
	private void thinkRest(long now)
	{
		if (handlePvpThreat(now))
		{
			_restStandAt = 0;
			return;
		}
		final Monster attacker = findMobAttacker();
		final boolean mystic = _player.getPlayerClass().isMage();
		final int restUntil = Math.max(55, Math.min(98, PhantomConfig.REST_UNTIL_PERCENT + PhantomPsychologyEngine.computeRestThresholdOffsetPct(PhantomConfig.PSYCHOLOGY_ENABLED ? PhantomPsychologyEngine.getInstance().get(_player.getObjectId()) : null)));
		if (_restStartedAt == 0)
		{
			_restStartedAt = now;
		}
		final long restElapsedMs = now - _restStartedAt;
		final double mpPct = (_player.getMaxMp() > 0) ? ((_player.getCurrentMp() * 100.0) / _player.getMaxMp()) : 100.0;
		final double hpPct = (_player.getMaxHp() > 0) ? ((_player.getCurrentHp() * 100.0) / _player.getMaxHp()) : 100.0;
		final long softCapMs = (_player.getLevel() < 10) ? 16_000L : 25_000L;
		final long hardCapMs = (_player.getLevel() < 10) ? 22_000L : 35_000L;
		final boolean mpOk = (_player.getLevel() < 10) || !mystic || (mpPct >= restUntil) || ((restElapsedMs >= softCapMs) && (mpPct >= 35.0)) || (restElapsedMs >= hardCapMs);
		final boolean hpOk = (hpPct >= restUntil) || ((restElapsedMs >= softCapMs) && (hpPct >= 50.0)) || (restElapsedMs >= hardCapMs);
		if (attacker != null)
		{
			_restStandAt = 0;
			_restStartedAt = 0;
			if (_player.isSitting())
			{
				_player.standUp();
			}
			_state = State.FARM;
			setTarget(attacker, now);
			return;
		}
		if (mpOk && hpOk)
		{
			if (_restStandAt == 0)
			{
				// Natural human jitter (1-4s) before standing up once recovered.
				_restStandAt = now + PhantomPersona.humanDelayMs(1000, 4000);
				return;
			}
			if (now >= _restStandAt)
			{
				_restStandAt = 0;
				_restStartedAt = 0;
				if (_player.isSitting())
				{
					_player.standUp();
				}
				_state = State.FARM;
			}
		}
		else
		{
			_restStandAt = 0;
			if (!_player.isSitting())
			{
				_player.sitDown();
			}
		}
	}
	
	// ------------------------------------------------------------------ return / death
	
	/** Pre-pull gate, with the waiting safe fallback: low mobs (5+ levels below) when self-buffs and potions are up. */
	private boolean safeFallbackPullAllowed(Monster mob)
	{
		final PhantomBuffEngine buffs = PhantomBuffEngine.getInstance();
		final PhantomBuffEngine.PullBlock block = buffs.checkBeforePull(_player);
		if (block == PhantomBuffEngine.PullBlock.NONE)
		{
			return true;
		}
		return ((block == PhantomBuffEngine.PullBlock.BUFFS) || (block == PhantomBuffEngine.PullBlock.NO_BUFFER)) && buffs.isSafeFallback(_player)
			&& PhantomBuffEngine.safeFallbackMob(mob.getLevel(), _player.getLevel()) && buffs.selfBuffsAndPotionsOk(_player);
	}

	private void startReturn(long now)
	{
		_endgamePending = null;
		if (_endgameDungeon != null)
		{
			final PhantomEndgameKb.Dungeon d = _endgameDungeon;
			if (_player.isDead())
			{
				return;
			}
			if (_leader == null)
			{
				PhantomEndgameTravel.exitParty(_player, d);
			}
			else
			{
				PhantomEndgameTravel.exitMember(_player, d);
			}
		}
		releaseTarget();
		_walker.clear();
		_player.getAI().setIntentionIdle();
		if (_player.isSitting())
		{
			_player.standUp();
		}
		_homeTown = PhantomWorld.nearestTown(_player.getRace(), _player.getLevel(), _player.getX(), _player.getY());
		if (_player.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE))
		{
			enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
			return;
		}
		final Location town = PhantomConfig.TOWNS.get(_homeTown);
		final Item soe = _player.getInventory().getItemByItemId(PhantomGear.SOE);
		_state = State.RETURN;
		if ((town != null) && (_player.calculateDistance2D(town) <= Math.min(PhantomConfig.WALK_MAX_DISTANCE, 6000)))
		{
			// Close enough for a short walk back to town; otherwise use SoE / Return escape instead of a 4-minute hike.
			final Location shop = PhantomWorld.closest(_homeTown, PhantomWorld.Poi.SHOP, town.getX(), town.getY());
			_walker.walkTo(shop != null ? PhantomWorld.standNear(shop) : town);
			_walkingHome = true;
			_stateUntil = now + 90_000;
			return;
		}
		_walkingHome = false;
		if (soe != null)
		{
			if (_player.getInventory().destroyItem(org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.NONE, soe, 1, _player, null) != null)
			{
				recordFarmSupplyConsumed(soe.getId(), 1);
			}
		}
		// Scroll of Escape animation; the teleport itself is done server-side (no client to confirm it).
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2013, 1, 15000, 0));
		_stateUntil = now + 15_000;
	}
	
	private void thinkReturn(long now)
	{
		if (findMobAttacker() != null)
		{
			// Interrupted: fight, then try again.
			_walker.clear();
			_state = State.FARM;
			return;
		}
		if (_walkingHome)
		{
			final PhantomWalker.Status st = _walker.update();
			if ((st == PhantomWalker.Status.MOVING) && (now < _stateUntil))
			{
				return;
			}
			_walkingHome = false;
			if (st != PhantomWalker.Status.ARRIVED)
			{
				final Location town = PhantomConfig.TOWNS.get(_homeTown);
				if (town != null)
				{
					teleport(PhantomManager.randomPointNear(town, PhantomConfig.TOWN_RADIUS / 2));
				}
			}
			enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
			return;
		}
		if (now < _stateUntil)
		{
			return;
		}
		final Location town = PhantomConfig.TOWNS.get(_homeTown);
		if (town != null)
		{
			teleport(PhantomManager.randomPointNear(town, PhantomConfig.TOWN_RADIUS / 2));
		}
		enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
	}
	
	private void thinkDead(long now)
	{
		if (_state != State.DEAD)
		{
			PhantomTask task = _task;
			_task = null;
			if ((task != null) && task.survivesDeath())
			{
				// A class quest survives death: keep the task so the quest continues after revival.
				_task = task;
				task = null;
			}
			if (task != null)
			{
				task.onDeath(this);
			}
			_state = State.DEAD;
			_deadSince = now;
			_deaths++;
			PhantomFinisherLearning.cancel(_player.getObjectId());
			final boolean hadTrainSession = PhantomTrainFarmer.getInstance().getSession(_player.getObjectId()) != null;
			final boolean wasInLimitPrep = PhantomTrainFarmer.getInstance().onPhantomDeath(_player);
			if (PhantomConfig.PSYCHOLOGY_ENABLED && !hadTrainSession)
			{
				PhantomPsychologyEngine.getInstance().recordDeath(_player.getObjectId(), _player.getName(), false, now);
			}
			if (PhantomConfig.LEARNING_ENABLED)
			{
				final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
				final double hpRatio = (_player.getMaxHp() > 0) ? ((_player.getCurrentHp() * 100.0) / _player.getMaxHp()) : 0.0;
				le.recordDeathMistake(_player, _pvpAttacker, false, hpRatio, wasInLimitPrep);
				if (_spot != null)
				{
					if ((_spotSessionKey != null) && _spotSessionKey.equals(_spot.key()))
					{
						flushSpotSession(now, true);
					}
					else
					{
						final String arch = PhantomLearningEngine.resolveArchetype(_player);
						final int bracket = PhantomLearningEngine.levelBracket(_player.getLevel());
						le.recordSpotOutcome(arch, bracket, _spot.key(), 0.0, 0.0, true);
						le.recordSpotOutcome("ANY", bracket, _spot.key(), 0.0, 0.0, true);
					}
				}
			}
			if ((_pvpAttacker != null) && (now < _pvpAttackerUntil))
			{
				if (PhantomConfig.RELATIONSHIP_ENABLED && !PhantomManager.isPhantom(_pvpAttacker))
				{
					PhantomRelationshipMemory.getInstance().recordPk(_player.getObjectId(), _pvpAttacker.getObjectId());
				}
				if (PhantomConfig.SPOT_INTELLIGENCE_ENABLED && (_spot != null))
				{
					PhantomSpotIntelligence.getInstance().recordPkDanger(_spot.key(), _player.getObjectId(), 1.2, now);
				}
			}
			if (PhantomConfig.EPISODE_LEARNING_ENABLED)
			{
				final String sKey = _spot != null ? _spot.key() : _homeTown;
				final String sZone = _spot != null ? _spot.nameRu() : _homeTown;
				final PhantomEpisodeJournal.EpisodeContext deathCtx = buildEpisodeContext(sKey, sZone, formatMobIds(_spotMobIds), _spotRouteKey, PhantomTacticEvolution.getInstance().getActiveRotationProfile(_player.getObjectId()));
				final PhantomEpisodeJournal.EpisodeOutcome deathOut = new PhantomEpisodeJournal.EpisodeOutcome(0.0, 0.0, 1, _spotPotionsSpent, _spotShotsSpent, _spotSessionStartMs > 0L ? Math.max(0L, now - _spotSessionStartMs) : 0L, false, resolveDeathCause());
				PhantomEpisodeJournal.getInstance().record(_player.getObjectId(), PhantomEpisodeJournal.EpisodeType.DEATH, deathCtx, deathOut, now);
			}
			_walker.clear();
			_teleportTo = null;
			final Player leader = _leader;
			if ((leader != null) && PhantomManager.isPhantom(leader))
			{
				// A phantom group member that died goes home on its own.
				_leader = null;
				PhantomParty.leave(_player, false);
			}
			releaseTarget();
			PhantomManager.getInstance().leaveSpot(this);
			if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED)
			{
				final boolean pkDeath = (_pvpAttacker != null) && (now < _pvpAttackerUntil) && (_pvpAttacker.getKarma() > 0);
				org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(_player, pkDeath && !PhantomManager.isPhantom(_pvpAttacker) ? _pvpAttacker : null, pkDeath ? org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.PK : org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.DEATH);
			}
			else
			{
				ambient("death", "amb_death", PhantomConfig.CHAT_EVENT_PERCENT);
			}
			return;
		}
		if ((now - _deadSince) < (PhantomConfig.REVIVE_DELAY_SEC * 1000L))
		{
			return;
		}
		// "To village": the nearest town.
		_player.doRevive();
		_homeTown = PhantomWorld.nearestTown(_player.getRace(), _player.getLevel(), _player.getX(), _player.getY());
		final Location town = PhantomConfig.TOWNS.get(_homeTown);
		if (town != null)
		{
			teleport(PhantomManager.randomPointNear(town, PhantomConfig.TOWN_RADIUS / 2));
		}
		enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
		if ((_task != null) && _task.survivesDeath())
		{
			_state = State.TASK; // resume the class quest after revival
		}
		else if (_leader != null)
		{
			_state = State.FOLLOW; // back to the live party leader
		}
	}
	
	// ------------------------------------------------------------------ endgame activities (used by PhantomTask)
	
	private void thinkTask(long now)
	{
		// Buffs before quest hunting: self-buffs, party buffs, buff potions; at the Newbie Guide, ask for support magic.
		if (PhantomConfig.BUFF_SYSTEM_ENABLED && !_player.isInCombat() && !_player.isCastingNow())
		{
			final PhantomBuffEngine buffs = PhantomBuffEngine.getInstance();
			if (buffs.needsNewbieBuff(_player))
			{
				final Npc guide = buffs.findNearbyGuide(_player, 200);
				if (guide != null)
				{
					buffs.requestNewbieSupport(_player, guide);
				}
			}
			buffs.maintainSelfBuffs(_player);
			buffs.tickPartyBuffs(_player, now);
			buffs.useBuffPotionIfUseful(_player, now);
		}
		final PhantomTask task = _task;
		boolean go = false;
		try
		{
			go = (task != null) && task.think(this, now);
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: task " + (task == null ? "?" : task.name()) + " error for " + _player.getName() + ": " + e);
		}
		if (!go)
		{
			endTask(now);
		}
	}
	
	/** Stop the current activity and head home (walk when close, escape scroll when far). */
	void endTask(long now)
	{
		final PhantomTask task = _task;
		_task = null;
		if (task != null)
		{
			try
			{
				task.end(this);
			}
			catch (Exception e)
			{
				LOGGER.warning("Phantoms: task end error for " + _player.getName() + ": " + e);
			}
		}
		if (_state == State.TASK)
		{
			if (_player.isDead())
			{
				thinkDead(now);
			}
			else
			{
				startReturn(now);
			}
		}
	}
	
	public PhantomWalker walker()
	{
		return _walker;
	}
	
	/** Fight one creature (monster, door, guard or enemy player): skills for mystics, auto attack. */
	public void fight(org.l2jmobius.gameserver.entity.actor.Creature target)
	{
		attack(target, _player.getPlayerClass().isMage());
	}
	
	/** @return the nearest monster hitting the phantom, or null */
	Monster attackerMob()
	{
		return findMobAttacker();
	}
	
	/** Potion when hurt. */
	void survive()
	{
		if ((((_player.getCurrentHp() * 100) / _player.getMaxHp()) < PhantomConfig.POTION_HP_PERCENT) && PhantomGear.usePotion(_player))
		{
			_potions++;
		}
	}
	
	/** Walk (planned route) to a place; a straight move when no route is found. */
	public void goTo(Location loc)
	{
		final Location dest = _walker.getDestination();
		if ((dest == null) || (Math.hypot(dest.getX() - loc.getX(), dest.getY() - loc.getY()) > 250))
		{
			_walker.walkTo(loc);
		}
		if (_walker.update() == PhantomWalker.Status.FAILED)
		{
			_walker.clear();
			moveTo(loc);
		}
	}
	
	/** Gatekeeper / scroll style teleport to a place (animation, then the move). */
	void travelTo(Location loc)
	{
		_walker.clear();
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2036, 1, 0, 0));
		teleport(loc);
	}
	
	void countKill()
	{
		_kills++;
	}
	
	void countPickup()
	{
		_pickups++;
	}
	
	// ------------------------------------------------------------------ social & PvP reactions to real players
	
	/**
	 * Called when a non-phantom live player casts a helpful skill (buff, heal, resurrection) on this phantom.
	 * Responds after a human reaction delay (1.2-4.5s) with a bow/victory social action and/or short thank-you, with cooldown.
	 * @param caster the real player
	 * @param skill the helpful skill
	 * @return true if a reaction was scheduled
	 */
	public boolean onHelpfulSkillFromPlayer(Player caster, Skill skill)
	{
		if (!PhantomConfig.SOCIAL_REACTION_ENABLED || !_running || (caster == null) || (caster == _player) || PhantomManager.isPhantom(caster))
		{
			return false;
		}
		if (PhantomConfig.RELATIONSHIP_ENABLED)
		{
			final String sName = (skill != null) && (skill.getName() != null) ? skill.getName().toLowerCase() : "";
			if (sName.contains("resurrect"))
			{
				PhantomRelationshipMemory.getInstance().recordRes(_player.getObjectId(), caster.getObjectId());
			}
			else if (sName.contains("heal") || sName.contains("restore") || sName.contains("balance life"))
			{
				PhantomRelationshipMemory.getInstance().recordHeal(_player.getObjectId(), caster.getObjectId());
			}
			else
			{
				PhantomRelationshipMemory.getInstance().recordBuff(_player.getObjectId(), caster.getObjectId());
			}
		}
		final long now = System.currentTimeMillis();
		if (now < _nextSocialReactionAt)
		{
			return false;
		}
		_nextSocialReactionAt = now + (PhantomConfig.SOCIAL_REACTION_COOLDOWN_SEC * 1000L);
		final long delay = PhantomPersona.humanDelayMs(1200, 4500);
		ThreadPool.schedule(() ->
		{
			if (!_running || !_player.isOnline() || _player.isDead() || !caster.isOnline())
			{
				return;
			}
			faceCreature(caster);
			if (Rnd.get(100) < 60)
			{
				// SocialAction 7 = Bow, 3 = Victory.
				_player.broadcastPacket(new SocialAction(_player.getObjectId(), Rnd.nextBoolean() ? 7 : 3));
			}
			if (PhantomConfig.CHAT_ENABLED && (Rnd.get(100) < 85))
			{
				final String line = PhantomChat.line("social_thanks", PhantomChat.persona(_player), Map.of("name", caster.getName()));
				PhantomChat.say(_player, line != null ? line : "спс!");
			}
		}, delay);
		return true;
	}
	
	/**
	 * Called when a non-phantom live player damages a monster currently claimed by this phantom (KS detection).
	 * @param attacker the real player
	 * @param mob the claimed monster
	 * @return true if a reaction was triggered
	 */
	public boolean onPlayerHitMyTarget(Player attacker, Monster mob)
	{
		if (!PhantomConfig.SOCIAL_REACTION_ENABLED || !_running || (attacker == null) || (mob == null) || (_target != mob) || PhantomManager.isPhantom(attacker))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		if (now < _nextSocialReactionAt)
		{
			return false;
		}
		_nextSocialReactionAt = now + (PhantomConfig.SOCIAL_REACTION_COOLDOWN_SEC * 1000L);
		if (PhantomConfig.RELATIONSHIP_ENABLED)
		{
			PhantomRelationshipMemory.getInstance().recordKs(_player.getObjectId(), attacker.getObjectId());
		}
		if (PhantomConfig.PSYCHOLOGY_ENABLED)
		{
			PhantomPsychologyEngine.getInstance().recordKs(_player.getObjectId(), _player.getName(), now);
		}
		final PhantomPsychologyEngine.PsychologyState ksPsych = PhantomConfig.PSYCHOLOGY_ENABLED ? PhantomPsychologyEngine.getInstance().get(_player.getObjectId()) : null;
		final boolean yieldSpot = (_persona.archetype() == PhantomPersona.Archetype.CASUAL_EXPLORER) || (_persona.archetype() == PhantomPersona.Archetype.TRADER_CRAFTER) || (ksPsych != null ? PhantomPsychologyEngine.shouldYieldOnKs(ksPsych) : (Rnd.get(100) < 35));
		if (yieldSpot)
		{
			_ignore.put(mob.getObjectId(), now + 60_000L);
			releaseTarget();
		}
		if (PhantomConfig.CHAT_ENABLED)
		{
			final String section = yieldSpot ? "social_ks_polite" : "social_ks";
			final long delay = PhantomPersona.humanDelayMs(1200, 3500);
			ThreadPool.schedule(() ->
			{
				if (!_running || !_player.isOnline() || _player.isDead())
				{
					return;
				}
				final String line = PhantomChat.line(section, PhantomChat.persona(_player), Map.of("name", attacker.getName()));
				if (line != null)
				{
					PhantomChat.say(_player, line);
				}
			}, delay);
		}
		return true;
	}
	
	/**
	 * Called when a non-phantom live player attacks this phantom (PvP / flag / PK).
	 * @param attacker the attacking player
	 */
	public void onPlayerAttackedMe(Player attacker)
	{
		if (!_running || (attacker == null) || (attacker == _player) || PhantomManager.isPhantom(attacker))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (_pvpAttacker == null)
		{
			_pvpStartMs = now;
		}
		_pvpAttacker = attacker;
		_pvpAttackerUntil = now + 15_000L;
		if ((attacker.getKarma() > 0) && PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED)
		{
			org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance().onEvent(_player, attacker, org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.PK);
		}
		if (PhantomConfig.RELATIONSHIP_ENABLED)
		{
			PhantomRelationshipMemory.getInstance().recordPvpAttack(_player.getObjectId(), attacker.getObjectId());
			if ((_player.getClanId() > 0) && (attacker.getClanId() > 0) && (_player.getClanId() != attacker.getClanId()))
			{
				PhantomPoliticsEngine.getInstance().recordEvent(_player.getClanId(), attacker.getClanId(), PhantomPoliticsEngine.RivalryReason.PVP_KILL);
			}
		}
		if (PhantomConfig.SOCIAL_REACTION_ENABLED && PhantomConfig.CHAT_ENABLED && (now >= _nextSocialReactionAt) && (Rnd.get(100) < 55))
		{
			_nextSocialReactionAt = now + (PhantomConfig.SOCIAL_REACTION_COOLDOWN_SEC * 1000L);
			final long delay = PhantomPersona.humanDelayMs(900, 2600);
			ThreadPool.schedule(() ->
			{
				if (!_running || !_player.isOnline() || _player.isDead())
				{
					return;
				}
				final String line = PhantomChat.line("social_pvp", PhantomChat.persona(_player), Map.of("name", attacker.getName()));
				if (line != null)
				{
					PhantomChat.say(_player, line);
				}
			}, delay);
		}
	}
	
	/**
	 * Resolves the PvP response action for a given persona style and HP ratio.
	 * @param style persona PvP style
	 * @param hpRatio current HP / max HP in [0, 1]
	 * @return effective PvP style to execute
	 */
	public static PhantomPersona.PvpStyle decidePvpAction(PhantomPersona.PvpStyle style, double hpRatio)
	{
		if (hpRatio < 0.30)
		{
			return PhantomPersona.PvpStyle.RETREAT_SOE;
		}
		return style == null ? PhantomPersona.PvpStyle.KITE_AND_FIGHT : style;
	}
	
	private boolean handlePvpThreat(long now)
	{
		final Player attacker = _pvpAttacker;
		if ((attacker == null) || (now > _pvpAttackerUntil) || attacker.isDead() || !attacker.isOnline() || _player.isInsideZone(ZoneId.PEACE) || (_player.calculateDistance2D(attacker) > 1200))
		{
			if ((attacker != null) && ((now > _pvpAttackerUntil) || attacker.isDead()))
			{
				if (PhantomConfig.EPISODE_LEARNING_ENABLED && (_pvpStartMs > 0L))
				{
					final PhantomEpisodeJournal.EpisodeContext pvpCtx = buildEpisodeContext(_spot != null ? _spot.key() : _homeTown, _spot != null ? _spot.nameRu() : _homeTown, "PVP:" + attacker.getName(), _spotRouteKey, PhantomTacticEvolution.getInstance().getActiveRotationProfile(_player.getObjectId()));
					final PhantomEpisodeJournal.EpisodeOutcome pvpOut = new PhantomEpisodeJournal.EpisodeOutcome(0.0, 0.0, 0, 0, 0, Math.max(1000L, now - _pvpStartMs), attacker.isDead() || !_player.isDead(), "");
					PhantomEpisodeJournal.getInstance().record(_player.getObjectId(), PhantomEpisodeJournal.EpisodeType.PVP_FIGHT, pvpCtx, pvpOut, now);
					_pvpStartMs = 0L;
				}
				_pvpAttacker = null;
			}
			return false;
		}
		final double hpRatio = _player.getCurrentHp() / Math.max(1.0, _player.getMaxHp());
		if (((hpRatio * 100) < PhantomConfig.POTION_HP_PERCENT) && PhantomGear.usePotion(_player))
		{
			_potions++;
		}
		Player focusTarget = attacker;
		if (PhantomConfig.TACTICAL_PVP_FOCUS_ENABLED)
		{
			final java.util.List<Player> hostiles = new java.util.ArrayList<>();
			hostiles.add(attacker);
			for (Player nearby : World.getVisibleObjectsInRange(_player, Player.class, 900))
			{
				if ((nearby != null) && !nearby.isDead() && (nearby != _player) && (nearby != attacker) && (nearby.getPvpFlag() > 0 || nearby.getKarma() > 0) && ((_player.getClanId() == 0) || (_player.getClanId() != nearby.getClanId())))
				{
					hostiles.add(nearby);
				}
			}
			if (hostiles.size() > 1)
			{
				final Player picked = PhantomTacticalBrain.getInstance().selectBestTarget(_player, hostiles);
				if (picked != null)
				{
					focusTarget = picked;
				}
			}
			final PhantomThreatAssessor.Assessment threat = PhantomThreatAssessor.getInstance().assess(_player, focusTarget, _persona);
			if (threat.verdict() == PhantomThreatAssessor.Verdict.DISENGAGE_RETREAT)
			{
				if (PhantomConfig.EPISODE_LEARNING_ENABLED)
				{
					final PhantomEpisodeJournal.EpisodeContext retCtx = buildEpisodeContext(_spot != null ? _spot.key() : _homeTown, _spot != null ? _spot.nameRu() : _homeTown, "PVP:" + focusTarget.getName(), _spotRouteKey, PhantomTacticEvolution.getInstance().getActiveRotationProfile(_player.getObjectId()));
					final PhantomEpisodeJournal.EpisodeOutcome retOut = new PhantomEpisodeJournal.EpisodeOutcome(0.0, 0.0, 0, 0, 0, _pvpStartMs > 0L ? Math.max(1000L, now - _pvpStartMs) : 1000L, true, "");
					PhantomEpisodeJournal.getInstance().record(_player.getObjectId(), PhantomEpisodeJournal.EpisodeType.RETREAT, retCtx, retOut, now);
					_pvpStartMs = 0L;
				}
				_pvpAttacker = null;
				final Location flee = computeKiteLocation(_player, focusTarget, 450);
				if (flee != null)
				{
					moveTo(flee);
				}
				startReturn(now);
				return true;
			}
			if (threat.verdict() == PhantomThreatAssessor.Verdict.KITE_ENGAGE)
			{
				final Location kite = computeKiteLocation(_player, focusTarget, 260);
				if ((kite != null) && (_player.calculateDistance2D(focusTarget) < 220))
				{
					moveTo(kite);
				}
			}
			attack(focusTarget, _player.getPlayerClass().isMage());
			return true;
		}
		final PhantomPersona.PvpStyle action = decidePvpAction(_persona.pvpStyle(), hpRatio);
		if (action == PhantomPersona.PvpStyle.RETREAT_SOE)
		{
			_pvpAttacker = null;
			final Location flee = computeKiteLocation(_player, attacker, 450);
			if (flee != null)
			{
				moveTo(flee);
			}
			startReturn(now);
			return true;
		}
		attack(attacker, _player.getPlayerClass().isMage());
		return true;
	}
	
	// ------------------------------------------------------------------ helpers
	
	void ambient(String section, String ruSection, int percent)
	{
		if (!PhantomConfig.CHAT_ENABLED || (Rnd.get(100) >= percent))
		{
			return;
		}
		final String s = (Rnd.nextBoolean() && org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat.has(ruSection)) ? ruSection : section;
		PhantomChatRouter.getInstance().ambient(new ChatEvent(ChatEvent.Kind.AMBIENT, _player, null, s));
	}
	
	private void moveTo(Location loc)
	{
		if (!PhantomManager.getInstance().allowMove(_player, loc))
		{
			return;
		}
		_player.getAI().setIntentionMoveTo(loc);
	}
	
	private void teleport(Location loc)
	{
		_player.getAI().setIntentionIdle();
		_player.teleToLocation(loc, false);
		// No client will confirm the teleport: finish it server-side.
		if (_player.isTeleporting())
		{
			_player.onTeleported();
		}
	}

	// ------------------------------------------------------------------ stuck watchdog
	private int _watchX;
	private int _watchY;
	private long _watchSince;
	private long _watchWarnedAt;
	public static final java.util.concurrent.atomic.AtomicLong STUCK_WARNINGS = new java.util.concurrent.atomic.AtomicLong();
	
	/**
	 * A phantom that is not resting/AFK must not stand still for long. Pure rule for tests.
	 */
	public static boolean stuckCandidate(State state, boolean moving, boolean sitting, boolean dead, boolean inCombat, boolean casting)
	{
		if (moving || sitting || dead || inCombat || casting)
		{
			return false;
		}
		return (state == State.FARM) || (state == State.TRAVEL) || (state == State.RETURN) || (state == State.TASK) || (state == State.FOLLOW);
	}
	
	private void watchStuck(long now)
	{
		final int x = _player.getX();
		final int y = _player.getY();
		final boolean candidate = stuckCandidate(_state, _player.isMoving(), _player.isSitting(), _player.isDead(), _player.isInCombat(), _player.isCastingNow())
			&& (Math.abs(x - _watchX) < 30) && (Math.abs(y - _watchY) < 30);
		if (!candidate)
		{
			_watchX = x;
			_watchY = y;
			_watchSince = now;
			return;
		}
		if (_watchSince == 0)
		{
			_watchSince = now;
			return;
		}
		final long still = now - _watchSince;
		if ((still >= 120_000L) && ((now - _watchWarnedAt) >= 120_000L))
		{
			_watchWarnedAt = now;
			STUCK_WARNINGS.incrementAndGet();
			final PhantomBuffEngine buffs = PhantomBuffEngine.getInstance();
			LOGGER.warning("Phantoms: " + _player.getName() + " stuck " + (still / 1000) + "s state=" + _state + " lv" + _player.getLevel()
				+ " gate=" + buffs.checkBeforePull(_player) + " src=" + buffs.sourceOf(_player) + " teleporting=" + _player.isTeleporting()
				+ " walker=" + _walker.isActive() + " target=" + (_target == null ? -1 : _target.getId()) + " leader=" + (_leader != null)
				+ " task=" + (_task != null) + " party=" + _player.isInParty() + " pos=" + x + "," + y + "," + _player.getZ());
		}
		// Recovery: standing still for over 60s outside rest/AFK: drop the target and head back to town, where the normal flow restarts.
		// A follower standing still while its leader stands still: get its own Newbie Guide buffs if it needs them.
		if ((still >= 60_000L) && (_state == State.FOLLOW) && (_leader != null) && !_leader.isMoving() && !_leader.isInCombat()
			&& PhantomBuffEngine.getInstance().needsNewbieBuff(_player) && !_player.isInCombat())
		{
			final org.l2jmobius.gameserver.entity.actor.Npc guide = PhantomBuffEngine.getInstance().findNearbyGuide(_player, 4000);
			if (guide != null)
			{
				if (_player.calculateDistance2D(guide) > 200)
				{
					if (!_walker.isActive())
					{
						_walker.walkTo(PhantomWorld.standNear(guide.getLocation()));
					}
					_walker.update();
				}
				else
				{
					PhantomBuffEngine.getInstance().requestNewbieSupport(_player, guide);
				}
			}
		}
		if ((still >= 60_000L) && (_state == State.FARM))
		{
			releaseTarget();
			_walker.clear();
			startReturn(now);
			_watchSince = now;
		}
	}
	

}
