import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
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

/** Actual award and pickup handlers; only the stand and a specific drop quantity are prepared. */
public final class FarmReceiptsLive
{
	private static final int X = 70400, Y = 100300, Z = -3514;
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
		final Player player = Player.create(PlayerTemplateData.getInstance().getTemplate(0), "receipt" + name, name,
			new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		check((player != null) && !player.isGM(), "ordinary actor");
		player.getStat().addExp(ExperienceData.getInstance().getExpForLevel(15) + 100);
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
	private static void run() throws Exception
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
		PhantomConfig.ENABLED = true;
		PhantomConfig.LEARNING_ENABLED = true;
		final Player a = actor("FarmReceiptA");
		final Player b = actor("FarmReceiptB");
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
		a.getStat().addExpAndSp(5_000.0, 0.0, false, first);
		check(count(a, "_spotEarnedExp") == 5000 && PhantomBrain.computeSpotProfitability(5000, 0, 0, 0, 300_000).xpPerMin() == 1000, "native award path 5000/5min");
		window(a, "receipt-20000");
		a.getStat().addExpAndSp(20_000.0, 0.0, false, first);
		check(count(a, "_spotEarnedExp") == 20000 && PhantomBrain.computeSpotProfitability(20000, 0, 0, 0, 300_000).xpPerMin() == 4000, "native award path 20000/5min");
		a.getVariables().set(PlayerVariables.EXP_OFF, true);
		a.getStat().addExpAndSp(25_000.0, 0.0, false, first);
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

		a.getStat().addExp(ExperienceData.getInstance().getExpForLevel(40) - a.getExp() - 1);
		window(a, "stage-check");
		a.getStat().addExpAndSp(5000, 0, false, second);
		check(a.getLevel() == 39 && count(a, "_spotEarnedExp") == 0, "stage D ceiling does not train");
		final var le = PhantomLearningEngine.getInstance();
		final String key = PhantomLearningEngine.spotBanditKey("WARLORD", 40, "stage-check");
		le.recordSpotOutcome("WARLORD", 40, "stage-check", 1000, 100, false);
		le.recordSpotOutcome("WARLORD", 40, "stage-check", 1000, 100, false);
		final double weight = le.snapshotSpotBandits().get(key).discountedVisits();
		ServerStage.addStageListener(stage -> le.onStageChanged(ServerStage.name(stage)));
		ServerStage.set(1, false);
		a.getStat().addExpAndSp(5000, 0, false, second);
		check(a.getLevel() == 40 && count(a, "_spotEarnedExp") == 5000, "stage C opens actual award");
		ServerStage.set(1, false);
		check(le.snapshotSpotBandits().get(key).discountedVisits() == weight * 0.5, "real transition decays once; repeated C is inert");
		System.out.printf("FARM_RECEIPT_PASS nativeXp=%d partyXp=%d/%d groundAd=777 discardUncredited=69 weight=%.2f%n",
			nativeXp, partyA, partyB, weight * 0.5);
		first.deleteMe();
		second.deleteMe();
	}

	public static void main(String[] args)
	{
		int status = 1;
		try
		{
			run();
			status = 0;
		}
		catch (Exception | AssertionError error)
		{
			error.printStackTrace();
		}
		finally
		{
			for (Player p : ACTORS)
			{
				if (active != null)
				{
					active.remove(p.getObjectId());
				}
				if (p.isSpawned())
				{
					p.deleteMe();
				}
			}
		}
		System.exit(status);
	}
}
