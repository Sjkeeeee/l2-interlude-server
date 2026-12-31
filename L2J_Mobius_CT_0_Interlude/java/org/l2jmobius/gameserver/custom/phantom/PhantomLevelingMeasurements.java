/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Real leveling measurements from the episode journal, exported as CSV in the column layout of Dot's leveling sheet
 * (config/phantom/kb/leveling/leveling_31_classes.csv), so the measured values can be pasted back into the sheet.
 * Nothing is written to Google; the file is written locally by {@code //phantom learn export}.
 */
public final class PhantomLevelingMeasurements
{
	public static final String DEFAULT_EXPORT_PATH = "data/phantom/state/phantom_leveling_measurements.csv";
	
	/** Level bands of the Dot sheet: [from, to). The last band includes 80. */
	public static final int[][] BANDS =
	{
		{ 1, 6 }, { 6, 11 }, { 11, 16 }, { 16, 20 }, { 20, 26 }, { 26, 31 }, { 31, 36 }, { 36, 40 }, { 40, 46 },
		{ 46, 52 }, { 52, 56 }, { 56, 61 }, { 61, 66 }, { 66, 71 }, { 71, 76 }, { 76, 78 }, { 78, 79 }, { 79, 80 }
	};
	
	private PhantomLevelingMeasurements()
	{
	}
	
	public static int bandIndex(int level)
	{
		for (int i = 0; i < BANDS.length; i++)
		{
			final int from = BANDS[i][0];
			final int to = BANDS[i][1];
			if ((level >= from) && ((level < to) || ((to >= 80) && (level <= to))))
			{
				return i;
			}
		}
		return level < 1 ? 0 : BANDS.length - 1;
	}
	
	private static final class Acc
	{
		long episodes;
		long durationMs;
		double expWeighted; // sum(expPerHour * duration)
		long deaths;
		long shots;
		long potions;
		final Map<String, Long> spotMs = new TreeMap<>();
		final Map<String, String> spotNames = new TreeMap<>();
	}
	
	private static String className(int classId)
	{
		for (PlayerClass pc : PlayerClass.values())
		{
			if (pc.getId() == classId)
			{
				final String n = pc.name().toLowerCase(Locale.ROOT).replace('_', ' ');
				final StringBuilder sb = new StringBuilder();
				for (String w : n.split(" "))
				{
					if (sb.length() > 0)
					{
						sb.append(' ');
					}
					sb.append(w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1));
				}
				return sb.toString();
			}
		}
		return "class " + classId;
	}
	
	private static String csv(String s)
	{
		if (s == null)
		{
			return "";
		}
		if ((s.indexOf(',') >= 0) || (s.indexOf('"') >= 0) || (s.indexOf('\n') >= 0))
		{
			return '"' + s.replace("\"", "\"\"") + '"';
		}
		return s;
	}
	
	private static String num(double v)
	{
		return String.format(Locale.ROOT, "%.1f", v);
	}
	
	/**
	 * Builds the CSV. One line per (target 3rd class, current class, band) of the Dot sheet, in sheet order, with the measured
	 * columns filled from hunting-session episodes of that current class and band; then one line per measured (class, band, spot).
	 * Unmeasured values stay "?".
	 */
	public static String exportCsv(List<PhantomEpisodeJournal.Episode> episodes)
	{
		// key: classId * 100 + band
		final Map<Integer, Acc> byClassBand = new TreeMap<>();
		// key: classId, band, spot
		final Map<String, Acc> bySpot = new TreeMap<>();
		for (PhantomEpisodeJournal.Episode ep : episodes)
		{
			if ((ep == null) || (ep.type() != PhantomEpisodeJournal.EpisodeType.HUNTING_SESSION) || (ep.context() == null) || (ep.outcome() == null))
			{
				continue;
			}
			final PhantomEpisodeJournal.EpisodeContext c = ep.context();
			final PhantomEpisodeJournal.EpisodeOutcome o = ep.outcome();
			final int band = bandIndex(c.level());
			final int key = (c.classId() * 100) + band;
			add(byClassBand.computeIfAbsent(key, k -> new Acc()), c, o);
			final String spot = c.spotKey().isEmpty() ? "?" : c.spotKey();
			final Acc a = bySpot.computeIfAbsent(c.classId() + "|" + String.format("%02d", band) + "|" + spot, k -> new Acc());
			add(a, c, o);
			a.spotNames.putIfAbsent(spot, c.zoneName());
		}
		
		final StringBuilder sb = new StringBuilder(16384);
		sb.append("Целевая 3-я профессия,Текущая профессия (ID),С,До (цель),Основной спот,Эпизоды,Минут замера,")
			.append("Сосок/ч, факт x1,HP банок/ч, факт x1,EXP/ч, факт x1,Смертей,Смертей/ч,Замеренный спот (ключ)\n");
		final List<PhantomLevelingPlan.PlanRow> rows = new ArrayList<>(PhantomLevelingPlan.getInstance().getValidatedRows());
		// Include rows in sheet order; rows not validated are not in the plan, so fall back to raw sheet rows when available.
		final List<String[]> sheet = sheetRows();
		if (!sheet.isEmpty())
		{
			for (String[] r : sheet)
			{
				final int cid = r[3].isEmpty() ? -1 : Integer.parseInt(r[3]);
				final int from = Integer.parseInt(r[4]);
				final int band = bandIndex(from);
				final Acc a = byClassBand.get((cid * 100) + band);
				appendLine(sb, r[0], r[1], r[2], from, Integer.parseInt(r[5]), r[6], a, null);
			}
		}
		else
		{
			rows.sort((x, y) -> Integer.compare(x.row(), y.row()));
			for (PhantomLevelingPlan.PlanRow r : rows)
			{
				final Acc a = byClassBand.get((r.classId() * 100) + bandIndex(r.fromLevel()));
				appendLine(sb, className(r.targetClassId()), className(r.classId()) + " (" + r.classId() + ")", String.valueOf(r.fromLevel()), r.fromLevel(), r.toLevel(), r.spot(), a, null);
			}
		}
		sb.append("\n# По (класс, диапазон, спот)\n");
		sb.append("Текущая профессия (ID),С,До (цель),Спот (ключ),Название зоны,Эпизоды,Минут замера,Сосок/ч, факт x1,HP банок/ч, факт x1,EXP/ч, факт x1,Смертей,Смертей/ч\n");
		for (Map.Entry<String, Acc> e : bySpot.entrySet())
		{
			final String[] k = e.getKey().split("\\|", 3);
			final int cid = Integer.parseInt(k[0]);
			final int band = Integer.parseInt(k[1]);
			final Acc a = e.getValue();
			final double hours = a.durationMs / 3_600_000.0;
			sb.append(csv(className(cid) + " (" + cid + ")")).append(',').append(BANDS[band][0]).append(',').append(BANDS[band][1]).append(',')
				.append(csv(k[2])).append(',').append(csv(a.spotNames.getOrDefault(k[2], ""))).append(',').append(a.episodes).append(',')
				.append(num(a.durationMs / 60000.0)).append(',').append(hours > 0 ? num(a.shots / hours) : "?").append(',')
				.append(hours > 0 ? num(a.potions / hours) : "?").append(',').append(hours > 0 ? num(a.expWeighted / a.durationMs) : "?").append(',')
				.append(a.deaths).append(',').append(hours > 0 ? num(a.deaths / hours) : "?").append('\n');
		}
		return sb.toString();
	}
	
	private static void add(Acc a, PhantomEpisodeJournal.EpisodeContext c, PhantomEpisodeJournal.EpisodeOutcome o)
	{
		a.episodes++;
		a.durationMs += o.durationMs();
		a.expWeighted += o.expPerHour() * o.durationMs();
		a.deaths += o.deaths();
		a.shots += o.shotsSpent();
		a.potions += o.potionsSpent();
	}
	
	private static void appendLine(StringBuilder sb, String target, String current, String fromS, int from, int to, String spot, Acc a, String spotKey)
	{
		sb.append(csv(target)).append(',').append(csv(current)).append(',').append(csv(fromS)).append(',').append(to).append(',').append(csv(spot)).append(',');
		if ((a == null) || (a.durationMs <= 0))
		{
			sb.append(a == null ? 0 : a.episodes).append(',').append(a == null ? "0.0" : num(a.durationMs / 60000.0)).append(",?,?,?,").append(a == null ? 0 : a.deaths).append(",,\n");
			return;
		}
		final double hours = a.durationMs / 3_600_000.0;
		sb.append(a.episodes).append(',').append(num(a.durationMs / 60000.0)).append(',').append(num(a.shots / hours)).append(',').append(num(a.potions / hours)).append(',')
			.append(num(a.expWeighted / a.durationMs)).append(',').append(a.deaths).append(',').append(num(a.deaths / hours)).append(',').append(csv(spotKey == null ? "" : spotKey)).append('\n');
	}
	
	/** Raw sheet rows as [target, current, from, classId, fromInt, to, spot]; class id parsed from "Name (ID)". */
	private static List<String[]> sheetRows()
	{
		final List<String[]> out = new ArrayList<>();
		try
		{
			Path f = Path.of(PhantomLevelingPlan.DEFAULT_DIR, "leveling_31_classes.csv");
			if (!Files.exists(f))
			{
				f = Path.of("L2J_Mobius_CT_0_Interlude/dist/game", PhantomLevelingPlan.DEFAULT_DIR, "leveling_31_classes.csv");
			}
			if (!Files.exists(f))
			{
				return out;
			}
			final List<List<String>> rows = PhantomKnowledgeBase.parseCsv(Files.readString(f, StandardCharsets.UTF_8));
			for (int i = 1; i < rows.size(); i++)
			{
				final List<String> r = rows.get(i);
				if (r.size() < 5)
				{
					continue;
				}
				final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\((\\d+)\\)").matcher(r.get(1));
				final String cid = m.find() ? m.group(1) : "";
				out.add(new String[]
				{
					r.get(0).trim(),
					r.get(1).trim(),
					r.get(2).trim(),
					cid,
					String.valueOf((int) Double.parseDouble(r.get(2).trim())),
					String.valueOf((int) Double.parseDouble(r.get(3).trim())),
					r.get(4).trim()
				});
			}
		}
		catch (Exception e)
		{
			out.clear();
		}
		return out;
	}
	
	public static Path exportToFile(Path target) throws IOException
	{
		final Path dest = target == null ? Path.of(DEFAULT_EXPORT_PATH) : target;
		final Path parent = dest.toAbsolutePath().getParent();
		if ((parent != null) && !Files.exists(parent))
		{
			Files.createDirectories(parent);
		}
		final PhantomEpisodeJournal journal = PhantomEpisodeJournal.getInstance();
		Files.writeString(dest, exportCsv(journal.snapshotRecentEpisodes(Integer.MAX_VALUE)), StandardCharsets.UTF_8);
		return dest;
	}
}
