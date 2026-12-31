/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomStage;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.PhantomWorld;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.VillageMaster;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;

/**
 * Phase 5: Organic class-transfer progression engine respecting server stages (e.g. {@code StartStage = D}).
 * <p>
 * Instead of silently mutating a phantom's class on a hunting field, schedules a town ceremony:
 * <ol>
 * <li>{@link CeremonyPhase#WALKING_TO_MASTER}: phantom walks to a nearby {@link VillageMaster} or town hub master waypoint.</li>
 * <li>{@link CeremonyPhase#PAUSING_AT_MASTER}: phantom faces the master and pauses naturally for 6-15 seconds.</li>
 * <li>{@link CeremonyPhase#COMPLETED}: executes class upgrade, plays authentic visual feedback ({@link MagicSkillUse} + {@link SocialAction}), updates skills/gear, and refreshes {@link PhantomClassRegistry} combat profile.</li>
 * </ol>
 */
public final class PhantomProgressionEngine
{
	public static final int FIRST_TRANSFER_LEVEL = 20;
	public static final int SECOND_TRANSFER_LEVEL = 40;
	public static final int THIRD_TRANSFER_LEVEL = 76;
	public static final long PAUSE_MIN_MS = 6_000L;
	public static final long PAUSE_MAX_MS = 15_000L;
	public static final long WALK_TIMEOUT_MS = 45_000L;
	public static final int MASTER_REACH_DIST = 140;
	private static final int CLASS_UP_SKILL_VISUAL = 5103;
	
	public enum CeremonyPhase
	{
		WALKING_TO_MASTER,
		PAUSING_AT_MASTER,
		COMPLETED
	}
	
	public static final class CeremonyState
	{
		private final int _phantomId;
		private final PlayerClass _fromClass;
		private final PlayerClass _targetClass;
		private final String _town;
		private final Location _masterLoc;
		private final int _masterNpcId;
		private final long _startedMs;
		private final long _pauseDurationMs;
		private volatile CeremonyPhase _phase;
		private volatile long _phaseEnteredMs;
		
		CeremonyState(int phantomId, PlayerClass fromClass, PlayerClass targetClass, String town, Location masterLoc, int masterNpcId, long nowMs, long pauseDurationMs)
		{
			_phantomId = phantomId;
			_fromClass = fromClass;
			_targetClass = targetClass;
			_town = town;
			_masterLoc = masterLoc;
			_masterNpcId = masterNpcId;
			_startedMs = nowMs;
			_pauseDurationMs = Math.max(PAUSE_MIN_MS, Math.min(PAUSE_MAX_MS, pauseDurationMs));
			_phase = CeremonyPhase.WALKING_TO_MASTER;
			_phaseEnteredMs = nowMs;
		}
		
		public int getPhantomId()
		{
			return _phantomId;
		}
		
		public PlayerClass getFromClass()
		{
			return _fromClass;
		}
		
		public PlayerClass getTargetClass()
		{
			return _targetClass;
		}
		
		public String getTown()
		{
			return _town;
		}
		
		public Location getMasterLoc()
		{
			return _masterLoc;
		}
		
		public int getMasterNpcId()
		{
			return _masterNpcId;
		}
		
		public long getStartedMs()
		{
			return _startedMs;
		}
		
		public long getPauseDurationMs()
		{
			return _pauseDurationMs;
		}
		
		public CeremonyPhase getPhase()
		{
			return _phase;
		}
		
		public long getPhaseEnteredMs()
		{
			return _phaseEnteredMs;
		}
		
		void transition(CeremonyPhase next, long nowMs)
		{
			_phase = next;
			_phaseEnteredMs = nowMs;
		}
	}
	
	private final Map<Integer, CeremonyState> _ceremonies = new ConcurrentHashMap<>();
	private final AtomicLong _classTransfers = new AtomicLong();
	private final AtomicLong _ceremoniesScheduled = new AtomicLong();
	
	private PhantomProgressionEngine()
	{
	}
	
	/**
	 * Resolves the strictest active level cap across {@link ServerStage} and {@link PhantomStage}.
	 * @return active level cap, or {@code 0} if uncapped.
	 */
	public static int resolveEffectiveLevelCap()
	{
		int cap = 0;
		if (ServerStage.enabled())
		{
			final int serverCap = ServerStage.levelCap();
			if (serverCap > 0)
			{
				cap = serverCap;
			}
		}
		if (PhantomStage.enabled())
		{
			final int phantomCap = PhantomStage.levelCap();
			if ((phantomCap > 0) && ((cap == 0) || (phantomCap < cap)))
			{
				cap = phantomCap;
			}
		}
		return cap;
	}
	
	/**
	 * Checks whether a character at {@code level} with {@code currentClass} is eligible for its next
	 * class transfer under {@code stageLevelCap} (0 = uncapped).
	 * <p>
	 * Example: on {@code StartStage = D} (level cap 39), lv20 first transfer is permitted while lv40
	 * second transfer and lv76 third transfer are blocked until the server stage opens them.
	 */
	public static boolean isTransferEligible(PlayerClass currentClass, int level, int stageLevelCap)
	{
		if (currentClass == null)
		{
			return false;
		}
		final int tier = currentClass.level();
		final int requiredLevel;
		if (tier == 0)
		{
			requiredLevel = Math.max(FIRST_TRANSFER_LEVEL, PhantomConfig.CLASS_CHANGE_SECOND_LEVEL);
		}
		else if (tier == 1)
		{
			requiredLevel = Math.max(SECOND_TRANSFER_LEVEL, PhantomConfig.CLASS_CHANGE_THIRD_LEVEL);
		}
		else if (tier == 2)
		{
			requiredLevel = THIRD_TRANSFER_LEVEL;
		}
		else
		{
			return false;
		}
		if (level < requiredLevel)
		{
			return false;
		}
		if ((stageLevelCap > 0) && (requiredLevel > stageLevelCap))
		{
			return false;
		}
		return !currentClass.getNextClasses().isEmpty();
	}
	
	/**
	 * Picks a deterministic or random valid next class from {@link PlayerClass#getNextClasses()}.
	 */
	public static PlayerClass pickNextClass(PlayerClass currentClass)
	{
		if (currentClass == null)
		{
			return null;
		}
		final List<PlayerClass> next = new ArrayList<>(currentClass.getNextClasses());
		if (next.isEmpty())
		{
			return null;
		}
		return next.get(Rnd.get(next.size()));
	}
	
	/**
	 * Schedules a town class-transfer ceremony for a phantom in town, or advances an active ceremony.
	 * @return {@code true} if a ceremony is active or just completed (caller should skip silent class change)
	 */
	public boolean scheduleOrAdvance(Player phantom, String homeTown)
	{
		if (PhantomConfig.REAL_CLASS_QUESTS_ENABLED || !PhantomConfig.PROGRESSION_CEREMONY_ENABLED || (phantom == null) || phantom.isDead())
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final int id = phantom.getObjectId();
		CeremonyState state = _ceremonies.get(id);
		if (state == null)
		{
			final int stageCap = resolveEffectiveLevelCap();
			if (!isTransferEligible(phantom.getPlayerClass(), phantom.getLevel(), stageCap))
			{
				return false;
			}
			final PlayerClass targetClass = pickNextClass(phantom.getPlayerClass());
			if (targetClass == null)
			{
				return false;
			}
			final Npc masterNpc = findNearbyVillageMaster(phantom);
			final Location masterLoc;
			final int masterNpcId;
			if (masterNpc != null)
			{
				masterLoc = PhantomWorld.standNear(masterNpc.getLocation());
				masterNpcId = masterNpc.getObjectId();
			}
			else
			{
				final String town = (homeTown != null) ? homeTown : PhantomWorld.nearestTown(phantom.getRace(), phantom.getLevel(), phantom.getX(), phantom.getY());
				final Location guide = PhantomWorld.closest(town, PhantomWorld.Poi.GUIDE, phantom.getX(), phantom.getY());
				masterLoc = (guide != null) ? PhantomWorld.standNear(guide) : new Location(phantom.getX(), phantom.getY(), phantom.getZ());
				masterNpcId = 0;
			}
			final long pauseMs = PAUSE_MIN_MS + Rnd.get((int) (PAUSE_MAX_MS - PAUSE_MIN_MS + 1L));
			state = new CeremonyState(id, phantom.getPlayerClass(), targetClass, homeTown, masterLoc, masterNpcId, now, pauseMs);
			_ceremonies.put(id, state);
			_ceremoniesScheduled.incrementAndGet();
			walkToMaster(phantom, state);
			return true;
		}
		return advanceLiveCeremony(phantom, state, now);
	}
	
	/** Periodic supervisor tick advancing all active ceremonies. */
	public void tick()
	{
		if (!PhantomConfig.PROGRESSION_CEREMONY_ENABLED || _ceremonies.isEmpty())
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final PhantomManager manager = PhantomManager.getInstance();
		for (CeremonyState state : new ArrayList<>(_ceremonies.values()))
		{
			final Player phantom = World.getPlayer(state.getPhantomId());
			if ((phantom == null) || !phantom.isOnline() || phantom.isDead() || (manager.getBrain(phantom) == null))
			{
				_ceremonies.remove(state.getPhantomId());
				continue;
			}
			advanceLiveCeremony(phantom, state, now);
		}
	}
	
	private boolean advanceLiveCeremony(Player phantom, CeremonyState state, long now)
	{
		if (state.getPhase() == CeremonyPhase.WALKING_TO_MASTER)
		{
			final double dist = phantom.calculateDistance2D(state.getMasterLoc());
			if ((dist <= MASTER_REACH_DIST) || ((now - state.getPhaseEnteredMs()) >= WALK_TIMEOUT_MS))
			{
				state.transition(CeremonyPhase.PAUSING_AT_MASTER, now);
				phantom.getAI().setIntentionIdle();
				if (state.getMasterNpcId() > 0)
				{
					final Npc npc = findNearbyVillageMaster(phantom);
					if (npc != null)
					{
						phantom.setTarget(npc);
						phantom.setHeading(org.l2jmobius.gameserver.util.LocationUtil.calculateHeadingFrom(phantom, npc));
					}
				}
			}
			else if (!phantom.isMoving())
			{
				walkToMaster(phantom, state);
			}
			return true;
		}
		if (state.getPhase() == CeremonyPhase.PAUSING_AT_MASTER)
		{
			if ((now - state.getPhaseEnteredMs()) >= state.getPauseDurationMs())
			{
				completeLiveTransfer(phantom, state, now);
			}
			return true;
		}
		_ceremonies.remove(state.getPhantomId());
		return false;
	}
	
	private void walkToMaster(Player phantom, CeremonyState state)
	{
		try
		{
			phantom.getAI().setIntentionMoveTo(state.getMasterLoc());
		}
		catch (Exception ignored)
		{
			// Fallback handled by timeout.
		}
	}
	
	private void completeLiveTransfer(Player phantom, CeremonyState state, long now)
	{
		_ceremonies.remove(state.getPhantomId());
		state.transition(CeremonyPhase.COMPLETED, now);
		
		// Re-verify stage cap & class tier before mutating.
		if (!isTransferEligible(phantom.getPlayerClass(), phantom.getLevel(), resolveEffectiveLevelCap()))
		{
			return;
		}
		final PlayerClass chosen = state.getTargetClass();
		phantom.setPlayerClass(chosen.getId());
		phantom.setBaseClass(phantom.getActiveClass());
		phantom.giveAvailableSkills(false, true, true);
		PhantomGear.equipForLevel(phantom, true);
		phantom.broadcastUserInfo();
		// Refresh combat strategy profile lookup for the new class.
		PhantomClassRegistry.strategyFor(chosen);
		
		// Authentic visual/social feedback: firework + victory emote.
		phantom.broadcastPacket(new MagicSkillUse(phantom, phantom, CLASS_UP_SKILL_VISUAL, 1, 1000, 0));
		phantom.broadcastPacket(new SocialAction(phantom.getObjectId(), 3));
		_classTransfers.incrementAndGet();
		
		// Occasional natural celebration remark gated by TuringGuard.
		if ((Rnd.get(100) < 45) && PhantomChat.has("class_transfer_gz"))
		{
			final String line = PhantomChat.line("class_transfer_gz", PhantomChat.persona(phantom), Map.of("class", chosen.name()));
			if ((line != null) && !line.isEmpty() && PhantomTuringGuard.getInstance().allowChatLine(line, now))
			{
				PhantomChat.say(phantom, line);
			}
		}
	}
	
	private static Npc findNearbyVillageMaster(Player phantom)
	{
		final Npc[] best = new Npc[1];
		final double[] bestDist =
		{
			Double.MAX_VALUE
		};
		World.forEachVisibleObjectInRange(phantom, Npc.class, 2500, npc ->
		{
			if (npc instanceof VillageMaster)
			{
				final double d = phantom.calculateDistance2D(npc);
				if (d < bestDist[0])
				{
					bestDist[0] = d;
					best[0] = npc;
				}
			}
		});
		return best[0];
	}
	
	// --- Pure-logic test helpers ---
	
	public CeremonyState startCeremonyForTest(int phantomId, PlayerClass fromClass, PlayerClass targetClass, String town, long nowMs, long pauseDurationMs)
	{
		final CeremonyState state = new CeremonyState(phantomId, fromClass, targetClass, town, new Location(83400, 148600, -3400), 30031, nowMs, pauseDurationMs);
		_ceremonies.put(phantomId, state);
		_ceremoniesScheduled.incrementAndGet();
		return state;
	}
	
	public CeremonyPhase advanceCeremonyForTest(int phantomId, boolean arrivedAtMaster, long nowMs)
	{
		final CeremonyState state = _ceremonies.get(phantomId);
		if (state == null)
		{
			return null;
		}
		if (state.getPhase() == CeremonyPhase.WALKING_TO_MASTER)
		{
			if (arrivedAtMaster || ((nowMs - state.getPhaseEnteredMs()) >= WALK_TIMEOUT_MS))
			{
				state.transition(CeremonyPhase.PAUSING_AT_MASTER, nowMs);
			}
			return state.getPhase();
		}
		if (state.getPhase() == CeremonyPhase.PAUSING_AT_MASTER)
		{
			if ((nowMs - state.getPhaseEnteredMs()) >= state.getPauseDurationMs())
			{
				state.transition(CeremonyPhase.COMPLETED, nowMs);
				_ceremonies.remove(phantomId);
				_classTransfers.incrementAndGet();
			}
			return state.getPhase();
		}
		return state.getPhase();
	}
	
	public boolean hasActiveCeremony(int phantomId)
	{
		return _ceremonies.containsKey(phantomId);
	}
	
	public int getCeremoniesActive()
	{
		return _ceremonies.size();
	}
	
	public long getClassTransfers()
	{
		return _classTransfers.get();
	}
	
	public long getCeremoniesScheduled()
	{
		return _ceremoniesScheduled.get();
	}
	
	public Map<Integer, CeremonyState> getActiveCeremonies()
	{
		return Collections.unmodifiableMap(_ceremonies);
	}
	
	public void removePhantom(int phantomId)
	{
		_ceremonies.remove(phantomId);
	}
	
	public void clear()
	{
		_ceremonies.clear();
		_classTransfers.set(0);
		_ceremoniesScheduled.set(0);
	}
	
	public String stats()
	{
		return "prog[transfers=" + _classTransfers.get() + " active=" + _ceremonies.size() + " scheduled=" + _ceremoniesScheduled.get() + "]";
	}
	
	public static PhantomProgressionEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomProgressionEngine INSTANCE = new PhantomProgressionEngine();
	}
}
