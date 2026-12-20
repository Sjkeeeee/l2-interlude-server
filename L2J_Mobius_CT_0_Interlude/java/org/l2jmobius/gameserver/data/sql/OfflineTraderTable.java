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
package org.l2jmobius.gameserver.data.sql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Calendar;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.custom.DualboxCheckConfig;
import org.l2jmobius.gameserver.config.custom.OfflineTradeConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.data.holders.SellBuffHolder;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.JailZone;
import org.l2jmobius.gameserver.entity.zone.type.NoStoreZone;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.AntiFeedManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.olympiad.Olympiad;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.serverpackets.LeaveWorld;

public class OfflineTraderTable
{
	private static final Logger LOGGER = Logger.getLogger(OfflineTraderTable.class.getName());
	private static final Logger LOGGER_ACCOUNTING = Logger.getLogger("accounting");
	
	// SQL DEFINITIONS
	private static final String SAVE_OFFLINE_STATUS = "INSERT INTO character_offline_trade (`charId`,`time`,`type`,`title`) VALUES (?,?,?,?)";
	private static final String SAVE_ITEMS = "INSERT INTO character_offline_trade_items (`charId`,`item`,`count`,`price`) VALUES (?,?,?,?)";
	private static final String CLEAR_OFFLINE_TABLE = "DELETE FROM character_offline_trade";
	private static final String CLEAR_OFFLINE_TABLE_PLAYER = "DELETE FROM character_offline_trade WHERE `charId`=?";
	private static final String CLEAR_OFFLINE_TABLE_ITEMS = "DELETE FROM character_offline_trade_items";
	private static final String CLEAR_OFFLINE_TABLE_ITEMS_PLAYER = "DELETE FROM character_offline_trade_items WHERE `charId`=?";
	private static final String LOAD_OFFLINE_STATUS = "SELECT t.*, c.x AS restore_x, c.y AS restore_y, c.z AS restore_z FROM character_offline_trade t JOIN characters c ON c.charId=t.charId";
	private static final String LOAD_OFFLINE_ITEMS = "SELECT * FROM character_offline_trade_items WHERE `charId`=?";
	
	protected OfflineTraderTable()
	{
	}
	
	/**
	 * Replace one stopped-server store snapshot as a single database operation.
	 * An incomplete write must not erase the last durable snapshot.
	 */
	public boolean storeOffliners()
	{
		Connection connection = null;
		boolean begun = false;
		boolean commitAttempted = false;
		boolean discarded = false;
		try
		{
			connection = DatabaseFactory.getConnection();
			if ((connection == null) || !connection.getAutoCommit())
			{
				throw new SQLException("Offline shops require a fresh database connection.");
			}
			try (Statement tableCheck = connection.createStatement();
				ResultSet tables = tableCheck.executeQuery("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN ('character_offline_trade','character_offline_trade_items') AND ENGINE='InnoDB'"))
			{
				if (!tables.next() || (tables.getInt(1) != 2))
				{
					throw new SQLException("Offline shop snapshot requires two InnoDB tables.");
				}
			}
			connection.setAutoCommit(false);
			begun = true;
			writeOfflineSnapshot(connection);
			commitAttempted = true;
			connection.commit();
			LOGGER.info(getClass().getSimpleName() + ": Offline traders stored.");
			return true;
		}
		catch (Exception problem)
		{
			boolean uncertain = (connection != null) && (!begun || commitAttempted);
			if (begun)
			{
				try
				{
					connection.rollback();
				}
				catch (Exception rollbackError)
				{
					uncertain = true;
					problem.addSuppressed(rollbackError);
				}
			}
			if (uncertain)
			{
				try
				{
					DatabaseFactory.discardConnection(connection);
					discarded = true;
				}
				catch (RuntimeException discardError)
				{
					problem.addSuppressed(discardError);
				}
			}
			LOGGER.log(Level.WARNING, uncertain ? "Offline shop snapshot outcome could not be confirmed." : "Offline shop snapshot was not replaced.", problem);
			return false;
		}
		finally
		{
			if ((connection != null) && !discarded)
			{
				try
				{
					connection.close();
				}
				catch (SQLException closeError)
				{
					LOGGER.log(Level.WARNING, "Could not return offline shop snapshot connection.", closeError);
				}
			}
		}
	}

	private void writeOfflineSnapshot(Connection con) throws java.sql.SQLException
	{
		try (PreparedStatement stm1 = con.prepareStatement(CLEAR_OFFLINE_TABLE);
			PreparedStatement stm2 = con.prepareStatement(CLEAR_OFFLINE_TABLE_ITEMS);
			PreparedStatement stm3 = con.prepareStatement(SAVE_OFFLINE_STATUS);
			PreparedStatement stmItems = con.prepareStatement(SAVE_ITEMS))
		{
			// Per-player updates already acquire item-table locks before status-table locks.
			stm2.execute();
			stm1.execute();
			for (Player pc : World.getPlayers())
			{
				try
				{
					if (pc.isInStoreMode() && ((pc.getClient() == null) || pc.getClient().isDetached()) && !PhantomManager.isPhantom(pc))
					{
						stm3.setInt(1, pc.getObjectId()); // Char Id
						stm3.setLong(2, pc.getOfflineStartTime());
						stm3.setInt(3, pc.isSellingBuffs() ? PrivateStoreType.SELL_BUFFS.getId() : pc.getPrivateStoreType().getId()); // store type
						String title = null;
						
						switch (pc.getPrivateStoreType())
						{
							case BUY:
							{
								if (!OfflineTradeConfig.OFFLINE_TRADE_ENABLE)
								{
									continue;
								}
								
								title = pc.getBuyList().getTitle();
								for (TradeItem i : pc.getBuyList().getItems())
								{
									stmItems.setInt(1, pc.getObjectId());
									stmItems.setInt(2, i.getItem().getId());
									stmItems.setInt(3, i.getCount());
									stmItems.setInt(4, i.getPrice());
									stmItems.executeUpdate();
									stmItems.clearParameters();
								}
								break;
							}
							case SELL:
							case PACKAGE_SELL:
							{
								if (!OfflineTradeConfig.OFFLINE_TRADE_ENABLE)
								{
									continue;
								}
								
								title = pc.getSellList().getTitle();
								if (pc.isSellingBuffs())
								{
									for (SellBuffHolder holder : pc.getSellingBuffs())
									{
										stmItems.setInt(1, pc.getObjectId());
										stmItems.setInt(2, holder.getSkillId());
										stmItems.setInt(3, 0);
										stmItems.setInt(4, holder.getPrice());
										stmItems.executeUpdate();
										stmItems.clearParameters();
									}
								}
								else
								{
									for (TradeItem i : pc.getSellList().getItems())
									{
										stmItems.setInt(1, pc.getObjectId());
										stmItems.setInt(2, i.getObjectId());
										stmItems.setInt(3, i.getCount());
										stmItems.setInt(4, i.getPrice());
										stmItems.executeUpdate();
										stmItems.clearParameters();
									}
								}
								break;
							}
							case MANUFACTURE:
							{
								if (!OfflineTradeConfig.OFFLINE_CRAFT_ENABLE)
								{
									continue;
								}
								
								title = pc.getStoreName();
								for (ManufactureItem i : pc.getManufactureItems().values())
								{
									stmItems.setInt(1, pc.getObjectId());
									stmItems.setInt(2, i.getRecipeId());
									stmItems.setInt(3, 0);
									stmItems.setInt(4, i.getCost());
									stmItems.executeUpdate();
									stmItems.clearParameters();
								}
								break;
							}
						}
						
						stm3.setString(4, title);
						stm3.executeUpdate();
						stm3.clearParameters();
					}
				}
				catch (Exception e)
				{
					throw new SQLException("Could not save offline shop for character " + pc.getObjectId() + ".", e);
				}
			}
		}
	}

	public void restoreOfflineTraders()
	{
		LOGGER.info(getClass().getSimpleName() + ": Loading offline traders...");
		int nTraders = 0;
		try (Connection con = DatabaseFactory.getConnection();
			Statement stm = con.createStatement();
			ResultSet rs = stm.executeQuery(LOAD_OFFLINE_STATUS))
		{
			while (rs.next())
			{
				final long time = rs.getLong("time");
				if (OfflineTradeConfig.OFFLINE_MAX_DAYS > 0)
				{
					final Calendar cal = Calendar.getInstance();
					cal.setTimeInMillis(time);
					cal.add(Calendar.DAY_OF_YEAR, OfflineTradeConfig.OFFLINE_MAX_DAYS);
					if (cal.getTimeInMillis() <= System.currentTimeMillis())
					{
						continue;
					}
				}
				
				final int typeId = rs.getInt("type");
				boolean isSellBuff = false;
				if (typeId == PrivateStoreType.SELL_BUFFS.getId())
				{
					isSellBuff = true;
				}
				
				final PrivateStoreType type = isSellBuff ? PrivateStoreType.PACKAGE_SELL : PrivateStoreType.findById(typeId);
				if (type == null)
				{
					LOGGER.warning(getClass().getSimpleName() + ": PrivateStoreType with id " + rs.getInt("type") + " could not be found.");
					continue;
				}
				
				if (type == PrivateStoreType.NONE)
				{
					continue;
				}
				
				final int objectId = rs.getInt("charId");
				if (!isRestoreStoreLocationAllowed(rs))
				{
					LOGGER.info(getClass().getSimpleName() + ": Offline trader " + objectId + " skipped: current zone does not allow a private store.");
					continue;
				}

				Player player = null;
				
				try
				{
					player = Player.load(objectId);
					player.setOnlineStatus(true, false);
					player.setOfflineStartTime(time);
					
					if (isSellBuff)
					{
						player.setSellingBuffs(true);
					}
					
					player.spawnMe(player.getX(), player.getY(), player.getZ());
					try (PreparedStatement stmItems = con.prepareStatement(LOAD_OFFLINE_ITEMS))
					{
						stmItems.setInt(1, player.getObjectId());
						try (ResultSet items = stmItems.executeQuery())
						{
							switch (type)
							{
								case BUY:
								{
									while (items.next())
									{
										if (player.getBuyList().addItemByItemId(items.getInt(2), items.getInt(3), items.getInt(4)) == null)
										{
											continue;
											// throw new NullPointerException();
										}
									}
									
									player.getBuyList().setTitle(rs.getString("title"));
									break;
								}
								case SELL:
								case PACKAGE_SELL:
								{
									if (player.isSellingBuffs())
									{
										while (items.next())
										{
											player.getSellingBuffs().add(new SellBuffHolder(items.getInt("item"), items.getInt("price")));
										}
									}
									else
									{
										while (items.next())
										{
											if (player.getSellList().addItem(items.getInt(2), items.getInt(3), items.getInt(4)) == null)
											{
												continue;
												// throw new NullPointerException();
											}
										}
									}
									
									player.getSellList().setTitle(rs.getString("title"));
									player.getSellList().setPackaged(type == PrivateStoreType.PACKAGE_SELL);
									break;
								}
								case MANUFACTURE:
								{
									while (items.next())
									{
										player.getManufactureItems().put(items.getInt(2), new ManufactureItem(items.getInt(2), items.getInt(4)));
									}
									
									player.setStoreName(rs.getString("title"));
									break;
								}
							}
						}
					}
					
					player.sitDown();
					if (OfflineTradeConfig.OFFLINE_SET_NAME_COLOR)
					{
						player.getAppearance().setNameColor(OfflineTradeConfig.OFFLINE_NAME_COLOR);
					}
					
					player.setPrivateStoreType(type);
					player.setOnlineStatus(true, true);
					player.restoreEffects();
					if (!OfflineTradeConfig.OFFLINE_ABNORMAL_EFFECTS.isEmpty())
					{
						player.startAbnormalVisualEffect(false, OfflineTradeConfig.OFFLINE_ABNORMAL_EFFECTS.get(Rnd.get(OfflineTradeConfig.OFFLINE_ABNORMAL_EFFECTS.size())));
					}
					
					player.broadcastUserInfo();
					nTraders++;
				}
				catch (Exception e)
				{
					LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Error loading trader: " + player, e);
					if (player != null)
					{
						Disconnection.of(player).storeAndDeleteWith(LeaveWorld.STATIC_PACKET);
					}
				}
			}
			
			World.OFFLINE_TRADE_COUNT = nTraders;
			LOGGER.info(getClass().getSimpleName() + ": Loaded " + nTraders + " offline traders.");
			
			if (!OfflineTradeConfig.STORE_OFFLINE_TRADE_IN_REALTIME)
			{
				try (Statement stm1 = con.createStatement())
				{
					stm1.execute(CLEAR_OFFLINE_TABLE);
					stm1.execute(CLEAR_OFFLINE_TABLE_ITEMS);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Error while loading offline traders: ", e);
		}
	}
	
	// Check before Player.load, which starts autosave and marks the loaded character online.
	private static boolean isRestoreStoreLocationAllowed(ResultSet row) throws SQLException
	{
		final int x = row.getInt("restore_x");
		if (row.wasNull())
		{
			return false;
		}

		final int y = row.getInt("restore_y");
		if (row.wasNull())
		{
			return false;
		}

		final int persistedZ = row.getInt("restore_z");
		if (row.wasNull())
		{
			return false;
		}

		// Match Player.restore: evaluate current zones at the geodata-adjusted spawn height.
		final int z = GeoEngine.getInstance().getHeight(x, y, persistedZ);
		return ZoneManager.getInstance().getZones(x, y, z).stream().noneMatch(zone -> (zone instanceof NoStoreZone) || ((zone instanceof PeaceZone) && !zone.getAllowStore()) || ((zone instanceof JailZone) && GeneralConfig.JAIL_DISABLE_TRANSACTION));
	}

	public synchronized void onTransaction(Player trader, boolean finished, boolean firstCall)
	{
		// Phantom players run their stores themselves: never saved as offline traders.
		if (PhantomManager.isPhantom(trader))
		{
			return;
		}
		
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement stm1 = con.prepareStatement(CLEAR_OFFLINE_TABLE_ITEMS_PLAYER);
			PreparedStatement stm2 = con.prepareStatement(CLEAR_OFFLINE_TABLE_PLAYER);
			PreparedStatement stm3 = con.prepareStatement(SAVE_ITEMS);
			PreparedStatement stm4 = con.prepareStatement(SAVE_OFFLINE_STATUS))
		{
			String title = null;
			stm1.setInt(1, trader.getObjectId()); // Char Id
			stm1.execute();
			
			// Trade is done - clear info.
			if (finished)
			{
				stm2.setInt(1, trader.getObjectId()); // Char Id
				stm2.execute();
			}
			else
			{
				try
				{
					if ((trader.getClient() == null) || trader.getClient().isDetached())
					{
						switch (trader.getPrivateStoreType())
						{
							case BUY:
							{
								if (firstCall)
								{
									title = trader.getBuyList().getTitle();
								}
								
								for (TradeItem i : trader.getBuyList().getItems())
								{
									stm3.setInt(1, trader.getObjectId());
									stm3.setInt(2, i.getItem().getId());
									stm3.setInt(3, i.getCount());
									stm3.setInt(4, i.getPrice());
									stm3.executeUpdate();
									stm3.clearParameters();
								}
								break;
							}
							case SELL:
							case PACKAGE_SELL:
							{
								if (firstCall)
								{
									title = trader.getSellList().getTitle();
								}
								
								if (trader.isSellingBuffs())
								{
									for (SellBuffHolder holder : trader.getSellingBuffs())
									{
										stm3.setInt(1, trader.getObjectId());
										stm3.setInt(2, holder.getSkillId());
										stm3.setInt(3, 0);
										stm3.setInt(4, holder.getPrice());
										stm3.executeUpdate();
										stm3.clearParameters();
									}
								}
								else
								{
									for (TradeItem i : trader.getSellList().getItems())
									{
										stm3.setInt(1, trader.getObjectId());
										stm3.setInt(2, i.getObjectId());
										stm3.setInt(3, i.getCount());
										stm3.setInt(4, i.getPrice());
										stm3.executeUpdate();
										stm3.clearParameters();
									}
								}
								break;
							}
							case MANUFACTURE:
							{
								if (firstCall)
								{
									title = trader.getStoreName();
								}
								
								for (ManufactureItem i : trader.getManufactureItems().values())
								{
									stm3.setInt(1, trader.getObjectId());
									stm3.setInt(2, i.getRecipeId());
									stm3.setInt(3, 0);
									stm3.setInt(4, i.getCost());
									stm3.executeUpdate();
									stm3.clearParameters();
								}
								break;
							}
						}
						
						if (firstCall)
						{
							stm4.setInt(1, trader.getObjectId()); // Char Id
							stm4.setLong(2, trader.getOfflineStartTime());
							stm4.setInt(3, trader.isSellingBuffs() ? PrivateStoreType.SELL_BUFFS.getId() : trader.getPrivateStoreType().getId()); // store type
							stm4.setString(4, title);
							stm4.executeUpdate();
							stm4.clearParameters();
						}
					}
				}
				catch (Exception e)
				{
					LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Error while saving offline trader: " + trader.getObjectId() + " " + e, e);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Error while saving offline traders: " + e, e);
		}
	}
	
	public synchronized void removeTrader(int traderObjId)
	{
		World.OFFLINE_TRADE_COUNT--;
		
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement stm1 = con.prepareStatement(CLEAR_OFFLINE_TABLE_ITEMS_PLAYER);
			PreparedStatement stm2 = con.prepareStatement(CLEAR_OFFLINE_TABLE_PLAYER))
		{
			stm1.setInt(1, traderObjId);
			stm1.execute();
			
			stm2.setInt(1, traderObjId);
			stm2.execute();
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": Error while removing offline trader: " + traderObjId + " " + e, e);
		}
	}
	
	/**
	 * Check whether player is able to enter offline mode.
	 * @param player the player to be check.
	 * @return {@code true} if the player is allowed to remain as off-line shop.
	 */
	private boolean offlineMode(Player player)
	{
		if ((player == null) || player.isInOlympiadMode() || player.isRegisteredOnEvent() || player.isJailed() || (player.getVehicle() != null))
		{
			return false;
		}
		
		boolean canSetShop = false;
		switch (player.getPrivateStoreType())
		{
			case SELL:
			case PACKAGE_SELL:
			case BUY:
			{
				canSetShop = OfflineTradeConfig.OFFLINE_TRADE_ENABLE;
				break;
			}
			case MANUFACTURE:
			{
				canSetShop = OfflineTradeConfig.OFFLINE_TRADE_ENABLE;
				break;
			}
			default:
			{
				canSetShop = OfflineTradeConfig.OFFLINE_CRAFT_ENABLE && player.isCrafting();
				break;
			}
		}
		
		if (OfflineTradeConfig.OFFLINE_MODE_IN_PEACE_ZONE && !player.isInsideZone(ZoneId.PEACE))
		{
			canSetShop = false;
		}
		
		// Check whether client is null or player is already in offline mode.
		final GameClient client = player.getClient();
		if ((client == null) || client.isDetached())
		{
			return false;
		}
		
		return canSetShop;
	}
	
	/**
	 * Manages the disconnection process of offline traders.
	 * @param player
	 * @return {@code true} when player entered offline mode, otherwise {@code false}
	 */
	public boolean enteredOfflineMode(Player player)
	{
		if (!offlineMode(player))
		{
			return false;
		}
		
		World.OFFLINE_TRADE_COUNT++;
		
		final GameClient client = player.getClient();
		client.close(LeaveWorld.STATIC_PACKET);
		if (!DualboxCheckConfig.DUALBOX_COUNT_OFFLINE_TRADERS)
		{
			AntiFeedManager.getInstance().onDisconnect(client);
		}
		
		client.setDetached(true);
		
		player.leaveParty();
		Olympiad.getInstance().unRegisterNoble(player);
		
		// If the Player has Pet, unsummon it.
		Summon pet = player.getSummon();
		if (pet != null)
		{
			pet.setRestoreSummon(true);
			pet.unSummon(player);
			pet = player.getSummon();
			
			// Dead pet wasn't unsummoned, broadcast npcinfo changes (pet will be without owner name - means owner offline).
			if (pet != null)
			{
				pet.broadcastNpcInfo(0);
			}
		}
		
		if (OfflineTradeConfig.OFFLINE_SET_NAME_COLOR)
		{
			player.getAppearance().setNameColor(OfflineTradeConfig.OFFLINE_NAME_COLOR);
			player.broadcastUserInfo();
		}
		
		if (player.getOfflineStartTime() == 0)
		{
			player.setOfflineStartTime(System.currentTimeMillis());
		}
		
		// Store trade on exit, if realtime saving is enabled.
		if (OfflineTradeConfig.STORE_OFFLINE_TRADE_IN_REALTIME)
		{
			onTransaction(player, false, true);
		}
		
		player.storeMe();
		LOGGER_ACCOUNTING.info("Entering offline mode, " + client);
		
		if (!OfflineTradeConfig.OFFLINE_ABNORMAL_EFFECTS.isEmpty())
		{
			player.startAbnormalVisualEffect(true, OfflineTradeConfig.OFFLINE_ABNORMAL_EFFECTS.get(Rnd.get(OfflineTradeConfig.OFFLINE_ABNORMAL_EFFECTS.size())));
		}
		
		return true;
	}
	
	/**
	 * Gets the single instance of OfflineTradersTable.
	 * @return single instance of OfflineTradersTable
	 */
	public static OfflineTraderTable getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final OfflineTraderTable INSTANCE = new OfflineTraderTable();
	}
}
