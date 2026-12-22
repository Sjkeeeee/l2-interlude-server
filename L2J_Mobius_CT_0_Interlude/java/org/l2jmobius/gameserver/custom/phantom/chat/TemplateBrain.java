/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomParty;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.phantom.PhantomSpots;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomStores;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Local answers from the Russian corpus without any LLM: a keyword intent classifier (Russian, slang and common latin spellings) picks the
 * section "ru_&lt;intent&gt;" (persona variant when it exists) and fills %name% %lvl% %class% %zone% %loc% %town% %their_lvl% %facts%.
 */
public class TemplateBrain implements PhantomChatBrain
{
	private record Rule(String section, Pattern pattern)
	{
	}
	
	private static final Pattern LEVEL_NUMBER = Pattern.compile("\\b([1-7]?[0-9]|80)\\b", Pattern.UNICODE_CHARACTER_CLASS);
	
	// Order matters: the first match wins.
	private static final List<Rule> RULES = List.of(
		rule("ru_bot", "\\bбот|\\bbot\\b|ты робот|ты живой|ты реальн"),
		rule("ru_party_no", "пати|\\bпт\\b|\\bpt\\b|party|групп"),
		rule("ru_clan_no", "клан|clan"),
		rule("ru_buff_no", "баф|buff"),
		rule("ru_help_no", "помог|хелп|help|спаси"),
		rule("ru_duel", "дуэл|дуел|duel"),
		rule("ru_spot", "где.{0,12}кач|куда.{0,12}кач|где.{0,12}фарм|спот"),
		rule("ru_where_you", "ты где|где ты|где стоишь|где сейчас"),
		rule("ru_level", "лвл|левел|уров|\\blvl|level"),
		rule("ru_class", "класс|проф|кто по|за кого"),
		rule("ru_how_are_you", "как дела|как ты|как оно|как жизнь|как сам|как кач"),
		rule("ru_price_dunno", "почем|почём|сколько стоит|цен[аы]|\\bwts\\b|\\bwtb\\b|продам|куплю"),
		rule("ru_quest", "квест|quest"),
		rule("ru_drop", "пада|дроп|drop"),
		rule("ru_come", "иди сюда|подойди|сюда иди|come"),
		rule("ru_follow_no", "за мной|follow"),
		rule("ru_stop", "стой|хватит|отстань|отвали"),
		rule("ru_insult", "\\bнуб|дур[ао]к|туп|идиот|\\bлох|урод|бесишь|noob"),
		rule("ru_thanks", "спасиб|\\bспс|благодар|\\bthx|\\bty\\b|thanks"),
		rule("ru_bye", "\\bпока\\b|\\bбб\\b|\\bbb\\b|\\bбай\\b|до встреч|bye"),
		rule("ru_greet", "привет|\\bприв\\b|\\bхай\\b|здаров|здоров|здравств|салам|\\bhi\\b|hello|\\byo\\b|ку\\b"),
		rule("ru_joke", "ахах|хаха|\\bлол|\\bxd|\\bкек|\\bору\\b|\\blol"),
		rule("ru_yes", "^(да|ага|угу|ок|окей|ok|yes)\\b"),
		rule("ru_no", "^(нет|неа|no)\\b"));
	
	private static Rule rule(String section, String regex)
	{
		return new Rule(section, Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS));
	}
	
	@Override
	public String name()
	{
		return "template";
	}
	
	@Override
	public boolean isAvailable()
	{
		return true;
	}
	
	/** @return the corpus section for a message (intent), "ru_other" when nothing matches. */
	public static String classify(String text)
	{
		final String t = text == null ? "" : text.toLowerCase(Locale.ROOT).replace('ё', 'е').strip();
		for (Rule r : RULES)
		{
			if (r.pattern().matcher(t).find())
			{
				return r.section();
			}
		}
		return "ru_other";
	}
	
	@Override
	public CompletableFuture<String> reply(ChatEvent event, List<String> history)
	{
		return CompletableFuture.completedFuture(answer(event));
	}
	
	/** The template answer (synchronous; also the fallback of every LLM brain). */
	public String answer(ChatEvent event)
	{
		final Player me = event.phantom();
		final Player other = event.sender();
		final Map<String, String> vars = vars(me, other);
		final String persona = PhantomChat.persona(me);
		
		String section;
		switch (event.kind())
		{
			case AMBIENT:
			{
				section = event.text();
				break;
			}
			case PARTY_INVITE:
			{
				// The decision was taken by PhantomParty (text = decision); "high" = the inviter is far above this phantom.
				section = switch (event.text() == null ? "" : event.text())
				{
					case PhantomParty.ACCEPT -> "party_yes";
					case PhantomParty.HIGH -> "ru_party_high";
					case PhantomParty.LOW -> "ru_party_low";
					case PhantomParty.FULL -> "ru_party_full";
					default -> "ru_party_no";
				};
				break;
			}
			default:
			{
				section = classify(event.text());
				if (PhantomConfig.RELATIONSHIP_ENABLED && (me != null) && (other != null) && ("ru_greet".equals(section) || "ru_other".equals(section)))
				{
					final PhantomRelationshipMemory.RelationshipTier tier = PhantomRelationshipMemory.getInstance().getTier(me.getObjectId(), other.getObjectId());
					if ((tier == PhantomRelationshipMemory.RelationshipTier.ALLY) || (tier == PhantomRelationshipMemory.RelationshipTier.FRIENDLY))
					{
						section = "relationship_friend_greet";
					}
					else if (tier == PhantomRelationshipMemory.RelationshipTier.ENEMY)
					{
						section = "relationship_rival_taunt";
					}
				}
				if (section.equals("ru_spot"))
				{
					// Facts from the KB: a hunting zone for the level asked (or the asker's level).
					int level = other == null ? me.getLevel() : other.getLevel();
					final Matcher m = LEVEL_NUMBER.matcher(event.text());
					if (m.find())
					{
						level = Integer.parseInt(m.group(1));
					}
					final PhantomSpots.Spot spot = PhantomSpots.pick(Math.max(1, level), "any");
					if ((spot != null) && (spot.nameRu() != null))
					{
						vars.put("facts", spot.nameRu());
					}
					else
					{
						section = "ru_dunno";
					}
				}
				else if (section.equals("ru_where_you"))
				{
					section = PhantomChat.has("ru_where_you") ? "ru_where_you" : "ru_where";
					vars.put("facts", vars.get("loc"));
				}
				else if (section.equals("ru_party_no") && (other != null))
				{
					// Asked about a party: same rules as an invite, without the random part.
					final String d = PhantomParty.decide(other, me);
					if (!d.equals(PhantomParty.BUSY) && !d.equals(PhantomParty.FULL))
					{
						section = d.equals(PhantomParty.HIGH) ? "ru_party_high" : (d.equals(PhantomParty.LOW) ? "ru_party_low" : "ru_party_wait");
					}
				}
				else if (section.equals("ru_price_dunno"))
				{
					final String facts = PhantomStores.priceFacts(me);
					if (facts != null)
					{
						section = "ru_price";
						vars.put("facts", facts);
					}
				}
				else if (section.equals("ru_drop"))
				{
					section = "ru_dunno_mob";
				}
				break;
			}
		}
		String line = PhantomChat.line(section, persona, vars);
		if (line == null)
		{
			line = PhantomChat.line(event.kind() == ChatEvent.Kind.AMBIENT ? section.replace("amb_", "") : "ru_dunno", persona, vars);
		}
		if (PhantomConfig.COGNITIVE_AI_ENABLED && event.kind().isDirectAddress() && (me != null))
		{
			final String goalRu = PhantomUtilityPlanner.getInstance().describeCurrentGoalRu(me.getObjectId(), PhantomCraftShopManager.isCrafterClass(me.getPlayerClass()));
			line = PhantomConversationMemory.getInstance().enrichTemplateReply(line, goalRu, section);
		}
		return line;
	}
	
	private static Map<String, String> vars(Player me, Player other)
	{
		final Map<String, String> v = new HashMap<>();
		v.put("me", me.getName());
		v.put("lvl", String.valueOf(me.getLevel()));
		v.put("class", prettyClass(me));
		final PhantomBrain brain = PhantomManager.getInstance().getBrain(me);
		if (brain != null)
		{
			v.put("loc", brain.placeRu());
			v.put("town", PhantomManager.townRu(brain.getHomeTown()));
			if ((brain.getSpot() != null) && (brain.getSpot().nameRu() != null))
			{
				v.put("zone", brain.getSpot().nameRu());
			}
		}
		if (other != null)
		{
			v.put("name", other.getName());
			v.put("their_lvl", String.valueOf(other.getLevel()));
		}
		if (me.getClan() != null)
		{
			v.put("clan", me.getClan().getName());
		}
		return v;
	}
	
	private static String prettyClass(Player me)
	{
		final String n = me.getPlayerClass().name().toLowerCase(Locale.ROOT).replace('_', ' ');
		return PhantomGear.kind(me).equals("MYSTIC") && n.startsWith("human") ? "маг" : n;
	}
}
