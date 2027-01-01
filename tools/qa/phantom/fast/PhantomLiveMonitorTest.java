import java.util.Properties;

/** Offline checks for the fast live harness layer (time breakdown, watchdog, living-player criteria). */
public class PhantomLiveMonitorTest
{
	static int passed;
	static int failed;
	
	static void check(String name, boolean c)
	{
		if (c)
		{
			passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			failed++;
			System.err.println("  [FAIL] " + name);
		}
	}
	
	static PhantomLiveMonitor.Obs obs(int id, long t, String state, boolean peace)
	{
		final PhantomLiveMonitor.Obs o = new PhantomLiveMonitor.Obs();
		o.id = id;
		o.name = "P" + id;
		o.t = t;
		o.level = 20;
		o.state = state;
		o.peace = peace;
		o.shots = 500;
		o.buffs = 5;
		o.exp = 1000 + t; // gaining XP
		o.adena = 1000;
		return o;
	}
	
	public static void main(String[] args)
	{
		// Classification.
		check("FARM outside peace = farm", PhantomLiveMonitor.classify(obs(1, 0, "FARM", false)) == PhantomLiveMonitor.Bucket.FARM);
		check("FARM inside peace = town", PhantomLiveMonitor.classify(obs(1, 0, "FARM", true)) == PhantomLiveMonitor.Bucket.TOWN);
		check("TRAVEL = travel", PhantomLiveMonitor.classify(obs(1, 0, "TRAVEL", false)) == PhantomLiveMonitor.Bucket.TRAVEL);
		check("TOWN = town", PhantomLiveMonitor.classify(obs(1, 0, "TOWN", true)) == PhantomLiveMonitor.Bucket.TOWN);
		check("SHOP = town", PhantomLiveMonitor.classify(obs(1, 0, "SHOP", true)) == PhantomLiveMonitor.Bucket.TOWN);
		check("TASK outside peace = farm (quest objective)", PhantomLiveMonitor.classify(obs(1, 0, "TASK", false)) == PhantomLiveMonitor.Bucket.FARM);
		check("TASK inside peace = town (quest NPC talk)", PhantomLiveMonitor.classify(obs(1, 0, "TASK", true)) == PhantomLiveMonitor.Bucket.TOWN);
		{
			final PhantomLiveMonitor tm = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
			String abort150 = null;
			for (long t = 0; t <= 150_000; t += 5_000)
			{
				abort150 = tm.observe(obs(99, t, "TASK", true));
			}
			check("TASK in town at 150s does not abort (<=180s errand)", abort150 == null);
			String abort185 = null;
			for (long t = 155_000; t <= 185_000; t += 5_000)
			{
				abort185 = tm.observe(obs(99, t, "TASK", true));
				if (abort185 != null) break;
			}
			check("TASK in town at 185s aborts (>180s errand)", abort185 != null);
		}
		{
			final PhantomLiveMonitor hm = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
			String handoff140 = null;
			for (long t = 0; t <= 110_000; t += 5_000)
			{
				handoff140 = hm.observe(obs(97, t, "TASK", true));
			}
			for (long t = 115_000; t <= 140_000; t += 5_000)
			{
				handoff140 = hm.observe(obs(97, t, "TOWN", true));
			}
			check("TASK->TOWN handoff at 140s keeps 180s budget", handoff140 == null);
			String handoff185 = null;
			for (long t = 145_000; t <= 185_000; t += 5_000)
			{
				handoff185 = hm.observe(obs(97, t, "TOWN", true));
				if (handoff185 != null) break;
			}
			check("TASK->TOWN handoff at 185s aborts (>180s)", handoff185 != null);
		}
		{
			final PhantomLiveMonitor sm = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
			String townAbort = null;
			for (long t = 0; t <= 70_000; t += 5_000)
			{
				final PhantomLiveMonitor.Obs o = obs(98, t, "TOWN", true); o.level = 8; o.shots = 0; o.gate = "BUFFS";
				townAbort = sm.observe(o);
			}
			check("lv8 getting buffs/shots in TOWN at 70s does not trip supply watchdog", townAbort == null);
			String farmAbort = null;
			for (long t = 75_000; t <= 145_000; t += 5_000)
			{
				final PhantomLiveMonitor.Obs o = obs(98, t, "FARM", false); o.level = 8; o.shots = 0; o.gate = "BUFFS";
				farmAbort = sm.observe(o);
				if (farmAbort != null) break;
			}
			check("lv8 farming unbuffed/no-shots for >60s aborts", farmAbort != null);
		}
		final PhantomLiveMonitor.Obs dead = obs(1, 0, "FARM", false);
		dead.dead = true;
		check("dead = dead", PhantomLiveMonitor.classify(dead) == PhantomLiveMonitor.Bucket.DEAD);
		final PhantomLiveMonitor.Obs follow = obs(1, 0, "FOLLOW", false);
		check("FOLLOW standing outside town = idle", PhantomLiveMonitor.classify(follow) == PhantomLiveMonitor.Bucket.IDLE);
		follow.fighting = true;
		check("FOLLOW fighting = farm", PhantomLiveMonitor.classify(follow) == PhantomLiveMonitor.Bucket.FARM);
		
		// Breakdown accumulates time per bucket.
		PhantomLiveMonitor m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		for (long t = 0; t <= 10_000; t += 500)
		{
			m.observe(obs(1, t, t < 6000 ? "FARM" : "TOWN", t >= 6000));
		}
		final PhantomLiveMonitor.Track k = m.track(1);
		check("breakdown farm ~6s: " + k.time(PhantomLiveMonitor.Bucket.FARM), Math.abs(k.time(PhantomLiveMonitor.Bucket.FARM) - 6000) <= 500);
		check("breakdown town ~4s: " + k.time(PhantomLiveMonitor.Bucket.TOWN), Math.abs(k.time(PhantomLiveMonitor.Bucket.TOWN) - 4000) <= 500);
		check("breakdown logged every 30 s (none yet)", m.log.stream().noneMatch(l -> l.startsWith("TIME")));
		for (long t = 10_500; t <= 31_000; t += 500)
		{
			m.observe(obs(1, t, "FARM", false));
		}
		check("breakdown logged after 30 s", m.log.stream().anyMatch(l -> l.startsWith("TIME")));
		
		// Watchdog: town/idle > 120 s.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		String abort = null;
		long abortAt = -1;
		for (long t = 0; t <= 200_000; t += 500)
		{
			final String a = m.observe(obs(2, t, "TOWN", true));
			if ((a != null) && (abort == null))
			{
				abort = a;
				abortAt = t;
			}
		}
		check("town idle abort fires: " + abort, (abort != null) && abort.contains("in town/idle"));
		check("town idle abort at ~120 s: " + abortAt / 1000, (abortAt > 120_000) && (abortAt <= 121_000));
		
		// Necessary town trip of 2 min does not abort.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		abort = null;
		for (long t = 0; t <= 300_000; t += 500)
		{
			final boolean town = (t >= 60_000) && (t < 180_000);
			final String a = m.observe(obs(3, t, town ? "TOWN" : "FARM", town));
			if (a != null)
			{
				abort = a;
			}
		}
		check("2-minute town trip does not abort", abort == null);
		check("2-minute town trip is within the 3-minute limit", m.track(3).townTripsOverMax == 0);
		
		// Supplies: unbuffed party member > 60 s.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		abort = null;
		abortAt = -1;
		for (long t = 0; t <= 120_000; t += 500)
		{
			final PhantomLiveMonitor.Obs o = obs(4, t, "FARM", false);
			o.inParty = true;
			o.partyId = 7;
			o.partySize = 2;
			o.partyAlive = 2;
			if (t >= 10_000)
			{
				o.gate = "BUFFS";
			}
			final String a = m.observe(o);
			if ((a != null) && (abort == null))
			{
				abort = a;
				abortAt = t - 10_000;
			}
		}
		check("unbuffed abort fires: " + abort, (abort != null) && abort.contains("unbuffed"));
		check("unbuffed abort at ~60 s: " + abortAt / 1000, (abortAt > 60_000) && (abortAt <= 61_000));
		
		// Out of shots.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		abort = null;
		for (long t = 0; t <= 120_000; t += 500)
		{
			final PhantomLiveMonitor.Obs o = obs(5, t, "FARM", false);
			o.shots = 0;
			final String a = m.observe(o);
			if (a != null)
			{
				abort = a;
			}
		}
		check("out of shots abort fires", (abort != null) && abort.contains("out of shots"));
		
		// Below supply check level no supply abort.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		abort = null;
		for (long t = 0; t <= 120_000; t += 500)
		{
			final PhantomLiveMonitor.Obs o = obs(6, t, "FARM", false);
			o.level = 3;
			o.shots = 0;
			final String a = m.observe(o);
			if (a != null)
			{
				abort = a;
			}
		}
		check("lv3 without shots is not a supply abort", abort == null);
		
		// No XP for 5 min while farming.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		abort = null;
		abortAt = -1;
		for (long t = 0; t <= 400_000; t += 500)
		{
			final PhantomLiveMonitor.Obs o = obs(7, t, "FARM", false);
			o.exp = 5000;
			final String a = m.observe(o);
			if ((a != null) && (abort == null))
			{
				abort = a;
				abortAt = t;
			}
		}
		check("no-XP abort fires: " + abort, (abort != null) && abort.contains("no XP"));
		check("no-XP abort at ~300 s: " + abortAt / 1000, (abortAt > 300_000) && (abortAt <= 301_000));
		
		// Party wipe.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		abort = null;
		for (long t = 0; t <= 30_000; t += 500)
		{
			final PhantomLiveMonitor.Obs o = obs(8, t, "FARM", false);
			o.inParty = true;
			o.partyId = 9;
			o.partySize = 3;
			o.partyAlive = (t >= 5000) ? 0 : 3;
			o.dead = t >= 5000;
			final String a = m.observe(o);
			if (a != null)
			{
				abort = a;
			}
		}
		check("party wipe abort fires: " + abort, (abort != null) && abort.contains("wipe"));
		
		// Stall by position.
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		m.observe(obs(9, 0, "FARM", false));
		abort = null;
		for (long t = 0; t <= 200_000; t += 500)
		{
			final String a = m.position(9, t, 100, 100, false);
			if (a != null)
			{
				abort = a;
			}
		}
		check("position stall abort fires after 120 s: " + abort, (abort != null) && abort.contains("stalled"));
		m = new PhantomLiveMonitor(new PhantomLiveMonitor.Config());
		m.observe(obs(9, 0, "FARM", false));
		abort = null;
		for (long t = 0; t <= 200_000; t += 500)
		{
			final String a = m.position(9, t, (int) (t / 10), 100, false);
			if (a != null)
			{
				abort = a;
			}
		}
		check("moving phantom is not stalled", abort == null);
		
		// Farm uptime excluding necessary town trips.
		check("uptime 70% farm, 30% travel = 70%", Math.abs(PhantomLiveMonitor.farmUptime(700, 300, 0, 0, 0, 0) - 0.70) < 1e-9);
		check("necessary town time excluded: 600 farm, 200 town(necessary) = 100%", Math.abs(PhantomLiveMonitor.farmUptime(600, 0, 200, 0, 0, 200) - 1.0) < 1e-9);
		check("town time beyond necessary counts: 600 farm, 400 town, 180 necessary = 600/820", Math.abs(PhantomLiveMonitor.farmUptime(600, 0, 400, 0, 0, 180) - (600.0 / 820)) < 1e-9);
		
		// Gear criterion.
		check("grade by level: 19 NG, 20 D, 40 C, 52 B, 61 A", (PhantomLiveMonitor.expectedGrade(19) == 0) && (PhantomLiveMonitor.expectedGrade(20) == 1) && (PhantomLiveMonitor.expectedGrade(40) == 2) && (PhantomLiveMonitor.expectedGrade(52) == 3) && (PhantomLiveMonitor.expectedGrade(61) == 4));
		int[] g = new int[40];
		java.util.Arrays.fill(g, -1);
		for (int l = 1; l <= 22; l++)
		{
			g[l] = 0;
		}
		g[23] = 1;
		check("D weapon at lv23 (grace 3) passes", PhantomLiveMonitor.gearCheck(g, 3) == null);
		g[23] = 0;
		for (int l = 24; l <= 30; l++)
		{
			g[l] = 0;
		}
		check("still NG at lv24+ fails: " + PhantomLiveMonitor.gearCheck(g, 3), PhantomLiveMonitor.gearCheck(g, 3) != null);
		
		// Config from properties.
		final Properties p = new Properties();
		p.setProperty("townIdleAbortSec", "90");
		p.setProperty("minFarmUptime", "0.6");
		final PhantomLiveMonitor.Config c = PhantomLiveMonitor.Config.fromProperties(p);
		check("config thresholds read from properties", (c.townIdleAbortMs == 90_000) && (Math.abs(c.minFarmUptime - 0.6) < 1e-9) && (c.supplyAbortMs == 60_000));
		
		System.out.println("PhantomLiveMonitorTest: " + passed + " passed, " + failed + " failed");
		if (failed > 0)
		{
			System.exit(1);
		}
	}
}
