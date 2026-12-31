import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb;
import org.l2jmobius.gameserver.custom.phantom.PhantomLootKb.Decision;
import org.l2jmobius.gameserver.custom.phantom.PhantomNpcShops;
import org.l2jmobius.gameserver.custom.phantom.PhantomTownRoute;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomQuestTurnIns.Def;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestEngine;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;

/** Offline checks: kept quest items are handed in at the real quest NPC in the same town, and enchant scrolls join the shopping plan. */
public class PhantomQuestTurnInsTest
{
	private static int passed;
	private static int failed;

	private static void check(String name, boolean condition)
	{
		if (condition)
		{
			passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			failed++;
			System.err.println("  [FAIL] " + name);
		}
	}

	public static void main(String[] args) throws Exception
	{
		Path root = Path.of("L2J_Mobius_CT_0_Interlude");
		if (!Files.isDirectory(root))
		{
			root = Path.of(".");
		}
		final Path game = root.resolve("dist/game");
		PhantomConfig.LOOT_ROUTINE_ENABLED = true;
		final PhantomLootKb kb = new PhantomLootKb();
		kb.load(game.resolve("config/phantom/kb/loot"));

		final Map<String, Location> oldTowns = new HashMap<>(PhantomConfig.TOWNS);
		PhantomConfig.TOWNS.clear();
		final List<String> ini = Files.readAllLines(game.resolve("config/Custom/Phantom.ini"));
		final StringBuilder towns = new StringBuilder();
		for (int i = 0; i < ini.size(); i++)
		{
			if (ini.get(i).startsWith("Towns ="))
			{
				String line = ini.get(i).substring("Towns =".length());
				while (line.endsWith("\\"))
				{
					towns.append(line, 0, line.length() - 1);
					line = ini.get(++i);
				}
				towns.append(line);
				break;
			}
		}
		for (String t : towns.toString().split(";"))
		{
			final String[] kv = t.trim().split("=");
			if (kv.length == 2)
			{
				final String[] c = kv[1].split(",");
				PhantomConfig.TOWNS.put(kv[0].trim(), new Location(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2])));
			}
		}

		final Set<Integer> coveredItems = new HashSet<>();
		for (Def d : PhantomQuestTurnIns.DEFS)
		{
			final Path dir = game.resolve("data/scripts/quests").resolve(d.name());
			final Path script = dir.resolve(d.name() + ".java");
			final boolean exists = Files.isRegularFile(script);
			final String src = exists ? Files.readString(script) : "";
			boolean items = true;
			for (int item : d.items())
			{
				final PhantomLootKb.LootRule r = kb.rule(item);
				items &= (r != null) && (r.decision() == Decision.QUEST_TURNIN) && r.questIds().contains(d.id());
				items &= src.contains("= " + item + ";");
				coveredItems.add(item);
			}
			boolean npc = false;
			for (PhantomNpcShops.SpawnPoint p : PhantomNpcShops.spawnsOf(d.npc()))
			{
				npc |= p.npcId() == d.npc();
			}
			check("Q" + d.id() + " matches its script, loot rules and NPC spawn", exists && src.contains("super(" + d.id() + ",") && items && npc && src.contains(String.valueOf(d.npc())) && src.contains("< " + d.minLevel()));

			// Follow the offered dialog links: every start event must appear on some initial page or on the page of the previous event.
			boolean chain = true;
			try (Stream<Path> files = Files.list(dir))
			{
				final List<Path> pages = files.filter(f -> f.toString().endsWith(".htm")).toList();
				boolean first = false;
				for (Path page : pages)
				{
					first |= PhantomQuestTurnIns.offered(Files.readString(page), d, d.start().get(0));
				}
				chain = first;
				for (int i = 0; i < d.start().size(); i++)
				{
					final String ev = d.start().get(i);
					if (i == d.start().size() - 1)
					{
						// Earlier dialog steps are returned unchanged by the script's default branch.
						chain &= src.contains("\"" + ev + "\"");
					}
					if (i > 0)
					{
						final Path prev = dir.resolve(d.start().get(i - 1));
						chain &= Files.isRegularFile(prev) && PhantomQuestTurnIns.offered(Files.readString(prev), d, ev);
					}
				}
			}
			chain &= src.contains("st.startQuest()");
			check("Q" + d.id() + " acceptance follows the NPC dialog", chain);

			final Map<Integer, Long> counts = new HashMap<>();
			final boolean empty = PhantomQuestTurnIns.ready(d, id -> counts.getOrDefault(id, 0L));
			counts.put(d.items()[0], (long) d.required());
			final boolean full = PhantomQuestTurnIns.ready(d, id -> counts.getOrDefault(id, 0L));
			counts.put(d.items()[0], (long) d.required() - 1);
			final boolean shortOf = PhantomQuestTurnIns.ready(d, id -> counts.getOrDefault(id, 0L));
			check("Q" + d.id() + " turns in only when enough items are collected", !empty && full && !shortOf);
		}

		boolean all = true;
		for (int id : new int[] { 1114, 1115, 1087, 707, 963, 1118, 809, 1077, 1359, 1360, 1361, 1366, 1347, 1348, 1346, 1365, 1452, 1453, 1454, 4337, 4259, 4252, 5865, 5866, 5867, 5872 })
		{
			all &= coveredItems.contains(id);
		}
		check("every collectible turn-in item has a quest NPC", all);

		final Def orc = PhantomQuestTurnIns.get(260);
		check("Q260 needs an elf of level 6+", PhantomQuestTurnIns.eligible(orc, 6, Race.ELF) && !PhantomQuestTurnIns.eligible(orc, 5, Race.ELF) && !PhantomQuestTurnIns.eligible(orc, 20, Race.HUMAN));

		final String[][] events = {
			{ "338", "30892-03.htm", "30892-05.htm" },
			{ "355", "30181-3a.htm", "30181-4b.htm" },
			{ "356", "30717-08.htm", "30717-12.htm" },
			{ "356", "30717-09.htm", "30717-13.htm" },
			{ "356", "30717-10.htm", "30717-15.htm" },
			{ "356", "30717-15.htm", "30717-16.htm" },
			{ "357", "30686-6.htm", "30686-7.htm" }
		};
		for (String[] e : events)
		{
			final Def d = PhantomQuestTurnIns.get(Integer.parseInt(e[0]));
			final String page = Files.readString(game.resolve("data/scripts/quests").resolve(d.name()).resolve(e[1]));
			check("Q" + d.id() + " turn-in event " + e[2] + " is offered", PhantomQuestTurnIns.offered(page, d, e[2]));
		}
		final Def gaud = PhantomQuestTurnIns.get(326);
		check("quit link is not chosen", !PhantomSideQuestEngine.extractQuestEvents(Files.readString(game.resolve("data/scripts/quests").resolve(gaud.name()).resolve("30435-05.htm")), gaud.name(), new int[0]).contains("30435-07.htm"));

		check("Gludin quest NPC is in Gludin", PhantomQuestTurnIns.sameTown(-80826, 149775, -79705, 155131));
		check("Giran and Aden outskirts quest NPCs count as their towns", PhantomQuestTurnIns.sameTown(83400, 147943, 83705, 141439) && PhantomQuestTurnIns.sameTown(146705, 25840, 147727, 32126));
		check("quest NPC in another town is not visited", !PhantomQuestTurnIns.sameTown(83400, 147943, -79705, 155131));
		check("NPC outside the configured towns waits", !PhantomQuestTurnIns.sameTown(15671, 142994, 16970, 170391) && !PhantomQuestTurnIns.sameTown(-16832, 210256, -16832, 210256));

		// Enchant scrolls: add the seller before the trainer even when the three normal buy stops are used up.
		final int gx = 83400;
		final int gy = 147943;
		final List<PhantomTownRoute.Stop> stops = new ArrayList<>();
		stops.add(new PhantomTownRoute.Stop(PhantomTownRoute.SELL, new PhantomNpcShops.SpawnPoint(1, gx, gy, -3404)));
		stops.add(new PhantomTownRoute.Stop(PhantomTownRoute.TRAIN, new PhantomNpcShops.SpawnPoint(2, gx, gy, -3404)));
		check("Giran sells Scroll: Enchant Armor C", PhantomNpcShops.soldByAnyNpc(952));
		check("uncovered scroll is detected", !PhantomTownRoute.covered(stops, 952));
		final List<PhantomTownRoute.Stop> giran = PhantomTownRoute.plan(gx, gy, 0, List.of(952), 3, 6000);
		check("batched plan visits a seller of the enchant scroll", PhantomTownRoute.covered(giran, 952));

		final Path ph = root.resolve("java/org/l2jmobius/gameserver/custom/phantom");
		final String brain = Files.readString(ph.resolve("PhantomBrain.java"));
		final String prog = Files.readString(ph.resolve("PhantomGearProgression.java"));
		final String turn = Files.readString(ph.resolve("world/PhantomQuestTurnIns.java"));
		check("planned purchases include enchant scrolls", prog.contains("out.addAll(PhantomLootRoutine.plannedEnchantScrolls(player));"));
		check("town route adds a seller when the normal stops miss the scroll", brain.contains("PhantomTownRoute.addEnchantStops(_player, stops, scrolls, 6000)"));
		check("shopping stop buys enchant scrolls and enchants", brain.contains("for (int scroll : PhantomLootRoutine.plannedEnchantScrolls(_player))"));
		check("private stores supply scrolls that NPCs do not sell", brain.contains("PhantomLootRoutine.buyEnchantAtStore(_player, npcId)"));
		check("town route queues and performs quest visits", brain.contains("queueQuestTurnIns();") && brain.contains("PhantomQuestTurnIns.visit(_player, npcId)"));
		check("side quests 260 and 324 use the side-quest engine", turn.contains("PhantomSideQuestEngine.getInstance().townInteract("));
		check("turn-in code never creates items or adena itself", !turn.contains("giveItems(") && !turn.contains("giveAdena(") && !turn.contains("addAdena(") && !turn.contains("addItem("));

		PhantomConfig.TOWNS.clear();
		PhantomConfig.TOWNS.putAll(oldTowns);
		System.out.println("PhantomQuestTurnInsTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
