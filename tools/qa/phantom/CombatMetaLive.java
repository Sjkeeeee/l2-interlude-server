import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.AssembledParty;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomCombatMeta.PartyCandidate;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Live GameServer acceptance harness for Stage 2 Part 3 (Interlude Combat Meta).
 * <p>
 * Spawns a mixed pool of phantoms, assembles a classic warrior party and a Destroyer AoE train
 * via {@link PhantomPartyRecruiter#assembleMetaParty}, dispatches each to its optimal hunting spot
 * for 20 minutes under {@code NeverFightUnbuffed} on fair x1 rules, and verifies zero party wipes.
 * <p>
 * Compile-only during offline QA; run against an isolated test DB when no other GameServer is active.
 */
public final class CombatMetaLive
{
	private static void require(String label, boolean cond)
	{
		if (!cond)
		{
			throw new IllegalStateException("LIVE_CHECK_FAILED: " + label);
		}
		System.out.println("  [LIVE PASS] " + label);
	}
	
	private static List<PartyCandidate> toCandidates(List<Player> players)
	{
		final List<PartyCandidate> list = new ArrayList<>(players.size());
		for (Player p : players)
		{
			list.add(new PartyCandidate(p.getObjectId(), p.getName(), p.getPlayerClass(), p.getLevel(), true));
		}
		return list;
	}
	
	private static List<Player> resolvePlayers(AssembledParty party, Map<Integer, Player> byId)
	{
		final List<Player> out = new ArrayList<>();
		for (PartyCandidate c : party.members())
		{
			final Player p = byId.get(c.objectId());
			if (p != null)
			{
				out.add(p);
			}
		}
		return out;
	}
	
	private static boolean isPartyWiped(List<Player> members)
	{
		if (members.isEmpty())
		{
			return true;
		}
		for (Player p : members)
		{
			if (!p.isDead())
			{
				return false;
			}
		}
		return true;
	}
	
	public static void main(String[] args)
	{
		final int runMinutes = (args.length > 0) ? Math.max(1, Integer.parseInt(args[0])) : 20;
		final int partyLevel = (args.length > 1) ? Math.max(40, Integer.parseInt(args[1])) : 65;
		final int poolSize = (args.length > 2) ? Math.max(24, Integer.parseInt(args[2])) : 48;
		
		try
		{
			new GameServer();
			for (int i = 0; (i < 150) && !PhantomManager.getInstance().isInitialized(); i++)
			{
				Thread.sleep(200);
			}
			require("PhantomManager initialized", PhantomManager.getInstance().isInitialized());
			require("PhantomCombatMeta loaded", !PhantomCombatMeta.getInstance().getAllPartyTemplates().isEmpty());
			require("NeverFightUnbuffed enabled", PhantomConfig.NEVER_FIGHT_UNBUFFED);
			
			// Spawn mixed phantom pool in Giran at target partyLevel.
			PhantomManager.getInstance().spawn(poolSize, "giran", partyLevel);
			for (int i = 0; (i < 150) && (PhantomManager.getInstance().getActive().size() < poolSize); i++)
			{
				Thread.sleep(200);
			}
			
			final List<Player> activePlayers = new ArrayList<>();
			final Map<Integer, Player> byId = new HashMap<>();
			for (PhantomBrain b : PhantomManager.getInstance().getActive())
			{
				if ((b != null) && (b.getPlayer() != null))
				{
					activePlayers.add(b.getPlayer());
					byId.put(b.getPlayer().getObjectId(), b.getPlayer());
				}
			}
			require("Spawned mixed phantom pool (" + activePlayers.size() + ")", activePlayers.size() >= 16);
			
			// 1. Assemble classic warrior party from pool
			final AssembledParty warriorAssembled = PhantomPartyRecruiter.assembleMetaParty("WARRIOR_PARTY", toCandidates(activePlayers), partyLevel);
			require("Warrior party template assembled", warriorAssembled.complete());
			final List<Player> warriorMembers = resolvePlayers(warriorAssembled, byId);
			final PhantomInterludeAtlas.AtlasSpot warriorSpot = PhantomPartyRecruiter.pickSpotForMetaParty(warriorMembers.get(0).getObjectId(), "WARRIOR_PARTY", partyLevel, "A", System.currentTimeMillis());
			require("Warrior party spot selected", warriorSpot != null);
			
			// 2. Assemble Destroyer AoE train from remaining pool
			final List<Player> remaining = new ArrayList<>();
			for (Player p : activePlayers)
			{
				if (!warriorMembers.contains(p))
				{
					remaining.add(p);
				}
			}
			final AssembledParty trainAssembled = PhantomPartyRecruiter.assembleMetaParty("DESTROYER_TRAIN", toCandidates(remaining), partyLevel);
			require("Destroyer train template assembled", trainAssembled.complete());
			final List<Player> trainMembers = resolvePlayers(trainAssembled, byId);
			final PhantomInterludeAtlas.AtlasSpot trainSpot = PhantomPartyRecruiter.pickSpotForMetaParty(trainMembers.get(0).getObjectId(), "DESTROYER_TRAIN", partyLevel, "A", System.currentTimeMillis());
			require("Destroyer train spot selected", trainSpot != null);
			
			// Dispatch both parties to their optimal spots and monitor for runMinutes with zero wipes.
			for (Player p : warriorMembers)
			{
				p.teleToLocation(warriorSpot.anchor());
			}
			for (Player p : trainMembers)
			{
				p.teleToLocation(trainSpot.anchor());
			}
			
			final long deadline = System.currentTimeMillis() + (runMinutes * 60_000L);
			int warriorWipes = 0;
			int trainWipes = 0;
			while (System.currentTimeMillis() < deadline)
			{
				Thread.sleep(5_000L);
				if (isPartyWiped(warriorMembers))
				{
					warriorWipes++;
				}
				if (isPartyWiped(trainMembers))
				{
					trainWipes++;
				}
				final List<PartyCandidate> destros = trainAssembled.byRole().get("DESTROYER");
				if ((destros != null) && !destros.isEmpty())
				{
					final Player destro = byId.get(destros.get(0).objectId());
					if (destro != null)
					{
						PhantomTrainFarmer.equipOwnedPolearmForAoe(destro);
					}
				}
			}
			
			require("Warrior party 0 wipes over " + runMinutes + "m", warriorWipes == 0);
			require("Destroyer train 0 wipes over " + runMinutes + "m", trainWipes == 0);
			System.out.println("COMBAT_META_LIVE_PASSED");
			System.exit(0);
		}
		catch (Throwable t)
		{
			t.printStackTrace();
			System.exit(1);
		}
	}
}
