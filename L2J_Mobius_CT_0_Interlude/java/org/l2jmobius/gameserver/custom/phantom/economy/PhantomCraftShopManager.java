/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.RecipeShopMsg;

/**
 * Authentic Interlude Dwarven Craft Shops (PrivateStoreType.MANUFACTURE) for Artisan / Warsmith / Maestro phantoms.<br>
 * Every recipe ID is validated against {@link RecipeData} at runtime (zero missing-recipe warnings) and filtered by
 * active server stage so D-stage servers only offer NG/D/resource recipes without S-grade leakage.
 */
public final class PhantomCraftShopManager
{
	public record RecipeSpec(int recipeId, int minCraftLevel, int minGrade, int baseFee, String category)
	{
	}
	
	public record PlannedOffer(int recipeId, int fee, String category)
	{
	}
	
	/** Curated Interlude Dwarven recipe IDs verified against dist/game/data/Recipes.xml. */
	private static final List<RecipeSpec> CATALOG = List.of(
		// Grade 0 / Resources (available from level 20+)
		new RecipeSpec(25, 1, 0, 500, "res"),    // mk_leather
		new RecipeSpec(26, 2, 0, 800, "res"),    // mk_cord
		new RecipeSpec(28, 1, 0, 500, "res"),    // mk_braided_hemp
		new RecipeSpec(29, 1, 0, 600, "res"),    // mk_cokes
		new RecipeSpec(30, 1, 0, 700, "res"),    // mk_steel
		new RecipeSpec(31, 1, 0, 600, "res"),    // mk_coarse_bone_powder
		new RecipeSpec(35, 2, 1, 1200, "res"),   // mk_varnish_of_purity
		new RecipeSpec(36, 2, 1, 1500, "res"),   // mk_synthesis_cokes
		new RecipeSpec(37, 2, 1, 1200, "res"),   // mk_compound_braid
		new RecipeSpec(39, 4, 2, 3500, "res"),   // mk_artisan's_frame
		new RecipeSpec(41, 4, 2, 3000, "res"),   // mk_crafted_leather
		// Grade 1 / D-grade Shots & Gear
		new RecipeSpec(20, 2, 1, 1000, "shots"),  // mk_soulshot_d
		new RecipeSpec(317, 2, 1, 1000, "shots"), // mk_spiritshot_d
		new RecipeSpec(323, 2, 1, 1500, "shots"), // mk_blessed_spiritshot_d
		new RecipeSpec(79, 3, 1, 4500, "gear"),   // mk_brigandine
		new RecipeSpec(263, 3, 1, 3500, "gear"),  // mk_brigandine_gaiters
		new RecipeSpec(266, 3, 1, 3000, "gear"),  // mk_brigandine_helmet
		new RecipeSpec(268, 3, 1, 2500, "gear"),  // mk_brigandine_boots
		new RecipeSpec(271, 3, 1, 2500, "gear"),  // mk_brigandine_gauntlet
		new RecipeSpec(273, 3, 1, 3000, "gear"),  // mk_brigandine_shield
		// Grade 2 / C-grade Shots & Gear
		new RecipeSpec(21, 4, 2, 2500, "shots"),  // mk_soulshot_c
		new RecipeSpec(318, 4, 2, 2500, "shots"), // mk_spiritshot_c
		new RecipeSpec(324, 4, 2, 3500, "shots"), // mk_blessed_spiritshot_c
		new RecipeSpec(92, 4, 2, 8500, "gear"),   // mk_karmian_hose
		new RecipeSpec(100, 4, 2, 9500, "gear"),  // mk_karmian_tunic
		new RecipeSpec(282, 4, 2, 6000, "gear"),  // mk_karmian_boots
		new RecipeSpec(288, 4, 2, 6000, "gear"),  // mk_karmian_gloves
		new RecipeSpec(191, 4, 2, 12000, "gear"), // mk_stormbringer
		new RecipeSpec(311, 4, 2, 12000, "gear"), // mk_elven_long_sword
		// Grade 3 / B-grade Shots & High C/B Gear
		new RecipeSpec(22, 6, 3, 5000, "shots"),  // mk_soulshot_b
		new RecipeSpec(319, 6, 3, 5000, "shots"), // mk_spiritshot_b
		new RecipeSpec(325, 6, 3, 7500, "shots"), // mk_blessed_spiritshot_b
		new RecipeSpec(124, 6, 3, 18000, "gear"), // mk_full_plate_armor
		new RecipeSpec(252, 6, 3, 22000, "gear")  // mk_eminence_bow
	);
	
	private static final Set<String> CRAFT_TOWNS = Set.of("giran", "dion", "gludio", "aden", "heine", "oren", "goddard", "rune");
	
	private static final String[] TITLES_SHOTS =
	{
		"Крафт SSD/BSSD дёшево",
		"Крафт сосок Д/Ц 100%",
		"Соски крафт — низкий %",
		"Гном крафт сосок 24/7"
	};
	
	private static final String[] TITLES_MIXED =
	{
		"Гном крафт 100%",
		"Крафт Д/Ц соски и шмот",
		"Крафт ресов и шмота",
		"Мастерская гнома — дёшево"
	};
	
	private static final class SingletonHolder
	{
		static final PhantomCraftShopManager INSTANCE = new PhantomCraftShopManager();
	}
	
	public static PhantomCraftShopManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	/** objectId -> town key of currently open phantom craft shops. */
	private final Map<Integer, String> _openCraftShops = new ConcurrentHashMap<>();
	/** objectId -> last craft shout epoch ms. */
	private final Map<Integer, Long> _lastShoutMs = new ConcurrentHashMap<>();
	public final AtomicLong OPENED_CRAFT = new AtomicLong();
	
	private PhantomCraftShopManager()
	{
	}
	
	public static List<RecipeSpec> catalog()
	{
		return CATALOG;
	}
	
	/** @return true if the class is an Interlude dwarf crafter capable of opening a dwarven workshop. */
	public static boolean isCrafterClass(PlayerClass playerClass)
	{
		if (playerClass == null)
		{
			return false;
		}
		return switch (playerClass)
		{
			case ARTISAN, WARSMITH, MAESTRO, DWARVEN_FIGHTER -> true;
			default -> false;
		};
	}
	
	/** @return max dwarf craft level (1..8) corresponding to character level in Interlude. */
	public static int maxCraftLevelFor(int playerLevel)
	{
		if (playerLevel < 20)
		{
			return 1;
		}
		if (playerLevel < 28)
		{
			return 2;
		}
		if (playerLevel < 36)
		{
			return 3;
		}
		if (playerLevel < 43)
		{
			return 4;
		}
		if (playerLevel < 49)
		{
			return 5;
		}
		if (playerLevel < 55)
		{
			return 6;
		}
		if (playerLevel < 62)
		{
			return 7;
		}
		return 8;
	}
	
	/**
	 * Select validated recipes and compute realistic Interlude craft fees (500..25_000 adena).
	 * Uses injectable {@code recipeLookup} so unit tests can run cleanly with or without live RecipeData XML.
	 */
	public List<PlannedOffer> planOffers(int playerLevel, int maxStageGrade, int maxSlots, PhantomPersona persona, IntFunction<RecipeList> recipeLookup)
	{
		final int maxCraftLv = maxCraftLevelFor(playerLevel);
		final List<RecipeSpec> eligible = new ArrayList<>();
		for (RecipeSpec spec : CATALOG)
		{
			if ((spec.minCraftLevel() > maxCraftLv) || (spec.minGrade() > maxStageGrade))
			{
				continue;
			}
			if (recipeLookup != null)
			{
				final RecipeList rec = recipeLookup.apply(spec.recipeId());
				if ((rec == null) || !rec.isDwarvenRecipe())
				{
					continue;
				}
				if (!PhantomMarketPricing.isItemAllowedForStage(rec.getItemId()))
				{
					continue;
				}
			}
			eligible.add(spec);
		}
		if (eligible.isEmpty())
		{
			return List.of();
		}
		Collections.shuffle(eligible);
		final int limit = Math.max(1, Math.min(maxSlots, Math.min(8, eligible.size())));
		final List<PlannedOffer> offers = new ArrayList<>(limit);
		for (int i = 0; i < limit; i++)
		{
			final RecipeSpec spec = eligible.get(i);
			final int fee = computeCraftFee(spec, persona);
			offers.add(new PlannedOffer(spec.recipeId(), fee, spec.category()));
		}
		return offers;
	}
	
	/** Compute a realistic craft fee (500..25_000 adena) scaled by recipe level/grade and persona. */
	public static int computeCraftFee(RecipeSpec spec, PhantomPersona persona)
	{
		final double gradeScale = 1.0 + (spec.minGrade() * 0.15);
		final double personaMult = (persona != null) && (persona.archetype() == PhantomPersona.Archetype.TRADER_CRAFTER)
			? (0.85 + (Rnd.nextDouble() * 0.20))
			: (0.90 + (Rnd.nextDouble() * 0.30));
		final long raw = Math.round(spec.baseFee() * gradeScale * personaMult);
		final long clamped = Math.max(500L, Math.min(25_000L, raw));
		return PhantomMarketPricing.humanRound(clamped);
	}
	
	/** Pick an authentic Russian craft shop title matching the offered recipes. */
	public static String pickShopTitle(List<PlannedOffer> offers)
	{
		boolean hasShots = false;
		boolean hasGear = false;
		for (PlannedOffer o : offers)
		{
			if ("shots".equals(o.category()))
			{
				hasShots = true;
			}
			else if ("gear".equals(o.category()))
			{
				hasGear = true;
			}
		}
		if (hasShots && !hasGear)
		{
			return TITLES_SHOTS[Rnd.get(TITLES_SHOTS.length)];
		}
		return TITLES_MIXED[Rnd.get(TITLES_MIXED.length)];
	}
	
	/**
	 * Open a real Interlude Dwarven Craft Shop (PrivateStoreType.MANUFACTURE) for a dwarf phantom.
	 * @return true if the craft shop was opened
	 */
	public boolean openCraftShop(PhantomBrain brain)
	{
		if (!PhantomConfig.CRAFT_SHOP_ENABLED || (brain == null))
		{
			return false;
		}
		final Player p = brain.getPlayer();
		if ((p == null) || p.isInStoreMode() || p.isInCombat() || p.isInsideZone(ZoneId.NO_STORE))
		{
			return false;
		}
		if (!isCrafterClass(p.getPlayerClass()) || (p.getLevel() < 20))
		{
			return false;
		}
		final String town = brain.getHomeTown();
		if ((town != null) && !town.isEmpty() && !CRAFT_TOWNS.contains(town.toLowerCase()))
		{
			return false;
		}
		if (countIn(town) >= Math.max(2, PhantomConfig.SHOP_MAX_PER_TOWN / 3))
		{
			return false;
		}
		for (Player other : World.getVisibleObjectsInRange(p, Player.class, 120))
		{
			if (other.isInStoreMode())
			{
				return false;
			}
		}
		final int maxGrade = currentMaxStageGrade(p.getLevel());
		final List<PlannedOffer> offers = planOffers(p.getLevel(), maxGrade, 6, brain.getPersona(), id -> RecipeData.getInstance().getRecipeList(id));
		if (offers.isEmpty())
		{
			return false;
		}
		
		p.getAI().setIntentionIdle();
		p.getManufactureItems().clear();
		int registered = 0;
		for (PlannedOffer offer : offers)
		{
			final RecipeList rec = RecipeData.getInstance().getRecipeList(offer.recipeId());
			if (rec == null)
			{
				continue;
			}
			if (!p.getDwarvenRecipeBook().contains(rec))
			{
				p.registerDwarvenRecipeList(rec, false);
			}
			p.getManufactureItems().put(offer.recipeId(), new ManufactureItem(offer.recipeId(), offer.fee()));
			registered++;
		}
		if (registered == 0)
		{
			return false;
		}
		PhantomSpatialChoreography.getInstance().prepareShopPlacement(p, town != null ? PhantomConfig.TOWNS.get(town) : null);
		final String title = pickShopTitle(offers);
		p.setStoreName(title);
		p.setPrivateStoreType(PrivateStoreType.MANUFACTURE);
		p.sitDown();
		p.broadcastUserInfo();
		World.broadcastToSelfAndVisiblePlayers(p, new RecipeShopMsg(p));
		_openCraftShops.put(p.getObjectId(), town == null ? "giran" : town);
		OPENED_CRAFT.incrementAndGet();
		maybeAnnounceCraftShop(p, town);
		return true;
	}
	
	private void maybeAnnounceCraftShop(Player p, String town)
	{
		final long now = System.currentTimeMillis();
		final long prev = _lastShoutMs.getOrDefault(p.getObjectId(), 0L);
		if ((now - prev) < 180_000L)
		{
			return;
		}
		if (Rnd.get(100) < 35)
		{
			_lastShoutMs.put(p.getObjectId(), now);
			final String line = PhantomChat.line("craft_shop_shout", PhantomChat.persona(p), Map.of("town", town == null ? "Гиран" : town));
			if ((line != null) && !line.isBlank())
			{
				PhantomChat.shout(p, ChatType.TRADE, line);
			}
		}
	}
	
	private static int currentMaxStageGrade(int playerLevel)
	{
		final int byLevel = Math.min(3, Math.max(1, playerLevel / 20));
		try
		{
			final int cap = org.l2jmobius.gameserver.custom.stage.ServerStage.levelCap();
			if (cap > 0)
			{
				if (cap <= 40)
				{
					return 1; // D-grade max
				}
				if (cap <= 52)
				{
					return 2; // C-grade max
				}
				if (cap <= 61)
				{
					return 3; // B-grade max
				}
			}
		}
		catch (Throwable t)
		{
			// Fallback to level-based grade.
		}
		return byLevel;
	}
	
	public void onStoreClosed(Player p)
	{
		if (p != null)
		{
			_openCraftShops.remove(p.getObjectId());
		}
	}
	
	public boolean isCraftShopOpen(Player p)
	{
		return (p != null) && _openCraftShops.containsKey(p.getObjectId());
	}
	
	public int openCount()
	{
		return _openCraftShops.size();
	}
	
	private int countIn(String town)
	{
		if (town == null)
		{
			return _openCraftShops.size();
		}
		int n = 0;
		for (String t : _openCraftShops.values())
		{
			if (town.equals(t))
			{
				n++;
			}
		}
		return n;
	}
	
	public void clear()
	{
		_openCraftShops.clear();
		_lastShoutMs.clear();
		OPENED_CRAFT.set(0);
	}
}
