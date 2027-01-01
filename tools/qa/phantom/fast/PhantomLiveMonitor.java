import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reusable QA layer for live phantom runs: per-phantom time breakdown (farm / travel / town / idle / dead),
 * an early-abort watchdog, and the machine-checked "living player" criteria. The core works on plain
 * {@link Obs} snapshots and timestamps, so it is unit-tested offline without a GameServer.
 */
public final class PhantomLiveMonitor
{
	public enum Bucket
	{
		FARM,
		TRAVEL,
		TOWN,
		IDLE,
		DEAD
	}
	
	/** Watchdog and pass-criteria thresholds (loaded from a properties file by the scenario). */
	public static final class Config
	{
		public long townIdleAbortMs = 120_000;
		public long supplyAbortMs = 60_000;
		public long noXpAbortMs = 300_000;
		public long stallAbortMs = 120_000;
		public long breakdownLogMs = 30_000;
		public long reportWindowMs = 300_000;
		public long townTripMaxMs = 180_000;
		public double minFarmUptime = 0.70;
		public double minWindowUptime = 0.60;
		public int gearGraceLevels = 3;
		public int supplyCheckMinLevel = 8;
		public boolean abortOnPartyWipe = true;
		public boolean requirePositiveAdena = true;
		public boolean requireGear = true;
		public double minProgressionXpPerMinX1 = 160.0;
		
		public static Config fromProperties(java.util.Properties p)
		{
			final Config c = new Config();
			c.townIdleAbortMs = sec(p, "townIdleAbortSec", c.townIdleAbortMs);
			c.supplyAbortMs = sec(p, "supplyAbortSec", c.supplyAbortMs);
			c.noXpAbortMs = sec(p, "noXpAbortSec", c.noXpAbortMs);
			c.stallAbortMs = sec(p, "stallAbortSec", c.stallAbortMs);
			c.breakdownLogMs = sec(p, "breakdownLogSec", c.breakdownLogMs);
			c.reportWindowMs = sec(p, "reportWindowSec", c.reportWindowMs);
			c.townTripMaxMs = sec(p, "townTripMaxSec", c.townTripMaxMs);
			c.minFarmUptime = dbl(p, "minFarmUptime", c.minFarmUptime);
			c.minWindowUptime = dbl(p, "minWindowUptime", c.minWindowUptime);
			c.gearGraceLevels = (int) dbl(p, "gearGraceLevels", c.gearGraceLevels);
			c.supplyCheckMinLevel = (int) dbl(p, "supplyCheckMinLevel", c.supplyCheckMinLevel);
			c.abortOnPartyWipe = bool(p, "abortOnPartyWipe", c.abortOnPartyWipe);
			c.requirePositiveAdena = bool(p, "requirePositiveAdena", c.requirePositiveAdena);
			c.requireGear = bool(p, "requireGear", c.requireGear);
			c.minProgressionXpPerMinX1 = dbl(p, "minProgressionXpPerMinX1", c.minProgressionXpPerMinX1);
			return c;
		}
		
		private static long sec(java.util.Properties p, String k, long defMs)
		{
			final String v = p.getProperty(k);
			return (v == null) ? defMs : (long) (Double.parseDouble(v.trim()) * 1000);
		}
		
		private static double dbl(java.util.Properties p, String k, double def)
		{
			final String v = p.getProperty(k);
			return (v == null) ? def : Double.parseDouble(v.trim());
		}
		
		private static boolean bool(java.util.Properties p, String k, boolean def)
		{
			final String v = p.getProperty(k);
			return (v == null) ? def : Boolean.parseBoolean(v.trim());
		}
	}
	
	/** One observation of one phantom. */
	public static final class Obs
	{
		public int id;
		public String name = "";
		public long t;
		public int level;
		public String cls = "";
		public long exp;
		public long adena;
		public boolean dead;
		public boolean inParty;
		public int partyId;
		public int partyAlive = 1;
		public int partySize = 1;
		/** Brain state name: TOWN, TRAVEL, FARM, REST, RETURN, DEAD, SHOP, FOLLOW, TASK... */
		public String state = "";
		public boolean peace;
		public boolean moving;
		public boolean fighting;
		public boolean sitting;
		public boolean store;
		/** Pull gate: NONE, BUFFS, NO_BUFFER, SHOTS, POTIONS. */
		public String gate = "NONE";
		public int shots;
		public int buffs;
		public String reason = "";
	}
	
	/** Per-phantom accumulated data. */
	public static final class Track
	{
		public final int id;
		public String name;
		public final EnumMap<Bucket, Long> time = new EnumMap<>(Bucket.class);
		public final EnumMap<Bucket, Long> windowTime = new EnumMap<>(Bucket.class);
		public long lastT = -1;
		public Bucket lastBucket;
		public long townIdleSince = -1;
		public long badSupplySince = -1;
		public long stallSince = -1;
		public int stallX;
		public int stallY;
		public long lastXpGainT = -1;
		public long lastExp;
		public long lastBreakdownLog = -1;
		public long windowStart = -1;
		public long windowExp;
		public long windowAdena;
		public int windowDeaths;
		public int windowsReported;
		public int deaths;
		public boolean wasDead;
		public long startExp;
		public long startAdena;
		public long lastAdena;
		public long adenaGained;
		public long adenaSpentObserved;
		public int startLevel;
		public int level;
		public String cls = "";
		public long townTripStart = -1;
		public boolean townTripHadTask = false;
		public long longestTownTripMs;
		public int townTripsOverMax;
		public long necessaryTownMs;
		public long windowNecessaryTownMs;
		public long unbuffedMs;
		public long noShotsMs;
		public final List<String> events = new ArrayList<>();
		public final List<String> stalls = new ArrayList<>();
		public Obs last;
		
		Track(int id)
		{
			this.id = id;
			for (Bucket b : Bucket.values())
			{
				time.put(b, 0L);
				windowTime.put(b, 0L);
			}
		}
		
		public long time(Bucket b)
		{
			return time.get(b);
		}
	}
	
	public final Config cfg;
	public final Map<Integer, Track> tracks = new LinkedHashMap<>();
	public final List<String> aborts = new ArrayList<>();
	public final List<String> log = new ArrayList<>();
	private final Map<Integer, Set<Integer>> partyMembers = new HashMap<>();
	private final Map<Integer, Long> partyWipeSince = new HashMap<>();
	
	public PhantomLiveMonitor(Config cfg)
	{
		this.cfg = cfg;
	}
	
	/** Classifies where the phantom spends this moment. */
	public static Bucket classify(Obs o)
	{
		if (o.dead || "DEAD".equals(o.state))
		{
			return Bucket.DEAD;
		}
		final String st = o.state;
		if ("TRAVEL".equals(st) || "RETURN".equals(st))
		{
			return o.peace ? Bucket.TOWN : Bucket.TRAVEL;
		}
		if ("FARM".equals(st))
		{
			return (o.peace && !o.fighting) ? Bucket.TOWN : Bucket.FARM;
		}
		if ("TASK".equals(st))
		{
			return o.peace ? Bucket.TOWN : Bucket.FARM;
		}
		if ("FOLLOW".equals(st))
		{
			if (o.peace)
			{
				return Bucket.TOWN;
			}
			return (o.moving || o.fighting) ? Bucket.FARM : Bucket.IDLE;
		}
		if ("TOWN".equals(st) || "SHOP".equals(st))
		{
			return Bucket.TOWN;
		}
		if ("REST".equals(st))
		{
			return o.peace ? Bucket.TOWN : Bucket.IDLE;
		}
		return o.peace ? Bucket.TOWN : Bucket.IDLE;
	}
	
	public Track track(int id)
	{
		return tracks.computeIfAbsent(id, Track::new);
	}
	
	/** Feeds one observation; returns an abort reason or null. */
	public String observe(Obs o)
	{
		final Track k = track(o.id);
		k.name = o.name;
		final long now = o.t;
		if (k.lastT < 0)
		{
			k.lastT = now;
			k.startExp = o.exp;
			k.lastExp = o.exp;
			k.startAdena = o.adena;
			k.lastAdena = o.adena;
			k.startLevel = o.level;
			k.windowStart = now;
			k.windowExp = o.exp;
			k.windowAdena = o.adena;
			k.lastXpGainT = now;
			k.lastBreakdownLog = now;
		}
		final long rawGap = now - k.lastT;
		final boolean reconnected = rawGap > 15_000L;
		final long dt = reconnected ? 0 : Math.max(0, Math.min(5_000, rawGap));
		if (reconnected)
		{
			k.townTripStart = -1;
			k.townIdleSince = -1;
			k.badSupplySince = -1;
			k.lastXpGainT = now;
		}
		k.lastT = now;
		final Bucket b = classify(o);
		k.lastBucket = b;
		k.time.merge(b, dt, Long::sum);
		k.windowTime.merge(b, dt, Long::sum);
		k.level = o.level;
		k.cls = o.cls;
		
		// Deaths.
		if (o.dead && !k.wasDead)
		{
			k.deaths++;
			k.windowDeaths++;
			k.events.add(fmt(now) + " DEATH " + o.name + " lv" + o.level);
		}
		k.wasDead = o.dead;
		
		// Town trips: contiguous time in the TOWN bucket.
		if (b == Bucket.TOWN)
		{
			if (k.townTripStart < 0)
			{
				k.townTripStart = now;
			}
			if ("TASK".equals(o.state))
			{
				k.townTripHadTask = true;
			}
			final long len = now - k.townTripStart;
			k.longestTownTripMs = Math.max(k.longestTownTripMs, len);
			if (len <= cfg.townTripMaxMs)
			{
				k.necessaryTownMs += dt;
				k.windowNecessaryTownMs += dt;
			}
		}
		else if (k.townTripStart >= 0)
		{
			final long len = now - k.townTripStart;
			if (len > cfg.townTripMaxMs)
			{
				k.townTripsOverMax++;
				k.stalls.add(fmt(now) + " town trip " + (len / 1000) + "s > " + (cfg.townTripMaxMs / 1000) + "s");
			}
			k.townTripStart = -1;
			k.townTripHadTask = false;
		}
		
		// Town / idle watchdog.
		if (((b == Bucket.TOWN) || (b == Bucket.IDLE)) && !o.dead)
		{
			if (k.townIdleSince < 0)
			{
				k.townIdleSince = now;
			}
		}
		else
		{
			k.townIdleSince = -1;
		}
		
		// Supplies: unbuffed or out of shots (party members always; solo phantoms too, the owner's rule is "never").
		final boolean check = (o.level >= cfg.supplyCheckMinLevel) && !o.dead && (b == Bucket.FARM);
		final boolean unbuffed = "BUFFS".equals(o.gate) || "NO_BUFFER".equals(o.gate);
		final boolean noShots = o.shots <= 0;
		if (check && unbuffed)
		{
			k.unbuffedMs += dt;
		}
		if (check && noShots)
		{
			k.noShotsMs += dt;
		}
		if (check && (unbuffed || noShots))
		{
			if (k.badSupplySince < 0)
			{
				k.badSupplySince = now;
			}
		}
		else
		{
			k.badSupplySince = -1;
		}
		
		// XP (pause the no-XP clock while in TOWN, which has its own townIdleAbortMs/townTripMaxMs checks).
		if (o.exp > k.lastExp)
		{
			k.lastXpGainT = now;
		}
		else if (b == Bucket.TOWN)
		{
			k.lastXpGainT += dt;
		}
		k.lastExp = o.exp;
		
		// Adena flow (observed between samples).
		if (o.adena > k.lastAdena)
		{
			k.adenaGained += o.adena - k.lastAdena;
		}
		else
		{
			k.adenaSpentObserved += k.lastAdena - o.adena;
		}
		k.lastAdena = o.adena;
		
		// Stall: no position change and no farming for stallAbortMs (filled by caller through o.reason? position kept separately).
		k.last = o;
		
		String abort = null;
		final long townLimitMs = ((b == Bucket.TOWN) && (k.townTripHadTask || "TASK".equals(o.state))) ? cfg.townTripMaxMs : cfg.townIdleAbortMs;
		if ((k.townIdleSince >= 0) && ((now - k.townIdleSince) > townLimitMs))
		{
			abort = "WATCHDOG " + o.name + " in town/idle for " + ((now - k.townIdleSince) / 1000) + "s | " + o.reason + " gate=" + o.gate;
		}
		else if ((k.badSupplySince >= 0) && ((now - k.badSupplySince) > cfg.supplyAbortMs))
		{
			abort = "WATCHDOG " + o.name + (o.inParty ? " party member" : "") + " unbuffed/out of shots for " + ((now - k.badSupplySince) / 1000) + "s | gate=" + o.gate + " shots=" + o.shots + " buffs=" + o.buffs + " " + o.reason;
		}
		else if ((b != Bucket.TOWN) && !o.dead && ((now - k.lastXpGainT) > cfg.noXpAbortMs) && ((b == Bucket.FARM) || (b == Bucket.IDLE) || (b == Bucket.TRAVEL)))
		{
			abort = "WATCHDOG " + o.name + " no XP gain for " + ((now - k.lastXpGainT) / 1000) + "s while supposed to farm | " + o.reason + " gate=" + o.gate;
		}
		
		// Party wipe.
		if ((abort == null) && cfg.abortOnPartyWipe && o.inParty && (o.partySize >= 2))
		{
			if (o.partyAlive == 0)
			{
				final Long since = partyWipeSince.putIfAbsent(o.partyId, now);
				if ((since != null) && ((now - since) > 10_000))
				{
					abort = "WATCHDOG party wipe: party " + o.partyId + " (" + o.name + ") all dead";
				}
			}
			else
			{
				partyWipeSince.remove(o.partyId);
			}
		}
		
		if ((now - k.lastBreakdownLog) >= cfg.breakdownLogMs)
		{
			k.lastBreakdownLog = now;
			log.add(breakdownLine(k, o));
		}
		if ((now - k.windowStart) >= cfg.reportWindowMs)
		{
			final double winUp = farmUptime(k.windowTime.get(Bucket.FARM), k.windowTime.get(Bucket.TRAVEL), k.windowTime.get(Bucket.TOWN), k.windowTime.get(Bucket.IDLE), k.windowTime.get(Bucket.DEAD), k.windowNecessaryTownMs);
			log.add(windowLine(k, o, now));
			k.windowsReported++;
			if ((abort == null) && (k.windowsReported >= 2) && (cfg.minWindowUptime > 0) && (winUp < cfg.minWindowUptime))
			{
				abort = "WATCHDOG " + o.name + String.format(" window #%d farmUptime=%.0f%% < %.0f%%", k.windowsReported, winUp * 100, cfg.minWindowUptime * 100) + " | " + o.reason;
			}
			k.windowStart = now;
			k.windowExp = o.exp;
			k.windowAdena = o.adena;
			k.windowDeaths = 0;
			k.windowNecessaryTownMs = 0;
			for (Bucket bb : Bucket.values())
			{
				k.windowTime.put(bb, 0L);
			}
		}
		if (abort != null)
		{
			aborts.add(abort);
		}
		return abort;
	}
	
	/** Stall detection by position: call with the phantom position each sample. */
	public String position(int id, long now, int x, int y, boolean progressing)
	{
		final Track k = track(id);
		if (progressing || (k.stallSince < 0) || (Math.abs(x - k.stallX) > 60) || (Math.abs(y - k.stallY) > 60))
		{
			k.stallSince = now;
			k.stallX = x;
			k.stallY = y;
			return null;
		}
		if ((now - k.stallSince) > cfg.stallAbortMs)
		{
			final String a = "WATCHDOG " + k.name + " stalled (no movement, no progress) for " + ((now - k.stallSince) / 1000) + "s at " + x + "," + y + " | " + ((k.last != null) ? k.last.reason : "");
			k.stalls.add(fmt(now) + " stall " + ((now - k.stallSince) / 1000) + "s at " + x + "," + y);
			k.stallSince = now;
			aborts.add(a);
			return a;
		}
		return null;
	}
	
	public static String fmt(long ms)
	{
		return (ms / 1000) + "s";
	}
	
	public String breakdownLine(Track k, Obs o)
	{
		return "TIME " + k.name + " lv" + o.level + " farm=" + (k.time(Bucket.FARM) / 1000) + "s travel=" + (k.time(Bucket.TRAVEL) / 1000) + "s town=" + (k.time(Bucket.TOWN) / 1000) + "s idle=" + (k.time(Bucket.IDLE) / 1000) + "s dead=" + (k.time(Bucket.DEAD) / 1000) + "s now=" + k.lastBucket + " | " + o.reason + " gate=" + o.gate + " shots=" + o.shots + " buffs=" + o.buffs;
	}
	
	/** Farm uptime excluding necessary town trips (town time within townTripMax per trip). */
	public static double farmUptime(long farm, long travel, long town, long idle, long dead, long necessaryTown)
	{
		final long denom = farm + travel + town + idle + dead - Math.min(town, necessaryTown);
		return (denom <= 0) ? 0 : ((double) farm / denom);
	}
	
	public String windowLine(Track k, Obs o, long now)
	{
		final long span = Math.max(1, now - k.windowStart);
		final double hours = span / 3_600_000.0;
		final double up = farmUptime(k.windowTime.get(Bucket.FARM), k.windowTime.get(Bucket.TRAVEL), k.windowTime.get(Bucket.TOWN), k.windowTime.get(Bucket.IDLE), k.windowTime.get(Bucket.DEAD), k.windowNecessaryTownMs);
		return "WINDOW " + k.name + " t=" + fmt(now) + " lv" + o.level + " " + o.cls + String.format(" farmUptime=%.0f%%", up * 100) + " xpPerHour=" + (long) ((o.exp - k.windowExp) / hours) + " adenaPerHour=" + (long) ((o.adena - k.windowAdena) / hours) + " deaths=" + k.windowDeaths + " farm=" + (k.windowTime.get(Bucket.FARM) / 1000) + "s town=" + (k.windowTime.get(Bucket.TOWN) / 1000) + "s idle=" + (k.windowTime.get(Bucket.IDLE) / 1000) + "s";
	}
	
	/** Level at which a gear grade becomes usable: D 20, C 40, B 52, A 61. Index = grade. */
	public static final int[] GRADE_LEVEL = { 1, 20, 40, 52, 61, 76 };
	
	/** Expected weapon grade for a level. */
	public static int expectedGrade(int level)
	{
		int g = 0;
		for (int i = 1; i < GRADE_LEVEL.length; i++)
		{
			if (level >= GRADE_LEVEL[i])
			{
				g = i;
			}
		}
		return g;
	}
	
	/**
	 * Gear criterion: at every level L, the weapon grade must be at least the grade that became eligible at L - grace.
	 * @param gradeByLevel weapon grade observed at each level reached (index = level)
	 * @return null if ok, otherwise the failure description
	 */
	/** Expected minimum level from the exp table for a fresh lv1 phantom after elapsedMs at the given accel multiplier. */
	public static int expectedMinLevel(long elapsedMs, double accel, double xpPerMinX1, java.util.function.IntToLongFunction expForLevel)
	{
		if ((elapsedMs <= 0) || (xpPerMinX1 <= 0))
		{
			return 1;
		}
		final double mult = (accel > 0) ? accel : 1.0;
		final long expectedXp = (long) ((elapsedMs / 60_000.0) * xpPerMinX1 * mult);
		int lv = 1;
		for (int next = 2; next <= 80; next++)
		{
			final long need = expForLevel.applyAsLong(next);
			if ((need > 0) && (expectedXp >= need))
			{
				lv = next;
			}
			else
			{
				break;
			}
		}
		return lv;
	}
	
	public static String gearCheck(int[] gradeByLevel, int grace)
	{
		for (int lvl = 1; lvl < gradeByLevel.length; lvl++)
		{
			if (gradeByLevel[lvl] < 0)
			{
				continue;
			}
			final int want = expectedGrade(lvl - grace);
			if (gradeByLevel[lvl] < want)
			{
				return "lv" + lvl + " weapon grade " + gradeByLevel[lvl] + " < grade " + want + " (eligible at lv" + GRADE_LEVEL[want] + ", grace " + grace + ")";
			}
		}
		return null;
	}
}
