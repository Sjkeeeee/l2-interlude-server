import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomSocialMemory;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.mechanics.variables.PlayerVariables;
import org.l2jmobius.gameserver.network.holders.RequestTrade;
import org.l2jmobius.gameserver.network.holders.TradeList;

/** Actual award and pickup handlers; only the stand and a specific drop quantity are prepared. */
public final class FarmReceiptsLive
{
	private static final int X = 70400, Y = 100300, Z = -3514;
	private static final int SHOT = 1835;
	private static final int STORE_PRICE = 30;
	private static final long RESERVE = 1350;
	private static final Path WARM = Path.of("receipt-warm.local");
	private static final String STAGE_KEY = PhantomLearningEngine.spotBanditKey("WARLORD", 40, "stage-check");
	private static final List<Player> ACTORS = new ArrayList<>();
	private static Map<Integer, PhantomBrain> active;

	private static void check(boolean ok, String step)
	{
		if (!ok)
		{
			throw new AssertionError(step);
		}
	}

	private static Player actor(String name)
	{
		return actor(name, 0, 15);
	}

	private static Player actor(String name, int classId, int level)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(classId), "receipt" + name, name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		check((player != null) && !player.isGM(), "ordinary actor");
		player.getStat().addExp(ExperienceData.getInstance().getExpForLevel(level) + 100);
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(X, Y + 2 * ACTORS.size(), Z);
		ACTORS.add(player);
		active.put(player.getObjectId(), new PhantomBrain(player, "dion", false, false));
		return player;
	}

	private static void window(Player player, String key) throws Exception
	{
		final var method = PhantomBrain.class.getDeclaredMethod("beginSpotSession", PhantomSpots.Spot.class, long.class);
		method.setAccessible(true);
		method.invoke(active.get(player.getObjectId()), new PhantomSpots.Spot(key, key, new Location(X, Y, Z), 1, 50),
			System.currentTimeMillis() - 300_000);
	}

	private static long count(Player player, String field) throws Exception
	{
		final var counter = PhantomBrain.class.getDeclaredField(field);
		counter.setAccessible(true);
		return counter.getLong(active.get(player.getObjectId()));
	}

	private static Monster mob() throws Exception
	{
		final Spawn spawn = new Spawn(20099);
		spawn.setXYZ(X + 20, Y, Z);
		final Monster m = spawn.doSpawn(false).asMonster();
		spawn.stopRespawn();
		return m;
	}

	@SuppressWarnings("unchecked")
	private static void boot() throws Exception
	{
		check(Boolean.getBoolean("phantom.receipts.isolated"), "disposable no-spawn server only");
		new GameServer();
		final long end = System.currentTimeMillis() + 30_000;
		while ((LoginServerThread.getInstance().getServerName() == null) && (System.currentTimeMillis() < end))
		{
			Thread.sleep(100);
		}
		check(LoginServerThread.getInstance().getServerName() != null && World.getPlayers().isEmpty(), "empty isolated server");
		final var field = PhantomManager.class.getDeclaredField("_active");
		field.setAccessible(true);
		active = (Map<Integer, PhantomBrain>) field.get(PhantomManager.getInstance());
		check(active.isEmpty(), "no existing phantoms");
		check(PhantomConfig.ENABLED && PhantomConfig.LEARNING_ENABLED, "enabled test learning and memory");
	}

	private static void paidReceipts(Player buyer, Player otherPhantom) throws Exception
	{
		window(buyer, "paid-receipt");
		final int existing = PhantomEconomy.count(buyer, SHOT);
		buyer.addItem(ItemProcessType.REWARD, SHOT, 2, null, false);
		buyer.addAdena(ItemProcessType.REWARD, 50_000, null, false);
		final int wallet = buyer.getAdena();
		final int npcPrice = PhantomEconomy.basePrice(SHOT);
		final long npcSpent = PhantomEconomy.ADENA_SPENT.get();
		check(PhantomEconomy.buy(buyer, SHOT, 3, 0) == 0 && buyer.getAdena() == wallet, "refused NPC purchase");
		check(PhantomEconomy.buy(buyer, SHOT, 3, npcPrice * 3L) == 3, "successful NPC purchase");
		check(PhantomEconomy.ADENA_SPENT.get() - npcSpent == 3L * npcPrice && count(buyer, "_spotSpentAdena") == 0, "cash purchase separated from consumption");
		check(!buyer.destroyItemByItemId(ItemProcessType.NONE, SHOT, existing + 6, null, false), "refused consumption");
		final long unknown = PhantomEconomy.UNKNOWN_SUPPLIES_USED.get();
		check(buyer.destroyItemByItemId(ItemProcessType.NONE, SHOT, existing + 3, null, false), "consume old stock and first purchased shot");
		check(PhantomEconomy.UNKNOWN_SUPPLIES_USED.get() - unknown == existing + 2 && count(buyer, "_spotSpentAdena") == npcPrice, "old stock has no assumed cost");

		final Player merchant = actor("ReceiptMerchant");
		active.remove(merchant.getObjectId()).stop();
		check(!PhantomManager.isPhantom(merchant), "ordinary player is the shop seller");
		final var listed = merchant.addItem(ItemProcessType.REWARD, SHOT, 5, null, false);
		final var store = new TradeList(merchant);
		check(store.addItem(listed.getObjectId(), 5, STORE_PRICE) != null, "list five shots for sale");
		final int before = buyer.getAdena();
		final long beforeSales = PhantomEconomy.ADENA_EARNED_STORES.get();
		final long beforePurchases = PhantomEconomy.ADENA_SPENT_STORES.get();
		check(store.privateStoreBuy(otherPhantom, Set.of(new RequestTrade(listed.getObjectId(), SHOT, 2, STORE_PRICE))) == 1, "refused store purchase without funds");
		check(listed.getCount() == 5 && PhantomEconomy.ADENA_SPENT_STORES.get() == beforePurchases, "refusal leaves stock and totals unchanged");
		check(store.privateStoreBuy(buyer, Set.of(new RequestTrade(listed.getObjectId(), SHOT, 2, STORE_PRICE))) == 0, "buy two of five from a private store");
		check(buyer.getAdena() == before - 60 && listed.getCount() == 3 && PhantomEconomy.count(buyer, SHOT) == 4, "two delivered and paid");
		check(PhantomEconomy.ADENA_EARNED_STORES.get() == beforeSales && PhantomEconomy.ADENA_SPENT_STORES.get() - beforePurchases == 60, "ordinary seller is outside phantom sales totals");
		check(count(buyer, "_spotSpentAdena") == npcPrice, "store purchase has no double cost");
		check(buyer.destroyItemByItemId(ItemProcessType.NONE, SHOT, 3, null, false), "consume both remaining NPC shots and one store shot");
		check(count(buyer, "_spotSpentAdena") == (3L * npcPrice + STORE_PRICE), "FIFO actual price per received lot");

		final int varnish = 1865;
		otherPhantom.addAdena(ItemProcessType.REWARD, 100, null, false);
		final var goods = buyer.addItem(ItemProcessType.REWARD, varnish, 5, null, false);
		final var sale = new TradeList(buyer);
		check(sale.addItem(goods.getObjectId(), 5, STORE_PRICE) != null, "list five units of varnish");
		check(sale.privateStoreBuy(otherPhantom, Set.of(new RequestTrade(goods.getObjectId(), varnish, 2, STORE_PRICE))) == 0, "sell two of five units");
		check(goods.getCount() == 3 && PhantomEconomy.ADENA_EARNED_STORES.get() - beforeSales == 60, "realized revenue for two delivered units");
		final int walletBeforeNpc = buyer.getAdena();
		final long beforeNpcSales = PhantomEconomy.ADENA_EARNED_NPC.get();
		check(PhantomGear.sellLoot(buyer, false) > 0, "sell remaining stock to NPC");
		final int npcRevenue = buyer.getAdena() - walletBeforeNpc;
		check(npcRevenue > 0 && PhantomEconomy.ADENA_EARNED_NPC.get() - beforeNpcSales == npcRevenue, "NPC sales report only credited adena");

		final long transport = PhantomEconomy.ESCAPE_SCROLLS_USED_COST.get();
		final int scrolls = PhantomEconomy.count(buyer, PhantomGear.SOE);
		if (scrolls > 0)
		{
			check(buyer.destroyItemByItemId(ItemProcessType.NONE, PhantomGear.SOE, scrolls, null, false), "remove prepared unpriced scrolls");
		}
		final int scrollPrice = PhantomEconomy.basePrice(PhantomGear.SOE);
		check(PhantomEconomy.buy(buyer, PhantomGear.SOE, 1, scrollPrice) == 1, "purchase one escape scroll");
		check(buyer.destroyItemByItemId(ItemProcessType.NONE, PhantomGear.SOE, 1, null, false), "native scroll consumption");
		check(PhantomEconomy.ESCAPE_SCROLLS_USED_COST.get() - transport == scrollPrice, "actual transport supply cost");
		System.out.printf("PAID_RECEIPTS_PASS npcUnit=%d storePaid=60 privateRevenue=60 npcRevenue=%d unknownStock=%d transportCost=%d%n", npcPrice, npcRevenue, existing + 2, scrollPrice);
	}

	private static void run() throws Exception
	{
		boot();
		check(ServerStage.current() == 0, "starts from stage D");
		final Player a = actor("FarmReceiptA");
		final Player b = actor("FarmReceiptB");
		paidReceipts(a, b);
		window(a, "receipt-a");
		final Monster first = mob();
		first.setMustRewardExpSp(true);
		final long xpBefore = a.getExp();
		first.reduceCurrentHp(first.getCurrentHp() + 1, a, true, false, null);
		final long nativeXp = a.getExp() - xpBefore;
		check(first.isDead() && (nativeXp > 0) && count(a, "_spotEarnedExp") == nativeXp, "native monster kill awarded actual XP: " + nativeXp);
		a.getStat().addExpAndSp(100.0, 0.0, false);
		check(count(a, "_spotEarnedExp") == nativeXp, "ordinary non-PvE grant excluded");
		window(a, "receipt-5000");
		a.addMonsterExpAndSp(first, 5_000.0, 0, false);
		check(count(a, "_spotEarnedExp") == 5000 && PhantomBrain.computeSpotProfitability(5000, 0, 0, 0, 300_000).xpPerMin() == 1000, "native award path 5000/5min");
		window(a, "receipt-20000");
		a.addMonsterExpAndSp(first, 20_000.0, 0, false);
		check(count(a, "_spotEarnedExp") == 20000 && PhantomBrain.computeSpotProfitability(20000, 0, 0, 0, 300_000).xpPerMin() == 4000, "native award path 20000/5min");
		a.getVariables().set(PlayerVariables.EXP_OFF, true);
		a.addMonsterExpAndSp(first, 25_000.0, 0, false);
		check(count(a, "_spotEarnedExp") == 20000, "EXP OFF not counted as earned");
		a.getVariables().set(PlayerVariables.EXP_OFF, false);

		window(a, "receipt-coins");
		final long beforeCoins = a.getAdena();
		final var ownDrop = first.dropItem(a, 57, 777);
		check((ownDrop != null) && ownDrop.isNativeMonsterDrop(), "native ground provenance attached");
		a.doPickupItem(ownDrop);
		check(a.getAdena() == beforeCoins + 777 && count(a, "_spotEarnedAdena") == 777, "confirmed ground pickup once");
		final var discard = org.l2jmobius.gameserver.managers.ItemManager.createItem(ItemProcessType.REWARD, 57, 69, b, null);
		discard.dropMe(b, X + 16, Y, Z);
		check(!discard.isNativeMonsterDrop(), "player discard not attributed to monster");
		a.doPickupItem(discard);
		check(a.getAdena() == beforeCoins + 846 && count(a, "_spotEarnedAdena") == 777, "discard is received but not credited as farm income");

		final Party party = new Party(a, PartyDistributionType.RANDOM);
		a.setParty(party);
		b.joinParty(party);
		window(a, "receipt-party-a");
		window(b, "receipt-party-b");
		final Monster second = mob();
		second.setMustRewardExpSp(true);
		final long a0 = a.getExp(), b0 = b.getExp();
		second.reduceCurrentHp(second.getCurrentHp() + 1, a, true, false, null);
		final long partyA = a.getExp() - a0, partyB = b.getExp() - b0;
		check((partyA > 0) && (partyB > 0) && count(a, "_spotEarnedExp") == partyA && count(b, "_spotEarnedExp") == partyB, "party actual XP recipient: " + partyA + "/" + partyB);
		final var partyDrop = second.dropItem(a, 57, 777);
		a.doPickupItem(partyDrop);
		check(count(a, "_spotEarnedAdena") + count(b, "_spotEarnedAdena") == 777, "exact ground adena split, no double credit");
		lootAndCapacity(a, b, second);

		a.getStat().addExp(ExperienceData.getInstance().getExpForLevel(40) - a.getExp() - 1);
		window(a, "stage-check");
		a.addMonsterExpAndSp(second, 5000, 0, false);
		check(a.getLevel() == 39 && count(a, "_spotEarnedExp") == 0, "stage D ceiling does not train");
		final var le = PhantomLearningEngine.getInstance();
		le.recordSpotOutcome("WARLORD", 40, "stage-check", 1000, 100, false);
		le.recordSpotOutcome("WARLORD", 40, "stage-check", 1000, 100, false);
		final double weight = le.snapshotSpotBandits().get(STAGE_KEY).discountedVisits();
		final long now = System.currentTimeMillis();
		final var goal = new PhantomLifeGoals.Goal(2503, a.getPlayerClass().getId(), 1, 5_000_000, RESERVE, now, PhantomLifeGoals.Status.SAVING, 0);
		PhantomLifeGoals.getInstance().restore(new PhantomLifeGoals.Snapshot(a.getObjectId(), goal), now);
		ServerStage.set(1, false);
		a.addMonsterExpAndSp(second, 5000, 0, false);
		check(a.getLevel() == 40 && count(a, "_spotEarnedExp") == 5000, "stage C opens actual award");
		check(le.snapshotSpotBandits().get(STAGE_KEY).discountedVisits() == weight * 0.5, "real transition decays once");
		Files.write(WARM, List.of(Integer.toString(a.getObjectId()), Integer.toString(b.getObjectId()), Double.toString(weight * 0.5)));
		System.out.printf("FARM_RECEIPT_PASS nativeXp=%d partyXp=%d/%d groundAd=777 discardUncredited=69 weight=%.2f%n",
			nativeXp, partyA, partyB, weight * 0.5);
		first.deleteMe();
		second.deleteMe();
	}

	private static void lootAndCapacity(Player owner, Player member, Monster source) throws Exception
	{
		final var manager = PhantomManager.getInstance();
		final var ownerBrain = active.get(owner.getObjectId());
		final var memberBrain = active.get(member.getObjectId());
		final var spot = new PhantomSpots.Spot("capacity-control", "capacity-control", new Location(X, Y, Z), 1, 39);
		check(manager.joinSpot(ownerBrain, spot, 1), "first reservation accepted");
		check(!manager.joinSpot(memberBrain, spot, 1), "full spot rejects second reservation");
		manager.leaveSpot(ownerBrain);
		check(manager.joinSpot(memberBrain, spot, 1), "capacity released on departure");
		manager.leaveSpot(memberBrain);

		final Player spoiler = actor("ReceiptSpoiler", 54, 20);
		window(spoiler, "receipt-sweep");
		final long outsiderWallet = spoiler.getAdena();
		final var reserved = source.dropItem(owner, 57, 99);
		check(reserved != null && reserved.isSpawned() && reserved.getOwnerId() == owner.getObjectId(), "ground loot has an active reservation");
		spoiler.doPickupItem(reserved);
		check(reserved.isSpawned() && spoiler.getAdena() == outsiderWallet && count(spoiler, "_spotEarnedAdena") == 0, "refused ground loot produces no receipt");
		owner.doPickupItem(reserved);

		final var spoil = SkillData.getInstance().getSkill(254, 1);
		final var sweep = SkillData.getInstance().getSkill(42, 1);
		for (int attempt = 1; attempt <= 20; attempt++)
		{
			final Monster monster = mob();
			spoil.activateSkill(spoiler, List.of(monster));
			check(monster.getSpoilerObjectId() == spoiler.getObjectId(), "native Spoil applied");
			monster.reduceCurrentHp(monster.getCurrentHp() + 1, spoiler, true, false, null);
			final var loot = monster.getSpoilLootItems();
			if (!loot.isEmpty())
			{
				final int itemId = loot.getFirst().getId();
				final int before = PhantomEconomy.count(spoiler, itemId);
				final long cash = count(spoiler, "_spotEarnedAdena");
				sweep.activateSkill(spoiler, List.of(monster));
				final int after = PhantomEconomy.count(spoiler, itemId);
				check(after > before && !monster.isSweepActive(), "actual spoil delivered to native inventory");
				sweep.activateSkill(spoiler, List.of(monster));
				check(PhantomEconomy.count(spoiler, itemId) == after && count(spoiler, "_spotEarnedAdena") == cash, "Sweep cannot duplicate or record resources as cash");
				monster.deleteMe();
				System.out.printf("FARM_RECEIPT_CONTROLS capacity=1 refusal=true sweepItem=%d quantity=%d%n", itemId, after - before);
				return;
			}
			monster.deleteMe();
		}
		throw new AssertionError("no stock spoil roll in 20 mobs");
	}

	private static void cold() throws Exception
	{
		boot();
		check(ServerStage.current() == 1, "stage C reloaded from test MariaDB");
		final List<String> warm = Files.readAllLines(WARM);
		final int a = Integer.parseInt(warm.get(0)), b = Integer.parseInt(warm.get(1));
		final double weight = Double.parseDouble(warm.get(2));
		final var entry = PhantomLearningEngine.getInstance().snapshotSpotBandits().get(STAGE_KEY);
		check(entry != null && entry.discountedVisits() == weight && entry.snapshot().measuredAdena(), "cold exact visits and cash evidence");
		ServerStage.set(1, false);
		check(entry.discountedVisits() == weight, "repeated C does not discount again");
		final var goal = PhantomLifeGoals.getInstance().get(a);
		check(goal != null && goal.active() && goal.itemId() == 2503 && goal.supplyReserve() == RESERVE, "cold goal and reserve");
		check(PhantomSocialMemory.getInstance().recentCompletedTrades(new PhantomSocialMemory.Pair(a, b), System.currentTimeMillis()) == 1, "cold native trade memory");
		final Player buyer = Player.load(a);
		check(buyer != null && PhantomEconomy.count(buyer, SHOT) == 1, "cold stock in the persisted character inventory");
		buyer.setEnteredWorld();
		buyer.setOnlineStatus(true, false);
		buyer.spawnMe(X, Y, Z);
		active.put(a, new PhantomBrain(buyer, "dion", false, false));
		check(buyer.destroyItemByItemId(ItemProcessType.NONE, SHOT, 1, null, false), "use last store shot after restart");
		check(PhantomEconomy.SUPPLIES_USED_COST.get() == STORE_PRICE && PhantomEconomy.UNKNOWN_SUPPLIES_USED.get() == 0, "cold remaining store price survives");
		System.out.printf("COLD_RECEIPTS_PASS stage=C weight=%.2f reserve=%d trades=1 lastShot=%d%n", weight, RESERVE, STORE_PRICE);
	}

	private static void setBrainField(PhantomBrain brain, String name, Object value) throws Exception
	{
		final var field = PhantomBrain.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(brain, value);
	}

	private static void natural() throws Exception
	{
		boot();
		check(ServerStage.current() == 0, "natural farm on fresh stage D");
		final Location ground = new Location(X, Y, Z);
		for (int i = 0; i < 4; i++)
		{
			final Spawn spawn = new Spawn(20099);
			spawn.setXYZ(X + 120 + (i % 2) * 180, Y + (i / 2) * 180, Z);
			spawn.setAmount(1);
			spawn.setRespawnDelay(20);
			spawn.startRespawn();
			spawn.doSpawn(false);
		}
		final PhantomSpots.Spot spot = new PhantomSpots.Spot("natural-receipts", "natural-receipts", ground, 1, 39);
		final var begin = PhantomBrain.class.getDeclaredMethod("beginSpotSession", PhantomSpots.Spot.class, long.class);
		begin.setAccessible(true);
		for (int i = 1; i <= 2; i++)
		{
			final Player farmer = actor("NaturalFarm" + i, 1, 20);
			final PhantomBrain brain = active.get(farmer.getObjectId());
			farmer.addAdena(ItemProcessType.REWARD, 35_000, null, false);
			PhantomGear.equipForLevel(farmer, false);
			PhantomGear.learnSkills(farmer);
			PhantomGear.restock(farmer);
			farmer.setCurrentHpMp(farmer.getMaxHp(), farmer.getMaxMp());
			farmer.setRunning();
			setBrainField(brain, "_spot", spot);
			setBrainField(brain, "_farmUntil", System.currentTimeMillis() + 340_000L);
			begin.invoke(brain, spot, System.currentTimeMillis());
			setBrainField(brain, "_state", PhantomBrain.State.FARM);
			final long previousExp = farmer.getExp();
			final long previousEarned = PhantomEconomy.FARM_EXPERIENCE_RECEIVED.get();
			final long previousAdena = PhantomEconomy.ADENA_EARNED_FARM.get();
			final long previousCost = PhantomEconomy.SUPPLIES_USED_COST.get() + PhantomEconomy.ESCAPE_SCROLLS_USED_COST.get();
			final long previousUnknown = PhantomEconomy.UNKNOWN_SUPPLIES_USED.get();
			final long started = System.nanoTime();
			Thread.sleep(300_000);
			final long elapsedMs = (System.nanoTime() - started) / 1_000_000;
			final long earned = PhantomEconomy.FARM_EXPERIENCE_RECEIVED.get() - previousEarned;
			final long netExp = farmer.getExp() - previousExp;
			final long adena = PhantomEconomy.ADENA_EARNED_FARM.get();
			final long cost = PhantomEconomy.SUPPLIES_USED_COST.get() + PhantomEconomy.ESCAPE_SCROLLS_USED_COST.get();
			final long unknown = PhantomEconomy.UNKNOWN_SUPPLIES_USED.get();
			System.out.printf(Locale.ROOT, "NATURAL_WINDOW number=%d ms=%d xp=%d xpPerMin=%.3f netXp=%d farmAdena=%d supplyCost=%d unknownSupplies=%d kills=%d deaths=%d state=%s%n",
				i, elapsedMs, earned, earned * 60_000.0 / elapsedMs, netExp, adena - previousAdena,
				cost - previousCost, unknown - previousUnknown, brain.getKills(), brain.getDeaths(), brain.getState());
			check(earned > 0, "window " + i + " must have normal game XP awards");
			PhantomManager.getInstance().despawn(brain);
		}
	}

	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			if (args.length == 1 && "cold".equals(args[0]))
			{
				cold();
			}
			else if (args.length == 1 && "natural".equals(args[0]))
			{
				natural();
			}
			else
			{
				run();
			}
			status = 0;
		}
		catch (Exception | AssertionError error)
		{
			error.printStackTrace();
		}
		System.exit(status);
	}
}
