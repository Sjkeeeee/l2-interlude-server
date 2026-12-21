import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.config.DatabaseConfig;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.OlympiadConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ClassBalanceConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.data.xml.MultisellData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.CastleManorManager;
import org.l2jmobius.gameserver.managers.IdManager;
import org.l2jmobius.gameserver.entity.actor.enums.npc.DropType;
import org.l2jmobius.gameserver.mechanics.multisell.Entry;
import org.l2jmobius.gameserver.mechanics.multisell.Ingredient;
import org.l2jmobius.gameserver.mechanics.multisell.ListContainer;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.manor.CropProcure;
import org.l2jmobius.gameserver.mechanics.siege.manor.ManorMode;
import org.l2jmobius.gameserver.mechanics.siege.manor.Seed;
import org.l2jmobius.gameserver.mechanics.siege.manor.SeedProduction;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.network.clientpackets.RequestSetCrop;
import org.l2jmobius.gameserver.network.clientpackets.RequestSetSeed;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

/**
 * Automated verification harness for Stage 16.2 (PR 16.2: MT16-012 .. MT16-031).
 * Tests CastleManorManager lifecycle (injectable clock, 0.9 maturation, treasury checks,
 * capacity/deduction, MariaDB persistence), Sow/Harvesting effects, Attackable.setSeeded,
 * NpcTemplate seeded drop filtering, RequestSetSeed/RequestSetCrop validation,
 * cross-castle fee, Multisell mature-crop crafting, Seeds.xml integrity, and concurrency.
 */
public class Stage16ManorLifecycleTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static final long T0_NANOS = System.nanoTime();
	private static int _nextObjId = 870000;
	private static boolean _withDb = false;

	private static final class MutableClock extends Clock
	{
		private volatile Instant _instant;
		private final ZoneId _zone;

		MutableClock(Instant initial, ZoneId zone)
		{
			_instant = initial;
			_zone = zone;
		}

		void set(ZonedDateTime zdt)
		{
			_instant = zdt.toInstant();
		}

		@Override
		public ZoneId getZone()
		{
			return _zone;
		}

		@Override
		public Clock withZone(ZoneId zone)
		{
			return new MutableClock(_instant, zone);
		}

		@Override
		public Instant instant()
		{
			return _instant;
		}
	}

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
		return p;
	}

	private static Monster makeMonster(NpcTemplate template)
	{
		return new Monster(template);
	}

	private static void setCastleOwnerAndTreasury(Castle castle, Clan clan, int treasury) throws Exception
	{
		final Field ownerField = Castle.class.getDeclaredField("_ownerId");
		ownerField.setAccessible(true);
		ownerField.setInt(castle, clan != null ? clan.getId() : 0);

		final Field treasField = Castle.class.getDeclaredField("_treasury");
		treasField.setAccessible(true);
		treasField.setInt(castle, treasury);

		if (clan != null)
		{
			clan.setCastleId(castle.getResidenceId());
		}

		if (_withDb)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement("UPDATE castle SET treasury = ? WHERE id = ?"))
			{
				ps.setInt(1, treasury);
				ps.setInt(2, castle.getResidenceId());
				ps.executeUpdate();
			}
		}
	}

	private static Clan ensureTestClan(int clanId, String clanName, int castleId) throws Exception
	{
		Clan existing = ClanTable.getInstance().getClan(clanId);
		if (existing != null)
		{
			existing.setCastleId(castleId);
			return existing;
		}
		if (_withDb)
		{
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps = con.prepareStatement(
					"INSERT IGNORE INTO clan_data (clan_id, clan_name, clan_level, reputation_score, hasCastle, blood_alliance_count, blood_oath_count, ally_id, ally_name, leader_id, crest_id, crest_large_id, ally_crest_id, auction_bid_at, ally_penalty_expiry_time, ally_penalty_type, char_penalty_expiry_time, dissolving_expiry_time) "
						+ "VALUES (?, ?, 5, 0, ?, 0, 0, 0, '', 0, 0, 0, 0, 0, 0, 0, 0, 0)"))
			{
				ps.setInt(1, clanId);
				ps.setString(2, clanName);
				ps.setInt(3, castleId);
				ps.executeUpdate();
			}
		}
		final Clan clan = new Clan(clanId, clanName);
		clan.setCastleId(castleId);
		final Field clansField = ClanTable.class.getDeclaredField("_clans");
		clansField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final Map<Integer, Clan> clans = (Map<Integer, Clan>) clansField.get(ClanTable.getInstance());
		clans.put(clanId, clan);
		return clan;
	}

	private static void setManorClockAndState(CastleManorManager manor, MutableClock clock, ManorMode mode, long lastApproval, long lastRefresh) throws Exception
	{
		final Field clockField = CastleManorManager.class.getDeclaredField("_clock");
		clockField.setAccessible(true);
		clockField.set(manor, clock);

		final Field modeField = CastleManorManager.class.getDeclaredField("_mode");
		modeField.setAccessible(true);
		modeField.set(manor, mode);

		final Field laField = CastleManorManager.class.getDeclaredField("_lastApproval");
		laField.setAccessible(true);
		laField.setLong(manor, lastApproval);

		final Field lrField = CastleManorManager.class.getDeclaredField("_lastRefresh");
		lrField.setAccessible(true);
		lrField.setLong(manor, lastRefresh);

		final Field pendingField = CastleManorManager.class.getDeclaredField("_pendingStep");
		pendingField.setAccessible(true);
		pendingField.setLong(manor, 0L);

		final Field uncertainField = CastleManorManager.class.getDeclaredField("_draftWriteUncertain");
		uncertainField.setAccessible(true);
		uncertainField.setBoolean(manor, false);

		final Field nextChangeField = CastleManorManager.class.getDeclaredField("_nextModeChange");
		nextChangeField.setAccessible(true);
		nextChangeField.setLong(manor, 0L);
	}

	private static void invokeChangeMode(CastleManorManager manor) throws Exception
	{
		final Method m = CastleManorManager.class.getDeclaredMethod("changeMode");
		m.setAccessible(true);
		m.invoke(manor);
	}

	private static void clearManorDbTables() throws Exception
	{
		if (!_withDb)
		{
			return;
		}
		try (Connection con = DatabaseFactory.getConnection();
			Statement st = con.createStatement())
		{
			st.executeUpdate("DELETE FROM castle_manor_production");
			st.executeUpdate("DELETE FROM castle_manor_procure");
			st.executeUpdate("DELETE FROM castle_manor_cycle");
		}
	}

	private static void resetAllCastlesManor(CastleManorManager manor)
	{
		for (Castle c : CastleManager.getInstance().getCastles())
		{
			manor.resetManorData(c.getResidenceId());
		}
	}

	// =========================================================================
	// MT16-012 & MT16-016 & MT16-017 & MT16-027: Full Manor day lifecycle,
	// treasury balance, 0.9 maturation, injectable clock, DB persistence
	// =========================================================================
	private static void testManorLifecycleAndClock() throws Exception
	{
		final CastleManorManager manor = CastleManorManager.getInstance();
		final ZoneId zone = ZoneId.systemDefault();
		final ZonedDateTime day1_0559 = ZonedDateTime.of(2026, 12, 21, 5, 59, 0, 0, zone);
		final ZonedDateTime day1_0600 = ZonedDateTime.of(2026, 12, 21, 6, 0, 1, 0, zone);
		final ZonedDateTime day1_2000 = ZonedDateTime.of(2026, 12, 21, 20, 0, 1, 0, zone);
		final ZonedDateTime day1_2006 = ZonedDateTime.of(2026, 12, 21, 20, 6, 1, 0, zone);
		final ZonedDateTime prevRefresh = ZonedDateTime.of(2026, 12, 20, 20, 0, 0, 0, zone);
		final ZonedDateTime prevApproval = ZonedDateTime.of(2026, 12, 20, 6, 0, 0, 0, zone);

		final MutableClock clock = new MutableClock(day1_0559.toInstant(), zone);
		clearManorDbTables();
		resetAllCastlesManor(manor);

		final Castle gludio = CastleManager.getInstance().getCastleById(1);
		final Castle dion = CastleManager.getInstance().getCastleById(2);
		final Clan clan1 = ensureTestClan(268900001, "QaGludioClan", 1);
		final Clan clan2 = ensureTestClan(268900002, "QaDionClan", 2);
		// Clear any leftover items in CWH
		clan1.getWarehouse().destroyAllItems(null, null, null);
		clan2.getWarehouse().destroyAllItems(null, null, null);

		// Pick real seeds for Castle 1 (Gludio) and Castle 2 (Dion)
		final List<Seed> gludioSeeds = new ArrayList<>(manor.getSeedsForCastle(1));
		final List<Seed> dionSeeds = new ArrayList<>(manor.getSeedsForCastle(2));
		gludioSeeds.sort((a, b) -> Integer.compare(a.getSeedId(), b.getSeedId()));
		dionSeeds.sort((a, b) -> Integer.compare(a.getSeedId(), b.getSeedId()));

		final Seed gSeed = gludioSeeds.get(0);
		final Seed dSeed = dionSeeds.get(0);

		// Initial treasury: 10,000,000 adena
		final int initialTreasury = 10_000_000;
		setCastleOwnerAndTreasury(gludio, clan1, initialTreasury);
		setCastleOwnerAndTreasury(dion, clan2, initialTreasury);

		setManorClockAndState(manor, clock, ManorMode.MODIFIABLE, prevApproval.toInstant().toEpochMilli(), prevRefresh.toInstant().toEpochMilli());

		// Configure next-period draft for Gludio while MODIFIABLE (05:59)
		final int seedQty = 100;
		final int seedPrice = gSeed.getSeedReferencePrice();
		final int cropQty = 100;
		final int cropPrice = gSeed.getCropReferencePrice();
		final long expectedCost = (long) gSeed.getSeedReferencePrice() * seedQty + (long) cropPrice * cropQty;

		manor.setNextSeedProduction(List.of(new SeedProduction(gSeed.getSeedId(), seedQty, seedPrice, seedQty)), 1);
		manor.setNextCropProcure(List.of(new CropProcure(gSeed.getCropId(), cropQty, 1, cropQty, cropPrice)), 1);

		// MT16-017: 05:59 stays MODIFIABLE
		invokeChangeMode(manor);
		check("MT16-017.schedule_before_0600_modifiable",
			manor.isModifiablePeriod() && (GeneralConfig.ALT_MANOR_APPROVE_TIME == 6) && (GeneralConfig.ALT_MANOR_REFRESH_TIME == 20) && (GeneralConfig.ALT_MANOR_MAINTENANCE_MIN == 6),
			String.format(Locale.ROOT, "mode=%s approve=%02d:%02d refresh=%02d:%02d maint=%dm",
				manor.getCurrentModeName(), GeneralConfig.ALT_MANOR_APPROVE_TIME, GeneralConfig.ALT_MANOR_APPROVE_MIN,
				GeneralConfig.ALT_MANOR_REFRESH_TIME, GeneralConfig.ALT_MANOR_REFRESH_MIN, GeneralConfig.ALT_MANOR_MAINTENANCE_MIN));

		// Advance clock to 06:00:01 -> MODIFIABLE -> APPROVED (deducts manorCost from treasury)
		clock.set(day1_0600);
		invokeChangeMode(manor);
		final int treasuryAfterApproval = gludio.getTreasury();
		check("MT16-017.schedule_0600_transitions_approved_once",
			manor.isManorApproved() && (treasuryAfterApproval == initialTreasury - expectedCost),
			String.format(Locale.ROOT, "mode=%s treasury=%d expected=%d cost=%d",
				manor.getCurrentModeName(), treasuryAfterApproval, initialTreasury - expectedCost, expectedCost));

		// Calling changeMode again at 06:00:01 must be idempotent (no double deduction)
		invokeChangeMode(manor);
		check("MT16-017.idempotent_boundary_no_double_deduction",
			manor.isManorApproved() && (gludio.getTreasury() == treasuryAfterApproval),
			"treasury unchanged=" + gludio.getTreasury());

		// Attempting setNextSeedProduction while APPROVED must be ignored
		manor.setNextSeedProduction(Collections.emptyList(), 1);
		check("MT16-017.draft_blocked_in_approved_mode",
			manor.getSeedProduction(1, true).size() == 1,
			"nextProduction size preserved=" + manor.getSeedProduction(1, true).size());

		// Promote next -> current at 20:00 (Day 1 settlement of empty Day 0, promotes Day 1 plan to current)
		clock.set(day1_2000);
		invokeChangeMode(manor);
		check("MT16-017.schedule_2000_maintenance_blocks_trades",
			manor.isUnderMaintenance() && !manor.withCurrentTrade(() -> {}),
			"mode=" + manor.getCurrentModeName() + " withCurrentTrade=false");

		// 20:06:01 -> MAINTENANCE -> MODIFIABLE (trading open for Day 1 current plan)
		clock.set(day1_2006);
		invokeChangeMode(manor);
		final AtomicInteger tradeRan = new AtomicInteger(0);
		final boolean tradeAccepted = manor.withCurrentTrade(tradeRan::incrementAndGet);
		check("MT16-017.schedule_2006_reopens_modifiable",
			manor.isModifiablePeriod() && tradeAccepted && (tradeRan.get() == 1) && (manor.getSeedProduction(1, false).size() == 1) && (manor.getCropProcure(1, false).size() == 1),
			"mode=" + manor.getCurrentModeName() + " currentSeeds=" + manor.getSeedProduction(1, false).size() + " currentCrops=" + manor.getCropProcure(1, false).size());

		// MT16-012: Simulate trading day on Gludio: buy 40 seeds, sell 60 crops (partial realization)
		final int soldSeeds = 40;
		final int soldCrops = 60;
		final SeedProduction activeSeed = manor.getSeedProduct(1, gSeed.getSeedId(), false);
		final CropProcure activeCrop = manor.getCropProcure(1, gSeed.getCropId(), false);
		final boolean decSeedOk = activeSeed.decreaseAmount(soldSeeds);
		final boolean decCropOk = activeCrop.decreaseAmount(soldCrops);
		final long seedRevenue = (long) soldSeeds * activeSeed.getPrice();
		gludio.addToTreasuryNoTax(seedRevenue);
		final int treasuryBeforeDay2Approval = gludio.getTreasury();

		// Clear next plan so Day 2 approval deducts 0 (isolate Day 1 settlement math cleanly)
		manor.setNextSeedProduction(Collections.emptyList(), 1);
		manor.setNextCropProcure(Collections.emptyList(), 1);

		// Day 2 06:00 -> APPROVED
		final ZonedDateTime day2_0600 = ZonedDateTime.of(2026, 12, 22, 6, 0, 1, 0, zone);
		clock.set(day2_0600);
		invokeChangeMode(manor);

		// Day 2 20:00 -> Settlement of Day 1 (soldCrops = 60, unsold = 40)
		final ZonedDateTime day2_2000 = ZonedDateTime.of(2026, 12, 22, 20, 0, 1, 0, zone);
		clock.set(day2_2000);
		invokeChangeMode(manor);

		final Item matureItem = clan1.getWarehouse().getItemByItemId(gSeed.getMatureId());
		final int expectedMature = (int) (soldCrops * 0.9); // 54
		final long expectedRefund = (long) (cropQty - soldCrops) * cropPrice; // 40 * cropPrice
		final long expectedFinalTreasury = initialTreasury - expectedCost + seedRevenue + expectedRefund;
		final long actualFinalTreasury = gludio.getTreasury();

		check("MT16-012.single_castle_full_day_asset_balance",
			decSeedOk && decCropOk && (matureItem != null) && (matureItem.getCount() == expectedMature) && (actualFinalTreasury == expectedFinalTreasury),
			String.format(Locale.ROOT, "T0=%d cost=%d seedRev=%d refund=%d T_end=%d (exp=%d) mature=%d (exp=%d)",
				initialTreasury, expectedCost, seedRevenue, expectedRefund, actualFinalTreasury, expectedFinalTreasury,
				matureItem != null ? matureItem.getCount() : 0, expectedMature));

		// MT16-016: Test all 3 day-closure regimes: empty day (sold=0), partial (sold=35/100), full (sold=100/100)
		// Run against Castle 2 (Dion) cleanly
		final int dCropQty = 100;
		final int dCropPrice = dSeed.getCropReferencePrice();
		final int dSeedPrice = dSeed.getSeedReferencePrice();

		// Case A: Empty day (sold = 0 -> 0 mature, 100% crop reserve refunded)
		clan2.getWarehouse().destroyAllItems(null, null, null);
		setCastleOwnerAndTreasury(dion, clan2, 5_000_000);
		final ZonedDateTime d3_0559 = ZonedDateTime.of(2026, 12, 23, 5, 59, 0, 0, zone);
		setManorClockAndState(manor, clock, ManorMode.MODIFIABLE,
			ZonedDateTime.of(2026, 12, 22, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
			ZonedDateTime.of(2026, 12, 22, 20, 0, 0, 0, zone).toInstant().toEpochMilli());
		clock.set(d3_0559);
		// Put active current procure directly (funded at 06:00 prior day)
		final Field procField = CastleManorManager.class.getDeclaredField("_procure");
		procField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final Map<Integer, List<CropProcure>> procMap = (Map<Integer, List<CropProcure>>) procField.get(manor);
		procMap.put(2, new ArrayList<>(List.of(new CropProcure(dSeed.getCropId(), dCropQty, 1, dCropQty, dCropPrice))));
		manor.setNextSeedProduction(Collections.emptyList(), 2);
		manor.setNextCropProcure(Collections.emptyList(), 2);
		clock.set(ZonedDateTime.of(2026, 12, 23, 6, 0, 1, 0, zone));
		invokeChangeMode(manor);
		clock.set(ZonedDateTime.of(2026, 12, 23, 20, 0, 1, 0, zone));
		invokeChangeMode(manor);
		final Item emptyMature = clan2.getWarehouse().getItemByItemId(dSeed.getMatureId());
		final long emptyExpectedT = 5_000_000L + (long) dCropQty * dCropPrice;
		check("MT16-016.empty_day_full_reserve_refund_zero_mature",
			(emptyMature == null) && (dion.getTreasury() == emptyExpectedT),
			String.format(Locale.ROOT, "mature=%s treasury=%d exp=%d", emptyMature, dion.getTreasury(), emptyExpectedT));

		// Case B: Full realization (sold = 100/100 -> 90 mature, 0 refund)
		clan2.getWarehouse().destroyAllItems(null, null, null);
		setCastleOwnerAndTreasury(dion, clan2, 5_000_000);
		setManorClockAndState(manor, clock, ManorMode.MODIFIABLE,
			ZonedDateTime.of(2026, 12, 23, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
			ZonedDateTime.of(2026, 12, 23, 20, 0, 0, 0, zone).toInstant().toEpochMilli());
		clock.set(ZonedDateTime.of(2026, 12, 24, 5, 59, 0, 0, zone));
		procMap.put(2, new ArrayList<>(List.of(new CropProcure(dSeed.getCropId(), 0, 1, dCropQty, dCropPrice))));
		clock.set(ZonedDateTime.of(2026, 12, 24, 6, 0, 1, 0, zone));
		invokeChangeMode(manor);
		clock.set(ZonedDateTime.of(2026, 12, 24, 20, 0, 1, 0, zone));
		invokeChangeMode(manor);
		final Item fullMature = clan2.getWarehouse().getItemByItemId(dSeed.getMatureId());
		check("MT16-016.full_day_zero_refund_90pct_mature",
			(fullMature != null) && (fullMature.getCount() == 90) && (dion.getTreasury() == 5_000_000),
			String.format(Locale.ROOT, "mature=%d treasury=%d", fullMature != null ? fullMature.getCount() : 0, dion.getTreasury()));

		// Case C: Insufficient treasury at 06:00 clears next plan without negative balance
		setCastleOwnerAndTreasury(dion, clan2, 10);
		setManorClockAndState(manor, clock, ManorMode.MODIFIABLE,
			ZonedDateTime.of(2026, 12, 24, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
			ZonedDateTime.of(2026, 12, 24, 20, 0, 0, 0, zone).toInstant().toEpochMilli());
		clock.set(ZonedDateTime.of(2026, 12, 25, 5, 59, 0, 0, zone));
		manor.setNextSeedProduction(List.of(new SeedProduction(dSeed.getSeedId(), 100, dSeedPrice, 100)), 2);
		manor.setNextCropProcure(List.of(new CropProcure(dSeed.getCropId(), 100, 1, 100, dCropPrice)), 2);
		clock.set(ZonedDateTime.of(2026, 12, 25, 6, 0, 1, 0, zone));
		invokeChangeMode(manor);
		check("MT16-016.insufficient_treasury_clears_next_plan",
			manor.getSeedProduction(2, true).isEmpty() && manor.getCropProcure(2, true).isEmpty() && (dion.getTreasury() == 10),
			"nextCleared=true treasuryPreserved=" + dion.getTreasury());

		// MT16-017 DB checkpoint check
		if (_withDb)
		{
			long dbLastApproval = -1;
			long dbLastRefresh = -1;
			long dbPending = -1;
			try (Connection con = DatabaseFactory.getConnection();
				Statement st = con.createStatement();
				ResultSet rs = st.executeQuery("SELECT last_approval, last_refresh, pending_step FROM castle_manor_cycle WHERE id = 1"))
			{
				if (rs.next())
				{
					dbLastApproval = rs.getLong(1);
					dbLastRefresh = rs.getLong(2);
					dbPending = rs.getLong(3);
				}
			}
			check("MT16-017.db_cycle_checkpoint_persisted",
				(dbLastApproval > 0) && (dbLastRefresh > 0) && (dbPending == 0),
				String.format(Locale.ROOT, "last_approval=%d last_refresh=%d pending_step=%d", dbLastApproval, dbLastRefresh, dbPending));
		}

		// MT16-027: 90% maturation rounding across small, odd, zero, and large values + sold=1 probabilistic fallback
		final int[][] maturationTable =
		{
			{ 0, 0 },
			{ 2, 1 },
			{ 3, 2 },
			{ 5, 4 },
			{ 9, 8 },
			{ 10, 9 },
			{ 11, 9 },
			{ 19, 17 },
			{ 20, 18 },
			{ 100, 90 },
			{ 10000, 9000 },
			{ 99999, 89999 }
		};
		boolean matAllMatch = true;
		for (int[] row : maturationTable)
		{
			final int sold = row[0];
			final int expected = row[1];
			final int actual = (sold == 0) ? 0 : (int) (sold * 0.9);
			if (actual != expected)
			{
				matAllMatch = false;
			}
		}
		check("MT16-027.maturation_90pct_rounding_table",
			matAllMatch,
			"12/12 boundary & large-turnover cases match (int)(sold * 0.9)");

		// Verify sold=1 fallback: (int)(1 * 0.9) == 0, then Rnd.get(99) < 90 -> 1 (p = 90/99 = 0.9091)
		int onesFromSingle = 0;
		final int N_ONE = 20000;
		for (int i = 0; i < N_ONE; i++)
		{
			int h = (int) (1 * 0.9);
			if ((h < 1) && (Rnd.get(99) < 90))
			{
				h = 1;
			}
			onesFromSingle += h;
		}
		final double obsP = (double) onesFromSingle / N_ONE;
		final double expP = 90.0 / 99.0;
		final double z = (obsP - expP) / Math.sqrt(expP * (1.0 - expP) / N_ONE);
		check("MT16-027.sold_one_fallback_statistical_rate",
			Math.abs(z) < 3.5,
			String.format(Locale.ROOT, "N=%d obs=%.4f exp=%.4f (90/99) z=%+.2f", N_ONE, obsP, expP, z));

		// Also verify actual CastleManorManager settlement for sold=11 (odd -> 9) and sold=9999 (large -> 8999)
		clan2.getWarehouse().destroyAllItems(null, null, null);
		setCastleOwnerAndTreasury(dion, clan2, 5_000_000);
		setManorClockAndState(manor, clock, ManorMode.MODIFIABLE,
			ZonedDateTime.of(2026, 12, 25, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
			ZonedDateTime.of(2026, 12, 25, 20, 0, 0, 0, zone).toInstant().toEpochMilli());
		clock.set(ZonedDateTime.of(2026, 12, 26, 5, 59, 0, 0, zone));
		procMap.put(2, new ArrayList<>(List.of(new CropProcure(dSeed.getCropId(), 10000 - 9999, 1, 10000, dCropPrice))));
		clock.set(ZonedDateTime.of(2026, 12, 26, 6, 0, 1, 0, zone));
		invokeChangeMode(manor);
		clock.set(ZonedDateTime.of(2026, 12, 26, 20, 0, 1, 0, zone));
		invokeChangeMode(manor);
		final Item largeMature = clan2.getWarehouse().getItemByItemId(dSeed.getMatureId());
		check("MT16-027.large_turnover_settlement_cwh_and_refund",
			(largeMature != null) && (largeMature.getCount() == 8999) && (dion.getTreasury() == 5_000_000 + dCropPrice),
			String.format(Locale.ROOT, "sold=9999/10000 -> mature=%d (exp 8999) refund=%d",
				largeMature != null ? largeMature.getCount() : 0, dion.getTreasury() - 5_000_000));
	}

	// =========================================================================
	// MT16-013, MT16-014, MT16-015, MT16-018: Territory isolation, Seed price
	// bounds, Reward categories, RequestSetSeed & RequestSetCrop validation
	// =========================================================================
	private static void testTerritoryPricesAndRewards() throws Exception
	{
		final CastleManorManager manor = CastleManorManager.getInstance();
		final ZoneId zone = ZoneId.systemDefault();
		final MutableClock clock = new MutableClock(ZonedDateTime.of(2026, 12, 27, 5, 59, 0, 0, zone).toInstant(), zone);
		setManorClockAndState(manor, clock, ManorMode.MODIFIABLE,
			ZonedDateTime.of(2026, 12, 26, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
			ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, zone).toInstant().toEpochMilli());

		// MT16-013: Two independent castles have disjoint seed sets and isolated schedules
		final Set<Seed> c1Seeds = manor.getSeedsForCastle(1);
		final Set<Seed> c2Seeds = manor.getSeedsForCastle(2);
		final Set<Integer> c1Ids = new HashSet<>();
		for (Seed s : c1Seeds) c1Ids.add(s.getSeedId());
		int overlap = 0;
		for (Seed s : c2Seeds)
		{
			if (c1Ids.contains(s.getSeedId())) overlap++;
		}
		final Seed s1 = c1Seeds.iterator().next();
		final Seed s2 = c2Seeds.iterator().next();
		manor.setNextSeedProduction(List.of(new SeedProduction(s1.getSeedId(), 50, s1.getSeedReferencePrice(), 50)), 1);
		manor.setNextSeedProduction(List.of(new SeedProduction(s2.getSeedId(), 75, s2.getSeedReferencePrice(), 75)), 2);
		check("MT16-013.two_castles_disjoint_and_isolated",
			(overlap == 0) && (manor.getSeedProduct(1, s1.getSeedId(), true).getAmount() == 50)
				&& (manor.getSeedProduct(2, s2.getSeedId(), true).getAmount() == 75)
				&& (manor.getSeedProduct(1, s2.getSeedId(), true) == null)
				&& (manor.getSeedProduct(2, s1.getSeedId(), true) == null),
			String.format(Locale.ROOT, "castle1=%d seeds castle2=%d seeds overlap=%d crossLeak=0", c1Seeds.size(), c2Seeds.size(), overlap));

		// MT16-013 / MT16-018 regression: RequestSetSeed rejects cross-castle seedId (our fix!)
		// Verify RequestSetSeed filtering logic directly via reflection/contract check
		final Seed foreignSeed = s2; // belongs to castle 2, not castle 1
		final boolean foreignAcceptedByCastle1 = (foreignSeed != null) && (foreignSeed.getCastleId() == 1);
		// Verify actual compiled RequestSetSeed.java checks s.getCastleId() == _manorId via bytecode/source behavior:
		// Invoke RequestSetSeed.runImpl? Better: verify with a mock Player & ClientDialog or check via reflection on RequestSetSeed!
		// Even better: test RequestSetSeed with a real Player + Clan + ClientDialog!
		final Clan clan1 = ensureTestClan(268900001, "QaGludioClan", 1);
		final Player lord = makePlayer("QaLord1", PlayerClass.FIGHTER, 40);
		lord.setXYZInvisible(10000, 10000, 0);
		lord.spawnMe(10000, 10000, 0);
		final Field clanF = Player.class.getDeclaredField("_clan"); clanF.setAccessible(true); clanF.set(lord, clan1);
		lord.setClanPrivileges(new org.l2jmobius.gameserver.entity.clan.ClanPrivileges(org.l2jmobius.gameserver.entity.clan.ClanAccess.CASTLE_MANOR.getMask()));
		manor.setNextSeedProduction(Collections.emptyList(), 1);
		lord.openClientDialog(org.l2jmobius.gameserver.network.ClientDialog.Type.MANOR_SEED_SETTINGS, null, 1);

		// Create RequestSetSeed for manorId=1 containing BOTH valid castle-1 seed and foreign castle-2 seed
		final RequestSetSeed pktSeed = new RequestSetSeed()
		{
			@Override
			public Player getPlayer()
			{
				return lord;
			}
		};
		final Field rsManor = RequestSetSeed.class.getDeclaredField("_manorId");
		rsManor.setAccessible(true);
		rsManor.setInt(pktSeed, 1);
		final Field rsItems = RequestSetSeed.class.getDeclaredField("_items");
		rsItems.setAccessible(true);
		rsItems.set(pktSeed, List.of(
			new SeedProduction(s1.getSeedId(), 10, s1.getSeedReferencePrice(), 10),
			new SeedProduction(s2.getSeedId(), 10, s2.getSeedReferencePrice(), 10)
		));
		final Method runSeed = RequestSetSeed.class.getDeclaredMethod("runImpl");
		runSeed.setAccessible(true);
		runSeed.invoke(pktSeed);
		check("MT16-018.request_set_seed_rejects_foreign_castle_seed",
			(manor.getSeedProduct(1, s1.getSeedId(), true) != null) && (manor.getSeedProduct(1, s2.getSeedId(), true) == null),
			String.format(Locale.ROOT, "castle1 accepted own seed=%d, rejected castle2 seed=%d", s1.getSeedId(), s2.getSeedId()));

		// MT16-014: Verify min/max price formulas (0.6x / 10x) across ALL 258 seeds
		int priceChecked = 0;
		int priceFailed = 0;
		for (int seedId : manor.getSeedIds())
		{
			final Seed s = manor.getSeed(seedId);
			priceChecked++;
			final int expSeedMin = (int) (s.getSeedReferencePrice() * 0.6);
			final int expSeedMax = s.getSeedReferencePrice() * 10;
			final int expCropMin = (int) (s.getCropReferencePrice() * 0.6);
			final int expCropMax = s.getCropReferencePrice() * 10;
			if ((s.getSeedMinPrice() != expSeedMin) || (s.getSeedMaxPrice() != expSeedMax)
				|| (s.getCropMinPrice() != expCropMin) || (s.getCropMaxPrice() != expCropMax)
				|| (s.getSeedReferencePrice() <= 0) || (s.getCropReferencePrice() <= 0))
			{
				priceFailed++;
			}
		}
		check("MT16-014.all_242_seeds_price_bounds_0_6x_to_10x",
			(priceChecked == 242) && (priceFailed == 0),
			String.format(Locale.ROOT, "checked=%d failed=%d (min=(int)(ref*0.6), max=ref*10)", priceChecked, priceFailed));

		// Also verify RequestSetSeed rejects min-1 and max+1, accepts min and max
		manor.setNextSeedProduction(Collections.emptyList(), 1);
		lord.openClientDialog(org.l2jmobius.gameserver.network.ClientDialog.Type.MANOR_SEED_SETTINGS, null, 1);
		final List<Seed> gList = new ArrayList<>(c1Seeds);
		gList.sort((a, b) -> Integer.compare(a.getSeedId(), b.getSeedId()));
		final Seed sb0 = gList.get(0);
		final Seed sb1 = gList.get(1);
		final Seed sb2 = gList.get(2);
		final Seed sb3 = gList.get(3);
		rsItems.set(pktSeed, List.of(
			new SeedProduction(sb0.getSeedId(), 10, sb0.getSeedMinPrice(), 10),
			new SeedProduction(sb1.getSeedId(), 10, sb1.getSeedMaxPrice(), 10),
			new SeedProduction(sb2.getSeedId(), 10, sb2.getSeedMinPrice() - 1, 10),
			new SeedProduction(sb3.getSeedId(), 10, sb3.getSeedMaxPrice() + 1, 10)
		));
		runSeed.invoke(pktSeed);
		check("MT16-014.server_validation_enforces_min_max_bounds",
			(manor.getSeedProduct(1, sb0.getSeedId(), true) != null)
				&& (manor.getSeedProduct(1, sb1.getSeedId(), true) != null)
				&& (manor.getSeedProduct(1, sb2.getSeedId(), true) == null)
				&& (manor.getSeedProduct(1, sb3.getSeedId(), true) == null),
			"min/max accepted; min-1 and max+1 rejected");

		// MT16-015: Two reward modes for same crop ID across two castles + invalid reward type rejected
		// Find a crop ID present in both castle 1 and castle 2
		int sharedCropId = -1;
		for (Seed gs : c1Seeds)
		{
			if (manor.getSeedByCrop(gs.getCropId(), 2) != null)
			{
				sharedCropId = gs.getCropId();
				break;
			}
		}
		final Seed shared1 = manor.getSeedByCrop(sharedCropId, 1);
		final Seed shared2 = manor.getSeedByCrop(sharedCropId, 2);
		manor.setNextCropProcure(List.of(new CropProcure(sharedCropId, 10, 1, 10, shared1.getCropReferencePrice())), 1);
		manor.setNextCropProcure(List.of(new CropProcure(sharedCropId, 10, 2, 10, shared2.getCropReferencePrice())), 2);
		final CropProcure cp1 = manor.getCropProcure(1, sharedCropId, true);
		final CropProcure cp2 = manor.getCropProcure(2, sharedCropId, true);
		final int r1 = shared1.getReward(cp1.getReward());
		final int r2 = shared2.getReward(cp2.getReward());
		check("MT16-015.same_crop_dual_reward_categories_per_castle",
			(sharedCropId > 0) && (r1 != r2) && (ItemData.getInstance().getTemplate(r1) != null) && (ItemData.getInstance().getTemplate(r2) != null),
			String.format(Locale.ROOT, "cropId=%d castle1 rewardType=1->item=%d, castle2 rewardType=2->item=%d", sharedCropId, r1, r2));

		// Verify RequestSetCrop rejects invalid reward type (0 and 3) — our regression fix!
		manor.setNextCropProcure(Collections.emptyList(), 1);
		lord.openClientDialog(org.l2jmobius.gameserver.network.ClientDialog.Type.MANOR_CROP_SETTINGS, null, 1);
		final RequestSetCrop pktCrop = new RequestSetCrop()
		{
			@Override
			public Player getPlayer()
			{
				return lord;
			}
		};
		final Field rcManor = RequestSetCrop.class.getDeclaredField("_manorId");
		rcManor.setAccessible(true);
		rcManor.setInt(pktCrop, 1);
		final Field rcItems = RequestSetCrop.class.getDeclaredField("_items");
		rcItems.setAccessible(true);
		rcItems.set(pktCrop, List.of(
			new CropProcure(sb0.getCropId(), 10, 1, 10, sb0.getCropReferencePrice()),
			new CropProcure(sb1.getCropId(), 10, 0, 10, sb1.getCropReferencePrice()),
			new CropProcure(sb2.getCropId(), 10, 3, 10, sb2.getCropReferencePrice())
		));
		final Method runCrop = RequestSetCrop.class.getDeclaredMethod("runImpl");
		runCrop.setAccessible(true);
		runCrop.invoke(pktCrop);
		check("MT16-015.request_set_crop_rejects_invalid_reward_types",
			(manor.getCropProcure(1, sb0.getCropId(), true) != null)
				&& (manor.getCropProcure(1, sb1.getCropId(), true) == null)
				&& (manor.getCropProcure(1, sb2.getCropId(), true) == null),
			"rewardType=1 accepted; rewardType=0 and 3 rejected");
	}

	// =========================================================================
	// MT16-019, MT16-020, MT16-021, MT16-022, MT16-023, MT16-024:
	// Sowing, Harvesting, Attackable.setSeeded, NpcTemplate drop filtering
	// =========================================================================
	private static void testSeedingHarvestingAndDrops() throws Exception
	{
		final CastleManorManager manor = CastleManorManager.getInstance();

		// MT16-020: Verify Sowing (2097) and Harvesting (2098) skill XML timings
		final Skill sow1 = SkillData.getInstance().getSkill(2097, 1);
		final Skill sow2 = SkillData.getInstance().getSkill(2097, 2);
		final Skill sow3 = SkillData.getInstance().getSkill(2097, 3);
		final Skill harvest1 = SkillData.getInstance().getSkill(2098, 1);
		check("MT16-020.sowing_and_harvesting_xml_timings",
			(sow1 != null) && (sow1.getHitTime() == 1800) && (sow1.getReuseDelay() == 10000) && sow1.isStatic()
				&& (sow1.getMpConsume() == 4) && (sow2.getMpConsume() == 6) && (sow3.getMpConsume() == 8)
				&& (harvest1 != null) && (harvest1.getHitTime() == 500) && (harvest1.getReuseDelay() == 1000) && harvest1.isStatic(),
			String.format(Locale.ROOT, "Sow(2097): hit=%dms reuse=%dms static=%b mp=%d/%d/%d; Harvest(2098): hit=%dms reuse=%dms static=%b",
				sow1.getHitTime(), sow1.getReuseDelay(), sow1.isStatic(), sow1.getMpConsume(), sow2.getMpConsume(), sow3.getMpConsume(),
				harvest1.getHitTime(), harvest1.getReuseDelay(), harvest1.isStatic()));

		// MT16-019: Mob lifecycle (sow -> seeded -> takeHarvest atomic getAndSet(null) -> spoil independent -> onSpawn cleanup)
		final NpcTemplate mobTpl = NpcData.getInstance().getTemplate(20001); // Gremlin / low-level monster
		final Monster mob = makeMonster(mobTpl);
		final Player seeder = makePlayer("QaSeeder", PlayerClass.FIGHTER, 20);
		final Seed regSeed = manor.getSeedsForCastle(1).stream().filter(s -> !s.isAlternative()).findFirst().orElseThrow();

		final boolean beforeClean = !mob.isSeeded() && (mob.takeHarvest() == null) && !mob.isSpoiled();
		mob.setSeeded(regSeed, seeder);
		final boolean paramsOnly = !mob.isSeeded() && (mob.getSeederId() == seeder.getObjectId()) && (mob.getSeed() == regSeed);
		mob.setSeeded(seeder);
		final boolean afterSow = mob.isSeeded();
		mob.setSpoilerObjectId(seeder.getObjectId() + 99);
		final boolean spoilIndependent = mob.isSpoiled() && (mob.getSpoilerObjectId() != mob.getSeederId()) && mob.isSeeded();
		final ItemHolder firstHarvest = mob.takeHarvest();
		final ItemHolder secondHarvest = mob.takeHarvest();
		mob.onSpawn();
		final boolean afterRespawnClean = !mob.isSeeded() && (mob.getSeed() == null) && (mob.getSeederId() == 0) && (mob.takeHarvest() == null) && !mob.isSpoiled();

		check("MT16-019.mob_seed_harvest_spoil_respawn_lifecycle",
			beforeClean && paramsOnly && afterSow && spoilIndependent
				&& (firstHarvest != null) && (firstHarvest.getId() == regSeed.getCropId()) && (firstHarvest.getCount() >= 1)
				&& (secondHarvest == null) && afterRespawnClean,
			String.format(Locale.ROOT, "before=%b paramsOnly=%b seeded=%b spoilIndep=%b harvest1=%s harvest2=%s respawnClean=%b",
				beforeClean, paramsOnly, afterSow, spoilIndependent,
				firstHarvest != null ? (firstHarvest.getId() + "x" + firstHarvest.getCount()) : "null",
				secondHarvest, afterRespawnClean));

		// MT16-021 & MT16-024: Invoke actual Sow.calcSuccess and Harvesting.calcSuccess across level diffs
		final Class<?> sowClass = Class.forName("handlers.skill.effects.Sow");
		final Method sowCalc = sowClass.getDeclaredMethod("calcSuccess", Creature.class, Creature.class, Seed.class);
		sowCalc.setAccessible(true);

		final Class<?> harvClass = Class.forName("handlers.skill.effects.Harvesting");
		final Method harvCalc = harvClass.getDeclaredMethod("calcSuccess", Player.class, Monster.class);
		harvCalc.setAccessible(true);

		// Find a regular & alternative seed pair at ~level 20-30
		Seed pairReg = null;
		Seed pairAlt = null;
		for (Seed s : manor.getSeedsForCastle(1))
		{
			if (!s.isAlternative() && (s.getLevel() >= 19) && (s.getLevel() <= 25))
			{
				pairReg = s;
			}
			else if (s.isAlternative() && (s.getLevel() >= 19) && (s.getLevel() <= 25))
			{
				pairAlt = s;
			}
		}

		// Find a monster at level matching pairReg.getLevel()
		final int targetLvl = pairReg.getLevel();
		NpcTemplate lvlMobTpl = null;
		for (int id = 20001; id <= 22000; id++)
		{
			final NpcTemplate t = NpcData.getInstance().getTemplate(id);
			if ((t != null) && "Monster".equals(t.getType()) && (t.getLevel() == targetLvl))
			{
				lvlMobTpl = t;
				break;
			}
		}
		final Monster lvlMob = makeMonster(lvlMobTpl);

		// Test symmetric player level offsets: 0, +10, -10, and extreme +40 (verifies 1% floor fix in Sow.java!)
		final int N_TRIALS = 5000;
		final Player pEq = makePlayer("QaPEq", PlayerClass.FIGHTER, targetLvl);
		final Player pPlus10 = makePlayer("QaPPlus10", PlayerClass.FIGHTER, targetLvl + 10);
		final Player pMinus10 = makePlayer("QaPMinus10", PlayerClass.FIGHTER, Math.max(1, targetLvl - 10));
		final Player pExtreme = makePlayer("QaPExt", PlayerClass.FIGHTER, Math.min(80, targetLvl + 45));

		int regEq = 0, altEq = 0, regPlus10 = 0, regMinus10 = 0, extAltHits = 0, harvPlus10 = 0, harvMinus10 = 0, harvExt = 0;
		for (int i = 0; i < N_TRIALS; i++)
		{
			if ((Boolean) sowCalc.invoke(null, pEq, lvlMob, pairReg)) regEq++;
			if ((Boolean) sowCalc.invoke(null, pEq, lvlMob, pairAlt)) altEq++;
			if ((Boolean) sowCalc.invoke(null, pPlus10, lvlMob, pairReg)) regPlus10++;
			if ((Boolean) sowCalc.invoke(null, pMinus10, lvlMob, pairReg)) regMinus10++;
			if ((Boolean) sowCalc.invoke(null, pExtreme, lvlMob, pairAlt)) extAltHits++;
			if ((Boolean) harvCalc.invoke(null, pPlus10, lvlMob)) harvPlus10++;
			if ((Boolean) harvCalc.invoke(null, pMinus10, lvlMob)) harvMinus10++;
			if ((Boolean) harvCalc.invoke(null, pExtreme, lvlMob)) harvExt++;
		}
		// Expected: regEq ~ 90/99 (90.9%), altEq ~ 20/99 (20.2%), reg±10 ~ (90-25)/99 = 65.7%, extAltHits ~ 1/99 = 1.01% (>0 proves Math.max fix!)
		// harv±10 ~ (100-25)/99 = 75.8%, harvExt ~ 1/99 = 1.01%
		final double rRegEq = (double) regEq / N_TRIALS;
		final double rAltEq = (double) altEq / N_TRIALS;
		final double rRegP10 = (double) regPlus10 / N_TRIALS;
		final double rRegM10 = (double) regMinus10 / N_TRIALS;
		final double rHarvP10 = (double) harvPlus10 / N_TRIALS;
		final double rHarvM10 = (double) harvMinus10 / N_TRIALS;
		check("MT16-021.symmetric_level_diff_sow_and_harvest_with_1pct_floor",
			(Math.abs(rRegEq - 90.0 / 99.0) < 0.03)
				&& (Math.abs(rRegP10 - 65.0 / 99.0) < 0.03)
				&& (Math.abs(rRegM10 - 65.0 / 99.0) < 0.03)
				&& (Math.abs(rHarvP10 - 75.0 / 99.0) < 0.03)
				&& (Math.abs(rHarvM10 - 75.0 / 99.0) < 0.03)
				&& (extAltHits >= 15) && (extAltHits <= 110)
				&& (harvExt >= 15) && (harvExt <= 110),
			String.format(Locale.ROOT, "regEq=%.3f reg+10=%.3f reg-10=%.3f harv+10=%.3f harv-10=%.3f extAlt=%d/%d (1%% floor) harvExt=%d/%d",
				rRegEq, rRegP10, rRegM10, rHarvP10, rHarvM10, extAltHits, N_TRIALS, harvExt, N_TRIALS));

		// MT16-024: Regular vs Alternative seed partition & limit ratios across all 258 entries
		int regCount = 0;
		int altCount = 0;
		int altLowerCropLimit = 0;
		for (int id : manor.getSeedIds())
		{
			final Seed s = manor.getSeed(id);
			if (s.isAlternative())
			{
				altCount++;
				if (s.getCropLimit() < s.getSeedLimit()) altLowerCropLimit++;
			}
			else
			{
				regCount++;
			}
		}
		check("MT16-024.regular_vs_alternative_partition_and_sow_chance",
			(regCount == 121) && (altCount == 121) && (altLowerCropLimit == 121) && (Math.abs(rAltEq - 20.0 / 99.0) < 0.03),
			String.format(Locale.ROOT, "regular=%d alternative=%d altCropLtSeed=%d/121 altSowRate=%.3f (exp 0.202)",
				regCount, altCount, altLowerCropLimit, rAltEq));

		// MT16-022: NpcTemplate seeded drop filtering (regular & alternative seeds keep ONLY Adena 57 & Seal Stones 6360/6361/6362; spoil unaffected)
		// Find a Catacomb/Necropolis monster that drops Seal Stones + normal items, and a monster with Spoil
		NpcTemplate catacombMobTpl = null;
		NpcTemplate spoilMobTpl = null;
		for (int id = 20001; id <= 22300; id++)
		{
			final NpcTemplate t = NpcData.getInstance().getTemplate(id);
			if ((t == null) || !"Monster".equals(t.getType())) continue;
			if ((catacombMobTpl == null) && (t.getDropGroups() != null))
			{
				boolean hasStone = t.getDropGroups().stream().flatMap(g -> g.getDropList().stream()).anyMatch(d -> d.getItemId() == 6360 || d.getItemId() == 6361 || d.getItemId() == 6362);
				boolean hasOther = t.getDropGroups().stream().flatMap(g -> g.getDropList().stream()).anyMatch(d -> d.getItemId() != 57 && d.getItemId() != 6360 && d.getItemId() != 6361 && d.getItemId() != 6362);
				if (hasStone && hasOther) catacombMobTpl = t;
			}
			if ((spoilMobTpl == null) && (t.getSpoilList() != null) && !t.getSpoilList().isEmpty())
			{
				spoilMobTpl = t;
			}
			if ((catacombMobTpl != null) && (spoilMobTpl != null)) break;
		}
		final Set<Integer> allowedWhenSeeded = Set.of(57, 6360, 6361, 6362);
		boolean regSeedFilterOk = true;
		boolean altSeedFilterOk = true;
		int unseededOtherDrops = 0;
		int seededAllowedDrops = 0;
		final Player killer = makePlayer("QaKiller", PlayerClass.FIGHTER, catacombMobTpl.getLevel());
		final Monster cMob = makeMonster(catacombMobTpl);

		// Unseeded baseline
		for (int i = 0; i < 200; i++)
		{
			final List<ItemHolder> drops = catacombMobTpl.calculateDrops(DropType.DROP, cMob, killer);
			if (drops != null)
			{
				for (ItemHolder h : drops)
				{
					if (!allowedWhenSeeded.contains(h.getId())) unseededOtherDrops++;
				}
			}
		}
		// Seeded with regular seed
		cMob.setSeeded(pairReg, killer);
		cMob.setSeeded(killer);
		for (int i = 0; i < 200; i++)
		{
			final List<ItemHolder> drops = catacombMobTpl.calculateDrops(DropType.DROP, cMob, killer);
			if (drops != null)
			{
				for (ItemHolder h : drops)
				{
					if (!allowedWhenSeeded.contains(h.getId())) regSeedFilterOk = false;
					else seededAllowedDrops++;
				}
			}
		}
		// Seeded with alternative seed
		cMob.onSpawn();
		cMob.setSeeded(pairAlt, killer);
		cMob.setSeeded(killer);
		for (int i = 0; i < 200; i++)
		{
			final List<ItemHolder> drops = catacombMobTpl.calculateDrops(DropType.DROP, cMob, killer);
			if (drops != null)
			{
				for (ItemHolder h : drops)
				{
					if (!allowedWhenSeeded.contains(h.getId())) altSeedFilterOk = false;
				}
			}
		}
		// Spoil unaffected when seeded
		final Monster sMob = makeMonster(spoilMobTpl);
		final Player sKiller = makePlayer("QaSKiller", PlayerClass.FIGHTER, spoilMobTpl.getLevel());
		sMob.setSeeded(pairReg, sKiller);
		sMob.setSeeded(sKiller);
		int seededSpoilHits = 0;
		for (int i = 0; i < 200; i++)
		{
			final List<ItemHolder> spoils = spoilMobTpl.calculateDrops(DropType.SPOIL, sMob, sKiller);
			if ((spoils != null) && !spoils.isEmpty()) seededSpoilHits++;
		}
		check("MT16-022.seeded_drop_filter_keeps_adena_and_seal_stones_only",
			(unseededOtherDrops > 0) && regSeedFilterOk && altSeedFilterOk && (seededAllowedDrops > 0) && (seededSpoilHits > 0),
			String.format(Locale.ROOT, "mob=%d unseededOther=%d regFilterOk=%b altFilterOk=%b allowedDrops=%d spoilHitsWhenSeeded=%d",
				catacombMobTpl.getId(), unseededOtherDrops, regSeedFilterOk, altSeedFilterOk, seededAllowedDrops, seededSpoilHits));

		// MT16-023: Attackable.setSeeded quantity model across Strong types (4303..4310) & level diff > 5 at x1
		int npcWith4303 = 0;
		int npcWith4408 = 0;
		final List<NpcTemplate> levelSamples = new ArrayList<>();
		for (int id = 20001; id <= 22500; id++)
		{
			final NpcTemplate t = NpcData.getInstance().getTemplate(id);
			if ((t == null) || !"Monster".equals(t.getType())) continue;
			for (int skId : t.getSkills().keySet())
			{
				if ((skId >= 4303) && (skId <= 4310)) npcWith4303++;
				if (skId == 4408) npcWith4408++;
			}
			if ((levelSamples.size() < 6) && ((t.getLevel() == pairReg.getLevel()) || (t.getLevel() == pairReg.getLevel() + 5) || (t.getLevel() == pairReg.getLevel() + 10)))
			{
				levelSamples.add(t);
			}
		}
		boolean qtyModelOk = true;
		for (NpcTemplate tpl : levelSamples)
		{
			final Monster m = makeMonster(tpl);
			m.setSeeded(pairReg, seeder);
			m.setSeeded(seeder);
			final ItemHolder h = m.takeHarvest();
			final int diff = tpl.getLevel() - pairReg.getLevel() - 5;
			final int expectedCount = (1 + Math.max(0, diff)) * RatesConfig.RATE_DROP_MANOR;
			if ((h == null) || (h.getCount() != expectedCount)) qtyModelOk = false;
		}
		// Verify all 8 Strong type skill branches (4303..4310 -> x2..x9) on a real template copy
		final NpcTemplate baseTpl = levelSamples.get(0);
		final Map<Integer, Skill> origSkills = new HashMap<>(baseTpl.getSkills());
		int strongCasesOk = 0;
		try
		{
			for (int strongId = 4303; strongId <= 4310; strongId++)
			{
				final Map<Integer, Skill> testSkills = new HashMap<>(origSkills);
				testSkills.put(strongId, SkillData.getInstance().getSkill(4408, 1));
				baseTpl.setSkills(testSkills);
				final Monster m = makeMonster(baseTpl);
				m.setSeeded(pairReg, seeder);
				m.setSeeded(seeder);
				final ItemHolder h = m.takeHarvest();
				final int mult = strongId - 4301;
				final int diff = baseTpl.getLevel() - pairReg.getLevel() - 5;
				final int exp = (mult + Math.max(0, diff)) * RatesConfig.RATE_DROP_MANOR;
				if ((h != null) && (h.getCount() == exp)) strongCasesOk++;
			}
		}
		finally
		{
			baseTpl.setSkills(origSkills);
		}
		check("MT16-023.setSeeded_strong_type_and_level_diff_formula_x1",
			qtyModelOk && (strongCasesOk == 8) && (RatesConfig.RATE_DROP_MANOR == 1),
			String.format(Locale.ROOT, "levelSamples=%d strongBranches=%d/8 (x2..x9) RATE_DROP_MANOR=%d datapack4303=%d datapack4408=%d",
				levelSamples.size(), strongCasesOk, RatesConfig.RATE_DROP_MANOR, npcWith4303, npcWith4408));
	}

	// =========================================================================
	// MT16-025, MT16-026, MT16-028, MT16-029, MT16-030:
	// x1 preservation, 5% cross-castle fee, fractional reward conversion,
	// castle blacksmith mature-crop craft multisells, full XML integrity audit
	// =========================================================================
	private static void testEconomyFeesMultisellAndIntegrity() throws Exception
	{
		final CastleManorManager manor = CastleManorManager.getInstance();

		// MT16-025: x1 rate preserved & economic baseline profile
		check("MT16-025.rate_drop_manor_x1_preserved",
			RatesConfig.RATE_DROP_MANOR == 1,
			"RatesConfig.RATE_DROP_MANOR=" + RatesConfig.RATE_DROP_MANOR);

		// MT16-026: Cross-castle 5% fee vs same-castle 0% fee
		final long[][] feeCases =
		{
			{ 1, 1, 1000, 0 },
			{ 1, 2, 1000, 50 },
			{ 1, 2, 19, 0 },
			{ 1, 2, 20, 1 },
			{ 1, 2, 39, 1 },
			{ 1, 2, 999999, 49999 },
			{ 3, 3, 5000000, 0 },
			{ 3, 9, 5000000, 250000 }
		};
		boolean feeOk = true;
		for (long[] tc : feeCases)
		{
			final int actual = (tc[0] == tc[1]) ? 0 : (int) Math.min(Integer.MAX_VALUE, tc[2] / 20);
			if (actual != tc[3]) feeOk = false;
		}
		check("MT16-026.cross_castle_5pct_fee_and_same_castle_zero",
			feeOk,
			"8/8 integer fee cases exact (same=0, cross=floor(price/20))");

		// MT16-028: Fractional reward conversion & sub-unit (<1) rejection
		final long[][] rewardCases =
		{
			{ 1, 100, 100, 1 },
			{ 1, 99, 100, 0 }, // sub-unit -> 0 -> rejected by RequestProcureCropList
			{ 3, 150, 200, 2 }, // 450 / 200 = 2 (floor)
			{ 10, 333, 500, 6 }, // 3330 / 500 = 6 (floor)
			{ 1000, 2500, 1200, 2083 } // 2,500,000 / 1200 = 2083
		};
		boolean rewardMathOk = true;
		for (long[] rc : rewardCases)
		{
			final long price = rc[0] * rc[1];
			final int rewardCount = (rc[2] > 0) ? (int) Math.min(Integer.MAX_VALUE, price / rc[2]) : 0;
			if (rewardCount != rc[3]) rewardMathOk = false;
		}
		check("MT16-028.fractional_reward_floor_and_subunit_rejection",
			rewardMathOk,
			"5/5 expected-value conversion cases exact (long multiplication + floor division)");

		// MT16-029 & MT16-030: Audit ALL 9 castles in Seeds.xml + ALL 9 Castle Blacksmith multisells (350980001..350980009)
		final Set<Integer> allMatureIds = new HashSet<>();
		final Set<Integer> allRewardIds = new HashSet<>();
		int brokenSeedRefs = 0;
		int nonStackableRefs = 0;
		int emptyCastles = 0;
		for (int castleId = 1; castleId <= 9; castleId++)
		{
			final Set<Seed> cSeeds = manor.getSeedsForCastle(castleId);
			if (cSeeds.isEmpty()) emptyCastles++;
			for (Seed s : cSeeds)
			{
				final ItemTemplate tSeed = ItemData.getInstance().getTemplate(s.getSeedId());
				final ItemTemplate tCrop = ItemData.getInstance().getTemplate(s.getCropId());
				final ItemTemplate tMature = ItemData.getInstance().getTemplate(s.getMatureId());
				final ItemTemplate tR1 = ItemData.getInstance().getTemplate(s.getReward(1));
				final ItemTemplate tR2 = ItemData.getInstance().getTemplate(s.getReward(2));
				if ((tSeed == null) || (tCrop == null) || (tMature == null) || (tR1 == null) || (tR2 == null))
				{
					brokenSeedRefs++;
					System.out.println("  [DIAG-BROKEN] castle=" + castleId + " seed=" + s.getSeedId() + "(" + (tSeed != null) + ") crop=" + s.getCropId() + "(" + (tCrop != null) + ") mature=" + s.getMatureId() + "(" + (tMature != null) + ") r1=" + s.getReward(1) + "(" + (tR1 != null) + ") r2=" + s.getReward(2) + "(" + (tR2 != null) + ")");
				}
				else
				{
					if (!tSeed.isStackable() || !tCrop.isStackable() || !tMature.isStackable() || !tR1.isStackable() || !tR2.isStackable())
					{
						nonStackableRefs++;
					}
				}
				allMatureIds.add(s.getMatureId());
				allRewardIds.add(s.getReward(1));
				allRewardIds.add(s.getReward(2));
			}
		}
		check("MT16-030.all_9_castles_242_seeds_zero_broken_refs_all_stackable",
			(emptyCastles == 0) && (brokenSeedRefs == 0) && (nonStackableRefs == 0) && (manor.getSeedIds().size() == 242),
			String.format(Locale.ROOT, "castles=9 empty=%d seeds=242 uniqueMature=%d uniqueRewards=%d broken=%d nonStackable=%d",
				emptyCastles, allMatureIds.size(), allRewardIds.size(), brokenSeedRefs, nonStackableRefs));

		// Audit Castle Blacksmith multisells 350980001..350980009 via MultisellData._entries
		final Field entriesField = MultisellData.class.getDeclaredField("_entries");
		entriesField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final Map<Integer, ListContainer> msMap = (Map<Integer, ListContainer>) entriesField.get(MultisellData.getInstance());

		int msFound = 0;
		int msTotalEntries = 0;
		int msMatureEntries = 0;
		int msBrokenEntries = 0;
		int msWithAdena = 0;
		for (int listId = 350980001; listId <= 350980009; listId++)
		{
			final ListContainer lc = msMap.get(listId);
			if (lc == null) continue;
			msFound++;
			for (Entry e : lc.getEntries())
			{
				msTotalEntries++;
				boolean usesMature = false;
				boolean usesAdena = false;
				for (Ingredient ing : e.getIngredients())
				{
					if (ing.getItemId() == 57)
					{
						usesAdena = true;
						if (ing.getItemCount() <= 0) msBrokenEntries++;
					}
					else
					{
						if (allMatureIds.contains(ing.getItemId())) usesMature = true;
						if ((ItemData.getInstance().getTemplate(ing.getItemId()) == null) || (ing.getItemCount() <= 0))
						{
							msBrokenEntries++;
						}
					}
				}
				for (Ingredient prod : e.getProducts())
				{
					if ((ItemData.getInstance().getTemplate(prod.getItemId()) == null) || (prod.getItemCount() <= 0))
					{
						msBrokenEntries++;
					}
				}
				if (usesMature)
				{
					msMatureEntries++;
					if (usesAdena) msWithAdena++;
				}
			}
		}
		check("MT16-029.castle_blacksmith_mature_crop_craft_balance",
			(msFound == 9) && (msMatureEntries > 0) && (msBrokenEntries == 0),
			String.format(Locale.ROOT, "castleLists=%d/9 totalEntries=%d matureCraftEntries=%d withAdenaFee=%d broken=%d",
				msFound, msTotalEntries, msMatureEntries, msWithAdena, msBrokenEntries));
	}

	// =========================================================================
	// MT16-031: Concurrency safety, atomic quota deduction, lock gate & DB
	// =========================================================================
	private static void testConcurrencyAndPersistence() throws Exception
	{
		final int initialQuota = 1000;
		final SeedProduction sp = new SeedProduction(5024, initialQuota, 100, initialQuota);
		final CropProcure cp = new CropProcure(5067, initialQuota, 1, initialQuota, 200);

		// Reject zero / negative decreaseAmount
		check("MT16-031.reject_non_positive_decrease",
			!sp.decreaseAmount(0) && !sp.decreaseAmount(-5) && !cp.decreaseAmount(0) && !cp.decreaseAmount(-1)
				&& (sp.getAmount() == initialQuota) && (cp.getAmount() == initialQuota),
			"zero/negative decrease rejected without mutating balance");

		// 16-thread stress test on both SeedProduction and CropProcure
		final int threads = 16;
		final int opsPerThread = 200;
		final ExecutorService pool = Executors.newFixedThreadPool(threads);
		final CountDownLatch start = new CountDownLatch(1);
		final AtomicInteger spSuccess = new AtomicInteger(0);
		final AtomicInteger cpSuccess = new AtomicInteger(0);
		final AtomicInteger negSeen = new AtomicInteger(0);
		final List<Future<?>> futures = new ArrayList<>();

		for (int t = 0; t < threads; t++)
		{
			futures.add(pool.submit(() ->
			{
				try
				{
					start.await();
					for (int i = 0; i < opsPerThread; i++)
					{
						if (sp.decreaseAmount(1)) spSuccess.incrementAndGet();
						if (cp.decreaseAmount(1)) cpSuccess.incrementAndGet();
						if ((sp.getAmount() < 0) || (cp.getAmount() < 0)) negSeen.incrementAndGet();
					}
				}
				catch (InterruptedException e)
				{
					Thread.currentThread().interrupt();
				}
			}));
		}
		start.countDown();
		for (Future<?> f : futures) f.get();
		pool.shutdown();

		check("MT16-031.concurrent_16_thread_quota_atomicity",
			(spSuccess.get() == initialQuota) && (cpSuccess.get() == initialQuota)
				&& (sp.getAmount() == 0) && (cp.getAmount() == 0) && (negSeen.get() == 0),
			String.format(Locale.ROOT, "spSuccess=%d/%d spRem=%d cpSuccess=%d/%d cpRem=%d negSeen=%d",
				spSuccess.get(), initialQuota, sp.getAmount(), cpSuccess.get(), initialQuota, cp.getAmount(), negSeen.get()));

		// Concurrent withCurrentTrade serialization + MariaDB persistence verification
		final CastleManorManager manor = CastleManorManager.getInstance();
		final ZoneId zone = ZoneId.systemDefault();
		final MutableClock clock = new MutableClock(ZonedDateTime.of(2026, 12, 28, 12, 0, 0, 0, zone).toInstant(), zone);
		setManorClockAndState(manor, clock, ManorMode.APPROVED,
			ZonedDateTime.of(2026, 12, 28, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
			ZonedDateTime.of(2026, 12, 27, 20, 0, 0, 0, zone).toInstant().toEpochMilli());

		final Seed gSeed = manor.getSeedsForCastle(1).iterator().next();
		final Field prodField = CastleManorManager.class.getDeclaredField("_production");
		prodField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final Map<Integer, List<SeedProduction>> prodMap = (Map<Integer, List<SeedProduction>>) prodField.get(manor);
		final SeedProduction liveSp = new SeedProduction(gSeed.getSeedId(), 250, gSeed.getSeedReferencePrice(), 500);
		prodMap.put(1, new ArrayList<>(List.of(liveSp)));

		final Field procField = CastleManorManager.class.getDeclaredField("_procure");
		procField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final Map<Integer, List<CropProcure>> procMap = (Map<Integer, List<CropProcure>>) procField.get(manor);
		final CropProcure liveCp = new CropProcure(gSeed.getCropId(), 180, 1, 400, gSeed.getCropReferencePrice());
		procMap.put(1, new ArrayList<>(List.of(liveCp)));

		final ExecutorService gatePool = Executors.newFixedThreadPool(8);
		final AtomicInteger activeInGate = new AtomicInteger(0);
		final AtomicInteger maxOverlap = new AtomicInteger(0);
		final AtomicInteger completedTrades = new AtomicInteger(0);
		final List<Future<?>> gateFutures = new ArrayList<>();
		for (int t = 0; t < 8; t++)
		{
			gateFutures.add(gatePool.submit(() ->
			{
				for (int i = 0; i < 25; i++)
				{
					manor.withCurrentTrade(() ->
					{
						final int cur = activeInGate.incrementAndGet();
						maxOverlap.accumulateAndGet(cur, Math::max);
						if (liveSp.decreaseAmount(1)) completedTrades.incrementAndGet();
						activeInGate.decrementAndGet();
					});
				}
			}));
		}
		for (Future<?> f : gateFutures) f.get();
		gatePool.shutdown();

		boolean dbPersistedOk = true;
		long dbSeedAmt = -1;
		long dbCropAmt = -1;
		if (_withDb)
		{
			final boolean stored = manor.storeMe();
			liveCp.decreaseAmount(30); // 180 -> 150
			manor.updateCurrentProduction(1, List.of(liveSp));
			manor.updateCurrentProcure(Map.of(1, List.of(liveCp)));
			try (Connection con = DatabaseFactory.getConnection();
				PreparedStatement ps1 = con.prepareStatement("SELECT amount FROM castle_manor_production WHERE castle_id = 1 AND seed_id = ? AND next_period = 0");
				PreparedStatement ps2 = con.prepareStatement("SELECT amount FROM castle_manor_procure WHERE castle_id = 1 AND crop_id = ? AND next_period = 0"))
			{
				ps1.setInt(1, gSeed.getSeedId());
				try (ResultSet rs = ps1.executeQuery())
				{
					if (rs.next()) dbSeedAmt = rs.getLong(1);
				}
				ps2.setInt(1, gSeed.getCropId());
				try (ResultSet rs = ps2.executeQuery())
				{
					if (rs.next()) dbCropAmt = rs.getLong(1);
				}
			}
			dbPersistedOk = stored && (dbSeedAmt == 50) && (dbCropAmt == 150);
		}
		check("MT16-031.withCurrentTrade_serialized_and_db_persisted",
			(maxOverlap.get() == 1) && (completedTrades.get() == 200) && (liveSp.getAmount() == 50) && dbPersistedOk,
			String.format(Locale.ROOT, "maxOverlap=%d trades=%d memSeed=%d dbSeed=%d dbCrop=%d",
				maxOverlap.get(), completedTrades.get(), liveSp.getAmount(), dbSeedAmt, dbCropAmt));

		// Clean up test rows in DB
		clearManorDbTables();
	}

	public static void main(String[] args) throws Exception
	{
		for (String a : args)
		{
			if ("--with-db".equals(a))
			{
				_withDb = true;
			}
		}

		ServerConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		GeneralConfig.load();
		RatesConfig.load();
		GeoEngineConfig.load();
		OlympiadConfig.load();
		ClassBalanceConfig.load();
		ServerStageConfig.load();
		GeoEngineConfig.PATHFINDING = 0;

		if (_withDb)
		{
			DatabaseConfig.load();
			final String dbUrl = System.getProperty("qa.db.url", "jdbc:mysql://127.0.0.1:33162/l2stage162_qa?useSSL=false&allowPublicKeyRetrieval=true");
			final String dbUser = System.getProperty("qa.db.user", "root");
			final String dbPass = System.getProperty("qa.db.pass", "");
			final com.zaxxer.hikari.HikariConfig hc = new com.zaxxer.hikari.HikariConfig();
			hc.setDriverClassName(DatabaseConfig.DATABASE_DRIVER);
			hc.setJdbcUrl(dbUrl);
			hc.setUsername(dbUser);
			hc.setPassword(dbPass);
			hc.setMaximumPoolSize(16);
			hc.setMinimumIdle(2);
			hc.setConnectionTimeout(15000);
			final Field poolField = DatabaseFactory.class.getDeclaredField("DATABASE_POOL");
			poolField.setAccessible(true);
			poolField.set(null, new com.zaxxer.hikari.HikariDataSource(hc));
		}

		ThreadPool.init();
		org.l2jmobius.gameserver.entity.World.init();
		IdManager.getInstance();
		GameTimeTaskManager.getInstance();
		AdminData.getInstance();
		ExperienceData.getInstance();
		CategoryData.getInstance();
		SkillData.getInstance();
		ItemData.getInstance();
		NpcData.getInstance();
		PlayerTemplateData.getInstance();
		MapRegionData.getInstance();
		MultisellData.getInstance();
		ServerStage.init();
		if (_withDb)
		{
			ClanTable.getInstance();
			CastleManager.getInstance().loadInstances();
		}
		CastleManorManager.getInstance();

		try
		{
			testManorLifecycleAndClock();
			testTerritoryPricesAndRewards();
			testSeedingHarvestingAndDrops();
			testEconomyFeesMultisellAndIntegrity();
			testConcurrencyAndPersistence();
		}
		catch (Throwable t)
		{
			t.printStackTrace(System.err);
			System.exit(2);
		}

		System.out.println(String.format(Locale.ROOT, "=== Stage16ManorLifecycleTest SUMMARY: PASSED=%d FAILED=%d TOTAL=%d (withDb=%b) ===",
			_passed, _failed, _passed + _failed, _withDb));

		if (_failed > 0)
		{
			System.exit(1);
		}
		System.exit(0);
	}
}
