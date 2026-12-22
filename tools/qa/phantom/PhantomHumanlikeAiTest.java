import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatRouter;

/**
 * Automated JDK 27 verification harness for Human-like Phantom AI upgrade.
 */
public final class PhantomHumanlikeAiTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("[PASS] " + name + (detail != null ? " :: " + detail : ""));
		}
		else
		{
			failed++;
			System.err.println("[FAIL] " + name + (detail != null ? " :: " + detail : ""));
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		final Path repoRoot = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
		final Path distGame = repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game");
		
		// 1. PhantomPersona determinism
		final PhantomPersona p1a = PhantomPersona.of(268435457, "Korsar77");
		final PhantomPersona p1b = PhantomPersona.of(268435457, "Korsar77");
		check("persona.determinism",
			(p1a.archetype() == p1b.archetype())
				&& (p1a.pvpStyle() == p1b.pvpStyle())
				&& (p1a.chatterFactor() == p1b.chatterFactor())
				&& (p1a.afkTendency() == p1b.afkTendency())
				&& (p1a.sessionMinutes() == p1b.sessionMinutes())
				&& (p1a.peakHour() == p1b.peakHour())
				&& (p1a.gearVarianceOffset() == p1b.gearVarianceOffset()),
			"archetype=" + p1a.archetype() + " pvp=" + p1a.pvpStyle() + " session=" + p1a.sessionMinutes() + "m peak=" + p1a.peakHour() + "h");
		
		// 2. Archetype distribution across 1000 characters
		final Map<PhantomPersona.Archetype, Integer> archCounts = new EnumMap<>(PhantomPersona.Archetype.class);
		final Set<Integer> gearOffsets = new HashSet<>();
		for (int i = 0; i < 1000; i++)
		{
			final PhantomPersona p = PhantomPersona.of(100000 + i, "Hero" + i);
			archCounts.merge(p.archetype(), 1, Integer::sum);
			gearOffsets.add(p.gearVarianceOffset());
		}
		check("persona.archetype_distribution",
			(archCounts.size() == 5)
				&& archCounts.values().stream().allMatch(c -> (c >= 70) && (c <= 420)),
			archCounts.toString());
		check("persona.gear_variance_spread",
			gearOffsets.contains(-1) && gearOffsets.contains(0) && gearOffsets.contains(1) && gearOffsets.contains(2) && gearOffsets.contains(3),
			"offsets=" + gearOffsets);
		
		// 3. Diurnal 24h online curve shape: night < morning < daytime < prime-time
		final double night04 = PhantomPersona.diurnalMultiplier(4);
		final double morning09 = PhantomPersona.diurnalMultiplier(9);
		final double day14 = PhantomPersona.diurnalMultiplier(14);
		final double prime20 = PhantomPersona.diurnalMultiplier(20);
		final int popNight = PhantomPersona.targetOnlineCount(100, 4);
		final int popDay = PhantomPersona.targetOnlineCount(100, 14);
		final int popPrime = PhantomPersona.targetOnlineCount(100, 20);
		check("diurnal.curve_shape",
			(night04 < morning09) && (morning09 < day14) && (day14 < prime20)
				&& (popNight < popDay) && (popDay < popPrime) && (popPrime >= 90) && (popNight <= 35),
			String.format("04h=%.2f(%d) 09h=%.2f 14h=%.2f(%d) 20h=%.2f(%d)", night04, popNight, morning09, day14, popDay, prime20, popPrime));
		
		// 4. Non-uniform human jittered timing
		final Set<Long> delaySamples = new HashSet<>();
		boolean delayInBounds = true;
		for (int i = 0; i < 200; i++)
		{
			final long d = PhantomPersona.humanDelayMs(8_000, 35_000);
			if ((d < 8_000) || (d > 35_000))
			{
				delayInBounds = false;
			}
			delaySamples.add(d);
		}
		check("timing.human_jitter_non_uniform",
			delayInBounds && (delaySamples.size() > 100),
			"uniqueSamples=" + delaySamples.size() + "/200");
		
		// 5. Natural loot delay (>0ms, within [350, 1400], jittered)
		final Set<Long> lootSamples = new HashSet<>();
		boolean lootOk = true;
		for (int i = 0; i < 150; i++)
		{
			final long d = PhantomBrain.computeLootDelayMs();
			if ((d < 350) || (d > 1400))
			{
				lootOk = false;
			}
			lootSamples.add(d);
		}
		check("combat.natural_loot_delay",
			lootOk && (lootSamples.size() > 50),
			"uniqueLootDelays=" + lootSamples.size() + "/150");
		
		// 6. PvP persona decision & low-HP retreat override
		check("social.pvp_decision_matrix",
			(PhantomBrain.decidePvpAction(PhantomPersona.PvpStyle.FIGHT_BACK, 0.85) == PhantomPersona.PvpStyle.FIGHT_BACK)
				&& (PhantomBrain.decidePvpAction(PhantomPersona.PvpStyle.KITE_AND_FIGHT, 0.70) == PhantomPersona.PvpStyle.KITE_AND_FIGHT)
				&& (PhantomBrain.decidePvpAction(PhantomPersona.PvpStyle.RETREAT_SOE, 0.90) == PhantomPersona.PvpStyle.RETREAT_SOE)
				&& (PhantomBrain.decidePvpAction(PhantomPersona.PvpStyle.FIGHT_BACK, 0.20) == PhantomPersona.PvpStyle.RETREAT_SOE),
			"HP<30% forces RETREAT_SOE");
		
		// 7. Ranged kiting null-safety and method contracts
		check("combat.ranged_kite_contract",
			(PhantomBrain.computeKiteLocation(null, null, 260) == null) && !PhantomBrain.isRangedClass(null),
			"null-safe static contract verified");
		
		// 8. Chat typing delay proportionality (2000..6000ms)
		long shortSum = 0;
		long longSum = 0;
		boolean typingBoundsOk = true;
		for (int i = 0; i < 100; i++)
		{
			final long s = PhantomChatRouter.computeTypingDelayMs("спс!");
			final long l = PhantomChatRouter.computeTypingDelayMs("собираю пати в каты на часик, нужен хил и спойл, пишите в пм");
			if ((s < 2000) || (s > 6000) || (l < 2000) || (l > 6000))
			{
				typingBoundsOk = false;
			}
			shortSum += s;
			longSum += l;
		}
		final long shortAvg = shortSum / 100;
		final long longAvg = longSum / 100;
		check("chat.typing_delay_proportional",
			typingBoundsOk && (longAvg > (shortAvg + 1500)),
			"shortAvg=" + shortAvg + "ms longAvg=" + longAvg + "ms");
		
		// 9. phantom_chat_ru.txt template integrity
		final Path ruChat = distGame.resolve("data/phantom/phantom_chat_ru.txt");
		final Map<String, List<String>> sections = new HashMap<>();
		try (BufferedReader r = Files.newBufferedReader(ruChat, StandardCharsets.UTF_8))
		{
			String sec = null;
			String line;
			while ((line = r.readLine()) != null)
			{
				line = line.strip();
				if (line.isEmpty() || line.startsWith("#"))
				{
					continue;
				}
				if (line.startsWith("[") && line.endsWith("]"))
				{
					sec = line.substring(1, line.length() - 1).trim().toLowerCase();
					sections.computeIfAbsent(sec, k -> new ArrayList<>());
				}
				else if (sec != null)
				{
					sections.computeIfAbsent(sec, k -> new ArrayList<>()).add(line);
				}
			}
		}
		final String[] requiredSections =
		{
			"social_thanks",
			"social_ks",
			"social_ks_polite",
			"social_pvp",
			"amb_lfp_x1",
			"amb_town_x1"
		};
		boolean chatSectionsOk = true;
		for (String rs : requiredSections)
		{
			if (!sections.containsKey(rs) || (sections.get(rs).size() < 4))
			{
				chatSectionsOk = false;
			}
		}
		check("chat.ru_templates_integrity",
			chatSectionsOk && sections.values().stream().noneMatch(List::isEmpty),
			"totalSections=" + sections.size() + " social_thanks=" + sections.getOrDefault("social_thanks", List.of()).size());
		
		// 10. Production default invariants
		final Properties phantomIni = new Properties();
		try (BufferedReader r = Files.newBufferedReader(distGame.resolve("config/Custom/Phantom.ini"), StandardCharsets.UTF_8))
		{
			phantomIni.load(r);
		}
		final Properties ratesIni = new Properties();
		try (BufferedReader r = Files.newBufferedReader(distGame.resolve("config/Rates.ini"), StandardCharsets.UTF_8))
		{
			ratesIni.load(r);
		}
		final Properties stageIni = new Properties();
		try (BufferedReader r = Files.newBufferedReader(distGame.resolve("config/Custom/ServerStage.ini"), StandardCharsets.UTF_8))
		{
			stageIni.load(r);
		}
		final Properties fakeIni = new Properties();
		try (BufferedReader r = Files.newBufferedReader(distGame.resolve("config/Custom/FakePlayers.ini"), StandardCharsets.UTF_8))
		{
			fakeIni.load(r);
		}
		check("invariants.phantom_ini_defaults",
			"True".equalsIgnoreCase(phantomIni.getProperty("Enabled", "").trim())
				&& "60".equals(phantomIni.getProperty("AutoSpawnCount", "").trim())
				&& phantomIni.getProperty("GrokApiKey", "").trim().isEmpty()
				&& "template".equalsIgnoreCase(phantomIni.getProperty("ChatBrain", "").trim())
				&& "True".equalsIgnoreCase(phantomIni.getProperty("DiurnalEnabled", "").trim())
				&& "8".equals(phantomIni.getProperty("TownErrandWaitMinSec", "").trim())
				&& "35".equals(phantomIni.getProperty("TownErrandWaitMaxSec", "").trim()),
			"Enabled=True AutoSpawnCount=60 GrokApiKey='' ChatBrain=template");
		check("invariants.server_rates_stage_fake",
			"1".equals(ratesIni.getProperty("RateXp", "").trim())
				&& "1".equals(ratesIni.getProperty("RateSp", "").trim())
				&& "D".equalsIgnoreCase(stageIni.getProperty("StartStage", "").trim())
				&& "False".equalsIgnoreCase(fakeIni.getProperty("EnableFakePlayers", "").trim()),
			"RateXp=1 RateSp=1 StartStage=D EnableFakePlayers=False");
		
		System.out.println("SUMMARY: passed=" + passed + " failed=" + failed);
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
