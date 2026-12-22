/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.combat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials.Arm;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials.Context;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomFinisherTrials.Result;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/** Optional narrow experiment inside an existing single-target nuke rule, not a new priority. */
public final class PhantomFinisherLearning
{
	private static final int RANGE = 850;
	private static final long CAST_WINDOW_MS = 6_000;
	private static final PhantomFinisherTrials TRIALS = new PhantomFinisherTrials();
	private static final ConcurrentHashMap<Integer, Cast> PENDING = new ConcurrentHashMap<>();

	private record Cast(Context context, int targetId, int skill, Arm arm, long started, double startHp,
		int mana, double startTargetHp, List<Integer> witnesses, AtomicBoolean killed)
	{
	}

	private PhantomFinisherLearning()
	{
	}

	public static boolean cast(CombatContext ctx, int... skills)
	{
		if (!PhantomConfig.FINISHER_LEARNING_ENABLED || !PhantomConfig.LEARNING_ENABLED || ctx.isPvp
			|| (skills.length < 4) || !((skills[1] == 1235 && skills[3] == 1175) || (skills[1] == 1239 && skills[3] == 1178))
			|| !(ctx.target instanceof Monster target) || target.isRaid() || target.isMinion() || target.isChampion()
			|| target.hasMinions() || target.isDead() || (ctx.targetHpPercent < 15) || (ctx.targetHpPercent >= 55)
			|| (ctx.hpPercent < 75) || (ctx.mpPercent < 50) || !eligible(ctx.phantom) || !solo(target, ctx.phantom))
		{
			return CombatHelpers.castFirstOnTarget(ctx.phantom, ctx.target, skills);
		}
		final Player actor = ctx.phantom;
		final int actorId = actor.getObjectId();
		final long now = System.currentTimeMillis();
		final Cast last = PENDING.get(actorId);
		if (last != null)
		{
			if ((now - last.started()) <= CAST_WINDOW_MS)
			{
				return CombatHelpers.castFirstOnTarget(actor, target, skills);
			}
			if (PENDING.remove(actorId, last))
			{
				TRIALS.finish(actorId, last.context(), last.arm(), null, now);
			}
		}

		final int usual = skills[1];
		final int peer = skills[3];
		final Skill normalSkill = actor.getKnownSkill(usual);
		final Skill peerSkill = actor.getKnownSkill(peer);
		if ((normalSkill == null) || (peerSkill == null) || CombatHelpers.canCast(actor, skills[0])
			|| (ctx.distance > Math.min(normalSkill.getCastRange(), peerSkill.getCastRange()))
			|| !GeoEngine.getInstance().canSeeTarget(actor, target) || !CombatHelpers.canCast(actor, peer))
		{
			return CombatHelpers.castFirstOnTarget(actor, target, skills);
		}
		final int targetBand = (int) ctx.targetHpPercent / 5;
		final Context context = context(actor, target, targetBand);
		final boolean usualReady = CombatHelpers.canCast(actor, usual);
		if (!usualReady && CombatHelpers.canCast(actor, skills[2]))
		{
			return CombatHelpers.castFirstOnTarget(actor, target, skills);
		}
		final Arm arm = (PhantomConfig.FINISHER_TRIALS_ENABLED && usualReady) ? TRIALS.next(actorId, context, now) : null;
		final boolean tryPeer = (arm == Arm.PEER) || !usualReady;
		final Skill chosen = tryPeer ? peerSkill : normalSkill;
		final List<Integer> witnesses = !usualReady ? witnesses(actor, target, targetBand, context) : List.of();
		if ((arm == null) && witnesses.isEmpty())
		{
			return CombatHelpers.castFirstOnTarget(actor, target, skills);
		}
		final Cast pending = new Cast(context, target.getObjectId(), chosen.getId(), arm, now, actor.getCurrentHp(),
			chosen.getMpInitialConsume() + chosen.getMpConsume(), target.getCurrentHp(), witnesses, new AtomicBoolean());
		if (PENDING.putIfAbsent(actorId, pending) != null)
		{
			return CombatHelpers.castFirstOnTarget(actor, target, skills);
		}
		if (CombatHelpers.castOnTarget(actor, target, chosen.getId()))
		{
			return true;
		}
		if (PENDING.remove(actorId, pending))
		{
			TRIALS.finish(actorId, pending.context(), pending.arm(), null, now);
		}
		return CombatHelpers.castFirstOnTarget(actor, target, skills);
	}

	/** Native final HP delta; caller must also identify this hit as the native killing blow. */
	public static void damage(Player actor, Monster target, int skill, double before, double after, long now)
	{
		final Cast pending = PENDING.get(actor.getObjectId());
		if ((pending == null) || (pending.targetId() != target.getObjectId()) || (pending.skill() != skill)
			|| !PENDING.remove(actor.getObjectId(), pending))
		{
			return;
		}
		final long elapsed = now - pending.started();
		final boolean confirmed = pending.killed().get() && before > 0 && after <= 0 && (elapsed > 0) && (elapsed <= CAST_WINDOW_MS)
			&& eligible(actor) && solo(target, actor) && pending.context().loadout().equals(loadout(actor))
			// Do not accept another hit during the cast; allow a single 5% band of passive NPC regeneration.
			&& before >= pending.startTargetHp() && before - pending.startTargetHp() <= target.getMaxHp() * 0.05
			&& ServerStage.current() == pending.context().stage();
		TRIALS.finish(actor.getObjectId(), pending.context(), pending.arm(),
			confirmed ? new Result(elapsed, pending.mana(), Math.max(0, pending.startHp() - actor.getCurrentHp())) : null, now);
		if (confirmed)
		{
			for (int id : pending.witnesses())
			{
				final Player observer = World.getPlayer(id);
				if (eligible(observer) && (actor.calculateDistance2D(observer) <= RANGE)
					&& GeoEngine.getInstance().canSeeTarget(observer, actor)
					&& pending.context().equals(context(observer, target, pending.context().targetHpBand())))
				{
					TRIALS.observe(id, actor.getObjectId(), pending.context(), now);
				}
			}
		}
	}

	public static void nativeKill(int actorId, int targetId)
	{
		final Cast pending = PENDING.get(actorId);
		if ((pending != null) && (pending.targetId() == targetId))
		{
			pending.killed().set(true);
		}
	}

	public static void cancel(int actorId)
	{
		final Cast pending = PENDING.remove(actorId);
		if (pending != null)
		{
			TRIALS.finish(actorId, pending.context(), pending.arm(), null, System.currentTimeMillis());
		}
	}

	public static void clear()
	{
		PENDING.keySet().forEach(PhantomFinisherLearning::cancel);
	}

	private static boolean eligible(Player player)
	{
		return PhantomManager.isPhantom(player) && player.isOnline() && !player.isDead() && !player.isGM()
			&& !player.isInParty() && (player.getInstanceId() == 0) && (player.getSummon() == null);
	}

	private static boolean solo(Monster target, Player actor)
	{
		return target.getAttackByList().stream().allMatch(attacker -> attacker == actor);
	}

	private static List<Integer> witnesses(Player actor, Monster target, int targetBand, Context context)
	{
		final List<Integer> seen = new ArrayList<>(4);
		for (Player other : World.getVisibleObjectsInRange(actor, Player.class, RANGE))
		{
			if ((actor != other) && eligible(other) && GeoEngine.getInstance().canSeeTarget(other, actor)
				&& GeoEngine.getInstance().canSeeTarget(other, target) && context.equals(context(other, target, targetBand)))
			{
				seen.add(other.getObjectId());
				if (seen.size() == 4)
				{
					break;
				}
			}
		}
		return seen;
	}

	private static Context context(Player actor, Monster target, int targetBand)
	{
		return new Context(ServerStage.current(), actor.getPlayerClass().getId(), actor.getLevel(), target.getId(), targetBand,
			(int) actor.calculateDistance2D(target) / 100, band(actor.getCurrentHp(), actor.getMaxHp()),
			band(actor.getCurrentMp(), actor.getMaxMp()), loadout(actor));
	}

	private static int band(double current, double max)
	{
		return Math.min(4, (int) (current * 5 / Math.max(1, max)));
	}

	private static String loadout(Player actor)
	{
		final var gear = actor.getInventory().getPaperdollItems().stream()
			.map(i -> i.getId() + ":" + i.getEnchantLevel() + ":" + (i.getAugmentation() == null ? 0 : i.getAugmentation().getAugmentationId()))
			.sorted().toList();
		final var buffs = actor.getEffectList().getBuffs().stream()
			.map(i -> i.getSkill().getId() + ":" + i.getSkill().getLevel()).sorted().toList();
		final var levels = actor.getAllSkills().stream().map(i -> i.getId() + ":" + i.getLevel()).sorted().toList();
		return gear + "/" + buffs + "/" + levels + "/" + actor.getAutoSoulShot().stream().sorted().toList();
	}
}
