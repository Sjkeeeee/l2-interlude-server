/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.endgame;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * Class-vs-class Interlude Olympiad arena tactics.<br>
 * Adds pre-match self-buff & summon preparation during the 60s Olympiad countdown, a human-like 0.8..2.2s reaction
 * delay at match start (no 0ms robotic burst), archetype matchup counterplay (NUKER_VS_FIGHTER, FIGHTER_VS_NUKER,
 * ARCHER_VS_MELEE, HEALER_MIRROR, SUMMONER_CONTROL), and GeoEngine-safe arena kiting.
 */
public final class PhantomOlympiadTactics
{
	public enum OlyArchetype
	{
		NUKER,
		FIGHTER,
		ARCHER,
		HEALER,
		SUMMONER,
		TANK,
		DAGGER,
		SUPPORT
	}
	
	public enum MatchupPlan
	{
		NUKER_VS_FIGHTER(550, true),
		FIGHTER_VS_NUKER(80, false),
		ARCHER_VS_MELEE(650, true),
		HEALER_MIRROR(400, false),
		SUMMONER_CONTROL(500, true),
		TANK_ATTRITION(90, false),
		DAGGER_BURST(70, false),
		BALANCED_DUEL(250, false);
		
		private final int _preferredRange;
		private final boolean _kiteEnabled;
		
		MatchupPlan(int preferredRange, boolean kiteEnabled)
		{
			_preferredRange = preferredRange;
			_kiteEnabled = kiteEnabled;
		}
		
		public int preferredRange()
		{
			return _preferredRange;
		}
		
		public boolean kiteEnabled()
		{
			return _kiteEnabled;
		}
	}
	
	public static final class MatchState
	{
		private final int _reactionDelayMs;
		private long _matchStartMs;
		private boolean _preBuffDone;
		private long _lastKiteMs;
		
		MatchState(int reactionDelayMs)
		{
			_reactionDelayMs = reactionDelayMs;
		}
		
		public int reactionDelayMs()
		{
			return _reactionDelayMs;
		}
		
		boolean isReactionReady(long nowMs)
		{
			if (_matchStartMs == 0L)
			{
				_matchStartMs = nowMs;
			}
			return (nowMs - _matchStartMs) >= _reactionDelayMs;
		}
		
		boolean preBuffDone()
		{
			return _preBuffDone;
		}
		
		void markPreBuffDone()
		{
			_preBuffDone = true;
		}
		
		boolean canKite(long nowMs)
		{
			if ((nowMs - _lastKiteMs) < 2200L)
			{
				return false;
			}
			_lastKiteMs = nowMs;
			return true;
		}
	}
	
	private static final int[] SUMMON_SKILLS =
	{
		1126, 1127, 1128, 1154, 1226, 1227, 1228, 1276, 1277, 1278, 1331, 1332, 1333, 283, 25 // Servitors, Dark Panther, Siege/Mechanic Golem
	};
	
	private static final class SingletonHolder
	{
		static final PhantomOlympiadTactics INSTANCE = new PhantomOlympiadTactics();
	}
	
	public static PhantomOlympiadTactics getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private final Map<Integer, MatchState> _matches = new ConcurrentHashMap<>();
	
	private PhantomOlympiadTactics()
	{
	}
	
	/** Classify any Interlude PlayerClass into its Olympiad archetype. */
	public static OlyArchetype classify(PlayerClass cls)
	{
		if (cls == null)
		{
			return OlyArchetype.FIGHTER;
		}
		return switch (cls)
		{
			case SORCERER, ARCHMAGE, SPELLSINGER, MYSTIC_MUSE, SPELLHOWLER, STORM_SCREAMER, NECROMANCER, SOULTAKER,
				WIZARD, ELVEN_WIZARD, DARK_WIZARD, MAGE, ELVEN_MAGE, DARK_MAGE -> OlyArchetype.NUKER;
			case HAWKEYE, SAGITTARIUS, SILVER_RANGER, MOONLIGHT_SENTINEL, PHANTOM_RANGER, GHOST_SENTINEL -> OlyArchetype.ARCHER;
			case BISHOP, CARDINAL, ELDER, EVA_SAINT, SHILLIEN_ELDER, SHILLIEN_SAINT, CLERIC, ORACLE, SHILLIEN_ORACLE -> OlyArchetype.HEALER;
			case WARLOCK, ARCANA_LORD, ELEMENTAL_SUMMONER, ELEMENTAL_MASTER, PHANTOM_SUMMONER, SPECTRAL_MASTER -> OlyArchetype.SUMMONER;
			case PALADIN, PHOENIX_KNIGHT, DARK_AVENGER, HELL_KNIGHT, TEMPLE_KNIGHT, EVA_TEMPLAR, SHILLIEN_KNIGHT, SHILLIEN_TEMPLAR,
				KNIGHT, ELVEN_KNIGHT, PALUS_KNIGHT -> OlyArchetype.TANK;
			case TREASURE_HUNTER, ADVENTURER, PLAINS_WALKER, WIND_RIDER, ABYSS_WALKER, GHOST_HUNTER, ROGUE, ELVEN_SCOUT, ASSASSIN -> OlyArchetype.DAGGER;
			case PROPHET, HIEROPHANT, OVERLORD, DOMINATOR, WARCRYER, DOOMCRYER, SWORDSINGER, SWORD_MUSE, BLADEDANCER, SPECTRAL_DANCER, ORC_SHAMAN -> OlyArchetype.SUPPORT;
			default -> OlyArchetype.FIGHTER;
		};
	}
	
	/** Select the class-vs-class Olympiad matchup plan. */
	public static MatchupPlan selectPlan(PlayerClass self, PlayerClass opponent)
	{
		final OlyArchetype me = classify(self);
		final OlyArchetype opp = classify(opponent);
		if ((me == OlyArchetype.HEALER) && ((opp == OlyArchetype.HEALER) || (opp == OlyArchetype.SUPPORT)))
		{
			return MatchupPlan.HEALER_MIRROR;
		}
		if (me == OlyArchetype.SUMMONER)
		{
			return MatchupPlan.SUMMONER_CONTROL;
		}
		if ((me == OlyArchetype.NUKER) && ((opp == OlyArchetype.FIGHTER) || (opp == OlyArchetype.TANK) || (opp == OlyArchetype.DAGGER)))
		{
			return MatchupPlan.NUKER_VS_FIGHTER;
		}
		if (((me == OlyArchetype.FIGHTER) || (me == OlyArchetype.TANK)) && ((opp == OlyArchetype.NUKER) || (opp == OlyArchetype.ARCHER) || (opp == OlyArchetype.HEALER)))
		{
			return MatchupPlan.FIGHTER_VS_NUKER;
		}
		if ((me == OlyArchetype.ARCHER) && ((opp == OlyArchetype.FIGHTER) || (opp == OlyArchetype.TANK) || (opp == OlyArchetype.DAGGER)))
		{
			return MatchupPlan.ARCHER_VS_MELEE;
		}
		if (me == OlyArchetype.TANK)
		{
			return MatchupPlan.TANK_ATTRITION;
		}
		if (me == OlyArchetype.DAGGER)
		{
			return MatchupPlan.DAGGER_BURST;
		}
		return MatchupPlan.BALANCED_DUEL;
	}
	
	/** Roll a human-like Olympiad start reaction delay (800..2200 ms). */
	public static int rollReactionDelayMs()
	{
		return Rnd.get(800, 2200);
	}
	
	public MatchState stateFor(int objectId)
	{
		return _matches.computeIfAbsent(objectId, k -> new MatchState(rollReactionDelayMs()));
	}
	
	/**
	 * Pre-match preparation during the 60s Olympiad countdown (self-buffs + servitor summon).
	 */
	public void preparePreMatch(PhantomBrain brain)
	{
		final Player p = brain.getPlayer();
		final MatchState state = stateFor(p.getObjectId());
		if (state.preBuffDone() || p.isCastingNow())
		{
			return;
		}
		// 1) Pre-cast servitor for Summoners / Necro / DA / Maestro.
		if (p.getSummon() == null)
		{
			for (int skillId : SUMMON_SKILLS)
			{
				final Skill sk = p.getKnownSkill(skillId);
				if ((sk != null) && !p.isSkillDisabled(sk))
				{
					p.setTarget(p);
					if (p.useMagic(sk, false, false))
					{
						return;
					}
				}
			}
		}
		// 2) Self-buffs.
		final Skill buff = PhantomGear.missingSelfBuff(p);
		if (buff != null)
		{
			p.setTarget(p);
			p.useMagic(buff, false, false);
			return;
		}
		state.markPreBuffDone();
	}
	
	/**
	 * Execute one Olympiad combat tick. Returns true if handled (including human start delay or kite step).
	 */
	public boolean executeArenaTick(PhantomBrain brain, Player opponent, long nowMs)
	{
		final Player p = brain.getPlayer();
		final MatchState state = stateFor(p.getObjectId());
		if (!state.isReactionReady(nowMs))
		{
			return true; // Human-like 0.8..2.2s reaction pause at match start.
		}
		final MatchupPlan plan = selectPlan(p.getPlayerClass(), opponent.getPlayerClass());
		final double dist = p.calculateDistance2D(opponent);
		
		// Safe GeoEngine arena kiting for ranged matchups when melee closes in.
		if (plan.kiteEnabled() && (dist < 230) && state.canKite(nowMs))
		{
			final double angle = Math.atan2(p.getY() - opponent.getY(), p.getX() - opponent.getX()) + ((Rnd.nextDouble() - 0.5) * 0.6);
			final int tx = p.getX() + (int) Math.round(Math.cos(angle) * 260);
			final int ty = p.getY() + (int) Math.round(Math.sin(angle) * 260);
			final Location safe = GeoEngine.getInstance().getValidLocation(p.getX(), p.getY(), p.getZ(), tx, ty, p.getZ(), p.getInstanceId());
			if ((safe != null) && (p.calculateDistance2D(safe) > 80))
			{
				brain.goTo(safe);
				return true;
			}
		}
		
		// Priority matchup skills before delegating to general combat engine.
		if (plan == MatchupPlan.HEALER_MIRROR)
		{
			if (tryCast(p, opponent, 1398, 1069, 1020)) // Mana Burn, Sleep, Vitalize
			{
				return true;
			}
		}
		else if (plan == MatchupPlan.NUKER_VS_FIGHTER)
		{
			if (tryCast(p, opponent, 1069, 1160, 1056)) // Sleep, Slow, Cancel
			{
				return true;
			}
		}
		else if (plan == MatchupPlan.FIGHTER_VS_NUKER)
		{
			if (tryCast(p, p, 4, 110, 482)) // Dash, Ultimate Defense, Furious Soul
			{
				return true;
			}
		}
		else if (plan == MatchupPlan.SUMMONER_CONTROL)
		{
			if ((p.getSummon() != null) && ((p.getSummon().getCurrentHp() / Math.max(1.0, p.getSummon().getMaxHp())) < 0.70))
			{
				if (tryCast(p, p.getSummon(), 1127)) // Servitor Heal
				{
					return true;
				}
			}
		}
		
		brain.fight(opponent);
		return true;
	}
	
	private static boolean tryCast(Player caster, org.l2jmobius.gameserver.entity.actor.Creature target, int... skillIds)
	{
		if (caster.isCastingNow())
		{
			return false;
		}
		for (int id : skillIds)
		{
			final Skill sk = caster.getKnownSkill(id);
			if ((sk != null) && !caster.isSkillDisabled(sk) && (caster.getCurrentMp() >= sk.getMpConsume()))
			{
				caster.setTarget(target);
				if (caster.useMagic(sk, false, false))
				{
					return true;
				}
			}
		}
		return false;
	}
	
	/** Clean up per-match state and optionally post a polite GG message in local chat. */
	public void onMatchEnd(Player p)
	{
		if (p == null)
		{
			return;
		}
		final MatchState removed = _matches.remove(p.getObjectId());
		if ((removed != null) && (Rnd.get(100) < 40))
		{
			final String gg = PhantomChat.line("olympiad_gg", PhantomChat.persona(p), Map.of());
			if ((gg != null) && !gg.isBlank())
			{
				PhantomChat.say(p, gg);
			}
		}
	}
	
	public void clear()
	{
		_matches.clear();
	}
}
