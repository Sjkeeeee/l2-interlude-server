/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomCrestFactory;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowInfoUpdate;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListAdd;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

/**
 * Clans of phantoms: up to ClanCount clans led by phantoms (level 10+), ClanJoinPercent of phantoms join one, clan chat from the templates.
 * Optional clan level-up (paid by the leader with adena, up to ClanMaxLevel and the stage clan level cap). No sieges yet.
 */
public final class PhantomClans
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClans.class.getName());
	private static final String[] PREFIX =
	{
		"Dark",
		"Storm",
		"Elite",
		"Shadow",
		"Nord",
		"Rus",
		"Iron",
		"Night",
		"Wild",
		"Blood",
		"Silver",
		"Old",
		"Black",
		"Red"
	};
	private static final String[] SUFFIX =
	{
		"Legion",
		"Wolves",
		"Bratva",
		"Guard",
		"Order",
		"Clan",
		"Army",
		"Squad",
		"Hunters",
		"Pride",
		"Family",
		"Lords"
	};
	
	public static final AtomicLong CREATED = new AtomicLong();
	public static final AtomicLong JOINED = new AtomicLong();
	public static final AtomicLong LEVEL_UPS = new AtomicLong();
	
	private PhantomClans()
	{
	}
	
	/** @return the clans whose leader is a phantom character. */
	public static List<Clan> phantomClans()
	{
		final List<Clan> list = new ArrayList<>();
		for (Clan clan : ClanTable.getInstance().getClans())
		{
			if (PhantomManager.getInstance().isPhantomCharacter(clan.getLeaderId()))
			{
				list.add(clan);
			}
		}
		return list;
	}
	
	/** Called once a minute by the manager. */
	public static void tick()
	{
		if (!PhantomConfig.CLAN_ENABLED)
		{
			return;
		}
		try
		{
			final List<Clan> clans = phantomClans();
			final List<PhantomBrain> active = new ArrayList<>(PhantomManager.getInstance().getActive());
			Collections.shuffle(active);
			if (clans.size() < PhantomConfig.CLAN_COUNT)
			{
				for (PhantomBrain b : active)
				{
					final Player p = b.getPlayer();
					if ((p.getClanId() == 0) && (p.getLevel() >= 10) && !b.isMerchant() && (System.currentTimeMillis() >= p.getClanCreateExpiryTime()))
					{
						final Clan clan = create(p);
						if (clan != null)
						{
							clans.add(clan);
						}
						break;
					}
				}
			}
			if (clans.isEmpty())
			{
				return;
			}
			int joins = 0;
			for (PhantomBrain b : active)
			{
				final Player p = b.getPlayer();
				if ((joins >= 3) || (p.getClanId() != 0) || (Math.floorMod(p.getObjectId() * 7, 100) >= PhantomConfig.CLAN_JOIN_PERCENT) || (System.currentTimeMillis() < p.getClanJoinExpiryTime()))
				{
					continue;
				}
				final Clan clan = clans.get(Rnd.get(clans.size()));
				if (clan.getMembersCount() < clan.getMaxNrOfMembers(0))
				{
					join(clan, p);
					joins++;
				}
			}
			for (Clan clan : clans)
			{
				levelUp(clan);
				PhantomCrestFactory.ensureClanCrest(clan);
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: clan tick error: " + e);
		}
	}
	
	private static Clan create(Player leader)
	{
		for (int i = 0; i < 10; i++)
		{
			String name = PREFIX[Rnd.get(PREFIX.length)] + SUFFIX[Rnd.get(SUFFIX.length)];
			if (Rnd.get(3) == 0)
			{
				name = name + Rnd.get(1, 99);
			}
			if ((name.length() > 16) || (ClanTable.getInstance().getClanByName(name) != null))
			{
				continue;
			}
			final Clan clan = ClanTable.getInstance().createClan(leader, name);
			if (clan != null)
			{
				CREATED.incrementAndGet();
				PhantomCrestFactory.ensureClanCrest(clan);
				leader.broadcastUserInfo();
				final String line = PhantomChat.line("clan_recruit", PhantomChat.persona(leader), Map.of("name", name));
				PhantomChat.shout(leader, ChatType.SHOUT, line);
				return clan;
			}
		}
		return null;
	}
	
	/** Join like after accepting a clan invitation (RequestAnswerJoinPledge). */
	private static void join(Clan clan, Player p)
	{
		p.setPledgeType(0);
		p.setPowerGrade(5);
		clan.addClanMember(p);
		p.setClanPrivileges(clan.getRankPrivs(p.getPowerGrade()));
		final SystemMessage sm = new SystemMessage(SystemMessageId.S1_HAS_JOINED_THE_CLAN);
		sm.addString(p.getName());
		clan.broadcastToOnlineMembers(sm);
		clan.broadcastToOtherOnlineMembers(new PledgeShowMemberListAdd(p), p);
		clan.broadcastToOnlineMembers(new PledgeShowInfoUpdate(clan));
		p.setClanJoinExpiryTime(0);
		p.broadcastUserInfo();
		JOINED.incrementAndGet();
		
		ThreadPool.schedule(() -> PhantomChat.clan(p, PhantomChat.line("clan_join", PhantomChat.persona(p), Map.of())), Rnd.get(2000, 6000));
		final List<Player> others = clan.getOnlineMembers(p.getObjectId());
		if (!others.isEmpty())
		{
			final Player other = others.get(Rnd.get(others.size()));
			if (PhantomManager.isPhantom(other))
			{
				ThreadPool.schedule(() -> PhantomChat.clan(other, PhantomChat.line("clan_welcome", PhantomChat.persona(other), Map.of("name", p.getName()))), Rnd.get(6000, 12000));
			}
		}
	}
	
	/**
	 * Level-up when the clan is almost full, by the phantom leader at the village master with the real requirements (Clan.levelUpClan: SP,
	 * adena, clan quest tokens, reputation), up to ClanMaxLevel and the stage clan level cap.
	 */
	private static void levelUp(Clan clan)
	{
		int max = PhantomConfig.CLAN_MAX_LEVEL;
		final int stageCap = PhantomStage.clanLevelCap();
		if (stageCap > 0)
		{
			max = Math.min(max, stageCap);
		}
		final int[] mins = PhantomEndgame.CLAN_MIN_MEMBERS;
		final int need = mins.length == 0 ? 0 : mins[Math.min(clan.getLevel(), mins.length - 1)];
		if ((clan.getLevel() >= max) || (clan.getMembersCount() < Math.min(need, clan.getMaxNrOfMembers(0))))
		{
			return;
		}
		final Player leader = clan.getLeader().getPlayer();
		if ((leader == null) || !PhantomManager.isPhantom(leader) || !PhantomEndgame.levelUp(clan))
		{
			return;
		}
		LEVEL_UPS.incrementAndGet();
		LOGGER.info("Phantoms: clan " + clan.getName() + " reached level " + clan.getLevel());
		PhantomChat.clan(leader, PhantomChat.line("clan_levelup", PhantomChat.persona(leader), Map.of("name", clan.getName())));
	}
	
	/** GM test: every phantom clan leader gets the SP and adena of the next levels (the items and the level-up itself stay the real ones). */
	public static void grantForTest()
	{
		for (Clan clan : phantomClans())
		{
			final Player leader = clan.getLeader().getPlayer();
			if ((leader != null) && PhantomManager.isPhantom(leader))
			{
				leader.setSp(leader.getSp() + 6_000_000);
				leader.addAdena(org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.NONE, 4_000_000, null, false);
			}
		}
	}
	
	/** GM test: run the clan logic n times at once (creation, joins, level-ups). */
	public static void fastForward(int times)
	{
		for (int i = 0; i < times; i++)
		{
			tick();
		}
	}
	
	/** Background clan chat line (from the chat tick). */
	public static void chat(Player p)
	{
		final Clan clan = p.getClan();
		if ((clan == null) || clan.getOnlineMembers(p.getObjectId()).isEmpty())
		{
			return;
		}
		PhantomChat.clan(p, PhantomChat.line(Rnd.nextBoolean() ? "clan" : "amb_group_banter", PhantomChat.persona(p), Map.of("name", clan.getName(), "lvl", String.valueOf(p.getLevel()))));
	}
	
	/** Purge: disband every clan led by a phantom. */
	public static int destroyAll()
	{
		int n = 0;
		for (Clan clan : phantomClans())
		{
			ClanTable.getInstance().destroyClan(clan.getId());
			n++;
		}
		return n;
	}
	
	public static String stats()
	{
		return "Clans: phantomClans=" + phantomClans().size() + " created=" + CREATED.get() + " joined=" + JOINED.get() + " levelUps=" + LEVEL_UPS.get();
	}
}
