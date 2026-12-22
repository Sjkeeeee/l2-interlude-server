/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.economy;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.TradeOtherAdd;
import org.l2jmobius.gameserver.network.serverpackets.TradeUpdate;

/**
 * Phase 7: Safe, Exploit-Proof Live {@code /trade} Negotiator.
 * Allows phantoms to inspect items placed into a live trade window by a player, valuate them via
 * {@link PhantomMarketPricing} and {@link ItemTemplate#getReferencePrice()}, place real owned adena
 * (never minting!) into the trade window, negotiate in Russian chat, and confirm when safe.
 */
public final class PhantomTradeNegotiator
{
	public record SafetyCheck(boolean safe, String reason)
	{
	}
	
	public record OfferDecision(boolean accept, long adenaOffer, String reason)
	{
	}
	
	public static final double MIN_BUYBACK_MARGIN = 0.45;
	public static final double MAX_BUYBACK_MARGIN = 0.75;
	public static final long DEFAULT_MAX_ADENA_PER_DEAL = 500_000L;
	public static final int DEFAULT_COOLDOWN_SEC = 30;
	
	/** livePlayerObjectId -> last completed trade timestamp (ms). */
	private final Map<Integer, Long> _cooldowns = new ConcurrentHashMap<>();
	/** phantomObjectId -> pending offer revision token so stale scheduled tasks never override newer items. */
	private final Map<Integer, Long> _tradeRevision = new ConcurrentHashMap<>();
	/** phantomObjectId -> last offered adena amount for confirmation verification. */
	private final Map<Integer, Long> _pendingOfferAdena = new ConcurrentHashMap<>();
	
	public final AtomicLong offersMade = new AtomicLong();
	public final AtomicLong dealsAccepted = new AtomicLong();
	public final AtomicLong dealsDeclined = new AtomicLong();
	public final AtomicLong adenaSpent = new AtomicLong();
	
	private PhantomTradeNegotiator()
	{
	}
	
	// ------------------------------------------------------------------ pure unit-testable safety & valuation
	
	/**
	 * Checks whether a single item offered by a live player is safe for a phantom to buy.
	 */
	public static SafetyCheck evaluateItemSafety(boolean tradeable, boolean questItem, boolean heroItem, boolean augmented, boolean isAdena, long referencePrice, long trackedMarketPrice)
	{
		if (isAdena)
		{
			return new SafetyCheck(false, "adena_for_adena");
		}
		if (!tradeable)
		{
			return new SafetyCheck(false, "not_tradeable");
		}
		if (questItem)
		{
			return new SafetyCheck(false, "quest_item");
		}
		if (heroItem)
		{
			return new SafetyCheck(false, "hero_item");
		}
		if (augmented)
		{
			return new SafetyCheck(false, "augmented_item");
		}
		if ((referencePrice <= 0) && (trackedMarketPrice <= 0))
		{
			return new SafetyCheck(false, "zero_value_junk");
		}
		return new SafetyCheck(true, "ok");
	}
	
	/**
	 * Computes the conservative buyback margin in {@code [0.45..0.75]} based on persona and relationship sentiment.
	 */
	public static double computeBuybackMargin(PhantomPersona persona, double sentiment)
	{
		return computeBuybackMargin(persona, sentiment, null);
	}
	
	/** Phase 12 overload: modulates buyback margin using individual greed, patience, and mood. */
	public static double computeBuybackMargin(PhantomPersona persona, double sentiment, PhantomPsychologyEngine.PsychologyState psych)
	{
		final PhantomPersona.Archetype arch = persona == null ? PhantomPersona.Archetype.CASUAL_EXPLORER : persona.archetype();
		final double base = switch (arch)
		{
			case TRADER_CRAFTER -> 0.50;
			case SOLO_GRINDER -> 0.55;
			case PVP_HUNTER -> 0.58;
			case CASUAL_EXPLORER -> 0.60;
			case PARTY_SOCIAL -> 0.64;
		};
		final double s = PhantomRelationshipMemory.clamp(sentiment);
		final double adj = (s - 0.50) * 0.22;
		final double psychDelta = PhantomPsychologyEngine.computeTradeBuybackMarginDelta(psych);
		return Math.max(MIN_BUYBACK_MARGIN, Math.min(MAX_BUYBACK_MARGIN, base + adj + psychDelta));
	}
	
	/**
	 * Computes a safe, anti-exploit adena offer for a total estimated market value.
	 * Hard invariants:
	 * - Never offers more than {@code phantomAdena} (no adena minting!).
	 * - Never offers more than {@code maxAdenaPerDeal}.
	 * - Declines if total value <= 0 or phantom cannot afford at least half of fair value.
	 */
	public static OfferDecision computeFairOffer(long totalBaseValue, PhantomPersona persona, double sentiment, long phantomAdena, long maxAdenaPerDeal)
	{
		return computeFairOffer(totalBaseValue, persona, sentiment, phantomAdena, maxAdenaPerDeal, null);
	}
	
	/** Phase 12 overload: applies individual psychology traits (greed, patience, mood) to trade offer. */
	public static OfferDecision computeFairOffer(long totalBaseValue, PhantomPersona persona, double sentiment, long phantomAdena, long maxAdenaPerDeal, PhantomPsychologyEngine.PsychologyState psych)
	{
		if (totalBaseValue <= 0)
		{
			return new OfferDecision(false, 0, "zero_value");
		}
		if (phantomAdena <= 0)
		{
			return new OfferDecision(false, 0, "no_adena");
		}
		final long cap = maxAdenaPerDeal > 0 ? maxAdenaPerDeal : DEFAULT_MAX_ADENA_PER_DEAL;
		final double margin = computeBuybackMargin(persona, sentiment, psych);
		long raw = Math.round(totalBaseValue * margin);
		if (raw <= 0)
		{
			return new OfferDecision(false, 0, "too_cheap");
		}
		raw = humanizeOffer(raw);
		if (phantomAdena < Math.max(100L, raw / 2))
		{
			return new OfferDecision(false, 0, "cannot_afford");
		}
		final long capped = Math.min(raw, Math.min(phantomAdena, cap));
		if (capped <= 0)
		{
			return new OfferDecision(false, 0, "capped_zero");
		}
		return new OfferDecision(true, capped, "ok");
	}
	
	/**
	 * Rounds an adena offer to natural player-looking increments.
	 */
	public static long humanizeOffer(long price)
	{
		if (price < 500)
		{
			return Math.max(1, (price / 10) * 10);
		}
		if (price < 5_000)
		{
			return (price / 50) * 50;
		}
		if (price < 50_000)
		{
			return (price / 100) * 100;
		}
		return (price / 500) * 500;
	}
	
	public boolean isOnCooldown(int livePlayerId, long nowMs)
	{
		final Long last = _cooldowns.get(livePlayerId);
		if (last == null)
		{
			return false;
		}
		final long cdMs = Math.max(5, PhantomConfig.TRADE_NEGOTIATOR_COOLDOWN_SEC) * 1000L;
		return (nowMs - last) < cdMs;
	}
	
	public void recordCooldown(int livePlayerId, long nowMs)
	{
		_cooldowns.put(livePlayerId, nowMs);
	}
	
	// ------------------------------------------------------------------ live server hooks (AddTradeItem / TradeDone)
	
	/**
	 * Called from {@code AddTradeItem} strictly when {@code PhantomConfig.ENABLED && PhantomManager.isPhantom(partner)}.
	 */
	public void onLivePlayerAddedItem(Player livePlayer, Player phantom)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.TRADE_NEGOTIATOR_ENABLED || (livePlayer == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (isOnCooldown(livePlayer.getObjectId(), now))
		{
			sayTradeLine(phantom, livePlayer, "trade_decline_price", "чуть позже, только что торговал", 0);
			phantom.cancelActiveTrade();
			dealsDeclined.incrementAndGet();
			return;
		}
		final long rev = now;
		_tradeRevision.put(phantom.getObjectId(), rev);
		final long delayMs = Rnd.get(1500, 3000);
		ThreadPool.schedule(() -> evaluateAndOffer(livePlayer, phantom, rev), delayMs);
	}
	
	private void evaluateAndOffer(Player livePlayer, Player phantom, long expectedRev)
	{
		final Long currentRev = _tradeRevision.get(phantom.getObjectId());
		if ((currentRev == null) || (currentRev.longValue() != expectedRev))
		{
			return; // A newer item was added; wait for the latest evaluation.
		}
		if (!livePlayer.isOnline() || !phantom.isOnline() || phantom.isAlikeDead() || livePlayer.isAlikeDead() || phantom.isInStoreMode())
		{
			return;
		}
		final TradeList liveTrade = livePlayer.getActiveTradeList();
		final TradeList phantomTrade = phantom.getActiveTradeList();
		if ((liveTrade == null) || (phantomTrade == null) || (liveTrade.getPartner() != phantom) || (phantomTrade.getPartner() != livePlayer))
		{
			return;
		}
		if (liveTrade.isConfirmed() || phantomTrade.isConfirmed() || liveTrade.isLocked() || phantomTrade.isLocked())
		{
			return;
		}
		if (phantom.calculateDistance3D(livePlayer) > 150)
		{
			phantom.cancelActiveTrade();
			return;
		}
		
		final Collection<TradeItem> offered = liveTrade.getItems();
		if ((offered == null) || offered.isEmpty())
		{
			return;
		}
		
		long totalBaseValue = 0;
		for (TradeItem ti : offered)
		{
			final Item realItem = livePlayer.getInventory().getItemByObjectId(ti.getObjectId());
			if (realItem == null)
			{
				declineTrade(phantom, livePlayer, "не вижу предмет, сори");
				return;
			}
			final ItemTemplate tpl = realItem.getTemplate();
			final long tracked = PhantomMarketPricing.getInstance().estimatedMarketPrice(realItem.getId());
			final long ref = tpl != null ? tpl.getReferencePrice() : 0;
			final SafetyCheck safety = evaluateItemSafety(realItem.isTradeable(), realItem.isQuestItem(), realItem.isHeroItem(), realItem.isAugmented(), realItem.getId() == 57, ref, tracked);
			if (!safety.safe())
			{
				declineTrade(phantom, livePlayer, "мне такое не надо, сори");
				return;
			}
			final long unit = tracked > 0 ? tracked : ref;
			totalBaseValue += Math.multiplyExact(unit, Math.max(1L, ti.getCount()));
		}
		
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(phantom);
		final double sentiment = PhantomRelationshipMemory.getInstance().getSentiment(phantom.getObjectId(), livePlayer.getObjectId());
		final long realPhantomAdena = phantom.getAdena();
		final PhantomPsychologyEngine.PsychologyState psych = PhantomConfig.PSYCHOLOGY_ENABLED ? PhantomPsychologyEngine.getInstance().getOrCreate(phantom.getObjectId(), phantom.getName()) : null;
		final OfferDecision decision = computeFairOffer(totalBaseValue, brain != null ? brain.getPersona() : null, sentiment, realPhantomAdena, PhantomConfig.TRADE_NEGOTIATOR_MAX_ADENA_PER_DEAL, psych);
		if (!decision.accept())
		{
			final String fallback = "cannot_afford".equals(decision.reason()) || "no_adena".equals(decision.reason()) ? "не, столько адены нет" : "мне такое не надо, сори";
			declineTrade(phantom, livePlayer, fallback);
			return;
		}
		
		// Hard anti-exploit invariant: ONLY place real adena already owned by the phantom.
		final Item adenaItem = phantom.getInventory().getAdenaInstance();
		final long offer = Math.min(decision.adenaOffer(), Math.min(realPhantomAdena, Integer.MAX_VALUE));
		if ((adenaItem == null) || (adenaItem.getCount() < offer) || (offer <= 0))
		{
			declineTrade(phantom, livePlayer, "не, столько адены нет");
			return;
		}
		
		// If phantom already placed adena from an earlier item addition, only add the positive delta.
		long alreadyOffered = 0;
		for (TradeItem pti : phantomTrade.getItems())
		{
			if (pti.getObjectId() == adenaItem.getObjectId())
			{
				alreadyOffered += pti.getCount();
			}
		}
		final long delta = offer - alreadyOffered;
		if (delta > 0)
		{
			final TradeItem added = phantomTrade.addItem(adenaItem.getObjectId(), (int) delta);
			if (added != null)
			{
				livePlayer.sendPacket(new TradeOtherAdd(added));
				phantom.sendPacket(new TradeUpdate(phantomTrade, phantom));
			}
		}
		_pendingOfferAdena.put(phantom.getObjectId(), offer);
		offersMade.incrementAndGet();
		sayTradeLine(phantom, livePlayer, "trade_offer", "дам " + formatAdena(offer) + " за это, пойдёт?", offer);
	}
	
	/**
	 * Called from {@code TradeDone} strictly when {@code PhantomConfig.ENABLED && PhantomManager.isPhantom(partner)}.
	 */
	public void onLivePlayerConfirmed(Player livePlayer, Player phantom)
	{
		if (!PhantomConfig.ENABLED || !PhantomConfig.TRADE_NEGOTIATOR_ENABLED || (livePlayer == null) || (phantom == null) || !PhantomManager.isPhantom(phantom))
		{
			return;
		}
		final long delayMs = Rnd.get(800, 1600);
		ThreadPool.schedule(() ->
		{
			if (!livePlayer.isOnline() || !phantom.isOnline() || (World.getPlayer(livePlayer.getObjectId()) == null))
			{
				return;
			}
			final TradeList liveTrade = livePlayer.getActiveTradeList();
			final TradeList phantomTrade = phantom.getActiveTradeList();
			if ((liveTrade == null) || (phantomTrade == null) || (liveTrade.getPartner() != phantom) || (phantomTrade.getPartner() != livePlayer))
			{
				return;
			}
			if (!liveTrade.isConfirmed() || phantomTrade.isConfirmed() || phantomTrade.isLocked())
			{
				return;
			}
			if (phantom.isAlikeDead() || livePlayer.isAlikeDead() || phantom.isTeleporting() || livePlayer.isTeleporting() || phantom.isInStoreMode() || livePlayer.isInStoreMode() || (phantom.calculateDistance3D(livePlayer) > 150))
			{
				phantom.cancelActiveTrade();
				return;
			}
			final Long expectedOffer = _pendingOfferAdena.remove(phantom.getObjectId());
			if ((expectedOffer == null) || (expectedOffer <= 0) || (liveTrade.getItemCount() <= 0))
			{
				declineTrade(phantom, livePlayer, "подожди, ещё не посмотрел");
				return;
			}
			final List<TradeItem> tradedSnapshot = new ArrayList<>(liveTrade.getItems());
			if (phantomTrade.confirm())
			{
				dealsAccepted.incrementAndGet();
				adenaSpent.addAndGet(expectedOffer);
				recordCooldown(livePlayer.getObjectId(), System.currentTimeMillis());
				// Phase 11: Feed real executed /trade deals into MarketPricing & LearningEngine.
				long totalQty = 0L;
				for (TradeItem ti : tradedSnapshot)
				{
					if ((ti.getItem() != null) && (ti.getItem().getId() != 57))
					{
						totalQty += Math.max(1L, ti.getCount());
					}
				}
				if (totalQty > 0L)
				{
					final long avgUnit = Math.max(1L, expectedOffer / totalQty);
					for (TradeItem ti : tradedSnapshot)
					{
						if ((ti.getItem() != null) && (ti.getItem().getId() != 57))
						{
							PhantomMarketPricing.getInstance().recordExecutedDeal(ti.getItem().getId(), avgUnit, true);
							PhantomLearningEngine.getInstance().recordStoreOutcome(ti.getItem().getId(), true);
						}
					}
				}
				if (PhantomConfig.RELATIONSHIP_ENABLED)
				{
					PhantomRelationshipMemory.getInstance().recordTradeCompleted(phantom.getObjectId(), livePlayer.getObjectId());
				}
				sayTradeLine(phantom, livePlayer, "trade_thanks", "спс за сделку", expectedOffer);
			}
		}, delayMs);
	}
	
	private void declineTrade(Player phantom, Player livePlayer, String fallback)
	{
		_pendingOfferAdena.remove(phantom.getObjectId());
		dealsDeclined.incrementAndGet();
		sayTradeLine(phantom, livePlayer, "trade_decline_price", fallback, 0);
		if (phantom.getActiveTradeList() != null)
		{
			phantom.cancelActiveTrade();
		}
	}
	
	private static void sayTradeLine(Player phantom, Player livePlayer, String section, String fallback, long price)
	{
		if (!PhantomConfig.CHAT_ENABLED)
		{
			return;
		}
		final String line = PhantomChat.line(section, PhantomChat.persona(phantom), Map.of("player", livePlayer.getName(), "price", formatAdena(price)));
		PhantomChat.say(phantom, (line != null) && !line.isBlank() ? line : fallback);
	}
	
	private static String formatAdena(long value)
	{
		return NumberFormat.getIntegerInstance(Locale.FRANCE).format(Math.max(0L, value)).replace('\u00A0', ' ').replace('\u202F', ' ');
	}
	
	public String stats()
	{
		return "tradeNeg[offers=" + offersMade.get() + " accepted=" + dealsAccepted.get() + " declined=" + dealsDeclined.get() + " adenaSpent=" + adenaSpent.get() + "]";
	}
	
	public void clear()
	{
		_cooldowns.clear();
		_tradeRevision.clear();
		_pendingOfferAdena.clear();
	}
	
	public static PhantomTradeNegotiator getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomTradeNegotiator INSTANCE = new PhantomTradeNegotiator();
	}
}
