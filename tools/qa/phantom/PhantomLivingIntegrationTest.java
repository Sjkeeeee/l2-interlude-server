import java.nio.file.Files;
import java.nio.file.Path;

/** Offline checks that the living-player integration keeps every merged behaviour. */
public class PhantomLivingIntegrationTest
{
	private static int passed;
	private static int failed;
	
	private static void check(String name, boolean c)
	{
		if (c)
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
	
	private static String read(String rel) throws Exception
	{
		Path p = Path.of("L2J_Mobius_CT_0_Interlude/" + rel);
		return Files.readString(Files.exists(p) ? p : Path.of(rel));
	}
	
	public static void main(String[] args) throws Exception
	{
		final String ph = "java/org/l2jmobius/gameserver/custom/phantom/";
		final String party = read(ph + "PhantomParty.java");
		final int fg = party.indexOf("public static void formGroup(");
		final String form = party.substring(fg, party.indexOf("\n\t}\n", fg));
		check("formGroup: leader waiting at catacomb does not form a group", form.contains("recruiter.shouldWaitAtCatacomb(lp, now)"));
		check("formGroup: candidate waiting at catacomb is not recruited", form.contains("!recruiter.shouldWaitAtCatacomb(p, now)"));
		check("formGroup: companion-bound leader excluded", form.contains("boundToCompanion(PhantomBuffEngine.isCompanion(lp)"));
		check("formGroup: companion-bound candidate excluded", form.contains("boundToCompanion(PhantomBuffEngine.isCompanion(p)"));
		
		final String brain = read(ph + "PhantomBrain.java");
		check("brain keeps shadow weapon maintenance", brain.contains("PhantomWeaponCoupons.maintain(_player)"));
		check("brain keeps persona class transfer event", brain.contains("PhantomPersonaData.Event.CLASS_TRANSFER"));
		check("brain keeps endgame dungeon handling", brain.contains("checkEndgameDungeon(now)") && brain.contains("_endgamePending"));
		check("brain keeps newbie guide buff gate", brain.contains("stay in town and retry the guide instead of hunting unbuffed"));
		check("brain keeps catacomb wait in town", brain.contains("shouldWaitAtCatacomb(_player, now)"));
		check("brain keeps NPC shopping route", brain.contains("queueShoppingRoute(warehouse)"));
		check("brain keeps companion quest kill protection", brain.contains("must not attack while its leader is doing a real class quest"));
		check("brain keeps party healer exception", brain.contains("partyHealer &&"));
		check("idleReason defined once", brain.split("String idleReason\\(\\)").length == 2);
		
		final String prog = read(ph + "PhantomGearProgression.java");
		check("gear progression uses owned coupon/shadow weapon before buying", prog.contains("final Item free = ownedFreeWeapon(player, t);"));
		check("shopping plan skips weapon covered by coupon/shadow weapon", prog.contains("coupon / shadow weapon covers it"));
		check("coupon weapons are never sold as replaced gear", prog.contains("COUPON_WEAPONS.contains(item.getId())"));
		check("coupon weapon ids 7816-7831 listed", prog.contains("7816, 7817") && prog.contains("7830, 7831"));
		final String gear = read(ph + "PhantomGear.java");
		check("loot sale keeps coupon/shadow protection and craft materials", gear.contains("PhantomWeaponCoupons.protect(player, item) || PhantomCrafting.keepMaterial(player, item.getId())"));
		
		final String ini = read("dist/game/config/Custom/Phantom.ini");
		check("Phantom.ini Enabled=True", ini.matches("(?s).*\\nEnabled\\s*=\\s*True.*"));
		check("Phantom.ini AutoSpawnCount=60", ini.matches("(?s).*\\nAutoSpawnCount\\s*=\\s*60.*"));
		check("Phantom.ini PopulationPreset=starter", ini.matches("(?s).*\\nPopulationPreset\\s*=\\s*starter.*"));
		check("Phantom.ini RealClassQuestsEnabled=True", ini.matches("(?s).*\\nRealClassQuestsEnabled\\s*=\\s*True.*"));
		check("Phantom.ini StrictX1Economy=True", ini.matches("(?s).*\\nStrictX1Economy\\s*=\\s*True.*"));
		check("Phantom.ini ChatBrain=template", ini.matches("(?s).*\\nChatBrain\\s*=\\s*template.*"));
		check("Phantom.ini GrokApiKey empty", ini.matches("(?s).*\\nGrokApiKey\\s*=\\s*(\\r)?\\n.*"));
		check("Phantom.ini GearNpcTradeEnabled=True", ini.matches("(?s).*\\nGearNpcTradeEnabled\\s*=\\s*True.*"));
		final String fake = read("dist/game/config/Custom/FakePlayers.ini");
		check("FakePlayers.ini EnableFakePlayers=False", fake.matches("(?s).*\\nEnableFakePlayers\\s*=\\s*False.*"));
		
		System.out.println("PhantomLivingIntegrationTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
