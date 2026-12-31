package org.l2jmobius.tools.controlpanel;

import java.util.Map;

final class PanelJson
{
	private PanelJson()
	{
	}

	static String encode(Object value)
	{
		final StringBuilder output = new StringBuilder();
		append(output, value);
		return output.toString();
	}

	private static void append(StringBuilder output, Object value)
	{
		switch (value)
		{
			case null -> output.append("null");
			case Number number -> output.append(number);
			case Boolean flag -> output.append(flag);
			case Map<?, ?> map ->
			{
				output.append('{');
				boolean separator = false;
				for (var entry : map.entrySet())
				{
					if (separator)
					{
						output.append(',');
					}
					append(output, entry.getKey().toString());
					output.append(':');
					append(output, entry.getValue());
					separator = true;
				}
				output.append('}');
			}
			case Iterable<?> items ->
			{
				output.append('[');
				boolean separator = false;
				for (Object item : items)
				{
					if (separator)
					{
						output.append(',');
					}
					append(output, item);
					separator = true;
				}
				output.append(']');
			}
			default ->
			{
				output.append('"');
				for (int i = 0; i < value.toString().length(); i++)
				{
					final char ch = value.toString().charAt(i);
					if ((ch == '"') || (ch == '\\'))
					{
						output.append('\\').append(ch);
					}
					else if (ch < 32)
					{
						output.append(String.format("\\u%04x", (int) ch));
					}
					else
					{
						output.append(ch);
					}
				}
				output.append('"');
			}
		}
	}
}
