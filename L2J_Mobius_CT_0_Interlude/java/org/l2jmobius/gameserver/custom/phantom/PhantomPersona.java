/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Deterministic per-character identity, habits, diurnal online curve and human-like jittered timing.
 * Derived strictly from a stable 64-bit hash of (objectId, name) so a character keeps the same
 * personality across logins and server restarts without extra DB columns.
 */
public final class PhantomPersona
{
	public enum Archetype
	{
		SOLO_GRINDER,
		PARTY_SOCIAL,
		TRADER_CRAFTER,
		CASUAL_EXPLORER,
		PVP_HUNTER
	}
	
	public enum PvpStyle
	{
		FIGHT_BACK,
		KITE_AND_FIGHT,
		RETREAT_SOE
	}
	
	private final int _objectId;
	private final String _name;
	private final Archetype _archetype;
	private final PvpStyle _pvpStyle;
	private final double _chatterFactor;
	private final double _afkTendency;
	private final int _sessionMinutes;
	private final int _peakHour;
	private final int _gearVarianceOffset;
	
	private PhantomPersona(int objectId, String name, Archetype archetype, PvpStyle pvpStyle, double chatterFactor, double afkTendency, int sessionMinutes, int peakHour, int gearVarianceOffset)
	{
		_objectId = objectId;
		_name = name;
		_archetype = archetype;
		_pvpStyle = pvpStyle;
		_chatterFactor = chatterFactor;
		_afkTendency = afkTendency;
		_sessionMinutes = sessionMinutes;
		_peakHour = peakHour;
		_gearVarianceOffset = gearVarianceOffset;
	}
	
	public static PhantomPersona of(Player player)
	{
		return of(player.getObjectId(), player.getName());
	}
	
	public static PhantomPersona of(int objectId, String name)
	{
		final String safeName = name == null ? "" : name;
		long h = mix64(((long) objectId << 32) ^ (safeName.hashCode() & 0xFFFFFFFFL) ^ 0x9E3779B97F4A7C15L);
		
		// Archetype distribution: 32% SOLO_GRINDER, 24% PARTY_SOCIAL, 16% TRADER_CRAFTER, 16% CASUAL_EXPLORER, 12% PVP_HUNTER
		final int aRoll = (int) Long.remainderUnsigned(h, 100);
		final Archetype archetype;
		if (aRoll < 32)
		{
			archetype = Archetype.SOLO_GRINDER;
		}
		else if (aRoll < 56)
		{
			archetype = Archetype.PARTY_SOCIAL;
		}
		else if (aRoll < 72)
		{
			archetype = Archetype.TRADER_CRAFTER;
		}
		else if (aRoll < 88)
		{
			archetype = Archetype.CASUAL_EXPLORER;
		}
		else
		{
			archetype = Archetype.PVP_HUNTER;
		}
		
		h = mix64(h + 1);
		final int pRoll = (int) Long.remainderUnsigned(h, 100);
		final PvpStyle pvpStyle;
		if (archetype == Archetype.PVP_HUNTER)
		{
			pvpStyle = pRoll < 70 ? PvpStyle.FIGHT_BACK : PvpStyle.KITE_AND_FIGHT;
		}
		else if (archetype == Archetype.TRADER_CRAFTER || archetype == Archetype.CASUAL_EXPLORER)
		{
			pvpStyle = pRoll < 55 ? PvpStyle.RETREAT_SOE : (pRoll < 85 ? PvpStyle.KITE_AND_FIGHT : PvpStyle.FIGHT_BACK);
		}
		else
		{
			pvpStyle = pRoll < 35 ? PvpStyle.FIGHT_BACK : (pRoll < 72 ? PvpStyle.KITE_AND_FIGHT : PvpStyle.RETREAT_SOE);
		}
		
		h = mix64(h + 2);
		final double chatterBase = 0.45 + (Long.remainderUnsigned(h, 1000) / 1000.0); // 0.45 .. 1.45
		final double chatterFactor = switch (archetype)
		{
			case PARTY_SOCIAL -> Math.min(1.65, chatterBase * 1.25);
			case SOLO_GRINDER -> Math.max(0.35, chatterBase * 0.75);
			default -> chatterBase;
		};
		
		h = mix64(h + 3);
		final double afkBase = 0.20 + (Long.remainderUnsigned(h, 600) / 1000.0); // 0.20 .. 0.80
		final double afkTendency = switch (archetype)
		{
			case TRADER_CRAFTER, CASUAL_EXPLORER -> Math.min(0.88, afkBase + 0.12);
			case SOLO_GRINDER -> Math.max(0.15, afkBase - 0.10);
			default -> afkBase;
		};
		
		h = mix64(h + 4);
		final int sessionBase = 40 + (int) Long.remainderUnsigned(h, 140); // 40 .. 179 min
		final int sessionMinutes = switch (archetype)
		{
			case SOLO_GRINDER, PVP_HUNTER -> sessionBase + 30;
			case CASUAL_EXPLORER -> Math.max(35, sessionBase - 15);
			default -> sessionBase;
		};
		
		h = mix64(h + 5);
		// Peak hour weighted toward prime-time evenings (17..23), with some daytime and night owls.
		final int hrRoll = (int) Long.remainderUnsigned(h, 100);
		final int peakHour;
		if (hrRoll < 58)
		{
			peakHour = 18 + (int) Long.remainderUnsigned(h >>> 8, 6); // 18..23
		}
		else if (hrRoll < 86)
		{
			peakHour = 11 + (int) Long.remainderUnsigned(h >>> 8, 7); // 11..17
		}
		else
		{
			peakHour = (int) Long.remainderUnsigned(h >>> 8, 11); // 0..10
		}
		
		h = mix64(h + 6);
		// Subtle gear enchant variance: mostly 0..+1, occasionally +2..+3 (or -1 for casual/unfunded).
		final int gRoll = (int) Long.remainderUnsigned(h, 100);
		final int gearVarianceOffset;
		if (gRoll < 18)
		{
			gearVarianceOffset = -1;
		}
		else if (gRoll < 62)
		{
			gearVarianceOffset = 0;
		}
		else if (gRoll < 84)
		{
			gearVarianceOffset = 1;
		}
		else if (gRoll < 95)
		{
			gearVarianceOffset = 2;
		}
		else
		{
			gearVarianceOffset = 3;
		}
		
		return new PhantomPersona(objectId, safeName, archetype, pvpStyle, chatterFactor, afkTendency, sessionMinutes, peakHour, gearVarianceOffset);
	}
	
	private static long mix64(long z)
	{
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
	
	public int objectId()
	{
		return _objectId;
	}
	
	public String name()
	{
		return _name;
	}
	
	public Archetype archetype()
	{
		return _archetype;
	}
	
	public PvpStyle pvpStyle()
	{
		return _pvpStyle;
	}
	
	public double chatterFactor()
	{
		return _chatterFactor;
	}
	
	public double afkTendency()
	{
		return _afkTendency;
	}
	
	public int sessionMinutes()
	{
		return _sessionMinutes;
	}
	
	public int peakHour()
	{
		return _peakHour;
	}
	
	public int gearVarianceOffset()
	{
		return _gearVarianceOffset;
	}
	
	/**
	 * How likely this character is to be online at the given local hour (0..23).
	 * @param hourOfDay 0..23
	 * @return affinity in [0.25, 1.0]
	 */
	public double activityAffinity(int hourOfDay)
	{
		final int h = Math.floorMod(hourOfDay, 24);
		final int diff = Math.abs(h - _peakHour);
		final int circularDist = Math.min(diff, 24 - diff);
		// Cosine falloff from peak hour.
		final double cos = (Math.cos((circularDist / 12.0) * Math.PI) + 1.0) * 0.5;
		return 0.25 + (0.75 * cos);
	}
	
	/**
	 * Realistic 24-hour diurnal online curve multiplier in [0.05, 1.0].
	 * Quiet late night (02:00-06:59) < daytime plateau (12:00-17:59) < evening prime-time (18:00-23:59).
	 * @param hourOfDay local hour 0..23
	 * @return multiplier in [0.05, 1.0]
	 */
	public static double diurnalMultiplier(int hourOfDay)
	{
		final int h = Math.floorMod(hourOfDay, 24);
		final double nightMin = Math.max(5, Math.min(100, PhantomConfig.DIURNAL_NIGHT_MIN_PERCENT > 0 ? PhantomConfig.DIURNAL_NIGHT_MIN_PERCENT : 25)) / 100.0;
		final double dayBase = Math.max(nightMin * 100, Math.min(100, PhantomConfig.DIURNAL_DAY_BASE_PERCENT > 0 ? PhantomConfig.DIURNAL_DAY_BASE_PERCENT : 70)) / 100.0;
		final double primePeak = Math.max(dayBase * 100, Math.min(100, PhantomConfig.DIURNAL_PRIME_PEAK_PERCENT > 0 ? PhantomConfig.DIURNAL_PRIME_PEAK_PERCENT : 100)) / 100.0;
		final int primeStart = PhantomConfig.DIURNAL_PRIME_START_HOUR > 0 ? PhantomConfig.DIURNAL_PRIME_START_HOUR : 18;
		final int primeEnd = PhantomConfig.DIURNAL_PRIME_END_HOUR > 0 ? PhantomConfig.DIURNAL_PRIME_END_HOUR : 23;
		
		if ((h >= primeStart) && (h <= primeEnd))
		{
			// Smooth bell peak around middle of prime-time.
			final double mid = (primeStart + primeEnd) / 2.0;
			final double halfSpan = Math.max(1.0, (primeEnd - primeStart) / 2.0);
			final double norm = Math.abs(h - mid) / halfSpan;
			return dayBase + ((primePeak - dayBase) * (0.75 + (0.25 * Math.cos(norm * (Math.PI * 0.5)))));
		}
		if ((h >= 2) && (h <= 6))
		{
			// Deep night trough around 04:00.
			final double trough = Math.abs(h - 4) / 2.0; // 0 at 4:00, 1 at 2:00/6:00
			return nightMin + (0.08 * trough);
		}
		if ((h >= 7) && (h <= 11))
		{
			// Morning ramp from nightMin+0.08 to dayBase.
			final double t = (h - 6) / 6.0;
			return (nightMin + 0.08) + ((dayBase - (nightMin + 0.08)) * t);
		}
		if ((h >= 12) && (h < primeStart))
		{
			// Daytime plateau gently rising toward prime-time.
			final double t = (h - 12) / (double) Math.max(1, primeStart - 12);
			return dayBase + ((primePeak - dayBase) * 0.25 * t);
		}
		// Late evening taper (00:00..01:59 or after primeEnd).
		final double t = h == 0 ? 0.55 : 0.35;
		return nightMin + ((dayBase - nightMin) * t);
	}
	
	/**
	 * Desired active phantom count for a configured base target at the given hour of day.
	 * @param maxTarget configured base population
	 * @param hourOfDay local hour 0..23
	 * @return desired count in [0, maxTarget]
	 */
	public static int targetOnlineCount(int maxTarget, int hourOfDay)
	{
		if (maxTarget <= 0)
		{
			return 0;
		}
		final int target = (int) Math.round(maxTarget * diurnalMultiplier(hourOfDay));
		return Math.max(1, Math.min(maxTarget, target));
	}
	
	/**
	 * Human-like skewed delay (sum of 3 uniform samples shifted toward natural reaction time with a realistic right tail).
	 * Produces non-uniform, organic pacing instead of robotic flat uniform ticks.
	 * @param minMs minimum delay in ms
	 * @param maxMs maximum delay in ms
	 * @return delay in [minMs, maxMs]
	 */
	public static long humanDelayMs(long minMs, long maxMs)
	{
		if (maxMs <= minMs)
		{
			return Math.max(0L, minMs);
		}
		// Triangular/Irwin-Hall bell skewed slightly left + occasional longer tail (10% chance).
		final double u;
		if (Rnd.get(100) < 10)
		{
			u = 0.65 + (0.35 * Rnd.nextDouble());
		}
		else
		{
			final double avg = (Rnd.nextDouble() + Rnd.nextDouble() + Rnd.nextDouble()) / 3.0;
			u = Math.pow(avg, 1.15);
		}
		return minMs + Math.round((maxMs - minMs) * Math.max(0.0, Math.min(1.0, u)));
	}
}
