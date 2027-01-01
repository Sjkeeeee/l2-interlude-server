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
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomTask;
import org.l2jmobius.gameserver.custom.phantom.PhantomWalker;
import org.l2jmobius.gameserver.custom.phantom.PhantomWorld;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestDef;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestStep;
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
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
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
	private static final int MAX_KILLS_PER_MOB_WITHOUT_PROGRESS = 12;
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
			final PhantomTask running = brain.getTask();
			if ((running != null) && running.name().startsWith("class_quest:"))
			{
				return true;
			}
			// Stale entry: the task is no longer on the brain (dropped/ended without task.end). Left in place it made
			// goFarm() report success forever while the phantom stayed idle in town.
			_activeTasks.remove(player.getObjectId());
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
	
	/** Fix the next class plan before choosing a coupon weapon, so the weapon and the later transfer agree. */
	void savePlanForWeapon(Player player)
	{
		resolvePlanForPlayer(player, true);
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
	
	/** Script-spawned quest mob of the current step (e.g. Actea 27121 spawned by Dryad Elders): prefer it while it is alive nearby. */
	private Monster findStepSpawnedMob(Player player, QuestDef def, int cond, int range)
	{
		final QuestStep step = PhantomClassQuestData.stepFor(player, def.questId(), cond);
		if ((step == null) || step.talk() || (step.targetIds().length < 2))
		{
			return null;
		}
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (Monster m : World.getVisibleObjectsInRange(player, Monster.class, range))
		{
			if ((m == null) || m.isDead() || !m.isSpawned() || (m.getId() == step.targetId()) || !contains(step.targetIds(), m.getId()))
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

	private static Monster findClosestAliveMonster(Player player, int[] mobIds, int preferredMobId, int maxRange, Set<Integer> exhaustedMobIds)
	{
		final List<Monster> nearby = World.getVisibleObjectsInRange(player, Monster.class, maxRange);
		// 1. Check nearby visible mobs for preferredMobId first (if not exhausted).
		if ((preferredMobId > 0) && !exhaustedMobIds.contains(preferredMobId))
		{
			Monster bestPrefNear = null;
			double bestPrefDist = Double.MAX_VALUE;
			for (Monster m : nearby)
			{
				if ((m == null) || m.isDead() || !m.isSpawned() || (m.getId() != preferredMobId))
				{
					continue;
				}
				final double d = player.calculateDistance2D(m);
				if (d < bestPrefDist)
				{
					bestPrefDist = d;
					bestPrefNear = m;
				}
			}
			if (bestPrefNear != null)
			{
				return bestPrefNear;
			}
		}
		// 2. Check nearby visible non-exhausted quest mobs (e.g. script-spawned mobs or sibling mob 20042 right next to 20035).
		// Only when the preferred mob type is not alive anywhere: otherwise a phantom passing other quest mobs of the same
		// quest (e.g. Trackers on the way back to Poison Spiders after dying) gets diverted and farms the wrong stage mobs.
		final boolean preferredAvailable = (preferredMobId > 0) && !exhaustedMobIds.contains(preferredMobId) && (findSpawnedMonsterById(player, preferredMobId) != null);
		Monster bestNear = null;
		if (preferredAvailable)
		{
			return findSpawnedMonsterById(player, preferredMobId);
		}
		double bestNearDist = Double.MAX_VALUE;
		for (Monster m : nearby)
		{
			if ((m == null) || m.isDead() || !m.isSpawned() || !contains(mobIds, m.getId()) || exhaustedMobIds.contains(m.getId()))
			{
				continue;
			}
			final double d = player.calculateDistance2D(m);
			if (d < bestNearDist)
			{
				bestNearDist = d;
				bestNear = m;
			}
		}
		if (bestNear != null)
		{
			return bestNear;
		}
		// 3. Search SpawnTable for preferredMobId (even if far away -> Gatekeeper teleports us straight there!).
		if ((preferredMobId > 0) && !exhaustedMobIds.contains(preferredMobId))
		{
			final Monster prefSpawn = findSpawnedMonsterById(player, preferredMobId);
			if (prefSpawn != null)
			{
				return prefSpawn;
			}
		}
		// 4. Fallback: closest alive non-exhausted spawn in SpawnTable across mobIds.
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (int id : mobIds)
		{
			if (exhaustedMobIds.contains(id))
			{
				continue;
			}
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
		@Override
		public boolean survivesDeath()
		{
			return true;
		}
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
		private String _lockKey = "";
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
			if (player == null)
			{
				return false;
			}
			if (player.isDead())
			{
				// Death must not abandon the class quest: keep the task, the brain revives and returns to town.
				_currentTarget = null;
				return true;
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
				if ((_activeQuestId == def.questId()) && (_lockedMobId > 0) && (def.killMobIds().length > 1))
				{
					final int[] km = def.killMobIds();
					for (int i = 0; i < km.length; i++)
					{
						if (km[i] == _lockedMobId)
						{
							_mobRotationIndex = (i + 1) % km.length;
							break;
						}
					}
				}
				else if (_activeQuestId != def.questId())
				{
					_mobRotationIndex = 0;
				}
				_activeQuestId = def.questId();
				_lastCondKey = condKey;
				_lastStateKey = stateKey;
				_lockedMobId = 0;
				_triedNpcsForState.clear();
				_clickedEventsForState.clear();
				_killsPerMobInState.clear();
				_lastProgressMs = now;
				// Resume (e.g. after death or relog) keeps the mob type that already dropped this stage's quest item.
				_lockKey = "PHANTOM_QUEST_MOB_" + def.questId() + "_" + condKey.replace(':', '_');
				final int savedLock = player.getVariables().getInt(_lockKey, 0);
				if ((savedLock > 0) && contains(def.killMobIds(), savedLock))
				{
					_lockedMobId = savedLock;
				}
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
					if (def.killMobIds().length > 1)
					{
						final int[] km = def.killMobIds();
						for (int i = 0; i < km.length; i++)
						{
							if (km[i] == deadId)
							{
								_mobRotationIndex = (i + 1) % km.length;
								break;
							}
						}
					}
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
						if (PhantomConfig.EPISODE_LEARNING_ENABLED)
						{
							final int lvl = player.getLevel();
							final PhantomEpisodeJournal.EpisodeContext qc = new PhantomEpisodeJournal.EpisodeContext(lvl, PhantomLearningEngine.levelBracket(lvl), player.getPlayerClass().getId(), PhantomLearningEngine.resolveArchetype(player), "NG", player.getBuffCount(), false, "QUEST", 1, "SOLO", def.questName(), def.questName(), "", "DIRECT", "QUEST", "DAY", 0);
							final PhantomEpisodeJournal.EpisodeOutcome qo = new PhantomEpisodeJournal.EpisodeOutcome(lvl * 1500.0, 0.0, 0, 0, 0, Math.max(1000L, now - _lastProgressMs), true, "");
							PhantomEpisodeJournal.getInstance().record(player.getObjectId(), PhantomEpisodeJournal.EpisodeType.QUEST_STEP, qc, qo, now);
						}
						return true;
					}
				}
				else if (!afterKillKey.equals(_lastStateKey))
				{
					// Quest item dropped! Lock onto this mob type and keep hunting!
					_lockedMobId = deadId;
					if (!_lockKey.isEmpty())
					{
						player.getVariables().set(_lockKey, deadId);
					}
					_lastStateKey = afterKillKey;
					_killsPerMobInState.clear();
					_lastProgressMs = now;
				}
			}
			
			final QuestState st = player.getQuestState(quest.getName());
			final boolean started = (st != null) && st.isStarted();
			
			// Scripted multi-stage quests: do exactly the real step for the current cond (and quest items).
			if (started && PhantomClassQuestData.hasScriptedSteps(def.questId()))
			{
				final QuestStep step = PhantomClassQuestData.stepFor(player, def.questId(), st.getCond());
				if (step != null)
				{
					return advanceScriptedStep(player, quest, def, step, now);
				}
				warnMissingStep(def.questId(), st.getCond(), "no step matches this cond/items");
			}
			else if (started)
			{
				warnMissingStep(def.questId(), st.getCond(), "quest has no scripted steps");
			}
			
			// If quest is started and a quest mob is right next to us (e.g. script-spawned!), fight it immediately
			if (started && (def.killMobIds().length > 0))
			{
				final int pref = (_lockedMobId > 0) ? _lockedMobId : pickHuntMobId(def);
				Monster nearbyQuestMob = findStepSpawnedMob(player, def, st.getCond(), 1500);
				if (nearbyQuestMob == null)
				{
					nearbyQuestMob = findClosestAliveMonster(player, def.killMobIds(), pref, 900, exhaustedMobIds());
				}
				if ((nearbyQuestMob != null)
					&& ((_killsPerMobInState.getOrDefault(nearbyQuestMob.getId(), 0) < MAX_KILLS_PER_MOB_WITHOUT_PROGRESS) || (nearbyQuestMob.getId() == _lockedMobId))
					&& ((_triedNpcsForState.size() >= def.talkNpcIds().length) || (_currentTarget != null)))
				{
					return huntQuestMob(player, def, nearbyQuestMob, now);
				}
			}
			
			// Sub-phase A: Talk to start NPC (if not started) or next untried talk NPC for this state
			final int nextTalkNpcId = pickNextTalkNpc(player, def, started);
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
				else if ((_killsPerMobInState.getOrDefault(preferredMob, 0) >= MAX_KILLS_PER_MOB_WITHOUT_PROGRESS) && (player.getVariables().getInt(_lockKey, 0) != preferredMob))
				{
					_lockedMobId = 0;
					_mobRotationIndex = (_mobRotationIndex + 1) % def.killMobIds().length;
					preferredMob = pickHuntMobId(def);
				}
				Monster spawnedStepMob = findStepSpawnedMob(player, def, st.getCond(), 2500);
				if ((spawnedStepMob == null) && (_currentTarget != null) && !_currentTarget.isDead() && _currentTarget.isSpawned())
				{
					spawnedStepMob = _currentTarget;
				}
				final Monster mob = (spawnedStepMob != null)
					? spawnedStepMob
					: findClosestAliveMonster(player, def.killMobIds(), preferredMob, MOB_ENGAGE_DIST, exhaustedMobIds());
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
		
		private static final Set<String> MISSING_STEP_WARNED = ConcurrentHashMap.newKeySet();
		
		private static void warnMissingStep(int questId, int cond, String why)
		{
			if (MISSING_STEP_WARNED.add(questId + ":" + cond + ":" + why))
			{
				LOGGER.warning("Phantoms: class quest " + questId + " cond " + cond + ": " + why + "; falling back to the generic talk/hunt flow.");
			}
		}
		
		private boolean advanceScriptedStep(Player player, Quest quest, QuestDef def, QuestStep step, long now)
		{
			if (!step.talk())
			{
				final int[] ids = step.targetIds();
				Monster mob = null;
				// Script-spawned quest mobs (e.g. Actea 27121 / Luell 27120 in Q00217 cond 2, listed after the base mob) come first
				// while alive nearby: they despawn after a few minutes and drop the step item.
				for (int i = 1; (i < ids.length) && (mob == null); i++)
				{
					Monster bestSpawned = null;
					double bestSpawnedDist = Double.MAX_VALUE;
					for (Monster m : World.getVisibleObjectsInRange(player, Monster.class, 3000))
					{
						if ((m == null) || m.isDead() || !m.isSpawned() || (m.getId() != ids[i]))
						{
							continue;
						}
						final double d = player.calculateDistance2D(m);
						if (d < bestSpawnedDist)
						{
							bestSpawnedDist = d;
							bestSpawned = m;
						}
					}
					mob = bestSpawned;
				}
				if ((mob == null) && (_currentTarget != null) && !_currentTarget.isDead() && _currentTarget.isSpawned() && contains(ids, _currentTarget.getId()))
				{
					mob = _currentTarget;
				}
				for (int id : ids)
				{
					if (mob != null)
					{
						break;
					}
					final Monster m = findStepMonster(player, id);
					if ((m != null) && ((mob == null) || (player.calculateDistance2D(m) < player.calculateDistance2D(mob))))
					{
						mob = m;
					}
				}
				if (mob != null)
				{
					return huntQuestMob(player, def, mob, now);
				}
				// Q00226 cond 14/16/18: the Leto spirits despawn after 300s; talking to Mystery Dark Elf 30661 again respawns them (checkSpawn).
				if ((def.questId() == 226) && ((step.cond() == 14) || (step.cond() == 16) || (step.cond() == 18)))
				{
					final Npc darkElf = findClosestSpawnedNpc(player, 30661);
					if (darkElf != null)
					{
						if (player.calculateDistance2D(darkElf) > NPC_INTERACT_DIST)
						{
							return travelTo(player, PhantomWorld.standNear(darkElf.getLocation()), false, now);
						}
						_walker.clear();
						face(player, darkElf);
						interactWithQuestNpc(player, quest, def, darkElf);
					}
					return true;
				}
				// Script-spawned target not present: go to where it appears and wait for it.
				if ((step.spawnX() != 0) || (step.spawnY() != 0))
				{
					final Location at = new Location(step.spawnX(), step.spawnY(), step.spawnZ());
					if (player.calculateDistance3D(at) > 600)
					{
						return travelTo(player, at, true, now);
					}
				}
				return true;
			}
			
			Npc npc = findClosestSpawnedNpc(player, step.targetId());
			if ((npc == null) && (step.respawnMobId() > 0))
			{
				// Script-spawned NPC (Raldo) despawned: the real way to bring it back is to kill the boss that spawns it again.
				final Monster boss = findStepMonster(player, step.respawnMobId());
				if (boss != null)
				{
					return huntQuestMob(player, def, boss, now);
				}
				final Location at = new Location(step.spawnX(), step.spawnY(), step.spawnZ());
				if (player.calculateDistance3D(at) > 600)
				{
					return travelTo(player, at, true, now);
				}
				return true;
			}
			if ((npc == null) && (def.questId() == 227) && (step.cond() == 7))
			{
				// Q00227 cond 7: the script-spawned Ol Mahum Pilgrim (30732) is brought back by talking to Khavatari Rosheek (30668).
				final Npc rosheek = findClosestSpawnedNpc(player, 30668);
				if (rosheek == null)
				{
					return true;
				}
				if (player.calculateDistance2D(rosheek) > NPC_INTERACT_DIST)
				{
					return travelTo(player, PhantomWorld.standNear(rosheek.getLocation()), false, now);
				}
				_walker.clear();
				face(player, rosheek);
				interactWithQuestNpc(player, quest, def, rosheek);
				return true;
			}
			if (npc == null)
			{
				return true;
			}
			if (player.calculateDistance2D(npc) > NPC_INTERACT_DIST)
			{
				return travelTo(player, PhantomWorld.standNear(npc.getLocation()), false, now);
			}
			// Class-quest craft steps: Q216 cond 6 (7 Journeyman Rings) and Q221 cond 8 (Key of the Titan).
			final QuestState craftState = player.getQuestState(quest.getName());
			if ((craftState != null) && org.l2jmobius.gameserver.custom.phantom.PhantomCrafting.questStep(player, def.questId(), craftState.getCond()))
			{
				return true;
			}
			_walker.clear();
			face(player, npc);
			interactWithQuestNpc(player, quest, def, npc);
			if (player.getInventory().getItemByItemId(def.markItemId()) != null)
			{
				questsCompleted.incrementAndGet();
				LOGGER.info("Phantoms: " + player.getName() + " earned real mark #" + def.markItemId() + " from " + def.questName() + ".");
			}
			return true;
		}
		
		/** Alive monster of this id: nearby script-spawned ones first, then the permanent SpawnTable spawn. */
		private static Monster findStepMonster(Player player, int mobId)
		{
			Monster best = null;
			double bestDist = Double.MAX_VALUE;
			for (Monster m : World.getVisibleObjectsInRange(player, Monster.class, 3000))
			{
				if ((m == null) || m.isDead() || !m.isSpawned() || (m.getId() != mobId))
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
			return (best != null) ? best : findSpawnedMonsterById(player, mobId);
		}
		
		private int pickNextTalkNpc(Player player, QuestDef def, boolean started)
		{
			if (!started)
			{
				return _triedNpcsForState.contains(def.startNpcId()) ? 0 : def.startNpcId();
			}
			int bestId = 0;
			double bestDist = Double.MAX_VALUE;
			for (int npcId : def.talkNpcIds())
			{
				if (_triedNpcsForState.contains(npcId))
				{
					continue;
				}
				final Npc npc = findClosestSpawnedNpc(player, npcId);
				if (npc == null)
				{
					_triedNpcsForState.add(npcId);
					continue;
				}
				final double d = player.calculateDistance2D(npc);
				if (d < bestDist)
				{
					bestDist = d;
					bestId = npcId;
				}
			}
			return bestId;
		}
		
		private Set<Integer> exhaustedMobIds()
		{
			final Set<Integer> ex = new HashSet<>();
			for (Map.Entry<Integer, Integer> e : _killsPerMobInState.entrySet())
			{
				// The mob type that already dropped this stage's quest item is never "exhausted" by bad luck.
				if ((e.getValue() >= MAX_KILLS_PER_MOB_WITHOUT_PROGRESS) && (e.getKey() != _lockedMobId))
				{
					ex.add(e.getKey());
				}
			}
			return ex;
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
					// Q00231 Toma: "Return the teleporter" (30556-03) and the first "Press the button" (30556-05) are dead ends;
					// only "Do not press the button" (30556-04) leads to the TELEPORT event that gives the Broken Teleport Device.
					if ((def.questId() == 231) && (ev.equals("30556-03.htm") || ev.equals("30556-05.htm")))
					{
						continue;
					}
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
			// Pre-pull gate: quest mobs are fought buffed, with shots and potions, like any other hunt.
			// Combat flag stays set between kills; only defence against a mob attacking us skips the gate.
			if (org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.gateAppliesToAttack(mob.getTarget() == player, mob.isAttackingNow()))
			{
				final org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine buffs = org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.getInstance();
				org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock block = buffs.checkBeforePull(player);
				if ((block == org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.SHOTS) && !org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.shotsRequired(player.getActiveWeaponItem() != null, def.requiresFistOrUnarmed()))
				{
					block = org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE; // unarmed (Orc Monk path): soulshots cannot be used
				}
				if (block != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
				{
					if (buffs.maintainSelfBuffs(player))
					{
						return true;
					}
					if (buffs.needsNewbieBuff(player))
					{
						final Npc guide = buffs.findNearbyGuide(player, 10000);
						if (guide != null)
						{
							if (player.calculateDistance2D(guide) > 200)
							{
								return travelTo(player, org.l2jmobius.gameserver.custom.phantom.PhantomWorld.standNear(guide.getLocation()), false, now);
							}
							buffs.requestNewbieSupport(player, guide);
							return true;
						}
						final String town = org.l2jmobius.gameserver.custom.phantom.PhantomWorld.nearestTown(player.getRace(), player.getLevel(), player.getX(), player.getY());
						final Location gp = org.l2jmobius.gameserver.custom.phantom.PhantomWorld.closest(town, org.l2jmobius.gameserver.custom.phantom.PhantomWorld.Poi.GUIDE, player.getX(), player.getY());
						if (gp != null)
						{
							return travelTo(player, org.l2jmobius.gameserver.custom.phantom.PhantomWorld.standNear(gp), false, now);
						}
					}
					if ((block == org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.SHOTS) || (block == org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.POTIONS))
					{
						org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(player, false);
						if (buffs.checkBeforePull(player) != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
						{
							// Out of shots/potions and out of adena, but carrying sellable loot (the gate only blocks when supplies are
							// affordable OR loot can be sold). A player sells the loot and buys supplies; do the same instead of waiting forever.
							org.l2jmobius.gameserver.custom.phantom.PhantomGear.sellLoot(player, false);
							org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(player, false);
						}
					}
					final org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock again = buffs.checkBeforePull(player);
					final boolean unarmedOk = (again == org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.SHOTS) && !org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.shotsRequired(player.getActiveWeaponItem() != null, def.requiresFistOrUnarmed());
					if ((again != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE) && !unarmedOk)
					{
						return true; // wait: no pull without buffs/supplies
					}
				}
			}
			ensureQuestWeaponEquipped(player, def, mob);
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
			if (!player.getAutoSoulShot().isEmpty())
			{
				player.rechargeShots(true, true);
			}
			final Skill skill = PhantomGear.attackSkill(player);
			if ((skill != null) && (dist <= Math.max(120, skill.getCastRange())))
			{
				player.useMagic(skill, false, false);
			}
			else
			{
				player.getAI().setIntentionAttack(mob);
			}
			return true;
		}
		
		private void ensureQuestWeaponEquipped(Player player, QuestDef def, Monster mob)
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
			if (def.questWeaponIds().length == 0)
			{
				return;
			}
			for (int qWepId : def.questWeaponIds())
			{
				final Item qWep = player.getInventory().getItemByItemId(qWepId);
				if ((qWep != null) && qWep.isEquipable())
				{
					if (!qWep.isEquipped())
					{
						final Item cur = player.getActiveWeaponInstance();
						if ((cur != null) && (_savedWeaponObjectId == 0))
						{
							_savedWeaponObjectId = cur.getObjectId();
						}
						player.getInventory().equipItem(qWep);
						player.broadcastUserInfo();
					}
					// If quest weapon is No-Grade (e.g. Rusted Bronze Sword), buy & enable real NG Soulshots (#1835) with player's own adena so combat stays authentic and brisk.
					if (qWep.getTemplate().getCrystalType().name().equals("NONE"))
					{
						final Item ngSs = player.getInventory().getItemByItemId(1835);
						if (((ngSs == null) || (ngSs.getCount() < 50)) && player.reduceAdena(ItemProcessType.BUY, 1400, null, false))
						{
							player.getInventory().addItem(ItemProcessType.BUY, 1835, 200, player, null);
						}
						if (player.getInventory().getItemByItemId(1835) != null)
						{
							player.addAutoSoulShot(1835);
							player.rechargeShots(true, false);
						}
					}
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
				if (PhantomConfig.EPISODE_LEARNING_ENABLED)
				{
					final int lvl = player.getLevel();
					final PhantomEpisodeJournal.EpisodeContext tc = new PhantomEpisodeJournal.EpisodeContext(lvl, PhantomLearningEngine.levelBracket(lvl), player.getPlayerClass().getId(), PhantomLearningEngine.resolveArchetype(player), "NG", player.getBuffCount(), false, "CLASS_TRANSFER", 1, "SOLO", "TRANSFER_" + _plan.targetClass().name(), _plan.targetClass().name(), "", "DIRECT", "QUEST", "DAY", 0);
					final PhantomEpisodeJournal.EpisodeOutcome to = new PhantomEpisodeJournal.EpisodeOutcome(lvl * 2500.0, 0.0, 0, 0, 0, 60_000L, true, "");
					PhantomEpisodeJournal.getInstance().record(player.getObjectId(), PhantomEpisodeJournal.EpisodeType.QUEST_STEP, tc, to, System.currentTimeMillis());
				}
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
