import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager.PlannedOffer;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager.RecipeSpec;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomOlympiadTactics;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomOlympiadTactics.MatchupPlan;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine.RivalryReason;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor.CataSpot;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSiegeTactics;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSiegeTactics.SiegeRole;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/**
 * Automated verification suite for Phantom Players Phase 4:
 * Dynamic Economy, Dwarven Craft Shops (MANUFACTURE), Organic Clan Politics, Siege Tactics,
 * Olympiad Matchup Tactics, Seven Signs / Manor, Russian chat sections, and production invariants.
 */
public final class PhantomPhase4EconomyEndgameTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String name, boolean cond)
	{
		if (cond)
		{
			_passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			_failed++;
			System.err.println("  [FAIL] " + name);
		}
	}
	
	private static PhantomPersona personaOf(PhantomPersona.Archetype wanted)
	{
		for (int id = 1000; id < 20000; id++)
		{
			final PhantomPersona p = PhantomPersona.of(id, "P4Char" + id);
			if (p.archetype() == wanted)
			{
				return p;
			}
		}
		throw new IllegalStateException("No persona found for " + wanted);
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path distRoot = Path.of(args.length > 0 ? args[0] : "L2J_Mobius_CT_0_Interlude/dist/game");
		
		System.out.println("=== 1. PhantomMarketPricing ===");
		final PhantomMarketPricing mp = PhantomMarketPricing.getInstance();
		mp.clear();
		mp.observePrice(1463, 12, true);
		mp.observePrice(1463, 13, false);
		mp.observePrice(1463, 14, true);
		mp.observePrice(1463, 13, true);
		mp.observePrice(1463, 99_999_999L, true); // Troll outlier must be rejected!
		final long est = mp.estimatedMarketPrice(1463);
		check("EWMA + median rejects troll outlier", (est >= 11) && (est <= 16));
		check("humanRound 18_473 -> clean 500-step (18_500)", PhantomMarketPricing.humanRound(18_473) == 18_500);
		check("humanRound 1_243 -> clean 50-step (1_250)", PhantomMarketPricing.humanRound(1_243) == 1_250);
		check("humanRound 442 -> clean 50-step (450)", PhantomMarketPricing.humanRound(442) == 450);
		check("humanRound 146_890 -> clean 5_000-step (145_000)", PhantomMarketPricing.humanRound(146_890) == 145_000);
		
		final PhantomPersona trader = personaOf(PhantomPersona.Archetype.TRADER_CRAFTER);
		final int sellPrice = mp.computeSellPrice(1867, 1000, trader);
		final int buyPrice = mp.computeBuyPrice(1867, 1000, trader);
		check("Trader sellPrice > buyPrice and human-rounded", (sellPrice > buyPrice) && (sellPrice % 50 == 0) && (buyPrice % 50 == 0));
		
		mp.setTownMixForTest("giran", 8, 3, 0);
		check("Town mix recommends MANUFACTURE for eligible dwarf when 0 craft shops",
			mp.recommendStoreType("giran", true, true, trader) == PrivateStoreType.MANUFACTURE);
		mp.setTownMixForTest("giran", 8, 0, 3);
		check("Town mix recommends BUY when buy share is low and adena available",
			mp.recommendStoreType("giran", false, true, trader) == PrivateStoreType.BUY);
		
		System.out.println("=== 2. PhantomCraftShopManager (real Recipes.xml validation) ===");
		final String recipesXml = Files.readString(distRoot.resolve("data/Recipes.xml"), StandardCharsets.UTF_8);
		final Set<Integer> xmlDwarvenIds = new HashSet<>();
		final Matcher m = Pattern.compile("<item\\s+id=\"(\\d+)\"[^>]*type=\"dwarven\"").matcher(recipesXml);
		while (m.find())
		{
			xmlDwarvenIds.add(Integer.parseInt(m.group(1)));
		}
		boolean allRecipesExistInXml = true;
		for (RecipeSpec spec : PhantomCraftShopManager.catalog())
		{
			if (!xmlDwarvenIds.contains(spec.recipeId()))
			{
				allRecipesExistInXml = false;
				System.err.println("  Missing dwarven recipe in Recipes.xml: id=" + spec.recipeId());
			}
		}
		check("Every catalog recipe ID exists as dwarven recipe in Recipes.xml (" + PhantomCraftShopManager.catalog().size() + " recipes)", allRecipesExistInXml && !PhantomCraftShopManager.catalog().isEmpty());
		check("Crafter class detection (Artisan/Warsmith/Maestro true, Hawkeye false)",
			PhantomCraftShopManager.isCrafterClass(PlayerClass.ARTISAN)
			&& PhantomCraftShopManager.isCrafterClass(PlayerClass.WARSMITH)
			&& PhantomCraftShopManager.isCrafterClass(PlayerClass.MAESTRO)
			&& !PhantomCraftShopManager.isCrafterClass(PlayerClass.HAWKEYE));
		
		final List<PlannedOffer> stageDOffers = PhantomCraftShopManager.getInstance().planOffers(32, 1, 6, trader, null);
		check("Stage D dwarf (lv32) receives valid offers within fee bounds 500..25_000",
			!stageDOffers.isEmpty() && stageDOffers.stream().allMatch(o -> (o.fee() >= 500) && (o.fee() <= 25_000)));
		// Verify no grade 2/3 recipes appear on Stage D
		final Set<Integer> highGradeIds = new HashSet<>();
		for (RecipeSpec spec : PhantomCraftShopManager.catalog())
		{
			if (spec.minGrade() > 1)
			{
				highGradeIds.add(spec.recipeId());
			}
		}
		check("Stage D craft offers exclude C/B-grade recipes",
			stageDOffers.stream().noneMatch(o -> highGradeIds.contains(o.recipeId())));
		final String shopTitle = PhantomCraftShopManager.pickShopTitle(stageDOffers);
		check("Russian craft shop title is non-empty and fits client 29-char limit",
			(shopTitle != null) && !shopTitle.isBlank() && (shopTitle.length() <= 29));
		
		System.out.println("=== 3. PhantomPoliticsEngine ===");
		final PhantomPoliticsEngine pol = PhantomPoliticsEngine.getInstance();
		pol.clear();
		PhantomConfig.POLITICS_ENABLED = true;
		PhantomConfig.POLITICS_ALLOW_WAR_ON_LIVE_CLANS = false;
		PhantomConfig.POLITICS_WAR_THRESHOLD = 60;
		PhantomConfig.POLITICS_MAX_WARS = 2;
		PhantomConfig.POLITICS_WAR_COOLDOWN_MIN = 30;
		final long t0 = 1_000_000L;
		pol.recordEvent(101, 102, RivalryReason.PVP_KILL, 25, t0);
		pol.recordEvent(101, 102, RivalryReason.SPOT_CONTEST, 20, t0 + 1000);
		check("Below threshold (45 < 60) cannot declare war yet", !pol.canDeclareWar(101, 102, true, true, t0 + 2000));
		pol.recordEvent(101, 102, RivalryReason.BOSS_CONTEST, 20, t0 + 3000);
		check("Above threshold (65 >= 60) phantom-vs-phantom can declare war", pol.canDeclareWar(101, 102, true, true, t0 + 4000));
		check("HARD SAFETY: live clan war blocked when PoliticsAllowWarOnLiveClans=false",
			!pol.canDeclareWar(101, 102, true, false, t0 + 4000) && !pol.canDeclareWar(101, 102, false, true, t0 + 4000));
		check("markWarStarted transitions phantom-vs-phantom war to active", pol.markWarStarted(101, 102, true, true, t0 + 5000) && (pol.activeWarCount() == 1));
		pol.markWarEnded(101, 102, t0 + 60_000L);
		pol.recordEvent(101, 102, RivalryReason.BOSS_CONTEST, 80, t0 + 61_000L);
		check("Cooldown prevents immediate re-declaration after peace treaty", !pol.canDeclareWar(101, 102, true, true, t0 + 120_000L));
		check("After 30m cooldown, war can be declared again", pol.canDeclareWar(101, 102, true, true, t0 + 60_000L + 31 * 60_000L));
		
		System.out.println("=== 4. PhantomSiegeTactics ===");
		boolean allClassesMapped = true;
		for (PlayerClass pc : PlayerClass.values())
		{
			if (PhantomSiegeTactics.assignRole(pc, false) == null)
			{
				allClassesMapped = false;
			}
		}
		check("All " + PlayerClass.values().length + " PlayerClass values map to a SiegeRole", allClassesMapped);
		check("Clan leader always assigned SEAL_GUARD", PhantomSiegeTactics.assignRole(PlayerClass.HAWKEYE, true) == SiegeRole.SEAL_GUARD);
		check("Paladin/Phoenix Knight -> FRONTLINE_TANK", PhantomSiegeTactics.assignRole(PlayerClass.PHOENIX_KNIGHT, false) == SiegeRole.FRONTLINE_TANK);
		check("Bishop/BD/SWS/OL -> BACKLINE_SUPPORT",
			PhantomSiegeTactics.assignRole(PlayerClass.CARDINAL, false) == SiegeRole.BACKLINE_SUPPORT
			&& PhantomSiegeTactics.assignRole(PlayerClass.SPECTRAL_DANCER, false) == SiegeRole.BACKLINE_SUPPORT
			&& PhantomSiegeTactics.assignRole(PlayerClass.DOMINATOR, false) == SiegeRole.BACKLINE_SUPPORT);
		check("Warsmith/Destro/Warlord -> GATE_BREAKER",
			PhantomSiegeTactics.assignRole(PlayerClass.MAESTRO, false) == SiegeRole.GATE_BREAKER
			&& PhantomSiegeTactics.assignRole(PlayerClass.TITAN, false) == SiegeRole.GATE_BREAKER
			&& PhantomSiegeTactics.assignRole(PlayerClass.DREADNOUGHT, false) == SiegeRole.GATE_BREAKER);
		check("Hawkeye/Spellsinger/Necro -> FLANK_RANGED",
			PhantomSiegeTactics.assignRole(PlayerClass.SAGITTARIUS, false) == SiegeRole.FLANK_RANGED
			&& PhantomSiegeTactics.assignRole(PlayerClass.MYSTIC_MUSE, false) == SiegeRole.FLANK_RANGED
			&& PhantomSiegeTactics.assignRole(PlayerClass.SOULTAKER, false) == SiegeRole.FLANK_RANGED);
		
		System.out.println("=== 5. PhantomOlympiadTactics ===");
		check("Nuker vs Fighter -> NUKER_VS_FIGHTER with kiting",
			PhantomOlympiadTactics.selectPlan(PlayerClass.MYSTIC_MUSE, PlayerClass.TITAN) == MatchupPlan.NUKER_VS_FIGHTER
			&& MatchupPlan.NUKER_VS_FIGHTER.kiteEnabled());
		check("Fighter vs Nuker -> FIGHTER_VS_NUKER",
			PhantomOlympiadTactics.selectPlan(PlayerClass.TITAN, PlayerClass.ARCHMAGE) == MatchupPlan.FIGHTER_VS_NUKER);
		check("Archer vs Melee -> ARCHER_VS_MELEE with kiting",
			PhantomOlympiadTactics.selectPlan(PlayerClass.SAGITTARIUS, PlayerClass.DUELIST) == MatchupPlan.ARCHER_VS_MELEE
			&& MatchupPlan.ARCHER_VS_MELEE.kiteEnabled());
		check("Healer mirror -> HEALER_MIRROR",
			PhantomOlympiadTactics.selectPlan(PlayerClass.CARDINAL, PlayerClass.EVA_SAINT) == MatchupPlan.HEALER_MIRROR);
		check("Summoner -> SUMMONER_CONTROL",
			PhantomOlympiadTactics.selectPlan(PlayerClass.ARCANA_LORD, PlayerClass.ADVENTURER) == MatchupPlan.SUMMONER_CONTROL);
		boolean delayInRange = true;
		for (int i = 0; i < 50; i++)
		{
			final int d = PhantomOlympiadTactics.rollReactionDelayMs();
			if ((d < 800) || (d > 2200))
			{
				delayInRange = false;
			}
		}
		check("Olympiad human start reaction delay always in 800..2200 ms (never 0ms)", delayInRange);
		
		System.out.println("=== 6. PhantomSevenSignsManor ===");
		final int clanCabal1 = PhantomSevenSignsManor.chooseCabalFor(1001, 555);
		final int clanCabal2 = PhantomSevenSignsManor.chooseCabalFor(9999, 555);
		check("Same clan always chooses coherent Dawn/Dusk cabal",
			(clanCabal1 == clanCabal2) && ((clanCabal1 == SevenSigns.CABAL_DAWN) || (clanCabal1 == SevenSigns.CABAL_DUSK)));
		check("Trader persona chooses SEAL_AVARICE",
			PhantomSevenSignsManor.chooseSealFor(1001, trader) == SevenSigns.SEAL_AVARICE);
		final List<CataSpot> stageDCatas = PhantomSevenSignsManor.eligibleCatacombs(35, 1);
		check("Stage D (lv35) routes to D-grade catacombs/necropolises only (Heretics/Pilgrims)",
			!stageDCatas.isEmpty() && stageDCatas.stream().allMatch(c -> c.minGrade() <= 1));
		final List<CataSpot> stageSCatas = PhantomSevenSignsManor.eligibleCatacombs(75, 5);
		check("Stage S (lv75) routes to high-level catacombs (Dark Omens / Forbidden Path / Saints / Disciples)",
			stageSCatas.size() >= 3);
		check("Manor snapshot safe before server boot", PhantomSevenSignsManor.getInstance().lastManorSnapshot() != null);
		
		System.out.println("=== 7. Russian Chat & Production Invariants ===");
		final String chatRu = Files.readString(distRoot.resolve("data/phantom/phantom_chat_ru.txt"), StandardCharsets.UTF_8);
		check("phantom_chat_ru.txt contains all 6 Phase 4 sections",
			chatRu.contains("[craft_shop_shout]")
			&& chatRu.contains("[clan_war_declare]")
			&& chatRu.contains("[siege_call]")
			&& chatRu.contains("[olympiad_gg]")
			&& chatRu.contains("[seven_signs_cata]")
			&& chatRu.contains("[manor_chatter]"));
		
		final String phantomIni = Files.readString(distRoot.resolve("config/Custom/Phantom.ini"), StandardCharsets.UTF_8);
		final String fakeIni = Files.readString(distRoot.resolve("config/Custom/FakePlayers.ini"), StandardCharsets.UTF_8);
		final String ratesIni = Files.readString(distRoot.resolve("config/Rates.ini"), StandardCharsets.UTF_8);
		final String stageIni = Files.readString(distRoot.resolve("config/Custom/ServerStage.ini"), StandardCharsets.UTF_8);
		check("Phantom.ini production invariants: Enabled=True, AutoSpawnCount=60, ChatBrain=template, empty GrokApiKey, PoliticsAllowWarOnLiveClans=False",
			phantomIni.contains("Enabled = True")
			&& phantomIni.contains("AutoSpawnCount = 60")
			&& phantomIni.contains("ChatBrain = template")
			&& phantomIni.contains("GrokApiKey =")
			&& !phantomIni.contains("GrokApiKey = xai-")
			&& phantomIni.contains("PoliticsAllowWarOnLiveClans = False"));
		check("FakePlayers.ini invariant: EnableFakePlayers = False", fakeIni.contains("EnableFakePlayers = False"));
		check("Rates.ini invariant: RateXp = 1", ratesIni.contains("RateXp = 1"));
		check("ServerStage.ini invariant: StartStage = D (or DefaultStage = 0)",
			stageIni.contains("StartStage = D") || stageIni.contains("DefaultStage = 0"));
		
		System.out.println("\nPhase 4 summary: " + _passed + " passed, " + _failed + " failed.");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
