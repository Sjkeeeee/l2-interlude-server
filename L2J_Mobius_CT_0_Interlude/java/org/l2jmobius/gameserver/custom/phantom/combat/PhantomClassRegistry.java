/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: 31-Class Combat Profiles).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.combat.profiles.ArcherProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.BufferBardProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.DaggerProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.HealerProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.MeleeFighterProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.NukerProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.SpoilerProfile;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.SummonerProfiles;
import org.l2jmobius.gameserver.custom.phantom.combat.profiles.TankProfiles;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Registry mapping every Interlude {@link PlayerClass} (all 31 3rd-class branches plus all 0th/1st/2nd-class predecessors)
 * to its dedicated {@link CombatStrategy}.
 */
public final class PhantomClassRegistry
{
	private static final Map<PlayerClass, CombatStrategy> BY_CLASS = new EnumMap<>(PlayerClass.class);
	private static final Set<CombatStrategy> DISTINCT_PROFILES;
	private static final Set<Integer> ALL_SKILL_IDS;
	
	static
	{
		// 1. Daggers (3)
		register(DaggerProfiles.ADVENTURER, PlayerClass.ADVENTURER, PlayerClass.TREASURE_HUNTER, PlayerClass.ROGUE);
		register(DaggerProfiles.WIND_RIDER, PlayerClass.WIND_RIDER, PlayerClass.PLAINS_WALKER, PlayerClass.ELVEN_SCOUT);
		register(DaggerProfiles.GHOST_HUNTER, PlayerClass.GHOST_HUNTER, PlayerClass.ABYSS_WALKER, PlayerClass.ASSASSIN);
		
		// 2. Archers (3)
		register(ArcherProfiles.SAGITTARIUS, PlayerClass.SAGITTARIUS, PlayerClass.HAWKEYE);
		register(ArcherProfiles.MOONLIGHT_SENTINEL, PlayerClass.MOONLIGHT_SENTINEL, PlayerClass.SILVER_RANGER);
		register(ArcherProfiles.GHOST_SENTINEL, PlayerClass.GHOST_SENTINEL, PlayerClass.PHANTOM_RANGER);
		
		// 3. Tanks (4)
		register(TankProfiles.PHOENIX_KNIGHT, PlayerClass.PHOENIX_KNIGHT, PlayerClass.PALADIN, PlayerClass.KNIGHT);
		register(TankProfiles.HELL_KNIGHT, PlayerClass.HELL_KNIGHT, PlayerClass.DARK_AVENGER);
		register(TankProfiles.EVA_TEMPLAR, PlayerClass.EVA_TEMPLAR, PlayerClass.TEMPLE_KNIGHT, PlayerClass.ELVEN_KNIGHT, PlayerClass.ELVEN_FIGHTER);
		register(TankProfiles.SHILLIEN_TEMPLAR, PlayerClass.SHILLIEN_TEMPLAR, PlayerClass.SHILLIEN_KNIGHT, PlayerClass.PALUS_KNIGHT, PlayerClass.DARK_FIGHTER);
		
		// 4. Melee Fighters / Bruisers (5)
		register(MeleeFighterProfiles.DUELIST, PlayerClass.DUELIST, PlayerClass.GLADIATOR, PlayerClass.WARRIOR, PlayerClass.FIGHTER);
		register(MeleeFighterProfiles.DREADNOUGHT, PlayerClass.DREADNOUGHT, PlayerClass.WARLORD);
		register(MeleeFighterProfiles.TITAN, PlayerClass.TITAN, PlayerClass.DESTROYER, PlayerClass.ORC_RAIDER, PlayerClass.ORC_FIGHTER);
		register(MeleeFighterProfiles.GRAND_KHAVATARI, PlayerClass.GRAND_KHAVATARI, PlayerClass.TYRANT, PlayerClass.ORC_MONK);
		register(MeleeFighterProfiles.MAESTRO, PlayerClass.MAESTRO, PlayerClass.WARSMITH, PlayerClass.ARTISAN);
		
		// 5. Spoiler (1)
		register(SpoilerProfile.FORTUNE_SEEKER, PlayerClass.FORTUNE_SEEKER, PlayerClass.BOUNTY_HUNTER, PlayerClass.SCAVENGER, PlayerClass.DWARVEN_FIGHTER);
		
		// 6. Nukers (4)
		register(NukerProfiles.ARCHMAGE, PlayerClass.ARCHMAGE, PlayerClass.SORCERER, PlayerClass.WIZARD, PlayerClass.MAGE);
		register(NukerProfiles.SOULTAKER, PlayerClass.SOULTAKER, PlayerClass.NECROMANCER);
		register(NukerProfiles.MYSTIC_MUSE, PlayerClass.MYSTIC_MUSE, PlayerClass.SPELLSINGER, PlayerClass.ELVEN_WIZARD, PlayerClass.ELVEN_MAGE);
		register(NukerProfiles.STORM_SCREAMER, PlayerClass.STORM_SCREAMER, PlayerClass.SPELLHOWLER, PlayerClass.DARK_WIZARD, PlayerClass.DARK_MAGE);
		
		// 7. Summoners (3)
		register(SummonerProfiles.ARCANA_LORD, PlayerClass.ARCANA_LORD, PlayerClass.WARLOCK);
		register(SummonerProfiles.ELEMENTAL_MASTER, PlayerClass.ELEMENTAL_MASTER, PlayerClass.ELEMENTAL_SUMMONER);
		register(SummonerProfiles.SPECTRAL_MASTER, PlayerClass.SPECTRAL_MASTER, PlayerClass.PHANTOM_SUMMONER);
		
		// 8. Healers (3)
		register(HealerProfiles.CARDINAL, PlayerClass.CARDINAL, PlayerClass.BISHOP, PlayerClass.CLERIC);
		register(HealerProfiles.EVA_SAINT, PlayerClass.EVA_SAINT, PlayerClass.ELDER, PlayerClass.ORACLE);
		register(HealerProfiles.SHILLIEN_SAINT, PlayerClass.SHILLIEN_SAINT, PlayerClass.SHILLIEN_ELDER, PlayerClass.SHILLIEN_ORACLE);
		
		// 9. Buffers & Bards (5)
		register(BufferBardProfiles.HIEROPHANT, PlayerClass.HIEROPHANT, PlayerClass.PROPHET);
		register(BufferBardProfiles.SPECTRAL_DANCER, PlayerClass.SPECTRAL_DANCER, PlayerClass.BLADEDANCER);
		register(BufferBardProfiles.SWORD_MUSE, PlayerClass.SWORD_MUSE, PlayerClass.SWORDSINGER);
		register(BufferBardProfiles.DOMINATOR, PlayerClass.DOMINATOR, PlayerClass.OVERLORD);
		register(BufferBardProfiles.DOOMCRYER, PlayerClass.DOOMCRYER, PlayerClass.WARCRYER, PlayerClass.ORC_SHAMAN, PlayerClass.ORC_MAGE);
		
		final Set<CombatStrategy> profiles = new LinkedHashSet<>(BY_CLASS.values());
		DISTINCT_PROFILES = Collections.unmodifiableSet(profiles);
		
		final Set<Integer> skills = new LinkedHashSet<>(CommonSurvivalStrategy.INSTANCE.referencedSkillIds());
		for (CombatStrategy strategy : DISTINCT_PROFILES)
		{
			skills.addAll(strategy.referencedSkillIds());
		}
		ALL_SKILL_IDS = Collections.unmodifiableSet(skills);
	}
	
	private PhantomClassRegistry()
	{
	}
	
	private static void register(CombatStrategy strategy, PlayerClass... classes)
	{
		for (PlayerClass pc : classes)
		{
			BY_CLASS.put(pc, strategy);
		}
	}
	
	/** Resolves the combat strategy for any Interlude {@link PlayerClass} (never null). */
	public static CombatStrategy strategyFor(PlayerClass playerClass)
	{
		if (playerClass == null)
		{
			return MeleeFighterProfiles.DUELIST;
		}
		final CombatStrategy exact = BY_CLASS.get(playerClass);
		if (exact != null)
		{
			return exact;
		}
		return playerClass.isMage() ? NukerProfiles.ARCHMAGE : MeleeFighterProfiles.DUELIST;
	}
	
	/** @return all 31 distinct 3rd-class combat profiles. */
	public static Set<CombatStrategy> allProfiles()
	{
		return DISTINCT_PROFILES;
	}
	
	/** @return every PlayerClass mapping registered in this registry. */
	public static Map<PlayerClass, CombatStrategy> allMappings()
	{
		return Collections.unmodifiableMap(BY_CLASS);
	}
	
	/** @return every skill ID referenced across all 31 profiles and common survival rules. */
	public static Set<Integer> allReferencedSkillIds()
	{
		return ALL_SKILL_IDS;
	}
}
