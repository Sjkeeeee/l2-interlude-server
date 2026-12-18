/*
 * Copyright (c) 2013 L2jMobius
 * 
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * 
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * 
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package quests.Q00619_RelicsOfTheOldEmpire;

import java.util.HashMap;
import java.util.Map;

import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestSound;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.script.State;

public class Q00619_RelicsOfTheOldEmpire extends Quest
{
	// NPC
	private static int GHOST_OF_ADVENTURER = 31538;
	
	// Items
	private static int RELICS = 7254;
	private static int ENTRANCE = 7075;
	
	// Rewards ; all S grade weapons recipe (60%)
	private static int[] RECIPES =
	{
		6881,
		6883,
		6885,
		6887,
		6891,
		6893,
		6895,
		6897,
		6899,
		7580
	};
	
	// Drop chances are out of 1,000,000 (aCis rev 409 droplists); values above 1,000,000 drop several relics.
	private static final Map<Integer, Integer> IMPERIAL_TOMB_DROPLIST = new HashMap<>();
	static
	{
		IMPERIAL_TOMB_DROPLIST.put(21396, 1510000);
		IMPERIAL_TOMB_DROPLIST.put(21397, 500000);
		IMPERIAL_TOMB_DROPLIST.put(21398, 950000);
		IMPERIAL_TOMB_DROPLIST.put(21399, 840000);
		IMPERIAL_TOMB_DROPLIST.put(21400, 760000);
		IMPERIAL_TOMB_DROPLIST.put(21401, 670000);
		IMPERIAL_TOMB_DROPLIST.put(21402, 690000);
		IMPERIAL_TOMB_DROPLIST.put(21403, 800000);
		IMPERIAL_TOMB_DROPLIST.put(21404, 900000);
		IMPERIAL_TOMB_DROPLIST.put(21405, 640000);
		IMPERIAL_TOMB_DROPLIST.put(21406, 870000);
		IMPERIAL_TOMB_DROPLIST.put(21407, 560000);
		IMPERIAL_TOMB_DROPLIST.put(21408, 820000);
		IMPERIAL_TOMB_DROPLIST.put(21409, 920000);
		IMPERIAL_TOMB_DROPLIST.put(21410, 810000);
		IMPERIAL_TOMB_DROPLIST.put(21411, 660000);
		IMPERIAL_TOMB_DROPLIST.put(21412, 1060000);
		IMPERIAL_TOMB_DROPLIST.put(21413, 810000);
		IMPERIAL_TOMB_DROPLIST.put(21414, 1790000);
		IMPERIAL_TOMB_DROPLIST.put(21415, 800000);
		IMPERIAL_TOMB_DROPLIST.put(21416, 820000);
		IMPERIAL_TOMB_DROPLIST.put(21417, 1270000);
		IMPERIAL_TOMB_DROPLIST.put(21418, 660000);
		IMPERIAL_TOMB_DROPLIST.put(21419, 670000);
		IMPERIAL_TOMB_DROPLIST.put(21420, 820000);
		IMPERIAL_TOMB_DROPLIST.put(21421, 770000);
		IMPERIAL_TOMB_DROPLIST.put(21422, 880000);
		IMPERIAL_TOMB_DROPLIST.put(21423, 940000);
		IMPERIAL_TOMB_DROPLIST.put(21424, 1190000);
		IMPERIAL_TOMB_DROPLIST.put(21425, 1210000);
		IMPERIAL_TOMB_DROPLIST.put(21426, 1080000);
		IMPERIAL_TOMB_DROPLIST.put(21427, 740000);
		IMPERIAL_TOMB_DROPLIST.put(21428, 760000);
		IMPERIAL_TOMB_DROPLIST.put(21429, 800000);
		IMPERIAL_TOMB_DROPLIST.put(21430, 1100000);
		IMPERIAL_TOMB_DROPLIST.put(21431, 940000);
		IMPERIAL_TOMB_DROPLIST.put(21432, 1340000);
		IMPERIAL_TOMB_DROPLIST.put(21433, 1340000);
		IMPERIAL_TOMB_DROPLIST.put(21434, 1900000);
		IMPERIAL_TOMB_DROPLIST.put(21435, 1600000);
		IMPERIAL_TOMB_DROPLIST.put(21436, 1660000);
		IMPERIAL_TOMB_DROPLIST.put(21437, 690000);
		IMPERIAL_TOMB_DROPLIST.put(21798, 330000);
		IMPERIAL_TOMB_DROPLIST.put(21799, 610000);
		IMPERIAL_TOMB_DROPLIST.put(21800, 310000);
	}
	
	private static final Map<Integer, Integer> FOUR_SEPULCHERS_DROPLIST = new HashMap<>();
	static
	{
		FOUR_SEPULCHERS_DROPLIST.put(18120, 1280000);
		FOUR_SEPULCHERS_DROPLIST.put(18121, 1210000);
		FOUR_SEPULCHERS_DROPLIST.put(18122, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18123, 1280000);
		FOUR_SEPULCHERS_DROPLIST.put(18124, 1210000);
		FOUR_SEPULCHERS_DROPLIST.put(18125, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18126, 1280000);
		FOUR_SEPULCHERS_DROPLIST.put(18127, 1210000);
		FOUR_SEPULCHERS_DROPLIST.put(18128, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18129, 1280000);
		FOUR_SEPULCHERS_DROPLIST.put(18130, 1210000);
		FOUR_SEPULCHERS_DROPLIST.put(18131, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18132, 1300000);
		FOUR_SEPULCHERS_DROPLIST.put(18133, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18134, 900000);
		FOUR_SEPULCHERS_DROPLIST.put(18135, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18136, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18137, 890000);
		FOUR_SEPULCHERS_DROPLIST.put(18138, 1190000);
		FOUR_SEPULCHERS_DROPLIST.put(18139, 1170000);
		FOUR_SEPULCHERS_DROPLIST.put(18140, 1190000);
		FOUR_SEPULCHERS_DROPLIST.put(18141, 760000);
		FOUR_SEPULCHERS_DROPLIST.put(18142, 760000);
		FOUR_SEPULCHERS_DROPLIST.put(18143, 760000);
		FOUR_SEPULCHERS_DROPLIST.put(18144, 760000);
		FOUR_SEPULCHERS_DROPLIST.put(18145, 650000);
		FOUR_SEPULCHERS_DROPLIST.put(18146, 660000);
		FOUR_SEPULCHERS_DROPLIST.put(18147, 620000);
		FOUR_SEPULCHERS_DROPLIST.put(18148, 720000);
		FOUR_SEPULCHERS_DROPLIST.put(18149, 630000);
		FOUR_SEPULCHERS_DROPLIST.put(18166, 920000);
		FOUR_SEPULCHERS_DROPLIST.put(18167, 900000);
		FOUR_SEPULCHERS_DROPLIST.put(18168, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18169, 900000);
		FOUR_SEPULCHERS_DROPLIST.put(18170, 900000);
		FOUR_SEPULCHERS_DROPLIST.put(18171, 940000);
		FOUR_SEPULCHERS_DROPLIST.put(18172, 890000);
		FOUR_SEPULCHERS_DROPLIST.put(18173, 990000);
		FOUR_SEPULCHERS_DROPLIST.put(18174, 1220000);
		FOUR_SEPULCHERS_DROPLIST.put(18175, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18176, 990000);
		FOUR_SEPULCHERS_DROPLIST.put(18177, 1220000);
		FOUR_SEPULCHERS_DROPLIST.put(18178, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18179, 990000);
		FOUR_SEPULCHERS_DROPLIST.put(18180, 1220000);
		FOUR_SEPULCHERS_DROPLIST.put(18181, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18182, 990000);
		FOUR_SEPULCHERS_DROPLIST.put(18183, 1220000);
		FOUR_SEPULCHERS_DROPLIST.put(18184, 930000);
		FOUR_SEPULCHERS_DROPLIST.put(18185, 1230000);
		FOUR_SEPULCHERS_DROPLIST.put(18186, 1240000);
		FOUR_SEPULCHERS_DROPLIST.put(18187, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18188, 900000);
		FOUR_SEPULCHERS_DROPLIST.put(18189, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18190, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18191, 890000);
		FOUR_SEPULCHERS_DROPLIST.put(18192, 1190000);
		FOUR_SEPULCHERS_DROPLIST.put(18193, 1170000);
		FOUR_SEPULCHERS_DROPLIST.put(18194, 1200000);
		FOUR_SEPULCHERS_DROPLIST.put(18195, 910000);
		FOUR_SEPULCHERS_DROPLIST.put(18212, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18213, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18214, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18215, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18216, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18217, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18218, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18219, 3790000);
		FOUR_SEPULCHERS_DROPLIST.put(18220, 1240000);
		FOUR_SEPULCHERS_DROPLIST.put(18221, 1270000);
		FOUR_SEPULCHERS_DROPLIST.put(18222, 1210000);
		FOUR_SEPULCHERS_DROPLIST.put(18223, 900000);
		FOUR_SEPULCHERS_DROPLIST.put(18224, 1220000);
		FOUR_SEPULCHERS_DROPLIST.put(18225, 1210000);
		FOUR_SEPULCHERS_DROPLIST.put(18226, 890000);
		FOUR_SEPULCHERS_DROPLIST.put(18227, 1530000);
		FOUR_SEPULCHERS_DROPLIST.put(18228, 1150000);
		FOUR_SEPULCHERS_DROPLIST.put(18229, 1190000);
		FOUR_SEPULCHERS_DROPLIST.put(18230, 1490000);
	}
	
	public Q00619_RelicsOfTheOldEmpire()
	{
		super(619, "Relics of the Old Empire");
		registerQuestItems(RELICS);
		addStartNpc(GHOST_OF_ADVENTURER);
		addTalkId(GHOST_OF_ADVENTURER);
		addKillId(IMPERIAL_TOMB_DROPLIST.keySet());
		addKillId(FOUR_SEPULCHERS_DROPLIST.keySet());
	}
	
	@Override
	public String onEvent(String event, Npc npc, Player player)
	{
		String htmltext = event;
		final QuestState st = getQuestState(player, false);
		if (st == null)
		{
			return htmltext;
		}
		
		switch (event)
		{
			case "31538-03.htm":
			{
				st.startQuest();
				break;
			}
			case "31538-09.htm":
			{
				if (getQuestItemsCount(player, RELICS) >= 1000)
				{
					htmltext = "31538-09.htm";
					takeItems(player, RELICS, 1000);
					giveItems(player, getRandomEntry(RECIPES), 1);
				}
				else
				{
					htmltext = "31538-06.htm";
				}
				break;
			}
			case "31538-10.htm":
			{
				st.exitQuest(true, true);
				break;
			}
		}
		
		return htmltext;
	}
	
	@Override
	public String onTalk(Npc npc, Player player)
	{
		String htmltext = getNoQuestMsg(player);
		final QuestState st = getQuestState(player, true);
		
		switch (st.getState())
		{
			case State.CREATED:
			{
				htmltext = (player.getLevel() < 74) ? "31538-02.htm" : "31538-01.htm";
				break;
			}
			case State.STARTED:
			{
				if (getQuestItemsCount(player, RELICS) >= 1000)
				{
					htmltext = "31538-04.htm";
				}
				else if (hasQuestItems(player, ENTRANCE))
				{
					htmltext = "31538-06.htm";
				}
				else
				{
					htmltext = "31538-07.htm";
				}
				break;
			}
		}
		
		return htmltext;
	}
	
	@Override
	public void onKill(Npc npc, Player killer, boolean isSummon)
	{
		final QuestState qs = getRandomPartyMemberState(killer, -1, 3, npc);
		if ((qs == null) || !qs.isStarted())
		{
			return;
		}
		
		final Player partyMember = qs.getPlayer();
		final int npcId = npc.getId();
		if (IMPERIAL_TOMB_DROPLIST.containsKey(npcId))
		{
			dropItemsDivMod(partyMember, RELICS, IMPERIAL_TOMB_DROPLIST.get(npcId));
			
			// Only Imperial Tomb monsters drop Entrance Pass to the Sepulcher, always 1:30 (3.33%).
			dropItemsDivMod(partyMember, ENTRANCE, 33333);
		}
		else if (FOUR_SEPULCHERS_DROPLIST.containsKey(npcId))
		{
			dropItemsDivMod(partyMember, RELICS, FOUR_SEPULCHERS_DROPLIST.get(npcId));
		}
	}
	
	/**
	 * aCis rev 409 DROP_DIVMOD semantics: chance / 1,000,000 guaranteed items plus a chance for one more.
	 */
	private static void dropItemsDivMod(Player player, int itemId, int dropChance)
	{
		final int chance = (int) (dropChance * RatesConfig.QUEST_ITEM_DROP_AMOUNT_MULTIPLIER);
		int amount = chance / 1000000;
		if (getRandom(1000000) < (chance % 1000000))
		{
			amount++;
		}
		
		if (amount > 0)
		{
			giveItems(player, itemId, amount);
			playSound(player, QuestSound.ITEMSOUND_QUEST_ITEMGET);
		}
	}
}
