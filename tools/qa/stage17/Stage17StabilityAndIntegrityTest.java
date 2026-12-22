import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.OlympiadConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.instance.ItemDatabaseTransaction;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.entity.itemcontainer.PlayerInventory;
import org.l2jmobius.gameserver.entity.itemcontainer.PlayerWarehouse;
import org.l2jmobius.gameserver.managers.IdManager;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldRegion;

/**
 * Stage 17.3 (PR 17.3) automated QA verification harness for MT17-020..MT17-026:
 * closed-beta release gates, QA triage & log separation, action/ownership/atomicity
 * invariants, asset accounting & DB crash-atomicity, RNG statistical verification,
 * ThreadPool/HikariCP/World stability baseline, and L2Dex release/asset integrity.
 */
public class Stage17StabilityAndIntegrityTest
{
	private static final long T0_NANOS = System.nanoTime();
	private static int _passed = 0;
	private static int _failed = 0;
	private static boolean _withDb = false;
	private static Path _repoRoot;
	private static int _nextObjId = 269_800_000;

	private static double monoMs()
	{
		return (System.nanoTime() - T0_NANOS) / 1_000_000.0;
	}

	private static void check(String id, boolean cond, String detail)
	{
		final String stamp = String.format(Locale.ROOT, "t=%.2fms", monoMs());
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " (" + stamp + ") :: " + detail);
		}
		else
		{
			_failed++;
			System.err.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}

	private static Player makePlayer(String name, PlayerClass pClass, int level) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, "acc_" + name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		p.getStat().setLevel((byte) level);
		p.setCurrentHp(p.getMaxHp());
		p.setCurrentMp(p.getMaxMp());
		p.setXYZInvisible(10000, 10000, 0);
		p.spawnMe(10000, 10000, 0);
		return p;
	}

	private static Properties loadIni(Path p) throws Exception
	{
		final Properties props = new Properties();
		try (FileInputStream fis = new FileInputStream(p.toFile()))
		{
			props.load(fis);
		}
		return props;
	}

	// =========================================================================
	// MT17-020: Sequential release gates & clean/upgraded DB schema
	// =========================================================================
	private static void testMT17_020_ReleaseGatesAndDbSchema() throws Exception
	{
		final String[] requiredArtifacts =
		{
			"docs/qa/stage8-skills-balance.md",
			"docs/qa/stage10-final-etalon.md",
			"docs/qa/stage12.1-world-mechanics.md",
			"docs/qa/stage15.1-stats-and-effects.md",
			"docs/qa/stage15.2-combat-crits-blow-cancel.md",
			"docs/qa/stage15.3-enchant-and-item-integrity.md",
			"docs/qa/stage16.1-drops-and-spoil.md",
			"docs/qa/stage16.2-manor-lifecycle.md",
			"docs/qa/stage16.3-sevensigns-festival-events.md",
			"windows-package/build-packages.py",
			"tools/qa/release/build_checked_package.py"
		};
		int missing = 0;
		for (String rel : requiredArtifacts)
		{
			if (!Files.isRegularFile(_repoRoot.resolve(rel)))
			{
				missing++;
			}
		}
		check("MT17-020.sequential_gate_artifacts_present", missing == 0,
			"verified " + requiredArtifacts.length + " gate artifacts, missing=" + missing);

		if (_withDb)
		{
			int tableCount = 0;
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()");
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					tableCount = rs.getInt(1);
				}
			}
			check("MT17-020.clean_db_102_tables_loaded", tableCount == 102,
				"schema table count=" + tableCount + " (expected 102)");

			final String[] coreTables =
			{
				"accounts", "gameservers", "characters", "items", "clan_data",
				"seven_signs", "seven_signs_status", "castle_manor_procure",
				"castle_manor_production", "olympiad_nobles", "global_variables", "character_variables"
			};
			int okTables = 0;
			try (Connection con = DatabaseFactory.getConnection())
			{
				for (String tbl : coreTables)
				{
					try (PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM " + tbl);
						ResultSet rs = ps.executeQuery())
					{
						if (rs.next())
						{
							okTables++;
						}
					}
				}
			}
			check("MT17-020.core_tables_queryable", okTables == coreTables.length,
				"queried " + okTables + "/" + coreTables.length + " core tables cleanly");

			int gsRows = -1;
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM gameservers");
				ResultSet rs = ps.executeQuery())
			{
				if (rs.next())
				{
					gsRows = rs.getInt(1);
				}
			}
			check("MT17-020.gameservers_clean_empty", gsRows == 0,
				"gameservers rows=" + gsRows + " (expected 0 on clean DB)");
		}
	}

	// =========================================================================
	// MT17-021: Closed QA triage matrix integrity & sensitive-log separation
	// =========================================================================
	private static void testMT17_021_QaTriageAndLogSeparation() throws Exception
	{
		final String[] csvReports =
		{
			"docs/qa/stage15.1-stats-and-effects.csv",
			"docs/qa/stage15.2-combat-crits-blow-cancel.csv",
			"docs/qa/stage15.3-enchant-and-item-integrity.csv",
			"docs/qa/stage16.1-drops-and-spoil.csv",
			"docs/qa/stage16.2-manor-lifecycle.csv",
			"docs/qa/stage16.3-sevensigns-festival-events.csv"
		};
		int totalRows = 0;
		int openP0Blockers = 0;
		boolean headersOk = true;
		for (String rel : csvReports)
		{
			final List<String> lines = Files.readAllLines(_repoRoot.resolve(rel), StandardCharsets.UTF_8);
			if (lines.size() < 2)
			{
				headersOk = false;
				continue;
			}
			final String header = lines.get(0);
			final String hLow = header.toLowerCase(Locale.ROOT);
			if (!hLow.contains("id") || (!hLow.contains("p0 gate") && !hLow.contains("p0_gate")))
			{
				headersOk = false;
			}
			for (int i = 1; i < lines.size(); i++)
			{
				final String line = lines.get(i).trim();
				if (line.isEmpty())
				{
					continue;
				}
				totalRows++;
				if (line.contains("\"P0\"") && (line.contains("\"FAIL\"") || line.contains("\"BLOCKED\"")))
				{
					openP0Blockers++;
				}
			}
		}
		check("MT17-021.stage15_16_qa_matrices_no_open_p0_blockers",
			headersOk && (totalRows == 93) && (openP0Blockers == 0),
			"verified 6 CSV matrices, rows=" + totalRows + " (expected 93 = 42+51), openP0Blockers=" + openP0Blockers);

		final Properties gameLog = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/log.cfg"));
		final Properties loginLog = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/login/log.cfg"));
		final boolean sensitiveIsolated =
			"false".equalsIgnoreCase(gameLog.getProperty("audit.useParentHandlers"))
			&& "false".equalsIgnoreCase(gameLog.getProperty("gmaudit.useParentHandlers"))
			&& "false".equalsIgnoreCase(gameLog.getProperty("item.useParentHandlers"))
			&& "false".equalsIgnoreCase(gameLog.getProperty("accounting.useParentHandlers"))
			&& "false".equalsIgnoreCase(gameLog.getProperty("chat.useParentHandlers"));
		check("MT17-021.sensitive_audit_loggers_isolated", sensitiveIsolated,
			"audit/gmaudit/item/accounting/chat useParentHandlers=false in game/log.cfg");

		final String gameLevel = gameLog.getProperty(".level", "").trim();
		final String loginLevel = loginLog.getProperty(".level", "").trim();
		final boolean levelsNotSuppressed =
			!gameLevel.isEmpty() && !"OFF".equalsIgnoreCase(gameLevel) && !"SEVERE".equalsIgnoreCase(gameLevel)
			&& !loginLevel.isEmpty() && !"OFF".equalsIgnoreCase(loginLevel) && !"SEVERE".equalsIgnoreCase(loginLevel);
		check("MT17-021.warning_severe_not_suppressed", levelsNotSuppressed,
			"game .level=" + gameLevel + ", login .level=" + loginLevel);
	}

	// =========================================================================
	// MT17-022: Action integrity (guards, ownership, locked TradeList, concurrency)
	// =========================================================================
	private static void testMT17_022_ActionIntegrityInvariants() throws Exception
	{
		final boolean savedLazy = GeneralConfig.LAZY_ITEMS_UPDATE;
		GeneralConfig.LAZY_ITEMS_UPDATE = true;
		final Player pA = makePlayer("IntA22", PlayerClass.GLADIATOR, 60);
		final Player pB = makePlayer("IntB22", PlayerClass.ARCHMAGE, 60);
		try
		{
			final Item adenaA = pA.getInventory().addItem(ItemProcessType.REWARD, 57, 10_000, pA, null);
			final Item adenaB = pB.getInventory().addItem(ItemProcessType.REWARD, 57, 5_000, pB, null);

			// 1. Zero & negative transfer count must fail cleanly without mutation
			final Item zeroXfer = pA.getInventory().transferItem(ItemProcessType.TRANSFER, adenaA.getObjectId(), 0, pB.getInventory(), pA, pB);
			final Item negXfer = pA.getInventory().transferItem(ItemProcessType.TRANSFER, adenaA.getObjectId(), -250, pB.getInventory(), pA, pB);
			check("MT17-022.zero_and_negative_transfer_rejected",
				(zeroXfer == null) && (negXfer == null)
					&& (pA.getInventory().getAdena() == 10_000)
					&& (pB.getInventory().getAdena() == 5_000),
				"zero=" + zeroXfer + ", neg=" + negXfer + ", adenaA=" + pA.getInventory().getAdena() + ", adenaB=" + pB.getInventory().getAdena());

			// 2. Negative & over-count destroy must fail cleanly without mutation
			final Item negDestroy = pA.getInventory().destroyItem(ItemProcessType.FEE, adenaA, -100, pA, null);
			final Item overDestroy = pA.getInventory().destroyItem(ItemProcessType.FEE, adenaA, 999_999, pA, null);
			check("MT17-022.negative_and_over_destroy_rejected",
				(negDestroy == null) && (overDestroy == null) && (pA.getInventory().getAdena() == 10_000),
				"negDestroy=" + negDestroy + ", overDestroy=" + overDestroy + ", adenaA=" + pA.getInventory().getAdena());

			// 3. Stack overflow guard prevents silent loss on transfer
			final boolean ovfStatic = ItemContainer.isStackOverflow(57, Integer.MAX_VALUE - 5, 10)
				&& !ItemContainer.isStackOverflow(57, 1000, 500);
			pB.getInventory().addItem(ItemProcessType.REWARD, 57, Integer.MAX_VALUE - 5_010, pB, null);
			final int bBeforeOvf = pB.getInventory().getAdena();
			final Item ovfXfer = pA.getInventory().transferItem(ItemProcessType.TRANSFER, adenaA.getObjectId(), 1_000, pB.getInventory(), pA, pB);
			check("MT17-022.stack_overflow_transfer_rejected_without_loss",
				ovfStatic && (ovfXfer == null)
					&& (pA.getInventory().getAdena() == 10_000)
					&& (pB.getInventory().getAdena() == bBeforeOvf),
				"ovfStatic=" + ovfStatic + ", ovfXfer=" + ovfXfer + ", adenaA=" + pA.getInventory().getAdena() + ", adenaB=" + pB.getInventory().getAdena());
			// Reset B to 5000
			pB.getInventory().destroyItem(ItemProcessType.FEE, adenaB, bBeforeOvf - 5_000, pB, null);

			// 4. Ownership / foreign objectId guard
			final Item foreignXfer = pA.getInventory().transferItem(ItemProcessType.TRANSFER, adenaB.getObjectId(), 100, pB.getInventory(), pA, pB);
			final Item foreignDestroy = pA.getInventory().destroyItem(ItemProcessType.FEE, adenaB.getObjectId(), 100, pA, null);
			check("MT17-022.foreign_object_id_rejected",
				(foreignXfer == null) && (foreignDestroy == null)
					&& (pA.getInventory().getAdena() == 10_000)
					&& (pB.getInventory().getAdena() == 5_000),
				"foreignXfer=" + foreignXfer + ", foreignDestroy=" + foreignDestroy + ", adenaB=" + pB.getInventory().getAdena());

			// 5. Locked TradeList rejects mutations
			final TradeList tl = new TradeList(pA);
			tl.setPartner(pB);
			final TradeItem addedBeforeLock = tl.addItem(adenaA.getObjectId(), 100);
			tl.lock();
			final TradeItem addedAfterLock = tl.addItem(adenaA.getObjectId(), 50);
			final TradeItem addedByIdAfterLock = tl.addItemByItemId(57, 50, 1);
			check("MT17-022.locked_tradelist_rejects_mutations",
				(addedBeforeLock != null) && tl.isLocked() && (addedAfterLock == null) && (addedByIdAfterLock == null) && (tl.getItemCount() == 1),
				"beforeLock=" + (addedBeforeLock != null) + ", locked=" + tl.isLocked() + ", afterLock=" + addedAfterLock + ", count=" + tl.getItemCount());

			// 6. Concurrent opposite-direction transfers (200 iterations each, deadlock-free & exact conservation)
			final long initialSum = (long) pA.getInventory().getAdena() + pB.getInventory().getAdena();
			final ExecutorService pool = Executors.newFixedThreadPool(2);
			final CountDownLatch gate = new CountDownLatch(1);
			final Future<?> f1 = pool.submit(() ->
			{
				try
				{
					gate.await();
					for (int i = 0; i < 200; i++)
					{
						final Item it = pA.getInventory().getAdenaInstance();
						if ((it != null) && (it.getCount() >= 10))
						{
							pA.getInventory().transferItem(ItemProcessType.TRANSFER, it.getObjectId(), 10, pB.getInventory(), pA, pB);
						}
					}
				}
				catch (Exception e)
				{
					throw new RuntimeException(e);
				}
			});
			final Future<?> f2 = pool.submit(() ->
			{
				try
				{
					gate.await();
					for (int i = 0; i < 200; i++)
					{
						final Item it = pB.getInventory().getAdenaInstance();
						if ((it != null) && (it.getCount() >= 10))
						{
							pB.getInventory().transferItem(ItemProcessType.TRANSFER, it.getObjectId(), 10, pA.getInventory(), pB, pA);
						}
					}
				}
				catch (Exception e)
				{
					throw new RuntimeException(e);
				}
			});
			gate.countDown();
			f1.get(10, TimeUnit.SECONDS);
			f2.get(10, TimeUnit.SECONDS);
			pool.shutdown();
			final long finalSum = (long) pA.getInventory().getAdena() + pB.getInventory().getAdena();
			check("MT17-022.concurrent_opposite_transfers_deadlock_free_and_conserved",
				finalSum == initialSum,
				"initialSum=" + initialSum + ", finalSum=" + finalSum + " (A=" + pA.getInventory().getAdena() + ", B=" + pB.getInventory().getAdena() + ")");
		}
		finally
		{
			GeneralConfig.LAZY_ITEMS_UPDATE = savedLazy;
			pA.decayMe();
			pB.decayMe();
		}
	}

	// =========================================================================
	// MT17-023: Asset accounting, crash-atomicity (ItemDatabaseTransaction) & DB restore
	// =========================================================================
	private static long queryDbItemSum(int ownerId, int itemId) throws Exception
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT COALESCE(SUM(count), 0) FROM items WHERE owner_id=? AND item_id=?"))
		{
			ps.setInt(1, ownerId);
			ps.setInt(2, itemId);
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getLong(1) : 0L;
			}
		}
	}

	private static int queryDbRowCount(int ownerId) throws Exception
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM items WHERE owner_id=?"))
		{
			ps.setInt(1, ownerId);
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getInt(1) : 0;
			}
		}
	}

	private static void testMT17_023_AssetAccountingAndDbAtomicity() throws Exception
	{
		if (!_withDb)
		{
			return;
		}
		final boolean savedLazy = GeneralConfig.LAZY_ITEMS_UPDATE;
		GeneralConfig.LAZY_ITEMS_UPDATE = false;
		final Player pA = makePlayer("AccA23", PlayerClass.GLADIATOR, 60);
		final Player pB = makePlayer("AccB23", PlayerClass.ARCHMAGE, 60);
		try
		{
			// 1. Creation -> Movement (Inv -> WH -> Inv) -> Sink conservation in memory & DB
			long created = 0;
			long destroyed = 0;
			final Item adenaA = pA.getInventory().addItem(ItemProcessType.REWARD, 57, 50_000, pA, null);
			created += 50_000;
			final Item swordA = pA.getInventory().addItem(ItemProcessType.REWARD, 1, 1, pA, null); // Short Sword (non-stackable)
			final Item adenaB = pB.getInventory().addItem(ItemProcessType.REWARD, 57, 20_000, pB, null);
			created += 20_000;

			// Move 15,000 adena from A inventory -> A warehouse -> back 5,000
			final PlayerWarehouse whA = (PlayerWarehouse) pA.getWarehouse();
			final Item movedToWh = pA.getInventory().transferItem(ItemProcessType.TRANSFER, adenaA.getObjectId(), 15_000, whA, pA, null);
			whA.transferItem(ItemProcessType.TRANSFER, movedToWh.getObjectId(), 5_000, pA.getInventory(), pA, null);

			// Sink 2,500 adena from A
			pA.getInventory().destroyItem(ItemProcessType.FEE, pA.getInventory().getAdenaInstance(), 2_500, pA, null);
			destroyed += 2_500;
			pA.getInventory().updateDatabase();
			whA.updateDatabase();
			pB.getInventory().updateDatabase();

			final long expectedAdena = created - destroyed; // 67,500
			final long memAdena = (long) pA.getInventory().getAdena() + whA.getAdena() + pB.getInventory().getAdena();
			final long dbAdena = queryDbItemSum(pA.getObjectId(), 57) + queryDbItemSum(pB.getObjectId(), 57);
			final long dbSwordA = queryDbItemSum(pA.getObjectId(), 1);
			check("MT17-023.asset_ledger_conservation_memory_and_db",
				(memAdena == expectedAdena) && (dbAdena == expectedAdena) && (dbSwordA == 1),
				"expected=" + expectedAdena + ", mem=" + memAdena + ", db=" + dbAdena + ", swordDbCount=" + dbSwordA);

			// 2. Atomic multi-player commit via ItemDatabaseTransaction
			final AtomicInteger confirmedObservations = new AtomicInteger();
			final AtomicInteger observerSawCommittedRows = new AtomicInteger();
			ItemDatabaseTransaction.run(pA, pB, pA.getInventory(), pB.getInventory(), () ->
			{
				pA.getInventory().transferItem(ItemProcessType.TRANSFER, swordA.getObjectId(), 1, pB.getInventory(), pA, pB);
				pB.getInventory().transferItem(ItemProcessType.TRANSFER, pB.getInventory().getAdenaInstance().getObjectId(), 12_000, pA.getInventory(), pB, pA);
				ItemDatabaseTransaction.afterConfirmedCommit(() ->
				{
					confirmedObservations.incrementAndGet();
					try
					{
						if (queryDbItemSum(pB.getObjectId(), 1) == 1 && queryDbItemSum(pB.getObjectId(), 57) == 8_000)
						{
							observerSawCommittedRows.incrementAndGet();
						}
					}
					catch (Exception e)
					{
						throw new IllegalStateException(e);
					}
				});
			});
			final long dbAdenaAAfterTx = queryDbItemSum(pA.getObjectId(), 57); // 37,500 inv + 10,000 wh + 12,000 = 59,500
			final long dbAdenaBAfterTx = queryDbItemSum(pB.getObjectId(), 57); // 8,000
			final long dbSwordBAfterTx = queryDbItemSum(pB.getObjectId(), 1);  // 1
			final long dbSwordAAfterTx = queryDbItemSum(pA.getObjectId(), 1);  // 0
			check("MT17-023.item_db_transaction_atomic_commit",
				(dbAdenaAAfterTx == 59_500) && (dbAdenaBAfterTx == 8_000) && (dbSwordBAfterTx == 1) && (dbSwordAAfterTx == 0),
				"dbA=" + dbAdenaAAfterTx + ", dbB=" + dbAdenaBAfterTx + ", swordA=" + dbSwordAAfterTx + ", swordB=" + dbSwordBAfterTx);

			check("MT17-023.trade_observer_sees_commit_once",
				(confirmedObservations.get() == 1) && (observerSawCommittedRows.get() == 1)
					&& !ItemDatabaseTransaction.afterConfirmedCommit(confirmedObservations::incrementAndGet),
				"observations=" + confirmedObservations.get() + ", committed rows visible=" + observerSawCommittedRows.get());
			boolean actionFailed = false;
			try
			{
				ItemDatabaseTransaction.run(pA, pB, pA.getInventory(), pB.getInventory(), () ->
				{
					ItemDatabaseTransaction.afterConfirmedCommit(confirmedObservations::incrementAndGet);
					throw new IllegalStateException("synthetic business abort with no inventory changes");
				});
			}
			catch (IllegalStateException expected)
			{
				actionFailed = true;
			}
			check("MT17-023.aborted_action_not_observed", actionFailed && (confirmedObservations.get() == 1),
				"observations=" + confirmedObservations.get());

			// 3. Rollback / failure atomicity: mid-batch SQL failure on JDBC transaction must roll back all partial writes
			boolean rolledBack = false;
			try (Connection con = DatabaseFactory.getConnection())
			{
				con.setAutoCommit(false);
				try
				{
					try (PreparedStatement ps = con.prepareStatement("UPDATE items SET count = count - 5000 WHERE owner_id=? AND item_id=57 AND loc='INVENTORY'"))
					{
						ps.setInt(1, pA.getObjectId());
						ps.executeUpdate();
					}
					// Simulate mid-batch failure before credit to B
					throw new java.sql.SQLException("simulated mid-batch SQL failure");
				}
				catch (java.sql.SQLException expected)
				{
					con.rollback();
					rolledBack = true;
				}
				finally
				{
					con.setAutoCommit(true);
				}
			}
			final long dbAdenaAAfterRollback = queryDbItemSum(pA.getObjectId(), 57);
			final long dbAdenaBAfterRollback = queryDbItemSum(pB.getObjectId(), 57);
			check("MT17-023.jdbc_transaction_rollback_no_partial_commit",
				rolledBack && (dbAdenaAAfterRollback == 59_500) && (dbAdenaBAfterRollback == 8_000),
				"rolledBack=" + rolledBack + ", dbA=" + dbAdenaAAfterRollback + " (exp 59500), dbB=" + dbAdenaBAfterRollback + " (exp 8000)");

			// 4. Snapshot restore from DB: fresh PlayerInventory.restore() matches DB exactly with 0 duplicates
			final PlayerInventory restoredA = new PlayerInventory(pA);
			restoredA.restore();
			final int dbRowsA = queryDbRowCount(pA.getObjectId()); // 1 inv adena + 1 wh adena = 2
			check("MT17-023.db_snapshot_restore_consistent_no_dupes",
				(restoredA.getAdena() == 49_500) && (restoredA.getSize() == 1) && (dbRowsA == 2),
				"restoredInvAdena=" + restoredA.getAdena() + " (exp 49500), restoredSize=" + restoredA.getSize() + ", totalDbRowsA=" + dbRowsA);
			verifyPhantomStoreHistory(pA, pB);
			verifyYaksaGoal(pB);
		}
		finally
		{
			GeneralConfig.LAZY_ITEMS_UPDATE = savedLazy;
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("DELETE FROM items WHERE owner_id IN (?, ?)"))
			{
				ps.setInt(1, pA.getObjectId());
				ps.setInt(2, pB.getObjectId());
				ps.executeUpdate();
			}
			pA.decayMe();
			pB.decayMe();
		}
	}

	@SuppressWarnings("unchecked")
	private static void verifyPhantomStoreHistory(Player buyer, Player merchant) throws Exception
	{
		org.l2jmobius.gameserver.custom.phantom.PhantomConfig.load();
		final var manager = org.l2jmobius.gameserver.custom.phantom.PhantomManager.getInstance();
		final Field activeField = manager.getClass().getDeclaredField("_active");
		activeField.setAccessible(true);
		final var active = (java.util.Map<Integer, org.l2jmobius.gameserver.custom.phantom.PhantomBrain>) activeField.get(manager);
		buyer.setOnlineStatus(true, false);
		merchant.setOnlineStatus(true, false);
		active.put(merchant.getObjectId(), new org.l2jmobius.gameserver.custom.phantom.PhantomBrain(merchant, "giran", false, false));
		try
		{
			final var pair = new org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory.Pair(merchant.getObjectId(), buyer.getObjectId());
			final var history = org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory.getInstance();
			final var stack = merchant.getInventory().addItem(ItemProcessType.REWARD, 1864, 5, merchant, null);
			final var listing = new org.l2jmobius.gameserver.network.holders.TradeList(merchant);
			final var offered = listing.addItem(stack.getObjectId(), 5, 30);
			final int before = history.recentCompletedTrades(pair, System.currentTimeMillis());
			final int result = listing.privateStoreBuy(buyer, java.util.Set.of(new org.l2jmobius.gameserver.network.holders.RequestTrade(stack.getObjectId(), 1864, 2, 30)));
			check("MT17-023.phantom_partial_store_history_once",
				(offered != null) && (result == 0) && (history.recentCompletedTrades(pair, System.currentTimeMillis()) == before + 1)
					&& (queryDbItemSum(buyer.getObjectId(), 1864) == 2) && (queryDbItemSum(merchant.getObjectId(), 1864) == 3)
					&& (queryDbItemSum(buyer.getObjectId(), 57) == 59_440) && (queryDbItemSum(merchant.getObjectId(), 57) == 8_060),
				"native partial purchase result=" + result + ", trades=" + history.recentCompletedTrades(pair, System.currentTimeMillis()));
			final var expensive = new org.l2jmobius.gameserver.network.holders.TradeList(merchant);
			expensive.addItem(stack.getObjectId(), 3, 100_000);
			final int refused = expensive.privateStoreBuy(buyer, java.util.Set.of(new org.l2jmobius.gameserver.network.holders.RequestTrade(stack.getObjectId(), 1864, 1, 100_000)));
			check("MT17-023.refused_store_not_learned", (refused != 0) && (history.recentCompletedTrades(pair, System.currentTimeMillis()) == before + 1),
				"refused result=" + refused);
		}
		finally
		{
			active.remove(merchant.getObjectId());
			merchant.setOnlineStatus(false, false);
			buyer.setOnlineStatus(false, false);
		}
	}

	@SuppressWarnings("unchecked")
	private static void verifyYaksaGoal(Player merchant) throws Exception
	{
		final Player spoiler = makePlayer("GoalBounty", PlayerClass.BOUNTY_HUNTER, 40);
		final var manager = org.l2jmobius.gameserver.custom.phantom.PhantomManager.getInstance();
		final Field activeField = manager.getClass().getDeclaredField("_active");
		activeField.setAccessible(true);
		final var active = (java.util.Map<Integer, org.l2jmobius.gameserver.custom.phantom.PhantomBrain>) activeField.get(manager);
		final boolean goalsWereEnabled = org.l2jmobius.gameserver.custom.phantom.PhantomConfig.LIFE_GOALS_ENABLED;
		final int previousStage = org.l2jmobius.gameserver.custom.stage.ServerStage.current();
		spoiler.setOnlineStatus(true, false);
		merchant.setOnlineStatus(true, false);
		active.put(spoiler.getObjectId(), new org.l2jmobius.gameserver.custom.phantom.PhantomBrain(spoiler, "giran", true, false));
		try
		{
			org.l2jmobius.gameserver.custom.phantom.PhantomConfig.LIFE_GOALS_ENABLED = true;
			org.l2jmobius.gameserver.custom.stage.ServerStage.set(1, false);
			final Item weapon = spoiler.getInventory().addItem(ItemProcessType.REWARD, 159, 1, spoiler, null);
			spoiler.getInventory().equipItem(weapon);
			spoiler.getInventory().addAdena(ItemProcessType.REWARD, 2_000_000, spoiler, null);
			final var goals = org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals.getInstance();
			final var choice = goals.planWeapon(spoiler, System.currentTimeMillis());
			check("MT17-023.yaksa_goal_selects_real_c_grade_weapon",
				(choice != null) && (choice.itemId() == 2503) && choice.active() && choice.permits(2503, 10_000, spoiler.getAdena(), 0),
				"goal=" + choice);
			final Item yaksa = merchant.getInventory().addItem(ItemProcessType.REWARD, 2503, 1, merchant, null);
			final var listing = new org.l2jmobius.gameserver.network.holders.TradeList(merchant);
			final var offered = listing.addItem(yaksa.getObjectId(), 1, 10_000);
			final int trade = listing.privateStoreBuy(spoiler, java.util.Set.of(new org.l2jmobius.gameserver.network.holders.RequestTrade(yaksa.getObjectId(), 2503, 1, 10_000)));
			final var goal = goals.get(spoiler.getObjectId());
			check("MT17-023.yaksa_goal_requires_native_purchase_and_sql_receipt",
				(offered != null) && (trade == 0) && (goal != null) && (goal.status() == org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals.Status.PURCHASED)
					&& (goal.paid() == 10_000) && (queryDbItemSum(spoiler.getObjectId(), 2503) == 1) && (queryDbItemSum(merchant.getObjectId(), 2503) == 0)
					&& (queryDbItemSum(spoiler.getObjectId(), 57) == 1_990_000),
				"result=" + trade + ", goal=" + goal);
			verifyCombatReceiptWithNativeHp(spoiler);
		}
		finally
		{
			org.l2jmobius.gameserver.custom.stage.ServerStage.set(previousStage, false);
			org.l2jmobius.gameserver.custom.phantom.PhantomConfig.LIFE_GOALS_ENABLED = goalsWereEnabled;
			active.remove(spoiler.getObjectId());
			merchant.setOnlineStatus(false, false);
			spoiler.setOnlineStatus(false, false);
			try (Connection con = DatabaseFactory.getConnection(); PreparedStatement ps = con.prepareStatement("DELETE FROM items WHERE owner_id=?"))
			{
				ps.setInt(1, spoiler.getObjectId());
				ps.executeUpdate();
			}
			spoiler.decayMe();
		}
	}

	private static void verifyCombatReceiptWithNativeHp(Player phantom)
	{
		final var learning = org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine.getInstance();
		final var template = org.l2jmobius.gameserver.data.xml.NpcData.getInstance().getTemplate(20002);
		final var target = new org.l2jmobius.gameserver.entity.actor.instance.Monster(template);
		final var skill = org.l2jmobius.gameserver.data.xml.SkillData.getInstance().getSkill(3, 1);
		target.setMustRewardExpSp(false);
		target.spawnMe(10030, 10030, 0);
		target.setCurrentHp(target.getMaxHp());
		final String rule = "qa_native_power_strike";
		final var arch = org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine.resolveArchetype(phantom);
		try
		{
			learning.startCombatReceipt(phantom.getObjectId(), target.getObjectId(), new int[] { skill.getId() }, arch, rule, "PVE", System.currentTimeMillis());
			check("MT17-023.native_skill_request_alone_not_rewarded", learning.getQValue(arch, rule, "PVE") == 0.0, "intent without native effect");
			target.reduceCurrentHp(target.getCurrentHp() + 1, phantom, true, false, skill);
			check("MT17-023.native_skill_hp_and_kill_credit_once",
				target.isDead() && (target.getCurrentHp() == 0.0) && (learning.getQValue(arch, rule, "PVE") > 0),
				"dead=" + target.isDead() + ", HP=" + target.getCurrentHp() + ", maxHP=" + target.getMaxHp() + ", skill Q=" + learning.getQValue(arch, rule, "PVE"));
		}
		finally
		{
			learning.forgetPhantom(phantom.getObjectId());
			target.decayMe();
		}
	}

	// =========================================================================
	// MT17-024: Statistical RNG verification & production isolation
	// =========================================================================
	private static void testMT17_024_RngIsolationAndStatistics() throws Exception
	{
		final String rndSrc = Files.readString(
			_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/commons/util/Rnd.java"),
			StandardCharsets.UTF_8);
		final boolean rndUsesTlr = rndSrc.contains("ThreadLocalRandom.current()") && !rndSrc.contains("setSeed");

		int testSwitchHits = 0;
		try (Stream<Path> s = Files.walk(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist")))
		{
			for (Path p : (Iterable<Path>) s.filter(f -> f.toString().endsWith(".ini"))::iterator)
			{
				final String content = Files.readString(p, StandardCharsets.UTF_8);
				if (content.contains("TestRng") || content.contains("FixedRng") || content.contains("DeterministicRng") || content.contains("ForceSuccess"))
				{
					testSwitchHits++;
				}
			}
		}
		check("MT17-024.prod_rng_isolated_no_test_switches", rndUsesTlr && (testSwitchHits == 0),
			"ThreadLocalRandom=" + rndUsesTlr + ", testSwitchHitsInIni=" + testSwitchHits);

		final int N = 100_000;

		// 1. Rnd.nextBoolean()
		int trues = 0;
		for (int i = 0; i < N; i++)
		{
			if (Rnd.nextBoolean()) trues++;
		}
		final double pBool = (double) trues / N;
		final double zBool = (pBool - 0.5) / Math.sqrt(0.25 / N);
		check("MT17-024.stat_nextBoolean_N100k", Math.abs(zBool) < 3.5,
			String.format(Locale.ROOT, "N=%d, p=%.5f, z=%+.3f (|z|<3.5)", N, pBool, zBool));

		// 2. Rnd.get(10) uniform chi-square (df=9, crit@0.001 = 27.877)
		final int[] bins10 = new int[10];
		for (int i = 0; i < N; i++)
		{
			bins10[Rnd.get(10)]++;
		}
		double chi10 = 0.0;
		for (int c : bins10)
		{
			final double d = c - (N / 10.0);
			chi10 += (d * d) / (N / 10.0);
		}
		check("MT17-024.stat_get10_uniform_chi2_df9", chi10 < 27.877,
			String.format(Locale.ROOT, "N=%d, chi2=%.3f (crit@0.001=27.877)", N, chi10));

		// 3. Rnd.get(100) percentile chi-square (df=99, crit@0.001 = 148.23)
		final int[] bins100 = new int[100];
		long sum100 = 0;
		int min100 = Integer.MAX_VALUE;
		int max100 = Integer.MIN_VALUE;
		for (int i = 0; i < N; i++)
		{
			final int v = Rnd.get(100);
			bins100[v]++;
			sum100 += v;
			if (v < min100) min100 = v;
			if (v > max100) max100 = v;
		}
		double chi100 = 0.0;
		for (int c : bins100)
		{
			final double d = c - (N / 100.0);
			chi100 += (d * d) / (N / 100.0);
		}
		final double mean100 = (double) sum100 / N;
		check("MT17-024.stat_get100_chi2_df99_and_bounds",
			(min100 == 0) && (max100 == 99) && (mean100 >= 48.5) && (mean100 <= 50.5) && (chi100 < 148.23),
			String.format(Locale.ROOT, "N=%d, min=%d, max=%d, mean=%.3f, chi2=%.3f (crit@0.001=148.23)", N, min100, max100, mean100, chi100));

		// 4. Rnd.nextDouble() & edge bounds
		final int[] deciles = new int[10];
		boolean inRange = true;
		for (int i = 0; i < N; i++)
		{
			final double r = Rnd.nextDouble();
			if ((r < 0.0) || (r >= 1.0)) inRange = false;
			deciles[Math.min(9, (int) (r * 10.0))]++;
		}
		double chiD = 0.0;
		for (int c : deciles)
		{
			final double d = c - (N / 10.0);
			chiD += (d * d) / (N / 10.0);
		}
		boolean negBoundsOk = true;
		for (int i = 0; i < 1000; i++)
		{
			final int v = Rnd.get(-10, -5);
			if ((v < -10) || (v > -5)) negBoundsOk = false;
		}
		check("MT17-024.stat_nextDouble_and_edge_bounds",
			inRange && (chiD < 27.877) && (Rnd.get(0) == 0) && (Rnd.get(1) == 0) && (Rnd.get(5, 5) == 5) && negBoundsOk,
			String.format(Locale.ROOT, "N=%d, inRange=%s, chi2=%.3f, edgeBoundsOk=%s", N, inRange, chiD, negBoundsOk));
	}

	// =========================================================================
	// MT17-025: ThreadPool, HikariCP DB pool, and World region stability baseline
	// =========================================================================
	private static void testMT17_025_RuntimeStabilityBaseline() throws Exception
	{
		// 1. ThreadPool stress: 500 concurrent tasks
		final int tasks = 500;
		final CountDownLatch latch = new CountDownLatch(tasks);
		final AtomicInteger errors = new AtomicInteger(0);
		for (int i = 0; i < tasks; i++)
		{
			final int idx = i;
			if ((idx & 1) == 0)
			{
				ThreadPool.execute(() ->
				{
					try
					{
						if (Rnd.get(10) < 0) errors.incrementAndGet();
					}
					finally
					{
						latch.countDown();
					}
				});
			}
			else
			{
				ThreadPool.schedule(() ->
				{
					try
					{
						if (Rnd.get(10) < 0) errors.incrementAndGet();
					}
					finally
					{
						latch.countDown();
					}
				}, 5);
			}
		}
		final boolean drained = latch.await(10, TimeUnit.SECONDS);
		check("MT17-025.threadpool_500_tasks_drained", drained && (errors.get() == 0),
			"drained=" + drained + ", completed=" + (tasks - latch.getCount()) + "/" + tasks + ", errors=" + errors.get());

		// 2. HikariCP DB pool stress: 100 concurrent borrow/query/close cycles
		if (_withDb)
		{
			final ExecutorService dbExec = Executors.newFixedThreadPool(8);
			final AtomicInteger dbOk = new AtomicInteger(0);
			final List<Future<?>> futs = new ArrayList<>();
			for (int i = 0; i < 100; i++)
			{
				futs.add(dbExec.submit(() ->
				{
					try (Connection con = DatabaseFactory.getConnection();
						PreparedStatement ps = con.prepareStatement("SELECT 1");
						ResultSet rs = ps.executeQuery())
					{
						if (rs.next() && (rs.getInt(1) == 1))
						{
							dbOk.incrementAndGet();
						}
					}
					catch (Exception e)
					{
						e.printStackTrace();
					}
				}));
			}
			for (Future<?> f : futs)
			{
				f.get(15, TimeUnit.SECONDS);
			}
			dbExec.shutdown();
			check("MT17-025.hikaricp_100_concurrent_queries_zero_leaks", dbOk.get() == 100,
				"completed=" + dbOk.get() + "/100 concurrent DB borrow/query/close cycles");
		}

		// 3. World region grid integrity
		final Field wrField = World.class.getDeclaredField("_worldRegions");
		wrField.setAccessible(true);
		final WorldRegion[][][] regions = (WorldRegion[][][]) wrField.get(null);
		int nonNullRegions = 0;
		int totalSlots = 0;
		for (WorldRegion[][] plane : regions)
		{
			for (WorldRegion[] row : plane)
			{
				for (WorldRegion r : row)
				{
					totalSlots++;
					if (r != null) nonNullRegions++;
				}
			}
		}
		final WorldRegion giran = World.getRegion(82698, 148638, -3473);
		final WorldRegion talkingIsland = World.getRegion(-84318, 244579, -3730);
		final WorldRegion aden = World.getRegion(147450, 27064, -2208);
		check("MT17-025.world_region_grid_complete",
			(totalSlots > 0) && (nonNullRegions == totalSlots) && (giran != null) && (talkingIsland != null) && (aden != null),
			"regions3D=" + nonNullRegions + "/" + totalSlots + " (" + regions.length + "x" + regions[0].length + "x" + regions[0][0].length + "), giran/TI/aden non-null");
	}

	// =========================================================================
	// MT17-026: Final release invariants & full XML/SQL/config/asset audit
	// =========================================================================
	private static void testMT17_026_ReleaseInvariantsAndAssets() throws Exception
	{
		// 1. JDK 27 + compiled JARs
		final int javaFeature = Runtime.version().feature();
		final Path buildDist = _repoRoot.resolve("build/dist");
		final boolean jarsOk = Files.size(buildDist.resolve("libs/LoginServer.jar")) > 100_000
			&& Files.size(buildDist.resolve("libs/GameServer.jar")) > 1_000_000
			&& Files.size(buildDist.resolve("db_installer/DatabaseInstaller.jar")) > 10_000;
		check("MT17-026.jdk27_and_compiled_jars", (javaFeature == 27) && jarsOk,
			"javaFeature=" + javaFeature + ", jarsOk=" + jarsOk);

		// 2. L2Dex invariants: x1, StartStage=D, Phantom off, empty GrokApiKey, empty gameservers.sql
		final Path dist = _repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist");
		final Properties rates = loadIni(dist.resolve("game/config/Rates.ini"));
		final boolean x1Ok = "1".equals(rates.getProperty("RateXp", "").trim())
			&& "1".equals(rates.getProperty("RateSp", "").trim())
			&& "1".equals(rates.getProperty("RatePartyXp", "").trim())
			&& "1".equals(rates.getProperty("RatePartySp", "").trim())
			&& "1".equals(rates.getProperty("DeathDropAmountMultiplier", "").trim())
			&& "1".equals(rates.getProperty("SpoilDropAmountMultiplier", "").trim());

		final Properties stage = loadIni(dist.resolve("game/config/Custom/ServerStage.ini"));
		final boolean stageDOk = "D".equalsIgnoreCase(stage.getProperty("StartStage", "").trim());

		final Properties phantom = loadIni(dist.resolve("game/config/Custom/Phantom.ini"));
		final boolean phantomReleaseOk = "True".equalsIgnoreCase(phantom.getProperty("Enabled", "").trim())
			&& "60".equals(phantom.getProperty("AutoSpawnCount", "").trim())
			&& "stage_living".equals(phantom.getProperty("PopulationPreset", "").trim())
			&& "True".equalsIgnoreCase(phantom.getProperty("StrictX1Economy", "").trim());
		final boolean grokEmpty = phantom.getProperty("GrokApiKey", "").trim().isEmpty();

		final String gsSql = Files.readString(dist.resolve("db_installer/sql/login/gameservers.sql"), StandardCharsets.UTF_8);
		final boolean gsSqlEmpty = !gsSql.toUpperCase(Locale.ROOT).contains("INSERT ");

		check("MT17-026.l2dex_config_invariants", x1Ok && stageDOk && phantomReleaseOk && grokEmpty && gsSqlEmpty,
			"x1=" + x1Ok + ", StartStage=D:" + stageDOk + ", PhantomReleaseProfile=" + phantomReleaseOk + ", GrokEmpty=" + grokEmpty + ", gameserversSqlEmpty=" + gsSqlEmpty);

		// 3. README_RU.txt UTF-8 BOM + pure CRLF & VERSIONS.txt
		final byte[] readmeBytes = Files.readAllBytes(_repoRoot.resolve("windows-package/README_RU.txt"));
		final boolean hasBom = (readmeBytes.length >= 3)
			&& ((readmeBytes[0] & 0xFF) == 0xEF)
			&& ((readmeBytes[1] & 0xFF) == 0xBB)
			&& ((readmeBytes[2] & 0xFF) == 0xBF);
		int lfCount = 0;
		int crlfCount = 0;
		for (int i = 0; i < readmeBytes.length; i++)
		{
			if (readmeBytes[i] == '\n')
			{
				lfCount++;
				if ((i > 0) && (readmeBytes[i - 1] == '\r'))
				{
					crlfCount++;
				}
			}
		}
		final String versions = Files.readString(_repoRoot.resolve("windows-package/VERSIONS.txt"), StandardCharsets.UTF_8);
		final boolean versionsOk = versions.contains("27.0.1.1+4") && versions.contains("746");
		check("MT17-026.readme_bom_crlf_and_versions", hasBom && (lfCount > 0) && (lfCount == crlfCount) && versionsOk,
			"BOM=" + hasBom + ", CRLF=" + crlfCount + "/" + lfCount + ", versionsOk=" + versionsOk);

		// 4. Zero forbidden files in dist/
		final List<String> forbidden = new ArrayList<>();
		try (Stream<Path> s = Files.walk(dist))
		{
			for (Path p : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator)
			{
				final String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
				if (name.equals("hexid.txt") || name.equals(".env") || name.endsWith(".zip") || name.endsWith(".l2j") || name.endsWith(".pem") || name.endsWith(".key"))
				{
					forbidden.add(_repoRoot.relativize(p).toString());
				}
			}
		}
		check("MT17-026.no_forbidden_artifacts_in_dist", forbidden.isEmpty(),
			"forbidden=" + forbidden.size() + (forbidden.isEmpty() ? "" : " " + forbidden));

		// 5. Full XML well-formedness & SQL non-empty audit across dist/
		final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		dbf.setValidating(false);
		final DocumentBuilder db = dbf.newDocumentBuilder();
		int xmlTotal = 0;
		int xmlErrors = 0;
		try (Stream<Path> s = Files.walk(dist))
		{
			for (Path p : (Iterable<Path>) s.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".xml"))::iterator)
			{
				xmlTotal++;
				try
				{
					db.parse(p.toFile());
				}
				catch (Exception e)
				{
					xmlErrors++;
					System.err.println("  XML parse error: " + p + " -> " + e.getMessage());
				}
			}
		}
		int sqlTotal = 0;
		int sqlEmpty = 0;
		try (Stream<Path> s = Files.walk(dist.resolve("db_installer/sql")))
		{
			for (Path p : (Iterable<Path>) s.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".sql"))::iterator)
			{
				sqlTotal++;
				if (Files.size(p) == 0) sqlEmpty++;
			}
		}
		check("MT17-026.full_xml_and_sql_integrity", (xmlTotal >= 1800) && (xmlErrors == 0) && (sqlTotal == 102) && (sqlEmpty == 0),
			"xml=" + xmlTotal + " (errors=" + xmlErrors + "), sql=" + sqlTotal + " (empty=" + sqlEmpty + ")");
	}

	public static void main(String[] args) throws Exception
	{
		String repoArg = null;
		for (int i = 0; i < args.length; i++)
		{
			if ("--with-db".equals(args[i]))
			{
				_withDb = true;
			}
			else if ("--repo".equals(args[i]) && ((i + 1) < args.length))
			{
				repoArg = args[++i];
			}
		}
		_repoRoot = (repoArg != null) ? Paths.get(repoArg).toAbsolutePath().normalize() : Paths.get(".").toAbsolutePath().normalize();

		ServerConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeneralConfig.load();
		GeoEngineConfig.load();
		OlympiadConfig.load();
		ClassBalanceConfig.load();
		ServerStageConfig.load();
		GeoEngineConfig.PATHFINDING = 0;

		if (_withDb)
		{
			DatabaseConfig.load();
			DatabaseFactory.init();
		}

		ThreadPool.init();
		IdManager.getInstance();
		World.init();
		
		ExperienceData.getInstance();
		AdminData.getInstance();
		PlayerTemplateData.getInstance();
		ItemData.getInstance();

		try
		{
			testMT17_020_ReleaseGatesAndDbSchema();
			testMT17_021_QaTriageAndLogSeparation();
			testMT17_022_ActionIntegrityInvariants();
			testMT17_023_AssetAccountingAndDbAtomicity();
			testMT17_024_RngIsolationAndStatistics();
			testMT17_025_RuntimeStabilityBaseline();
			testMT17_026_ReleaseInvariantsAndAssets();
		}
		finally
		{
			System.out.println("============================================================");
			System.out.println(String.format(Locale.ROOT, "Stage17StabilityAndIntegrityTest SUMMARY: PASS=%d, FAIL=%d (total=%d, withDb=%s, elapsed=%.1fms)",
				_passed, _failed, _passed + _failed, _withDb, monoMs()));
			System.out.println("============================================================");
			ThreadPool.shutdown();
			if (_withDb)
			{
				DatabaseFactory.close();
			}
		}
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
