/*
 * Phantom players for L2J Mobius CT_0 Interlude (Phase 2: Combat Engine).
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.Collections;
import java.util.List;

import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;

/**
 * Immutable per-tick combat snapshot used by {@link CombatTrigger} and {@link CombatAction}.
 */
public class CombatContext
{
	public final Player phantom;
	public final Creature target;
	public final PhantomPersona persona;
	public final LodTier lodTier;
	public final double hpPercent;
	public final double mpPercent;
	public final double cpPercent;
	public final double targetHpPercent;
	public final double distance;
	public final boolean isPvp;
	public final boolean isTargetMonster;
	public final boolean isTargetDead;
	public final boolean isTargetSpoiled;
	public final boolean isTargetSweepable;
	public final boolean isTargetCasting;
	public final boolean isBehindTarget;
	public final List<Player> partyMembers;
	public final Player lowestPartyMember;
	public final double lowestPartyHpPercent;
	public final Player deadPartyMember;
	public final Player lowestMpPartyMember;
	public final double lowestMpPartyPercent;
	public final Player debuffedPartyMember;
	public final Summon summon;
	public final double summonHpPercent;
	public final int charges;
	public final int activeCubicCount;
	public final long now;
	
	private CombatContext(Player phantom, Creature target, PhantomPersona persona, LodTier lodTier,
		double hpPercent, double mpPercent, double cpPercent, double targetHpPercent, double distance,
		boolean isPvp, boolean isTargetMonster, boolean isTargetDead, boolean isTargetSpoiled,
		boolean isTargetSweepable, boolean isTargetCasting, boolean isBehindTarget,
		List<Player> partyMembers, Player lowestPartyMember, double lowestPartyHpPercent,
		Player deadPartyMember, Player lowestMpPartyMember, double lowestMpPartyPercent,
		Player debuffedPartyMember, Summon summon, double summonHpPercent, int charges,
		int activeCubicCount, long now)
	{
		this.phantom = phantom;
		this.target = target;
		this.persona = persona;
		this.lodTier = lodTier != null ? lodTier : LodTier.MICRO;
		this.hpPercent = hpPercent;
		this.mpPercent = mpPercent;
		this.cpPercent = cpPercent;
		this.targetHpPercent = targetHpPercent;
		this.distance = distance;
		this.isPvp = isPvp;
		this.isTargetMonster = isTargetMonster;
		this.isTargetDead = isTargetDead;
		this.isTargetSpoiled = isTargetSpoiled;
		this.isTargetSweepable = isTargetSweepable;
		this.isTargetCasting = isTargetCasting;
		this.isBehindTarget = isBehindTarget;
		this.partyMembers = partyMembers != null ? partyMembers : Collections.emptyList();
		this.lowestPartyMember = lowestPartyMember;
		this.lowestPartyHpPercent = lowestPartyHpPercent;
		this.deadPartyMember = deadPartyMember;
		this.lowestMpPartyMember = lowestMpPartyMember;
		this.lowestMpPartyPercent = lowestMpPartyPercent;
		this.debuffedPartyMember = debuffedPartyMember;
		this.summon = summon;
		this.summonHpPercent = summonHpPercent;
		this.charges = charges;
		this.activeCubicCount = activeCubicCount;
		this.now = now;
	}
	
	/** Builds a live combat snapshot from a phantom and its current target. */
	public static CombatContext of(Player phantom, Creature target, PhantomPersona persona, LodTier lodTier, boolean isPvp, long now)
	{
		final double maxHp = Math.max(1.0, phantom.getMaxHp());
		final double maxMp = Math.max(1.0, phantom.getMaxMp());
		final double maxCp = Math.max(1.0, phantom.getMaxCp());
		final double hpPct = (phantom.getCurrentHp() * 100.0) / maxHp;
		final double mpPct = (phantom.getCurrentMp() * 100.0) / maxMp;
		final double cpPct = (phantom.getCurrentCp() * 100.0) / maxCp;
		
		double targetHpPct = 100.0;
		double dist = 0.0;
		boolean targetMonster = false;
		boolean targetDead = false;
		boolean targetSpoiled = false;
		boolean targetSweepable = false;
		boolean targetCasting = false;
		boolean behind = false;
		
		if (target != null)
		{
			targetHpPct = (target.getCurrentHp() * 100.0) / Math.max(1.0, target.getMaxHp());
			dist = phantom.calculateDistance2D(target);
			targetMonster = target instanceof Monster;
			targetDead = target.isDead();
			targetCasting = target.isCastingNow();
			if (target instanceof Attackable atk)
			{
				targetSpoiled = atk.isSpoiled();
				targetSweepable = targetDead && atk.isSweepActive() && (atk.getSpoilerObjectId() == phantom.getObjectId());
			}
			if (lodTier == LodTier.MICRO)
			{
				behind = CombatHelpers.isBehind(phantom, target);
			}
		}
		
		final Party party = phantom.getParty();
		final List<Player> members = party != null ? party.getMembers() : Collections.emptyList();
		Player lowestHp = null;
		double lowestHpPct = 100.0;
		Player deadMember = null;
		Player lowestMp = null;
		double lowestMpPct = 100.0;
		Player debuffed = null;
		
		if (!members.isEmpty())
		{
			for (Player m : members)
			{
				if ((m == null) || !m.isOnline())
				{
					continue;
				}
				if (phantom.calculateDistance2D(m) > 1200)
				{
					continue;
				}
				if (m.isDead())
				{
					if ((deadMember == null) && (m != phantom))
					{
						deadMember = m;
					}
					continue;
				}
				final double mHp = (m.getCurrentHp() * 100.0) / Math.max(1.0, m.getMaxHp());
				if (mHp < lowestHpPct)
				{
					lowestHpPct = mHp;
					lowestHp = m;
				}
				if ((m != phantom) && m.getPlayerClass().isMage())
				{
					final double mMp = (m.getCurrentMp() * 100.0) / Math.max(1.0, m.getMaxMp());
					if (mMp < lowestMpPct)
					{
						lowestMpPct = mMp;
						lowestMp = m;
					}
				}
				if ((debuffed == null) && (m.getEffectList() != null) && m.getEffectList().hasDebuffs())
				{
					debuffed = m;
				}
			}
		}
		
		final Summon summon = phantom.getSummon();
		final double summonHpPct = ((summon != null) && !summon.isDead())
			? (summon.getCurrentHp() * 100.0) / Math.max(1.0, summon.getMaxHp())
			: 0.0;
		
		final int charges = phantom.getCharges();
		final int cubics = phantom.getCubics() != null ? phantom.getCubics().size() : 0;
		
		return new CombatContext(phantom, target, persona, lodTier, hpPct, mpPct, cpPct, targetHpPct, dist,
			isPvp || (target instanceof Player), targetMonster, targetDead, targetSpoiled, targetSweepable,
			targetCasting, behind, members, lowestHp, lowestHpPct, deadMember, lowestMp, lowestMpPct,
			debuffed, summon, summonHpPct, charges, cubics, now);
	}
	
	/** Pure-data factory for deterministic unit tests without booting GameServer. */
	public static CombatContext forUnitTest(LodTier lodTier, double hpPercent, double mpPercent, double cpPercent,
		double targetHpPercent, double distance, boolean isPvp, boolean isTargetMonster, boolean isTargetDead,
		boolean isTargetSpoiled, boolean isTargetSweepable, boolean isTargetCasting, boolean isBehindTarget,
		double lowestPartyHpPercent, boolean hasDeadPartyMember, double lowestMpPartyPercent,
		boolean hasDebuffedPartyMember, boolean hasSummon, double summonHpPercent, int charges, long now)
	{
		return new CombatContext(null, null, null, lodTier, hpPercent, mpPercent, cpPercent, targetHpPercent, distance,
			isPvp, isTargetMonster, isTargetDead, isTargetSpoiled, isTargetSweepable, isTargetCasting, isBehindTarget,
			Collections.emptyList(), null, lowestPartyHpPercent, null, null, lowestMpPartyPercent,
			null, null, summonHpPercent, charges, 0, now)
		{
			@Override
			public boolean hasParty()
			{
				return (lowestPartyHpPercent < 100.0) || hasDeadPartyMember || (lowestMpPartyPercent < 100.0) || hasDebuffedPartyMember;
			}
			
			@Override
			public boolean hasDeadPartyMember()
			{
				return hasDeadPartyMember;
			}
			
			@Override
			public boolean hasDebuffedPartyMember()
			{
				return hasDebuffedPartyMember;
			}
			
			@Override
			public boolean hasLiveSummon()
			{
				return hasSummon && (summonHpPercent > 0.0);
			}
		};
	}
	
	public boolean hasParty()
	{
		return partyMembers.size() > 1;
	}
	
	public boolean hasDeadPartyMember()
	{
		return deadPartyMember != null;
	}
	
	public boolean hasDebuffedPartyMember()
	{
		return debuffedPartyMember != null;
	}
	
	public boolean hasLiveSummon()
	{
		return (summon != null) && !summon.isDead();
	}
	
	public boolean isMicro()
	{
		return lodTier == LodTier.MICRO;
	}
	
	public boolean isMacro()
	{
		return lodTier == LodTier.MACRO;
	}
}
