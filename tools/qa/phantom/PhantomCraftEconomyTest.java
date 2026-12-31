import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomCrafting;
import org.l2jmobius.gameserver.custom.phantom.PhantomCrafting.Goal;
import org.l2jmobius.gameserver.custom.phantom.PhantomCrafting.Plan;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.Ad;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.AdKind;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.Recipe;
import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;

/** Offline checks for the Dot craft and economy reference (config/phantom/kb/economy). */
public class PhantomCraftEconomyTest
{
	private static int passed;
	private static int failed;
	private static Path dir;
	private static Path personas;
	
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
		Path dist = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game");
		if (!Files.isDirectory(dist))
		{
			dist = Paths.get("dist/game");
		}
		dir = dist.resolve("config/phantom/kb/economy");
		personas = dist.resolve("config/phantom/kb/personas");
		PhantomConfig.ENABLED = true;
		PhantomConfig.CRAFT_ECONOMY_ENABLED = true;
		PhantomConfig.DWARVEN_CRAFTING_ENABLED = true;
		PhantomConfig.ECONOMY_PRICES_ENABLED = true;
		PhantomConfig.TRADER_BEHAVIOR_ENABLED = true;
		PhantomConfig.PERSONAS_ENABLED = true;
		PhantomConfig.EVENT_CHAT_ENABLED = true;
		
		final PhantomEconomyKb kb = new PhantomEconomyKb();
		kb.load(dir);
		
		// Loader and validation.
		check("recipes loaded: 652 validated", kb.recipeCount() == 652);
		check("materials loaded: 744 validated", kb.materialCount() == 744);
		check("prices loaded: 204 validated (6 unidentified rows unused)", kb.priceCount() == 204);
		check("trader rows loaded: 56", kb.traderCount() == 56);
		final Recipe ring = kb.recipe(PhantomCrafting.RECIPE_JOURNEYMAN_RING);
		check("Q216 recipe 315 -> Journeyman Ring 3139", (ring != null) && (ring.productId() == 3139) && (ring.recipeItemId() == 3024) && ring.dwarven() && (ring.craftLevel() == 1));
		final Recipe key = kb.recipe(PhantomCrafting.RECIPE_TITAN_KEY);
		check("Q221 recipe 314 (item 3023) -> Key of the Titan 3030", (key != null) && (key.productId() == 3030) && (key.recipeItemId() == 3023));
		check("recipe 315 ingredients parsed (5)", (ring != null) && (ring.ingredients().size() == 5));
		final Recipe pata = kb.recipe(138);
		check("Pata row with two internal ids resolves both (138, 436)", (pata != null) && (kb.recipe(436) == pata));
		final Recipe ssd = kb.recipe(20);
		final Recipe hairpin = kb.recipeByItem(7691);
		check("Soulshot D recipe 20 is not sold by a merchant (only test helper / GM list)", (ssd != null) && ssd.shopNpcIds().isEmpty());
		check("Maiden's Hairpin recipe sold in recipe shops", (hairpin != null) && !hairpin.shopNpcIds().isEmpty() && !hairpin.shopNpcIds().contains(31756));
		check("quest recipes are not sold in shops", (ring != null) && ring.shopNpcIds().isEmpty() && (key != null) && key.shopNpcIds().isEmpty());
		
		// Changed row is ignored.
		final Path tmp = Files.createTempDirectory("economy");
		for (String f : new String[] { "recipes.csv", "materials.csv", "prices_x1.csv", "traders.csv", "validation.csv" })
		{
			Files.copy(dir.resolve(f), tmp.resolve(f));
		}
		final List<String> lines = new ArrayList<>(Files.readAllLines(tmp.resolve("materials.csv"), StandardCharsets.UTF_8));
		lines.set(1, lines.get(1).replaceFirst("^", "x"));
		Files.write(tmp.resolve("materials.csv"), lines, StandardCharsets.UTF_8);
		final PhantomEconomyKb kb2 = new PhantomEconomyKb();
		kb2.load(tmp);
		check("row changed after validation is ignored", kb2.materialCount() == 743);
		
		// Master switch off -> nothing loaded.
		PhantomConfig.CRAFT_ECONOMY_ENABLED = false;
		final PhantomEconomyKb kb3 = new PhantomEconomyKb();
		kb3.load(dir);
		check("CraftEconomyEnabled=False loads nothing", kb3.recipeCount() == 0);
		PhantomConfig.CRAFT_ECONOMY_ENABLED = true;
		
		// Recipe eligibility.
		check("dwarf with Create Item is a crafter", PhantomCrafting.isCrafter(Race.DWARF, true));
		check("dwarf without Create Item is not a crafter", !PhantomCrafting.isCrafter(Race.DWARF, false));
		check("non-dwarf is not a crafter", !PhantomCrafting.isCrafter(Race.HUMAN, true));
		check("eligible: known recipe within skill level", PhantomCrafting.eligible(true, 2, 2, true, false, false));
		check("not eligible: recipe above skill level", !PhantomCrafting.eligible(true, 3, 2, true, false, false));
		check("not eligible: recipe not known, not owned, not sold", !PhantomCrafting.eligible(true, 1, 2, false, false, false));
		check("eligible: recipe item owned", PhantomCrafting.eligible(true, 1, 1, false, true, false));
		check("eligible: recipe sold in shop", PhantomCrafting.eligible(true, 1, 1, false, false, true));
		check("not eligible: common recipe", !PhantomCrafting.eligible(false, 1, 5, true, true, true));
		check("not eligible: no Create Item", !PhantomCrafting.eligible(true, 1, 0, true, true, true));
		
		// Craft priority.
		final int[] q216 = PhantomCrafting.questCraft(216, 6);
		final int[] q221 = PhantomCrafting.questCraft(221, 8);
		check("Q216 cond 6 -> recipe 315, 7 rings", (q216 != null) && (q216[0] == 315) && (q216[1] == 3139) && (q216[2] == 7));
		check("Q221 cond 8 -> recipe 314, Key of the Titan", (q221 != null) && (q221[0] == 314) && (q221[1] == 3030) && (q221[2] == 1));
		check("Q216 cond 5 is not a craft step", PhantomCrafting.questCraft(216, 5) == null);
		check("Q221 cond 7 is not a craft step", PhantomCrafting.questCraft(221, 7) == null);
		Plan p = PhantomCrafting.choosePlan(q216, 3, 1, false, 0, true, 300);
		check("quest items first: Q216 with 3 rings -> craft 4 more rings", (p.goal() == Goal.QUEST) && (p.recipeId() == 315) && (p.wanted() == 4));
		p = PhantomCrafting.choosePlan(q221, 0, 1, false, 0, true, 300);
		check("quest items first: Q221 -> Key of the Titan", (p.goal() == Goal.QUEST) && (p.recipeId() == 314));
		p = PhantomCrafting.choosePlan(q216, 7, 1, false, 0, false, 300);
		check("quest done -> next priority (own shots)", p.goal() == Goal.SHOTS_SELF);
		p = PhantomCrafting.choosePlan(null, 0, 1, false, 50, false, 300);
		check("own shots below reserve -> shots for self (SSD recipe 20)", (p.goal() == Goal.SHOTS_SELF) && (p.recipeId() == 20) && (p.productId() == 1463));
		p = PhantomCrafting.choosePlan(null, 0, 2, true, 500, true, 300);
		check("party short of shots -> blessed spiritshots C recipe 324", (p.goal() == Goal.SHOTS_PARTY) && (p.recipeId() == 324));
		p = PhantomCrafting.choosePlan(null, 0, 3, false, 500, false, 300);
		check("otherwise shots to sell (SSB recipe 22)", (p.goal() == Goal.SELL) && (p.recipeId() == 22));
		check("no-grade: no shot recipe", PhantomCrafting.choosePlan(null, 0, 0, false, 0, false, 300) == null);
		
		// Price bounds.
		PhantomConfig.ECONOMY_PRICE_MIN_PERCENT = 50;
		PhantomConfig.ECONOMY_PRICE_MAX_PERCENT = 1000;
		check("bound: below floor -> 50% of NPC", PhantomEconomyKb.boundPrice(10, 200) == 100);
		check("bound: above cap -> 1000% of NPC", PhantomEconomyKb.boundPrice(100000, 200) == 2000);
		check("bound: inside band unchanged", PhantomEconomyKb.boundPrice(850, 200) == 850);
		final PhantomEconomyKb g = PhantomEconomyKb.getInstance();
		g.load(dir);
		check("varnish: historical observation 850 used as normal price", g.referencePrice(1865, 200) == 850);
		check("unknown item: fallback NPC x 100%", g.referencePrice(1869, 400) == 400);
		check("sell price bounded", g.sellPrice(1865, 200, 1) == 850);
		final int buy = g.buyPrice(1865, 200, 1);
		check("buy price below sell price and bounded (" + buy + ")", (buy < 850) && (buy >= 100));
		check("Great Sword historical 24kk within 10x NPC 8.68kk", g.sellPrice(78, 8680000, 1) == 24000000);
		check("historical price above the cap is bounded", g.sellPrice(78, 1000000, 1) == 10000000);
		PhantomConfig.ECONOMY_PRICES_ENABLED = false;
		check("EconomyPricesEnabled=False -> fallback price kept", g.sellPrice(1865, 200, 123) == 123);
		PhantomConfig.ECONOMY_PRICES_ENABLED = true;
		
		// Trader behaviour.
		final Set<String> towns = g.traderTowns();
		check("trader towns: giran, dion, gludio, gludin " + towns, towns.containsAll(Set.of("giran", "dion", "gludio", "gludin")) && (towns.size() == 4));
		check("store allowed in Giran", PhantomEconomyKb.storeTownAllowed("giran"));
		check("Aden is not a trade town (lower store chance)", !PhantomEconomyKb.storeTownAllowed("aden"));
		// Stores outside the trade towns are restored at a lower, configurable chance.
		PhantomConfig.STORE_OTHER_TOWN_PERCENT = 25;
		check("trade towns keep 100% store chance", (PhantomEconomyKb.storeTownChancePercent("giran") == 100) && (PhantomEconomyKb.storeTownChancePercent("Gludin") == 100));
		check("other towns (Aden, Oren, Heine) get StoreOtherTownPercent=25", (PhantomEconomyKb.storeTownChancePercent("aden") == 25) && (PhantomEconomyKb.storeTownChancePercent("oren") == 25) && (PhantomEconomyKb.storeTownChancePercent("heine") == 25));
		check("other town opens on roll 24, not on 25", PhantomEconomyKb.storeTownRoll("aden", 24) && !PhantomEconomyKb.storeTownRoll("aden", 25));
		check("trade town opens on any roll", PhantomEconomyKb.storeTownRoll("dion", 99));
		PhantomConfig.STORE_OTHER_TOWN_PERCENT = 0;
		check("StoreOtherTownPercent=0 -> no stores outside trade towns", !PhantomEconomyKb.storeTownRoll("aden", 0) && PhantomEconomyKb.storeTownRoll("giran", 0));
		PhantomConfig.STORE_OTHER_TOWN_PERCENT = 100;
		check("StoreOtherTownPercent=100 -> stores everywhere", PhantomEconomyKb.storeTownRoll("aden", 99));
		PhantomConfig.STORE_OTHER_TOWN_PERCENT = 25;
		final String ini = Files.readString(dist.resolve("config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		check("Phantom.ini has StoreOtherTownPercent = 25", ini.matches("(?s).*\nStoreOtherTownPercent\s*=\s*25\s*\n.*"));
		check("Phantom.ini has CraftPartyShotShareEnabled = True", ini.matches("(?s).*\nCraftPartyShotShareEnabled\s*=\s*True\s*\n.*"));
		
		// Party shot sharing rules.
		check("fighter dwarf crafts soulshots, mage dwarf blessed spiritshots", (PhantomCrafting.shotTable(false)[1] == 1463) && (PhantomCrafting.shotTable(true)[1] == 3948));
		check("recipes: SS D/C/B = 20/21/22, BSpS D/C/B = 323/324/325", (PhantomCrafting.recipeForShot(1463) == 20) && (PhantomCrafting.recipeForShot(1464) == 21) && (PhantomCrafting.recipeForShot(1465) == 22) && (PhantomCrafting.recipeForShot(3948) == 323) && (PhantomCrafting.recipeForShot(3949) == 324) && (PhantomCrafting.recipeForShot(3950) == 325));
		check("NG shots have no dwarven recipe", PhantomCrafting.recipeForShot(1835) == 0);
		check("low threshold = reserve/3 (300 -> 100)", PhantomCrafting.lowThreshold(300) == 100);
		check("member with 20 SS, crafter has 1000 own SS, reserve 300 -> gives 180 (to target 200)", PhantomCrafting.shareAmount(20, 1000, PhantomCrafting.reserveKept(1463, 1463, 300), 100, 200) == 180);
		check("crafter keeps its reserve: 350 own SS -> gives only 50", PhantomCrafting.shareAmount(20, 350, 300, 100, 200) == 50);
		check("crafter at reserve -> gives nothing", PhantomCrafting.shareAmount(20, 300, 300, 100, 200) == 0);
		check("member not low (150 >= 100) -> nothing", PhantomCrafting.shareAmount(150, 1000, 300, 100, 200) == 0);
		check("BSpS for a mage member from a fighter crafter: no reserve kept of BSpS", (PhantomCrafting.reserveKept(3948, 1463, 300) == 0) && (PhantomCrafting.shareAmount(0, 150, 0, 100, 200) == 150));
		check("member with 0 gets at most the spare", PhantomCrafting.shareAmount(0, 80, 0, 100, 200) == 80);
		check("demanded materials include varnish and animal bone", g.demandedMaterials().containsAll(Set.of(1865, 1872)));
		final List<Ad> ads = g.tradeAds();
		final long sell = ads.stream().filter(a -> a.kind() == AdKind.SELL).count();
		final long buyAds = ads.stream().filter(a -> a.kind() == AdKind.BUY).count();
		final long craft = ads.stream().filter(a -> a.kind() == AdKind.CRAFT).count();
		check("trade ads pass the style filter: sell " + sell + ", buy " + buyAds + ", craft " + craft, (sell + buyAds + craft) >= 15);
		
		// Ad lines through persona cooldowns.
		PhantomPersonaData.getInstance().load(personas);
		final PhantomPersonas pp = PhantomPersonas.getInstance();
		pp.resetForTests();
		PhantomConfig.EVENT_CHAT_PHANTOM_COOLDOWN_SEC = 60;
		PhantomConfig.EVENT_CHAT_GLOBAL_COOLDOWN_SEC = 0;
		final String arch = PhantomPersonaData.getInstance().getArchetypes().keySet().iterator().next();
		final long t0 = 1_000_000_000L;
		final String a1 = pp.tradeAd(1, arch, AdKind.SELL, Set.of("D", "NG"), t0, new Random(1));
		check("sell ad chosen for a sell store: " + a1, a1 != null);
		final String a2 = pp.tradeAd(1, arch, AdKind.SELL, Set.of("D", "NG"), t0 + 1000, new Random(2));
		check("same phantom within cooldown -> no ad", a2 == null);
		final String a3 = pp.tradeAd(2, arch, AdKind.SELL, Set.of("D", "NG"), t0 + 61_000, new Random(3));
		check("after cooldown another ad, not a repeat of the first: " + a3, (a3 != null) && !a3.equals(a1));
		boolean gradeOk = true;
		pp.resetForTests();
		for (int i = 0; i < 20; i++)
		{
			final String a = pp.tradeAd(100 + i, arch, AdKind.SELL, Set.of("NG"), t0 + (i * 3_600_000L), new Random(i));
			if ((a != null) && (PhantomPersonas.adGrade(a) != null) && !"NG".equals(PhantomPersonas.adGrade(a)))
			{
				gradeOk = false;
			}
		}
		check("ads naming a grade only when the store has that grade", gradeOk);
		pp.resetForTests();
		final String b1 = pp.tradeAd(5, arch, AdKind.BUY, Set.of("D"), t0, new Random(4));
		check("buy ad for a buy store: " + b1, (b1 != null) && b1.toLowerCase().matches(".*(куплю|wtb).*"));
		PhantomConfig.TRADER_BEHAVIOR_ENABLED = false;
		check("TraderBehaviorEnabled=False -> no ads", pp.tradeAd(6, arch, AdKind.SELL, Set.of("D"), t0 + 7_200_000L, new Random(5)) == null);
		check("TraderBehaviorEnabled=False -> stores allowed everywhere", PhantomEconomyKb.storeTownAllowed("aden"));
		PhantomConfig.TRADER_BEHAVIOR_ENABLED = true;
		
		System.out.println("PhantomCraftEconomyTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
