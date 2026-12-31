import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.Exchange;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.ShadowAction;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.ShadowEnv;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Offline verification of newbie and shadow weapon coupons against the datapack. */
public final class PhantomWeaponCouponsTest
{
	private static int _passed;
	private static int _failed;
	private static Path _game;
	private static final Map<Integer, Element> ITEMS = new HashMap<>();

	private static void check(String name, boolean ok)
	{
		if (ok)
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

	private static String read(String rel) throws Exception
	{
		return Files.readString(_game.resolve(rel));
	}

	private static Document xml(Path p) throws Exception
	{
		final DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
		return f.newDocumentBuilder().parse(p.toFile());
	}

	private static String set(int id, String name)
	{
		final Element item = ITEMS.get(id);
		if (item == null)
		{
			return "";
		}
		final NodeList sets = item.getElementsByTagName("set");
		for (int i = 0; i < sets.getLength(); i++)
		{
			final Element e = (Element) sets.item(i);
			if (e.getAttribute("name").equals(name))
			{
				return e.getAttribute("val");
			}
		}
		return "";
	}

	private static Document list(int id) throws Exception
	{
		return xml(_game.resolve("data/multisell/" + id + ".xml"));
	}

	private static Set<Integer> npcs(Document d)
	{
		final Set<Integer> out = new HashSet<>();
		final NodeList l = d.getElementsByTagName("npc");
		for (int i = 0; i < l.getLength(); i++)
		{
			out.add(Integer.parseInt(l.item(i).getTextContent().trim()));
		}
		return out;
	}

	private static Set<Integer> products(Exchange ex) throws Exception
	{
		final Set<Integer> out = new HashSet<>();
		final NodeList l = list(ex.multisell()).getDocumentElement().getElementsByTagName("item");
		for (int i = 0; i < l.getLength(); i++)
		{
			final Element e = (Element) l.item(i);
			final NodeList in = e.getElementsByTagName("ingredient");
			final NodeList pr = e.getElementsByTagName("production");
			if ((in.getLength() == 1) && (pr.getLength() == 1))
			{
				final Element ingredient = (Element) in.item(0);
				if ((Integer.parseInt(ingredient.getAttribute("id")) == ex.coupon()) && ingredient.getAttribute("count").equals("1"))
				{
					out.add(Integer.parseInt(((Element) pr.item(0)).getAttribute("id")));
				}
			}
		}
		return out;
	}

	private static String expectedType(PlayerClass pc)
	{
		switch (PhantomGear.kind(pc))
		{
			case "MYSTIC":
				return "MAGIC";
			case "ARCHER":
				return "BOW";
			case "DAGGER":
				return "DAGGER";
			case "FIST":
				return "DUALFIST";
			default:
				return PhantomGear.kind(pc);
		}
	}

	private static boolean fits(Exchange ex, PlayerClass pc, int id)
	{
		final String type = set(id, "weapon_type").toUpperCase();
		final boolean magic = set(id, "is_magic_weapon").equals("true");
		switch (expectedType(pc))
		{
			case "MAGIC":
				return magic;
			case "BOW":
			case "DAGGER":
			case "DUALFIST":
				return !magic && type.equals(expectedType(pc));
			case "POLE":
				return !magic && ((ex == Exchange.NEWBIE) ? type.equals("BLUNT") : type.equals("POLE"));
			case "DUAL":
				return !magic && ((ex == Exchange.SHADOW_C) ? type.equals("DUAL") : type.equals("SWORD"));
			case "BLUNT":
				if ((ex == Exchange.SHADOW_C) && type.equals("SWORD"))
				{
					return !magic; // No physical C-grade shadow blunt exists.
				}
				return !magic && type.equals("BLUNT");
			case "TANK_SHIELD":
				return !magic && type.equals("SWORD") && set(id, "bodypart").equals("rhand");
			default:
				return !magic && type.equals("SWORD");
		}
	}

	private static final class Env implements ShadowEnv
	{
		int active = 100;
		int mana = 90;
		int tracked;
		int backup;
		int preparations;
		int regular = 200;
		boolean shadowPresent = true;
		boolean available = true;

		public int active()
		{
			return active;
		}

		public boolean activeShadow()
		{
			return active == 100;
		}

		public int activeMana()
		{
			return mana;
		}

		public int tracked()
		{
			return tracked;
		}

		public void setTracked(int id)
		{
			tracked = id;
		}

		public int backup()
		{
			return backup;
		}

		public void setBackup(int id)
		{
			backup = id;
		}

		public boolean shadowExists(int id)
		{
			return (id == 100) && shadowPresent;
		}

		public boolean backupExists(int id)
		{
			return (id == regular);
		}

		public int prepareReplacement()
		{
			preparations++;
			return available ? regular : 0;
		}

		public boolean equip(int id)
		{
			active = id;
			return true;
		}

		void expire()
		{
			shadowPresent = false;
			mana = 0;
			active = 0;
		}
	}

	public static void main(String[] args) throws Exception
	{
		for (String p : new String[]
		{
			"L2J_Mobius_CT_0_Interlude/dist/game",
			"dist/game",
			"../L2J_Mobius_CT_0_Interlude/dist/game"
		})
		{
			if (Files.isDirectory(Path.of(p)))
			{
				_game = Path.of(p);
				break;
			}
		}
		if (_game == null)
		{
			throw new IllegalStateException("datapack not found");
		}
		try (Stream<Path> files = Files.walk(_game.resolve("data/stats/items")))
		{
			for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".xml"))::iterator)
			{
				final Document d = xml(p);
				final NodeList l = d.getElementsByTagName("item");
				for (int i = 0; i < l.getLength(); i++)
				{
					final Element e = (Element) l.item(i);
					if (e.hasAttribute("id") && e.hasAttribute("type"))
					{
						ITEMS.put(Integer.parseInt(e.getAttribute("id")), e);
					}
				}
			}
		}

		final String ini = read("config/Custom/Phantom.ini");
		check("Newbie and shadow weapons are enabled by default", PhantomConfig.NEWBIE_COUPONS_ENABLED && PhantomConfig.SHADOW_WEAPONS_ENABLED && Pattern.compile("(?m)^NewbieCouponsEnabled\\s*=\\s*True\\s*$").matcher(ini).find() && Pattern.compile("(?m)^ShadowWeaponsEnabled\\s*=\\s*True\\s*$").matcher(ini).find());

		// Newbie coupons.
		final String queen = read("data/scripts/custom/MissQueen/MissQueen.java");
		final String queenHtml = read("data/scripts/custom/MissQueen/31760.htm");
		check("Newbie coupon source is Miss Queen 31760", queen.contains("MISS_QUEEN = " + PhantomWeaponCoupons.MISS_QUEEN));
		for (Exchange ex : new Exchange[]
		{
			Exchange.NEWBIE,
			Exchange.TRAVELLER
		})
		{
			final String constant = (ex == Exchange.NEWBIE) ? "COUPON_ONE" : "COUPON_TWO";
			check(ex + " coupon id, dialog and reward flag match Miss Queen", queen.contains(constant + " = " + ex.coupon() + ";") && queen.contains("\"" + ex.event() + "\"") && queen.contains("\"" + ex.rewardVar() + "\"") && PhantomWeaponCoupons.hasScriptAction(queenHtml, "MissQueen", ex.event()));
			check(ex + " exchange links and NPC match", PhantomWeaponCoupons.offersMultisell(queenHtml, 500, ex.multisell()) && npcs(list(ex.multisell())).equals(Set.of(PhantomWeaponCoupons.MISS_QUEEN)));
		}
		final int returning = 317606002;
		check("Return list is a different list from the exchange", !PhantomWeaponCoupons.offersMultisell("<a action=\"bypass -h npc_500_exc_multisell 317606001\">x</a>", 500, returning) && !PhantomWeaponCoupons.offersMultisell("<a action=\"bypass -h npc_500_exc_multisell 317606001\">x</a>", 500, 317606001));
		check("Dialog of another NPC instance is rejected", !PhantomWeaponCoupons.offersMultisell("<a action=\"bypass -h npc_501_multisell 317606001\">x</a>", 500, 317606001));
		check("Miss Queen script requires levels 6-25 and no PK", queen.contains("getLevel() >= 6") && queen.contains("getLevel() <= 25") && queen.contains("getPkKills() <= 0"));

		check("Level 5 cannot claim a newbie coupon", !PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 0, 5, 0, false));
		check("Level 6 newbie can claim", PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 0, 6, 0, false));
		check("Level 25 newbie can claim", PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 0, 25, 0, false));
		check("Level 26 cannot claim", !PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 0, 26, 0, false));
		check("PK characters cannot claim", !PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 0, 10, 1, false) && !PhantomWeaponCoupons.canClaim(Exchange.TRAVELLER, 1, 20, 2, false));
		check("First profession gets traveller coupon, not newbie coupon", PhantomWeaponCoupons.canClaim(Exchange.TRAVELLER, 1, 20, 0, false) && !PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 1, 20, 0, false) && !PhantomWeaponCoupons.canClaim(Exchange.TRAVELLER, 0, 20, 0, false));
		check("Second profession gets neither newbie coupon", !PhantomWeaponCoupons.canClaim(Exchange.TRAVELLER, 2, 25, 0, false));
		check("Claimed coupons are not claimed again", !PhantomWeaponCoupons.canClaim(Exchange.NEWBIE, 0, 10, 0, true) && !PhantomWeaponCoupons.canClaim(Exchange.TRAVELLER, 1, 20, 0, true));

		// Shadow coupons.
		int first = 0;
		int second = 0;
		boolean sources = true;
		try (Stream<Path> files = Files.walk(_game.resolve("data/scripts/village_master")))
		{
			for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator)
			{
				final String s = Files.readString(p);
				final Matcher m = Pattern.compile("int\\s+(\\w*COUPON\\w*)\\s*=\\s*(\\d+)\\s*;").matcher(s);
				while (m.find())
				{
					final int id = Integer.parseInt(m.group(2));
					if ((id != Exchange.SHADOW_D.coupon()) && (id != Exchange.SHADOW_C.coupon()))
					{
						continue;
					}
					final String name = p.getFileName().toString();
					final boolean isFirst = name.endsWith("Change1.java");
					final boolean isSecond = name.endsWith("Change2.java");
					sources &= s.contains("giveItems(player, " + m.group(1) + ", 15)");
					sources &= isFirst ? (id == Exchange.SHADOW_D.coupon()) : isSecond && (id == Exchange.SHADOW_C.coupon());
					if (isFirst)
					{
						first++;
					}
					if (isSecond)
					{
						second++;
					}
				}
			}
		}
		check("Six first-transfer scripts give D coupons and seven second-transfer scripts give C coupons", sources && (first == 6) && (second == 7));

		final String shadow = read("data/scripts/custom/ShadowWeapons/ShadowWeapons.java");
		final Matcher arr = Pattern.compile("NPCS\\s*=\\s*\\{([^}]+)\\}").matcher(shadow);
		final Set<Integer> scriptNpcs = new HashSet<>();
		if (arr.find())
		{
			final Matcher n = Pattern.compile("\\d+").matcher(arr.group(1));
			while (n.find())
			{
				scriptNpcs.add(Integer.parseInt(n.group()));
			}
		}
		final Set<Integer> phantomNpcs = new HashSet<>();
		for (int id : PhantomWeaponCoupons.shadowNpcs())
		{
			phantomNpcs.add(id);
		}
		check("Shadow exchange NPCs match ShadowWeapons script", !scriptNpcs.isEmpty() && scriptNpcs.equals(phantomNpcs));
		boolean allLinks = true;
		for (int id : phantomNpcs)
		{
			final Path p = _game.resolve("data/html/villagemaster/" + id + ".htm");
			if (!Files.isRegularFile(p) || !PhantomWeaponCoupons.hasScriptAction(Files.readString(p), "ShadowWeapons", null))
			{
				allLinks = false;
				System.err.println("Missing shadow dialog link at NPC " + id);
			}
		}
		check("Every shadow exchange NPC offers the ShadowWeapons dialog link", allLinks);
		for (Exchange ex : new Exchange[]
		{
			Exchange.SHADOW_D,
			Exchange.SHADOW_C
		})
		{
			final String grade = ex == Exchange.SHADOW_D ? "d" : "c";
			final String html = read("data/scripts/custom/ShadowWeapons/exchange_" + grade + ".html");
			final String both = read("data/scripts/custom/ShadowWeapons/exchange_both.html");
			check(ex + " coupon and multisell match the script", shadow.contains("hasQuestItems(player, " + ex.coupon() + ")") && shadow.contains("exchange_" + grade + ".html") && PhantomWeaponCoupons.offersMultisell(html, 500, ex.multisell()) && PhantomWeaponCoupons.offersMultisell(both, 500, PhantomWeaponCoupons.SHADOW_COMBINED_MULTISELL) && npcs(list(ex.multisell())).containsAll(phantomNpcs));
		}

		// Weapon choice for every class and every coupon.
		for (Exchange ex : Exchange.values())
		{
			final Set<Integer> offered = products(ex);
			boolean ok = true;
			final List<String> bad = new ArrayList<>();
			for (PlayerClass pc : PlayerClass.values())
			{
				final int id = PhantomWeaponCoupons.chooseWeapon(ex.coupon(), pc, null, pc.getRace());
				final String grade = ex == Exchange.SHADOW_C ? "C" : ((ex == Exchange.NEWBIE) ? "" : "D");
				final String actual = set(id, "crystal_type");
				final boolean gradeOk = grade.isEmpty() ? (actual.isEmpty() || actual.equalsIgnoreCase("NONE")) : actual.equalsIgnoreCase(grade);
				if (!offered.contains(id) || !fits(ex, pc, id) || !gradeOk || (ex.shadow() && set(id, "duration").isEmpty()) || !PhantomWeaponCoupons.isCouponWeapon(id))
				{
					ok = false;
					bad.add(pc + "=" + id);
				}
			}
			if (!ok)
			{
				System.err.println(ex + " mismatches: " + bad);
			}
			check(ex + ": every class gets an offered weapon of the right type and grade", ok);
		}
		check("Planned Hawkeye takes a bow", PhantomWeaponCoupons.chooseWeapon(7832, PlayerClass.FIGHTER, PlayerClass.HAWKEYE, PlayerClass.FIGHTER.getRace()) == 7820);
		check("Planned dagger rogue takes a knife", PhantomWeaponCoupons.chooseWeapon(7832, PlayerClass.FIGHTER, PlayerClass.ROGUE, PlayerClass.FIGHTER.getRace()) == 7818);
		check("Unrelated plan is ignored", PhantomWeaponCoupons.chooseWeapon(7832, PlayerClass.MAGE, PlayerClass.HAWKEYE, PlayerClass.MAGE.getRace()) == 7816);
		check("Dark Elf archer takes the Dark Elven traveller bow", PhantomWeaponCoupons.chooseWeapon(7833, PlayerClass.ASSASSIN, PlayerClass.PHANTOM_RANGER, PlayerClass.ASSASSIN.getRace()) == 7823);
		check("Equip only better weapons", PhantomWeaponCoupons.better(false, true, false, 10, 0) && PhantomWeaponCoupons.better(true, true, true, 20, 10) && !PhantomWeaponCoupons.better(true, true, true, 10, 10) && !PhantomWeaponCoupons.better(true, true, true, 5, 10) && PhantomWeaponCoupons.better(true, true, false, 5, 10) && !PhantomWeaponCoupons.better(true, false, true, 50, 10));

		check("Coupons and replacement weapons are protected from selling", PhantomWeaponCoupons.protect(7832, 1, 0) && PhantomWeaponCoupons.protect(7833, 1, 0) && PhantomWeaponCoupons.protect(8869, 1, 0) && PhantomWeaponCoupons.protect(8870, 1, 0) && PhantomWeaponCoupons.protect(129, 7, 7) && !PhantomWeaponCoupons.protect(129, 8, 7));

		// Shadow lifetime.
		final Env e = new Env();
		check("Full shadow weapon is tracked without preparing a replacement", (PhantomWeaponCoupons.stepShadow(e) == ShadowAction.TRACK) && (e.tracked == 100) && (e.preparations == 0));
		e.mana = PhantomWeaponCoupons.PREPARE_MANA + 1;
		check("No replacement before the warning threshold", (PhantomWeaponCoupons.stepShadow(e) == ShadowAction.TRACK) && (e.active == 100));
		e.mana = PhantomWeaponCoupons.PREPARE_MANA;
		check("Low mana prepares a regular replacement and keeps using the shadow weapon", (PhantomWeaponCoupons.stepShadow(e) == ShadowAction.PREPARE) && (e.backup == 200) && (e.active == 100));
		e.mana = 1;
		PhantomWeaponCoupons.stepShadow(e);
		check("Last minute still uses the shadow weapon", e.active == 100);
		e.expire();
		check("Expiry switches to the prepared regular weapon", (PhantomWeaponCoupons.stepShadow(e) == ShadowAction.SWITCH) && (e.active == 200) && (e.tracked == 0) && (e.backup == 0));
		check("Switching happens only once", PhantomWeaponCoupons.stepShadow(e) == ShadowAction.NONE);

		final Env poor = new Env();
		poor.available = false;
		poor.mana = 5;
		PhantomWeaponCoupons.stepShadow(poor);
		poor.expire();
		check("No available replacement keeps waiting", (PhantomWeaponCoupons.stepShadow(poor) == ShadowAction.WAIT) && (poor.active == 0) && (poor.tracked == 100));
		poor.available = true;
		check("Replacement obtained after expiry is equipped", (PhantomWeaponCoupons.stepShadow(poor) == ShadowAction.SWITCH) && (poor.active == 200));

		final Env upgraded = new Env();
		PhantomWeaponCoupons.stepShadow(upgraded);
		upgraded.backup = 200;
		upgraded.active = 300;
		check("A better weapon equipped earlier is not overwritten", (PhantomWeaponCoupons.stepShadow(upgraded) == ShadowAction.NONE) && (upgraded.active == 300) && (upgraded.tracked == 0));

		try
		{
			PhantomConfig.SHADOW_WEAPONS_ENABLED = false;
			PhantomConfig.NEWBIE_COUPONS_ENABLED = false;
			check("Feature toggles disable both exchanges", !PhantomWeaponCoupons.enabled(Exchange.SHADOW_D) && !PhantomWeaponCoupons.enabled(Exchange.SHADOW_C) && !PhantomWeaponCoupons.enabled(Exchange.NEWBIE));
		}
		finally
		{
			PhantomConfig.SHADOW_WEAPONS_ENABLED = true;
			PhantomConfig.NEWBIE_COUPONS_ENABLED = true;
		}

		System.out.println("PhantomWeaponCouponsTest passed=" + _passed + " failed=" + _failed);
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
