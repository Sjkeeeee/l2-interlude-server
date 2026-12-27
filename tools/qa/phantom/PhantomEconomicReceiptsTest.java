package org.l2jmobius.gameserver.custom.phantom;

import java.nio.file.Files;
import java.nio.file.Path;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;

/** Acquisition cost, incomplete samples and cold preservation of measured prices. */
public final class PhantomEconomicReceiptsTest
{
	private static int checks;

	private static void check(boolean condition, String name)
	{
		if (!condition)
		{
			throw new AssertionError(name);
		}
		checks++;
	}

	private static void cost(PhantomSupplyStock.Cost actual, long expectedAdena, int expectedUnknown)
	{
		check(actual.adena() == expectedAdena && actual.unknownUnits() == expectedUnknown, "unexpected cost " + actual);
	}

	public static void main(String[] args) throws Exception
	{
		final PhantomSupplyStock original = PhantomSupplyStock.restore("", 51, 4);
		original.add(5, 7);
		original.add(4, 25);
		original.add(2, 0);
		check(!original.snapshot().isEmpty(), "paid and free stock recorded");
		cost(original.remove(6), 14, 4);
		final String saved = original.snapshot();
		final PhantomSupplyStock restored = PhantomSupplyStock.restore(saved, 51, 9);
		cost(restored.remove(4), 46, 0);
		cost(restored.remove(5), 75, 0);
		check(restored.snapshot().isEmpty(), "empty stock has no prices");

		cost(PhantomSupplyStock.restore(saved, 52, 9).remove(9), 0, 9);
		cost(PhantomSupplyStock.restore(saved, 51, 8).remove(8), 0, 8);
		cost(PhantomSupplyStock.restore(saved, 51, 10).remove(10), 121, 1);
		cost(PhantomSupplyStock.restore("51:3,7:4,unknown", 51, 7).remove(7), 0, 7);
		cost(PhantomSupplyStock.restore("51:2147483647,1:2,1", 51, 5).remove(5), 0, 5);
		final PhantomSupplyStock many = PhantomSupplyStock.restore("", 10, 0);
		for (int price = 1; price <= 33; price++)
		{
			many.add(1, price);
		}
		final PhantomSupplyStock bounded = PhantomSupplyStock.restore(many.snapshot(), 10, 33);
		cost(bounded.remove(2), 0, 2);
		cost(bounded.remove(31), 558, 0);

		PhantomConfig.LEARNING_ENABLED = true;
		final var learning = PhantomLearningEngine.getInstance();
		final String key = PhantomLearningEngine.spotBanditKey("MAGE", 20, "qa-receipts");
		learning.recordSpotOutcome("MAGE", 20, "qa-receipts", 1000, 700, false, false);
		var spot = learning.snapshotSpotBandits().get(key).snapshot();
		check(spot.xp() == 1000 && !spot.measuredAdena() && spot.adena() == 0, "unknown expenses preserve XP only");
		learning.recordSpotOutcome("MAGE", 20, "qa-receipts", 1100, -50, true, false);
		learning.recordSpotOutcome("MAGE", 20, "qa-receipts", 1200, 900, false, true);
		spot = learning.snapshotSpotBandits().get(key).snapshot();
		check(spot.adena() == -50 && spot.measuredAdena(), "unknown expenses do not smooth a confirmed loss");
		check(spot.visits() == 3 && spot.xp() > 1000 && spot.deathRate() > 0, "incomplete cost retains XP and deaths");

		final Path file = Files.createTempFile("phantom-receipts-", ".json");
		try
		{
			final var memory = PhantomMemoryPersistence.getInstance();
			check(memory.save(file), "persist measured result");
			check(learning.restoreSpotBandit(key, new PhantomLearningEngine.SpotSnapshot(1, 1, 1, 1, 0, 1)), "overwrite memory control");
			memory.load(file);
			check(learning.snapshotSpotBandits().get(key).snapshot().equals(spot), "reload exact measured result");
			Files.writeString(file, Files.readString(file).replace(",\"measuredAdena\":true", ""));
			memory.load(file);
			final var legacy = learning.snapshotSpotBandits().get(key).snapshot();
			check(!legacy.measuredAdena() && legacy.adena() == 0 && legacy.xp() == spot.xp() && legacy.weight() == spot.weight(), "old price is discarded while XP and weight survive");
		}
		finally
		{
			Files.deleteIfExists(file);
		}
		System.out.println("PhantomEconomicReceiptsTest: " + checks + " checks passed.");
	}
}
