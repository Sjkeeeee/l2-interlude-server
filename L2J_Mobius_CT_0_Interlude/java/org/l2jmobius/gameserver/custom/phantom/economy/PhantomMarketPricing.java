/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.economy;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomStores;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.network.holders.TradeItem;

/**
 * Dynamic x1 Interlude market pricing engine for phantom private stores.<br>
 * Observes live player and phantom private-store prices per itemId via a thread-safe EWMA + rolling median clamp,
 * enforces stage-appropriate bounds (e.g. StartStage = D), applies persona-driven spreads, rounds to human-looking
 * numbers (450, 1_250, 18_500 — never robotic 18_473), and balances SELL / BUY / MANUFACTURE mix per town.
 */
public final class PhantomMarketPricing
{
	private static final long MAX_SANE_PRICE = 500_000_000L;
	private static final int RING_CAPACITY = 16;
	private static final double LIVE_ALPHA = 0.35;
	private static final double PHANTOM_ALPHA = 0.15;
	
	private static final class SingletonHolder
	{
		static final PhantomMarketPricing INSTANCE = new PhantomMarketPricing();
	}
	
	public static PhantomMarketPricing getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	public enum ObservationKind
	{
		BUY,
		SELL,
		EXECUTED_DEAL
	}
	
	/** One ask/bid at a seller and price, independent of how many stacks were listed. */
	public record ListedOffer(int shopOwnerId, int itemId, int price, ObservationKind kind, boolean live)
	{
	}

	public static final class ListingSnapshot
	{
		private Set<ListedOffer> _previous = Set.of();

		public Set<ListedOffer> replace(Set<ListedOffer> scanned)
		{
			final Set<ListedOffer> changed = new LinkedHashSet<>(scanned);
			changed.removeAll(_previous);
			_previous = Set.copyOf(scanned);
			return changed;
		}
	}

	private final ListingSnapshot _listingSnapshot = new ListingSnapshot();

	private static final class Bucket
	{
		private final long[] _ring = new long[RING_CAPACITY];
		private int _count;
		private int _cursor;
		private double _ewma;
		private int _liveObs;
		private int _phantomObs;
		private long _lastUpdateMs;
		
		void record(long price, boolean livePlayer, long nowMs)
		{
			if ((price <= 0) || (price > MAX_SANE_PRICE))
			{
				return;
			}
			if (_count >= 4)
			{
				final long med = median();
				if ((price < (med * 0.25)) || (price > (med * 4.0)))
				{
					return;
				}
			}
			_ring[_cursor] = price;
			_cursor = (_cursor + 1) % RING_CAPACITY;
			if (_count < RING_CAPACITY)
			{
				_count++;
			}
			final double alpha = livePlayer ? LIVE_ALPHA : PHANTOM_ALPHA;
			_ewma = (_count == 1) ? price : ((alpha * price) + ((1.0 - alpha) * _ewma));
			if (livePlayer)
			{
				_liveObs++;
			}
			else
			{
				_phantomObs++;
			}
			_lastUpdateMs = nowMs;
		}
		
		long median()
		{
			if (_count == 0)
			{
				return 0L;
			}
			final long[] copy = Arrays.copyOf(_ring, _count);
			Arrays.sort(copy);
			final int mid = _count / 2;
			return (_count % 2 == 1) ? copy[mid] : ((copy[mid - 1] + copy[mid]) / 2L);
		}
		
		long clampedEstimate()
		{
			if (_count == 0)
			{
				return 0L;
			}
			final long med = median();
			final long low = Math.max(1L, Math.round(med * 0.65));
			final long high = Math.max(low, Math.round(med * 1.45));
			final long est = Math.round(_ewma);
			return Math.max(low, Math.min(high, est));
		}
		
		int count()
		{
			return _count;
		}
		
		int totalObs()
		{
			return _liveObs + _phantomObs;
		}
		
		int liveObs()
		{
			return _liveObs;
		}
		
		long lastUpdateMs()
		{
			return _lastUpdateMs;
		}
	}
	
	/**
	 * Phase 10: Order-invariant PriceTracker separating BUY bids, SELL asks, and EXECUTED_DEAL transactions.
	 * Executed deals take precedence; otherwise fair value is computed from the order-invariant midpoint of (medianBid, medianAsk).
	 */
	public static final class PriceTracker
	{
		private final Bucket _bids = new Bucket();
		private final Bucket _asks = new Bucket();
		private final Bucket _deals = new Bucket();
		private long _lastUpdateMs;
		
		public synchronized void record(long price, boolean livePlayer, long nowMs)
		{
			record(price, ObservationKind.SELL, livePlayer, nowMs);
		}
		
		public synchronized void record(long price, ObservationKind kind, boolean livePlayer, long nowMs)
		{
			if ((price <= 0) || (price > MAX_SANE_PRICE))
			{
				return;
			}
			final ObservationKind k = (kind == null) ? ObservationKind.SELL : kind;
			switch (k)
			{
				case BUY -> _bids.record(price, livePlayer, nowMs);
				case SELL -> _asks.record(price, livePlayer, nowMs);
				case EXECUTED_DEAL -> _deals.record(price, livePlayer, nowMs);
			}
			_lastUpdateMs = Math.max(_lastUpdateMs, nowMs);
		}
		
		public synchronized long bidMedian()
		{
			return _bids.median();
		}
		
		public synchronized long askMedian()
		{
			return _asks.median();
		}
		
		public synchronized long dealMedian()
		{
			return _deals.median();
		}
		
		public synchronized long median()
		{
			if (_deals.count() > 0)
			{
				return _deals.median();
			}
			if ((_bids.count() > 0) && (_asks.count() > 0))
			{
				return (_bids.median() + _asks.median()) / 2L;
			}
			return (_asks.count() > 0) ? _asks.median() : _bids.median();
		}
		
		public synchronized long clampedEstimate()
		{
			// 1. Confirmed executed deals always take precedence over unexecuted listings.
			if (_deals.count() > 0)
			{
				return _deals.clampedEstimate();
			}
			// 2. When both BUY and SELL listings exist, use order-invariant midpoint of medians.
			if ((_bids.count() > 0) && (_asks.count() > 0))
			{
				return (_bids.median() + _asks.median()) / 2L;
			}
			if (_asks.count() > 0)
			{
				return _asks.clampedEstimate();
			}
			return _bids.clampedEstimate();
		}
		
		public synchronized int totalObservations()
		{
			return _bids.totalObs() + _asks.totalObs() + _deals.totalObs();
		}
		
		public synchronized int liveObservations()
		{
			return _bids.liveObs() + _asks.liveObs() + _deals.liveObs();
		}
		
		public synchronized int executedDeals()
		{
			return _deals.totalObs();
		}
		
		public synchronized long lastUpdateMs()
		{
			return _lastUpdateMs;
		}
	}
	
	public record TownMix(int sellCount, int buyCount, int craftCount)
	{
		public int total()
		{
			return sellCount + buyCount + craftCount;
		}
	}
	
	private final Map<Integer, PriceTracker> _trackers = new ConcurrentHashMap<>();
	private final Map<String, TownMix> _townMix = new ConcurrentHashMap<>();
	private final AtomicLong _totalObservations = new AtomicLong();
	private final AtomicLong _scans = new AtomicLong();
	
	private PhantomMarketPricing()
	{
	}
	
	/** Record an observed store price for an item (from a live player or phantom private store). */
	public void observePrice(int itemId, long price, boolean livePlayer)
	{
		observePrice(itemId, price, ObservationKind.SELL, livePlayer);
	}
	
	/** Record an observed store price separated by BUY / SELL / EXECUTED_DEAL. */
	public void observePrice(int itemId, long price, ObservationKind kind, boolean livePlayer)
	{
		if ((itemId <= 0) || (price <= 0) || (price > MAX_SANE_PRICE))
		{
			return;
		}
		final PriceTracker tracker = _trackers.computeIfAbsent(itemId, k -> new PriceTracker());
		tracker.record(price, kind, livePlayer, System.currentTimeMillis());
		_totalObservations.incrementAndGet();
	}
	
	/** Record a confirmed executed trade deal (takes precedence over passive store listings). */
	public void recordExecutedDeal(int itemId, long price, boolean livePlayer)
	{
		observePrice(itemId, price, ObservationKind.EXECUTED_DEAL, livePlayer);
	}
	
	/** @return the current clamped EWMA/median price estimate for itemId, or 0 if unobserved. */
	public long estimatedMarketPrice(int itemId)
	{
		final PriceTracker tracker = _trackers.get(itemId);
		return (tracker == null) ? 0L : tracker.clampedEstimate();
	}
	
	/** @return tracker for inspection/testing, or null if not yet observed. */
	public PriceTracker tracker(int itemId)
	{
		return _trackers.get(itemId);
	}
	
	/**
	 * Compute a realistic Interlude x1 sell price blending observed market prices with NPC baseline,
	 * applying persona-specific pricing spread and human-looking rounding.
	 */
	public int computeSellPrice(int itemId, int baseNpcPrice, PhantomPersona persona)
	{
		return computeSellPrice(itemId, baseNpcPrice, persona, null);
	}
	
	/** Phase 12 overload: modulates store sell price by phantom greed, patience, and fatigue mood. */
	public int computeSellPrice(int itemId, int baseNpcPrice, PhantomPersona persona, PhantomPsychologyEngine.PsychologyState psych)
	{
		final long safeBase = Math.max(1L, baseNpcPrice);
		// Dot x1 price table as the anchor when enabled (bounded to the NPC price band).
		final long dotBase = org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.getInstance().sellPrice(itemId, (int) safeBase, (int) safeBase);
		final PriceTracker tracker = _trackers.get(itemId);
		long anchor = dotBase;
		if ((tracker != null) && (tracker.totalObservations() >= 2))
		{
			final long market = tracker.clampedEstimate();
			// Blend observed market price (70% if live players observed, else 50%) with NPC baseline,
			// clamped to realistic x1 bounds so prices never runaway.
			final double weight = (tracker.liveObservations() > 0) ? 0.70 : 0.50;
			final long blended = Math.round((market * weight) + (safeBase * (1.0 - weight)));
			final long minBound = Math.max(1L, Math.round(safeBase * 0.55));
			final long maxBound = Math.max(minBound, Math.round(safeBase * 2.20));
			anchor = Math.max(minBound, Math.min(maxBound, blended));
		}
		final double learnedBias = PhantomConfig.LEARNING_ENABLED ? PhantomLearningEngine.getInstance().getLearnedMarginBias(itemId) : 0.0;
		final double spreadFactor = personaSellMultiplier(persona) * (1.0 + learnedBias) * PhantomPsychologyEngine.computeStoreSellPriceMultiplier(psych);
		long price = Math.round(anchor * spreadFactor);
		if (PhantomConfig.CRAFT_ECONOMY_ENABLED && PhantomConfig.ECONOMY_PRICES_ENABLED)
		{
			price = org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.boundPrice(price, safeBase);
		}
		return humanRound(price);
	}
	
	/**
	 * Compute a realistic Interlude x1 buy-store price (always below sell/NPC baseline so traders make margin).
	 */
	public int computeBuyPrice(int itemId, int baseNpcPrice, PhantomPersona persona)
	{
		final long safeBase = Math.max(1L, baseNpcPrice);
		final long dotBuy = org.l2jmobius.gameserver.custom.phantom.PhantomEconomyKb.getInstance().buyPrice(itemId, (int) safeBase, (int) Math.round(safeBase * 0.65));
		final PriceTracker tracker = _trackers.get(itemId);
		long anchor = dotBuy;
		if ((tracker != null) && (tracker.totalObservations() >= 2))
		{
			final long market = tracker.clampedEstimate();
			final long candidate = Math.round(market * 0.72);
			final long minBound = Math.max(1L, Math.round(safeBase * 0.35));
			final long maxBound = Math.max(minBound, Math.round(safeBase * 0.85));
			anchor = Math.max(minBound, Math.min(maxBound, candidate));
		}
		final double spread = (persona != null) && (persona.archetype() == PhantomPersona.Archetype.TRADER_CRAFTER)
			? (0.94 + (Rnd.nextDouble() * 0.10))
			: (0.88 + (Rnd.nextDouble() * 0.14));
		return humanRound(Math.max(1L, Math.round(anchor * spread)));
	}
	
	/**
	 * Persona-driven sell multiplier: traders undercut slightly (-6%..+4%), grinders dump fast (-8%..+6%),
	 * casuals/socials price wider (-5%..+15%).
	 */
	public static double personaSellMultiplier(PhantomPersona persona)
	{
		if (persona == null)
		{
			return 0.94 + (Rnd.nextDouble() * 0.16);
		}
		return switch (persona.archetype())
		{
			case TRADER_CRAFTER -> 0.94 + (Rnd.nextDouble() * 0.10); // -6% .. +4%
			case SOLO_GRINDER, PVP_HUNTER -> 0.92 + (Rnd.nextDouble() * 0.14); // -8% .. +6%
			case PARTY_SOCIAL, CASUAL_EXPLORER -> 0.95 + (Rnd.nextDouble() * 0.20); // -5% .. +15%
		};
	}
	
	/**
	 * Round prices to human-looking Interlude market numbers (e.g. 450, 1_250, 18_500, 145_000 — never 18_473).
	 */
	public static int humanRound(long rawPrice)
	{
		if (rawPrice <= 1L)
		{
			return 1;
		}
		if (rawPrice < 20L)
		{
			return (int) rawPrice;
		}
		final long step;
		if (rawPrice < 100L)
		{
			step = 5L;
		}
		else if (rawPrice < 1_000L)
		{
			step = 50L;
		}
		else if (rawPrice < 10_000L)
		{
			step = 50L;
		}
		else if (rawPrice < 100_000L)
		{
			step = 500L;
		}
		else if (rawPrice < 1_000_000L)
		{
			step = 5_000L;
		}
		else
		{
			step = 50_000L;
		}
		final long rounded = Math.max(step, Math.round((double) rawPrice / step) * step);
		return (int) Math.min(Integer.MAX_VALUE, rounded);
	}
	
	/**
	 * Check whether an item is permitted under the active server stage (e.g. blocks S-grade bloat on StartStage = D).
	 */
	public static boolean isItemAllowedForStage(int itemId)
	{
		try
		{
			return !ServerStage.isItemLocked(itemId);
		}
		catch (Throwable t)
		{
			return true;
		}
	}
	
	/**
	 * Recommend which private store type a phantom should open in the given town to keep the market mix healthy
	 * (~55% SELL, ~25% BUY, ~20% MANUFACTURE for eligible dwarf crafters).
	 */
	public PrivateStoreType recommendStoreType(String town, boolean canCraft, boolean hasAdenaForBuy, PhantomPersona persona)
	{
		final TownMix mix = _townMix.getOrDefault(town == null ? "" : town, new TownMix(0, 0, 0));
		final int total = Math.max(1, mix.total());
		final double craftShare = (double) mix.craftCount() / total;
		final double buyShare = (double) mix.buyCount() / total;
		
		if (canCraft && PhantomConfig.CRAFT_SHOP_ENABLED)
		{
			final boolean traderCrafter = (persona != null) && (persona.archetype() == PhantomPersona.Archetype.TRADER_CRAFTER);
			if ((mix.craftCount() == 0) || (craftShare < 0.22) || (traderCrafter && (Rnd.get(100) < 65)))
			{
				return PrivateStoreType.MANUFACTURE;
			}
		}
		if (hasAdenaForBuy && ((buyShare < 0.22) || (Rnd.get(100) < PhantomConfig.SHOP_BUY_STORE_PERCENT)))
		{
			return PrivateStoreType.BUY;
		}
		return PrivateStoreType.SELL;
	}
	
	/**
	 * Periodic world scan: observes prices from active live and phantom private stores and refreshes town mix stats.
	 */
	public synchronized void tick()
	{
		if (!PhantomConfig.DYNAMIC_ECONOMY_ENABLED)
		{
			return;
		}
		_scans.incrementAndGet();
		final Map<String, int[]> counts = new ConcurrentHashMap<>();
		final Set<ListedOffer> scanned = new LinkedHashSet<>();
		try
		{
			for (Player player : World.getPlayers())
			{
				if ((player == null) || !player.isInStoreMode())
				{
					continue;
				}
				final boolean live = !PhantomManager.isPhantom(player);
				final PrivateStoreType type = player.getPrivateStoreType();
				final String town = resolveTownKey(player);
				final int[] bucket = counts.computeIfAbsent(town, k -> new int[3]);
				
				if ((type == PrivateStoreType.SELL) || (type == PrivateStoreType.PACKAGE_SELL))
				{
					bucket[0]++;
					if (player.getSellList() != null)
					{
						for (TradeItem item : player.getSellList().getItems())
						{
							if ((item != null) && (item.getItem() != null))
							{
								scanned.add(new ListedOffer(player.getObjectId(), item.getItem().getId(), item.getPrice(), ObservationKind.SELL, live));
							}
						}
					}
				}
				else if (type == PrivateStoreType.BUY)
				{
					bucket[1]++;
					if (player.getBuyList() != null)
					{
						for (TradeItem item : player.getBuyList().getItems())
						{
							if ((item != null) && (item.getItem() != null))
							{
								scanned.add(new ListedOffer(player.getObjectId(), item.getItem().getId(), item.getPrice(), ObservationKind.BUY, live));
							}
						}
					}
				}
				else if (type == PrivateStoreType.MANUFACTURE)
				{
					bucket[2]++;
				}
			}
		}
		catch (Throwable t)
		{
			// An incomplete scan must not expire still-active offers.
			return;
		}
		for (ListedOffer offer : _listingSnapshot.replace(scanned))
		{
			observePrice(offer.itemId(), offer.price(), offer.kind(), offer.live());
		}
		_townMix.clear();
		for (Map.Entry<String, int[]> e : counts.entrySet())
		{
			final int[] b = e.getValue();
			_townMix.put(e.getKey(), new TownMix(b[0], b[1], b[2]));
		}
	}
	
	private static String resolveTownKey(Player player)
	{
		final int x = player.getX();
		final int y = player.getY();
		if (Math.hypot(x - 83400, y - 148600) < 12000)
		{
			return "giran";
		}
		if (Math.hypot(x - 15600, y - 142900) < 10000)
		{
			return "dion";
		}
		if (Math.hypot(x - -14200, y - 123500) < 10000)
		{
			return "gludio";
		}
		if (Math.hypot(x - 147450, y - 26900) < 12000)
		{
			return "aden";
		}
		return "other";
	}
	
	/** Expose current town mix for testing/telemetry. */
	public TownMix townMix(String town)
	{
		return _townMix.getOrDefault(town, new TownMix(0, 0, 0));
	}
	
	/** Helper for unit tests to inject town mix directly. */
	public void setTownMixForTest(String town, int sell, int buy, int craft)
	{
		_townMix.put(town, new TownMix(sell, buy, craft));
	}
	
	public int trackedItemCount()
	{
		return _trackers.size();
	}
	
	public long totalObservations()
	{
		return _totalObservations.get();
	}
	
	public synchronized void clear()
	{
		_listingSnapshot.replace(Set.of());
		_trackers.clear();
		_townMix.clear();
		_totalObservations.set(0);
		_scans.set(0);
	}
	
	public String stats()
	{
		return "econ[shops=" + PhantomStores.openCount()
			+ " craft=" + PhantomCraftShopManager.getInstance().openCount()
			+ " trackedItems=" + _trackers.size()
			+ " obs=" + _totalObservations.get() + "]";
	}
}
