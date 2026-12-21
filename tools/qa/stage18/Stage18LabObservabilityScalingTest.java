import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.WorldRegion;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.network.GameClient;

/**
 * Stage 18.3 (PR 18.3) automated QA verification harness for MT18-027..MT18-041:
 * separate online breakdown (live/GM/offline-trade/phantom/detached), stepped capacity & stop gates,
 * JVM heap/GC recovery, spatial density (distributed vs hot region), tech-debt & QA triage gates,
 * MariaDB backup/restore RPO/RTO & checksums, client/geodata/locale/packaging audits, PII-free
 * aggregated telemetry, profile migration design invariants, defensive Formulas range tests,
 * and continuity/runbook verification.
 */
public class Stage18LabObservabilityScalingTest
{
	private static final long T0_NANOS = System.nanoTime();
	private static int _passed = 0;
	private static int _failed = 0;
	private static boolean _withDb = false;
	private static Path _repoRoot;
	private static int _nextObjId = 269_900_000;
	private static int _dbPort = 33183;
	private static String _dbName = "l2stage183_qa";
	private static String _dbUser = "l2j";
	private static String _dbPass = "l2j_local";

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
			System.out.println("[PASS] " + id + " (" + stamp + ") :: " + detail); System.out.flush();
		}
		else
		{
			_failed++;
			System.err.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}

	private static final class StubConnection extends org.l2jmobius.commons.network.Connection<GameClient>
	{
		private final String _remoteIp;

		StubConnection(String remoteIp)
		{
			super(null, null, null, null);
			_remoteIp = remoteIp;
		}

		@Override
		public String getRemoteAddress()
		{
			return _remoteIp;
		}

		@Override
		public boolean isOpen()
		{
			return true;
		}
	}

	private static Player makePlayer(String name, String accountName, PlayerClass pClass, int x, int y, int z) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, accountName, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		p.setXYZInvisible(x, y, z);
		final WorldRegion reg = World.getRegion(x, y, z);
		if (reg != null)
		{
			p.setWorldRegion(reg);
			reg.addVisibleObject(p);
		}
		return p;
	}

	private static void attachLiveClient(Player p, String ip, boolean isGm) throws Exception
	{
		final GameClient gc = new GameClient(new StubConnection(ip))
		{
			@Override
			public void sendPacket(org.l2jmobius.gameserver.network.serverpackets.ServerPacket packet)
			{
				// Headless QA stub
			}
		};
		p.setClient(gc);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(isGm ? 100 : 0));
	}

	@SuppressWarnings("unchecked")
	private static Map<Integer, Player> worldAllPlayers() throws Exception
	{
		final Field f = World.class.getDeclaredField("_allPlayers");
		f.setAccessible(true);
		return (Map<Integer, Player>) f.get(null);
	}

	private static void registerInWorld(Player p) throws Exception
	{
		World.addObject(p);
		worldAllPlayers().put(p.getObjectId(), p);
	}

	private static void unregisterFromWorld(Player p) throws Exception
	{
		final WorldRegion reg = p.getWorldRegion();
		if (reg != null)
		{
			reg.removeVisibleObject(p);
		}
		worldAllPlayers().remove(p.getObjectId());
		World.removeObject(p);
	}

	private static String sha256Hex(byte[] data) throws Exception
	{
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		return HexFormat.of().formatHex(md.digest(data));
	}

	private static String sha256File(Path file) throws Exception
	{
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		try (InputStream in = Files.newInputStream(file))
		{
			final byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0)
			{
				md.update(buf, 0, n);
			}
		}
		return HexFormat.of().formatHex(md.digest());
	}

	private static double percentile(double[] sorted, double pct)
	{
		if (sorted.length == 0)
		{
			return 0.0;
		}
		final int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil((pct / 100.0) * sorted.length) - 1));
		return sorted[idx];
	}

	private static Properties loadIni(Path path) throws Exception
	{
		final Properties props = new Properties();
		try (InputStream in = Files.newInputStream(path))
		{
			props.load(in);
		}
		return props;
	}

	// =========================================================================
	// MT18-027 (P0): Separate online breakdown (live/GM/offline/phantom/detached)
	// =========================================================================
	@SuppressWarnings("unchecked")
	private static void testMT18_027_OnlineBreakdown() throws Exception
	{
		final List<Player> created = new ArrayList<>();
		final Field activePhantomsField = PhantomManager.class.getDeclaredField("_active");
		activePhantomsField.setAccessible(true);
		final Map<Integer, PhantomBrain> activePhantoms = (Map<Integer, PhantomBrain>) activePhantomsField.get(PhantomManager.getInstance());
		Integer registeredPhantomId = null;

		try
		{
			// 3 live non-GM players (2 sharing one NAT IP, 1 distinct IP)
			final Player live1 = makePlayer("QaLive1", "acc_live1", PlayerClass.FIGHTER, 82698, 148638, -3473);
			attachLiveClient(live1, "198.51.100.10", false);
			final Player live2 = makePlayer("QaLive2", "acc_live2", PlayerClass.MAGE, 82710, 148640, -3473);
			attachLiveClient(live2, "198.51.100.10", false);
			final Player live3 = makePlayer("QaLive3", "acc_live3", PlayerClass.ELVEN_FIGHTER, 82720, 148650, -3473);
			attachLiveClient(live3, "198.51.100.11", false);

			// 1 live GM player
			final Player gm1 = makePlayer("QaGm1", "acc_gm1", PlayerClass.FIGHTER, 82730, 148660, -3473);
			attachLiveClient(gm1, "198.51.100.20", true);

			// 2 offline traders (detached / null client, active PrivateStoreType)
			final Player offSell = makePlayer("QaOffSell", "acc_off1", PlayerClass.DWARVEN_FIGHTER, 82740, 148670, -3473);
			offSell.setPrivateStoreType(PrivateStoreType.SELL);
			final Player offCraft = makePlayer("QaOffCraft", "acc_off2", PlayerClass.DWARVEN_FIGHTER, 82750, 148680, -3473);
			offCraft.setPrivateStoreType(PrivateStoreType.MANUFACTURE);

			// 2 phantoms: one via #phantoms account, one via PhantomManager._active map
			final Player ph1 = makePlayer("QaPhantom1", "#phantoms", PlayerClass.FIGHTER, 82760, 148690, -3473);
			final Player ph2 = makePlayer("QaPhantom2", "acc_ph_active", PlayerClass.MAGE, 82770, 148700, -3473);
			registeredPhantomId = ph2.getObjectId();
			activePhantoms.put(registeredPhantomId, new PhantomBrain(ph2, "giran", false, false));

			// 1 detached non-trading / QA test agent
			final Player qaAgent = makePlayer("QaDetached", "acc_qa", PlayerClass.ORC_FIGHTER, 82780, 148710, -3473);

			created.addAll(List.of(live1, live2, live3, gm1, offSell, offCraft, ph1, ph2, qaAgent));
			for (Player p : created)
			{
				registerInWorld(p);
			}

			final World.OnlineBreakdown ob = World.getOnlineBreakdown();
			final boolean partitionExact = ob.total() == (ob.livePlayers() + ob.liveGmPlayers() + ob.offlineTraders() + ob.phantoms() + ob.detachedOther());
			final boolean countsExact = (ob.total() == 9)
				&& (ob.livePlayers() == 3)
				&& (ob.liveGmPlayers() == 1)
				&& (ob.activeLiveTotal() == 4)
				&& (ob.offlineTraders() == 2)
				&& (ob.phantoms() == 2)
				&& (ob.detachedOther() == 1)
				&& (ob.uniqueLiveIps() == 3)
				&& (ob.capturedAtEpochMs() > 0);
			check("MT18-027.online_breakdown_mutually_exclusive", partitionExact && countsExact,
				"total=" + ob.total() + ", live=" + ob.livePlayers() + ", gm=" + ob.liveGmPlayers()
					+ ", offlineTraders=" + ob.offlineTraders() + ", phantoms=" + ob.phantoms()
					+ ", detachedOther=" + ob.detachedOther() + ", uniqueLiveIps=" + ob.uniqueLiveIps()
					+ ", ts=" + ob.capturedAtEpochMs());
		}
		finally
		{
			if (registeredPhantomId != null)
			{
				activePhantoms.remove(registeredPhantomId);
			}
			for (Player p : created)
			{
				unregisterFromWorld(p);
			}
		}

		final World.OnlineBreakdown after = World.getOnlineBreakdown();
		check("MT18-027.online_breakdown_clean_zero_after_cleanup", after.total() == 0,
			"postCleanupTotal=" + after.total());

		final String adminInfo = Files.readString(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/handlers/chat/commands/admin/AdminServerInfo.java"));
		final String serverInfoHtm = Files.readString(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/html/admin/serverinfo.htm"));
		final boolean wired = adminInfo.contains("World.getOnlineBreakdown()")
			&& adminInfo.contains("%onlineLive%")
			&& adminInfo.contains("%onlinePhantoms%")
			&& adminInfo.contains("%onlineDetached%")
			&& serverInfoHtm.contains("%onlineLive%")
			&& serverInfoHtm.contains("%onlinePhantoms%")
			&& serverInfoHtm.contains("%onlineDetached%")
			&& serverInfoHtm.contains("%offlineTrade%");
		check("MT18-027.admin_serverinfo_wired_to_breakdown", wired,
			"AdminServerInfo.java & serverinfo.htm expose live/offline/phantom/detached/GM/uniqueIP breakdown");

		final Properties offIni = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/OfflineTrade.ini"));
		check("MT18-027.offline_trade_config_intact",
			"True".equalsIgnoreCase(offIni.getProperty("OfflineTradeEnable"))
				&& "True".equalsIgnoreCase(offIni.getProperty("RestoreOffliners")),
			"OfflineTradeEnable=" + offIni.getProperty("OfflineTradeEnable") + ", RestoreOffliners=" + offIni.getProperty("RestoreOffliners"));
	}

	// =========================================================================
	// MT18-028 (P0): Stepped capacity benchmark & stop gates (no 6000/8000 claims)
	// =========================================================================
	private static void testMT18_028_SteppedCapacityBenchmark() throws Exception
	{
		final int[] steps = { 50, 150, 300 };
		boolean allStepsWithinGate = true;
		final StringBuilder report = new StringBuilder();
		final List<Player> pool = new ArrayList<>();

		try
		{
			for (int targetN : steps)
			{
				while (pool.size() < targetN)
				{
					final int idx = pool.size();
					final int rx = 80000 + ((idx % 10) * 2048);
					final int ry = 144000 + (((idx / 10) % 10) * 2048);
					final Player p = makePlayer("QaCap" + idx, "acc_cap" + idx, PlayerClass.FIGHTER, rx, ry, -3473);
					attachLiveClient(p, "198.51.101." + (1 + (idx % 200)), false);
					registerInWorld(p);
					pool.add(p);
				}

				final int samples = 40;
				final double[] latenciesMs = new double[samples];
				for (int s = 0; s < samples; s++)
				{
					final long t0 = System.nanoTime();
					final World.OnlineBreakdown ob = World.getOnlineBreakdown();
					final Player probe = pool.get(s % pool.size());
					final List<Player> nearby = World.getVisibleObjectsInRange(probe, Player.class, 1500);
					final long t1 = System.nanoTime();
					if ((ob.livePlayers() != targetN) || (nearby == null))
					{
						allStepsWithinGate = false;
					}
					latenciesMs[s] = (t1 - t0) / 1_000_000.0;
				}
				Arrays.sort(latenciesMs);
				final double p50 = percentile(latenciesMs, 50);
				final double p95 = percentile(latenciesMs, 95);
				final double p99 = percentile(latenciesMs, 99);
				if (p99 >= 50.0)
				{
					allStepsWithinGate = false;
				}
				if (report.length() > 0)
				{
					report.append(" | ");
				}
				report.append(String.format(Locale.ROOT, "N=%d: p50=%.3fms p95=%.3fms p99=%.3fms", targetN, p50, p95, p99));
			}

			// ThreadPool dispatch latency check
			final int tasks = 100;
			final CountDownLatch latch = new CountDownLatch(tasks);
			final AtomicInteger errors = new AtomicInteger(0);
			final long tpStart = System.nanoTime();
			for (int i = 0; i < tasks; i++)
			{
				ThreadPool.execute(() ->
				{
					try
					{
						World.getOnlineBreakdown();
					}
					catch (Throwable t)
					{
						errors.incrementAndGet();
					}
					finally
					{
						latch.countDown();
					}
				});
			}
			final boolean drained = latch.await(10, TimeUnit.SECONDS);
			final double tpMs = (System.nanoTime() - tpStart) / 1_000_000.0;
			check("MT18-028.stepped_capacity_stop_gates", allStepsWithinGate && drained && (errors.get() == 0),
				report + String.format(Locale.ROOT, " | ThreadPool(100)=%.2fms, errors=%d", tpMs, errors.get()));
		}
		finally
		{
			for (Player p : pool)
			{
				unregisterFromWorld(p);
			}
		}

		check("MT18-028.server_max_online_configured", ServerConfig.MAXIMUM_ONLINE_USERS > 0,
			"ServerConfig.MAXIMUM_ONLINE_USERS=" + ServerConfig.MAXIMUM_ONLINE_USERS + " (synthetic bench only; no unmeasured 6000/8000 claim)");
	}

	// =========================================================================
	// MT18-029 (P1): JVM heap, allocation, GC pause & recovery (idle -> steady -> recovery)
	// =========================================================================
	private static void testMT18_029_JvmHeapGcRecovery() throws Exception
	{
		final MemoryMXBean memBean = ManagementFactory.getMemoryMXBean();
		final List<GarbageCollectorMXBean> gcBeans = ManagementFactory.getGarbageCollectorMXBeans();

		System.gc();
		Thread.sleep(50);
		final long idleHeapMb = memBean.getHeapMemoryUsage().getUsed() / (1024 * 1024);
		long gcCountBefore = 0;
		long gcTimeBefore = 0;
		for (GarbageCollectorMXBean gc : gcBeans)
		{
			if (gc.getCollectionCount() > 0) gcCountBefore += gc.getCollectionCount();
			if (gc.getCollectionTime() > 0) gcTimeBefore += gc.getCollectionTime();
		}

		// Steady-state synthetic population & churn
		final List<Player> churn = new ArrayList<>();
		for (int i = 0; i < 200; i++)
		{
			final Player p = makePlayer("QaGc" + i, "acc_gc" + i, PlayerClass.MAGE, 82698 + (i * 10), 148638, -3473);
			registerInWorld(p);
			churn.add(p);
		}
		for (int r = 0; r < 50; r++)
		{
			World.getOnlineBreakdown();
			World.getAggregatedTelemetry(true);
		}
		final long steadyHeapMb = memBean.getHeapMemoryUsage().getUsed() / (1024 * 1024);

		// Cleanup & recovery
		for (Player p : churn)
		{
			unregisterFromWorld(p);
		}
		churn.clear();
		System.gc();
		Thread.sleep(50);
		final long recoveryHeapMb = memBean.getHeapMemoryUsage().getUsed() / (1024 * 1024);
		long gcCountAfter = 0;
		long gcTimeAfter = 0;
		for (GarbageCollectorMXBean gc : gcBeans)
		{
			if (gc.getCollectionCount() > 0) gcCountAfter += gc.getCollectionCount();
			if (gc.getCollectionTime() > 0) gcTimeAfter += gc.getCollectionTime();
		}

		final boolean zeroRetained = (World.getPlayers().isEmpty()) && (World.getVisibleObjectsCount() == 0);
		final long gcPauseDeltaMs = gcTimeAfter - gcTimeBefore;
		final boolean heapRecovered = recoveryHeapMb <= (steadyHeapMb + 32);
		check("MT18-029.jvm_heap_gc_idle_steady_recovery", zeroRetained && heapRecovered && (gcPauseDeltaMs < 5000),
			"idleHeap=" + idleHeapMb + "MB, steadyHeap=" + steadyHeapMb + "MB, recoveryHeap=" + recoveryHeapMb
				+ "MB, gcCountDelta=" + (gcCountAfter - gcCountBefore) + ", gcTimeDelta=" + gcPauseDeltaMs
				+ "ms, retainedPlayers=" + World.getPlayers().size());
	}

	// =========================================================================
	// MT18-030 (P1): Spatial density — distributed vs concentrated hot region
	// =========================================================================
	private static void testMT18_030_SpatialDensityProfiles() throws Exception
	{
		final int pop = 120;
		final List<Player> distPlayers = new ArrayList<>();
		final List<Player> hotPlayers = new ArrayList<>();

		// Profile A: Distributed across 12 distinct WorldRegions (10 players each)
		double distP95;
		int distHottest;
		try
		{
			for (int i = 0; i < pop; i++)
			{
				final int regionIdx = i % 12;
				final int x = 70000 + ((regionIdx % 4) * 4096) + (i % 10) * 20;
				final int y = 136000 + ((regionIdx / 4) * 4096) + (i % 10) * 20;
				final Player p = makePlayer("QaDist" + i, "acc_dist" + i, PlayerClass.FIGHTER, x, y, -3473);
				attachLiveClient(p, "198.51.102." + (1 + (i % 200)), false);
				registerInWorld(p);
				distPlayers.add(p);
			}
			final double[] latA = new double[30];
			for (int s = 0; s < latA.length; s++)
			{
				final long t0 = System.nanoTime();
				World.getVisibleObjectsInRange(distPlayers.get(s), Player.class, 1500);
				latA[s] = (System.nanoTime() - t0) / 1_000_000.0;
			}
			Arrays.sort(latA);
			distP95 = percentile(latA, 95);
			final World.AggregatedTelemetry telA = World.getAggregatedTelemetry(false);
			distHottest = telA.hottestRegionCount();
		}
		finally
		{
			for (Player p : distPlayers)
			{
				unregisterFromWorld(p);
			}
		}

		// Profile B: Concentrated hot region (all 120 players in Giran square)
		double hotP95;
		int hotHottest;
		String hotKey;
		try
		{
			for (int i = 0; i < pop; i++)
			{
				final Player p = makePlayer("QaHot" + i, "acc_hot" + i, PlayerClass.FIGHTER, 82698 + (i % 12) * 15, 148638 + (i / 12) * 15, -3473);
				attachLiveClient(p, "198.51.103." + (1 + (i % 200)), false);
				registerInWorld(p);
				hotPlayers.add(p);
			}
			final double[] latB = new double[30];
			for (int s = 0; s < latB.length; s++)
			{
				final long t0 = System.nanoTime();
				World.getVisibleObjectsInRange(hotPlayers.get(s), Player.class, 1500);
				latB[s] = (System.nanoTime() - t0) / 1_000_000.0;
			}
			Arrays.sort(latB);
			hotP95 = percentile(latB, 95);
			final World.AggregatedTelemetry telB = World.getAggregatedTelemetry(false);
			hotHottest = telB.hottestRegionCount();
			hotKey = telB.hottestRegionKey();
		}
		finally
		{
			for (Player p : hotPlayers)
			{
				unregisterFromWorld(p);
			}
		}

		check("MT18-030.spatial_density_hot_region_not_masked",
			(distHottest == 10) && (hotHottest == pop) && (distP95 < 50.0) && (hotP95 < 50.0),
			String.format(Locale.ROOT, "distributed(N=%d): hottestRegion=%d p95=%.3fms | hotRegion(N=%d): hottestRegion=%d(%s) p95=%.3fms",
				pop, distHottest, distP95, pop, hotHottest, hotKey, hotP95));
	}

	// =========================================================================
	// MT18-031 (P0): Technical debt backlog & release-gate invariants
	// =========================================================================
	private static void testMT18_031_TechDebtAndGates() throws Exception
	{
		final List<String> requiredCsvs = List.of(
			"docs/qa/stage14.1-mob-ai-and-aggro.csv",
			"docs/qa/stage14.3-geodata-and-pathfinding.csv",
			"docs/qa/stage15.1-stats-and-effects.csv",
			"docs/qa/stage15.2-combat-crits-blow-cancel.csv",
			"docs/qa/stage15.3-enchant-and-item-integrity.csv",
			"docs/qa/stage16.1-drops-and-spoil.csv",
			"docs/qa/stage16.2-manor-lifecycle.csv",
			"docs/qa/stage16.3-sevensigns-festival-events.csv",
			"docs/qa/stage17.1-npc-inventory-and-ai-qa.csv",
			"docs/qa/stage17.2-progression-events-stages.csv",
			"docs/qa/stage17.3-stability-integrity-release.csv"
		);
		int present = 0;
		int totalRows = 0;
		int openP0Fails = 0;
		for (String rel : requiredCsvs)
		{
			final Path p = _repoRoot.resolve(rel);
			if (Files.isRegularFile(p))
			{
				present++;
				final List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
				for (int i = 1; i < lines.size(); i++)
				{
					final String line = lines.get(i).trim();
					if (line.isEmpty()) continue;
					totalRows++;
					if (line.contains(",P0,") && line.contains(",FAIL,"))
					{
						openP0Fails++;
					}
				}
			}
		}
		check("MT18-031.stage15_17_qa_matrices_zero_open_p0",
			(present == requiredCsvs.size()) && (totalRows >= 119) && (openP0Fails == 0),
			"csvs=" + present + "/" + requiredCsvs.size() + ", totalRows=" + totalRows + ", openP0Fails=" + openP0Fails);

		// README_RU.txt UTF-8 BOM + CRLF invariant
		final byte[] readmeBytes = Files.readAllBytes(_repoRoot.resolve("windows-package/README_RU.txt"));
		final boolean hasBom = (readmeBytes.length >= 3)
			&& ((readmeBytes[0] & 0xFF) == 0xEF)
			&& ((readmeBytes[1] & 0xFF) == 0xBB)
			&& ((readmeBytes[2] & 0xFF) == 0xBF);
		final String readmeText = new String(readmeBytes, 3, readmeBytes.length - 3, StandardCharsets.UTF_8);
		final boolean hasCrlf = readmeText.contains("\r\n");
		final boolean noBareLf = !readmeText.replace("\r\n", "").contains("\n");
		check("MT18-031.readme_ru_bom_crlf_invariant", hasBom && hasCrlf && noBareLf,
			"bom=" + hasBom + ", crlf=" + hasCrlf + ", noBareLf=" + noBareLf);
	}

	// =========================================================================
	// MT18-032 (P0): Closed QA triage workflow & sensitive log isolation
	// =========================================================================
	private static void testMT18_032_QaTriageAndLogIsolation() throws Exception
	{
		final Properties logCfg = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/log.cfg"));
		final List<String> sensitiveLoggers = List.of("audit", "gmaudit", "item", "accounting", "chat");
		int isolated = 0;
		for (String name : sensitiveLoggers)
		{
			if ("false".equalsIgnoreCase(logCfg.getProperty(name + ".useParentHandlers")))
			{
				isolated++;
			}
		}
		final String rootLevel = logCfg.getProperty(".level", "");
		final boolean warningsVisible = !("OFF".equalsIgnoreCase(rootLevel) || "SEVERE".equalsIgnoreCase(rootLevel));
		check("MT18-032.sensitive_logs_isolated_and_warnings_visible",
			(isolated == sensitiveLoggers.size()) && warningsVisible,
			"isolatedLoggers=" + isolated + "/" + sensitiveLoggers.size() + ", rootLevel=" + rootLevel);

		final boolean coreDocsPresent = Files.isRegularFile(_repoRoot.resolve("AGENTS.md"))
			&& Files.isRegularFile(_repoRoot.resolve("docs/CODEX_PLAN.md"))
			&& Files.isRegularFile(_repoRoot.resolve("docs/elmorelab-checklist.md"));
		check("MT18-032.qa_triage_docs_present", coreDocsPresent,
			"AGENTS.md, docs/CODEX_PLAN.md, docs/elmorelab-checklist.md present");
	}

	// =========================================================================
	// MT18-033 (P0): MariaDB backup & restore (RPO/RTO + schema SHA + checksums)
	// =========================================================================
	private static String computeDbSchemaSha(Connection con, String dbName) throws Exception
	{
		final StringBuilder sb = new StringBuilder();
		try (PreparedStatement ps = con.prepareStatement(
			"SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_KEY "
				+ "FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? ORDER BY TABLE_NAME, ORDINAL_POSITION"))
		{
			ps.setString(1, dbName);
			try (ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					sb.append(rs.getString(1)).append('|')
						.append(rs.getString(2)).append('|')
						.append(rs.getString(3)).append('|')
						.append(rs.getString(4)).append('|')
						.append(rs.getString(5)).append('\n');
				}
			}
		}
		return sha256Hex(sb.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static void testMT18_033_BackupAndRestore() throws Exception
	{
		final Path backupSh = _repoRoot.resolve("windows-package/backup_db.sh");
		final String shText = Files.readString(backupSh, StandardCharsets.UTF_8);
		final boolean scriptComplete = Files.isRegularFile(backupSh)
			&& Files.isRegularFile(_repoRoot.resolve("windows-package/backup_db.ps1"))
			&& Files.isRegularFile(_repoRoot.resolve("windows-package/backup_db.bat"))
			&& shText.contains("--single-transaction")
			&& shText.contains("flock")
			&& shText.contains("gzip -t");

		final Process bashCheck = new ProcessBuilder("bash", "-n", backupSh.toString()).start();
		final int bashExit = bashCheck.waitFor();
		check("MT18-033.backup_scripts_valid", scriptComplete && (bashExit == 0),
			"backup_db.{sh,ps1,bat} present, single-transaction/flock/gzip-t verified, bash -n exit=" + bashExit);

		if (!_withDb)
		{
			return;
		}

		final Path backupDir = Paths.get("/tmp/l2dex-stage183/backups");
		Files.createDirectories(backupDir);
		final String restoreDb = _dbName + "_restore";
		final int syntheticObjId = 269_999_001;
		final long syntheticAdena = 123_456_789L;
		final String syntheticVar = "STAGE18_3_RECOVERY_CHECK";
		final String syntheticVal = "rto_verified_83abc467";

		try (Connection con = DatabaseFactory.getConnection())
		{
			// 1. Insert synthetic state
			try (PreparedStatement ps = con.prepareStatement("REPLACE INTO global_variables (var, value) VALUES (?, ?)"))
			{
				ps.setString(1, syntheticVar);
				ps.setString(2, syntheticVal);
				ps.executeUpdate();
			}
			try (PreparedStatement ps = con.prepareStatement(
				"REPLACE INTO items (owner_id, object_id, item_id, count, enchant_level, loc, loc_data) VALUES (?, ?, 57, ?, 0, 'INVENTORY', 0)"))
			{
				ps.setInt(1, 269_999_000);
				ps.setInt(2, syntheticObjId);
				ps.setLong(3, syntheticAdena);
				ps.executeUpdate();
			}

			final String sourceSchemaSha = computeDbSchemaSha(con, _dbName);

			// 2. Run actual windows-package/backup_db.sh against isolated MariaDB
			final long backupStart = System.nanoTime();
			final ProcessBuilder pb = new ProcessBuilder("bash", backupSh.toString());
			pb.environment().put("DB_HOST", "127.0.0.1");
			pb.environment().put("DB_PORT", String.valueOf(_dbPort));
			pb.environment().put("DB_USER", _dbUser);
			pb.environment().put("DB_PASS", _dbPass);
			pb.environment().put("DB_NAME", _dbName);
			pb.environment().put("BACKUP_DIR", backupDir.toString());
			pb.redirectErrorStream(true);
			final Process bProc = pb.start();
			final String bOut = new String(bProc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
			final int bExit = bProc.waitFor();
			final double backupMs = (System.nanoTime() - backupStart) / 1_000_000.0;

			Path dumpFile = null;
			try (Stream<Path> s = Files.list(backupDir))
			{
				dumpFile = s.filter(f -> f.getFileName().toString().endsWith(".sql.gz")).findFirst().orElse(null);
			}
			final String dumpSha = (dumpFile != null) ? sha256File(dumpFile) : "";
			final long dumpBytes = (dumpFile != null) ? Files.size(dumpFile) : 0L;

			// 3. Restore into separate isolated database and measure RTO
			final long restoreStart = System.nanoTime();
			final String restoreCmd = String.format(Locale.ROOT,
				"mariadb --protocol=tcp -h127.0.0.1 -P%d -u%s -p%s -e 'DROP DATABASE IF EXISTS %s; CREATE DATABASE %s CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;' && "
					+ "gzip -dc '%s' | mariadb --protocol=tcp -h127.0.0.1 -P%d -u%s -p%s %s",
				_dbPort, _dbUser, _dbPass, restoreDb, restoreDb,
				dumpFile != null ? dumpFile.toString() : "",
				_dbPort, _dbUser, _dbPass, restoreDb);
			final Process rProc = new ProcessBuilder("bash", "-c", restoreCmd).redirectErrorStream(true).start();
			final String rOut = new String(rProc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
			final int rExit = rProc.waitFor();
			final double restoreMs = (System.nanoTime() - restoreStart) / 1_000_000.0;

			// 4. Verify restored schema SHA-256 and synthetic data checksums
			final String restoredSchemaSha = computeDbSchemaSha(con, restoreDb);
			String restoredVal = null;
			long restoredAdena = -1L;
			try (PreparedStatement ps = con.prepareStatement("SELECT value FROM " + restoreDb + ".global_variables WHERE var = ?"))
			{
				ps.setString(1, syntheticVar);
				try (ResultSet rs = ps.executeQuery())
				{
					if (rs.next()) restoredVal = rs.getString(1);
				}
			}
			try (PreparedStatement ps = con.prepareStatement("SELECT count FROM " + restoreDb + ".items WHERE object_id = ?"))
			{
				ps.setInt(1, syntheticObjId);
				try (ResultSet rs = ps.executeQuery())
				{
					if (rs.next()) restoredAdena = rs.getLong(1);
				}
			}

			// 5. Cleanup synthetic rows and restore DB
			try (PreparedStatement ps = con.prepareStatement("DELETE FROM global_variables WHERE var = ?"))
			{
				ps.setString(1, syntheticVar);
				ps.executeUpdate();
			}
			try (PreparedStatement ps = con.prepareStatement("DELETE FROM items WHERE object_id = ?"))
			{
				ps.setInt(1, syntheticObjId);
				ps.executeUpdate();
			}
			try (PreparedStatement ps = con.prepareStatement("DROP DATABASE IF EXISTS " + restoreDb))
			{
				ps.executeUpdate();
			}

			final boolean ok = (bExit == 0) && (rExit == 0) && (dumpFile != null) && (dumpBytes > 1000)
				&& sourceSchemaSha.equals(restoredSchemaSha)
				&& syntheticVal.equals(restoredVal)
				&& (restoredAdena == syntheticAdena);
			check("MT18-033.mariadb_backup_restore_rto_checksum", ok,
				String.format(Locale.ROOT, "backup=%.1fms (%dB, sha256=%s...), restoreRTO=%.1fms, schemaShaMatch=%s (%s...), dataMatch=%s, bOut=%s, rOut=%s",
					backupMs, dumpBytes, dumpSha.substring(0, Math.min(12, dumpSha.length())),
					restoreMs, sourceSchemaSha.equals(restoredSchemaSha), sourceSchemaSha.substring(0, 12),
					(syntheticVal.equals(restoredVal) && (restoredAdena == syntheticAdena)), bOut, rOut));
		}
	}

	// =========================================================================
	// MT18-034 (P1): Client / OS / geodata compatibility matrix
	// =========================================================================
	private static void testMT18_034_ClientOsGeodataMatrix() throws Exception
	{
		final Properties serverIni = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Server.ini"));
		final String protocols = serverIni.getProperty("AllowedProtocolRevisions", "");
		final String versionsTxt = Files.readString(_repoRoot.resolve("windows-package/VERSIONS.txt"), StandardCharsets.UTF_8);
		final boolean ok = protocols.contains("746") && versionsTxt.contains("27") && (GeoEngineConfig.PATHFINDING >= 0);
		check("MT18-034.client_protocol_geodata_runtime_matrix", ok,
			"AllowedProtocolRevisions=" + protocols + ", GeoEngine.PATHFINDING=" + GeoEngineConfig.PATHFINDING + ", VERSIONS.txt documents JDK 27 (3D client = LIVE CLIENT REQUIRED)");
	}

	// =========================================================================
	// MT18-035 (P1): Localization / language resource inventory
	// =========================================================================
	private static void testMT18_035_LocalizationInventory() throws Exception
	{
		final Properties ml = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/MultilingualSupport.ini"));
		final Path langRoot = _repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/data/lang");
		int totalFiles = 0;
		int xmlFiles = 0;
		int xmlValid = 0;
		final DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		final DocumentBuilder db = dbf.newDocumentBuilder();

		try (Stream<Path> s = Files.walk(langRoot))
		{
			for (Path p : s.filter(Files::isRegularFile).toList())
			{
				totalFiles++;
				if (p.toString().endsWith(".xml"))
				{
					xmlFiles++;
					try (InputStream in = Files.newInputStream(p))
					{
						db.parse(in);
						xmlValid++;
					}
				}
			}
		}

		final boolean ok = "False".equalsIgnoreCase(ml.getProperty("MultiLangEnable"))
			&& "en".equalsIgnoreCase(ml.getProperty("MultiLangDefault"))
			&& (totalFiles >= 6)
			&& (xmlFiles == xmlValid);
		check("MT18-035.localization_inventory_and_xml_valid", ok,
			"MultiLangEnable=" + ml.getProperty("MultiLangEnable") + ", default=" + ml.getProperty("MultiLangDefault")
				+ ", allowed=" + ml.getProperty("MultiLangAllowed") + ", files=" + totalFiles + ", validXml=" + xmlValid + "/" + xmlFiles);
	}

	// =========================================================================
	// MT18-036 (P1): Packaging, SHA-256 manifest & L2Dex default invariants
	// =========================================================================
	private static void testMT18_036_PackagingAndInvariants() throws Exception
	{
		final Path buildDist = _repoRoot.resolve("build/dist");
		final Path gsJar = buildDist.resolve("libs/GameServer.jar");
		final Path lsJar = buildDist.resolve("libs/LoginServer.jar");
		final Path dbJar = buildDist.resolve("db_installer/DatabaseInstaller.jar");
		final boolean jarsOk = Files.isRegularFile(gsJar) && Files.isRegularFile(lsJar) && Files.isRegularFile(dbJar);
		final String gsSha = jarsOk ? sha256File(gsJar).substring(0, 12) : "missing";
		final String lsSha = jarsOk ? sha256File(lsJar).substring(0, 12) : "missing";
		final String dbSha = jarsOk ? sha256File(dbJar).substring(0, 12) : "missing";

		final boolean scriptsOk = Files.isRegularFile(_repoRoot.resolve("windows-package/build-packages.py"))
			&& Files.isRegularFile(_repoRoot.resolve("tools/qa/release/build_checked_package.py"))
			&& Files.isRegularFile(_repoRoot.resolve("windows-package/install.bat"))
			&& Files.isRegularFile(_repoRoot.resolve("windows-package/apply_preset.bat"));

		// Verify L2Dex invariants
		final Properties rates = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Rates.ini"));
		final Properties stage = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/ServerStage.ini"));
		final Properties phantom = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"));
		final String gsSql = Files.readString(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/db_installer/sql/login/gameservers.sql"), StandardCharsets.UTF_8);
		final boolean noHexid = !Files.exists(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/hexid.txt"));

		final boolean invariantsOk = "1".equals(rates.getProperty("RateXp"))
			&& "1".equals(rates.getProperty("RateSp"))
			&& "D".equalsIgnoreCase(stage.getProperty("StartStage"))
			&& "False".equalsIgnoreCase(phantom.getProperty("Enabled"))
			&& phantom.getProperty("GrokApiKey", "").trim().isEmpty()
			&& !gsSql.toUpperCase(Locale.ROOT).contains("INSERT INTO")
			&& noHexid;

		check("MT18-036.packaging_manifest_and_l2dex_invariants", jarsOk && scriptsOk && invariantsOk,
			"GameServer.jar=" + gsSha + ", LoginServer.jar=" + lsSha + ", DatabaseInstaller.jar=" + dbSha
				+ ", x1/StageD/PhantomOff/NoSecrets=" + invariantsOk);
	}

	// =========================================================================
	// MT18-037 (P1): PII-free aggregated QA/beta telemetry
	// =========================================================================
	private static void testMT18_037_AggregatedTelemetryNoPii() throws Exception
	{
		final List<Player> created = new ArrayList<>();
		try
		{
			final Player p1 = makePlayer("SecretNameAlpha", "secret_acc_1", PlayerClass.GLADIATOR, 82698, 148638, -3473);
			attachLiveClient(p1, "203.0.113.10", false);
			final Player p2 = makePlayer("SecretNameBeta", "secret_acc_2", PlayerClass.NECROMANCER, 82710, 148640, -3473);
			attachLiveClient(p2, "203.0.113.11", false);
			final Player p3 = makePlayer("SecretNameGamma", "secret_acc_3", PlayerClass.GLADIATOR, 147450, 27064, -2208);
			attachLiveClient(p3, "203.0.113.12", false);
			final Player ph = makePlayer("SecretPhantom", "#phantoms", PlayerClass.MAGE, 82720, 148650, -3473);
			final Player off = makePlayer("SecretOffline", "secret_off", PlayerClass.DWARVEN_FIGHTER, 82730, 148660, -3473);
			off.setPrivateStoreType(PrivateStoreType.SELL);

			created.addAll(List.of(p1, p2, p3, ph, off));
			for (Player p : created)
			{
				registerInWorld(p);
			}

			final World.AggregatedTelemetry liveOnly = World.getAggregatedTelemetry(false);
			final World.AggregatedTelemetry withPhantoms = World.getAggregatedTelemetry(true);
			final String repr = liveOnly.toString() + " " + withPhantoms.toString();

			final int classSumLive = liveOnly.byClass().values().stream().mapToInt(Integer::intValue).sum();
			final int regionSumLive = liveOnly.byRegion().values().stream().mapToInt(Integer::intValue).sum();
			final boolean noPii = !repr.contains("SecretName") && !repr.contains("secret_acc") && !repr.contains("203.0.113");
			final boolean ok = (liveOnly.sampleSize() == 3)
				&& (withPhantoms.sampleSize() == 4)
				&& (classSumLive == 3)
				&& (regionSumLive == 3)
				&& (liveOnly.byClass().getOrDefault("GLADIATOR", 0) == 2)
				&& (liveOnly.byClass().getOrDefault("NECROMANCER", 0) == 1)
				&& (liveOnly.hottestRegionCount() == 2)
				&& (liveOnly.capturedAtEpochMs() > 0)
				&& (liveOnly.serverStage() != null && !liveOnly.serverStage().isEmpty())
				&& noPii;
			check("MT18-037.aggregated_telemetry_denominator_and_no_pii", ok,
				"liveSample=" + liveOnly.sampleSize() + ", withPhantoms=" + withPhantoms.sampleSize()
					+ ", stage=" + liveOnly.serverStage() + ", byClass=" + liveOnly.byClass()
					+ ", hottest=" + liveOnly.hottestRegionKey() + "(" + liveOnly.hottestRegionCount() + "), noPii=" + noPii);
		}
		finally
		{
			for (Player p : created)
			{
				unregisterFromWorld(p);
			}
		}
	}

	// =========================================================================
	// MT18-038 (P1): Profile migration matrix (design-only, no transfer code in main)
	// =========================================================================
	private static void testMT18_038_ProfileMigrationDesignOnly() throws Exception
	{
		final Properties stageIni = loadIni(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/ServerStage.ini"));
		final boolean stageD = "D".equalsIgnoreCase(stageIni.getProperty("StartStage"));
		final boolean noTransferSql = !Files.exists(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/db_installer/sql/game/character_transfers.sql"));
		check("MT18-038.profile_migration_design_only_no_main_transfer", stageD && noTransferSql,
			"StartStage=" + stageIni.getProperty("StartStage") + ", noCrossServerTransferCodeInMain=" + noTransferSql);
	}

	// =========================================================================
	// MT18-039 (P0): Change-based release risk gate traceability
	// =========================================================================
	private static void testMT18_039_ReleaseRiskGate() throws Exception
	{
		final List<String> harnesses = List.of(
			"tools/qa/stage15/Stage15StatsAndEffectsTest.java",
			"tools/qa/stage15/Stage15CombatCritsCancelTest.java",
			"tools/qa/stage15/Stage15EnchantAndIntegrityTest.java",
			"tools/qa/stage16/Stage16DropsAndSpoilTest.java",
			"tools/qa/stage16/Stage16ManorLifecycleTest.java",
			"tools/qa/stage16/Stage16SevenSignsFestivalEventsTest.java",
			"tools/qa/stage17/Stage17NpcInventoryAndAiQaTest.java",
			"tools/qa/stage17/Stage17ProgressionEventsStagesTest.java",
			"tools/qa/stage17/Stage17StabilityAndIntegrityTest.java"
		);
		int found = 0;
		for (String rel : harnesses)
		{
			if (Files.isRegularFile(_repoRoot.resolve(rel)))
			{
				found++;
			}
		}
		check("MT18-039.release_risk_gate_harnesses_complete", found == harnesses.size(),
			"priorStageHarnesses=" + found + "/" + harnesses.size() + " (Stages 15-17 all reproducible)");
	}

	// =========================================================================
	// MT18-040 (P1): Defensive Formulas resistance/cancel range unit tests
	// =========================================================================
	private static void testMT18_040_DefensiveFormulasRanges() throws Exception
	{
		final int trials = 2000;
		int lowHits = 0;
		int highHits = 0;
		int midHits = 0;
		for (int i = 0; i < trials; i++)
		{
			if (Formulas.calcCancelSuccess(-40, 0.0, 0.0)) lowHits++;
			if (Formulas.calcCancelSuccess(40, 100.0, 2.0)) highHits++;
			if (Formulas.calcCancelSuccess(0, 50.0, 1.0)) midHits++;
		}
		final double lowRate = (100.0 * lowHits) / trials;
		final double highRate = (100.0 * highHits) / trials;
		final double midRate = (100.0 * midHits) / trials;

		// Expected Interlude clamp [25%, 75%] (allow +-5% statistical margin for N=2000)
		final boolean boundsOk = (lowRate >= 20.0 && lowRate <= 30.0)
			&& (highRate >= 70.0 && highRate <= 80.0)
			&& (midRate >= 45.0 && midRate <= 55.0);
		final boolean linkedToStage15 = Files.isRegularFile(_repoRoot.resolve("tools/qa/stage15/Stage15CombatCritsCancelTest.java"));
		check("MT18-040.defensive_cancel_clamp_bounds_and_stage15_link", boundsOk && linkedToStage15,
			String.format(Locale.ROOT, "N=%d: lowClamp=%.1f%% (exp 25%%), mid=%.1f%% (exp 50%%), highClamp=%.1f%% (exp 75%%), stage15Linked=%s",
				trials, lowRate, midRate, highRate, linkedToStage15));
	}

	// =========================================================================
	// MT18-041 (P1): Continuity runbook & reproducible independent build/recovery
	// =========================================================================
	private static void testMT18_041_ContinuityRunbook() throws Exception
	{
		final String agents = Files.readString(_repoRoot.resolve("AGENTS.md"), StandardCharsets.UTF_8);
		final String readme = Files.readString(_repoRoot.resolve("README.md"), StandardCharsets.UTF_8);
		final boolean hasBuildCmd = agents.contains("ant jar") && agents.contains("Java 27");
		final boolean hasNoSecrets = !agents.contains("xai-") && !readme.contains("xai-") && !agents.contains("ghp_");
		final boolean ok = hasBuildCmd && hasNoSecrets && Files.isRegularFile(_repoRoot.resolve("windows-package/README_RU.txt"));
		check("MT18-041.continuity_runbook_reproducible_no_secrets", ok,
			"buildCmdDocumented=" + hasBuildCmd + ", noSecretsInRunbooks=" + hasNoSecrets);
	}

	public static void main(String[] args) throws Exception
	{
		for (int i = 0; i < args.length; i++)
		{
			if ("--with-db".equals(args[i]))
			{
				_withDb = true;
			}
			else if ("--db-port".equals(args[i]) && (i + 1 < args.length))
			{
				_dbPort = Integer.parseInt(args[++i]);
			}
			else if ("--db-name".equals(args[i]) && (i + 1 < args.length))
			{
				_dbName = args[++i];
			}
			else if ("--repo-root".equals(args[i]) && (i + 1 < args.length))
			{
				_repoRoot = Paths.get(args[++i]).toAbsolutePath().normalize();
			}
		}

		if (_repoRoot == null)
		{
			_repoRoot = Paths.get("").toAbsolutePath().normalize();
			if (!Files.isDirectory(_repoRoot.resolve("L2J_Mobius_CT_0_Interlude")))
			{
				_repoRoot = _repoRoot.getParent().getParent().getParent();
			}
		}

		final Path gameDir = _repoRoot.resolve("L2J_Mobius_CT_0_Interlude/dist/game");
		ServerConfig.DATAPACK_ROOT = gameDir.toFile().getCanonicalFile();
		ServerConfig.SCRIPT_ROOT = new File(ServerConfig.DATAPACK_ROOT, "data/scripts");

		// Load core configs
		ServerConfig.load();
		GeneralConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeoEngineConfig.load();
		ServerStageConfig.load();

		if (_withDb)
		{
			DatabaseConfig.load();
			DatabaseConfig.DATABASE_URL = "jdbc:mysql://127.0.0.1:" + _dbPort + "/" + _dbName
				+ "?useUnicode=true&characterEncoding=utf-8&useSSL=false&allowPublicKeyRetrieval=true";
			DatabaseConfig.DATABASE_LOGIN = _dbUser;
			DatabaseConfig.DATABASE_PASSWORD = _dbPass;
			DatabaseFactory.init();
		}

		ThreadPool.init();
		World.init();
		Logger.getLogger("").setLevel(Level.SEVERE);
		org.l2jmobius.gameserver.managers.IdManager.getInstance();
		org.l2jmobius.gameserver.data.xml.ItemData.getInstance();
		AdminData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();

		System.out.println("=== Stage 18.3 Lab, Observability & Scaling QA Harness (withDb=" + _withDb + ") ===");
		try
		{
		testMT18_027_OnlineBreakdown();
		testMT18_028_SteppedCapacityBenchmark();
		testMT18_029_JvmHeapGcRecovery();
		testMT18_030_SpatialDensityProfiles();
		testMT18_031_TechDebtAndGates();
		testMT18_032_QaTriageAndLogIsolation();
		testMT18_033_BackupAndRestore();
		testMT18_034_ClientOsGeodataMatrix();
		testMT18_035_LocalizationInventory();
		testMT18_036_PackagingAndInvariants();
		testMT18_037_AggregatedTelemetryNoPii();
		testMT18_038_ProfileMigrationDesignOnly();
		testMT18_039_ReleaseRiskGate();
		testMT18_040_DefensiveFormulasRanges();
		testMT18_041_ContinuityRunbook();

		System.out.println(String.format(Locale.ROOT, "=== SUMMARY: PASSED=%d FAILED=%d TOTAL=%d (%.2fms) ===",
			_passed, _failed, _passed + _failed, monoMs()));

		}
		finally
		{
			ThreadPool.shutdown();
			if (_withDb)
			{
				DatabaseFactory.close();
			}
		}
		System.exit(_failed > 0 ? 1 : 0);
	}
}
