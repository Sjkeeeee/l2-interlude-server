import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData.QuestStep;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestData;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestData.Kind;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestData.SideQuestDef;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomSideQuestEngine;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/** Unit verification for phantom side quests: lv6/lv9-12 newbie shot quests and lv21+ village adena quests. */
public final class PhantomSideQuestsTest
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
	
	private static Path questsDir()
	{
		for (String p : new String[] { "L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/quests", "dist/game/data/scripts/quests", "../L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/quests" })
		{
			if (Files.isDirectory(Path.of(p)))
			{
				return Path.of(p);
			}
		}
		throw new IllegalStateException("quests dir not found");
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path qd = questsDir();
		
		// 1. Steps cover every cond used by each real side quest script.
		boolean allCovered = true;
		int n = 0;
		for (SideQuestDef d : PhantomSideQuestData.all())
		{
			n++;
			final String src = Files.readString(qd.resolve(d.questName()).resolve(d.questName() + ".java"), StandardCharsets.UTF_8);
			final Set<Integer> conds = new HashSet<>();
			conds.add(1);
			final java.util.regex.Matcher m = java.util.regex.Pattern.compile("setCond\\s*\\(\\s*(\\d+)").matcher(src);
			while (m.find())
			{
				conds.add(Integer.parseInt(m.group(1)));
			}
			final Set<Integer> covered = new HashSet<>();
			for (QuestStep st : PhantomSideQuestData.stepsOf(d.questId()))
			{
				covered.add(st.cond());
				if (st.targetIds().length == 0)
				{
					allCovered = false;
					System.err.println("Quest " + d.questId() + " has a step without a target");
				}
			}
			for (int c : conds)
			{
				if (!covered.contains(c))
				{
					allCovered = false;
					System.err.println("Quest " + d.questId() + " has no step for cond " + c);
				}
			}
			// Start NPC in the script matches the registry.
			if (!src.contains("addStartNpc(") )
			{
				allCovered = false;
			}
		}
		check("15 side quests registered (5 lv6, 8 lv9-12, 2 adena)", n == 15);
		check("Scripted steps cover every cond used by each real side quest script", allCovered);
		
		// 2. Script facts: start NPC, min level and race checks match the registry.
		boolean facts = true;
		for (SideQuestDef d : PhantomSideQuestData.all())
		{
			final String src = Files.readString(qd.resolve(d.questName()).resolve(d.questName() + ".java"), StandardCharsets.UTF_8);
			final boolean npcConst = src.matches("(?s).*addStartNpc\\(" + d.startNpcId() + "\\).*") || src.matches("(?s).*=\\s*" + d.startNpcId() + ";.*addStartNpc\\([A-Z_]+\\).*");
			if (!npcConst)
			{
				facts = false;
				System.err.println("Quest " + d.questId() + " start NPC " + d.startNpcId() + " not found in script");
			}
			if ((d.race() != null) && (d.questId() != 257) && !src.contains("player.getRace() != Race." + d.race().name()))
			{
				facts = false;
				System.err.println("Quest " + d.questId() + " race check " + d.race() + " not found in script");
			}
			if ((d.race() == null) && src.contains("player.getRace() != Race."))
			{
				facts = false;
				System.err.println("Quest " + d.questId() + " has a race check but registry says any race");
			}
			if (!src.contains("getLevel() < " + d.minLevel()))
			{
				facts = false;
				System.err.println("Quest " + d.questId() + " min level " + d.minLevel() + " not found in script");
			}
		}
		check("Start NPC, min level and race checks of every side quest match its real script", facts);
		
		// 3. Race / class restrictions.
		check("lv6 Human -> Q257", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 6, 0, 0, Set.of(), false) == 257);
		check("lv6 Elf -> Q260", PhantomSideQuestData.choose(Race.ELF, PlayerClass.ELVEN_FIGHTER, 6, 0, 0, Set.of(), false) == 260);
		check("lv6 Dark Elf -> Q265", PhantomSideQuestData.choose(Race.DARK_ELF, PlayerClass.DARK_FIGHTER, 6, 0, 0, Set.of(), false) == 265);
		check("lv6 Orc -> Q273", PhantomSideQuestData.choose(Race.ORC, PlayerClass.ORC_FIGHTER, 6, 0, 0, Set.of(), false) == 273);
		check("lv6 Dwarf -> Q293", PhantomSideQuestData.choose(Race.DWARF, PlayerClass.DWARVEN_FIGHTER, 6, 0, 0, Set.of(), false) == 293);
		check("lv5 takes no shot quest", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 5, 0, 0, Set.of(), false) == 0);
		check("lv9 Human fighter -> Q101", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 9, 0, 1, Set.of(), false) == 101);
		check("lv9 Human mystic waits for Q104 at lv10", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.MAGE, 9, 0, 1, Set.of(), false) == 0);
		check("lv10 Human mystic -> Q104", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.MAGE, 10, 0, 1, Set.of(), false) == 104);
		check("lv10 Elf -> Q105", PhantomSideQuestData.choose(Race.ELF, PlayerClass.ELVEN_MAGE, 10, 0, 1, Set.of(), false) == 105);
		check("lv10 Dark Elf -> Q106", PhantomSideQuestData.choose(Race.DARK_ELF, PlayerClass.DARK_MAGE, 10, 0, 1, Set.of(), false) == 106);
		check("lv10 Dwarf -> Q108", PhantomSideQuestData.choose(Race.DWARF, PlayerClass.DWARVEN_FIGHTER, 10, 0, 1, Set.of(), false) == 108);
		check("lv11 Orc has no lv10 shot quest yet (Q107 opens at lv12)", PhantomSideQuestData.choose(Race.ORC, PlayerClass.ORC_FIGHTER, 11, 0, 1, Set.of(), false) == 0);
		check("lv12 Orc -> Q107", PhantomSideQuestData.choose(Race.ORC, PlayerClass.ORC_FIGHTER, 12, 0, 1, Set.of(), false) == 107);
		check("lv12 Elf after Q105 -> Q102", PhantomSideQuestData.choose(Race.ELF, PlayerClass.ELVEN_FIGHTER, 12, 0, 1, Set.of(105), false) == 102);
		check("lv11 Dark Elf after Q106 -> Q103", PhantomSideQuestData.choose(Race.DARK_ELF, PlayerClass.DARK_FIGHTER, 11, 0, 1, Set.of(106), false) == 103);
		check("both shot packs received -> no shot quest", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 12, 0, 2, Set.of(), false) == 0);
		check("lv19+ no new shot quest", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 19, 0, 0, Set.of(), false) == 0);
		
		// 4. Adena quests.
		check("lv21 Dark Elf -> Q324 Sweetest Venom", PhantomSideQuestData.choose(Race.DARK_ELF, PlayerClass.DARK_FIGHTER, 21, 0, 2, Set.of(), true) == 324);
		check("lv21 Human -> Q317 Catch the Wind", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 21, 0, 2, Set.of(), true) == 317);
		check("lv21 Elf -> Q317 Catch the Wind", PhantomSideQuestData.choose(Race.ELF, PlayerClass.ELVEN_FIGHTER, 21, 0, 2, Set.of(), true) == 317);
		check("lv21 Orc -> Q317", PhantomSideQuestData.choose(Race.ORC, PlayerClass.ORC_FIGHTER, 21, 0, 2, Set.of(), true) == 317);
		check("lv21 Dwarf -> Q317", PhantomSideQuestData.choose(Race.DWARF, PlayerClass.DWARVEN_FIGHTER, 21, 0, 2, Set.of(), true) == 317);
		check("lv20 no adena quest yet", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 20, 0, 2, Set.of(), true) == 0);
		check("lv31 adena quest no longer pays", PhantomSideQuestData.choose(Race.DARK_ELF, PlayerClass.DARK_FIGHTER, 31, 0, 2, Set.of(), true) == 0);
		check("adena session not allowed -> no adena quest", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 24, 0, 2, Set.of(), false) == 0);
		check("started side quest is resumed first", PhantomSideQuestData.choose(Race.HUMAN, PlayerClass.FIGHTER, 22, 317, 2, Set.of(), false) == 317);
		
		// 5. Adena session limits.
		final long now = 10_000_000_000L;
		check("first adena session allowed", PhantomSideQuestEngine.adenaSessionAllowed(50000, 0, 0, 21, now));
		check("cooldown blocks right after a session even if adena is low", !PhantomSideQuestEngine.adenaSessionAllowed(100, now - 60_000L, 21, 21, now));
		final long afterCooldown = now - ((PhantomConfig.SIDE_QUEST_ADENA_COOLDOWN_MIN + 1) * 60_000L);
		check("low adena after cooldown -> session", PhantomSideQuestEngine.adenaSessionAllowed(100, afterCooldown, 21, 21, now));
		check("rich and same level, interval not passed -> no session", !PhantomSideQuestEngine.adenaSessionAllowed(500000, afterCooldown, 21, 21, now));
		check("leveled since last session -> leveling session", PhantomSideQuestEngine.adenaSessionAllowed(500000, afterCooldown, 21, 22, now));
		check("interval passed -> leveling session", PhantomSideQuestEngine.adenaSessionAllowed(500000, now - ((PhantomConfig.SIDE_QUEST_ADENA_INTERVAL_MIN + 1) * 60_000L), 25, 25, now));
		check("turn-ins per session is bounded", (PhantomConfig.SIDE_QUEST_ADENA_TURNINS_PER_SESSION >= 1) && (PhantomConfig.SIDE_QUEST_ADENA_TURNINS_PER_SESSION <= 10));
		
		// 6. Dialog links: quit / end-contract links are never clicked, even when listed first.
		final String q265 = Files.readString(qd.resolve("Q00265_BondsOfSlavery").resolve("30357-04.htm"), StandardCharsets.UTF_8);
		List<String> ev = PhantomSideQuestEngine.extractQuestEvents(q265, "Q00265_BondsOfSlavery", PhantomSideQuestData.get(265).quitEvents());
		check("Q265 progress page: quit link (listed first) skipped", !ev.contains("30357-06.htm"));
		final String q317 = Files.readString(qd.resolve("Q00317_CatchTheWind").resolve("30361-07.htm"), StandardCharsets.UTF_8);
		ev = PhantomSideQuestEngine.extractQuestEvents(q317, "Q00317_CatchTheWind", PhantomSideQuestData.get(317).quitEvents());
		check("Q317 reward page: 'end the Contract' skipped, 'continue' kept", !ev.contains("30361-08.htm") && ev.contains("30361-09.htm"));
		final String q317b = Files.readString(qd.resolve("Q00317_CatchTheWind").resolve("30361-03.htm"), StandardCharsets.UTF_8);
		ev = PhantomSideQuestEngine.extractQuestEvents(q317b, "Q00317_CatchTheWind", PhantomSideQuestData.get(317).quitEvents());
		check("Q317 start page: accept link found", ev.contains("30361-04.htm"));
		final String q324 = Files.readString(qd.resolve("Q00324_SweetestVenom").resolve("30351-03.htm"), StandardCharsets.UTF_8);
		ev = PhantomSideQuestEngine.extractQuestEvents(q324, "Q00324_SweetestVenom", PhantomSideQuestData.get(324).quitEvents());
		check("Q324 start page: accept link found", ev.contains("30351-04.htm"));
		final String q107 = Files.readString(qd.resolve("Q00107_MercilessPunishment").resolve("30568-05.htm"), StandardCharsets.UTF_8);
		ev = PhantomSideQuestEngine.extractQuestEvents(q107, "Q00107_MercilessPunishment", PhantomSideQuestData.get(107).quitEvents());
		check("Q107 cond 3 page: quit skipped, continue kept", !ev.contains("30568-06.htm") && ev.contains("30568-07.htm"));
		final String q257 = Files.readString(qd.resolve("Q00257_TheGuardIsBusy").resolve("30039-02.htm"), StandardCharsets.UTF_8);
		ev = PhantomSideQuestEngine.extractQuestEvents(q257, "Q00257_TheGuardIsBusy", PhantomSideQuestData.get(257).quitEvents());
		check("Q257 start page: accept link found", ev.contains("30039-03.htm"));
		
		// 7. Config defaults.
		check("SideQuestsEnabled default True", PhantomConfig.SIDE_QUESTS_ENABLED);
		boolean toggles = true;
		for (SideQuestDef d : PhantomSideQuestData.all())
		{
			toggles &= PhantomConfig.sideQuestEnabled(d.questId());
		}
		check("every per-quest toggle defaults True", toggles);
		check("adena window default 21..30", (PhantomConfig.SIDE_QUEST_ADENA_MIN_LEVEL == 21) && (PhantomConfig.SIDE_QUEST_ADENA_MAX_LEVEL == 30));
		
		// 8. Q317 turn-in step only with 10+ shards; otherwise hunt.
		final QuestStep[] s317 = PhantomSideQuestData.stepsOf(317);
		check("Q317 cond 1: turn in at 10 shards, else hunt Lirein", (s317.length == 2) && s317[0].talk() && (s317[0].countMin() == 10) && !s317[1].talk());
		check("Q324 cond 2 returns to Astaron", (PhantomSideQuestData.stepsOf(324).length == 2) && PhantomSideQuestData.stepsOf(324)[1].talk() && (PhantomSideQuestData.stepsOf(324)[1].targetId() == 30351));
		check("Q104 uses Gallint's Oak Wand", PhantomSideQuestData.get(104).questWeaponIds().length == 1 && PhantomSideQuestData.get(104).questWeaponIds()[0] == 748);
		check("adena quests are Kind.ADENA", (PhantomSideQuestData.get(317).kind() == Kind.ADENA) && (PhantomSideQuestData.get(324).kind() == Kind.ADENA));
		
		System.out.println("PhantomSideQuestsTest passed=" + _passed + " failed=" + _failed);
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
