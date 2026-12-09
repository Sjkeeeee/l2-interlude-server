/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Something that writes a phantom's answer. {@link TemplateBrain} (default, local, free) answers everything; an LLM brain (phase 2:
 * {@link GrokBrain}) is only ever asked by {@link PhantomChatRouter} for a live player's direct address and inside the configured budgets.
 */
public interface PhantomChatBrain
{
	/** @return a short name for logs and //phantom_info */
	String name();
	
	/** @return true if the brain can answer now (configured, key present, not disabled). */
	boolean isAvailable();
	
	/**
	 * @param event what to answer
	 * @param history the last lines between this phantom and this player, oldest first ("Name: text"), already cut to the configured size
	 * @return the answer (null or empty = say nothing); may complete later (an LLM call), the router applies a timeout
	 */
	CompletableFuture<String> reply(ChatEvent event, List<String> history);
}
