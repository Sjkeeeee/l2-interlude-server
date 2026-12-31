import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGearKb;
import org.l2jmobius.gameserver.custom.phantom.PhantomGearKb.GearSet;
import org.l2jmobius.gameserver.custom.phantom.PhantomGearKb.MinKit;
import org.l2jmobius.gameserver.custom.phantom.PhantomGearKb.Priority;

/** Offline checks for the Dot gear / skills / buffs / consumables reference (config/phantom/kb/gear). */
public class PhantomGearProgressionTest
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
		Path dist = Paths.get("L2J_Mobius_CT_0_Interlude/dist/game");
		if (!Files.isDirectory(dist))
		{
			dist = Paths.get("dist/game");
		}
		final Path dir = dist.resolve("config/phantom/kb/gear");
		PhantomConfig.GEAR_PROGRESSION_ENABLED = true;
		final PhantomGearKb kb = new PhantomGearKb();
		kb.load(dir);
		
		check("skill priorities loaded: 13865", kb.skillRowCount() == 13865);
		check("gear sets loaded: 80", kb.gearSetCount() == 80);
		check("buff rows loaded: 1035", kb.buffRowCount() == 1035);
		check("consumable rows loaded: 485", kb.consumableRowCount() == 485);
		check("minimum kit rows loaded: 152", kb.minKitCount() == 152);
		
		// Skills: priorities per class.
		check("Human Fighter Lucky (194:1) is required", kb.priority(0, 194, 1) == Priority.REQUIRED);
		int skip = 0, req = 0;
		for (int c = 0; c < 119; c++)
		{
			for (int s = 1; s < 1500; s++)
			{
				if (kb.hasPriority(c, s, 1))
				{
					final Priority p = kb.priority(c, s, 1);
					if (p == Priority.SKIP) skip++;
					if (p == Priority.REQUIRED) req++;
				}
			}
		}
		check("priorities include required and skip ranks (req=" + req + ", skip=" + skip + ")", (req > 0) && (skip > 0));
		check("unknown skill defaults to useful", kb.priority(0, 99999, 1) == Priority.USEFUL);
		
		// Gear sets per archetype and band.
		final GearSet tankNg = kb.gearSet("tank", 5, false);
		check("tank NG economy weapon is Gladius 66", (tankNg != null) && (tankNg.weapon() == 66));
		check("tank NG economy has armor and jewels", (tankNg != null) && !tankNg.armor().isEmpty() && (tankNg.jewels().size() == 3));
		final GearSet tankRich = kb.gearSet("tank", 5, true);
		check("tank NG rich weapon is Falchion 68", (tankRich != null) && (tankRich.weapon() == 68) && tankRich.rich());
		final GearSet archerD = kb.gearSet("archer", 25, false);
		check("archer D band is level 20-39", (archerD != null) && (archerD.levelFrom() == 20) && (archerD.levelTo() == 39));
		for (String a : new String[] { "tank", "archer", "dagger", "nuker", "summoner", "healer", "buffer", "dwarf" })
		{
			boolean all = true;
			for (int lv : new int[] { 1, 10, 20, 39, 40, 51, 52, 60, 61, 75, 80 })
			{
				all &= (kb.gearSet(a, lv, false) != null) && (kb.gearSet(a, lv, true) != null);
			}
			check("gear sets cover levels 1-80 for " + a, all);
		}
		final GearSet dwarfD = kb.gearSet("dwarf", 30, false);
		check("dwarf set differs from tank set at D", (dwarfD != null) && (tankNg != null) && (dwarfD.weapon() != kb.gearSet("tank", 30, false).weapon()));
		
		// Consumables.
		check("NG soulshot 1835 sold by Dot shop NPCs", kb.shopNpcs(1835).size() > 5);
		check("scroll of escape 736 has shop NPCs", !kb.shopNpcs(736).isEmpty());
		boolean scen = false;
		for (var s : kb.scenarios())
		{
			if (s.archetype().equals("archer") && s.grade().equals("D") && s.usage().containsKey(1341))
			{
				scen = s.usage().get(1341)[1] >= s.usage().get(1341)[0];
			}
		}
		check("archer D scenario has arrow usage range", scen);
		check("40 usage scenarios", kb.scenarios().size() == 40);
		
		// Buffs.
		long buffer = kb.buffs().stream().filter(b -> b.section().equals("buffer")).count();
		long solo = kb.buffs().stream().filter(b -> b.section().equals("solo_item")).count();
		long newbie = kb.buffs().stream().filter(b -> b.section().equals("newbie")).count();
		check("buffer rows 789, solo item rows 74, newbie rows 11", (buffer == 789) && (solo == 74) && (newbie == 11));
		check("solo items include Haste Potion 734", kb.buffs().stream().anyMatch(b -> b.section().equals("solo_item") && (b.itemId() == 734)));
		
		// Minimum kit.
		final MinKit kit = kb.minKit("archer", 22);
		check("archer kit at 22 is band 20-24", (kit != null) && (kit.levelFrom() == 20) && (kit.levelTo() == 24));
		check("archer kit lists shots/arrows", (kit != null) && !kit.shots().isEmpty());
		for (String a : new String[] { "tank", "archer", "dagger", "nuker", "summoner", "healer", "buffer", "dwarf" })
		{
			check("minimum kit exists for " + a + " at 1 and 76", (kb.minKit(a, 1) != null) && (kb.minKit(a, 76) != null));
		}
		
		// Tampered row is ignored.
		final Path tmp = Files.createTempDirectory("gearkb");
		for (String f : List.of("skill_priorities.csv", "gear_sets.csv", "buffs.csv", "consumables.csv", "min_kit.csv", "validation.csv"))
		{
			Files.copy(dir.resolve(f), tmp.resolve(f), StandardCopyOption.REPLACE_EXISTING);
		}
		final List<String> lines = Files.readAllLines(tmp.resolve("gear_sets.csv"));
		lines.set(1, lines.get(1).replaceFirst(",66,", ",67,"));
		Files.write(tmp.resolve("gear_sets.csv"), lines);
		final PhantomGearKb kb2 = new PhantomGearKb();
		kb2.load(tmp);
		check("row edited after validation is ignored", kb2.gearSetCount() == 79);
		
		// Disabled switch loads nothing.
		PhantomConfig.GEAR_PROGRESSION_ENABLED = false;
		final PhantomGearKb kb3 = new PhantomGearKb();
		kb3.load(dir);
		check("GearProgressionEnabled=False loads nothing", kb3.gearSetCount() == 0);
		PhantomConfig.GEAR_PROGRESSION_ENABLED = true;
		
		// Config defaults in Phantom.ini.
		final String ini = Files.readString(dist.resolve("config/Custom/Phantom.ini"));
		for (String k : new String[] { "GearProgressionEnabled", "GearSkillLearningEnabled", "GearProgressionSetsEnabled", "GearConsumablesEnabled", "GearBuffDataEnabled", "GearMinKitGateEnabled" })
		{
			check(k + " default True", ini.lines().anyMatch(l -> l.trim().equals(k + " = True")));
		}
		check("StrictX1Economy stays True", ini.lines().anyMatch(l -> l.trim().equals("StrictX1Economy = True")));
		
		System.out.println("PhantomGearProgressionTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
