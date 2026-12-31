/*
 * Phantom players for L2J Mobius CT_0_Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.chat;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Style filter built from Dot's 50 "bad -> good" pairs: rejects over-polite, bureaucratic, long and AI-ish phrasing,
 * so phantom lines read like short game chat.
 */
public final class PhantomStyleFilter
{
	private static final int MAX_CHARS = 60;
	private static final int MAX_WORDS = 10;
	
	/** Formal / bureaucratic / assistant-like wording that real players do not type in chat. */
	private static final Pattern FORMAL = Pattern.compile(String.join("|",
		"благодар", "пожалуйста", "будьте добр", "не могли бы", "могли бы вы", "здравствуйте", "добрый день", "добрый вечер", "доброе утро", "уважаем",
		"с радостью", "с удовольствием", "к сожалению", "весьма", "чрезвычайно", "позвольте", "с вашего позволения", "вынужден", "в настоящее время",
		"данный", "данную", "данной", "данного", "предостав", "осуществля", "необходимо", "рекомендуется", "прошу ", "обратите внимание",
		"согласно", "полученным данным", "искренн", "сердечно", "выража", "заинтересован", "рассмотр", "испытыва", "способен", "приобрести",
		"запрашиваете", "сотрудничеств", "изготовлю", "активировал", "дальнейшие действия", "предоставить", "настало время", "синхронизировать",
		"относительно меня", "повержен", "неблагоприятн", "стечения обстоятельств", "весьма разочарован", "непосредственной близости", "организованным способом",
		"получении", "поздравля", "максимально возможн", "сосредоточить", "сформировать", "гарантированно", "ближайшее время", "уничтожить указанных",
		"приостановлю", "проведенное вместе", "являются", "коммуникац", "исключительно", "абсолютно неправ", "забавная ситуация", "невероятно",
		"поделиться", "стопроцентн", "уверен, что", "обязательно выполню", "поручени", "в самое ближайшее", "обработано", "живой человек", "конечно! конечно",
		"ха-ха-ха", "некоторую величину", "некоторое количество", "мне \\d+ лет", "пришел с работы", "пришёл с работы", "как (ии|искусственный интеллект|языковая модель|ассистент)",
		"чем могу помочь", "надеюсь,? это", "если у вас есть вопросы",
		"as an ai", "language model", "i would be happy", "certainly!", "how can i help", "dear ", "i apologize", "kindly"),
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	
	/** Answers that admit being a bot/AI/phantom (never said when asked "ты бот?"). Denials like "не бот" are fine. */
	private static final Pattern CONFESSION = Pattern.compile("(?<![\\p{L}])(ии|ai|фантом\\w*|phantom|робот\\w*|нейросет\\w*|программ\\w*|скрипт\\w*|npc)(?![\\p{L}])|(?<!не )(?<![\\p{L}])(бот|бота|ботом|bot)(?![\\p{L}])",
		Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
	
	private PhantomStyleFilter()
	{
	}
	
	/** @return true if the line sounds like a real player's short chat message. */
	public static boolean isHumanStyle(String text)
	{
		if ((text == null) || text.isBlank())
		{
			return false;
		}
		final String t = text.strip();
		if ((t.length() > MAX_CHARS) || (t.split("\\s+").length > MAX_WORDS))
		{
			return false;
		}
		if (FORMAL.matcher(t.toLowerCase(Locale.ROOT)).find())
		{
			return false;
		}
		// Over-punctuated, polished sentences: several full stops or exclamation marks in a short line.
		int stops = 0;
		for (char c : t.toCharArray())
		{
			if ((c == '!') || (c == '.'))
			{
				stops++;
			}
		}
		return stops < 3;
	}
	
	/** @return true if the line admits being a bot/AI/phantom. */
	public static boolean confessesBot(String text)
	{
		return (text != null) && CONFESSION.matcher(text.toLowerCase(Locale.ROOT).replace('ё', 'е')).find();
	}
}
