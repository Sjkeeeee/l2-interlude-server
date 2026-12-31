/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestStep;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Newbie shot quests (lv6 and lv9-12) and the repeatable village adena quests, with scripted per-cond steps
 * in the same {@link QuestStep} model as the class quests ({@link PhantomClassQuestData}).
 * <p>
 * Evidence (dist/game/data/scripts/quests):
 * <ul>
 * <li>lv6, first newbie shot pack (NEWBIE_SHOTS_RECEIVED &lt; 1): Q00257 The Guard is Busy (Gilbert 30039, Talking Island, lv6, any race),
 * Q00260 Hunt the Orcs (Rayen 30221, Elven Village, Elf, lv6), Q00265 Chains of Slavery (Kristin 30357, Dark Elf Village, Dark Elf, lv6),
 * Q00273 Invaders of the Holy Land (Varkees 30566, Orc Village, Orc, lv6), Q00293 The Hidden Veins (Filaur 30535, Dwarven Village, Dwarf, lv6).</li>
 * <li>lv9-12, second newbie shot pack (NEWBIE_SHOTS_RECEIVED &lt; 2): Q00101 Sword of Solidarity (Roien 30008, Talking Island, Human, lv9),
 * Q00104 Spirit of Mirrors (Gallint 30017, Talking Island, Human, lv10), Q00105 Skirmish with the Orcs (Kendell 30218, Elven Village, Elf, lv10),
 * Q00106 Forgotten Truth (Thifiell 30358, Dark Elf Village, Dark Elf, lv10), Q00107 Merciless Punishment (Hatos 30568, Orc Village, Orc, lv12),
 * Q00108 Jumble, Tumble, Diamond Fuss (Gouph 30523, Dwarven Village, Dwarf, lv10).</li>
 * <li>repeatable adena (script minimum lv18): Q00324 Sweetest Venom (Astaron 30351, Dark Elf Village), Q00317 Catch the Wind (Rizraell 30361, Elven Village, any race).</li>
 * </ul>
 */
public final class PhantomSideQuestData
{
	public enum Kind
	{
		SHOTS_LV6,
		SHOTS_LV10,
		ADENA,
		ADENA_ONCE
	}
	
	/**
	 * @param race the only race that takes this quest (the start NPC race check; Q00257 has none but is the Talking Island/Human newbie quest), or null for any race
	 * @param mageOnly only mage classes (Q00104)
	 * @param fighterOnly only fighter classes (Q00101)
	 * @param maxLevel last level at which a not-yet-started quest is still taken
	 */
	public record SideQuestDef(int questId, String questName, Kind kind, int startNpcId, int minLevel, int maxLevel, Race race, boolean mageOnly, boolean fighterOnly, int[] talkNpcIds, int[] killMobIds, int[] questWeaponIds, int[] quitEvents)
	{
	}
	
	/** Last level at which the one-time shot quests are still started (the newbie shot packs stop being useful later). */
	public static final int SHOTS_MAX_START_LEVEL = 18;
	/** The adena quests open at lv18 in the scripts; phantoms start them at lv21, as the owner described. */
	public static final int ADENA_START_LEVEL = 21;
	/** Above this level the lv17-19 adena mobs no longer pay for the trip. */
	public static final int ADENA_MAX_LEVEL = 30;
	
	private static final List<SideQuestDef> DEFS = new ArrayList<>();
	private static final Map<Integer, SideQuestDef> BY_ID = new HashMap<>();
	private static final Map<Integer, QuestStep[]> STEPS = new HashMap<>();
	
	private static final int[] NONE = new int[0];
	private static final int MAXC = Integer.MAX_VALUE;
	
	private PhantomSideQuestData()
	{
	}
	
	private static QuestStep K(int cond, int... mobs)
	{
		return new QuestStep(cond, false, mobs, 0, 0, 0, 0, NONE, NONE, 0, 0, MAXC);
	}
	
	private static QuestStep T(int cond, int npc)
	{
		return new QuestStep(cond, true, new int[] { npc }, 0, 0, 0, 0, NONE, NONE, 0, 0, MAXC);
	}
	
	private static QuestStep when(QuestStep s, int[] has, int[] lacks)
	{
		return new QuestStep(s.cond(), s.talk(), s.targetIds(), s.respawnMobId(), s.spawnX(), s.spawnY(), s.spawnZ(), has, lacks, s.countItem(), s.countMin(), s.countMax());
	}
	
	private static QuestStep count(QuestStep s, int item, int min, int max)
	{
		return new QuestStep(s.cond(), s.talk(), s.targetIds(), s.respawnMobId(), s.spawnX(), s.spawnY(), s.spawnZ(), s.hasItems(), s.lacksItems(), item, min, max);
	}
	
	private static void def(SideQuestDef d, QuestStep[] steps)
	{
		DEFS.add(d);
		BY_ID.put(d.questId(), d);
		STEPS.put(d.questId(), steps);
	}
	
	static
	{
		// ---- lv6 newbie shot quests (repeatable for adena; the shot pack is given once, on the first turn-in)
		// Q00257 The Guard is Busy: Gilbert 30039 gives the Gludio Lord Mark (1084); orcs/werewolves drop amulets 752, necklaces 1085, fangs 1086.
		def(new SideQuestDef(257, "Q00257_TheGuardIsBusy", Kind.SHOTS_LV6, 30039, 6, SHOTS_MAX_START_LEVEL, Race.HUMAN, false, false, new int[] { 30039 }, new int[] { 20006, 20130, 20131, 20093, 20096, 20098, 20132, 20342, 20343 }, NONE, new int[] { 5 }), new QuestStep[] {
			when(T(1, 30039), new int[] { 752 }, NONE), when(T(1, 30039), new int[] { 1085 }, NONE), when(T(1, 30039), new int[] { 1086 }, NONE),
			K(1, 20006, 20130, 20131, 20093, 20096, 20098, 20132),
		});
		// Q00260 Hunt the Orcs: Rayen 30221; Kaboo Orcs drop amulets 1114 / necklaces 1115.
		def(new SideQuestDef(260, "Q00260_OrcHunting", Kind.SHOTS_LV6, 30221, 6, SHOTS_MAX_START_LEVEL, Race.ELF, false, false, new int[] { 30221 }, new int[] { 20468, 20469, 20470, 20471, 20472, 20473 }, NONE, new int[] { 6 }), new QuestStep[] {
			when(T(1, 30221), new int[] { 1114 }, NONE), when(T(1, 30221), new int[] { 1115 }, NONE),
			K(1, 20468, 20470, 20469, 20471, 20472, 20473),
		});
		// Q00265 Chains of Slavery: Kristin 30357; imps 20004/20005 drop shackles 1368.
		def(new SideQuestDef(265, "Q00265_BondsOfSlavery", Kind.SHOTS_LV6, 30357, 6, SHOTS_MAX_START_LEVEL, Race.DARK_ELF, false, false, new int[] { 30357 }, new int[] { 20004, 20005 }, NONE, new int[] { 6 }), new QuestStep[] {
			when(T(1, 30357), new int[] { 1368 }, NONE),
			K(1, 20004, 20005),
		});
		// Q00273 Invaders of the Holy Land: Varkees 30566; 20311-20313 drop black 1475 / red 1476 soulstones.
		def(new SideQuestDef(273, "Q00273_InvadersOfTheHolyLand", Kind.SHOTS_LV6, 30566, 6, SHOTS_MAX_START_LEVEL, Race.ORC, false, false, new int[] { 30566 }, new int[] { 20311, 20312, 20313 }, NONE, new int[] { 7 }), new QuestStep[] {
			when(T(1, 30566), new int[] { 1475 }, NONE), when(T(1, 30566), new int[] { 1476 }, NONE),
			K(1, 20311, 20312, 20313),
		});
		// Q00293 The Hidden Veins: Filaur 30535; Utuku Orcs drop chrysolite ore 1488 (and rarely map fragments, not needed for the shots).
		def(new SideQuestDef(293, "Q00293_TheHiddenVeins", Kind.SHOTS_LV6, 30535, 6, SHOTS_MAX_START_LEVEL, Race.DWARF, false, false, new int[] { 30535, 30539 }, new int[] { 20446, 20447, 20448 }, NONE, new int[] { 6 }), new QuestStep[] {
			when(T(1, 30535), new int[] { 1488 }, NONE), when(T(1, 30535), new int[] { 1490 }, NONE),
			K(1, 20446, 20447, 20448),
		});
		
		// ---- lv9-12 newbie shot quests (one-time)
		// Q00101 Sword of Solidarity (Human fighters, lv9): Roien 30008 -> Altran 30283 -> blade parts from 20361/20362 -> Altran -> Roien -> Altran.
		def(new SideQuestDef(101, "Q00101_SwordOfSolidarity", Kind.SHOTS_LV10, 30008, 9, SHOTS_MAX_START_LEVEL, Race.HUMAN, false, true, new int[] { 30008, 30283 }, new int[] { 20361, 20362 }, NONE, new int[0]), new QuestStep[] {
			T(1, 30283), K(2, 20361, 20362), T(3, 30283), T(4, 30008), T(5, 30283),
		});
		// Q00104 Spirit of Mirrors (Human mystics, lv10): Gallint 30017 gives 3 oak wands (748); each mirror 27003/27004/27005 must be killed
		// with an oak wand equipped in the right hand.
		def(new SideQuestDef(104, "Q00104_SpiritOfMirrors", Kind.SHOTS_LV10, 30017, 10, SHOTS_MAX_START_LEVEL, Race.HUMAN, true, false, new int[] { 30017, 30041, 30043, 30045 }, new int[] { 27003, 27004, 27005 }, new int[] { 748 }, new int[0]), new QuestStep[] {
			when(K(1, 27003), NONE, new int[] { 1135 }), when(K(1, 27004), NONE, new int[] { 1136 }), when(K(1, 27005), NONE, new int[] { 1137 }),
			when(K(2, 27003), NONE, new int[] { 1135 }), when(K(2, 27004), NONE, new int[] { 1136 }), when(K(2, 27005), NONE, new int[] { 1137 }),
			T(3, 30017),
		});
		// Q00105 Skirmish with the Orcs (Elf, lv10): Kendell 30218 gives a random order 1836-1839 naming the first chief,
		// then after the first torc a random order 1840-1843 naming the second chief.
		def(new SideQuestDef(105, "Q00105_SkirmishWithOrcs", Kind.SHOTS_LV10, 30218, 10, SHOTS_MAX_START_LEVEL, Race.ELF, false, false, new int[] { 30218 }, new int[] { 27059, 27060, 27061, 27062, 27064, 27065, 27067, 27068 }, NONE, new int[0]), new QuestStep[] {
			when(K(1, 27059), new int[] { 1836 }, NONE), when(K(1, 27060), new int[] { 1837 }, NONE), when(K(1, 27061), new int[] { 1838 }, NONE), when(K(1, 27062), new int[] { 1839 }, NONE),
			T(2, 30218),
			when(K(3, 27064), new int[] { 1840 }, NONE), when(K(3, 27065), new int[] { 1841 }, NONE), when(K(3, 27067), new int[] { 1842 }, NONE), when(K(3, 27068), new int[] { 1843 }, NONE),
			T(4, 30218),
		});
		// Q00106 Forgotten Truth (Dark Elf, lv10): Thifiell 30358 -> Kartia 30133 -> Tumran Orc Brigand 27070 -> Kartia -> Thifiell.
		def(new SideQuestDef(106, "Q00106_ForgottenTruth", Kind.SHOTS_LV10, 30358, 10, SHOTS_MAX_START_LEVEL, Race.DARK_ELF, false, false, new int[] { 30358, 30133 }, new int[] { 27070 }, NONE, new int[0]), new QuestStep[] {
			T(1, 30133), K(2, 27070), T(3, 30133), T(4, 30358),
		});
		// Q00107 Merciless Punishment (Orc, lv12): Hatos 30568 -> Parugon 30580 -> Baranka's Messenger 27041 x3 with Hatos in between.
		def(new SideQuestDef(107, "Q00107_MercilessPunishment", Kind.SHOTS_LV10, 30568, 12, SHOTS_MAX_START_LEVEL, Race.ORC, false, false, new int[] { 30568, 30580 }, new int[] { 27041 }, NONE, new int[] { 6 }), new QuestStep[] {
			T(1, 30580), K(2, 27041), T(3, 30568), K(4, 27041), T(5, 30568), K(6, 27041), T(7, 30568),
		});
		// Q00108 Jumble, Tumble, Diamond Fuss (Dwarf, lv10): Gouph -> Reep -> Torocco -> Maron -> Brunon -> gems from goblin brigands -> Brunon -> Gouph -> Brunon -> Murdoc -> Airy -> Blade Bat -> Gouph.
		def(new SideQuestDef(108, "Q00108_JumbleTumbleDiamondFuss", Kind.SHOTS_LV10, 30523, 10, SHOTS_MAX_START_LEVEL, Race.DWARF, false, false, new int[] { 30523, 30516, 30555, 30529, 30526, 30521, 30522 }, new int[] { 20323, 20324, 20480 }, NONE, new int[0]), new QuestStep[] {
			T(1, 30516), T(2, 30555), T(3, 30529), T(4, 30526), K(5, 20323, 20324), T(6, 30526), T(7, 30523), T(8, 30526), T(9, 30521), T(10, 30522), K(11, 20480), T(12, 30523),
		});
		// Q00102 Sea of Spores Fever (Elf, lv12) and Q00103 Spirit of Craftsman (Dark Elf, lv11): the second shot quest of those races.
		def(new SideQuestDef(102, "Q00102_SeaOfSporesFever", Kind.SHOTS_LV10, 30284, 12, SHOTS_MAX_START_LEVEL, Race.ELF, false, false, new int[] { 30284, 30156, 30217, 30219, 30221, 30285 }, new int[] { 20013, 20019 }, NONE, new int[0]), new QuestStep[] {
			T(1, 30156), K(2, 20013, 20019), T(3, 30156), T(4, 30284),
			when(T(5, 30156), new int[] { 1130 }, NONE), when(T(5, 30217), new int[] { 1131 }, NONE), when(T(5, 30219), new int[] { 1132 }, NONE), when(T(5, 30221), new int[] { 1133 }, NONE), when(T(5, 30285), new int[] { 1134 }, NONE),
			T(6, 30284),
		});
		def(new SideQuestDef(103, "Q00103_SpiritOfCraftsman", Kind.SHOTS_LV10, 30307, 11, SHOTS_MAX_START_LEVEL, Race.DARK_ELF, false, false, new int[] { 30307, 30132, 30144 }, new int[] { 20455, 20517, 20518, 20015, 20020 }, NONE, new int[0]), new QuestStep[] {
			T(1, 30132), T(2, 30144), K(3, 20455, 20517, 20518), T(4, 30144), T(5, 30132), K(6, 20015, 20020), T(7, 30132), T(8, 30307),
		});
		
		// ---- one-time lv21 adena quests: kill one named quest monster and return its drop.
		def(new SideQuestDef(164, "Q00164_BloodFiend", Kind.ADENA_ONCE, 30149, 21, Integer.MAX_VALUE, null, false, false, new int[] { 30149 }, new int[] { 27021 }, NONE, new int[0]), new QuestStep[] {
			K(1, 27021), T(2, 30149),
		});
		def(new SideQuestDef(170, "Q00170_DangerousSeduction", Kind.ADENA_ONCE, 30305, 21, Integer.MAX_VALUE, Race.DARK_ELF, false, false, new int[] { 30305 }, new int[] { 27022 }, NONE, new int[0]), new QuestStep[] {
			K(1, 27022), T(2, 30305),
		});

		// ---- repeatable village adena quests (script minimum lv18)
		// Q00324 Sweetest Venom: Astaron 30351, Dark Elf Village; 10 poison sacs (1077) from Prowlers/Poison Spiders/Arachnid Trackers -> cond 2 -> 5810 adena, quest exits repeatable.
		def(new SideQuestDef(324, "Q00324_SweetestVenom", Kind.ADENA, 30351, 18, ADENA_MAX_LEVEL, null, false, false, new int[] { 30351 }, new int[] { 20034, 20038, 20043 }, NONE, new int[0]), new QuestStep[] {
			K(1, 20038, 20043, 20034), T(2, 30351),
		});
		// Q00317 Catch the Wind: Rizraell 30361, Elven Village; wind shards (1078) from Lirein 20036 / Lirein Elder 20044, 40 adena each + 2988 for 10+.
		def(new SideQuestDef(317, "Q00317_CatchTheWind", Kind.ADENA, 30361, 18, ADENA_MAX_LEVEL, null, false, false, new int[] { 30361 }, new int[] { 20036, 20044 }, NONE, new int[] { 8 }), new QuestStep[] {
			count(T(1, 30361), 1078, 10, MAXC), K(1, 20036, 20044),
		});
	}
	
	public static List<SideQuestDef> all()
	{
		return DEFS;
	}
	
	public static SideQuestDef get(int questId)
	{
		return BY_ID.get(questId);
	}
	
	public static QuestStep[] stepsOf(int questId)
	{
		final QuestStep[] s = STEPS.get(questId);
		return (s == null) ? new QuestStep[0] : s.clone();
	}
	
	/** @return the scripted step for the current cond and quest items, or null. */
	public static QuestStep stepFor(org.l2jmobius.gameserver.entity.actor.Player player, int questId, int cond)
	{
		final QuestStep[] steps = STEPS.get(questId);
		if (steps == null)
		{
			return null;
		}
		for (QuestStep s : steps)
		{
			if ((s.cond() == cond) && ((player == null) || s.matches(player)))
			{
				return s;
			}
		}
		return null;
	}
	
	public static boolean enabled(SideQuestDef d)
	{
		if (!PhantomConfig.SIDE_QUESTS_ENABLED)
		{
			return false;
		}
		return PhantomConfig.sideQuestEnabled(d.questId());
	}
	
	/** Race/class/level rules of the real start NPC, plus the phantom scheduling window. */
	public static boolean eligible(SideQuestDef d, Race race, PlayerClass pc, int level, boolean alreadyStarted)
	{
		if ((d.race() != null) && (d.race() != race))
		{
			return false;
		}
		if ((d.questId() == 164) && (race == Race.DARK_ELF)) // Creamees refuses Dark Elves.
		{
			return false;
		}
		if (d.mageOnly() && !pc.isMage())
		{
			return false;
		}
		if (d.fighterOnly() && pc.isMage())
		{
			return false;
		}
		if (alreadyStarted)
		{
			return true;
		}
		final int min = (d.kind() == Kind.ADENA) ? Math.max(d.minLevel(), PhantomConfig.SIDE_QUEST_ADENA_MIN_LEVEL) : d.minLevel();
		final int max = (d.kind() == Kind.ADENA) ? PhantomConfig.SIDE_QUEST_ADENA_MAX_LEVEL : d.maxLevel();
		return (level >= min) && (level <= max);
	}
	
	/**
	 * Pure scheduling decision: which side quest a phantom should do now, or 0.
	 * @param startedSideQuest a side quest already in progress (resume it), or 0
	 * @param shotsReceived PlayerVariables.NEWBIE_SHOTS_RECEIVED
	 * @param done one-time quests already finished (completed state)
	 * @param adenaSessionAllowed adena quest allowed now (adena low or periodic leveling session, cooldown passed, session budget left)
	 */
	public static int choose(Race race, PlayerClass pc, int level, int startedSideQuest, int shotsReceived, java.util.Set<Integer> done, boolean adenaSessionAllowed)
	{
		if (!PhantomConfig.SIDE_QUESTS_ENABLED)
		{
			return 0;
		}
		if (startedSideQuest > 0)
		{
			final SideQuestDef s = BY_ID.get(startedSideQuest);
			if ((s != null) && enabled(s))
			{
				return startedSideQuest;
			}
		}
		// One-time shot quests first, lv6 pack before lv10 pack, in registry order.
		for (Kind kind : new Kind[] { Kind.SHOTS_LV6, Kind.SHOTS_LV10 })
		{
			if ((kind == Kind.SHOTS_LV6) && (shotsReceived >= 1))
			{
				continue;
			}
			if ((kind == Kind.SHOTS_LV10) && (shotsReceived >= 2))
			{
				continue;
			}
			for (SideQuestDef d : DEFS)
			{
				if ((d.kind() == kind) && enabled(d) && !done.contains(d.questId()) && eligible(d, race, pc, level, false))
				{
					return d.questId();
				}
			}
		}
		// One-time lv21 bounty: do it as soon as the level is reached, regardless of current adena.
		for (SideQuestDef d : DEFS)
		{
			if ((d.kind() == Kind.ADENA_ONCE) && enabled(d) && !done.contains(d.questId()) && eligible(d, race, pc, level, false))
			{
				return d.questId();
			}
		}
		if (adenaSessionAllowed)
		{
			final SideQuestDef adena = adenaQuestFor(race);
			if ((adena != null) && enabled(adena) && eligible(adena, race, pc, level, false))
			{
				return adena.questId();
			}
		}
		return 0;
	}
	
	/** Dark Elves do Sweetest Venom in their own village; everyone else does Catch the Wind in the Elven Village. */
	public static SideQuestDef adenaQuestFor(Race race)
	{
		return BY_ID.get((race == Race.DARK_ELF) ? 324 : 317);
	}
}
