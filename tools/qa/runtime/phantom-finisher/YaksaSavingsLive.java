import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomLifeGoals;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;

/** A bounded first session of the x1 savings scenario with an ordinary test shop. */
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

	private static Player actor(String name, int classId, int distance)
	{
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(classId), "yaksafixture", name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		require(player != null && !player.isGM(), "ordinary character");
		player.getStat().setLevel((byte) LEVEL);
		player.setEnteredWorld();
		player.setOnlineStatus(true, false);
		player.spawnMe(GROUND.getX() + distance, GROUND.getY(), GROUND.getZ());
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
	private static void firstSession() throws Exception
	{
		ServerStage.set(1, false);
		final Player buyer = actor("YaksaSaver", 55, 0);
		final Player seller = actor("YaksaOffer", 0, 40);
		final int starting = LEVEL * PhantomConfig.BOOTSTRAP_ADENA_PER_LEVEL;
		buyer.addAdena(ItemProcessType.REWARD, starting, null, false);
		for (int itemId : new int[] { 159, 352, 2378, 2411, 2425, 2449 })
		{
			buyer.getInventory().equipItem(buyer.addItem(ItemProcessType.REWARD, itemId, 1, null, false));
		}
		PhantomGear.learnSkills(buyer);
		require(buyer.getActiveWeaponItem().getId() != YAKSA, "D-grade weapon before the first session");
		final int quote = (int) (PhantomEconomy.basePrice(YAKSA) * 85L / 100L);
		final var forSale = seller.addItem(ItemProcessType.REWARD, YAKSA, 1, null, false);
		require(seller.getSellList().addItem(forSale.getObjectId(), 1, quote) != null, "standard private store quoted Yaksa");
		seller.setPrivateStoreType(PrivateStoreType.SELL);
		final int sellerCash = seller.getAdena();
		final var brain = new PhantomBrain(buyer, "dion", false, false);
		final var field = PhantomManager.class.getDeclaredField("_active");
		field.setAccessible(true);
		final var active = (Map<Integer, PhantomBrain>) field.get(PhantomManager.getInstance());
		active.put(buyer.getObjectId(), brain);
		final var goals = PhantomLifeGoals.getInstance();
		final var openingGoal = goals.planWeapon(buyer, System.currentTimeMillis());
		require(openingGoal != null && openingGoal.active() && openingGoal.itemId() == YAKSA, "native goal planner picked Yaksa");
		require(!openingGoal.permits(YAKSA, quote, buyer.getAdena(), 0), "starting wallet does not cover the offer and reserve");
		PhantomGear.restock(buyer);
		for (int i = 0; i < 4; i++)
		{
			final Spawn spawn = new Spawn(20213);
			spawn.setXYZ(GROUND.getX() + 130 + 140 * (i % 2), GROUND.getY() + 160 * (i / 2), GROUND.getZ());
			spawn.setAmount(1);
			spawn.setRespawnDelay(30);
			spawn.startRespawn();
			spawn.doSpawn(false);
		}
		final long xpBefore = buyer.getExp();
		final long npcSalesBefore = PhantomEconomy.ADENA_EARNED_NPC.get();
		assign(brain, "_spot", new PhantomSpots.Spot("yaksa-savings", "yaksa-savings", GROUND, 40, 50));
		assign(brain, "_farmUntil", System.currentTimeMillis() + 250_000L);
		assign(brain, "_state", PhantomBrain.State.FARM);
		System.out.printf("YAKSA_START stage=C starting=%d quote=%d reserve=%d%n", starting, quote, openingGoal.supplyReserve());
		Thread.sleep(330_000);
		final var goal = goals.get(buyer.getObjectId());
		require(goal != null && goal.itemId() == YAKSA && goal.startedAt() == openingGoal.startedAt(), "same financial goal after farming");
		final boolean purchased = goal.status() == PhantomLifeGoals.Status.PURCHASED;
		if (purchased)
		{
			require((buyer.getInventory().getItemByItemId(YAKSA) != null) && (goal.paid() == quote)
				&& (seller.getAdena() - sellerCash == quote), "settled buy matches received Yaksa and seller's wallet");
		}
		else
		{
			require(buyer.getInventory().getItemByItemId(YAKSA) == null, "no automatically equipped target weapon");
		}
		Files.write(CHECKPOINT, List.of(Integer.toString(buyer.getObjectId()), Long.toString(goal.startedAt()),
			Long.toString(goal.supplyReserve()), Long.toString(goal.paid())));
		System.out.printf("YAKSA_PROGRESS xp=%d wallet=%d npcSales=%d target=%s pricePaid=%d state=%s%n",
			buyer.getExp() - xpBefore, buyer.getAdena(), PhantomEconomy.ADENA_EARNED_NPC.get() - npcSalesBefore, goal.status(), goal.paid(), brain.getState());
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
		System.out.printf("YAKSA_COLD balance=%d reserve=%d target=%s sale=%d%n", buyer.getAdena(), goal.supplyReserve(), goal.status(), goal.paid());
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
