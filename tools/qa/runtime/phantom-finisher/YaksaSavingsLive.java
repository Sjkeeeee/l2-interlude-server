import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomEndgame;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.PhantomWorld;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;

/** Native x1 savings, a cold restart and a controlled private-store checkout. */
public final class YaksaSavingsLive
{
	private static final int YAKSA = 2503;
	private static final int LEVEL = 44;
	private static final Location GROUND = new Location(70400, 100300, -3514);
	private static final Path CHECKPOINT = Path.of("yaksa-savings.local");

	private static void require(boolean condition, String reason)
	{
		if (!condition)
		{
			throw new AssertionError(reason);
		}
	}

	private static Player actor(String name, int classId, Location position, int distance)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(classId), "yaksafixture", name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		require(player != null && !player.isGM(), "ordinary character");
		player.getStat().setLevel((byte) LEVEL);
		player.getStat().setExp(ExperienceData.getInstance().getExpForLevel(LEVEL));
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(position.getX() + distance, position.getY(), position.getZ());
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		player.setRunning();
		return player;
	}

	private static void assign(PhantomBrain brain, String fieldName, Object value) throws ReflectiveOperationException
	{
		final var field = PhantomBrain.class.getDeclaredField(fieldName);
		field.setAccessible(true);
		field.set(brain, value);
	}

	@SuppressWarnings("unchecked")
	private static PhantomBrain register(Player buyer, String town) throws Exception
	{
		final var brain = new PhantomBrain(buyer, town, false, false);
		final var field = PhantomManager.class.getDeclaredField("_active");
		field.setAccessible(true);
		final var active = (Map<Integer, PhantomBrain>) field.get(PhantomManager.getInstance());
		active.put(buyer.getObjectId(), brain);
		return brain;
	}

	private static void offer(Player seller, int price)
	{
		final var item = seller.addItem(ItemProcessType.REWARD, YAKSA, 1, null, false);
		require(seller.getSellList().addItem(item.getObjectId(), 1, price) != null, "ordinary private-store offer");
		seller.setPrivateStoreType(PrivateStoreType.SELL);
	}

	private static void prepareFarm(PhantomBrain brain) throws Exception
	{
		final Spawn spawn = new Spawn(20213);
		spawn.setXYZ(GROUND.getX() + 100, GROUND.getY(), GROUND.getZ());
		spawn.setAmount(1);
		spawn.setRespawnDelay(14);
		spawn.startRespawn();
		spawn.doSpawn(false);
		assign(brain, "_spot", new PhantomSpots.Spot("yaksa-savings", "yaksa-savings", GROUND, 40, 50));
		assign(brain, "_farmUntil", System.currentTimeMillis() + 70_000L);
		assign(brain, "_state", PhantomBrain.State.FARM);
	}

	private static long marketReserve(long wallet)
	{
		return wallet * PhantomEndgame.MARKET_KEEP_ADENA_PERCENT / 100;
	}

	private static void firstSession() throws Exception
	{
		ServerStage.set(1, false);
		final Player buyer = actor("YaksaSaver", 55, GROUND, 0);
		for (int itemId : new int[] { 159, 352, 2378, 2411, 2425, 2449 })
		{
			buyer.getInventory().equipItem(buyer.addItem(ItemProcessType.REWARD, itemId, 1, null, false));
		}
		PhantomGear.learnSkills(buyer);
		buyer.setCurrentHpMp(buyer.getMaxHp(), buyer.getMaxMp());
		require(buyer.getActiveWeaponItem().getId() != YAKSA, "D-grade weapon before the first session");
		final String town = PhantomWorld.nearestTown(buyer.getRace(), LEVEL, GROUND.getX(), GROUND.getY());
		final int quote = (int) (PhantomEconomy.basePrice(YAKSA) * 85L / 100L);
		offer(actor("YaksaReference", 0, GROUND, 40), quote);
		final var brain = register(buyer, town);
		final var goals = PhantomLifeGoals.getInstance();
		final var openingGoal = goals.planWeapon(buyer, System.currentTimeMillis());
		require(openingGoal != null && openingGoal.active() && openingGoal.itemId() == YAKSA, "native goal planner picked Yaksa");
		// One stockup, one reserve and the x1 starting allowance. No further capital is issued.
		final long starting = 2 * openingGoal.supplyReserve() + LEVEL * PhantomConfig.BOOTSTRAP_ADENA_PER_LEVEL;
		buyer.addAdena(ItemProcessType.REWARD, Math.toIntExact(starting), null, false);
		require(!openingGoal.permits(YAKSA, quote, buyer.getAdena(), marketReserve(buyer.getAdena())), "starting wallet cannot cover the reference offer");
		PhantomEndgame.MARKET_BUY_PERCENT = 100;
		PhantomEndgame.marketTick(false);
		require(goals.get(buyer.getObjectId()).quotedPrice() == quote, "native market records the affordable price limit separately from the observed quote");
		PhantomGear.restock(buyer);
		PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(buyer, false);
		final int cpPotions = PhantomEconomy.count(buyer, PhantomSupplyManager.CP_POTION_HIGH);
		final int supplyWallet = buyer.getAdena();
		require(cpPotions > 0 && PhantomGear.sellLoot(buyer, false) == 0 && (buyer.getAdena() == supplyWallet)
			&& (PhantomEconomy.count(buyer, PhantomSupplyManager.CP_POTION_HIGH) == cpPotions), "normal town sales leave purchased CP stock alone");
		final long xpBefore = buyer.getExp();
		final int openingWallet = buyer.getAdena();
		prepareFarm(brain);
		System.out.printf("YAKSA_START stage=C starting=%d quote=%d reserve=%d%n", starting, quote, openingGoal.supplyReserve());
		final long deadline = System.currentTimeMillis() + 65_000;
		while ((System.currentTimeMillis() < deadline) && (buyer.getExp() <= xpBefore))
		{
			Thread.sleep(500);
		}
		brain.stop();
		buyer.abortAttack();
		buyer.abortCast();
		buyer.store(true);
		final var goal = goals.get(buyer.getObjectId());
		require(goal != null && goal.active() && goal.itemId() == YAKSA && goal.startedAt() == openingGoal.startedAt(), "same savings goal after farming");
		require(buyer.getInventory().getItemByItemId(YAKSA) == null, "target absent while saving");
		Files.write(CHECKPOINT, List.of(Integer.toString(buyer.getObjectId()), Long.toString(goal.startedAt()),
			Long.toString(goal.supplyReserve()), Long.toString(goal.paid()), Long.toString(buyer.getAdena()), Long.toString(goal.quotedPrice()),
			Integer.toString(buyer.getX()), Integer.toString(buyer.getY()), Integer.toString(buyer.getZ())));
		System.out.printf("YAKSA_PROGRESS netXp=%d walletBefore=%d wallet=%d target=%s pricePaid=%d state=%s dead=%s pos=%s%n",
			buyer.getExp() - xpBefore, openingWallet, buyer.getAdena(), goal.status(), goal.paid(), brain.getState(), buyer.isDead(), buyer.getLocation());
		require(!buyer.isDead() && buyer.getExp() > xpBefore, "native hunt awarded experience before shutdown");
	}

	private static void cold() throws Exception
	{
		final List<String> checkpoint = Files.readAllLines(CHECKPOINT);
		final int id = Integer.parseInt(checkpoint.get(0));
		final var goal = PhantomLifeGoals.getInstance().get(id);
		final Player buyer = Player.load(id);
		require(ServerStage.current() == 1 && buyer != null && goal != null && goal.itemId() == YAKSA, "restored buyer, stage and goal");
		require(goal.startedAt() == Long.parseLong(checkpoint.get(1)) && goal.supplyReserve() == Long.parseLong(checkpoint.get(2))
			&& goal.paid() == Long.parseLong(checkpoint.get(3)), "goal, reserve and settled amount survive shutdown");
		require(buyer.getAdena() == Long.parseLong(checkpoint.get(4)), "wallet survives shutdown");
		require(goal.quotedPrice() == Long.parseLong(checkpoint.get(5)) && goal.quotedAt() >= goal.startedAt(), "observed listing survives shutdown");
		require(buyer.getX() == Integer.parseInt(checkpoint.get(6)) && buyer.getY() == Integer.parseInt(checkpoint.get(7))
			&& buyer.getZ() == Integer.parseInt(checkpoint.get(8)), "saved farming position");
		require((buyer.getInventory().getItemByItemId(YAKSA) != null) == (goal.status() == PhantomLifeGoals.Status.PURCHASED),
			"target inventory reflects whether a trade committed");
		System.out.printf("YAKSA_COLD balance=%d reserve=%d target=%s sale=%d%n", buyer.getAdena(), goal.supplyReserve(), goal.status(), goal.paid());
		checkout(buyer, goal);
	}

	private static void checkout(Player buyer, PhantomLifeGoals.Goal openingGoal) throws Exception
	{
		final Location saved = buyer.getLocation();
		buyer.setEnteredWorld();
		buyer.setOnlineStatus(true, false);
		buyer.spawnMe(saved.getX(), saved.getY(), saved.getZ());
		buyer.setRunning();
		PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(buyer, false);
		final String town = PhantomWorld.nearestTown(buyer.getRace(), LEVEL, GROUND.getX(), GROUND.getY());
		final Location market = PhantomConfig.TOWNS.get(town);
		// The two prepared prices expose the affordability boundary in an ordinary trip.
		final long openingWallet = buyer.getAdena();
		final long reserve = Math.max(openingGoal.supplyReserve(), marketReserve(openingWallet));
		final int lowerPrice = (int) Math.max(1, openingWallet - reserve + 20);
		final int higherPrice = lowerPrice + 1;
		final Player higherOffer = actor("YaksaOfferHigh", 0, market, -40);
		final Player lowerOffer = actor("YaksaOfferLow", 0, market, 40);
		offer(higherOffer, higherPrice);
		offer(lowerOffer, lowerPrice);
		final int lowerSellerCash = lowerOffer.getAdena();
		final int higherSellerCash = higherOffer.getAdena();
		require(!openingGoal.permits(YAKSA, lowerPrice, openingWallet, marketReserve(openingWallet)),
			"cheapest test offer starts outside the buying budget");
		PhantomEndgame.MARKET_BUY_PERCENT = 100;
		PhantomConfig.TOWN_MIN_SEC = 75;
		PhantomConfig.TOWN_MAX_SEC = 90;
		final long xpBefore = buyer.getExp();
		final long npcSales = PhantomEconomy.ADENA_EARNED_NPC.get();
		final var brain = register(buyer, town);
		prepareFarm(brain);
		final long deadline = System.currentTimeMillis() + 300_000;
		var goal = openingGoal;
		while ((goal.status() != PhantomLifeGoals.Status.PURCHASED) && (System.currentTimeMillis() < deadline))
		{
			Thread.sleep(300);
			goal = PhantomLifeGoals.getInstance().get(buyer.getObjectId());
			require(goal != null && goal.startedAt() == openingGoal.startedAt(), "same goal through the second trip");
		}
		if (goal.status() == PhantomLifeGoals.Status.PURCHASED)
		{
			require((goal.paid() == lowerPrice) && (lowerOffer.getAdena() - lowerSellerCash == lowerPrice)
				&& (higherOffer.getAdena() == higherSellerCash) && (PhantomEconomy.count(buyer, YAKSA) == 1), "the cheaper offer settles once");
			final long equipmentDeadline = System.currentTimeMillis() + 4000;
			while ((buyer.getActiveWeaponItem().getId() != YAKSA) && (System.currentTimeMillis() < equipmentDeadline))
			{
				Thread.sleep(50);
			}
			require(buyer.getInventory().getItemByItemId(YAKSA) != null && buyer.getActiveWeaponItem().getId() == YAKSA,
				"the purchased Yaksa is in inventory and equipped");
			System.out.printf("YAKSA_PURCHASE price=%d higherOffer=%d openingWallet=%d wallet=%d netXp=%d npcSales=%d%n",
				lowerPrice, higherPrice, openingWallet, buyer.getAdena(), buyer.getExp() - xpBefore, PhantomEconomy.ADENA_EARNED_NPC.get() - npcSales);
		}
		else
		{
			require(buyer.getInventory().getItemByItemId(YAKSA) == null, "no free goal weapon");
			System.out.printf("YAKSA_DEFERRED price=%d reserve=%d wallet=%d netXp=%d npcSales=%d state=%s%n",
				lowerPrice, goal.supplyReserve(), buyer.getAdena(), buyer.getExp() - xpBefore,
				PhantomEconomy.ADENA_EARNED_NPC.get() - npcSales, brain.getState());
		}
	}

	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			require(Boolean.getBoolean("phantom.yaksa.isolated"), "disposable no-spawn server only");
			new GameServer();
			require(PhantomConfig.ENABLED && PhantomConfig.STRICT_X1_ECONOMY && PhantomConfig.MEMORY_PERSISTENCE_ENABLED,
				"release economy and persistence");
			PhantomConfig.LIFE_GOALS_ENABLED = true;
			final long timeout = System.currentTimeMillis() + 30_000;
			while ((LoginServerThread.getInstance().getServerName() == null) && (System.currentTimeMillis() < timeout))
			{
				Thread.sleep(100);
			}
			require(LoginServerThread.getInstance().getServerName() != null && World.getPlayers().isEmpty(), "isolated empty world");
			if (args.length == 1 && "yaksa-cold".equals(args[0]))
			{
				cold();
			}
			else
			{
				firstSession();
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
