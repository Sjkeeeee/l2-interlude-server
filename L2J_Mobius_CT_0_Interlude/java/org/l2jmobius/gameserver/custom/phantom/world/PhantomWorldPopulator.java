/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 6: Cognitive & Tactical AI).
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomStage;

/**
 * Stage-aware Living World Populator for Phantom Players.
 * When {@code PopulationPreset = stage_living}, distributes spawned phantoms across realistic
 * level brackets and town/hunting hubs matching the server's active {@code StartStage} level cap:
 * <ul>
 *   <li>~25% Town Economy &amp; Social (Giran/Dion/Gludio traders, Dwarf MANUFACTURE craft shops, social clan members)</li>
 *   <li>~45% Mid-Tier Hunting &amp; Constant Parties (level 20..stageCap across stage-open hunting hubs)</li>
 *   <li>~30% Starter / Early Progression (level 5..19 across the 5 starter villages)</li>
 * </ul>
 */
public final class PhantomWorldPopulator
{
	public enum Tier
	{
		TOWN_ECONOMY_SOCIAL,
		MID_HUNTING_CP,
		STARTER_EARLY
	}
	
	public record SpawnSpec(
		Tier tier,
		int level,
		String townKey,
		boolean preferCrafter,
		boolean openShopOnSpawn)
	{
	}
	
	private static final String[] TOWN_HUBS = { "giran", "giran", "dion", "dion", "gludio" };
	private static final String[] MID_HUBS_LOW = { "dion", "giran", "gludio", "gludin" };
	private static final String[] MID_HUBS_HIGH = { "giran", "oren", "aden", "hunters", "goddard", "dion" };
	private static final String[] STARTER_TOWNS = { "talkingisland", "elven", "darkelven", "orc", "dwarven" };
	
	public final AtomicLong plansGenerated = new AtomicLong();
	public final AtomicLong townTierSpawned = new AtomicLong();
	public final AtomicLong midTierSpawned = new AtomicLong();
	public final AtomicLong starterTierSpawned = new AtomicLong();
	public final AtomicLong craftersSpawned = new AtomicLong();
	
	private PhantomWorldPopulator()
	{
	}
	
	public static boolean isStageLivingPreset()
	{
		return "stage_living".equalsIgnoreCase(PhantomConfig.POPULATION_PRESET);
	}
	
	public static boolean isStarterPreset()
	{
		return !isStageLivingPreset();
	}
	
	/**
	 * Plans a stage-aware living world population for {@code count} phantoms.
	 * Strictly clamps every spawned level to {@code <= effectiveCap}.
	 * @param count number of phantoms to plan
	 * @param stageLevelCap current stage level cap (0 or negative = uncapped, defaults to 78)
	 * @param stageName stage label (e.g. "D", "C", "B", "A", "S")
	 * @return ordered list of {@link SpawnSpec}
	 */
	public List<SpawnSpec> planPopulation(int count, int stageLevelCap, String stageName)
	{
		final int n = Math.max(0, count);
		final List<SpawnSpec> specs = new ArrayList<>(n);
		if (n == 0)
		{
			return specs;
		}
		plansGenerated.incrementAndGet();
		
		final int effectiveCap = (stageLevelCap > 0) ? Math.min(80, stageLevelCap) : 78;
		final int townCount = (int) Math.round(n * 0.25);
		final int midCount = (int) Math.round(n * 0.45);
		final int starterCount = Math.max(0, n - townCount - midCount);
		
		// 1. Town Economy & Social (~25%): Giran / Dion / Gludio traders, Dwarf crafters, social members.
		final int townMinLv = Math.min(20, effectiveCap);
		final int townMaxLv = effectiveCap;
		for (int i = 0; i < townCount; i++)
		{
			final int lv = clampLevel(randomBetween(townMinLv, townMaxLv), effectiveCap);
			final String town = resolveTown(TOWN_HUBS[i % TOWN_HUBS.length]);
			final boolean crafter = (effectiveCap >= 20) && ((i % 3) == 0);
			final boolean openShop = crafter || ((i % 2) == 0);
			specs.add(new SpawnSpec(Tier.TOWN_ECONOMY_SOCIAL, lv, town, crafter, openShop));
		}
		
		// 2. Mid-Tier Hunting & CPs (~45%): 20..cap (scaled smoothly for higher stages).
		final int midMinLv = effectiveCap >= 60 ? 35 : (effectiveCap >= 50 ? 25 : Math.min(20, effectiveCap));
		final int midMaxLv = effectiveCap;
		final String[] midHubs = effectiveCap >= 52 ? MID_HUBS_HIGH : MID_HUBS_LOW;
		for (int i = 0; i < midCount; i++)
		{
			final int lv = clampLevel(randomBetween(midMinLv, midMaxLv), effectiveCap);
			final String town = resolveTown(midHubs[i % midHubs.length]);
			specs.add(new SpawnSpec(Tier.MID_HUNTING_CP, lv, town, false, false));
		}
		
		// 3. Starter / Early Progression (~30%): 5..19 across the 5 starter villages.
		final int starterMinLv = Math.min(5, effectiveCap);
		final int starterMaxLv = Math.min(19, effectiveCap);
		for (int i = 0; i < starterCount; i++)
		{
			final int lv = clampLevel(randomBetween(starterMinLv, starterMaxLv), effectiveCap);
			final String town = resolveTown(STARTER_TOWNS[i % STARTER_TOWNS.length]);
			specs.add(new SpawnSpec(Tier.STARTER_EARLY, lv, town, false, false));
		}
		
		return specs;
	}
	
	/** Live helper reading current stage cap & name from {@link PhantomStage}. */
	public List<SpawnSpec> planForCurrentStage(int count)
	{
		final int cap = PhantomStage.levelCap();
		final String stageName = PhantomStage.enabled() ? PhantomStage.name(PhantomStage.current()) : "FREE";
		return planPopulation(count, cap, stageName);
	}
	
	public void recordSpawned(SpawnSpec spec)
	{
		if (spec == null)
		{
			return;
		}
		switch (spec.tier())
		{
			case TOWN_ECONOMY_SOCIAL -> townTierSpawned.incrementAndGet();
			case MID_HUNTING_CP -> midTierSpawned.incrementAndGet();
			case STARTER_EARLY -> starterTierSpawned.incrementAndGet();
		}
		if (spec.preferCrafter())
		{
			craftersSpawned.incrementAndGet();
		}
	}
	
	public String stats()
	{
		return "populator[preset=" + PhantomConfig.POPULATION_PRESET
			+ " town=" + townTierSpawned.get()
			+ " mid=" + midTierSpawned.get()
			+ " starter=" + starterTierSpawned.get()
			+ " crafters=" + craftersSpawned.get() + "]";
	}
	
	private static int clampLevel(int lv, int cap)
	{
		return Math.max(1, Math.min(cap, lv));
	}
	
	private static int randomBetween(int min, int max)
	{
		if (max <= min)
		{
			return min;
		}
		return Rnd.get(min, max);
	}
	
	private static String resolveTown(String preferred)
	{
		if ((preferred != null) && (PhantomConfig.TOWNS.containsKey(preferred) || (PhantomInterludeAtlas.getTownHub(preferred) != null)))
		{
			return preferred;
		}
		if (PhantomConfig.TOWNS.containsKey("giran"))
		{
			return "giran";
		}
		return preferred == null ? "giran" : preferred;
	}
	
	public static PhantomWorldPopulator getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomWorldPopulator INSTANCE = new PhantomWorldPopulator();
	}
}
