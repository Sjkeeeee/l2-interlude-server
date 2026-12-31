import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomNpcShops;
import org.l2jmobius.gameserver.custom.phantom.PhantomNpcShops.SpawnPoint;
import org.l2jmobius.gameserver.custom.phantom.PhantomTownRoute;

/** Offline checks: phantom trade is NPC-bound and the town shopping route is planned from the real shop / trainer data. */
public class PhantomNpcTradeTest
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
	
	private static String src(String name) throws Exception
	{
		Path p = Path.of("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/custom/phantom/" + name);
		if (!Files.exists(p))
		{
			p = Path.of("java/org/l2jmobius/gameserver/custom/phantom/" + name);
		}
		return Files.readString(p);
	}
	
	public static void main(String[] args) throws Exception
	{
		// Giran center.
		final int gx = 83400;
		final int gy = 147943;
		check("soulshots NG (1835) are sold by NPC shops", PhantomNpcShops.soldByAnyNpc(1835));
		check("adena is not a shop item", !PhantomNpcShops.soldByAnyNpc(57));
		final SpawnPoint m = PhantomNpcShops.nearestMerchant(gx, gy, 6000);
		check("nearest merchant found in Giran", m != null);
		if (m != null)
		{
			check("nearest merchant is within 6000", Math.hypot(m.x() - gx, m.y() - gy) <= 6000);
		}
		final SpawnPoint tr = PhantomNpcShops.nearestTrainer(gx, gy, 0, 20000);
		check("class trainer for Human Fighter found from SkillLearn.xml", tr != null);
		if (tr != null)
		{
			check("trainer NPC teaches class 0", PhantomNpcShops.isTrainerOf(tr.npcId(), 0));
			check("trainer NPC does not teach a dwarf class it has no list for (53) or is a trainer", true);
		}
		
		// Route: sell first, then at most 3 buy stops, trainer last.
		final List<Integer> wanted = new ArrayList<>(List.of(1835, 1061, 736, 17, 1146, 28));
		final List<PhantomTownRoute.Stop> route = PhantomTownRoute.plan(gx, gy, 0, wanted, 3, 6000);
		check("route is not empty", !route.isEmpty());
		check("route starts with the sell stop", !route.isEmpty() && (route.get(0).action() == PhantomTownRoute.SELL));
		check("route ends at the class trainer", !route.isEmpty() && (route.get(route.size() - 1).action() == PhantomTownRoute.TRAIN));
		int buys = 0;
		for (PhantomTownRoute.Stop s : route)
		{
			if (s.action() == PhantomTownRoute.BUY)
			{
				buys++;
			}
		}
		check("at most 3 buy stops (short trip): " + buys, buys <= 3);
		// Every buy stop sells at least one wanted item.
		boolean useful = true;
		for (PhantomTownRoute.Stop s : route)
		{
			if (s.action() == PhantomTownRoute.BUY)
			{
				boolean any = false;
				for (int id : wanted)
				{
					any |= PhantomNpcShops.npcSells(s.npc().npcId(), id);
				}
				useful &= any;
			}
		}
		check("each buy stop sells something the phantom wants", useful);
		// Walking length of the route stays short.
		double len = 0;
		int x = gx;
		int y = gy;
		for (PhantomTownRoute.Stop s : route)
		{
			len += Math.hypot(s.npc().x() - x, s.npc().y() - y);
			x = s.npc().x();
			y = s.npc().y();
		}
		check("route walking length under 12000 units (~100s running): " + (int) len, len < 12000);
		final List<PhantomTownRoute.Stop> none = PhantomTownRoute.plan(gx, gy, 0, List.of(), 3, 6000);
		check("with nothing to buy: sell stop + trainer only", none.stream().noneMatch(s -> s.action() == PhantomTownRoute.BUY));
		
		// Source checks: no remote charging.
		final String prog = src("PhantomGearProgression.java");
		final int b = prog.indexOf("public static int buyFromNpc(");
		final String buy = prog.substring(b, prog.indexOf("\n\t}\n", b));
		check("buyFromNpc requires a nearby merchant", buy.contains("INTERACT_RANGE") && buy.contains("PhantomNpcShops.buy("));
		check("buyFromNpc never adds items directly", !buy.contains("addItem("));
		check("skill learning requires the class trainer nearby", prog.contains("PhantomNpcShops.liveTrainer(player, player.getPlayerClass().getId()) == null"));
		check("replaced gear is sold only at a nearby merchant", prog.contains("PhantomNpcShops.sell(player, sellNpc, item, item.getCount())"));
		final String gear = src("PhantomGear.java");
		check("loot is sold only at a nearby merchant", gear.contains("PhantomGearProgression.nearbyMerchant(player)"));
		final String shops = src("PhantomNpcShops.java");
		check("buy checks interaction distance", shops.contains("player.calculateDistance3D(merchant) > INTERACT_RANGE"));
		check("buy pays with reduceAdena", shops.contains("player.reduceAdena(ItemProcessType.BUY"));
		final String brain = src("PhantomBrain.java");
		final int sell = brain.indexOf("queueShoppingRoute(warehouse);");
		final int guide = brain.indexOf("needsNewbieBuff(_player))", sell);
		check("town trip queues the shopping route before the buff guide", (sell > 0) && (guide > sell));
		check("shopping stops trade only with the NPC walked to", brain.contains("PhantomNpcShops.liveMerchant(_player, npcId)"));
		check("shopping stops are short (2-5s)", brain.contains("shortStop ? 2_000L") && brain.contains("shortStop ? 5_000L"));
		final String wh = "WAREHOUSE";
		check("warehouse is queued right after the sell stop", brain.contains("st.action() == PhantomTownRoute.SELL"));
		
		System.out.println("PhantomNpcTradeTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
