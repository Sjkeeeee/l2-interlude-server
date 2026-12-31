import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase;
import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.KbSpot;
import org.l2jmobius.gameserver.custom.phantom.PhantomKnowledgeBase.PartyBuffScenario;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta;

/** Offline checks for the Dot phantom knowledge base import. */
public final class PhantomKnowledgeBaseTest
{
	private static int passed = 0;
	private static int failed = 0;
	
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
		final Path kbDir = dist.resolve("config/phantom/kb");
		PhantomConfig.KNOWLEDGE_BASE_ENABLED = true;
		PhantomConfig.KNOWLEDGE_BASE_CHAT_ENABLED = true;
		PhantomConfig.KNOWLEDGE_BASE_SPOTS_ENABLED = true;
		PhantomConfig.KNOWLEDGE_BASE_PARTY_BUFFS_ENABLED = true;
		final PhantomKnowledgeBase kb = PhantomKnowledgeBase.getInstance();
		kb.load(kbDir);
		
		// 1. Loader parses all files with the expected row counts.
		final Map<String, Integer> expected = new HashMap<>();
		expected.put("locations", 81);
		expected.put("raid_bosses", 208);
		expected.put("party_buffs", 28);
		expected.put("professions", 31);
		expected.put("pvp", 46);
		expected.put("economy", 78);
		expected.put("chat_culture", 488);
		for (Map.Entry<String, Integer> e : expected.entrySet())
		{
			check("loader parses " + e.getKey() + " (" + kb.rowCount(e.getKey()) + "/" + e.getValue() + ")", kb.rowCount(e.getKey()) == e.getValue());
		}
		int total = 0;
		for (String s : PhantomKnowledgeBase.SECTIONS)
		{
			total += kb.rowCount(s);
			check("every row of " + s + " has a validation status", kb.countStatus(s, "matched") + kb.countStatus(s, "mismatched") + kb.countStatus(s, "unknown") == kb.rowCount(s));
		}
		check("total rows 960 (" + total + ")", total == 960);
		final List<List<String>> quoted = PhantomKnowledgeBase.parseCsv("a,b\n\"x, y\",\"line1\nline2\"\n\"say \"\"hi\"\"\",z\n");
		check("CSV parser handles quotes, commas and newlines", (quoted.size() == 3) && quoted.get(1).get(0).equals("x, y") && quoted.get(1).get(1).equals("line1\nline2") && quoted.get(2).get(0).equals("say \"hi\""));
		
		// 2. Content filter.
		check("filter rejects slur", !PhantomKnowledgeBase.isCleanCultureText("Перешел в стадию просиживания жопы в Гиране.", false));
		check("filter rejects ethnic slur", !PhantomKnowledgeBase.isCleanCultureText("ты жид какой-то", false));
		check("filter keeps herbs (хербы)", PhantomKnowledgeBase.isCleanCultureText("где падают хербы", false));
		check("filter rejects link", !PhantomKnowledgeBase.isCleanCultureText("заходи на https://example.ru", false));
		check("filter rejects domain", !PhantomKnowledgeBase.isCleanCultureText("смотри l2top.com", false));
		check("filter rejects RMT", !PhantomKnowledgeBase.isCleanCultureText("продам адену за рубли", false));
		check("filter rejects COL price", !PhantomKnowledgeBase.isCleanCultureText("Куплю кач, включен ПА за COL", false));
		check("filter rejects ad", !PhantomKnowledgeBase.isCleanCultureText("Открыт набор в клан", false));
		check("filter rejects contact", !PhantomKnowledgeBase.isCleanCultureText("ПМ в игре FIGAR0", false));
		check("filter rejects nickname token", !PhantomKnowledgeBase.isCleanCultureText("Кп клана Mas0ns", false));
		check("filter rejects clan name", !PhantomKnowledgeBase.isCleanCultureText("Клан Winter приглашает", false));
		check("filter keeps greeting", PhantomKnowledgeBase.isCleanCultureText("Всем привет!", false));
		check("filter keeps party call", PhantomKnowledgeBase.isCleanCultureText("рес плиз", false));
		check("term PM/privat kept", PhantomKnowledgeBase.isCleanCultureText("ПМ / приват", true));
		check("term with link rejected", !PhantomKnowledgeBase.isCleanCultureText("РБ http://x", true));
		boolean allClean = true;
		for (PhantomKnowledgeBase.CultureEntry e : kb.getChatLines())
		{
			allClean &= PhantomKnowledgeBase.isCleanCultureText(e.text(), false) && "matched".equals(kb.status("chat_culture", e.row()));
		}
		for (PhantomKnowledgeBase.CultureEntry e : kb.getTerms())
		{
			allClean &= PhantomKnowledgeBase.isCleanCultureText(e.text(), true) && "matched".equals(kb.status("chat_culture", e.row()));
		}
		check("every pooled culture line/term is clean and validated (" + kb.getChatLines().size() + " lines, " + kb.getTerms().size() + " terms)", allClean && !kb.getChatLines().isEmpty() && (kb.getTerms().size() == 78));
		check("culture line mapping: greeting -> ru_greet", PhantomKnowledgeBase.fitsSection("Приветствие/ответ", "ru_greet"));
		check("culture line mapping: trade never mapped", !PhantomKnowledgeBase.fitsSection("Торговля", "amb_trade") && !PhantomKnowledgeBase.fitsSection("Торговля", "ru_price"));
		PhantomConfig.KNOWLEDGE_BASE_CHAT_ENABLED = false;
		check("chat switch off keeps original line", "orig".equals(kb.maybeCultureLine("ru_greet", "orig")));
		PhantomConfig.KNOWLEDGE_BASE_CHAT_ENABLED = true;
		
		// 3. Spots only from validated rows.
		final List<KbSpot> spots = kb.getValidatedSpots();
		boolean spotsOk = !spots.isEmpty();
		for (KbSpot s : spots)
		{
			spotsOk &= "matched".equals(kb.status("locations", s.row()));
		}
		check("KB spots only from validated location rows (" + spots.size() + ")", spotsOk && (spots.size() == kb.countStatus("locations", "matched")));
		boolean levelOk = true;
		for (int lvl = 1; lvl <= 80; lvl++)
		{
			for (KbSpot s : kb.spotsForLevel(lvl))
			{
				levelOk &= "matched".equals(kb.status("locations", s.row())) && (lvl >= (s.minLevel() - 1)) && (lvl <= (s.maxLevel() + 1));
			}
		}
		check("spotsForLevel returns only validated rows of the level band", levelOk);
		PhantomConfig.KNOWLEDGE_BASE_SPOTS_ENABLED = false;
		check("spots switch off gives no KB spots", kb.spotsForLevel(20).isEmpty());
		PhantomConfig.KNOWLEDGE_BASE_SPOTS_ENABLED = true;
		
		// 4. Party/buff scenarios.
		final List<PartyBuffScenario> pb = kb.getPartyBuffScenarios();
		boolean pbOk = !pb.isEmpty();
		for (PartyBuffScenario s : pb)
		{
			pbOk &= "matched".equals(kb.status("party_buffs", s.row())) && !s.skillIds().isEmpty();
		}
		check("party/buff scenarios only validated rows with skill ids (" + pb.size() + ")", pbOk);
		final PhantomCombatMeta meta = PhantomCombatMeta.getInstance();
		meta.load(dist.resolve("config/phantom/meta"));
		final int metaCount = meta.getKnowledgeBasePartyBuffScenarios().size();
		check("combat meta exposes KB scenarios mapped to meta buff skill ids (" + metaCount + ")", metaCount <= pb.size());
		System.out.println("  meta-mapped party/buff scenarios: " + metaCount + " of " + pb.size());
		
		// 5. Defaults.
		final String ini = Files.readString(dist.resolve("config/Custom/Phantom.ini"));
		check("Phantom.ini keeps Enabled = True", ini.contains("\nEnabled = True"));
		check("Phantom.ini keeps AutoSpawnCount = 60", ini.contains("\nAutoSpawnCount = 60"));
		check("Phantom.ini KB keys default True", ini.contains("KnowledgeBaseEnabled = True") && ini.contains("KnowledgeBaseChatEnabled = True") && ini.contains("KnowledgeBaseSpotsEnabled = True") && ini.contains("KnowledgeBasePartyBuffsEnabled = True"));
		
		System.out.println("========================================");
		System.out.println("PhantomKnowledgeBaseTest: passed=" + passed + " failed=" + failed);
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
