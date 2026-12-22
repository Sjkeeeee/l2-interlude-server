import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.chat.GrokBrain;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge.ActionType;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge.ParsedAction;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator.OfferDecision;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator.SafetyCheck;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography.FormationRole;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Standalone verification suite for Phase 7:
 * Action-Driven Chat Bridge, Live /trade Negotiator & 3D Spatial Choreography + Production Invariants.
 */
public final class PhantomPhase7ActionTrade3dTest
{
	private static int passed = 0;
	private static int failed = 0;
	
	private static void check(String name, boolean cond, String detail)
	{
		if (cond)
		{
			passed++;
			System.out.println("  PASS: " + name);
		}
		else
		{
			failed++;
			System.out.println("  FAIL: " + name + " -> " + detail);
		}
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phase 7 Action Chat, Live /trade & 3D Choreography Test ===");
		
		// 1. PhantomChatActionBridge: Natural RU/EN intent detection
		check("Intent BUFF (RU бафни)", PhantomChatActionBridge.detectIntent("бро, бафни плз") == ActionType.BUFF, "got " + PhantomChatActionBridge.detectIntent("бро, бафни плз"));
		check("Intent BUFF (EN ww/haste)", PhantomChatActionBridge.detectIntent("can you give ww and haste?") == ActionType.BUFF, "got " + PhantomChatActionBridge.detectIntent("can you give ww and haste?"));
		check("Intent HEAL_RES (RU хильни)", PhantomChatActionBridge.detectIntent("хильни срочно!") == ActionType.HEAL_RES, "got " + PhantomChatActionBridge.detectIntent("хильни срочно!"));
		check("Intent HEAL_RES (RU ресни)", PhantomChatActionBridge.detectIntent("ресни меня плз") == ActionType.HEAL_RES, "got " + PhantomChatActionBridge.detectIntent("ресни меня плз"));
		check("Intent HEAL_RES (EN heal)", PhantomChatActionBridge.detectIntent("heal me please") == ActionType.HEAL_RES, "got " + PhantomChatActionBridge.detectIntent("heal me please"));
		check("Intent PARTY (RU го в кп)", PhantomChatActionBridge.detectIntent("го в кп на круму") == ActionType.PARTY, "got " + PhantomChatActionBridge.detectIntent("го в кп на круму"));
		check("Intent PARTY (EN inv)", PhantomChatActionBridge.detectIntent("inv pls") == ActionType.PARTY, "got " + PhantomChatActionBridge.detectIntent("inv pls"));
		check("Intent DUEL (RU дуэль/1х1)", PhantomChatActionBridge.detectIntent("го дуэль 1х1 у ворот") == ActionType.DUEL, "got " + PhantomChatActionBridge.detectIntent("го дуэль 1х1 у ворот"));
		check("Intent FOLLOW (RU за мной)", PhantomChatActionBridge.detectIntent("за мной, пошли на спот") == ActionType.FOLLOW, "got " + PhantomChatActionBridge.detectIntent("за мной, пошли на спот"));
		check("Intent GEAR_STATUS (RU что за пушка)", PhantomChatActionBridge.detectIntent("что за пушка у тебя?") == ActionType.GEAR_STATUS, "got " + PhantomChatActionBridge.detectIntent("что за пушка у тебя?"));
		check("Intent GEAR_STATUS (RU что делаешь)", PhantomChatActionBridge.detectIntent("привет, что делаешь?") == ActionType.GEAR_STATUS, "got " + PhantomChatActionBridge.detectIntent("привет, что делаешь?"));
		check("Intent NONE (ordinary greeting)", PhantomChatActionBridge.detectIntent("привет, как погода в гиране?") == ActionType.NONE, "got " + PhantomChatActionBridge.detectIntent("привет, как погода в гиране?"));
		
		// 2. PhantomChatActionBridge: GrokBrain [ACTION:...] tag parsing & stripping
		final ParsedAction pBuff = PhantomChatActionBridge.parseGrokActionTag("держи вв и щит [ACTION:BUFF]");
		check("Grok tag BUFF parsed & stripped", (pBuff.action() == ActionType.BUFF) && "держи вв и щит".equals(pBuff.cleanReply()), "got " + pBuff);
		final ParsedAction pHeal = PhantomChatActionBridge.parseGrokActionTag("щас подхилю [action:heal]");
		check("Grok tag HEAL case-insensitive", (pHeal.action() == ActionType.HEAL_RES) && "щас подхилю".equals(pHeal.cleanReply()), "got " + pHeal);
		final ParsedAction pParty = PhantomChatActionBridge.parseGrokActionTag("кидаю инвайт [ACTION:PARTY]");
		check("Grok tag PARTY parsed", (pParty.action() == ActionType.PARTY) && "кидаю инвайт".equals(pParty.cleanReply()), "got " + pParty);
		final ParsedAction pDuel = PhantomChatActionBridge.parseGrokActionTag("го 1х1 [ACTION:DUEL]");
		check("Grok tag DUEL parsed", (pDuel.action() == ActionType.DUEL) && "го 1х1".equals(pDuel.cleanReply()), "got " + pDuel);
		final ParsedAction pFollow = PhantomChatActionBridge.parseGrokActionTag("иду за тобой [ACTION:FOLLOW]");
		check("Grok tag FOLLOW parsed", (pFollow.action() == ActionType.FOLLOW) && "иду за тобой".equals(pFollow.cleanReply()), "got " + pFollow);
		final ParsedAction pNone = PhantomChatActionBridge.parseGrokActionTag("просто фармлю в дионе");
		check("Grok tag NONE preserved", (pNone.action() == ActionType.NONE) && "просто фармлю в дионе".equals(pNone.cleanReply()), "got " + pNone);
		
		final String gearEnch = PhantomChatActionBridge.formatGearStatusRu(36, "gladiator", "Revolution", 4, "фармлю мобов на споте");
		check("Gear status format with enchant", gearEnch.contains("36 лвл") && gearEnch.contains("Revolution +4") && gearEnch.contains("фармлю"), "got " + gearEnch);
		final String gearPlain = PhantomChatActionBridge.formatGearStatusRu(22, "cleric", "Staff of Life", 0, "отдыхаю в городе");
		check("Gear status format without enchant", gearPlain.contains("Staff of Life") && !gearPlain.contains("+0"), "got " + gearPlain);
		
		final GrokBrain.Facts sampleFacts = new GrokBrain.Facts("Kira", 35, "Prophet", "party_social", "Гиран", "Гиран", "", "в городе", "", "", "Player1", 32, "Крума", "D", "знакомый", "");
		check("GrokBrain systemPrompt mentions [ACTION:BUFF]", GrokBrain.systemPrompt(sampleFacts).contains("[ACTION:BUFF]"), "missing [ACTION:BUFF] in systemPrompt");
		
		// 3. PhantomTradeNegotiator: Safety, pricing, sentiment bonus & hard anti-exploit caps
		check("Trade rejects adena-for-adena", !PhantomTradeNegotiator.evaluateItemSafety(true, false, false, false, true, 1, 1).safe(), "allowed adena");
		check("Trade rejects non-tradeable", !PhantomTradeNegotiator.evaluateItemSafety(false, false, false, false, false, 10_000, 10_000).safe(), "allowed non-tradeable");
		check("Trade rejects quest item", !PhantomTradeNegotiator.evaluateItemSafety(true, true, false, false, false, 10_000, 10_000).safe(), "allowed quest");
		check("Trade rejects hero item", !PhantomTradeNegotiator.evaluateItemSafety(true, false, true, false, false, 10_000, 10_000).safe(), "allowed hero");
		check("Trade rejects augmented item", !PhantomTradeNegotiator.evaluateItemSafety(true, false, false, true, false, 10_000, 10_000).safe(), "allowed augmented");
		check("Trade rejects zero-value junk", !PhantomTradeNegotiator.evaluateItemSafety(true, false, false, false, false, 0, 0).safe(), "allowed zero-value");
		final SafetyCheck safeOk = PhantomTradeNegotiator.evaluateItemSafety(true, false, false, false, false, 12_000, 15_000);
		check("Trade accepts valid tradeable item", safeOk.safe(), "rejected valid: " + safeOk);
		
		final PhantomPersona trader = PhantomPersona.of(101, "TestTrader");
		final double mEnemy = PhantomTradeNegotiator.computeBuybackMargin(trader, 0.15);
		final double mNeutral = PhantomTradeNegotiator.computeBuybackMargin(trader, 0.50);
		final double mAlly = PhantomTradeNegotiator.computeBuybackMargin(trader, 0.90);
		check("Buyback margin in [0.45..0.75] & monotonic with sentiment",
			(mEnemy >= 0.45) && (mAlly <= 0.75) && (mEnemy <= mNeutral) && (mNeutral < mAlly),
			"enemy=" + mEnemy + " neutral=" + mNeutral + " ally=" + mAlly);
		
		final OfferDecision fair = PhantomTradeNegotiator.computeFairOffer(100_000L, trader, 0.60, 250_000L, 500_000L);
		check("Fair offer within [45k..75k]", fair.accept() && (fair.adenaOffer() >= 45_000L) && (fair.adenaOffer() <= 75_000L), "got " + fair);
		
		final OfferDecision cappedByAdena = PhantomTradeNegotiator.computeFairOffer(100_000L, trader, 0.60, 40_000L, 500_000L);
		check("Anti-exploit: never offers more than phantom's real adena", cappedByAdena.accept() && (cappedByAdena.adenaOffer() <= 40_000L), "got " + cappedByAdena);
		
		final OfferDecision cappedByDealMax = PhantomTradeNegotiator.computeFairOffer(5_000_000L, trader, 0.80, 10_000_000L, 500_000L);
		check("Anti-exploit: never exceeds TradeNegotiatorMaxAdenaPerDeal", cappedByDealMax.accept() && (cappedByDealMax.adenaOffer() <= 500_000L), "got " + cappedByDealMax);
		
		final OfferDecision brokeDecline = PhantomTradeNegotiator.computeFairOffer(100_000L, trader, 0.50, 5_000L, 500_000L);
		check("Declines when phantom cannot afford at least half of fair value", !brokeDecline.accept() && "cannot_afford".equals(brokeDecline.reason()), "got " + brokeDecline);
		
		final OfferDecision zeroAdena = PhantomTradeNegotiator.computeFairOffer(10_000L, trader, 0.50, 0L, 500_000L);
		check("Declines when phantom has 0 adena", !zeroAdena.accept(), "got " + zeroAdena);
		
		final PhantomTradeNegotiator neg = PhantomTradeNegotiator.getInstance();
		neg.clear();
		PhantomConfig.TRADE_NEGOTIATOR_COOLDOWN_SEC = 30;
		check("Trade cooldown initially clear", !neg.isOnCooldown(999, 100_000L), "was on cooldown");
		neg.recordCooldown(999, 100_000L);
		check("Trade cooldown blocks within 30s", neg.isOnCooldown(999, 115_000L), "failed to block");
		check("Trade cooldown clears after 30s", !neg.isOnCooldown(999, 131_000L), "did not clear");
		neg.clear();
		
		// 4. PhantomSpatialChoreography: Shop spacing, CP formations & idle micro-turns
		final List<int[]> occupied = new ArrayList<>();
		occupied.add(new int[] { 82000, 148000 });
		occupied.add(new int[] { 82050, 148020 });
		occupied.add(new int[] { 81960, 147980 });
		final int[] relocated = PhantomSpatialChoreography.findFreeSpot2D(82000, 148000, occupied, 75, 80, 220);
		boolean clearFromAll = relocated != null;
		if (clearFromAll)
		{
			for (int[] pt : occupied)
			{
				if (Math.hypot(relocated[0] - pt[0], relocated[1] - pt[1]) < 75.0)
				{
					clearFromAll = false;
				}
			}
		}
		check("Shop anti-stacking relocates >= 75 units from all seated traders", clearFromAll, "relocated=" + (relocated == null ? "null" : relocated[0] + "," + relocated[1]));
		
		final int[] alreadyClear = PhantomSpatialChoreography.findFreeSpot2D(83000, 149000, occupied, 75, 80, 220);
		check("Shop placement keeps origin when already clear", (alreadyClear != null) && (alreadyClear[0] == 83000) && (alreadyClear[1] == 149000), "got moved unnecessarily");
		
		check("FormationRole TANK (PALADIN)", PhantomSpatialChoreography.classifyRole(PlayerClass.PALADIN) == FormationRole.TANK, "got " + PhantomSpatialChoreography.classifyRole(PlayerClass.PALADIN));
		check("FormationRole HEALER_BARD (BISHOP)", PhantomSpatialChoreography.classifyRole(PlayerClass.BISHOP) == FormationRole.HEALER_BARD, "got " + PhantomSpatialChoreography.classifyRole(PlayerClass.BISHOP));
		check("FormationRole HEALER_BARD (BLADEDANCER)", PhantomSpatialChoreography.classifyRole(PlayerClass.BLADEDANCER) == FormationRole.HEALER_BARD, "got " + PhantomSpatialChoreography.classifyRole(PlayerClass.BLADEDANCER));
		check("FormationRole RANGED_DD (HAWKEYE)", PhantomSpatialChoreography.classifyRole(PlayerClass.HAWKEYE) == FormationRole.RANGED_DD, "got " + PhantomSpatialChoreography.classifyRole(PlayerClass.HAWKEYE));
		check("FormationRole RANGED_DD (SORCERER)", PhantomSpatialChoreography.classifyRole(PlayerClass.SORCERER) == FormationRole.RANGED_DD, "got " + PhantomSpatialChoreography.classifyRole(PlayerClass.SORCERER));
		check("FormationRole MELEE_DD (GLADIATOR)", PhantomSpatialChoreography.classifyRole(PlayerClass.GLADIATOR) == FormationRole.MELEE_DD, "got " + PhantomSpatialChoreography.classifyRole(PlayerClass.GLADIATOR));
		
		// Heading 0 => forward is +X, right is +Y.
		final int[] tankPos = PhantomSpatialChoreography.computeFormationOffset(1000, 2000, 0, FormationRole.TANK, 0);
		final int[] meleeL = PhantomSpatialChoreography.computeFormationOffset(1000, 2000, 0, FormationRole.MELEE_DD, 0);
		final int[] meleeR = PhantomSpatialChoreography.computeFormationOffset(1000, 2000, 0, FormationRole.MELEE_DD, 1);
		final int[] rangedPos = PhantomSpatialChoreography.computeFormationOffset(1000, 2000, 0, FormationRole.RANGED_DD, 0);
		final int[] healerPos = PhantomSpatialChoreography.computeFormationOffset(1000, 2000, 0, FormationRole.HEALER_BARD, 0);
		check("CP formation depth order: Tank > Leader > Ranged > Healer",
			(tankPos[0] > 1000) && (rangedPos[0] < 1000) && (healerPos[0] < rangedPos[0]),
			"tankX=" + tankPos[0] + " rangedX=" + rangedPos[0] + " healerX=" + healerPos[0]);
		check("CP formation melee on opposite flanks",
			(meleeL[1] > 2050) && (meleeR[1] < 1950),
			"meleeL.y=" + meleeL[1] + " meleeR.y=" + meleeR[1]);
		
		// Heading bounds strictly in [0, 65535]
		boolean headingBoundsOk = true;
		for (int deg = -360; deg <= 360; deg += 30)
		{
			final int h = PhantomSpatialChoreography.computeIdleFacingHeading(0, 100, 100, 200, 50, deg);
			if ((h < 0) || (h >= 65536))
			{
				headingBoundsOk = false;
			}
		}
		check("Idle micro-turn headings strictly in [0, 65535]", headingBoundsOk, "out of bounds heading");
		
		// 5. Production invariants check on repo configs
		final Path repoRoot = Path.of(".").toAbsolutePath().normalize();
		final String phantomIni = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"));
		check("Prod invariant: Phantom.ini Enabled = True", phantomIni.contains("Enabled = True"), "Enabled != True");
		check("Prod invariant: Phantom.ini AutoSpawnCount = 60", phantomIni.contains("AutoSpawnCount = 60"), "AutoSpawnCount != 60");
		check("Prod invariant: Phantom.ini ChatBrain = template", phantomIni.contains("ChatBrain = template"), "ChatBrain != template");
		check("Prod invariant: Phantom.ini PoliticsAllowWarOnLiveClans = False", phantomIni.contains("PoliticsAllowWarOnLiveClans = False"), "PoliticsAllowWarOnLiveClans != False");
		check("Prod invariant: Phase 7 keys present in Phantom.ini",
			phantomIni.contains("ChatActionsEnabled = True") && phantomIni.contains("TradeNegotiatorEnabled = True") && phantomIni.contains("SpatialChoreographyEnabled = True"),
			"missing Phase 7 config keys");
		
		final String chatRu = Files.readString(repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/phantom/phantom_chat_ru.txt"));
		check("Russian chat lines for Phase 7 present",
			chatRu.contains("[chat_action_buff]") && chatRu.contains("[chat_action_not_buffer]") && chatRu.contains("[trade_offer]") && chatRu.contains("[trade_decline_price]") && chatRu.contains("[trade_thanks]"),
			"missing Phase 7 chat sections");
		
		System.out.println("=== Phase 7 Summary: " + passed + " passed, " + failed + " failed ===");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
