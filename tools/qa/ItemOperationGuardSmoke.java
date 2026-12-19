import java.nio.file.Files;
import java.nio.file.Path;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.mechanics.multisell.ExchangeOutput;
import org.l2jmobius.gameserver.network.clientpackets.MultiSellChoose;

/**
 * Boundary checks of the item count guards used by the item operation handlers, plus a source check
 * that every handler in scope still contains its guard. Defensive regression check only.
 * Run from the repository root.
 */
public final class ItemOperationGuardSmoke
{
	private static int _passed;
	private static int _total;
	
	private static final Path PACKETS = Path.of("L2J_Mobius_CT_0_Interlude", "java", "org", "l2jmobius", "gameserver", "network", "clientpackets");
	
	public static void main(String[] args) throws Exception
	{
		// No GameServer config startup in this JVM; set the shipped limit before Inventory initializes.
		PlayerConfig.MAX_ADENA = 2_000_000_000;

		// Multisell: count * amount must stay positive and fit in an int.
		check("multisell amount 0", MultiSellChoose.isCountOverflow(1, 0));
		check("multisell amount -1", MultiSellChoose.isCountOverflow(1, -1));
		check("multisell amount min", MultiSellChoose.isCountOverflow(1, Integer.MIN_VALUE));
		check("multisell negative ingredient", MultiSellChoose.isCountOverflow(-1, 1));
		check("multisell max*2", MultiSellChoose.isCountOverflow(Integer.MAX_VALUE, 2));
		check("multisell boundary overflow", MultiSellChoose.isCountOverflow((Integer.MAX_VALUE / 3) + 1, 3));
		check("multisell boundary ok", !MultiSellChoose.isCountOverflow(Integer.MAX_VALUE / 3, 3));
		check("multisell normal", !MultiSellChoose.isCountOverflow(500, 10000));
		check("multisell sum overflow", MultiSellChoose.isSumOverflow(Integer.MAX_VALUE, 1));
		check("multisell sum negative", MultiSellChoose.isSumOverflow(-5, 1));
		check("multisell sum ok", !MultiSellChoose.isSumOverflow(Integer.MAX_VALUE - 1, 1));
		
		// Stack limit: adena is capped at MAX_ADENA, other stacks at Integer.MAX_VALUE.
		final int adena = Inventory.ADENA_ID;
		check("adena at cap + 1", ItemContainer.isStackOverflow(adena, Inventory.MAX_ADENA, 1));
		check("adena near cap", ItemContainer.isStackOverflow(adena, Inventory.MAX_ADENA - 5, 6));
		check("adena exactly cap", !ItemContainer.isStackOverflow(adena, Inventory.MAX_ADENA - 5, 5));
		check("adena add max", ItemContainer.isStackOverflow(adena, 1, Integer.MAX_VALUE));
		check("adena zero add", !ItemContainer.isStackOverflow(adena, Inventory.MAX_ADENA, 0));
		check("stack near max", ItemContainer.isStackOverflow(1864, Integer.MAX_VALUE - 1, 2));
		check("stack exactly max", !ItemContainer.isStackOverflow(1864, Integer.MAX_VALUE - 1, 1));
		check("stack normal", !ItemContainer.isStackOverflow(1864, 5, 2));
		check("stack combined credit at cap", !ItemContainer.isStackOverflow(1864, 5, (long) Integer.MAX_VALUE - 5));
		check("stack combined credit uses long", ItemContainer.isStackOverflow(1864, 5, 2L * Integer.MAX_VALUE));
		check("stack near long limit rejected", ItemContainer.isStackOverflow(1864, 100, Long.MAX_VALUE));
		check("stack already beyond limit rejected", ItemContainer.isStackOverflow(1864, Long.MAX_VALUE, 1));
		check("invalid current stack refused", ItemContainer.isStackOverflow(1864, Long.MIN_VALUE, 1));
		
		// Prepared exchange outputs aggregate all credits to one stack.
		check("exchange adena credit at limit", ExchangeOutput.canCreditStack(adena, Inventory.MAX_ADENA - 5, 2L + 3));
		check("exchange total adena credit beyond limit", !ExchangeOutput.canCreditStack(adena, Inventory.MAX_ADENA - 5, 2L + 4));
		check("exchange existing ordinary stack credit", ExchangeOutput.canCreditStack(1864, 8, 3L + 9));
		check("exchange exact ordinary stack credit", ExchangeOutput.canCreditStack(1864, 2, (long) Integer.MAX_VALUE - 2));
		check("exchange total stack credit stays wide", !ExchangeOutput.canCreditStack(1864, 0, 2L * Integer.MAX_VALUE));
		check("exchange credit handles Long.MAX_VALUE", !ExchangeOutput.canCreditStack(1864, 1, Long.MAX_VALUE));
		check("exchange invalid credit rejected", !ExchangeOutput.canCreditStack(1864, 1, -1));
		check("exchange weight preserves normal sums", ExchangeOutput.accumulateWeight(50, 25, 4) == 150);
		final long overweight = (long) Integer.MAX_VALUE + 1;
		check("exchange huge output weight is bounded", ExchangeOutput.accumulateWeight(0, Integer.MAX_VALUE, Integer.MAX_VALUE) == overweight);
		check("exchange heavy sums stay bounded", ExchangeOutput.accumulateWeight(overweight, Integer.MAX_VALUE, Integer.MAX_VALUE) == overweight);

		// Source guards per handler.
		guard("MultiSellChoose.java", "(_amount < 1) || (_amount > GeneralConfig.MULTISELL_AMOUNT_LIMIT)", "list.getListId() != _listId", "isCountOverflow(e.getItemCount(), _amount)", "stackCredits.merge", "ExchangeOutput.canCreditStack(", "ExchangeOutput.accumulateWeight(", "addToTreasury((long)", "npc.canInteract(player)", "ServerStage.isShopLocked");
		guard("SetPrivateStoreListSell.java", "(cnt < 1) || (price < 0)", "player.getActiveTradeList() != null", "(MAX_ADENA / _count) < _price");
		guard("SetPrivateStoreListBuy.java", "(cnt < 1) || (price < 0)", "totalCost > player.getAdena()");
		guard("RequestPrivateStoreBuy.java", "(cnt < 1) || (price < 0)", "getClientDialog(ClientDialog.Type.PRIVATE_BUY)", "dialog.source() != storePlayer");
		guard("RequestPrivateStoreSell.java", "(cnt < 1) || (price < 0)", "getClientDialog(ClientDialog.Type.PRIVATE_SELL)", "dialog.source() != storePlayer");
		guard("RequestEnchantItem.java", "player.getInventory().getItemByObjectId(item.getObjectId()) != item", "player.isProcessingTransaction() || player.isInStoreMode()", "ServerStage.refuseItem(player, item)");
		guard("RequestCrystallizeItem.java", "if (_count < 1)", "inventory.getItemByObjectId(_objectId)", "if (removedItem == null)");
		guard("RequestGiveItemToPet.java", "(_amount <= 0)", "_amount > item.getCount()", "player.getInventory().getItemByObjectId(_objectId)");
		guard("RequestGetItemFromPet.java", "(_amount <= 0)", "_amount > item.getCount()", "pet.getInventory().getItemByObjectId(_objectId)");
		guard("RequestDestroyItem.java", "if (_count < 1)", "player.getInventory().getItemByObjectId(_objectId)", "player.isProcessingTransaction() || player.isInStoreMode()");
		guard("RequestDropItem.java", "if (_count < 0)", "(_count == 0)", "_count > item.getCount()", "player.validateItemManipulation(_objectId, ItemProcessType.DROP)");
		guard("AddTradeItem.java", "if (_count < 1)", "player.validateItemManipulation(_objectId, ItemProcessType.TRANSFER)");
		guard("TradeDone.java", "player.calculateDistance3D(trade.getPartner()) > 150", "trade.isLocked()");
		guard("SendWareHouseDepositList.java", "(count < 1)", "player.checkItemManipulation(itemHolder.getId(), itemHolder.getCount(), \"deposit\")", "getClientDialog(ClientDialog.Type.WAREHOUSE_DEPOSIT)", "stackCredits.merge", "ItemContainer.isStackOverflow(credit.getKey()", "final long fee");
		guard("SendWareHouseWithDrawList.java", "(cnt < 1)", "item.getCount() < i.getCount()", "getClientDialog(ClientDialog.Type.WAREHOUSE_WITHDRAW)");
		guard("RequestBuyItem.java", "getClientDialog(ClientDialog.Type.MERCHANT_BUY)", "ServerStage.isShopLocked");
		guard("RequestSellItem.java", "getClientDialog(ClientDialog.Type.MERCHANT_SELL)");
		guard("RequestBuySeed.java", "getClientDialog(ClientDialog.Type.MANOR_SEEDS)");
		guard("RequestProcureCropList.java", "getClientDialog(ClientDialog.Type.MANOR_CROPS)");

		final String dialog = Files.readString(PACKETS.getParent().resolve("ClientDialog.java"));
		check("NPC windows recheck interaction", dialog.contains("npc.canInteract(player)"));
		check("player windows recheck instance and range", dialog.contains("source.getInstanceId() == player.getInstanceId()") && dialog.contains("player.isInsideRadius3D(source, Npc.INTERACTION_DISTANCE)"));
		check("windows respect player state and store mode", dialog.contains("!player.canUseClientInteraction() || player.isInStoreMode()"));
		
		final Path holders = PACKETS.getParent().resolve("holders").resolve("TradeList.java");
		final String trade = Files.readString(holders);
		check("TradeList count <= 0 rejected", trade.contains("(count <= 0) || (count > item.getCount())"));
		check("TradeList stack overflow checked", trade.contains("isStackOverflow"));
		final String container = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude", "java", "org", "l2jmobius", "gameserver", "entity", "itemcontainer", "ItemContainer.java"));
		check("transferItem rejects count < 1", container.contains("if (count < 1)"));
		check("destroyItem rejects count < 0", container.contains("if (count < 0)"));
		final String player = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude", "java", "org", "l2jmobius", "gameserver", "entity", "actor", "Player.java"));
		check("pickup keeps a full stack on the ground", player.contains("ItemContainer.isStackOverflow(target.getId(), existing.getCount(), target.getCount())"));
		
		final String pet = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude", "java", "org", "l2jmobius", "gameserver", "entity", "actor", "instance", "Pet.java"));
		check("pet pickup keeps a full stack on the ground", pet.contains("ItemContainer.isStackOverflow(target.getId(), existing.getCount(), target.getCount())"));
		final String party = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude", "java", "org", "l2jmobius", "gameserver", "entity", "groups", "Party.java"));
		check("party loot returns a full stack to the ground", party.contains("ItemContainer.isStackOverflow(item.getId(), existing.getCount(), item.getCount())"));
		check("party adena returns an overflowing pile to the ground", party.contains("adenaShareWouldOverflow"));
		
		System.out.println("Item operation guards: " + _passed + "/" + _total + (_passed == _total ? " PASS" : " FAIL"));
		if (_passed != _total)
		{
			System.exit(1);
		}
	}
	
	private static void guard(String file, String... needles) throws Exception
	{
		final String src = Files.readString(PACKETS.resolve(file));
		for (String needle : needles)
		{
			check(file + " has [" + needle + "]", src.contains(needle));
		}
	}
	
	private static void check(String name, boolean ok)
	{
		_total++;
		if (ok)
		{
			_passed++;
		}
		else
		{
			System.out.println("FAIL: " + name);
		}
	}
}
