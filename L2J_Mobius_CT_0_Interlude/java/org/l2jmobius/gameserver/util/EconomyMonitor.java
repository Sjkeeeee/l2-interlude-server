/*
 * Copyright (c) 2013 L2jMobius
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.l2jmobius.gameserver.util;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.LongAdder;

import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/**
 * Optional, production-OFF economy flow ledger and anomalous asset-growth monitor (Stage 18.2 MT18-014 / MT18-015 / MT18-024).
 * <p>
 * Disabled by default ({@code _enabled == false}). When disabled, all lifecycle hooks short-circuit on a single
 * volatile boolean read with zero allocations, zero log spam, and zero gameplay impact.
 * </p>
 * <p>
 * When enabled in QA/lab or operator diagnostics, aggregates emission, sink, transfer, and restore flows per item ID
 * on top of existing {@code ItemManager}/{@code Item}/{@code ItemContainer} lifecycle events without creating a parallel
 * inventory. Alerts carry only timestamp, category, correlation ID, and aggregated numeric deltas (no PII, no auto-punishment).
 * </p>
 */
public final class EconomyMonitor
{
	public static final int ANCIENT_ADENA_ID = 5575;
	
	public enum AlertCategory
	{
		UNEXPLAINED_BALANCE_DELTA,
		EMISSION_SPIKE,
		SCARCE_ASSET_SURGE
	}
	
	public static final class AnomalyAlert
	{
		private final Instant _timestamp;
		private final AlertCategory _category;
		private final String _correlationId;
		private final int _itemId;
		private final long _expectedValue;
		private final long _observedValue;
		private final long _delta;
		
		AnomalyAlert(Instant timestamp, AlertCategory category, String correlationId, int itemId, long expectedValue, long observedValue, long delta)
		{
			_timestamp = timestamp;
			_category = category;
			_correlationId = correlationId;
			_itemId = itemId;
			_expectedValue = expectedValue;
			_observedValue = observedValue;
			_delta = delta;
		}
		
		public Instant getTimestamp()
		{
			return _timestamp;
		}
		
		public AlertCategory getCategory()
		{
			return _category;
		}
		
		public String getCorrelationId()
		{
			return _correlationId;
		}
		
		public int getItemId()
		{
			return _itemId;
		}
		
		public long getExpectedValue()
		{
			return _expectedValue;
		}
		
		public long getObservedValue()
		{
			return _observedValue;
		}
		
		public long getDelta()
		{
			return _delta;
		}
	}
	
	public static final class ItemFlowSnapshot
	{
		private final int _itemId;
		private final long _baselineBalance;
		private final long _emissionTotal;
		private final long _sinkTotal;
		private final long _transferVolume;
		private final long _restoreVolume;
		private final Map<ItemProcessType, Long> _emissionByProcess;
		private final Map<ItemProcessType, Long> _sinkByProcess;
		private final Map<ItemProcessType, Long> _transferByProcess;
		
		ItemFlowSnapshot(int itemId, long baselineBalance, long emissionTotal, long sinkTotal, long transferVolume, long restoreVolume, Map<ItemProcessType, Long> emissionByProcess, Map<ItemProcessType, Long> sinkByProcess, Map<ItemProcessType, Long> transferByProcess)
		{
			_itemId = itemId;
			_baselineBalance = baselineBalance;
			_emissionTotal = emissionTotal;
			_sinkTotal = sinkTotal;
			_transferVolume = transferVolume;
			_restoreVolume = restoreVolume;
			_emissionByProcess = Collections.unmodifiableMap(emissionByProcess);
			_sinkByProcess = Collections.unmodifiableMap(sinkByProcess);
			_transferByProcess = Collections.unmodifiableMap(transferByProcess);
		}
		
		public int getItemId()
		{
			return _itemId;
		}
		
		public long getBaselineBalance()
		{
			return _baselineBalance;
		}
		
		public long getEmissionTotal()
		{
			return _emissionTotal;
		}
		
		public long getSinkTotal()
		{
			return _sinkTotal;
		}
		
		public long getNetFlow()
		{
			return _emissionTotal - _sinkTotal;
		}
		
		public long getExpectedBalance()
		{
			return _baselineBalance + _emissionTotal - _sinkTotal;
		}
		
		public long getTransferVolume()
		{
			return _transferVolume;
		}
		
		public long getRestoreVolume()
		{
			return _restoreVolume;
		}
		
		public Map<ItemProcessType, Long> getEmissionByProcess()
		{
			return _emissionByProcess;
		}
		
		public Map<ItemProcessType, Long> getSinkByProcess()
		{
			return _sinkByProcess;
		}
		
		public Map<ItemProcessType, Long> getTransferByProcess()
		{
			return _transferByProcess;
		}
	}
	
	private static final class ItemBucket
	{
		volatile long baselineBalance;
		final LongAdder emissionTotal = new LongAdder();
		final LongAdder sinkTotal = new LongAdder();
		final LongAdder transferVolume = new LongAdder();
		final LongAdder restoreVolume = new LongAdder();
		final ConcurrentHashMap<ItemProcessType, LongAdder> emissionByProcess = new ConcurrentHashMap<>();
		final ConcurrentHashMap<ItemProcessType, LongAdder> sinkByProcess = new ConcurrentHashMap<>();
		final ConcurrentHashMap<ItemProcessType, LongAdder> transferByProcess = new ConcurrentHashMap<>();
	}
	
	private static volatile boolean _enabled = false;
	private static volatile boolean _trackAllItems = false;
	private static volatile int _maxAlerts = 1000;
	
	private static final Set<Integer> _watchedItemIds = ConcurrentHashMap.newKeySet();
	private static final ConcurrentHashMap<Integer, ItemBucket> _buckets = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<Integer, Long> _emissionThresholds = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<Integer, Long> _scarceNetThresholds = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<Integer, Boolean> _emissionAlerted = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<Integer, Boolean> _scarceAlerted = new ConcurrentHashMap<>();
	private static final ConcurrentLinkedDeque<AnomalyAlert> _alerts = new ConcurrentLinkedDeque<>();
	private static final ThreadLocal<Integer> _transferDepth = ThreadLocal.withInitial(() -> 0);
	
	static
	{
		_watchedItemIds.add(Inventory.ADENA_ID);
		_watchedItemIds.add(ANCIENT_ADENA_ID);
	}
	
	private EconomyMonitor()
	{
	}
	
	public static boolean isEnabled()
	{
		return _enabled;
	}
	
	public static void setEnabled(boolean enabled)
	{
		_enabled = enabled;
	}
	
	public static void setTrackAllItems(boolean trackAll)
	{
		_trackAllItems = trackAll;
	}
	
	public static void watchItem(int itemId)
	{
		_watchedItemIds.add(itemId);
	}
	
	public static void setEmissionThreshold(int itemId, long maxEmission)
	{
		_watchedItemIds.add(itemId);
		_emissionThresholds.put(itemId, maxEmission);
	}
	
	public static void setScarceAssetThreshold(int itemId, long maxNetIncrease)
	{
		_watchedItemIds.add(itemId);
		_scarceNetThresholds.put(itemId, maxNetIncrease);
	}
	
	public static void setMaxAlerts(int maxAlerts)
	{
		_maxAlerts = Math.max(10, maxAlerts);
	}
	
	public static void reset()
	{
		_buckets.clear();
		_emissionThresholds.clear();
		_scarceNetThresholds.clear();
		_emissionAlerted.clear();
		_scarceAlerted.clear();
		_alerts.clear();
		_watchedItemIds.clear();
		_watchedItemIds.add(Inventory.ADENA_ID);
		_watchedItemIds.add(ANCIENT_ADENA_ID);
		_trackAllItems = false;
	}
	
	public static void recordBaselineBalance(int itemId, long initialBalance)
	{
		_watchedItemIds.add(itemId);
		bucket(itemId).baselineBalance = initialBalance;
	}
	
	public static void beginTransferScope()
	{
		if (!_enabled)
		{
			return;
		}
		_transferDepth.set(_transferDepth.get() + 1);
	}
	
	public static void endTransferScope()
	{
		if (!_enabled)
		{
			return;
		}
		final int depth = _transferDepth.get();
		if (depth <= 1)
		{
			_transferDepth.remove();
		}
		else
		{
			_transferDepth.set(depth - 1);
		}
	}
	
	public static void recordTransfer(ItemProcessType process, int itemId, long count)
	{
		if (!_enabled || (count <= 0) || !isTracked(itemId))
		{
			return;
		}
		final ItemProcessType p = process != null ? process : ItemProcessType.TRANSFER;
		final ItemBucket b = bucket(itemId);
		b.transferVolume.add(count);
		b.transferByProcess.computeIfAbsent(p, k -> new LongAdder()).add(count);
	}
	
	public static void recordCreate(ItemProcessType process, int itemId, long count)
	{
		if (!_enabled || (count <= 0) || !isTracked(itemId))
		{
			return;
		}
		if (_transferDepth.get() > 0)
		{
			return;
		}
		final ItemProcessType p = process != null ? process : ItemProcessType.NONE;
		if (p == ItemProcessType.RESTORE)
		{
			bucket(itemId).restoreVolume.add(count);
			return;
		}
		addEmission(itemId, p, count);
	}
	
	public static void recordDestroy(ItemProcessType process, int itemId, long oldCount)
	{
		if (!_enabled || (oldCount <= 0) || !isTracked(itemId))
		{
			return;
		}
		if (_transferDepth.get() > 0)
		{
			return;
		}
		final ItemProcessType p = process != null ? process : ItemProcessType.DESTROY;
		addSink(itemId, p, oldCount);
	}
	
	public static void recordCountChange(ItemProcessType process, int itemId, long oldCount, long newCount)
	{
		if (!_enabled || (oldCount == newCount) || !isTracked(itemId))
		{
			return;
		}
		if (_transferDepth.get() > 0)
		{
			return;
		}
		final long delta = newCount - oldCount;
		final ItemProcessType p = process != null ? process : ItemProcessType.NONE;
		if (delta > 0)
		{
			if (p == ItemProcessType.RESTORE)
			{
				bucket(itemId).restoreVolume.add(delta);
				return;
			}
			addEmission(itemId, p, delta);
		}
		else
		{
			addSink(itemId, p, -delta);
		}
	}
	
	/**
	 * Reconciles the expected total balance ({@code baseline + emission - sink}) against an observed aggregate total
	 * (e.g. DB snapshot). Emits an {@link AlertCategory#UNEXPLAINED_BALANCE_DELTA} alert if {@code observedTotal != expected}.
	 * @param itemId item template ID
	 * @param observedTotal observed aggregate balance across tracked stores
	 * @return unexplained delta ({@code observedTotal - expectedTotal}); {@code 0} means exact conservation
	 */
	public static long reconcileBalance(int itemId, long observedTotal)
	{
		final ItemFlowSnapshot snap = snapshot(itemId);
		final long expected = snap.getExpectedBalance();
		final long delta = observedTotal - expected;
		if (delta != 0L)
		{
			emitAlert(AlertCategory.UNEXPLAINED_BALANCE_DELTA, itemId, expected, observedTotal, delta);
		}
		return delta;
	}
	
	public static ItemFlowSnapshot snapshot(int itemId)
	{
		final ItemBucket b = _buckets.get(itemId);
		if (b == null)
		{
			return new ItemFlowSnapshot(itemId, 0L, 0L, 0L, 0L, 0L, Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());
		}
		return new ItemFlowSnapshot(
			itemId,
			b.baselineBalance,
			b.emissionTotal.sum(),
			b.sinkTotal.sum(),
			b.transferVolume.sum(),
			b.restoreVolume.sum(),
			copyProcessMap(b.emissionByProcess),
			copyProcessMap(b.sinkByProcess),
			copyProcessMap(b.transferByProcess));
	}
	
	public static List<AnomalyAlert> getAlerts()
	{
		return new ArrayList<>(_alerts);
	}
	
	/**
	 * Read-only SQL helper aggregating total balances in {@code items} (plus {@code castle.treasury} for Adena).
	 * Returns strictly aggregated totals per item ID with zero PII.
	 */
	public static Map<Integer, Long> queryDbAssetTotals(Connection con, Set<Integer> itemIds) throws SQLException
	{
		final Map<Integer, Long> totals = new LinkedHashMap<>();
		for (int id : itemIds)
		{
			totals.put(id, 0L);
		}
		if (itemIds.isEmpty())
		{
			return totals;
		}
		
		final StringBuilder placeholders = new StringBuilder();
		int idx = 0;
		for (int ignored : itemIds)
		{
			if (idx++ > 0)
			{
				placeholders.append(',');
			}
			placeholders.append('?');
		}
		
		try (PreparedStatement ps = con.prepareStatement("SELECT item_id, COALESCE(SUM(count), 0) AS total FROM items WHERE item_id IN (" + placeholders + ") GROUP BY item_id"))
		{
			int p = 1;
			for (int id : itemIds)
			{
				ps.setInt(p++, id);
			}
			try (ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					totals.put(rs.getInt("item_id"), rs.getLong("total"));
				}
			}
		}
		
		if (totals.containsKey(Inventory.ADENA_ID))
		{
			try (PreparedStatement ps = con.prepareStatement("SELECT COALESCE(SUM(treasury), 0) AS total FROM castle");
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					totals.put(Inventory.ADENA_ID, totals.get(Inventory.ADENA_ID) + rs.getLong("total"));
				}
			}
		}
		return totals;
	}
	
	/**
	 * Read-only SQL helper aggregating character class distribution without PII (MT18-024).
	 */
	public static Map<Integer, Integer> queryClassPopularity(Connection con) throws SQLException
	{
		final Map<Integer, Integer> dist = new TreeMap<>();
		try (PreparedStatement ps = con.prepareStatement("SELECT classid, COUNT(*) AS cnt FROM characters GROUP BY classid ORDER BY classid");
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				dist.put(rs.getInt("classid"), rs.getInt("cnt"));
			}
		}
		return dist;
	}
	
	private static boolean isTracked(int itemId)
	{
		return _trackAllItems || _watchedItemIds.contains(itemId);
	}
	
	private static ItemBucket bucket(int itemId)
	{
		return _buckets.computeIfAbsent(itemId, k -> new ItemBucket());
	}
	
	private static void addEmission(int itemId, ItemProcessType process, long count)
	{
		final ItemBucket b = bucket(itemId);
		b.emissionTotal.add(count);
		b.emissionByProcess.computeIfAbsent(process, k -> new LongAdder()).add(count);
		
		final Long emThresh = _emissionThresholds.get(itemId);
		if (emThresh != null)
		{
			final long emTotal = b.emissionTotal.sum();
			if ((emTotal > emThresh) && (_emissionAlerted.putIfAbsent(itemId, Boolean.TRUE) == null))
			{
				emitAlert(AlertCategory.EMISSION_SPIKE, itemId, emThresh, emTotal, emTotal - emThresh);
			}
		}
		
		final Long scarceThresh = _scarceNetThresholds.get(itemId);
		if (scarceThresh != null)
		{
			final long net = b.emissionTotal.sum() - b.sinkTotal.sum();
			if ((net > scarceThresh) && (_scarceAlerted.putIfAbsent(itemId, Boolean.TRUE) == null))
			{
				emitAlert(AlertCategory.SCARCE_ASSET_SURGE, itemId, scarceThresh, net, net - scarceThresh);
			}
		}
	}
	
	private static void addSink(int itemId, ItemProcessType process, long count)
	{
		final ItemBucket b = bucket(itemId);
		b.sinkTotal.add(count);
		b.sinkByProcess.computeIfAbsent(process, k -> new LongAdder()).add(count);
	}
	
	private static void emitAlert(AlertCategory category, int itemId, long expected, long observed, long delta)
	{
		_alerts.addLast(new AnomalyAlert(Instant.now(), category, UUID.randomUUID().toString(), itemId, expected, observed, delta));
		while (_alerts.size() > _maxAlerts)
		{
			_alerts.pollFirst();
		}
	}
	
	private static Map<ItemProcessType, Long> copyProcessMap(ConcurrentHashMap<ItemProcessType, LongAdder> src)
	{
		final Map<ItemProcessType, Long> out = new EnumMap<>(ItemProcessType.class);
		for (Map.Entry<ItemProcessType, LongAdder> e : src.entrySet())
		{
			out.put(e.getKey(), e.getValue().sum());
		}
		return out;
	}
}
