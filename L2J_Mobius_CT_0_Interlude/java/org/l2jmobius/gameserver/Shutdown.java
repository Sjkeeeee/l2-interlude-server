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
package org.l2jmobius.gameserver;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseBackup;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.AutoPlayConfig;
import org.l2jmobius.gameserver.config.custom.OfflinePlayConfig;
import org.l2jmobius.gameserver.config.custom.OfflineTradeConfig;
import org.l2jmobius.gameserver.data.SchemeBufferTable;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.sql.OfflinePlayTable;
import org.l2jmobius.gameserver.data.sql.OfflineTraderTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.CHSiegeManager;
import org.l2jmobius.gameserver.managers.CastleManorManager;
import org.l2jmobius.gameserver.managers.CursedWeaponsManager;
import org.l2jmobius.gameserver.managers.FishingChampionshipManager;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.GrandBossManager;
import org.l2jmobius.gameserver.managers.ItemsOnGroundManager;
import org.l2jmobius.gameserver.managers.PrecautionaryRestartManager;
import org.l2jmobius.gameserver.managers.RaidBossSpawnManager;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.olympiad.Hero;
import org.l2jmobius.gameserver.mechanics.olympiad.Olympiad;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSignsFestival;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.loginserverpackets.send.ServerStatus;
import org.l2jmobius.gameserver.network.serverpackets.ServerClose;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.taskmanagers.PlayerAutoSaveTaskManager;

/**
 * This class provides the functions for shutting down and restarting the server.<br>
 * It closes all open client connections and saves all data.
 * @version $Revision: 1.2.4.5 $ $Date: 2005/03/27 15:29:09 $
 */
public class Shutdown extends Thread
{
	private static final Logger LOGGER = Logger.getLogger(Shutdown.class.getName());
	
	private static final int SIGTERM = 0;
	private static final int GM_SHUTDOWN = 1;
	private static final int GM_RESTART = 2;
	private static final int ABORT = 3;
	private static final String[] MODE_TEXT =
	{
		"SIGTERM",
		"shutting down",
		"restarting",
		"aborting"
	};
	
	private static Shutdown _counterInstance;
	private static final AtomicBoolean STOPPING = new AtomicBoolean();
	private static final AtomicBoolean SAVE_FAILED = new AtomicBoolean();
	private static final long STOP_WAIT_MILLIS = 5000;
	
	private static volatile int _secondsShut;
	private static volatile int _shutdownMode;
	
	/**
	 * This function starts a shutdown count down (Copied from Function startShutdown())
	 * @param seconds seconds until shutdown
	 */
	private void sendServerQuit(int seconds)
	{
		final SystemMessage sysm = new SystemMessage(SystemMessageId.THE_SERVER_WILL_BE_COMING_DOWN_IN_S1_SECOND_S_PLEASE_FIND_A_SAFE_PLACE_TO_LOG_OUT);
		sysm.addInt(seconds);
		World.broadcastToAllOnlinePlayers(sysm);
	}
	
	/**
	 * Default constructor is only used internal to create the shutdown-hook instance
	 */
	protected Shutdown()
	{
		_secondsShut = -1;
		_shutdownMode = SIGTERM;
	}
	
	/**
	 * This creates a countdown instance of Shutdown.
	 * @param seconds how many seconds until shutdown
	 * @param restart true is the server shall restart after shutdown
	 */
	public Shutdown(int seconds, boolean restart)
	{
		_secondsShut = Math.max(0, seconds);
		_shutdownMode = restart ? GM_RESTART : GM_SHUTDOWN;
	}
	
	/**
	 * This function is called, when a new thread starts if this thread is the thread of getInstance, then this is the shutdown hook and we save all data and disconnect all clients.<br>
	 * After this thread ends, the server will completely exit if this is not the thread of getInstance, then this is a countdown thread.<br>
	 * We start the countdown, and when we finished it, and it was not aborted, we tell the shutdown-hook why we call exit, and then call exit when the exit status of the server is 1, startServer.sh / startServer.bat will restart the server.
	 */
	@Override
	public void run()
	{
		if (this == getInstance())
		{
			startShutdownActions();
			return;
		}
		
		if (isShuttingDown())
		{
			return;
		}
		
		// Send warnings and then call exit to start shutdown sequence.
		countdown();
		
		// Last point where logging is operational.
		LOGGER.warning("GM shutdown countdown is over. " + MODE_TEXT[_shutdownMode] + " NOW!");
		
		switch (_shutdownMode)
		{
			case GM_SHUTDOWN:
			{
				getInstance().setMode(GM_SHUTDOWN);
				System.exit(0);
				break;
			}
			case GM_RESTART:
			{
				getInstance().setMode(GM_RESTART);
				System.exit(2);
				break;
			}
			case ABORT:
			{
				LoginServerThread.getInstance().setServerStatus(ServerStatus.STATUS_AUTO);
				break;
			}
		}
	}
	
	/**
	 * This functions starts a shutdown countdown.
	 * @param player GM who issued the shutdown command
	 * @param seconds seconds until shutdown
	 * @param restart true if the server will restart after shutdown
	 */
	public void startShutdown(Player player, int seconds, boolean restart)
	{
		_shutdownMode = restart ? GM_RESTART : GM_SHUTDOWN;
		
		if (player != null)
		{
			LOGGER.warning("GM: " + player.getName() + "(" + player.getObjectId() + ") issued shutdown command. " + MODE_TEXT[_shutdownMode] + " in " + seconds + " seconds!");
		}
		else
		{
			LOGGER.warning("Server scheduled restart issued shutdown command. " + (restart ? "Restart" : "Shutdown") + " in " + seconds + " seconds!");
		}
		
		if (_shutdownMode > 0)
		{
			switch (seconds)
			{
				case 540:
				case 480:
				case 420:
				case 360:
				case 300:
				case 240:
				case 180:
				case 120:
				case 60:
				case 30:
				case 10:
				case 5:
				case 4:
				case 3:
				case 2:
				case 1:
				{
					break;
				}
				default:
				{
					sendServerQuit(seconds);
				}
			}
		}
		
		if (_counterInstance != null)
		{
			_counterInstance.abort();
		}
		
		if (ServerConfig.PRECAUTIONARY_RESTART_ENABLED)
		{
			PrecautionaryRestartManager.getInstance().restartEnabled();
		}
		
		// The main instance should only run for shutdown hook, so we start a new instance.
		_counterInstance = new Shutdown(seconds, restart);
		_counterInstance.start();
	}
	
	/**
	 * This function aborts a running countdown.
	 * @param player GM who issued the abort command
	 */
	public void abort(Player player)
	{
		if (isShuttingDown())
		{
			LOGGER.warning("GM: " + (player != null ? player.getName() + "(" + player.getObjectId() + ") " : "") + "shutdown ABORT failed because countdown has finished.");
			return;
		}
		
		LOGGER.warning("GM: " + (player != null ? player.getName() + "(" + player.getObjectId() + ") " : "") + "issued shutdown ABORT. " + MODE_TEXT[_shutdownMode] + " has been stopped!");
		if (_counterInstance != null)
		{
			_counterInstance.abort();
			
			if (ServerConfig.PRECAUTIONARY_RESTART_ENABLED)
			{
				PrecautionaryRestartManager.getInstance().restartAborted();
			}
			
			World.broadcastToAllOnlinePlayers("Server aborts " + MODE_TEXT[_shutdownMode] + " and continues normal operation!", false);
		}
	}
	
	/**
	 * Set the shutdown mode.
	 * @param mode what mode shall be set
	 */
	private void setMode(int mode)
	{
		_shutdownMode = mode;
	}
	
	/**
	 * Set shutdown mode to ABORT.
	 */
	private void abort()
	{
		_shutdownMode = ABORT;
	}
	
	/**
	 * This counts the countdown and reports it to all players countdown is aborted if mode changes to ABORT.
	 */
	private void countdown()
	{
		try
		{
			while (_secondsShut > 0)
			{
				// Rehabilitate previous server status if shutdown is aborted.
				if (_shutdownMode == ABORT)
				{
					if (LoginServerThread.getInstance().getServerStatus() == ServerStatus.STATUS_DOWN)
					{
						LoginServerThread.getInstance().setServerStatus((GeneralConfig.SERVER_GMONLY) ? ServerStatus.STATUS_GM_ONLY : ServerStatus.STATUS_AUTO);
					}
					break;
				}
				
				switch (_secondsShut)
				{
					case 540:
					case 480:
					case 420:
					case 360:
					case 300:
					case 240:
					case 180:
					case 120:
					case 60:
					case 30:
					case 10:
					case 5:
					case 4:
					case 3:
					case 2:
					case 1:
					{
						sendServerQuit(_secondsShut);
					}
				}
				
				// Prevent players from logging in.
				if ((_secondsShut <= 60) && (LoginServerThread.getInstance().getServerStatus() != ServerStatus.STATUS_DOWN))
				{
					LoginServerThread.getInstance().setServerStatus(ServerStatus.STATUS_DOWN);
				}
				
				_secondsShut--;
				
				Thread.sleep(1000);
			}
		}
		catch (Exception e)
		{
			// This will never happen.
		}
	}
	
	public static boolean isShuttingDown()
	{
		return STOPPING.get();
	}

	/** Records a persistence failure already reported by a lower-level save routine. */
	public static void reportPersistenceFailure()
	{
		if (STOPPING.get())
		{
			SAVE_FAILED.set(true);
		}
	}

	/** The JVM hook performs the same save sequence for admin stops, restarts and console shutdown. */
	private void startShutdownActions()
	{
		if (!STOPPING.compareAndSet(false, true))
		{
			return;
		}

		final TimeCounter elapsed = new TimeCounter();
		LOGGER.info(MODE_TEXT[_shutdownMode] + " received. Shutting down.");
		boolean quiescent = GameServer.quiesceNetwork();
		quiescent &= stopThread(GameTimeTaskManager.getInstance());
		quiescent &= stopThread(LoginServerThread.getInstance());
		SevenSignsFestival.getInstance().stopForShutdown();
		quiescent &= ThreadPool.shutdownForPersistence(STOP_WAIT_MILLIS);
		if (quiescent)
		{
			LOGGER.info("Game packets and background tasks stopped before persistence.");
		}
		else
		{
			LOGGER.severe("Shutdown persistence was not confirmed: gameplay workers did not stop; snapshots and backup were not attempted.");
			System.err.println("Shutdown persistence outcome: NOT_CONFIRMED (workers did not stop)");
			GameServer.closeNetwork();
			return;
		}

		boolean saved = true;
		if ((OfflineTradeConfig.OFFLINE_TRADE_ENABLE || OfflineTradeConfig.OFFLINE_CRAFT_ENABLE) && OfflineTradeConfig.RESTORE_OFFLINERS && !OfflineTradeConfig.STORE_OFFLINE_TRADE_IN_REALTIME)
		{
			saved &= saveStep("Offline Traders Table: Offline shops stored", () ->
			{
				if (!OfflineTraderTable.getInstance().storeOffliners())
				{
					throw new IllegalStateException("Offline shop snapshot did not commit.");
				}
			});
		}
		if (OfflinePlayConfig.RESTORE_AUTO_PLAY_OFFLINERS && AutoPlayConfig.ENABLE_AUTO_ASSIST)
		{
			saved &= saveStep("Offline Play Table: Offline groups stored", () -> OfflinePlayTable.getInstance().storeOfflineGroups());
		}

		if (disconnectAllCharacters() && !SAVE_FAILED.get())
		{
			LOGGER.info("Player shutdown save and disconnect calls returned.");
		}
		else
		{
			saved = false;
		}
		saved &= saveData();
		saved &= !SAVE_FAILED.get();

		final boolean networkClosed = GameServer.closeNetwork();
		if (quiescent && networkClosed)
		{
			if (DatabaseFactory.close())
			{
				LOGGER.info("Database Factory: Database connection has been shut down.");
			}
			else
			{
				saved = false;
			}
		}
		else
		{
			saved = false;
			LOGGER.severe("Database pool left open until JVM exit because server work is still running.");
		}

		if (saved && DatabaseConfig.BACKUP_DATABASE)
		{
			saved = saveStep("Database backup completed", () -> DatabaseBackup.performBackup("game"));
		}

		if (saved)
		{
			LOGGER.info("Server shutdown sequence returned without a reported error in " + (elapsed.getEstimatedTime() / 1000) + " seconds.");
			System.out.println("Shutdown persistence outcome: no reported error");
		}
		else
		{
			LOGGER.severe("Server shutdown completed with persistence or termination errors.");
			System.err.println("Shutdown persistence outcome: NOT_CONFIRMED (persistence or termination error)");
		}
	}

	private static boolean stopThread(Thread thread)
	{
		thread.interrupt();
		try
		{
			thread.join(STOP_WAIT_MILLIS);
			return !thread.isAlive();
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private static boolean saveStep(String label, Runnable operation)
	{
		final TimeCounter time = new TimeCounter();
		try
		{
			operation.run();
			LOGGER.info(label + " (" + time.getEstimatedTime() + " ms).");
			return true;
		}
		catch (Exception e)
		{
			LOGGER.log(Level.SEVERE, "Shutdown save failed: " + label, e);
			return false;
		}
	}

	private boolean saveData()
	{
		boolean saved = true;
		if (!SevenSigns.getInstance().isSealValidationPeriod())
		{
			saved &= saveStep("SevenSignsFestival: Festival data saved", () -> SevenSignsFestival.getInstance().saveFestivalData(false));
		}
		saved &= saveStep("SevenSigns: Seven Signs data saved", () -> SevenSigns.getInstance().saveSevenSignsData());
		saved &= saveStep("SevenSigns: Seven Signs status saved", () -> SevenSigns.getInstance().saveSevenSignsStatus());
		saved &= saveStep("RaidBossSpawnManager: All raidboss info saved", () -> RaidBossSpawnManager.getInstance().cleanUp());
		saved &= saveStep("GrandBossManager: All Grand Boss info saved", () -> GrandBossManager.getInstance().cleanUp());
		saved &= saveStep("Olympiad System: Data saved", () -> Olympiad.getInstance().saveOlympiadStatus());
		saved &= saveStep("Hero System: Data saved", () -> Hero.getInstance().shutdown());
		saved &= saveStep("Clan System: Data saved", () -> ClanTable.getInstance().shutdown());
		saved &= saveStep("Cursed Weapons Manager: Data saved", () -> CursedWeaponsManager.getInstance().saveData());
		if (!GeneralConfig.ALT_MANOR_SAVE_ALL_ACTIONS)
		{
			saved &= saveStep("Castle Manor Manager: Data saved", () -> CastleManorManager.getInstance().storeMe());
		}
		saved &= saveStep("CHSiegeManager: Siegable hall attacker lists saved", () -> CHSiegeManager.getInstance().onServerShutDown());
		saved &= saveStep("Script Manager: Data saved", () -> ScriptManager.getInstance().save());
		saved &= saveStep("Global Variables Manager: Variables saved", () -> GlobalVariablesManager.getInstance().storeMe());
		if (GeneralConfig.ALT_FISH_CHAMPIONSHIP_ENABLED)
		{
			saved &= saveStep("Fishing Championship Manager: Data saved", () -> FishingChampionshipManager.getInstance().shutdown());
		}
		saved &= saveStep("SchemeBufferTable: Data saved", () -> SchemeBufferTable.getInstance().saveSchemes());
		if (GeneralConfig.SAVE_DROPPED_ITEM)
		{
			saved &= saveStep("Items On Ground Manager: Data saved", () -> ItemsOnGroundManager.getInstance().saveInDb());
			saved &= saveStep("Items On Ground Manager: Cleaned up", () -> ItemsOnGroundManager.getInstance().cleanUp());
		}
		return saved;
	}

	private boolean disconnectAllCharacters()
	{
		boolean saved = true;
		final Set<Player> players = new LinkedHashSet<>(World.getPlayers());
		players.addAll(PlayerAutoSaveTaskManager.getInstance().snapshotPlayers());
		for (Player player : players)
		{
			try
			{
				saved &= Disconnection.of(player).storeAndDeleteWith(ServerClose.STATIC_PACKET);
			}
			catch (Exception e)
			{
				saved = false;
				LOGGER.log(Level.SEVERE, "Shutdown could not save character " + player.getObjectId(), e);
			}
		}
		return saved;
	}

	/**
	 * A simple class used to track down the estimated time of method executions.<br>
	 * Once this class is created, it saves the start time, and when you want to get the estimated time, use the getEstimatedTime() method.
	 */
	private static class TimeCounter
	{
		private long _startTime;
		
		protected TimeCounter()
		{
			restartCounter();
		}
		
		public void restartCounter()
		{
			_startTime = System.currentTimeMillis();
		}
		
		public long getEstimatedTime()
		{
			return System.currentTimeMillis() - _startTime;
		}
	}
	
	/**
	 * Get the shutdown-hook instance the shutdown-hook instance is created by the first call of this function, but it has to be registered externally.
	 * @return instance of Shutdown, to be used as shutdown hook
	 */
	public static Shutdown getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final Shutdown INSTANCE = new Shutdown();
	}
}
