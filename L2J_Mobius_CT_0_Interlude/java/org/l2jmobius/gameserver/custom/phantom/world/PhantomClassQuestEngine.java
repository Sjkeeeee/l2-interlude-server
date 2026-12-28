/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomTask;
import org.l2jmobius.gameserver.custom.phantom.PhantomWalker;
import org.l2jmobius.gameserver.custom.phantom.PhantomWorld;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestDef;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.TransferPlan;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.network.serverpackets.ValidateLocation;
import org.l2jmobius.gameserver.util.LocationUtil;

/**
 * Real in-game 1st (lv19-20) and 2nd (lv39-40) class transfer quest runner for Phantom Players.
 * <p>
 * Drives the actual L2J Mobius {@code Q00401}..{@code Q00418}, {@code Q00211}..{@code Q00233} quest scripts
 * and {@code village_master/*Change1|2} scripts: physically travels to real quest NPCs (paying normal GK adena
 * above lv20 or walking), hunts real quest monsters in the world until real quest items and marks drop,
 * and completes the class transfer at a real Village Master / Grand Master consuming the earned marks.
 */
public final class PhantomClassQuestEngine
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClassQuestEngine.class.getName());
	
	public static final String TARGET_CLASS_VAR = "PHANTOM_CLASS_TARGET";
	private static final int NPC_INTERACT_DIST = 180;
	private static final int MOB_ENGAGE_DIST = 1600;
	private static final int MAX_KILLS_PER_MOB_WITHOUT_PROGRESS = 5;
	private static final int CLASS_UP_SKILL_VISUAL = 5103;
	private static final long WALK_STUCK_MS = 25_000L;
	
	private static final Pattern BYPASS_PATTERN = Pattern.compile(
		"bypass\\s+(?:-h\\s+)?(?:Script|Quest)\\s+([^\\s\"']+)\\s+([^\"']+)",
		Pattern.CASE_INSENSITIVE);
	
	public final AtomicLong questsStarted = new AtomicLong();
	public final AtomicLong questsCompleted = new AtomicLong();
	public final AtomicLong transfersCompleted = new AtomicLong();
	public final AtomicLong questMobKills = new AtomicLong();
	public final AtomicLong gkFeesPaid = new AtomicLong();
	
	private final Map<Integer, ClassQuestTask> _activeTasks = new ConcurrentHashMap<>();
	
	private PhantomClassQuestEngine()
	{
	}
	
	/**
	 * Parses real dialog bypass events for {@code questName} from an L2J quest HTML document.
	 * Preserves link order, deduplicates, and filters out obvious refusal/abort links.
	 */
	public static List<String> extractQuestEvents(String html, String questName)
	{
		if ((html == null) || html.isEmpty() || (questName == null) || questName.isEmpty())
		{
			return List.of();
		}
		final Set<String> out = new LinkedHashSet<>();
		final Matcher m = BYPASS_PATTERN.matcher(html);
		while (m.find())
		{
			final String targetQuest = m.group(1).trim();
			final String event = m.group(2).trim();
			if (!questName.equalsIgnoreCase(targetQuest) || event.isEmpty())
			{
				continue;
			}
			final String lower = event.toLowerCase(Locale.ROOT);
			if (lower.contains("quit") || lower.contains("abort") || lower.contains("cancel") || lower.contains("refuse"))
			{
				continue;
			}
			out.add(event);
		}
		return new ArrayList<>(out);
	}
	
	/**
	 * Retail Interlude Gatekeeper fee model: free for level &lt;= 20 newbies, normal adena fee above lv20.
	 */
	public static int computeGatekeeperFee(int playerLevel, double distance)
	{
		if (playerLevel <= 20)
		{
			return 0;
		}
		if (distance < 15_000)
		{
			return 1500;
		}
		if (distance < 40_000)
		{
			return 3000;
		}
		return 5000;
	}
	
	/**
	 * Pure deterministic plan resolver: prefers a plan matching an already-active quest, then a saved target class,
	 * otherwise picks a valid plan for {@code currentClass}.
	 */
	public static TransferPlan resolveTargetPlan(PlayerClass currentClass, int savedTargetClassId, int activeQuestId)
	{
		final List<TransferPlan> plans = PhantomClassQuestData.getTransferPlans(currentClass);
		if (plans.isEmpty())
		{
			return null;
		}
		if (activeQuestId > 0)
		{
			for (TransferPlan p : plans)
			{
				for (int qid : p.questIds())
				{
					if (qid == activeQuestId)
					{
						return p;
					}
				}
			}
		}
		if (savedTargetClassId >= 0)
		{
			for (TransferPlan p : plans)
			{
				if (p.targetClass().getId() == savedTargetClassId)
				{
					return p;
				}
			}
		}
		return plans.get(Rnd.get(plans.size()));
	}
	
	/**
	 * Checks whether {@code player} should enter or resume the real class transfer quest runner right now.
	 * Returns false if {@code RealClassQuestsEnabled} is off, if not yet quest-eligible under the active stage cap,
	 * or if all marks are already earned and the player just needs to farm to reach lv20/lv40.
	 */
	public boolean needsClassQuest(Player player)
	{
		if (!PhantomConfig.REAL_CLASS_QUESTS_ENABLED || (player == null) || player.isDead())
		{
			return false;
		}
		final int stageCap = PhantomProgressionEngine.resolveEffectiveLevelCap();
		if (!PhantomClassQuestData.isQuestEligible(player.getPlayerClass(), player.getLevel(), stageCap))
		{
			return false;
		}
		final TransferPlan plan = resolvePlanForPlayer(player, false);
		if (plan == null)
		{
			return false;
		}
		if (PhantomClassQuestData.hasAllMarks(player, plan))
		{
			// Only enter turn-in if already at transfer level (lv20 or lv40); otherwise let phantom farm 1 more level.
			return player.getLevel() >= plan.transferLevel();
		}
		return true;
	}
	
	/**
	 * Assigns a {@link ClassQuestTask} to {@code brain} if not already running one.
	 * @return true if a class quest task is now assigned or active
	 */
	public boolean startOrResume(PhantomBrain brain)
	{
		if ((brain == null) || !PhantomConfig.REAL_CLASS_QUESTS_ENABLED)
		{
			return false;
		}
		final Player player = brain.getPlayer();
		if ((player == null) || player.isDead())
		{
			return false;
		}
		if (_activeTasks.containsKey(player.getObjectId()))
		{
			return true;
		}
		final TransferPlan plan = resolvePlanForPlayer(player, true);
		if (plan == null)
		{
			return false;
		}
		if (PhantomClassQuestData.hasAllMarks(player, plan) && (player.getLevel() < plan.transferLevel()))
		{
			return false;
		}
		final ClassQuestTask task = new ClassQuestTask(plan);
		_activeTasks.put(player.getObjectId(), task);
		if (!brain.offerTask(task)) { _activeTasks.remove(player.getObjectId()); return false; }
		LOGGER.info("Phantoms: " + player.getName() + " (lv" + player.getLevel() + " " + player.getPlayerClass() + ") starting/resuming real class quest for " + plan.targetClass() + ".");
		return true;
	}
	
	/** Forces a specific target class plan for a phantom (used by live QA harnesses and testing). */
	public boolean startSpecificPlan(PhantomBrain brain, PlayerClass targetClass)
	{
		if ((brain == null) || (targetClass == null))
		{
			return false;
		}
		final Player player = brain.getPlayer();
		if ((player == null) || player.isDead())
		{
			return false;
		}
		final TransferPlan plan = PhantomClassQuestData.getTransferPlan(targetClass);
		if ((plan == null) || (plan.fromClass() != player.getPlayerClass()))
		{
			return false;
		}
		player.getVariables().set(TARGET_CLASS_VAR, targetClass.getId());
		final ClassQuestTask task = new ClassQuestTask(plan);
		_activeTasks.put(player.getObjectId(), task);
		if (!brain.offerTask(task)) { _activeTasks.remove(player.getObjectId()); return false; }
		LOGGER.info("Phantoms: " + player.getName() + " starting real class quest plan -> " + targetClass + ".");
		return true;
	}
	
	public boolean hasActiveTask(int objectId)
	{
		return _activeTasks.containsKey(objectId);
	}
	
	public String stats()
	{
		return "classQuests[active=" + _activeTasks.size()
			+ " started=" + questsStarted.get()
			+ " completed=" + questsCompleted.get()
			+ " transfers=" + transfersCompleted.get()
			+ " kills=" + questMobKills.get()
			+ " gkFees=" + gkFeesPaid.get() + "]";
	}
	
	private TransferPlan resolvePlanForPlayer(Player player, boolean persist)
	{
		final int savedId = player.getVariables().getInt(TARGET_CLASS_VAR, -1);
		int activeQuestId = 0;
		for (TransferPlan p : PhantomClassQuestData.getTransferPlans(player.getPlayerClass()))
		{
			for (int qid : p.questIds())
			{
				final Quest q = ScriptManager.getInstance().getQuest(qid);
				if (q != null)
				{
					final QuestState st = player.getQuestState(q.getName());
					if ((st != null) && st.isStarted())
					{
						activeQuestId = qid;
						break;
					}
				}
			}
			if (activeQuestId > 0)
			{
				break;
			}
		}
		final TransferPlan plan = resolveTargetPlan(player.getPlayerClass(), savedId, activeQuestId);
		if ((plan != null) && persist && (savedId != plan.targetClass().getId()))
		{
			player.getVariables().set(TARGET_CLASS_VAR, plan.targetClass().getId());
		}
		return plan;
	}
	
	// ------------------------------------------------------------------ World & NPC helpers
	
	private static Npc findClosestSpawnedNpc(Player player, int... npcIds)
	{
		Npc best = null;
		double bestDist = Double.MAX_VALUE;
		// 1. Check nearby visible World NPCs first (catches script-spawned quest NPCs not in SpawnTable, e.g. Raldo/Chests).
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, 2500))
		{
			if ((npc == null) || npc.isDead() || !npc.isSpawned() || !contains(npcIds, npc.getId()))
			{
				continue;
			}
			final double d = player.calculateDistance2D(npc);
			if (d < bestDist)
			{
				bestDist = d;
				best = npc;
			}
		}
		if (best != null)
		{
			return best;
		}
		// 2. Fallback to SpawnTable for permanent world NPCs.
		for (int id : npcIds)
		{
			final Set<Spawn> spawns = SpawnTable.getInstance().getSpawns(id);
			if (spawns == null)
			{
				continue;
			}
			for (Spawn sp : spawns)
			{
				final Npc npc = sp.getLastSpawn();
				if ((npc == null) || npc.isDead() || !npc.isSpawned())
				{
					continue;
				}
				final double d = player.calculateDistance2D(npc);
				if (d < bestDist)
				{
					bestDist = d;
					best = npc;
				}
			}
		}
		return best;
	}
	
	private static Monster findClosestAliveMonster(Player player, int[] mobIds, int preferredMobId, int maxRange)
	{
		// 1. Check nearby visible monsters first (catches script-spawned quest monsters immediately!).
		final List<Monster> nearby = World.getVisibleObjectsInRange(player, Monster.class, maxRange);
		Monster bestNear = null;
		double bestNearDist = Double.MAX_VALUE;
		for (Monster m : nearby)
		{
			if ((m == null) || m.isDead() || !m.isSpawned())
			{
				continue;
			}
			if (!contains(mobIds, m.getId()))
			{
				continue;
			}
			final double d = player.calculateDistance2D(m);
			final double weight = (preferredMobId > 0) && (m.getId() == preferredMobId) ? d * 0.5 : d;
			if (weight < bestNearDist)
			{
				bestNearDist = weight;
				bestNear = m;
			}
		}
		if (bestNear != null)
		{
			return bestNear;
		}
		
		// 2. Search SpawnTable for preferred mobId first, then any mobId in list.
		if (preferredMobId > 0)
		{
			final Monster m = findSpawnedMonsterById(player, preferredMobId);
			if (m != null)
			{
				return m;
			}
		}
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (int id : mobIds)
		{
			final Monster m = findSpawnedMonsterById(player, id);
			if (m != null)
			{
				final double d = player.calculateDistance2D(m);
				if (d < bestDist)
				{
					bestDist = d;
					best = m;
				}
			}
		}
		return best;
	}
	
	private static Monster findSpawnedMonsterById(Player player, int mobId)
	{
		final Set<Spawn> spawns = SpawnTable.getInstance().getSpawns(mobId);
		if (spawns == null)
		{
			return null;
		}
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (Spawn sp : spawns)
		{
			final Npc npc = sp.getLastSpawn();
			if (!(npc instanceof Monster m) || m.isDead() || !m.isSpawned())
			{
				continue;
			}
			final double d = player.calculateDistance2D(m);
			if (d < bestDist)
			{
				bestDist = d;
				best = m;
			}
		}
		return best;
	}
	
	private static Location findNearestTownHub(Location target)
	{
		Location best = null;
		double bestDist = Double.MAX_VALUE;
		for (Location hub : PhantomConfig.TOWNS.values())
		{
			final double d = Math.hypot(hub.getX() - target.getX(), hub.getY() - target.getY());
			if (d < bestDist)
			{
				bestDist = d;
				best = hub;
			}
		}
		return best;
	}
	
	private static boolean contains(int[] arr, int val)
	{
		for (int a : arr)
		{
			if (a == val)
			{
				return true;
			}
		}
		return false;
	}
	
	private static String computeCondKey(Player player, Quest quest)
	{
		final QuestState st = player.getQuestState(quest.getName());
		return (st == null) ? "NONE" : (st.getState() + ":" + st.getCond());
	}
	
	private static String computeStateKey(Player player, Quest quest)
	{
		final QuestState st = player.getQuestState(quest.getName());
		final String base = (st == null) ? "NONE" : (st.getState() + ":" + st.getCond());
		long itemHash = 17L;
		for (Item item : player.getInventory().getItems())
		{
			if (item.isQuestItem())
			{
				itemHash = (itemHash * 31L) + ((long) item.getId() * 1009L) + item.getCount();
			}
		}
		return base + ":" + itemHash;
	}
	
	private static void face(Player player, Npc npc)
	{
		if ((player == null) || (npc == null))
		{
			return;
		}
		player.setTarget(npc);
		player.setHeading(LocationUtil.calculateHeadingFrom(player, npc));
		player.broadcastPacket(new ValidateLocation(player));
	}
	
	// ------------------------------------------------------------------ Active Quest Task
	
	private final class ClassQuestTask extends PhantomTask
	{
		private final TransferPlan _plan;
		private PhantomWalker _walker;
		private Location _walkDest;
		private int _lastWalkX;
		private int _lastWalkY;
		private long _lastMovedMs;
		private Location _gkTeleportDest;
		private long _gkTeleportAt;
		
		private int _activeQuestId;
		private String _lastCondKey = "";
		private String _lastStateKey = "";
		private final Set<Integer> _triedNpcsForState = new HashSet<>();
		private final Set<String> _clickedEventsForState = new HashSet<>();
		private final Map<Integer, Integer> _killsPerMobInState = new HashMap<>();
		private int _lockedMobId;
		private int _mobRotationIndex;
		private Monster _currentTarget;
		private int _savedWeaponObjectId;
		private long _lastProgressMs = System.currentTimeMillis();
		
		ClassQuestTask(TransferPlan plan)
		{
			_plan = plan;
		}
		
		@Override
		public String name()
		{
			return "class_quest:" + _plan.targetClass().name();
		}
		
		@Override
		public int thinkDelayMs()
		{
			return 550;
		}
		
		@Override
		public boolean think(PhantomBrain brain, long now)
		{
			final Player player = brain.getPlayer();
			if ((player == null) || player.isDead())
			{
				return false;
			}
			if (_walker == null)
			{
				_walker = new PhantomWalker(player);
			}
			
			// Already transferred? Done!
			if (player.getPlayerClass() == _plan.targetClass())
			{
				player.getVariables().remove(TARGET_CLASS_VAR);
				restoreNormalWeapon(player);
				return false;
			}
			// Class changed unexpectedly away from plan's source class? Abort cleanly.
			if (player.getPlayerClass() != _plan.fromClass())
			{
				restoreNormalWeapon(player);
				return false;
			}
			
			// Pending Gatekeeper teleport step
			if (_gkTeleportDest != null)
			{
				return advanceGatekeeperStep(player, now);
			}
			
			// Self-heal / potion safety while questing
			if ((player.getMaxHp() > 0) && ((player.getCurrentHp() / player.getMaxHp()) < 0.65))
			{
				PhantomGear.usePotion(player);
				final Skill heal = PhantomGear.healSkill(player);
				if ((heal != null) && !player.isCastingNow())
				{
					player.setTarget(player);
					player.useMagic(heal, false, false);
					return true;
				}
			}
			
			// Check which quest mark is still missing
			final QuestDef pending = PhantomClassQuestData.nextPendingQuest(player, _plan);
			if (pending == null)
			{
				// All marks earned!
				restoreNormalWeapon(player);
				if (player.getLevel() < _plan.transferLevel())
				{
					// Need 1 more level (e.g. lv19 -> lv20) before Village Master will transfer us.
					return false;
				}
				return advanceMasterTurnIn(player, now);
			}
			
			return advanceQuest(player, pending, now);
		}
		
		private boolean advanceQuest(Player player, QuestDef def, long now)
		{
			final Quest quest = ScriptManager.getInstance().getQuest(def.questId());
			if (quest == null)
			{
				LOGGER.warning("Phantoms: quest script not loaded for Q" + def.questId() + " (" + def.questName() + ").");
				return false;
			}
			
			// Track quest switch / cond progression (only reset NPC visits when cond changes, NOT on every individual mob drop!)
			final String condKey = computeCondKey(player, quest);
			final String stateKey = computeStateKey(player, quest);
			if ((_activeQuestId != def.questId()) || !condKey.equals(_lastCondKey))
			{
				_activeQuestId = def.questId();
				_lastCondKey = condKey;
				_lastStateKey = stateKey;
				_lockedMobId = 0;
				_triedNpcsForState.clear();
				_clickedEventsForState.clear();
				_killsPerMobInState.clear();
				_lastProgressMs = now;
			}
			else if (!stateKey.equals(_lastStateKey))
			{
				if (_currentTarget != null)
				{
					_lockedMobId = _currentTarget.getId();
				}
				_lastStateKey = stateKey;
				_killsPerMobInState.clear();
				_lastProgressMs = now;
			}
			
			// If our previous combat target just died, record the kill
			if ((_currentTarget != null) && _currentTarget.isDead())
			{
				final int deadId = _currentTarget.getId();
				_currentTarget = null;
				questMobKills.incrementAndGet();
				_killsPerMobInState.merge(deadId, 1, Integer::sum);
				final String afterCondKey = computeCondKey(player, quest);
				final String afterKillKey = computeStateKey(player, quest);
				if (!afterCondKey.equals(_lastCondKey))
				{
					_lastCondKey = afterCondKey;
					_lastStateKey = afterKillKey;
					_lockedMobId = 0;
					_triedNpcsForState.clear();
					_clickedEventsForState.clear();
					_killsPerMobInState.clear();
					_lastProgressMs = now;
					if (player.getInventory().getItemByItemId(def.markItemId()) != null)
					{
						questsCompleted.incrementAndGet();
						return true;
					}
				}
				else if (!afterKillKey.equals(_lastStateKey))
				{
					// Quest item dropped! Lock onto this mob type and keep hunting!
					_lockedMobId = deadId;
					_lastStateKey = afterKillKey;
					_killsPerMobInState.clear();
					_lastProgressMs = now;
				}
			}
			
			final QuestState st = player.getQuestState(quest.getName());
			final boolean started = (st != null) && st.isStarted();
			
			// If quest is started and a quest mob is right next to us (e.g. script-spawned!), fight it immediately
			if (started && (def.killMobIds().length > 0))
			{
				final Monster nearbyQuestMob = findClosestAliveMonster(player, def.killMobIds(), _lockedMobId, 900);
				if ((nearbyQuestMob != null) && (_triedNpcsForState.size() >= def.talkNpcIds().length || _currentTarget != null))
				{
					return huntQuestMob(player, def, nearbyQuestMob, now);
				}
			}
			
			// Sub-phase A: Talk to start NPC (if not started) or next untried talk NPC for this state
			final int nextTalkNpcId = pickNextTalkNpc(def, started);
			if (nextTalkNpcId > 0)
			{
				final Npc npc = findClosestSpawnedNpc(player, nextTalkNpcId);
				if (npc == null)
				{
					_triedNpcsForState.add(nextTalkNpcId);
					return true;
				}
				if (player.calculateDistance2D(npc) > NPC_INTERACT_DIST)
				{
					return travelTo(player, PhantomWorld.standNear(npc.getLocation()), false, now);
				}
				// Physically at the NPC: execute real onTalk / onEvent dialog!
				_walker.clear();
				face(player, npc);
				final boolean wasStarted = started;
				interactWithQuestNpc(player, quest, def, npc);
				_triedNpcsForState.add(nextTalkNpcId);
				final QuestState after = player.getQuestState(quest.getName());
				if (!wasStarted && (after != null) && after.isStarted())
				{
					questsStarted.incrementAndGet();
					LOGGER.info("Phantoms: " + player.getName() + " started real quest " + def.questName() + " at NPC " + npc.getId() + ".");
				}
				if (player.getInventory().getItemByItemId(def.markItemId()) != null)
				{
					questsCompleted.incrementAndGet();
					LOGGER.info("Phantoms: " + player.getName() + " earned real mark #" + def.markItemId() + " from " + def.questName() + ".");
				}
				return true;
			}
			
			// Sub-phase B: Hunt real quest monsters in the world!
			if (started && (def.killMobIds().length > 0))
			{
				int preferredMob = _lockedMobId;
				if (preferredMob <= 0)
				{
					preferredMob = pickHuntMobId(def);
				}
				else if (_killsPerMobInState.getOrDefault(preferredMob, 0) >= MAX_KILLS_PER_MOB_WITHOUT_PROGRESS)
				{
					_lockedMobId = 0;
					_mobRotationIndex = (_mobRotationIndex + 1) % def.killMobIds().length;
					preferredMob = pickHuntMobId(def);
				}
				final Monster mob = ((_currentTarget != null) && !_currentTarget.isDead() && _currentTarget.isSpawned())
					? _currentTarget
					: findClosestAliveMonster(player, def.killMobIds(), preferredMob, MOB_ENGAGE_DIST);
				if (mob != null)
				{
					return huntQuestMob(player, def, mob, now);
				}
			}
			
			// If stuck with no progress for > 180s, reset tried NPCs once or yield cleanly to normal loop
			if ((now - _lastProgressMs) > 180_000L)
			{
				_triedNpcsForState.clear();
				_clickedEventsForState.clear();
				_lastProgressMs = now;
				return false;
			}
			return true;
		}
		
		private int pickNextTalkNpc(QuestDef def, boolean started)
		{
			if (!started)
			{
				return _triedNpcsForState.contains(def.startNpcId()) ? 0 : def.startNpcId();
			}
			for (int npcId : def.talkNpcIds())
			{
				if (!_triedNpcsForState.contains(npcId))
				{
					return npcId;
				}
			}
			return 0;
		}
		
		private int pickHuntMobId(QuestDef def)
		{
			final int[] mobs = def.killMobIds();
			for (int i = 0; i < mobs.length; i++)
			{
				final int candidate = mobs[(_mobRotationIndex + i) % mobs.length];
				if (_killsPerMobInState.getOrDefault(candidate, 0) < MAX_KILLS_PER_MOB_WITHOUT_PROGRESS)
				{
					return candidate;
				}
			}
			_killsPerMobInState.clear();
			_mobRotationIndex = (_mobRotationIndex + 1) % mobs.length;
			return mobs[_mobRotationIndex];
		}
		
		private void interactWithQuestNpc(Player player, Quest quest, QuestDef def, Npc npc)
		{
			final String initialKey = computeStateKey(player, quest);
			String res = quest.onTalk(npc, player);
			for (int hop = 0; hop < 8; hop++)
			{
				if ((res == null) || res.isEmpty())
				{
					break;
				}
				final String html = (res.endsWith(".htm") || res.endsWith(".html")) ? quest.getHtm(player, res) : res;
				final List<String> events = extractQuestEvents(html, def.questName());
				String nextEvent = null;
				for (String ev : events)
				{
					final String clickKey = npc.getId() + "|" + ev;
					if (!_clickedEventsForState.contains(clickKey))
					{
						nextEvent = ev;
						_clickedEventsForState.add(clickKey);
						break;
					}
				}
				if (nextEvent == null)
				{
					break;
				}
				res = quest.onEvent(nextEvent, npc, player);
				if (!computeStateKey(player, quest).equals(initialKey))
				{
					// Real state/item progress achieved!
					break;
				}
			}
		}
		
		private boolean huntQuestMob(Player player, QuestDef def, Monster mob, long now)
		{
			ensureQuestWeaponEquipped(player, def);
			_currentTarget = mob;
			final double dist = player.calculateDistance2D(mob);
			if (dist > 800)
			{
				return travelTo(player, mob.getLocation(), true, now);
			}
			_walker.clear();
			player.setTarget(mob);
			if (player.isCastingNow())
			{
				return true;
			}
			final Skill skill = PhantomGear.attackSkill(player);
			if (skill != null)
			{
				player.useMagic(skill, false, false);
			}
			else
			{
				player.getAI().setIntentionAttack(mob);
			}
			return true;
		}
		
		private void ensureQuestWeaponEquipped(Player player, QuestDef def)
		{
			if (def.requiresFistOrUnarmed())
			{
				final Weapon w = player.getActiveWeaponItem();
				if ((w != null) && (w.getItemType() != WeaponType.FIST) && (w.getItemType() != WeaponType.DUALFIST))
				{
					final Item equipped = player.getActiveWeaponInstance();
					if (equipped != null)
					{
						if (_savedWeaponObjectId == 0)
						{
							_savedWeaponObjectId = equipped.getObjectId();
						}
						player.getInventory().unEquipItemInBodySlot(equipped.getTemplate().getBodyPart());
						player.broadcastUserInfo();
					}
				}
				return;
			}
			for (int qWepId : def.questWeaponIds())
			{
				final Item qWep = player.getInventory().getItemByItemId(qWepId);
				if ((qWep != null) && qWep.isEquipable() && !qWep.isEquipped())
				{
					final Item cur = player.getActiveWeaponInstance();
					if ((cur != null) && (_savedWeaponObjectId == 0))
					{
						_savedWeaponObjectId = cur.getObjectId();
					}
					player.getInventory().equipItem(qWep);
					player.broadcastUserInfo();
					return;
				}
			}
		}
		
		private void restoreNormalWeapon(Player player)
		{
			if (_savedWeaponObjectId > 0)
			{
				final Item saved = player.getInventory().getItemByObjectId(_savedWeaponObjectId);
				_savedWeaponObjectId = 0;
				if ((saved != null) && saved.isEquipable() && !saved.isEquipped())
				{
					player.getInventory().equipItem(saved);
					player.broadcastUserInfo();
				}
			}
		}
		
		private boolean advanceMasterTurnIn(Player player, long now)
		{
			final Npc master = findClosestSpawnedNpc(player, _plan.villageMasterNpcIds());
			if (master == null)
			{
				LOGGER.warning("Phantoms: no spawned Village Master found for " + _plan.targetClass() + ".");
				return false;
			}
			if (player.calculateDistance2D(master) > NPC_INTERACT_DIST)
			{
				return travelTo(player, PhantomWorld.standNear(master.getLocation()), false, now);
			}
			_walker.clear();
			face(player, master);
			final Quest vmScript = ScriptManager.getInstance().getScript(_plan.villageMasterScript());
			if (vmScript == null)
			{
				LOGGER.warning("Phantoms: Village Master script not loaded: " + _plan.villageMasterScript());
				return false;
			}
			// Real class transfer via the real village_master script (verifies level & consumes real marks!).
			vmScript.onEvent(_plan.villageMasterEvent(), master, player);
			if (player.getPlayerClass() == _plan.targetClass())
			{
				player.getVariables().remove(TARGET_CLASS_VAR);
				PhantomGear.learnSkills(player);
				PhantomGear.equipForLevel(player, true);
				PhantomClassRegistry.strategyFor(_plan.targetClass());
				player.broadcastPacket(new MagicSkillUse(player, player, CLASS_UP_SKILL_VISUAL, 1, 1000, 0));
				player.broadcastPacket(new SocialAction(player.getObjectId(), 3));
				transfersCompleted.incrementAndGet();
				LOGGER.info("Phantoms: " + player.getName() + " completed REAL class transfer -> " + _plan.targetClass() + " at master NPC " + master.getId() + ".");
				return false;
			}
			LOGGER.warning("Phantoms: Village Master " + master.getId() + " did not transfer " + player.getName() + " to " + _plan.targetClass() + " (lv=" + player.getLevel() + ").");
			return false;
		}
		
		private boolean travelTo(Player player, Location dest, boolean huntingZone, long now)
		{
			if (dest == null)
			{
				return true;
			}
			final double dist = player.calculateDistance2D(dest);
			// If far, walk to local Gatekeeper and pay normal GK fee (free for lv<=20, real adena for lv>20).
			if (dist > PhantomConfig.WALK_MAX_DISTANCE)
			{
				final Location gkTarget;
				if (huntingZone)
				{
					final double ang = Rnd.nextDouble() * Math.PI * 2.0;
					final int r = Rnd.get(350, 700);
					gkTarget = new Location(dest.getX() + (int) (Math.cos(ang) * r), dest.getY() + (int) (Math.sin(ang) * r), dest.getZ());
				}
				else
				{
					gkTarget = findNearestTownHub(dest);
				}
				final int fee = computeGatekeeperFee(player.getLevel(), dist);
				if ((gkTarget != null) && (Math.hypot(gkTarget.getX() - dest.getX(), gkTarget.getY() - dest.getY()) + 2000 < dist) && ((fee == 0) || (player.getAdena() >= fee)))
				{
					final String curTown = PhantomWorld.nearestTown(player.getRace(), player.getLevel(), player.getX(), player.getY());
					final Location gk = PhantomWorld.closest(curTown, PhantomWorld.Poi.GATEKEEPER, player.getX(), player.getY());
					_gkTeleportDest = gkTarget;
					if ((gk != null) && (player.calculateDistance2D(gk) < 4000))
					{
						_walker.walkTo(PhantomWorld.standNear(gk));
						_walker.update();
						_gkTeleportAt = 0;
					}
					else
					{
						_gkTeleportAt = now + 1000L;
					}
					return true;
				}
			}
			
			// Walk directly on foot with progress-based stuck detection
			if (_walker.isActive())
			{
				final PhantomWalker.Status st = _walker.update();
				if (st == PhantomWalker.Status.MOVING)
				{
					if (Math.hypot(player.getX() - _lastWalkX, player.getY() - _lastWalkY) >= 50)
					{
						_lastWalkX = player.getX();
						_lastWalkY = player.getY();
						_lastMovedMs = now;
					}
					else if ((now - _lastMovedMs) > WALK_STUCK_MS)
					{
						_walker.clear();
						_walkDest = null;
					}
					return true;
				}
			}
			final double replanThresh = Math.max(400.0, dist * 0.25);
			if ((_walkDest == null) || (Math.hypot(_walkDest.getX() - dest.getX(), _walkDest.getY() - dest.getY()) > replanThresh) || !_walker.isActive())
			{
				_walkDest = dest;
				_lastWalkX = player.getX();
				_lastWalkY = player.getY();
				_lastMovedMs = now;
				_walker.walkTo(dest);
				_walker.update();
			}
			return true;
		}
		
		private boolean advanceGatekeeperStep(Player player, long now)
		{
			if (_walker.isActive())
			{
				if (_walker.update() == PhantomWalker.Status.MOVING)
				{
					return true;
				}
				_gkTeleportAt = now + 1200L;
				return true;
			}
			if (now < _gkTeleportAt)
			{
				return true;
			}
			final Location to = _gkTeleportDest;
			_gkTeleportDest = null;
			final int fee = computeGatekeeperFee(player.getLevel(), player.calculateDistance2D(to));
			if (fee > 0)
			{
				if (!PhantomEconomy.pay(player, fee))
				{
					// Cannot pay GK fee: walk instead.
					return true;
				}
				gkFeesPaid.addAndGet(fee);
			}
			player.broadcastPacket(new MagicSkillUse(player, player, 2036, 1, 0, 0));
			player.teleToLocation(to, true);
			player.onTeleported();
			return true;
		}
		
		@Override
		public void end(PhantomBrain brain)
		{
			final Player p = brain.getPlayer();
			if (p != null)
			{
				_activeTasks.remove(p.getObjectId());
				restoreNormalWeapon(p);
			}
			if (_walker != null)
			{
				_walker.clear();
			}
		}
	}
	
	public static PhantomClassQuestEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomClassQuestEngine INSTANCE = new PhantomClassQuestEngine();
	}
}
