/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.endgame;

import java.util.Map;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Siege;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Tactical role assignment and siege battlefield AI for all 31 Interlude classes.<br>
 * Splits phantom clan members into GATE_BREAKER, FRONTLINE_TANK, BACKLINE_SUPPORT, FLANK_RANGED, and SEAL_GUARD
 * so castle sieges look like coordinated Interlude clan battles instead of random zergs.
 */
public final class PhantomSiegeTactics
{
	public enum SiegeRole
	{
		GATE_BREAKER,
		FRONTLINE_TANK,
		BACKLINE_SUPPORT,
		FLANK_RANGED,
		SEAL_GUARD
	}
	
	private static final class SingletonHolder
	{
		static final PhantomSiegeTactics INSTANCE = new PhantomSiegeTactics();
	}
	
	public static PhantomSiegeTactics getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private PhantomSiegeTactics()
	{
	}
	
	/**
	 * Assign a tactical siege role for any Interlude PlayerClass (all 89 classes / 31 3rd-class branches).
	 */
	public static SiegeRole assignRole(PlayerClass playerClass, boolean isClanLeader)
	{
		if (isClanLeader)
		{
			return SiegeRole.SEAL_GUARD;
		}
		if (playerClass == null)
		{
			return SiegeRole.GATE_BREAKER;
		}
		return switch (playerClass)
		{
			// Tanks -> FRONTLINE_TANK
			case KNIGHT, PALADIN, PHOENIX_KNIGHT, DARK_AVENGER, HELL_KNIGHT,
				ELVEN_KNIGHT, TEMPLE_KNIGHT, EVA_TEMPLAR,
				PALUS_KNIGHT, SHILLIEN_KNIGHT, SHILLIEN_TEMPLAR -> SiegeRole.FRONTLINE_TANK;
			
			// Healers, Buffers, Bards -> BACKLINE_SUPPORT
			case CLERIC, BISHOP, CARDINAL, PROPHET, HIEROPHANT,
				ORACLE, ELDER, EVA_SAINT,
				SHILLIEN_ORACLE, SHILLIEN_ELDER, SHILLIEN_SAINT,
				SWORDSINGER, SWORD_MUSE, BLADEDANCER, SPECTRAL_DANCER,
				ORC_MAGE, ORC_SHAMAN, OVERLORD, DOMINATOR, WARCRYER, DOOMCRYER,
				MAGE, ELVEN_MAGE, DARK_MAGE -> SiegeRole.BACKLINE_SUPPORT;
			
			// Archers, Nukers, Summoners, Daggers (backline flankers) -> FLANK_RANGED
			case ROGUE, HAWKEYE, SAGITTARIUS, TREASURE_HUNTER, ADVENTURER,
				ELVEN_SCOUT, SILVER_RANGER, MOONLIGHT_SENTINEL, PLAINS_WALKER, WIND_RIDER,
				ASSASSIN, PHANTOM_RANGER, GHOST_SENTINEL, ABYSS_WALKER, GHOST_HUNTER,
				WIZARD, SORCERER, ARCHMAGE, NECROMANCER, SOULTAKER, WARLOCK, ARCANA_LORD,
				ELVEN_WIZARD, SPELLSINGER, MYSTIC_MUSE, ELEMENTAL_SUMMONER, ELEMENTAL_MASTER,
				DARK_WIZARD, SPELLHOWLER, STORM_SCREAMER, PHANTOM_SUMMONER, SPECTRAL_MASTER -> SiegeRole.FLANK_RANGED;
			
			// Warsmith/Maestro, Destro, Warlord, Glad, Tyrant, Spoiler & base fighters -> GATE_BREAKER
			case FIGHTER, WARRIOR, GLADIATOR, DUELIST, WARLORD, DREADNOUGHT,
				ELVEN_FIGHTER, DARK_FIGHTER,
				ORC_FIGHTER, ORC_RAIDER, DESTROYER, TITAN, ORC_MONK, TYRANT, GRAND_KHAVATARI,
				DWARVEN_FIGHTER, SCAVENGER, BOUNTY_HUNTER, FORTUNE_SEEKER,
				ARTISAN, WARSMITH, MAESTRO -> SiegeRole.GATE_BREAKER;
		};
	}
	
	/**
	 * Execute one tactical siege tick for a phantom. Returns true if a role-specific action was taken,
	 * false to fall back to the default SiegeTask flow.
	 */
	public boolean executeTacticalStep(PhantomBrain brain, Siege siege, boolean attacker, Location artifactLoc)
	{
		if ((brain == null) || (siege == null) || (artifactLoc == null))
		{
			return false;
		}
		final Player p = brain.getPlayer();
		final Clan clan = p.getClan();
		if (clan == null)
		{
			return false;
		}
		final boolean isLeader = clan.getLeaderId() == p.getObjectId();
		final SiegeRole role = assignRole(p.getPlayerClass(), isLeader);
		final Castle castle = siege.getCastle();
		
		// Occasional siege callout in clan chat.
		if (Rnd.get(1000) < 3)
		{
			final String call = PhantomChat.line("siege_call", PhantomChat.persona(p), Map.of("zone", castle.getName()));
			if ((call != null) && !call.isBlank())
			{
				PhantomChat.clan(p, call);
			}
		}
		
		return switch (role)
		{
			case BACKLINE_SUPPORT -> executeBacklineSupport(brain, p, clan, artifactLoc);
			case GATE_BREAKER -> executeGateBreaker(brain, p, castle, attacker, artifactLoc);
			case FLANK_RANGED -> executeFlankRanged(brain, p, clan, siege, attacker);
			case FRONTLINE_TANK -> executeFrontlineTank(brain, p, clan, siege, attacker, artifactLoc);
			case SEAL_GUARD -> executeSealGuard(brain, p, clan, siege, attacker, artifactLoc);
		};
	}
	
	private boolean executeBacklineSupport(PhantomBrain brain, Player p, Clan clan, Location artifactLoc)
	{
		// 1) Prioritize healing injured clanmates within 700 units.
		Player mostInjured = null;
		double lowestRatio = 0.78;
		Player anchorAlly = null;
		for (Player ally : World.getVisibleObjectsInRange(p, Player.class, 700))
		{
			if (ally.isDead() || (ally.getClanId() != clan.getId()))
			{
				continue;
			}
			final double hpRatio = ally.getCurrentHp() / Math.max(1.0, ally.getMaxHp());
			if (hpRatio < lowestRatio)
			{
				lowestRatio = hpRatio;
				mostInjured = ally;
			}
			if (anchorAlly == null)
			{
				anchorAlly = ally;
			}
		}
		if (mostInjured != null)
		{
			final Skill heal = PhantomGear.healSkill(p);
			if (heal != null)
			{
				p.setTarget(mostInjured);
				if (p.useMagic(heal, false, false))
				{
					return true;
				}
			}
		}
		// 2) Maintain 250-450 unit standoff behind frontline ally.
		if (anchorAlly != null)
		{
			final double d = p.calculateDistance2D(anchorAlly);
			if (d > 500)
			{
				brain.goTo(new Location(anchorAlly.getX() + Rnd.get(-180, 180), anchorAlly.getY() + Rnd.get(-180, 180), anchorAlly.getZ()));
				return true;
			}
		}
		return false;
	}
	
	private boolean executeGateBreaker(PhantomBrain brain, Player p, Castle castle, boolean attacker, Location artifactLoc)
	{
		if (!attacker)
		{
			return false;
		}
		Door nearestGate = null;
		double bestDist = 1600.0;
		for (Door door : castle.getDoors())
		{
			if (!door.isDead() && !door.isOpen() && !door.isWall())
			{
				final double dist = p.calculateDistance2D(door);
				if (dist < bestDist)
				{
					bestDist = dist;
					nearestGate = door;
				}
			}
		}
		if (nearestGate != null)
		{
			if (bestDist > 150)
			{
				brain.goTo(new Location(nearestGate.getX(), nearestGate.getY(), nearestGate.getZMin()));
			}
			else
			{
				brain.walker().clear();
				brain.fight(nearestGate);
			}
			return true;
		}
		return false;
	}
	
	private boolean executeFlankRanged(PhantomBrain brain, Player p, Clan clan, Siege siege, boolean attacker)
	{
		// Prioritize enemy healers / nukers from max range (500..850 units).
		Player bestTarget = null;
		int bestPriority = -1;
		for (Player enemy : World.getVisibleObjectsInRange(p, Player.class, 900))
		{
			if (enemy.isDead() || !isSiegeEnemy(p, enemy, clan, siege, attacker))
			{
				continue;
			}
			final SiegeRole enemyRole = assignRole(enemy.getPlayerClass(), false);
			final int prio = (enemyRole == SiegeRole.BACKLINE_SUPPORT) ? 3 : ((enemyRole == SiegeRole.FLANK_RANGED) ? 2 : 1);
			if (prio > bestPriority)
			{
				bestPriority = prio;
				bestTarget = enemy;
			}
		}
		if (bestTarget != null)
		{
			brain.fight(bestTarget);
			return true;
		}
		return false;
	}
	
	private boolean executeFrontlineTank(PhantomBrain brain, Player p, Clan clan, Siege siege, boolean attacker, Location artifactLoc)
	{
		// Engage closest enemy within 650 units to hold the choke point.
		Creature closest = null;
		double minDist = 650.0;
		for (Player enemy : World.getVisibleObjectsInRange(p, Player.class, 650))
		{
			if (enemy.isDead() || !isSiegeEnemy(p, enemy, clan, siege, attacker))
			{
				continue;
			}
			final double d = p.calculateDistance2D(enemy);
			if (d < minDist)
			{
				minDist = d;
				closest = enemy;
			}
		}
		if (closest != null)
		{
			brain.fight(closest);
			return true;
		}
		return false;
	}
	
	private boolean executeSealGuard(PhantomBrain brain, Player p, Clan clan, Siege siege, boolean attacker, Location artifactLoc)
	{
		// Push/defend artifact room; engage enemies within 500 units of artifact.
		for (Player enemy : World.getVisibleObjectsInRange(p, Player.class, 500))
		{
			if (!enemy.isDead() && isSiegeEnemy(p, enemy, clan, siege, attacker) && (enemy.calculateDistance2D(artifactLoc) < 700))
			{
				brain.fight(enemy);
				return true;
			}
		}
		if (p.calculateDistance2D(artifactLoc) > 250)
		{
			brain.goTo(artifactLoc);
			return true;
		}
		return false;
	}
	
	private static boolean isSiegeEnemy(Player self, Player other, Clan selfClan, Siege siege, boolean selfAttacker)
	{
		if ((other == self) || (other.getClanId() == selfClan.getId()))
		{
			return false;
		}
		final Clan otherClan = other.getClan();
		if (otherClan == null)
		{
			return false;
		}
		if (selfAttacker)
		{
			return siege.checkIsDefender(otherClan) || (siege.getCastle().getOwnerId() == otherClan.getId());
		}
		return siege.checkIsAttacker(otherClan);
	}
}
