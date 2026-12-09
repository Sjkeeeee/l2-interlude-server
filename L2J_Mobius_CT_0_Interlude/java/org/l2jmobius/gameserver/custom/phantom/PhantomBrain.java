/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.chat.ChatEvent;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatRouter;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;

/**
 * Decisions of one phantom, called by the shared {@link PhantomTaskManager} tick (no thread or task per phantom).<br>
 * Phase 1 loop: TOWN (walk around, sell loot, gear, class, supplies) -> TRAVEL (gatekeeper-style arrival near a KB hunting zone, then walk to it) ->
 * FARM (fight, loot, potions, shots, self buffs) <-> REST (sit) -> RETURN (escape scroll) -> TOWN. Death: revive in the home town after a delay.
 */
public class PhantomBrain
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBrain.class.getName());
	
	public enum State
	{
		TOWN,
		TRAVEL,
		FARM,
		REST,
		RETURN,
		DEAD,
		/** Sitting in a private store in town. */
		SHOP,
		/** In a party: following and assisting the leader. */
		FOLLOW
	}
	
	private final Player _player;
	private final String _homeTown;
	private final boolean _farmer;
	private final boolean _merchant;
	private volatile boolean _running = true;
	
	private State _state = State.TOWN;
	private long _stateUntil;
	private long _farmUntil;
	private long _deadSince;
	long _nextThink;
	
	private PhantomSpots.Spot _spot;
	private Monster _target;
	private long _targetSince;
	private double _targetHp;
	private final Map<Integer, Long> _ignore = new HashMap<>();
	private int _lastLevel;
	private boolean _wantTown;
	private int _lastX;
	private int _lastY;
	private int _stuck;
	
	// Store.
	private long _shopAdena;
	private int _shopStacks;
	
	// Party.
	private volatile Player _leader;
	private long _partyUntil;
	private volatile boolean _groupLeader;
	
	// Stats for //phantom_info.
	private int _kills;
	private int _deaths;
	private int _pickups;
	private int _potions;
	private int _trips;
	
	public PhantomBrain(Player player, String homeTown, boolean farmer)
	{
		_player = player;
		_homeTown = homeTown;
		_farmer = farmer;
		_merchant = PhantomConfig.SHOP_ENABLED && (Rnd.get(100) < PhantomConfig.SHOP_PERCENT);
		_lastLevel = player.getLevel();
		_stateUntil = System.currentTimeMillis() + (Rnd.get(10, 60) * 1000L);
		_nextThink = System.currentTimeMillis() + Rnd.get(200, PhantomConfig.THINK_MAX_MS);
	}
	
	public Player getPlayer()
	{
		return _player;
	}
	
	public State getState()
	{
		return _state;
	}
	
	public String getHomeTown()
	{
		return _homeTown;
	}
	
	public PhantomSpots.Spot getSpot()
	{
		return _spot;
	}
	
	public int getKills()
	{
		return _kills;
	}
	
	public int getDeaths()
	{
		return _deaths;
	}
	
	public int getPickups()
	{
		return _pickups;
	}
	
	public int getPotions()
	{
		return _potions;
	}
	
	public int getTrips()
	{
		return _trips;
	}
	
	public boolean isMerchant()
	{
		return _merchant;
	}
	
	public boolean isFollowing()
	{
		return _leader != null;
	}
	
	public Player getLeader()
	{
		return _leader;
	}
	
	public void setGroupLeader(boolean value)
	{
		_groupLeader = value;
	}
	
	/**
	 * Join a party member role: follow and assist the leader until the time is over (live leader) or the leader goes back to town (phantom leader).
	 * @param leader the party leader
	 * @param until end time (ms)
	 */
	public void followLeader(Player leader, long until)
	{
		releaseTarget();
		PhantomManager.getInstance().leaveSpot(this);
		_leader = leader;
		_partyUntil = until;
		_state = State.FOLLOW;
		_nextThink = System.currentTimeMillis() + 500;
		if (_player.isSitting())
		{
			_player.standUp();
		}
	}
	
	/** Gatekeeper-style teleport next to another player. */
	public void teleportNear(Player target)
	{
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2036, 1, 0, 0));
		teleport(PhantomManager.randomPointNear(new Location(target.getX(), target.getY(), target.getZ()), 200));
	}
	
	public boolean isRunning()
	{
		return _running;
	}
	
	public void stop()
	{
		_running = false;
		releaseTarget();
		PhantomManager.getInstance().leaveSpot(this);
		PhantomStores.close(_player);
		if (_player.isInParty())
		{
			PhantomParty.leave(_player, false);
		}
		_leader = null;
	}
	
	/** @return a short Russian place name for chat: the hunting zone or the town. */
	public String placeRu()
	{
		if (((_state == State.FARM) || (_state == State.REST) || (_state == State.TRAVEL)) && (_spot != null) && (_spot.nameRu() != null))
		{
			return _spot.nameRu();
		}
		return PhantomManager.townRu(_homeTown);
	}
	
	/** Called by the shared tick. */
	void tick(long now)
	{
		if (!_running)
		{
			return;
		}
		try
		{
			think(now);
		}
		catch (Exception e)
		{
			LOGGER.warning("Phantoms: tick error for " + _player.getName() + ": " + e);
		}
		long delay = Rnd.get(PhantomConfig.THINK_MIN_MS, PhantomConfig.THINK_MAX_MS);
		if ((_state == State.TOWN) || (_state == State.REST) || (_state == State.DEAD) || (_state == State.SHOP))
		{
			delay *= 2;
		}
		_nextThink = now + delay;
	}
	
	private void think(long now)
	{
		if (_player.isTeleporting())
		{
			_player.onTeleported();
			return;
		}
		
		if (_player.isDead())
		{
			thinkDead(now);
			return;
		}
		
		final int level = _player.getLevel();
		if (level != _lastLevel)
		{
			if (level > _lastLevel)
			{
				PhantomGear.learnSkills(_player);
				ambient("levelup", "amb_levelup", PhantomConfig.CHAT_EVENT_PERCENT);
				final int[] oldBand = PhantomConfig.gearFor(PhantomGear.kind(_player), _lastLevel);
				final int[] newBand = PhantomConfig.gearFor(PhantomGear.kind(_player), level);
				if ((oldBand != newBand) || (level == PhantomConfig.CLASS_CHANGE_SECOND_LEVEL) || (level == PhantomConfig.CLASS_CHANGE_THIRD_LEVEL))
				{
					_wantTown = true;
				}
			}
			_lastLevel = level;
		}
		
		switch (_state)
		{
			case TOWN -> thinkTown(now);
			case TRAVEL -> thinkTravel(now);
			case FARM -> thinkFarm(now);
			case REST -> thinkRest(now);
			case RETURN -> thinkReturn(now);
			case SHOP -> thinkShop(now);
			case FOLLOW -> thinkFollow(now);
			default -> enterTown(now, 30);
		}
	}
	
	// ------------------------------------------------------------------ town
	
	private void enterTown(long now, int seconds)
	{
		releaseTarget();
		PhantomManager.getInstance().leaveSpot(this);
		if (_groupLeader)
		{
			_groupLeader = false;
			PhantomParty.leave(_player, true);
		}
		_spot = null;
		_state = State.TOWN;
		_stateUntil = now + (seconds * 1000L);
		prepareInTown();
	}
	
	/** What a player does in town between hunts: sell, new class and skills, gear for the level, supplies. */
	private void prepareInTown()
	{
		PhantomGear.sellLoot(_player, _merchant);
		PhantomGear.changeClassIfDue(_player);
		PhantomGear.learnSkills(_player);
		PhantomGear.equipForLevel(_player, true);
		PhantomGear.restock(_player);
		_player.setCurrentHpMp(_player.getMaxHp(), _player.getMaxMp());
		_player.setCurrentCp(_player.getMaxCp());
		_wantTown = false;
	}
	
	private void thinkTown(long now)
	{
		if (_player.isInCombat() && !_player.isInsideZone(ZoneId.PEACE))
		{
			// Somebody attacks us outside the town: fight like at the spot.
			thinkFarm(now);
			return;
		}
		if (now > _stateUntil)
		{
			if (_merchant && (Rnd.get(100) < (_farmer ? 40 : 85)) && PhantomStores.open(this))
			{
				_state = State.SHOP;
				_stateUntil = now + (Rnd.get(PhantomConfig.SHOP_MIN_MINUTES, PhantomConfig.SHOP_MAX_MINUTES) * 60_000L);
				_shopAdena = _player.getAdena();
				_shopStacks = stacks();
				return;
			}
			if (_farmer || (Rnd.get(100) < 25))
			{
				if (goFarm(now))
				{
					return;
				}
			}
			_stateUntil = now + (Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC) * 1000L);
			return;
		}
		
		// Idle: stroll around, sometimes sit.
		if (_player.isSitting())
		{
			if (Rnd.get(100) < 15)
			{
				_player.standUp();
			}
			return;
		}
		final int r = Rnd.get(100);
		if ((r < 35) && !_player.isMoving())
		{
			final Location center = PhantomConfig.TOWNS.get(_homeTown);
			if (center != null)
			{
				moveTo(PhantomManager.randomPointNear(center, PhantomConfig.TOWN_RADIUS));
			}
		}
		else if ((r < 38) && !_player.isMoving())
		{
			_player.sitDown();
		}
	}
	
	private boolean goFarm(long now)
	{
		final String archetype = PhantomGear.archetype(_player);
		PhantomSpots.Spot spot = null;
		for (int i = 0; (i < 4) && (spot == null); i++)
		{
			final PhantomSpots.Spot s = PhantomSpots.pick(_player.getLevel(), archetype);
			if ((s != null) && PhantomManager.getInstance().joinSpot(this, s))
			{
				spot = s;
			}
		}
		if (spot == null)
		{
			return false;
		}
		_spot = spot;
		_trips++;
		
		// Arrive like after a gatekeeper teleport some distance away, then walk to the monsters.
		Location arrival = null;
		final Location anchor = spot.anchor();
		if (PhantomConfig.WALK_TO_SPOT)
		{
			for (int i = 0; (i < 6) && (arrival == null); i++)
			{
				final double angle = Rnd.nextDouble() * Math.PI * 2;
				final int dist = Rnd.get(PhantomConfig.ARRIVAL_MIN_DISTANCE, PhantomConfig.ARRIVAL_MAX_DISTANCE);
				final int x = anchor.getX() + (int) (Math.cos(angle) * dist);
				final int y = anchor.getY() + (int) (Math.sin(angle) * dist);
				final int z = GeoEngine.getInstance().getHeight(x, y, anchor.getZ());
				if ((Math.abs(z - anchor.getZ()) < 300) && GeoEngine.getInstance().canMoveToTarget(x, y, z, anchor.getX(), anchor.getY(), anchor.getZ(), 0))
				{
					arrival = new Location(x, y, z);
				}
			}
		}
		if (arrival == null)
		{
			arrival = PhantomManager.randomPointNear(anchor, 150);
		}
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2036, 1, 0, 0));
		teleport(arrival);
		_state = State.TRAVEL;
		_stateUntil = now + 120_000;
		_farmUntil = now + (Rnd.get(PhantomConfig.FARM_MIN_MINUTES, PhantomConfig.FARM_MAX_MINUTES) * 60_000L);
		_stuck = 0;
		if (Rnd.get(100) < PhantomConfig.GROUP_PERCENT)
		{
			PhantomParty.formGroup(this);
		}
		return true;
	}
	
	// ------------------------------------------------------------------ store
	
	private int stacks()
	{
		final int sell = _player.getSellList() == null ? 0 : _player.getSellList().getItemCount();
		final int buy = _player.getBuyList() == null ? 0 : _player.getBuyList().getItemCount();
		return sell + buy;
	}
	
	/** Count what live players bought from / sold to the store (adena change). */
	private void trackShop()
	{
		final long adena = _player.getAdena();
		final long diff = adena - _shopAdena;
		if (diff > 0)
		{
			PhantomEconomy.ADENA_EARNED_STORES.addAndGet(diff);
		}
		else if (diff < 0)
		{
			PhantomEconomy.ADENA_SPENT_STORES.addAndGet(-diff);
		}
		_shopAdena = adena;
		final int st = stacks();
		if ((diff != 0) || (st != _shopStacks))
		{
			ambient("store_done", "store_done", 50);
		}
		_shopStacks = st;
	}
	
	private void thinkShop(long now)
	{
		trackShop();
		if (!_player.isInStoreMode() || (now > _stateUntil))
		{
			PhantomStores.close(_player);
			enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
		}
	}
	
	// ------------------------------------------------------------------ party
	
	/** Leave the party role: back to town (by scroll when outside). */
	private void stopFollow(long now, boolean leaveParty, boolean polite)
	{
		_leader = null;
		releaseTarget();
		if (leaveParty)
		{
			PhantomParty.leave(_player, polite);
		}
		if (_player.isInsideZone(ZoneId.PEACE))
		{
			enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
		}
		else
		{
			_state = State.FARM;
			startReturn(now);
		}
	}
	
	private void thinkFollow(long now)
	{
		final Player leader = _leader;
		final org.l2jmobius.gameserver.entity.groups.Party party = _player.getParty();
		if ((leader == null) || !leader.isOnline() || (party == null) || !party.containsPlayer(leader))
		{
			stopFollow(now, party != null, false);
			return;
		}
		final boolean liveLeader = !PhantomManager.isPhantom(leader);
		final Monster attacker = findMobAttacker();
		if (liveLeader && (now > _partyUntil) && (attacker == null) && !_player.isInCombat())
		{
			stopFollow(now, true, true);
			return;
		}
		
		// Survival.
		final double hp = _player.getCurrentHp() / _player.getMaxHp();
		if (((hp * 100) < PhantomConfig.POTION_HP_PERCENT) && PhantomGear.usePotion(_player))
		{
			_potions++;
		}
		if (!_player.isCastingNow())
		{
			final Skill heal = PhantomGear.healSkill(_player);
			if (heal != null)
			{
				final Player hurt = (leader.getCurrentHp() / leader.getMaxHp()) < 0.6 ? leader : (hp < 0.55 ? _player : null);
				if ((hurt != null) && !hurt.isDead() && (_player.calculateDistance2D(hurt) < 900))
				{
					_player.setTarget(hurt);
					_player.useMagic(heal, false, false);
					return;
				}
			}
		}
		
		final double dist = _player.calculateDistance2D(leader);
		if (dist > 4000)
		{
			if (!_player.isInCombat())
			{
				teleportNear(leader);
			}
			return;
		}
		
		// Assist: our attacker first, then the leader's target.
		Monster target = attacker;
		if ((target == null) && (leader.getTarget() instanceof Monster mob) && !mob.isDead() && (leader.isInCombat() || mob.isInCombat()) && (_player.calculateDistance2D(mob) < 1500))
		{
			target = mob;
		}
		if ((_target != null) && (_target.isDead() || !_target.isSpawned()))
		{
			if (_target.isDead())
			{
				_kills++;
			}
			releaseTarget();
		}
		if (target != null)
		{
			if (target != _target)
			{
				releaseTarget();
				setTarget(target, now);
			}
			attack(target, _player.getPlayerClass().isMage());
			return;
		}
		if (dist > 400)
		{
			moveTo(PhantomManager.randomPointNear(new Location(leader.getX(), leader.getY(), leader.getZ()), 150));
			return;
		}
		final Skill buff = PhantomGear.missingSelfBuff(_player);
		if ((buff != null) && !_player.isCastingNow())
		{
			_player.setTarget(_player);
			_player.useMagic(buff, false, false);
		}
	}
	
	// ------------------------------------------------------------------ travel
	
	private void thinkTravel(long now)
	{
		if ((findMobAttacker() != null) || (_spot == null))
		{
			_state = State.FARM;
			return;
		}
		final Location anchor = _spot.anchor();
		final double d = _player.calculateDistance2D(anchor);
		if ((d < 350) || (now > _stateUntil))
		{
			_state = State.FARM;
			return;
		}
		if (!_player.isMoving())
		{
			if ((Math.abs(_player.getX() - _lastX) + Math.abs(_player.getY() - _lastY)) < 30)
			{
				if (++_stuck > 4)
				{
					// Walking failed (geodata): go straight there, like a second teleport.
					teleport(PhantomManager.randomPointNear(anchor, 150));
					_state = State.FARM;
					return;
				}
			}
			_lastX = _player.getX();
			_lastY = _player.getY();
			moveTo(anchor);
		}
	}
	
	// ------------------------------------------------------------------ farm
	
	private void thinkFarm(long now)
	{
		final Monster attacker = findMobAttacker();
		final boolean needTown = _wantTown || !_player.isInventoryUnder80(false);
		if (((now > _farmUntil) || needTown) && (attacker == null) && !_player.isInCombat())
		{
			startReturn(now);
			return;
		}
		
		final double hp = _player.getCurrentHp() / _player.getMaxHp();
		if ((hp * 100) < PhantomConfig.POTION_HP_PERCENT)
		{
			if (PhantomGear.usePotion(_player))
			{
				_potions++;
			}
		}
		if ((hp < 0.55) && !_player.isCastingNow())
		{
			final Skill heal = PhantomGear.healSkill(_player);
			if (heal != null)
			{
				_player.setTarget(_player);
				_player.useMagic(heal, false, false);
				return;
			}
		}
		
		final boolean mystic = _player.getPlayerClass().isMage();
		final boolean lowMp = mystic && (((_player.getCurrentMp() * 100) / _player.getMaxMp()) < PhantomConfig.REST_MP_PERCENT);
		if ((attacker == null) && ((_target == null) || _target.isDead()) && (lowMp || ((hp * 100) < PhantomConfig.REST_HP_PERCENT)))
		{
			releaseTarget();
			_player.getAI().setIntentionIdle();
			_player.sitDown();
			_state = State.REST;
			return;
		}
		
		if ((_target != null) && (_target.isDead() || !_target.isSpawned()))
		{
			if (_target.isDead())
			{
				_kills++;
			}
			releaseTarget();
		}
		
		if ((attacker != null) && (attacker != _target))
		{
			releaseTarget();
			setTarget(attacker, now);
		}
		
		if (_target == null)
		{
			if (pickupLoot())
			{
				return;
			}
			final Skill buff = PhantomGear.missingSelfBuff(_player);
			if ((buff != null) && !_player.isCastingNow())
			{
				_player.setTarget(_player);
				_player.useMagic(buff, false, false);
				return;
			}
			final Monster prey = findPrey();
			if (prey == null)
			{
				if (!_player.isMoving() && (_spot != null))
				{
					moveTo(PhantomManager.randomPointNear(_spot.anchor(), PhantomConfig.FARM_RADIUS / 2));
				}
				return;
			}
			setTarget(prey, now);
		}
		
		// A target we cannot reach or hurt for a long time: give up on it for a while.
		if (((now - _targetSince) > 45_000) && (_target.getCurrentHp() >= _targetHp))
		{
			_ignore.put(_target.getObjectId(), now + 180_000);
			releaseTarget();
			return;
		}
		if (_target.getCurrentHp() < _targetHp)
		{
			_targetHp = _target.getCurrentHp();
			_targetSince = now;
		}
		attack(_target, mystic);
	}
	
	private void setTarget(Monster mob, long now)
	{
		_target = mob;
		_targetSince = now;
		_targetHp = mob.getCurrentHp();
		PhantomManager.getInstance().claim(mob, _player);
	}
	
	private void attack(Monster mob, boolean mystic)
	{
		if (_player.isSitting())
		{
			_player.standUp();
			return;
		}
		if (_player.isCastingNow())
		{
			return;
		}
		if (_player.getTarget() != mob)
		{
			_player.setTarget(mob);
		}
		if (mystic || (Rnd.get(100) < 25))
		{
			final Skill skill = PhantomGear.attackSkill(_player);
			if (skill != null)
			{
				_player.useMagic(skill, false, false);
				return;
			}
		}
		if (!_player.isAttackingNow())
		{
			_player.getAI().setIntentionAttack(mob);
		}
	}
	
	private boolean pickupLoot()
	{
		if (!PhantomConfig.PICKUP_LOOT || !_player.isInventoryUnder80(false))
		{
			return false;
		}
		Item best = null;
		double bestDist = Double.MAX_VALUE;
		for (Item item : World.getVisibleObjectsInRange(_player, Item.class, PhantomConfig.PICKUP_RADIUS))
		{
			// Own loot only: no stealing from other players.
			if (!item.isSpawned() || (item.getDropProtection().getOwner() != _player))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(item);
			if (d < bestDist)
			{
				bestDist = d;
				best = item;
			}
		}
		if (best == null)
		{
			return false;
		}
		_pickups++;
		_player.getAI().setIntentionPickUp(best);
		return true;
	}
	
	private boolean isOnMe(Monster m)
	{
		return (m.getTarget() == _player) || (m.getMostHated() == _player);
	}
	
	private Monster findMobAttacker()
	{
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(_player, Monster.class, 900))
		{
			if (mob.isDead() || !isOnMe(mob))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(mob);
			if (d < bestDist)
			{
				bestDist = d;
				best = mob;
			}
		}
		return best;
	}
	
	private Monster findPrey()
	{
		final int level = _player.getLevel();
		final Location base = _spot != null ? _spot.anchor() : new Location(_player.getX(), _player.getY(), _player.getZ());
		final long now = System.currentTimeMillis();
		_ignore.values().removeIf(t -> t < now);
		Monster best = null;
		double bestDist = Double.MAX_VALUE;
		for (Monster mob : World.getVisibleObjectsInRange(_player, Monster.class, PhantomConfig.FARM_RADIUS))
		{
			if (mob.isDead() || mob.isRaid() || mob.isRaidMinion() || !mob.isTargetable() || !mob.isAutoAttackable(_player) || _ignore.containsKey(mob.getObjectId()))
			{
				continue;
			}
			final int ml = mob.getLevel();
			if ((ml > (level + PhantomConfig.FARM_LEVEL_ABOVE)) || (ml < (level - PhantomConfig.FARM_LEVEL_BELOW - 6)))
			{
				continue;
			}
			if ((mob.getTarget() != null) && (mob.getTarget() != _player))
			{
				continue; // fighting somebody else
			}
			if ((mob.getCurrentHp() < mob.getMaxHp()) && !isOnMe(mob))
			{
				continue; // somebody else hit it
			}
			if (PhantomManager.getInstance().isClaimedByOther(mob, _player))
			{
				continue;
			}
			if ((Math.hypot(mob.getX() - base.getX(), mob.getY() - base.getY()) > (PhantomConfig.FARM_RADIUS * 1.5)) || (Math.abs(mob.getZ() - _player.getZ()) > 500))
			{
				continue;
			}
			final double d = _player.calculateDistance2D(mob);
			if ((d < bestDist) && GeoEngine.getInstance().canSeeTarget(_player, mob))
			{
				bestDist = d;
				best = mob;
			}
		}
		return best;
	}
	
	private void releaseTarget()
	{
		if (_target != null)
		{
			PhantomManager.getInstance().release(_target, _player);
			_target = null;
		}
	}
	
	// ------------------------------------------------------------------ rest
	
	private void thinkRest(long now)
	{
		final Monster attacker = findMobAttacker();
		final boolean mystic = _player.getPlayerClass().isMage();
		final boolean mpOk = !mystic || (((_player.getCurrentMp() * 100) / _player.getMaxMp()) >= PhantomConfig.REST_UNTIL_PERCENT);
		final boolean hpOk = ((_player.getCurrentHp() * 100) / _player.getMaxHp()) >= PhantomConfig.REST_UNTIL_PERCENT;
		if ((attacker != null) || (mpOk && hpOk))
		{
			if (_player.isSitting())
			{
				_player.standUp();
			}
			_state = State.FARM;
			if (attacker != null)
			{
				setTarget(attacker, now);
			}
		}
		else if (!_player.isSitting())
		{
			_player.sitDown();
		}
	}
	
	// ------------------------------------------------------------------ return / death
	
	private void startReturn(long now)
	{
		releaseTarget();
		_player.getAI().setIntentionIdle();
		if (_player.isSitting())
		{
			_player.standUp();
		}
		final Item soe = _player.getInventory().getItemByItemId(PhantomGear.SOE);
		if (soe != null)
		{
			_player.getInventory().destroyItem(org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.NONE, soe, 1, _player, null);
		}
		// Scroll of Escape animation; the teleport itself is done server-side (no client to confirm it).
		_player.broadcastPacket(new MagicSkillUse(_player, _player, 2013, 1, 15000, 0));
		_state = State.RETURN;
		_stateUntil = now + 15_000;
	}
	
	private void thinkReturn(long now)
	{
		if (findMobAttacker() != null)
		{
			// Interrupted: fight, then try again.
			_state = State.FARM;
			return;
		}
		if (now < _stateUntil)
		{
			return;
		}
		final Location town = PhantomConfig.TOWNS.get(_homeTown);
		if (town != null)
		{
			teleport(PhantomManager.randomPointNear(town, PhantomConfig.TOWN_RADIUS / 2));
		}
		enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
	}
	
	private void thinkDead(long now)
	{
		if (_state != State.DEAD)
		{
			_state = State.DEAD;
			_deadSince = now;
			_deaths++;
			final Player leader = _leader;
			if ((leader != null) && PhantomManager.isPhantom(leader))
			{
				// A phantom group member that died goes home on its own.
				_leader = null;
				PhantomParty.leave(_player, false);
			}
			releaseTarget();
			PhantomManager.getInstance().leaveSpot(this);
			ambient("death", "amb_death", PhantomConfig.CHAT_EVENT_PERCENT);
			return;
		}
		if ((now - _deadSince) < (PhantomConfig.REVIVE_DELAY_SEC * 1000L))
		{
			return;
		}
		// "To village".
		_player.doRevive();
		final Location town = PhantomConfig.TOWNS.get(_homeTown);
		if (town != null)
		{
			teleport(PhantomManager.randomPointNear(town, PhantomConfig.TOWN_RADIUS / 2));
		}
		enterTown(now, Rnd.get(PhantomConfig.TOWN_MIN_SEC, PhantomConfig.TOWN_MAX_SEC));
		if (_leader != null)
		{
			_state = State.FOLLOW; // back to the live party leader
		}
	}
	
	// ------------------------------------------------------------------ helpers
	
	void ambient(String section, String ruSection, int percent)
	{
		if (!PhantomConfig.CHAT_ENABLED || (Rnd.get(100) >= percent))
		{
			return;
		}
		final String s = (Rnd.nextBoolean() && org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat.has(ruSection)) ? ruSection : section;
		PhantomChatRouter.getInstance().ambient(new ChatEvent(ChatEvent.Kind.AMBIENT, _player, null, s));
	}
	
	private void moveTo(Location loc)
	{
		if (!PhantomManager.getInstance().allowMove(_player, loc))
		{
			return;
		}
		_player.getAI().setIntentionMoveTo(loc);
	}
	
	private void teleport(Location loc)
	{
		_player.getAI().setIntentionIdle();
		_player.teleToLocation(loc, false);
		// No client will confirm the teleport: finish it server-side.
		if (_player.isTeleporting())
		{
			_player.onTeleported();
		}
	}
}
