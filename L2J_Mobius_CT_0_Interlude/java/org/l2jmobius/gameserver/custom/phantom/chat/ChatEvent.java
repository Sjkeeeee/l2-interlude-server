/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Something a phantom may answer.
 * @param kind what happened
 * @param phantom the phantom that answers
 * @param sender the other player (a live player for the direct kinds), may be null for ambient lines
 * @param text what the sender wrote (empty for a party invite)
 */
public record ChatEvent(Kind kind, Player phantom, Player sender, String text)
{
	public enum Kind
	{
		/** A live player whispered (private message) to the phantom. Direct address. */
		WHISPER(true),
		/** A live player wrote the phantom's name in nearby/shout/trade chat. Direct address. */
		MENTION(true),
		/** A live player invited the phantom to a party (text = the phantom's decision, see PhantomParty). Direct address. */
		PARTY_INVITE(true),
		/** A live party member wrote the phantom's name in party chat. Direct address, answered in party chat. */
		PARTY_MENTION(true),
		/** Background chatter, reactions (death, level up, greetings). Never goes to the LLM. */
		AMBIENT(false);
		
		private final boolean _direct;
		
		Kind(boolean direct)
		{
			_direct = direct;
		}
		
		/** @return true if this is a live player's direct address: the only kind that may ever reach the LLM brain. */
		public boolean isDirectAddress()
		{
			return _direct;
		}
	}
}
