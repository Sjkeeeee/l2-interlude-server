import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;

/**
 * LivingPlayerLive: do phantoms behave like a real player in the core loop (farm, gear up, buy, sell, progress)?
 * <p>
 * Starts N fresh phantoms at lv1 (default 6, mixed races/classes), samples them every 500 ms through
 * {@link PhantomLiveMonitor} (time breakdown every 30 s, 5-minute windows, early-abort watchdog) and checks the
 * pass criteria at the end. Exit codes: 0 pass, 1 fail, 3 early abort by the watchdog, 2 harness error.
 * Never run it against the production DB: use a QA copy (see README.md).
 */
public final class LivingPlayerLive
{
	static final long T0 = System.currentTimeMillis();
	static PrintWriter hl;
	static String logPath = "living_player.log";
	static PhantomLiveMonitor mon;
	
	static final int[] GEAR_SLOTS =
	{
		Inventory.PAPERDOLL_RHAND,
		Inventory.PAPERDOLL_CHEST,
		Inventory.PAPERDOLL_LEGS,
		Inventory.PAPERDOLL_HEAD,
		Inventory.PAPERDOLL_GLOVES,
		Inventory.PAPERDOLL_FEET
	};
	static final String[] SLOT_NAMES = { "weapon", "chest", "legs", "head", "gloves", "feet" };
	static final int[] COUPONS = { 7832, 7833 };
	
	static final class P
	{
		int id;
		String name;
		Map<Integer, Long> inv = new HashMap<>();
		int[] gear = new int[GEAR_SLOTS.length];
		long adena;
		int level;
		String cls = "";
		int[] gradeByLevel = new int[90];
		int gearChanges;
		int buys;
		int sells;
		long bought;
		long sold;
		boolean nearStore;
	}
	
	static final Map<Integer, P> ps = new LinkedHashMap<>();
	
	static String ts()
	{
		return String.format("%6.1fs", (System.currentTimeMillis() - T0) / 1000.0);
	}
	
	static void log(String s)
	{
		final String line = "[" + ts() + "] " + s;
		System.out.println(line);
		if (hl != null)
		{
			hl.println(line);
		}
	}
	
	static int grade(Item it)
	{
		if (it == null)
		{
			return 0;
		}
		return switch (it.getTemplate().getCrystalType().name())
		{
			case "D" -> 1;
			case "C" -> 2;
			case "B" -> 3;
			case "A" -> 4;
			case "S", "S80", "S84" -> 5;
			default -> 0;
		};
	}
	
	static String gradeName(int g)
	{
		return new String[] { "NG", "D", "C", "B", "A", "S" }[Math.max(0, Math.min(5, g))];
	}
	
	static Map<Integer, Long> inventory(Player p)
	{
		final Map<Integer, Long> m = new HashMap<>();
		for (Item it : p.getInventory().getItems())
		{
			m.merge(it.getId(), Long.valueOf(it.getCount()), Long::sum);
		}
		return m;
	}
	
	static boolean nearPhantomStore(Player p)
	{
		for (Player o : org.l2jmobius.gameserver.entity.World.getVisibleObjectsInRange(p, Player.class, 300))
		{
			if ((o != p) && o.isInStoreMode() && PhantomManager.isPhantom(o))
			{
				return true;
			}
		}
		return false;
	}
	
	static void trackItems(P s, Player p, PhantomBrain b)
	{
		final Map<Integer, Long> now = inventory(p);
		final long adena = p.getAdena();
		final long dAdena = adena - s.adena;
		final boolean peace = p.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE);
		boolean couponUsed = false;
		for (int c : COUPONS)
		{
			if (now.getOrDefault(c, 0L) < s.inv.getOrDefault(c, 0L))
			{
				couponUsed = true;
			}
		}
		final Set<Integer> ids = new HashSet<>(now.keySet());
		ids.addAll(s.inv.keySet());
		final List<String> gained = new ArrayList<>();
		final List<String> lost = new ArrayList<>();
		for (int id : ids)
		{
			if (id == 57)
			{
				continue;
			}
			final long d = now.getOrDefault(id, 0L) - s.inv.getOrDefault(id, 0L);
			if (d > 0)
			{
				gained.add(id + "x" + d);
			}
			else if (d < 0)
			{
				lost.add(id + "x" + (-d));
			}
		}
		if (!gained.isEmpty())
		{
			String src;
			if (couponUsed)
			{
				src = "coupon";
			}
			else if (dAdena < 0)
			{
				src = (s.nearStore || nearPhantomStore(p)) ? "store" : "shop";
				s.buys++;
				s.bought += -dAdena;
			}
			else if (PhantomGear.archetype(p).toLowerCase().contains("dwarf") && peace && "TOWN".equals(String.valueOf(b.getState())))
			{
				src = "craft?";
			}
			else
			{
				src = peace ? "reward/quest" : "drop/spoil";
			}
			log("ITEM+ " + s.name + " lv" + p.getLevel() + " " + gained + " source=" + src + " adenaDelta=" + dAdena);
		}
		if (!lost.isEmpty() && (dAdena > 0))
		{
			final String src = (s.nearStore || nearPhantomStore(p)) ? "private store" : "NPC";
			s.sells++;
			s.sold += dAdena;
			log("ITEM- " + s.name + " lv" + p.getLevel() + " sold " + lost + " to " + src + " for " + dAdena + " adena");
		}
		else if (!lost.isEmpty() && couponUsed)
		{
			log("ITEM- " + s.name + " coupon exchange " + lost);
		}
		
		// Gear changes.
		for (int i = 0; i < GEAR_SLOTS.length; i++)
		{
			final Item it = p.getInventory().getPaperdollItem(GEAR_SLOTS[i]);
			final int id = (it == null) ? 0 : it.getId();
			if (id != s.gear[i])
			{
				String src;
				final boolean had = s.inv.getOrDefault(id, 0L) > 0;
				if (id == 0)
				{
					src = "unequipped";
				}
				else if (couponUsed)
				{
					src = "coupon";
				}
				else if (had)
				{
					src = "already owned (drop/earlier purchase)";
				}
				else if (dAdena < 0)
				{
					src = (s.nearStore || nearPhantomStore(p)) ? "store" : "shop";
				}
				else
				{
					src = "drop/craft/reward";
				}
				if (s.gear[i] != 0 || id != 0)
				{
					s.gearChanges++;
					log("GEAR " + s.name + " lv" + p.getLevel() + " " + SLOT_NAMES[i] + " " + s.gear[i] + " -> " + id + (it == null ? "" : " " + it.getTemplate().getName() + " [" + gradeName(grade(it)) + "]") + " source=" + src);
				}
				s.gear[i] = id;
			}
		}
		final Item w = p.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		final int lvl = Math.min(89, p.getLevel());
		s.gradeByLevel[lvl] = Math.max(s.gradeByLevel[lvl], grade(w));
		s.inv = now;
		s.adena = adena;
		s.nearStore = nearPhantomStore(p);
		
		if (p.getLevel() != s.level)
		{
			log("LEVEL " + s.name + " " + s.level + " -> " + p.getLevel());
			s.level = p.getLevel();
		}
		final String cls = String.valueOf(p.getPlayerClass());
		if (!cls.equals(s.cls))
		{
			log("CLASS " + s.name + " " + s.cls + " -> " + cls);
			s.cls = cls;
		}
	}
	
	static PhantomLiveMonitor.Obs obs(PhantomBrain b, Player p)
	{
		final PhantomLiveMonitor.Obs o = new PhantomLiveMonitor.Obs();
		o.id = p.getObjectId();
		o.name = p.getName();
		o.t = System.currentTimeMillis();
		o.level = p.getLevel();
		o.cls = String.valueOf(p.getPlayerClass());
		o.exp = p.getExp();
		o.adena = p.getAdena();
		o.dead = p.isDead();
		final Party party = p.getParty();
		o.inParty = party != null;
		if (party != null)
		{
			o.partyId = party.getLeaderObjectId();
			o.partySize = party.getMemberCount();
			int alive = 0;
			for (Player m : party.getMembers())
			{
				if (!m.isDead())
				{
					alive++;
				}
			}
			o.partyAlive = alive;
		}
		o.state = String.valueOf(b.getState());
		o.peace = p.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE);
		o.moving = p.isMoving();
		o.fighting = p.isInCombat() || (p.getTarget() instanceof org.l2jmobius.gameserver.entity.actor.instance.Monster);
		o.store = p.isInStoreMode();
		o.gate = String.valueOf(PhantomBuffEngine.getInstance().checkBeforePull(p));
		o.shots = PhantomEconomy.count(p, PhantomBuffEngine.expectedShot(p));
		o.buffs = PhantomBuffEngine.buffCount(p);
		o.reason = b.idleReason();
		return o;
	}
	
	static void dumpAll(String why)
	{
		log("DUMP " + why);
		for (PhantomBrain b : new ArrayList<>(PhantomManager.getInstance().getActive()))
		{
			final Player p = b.getPlayer();
			if ((p == null) || !ps.containsKey(p.getObjectId()))
			{
				continue;
			}
			final PhantomLiveMonitor.Track k = mon.track(p.getObjectId());
			log("DUMP " + p.getName() + " lv" + p.getLevel() + " " + p.getPlayerClass() + " pos=" + p.getX() + "," + p.getY() + "," + p.getZ() + " hp=" + (int) p.getCurrentHp() + " adena=" + p.getAdena()
				+ " farm=" + k.time(PhantomLiveMonitor.Bucket.FARM) / 1000 + "s travel=" + k.time(PhantomLiveMonitor.Bucket.TRAVEL) / 1000 + "s town=" + k.time(PhantomLiveMonitor.Bucket.TOWN) / 1000 + "s idle=" + k.time(PhantomLiveMonitor.Bucket.IDLE) / 1000 + "s dead=" + k.time(PhantomLiveMonitor.Bucket.DEAD) / 1000
				+ "s | " + b.idleReason() + " shots=" + PhantomEconomy.count(p, PhantomBuffEngine.expectedShot(p)) + " buffs=" + PhantomBuffEngine.buffCount(p) + " party=" + (p.getParty() == null ? "-" : p.getParty().getMemberCount()));
		}
	}
	
	static void finish(int code)
	{
		try
		{
			PhantomManager.getInstance().shutdown();
		}
		catch (Throwable t)
		{
		}
		if (hl != null)
		{
			hl.flush();
		}
		System.exit(code);
	}
	
	public static void main(String[] args)
	{
		try
		{
			final Properties props = new Properties();
			final String cfgPath = System.getProperty("living.config", "tools/qa/phantom/fast/living_player.properties");
			try (FileInputStream in = new FileInputStream(cfgPath))
			{
				props.load(in);
			}
			catch (Exception e)
			{
				System.out.println("config " + cfgPath + " not read (" + e + "), using defaults");
			}
			final PhantomLiveMonitor.Config cfg = PhantomLiveMonitor.Config.fromProperties(props);
			mon = new PhantomLiveMonitor(cfg);
			final int n = Integer.getInteger("living.count", Integer.parseInt(props.getProperty("phantoms", "6").trim()));
			final int minutes = Integer.getInteger("living.minutes", Integer.parseInt(props.getProperty("minutes", "60").trim()));
			final double accel = Double.parseDouble(System.getProperty("living.accel", props.getProperty("accelXpRate", "0")).trim());
			logPath = System.getProperty("living.log", props.getProperty("log", "living_player.log"));
			hl = new PrintWriter(new FileWriter(logPath, true), true);
			
			new GameServer();
			for (int i = 0; (i < 300) && !PhantomManager.getInstance().isInitialized(); i++)
			{
				Thread.sleep(200);
			}
			if (!PhantomManager.getInstance().isInitialized())
			{
				log("HARNESS_ERROR PhantomManager not initialized");
				finish(2);
			}
			if (accel > 0)
			{
				// QA-ONLY accelerated mode: raises XP/SP in memory for this process only; no config file is changed.
				log("QA-ONLY ACCELERATED MODE: RateXp " + RatesConfig.RATE_XP + " -> " + accel + ", RateSp " + RatesConfig.RATE_SP + " -> " + accel + " (in memory, this run only)");
				RatesConfig.RATE_XP = (float) accel;
				RatesConfig.RATE_SP = (float) accel;
			}
			
			final Set<Integer> before = new HashSet<>();
			for (PhantomBrain b : PhantomManager.getInstance().getActive())
			{
				if (b.getPlayer() != null)
				{
					before.add(b.getPlayer().getObjectId());
				}
			}
			final int startLevel = Math.max(1, Integer.getInteger("living.startLevel", 1));
			if (startLevel > 1)
			{
				log("QA-ONLY START LEVEL: spawning " + n + " phantoms at lv" + startLevel + " (this run only)");
			}
			PhantomManager.getInstance().spawn(n, null, startLevel);
			final long spawnDeadline = System.currentTimeMillis() + 60_000;
			while ((System.currentTimeMillis() < spawnDeadline) && (PhantomManager.getInstance().getActive().size() < (before.size() + n)))
			{
				Thread.sleep(500);
			}
			for (PhantomBrain b : new ArrayList<>(PhantomManager.getInstance().getActive()))
			{
				final Player p = b.getPlayer();
				if ((p == null) || before.contains(p.getObjectId()))
				{
					continue;
				}
				final PlayerTemplate t = p.getTemplate();
				if ((startLevel == 1) && (t != null) && (t.getCreationPoint() != null))
				{
					p.teleToLocation(t.getCreationPoint(), false);
				}
				final P s = new P();
				s.id = p.getObjectId();
				s.name = p.getName();
				s.inv = inventory(p);
				s.adena = p.getAdena();
				s.level = p.getLevel();
				s.cls = String.valueOf(p.getPlayerClass());
				java.util.Arrays.fill(s.gradeByLevel, -1);
				for (int i = 0; i < GEAR_SLOTS.length; i++)
				{
					final Item it = p.getInventory().getPaperdollItem(GEAR_SLOTS[i]);
					s.gear[i] = (it == null) ? 0 : it.getId();
				}
				ps.put(s.id, s);
				log("START " + s.name + " " + p.getRace() + " " + s.cls + " lv" + s.level + " adena=" + s.adena + " at " + p.getX() + "," + p.getY());
			}
			log("LIVING_PLAYER_START tracked=" + ps.size() + " requested=" + n + " minutes=" + minutes + " accel=" + accel);
			
			final long end = System.currentTimeMillis() + (minutes * 60_000L);
			String abort = null;
			int flushed = 0;
			while ((System.currentTimeMillis() < end) && (abort == null))
			{
				for (PhantomBrain b : new ArrayList<>(PhantomManager.getInstance().getActive()))
				{
					final Player p = b.getPlayer();
					if ((p == null) || !ps.containsKey(p.getObjectId()))
					{
						continue;
					}
					final P s = ps.get(p.getObjectId());
					final PhantomLiveMonitor.Obs o = obs(b, p);
					final String a = mon.observe(o);
					final PhantomLiveMonitor.Bucket bucket = PhantomLiveMonitor.classify(o);
					final boolean progressing = (bucket == PhantomLiveMonitor.Bucket.FARM) || (bucket == PhantomLiveMonitor.Bucket.TOWN) || p.isDead() || p.isMoving() || p.isSitting();
					final String st = mon.position(p.getObjectId(), o.t, p.getX(), p.getY(), progressing);
					trackItems(s, p, b);
					if ((a != null) || (st != null))
					{
						abort = (a != null) ? a : st;
						break;
					}
				}
				final int lines = mon.log.size();
				for (; flushed < lines; flushed++)
				{
					log(mon.log.get(flushed));
				}
				Thread.sleep(500);
			}
			for (; flushed < mon.log.size(); flushed++)
			{
				log(mon.log.get(flushed));
			}
			if (abort != null)
			{
				log("EARLY_ABORT " + abort);
				dumpAll(abort);
				log("LIVING_PLAYER_RESULT ABORT");
				finish(3);
			}
			
			// Final evaluation.
			boolean pass = ps.size() >= n;
			if (ps.size() < n)
			{
				log("FAIL spawned " + ps.size() + " of " + n);
			}
			final long elapsedMs = System.currentTimeMillis() - T0;
			final double hours = Math.max(1.0 / 60, elapsedMs / 3_600_000.0);
			final int minExpectedLv = PhantomLiveMonitor.expectedMinLevel(elapsedMs, accel, cfg.minProgressionXpPerMinX1, org.l2jmobius.gameserver.data.xml.ExperienceData.getInstance()::getExpForLevel);
			for (P s : ps.values())
			{
				final PhantomLiveMonitor.Track k = mon.track(s.id);
				final double up = PhantomLiveMonitor.farmUptime(k.time(PhantomLiveMonitor.Bucket.FARM), k.time(PhantomLiveMonitor.Bucket.TRAVEL), k.time(PhantomLiveMonitor.Bucket.TOWN), k.time(PhantomLiveMonitor.Bucket.IDLE), k.time(PhantomLiveMonitor.Bucket.DEAD), k.necessaryTownMs);
				final boolean upOk = up >= cfg.minFarmUptime;
				final boolean tripOk = k.townTripsOverMax == 0;
				final boolean supplyOk = (k.unbuffedMs <= cfg.supplyAbortMs) && (k.noShotsMs <= cfg.supplyAbortMs);
				final long net = s.adena - k.startAdena;
				final boolean adenaOk = !cfg.requirePositiveAdena || (net > 0) || (s.bought > 0 && (net + s.bought) > 0 && s.gearChanges > 0);
				final String gearFail = PhantomLiveMonitor.gearCheck(s.gradeByLevel, cfg.gearGraceLevels);
				final boolean gearOk = !cfg.requireGear || (gearFail == null);
				final boolean progOk = s.level >= minExpectedLv;
				final boolean ok = upOk && tripOk && supplyOk && adenaOk && gearOk && progOk;
				pass &= ok;
				log((ok ? "PASS " : "FAIL ") + s.name + " lv" + k.startLevel + "->" + s.level + " " + s.cls + String.format(" farmUptime=%.0f%%", up * 100) + " xpPerHour=" + (long) ((k.lastExp - k.startExp) / hours) + " adenaNet=" + net + " deaths=" + k.deaths
					+ " longestTownTrip=" + (k.longestTownTripMs / 1000) + "s tripsOverMax=" + k.townTripsOverMax + " unbuffed=" + (k.unbuffedMs / 1000) + "s noShots=" + (k.noShotsMs / 1000) + "s gearChanges=" + s.gearChanges + " buys=" + s.buys + " bought=" + s.bought + " sells=" + s.sells + " sold=" + s.sold
					+ " | uptime=" + upOk + " trips=" + tripOk + " supplies=" + supplyOk + " adena=" + adenaOk + " gear=" + gearOk + " prog=" + progOk + "(minLv=" + minExpectedLv + ")" + (gearFail == null ? "" : " (" + gearFail + ")"));
				for (String e : k.stalls)
				{
					log("  STALL " + s.name + " " + e);
				}
			}
			log("LIVING_PLAYER_RESULT " + (pass ? "PASS" : "FAIL"));
			finish(pass ? 0 : 1);
		}
		catch (Throwable t)
		{
			t.printStackTrace();
			log("HARNESS_ERROR " + t);
			finish(2);
		}
	}
}
