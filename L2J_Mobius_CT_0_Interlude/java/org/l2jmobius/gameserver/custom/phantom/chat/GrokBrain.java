/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Phase 2 seam for the Grok API (xAI, OpenAI-compatible chat completions at GrokApiUrl). NOT IMPLEMENTED in phase 1: it never makes a network call
 * and reports itself unavailable, so the router always uses {@link TemplateBrain}.
 * <p>
 * Planned contract (phase 2):
 * <ul>
 * <li>Called only by {@link PhantomChatRouter} for {@link ChatEvent.Kind#isDirectAddress()} events from live players, after the per-phantom,
 * per-player and hourly budget checks (GrokMaxCallsPerPhantomPerMinute, GrokMaxCallsPerPlayerPerMinute, GrokHourlyBudget).</li>
 * <li>Short system prompt: phantom name, class, level, location, persona, "answer in Russian like a Lineage 2 player, max GrokMaxReplyChars chars,
 * never say you are a bot or an AI"; user content = the last GrokHistoryLines lines + the new text. Model GrokModel, low max_tokens.</li>
 * <li>Non-blocking HTTP (java.net.http.HttpClient sendAsync) with GrokTimeoutMs; any error, timeout or empty answer completes with null and the
 * router silently falls back to the template answer.</li>
 * </ul>
 */
public class GrokBrain implements PhantomChatBrain
{
	@Override
	public String name()
	{
		return "grok";
	}
	
	@Override
	public boolean isAvailable()
	{
		// Phase 1: never available, even with a key (GrokApiKey is read but unused). Phase 2: available when GrokApiKey is set.
		return false;
	}
	
	@Override
	public CompletableFuture<String> reply(ChatEvent event, List<String> history)
	{
		return CompletableFuture.completedFuture(null);
	}
}
