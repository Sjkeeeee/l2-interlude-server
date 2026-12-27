/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.Weapon;

/** Optional multi-session goal for one normally obtainable weapon. No funds or items are minted here. */
public final class PhantomLifeGoals
{
	private static final long WAIT_MS = 2L * 24 * 60 * 60_000L;
	private static final int CAP = 2048;
	private static final PhantomLifeGoals INSTANCE = new PhantomLifeGoals();

	public enum Status
	{
		SAVING, PURCHASED, OWNED, EXPIRED
	}

	public record Goal(int itemId, int classId, int stage, long ceiling, long supplyReserve, long startedAt, Status status, long paid,
		long quotedPrice, long quotedAt)
	{
		public Goal(int itemId, int classId, int stage, long ceiling, long supplyReserve, long startedAt, Status status, long paid)
		{
			this(itemId, classId, stage, ceiling, supplyReserve, startedAt, status, paid, 0, 0);
		}

		public boolean active()
		{
			return status == Status.SAVING;
		}

		public boolean permits(int requestedItem, long price, long wallet, long extraReserve)
		{
			final long reserve = Math.max(supplyReserve, Math.max(0L, extraReserve));
			return active() && (requestedItem == itemId) && (price > 0) && (price <= ceiling) && (wallet >= reserve) && (price <= wallet - reserve);
		}
	}

	public record Snapshot(int actorId, Goal goal)
	{
	}

	private final Map<Integer, Goal> _goals = new LinkedHashMap<>();

	public static PhantomLifeGoals getInstance()
	{
		return INSTANCE;
	}

	private void put(int actorId, Goal goal)
	{
		_goals.remove(actorId);
		_goals.put(actorId, goal);
		while (_goals.size() > CAP)
		{
			_goals.remove(_goals.keySet().iterator().next());
		}
	}

	public synchronized Goal get(int actorId)
	{
		return _goals.get(actorId);
	}

	public synchronized Goal update(int actorId, int itemId, int classId, int stage, long ceiling, long reserve, boolean owns, long now)
	{
		if ((actorId <= 0) || (itemId <= 0) || (classId < 0) || (stage < 0) || (ceiling <= 0) || (reserve < 0) || (now <= 0))
		{
			return null;
		}
		final Goal old = _goals.get(actorId);
		if ((old != null) && (old.itemId() == itemId) && (old.classId() == classId) && (old.stage() == stage))
		{
			if (!old.active())
			{
				return old;
			}
			final Status status = owns ? Status.OWNED : ((now - old.startedAt() >= WAIT_MS) ? Status.EXPIRED : Status.SAVING);
			final Goal refreshed = new Goal(itemId, classId, stage, ceiling, reserve, old.startedAt(), status, 0, old.quotedPrice(), old.quotedAt());
			put(actorId, refreshed);
			return refreshed;
		}
		final Goal newGoal = new Goal(itemId, classId, stage, ceiling, reserve, now, owns ? Status.OWNED : Status.SAVING, 0);
		put(actorId, newGoal);
		return newGoal;
	}

	public synchronized void observePrice(int actorId, int itemId, long price, long now)
	{
		final Goal g = _goals.get(actorId);
		if ((g == null) || !g.active() || (g.itemId() != itemId) || (price <= 0) || (now < g.startedAt())
			|| (now < g.quotedAt()) || ((now == g.quotedAt()) && (price >= g.quotedPrice())))
		{
			return;
		}
		put(actorId, new Goal(itemId, g.classId(), g.stage(), g.ceiling(), g.supplyReserve(), g.startedAt(), g.status(), g.paid(), price, now));
	}

	public synchronized boolean purchasedAfterCommit(int actorId, int itemId, long paid)
	{
		final Goal g = _goals.get(actorId);
		if ((g == null) || !g.active() || (g.itemId() != itemId) || (paid <= 0) || (paid > g.ceiling()))
		{
			return false;
		}
		put(actorId, new Goal(g.itemId(), g.classId(), g.stage(), g.ceiling(), g.supplyReserve(), g.startedAt(), Status.PURCHASED, paid, g.quotedPrice(), g.quotedAt()));
		return true;
	}

	/** Called in town after replenishing supplies; chooses the normal class/level equipment target. */
	public Goal planWeapon(Player actor, long now)
	{
		if (!PhantomConfig.LIFE_GOALS_ENABLED || (actor.getLevel() < 20) || (actor.getActiveWeaponItem() == null))
		{
			return null;
		}
		for (int itemId : PhantomConfig.gearFor(PhantomGear.kind(actor), actor.getLevel()))
		{
			if (!(ItemData.getInstance().getTemplate(itemId) instanceof Weapon weapon) || ServerStage.isItemLocked(itemId)
				|| (PhantomGear.gradeOf(weapon.getCrystalType()) < PhantomGear.gradeIndex(actor)))
			{
				continue;
			}
			final long cover = (long) PhantomEconomy.basePrice(PhantomGear.potionFor(actor)) * Math.max(1, PhantomConfig.SUPPLY_POTIONS)
				+ (long) PhantomEconomy.basePrice(PhantomGear.SOE) * 2
				+ (long) PhantomEconomy.basePrice(PhantomSupplyManager.primaryShotFor(actor)) * Math.max(0, PhantomConfig.SUPPLY_SHOTS);
			final long ceiling = PhantomEconomy.basePrice(itemId);
			return update(actor.getObjectId(), itemId, actor.getPlayerClass().getId(), ServerStage.current(), ceiling, cover,
				actor.getInventory().getItemByItemId(itemId) != null, now);
		}
		return null;
	}

	public synchronized List<Snapshot> snapshot()
	{
		final List<Snapshot> result = new ArrayList<>();
		for (var e : _goals.entrySet())
		{
			result.add(new Snapshot(e.getKey(), e.getValue()));
		}
		return result;
	}

	public synchronized void restore(Snapshot entry, long now)
	{
		final Goal g = entry.goal();
		if ((entry.actorId() <= 0) || (g == null) || (g.itemId() <= 0) || (g.classId() < 0) || (g.stage() < 0) || (g.ceiling() <= 0)
			|| (g.supplyReserve() < 0) || (g.startedAt() <= 0) || (g.startedAt() > now) || (g.status() == null)
			|| (g.paid() < 0) || (g.paid() > g.ceiling()) || ((g.status() == Status.PURCHASED) != (g.paid() > 0)))
		{
			return;
		}
		final boolean validQuote = (g.quotedPrice() > 0) && (g.quotedAt() >= g.startedAt()) && (g.quotedAt() <= now);
		final Goal existing = _goals.get(entry.actorId());
		if ((existing == null) || (g.startedAt() > existing.startedAt()))
		{
			put(entry.actorId(), validQuote ? g : new Goal(g.itemId(), g.classId(), g.stage(), g.ceiling(), g.supplyReserve(), g.startedAt(), g.status(), g.paid()));
		}
	}
}
