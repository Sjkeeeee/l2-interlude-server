package org.l2jmobius.gameserver.custom.phantom.world;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntToLongFunction;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootRoutine;
import org.l2jmobius.gameserver.custom.phantom.PhantomNpcShops;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestData.SideQuestDef;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;

/**
 * Town-trip turn-ins for the items the Dot loot decisions keep for quests.
 * Source: dist/game/data/scripts/quests/Qxxxxx_*.java and the dialog pages next to them.
 * Only the real quest scripts take items and give rewards.
 */
public final class PhantomQuestTurnIns
{
	private static final Logger LOGGER = Logger.getLogger(PhantomQuestTurnIns.class.getName());
	public static final int TOWN_RADIUS = 9000;
	public static final int INTERACT_RANGE = 250;

	/** start = dialog events from the first offer to accepting the quest, in order. */
	public record Def(int id, String name, int npc, int minLevel, Race race, int[] items, int required, boolean conditional, List<String> start)
	{
	}

	private static Def d(int id, String name, int npc, int level, Race race, int required, boolean conditional, String[] start, int... items)
	{
		final List<String> path = new ArrayList<>();
		for (String s : start)
		{
			path.add(npc + "-" + s + ".htm");
		}
		return new Def(id, name, npc, level, race, items, required, conditional, List.copyOf(path));
	}

	public static final List<Def> DEFS = List.of(
		d(260, "Q00260_OrcHunting", 30221, 6, Race.ELF, 1, false, new String[] { "03" }, 1114, 1115),
		d(261, "Q00261_CollectorsDream", 30222, 15, null, 8, true, new String[] { "03" }, 1087),
		d(262, "Q00262_TradeWithTheIvoryTower", 30137, 8, null, 10, false, new String[] { "03" }, 707),
		d(303, "Q00303_CollectArrowheads", 30029, 10, null, 10, true, new String[] { "03" }, 963),
		d(313, "Q00313_CollectSpores", 30150, 8, null, 10, true, new String[] { "04", "05" }, 1118),
		d(320, "Q00320_BonesTellTheFuture", 30359, 10, Race.DARK_ELF, 10, true, new String[] { "04" }, 809),
		d(324, "Q00324_SweetestVenom", 30351, 18, null, 10, true, new String[] { "04" }, 1077),
		d(326, "Q00326_VanquishRemnants", 30435, 21, null, 1, false, new String[] { "03" }, 1359, 1360, 1361),
		d(328, "Q00328_SenseForBusiness", 30436, 21, null, 1, false, new String[] { "03" }, 1366, 1347, 1348),
		d(329, "Q00329_CuriosityOfADwarf", 30437, 33, null, 1, false, new String[] { "03" }, 1346, 1365),
		d(331, "Q00331_ArrowOfVengeance", 30125, 32, null, 1, false, new String[] { "03" }, 1452, 1453, 1454),
		d(338, "Q00338_AlligatorHunter", 30892, 40, null, 1, false, new String[] { "02" }, 4337),
		d(341, "Q00341_HuntingForWildBeasts", 30078, 20, null, 20, false, new String[] { "01a", "02" }, 4259),
		d(355, "Q00355_FamilyHonor", 30181, 36, null, 1, false, new String[] { "1", "2" }, 4252),
		d(356, "Q00356_DigUpTheSeaOfSpores", 30717, 43, null, 50, true, new String[] { "03", "04", "05", "06" }, 5866, 5865),
		d(357, "Q00357_WarehouseKeepersAmbition", 30686, 47, null, 1, false, new String[] { "1", "2" }, 5867),
		// Coleman pays only when there is at least one Supply Item; the other documents are handed over with it.
		d(360, "Q00360_PlunderTheirSupplies", 30873, 52, null, 1, false, new String[] { "1", "2" }, 5872));

	private PhantomQuestTurnIns()
	{
	}

	public static Def get(int id)
	{
		for (Def d : DEFS)
		{
			if (d.id() == id)
			{
				return d;
			}
		}
		return null;
	}

	public static boolean ready(Def d, IntToLongFunction count)
	{
		if (d == null)
		{
			return false;
		}
		if (d.id() == 356)
		{
			return (count.applyAsLong(5866) >= 50) || (count.applyAsLong(5865) >= 50);
		}
		long sum = 0;
		for (int item : d.items())
		{
			sum += count.applyAsLong(item);
		}
		return sum >= d.required();
	}

	public static boolean eligible(Def d, int level, Race race)
	{
		return (d != null) && (level >= d.minLevel()) && ((d.race() == null) || (d.race() == race));
	}

	private static String townAt(int x, int y, int radius)
	{
		String best = null;
		double bestD = Double.MAX_VALUE;
		for (Map.Entry<String, Location> e : PhantomConfig.TOWNS.entrySet())
		{
			final double dist = Math.hypot(e.getValue().getX() - x, e.getValue().getY() - y);
			if (dist < bestD)
			{
				bestD = dist;
				best = e.getKey();
			}
		}
		return bestD <= radius ? best : null;
	}

	/** Both positions are in the same town. Giran and Aden have quest NPCs up to about 6500 from the town centre. */
	public static boolean sameTown(int px, int py, int nx, int ny)
	{
		final String a = townAt(px, py, TOWN_RADIUS + 1000);
		final String b = townAt(nx, ny, TOWN_RADIUS);
		return (a != null) && a.equals(b);
	}

	private static Quest quest(Def d)
	{
		return ScriptManager.getInstance().getQuest(d.id());
	}

	private static boolean known(Def d)
	{
		if (!PhantomLootRoutine.decisionsEnabled())
		{
			return false;
		}
		for (int item : d.items())
		{
			final PhantomLootKb.LootRule r = PhantomLootKb.getInstance().rule(item);
			if ((r != null) && (r.decision() == PhantomLootKb.Decision.QUEST_TURNIN) && r.questIds().contains(d.id()))
			{
				return true;
			}
		}
		return false;
	}

	public static boolean isTurnInItem(int itemId)
	{
		if (!PhantomLootRoutine.decisionsEnabled())
		{
			return false;
		}
		final PhantomLootKb.LootRule r = PhantomLootKb.getInstance().rule(itemId);
		return (r != null) && (r.decision() == PhantomLootKb.Decision.QUEST_TURNIN);
	}

	private static boolean started(QuestState st)
	{
		return (st != null) && st.isStarted();
	}

	private static boolean playerReady(Player p, Def d)
	{
		return ready(d, item -> PhantomEconomy.count(p, item));
	}

	private static boolean canStart(Player p, Def d, boolean hasItems)
	{
		if (!eligible(d, p.getLevel(), p.getRace()))
		{
			return false;
		}
		if (hasItems)
		{
			return true; // hand over what is already kept, at the quest's own NPC
		}
		if (p.getLevel() > (d.minLevel() + 14))
		{
			return false;
		}
		final SideQuestDef side = PhantomSideQuestData.get(d.id());
		if (side != null)
		{
			if (!PhantomSideQuestData.enabled(side))
			{
				return false;
			}
			if ((d.id() == 260) && PhantomSideQuestEngine.isDone(p, side))
			{
				return p.getLevel() <= (d.minLevel() + 14);
			}
			return PhantomSideQuestData.eligible(side, p.getRace(), p.getPlayerClass(), p.getLevel(), false);
		}
		return true;
	}

	public static Npc liveNpc(Player p, int npcId)
	{
		Npc best = null;
		double bestD = Double.MAX_VALUE;
		final List<Npc> candidates = new ArrayList<>(World.getVisibleObjectsInRange(p, Npc.class, 2500));
		final var spawns = SpawnTable.getInstance().getSpawns(npcId);
		if (spawns != null)
		{
			for (Spawn s : spawns)
			{
				if (s.getLastSpawn() != null)
				{
					candidates.add(s.getLastSpawn());
				}
			}
		}
		for (Npc n : candidates)
		{
			if ((n == null) || (n.getId() != npcId) || n.isDead() || !n.isSpawned() || (n.getInstanceId() != p.getInstanceId()))
			{
				continue;
			}
			final double dist = p.calculateDistance3D(n);
			if (dist < bestD)
			{
				best = n;
				bestD = dist;
			}
		}
		return best;
	}

	private static PhantomNpcShops.SpawnPoint target(Player p, Def d)
	{
		PhantomNpcShops.SpawnPoint best = null;
		double bestD = Double.MAX_VALUE;
		for (PhantomNpcShops.SpawnPoint s : PhantomNpcShops.spawnsOf(d.npc()))
		{
			if (!sameTown(p.getX(), p.getY(), s.x(), s.y()))
			{
				continue;
			}
			final double dist = Math.hypot(p.getX() - s.x(), p.getY() - s.y());
			if (dist < bestD)
			{
				best = s;
				bestD = dist;
			}
		}
		return best;
	}

	public record Visit(int questId, PhantomNpcShops.SpawnPoint npc)
	{
	}

	/** Every ready turn-in whose NPC is in this town, plus at most one new quest because most items drop only after accepting it. */
	public static List<Visit> plan(Player p)
	{
		final List<Visit> out = new ArrayList<>();
		if ((p == null) || p.isDead() || !PhantomLootRoutine.decisionsEnabled())
		{
			return out;
		}
		Def newQuest = null;
		PhantomNpcShops.SpawnPoint newTarget = null;
		int active = 0;
		for (Def d : DEFS)
		{
			if (!known(d))
			{
				continue;
			}
			final Quest q = quest(d);
			if (q == null)
			{
				continue;
			}
			final QuestState st = p.getQuestState(q.getName());
			// Old repeatable quests stay started; only quests still fitting the level count against the limit for new ones.
			if (started(st) && (p.getLevel() <= (d.minLevel() + 14)))
			{
				active++;
			}
			final PhantomNpcShops.SpawnPoint t = target(p, d);
			if (t == null)
			{
				continue;
			}
			if ((st != null) && st.isCompleted())
			{
				continue;
			}
			if (playerReady(p, d) && (started(st) || canStart(p, d, true)))
			{
				out.add(new Visit(d.id(), t));
			}
			else if (!started(st) && canStart(p, d, false))
			{
				if ((newQuest == null) || (d.minLevel() > newQuest.minLevel()))
				{
					newQuest = d;
					newTarget = t;
				}
			}
		}
		if ((newQuest != null) && (active < 3))
		{
			out.add(new Visit(newQuest.id(), newTarget));
		}
		return out;
	}

	private static String html(Quest q, Player p, String res)
	{
		if ((res == null) || res.isEmpty())
		{
			return "";
		}
		if (!res.endsWith(".htm") && !res.endsWith(".html"))
		{
			return res;
		}
		final String cached = q.getHtm(p, res);
		if (cached != null)
		{
			return cached;
		}
		for (String root : new String[] { "./data/scripts/quests", "L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/quests" })
		{
			final Path f = Paths.get(root, q.getName(), res);
			if (Files.isRegularFile(f))
			{
				try
				{
					return Files.readString(f, StandardCharsets.UTF_8);
				}
				catch (Exception e)
				{
					return "";
				}
			}
		}
		return "";
	}

	public static boolean offered(String html, Def d, String event)
	{
		return PhantomSideQuestEngine.extractQuestEvents(html, d.name(), new int[0]).contains(event);
	}

	private static void accept(Player p, Def d, Quest q, Npc npc)
	{
		String page = html(q, p, q.onTalk(npc, p));
		for (String event : d.start())
		{
			if (!offered(page, d, event))
			{
				return;
			}
			page = html(q, p, q.onEvent(event, npc, p));
			if (started(p.getQuestState(q.getName())))
			{
				LOGGER.info("Phantoms: " + p.getName() + " started quest " + d.name() + " at NPC " + npc.getId() + " during the town trip.");
				return;
			}
		}
	}

	/** Items kept before the quest was accepted: set the same condition the quest's kill handler sets for that count. */
	private static void syncCondition(Player p, Def d, QuestState st)
	{
		if (!d.conditional() || !started(st) || !playerReady(p, d))
		{
			return;
		}
		if (d.id() == 356)
		{
			final int full = (PhantomEconomy.count(p, 5866) >= 50 ? 1 : 0) + (PhantomEconomy.count(p, 5865) >= 50 ? 1 : 0);
			final int want = full + 1;
			if (st.getCond() < want)
			{
				st.setCond(want, false);
			}
		}
		else if (st.getCond() == 1)
		{
			st.setCond(2, false);
		}
	}

	private static String turnInEvent(Player p, Def d, QuestState st, String page)
	{
		final List<String> wanted = new ArrayList<>();
		switch (d.id())
		{
			case 338 -> wanted.add("30892-05.htm");
			case 355 -> wanted.add("30181-4b.htm");
			case 356 ->
			{
				if (st.getCond() == 3)
				{
					wanted.add("30717-15.htm");
				}
				else if (PhantomEconomy.count(p, 5866) >= 50)
				{
					wanted.add("30717-12.htm");
				}
				else
				{
					wanted.add("30717-13.htm");
				}
			}
			case 357 -> wanted.add("30686-7.htm");
			default ->
			{
			}
		}
		for (String e : wanted)
		{
			if (offered(page, d, e))
			{
				return e;
			}
		}
		return null;
	}

	/** @return true if items were handed in. Far away, or NPC in another town: nothing changes. */
	public static boolean visit(Player p, int questId)
	{
		final Def d = get(questId);
		if ((p == null) || (d == null) || p.isDead() || !known(d))
		{
			return false;
		}
		final Quest q = quest(d);
		final Npc npc = liveNpc(p, d.npc());
		if ((q == null) || (npc == null) || (p.calculateDistance3D(npc) > INTERACT_RANGE) || !sameTown(p.getX(), p.getY(), npc.getX(), npc.getY()))
		{
			return false;
		}
		try
		{
			QuestState st = p.getQuestState(q.getName());
			if ((st != null) && st.isCompleted())
			{
				return false;
			}
			final boolean isReady = playerReady(p, d);
			final SideQuestDef side = PhantomSideQuestData.get(d.id());
			final boolean useSide = (side != null) && PhantomSideQuestData.enabled(side);
			if (!started(st))
			{
				if (!isReady && !canStart(p, d, false))
				{
					return false;
				}
				if (!canStart(p, d, isReady))
				{
					return false;
				}
				if (useSide)
				{
					PhantomSideQuestEngine.getInstance().townInteract(p, side, q, npc);
				}
				else
				{
					accept(p, d, q, npc);
				}
				st = p.getQuestState(q.getName());
				if (!started(st))
				{
					return false;
				}
			}
			if (!playerReady(p, d))
			{
				return false;
			}
			syncCondition(p, d, st);
			final long before = total(p, d);
			final long adena = p.getAdena();
			if (useSide)
			{
				PhantomSideQuestEngine.getInstance().townInteract(p, side, q, npc);
			}
			else
			{
				final String page = html(q, p, q.onTalk(npc, p));
				st = p.getQuestState(q.getName());
				if (started(st) && (total(p, d) == before))
				{
					final String ev = turnInEvent(p, d, st, page);
					if (ev != null)
					{
						final String next = html(q, p, q.onEvent(ev, npc, p));
						if (ev.equals("30717-15.htm") && offered(next, d, "30717-16.htm"))
						{
							q.onEvent("30717-16.htm", npc, p);
						}
					}
				}
			}
			final boolean handed = total(p, d) < before;
			if (handed)
			{
				LOGGER.info("Phantoms: " + p.getName() + " handed in " + d.name() + " at NPC " + npc.getId() + " (+" + (p.getAdena() - adena) + " adena).");
				if ((d.id() == 260) && (side != null) && ((p.getLevel() > side.maxLevel()) || (p.getVariables().getInt(org.l2jmobius.gameserver.mechanics.variables.PlayerVariables.NEWBIE_SHOTS_RECEIVED, 0) >= 1)))
				{
					PhantomSideQuestEngine.markTownTurnInDone(p, side);
				}
				// Some quests end on turn-in: take it again while still the right level, as a player farming that quest would.
				st = p.getQuestState(q.getName());
				if (!started(st) && ((st == null) || !st.isCompleted()) && canStart(p, d, false))
				{
					if (useSide)
					{
						PhantomSideQuestEngine.getInstance().townInteract(p, side, q, npc);
					}
					else
					{
						accept(p, d, q, npc);
					}
				}
			}
			return handed;
		}
		catch (RuntimeException e)
		{
			LOGGER.warning("Phantoms: quest visit " + d.name() + " failed for " + p.getName() + ": " + e);
			return false;
		}
	}

	private static long total(Player p, Def d)
	{
		long n = 0;
		for (int item : d.items())
		{
			n += PhantomEconomy.count(p, item);
		}
		return n;
	}

	/** While standing at another NPC: hand in ready items to any quest NPC within reach. */
	public static void turnInNearby(Player p)
	{
		if ((p == null) || p.isDead() || !PhantomLootRoutine.decisionsEnabled())
		{
			return;
		}
		for (Def d : DEFS)
		{
			if (playerReady(p, d) && known(d))
			{
				final Npc npc = liveNpc(p, d.npc());
				if ((npc != null) && (p.calculateDistance3D(npc) <= INTERACT_RANGE))
				{
					visit(p, d.id());
				}
			}
		}
	}
}
