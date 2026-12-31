/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.network.enums.ChatType;

/**
 * Decides who writes a phantom's answer and delivers it.
 * <ul>
 * <li>Only a live player's direct address ({@link ChatEvent.Kind#isDirectAddress()}: private message, name mention, party invite) may go to the
 * LLM brain (phase 2: Grok), and only when it is available and inside every limit: GrokMaxCallsPerPhantomPerMinute,
 * GrokMaxCallsPerPlayerPerMinute and GrokHourlyBudget.</li>
 * <li>Everything else (background chat, reactions, phantom-to-phantom) uses {@link TemplateBrain}.</li>
 * <li>Over a limit, on timeout, error or an empty answer: silent fallback to the template answer (the player never sees an error).</li>
 * </ul>
 */
public final class PhantomChatRouter
{
	private final TemplateBrain _template = new TemplateBrain();
	private volatile PhantomChatBrain _llm = new GrokBrain();
	
	/** objectId -> recent call times (ms) for the per-minute limits. */
	private final Map<Integer, Deque<Long>> _phantomCalls = new ConcurrentHashMap<>();
	private final Map<Integer, Deque<Long>> _playerCalls = new ConcurrentHashMap<>();
	private final AtomicInteger _hourCalls = new AtomicInteger();
	private volatile long _hour;
	/** "phantomId:playerId" -> last lines of their conversation. */
	private final Map<String, Deque<String>> _history = new ConcurrentHashMap<>();
	/** "phantomId:playerId" -> time of the last answer (anti-spam / anti-loop). */
	private final Map<String, Long> _lastReply = new ConcurrentHashMap<>();
	
	// Counters for //phantom_info.
	public final AtomicLong templateReplies = new AtomicLong();
	public final AtomicLong llmCalls = new AtomicLong();
	public final AtomicLong llmFallbacks = new AtomicLong();
	public final AtomicLong llmDenied = new AtomicLong();
	public final AtomicLong ambientLines = new AtomicLong();
	
	private PhantomChatRouter()
	{
	}
	
	public void setLlmBrain(PhantomChatBrain brain)
	{
		_llm = brain;
	}
	
	public PhantomChatBrain getLlmBrain()
	{
		return _llm;
	}
	
	/** Background / reaction line: always a template, said nearby. */
	public void ambient(ChatEvent event)
	{
		final String line = _template.answer(event);
		if (line != null)
		{
			ambientLines.incrementAndGet();
			PhantomChat.say(event.phantom(), line);
		}
	}
	
	/** A live player addressed a phantom directly (whisper, mention, party invite). */
	public void direct(ChatEvent event)
	{
		final Player phantom = event.phantom();
		final Player sender = event.sender();
		if ((sender == null) || !PhantomConfig.CHAT_ENABLED)
		{
			return;
		}
		final String key = phantom.getObjectId() + ":" + sender.getObjectId();
		final long now = System.currentTimeMillis();
		final boolean isUrgentCancel = PhantomChatActionBridge.isCancellationOrStop(event.text());
		final Long last = _lastReply.get(key);
		if (!isUrgentCancel && (last != null) && ((now - last) < (PhantomConfig.CHAT_REPLY_COOLDOWN_SEC * 1000L)))
		{
			return;
		}
		_lastReply.put(key, now);
		if (PhantomConfig.RELATIONSHIP_ENABLED && (phantom != null))
		{
			PhantomRelationshipMemory.getInstance().recordChat(phantom.getObjectId(), sender.getObjectId());
		}
		// Persona event chat: a real player's direct address is answered by the phantom's archetype when a fitting line exists.
		if (PhantomConfig.PERSONAS_ENABLED && PhantomConfig.EVENT_CHAT_ENABLED && (sender.getClient() != null) && !PhantomManager.isPhantom(sender) && (event.kind() != ChatEvent.Kind.PARTY_INVITE))
		{
			final org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas personas = org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.getInstance();
			final org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event ev = org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.classifyDirect(event.text());
			final String arch = personas.archetypeOf(phantom);
			final org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonas.Decision d = personas.decide(phantom.getObjectId(), arch, ev, phantom.getParty() != null, phantom.getClan() != null, true, now, new java.util.Random(Rnd.nextInt()));
			if (d != null)
			{
				templateReplies.incrementAndGet();
				final ChatEvent ev2 = event;
				ThreadPool.schedule(() ->
				{
					if (!phantom.isOnline())
					{
						return;
					}
					if (ev2.kind() == ChatEvent.Kind.PARTY_MENTION)
					{
						PhantomChat.party(phantom, d.text());
					}
					else if ((d.channel() == org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Channel.PARTY) && (phantom.getParty() != null))
					{
						PhantomChat.party(phantom, d.text());
					}
					else if (ev2.kind() == ChatEvent.Kind.MENTION)
					{
						PhantomChat.say(phantom, d.text());
					}
					else
					{
						PhantomChat.whisper(phantom, sender, d.text());
					}
				}, computeTypingDelayMs(d.text()));
				return;
			}
			if (ev == org.l2jmobius.gameserver.custom.phantom.chat.PhantomPersonaData.Event.BOT_QUESTION)
			{
				// Never fall back to a corpus answer that could confess; stay silent instead.
				return;
			}
		}
		final String incomingText = event.kind() == ChatEvent.Kind.PARTY_INVITE ? "(приглашает в пати)" : event.text();
		final List<String> history = PhantomConversationMemory.getInstance().recordTurn(phantom.getObjectId(), sender.getObjectId(), sender.getName(), incomingText, now);
		
		final PhantomChatActionBridge.ActionType detectedIntent = (PhantomConfig.CHAT_ACTIONS_ENABLED && event.kind().isDirectAddress()) ? PhantomChatActionBridge.detectIntent(event.text()) : PhantomChatActionBridge.ActionType.NONE;
		final boolean useGrok = event.kind().isDirectAddress() && (sender.getClient() != null) && "grok".equals(PhantomConfig.CHAT_BRAIN) && allowLlm(phantom, sender, now);
		
		// In template mode (no LLM), actionable requests trigger the real action + matched Russian reply directly.
		if (!useGrok && (detectedIntent != PhantomChatActionBridge.ActionType.NONE))
		{
			templateReplies.incrementAndGet();
			PhantomChatActionBridge.getInstance().scheduleAction(event, detectedIntent, false);
			return;
		}
		
		CompletableFuture<String> answer;
		if (useGrok)
		{
			llmCalls.incrementAndGet();
			answer = _llm.reply(event, history).completeOnTimeout(null, PhantomConfig.GROK_TIMEOUT_MS, TimeUnit.MILLISECONDS).exceptionally(e -> null).thenApply(s ->
			{
				if ((s == null) || s.isBlank())
				{
					llmFallbacks.incrementAndGet();
					return _template.answer(event);
				}
				return s;
			});
		}
		else
		{
			templateReplies.incrementAndGet();
			answer = CompletableFuture.completedFuture(_template.answer(event));
		}
		
		answer.thenAccept(rawLine ->
		{
			if ((rawLine == null) || rawLine.isBlank())
			{
				return;
			}
			final PhantomChatActionBridge.ParsedAction parsed = PhantomChatActionBridge.parseGrokActionTag(rawLine);
			final String clean = parsed.cleanReply().length() > PhantomConfig.GROK_MAX_REPLY_CHARS ? parsed.cleanReply().substring(0, PhantomConfig.GROK_MAX_REPLY_CHARS) : parsed.cleanReply();
			final PhantomChatActionBridge.ActionType resolvedAction = parsed.action() != PhantomChatActionBridge.ActionType.NONE ? parsed.action() : detectedIntent;
			if (!clean.isBlank())
			{
				PhantomConversationMemory.getInstance().recordTurn(phantom.getObjectId(), sender.getObjectId(), phantom.getName(), clean, System.currentTimeMillis());
				final long typing = computeTypingDelayMs(clean);
				ThreadPool.schedule(() -> deliver(event, clean), typing);
			}
			if (resolvedAction != PhantomChatActionBridge.ActionType.NONE)
			{
				PhantomChatActionBridge.getInstance().scheduleAction(event, resolvedAction, !clean.isBlank());
			}
		});
	}
	
	/**
	 * Realistic human typing delay proportional to message length (2-6 seconds by default, with small natural jitter).
	 * Applies to both TemplateBrain and GrokBrain replies.
	 * @param line message text
	 * @return typing delay in ms
	 */
	public static long computeTypingDelayMs(String line)
	{
		final int minMs = Math.max(500, PhantomConfig.CHAT_TYPING_MIN_MS > 0 ? PhantomConfig.CHAT_TYPING_MIN_MS : 2000);
		final int maxMs = Math.max(minMs, PhantomConfig.CHAT_TYPING_MAX_MS > 0 ? PhantomConfig.CHAT_TYPING_MAX_MS : 6000);
		final int len = line == null ? 0 : line.trim().length();
		// ~1.3s base reaction + ~68ms per char (~3.5 chars/sec reading + typing) + slight jitter.
		final long base = 1300L + (len * 68L) + Rnd.get(-250, 450);
		return Math.max(minMs, Math.min(maxMs, base));
	}
	
	private void deliver(ChatEvent event, String line)
	{
		if (!event.phantom().isOnline())
		{
			return;
		}
		switch (event.kind())
		{
			case MENTION -> PhantomChat.say(event.phantom(), line);
			case PARTY_MENTION -> PhantomChat.party(event.phantom(), line);
			default -> PhantomChat.whisper(event.phantom(), event.sender(), line);
		}
	}
	
	private List<String> remember(String key, String line)
	{
		final Deque<String> h = _history.computeIfAbsent(key, k -> new ArrayDeque<>());
		synchronized (h)
		{
			h.addLast(line);
			while (h.size() > Math.max(1, PhantomConfig.GROK_HISTORY_LINES))
			{
				h.removeFirst();
			}
			return new ArrayList<>(h);
		}
	}
	
	/** All limits must pass; a denied call is counted and the caller falls back to the template. */
	private boolean allowLlm(Player phantom, Player sender, long now)
	{
		if ((_llm == null) || !_llm.isAvailable())
		{
			return false;
		}
		final long hour = now / 3_600_000L;
		if (hour != _hour)
		{
			_hour = hour;
			_hourCalls.set(0);
		}
		if ((_hourCalls.get() >= PhantomConfig.GROK_HOURLY_BUDGET) || !window(_phantomCalls, phantom.getObjectId(), PhantomConfig.GROK_MAX_PER_PHANTOM_PER_MINUTE, now) || !window(_playerCalls, sender.getObjectId(), PhantomConfig.GROK_MAX_PER_PLAYER_PER_MINUTE, now))
		{
			llmDenied.incrementAndGet();
			return false;
		}
		_hourCalls.incrementAndGet();
		record(_phantomCalls, phantom.getObjectId(), now);
		record(_playerCalls, sender.getObjectId(), now);
		return true;
	}
	
	private static boolean window(Map<Integer, Deque<Long>> map, int id, int max, long now)
	{
		if (max <= 0)
		{
			return false;
		}
		final Deque<Long> d = map.computeIfAbsent(id, k -> new ArrayDeque<>());
		synchronized (d)
		{
			while (!d.isEmpty() && ((now - d.peekFirst()) > 60_000))
			{
				d.removeFirst();
			}
			return d.size() < max;
		}
	}
	
	private static void record(Map<Integer, Deque<Long>> map, int id, long now)
	{
		final Deque<Long> d = map.computeIfAbsent(id, k -> new ArrayDeque<>());
		synchronized (d)
		{
			d.addLast(now);
		}
	}
	
	public int getHourCalls()
	{
		return _hourCalls.get();
	}
	
	/** Forget a phantom (despawn). */
	public void forget(int phantomId)
	{
		final String prefix = phantomId + ":";
		_history.keySet().removeIf(k -> k.startsWith(prefix));
		_lastReply.keySet().removeIf(k -> k.startsWith(prefix));
		_phantomCalls.remove(phantomId);
	}
	
	/** @return the chat channel for ambient shouts. */
	public static ChatType shoutType(boolean trade)
	{
		return trade ? ChatType.TRADE : ChatType.SHOUT;
	}
	
	public static PhantomChatRouter getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final PhantomChatRouter INSTANCE = new PhantomChatRouter();
	}
}
