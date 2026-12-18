package org.l2jmobius.gameserver.managers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.l2jmobius.gameserver.entity.clan.Clan;

/** Offline checks for protections used by the Interlude packet handlers. */
public class PacketTransactionSmoke
{
	private static final Path GAME = Path.of("L2J_Mobius_CT_0_Interlude", "java", "org", "l2jmobius", "gameserver");
	private static final Path PACKETS = GAME.resolve("network").resolve("clientpackets");

	public static void main(String[] args) throws Exception
	{
		require(!Clan.isValidRank(0) && !Clan.isValidRank(10), "Clan rank bounds");
		for (int rank = 1; rank <= 9; rank++)
		{
			require(Clan.isValidRank(rank), "Normal clan rank " + rank);
		}
		checkCraftReservations();
		ordered("RequestEnchantItem.java", "synchronized (item)", "getItemByObjectId(item.getObjectId()) != item", "setActiveEnchantItemId(Player.ID_NONE)", "destroyItem(ItemProcessType.FEE");
		ordered("RequestRefine.java", "getClientDialog(ClientDialog.Type.REFINE)", "generateRandomAugmentation", "if (!takeMaterials", "targetItem.setAugmentation");
		ordered("RequestRefineCancel.java", "getClientDialog(ClientDialog.Type.REFINE_CANCEL)", "synchronized (targetItem)", "getItemByObjectId(targetItem.getObjectId()) != targetItem", "reduceAdena");
		ordered("RequestPackageSendableItemList.java", "getAccountChars().containsKey", "getClientDialog(ClientDialog.Type.FREIGHT_TARGET)", "openClientDialog(ClientDialog.Type.FREIGHT_SEND");
		ordered("RequestPackageSend.java", "!seen.add(objId)", "ClientDialog.Type.FREIGHT_SEND", "dialog.listId() != _objectId", "(long) _items.length", "fee > Inventory.MAX_ADENA", "reduceAdena");
		ordered("RequestRecipeShopMakeItem.java", "getClientDialog(ClientDialog.Type.RECIPE_SHOP)", "manufacturer.getObjectId() != _id", "requestManufactureItem");
		ordered("RequestRecipeItemMakeSelf.java", "canUseClientInteraction()", "requestMakeItem");
		ordered("RequestJoinParty.java", "offerPartyInvitation", "new AskJoinParty");
		ordered("RequestAnswerJoinParty.java", "takePartyInvitation", "canAccept", "joinParty");
		ordered("RequestExAskJoinMPCC.java", "canInvite(player)", "offerCommandChannelInvitation", "new ExAskJoinMPCC");
		ordered("RequestExAcceptJoinMPCC.java", "takeCommandChannelInvitation", "player.getParty() != targetParty", "addParty(targetParty)");
		ordered("RequestExMPCCShowPartyMembersInfo.java", "targetParty.isLeader(target)", "channel == targetParty.getCommandChannel()", "new ExMPCCShowPartyMemberInfo");
		ordered("RequestExOustFromMPCC.java", "channel == targetParty.getCommandChannel()", "targetParty == party", "channel.removeParty(targetParty)");
		ordered("RequestPledgePower.java", "Clan.isValidRank", "ClanPrivileges.getCompleteMask()", "clan.setRankPrivs");
		ordered("RequestPledgeSetMemberPowerGrade.java", "Clan.isValidRank", "member.setPowerGrade");
		ordered("RequestPledgeSetAcademyMaster.java", "apprenticeMember.getSponsor() != sponsorMember.getObjectId()", "apprentice.setSponsor(0)");
		ordered("RequestPledgeReorganizeMember.java", "member2.getPledgeType() != _newPledgeType", "member1.setPledgeType");
		ordered("RequestActionUse.java", "player.isTeleporting()", "switch (_actionId)");
		ordered("UseItem.java", "player.isTeleporting()", "item.getOwnerId() != player.getObjectId()", "canManipulateWithItemId");
		System.out.println("Packet transaction smoke: rank bounds, 1024 parallel craft rounds and 19 packet contracts PASS");
	}

	private static void checkCraftReservations() throws Exception
	{
		final var reservations = new ConcurrentHashMap<Integer, Object>();
		final Object first = new Object();
		final Object second = new Object();
		require(RecipeManager.reserveParticipants(reservations, 1, 1, first), "Self-crafting can start");
		require(!RecipeManager.reserveParticipants(reservations, 2, 1, second) && !reservations.containsKey(2), "Busy customer releases tentative slot");
		reservations.clear();
		try (var executor = Executors.newFixedThreadPool(2))
		{
			for (int round = 0; round < 1024; round++)
			{
				final CountDownLatch start = new CountDownLatch(1);
				final int left = (round % 2 == 0) ? 7 : 8;
				final int otherCustomer = (round % 2 == 0) ? 10 : 9;
				final var a = executor.submit(() ->
				{
					start.await();
					return RecipeManager.reserveParticipants(reservations, left, 9, first);
				});
				final var b = executor.submit(() ->
				{
					start.await();
					return RecipeManager.reserveParticipants(reservations, 7, otherCustomer, second);
				});
				start.countDown();
				require(a.get(10, TimeUnit.SECONDS) ^ b.get(10, TimeUnit.SECONDS), "An actor is reserved by exactly one craft");
				require(reservations.size() == 2, "Only the winning craft retains its two slots");
				reservations.clear();
			}
		}
	}

	private static void ordered(String file, String... expressions) throws Exception
	{
		final String code = Files.readString(PACKETS.resolve(file));
		int position = 0;
		for (String expression : expressions)
		{
			position = code.indexOf(expression, position);
			require(position >= 0, file + " requires " + expression);
			position += expression.length();
		}
	}

	private static void require(boolean valid, String check)
	{
		if (!valid)
		{
			throw new AssertionError(check);
		}
	}
}
