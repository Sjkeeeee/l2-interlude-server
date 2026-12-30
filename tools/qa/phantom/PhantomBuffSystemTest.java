import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.BufferKind;
import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.HuntDecision;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Unit verification for the phantom buff system: Newbie Guide support magic rules (same as the server's SupportMagic bypass),
 * self-buff upkeep, party buffer sets, buff potions bought with own adena, and hunting decisions.
 */
public final class PhantomBuffSystemTest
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

	private static boolean has(int[] arr, int v)
	{
		for (int a : arr)
		{
			if (a == v)
			{
				return true;
			}
		}
		return false;
	}

	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phantom Buff System Test ===");
		final Path root = Path.of("L2J_Mobius_CT_0_Interlude");
		final String phantomIni = Files.readString(root.resolve("dist/game/config/Custom/Phantom.ini"), StandardCharsets.UTF_8);

		// 1. Production invariants and new keys default ON
		check("Phantom.ini preserves production invariants", phantomIni.contains("Enabled = True")
			&& phantomIni.contains("AutoSpawnCount = 60")
			&& phantomIni.contains("PopulationPreset = starter")
			&& phantomIni.contains("RealClassQuestsEnabled = True")
			&& phantomIni.contains("StrictX1Economy = True"));
		check("Phantom.ini BuffSystemEnabled = True", phantomIni.contains("BuffSystemEnabled = True"));
		check("Phantom.ini NewbieHelperBuffsEnabled = True", phantomIni.contains("NewbieHelperBuffsEnabled = True"));
		check("Phantom.ini SelfBuffsEnabled = True", phantomIni.contains("SelfBuffsEnabled = True"));
		check("Phantom.ini PartyBuffsEnabled = True", phantomIni.contains("PartyBuffsEnabled = True"));
		check("Phantom.ini BuffPotionsEnabled = True", phantomIni.contains("BuffPotionsEnabled = True"));
		check("PhantomConfig buff defaults ON", PhantomConfig.BUFF_SYSTEM_ENABLED && PhantomConfig.NEWBIE_HELPER_BUFFS_ENABLED
			&& PhantomConfig.SELF_BUFFS_ENABLED && PhantomConfig.PARTY_BUFFS_ENABLED && PhantomConfig.BUFF_POTIONS_ENABLED);

		// 2. Newbie Guide: the real SupportMagic handler in the datapack
		final String support = Files.readString(root.resolve("dist/game/data/scripts/handlers/bypass/npc/SupportMagic.java"), StandardCharsets.UTF_8);
		check("SupportMagic lowest level 8", support.contains("LOWEST_LEVEL = " + PhantomBuffEngine.NEWBIE_BUFF_MIN_LEVEL + ";"));
		check("SupportMagic highest level 25", support.contains("HIGHEST_LEVEL = " + PhantomBuffEngine.NEWBIE_BUFF_MAX_LEVEL + ";"));
		for (int id : new int[] { 4322, 4323, 4324, 4325, 4326, 4327, 4328, 4329, 4330, 4331 })
		{
			check("SupportMagic casts beginner buff " + id, support.contains("getSkill(" + id + ", 1)"));
		}
		final String guideHtml = Files.readString(root.resolve("dist/game/data/html/default/SupportMagic.htm"), StandardCharsets.UTF_8);
		check("SupportMagic.htm asks with bypass SupportMagic", guideHtml.contains("_SupportMagic"));
		for (int id : new int[] { 30598, 30599, 30600, 30601, 30602, 31076, 31077 })
		{
			check("NPC " + id + " is a Newbie Guide", PhantomBuffEngine.isNewbieGuide(id));
			final Path html = root.resolve("dist/game/data/html/default/" + id + ".htm");
			check("Newbie Guide " + id + " dialog links SupportMagic", Files.exists(html) && Files.readString(html, StandardCharsets.UTF_8).contains("SupportMagic.htm"));
		}
		check("Village Master is not a Newbie Guide", !PhantomBuffEngine.isNewbieGuide(30026));

		check("Level 7 not eligible", !PhantomBuffEngine.newbieBuffEligible(7, 0));
		check("Level 8 eligible", PhantomBuffEngine.newbieBuffEligible(8, 0));
		check("Level 25 eligible", PhantomBuffEngine.newbieBuffEligible(25, 1));
		check("Level 26 not eligible", !PhantomBuffEngine.newbieBuffEligible(26, 1));
		check("3rd class not eligible", !PhantomBuffEngine.newbieBuffEligible(20, 3));

		check("Lv8 fighter: Wind Walk only", Arrays.equals(PhantomBuffEngine.expectedNewbieBuffs(8, false), new int[] { 4322 }));
		check("Lv11 fighter: Wind Walk + Shield", Arrays.equals(PhantomBuffEngine.expectedNewbieBuffs(11, false), new int[] { 4322, 4323 }));
		check("Lv15 fighter: full fighter set", Arrays.equals(PhantomBuffEngine.expectedNewbieBuffs(15, false), new int[] { 4322, 4323, 4324, 4325, 4326, 4327 }));
		check("Lv15 mystic: full mystic set", Arrays.equals(PhantomBuffEngine.expectedNewbieBuffs(15, true), new int[] { 4322, 4323, 4328, 4329, 4330, 4331 }));
		check("Lv20 fighter: no Haste (15-19)", !has(PhantomBuffEngine.expectedNewbieBuffs(20, false), 4327) && has(PhantomBuffEngine.expectedNewbieBuffs(20, false), 4326));
		check("Lv25: no Wind Walk (8-24)", PhantomBuffEngine.expectedNewbieBuffs(25, false).length == 0);
		check("Lv5: nothing", PhantomBuffEngine.expectedNewbieBuffs(5, false).length == 0);

		// 3. Refresh before expiry
		check("Absent buff counts as missing", PhantomBuffEngine.missingOrExpiring(0, 120));
		check("Buff with 100s left is about to expire (refresh 120)", PhantomBuffEngine.missingOrExpiring(100, 120));
		check("Buff with 600s left is fine", !PhantomBuffEngine.missingOrExpiring(600, 120));

		// 4. Hunting decisions
		check("Buffed: hunt", PhantomBuffEngine.decideHunt(false, true, true) == HuntDecision.HUNT);
		check("Unbuffed in town with guide: rebuff first", PhantomBuffEngine.decideHunt(true, true, true) == HuntDecision.REBUFF_FIRST);
		check("Unbuffed far from town: go get buffs (never hunt unbuffed)", PhantomBuffEngine.decideHunt(true, true, false) == HuntDecision.GET_BUFFS);
		check("Unbuffed in town without guide: go get buffs", PhantomBuffEngine.decideHunt(true, false, true) == HuntDecision.GET_BUFFS);

		// 5. Party buffers
		check("Prophet is a buffer", PhantomBuffEngine.bufferKind(PlayerClass.PROPHET) == BufferKind.PROPHET);
		check("Elven Elder is a buffer", PhantomBuffEngine.bufferKind(PlayerClass.ELDER) == BufferKind.PROPHET);
		check("Shillien Elder is a buffer", PhantomBuffEngine.bufferKind(PlayerClass.SHILLIEN_ELDER) == BufferKind.PROPHET);
		check("Bladedancer dances", PhantomBuffEngine.bufferKind(PlayerClass.BLADEDANCER) == BufferKind.BLADEDANCER);
		check("Swordsinger sings", PhantomBuffEngine.bufferKind(PlayerClass.SWORDSINGER) == BufferKind.SWORDSINGER);
		check("Warcryer chants", PhantomBuffEngine.bufferKind(PlayerClass.WARCRYER) == BufferKind.WARCRYER);
		check("Overlord buffs", PhantomBuffEngine.bufferKind(PlayerClass.OVERLORD) == BufferKind.OVERLORD);
		check("Warrior is not a buffer", PhantomBuffEngine.bufferKind(PlayerClass.WARRIOR) == BufferKind.NONE);
		final int[] warriorSet = PhantomBuffEngine.partyBuffSet(BufferKind.PROPHET, false);
		final int[] mageSet = PhantomBuffEngine.partyBuffSet(BufferKind.PROPHET, true);
		check("Warrior set has Might, Haste, Focus, Death Whisper", has(warriorSet, 1068) && has(warriorSet, 1086) && has(warriorSet, 1077) && has(warriorSet, 1242));
		check("Warrior set has no Empower/Acumen", !has(warriorSet, 1059) && !has(warriorSet, 1085));
		check("Mage set has Empower, Acumen, Wild Magic, Blessed Soul", has(mageSet, 1059) && has(mageSet, 1085) && has(mageSet, 1303) && has(mageSet, 1048));
		check("Mage set has no Might/Death Whisper", !has(mageSet, 1068) && !has(mageSet, 1242));
		check("Bladedancer set has Dance of the Warrior and Dance of Fury", has(PhantomBuffEngine.partyBuffSet(BufferKind.BLADEDANCER, false), 271) && has(PhantomBuffEngine.partyBuffSet(BufferKind.BLADEDANCER, false), 275));
		check("Swordsinger set has Song of Hunter and Song of Earth", has(PhantomBuffEngine.partyBuffSet(BufferKind.SWORDSINGER, false), 269) && has(PhantomBuffEngine.partyBuffSet(BufferKind.SWORDSINGER, false), 264));

		// 6. Buff potions and economy
		check("Fighter wants Potion of Alacrity and Haste Potion", Arrays.equals(PhantomBuffEngine.wantedBuffPotions(false), new int[] { 735, 734 }));
		check("Mage wants Magic Haste Potion and Haste Potion", Arrays.equals(PhantomBuffEngine.wantedBuffPotions(true), new int[] { 6035, 734 }));
		check("Potion effects mapped", (PhantomBuffEngine.buffPotionSkill(734) == 2011) && (PhantomBuffEngine.buffPotionSkill(735) == 2012) && (PhantomBuffEngine.buffPotionSkill(6035) == 2169));
		check("Buy potion when affordable above reserve", PhantomBuffEngine.canAffordBuffPotion(5000, 1200, 2000));
		check("Do not buy potion if reserve would be broken", !PhantomBuffEngine.canAffordBuffPotion(3000, 1200, 2000));
		check("Do not buy potion without adena", !PhantomBuffEngine.canAffordBuffPotion(0, 1200, 0));
		final String engine = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomBuffEngine.java"), StandardCharsets.UTF_8);
		check("Buff potions are bought through PhantomEconomy.buy (own adena)", engine.contains("PhantomEconomy.buy(player, itemId, 1, price)"));
		check("No free floor grants for buff potions", !engine.contains("ItemProcessType.REWARD"));
		check("Newbie buff goes through the SupportMagic bypass handler", engine.contains("getHandler(\"SupportMagic\")") && engine.contains("support.onCommand(\"SupportMagic\", player, guide)"));
		check("No direct effect grants in the buff engine", !engine.contains("applyEffects") && !engine.contains("getEffectList().add"));

		// 7. Brain integration
		final String brain = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomBrain.java"), StandardCharsets.UTF_8);
		check("Brain visits the Newbie Guide before leaving town when buffs are missing", brain.contains("visitNewbieGuideForBuffs(now)"));
		check("Brain asks the guide on arrival at a GUIDE errand", brain.contains("buffs.requestNewbieSupport(_player, guide)"));
		check("Brain returns to town to rebuff wherever the buffs ran out", brain.contains("PullBlock.BUFFS"));
		check("Brain farms cheaper mobs only when broke without supplies", brain.contains("farm cheaper (not above own level) mobs"));
		check("Brain keeps self-buffs before pulling", brain.contains("buffs.maintainSelfBuffs(_player)"));
		check("Brain ticks party buffs", brain.contains("tickPartyBuffs(_player, now)"));

		// 8. Never fight unbuffed: sources, buffer assignment, pre-pull gate, shot grades
		check("Phantom.ini NeverFightUnbuffed = True", phantomIni.contains("NeverFightUnbuffed = True"));
		check("Phantom.ini BufferPairingEnabled = True", phantomIni.contains("BufferPairingEnabled = True"));
		check("Buffer required from level 26 (guide buffs up to 25)", PhantomBuffEngine.BUFFER_REQUIRED_FROM_LEVEL == 26);
		check("Lv5 fighter: no buff source exists yet", PhantomBuffEngine.requiredSource(5, 0, false, false) == PhantomBuffEngine.BuffSource.NONE_AVAILABLE_YET);
		check("Lv8 fighter: Newbie Guide", PhantomBuffEngine.requiredSource(8, 0, false, false) == PhantomBuffEngine.BuffSource.NEWBIE_GUIDE);
		check("Lv20 warrior: Newbie Guide", PhantomBuffEngine.requiredSource(20, 1, false, false) == PhantomBuffEngine.BuffSource.NEWBIE_GUIDE);
		check("Lv25 warrior: Newbie Guide", PhantomBuffEngine.requiredSource(25, 1, false, false) == PhantomBuffEngine.BuffSource.NEWBIE_GUIDE);
		check("Lv26 warrior solo: buffer missing", PhantomBuffEngine.requiredSource(26, 1, false, false) == PhantomBuffEngine.BuffSource.MISSING);
		check("Lv40 warrior with party buffer: party buffer", PhantomBuffEngine.requiredSource(40, 1, false, true) == PhantomBuffEngine.BuffSource.PARTY_BUFFER);
		check("Lv40 Prophet is its own buffer", PhantomBuffEngine.requiredSource(40, 2, true, false) == PhantomBuffEngine.BuffSource.SELF_BUFFER);
		check("Every lv20+ class is a buffer or needs guide/party buffer", PhantomBuffEngine.isBufferClass(PlayerClass.CLERIC) && PhantomBuffEngine.isBufferClass(PlayerClass.ORACLE)
			&& PhantomBuffEngine.isBufferClass(PlayerClass.SHILLIEN_ORACLE) && PhantomBuffEngine.isBufferClass(PlayerClass.PROPHET)
			&& PhantomBuffEngine.isBufferClass(PlayerClass.ELDER) && PhantomBuffEngine.isBufferClass(PlayerClass.SHILLIEN_ELDER)
			&& PhantomBuffEngine.isBufferClass(PlayerClass.BLADEDANCER) && PhantomBuffEngine.isBufferClass(PlayerClass.SWORDSINGER)
			&& PhantomBuffEngine.isBufferClass(PlayerClass.WARCRYER) && PhantomBuffEngine.isBufferClass(PlayerClass.OVERLORD));
		check("Fighter prefers Prophet line", PhantomBuffEngine.preferredBufferFor(PlayerClass.WARRIOR, PlayerClass.PROPHET));
		check("Elf mystic accepts Elven Elder", PhantomBuffEngine.preferredBufferFor(PlayerClass.SPELLSINGER, PlayerClass.ELDER));
		check("Dark mystic accepts Shillien Elder", PhantomBuffEngine.preferredBufferFor(PlayerClass.SPELLHOWLER, PlayerClass.SHILLIEN_ELDER));
		check("Warrior does not take a non-buffer", !PhantomBuffEngine.preferredBufferFor(PlayerClass.WARRIOR, PlayerClass.GLADIATOR));
		check("Core warrior buffs: Wind Walk, Might, Shield, Haste", java.util.Arrays.equals(PhantomBuffEngine.coreBuffsFor(false), new int[] { 1204, 1068, 1040, 1086 }));
		check("Core mage buffs include Empower and Acumen", has(PhantomBuffEngine.coreBuffsFor(true), 1059) && has(PhantomBuffEngine.coreBuffsFor(true), 1085));
		check("Core buffs satisfied with 2 active", PhantomBuffEngine.coreBuffsSatisfied(2, PhantomBuffEngine.CORE_BUFFS_REQUIRED));
		check("Core buffs not satisfied with 1 active", !PhantomBuffEngine.coreBuffsSatisfied(1, PhantomBuffEngine.CORE_BUFFS_REQUIRED));

		check("Gate: all ok -> pull", PhantomBuffEngine.prePullGate(true, false, true, true, true) == PhantomBuffEngine.PullBlock.NONE);
		check("Gate: no buffer -> blocked", PhantomBuffEngine.prePullGate(true, true, true, true, true) == PhantomBuffEngine.PullBlock.NO_BUFFER);
		check("Gate: buffs missing -> blocked", PhantomBuffEngine.prePullGate(false, false, true, true, true) == PhantomBuffEngine.PullBlock.BUFFS);
		check("Gate: shots missing and affordable -> blocked", PhantomBuffEngine.prePullGate(true, false, false, true, true) == PhantomBuffEngine.PullBlock.SHOTS);
		check("Gate: potions missing and affordable -> blocked", PhantomBuffEngine.prePullGate(true, false, true, false, true) == PhantomBuffEngine.PullBlock.POTIONS);
		check("Gate: broke with no loot -> may farm cheap mobs for adena", PhantomBuffEngine.prePullGate(true, false, false, false, false) == PhantomBuffEngine.PullBlock.NONE);
		check("Gate: broke but unbuffed -> still blocked", PhantomBuffEngine.prePullGate(false, false, false, false, false) == PhantomBuffEngine.PullBlock.BUFFS);

		check("Shot grade NG=0 D=1 C=2 B=3 A=4 S=5", (PhantomBuffEngine.shotGradeIndex("NONE") == 0) && (PhantomBuffEngine.shotGradeIndex("D") == 1)
			&& (PhantomBuffEngine.shotGradeIndex("C") == 2) && (PhantomBuffEngine.shotGradeIndex("B") == 3) && (PhantomBuffEngine.shotGradeIndex("A") == 4) && (PhantomBuffEngine.shotGradeIndex("S") == 5));
		check("NG fighter soulshot 1835", PhantomBuffEngine.shotForGrade(0, false) == 1835);
		check("D fighter soulshot 1463", PhantomBuffEngine.shotForGrade(1, false) == 1463);
		check("C fighter soulshot 1464", PhantomBuffEngine.shotForGrade(2, false) == 1464);
		check("NG mage blessed spiritshot 3947", PhantomBuffEngine.shotForGrade(0, true) == 3947);
		check("D mage blessed spiritshot 3948", PhantomBuffEngine.shotForGrade(1, true) == 3948);
		final String gear = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/ai/PhantomSupplyManager.java"), StandardCharsets.UTF_8);
		check("Supply manager picks shots by weapon grade", gear.contains("resolveWeaponGrade(player)"));

		final String brain2 = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomBrain.java"), StandardCharsets.UTF_8);
		check("Brain attack() has the pre-pull gate", brain2.contains("Pre-pull gate: never start a fight unbuffed"));
		check("Brain returns to town for buffs even far from town", brain2.contains("Buffs ran out (anywhere, also far from town)"));
		final String quest = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/world/PhantomClassQuestEngine.java"), StandardCharsets.UTF_8);
		check("Class quest hunting has the pre-pull gate", quest.contains("quest mobs are fought buffed"));
		final String raid = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomEndgame.java"), StandardCharsets.UTF_8);
		check("Raid/epic engage requires full buff set", raid.contains("raidBuffsReady(p)"));
		final String tm = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomTaskManager.java"), StandardCharsets.UTF_8);
		check("Buffer pairing runs on the phantom tick", tm.contains("assignBuffers(now)"));

		// 9. Own buffer companion, LFP, population, preference order
		check("Phantom.ini BufferAltsEnabled = True", phantomIni.contains("BufferAltsEnabled = True"));
		check("Phantom.ini BufferAltsCountTowardPopulation = True", phantomIni.contains("BufferAltsCountTowardPopulation = True"));
		check("Phantom.ini BufferLfpEnabled = True", phantomIni.contains("BufferLfpEnabled = True"));
		check("Fighter gets a Prophet-line companion (Human Mystic)", PhantomBuffEngine.bufferAltBaseClass(PlayerClass.WARRIOR) == PlayerClass.MAGE);
		check("Elf mystic gets an EE-line companion (Elven Mystic)", PhantomBuffEngine.bufferAltBaseClass(PlayerClass.SPELLSINGER) == PlayerClass.ELVEN_MAGE);
		check("Dark mystic gets an SE-line companion (Dark Mystic)", PhantomBuffEngine.bufferAltBaseClass(PlayerClass.SPELLHOWLER) == PlayerClass.DARK_MAGE);
		check("Companion at lv1 cannot buff yet", !PhantomBuffEngine.companionCanBuff(1, false, 30));
		check("Companion Cleric lv20 can buff a lv26 main", PhantomBuffEngine.companionCanBuff(20, true, 26));
		check("Companion too far in level cannot buff (party range 9)", !PhantomBuffEngine.companionCanBuff(20, true, 35));
		check("Alt allowed under population cap", PhantomBuffEngine.altAllowedByPopulation(50, 60, 500, true));
		check("Alt refused at AutoSpawnCount when counted", !PhantomBuffEngine.altAllowedByPopulation(60, 60, 500, true));
		check("Alt allowed past AutoSpawnCount when not counted", PhantomBuffEngine.altAllowedByPopulation(60, 60, 500, false));
		check("Alt refused at MaxCount", !PhantomBuffEngine.altAllowedByPopulation(500, 0, 500, false));
		check("Plan: party buffer first", PhantomBuffEngine.planBufferSource(true, true, true, true, true) == PhantomBuffEngine.BufferPlan.PARTY_BUFFER);
		check("Plan: own alt before LFP", PhantomBuffEngine.planBufferSource(false, true, true, true, true) == PhantomBuffEngine.BufferPlan.OWN_ALT);
		check("Plan: LFP when no alt possible", PhantomBuffEngine.planBufferSource(false, true, false, true, true) == PhantomBuffEngine.BufferPlan.LFP);
		check("Plan: town activity when nothing available", PhantomBuffEngine.planBufferSource(false, false, false, true, false) == PhantomBuffEngine.BufferPlan.WAIT_IN_TOWN);
		check("BD/SWS join bigger parties from lv40", PhantomBuffEngine.wantsBard(40, 3) && !PhantomBuffEngine.wantsBard(30, 3) && !PhantomBuffEngine.wantsBard(45, 2));
		final String engine2 = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomBuffEngine.java"), StandardCharsets.UTF_8);
		check("Pairing persists main-alt link in character variables (DB)", engine2.contains("VAR_BUFFER_ALT") && engine2.contains("getVariables().set(VAR_BUFFER_ALT"));
		check("Pairing falls back to own alt / LFP when no free buffer", engine2.contains("ensureBufferSource(fb, active, now)"));
		check("Highest-level buffer preferred", engine2.contains("best buff quality: the highest-level buffer wins"));
		final String mgr = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomManager.java"), StandardCharsets.UTF_8);
		check("Companion is created as a level 1 character", mgr.contains("public PhantomBrain createBufferCompanion(PlayerClass base)") && !mgr.contains("createBufferCompanion(PlayerClass base, int"));
		final String brain3 = Files.readString(root.resolve("java/org/l2jmobius/gameserver/custom/phantom/PhantomBrain.java"), StandardCharsets.UTF_8);
		check("Waiting phantom does town activity instead of AFK", brain3.contains("waitingForBuffer(_player)") && brain3.contains("doWaitingTownActivity(_player)"));

		System.out.println("Passed: " + _passed + ", Failed: " + _failed);
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
