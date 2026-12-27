/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.Set;
import java.util.stream.Collectors;

import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/** Bounded party handoff. Only phantoms take the stock gate or walk under AI control. */
public final class PhantomCatacombTask extends PhantomTask
{
	private static final long APPROACH_TIMEOUT_MS = 180_000L;
	private static final long READY_TIMEOUT_MS = 40_000L;
	private static final long RETURN_TIMEOUT_MS = 120_000L;
	private static final double MAX_START_DISTANCE = 1200.0;
	private static final int MAX_FLOOR_DELTA = 350;
	static final int FIRST_PULL_RANGE = 550;
	private final Party _party;
	private final Player _healer;
	private final Location _room;
	private final PhantomCatacombRoute _route;
	private final long _approachDeadline;
	private long _roomReachedAt;
	private boolean _begun;
	private boolean _passedEntry;
	private volatile long _returnDeadline;
	private Set<Integer> _initialParticipants = Set.of();

	PhantomCatacombTask(Party party, Player healer, Location room, long now)
	{
		_party = party;
		_healer = healer;
		_room = room;
		_route = PhantomCatacombRoute.forRoom(room);
		_approachDeadline = now + APPROACH_TIMEOUT_MS;
	}

	public static boolean isLocalRoom(Player player, Location room)
	{
		final PhantomCatacombRoute route = PhantomCatacombRoute.forRoom(room);
		if (route != null)
		{
			return route.canGather(player);
		}
		if ((player == null) || !player.isIn7sDungeon() || (room == null) || (player.getInstanceId() != 0) || (player.calculateDistance2D(room) > Math.min(PhantomConfig.WALK_MAX_DISTANCE, MAX_START_DISTANCE))
			|| (Math.abs(player.getZ() - room.getZ()) > MAX_FLOOR_DELTA) || (ServerStage.isLocationClosed(room.getX(), room.getY(), room.getZ()) != null))
		{
			return false;
		}
		final GeoEngine geo = GeoEngine.getInstance();
		return geo.hasGeo(player.getX(), player.getY()) && geo.hasGeo(room.getX(), room.getY());
	}

	public static boolean isDriving(Player leader)
	{
		return forLeader(leader) != null;
	}

	static PhantomCatacombTask forLeader(Player leader)
	{
		final PhantomBrain brain = (leader == null) ? null : PhantomManager.getInstance().getBrain(leader);
		return ((brain != null) && (brain.getTask() instanceof PhantomCatacombTask catacomb)) ? catacomb : null;
	}

	PhantomCatacombRoute route()
	{
		return _route;
	}

	boolean returning()
	{
		return _returnDeadline != 0L;
	}

	Location gatherPoint()
	{
		return (_route != null) && (_roomReachedAt > 0) && !_begun && !returning() ? _room : null;
	}

	public static boolean readyForFirstPull(int readyMembers, boolean healerInSight, double healerMpRatio)
	{
		return (readyMembers >= 3) && healerInSight && (healerMpRatio >= 0.35);
	}

	public static boolean hasStagePolearm(Player player)
	{
		final var weapon = player == null ? null : player.getActiveWeaponItem();
		return (weapon != null) && (weapon.getItemType() == WeaponType.POLE) && !ServerStage.isItemLocked(weapon.getId());
	}

	@Override
	public String name()
	{
		return "catacomb-train";
	}

	@Override
	public boolean think(PhantomBrain brain, long now)
	{
		final Player leader = brain.getPlayer();
		if (!PhantomManager.isPhantom(leader) || leader.isDead() || (leader.getParty() != _party) || !_party.isLeader(leader))
		{
			return false;
		}
		if (leader.isTeleporting())
		{
			return !returning() || (now < _returnDeadline);
		}
		if (returning())
		{
			if (now >= _returnDeadline)
			{
				return false;
			}
			final Monster attacker = brain.attackerMob();
			if (attacker != null)
			{
				brain.survive();
				brain.fight(attacker);
				return true;
			}
			final PhantomCatacombRoute.Passage exit = _route.approachExit(leader, brain.walker());
			return (exit == PhantomCatacombRoute.Passage.MOVING) || ((exit == PhantomCatacombRoute.Passage.ARRIVED)
				&& _party.getMembers().stream().anyMatch(member -> PhantomManager.isPhantom(member) && member.isOnline() && !member.isDead() && member.isIn7sDungeon()));
		}
		if (!hasStagePolearm(leader) || (_healer.getParty() != _party) || !_party.containsPlayer(_healer) || !_healer.isOnline() || _healer.isDead()
			|| (ServerStage.isLocationClosed(_room.getX(), _room.getY(), _room.getZ()) != null))
		{
			return startReturn(brain, now);
		}
		if ((_route != null) && !_passedEntry)
		{
			if (now >= _approachDeadline)
			{
				return false;
			}
			final PhantomCatacombRoute.Passage entry = _route.approachEntry(leader, brain.walker());
			if (entry == PhantomCatacombRoute.Passage.DENIED)
			{
				return false;
			}
			_passedEntry = entry == PhantomCatacombRoute.Passage.ARRIVED;
			return true;
		}
		final PhantomTrainFarmer trains = PhantomTrainFarmer.getInstance();
		if (!trains.shouldHoldHealForLimitPrep(leader))
		{
			brain.survive();
		}
		if (_roomReachedAt == 0L)
		{
			if (now >= _approachDeadline)
			{
				return startReturn(brain, now);
			}
			final boolean waitingForEntry = _party.getMembers().stream().anyMatch(p -> (p != leader) && p.isOnline() && !p.isDead() && !p.isIn7sDungeon());
			if (waitingForEntry)
			{
				if (brain.walker().isActive())
				{
					brain.walker().clear();
					leader.stopMove(null);
				}
				return true;
			}
			final boolean partyFarBehind = _party.getMembers().stream().anyMatch(p -> (p != leader) && p.isOnline() && !p.isDead()
				&& ((leader.calculateDistance2D(p) > 700) || (Math.abs(leader.getZ() - p.getZ()) > 180)));
			if (partyFarBehind)
			{
				final Monster attacker = findPartyAttacker(brain, leader);
				if (attacker != null)
				{
					brain.walker().clear();
					brain.fight(attacker);
					return true;
				}
				if (brain.walker().isActive())
				{
					brain.walker().clear();
					leader.stopMove(null);
				}
				return true;
			}
			if ((leader.calculateDistance2D(_room) > 160) || (Math.abs(leader.getZ() - _room.getZ()) > 180))
			{
				final PhantomWalker walker = brain.walker();
				if (!walker.isActive())
				{
					walker.walkTo(_room);
				}
				return (walker.update() != PhantomWalker.Status.FAILED) || startReturn(brain, now);
			}
			brain.walker().clear();
			_roomReachedAt = now;
		}
		if (!_begun)
		{
			if (now - _roomReachedAt >= READY_TIMEOUT_MS)
			{
				return startReturn(brain, now);
			}
			final int near = (int) _party.getMembers().stream().filter(p -> p.isOnline() && !p.isDead() && p.isIn7sDungeon() && (p.getParty() == _party)
				&& (p.getInstanceId() == leader.getInstanceId()) && (leader.calculateDistance2D(p) <= FIRST_PULL_RANGE) && (Math.abs(leader.getZ() - p.getZ()) <= 180)).count();
			final boolean healerVisible = _healer.isIn7sDungeon() && (leader.calculateDistance2D(_healer) <= FIRST_PULL_RANGE) && GeoEngine.getInstance().canSeeTarget(leader, _healer);
			final boolean occupied = World.getVisibleObjectsInRange(leader, Player.class, FIRST_PULL_RANGE).stream()
				.anyMatch(p -> p.isOnline() && !p.isDead() && p.isIn7sDungeon() && (p.getParty() != _party) && (Math.abs(leader.getZ() - p.getZ()) <= 180));
			final int minimum = _route == null ? 3 : _route.minimumPartySize();
			if (occupied || (near < minimum) || !readyForFirstPull(near, healerVisible, _healer.getCurrentMp() / Math.max(1.0, _healer.getMaxMp())))
			{
				final Monster attacker = brain.attackerMob();
				if (attacker != null)
				{
					brain.fight(attacker);
				}
				return true;
			}
			final boolean handling = trains.tickTrain(leader, _room, now);
			_begun = handling && (trains.getSession(leader.getObjectId()) != null);
			if (_begun && PhantomConfig.RELATIONSHIP_ENABLED)
			{
				_initialParticipants = _party.getMembers().stream().filter(p -> (p != leader) && witnessedTogether(leader, p))
					.map(Player::getObjectId).collect(Collectors.toUnmodifiableSet());
			}
			return true;
		}
		final PhantomTrainFarmer.TrainSession train = trains.getSession(leader.getObjectId());
		if (train == null)
		{
			return startReturn(brain, now);
		}
		final boolean handling = trains.tickTrain(leader, _room, now);
		if (PhantomConfig.RELATIONSHIP_ENABLED && !handling && (train.getState() == PhantomTrainFarmer.TrainState.LOOT_REST)
			&& (train.result() != null) && train.result().fullClear())
		{
			final PhantomSocialMemory memory = PhantomSocialMemory.getInstance();
			for (Player participant : _party.getMembers())
			{
				if (_initialParticipants.contains(participant.getObjectId()) && witnessedTogether(leader, participant))
				{
					memory.recordSharedClear(new PhantomSocialMemory.Pair(leader.getObjectId(), participant.getObjectId()), train.getStartedMs(), now);
					if (PhantomManager.isPhantom(participant))
					{
						memory.recordSharedClear(new PhantomSocialMemory.Pair(participant.getObjectId(), leader.getObjectId()), train.getStartedMs(), now);
					}
				}
			}
		}
		return handling || startReturn(brain, now);
	}

	private boolean startReturn(PhantomBrain brain, long now)
	{
		if ((_route == null) || !_passedEntry || !brain.getPlayer().isIn7sDungeon())
		{
			return false;
		}
		PhantomTrainFarmer.getInstance().cancelActiveTrain(brain.getPlayer().getObjectId(), now);
		brain.walker().clear();
		_returnDeadline = now + RETURN_TIMEOUT_MS;
		return true;
	}

	private Monster findPartyAttacker(PhantomBrain brain, Player leader)
	{
		final Monster own = brain.attackerMob();
		if (own != null)
		{
			return own;
		}
		for (Player member : _party.getMembers())
		{
			if ((member == null) || (member == leader) || !member.isOnline() || member.isDead() || !member.isIn7sDungeon())
			{
				continue;
			}
			final PhantomBrain memberBrain = PhantomManager.getInstance().getBrain(member);
			final Monster mob = (memberBrain == null) ? null : memberBrain.attackerMob();
			if ((mob != null) && !mob.isDead() && (leader.calculateDistance2D(mob) <= 1200) && (Math.abs(leader.getZ() - mob.getZ()) <= 180))
			{
				return mob;
			}
		}
		return null;
	}

	private boolean witnessedTogether(Player leader, Player candidate)
	{
		return candidate.isOnline() && !candidate.isDead() && (candidate.getParty() == _party)
			&& (candidate.getInstanceId() == leader.getInstanceId()) && (leader.calculateDistance2D(candidate) <= 850)
			&& (Math.abs(leader.getZ() - candidate.getZ()) <= 180);
	}

	@Override
	public void end(PhantomBrain brain)
	{
		final Player leader = brain.getPlayer();
		PhantomTrainFarmer.getInstance().cancelActiveTrain(leader.getObjectId(), System.currentTimeMillis());
		brain.walker().clear();
		if ((leader.getParty() == _party) && _party.isLeader(leader))
		{
			PhantomParty.leave(leader, true);
		}
	}
}
