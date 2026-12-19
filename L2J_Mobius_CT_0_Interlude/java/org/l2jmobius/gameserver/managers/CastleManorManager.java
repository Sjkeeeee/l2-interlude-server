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
package org.l2jmobius.gameserver.managers;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.w3c.dom.Document;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.IXmlReader;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.manor.CropProcure;
import org.l2jmobius.gameserver.mechanics.siege.manor.ManorMode;
import org.l2jmobius.gameserver.mechanics.siege.manor.Seed;
import org.l2jmobius.gameserver.mechanics.siege.manor.SeedProduction;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Castle manor system.
 * @author malyelfik, Stayway
 */
public class CastleManorManager implements IXmlReader
{
	private static final Logger LOGGER = Logger.getLogger(CastleManorManager.class.getName());
	
	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss");
	private static final long UNAFFORDABLE = (long) Inventory.MAX_ADENA + 1;
	
	// SQL queries
	private static final String INSERT_PRODUCT = "INSERT INTO castle_manor_production (castle_id, seed_id, amount, start_amount, price, next_period) VALUES (?, ?, ?, ?, ?, ?)";
	private static final String INSERT_CROP = "INSERT INTO castle_manor_procure (castle_id, crop_id, amount, start_amount, price, reward_type, next_period) VALUES (?, ?, ?, ?, ?, ?, ?)";
	
	// Current manor status
	private volatile ManorMode _mode = ManorMode.APPROVED;
	
	// Temporary date
	private volatile long _nextModeChange;
	private final Clock _clock;
	private ScheduledFuture<?> _clockTask;
	private long _lastApproval;
	private long _lastRefresh;
	private long _pendingStep;
	private boolean _ready;
	private boolean _draftWriteUncertain;
	
	// Seeds holder
	private static final Map<Integer, Seed> _seeds = new HashMap<>();
	
	// Manor period settings
	private final Map<Integer, List<CropProcure>> _procure = new ConcurrentHashMap<>();
	private final Map<Integer, List<CropProcure>> _procureNext = new ConcurrentHashMap<>();
	private final Map<Integer, List<SeedProduction>> _production = new ConcurrentHashMap<>();
	private final Map<Integer, List<SeedProduction>> _productionNext = new ConcurrentHashMap<>();
	
	public CastleManorManager()
	{
		this(Clock.systemDefaultZone());
	}

	private CastleManorManager(Clock clock)
	{
		_clock = clock;
		if (!GeneralConfig.ALLOW_MANOR)
		{
			_mode = ManorMode.DISABLED;
			LOGGER.info(getClass().getSimpleName() + ": Manor system is deactivated.");
			return;
		}

		load();
		try
		{
			loadDb();
			loadCycle();
			_ready = true;
			changeMode();
		}
		catch (SQLException e)
		{
			_mode = ManorMode.MAINTENANCE;
			LOGGER.log(Level.SEVERE, getClass().getSimpleName() + ": Unable to restore the manor cycle. Manor is held in maintenance.", e);
		}

		if (_ready && !GeneralConfig.ALT_MANOR_SAVE_ALL_ACTIONS)
		{
			final long period = GeneralConfig.ALT_MANOR_SAVE_PERIOD_RATE * 3600000L;
			ThreadPool.scheduleAtFixedRate(this::storeMe, period, period);
		}
	}

	@Override
	public void load()
	{
		parseDatapackFile("data/Seeds.xml");
		LOGGER.info(getClass().getSimpleName() + ": Loaded " + _seeds.size() + " seeds.");
	}
	
	@Override
	public void parseDocument(Document document, File file)
	{
		StatSet set;
		NamedNodeMap attrs;
		Node att;
		for (Node n = document.getFirstChild(); n != null; n = n.getNextSibling())
		{
			if ("list".equalsIgnoreCase(n.getNodeName()))
			{
				for (Node d = n.getFirstChild(); d != null; d = d.getNextSibling())
				{
					if ("castle".equalsIgnoreCase(d.getNodeName()))
					{
						final int castleId = parseInteger(d.getAttributes(), "id");
						for (Node c = d.getFirstChild(); c != null; c = c.getNextSibling())
						{
							if ("crop".equalsIgnoreCase(c.getNodeName()))
							{
								set = new StatSet();
								set.set("castleId", castleId);
								attrs = c.getAttributes();
								for (int i = 0; i < attrs.getLength(); i++)
								{
									att = attrs.item(i);
									set.set(att.getNodeName(), att.getNodeValue());
								}
								
								_seeds.put(set.getInt("seedId"), new Seed(set));
							}
						}
					}
				}
			}
		}
	}
	
	private void loadDb() throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement stProduction = con.prepareStatement("SELECT * FROM castle_manor_production WHERE castle_id=?");
			PreparedStatement stProcure = con.prepareStatement("SELECT * FROM castle_manor_procure WHERE castle_id=?"))
		{
			for (Castle castle : CastleManager.getInstance().getCastles())
			{
				final int castleId = castle.getResidenceId();
				
				// Clear parameters for reuse.
				stProduction.clearParameters();
				stProcure.clearParameters();
				
				// Load seed production data for the castle.
				final List<SeedProduction> currentProduction = new ArrayList<>();
				final List<SeedProduction> nextProduction = new ArrayList<>();
				stProduction.setInt(1, castleId);
				
				try (ResultSet rs = stProduction.executeQuery())
				{
					while (rs.next())
					{
						final int seedId = rs.getInt("seed_id");
						if (_seeds.containsKey(seedId))
						{
							final SeedProduction seedProduction = new SeedProduction(seedId, readPlanField(rs, "amount"), readPlanField(rs, "price"), readPlanField(rs, "start_amount"));
							if (seedProduction.getAmount() > seedProduction.getStartAmount())
							{
								throw new SQLException("Manor amount exceeds its planned quota for castle " + castleId);
							}

							// Separate current and next period productions.
							if (rs.getBoolean("next_period"))
							{
								nextProduction.add(seedProduction);
							}
							else
							{
								currentProduction.add(seedProduction);
							}
						}
						else
						{
							LOGGER.warning(getClass().getSimpleName() + ": Unknown seed ID: " + seedId);
						}
					}
				}
				
				_production.put(castleId, currentProduction);
				_productionNext.put(castleId, nextProduction);
				
				// Load crop procure data for the castle.
				final List<CropProcure> currentProcure = new ArrayList<>();
				final List<CropProcure> nextProcure = new ArrayList<>();
				stProcure.setInt(1, castleId);
				
				try (ResultSet rs = stProcure.executeQuery())
				{
					final Set<Integer> knownCropIds = getCropIds();
					while (rs.next())
					{
						final int cropId = rs.getInt("crop_id");
						if (knownCropIds.contains(cropId))
						{
							final CropProcure cropProcure = new CropProcure(cropId, readPlanField(rs, "amount"), readPlanField(rs, "reward_type"), readPlanField(rs, "start_amount"), readPlanField(rs, "price"));
							if (cropProcure.getAmount() > cropProcure.getStartAmount())
							{
								throw new SQLException("Manor amount exceeds its planned quota for castle " + castleId);
							}

							// Separate current and next period procurements.
							if (rs.getBoolean("next_period"))
							{
								nextProcure.add(cropProcure);
							}
							else
							{
								currentProcure.add(cropProcure);
							}
						}
						else
						{
							LOGGER.warning(getClass().getSimpleName() + ": Unknown crop ID: " + cropId);
						}
					}
				}
				
				_procure.put(castleId, currentProcure);
				_procureNext.put(castleId, nextProcure);
			}
			
			LOGGER.info(getClass().getSimpleName() + ": Manor data loaded.");
		}
	}

	private static int readPlanField(ResultSet row, String name) throws SQLException
	{
		final long value = row.getLong(name);
		if ((value < 0) || (value > Integer.MAX_VALUE))
		{
			throw new SQLException("Invalid manor plan field " + name);
		}
		return (int) value;
	}

	private static final String CYCLE_CREATE = "CREATE TABLE IF NOT EXISTS castle_manor_cycle (id TINYINT PRIMARY KEY, last_approval BIGINT NOT NULL, last_refresh BIGINT NOT NULL, pending_step BIGINT NOT NULL) ENGINE=InnoDB";
	private static final String CYCLE_SELECT = "SELECT last_approval, last_refresh, pending_step FROM castle_manor_cycle WHERE id=1";
	private static final String CYCLE_STORE = "REPLACE INTO castle_manor_cycle (id, last_approval, last_refresh, pending_step) VALUES (1, ?, ?, ?)";

	private void loadCycle() throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection(); Statement st = con.createStatement())
		{
			try
			{
				try (ResultSet rs = st.executeQuery(CYCLE_SELECT))
				{
					if (rs.next())
					{
						_lastApproval = rs.getLong(1);
						_lastRefresh = rs.getLong(2);
						_pendingStep = rs.getLong(3);
						return;
					}
				}
			}
			catch (SQLException error)
			{
				if (!"42S02".equals(error.getSQLState()))
				{
					throw error;
				}
				// Upgrade an existing server that predates the manor cycle checkpoint.
				try
				{
					st.executeUpdate(CYCLE_CREATE);
				}
				catch (SQLException migrationError)
				{
					throw new SQLException("Apply castle_manor_cycle.sql with a schema administrator before enabling Manor.", migrationError);
				}
			}

			// A legacy install cannot tell whether a past event was applied. Adopt the current
			// cycle without charging its treasury or awarding crops again.
			final ZonedDateTime now = ZonedDateTime.now(_clock);
			_lastApproval = lastBoundary(now, GeneralConfig.ALT_MANOR_APPROVE_TIME, GeneralConfig.ALT_MANOR_APPROVE_MIN).toInstant().toEpochMilli();
			_lastRefresh = lastBoundary(now, GeneralConfig.ALT_MANOR_REFRESH_TIME, GeneralConfig.ALT_MANOR_REFRESH_MIN).toInstant().toEpochMilli();
			writeCycle(con, 0);
		}
	}

	private void writeCycle(Connection con, long pending) throws SQLException
	{
		try (PreparedStatement statement = con.prepareStatement(CYCLE_STORE))
		{
			statement.setLong(1, _lastApproval);
			statement.setLong(2, _lastRefresh);
			statement.setLong(3, pending);
			statement.executeUpdate();
		}
	}

	private static ZonedDateTime lastBoundary(ZonedDateTime now, int hour, int minute)
	{
		final ZonedDateTime today = now.toLocalDate().atStartOfDay(now.getZone()).withHour(hour).withMinute(minute);
		return today.isAfter(now) ? today.minusDays(1) : today;
	}

	private boolean applyBoundary(ManorMode before, long boundary, boolean promoteNext) throws SQLException
	{
		// Record intent before effects outside the snapshot transaction (treasury and clan inventory).
		// On abrupt interruption we cannot safely replay those effects, so hold the manor for review.
		try (Connection con = DatabaseFactory.getConnection())
		{
			writeCycle(con, boundary);
			_pendingStep = boundary;
		}
		_mode = before;
		applyModeChange(promoteNext);
		if (before == ManorMode.APPROVED)
		{
			_lastRefresh = boundary;
		}
		else
		{
			_lastApproval = boundary;
		}
		if (!saveSnapshot(true))
		{
			return false;
		}
		_pendingStep = 0;
		return true;
	}

	private synchronized void changeMode()
	{
		if (_draftWriteUncertain)
		{
			return;
		}


		if (_pendingStep != 0)
		{
			_mode = ManorMode.MAINTENANCE;
			LOGGER.warning(getClass().getSimpleName() + ": A manor transition was interrupted. Processing is held to avoid repeating an economic settlement.");
			return;
		}
		if (_clockTask != null)
		{
			_clockTask.cancel(false);
		}
		_nextModeChange = 0;

		final ZonedDateTime now = ZonedDateTime.now(_clock);
		final ZonedDateTime refreshAt = lastBoundary(now, GeneralConfig.ALT_MANOR_REFRESH_TIME, GeneralConfig.ALT_MANOR_REFRESH_MIN);
		final ZonedDateTime approveAt = lastBoundary(now, GeneralConfig.ALT_MANOR_APPROVE_TIME, GeneralConfig.ALT_MANOR_APPROVE_MIN);
		final long refresh = refreshAt.toInstant().toEpochMilli();
		final long approve = approveAt.toInstant().toEpochMilli();
		final ZonedDateTime opensAt = refreshAt.plusMinutes(GeneralConfig.ALT_MANOR_MAINTENANCE_MIN);
		try
		{
			// A missed approval does not prevent settlement of the existing period.
			// It only prevents the unfunded next plan from becoming active.
			if ((refresh > _lastRefresh) && !applyBoundary(ManorMode.APPROVED, refresh, _lastApproval > _lastRefresh))
			{
				_mode = ManorMode.MAINTENANCE;
				return;
			}
			if ((approve > _lastApproval) && (approve > refresh) && !applyBoundary(ManorMode.MODIFIABLE, approve, false))
			{
				_mode = ManorMode.MAINTENANCE;
				return;
			}
		}
		catch (SQLException | RuntimeException e)
		{
			_mode = ManorMode.MAINTENANCE;
			LOGGER.log(Level.SEVERE, getClass().getSimpleName() + ": Could not reconcile the manor cycle. Manor is held in maintenance.", e);
			return;
		}

		if (now.isBefore(opensAt))
		{
			_mode = ManorMode.MAINTENANCE;
		}
		else if (approve > refresh)
		{
			_mode = ManorMode.APPROVED;
		}
		else if (_mode == ManorMode.MAINTENANCE)
		{
			applyModeChange(false); // Reopen and notify leaders after maintenance.
		}
		else
		{
			_mode = ManorMode.MODIFIABLE;
		}

		final long nextApproval = approveAt.plusDays(1).toInstant().toEpochMilli();
		final long nextRefresh = refreshAt.plusDays(1).toInstant().toEpochMilli();
		final long nextNormal = Math.min(nextApproval, nextRefresh);
		_nextModeChange = now.isBefore(opensAt) ? Math.min(nextNormal, opensAt.toInstant().toEpochMilli()) : nextNormal;
		_clockTask = ThreadPool.schedule(this::changeMode, Math.max(1000L, _nextModeChange - _clock.millis()));
	}

	private static boolean updateSettlementTreasury(Castle castle, long amount)
	{
		try
		{
			return castle.addToTreasuryNoTaxChecked(amount);
		}
		catch (SQLException e)
		{
			// Leave the durable boundary intent pending; do not promote or retry a partial settlement.
			throw new IllegalStateException("Could not persist manor settlement treasury for castle " + castle.getResidenceId() + ".", e);
		}
	}

	private void applyModeChange(boolean promoteNext)
	{
		switch (_mode)
		{
			case APPROVED:
			{
				// Transition to maintenance mode.
				_mode = ManorMode.MAINTENANCE;
				
				// Update manor period for each castle.
				for (Castle castle : CastleManager.getInstance().getCastles())
				{
					final Clan owner = castle.getOwner();
					if (owner == null)
					{
						continue;
					}
					
					final int castleId = castle.getResidenceId();
					final ItemContainer cwh = owner.getWarehouse();
					
					// Process crop procurement and treasury updates.
					for (CropProcure crop : _procure.get(castleId))
					{
						if (crop.getStartAmount() > 0)
						{
							// Adding bought crops to clan warehouse.
							if (crop.getStartAmount() != crop.getAmount())
							{
								int harvestedAmount = (int) ((crop.getStartAmount() - crop.getAmount()) * 0.9);
								if ((harvestedAmount < 1) && (Rnd.get(99) < 90))
								{
									harvestedAmount = 1;
								}
								
								// Add harvested crops to the clan warehouse.
								if (harvestedAmount > 0)
								{
									final Seed seed = getSeedByCrop(crop.getId(), castleId);
									if (seed != null)
									{
										cwh.addItem(ItemProcessType.REWARD, seed.getMatureId(), harvestedAmount, null, null).updateDatabase(true);
									}
								}
							}
							
							// Add unspent amount to castle treasury.
							if (crop.getAmount() > 0)
							{
								if (!updateSettlementTreasury(castle, (long) crop.getAmount() * crop.getPrice()))
								{
									throw new IllegalStateException("Could not credit manor settlement to castle " + castleId + ".");
								}
							}
						}
					}
					
					if (!promoteNext)
					{
						_production.put(castleId, Collections.emptyList());
						_procure.put(castleId, Collections.emptyList());
						continue;
					}

					// Update current production and procurements to the funded next period's data.
					_production.put(castleId, _productionNext.get(castleId));
					_procure.put(castleId, _procureNext.get(castleId));
					
					// Prepare data for the upcoming period, depending on treasury funds.
					if (castle.getTreasury() < getManorCost(castleId, false))
					{
						_productionNext.put(castleId, Collections.emptyList());
						_procureNext.put(castleId, Collections.emptyList());
					}
					else
					{
						// Reset production and procurement amounts for the next period.
						final List<SeedProduction> productionList = new ArrayList<>();
						for (SeedProduction seed : _productionNext.get(castleId))
						{
							productionList.add(new SeedProduction(seed.getId(), seed.getStartAmount(), seed.getPrice(), seed.getStartAmount()));
						}
						
						_productionNext.put(castleId, productionList);
						
						final List<CropProcure> procureList = new ArrayList<>();
						for (CropProcure crop : _procureNext.get(castleId))
						{
							procureList.add(new CropProcure(crop.getId(), crop.getStartAmount(), crop.getReward(), crop.getStartAmount(), crop.getPrice()));
						}
						
						_procureNext.put(castleId, procureList);
					}
				}
				
				break;
			}
			case MAINTENANCE:
			{
				// Notify clan leaders of the manor mode change.
				for (Castle castle : CastleManager.getInstance().getCastles())
				{
					final Clan owner = castle.getOwner();
					if (owner != null)
					{
						final ClanMember clanLeader = owner.getLeader();
						if ((clanLeader != null) && clanLeader.isOnline())
						{
							clanLeader.getPlayer().sendPacket(SystemMessageId.THE_MANOR_INFORMATION_HAS_BEEN_UPDATED);
						}
					}
				}
				
				// Transition to modifiable mode.
				_mode = ManorMode.MODIFIABLE;
				break;
			}
			case MODIFIABLE:
			{
				// Transition to approved mode.
				_mode = ManorMode.APPROVED;
				
				// Validate each castle's funds and warehouse capacity.
				for (Castle castle : CastleManager.getInstance().getCastles())
				{
					final Clan owner = castle.getOwner();
					if (owner == null)
					{
						continue;
					}
					
					final int castleId = castle.getResidenceId();
					final ItemContainer cwh = owner.getWarehouse();
					
					// Calculate the necessary slots in the warehouse for new crops.
					final Set<Integer> newMatureItems = new HashSet<>();
					for (CropProcure crop : _procureNext.get(castleId))
					{
						final Seed seed = getSeedByCrop(crop.getId(), castleId);
						if ((crop.getStartAmount() > 0) && (seed != null) && (cwh.getItemByItemId(seed.getMatureId()) == null))
						{
							newMatureItems.add(seed.getMatureId());
						}
					}
					
					final long manorCost = getManorCost(castleId, true);
					
					// Check if there's enough capacity and funds.
					if (!cwh.validateCapacity(newMatureItems.size()) || (manorCost >= UNAFFORDABLE) || !updateSettlementTreasury(castle, -manorCost))
					{
						// Clear next period data if insufficient resources.
						_productionNext.put(castleId, Collections.emptyList());
						_procureNext.put(castleId, Collections.emptyList());
						
						// Notify clan leader.
						final ClanMember clanLeader = owner.getLeader();
						if ((clanLeader != null) && clanLeader.isOnline())
						{
							clanLeader.getPlayer().sendPacket(SystemMessageId.THE_AMOUNT_IS_NOT_SUFFICIENT_AND_SO_THE_MANOR_IS_NOT_IN_OPERATION);
						}
					}
				}
				
				break;
			}
			case DISABLED:
			{
				// Do nothing if disabled.
				return;
			}
		}
	}
	
	private void reconcileIfDue()
	{
		if ((_nextModeChange != 0) && (_clock.millis() >= _nextModeChange))
		{
			changeMode();
		}
	}

	/**
	 * Run an ordinary buy or procurement while holding the same gate as the period change.
	 * The caller resolves the current plan and completes payment and quota changes inside this action.
	 * @param action the trade, including validation
	 * @return whether the manor was accepting trades
	 */
	public synchronized boolean withCurrentTrade(Runnable action)
	{
		reconcileIfDue();
		if ((_mode != ManorMode.APPROVED) && (_mode != ManorMode.MODIFIABLE))
		{
			return false;
		}

		action.run();
		return true;
	}

	public synchronized void setNextSeedProduction(List<SeedProduction> list, int castleId)
	{
		reconcileIfDue();
		if (_mode != ManorMode.MODIFIABLE)
		{
			return;
		}

		// Save actions to the database if configured to do so.
		if (GeneralConfig.ALT_MANOR_SAVE_ALL_ACTIONS)
		{
			try (Connection con = DatabaseFactory.getConnection())
			{
				con.setAutoCommit(false);
				boolean commitAttempted = false;
				try
				{
					try (PreparedStatement deleteStmt = con.prepareStatement("DELETE FROM castle_manor_production WHERE castle_id = ? AND next_period = 1");
						PreparedStatement insertStmt = con.prepareStatement(INSERT_PRODUCT))
					{
						// Delete existing production data for the next period.
						deleteStmt.setInt(1, castleId);
						deleteStmt.executeUpdate();

						// Insert new production data if list is not empty.
						for (SeedProduction sp : list)
						{
							insertStmt.setInt(1, castleId);
							insertStmt.setInt(2, sp.getId());
							insertStmt.setLong(3, sp.getAmount());
							insertStmt.setLong(4, sp.getStartAmount());
							insertStmt.setLong(5, sp.getPrice());
							insertStmt.setBoolean(6, true);
							insertStmt.addBatch();
						}

						// Execute batch insert for new production data.
						if (!list.isEmpty())
						{
							insertStmt.executeBatch();
						}
					}
					commitAttempted = true;
					con.commit();
				}
				catch (SQLException | RuntimeException e)
				{
					if (!rollbackDraft(con, e) || commitAttempted)
					{
						holdUncertainDraft();
					}
					throw e;
				}

				_productionNext.put(castleId, list);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.SEVERE, getClass().getSimpleName() + ": Unable to store manor data!", e);
			}
			return;
		}

		_productionNext.put(castleId, list);
	}
	
	public synchronized void setNextCropProcure(List<CropProcure> list, int castleId)
	{
		reconcileIfDue();
		if (_mode != ManorMode.MODIFIABLE)
		{
			return;
		}

		// Save actions to the database if configured to do so.
		if (GeneralConfig.ALT_MANOR_SAVE_ALL_ACTIONS)
		{
			try (Connection con = DatabaseFactory.getConnection())
			{
				con.setAutoCommit(false);
				boolean commitAttempted = false;
				try
				{
					try (PreparedStatement deleteStmt = con.prepareStatement("DELETE FROM castle_manor_procure WHERE castle_id = ? AND next_period = 1");
						PreparedStatement insertStmt = con.prepareStatement(INSERT_CROP))
					{
						// Delete existing procure data for the next period.
						deleteStmt.setInt(1, castleId);
						deleteStmt.executeUpdate();

						// Insert new procure data if list is not empty.
						for (CropProcure cp : list)
						{
							insertStmt.setInt(1, castleId);
							insertStmt.setInt(2, cp.getId());
							insertStmt.setLong(3, cp.getAmount());
							insertStmt.setLong(4, cp.getStartAmount());
							insertStmt.setLong(5, cp.getPrice());
							insertStmt.setInt(6, cp.getReward());
							insertStmt.setBoolean(7, true);
							insertStmt.addBatch();
						}

						// Execute batch insert for new procure data.
						if (!list.isEmpty())
						{
							insertStmt.executeBatch();
						}
					}
					commitAttempted = true;
					con.commit();
				}
				catch (SQLException | RuntimeException e)
				{
					if (!rollbackDraft(con, e) || commitAttempted)
					{
						holdUncertainDraft();
					}
					throw e;
				}

				_procureNext.put(castleId, list);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.SEVERE, getClass().getSimpleName() + ": Unable to store manor data!", e);
			}
			return;
		}

		_procureNext.put(castleId, list);
	}
	
	private static boolean rollbackDraft(Connection con, Exception cause)
	{
		try
		{
			con.rollback();
			return true;
		}
		catch (SQLException rollbackError)
		{
			cause.addSuppressed(rollbackError);
			return false;
		}
	}

	private void holdUncertainDraft()
	{
		// Do not overwrite or promote a draft whose durable state is unknown.
		_draftWriteUncertain = true;
		_mode = ManorMode.MAINTENANCE;
		_nextModeChange = 0;
		if (_clockTask != null)
		{
			_clockTask.cancel(false);
			_clockTask = null;
		}
		LOGGER.warning(getClass().getSimpleName() + ": Manor draft write outcome is unknown. Restart to reload the durable state after checking the database.");
	}

	public synchronized void updateCurrentProduction(int castleId, Collection<SeedProduction> items)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("UPDATE castle_manor_production SET amount = ? WHERE castle_id = ? AND seed_id = ? AND next_period = 0"))
		{
			for (SeedProduction sp : items)
			{
				ps.setLong(1, sp.getAmount());
				ps.setInt(2, castleId);
				ps.setInt(3, sp.getId());
				ps.addBatch();
			}
			
			ps.executeBatch();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.INFO, getClass().getSimpleName() + ": Unable to update current production data!", e);
		}
	}
	
	public synchronized void updateCurrentProcure(Map<Integer, List<CropProcure>> updatesByManor)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("UPDATE castle_manor_procure SET amount = ? WHERE castle_id = ? AND crop_id = ? AND next_period = 0"))
		{
			for (Entry<Integer, List<CropProcure>> entry : updatesByManor.entrySet())
			{
				for (CropProcure cp : entry.getValue())
				{
					ps.setLong(1, cp.getAmount());
					ps.setInt(2, entry.getKey());
					ps.setInt(3, cp.getId());
					ps.addBatch();
				}
			}
			
			ps.executeBatch();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.INFO, getClass().getSimpleName() + ": Unable to update current procure data!", e);
		}
	}
	
	public List<SeedProduction> getSeedProduction(int castleId, boolean nextPeriod)
	{
		return nextPeriod ? _productionNext.get(castleId) : _production.get(castleId);
	}
	
	public SeedProduction getSeedProduct(int castleId, int seedId, boolean nextPeriod)
	{
		for (SeedProduction sp : getSeedProduction(castleId, nextPeriod))
		{
			if (sp.getId() == seedId)
			{
				return sp;
			}
		}
		
		return null;
	}
	
	public List<CropProcure> getCropProcure(int castleId, boolean nextPeriod)
	{
		return nextPeriod ? _procureNext.get(castleId) : _procure.get(castleId);
	}
	
	public CropProcure getCropProcure(int castleId, int cropId, boolean nextPeriod)
	{
		for (CropProcure cp : getCropProcure(castleId, nextPeriod))
		{
			if (cp.getId() == cropId)
			{
				return cp;
			}
		}
		
		return null;
	}
	
	public long getManorCost(int castleId, boolean nextPeriod)
	{
		final List<CropProcure> procureList = getCropProcure(castleId, nextPeriod);
		final List<SeedProduction> productionList = getSeedProduction(castleId, nextPeriod);
		long totalCost = 0;
		
		for (SeedProduction seed : productionList)
		{
			final Seed data = getSeed(seed.getId());
			if ((data == null) || (data.getSeedReferencePrice() < 0) || (seed.getStartAmount() < 0))
			{
				return UNAFFORDABLE;
			}
			totalCost = Math.min(UNAFFORDABLE, totalCost + ((long) data.getSeedReferencePrice() * seed.getStartAmount()));
		}
		
		for (CropProcure crop : procureList)
		{
			if ((crop.getPrice() < 0) || (crop.getStartAmount() < 0))
			{
				return UNAFFORDABLE;
			}
			totalCost = Math.min(UNAFFORDABLE, totalCost + ((long) crop.getPrice() * crop.getStartAmount()));
		}
		
		return totalCost;
	}
	
	public synchronized boolean storeMe()
	{
		return _ready && !_draftWriteUncertain && (_pendingStep == 0) && saveSnapshot(false);
	}

	private boolean saveSnapshot(boolean updateCycle)
	{
		try (Connection con = DatabaseFactory.getConnection())
		{
			con.setAutoCommit(false);
			try
			{
				storeSnapshot(con);
				if (updateCycle)
				{
					writeCycle(con, 0);
				}
				con.commit();
				return true;
			}
			catch (SQLException e)
			{
				con.rollback();
				throw e;
			}
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.SEVERE, getClass().getSimpleName() + ": Unable to store manor data!", e);
			return false;
		}
	}

	private void storeSnapshot(Connection con) throws SQLException
	{
		try (PreparedStatement deleteProductionStmt = con.prepareStatement("DELETE FROM castle_manor_production");
			PreparedStatement insertProductionStmt = con.prepareStatement(INSERT_PRODUCT);
			PreparedStatement deleteProcureStmt = con.prepareStatement("DELETE FROM castle_manor_procure");
			PreparedStatement insertProcureStmt = con.prepareStatement(INSERT_CROP))
		{
			// Delete old production data.
			deleteProductionStmt.executeUpdate();
			
			// Insert current production data.
			for (Entry<Integer, List<SeedProduction>> entry : _production.entrySet())
			{
				for (SeedProduction sp : entry.getValue())
				{
					insertProductionStmt.setInt(1, entry.getKey());
					insertProductionStmt.setInt(2, sp.getId());
					insertProductionStmt.setLong(3, sp.getAmount());
					insertProductionStmt.setLong(4, sp.getStartAmount());
					insertProductionStmt.setLong(5, sp.getPrice());
					insertProductionStmt.setBoolean(6, false);
					insertProductionStmt.addBatch();
				}
			}
			
			// Insert next period production data.
			for (Entry<Integer, List<SeedProduction>> entry : _productionNext.entrySet())
			{
				for (SeedProduction sp : entry.getValue())
				{
					insertProductionStmt.setInt(1, entry.getKey());
					insertProductionStmt.setInt(2, sp.getId());
					insertProductionStmt.setLong(3, sp.getAmount());
					insertProductionStmt.setLong(4, sp.getStartAmount());
					insertProductionStmt.setLong(5, sp.getPrice());
					insertProductionStmt.setBoolean(6, true);
					insertProductionStmt.addBatch();
				}
			}
			
			// Execute batch insert for production data.
			insertProductionStmt.executeBatch();
			
			// Delete old procure data.
			deleteProcureStmt.executeUpdate();
			
			// Insert current procure data.
			for (Entry<Integer, List<CropProcure>> entry : _procure.entrySet())
			{
				for (CropProcure cp : entry.getValue())
				{
					insertProcureStmt.setInt(1, entry.getKey());
					insertProcureStmt.setInt(2, cp.getId());
					insertProcureStmt.setLong(3, cp.getAmount());
					insertProcureStmt.setLong(4, cp.getStartAmount());
					insertProcureStmt.setLong(5, cp.getPrice());
					insertProcureStmt.setInt(6, cp.getReward());
					insertProcureStmt.setBoolean(7, false);
					insertProcureStmt.addBatch();
				}
			}
			
			// Insert next period procure data.
			for (Entry<Integer, List<CropProcure>> entry : _procureNext.entrySet())
			{
				for (CropProcure cp : entry.getValue())
				{
					insertProcureStmt.setInt(1, entry.getKey());
					insertProcureStmt.setInt(2, cp.getId());
					insertProcureStmt.setLong(3, cp.getAmount());
					insertProcureStmt.setLong(4, cp.getStartAmount());
					insertProcureStmt.setLong(5, cp.getPrice());
					insertProcureStmt.setInt(6, cp.getReward());
					insertProcureStmt.setBoolean(7, true);
					insertProcureStmt.addBatch();
				}
			}
			
			// Execute batch insert for procure data.
			insertProcureStmt.executeBatch();
			
		}
	}

	public synchronized void resetManorData(int castleId)
	{
		if (!GeneralConfig.ALLOW_MANOR)
		{
			return;
		}
		if (_draftWriteUncertain)
		{
			LOGGER.warning(getClass().getSimpleName() + ": Skipped resetting the manor draft for castle " + castleId + " until the stored state can be checked.");
			return;
		}
		
		// Clear existing production and procurement data for the specified castle.
		_procure.put(castleId, Collections.emptyList());
		_procureNext.put(castleId, Collections.emptyList());
		_production.put(castleId, Collections.emptyList());
		_productionNext.put(castleId, Collections.emptyList());
		
		// Save changes to the database if configured to do so.
		if (GeneralConfig.ALT_MANOR_SAVE_ALL_ACTIONS)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement deleteProductionStmt = con.prepareStatement("DELETE FROM castle_manor_production WHERE castle_id = ?");
				PreparedStatement deleteProcureStmt = con.prepareStatement("DELETE FROM castle_manor_procure WHERE castle_id = ?"))
			{
				// Delete seed production data.
				deleteProductionStmt.setInt(1, castleId);
				deleteProductionStmt.executeUpdate();
				
				// Delete procurement data.
				deleteProcureStmt.setInt(1, castleId);
				deleteProcureStmt.executeUpdate();
			}
			catch (Exception e)
			{
				LOGGER.log(Level.SEVERE, getClass().getSimpleName() + ": Unable to store manor data!", e);
			}
		}
	}
	
	public boolean isUnderMaintenance()
	{
		return _mode == ManorMode.MAINTENANCE;
	}
	
	public boolean isManorApproved()
	{
		return _mode == ManorMode.APPROVED;
	}
	
	public boolean isModifiablePeriod()
	{
		return _mode == ManorMode.MODIFIABLE;
	}
	
	public String getCurrentModeName()
	{
		return _mode.toString();
	}
	
	public String getNextModeChange()
	{
		if (_nextModeChange == 0)
		{
			return "Disabled";
		}
		
		return DATE_FORMAT.format(Instant.ofEpochMilli(_nextModeChange).atZone(ZoneId.systemDefault()));
	}
	
	public List<Seed> getCrops()
	{
		final List<Seed> seeds = new ArrayList<>();
		final List<Integer> cropIds = new ArrayList<>();
		for (Seed seed : _seeds.values())
		{
			if (!cropIds.contains(seed.getCropId()))
			{
				seeds.add(seed);
				cropIds.add(seed.getCropId());
			}
		}
		
		cropIds.clear();
		return seeds;
	}
	
	public Set<Seed> getSeedsForCastle(int castleId)
	{
		Set<Seed> result = new HashSet<>();
		for (Seed seed : _seeds.values())
		{
			if (seed.getCastleId() == castleId)
			{
				result.add(seed);
			}
		}
		
		return result;
	}
	
	public Set<Integer> getSeedIds()
	{
		return _seeds.keySet();
	}
	
	public Set<Integer> getCropIds()
	{
		final Set<Integer> result = new HashSet<>();
		for (Seed seed : _seeds.values())
		{
			result.add(seed.getCropId());
		}
		
		return result;
	}
	
	public Seed getSeed(int seedId)
	{
		return _seeds.get(seedId);
	}
	
	public Seed getSeedByCrop(int cropId, int castleId)
	{
		for (Seed seed : getSeedsForCastle(castleId))
		{
			if (seed.getCropId() == cropId)
			{
				return seed;
			}
		}
		
		return null;
	}
	
	public Seed getSeedByCrop(int cropId)
	{
		for (Seed seed : _seeds.values())
		{
			if (seed.getCropId() == cropId)
			{
				return seed;
			}
		}
		
		return null;
	}
	
	public static CastleManorManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final CastleManorManager INSTANCE = new CastleManorManager();
	}
}
