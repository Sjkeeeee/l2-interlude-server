/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.DawnPriest;
import org.l2jmobius.gameserver.entity.actor.instance.DungeonGatekeeper;
import org.l2jmobius.gameserver.entity.actor.instance.DuskPriest;
import org.l2jmobius.gameserver.entity.actor.instance.SignsPriest;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Safe party travel for the endgame knowledge base, using the server's native dungeon gates. */
public final class PhantomEndgameTravel
{
	private static final Logger LOGGER = Logger.getLogger(PhantomEndgameTravel.class.getName());

	private PhantomEndgameTravel()
	{
	}

	public static PhantomEndgameKb.Access access()
	{
		final SevenSigns ss = SevenSigns.getInstance();
		return new PhantomEndgameKb.Access(ss.getCurrentPeriod(), ss.getCabalHighestScore(),
			ss.getSealOwner(SevenSigns.SEAL_AVARICE), ss.getSealOwner(SevenSigns.SEAL_GNOSIS),
			FeatureConfig.ALT_SEVENSIGNS_OPEN_CATACUMBS, FeatureConfig.ALT_SEVENSIGNS_OPEN_NECROPOLIS);
	}

	public static boolean allowed(Player p, PhantomEndgameKb.Dungeon d, PhantomEndgameKb.Access a)
	{
		return (p != null) && (d != null) && PhantomEndgameKb.canEnter(a, SevenSigns.getInstance().getPlayerCabal(p.getObjectId()), d.necropolis());
	}

	private static boolean dedicated(Player p, PhantomBrain b)
	{
		return (b == null) || (b.getTask() != null) || PhantomPartyRecruiter.getInstance().isGatheringCatacombParty(p.getObjectId());
	}

	public static boolean isSpot(PhantomSpots.Spot s)
	{
		return (s != null) && (s.key() != null) && s.key().startsWith(PhantomEndgameKb.SPOT_PREFIX);
	}

	/** Rechecked immediately before entering, because party membership and the Seven Signs period can change. */
	public static boolean eligible(Player leader, PhantomEndgameKb.Dungeon d)
	{
		try
		{
			if ((leader == null) || (d == null) || !PhantomConfig.SEVEN_SIGNS_ENABLED || !PhantomConfig.ENDGAME_KB_SPOTS_ENABLED
				|| !PhantomEndgameKb.Section.SEVEN_SIGNS.enabled())
			{
				return false;
			}
			final PhantomEndgameKb kb = PhantomEndgameKb.getInstance();
			if (kb.dungeon(d.key()) == null)
			{
				return false;
			}
			final Party party = leader.getParty();
			if ((party == null) || (party.getLeader() != leader) || (party.getMembers().size() < 2))
			{
				return false;
			}
			if (!PhantomSpots.pointOpen(d.anchor()) || !PhantomSpots.pointOpen(d.landing()) || !stageOpen(d))
			{
				return false;
			}
			final boolean inside = leader.isIn7sDungeon();
			final PhantomEndgameKb.Access a = access();
			for (Player m : new ArrayList<>(party.getMembers()))
			{
				if ((m == null) || !PhantomManager.isPhantom(m) || !m.isOnline() || m.isDead() || m.isTeleporting()
					|| m.isInCombat() || m.isInStoreMode() || m.isInOlympiadMode() || (m.getInstanceId() != 0)
					|| !d.inBand(m.getLevel()) || !allowed(m, d, a))
				{
					return false;
				}
				final PhantomBrain b = PhantomManager.getInstance().getBrain(m);
				if (dedicated(m, b))
				{
					return false;
				}
				if ((m != leader) && (b.getLeader() != leader))
				{
					return false;
				}
				if (inside)
				{
					if (!m.isIn7sDungeon() || !d.contains(m.getX(), m.getY(), m.getZ()))
					{
						return false;
					}
				}
				else
				{
					if (m.isIn7sDungeon())
					{
						return false;
					}
					if ((m != leader) && (m.calculateDistance2D(leader) > 4000)
						&& !(m.isInsideZone(ZoneId.PEACE) && leader.isInsideZone(ZoneId.PEACE)))
					{
						return false;
					}
				}
			}
			return true;
		}
		catch (Exception e)
		{
			LOGGER.fine("Phantom endgame KB: dungeon check failed: " + e);
			return false;
		}
	}

	private static boolean stageOpen(PhantomEndgameKb.Dungeon d)
	{
		if (!PhantomStage.enabled())
		{
			return true;
		}
		final int cap = PhantomStage.levelCap();
		final int grade = cap >= 76 ? 5 : cap >= 61 ? 4 : cap >= 52 ? 3 : cap >= 40 ? 2 : 1;
		for (PhantomSevenSignsManor.CataSpot s : PhantomSevenSignsManor.catacombs())
		{
			if (s.key().equals(d.key()))
			{
				return s.minGrade() <= grade;
			}
		}
		return false;
	}

	public static List<PhantomSpots.Spot> candidates(Player leader)
	{
		final List<PhantomSpots.Spot> out = new ArrayList<>();
		if ((leader == null) || (leader.getParty() == null) || !PhantomConfig.ENDGAME_KB_SPOTS_ENABLED || !PhantomEndgameKb.Section.SEVEN_SIGNS.enabled())
		{
			return out;
		}
		final PhantomEndgameKb kb = PhantomEndgameKb.getInstance();
		kb.ensureLoaded();
		for (PhantomEndgameKb.Dungeon d : kb.dungeons())
		{
			if (d.inBand(leader.getLevel()) && eligible(leader, d))
			{
				out.add(d.spot());
			}
		}
		return out;
	}

	private static DungeonGatekeeper gate(int id, Location expected)
	{
		for (Spawn s : SpawnTable.getInstance().getSpawns(id))
		{
			final Npc n = s.getLastSpawn();
			if ((n instanceof DungeonGatekeeper g) && n.isSpawned() && !n.isDead() && (n.getInstanceId() == 0)
				&& (n.calculateDistance2D(expected) <= 100) && (Math.abs(n.getZ() - expected.getZ()) <= 200))
			{
				return g;
			}
		}
		return null;
	}

	private static void finishTeleport(Player p)
	{
		if (p.isTeleporting())
		{
			p.onTeleported();
		}
	}

	/** Enter through the native handler for every party member; roll back if any member fails. */
	public static boolean enter(Player leader, PhantomEndgameKb.Dungeon d)
	{
		if (!eligible(leader, d))
		{
			return false;
		}
		final List<Player> members = new ArrayList<>(leader.getParty().getMembers());
		if (leader.isIn7sDungeon())
		{
			for (Player m : members)
			{
				PhantomManager.getInstance().getBrain(m).setEndgameDungeon(d);
			}
			return true;
		}
		final DungeonGatekeeper g = gate(d.entryNpc(), d.entry());
		final DungeonGatekeeper exit = gate(d.exitNpc(), d.exit());
		if ((g == null) || (exit == null))
		{
			return false;
		}
		final List<Player> entered = new ArrayList<>();
		try
		{
			for (Player m : members)
			{
				entered.add(m);
				g.onBypassFeedback(m, d.necropolis() ? "necro 0" : "cata 0");
				finishTeleport(m);
				if (!m.isIn7sDungeon() || !d.contains(m.getX(), m.getY(), m.getZ()))
				{
					throw new IllegalStateException("native gate did not admit party member");
				}
				final PhantomBrain b = PhantomManager.getInstance().getBrain(m);
				b.setEndgameDungeon(d);
				b.walker().clear();
			}
			return true;
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantom endgame KB: entry to " + d.key() + " failed: " + e);
			for (Player m : entered)
			{
				if (d.contains(m.getX(), m.getY(), m.getZ()))
				{
					exitMember(m, d);
				}
				else
				{
					m.setIn7sDungeon(false);
					final PhantomBrain b = PhantomManager.getInstance().getBrain(m);
					if (b != null)
					{
						b.setEndgameDungeon(null);
					}
				}
			}
			return false;
		}
	}

	public static void exitMember(Player p, PhantomEndgameKb.Dungeon d)
	{
		if ((p == null) || (d == null))
		{
			return;
		}
		final PhantomBrain b = PhantomManager.getInstance().getBrain(p);
		if (d.contains(p.getX(), p.getY(), p.getZ()))
		{
			final DungeonGatekeeper g = gate(d.exitNpc(), d.exit());
			if (g != null)
			{
				p.getAI().setIntentionIdle();
				g.onBypassFeedback(p, "exit 0");
				finishTeleport(p);
			}
			// If the exit NPC is absent or the player was moved by a period change, use the same stock exit destination.
			if (d.contains(p.getX(), p.getY(), p.getZ()))
			{
				p.teleToLocation(d.surface(), false);
				finishTeleport(p);
			}
		}
		p.setIn7sDungeon(false);
		if (b != null)
		{
			b.walker().clear();
			b.setEndgameDungeon(null);
		}
	}

	public static void exitParty(Player leader, PhantomEndgameKb.Dungeon d)
	{
		if ((leader == null) || (d == null))
		{
			return;
		}
		final Party party = leader.getParty();
		if (party != null)
		{
			for (Player m : new ArrayList<>(party.getMembers()))
			{
				final PhantomBrain b = PhantomManager.getInstance().getBrain(m);
				if ((m != leader) && (b != null) && (b.getEndgameDungeon() != null) && b.getEndgameDungeon().key().equals(d.key()) && !m.isDead())
				{
					exitMember(m, d);
				}
			}
		}
		if (!leader.isDead())
		{
			exitMember(leader, d);
		}
	}

	private static SignsPriest nearbyPriest(Player p, Class<? extends SignsPriest> type)
	{
		for (SignsPriest n : org.l2jmobius.gameserver.entity.World.getVisibleObjects(p, SignsPriest.class))
		{
			if (type.isInstance(n) && n.isSpawned() && !n.isDead() && (n.getInstanceId() == p.getInstanceId())
				&& (p.calculateDistance2D(n) <= 250) && (Math.abs(p.getZ() - n.getZ()) <= 200))
			{
				return n;
			}
		}
		return null;
	}

	/**
	 * Use a nearby priest of the phantom's own cabal. Only native NPC handlers consume stones or grant Ancient Adena.
	 * Ancient Adena itself is kept for Mammon; it is not automatically converted.
	 */
	public static void exchangeWithNearbyPriest(Player p)
	{
		if ((p == null) || !PhantomManager.isPhantom(p) || p.isDead() || p.isInCombat() || p.isTeleporting()
			|| !PhantomConfig.ENDGAME_KB_CURRENCY_ENABLED || !PhantomEndgameKb.Section.SEVEN_SIGNS.enabled())
		{
			return;
		}
		try
		{
			final PhantomEndgameKb kb = PhantomEndgameKb.getInstance();
			kb.ensureLoaded();
			final SevenSigns ss = SevenSigns.getInstance();
			final int cabal = ss.getPlayerCabal(p.getObjectId());
			if ((cabal != SevenSigns.CABAL_DAWN) && (cabal != SevenSigns.CABAL_DUSK))
			{
				return;
			}
			final SignsPriest priest = nearbyPriest(p, cabal == SevenSigns.CABAL_DAWN ? DawnPriest.class : DuskPriest.class);
			if (priest == null)
			{
				return;
			}
			final int[] stones = { SevenSigns.SEAL_STONE_BLUE_ID, SevenSigns.SEAL_STONE_GREEN_ID, SevenSigns.SEAL_STONE_RED_ID };
			final Npc previous = p.getLastFolkNPC();
			try
			{
				p.setLastFolkNPC(priest);
				if (ss.isCompetitionPeriod())
				{
					for (int i = 0; i < stones.length; i++)
					{
						final Item item = p.getInventory().getItemByItemId(stones[i]);
						if ((item != null) && (item.getCount() > 0) && kb.isSevenSignsCurrency(stones[i]))
						{
							priest.onBypassFeedback(p, "SevenSigns 21 " + stones[i] + " " + (int) Math.min(Integer.MAX_VALUE, item.getCount()));
						}
					}
				}
				else if (ss.isSealValidationPeriod() && (ss.getCabalHighestScore() == cabal) && kb.isSevenSignsCurrency(5575)
					&& (ss.getAncientAdenaReward(p.getObjectId(), false) >= 3) && p.getInventory().validateCapacity(1))
				{
					priest.onBypassFeedback(p, "SevenSigns 9");
				}
			}
			finally
			{
				p.setLastFolkNPC(previous);
			}
		}
		catch (Exception e)
		{
			LOGGER.fine("Phantom endgame KB: currency exchange failed: " + e);
		}
	}
}
