/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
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
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestStep;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestData.Kind;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestData.SideQuestDef;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.ValidateLocation;
import org.l2jmobius.gameserver.util.LocationUtil;

/**
 * Side quest runner for Phantom Players: the lv6 and lv9-12 newbie shot quests (once) and the repeatable village adena quests.
 * <p>
 * Uses the same scripted per-cond step model as {@link PhantomClassQuestEngine} ({@link QuestStep}), talks to the real quest NPCs
 * through their real dialogs, and hunts the real quest monsters for real drops. Nothing is injected and no quest gate is bypassed.
 * A pending class quest always has priority.
 */
public final class PhantomSideQuestEngine
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSideQuestEngine.class.getName());
	
	private static final int NPC_INTERACT_DIST = 180;
	private static final long WALK_STUCK_MS = 25_000L;
	private static final long NO_PROGRESS_MS = 240_000L;
	private static final long RETRY_AFTER_GIVE_UP_MS = 30 * 60_000L;
	
	static final String VAR_DONE = "PHANTOM_SIDE_DONE_";
	static final String VAR_ADENA_LAST_MS = "PHANTOM_SIDE_ADENA_LAST";
	static final String VAR_ADENA_LAST_LEVEL = "PHANTOM_SIDE_ADENA_LVL";
	static final String VAR_ADENA_ACTIVE = "PHANTOM_SIDE_ADENA_ACTIVE";
	
	private static final Pattern LINK_PATTERN = Pattern.compile(
		"<a\\s+[^>]*?bypass\\s+(?:-h\\s+)?(?:Script|Quest)\\s+([^\\s\"'\\x3e]+)\\s+([^\"'\\x3e]+?)\\s*\"[^>]*>([^<]*)",
		Pattern.CASE_INSENSITIVE);
	
	public final AtomicLong questsStarted = new AtomicLong();
	public final AtomicLong shotQuestsDone = new AtomicLong();
	public final AtomicLong adenaTurnIns = new AtomicLong();
	public final AtomicLong adenaEarned = new AtomicLong();
	public final AtomicLong gaveUp = new AtomicLong();
	
	private final Map<Integer, SideQuestTask> _activeTasks = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _retryAfter = new ConcurrentHashMap<>();
	
	private PhantomSideQuestEngine()
	{
	}
	
	/**
	 * Quest dialog links of {@code questName}, in order, without the links that quit/end the quest.
	 * Unlike the class quest parser this also reads the link text, because the village quests put "Say you will quit" /
	 * "Say you will end the Contract" first on some pages and their event names are plain html file names.
	 */
	public static List<String> extractQuestEvents(String html, String questName, int[] quitEvents)
	{
		if ((html == null) || html.isEmpty() || (questName == null) || questName.isEmpty())
		{
			return List.of();
		}
		final Set<String> out = new LinkedHashSet<>();
		final Matcher m = LINK_PATTERN.matcher(html);
		while (m.find())
		{
			final String targetQuest = m.group(1).trim();
			final String event = m.group(2).trim();
			final String label = m.group(3).toLowerCase(Locale.ROOT);
			if (!questName.equalsIgnoreCase(targetQuest) || event.isEmpty())
			{
				continue;
			}
			if (label.contains("quit") || label.contains("end the contract") || label.contains("abort") || label.contains("refuse") || label.contains("cancel"))
			{
				continue;
			}
			final String lower = event.toLowerCase(Locale.ROOT);
			if (lower.contains("quit") || lower.contains("abort") || lower.contains("cancel") || lower.contains("refuse"))
			{
				continue;
			}
			boolean quit = false;
			for (int q : quitEvents)
			{
				if (event.matches("\\d+-" + String.format("%02d", q) + "\\.html?"))
				{
					quit = true;
					break;
				}
			}
			if (!quit)
			{
				out.add(event);
			}
		}
		return new ArrayList<>(out);
	}
	
	private static Quest quest(SideQuestDef d)
	{
		return ScriptManager.getInstance().getQuest(d.questId());
	}
	
	private static QuestState state(Player player, SideQuestDef d)
	{
		final Quest q = quest(d);
		return (q == null) ? null : player.getQuestState(q.getName());
	}
	
	static boolean isStarted(Player player, SideQuestDef d)
	{
		final QuestState st = state(player, d);
		return (st != null) && st.isStarted();
	}
	
	static boolean isDone(Player player, SideQuestDef d)
	{
		if (player.getVariables().getBoolean(VAR_DONE + d.questId(), false))
		{
			return true;
		}
		final QuestState st = state(player, d);
		return (d.kind() != Kind.ADENA) && (st != null) && st.isCompleted();
	}
	
	/** Side quest currently in progress for this phantom, or 0. */
	static int startedSideQuest(Player player)
	{
		for (SideQuestDef d : PhantomSideQuestData.all())
		{
			if (isStarted(player, d) && !isDone(player, d))
			{
				return d.questId();
			}
		}
		return 0;
	}
	
	/**
	 * Whether an adena quest session may start now: level in window, cooldown since the last session passed, and either
	 * adena is low or the periodic leveling interval passed (or the phantom leveled since the last session).
	 */
	public static boolean adenaSessionAllowed(long adena, long lastSessionMs, int lastSessionLevel, int level, long now)
	{
		if (lastSessionMs > 0)
		{
			final long since = now - lastSessionMs;
			if (since < (PhantomConfig.SIDE_QUEST_ADENA_COOLDOWN_MIN * 60_000L))
			{
				return false;
			}
			if (adena < PhantomConfig.SIDE_QUEST_ADENA_LOW_ADENA)
			{
				return true;
			}
			return (since >= (PhantomConfig.SIDE_QUEST_ADENA_INTERVAL_MIN * 60_000L)) || (level > lastSessionLevel);
		}
		return true;
	}
	
	/** @return the side quest this phantom should do now, or 0. Class quest priority is checked by the caller. */
	public int chooseQuest(Player player, long now)
	{
		if (!PhantomConfig.SIDE_QUESTS_ENABLED || (player == null) || player.isDead())
		{
			return 0;
		}
		final Long retry = _retryAfter.get(player.getObjectId());
		int started = startedSideQuest(player);
		if ((retry != null) && (now < retry) && (started == 0))
		{
			return 0;
		}
		final SideQuestDef sd = (started == 0) ? null : PhantomSideQuestData.get(started);
		final boolean adenaActive = player.getVariables().getBoolean(VAR_ADENA_ACTIVE, false);
		// A repeatable adena quest stays "started" between rounds (Q00317) - only resume it while its session is still open.
		if ((sd != null) && (sd.kind() == Kind.ADENA) && (!adenaActive || !PhantomSideQuestData.eligible(sd, player.getRace(), player.getPlayerClass(), player.getLevel(), false)))
		{
			started = 0;
		}
		final Set<Integer> done = new HashSet<>();
		for (SideQuestDef d : PhantomSideQuestData.all())
		{
			if (isDone(player, d))
			{
				done.add(d.questId());
			}
		}
		final long last = player.getVariables().getLong(VAR_ADENA_LAST_MS, 0L);
		final boolean adenaOk = ((sd != null) && (sd.kind() == Kind.ADENA) && adenaActive) || adenaSessionAllowed(player.getAdena(), last, player.getVariables().getInt(VAR_ADENA_LAST_LEVEL, 0), player.getLevel(), now);
		return PhantomSideQuestData.choose(player.getRace(), player.getPlayerClass(), player.getLevel(), started, player.getVariables().getInt(PlayerVariables.NEWBIE_SHOTS_RECEIVED, 0), done, adenaOk);
	}
	
	/**
	 * Starts or resumes a side quest task when one is due and no class quest is pending.
	 * @return true if a side quest task is assigned
	 */
	/** True if a lv6 or lv9-12 newbie shot quest (Q257/260/265/273/293 or Q101-108) is due for this phantom. */
	public boolean hasDueNewbieShotQuest(Player player, long now)
	{
		final int qid = chooseQuest(player, now);
		if (qid == 0)
		{
			return false;
		}
		final SideQuestDef def = PhantomSideQuestData.get(qid);
		return (def != null) && ((def.kind() == Kind.SHOTS_LV6) || (def.kind() == Kind.SHOTS_LV10));
	}

	public boolean startIfDue(PhantomBrain brain, long now)
	{
		if ((brain == null) || !PhantomConfig.SIDE_QUESTS_ENABLED)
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
			final org.l2jmobius.gameserver.custom.phantom.PhantomTask running = brain.getTask();
			final String rn = (running != null) ? running.name() : null;
			if ((rn != null) && (rn.startsWith("side_quest:") || rn.equals("weapon_coupons")))
			{
				return true;
			}
			// Stale entry (task no longer on the brain): drop it, otherwise goFarm() keeps reporting success and the phantom idles in town.
			_activeTasks.remove(player.getObjectId());
		}
		if (PhantomClassQuestEngine.getInstance().needsClassQuest(player) || PhantomClassQuestEngine.getInstance().hasActiveTask(player.getObjectId()))
		{
			return false;
		}
		final int qid = chooseQuest(player, now);
		if (qid == 0)
		{
			return false;
		}
		final SideQuestDef def = PhantomSideQuestData.get(qid);
		final SideQuestTask task = new SideQuestTask(def, now);
		_activeTasks.put(player.getObjectId(), task);
		if (!brain.offerTask(task))
		{
			_activeTasks.remove(player.getObjectId());
			return false;
		}
		if (def.kind() == Kind.ADENA)
		{
			player.getVariables().set(VAR_ADENA_ACTIVE, true);
			player.getVariables().set(VAR_ADENA_LAST_MS, now);
			player.getVariables().set(VAR_ADENA_LAST_LEVEL, player.getLevel());
		}
		LOGGER.info("Phantoms: " + player.getName() + " (lv" + player.getLevel() + " " + player.getRace() + ") going to side quest " + def.questName() + ".");
		return true;
	}
	
	private final Map<Integer, Long> _couponRetryAfter = new ConcurrentHashMap<>();

	/** Start a trip to collect and exchange weapon coupons. Class quests have priority. */
	public boolean startWeaponCouponsIfDue(PhantomBrain brain, long now)
	{
		if ((brain == null) || (!PhantomConfig.NEWBIE_COUPONS_ENABLED && !PhantomConfig.SHADOW_WEAPONS_ENABLED))
		{
			return false;
		}
		final Player player = brain.getPlayer();
		if ((player == null) || player.isDead() || _activeTasks.containsKey(player.getObjectId()))
		{
			return false;
		}
		final Long retry = _couponRetryAfter.get(player.getObjectId());
		if ((retry != null) && (now < retry))
		{
			return false;
		}
		if (PhantomClassQuestEngine.getInstance().needsClassQuest(player) || PhantomClassQuestEngine.getInstance().hasActiveTask(player.getObjectId()))
		{
			return false;
		}
		final PhantomWeaponCoupons.Exchange ex = PhantomWeaponCoupons.pending(player);
		if (ex == null)
		{
			return false;
		}
		final Npc npc = PhantomWeaponCoupons.findNpc(player, ex);
		if (npc == null)
		{
			_couponRetryAfter.put(player.getObjectId(), now + 5 * 60_000L);
			return false;
		}
		final SideQuestTask task = new SideQuestTask(ex, npc, now);
		_activeTasks.put(player.getObjectId(), task);
		if (!brain.offerTask(task))
		{
			_activeTasks.remove(player.getObjectId());
			_couponRetryAfter.put(player.getObjectId(), now + 30_000L);
			return false;
		}
		LOGGER.info("Phantoms: " + player.getName() + " going to NPC " + npc.getId() + " for weapon coupon " + ex.coupon() + ".");
		return true;
	}

	/** A town-trip stop at the side quest's NPC: use the same dialog walk and counters as the side quest task. */
	public void townInteract(Player player, SideQuestDef def, Quest quest, Npc npc)
	{
		if ((player == null) || (def == null) || (quest == null) || (npc == null) || (player.calculateDistance3D(npc) > PhantomQuestTurnIns.INTERACT_RANGE))
		{
			return;
		}
		final boolean wasStarted = isStarted(player, def);
		final long adena = player.getAdena();
		final SideQuestTask task = new SideQuestTask(def, System.currentTimeMillis());
		face(player, npc);
		task.interact(player, quest, npc);
		final boolean isNowStarted = isStarted(player, def);
		if (!wasStarted && isNowStarted)
		{
			questsStarted.incrementAndGet();
		}
		if (wasStarted && (player.getAdena() > adena) && (def.kind() == Kind.ADENA))
		{
			adenaTurnIns.incrementAndGet();
			adenaEarned.addAndGet(player.getAdena() - adena);
		}
	}

	static void markTownTurnInDone(Player player, SideQuestDef def)
	{
		if (!player.getVariables().getBoolean(VAR_DONE + def.questId(), false))
		{
			player.getVariables().set(VAR_DONE + def.questId(), true);
			getInstance().shotQuestsDone.incrementAndGet();
		}
	}

	public boolean hasActiveTask(int objectId)
	{
		return _activeTasks.containsKey(objectId);
	}
	
	public String stats()
	{
		return "sideQuests[active=" + _activeTasks.size() + " started=" + questsStarted.get() + " shotQuestsDone=" + shotQuestsDone.get() + " adenaTurnIns=" + adenaTurnIns.get() + " adenaEarned=" + adenaEarned.get() + " gaveUp=" + gaveUp.get() + "]";
	}
	
	// ------------------------------------------------------------------ helpers
	
	private static boolean contains(int[] arr, int val)
	{
		for (int v : arr)
		{
			if (v == val)
			{
				return true;
			}
		}
		return false;
	}
	
	private static long count(Player player, int itemId)
	{
		final Item it = player.getInventory().getItemByItemId(itemId);
		return (it == null) ? 0 : it.getCount();
	}
	
	private static Npc findClosestSpawnedNpc(Player player, int... npcIds)
	{
		Npc best = null;
		double bestDist = Double.MAX_VALUE;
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
	
	private static Monster findMonster(Player player, int mobId)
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
		if (best != null)
		{
			return best;
		}
		final Set<Spawn> spawns = SpawnTable.getInstance().getSpawns(mobId);
		if (spawns != null)
		{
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
		}
		return best;
	}
	
	private static Location findNearestTownHub(Location target)
	{
		Location best = null;
		double bestDist = Double.MAX_VALUE;
		for (Location town : PhantomConfig.TOWNS.values())
		{
			final double d = Math.hypot(town.getX() - target.getX(), town.getY() - target.getY());
			if (d < bestDist)
			{
				bestDist = d;
				best = town;
			}
		}
		return best;
	}
	
	private static void face(Player player, Npc npc)
	{
		player.setTarget(npc);
		player.setHeading(LocationUtil.calculateHeadingFrom(player, npc));
		player.broadcastPacket(new ValidateLocation(player));
	}
	
	// ------------------------------------------------------------------ task
	
	private final class SideQuestTask extends PhantomTask
	{
		private SideQuestDef _def;
		private final long _startedMs;
		private PhantomWalker _walker;
		private Location _walkDest;
		private int _lastWalkX;
		private int _lastWalkY;
		private long _lastMovedMs;
		private Location _gkTeleportDest;
		private long _gkTeleportAt;
		private final Set<String> _clickedEvents = new HashSet<>();
		private String _lastKey = "";
		private long _lastProgressMs;
		private Monster _currentTarget;
		private int _turnIns;
		private int _savedWeaponObjectId;
		private boolean _gaveUp;
		
		SideQuestTask(SideQuestDef def, long now)
		{
			_def = def;
			_startedMs = now;
			_lastProgressMs = now;
		}
		
		private boolean _couponErrand;
		private PhantomWeaponCoupons.Exchange _coupon;
		private Npc _couponNpc;
		private double _couponBestDist = Double.MAX_VALUE;

		SideQuestTask(PhantomWeaponCoupons.Exchange ex, Npc npc, long now)
		{
			this((SideQuestDef) null, now);
			_couponErrand = true;
			_coupon = ex;
			_couponNpc = npc;
		}

		private boolean couponTimeout(Player player, long now)
		{
			if ((now - _lastProgressMs) <= NO_PROGRESS_MS)
			{
				return true;
			}
			_couponRetryAfter.put(player.getObjectId(), now + RETRY_AFTER_GIVE_UP_MS);
			LOGGER.info("Phantoms: " + player.getName() + " could not finish weapon coupon exchange; retrying later.");
			return false;
		}

		private boolean thinkCoupons(Player player, long now)
		{
			final PhantomWeaponCoupons.Exchange ex = PhantomWeaponCoupons.pending(player);
			if (ex == null)
			{
				return false;
			}
			if ((ex != _coupon) || (_couponNpc == null) || _couponNpc.isDead() || !_couponNpc.isSpawned() || !PhantomWeaponCoupons.npcAllowed(ex, _couponNpc.getId()))
			{
				if (ex != _coupon)
				{
					_lastProgressMs = now;
				}
				_coupon = ex;
				_couponNpc = PhantomWeaponCoupons.findNpc(player, ex);
				_couponBestDist = Double.MAX_VALUE;
				_walker.clear();
				_walkDest = null;
				if (_couponNpc == null)
				{
					_couponRetryAfter.put(player.getObjectId(), now + 5 * 60_000L);
					return false;
				}
			}
			final Npc npc = _couponNpc;
			final double dist = player.calculateDistance2D(npc);
			if (dist < (_couponBestDist - 300))
			{
				_couponBestDist = dist;
				_lastProgressMs = now;
			}
			if ((dist > NPC_INTERACT_DIST) || (Math.abs(player.getZ() - npc.getZ()) > 200))
			{
				travelTo(player, PhantomWorld.standNear(npc.getLocation()), false, now);
				return couponTimeout(player, now);
			}
			_walker.clear();
			face(player, npc);
			if (player.isSitting())
			{
				player.standUp();
				return couponTimeout(player, now);
			}
			if (!npc.canInteract(player))
			{
				// A big height difference should not hold the phantom: step closer.
				if (dist > 60)
				{
					travelTo(player, npc.getLocation(), false, now);
				}
				return couponTimeout(player, now);
			}
			if (!PhantomWeaponCoupons.visit(player, npc, ex))
			{
				_couponRetryAfter.put(player.getObjectId(), now + RETRY_AFTER_GIVE_UP_MS);
				LOGGER.info("Phantoms: " + player.getName() + " did not exchange weapon coupon " + ex.coupon() + " at NPC " + npc.getId() + "; retrying later.");
				return false;
			}
			_lastProgressMs = now;
			// Continue with another coupon (for example traveller and shadow coupons after the first transfer).
			return PhantomWeaponCoupons.pending(player) != null;
		}

		@Override
		public boolean survivesDeath()
		{
			return true;
		}
		
		@Override
		public String name()
		{
			return _couponErrand ? "weapon_coupons" : "side_quest:" + _def.questName();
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
				_currentTarget = null;
				return true;
			}
			if (_couponErrand ? !PhantomWeaponCoupons.enabled(_coupon) : !PhantomSideQuestData.enabled(_def))
			{
				return false;
			}
			if (_walker == null)
			{
				_walker = new PhantomWalker(player);
			}
			// A class quest that became due (e.g. lv19) has priority: pause the side quest, it is resumed later if still started.
			if (PhantomClassQuestEngine.getInstance().needsClassQuest(player))
			{
				return false;
			}
			if (_gkTeleportDest != null)
			{
				return advanceGatekeeperStep(player, now);
			}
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
			
			if (_couponErrand)
			{
				return thinkCoupons(player, now);
			}
			final Quest quest = quest(_def);
			if (quest == null)
			{
				return false;
			}
			final QuestState st = player.getQuestState(quest.getName());
			final boolean started = (st != null) && st.isStarted();
			
			// Progress tracking (cond, state and quest items).
			final String key = progressKey(player, st);
			if (!key.equals(_lastKey))
			{
				_lastKey = key;
				_clickedEvents.clear();
				_lastProgressMs = now;
			}
			if ((_currentTarget != null) && _currentTarget.isDead())
			{
				_currentTarget = null;
			}
			
			if (!started)
			{
				if (_def.kind() == Kind.ADENA)
				{
					// Q00324 exits (repeatable) on turn-in; between rounds the quest is not started.
					if (_turnIns >= PhantomConfig.SIDE_QUEST_ADENA_TURNINS_PER_SESSION)
					{
						return false;
					}
					if (!PhantomSideQuestData.eligible(_def, player.getRace(), player.getPlayerClass(), player.getLevel(), false))
					{
						return false;
					}
				}
				else if ((st != null) && st.isCompleted())
				{
					finishShotQuest(player);
					return nextShotQuestOrEnd(player, now);
				}
				else if (isDone(player, _def))
				{
					return nextShotQuestOrEnd(player, now);
				}
				else if (!PhantomSideQuestData.eligible(_def, player.getRace(), player.getPlayerClass(), player.getLevel(), false) && (st == null))
				{
					return false;
				}
				// Walk to the start NPC and accept through the real dialog.
				return talkTo(player, quest, _def.startNpcId(), now, true);
			}
			
			final QuestStep step = PhantomSideQuestData.stepFor(player, _def.questId(), st.getCond());
			if (step == null)
			{
				LOGGER.warning("Phantoms: side quest " + _def.questId() + " cond " + st.getCond() + ": no step matches; ending side quest.");
				return false;
			}
			boolean keep;
			if (step.talk())
			{
				keep = talkTo(player, quest, step.targetId(), now, false);
			}
			else
			{
				keep = hunt(player, step, now);
			}
			if (!keep)
			{
				return false;
			}
			if ((now - _lastProgressMs) > NO_PROGRESS_MS)
			{
				_gaveUp = true;
				gaveUp.incrementAndGet();
				_retryAfter.put(player.getObjectId(), now + RETRY_AFTER_GIVE_UP_MS);
				player.getVariables().set(VAR_ADENA_ACTIVE, false);
				LOGGER.info("Phantoms: " + player.getName() + " made no progress in side quest " + _def.questName() + " for " + (NO_PROGRESS_MS / 1000) + "s; back to leveling.");
				return false;
			}
			return true;
		}
		
		private void finishShotQuest(Player player)
		{
			if (!player.getVariables().getBoolean(VAR_DONE + _def.questId(), false))
			{
				player.getVariables().set(VAR_DONE + _def.questId(), true);
				shotQuestsDone.incrementAndGet();
				LOGGER.info("Phantoms: " + player.getName() + " finished side quest " + _def.questName() + ".");
			}
		}
		
		/** After a one-time shot quest, chain the next due shot quest (e.g. lv6 done and already lv10), otherwise end. */
		private boolean nextShotQuestOrEnd(Player player, long now)
		{
			restoreWeapon(player);
			final int next = chooseQuest(player, now);
			if ((next != 0) && (next != _def.questId()))
			{
				final SideQuestDef nd = PhantomSideQuestData.get(next);
				if (nd.kind() != Kind.ADENA)
				{
					_def = nd;
					_lastKey = "";
					_clickedEvents.clear();
					_lastProgressMs = now;
					return true;
				}
			}
			return false;
		}
		
		private String progressKey(Player player, QuestState st)
		{
			final StringBuilder sb = new StringBuilder();
			sb.append(_def.questId()).append(':').append((st == null) ? -1 : st.getState()).append(':').append((st == null) ? 0 : st.getCond()).append(':').append(player.getAdena());
			for (Item item : player.getInventory().getItems())
			{
				if ((item != null) && item.isQuestItem())
				{
					sb.append(':').append(item.getId()).append('x').append(item.getCount());
				}
			}
			return sb.toString();
		}
		
		private boolean talkTo(Player player, Quest quest, int npcId, long now, boolean starting)
		{
			final Npc npc = findClosestSpawnedNpc(player, npcId);
			if (npc == null)
			{
				return true;
			}
			if (player.calculateDistance2D(npc) > NPC_INTERACT_DIST)
			{
				return travelTo(player, PhantomWorld.standNear(npc.getLocation()), false, now);
			}
			_walker.clear();
			face(player, npc);
			final long adenaBefore = player.getAdena();
			final boolean wasStarted = isStarted(player, _def);
			interact(player, quest, npc);
			final QuestState after = player.getQuestState(quest.getName());
			final boolean startedNow = (after != null) && after.isStarted();
			if (!wasStarted && startedNow)
			{
				questsStarted.incrementAndGet();
				LOGGER.info("Phantoms: " + player.getName() + " started real side quest " + _def.questName() + " at NPC " + npc.getId() + ".");
			}
			if (_def.kind() == Kind.ADENA)
			{
				final long gained = player.getAdena() - adenaBefore;
				if (wasStarted && (gained > 0))
				{
					_turnIns++;
					adenaTurnIns.incrementAndGet();
					adenaEarned.addAndGet(gained);
					LOGGER.info("Phantoms: " + player.getName() + " turned in " + _def.questName() + " for " + gained + " adena (" + _turnIns + "/" + PhantomConfig.SIDE_QUEST_ADENA_TURNINS_PER_SESSION + " this session).");
					if (_turnIns >= PhantomConfig.SIDE_QUEST_ADENA_TURNINS_PER_SESSION)
					{
						return false;
					}
				}
			}
			else if (wasStarted && !startedNow)
			{
				// lv6 quests stay started after a turn-in; lv9-12 quests exit as completed.
				if ((after != null) && after.isCompleted())
				{
					if (_def.kind() == Kind.ADENA_ONCE)
					{
						adenaTurnIns.incrementAndGet();
						adenaEarned.addAndGet(player.getAdena() - adenaBefore);
						LOGGER.info("Phantoms: " + player.getName() + " turned in " + _def.questName() + " for " + (player.getAdena() - adenaBefore) + " adena.");
					}
					finishShotQuest(player);
					return nextShotQuestOrEnd(player, now);
				}
			}
			if ((_def.kind() == Kind.SHOTS_LV6) && wasStarted && (player.getAdena() > adenaBefore))
			{
				// First turn-in paid the newbie shot pack (and some adena): done, like a player who came for the shots.
				finishShotQuest(player);
				return nextShotQuestOrEnd(player, now);
			}
			return true;
		}
		
		private void interact(Player player, Quest quest, Npc npc)
		{
			final String before = progressKey(player, player.getQuestState(quest.getName()));
			String res = quest.onTalk(npc, player);
			for (int hop = 0; hop < 8; hop++)
			{
				if ((res == null) || res.isEmpty())
				{
					break;
				}
				final String html = (res.endsWith(".htm") || res.endsWith(".html")) ? quest.getHtm(player, res) : res;
				String nextEvent = null;
				for (String ev : extractQuestEvents(html, _def.questName(), _def.quitEvents()))
				{
					final String clickKey = npc.getId() + "|" + ev;
					if (!_clickedEvents.contains(clickKey))
					{
						nextEvent = ev;
						_clickedEvents.add(clickKey);
						break;
					}
				}
				if (nextEvent == null)
				{
					break;
				}
				res = quest.onEvent(nextEvent, npc, player);
				if (!progressKey(player, player.getQuestState(quest.getName())).equals(before))
				{
					break;
				}
			}
		}
		
		private boolean hunt(Player player, QuestStep step, long now)
		{
			Monster mob = null;
			if ((_currentTarget != null) && !_currentTarget.isDead() && _currentTarget.isSpawned() && contains(step.targetIds(), _currentTarget.getId()))
			{
				mob = _currentTarget;
			}
			for (int id : step.targetIds())
			{
				if (mob != null)
				{
					break;
				}
				mob = findMonster(player, id);
			}
			if (mob == null)
			{
				return true;
			}
			// Same pre-pull gate as class quests and normal hunts: buffs, shots and potions; restock (sell loot) when broke.
			// Combat flag stays set between kills; only defence against a mob attacking us skips the gate.
			if (org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.gateAppliesToAttack(mob.getTarget() == player, mob.isAttackingNow()))
			{
				final org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine buffs = org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.getInstance();
				if (buffs.checkBeforePull(player) != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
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
								return travelTo(player, PhantomWorld.standNear(guide.getLocation()), false, now);
							}
							buffs.requestNewbieSupport(player, guide);
							return true;
						}
						final String town = PhantomWorld.nearestTown(player.getRace(), player.getLevel(), player.getX(), player.getY());
						final Location gp = PhantomWorld.closest(town, PhantomWorld.Poi.GUIDE, player.getX(), player.getY());
						if (gp != null)
						{
							return travelTo(player, PhantomWorld.standNear(gp), false, now);
						}
					}
					final var block = buffs.checkBeforePull(player);
					if ((block == org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.SHOTS) || (block == org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.POTIONS))
					{
						org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(player, false);
						if (buffs.checkBeforePull(player) != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
						{
							PhantomGear.sellLoot(player, false);
							org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(player, false);
						}
					}
					if (buffs.checkBeforePull(player) != org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.PullBlock.NONE)
					{
						return true;
					}
				}
			}
			equipQuestWeapon(player);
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
		
		/** Q00104: the mirrors only bind a spirit while Gallint's Oak Wand is equipped in the right hand. */
		private void equipQuestWeapon(Player player)
		{
			for (int id : _def.questWeaponIds())
			{
				final Item w = player.getInventory().getItemByItemId(id);
				if ((w != null) && w.isEquipable())
				{
					if (!w.isEquipped())
					{
						final Item cur = player.getActiveWeaponInstance();
						if ((cur != null) && (_savedWeaponObjectId == 0))
						{
							_savedWeaponObjectId = cur.getObjectId();
						}
						player.getInventory().equipItem(w);
						player.broadcastUserInfo();
					}
					return;
				}
			}
		}
		
		private void restoreWeapon(Player player)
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
		
		private boolean travelTo(Player player, Location dest, boolean huntingZone, long now)
		{
			if (dest == null)
			{
				return true;
			}
			final double dist = player.calculateDistance2D(dest);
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
				final int fee = PhantomClassQuestEngine.computeGatekeeperFee(player.getLevel(), dist);
				if ((gkTarget != null) && ((Math.hypot(gkTarget.getX() - dest.getX(), gkTarget.getY() - dest.getY()) + 2000) < dist) && ((fee == 0) || (player.getAdena() >= fee)))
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
			final int fee = PhantomClassQuestEngine.computeGatekeeperFee(player.getLevel(), player.calculateDistance2D(to));
			if ((fee > 0) && !PhantomEconomy.pay(player, fee))
			{
				return true;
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
				restoreWeapon(p);
				if (!_couponErrand && (_def.kind() == Kind.ADENA) && !PhantomClassQuestEngine.getInstance().needsClassQuest(p))
				{
					// Session over (turn-in budget, level out of window, gave up): cooldown starts now.
					p.getVariables().set(VAR_ADENA_ACTIVE, false);
					p.getVariables().set(VAR_ADENA_LAST_MS, System.currentTimeMillis());
					p.getVariables().set(VAR_ADENA_LAST_LEVEL, p.getLevel());
				}
			}
			if (_walker != null)
			{
				_walker.clear();
			}
		}
	}
	
	public static PhantomSideQuestEngine getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomSideQuestEngine INSTANCE = new PhantomSideQuestEngine();
	}
}
