import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * Plays generated quest scenarios (gen.py -> scenarios.tsv) on a GM character, without knowing the quest logic:
 * GM-teleport to the quest NPCs, talk through every quest link of the html, and when talking no longer advances the quest,
 * spawn (//spawn_once) and //kill its kill targets. Progress = quest cond, quest items or inventory change. Completion = the quest
 * leaves the quest list after having been started; the items/exp/sp received on that last dialog step are compared with the rewards
 * the script gives (scenarios.tsv, cross-checked against aCis by gen.py).
 * Usage: java -cp GameServer.jar:swarm-classes:. QuestBot scenarios.tsv account char passfile outdir [minutesPerQuest] [id,id,...]
 * Needs Swarm.class (connection code) on the classpath.
 */
public class QuestBot {
  static final int GUARDIAN_OF_FORBIDDEN_KNOWLEDGE = 27215;
  static Swarm.Conn c; static PrintWriter log;
  static final Map<Integer, int[]> npcs = new ConcurrentHashMap<>(); // obj -> npcId, x, y, z
  static final Map<Integer, int[]> inv = new ConcurrentHashMap<>(); // obj -> itemId, count
  static final Map<Integer, Integer> quests = new ConcurrentHashMap<>(); // quest id -> cond
  static final Set<Integer> died = ConcurrentHashMap.newKeySet();
  static volatile String html; static volatile long exp, sp, questListSeq; static volatile boolean dead, eof;
  static String charName;

  public static void main(String[] a) throws Exception {
    List<String[]> sc = new ArrayList<>(); for (String l : Files.readAllLines(Path.of(a[0]))) if (!l.isBlank()) sc.add(l.split("\t", -1));
    charName = a[2]; String out = a[4]; double minutes = a.length > 5 ? Double.parseDouble(a[5]) : 6;
    Set<String> only = a.length > 6 ? new HashSet<>(Arrays.asList(a[6].split(","))) : null;
    Files.createDirectories(Path.of(out));
    log = new PrintWriter(new FileWriter(out + "/questbot.log", true), true);
    PrintWriter res = new PrintWriter(new FileWriter(out + "/results.tsv", true), true);
    c = Swarm.Conn.open(a[1], Files.readString(Path.of(a[3])).trim()); c.enter();
    Thread.ofVirtual().start(QuestBot::reader);
    Swarm.sleep(2000); c.target(c.myObj); Swarm.sleep(300); c.admin("invul"); Swarm.sleep(600);
    for (String[] s : sc) {
      if (only != null && !only.contains(s[0])) continue;
      if (eof) { res.println(s[0] + "\t" + s[2] + "\tSKIP\tconnection lost"); continue; }
      String r; try { r = play(s, (long) (minutes * 60000)); } catch (Exception e) { r = "FAIL\texception " + e; }
      try { if (cond(Integer.parseInt(s[0])) >= 0) admin("setcharquest " + charName + " " + s[1] + " state DELETE", 800); } catch (Exception e) { } // leave no quest in progress for the next scenario
      res.println(s[0] + "\t" + s[2] + "\t" + r); log.println("== " + s[0] + " " + s[2] + " -> " + r);
    }
    c.logout(); Swarm.sleep(1500); System.exit(0);
  }

  static void reader() {
    try {
      while (true) {
        ByteBuffer m = c.read(); int op = m.get() & 0xff;
        switch (op) {
          case 0x28 -> { int o = m.getInt(); if (o == c.myObj) { c.x = m.getInt(); c.y = m.getInt(); c.z = m.getInt(); c.send(Swarm.buf(1).put((byte) 0x30)); } }
          case 0x04 -> { c.x = m.getInt(); c.y = m.getInt(); c.z = m.getInt(); m.getInt(); m.getInt(); Swarm.readString(m); m.getInt(); m.getInt(); m.getInt(); m.getInt(); exp = m.getLong(); for (int i = 0; i < 10; i++) m.getInt(); sp = m.getInt(); }
          case 0x0e -> { int o = m.getInt(), n = m.getInt(); for (int i = 0; i < n; i++) { int at = m.getInt(), v = m.getInt(); if (o == c.myObj && at == 2) exp = v; if (o == c.myObj && at == 13) sp = v; } }
          case 0x16 -> { int o = m.getInt(), id = m.getInt() - 1000000; m.getInt(); npcs.put(o, new int[] {id, m.getInt(), m.getInt(), m.getInt()}); }
          case 0x12 -> npcs.remove(m.getInt());
          case 0x06 -> { int o = m.getInt(); if (o == c.myObj) dead = true; else died.add(o); }
          case 0x0f -> { m.getInt(); html = Swarm.readString(m); }
          case 0x80 -> { int n = m.getShort(); Map<Integer, Integer> q = new HashMap<>(); for (int i = 0; i < n; i++) q.put(m.getInt(), m.getInt()); quests.keySet().retainAll(q.keySet()); quests.putAll(q); questListSeq++; }
          case 0x1b, 0x27 -> {
            if (op == 0x1b) { m.getShort(); inv.clear(); } int n = m.getShort() & 0xffff;
            for (int i = 0; i < n && m.remaining() >= 36; i++) { int ch = op == 0x27 ? m.getShort() : 1; m.getShort(); int o = m.getInt(), id = m.getInt(), cnt = m.getInt(); m.position(m.position() + 2 + 2 + 2 + 4 + 2 + 2 + 4 + 4); if (ch == 3) inv.remove(o); else inv.put(o, new int[] {id, cnt}); }
          }
          default -> { }
        }
      }
    } catch (Exception e) { eof = true; log.println("connection lost: " + e); }
  }

  static Map<Integer, Long> counts() { Map<Integer, Long> m = new TreeMap<>(); for (int[] v : inv.values()) m.merge(v[0], (long) v[1], Long::sum); return m; }
  static Map<Integer, Long> diff(Map<Integer, Long> a, Map<Integer, Long> b) { Map<Integer, Long> d = new TreeMap<>(); Set<Integer> k = new HashSet<>(a.keySet()); k.addAll(b.keySet()); for (int i : k) { long x = b.getOrDefault(i, 0L) - a.getOrDefault(i, 0L); if (x != 0) d.put(i, x); } return d; }
  static int cond(int qid) throws IOException { long s = questListSeq; c.send(Swarm.buf(1).put((byte) 0x63)); for (int i = 0; i < 20 && questListSeq == s; i++) Swarm.sleep(50); return quests.getOrDefault(qid, -1); }
  static void admin(String cmd, long wait) throws IOException { log.println("  //" + cmd + (eof ? " (after EOF)" : "")); c.admin(cmd); Swarm.sleep(wait); }
  static int[] ints(String s) { if (s.isEmpty() || s.equals("-")) return new int[0]; return Arrays.stream(s.split(",")).mapToInt(Integer::parseInt).toArray(); }

  /** One quest. Columns: id cname title class level needsSub start talk kill questItems rewards exps locs */
  static String play(String[] s, long budget) throws IOException {
    int qid = Integer.parseInt(s[0]), cls = Integer.parseInt(s[3]), lvl = Integer.parseInt(s[4]); String qn = s[1];
    int[] talk = ints(s[7]), kill = ints(s[8]); Set<Integer> qitems = new HashSet<>(); for (int i : ints(s[9])) qitems.add(i);
    Map<Integer, int[]> locs = new HashMap<>(); if (!s[12].equals("-")) for (String l : s[12].split(",")) { int[] v = Arrays.stream(l.split(":")).mapToInt(Integer::parseInt).toArray(); locs.put(v[0], new int[] {v[1], v[2], v[3]}); }
    if (dead) { admin("res", 1500); dead = false; }
    c.target(c.myObj); Swarm.sleep(300);
    if (cond(qid) >= 0) admin("setcharquest " + charName + " " + qn + " state DELETE", 800); // the admin command throws on a quest the character never had
    // earlier scenarios leave their reward items (medallions, marks, ...) behind and the scripts refuse to start for a holder: delete them
    for (String r : s[10].split(",")) { if (r.equals("-") || !r.contains(":")) continue; int rid; try { rid = Integer.parseInt(r.split(":")[0]); } catch (NumberFormatException e) { continue; } if (rid == 57) continue;
      for (var e : new ArrayList<>(inv.entrySet())) if (e.getValue()[0] == rid) { log.println("  destroy reward item " + e.getValue()[0]); c.send(Swarm.buf(9).put((byte) 0x59).putInt(e.getKey()).putInt(e.getValue()[1])); Swarm.sleep(600); inv.remove(e.getKey()); } }
    if (cls >= 0) admin("setclass " + cls, 1500);
    admin("set_level " + lvl, 1500); admin("heal", 500);
    if (s[5].equals("1") && !subReady) { subReady = ensureSub(); if (!subReady) return "FAIL\t0 steps\tharness could not add a subclass"; admin("set_level " + lvl, 1500); }
    Map<Integer, Integer> give = new LinkedHashMap<>(); if (s.length > 13 && !s[13].equals("-")) for (String g : s[13].split(",")) { String[] v = g.split(":"); give.put(Integer.parseInt(v[0]), Integer.parseInt(v[1])); }
    long end = System.currentTimeMillis() + budget; clicked = new HashSet<>(); started = false; steps = 0; last = ""; doneResult = null; lastNpc = talk.length > 0 ? talk[0] : 0; int stuck = 0, usedAt = -2;
    while (System.currentTimeMillis() < end && !eof) {
      int cond = cond(qid);
      if (cond >= 0) started = true;
      if (huntSagaGuardians(qid, cond, qitems)) {
        stuck = 0;
        steps++;
        continue;
      }
      if (talkRound(qid, qn, talk, locs, s, cond, 0)) { if (doneResult != null) return doneResult; stuck = 0; continue; }
      if (!started) return "FAIL\t" + steps + " steps\tcannot start: " + snippet(html);
      if (usedAt != cond) { usedAt = cond; // quest weapons must be equipped, boxes opened: use every quest item once per cond
        for (var e : new ArrayList<>(inv.entrySet())) if (qitems.contains(e.getValue()[0])) { log.println("[" + qid + "] use quest item " + e.getValue()[0]); c.send(Swarm.buf(9).put((byte) 0x14).putInt(e.getKey()).putInt(0)); Swarm.sleep(700); }
      }
      boolean prog = false;
      // A: one kill of every target (quest-spawned saga mobs are visible and get killed first)
      Set<Integer> pm = productive.getOrDefault(qid + ":" + cond, Set.of());
      List<Integer> mobs = new ArrayList<>(); for (int m : kill) if (pm.contains(m)) mobs.add(m); for (int m : kill) if (!pm.contains(m)) mobs.add(m);
      for (int mob : mobs) if (hunt(qid, mob, qitems, pm.contains(mob) ? 6 : 1)) { prog = true; break; }
      if (prog) { stuck = 0; steps++; continue; }
      // B: GM-give the quest drop items one by one (the drop chances are checked statically); after each give talk to the NPC of the last step
      if (stuck == 0) {
        for (Map.Entry<Integer, Integer> g : give.entrySet()) {
          if (counts().getOrDefault(g.getKey(), 0L) > 0 || given.contains(qid + ":" + cond + ":" + g.getKey())) continue;
          given.add(qid + ":" + cond + ":" + g.getKey()); c.target(c.myObj); Swarm.sleep(150); admin("create_item " + g.getKey() + " " + g.getValue(), 500);
          log.println("[" + qid + "] GM gave item " + g.getKey() + " x" + g.getValue()); clicked.clear();
          if (talkRound(qid, qn, talk, locs, s, cond, lastNpc)) { prog = true; break; }
        }
        if (prog) { if (doneResult != null) return doneResult; stuck = 0; continue; }
      }
      // C: grind (counter-only steps); second stuck round gives up
      for (int mob : mobs) if (hunt(qid, mob, qitems, stuck == 0 ? 4 : 10)) { prog = true; break; }
      if (prog) { stuck = 0; steps++; continue; }
      if (++stuck >= 2) return "FAIL\t" + steps + " steps\tstuck at cond " + cond(qid) + " (no dialog, GM item give or kill advanced it; last: " + last + "; html: " + snippet(html) + ")";
      clicked.clear(); // second round: allow repeating dialogs
    }
    return "FAIL\t" + steps + " steps\ttime budget used at cond " + cond(qid) + " (last: " + last + ")";
  }

  static Set<String> clicked, given = new HashSet<>(); static boolean started; static int steps, lastNpc; static String last, doneResult;

  /** Talk to the quest NPCs (only `only` when non-zero, else lastNpc first, then the rest); true = quest progressed or completed (doneResult set when completed). */
  static boolean talkRound(int qid, String qn, int[] talk, Map<Integer, int[]> locs, String[] s, int cond, int only) throws IOException {
    Set<String> qitems = new HashSet<>(); for (int i : ints(s[9])) qitems.add(String.valueOf(i));
    List<Integer> order = new ArrayList<>(); if (only != 0) order.add(only); else { if (lastNpc != 0) order.add(lastNpc); for (int n : talk) if (n != lastNpc) order.add(n); }
    for (int npcId : order) {
      int obj = reach(npcId, locs.get(npcId)); if (obj == 0) continue;
      Map<Integer, Long> inv0 = counts(); long e0 = exp, s0 = sp;
      String r = converse(qid, qn, obj, npcId, clicked);
      if (r == null) continue;
      steps++; last = "cond " + cond + " npc " + npcId + ": " + r;
      int nc = cond(qid);
      if (started && nc < 0) { // left the quest list: completed (or aborted by the script)
        Map<Integer, Long> got = diff(inv0, counts()); got.keySet().removeIf(i -> qitems.contains(String.valueOf(i)));
        String rew = "items " + got + " exp " + (exp - e0) + " sp " + (sp - s0);
        doneResult = "PASS\t" + steps + " steps\t" + rew + "\texpected items " + s[10] + " exp/sp " + s[11] + "\t" + verdict(got, exp - e0, sp - s0, s[10], s[11]);
        return true;
      }
      if (nc != cond || !diff(inv0, counts()).isEmpty()) { if (nc >= 0) started = true; lastNpc = npcId; log.println("[" + qid + "] progress " + last + " -> cond " + nc); return true; }
    }
    return false;
  }

  static boolean subReady;
  /** Subclass quests: make the character noble (nobles skip the Fate's Whisper/Mimir's Elixir check), level 76, then add a subclass at Grand Master Maximilian like a player. */
  static boolean ensureSub() throws IOException {
    c.target(c.myObj); Swarm.sleep(300); admin("setnoble", 800); admin("set_level 76", 1500);
    int obj = reach(30120, new int[] {87058, 148634, -3392}); if (obj == 0) return false;
    html = null; c.target(obj); Swarm.sleep(300); c.action(obj); for (int i = 0; i < 30 && html == null; i++) Swarm.sleep(100);
    for (String want : new String[] {"_Subclass 0", "_Subclass 1", "_Subclass 4 "}) {
      if (html == null) return false; String link = null;
      for (String l : links(html)) if (l.contains(want)) { link = l; break; }
      if (link == null) { log.println("  subclass: no link " + want + " in " + snippet(html)); return false; }
      html = null; c.bypass(link); for (int i = 0; i < 40 && html == null; i++) Swarm.sleep(100);
    }
    log.println("  subclass added: " + snippet(html)); Swarm.sleep(2000); return true;
  }

  static String verdict(Map<Integer, Long> got, long e, long s, String expItems, String expExp) {
    List<String> notes = new ArrayList<>();
    if (!expExp.equals("-")) { boolean ok = false; for (String p : expExp.split(",")) { String[] v = p.split(":"); try { if (Long.parseLong(v[0]) == e && Long.parseLong(v[1]) == s) ok = true; } catch (NumberFormatException x) { ok = true; } } if (!ok) notes.add("exp/sp " + e + "/" + s + " not in " + expExp); }
    for (Map.Entry<Integer, Long> g : got.entrySet()) if (g.getValue() > 0 && !expItems.contains(g.getKey() + ":")) notes.add("unexpected item " + g.getKey() + " x" + g.getValue());
    return notes.isEmpty() ? "rewards match script" : "CHECK " + String.join("; ", notes);
  }

  static String snippet(String h) { return h == null ? "-" : h.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim().substring(0, Math.min(160, h.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim().length())); }

  static List<String> links(String h) { List<String> l = new ArrayList<>(); Matcher m = Pattern.compile("bypass (?:-h )?([^\"]+)\"").matcher(h); while (m.find()) l.add(m.group(1)); return l; }

  static int visible(int npcId) { for (var e : npcs.entrySet()) if (e.getValue()[0] == npcId && !died.contains(e.getKey())) return e.getKey(); return 0; }

  static int reach(int npcId, int[] loc) throws IOException {
    int obj = visible(npcId);
    if (obj != 0) { int[] n = npcs.get(obj); if (n != null && Math.hypot(n[1] - c.x, n[2] - c.y) < 150) return obj; loc = new int[] {n[1], n[2], n[3]}; }
    if (loc == null) return 0;
    admin("move_to " + (loc[0] + 40) + " " + loc[1] + " " + loc[2], 1800);
    for (int i = 0; i < 20 && visible(npcId) == 0; i++) Swarm.sleep(100);
    return visible(npcId);
  }

  /** Talk to the npc about this quest and click through unvisited quest links; returns a trace or null if nothing was shown. */
  static String converse(int qid, String qn, int obj, int npcId, Set<String> clicked) throws IOException {
    log.println("  talk " + npcId + " obj " + obj);
    // Mobius only accepts bypasses that were offered in an html it sent, so open the chat window like a player: click twice, then the Quest links.
    html = null; c.target(obj); Swarm.sleep(300); c.action(obj);
    for (int i = 0; i < 30 && html == null; i++) Swarm.sleep(100);
    for (int hop = 0; hop < 3 && html != null && !html.contains(qn + " "); hop++) {
      Matcher q = Pattern.compile("bypass (?:-h )?(Script|npc_\\d+_(?:Quest|Script)(?: " + Pattern.quote(qn) + ")?|(?:Quest|Script) " + Pattern.quote(qn) + ")\"").matcher(html); String link = null;
      while (q.find()) if (link == null || q.group(1).contains(qn)) link = q.group(1);
      if (link == null) break;
      html = null; c.bypass(link); for (int i = 0; i < 30 && html == null; i++) Swarm.sleep(100);
    }
    if (html == null) return null;
    log.println("    html: " + snippet(html) + " | links " + links(html));
    StringBuilder tr = new StringBuilder("talk");
    Pattern p = Pattern.compile("bypass (?:-h )?((?:Quest|Script) " + Pattern.quote(qn) + " [^\"]+)\"");
    for (int depth = 0; depth < 8; depth++) {
      Matcher m = p.matcher(html); String pick = null; int cond = quests.getOrDefault(qid, -1);
      while (m.find()) { String k = cond + "|" + npcId + "|" + m.group(1); if (!clicked.contains(k)) { clicked.add(k); pick = m.group(1); break; } }
      if (pick == null) break;
      html = null; c.bypass(pick); tr.append(" > ").append(pick.substring(pick.lastIndexOf(' ') + 1));
      for (int i = 0; i < 30 && html == null; i++) Swarm.sleep(100);
      if (html == null) break;
      log.println("    " + pick + " -> " + snippet(html));
    }
    return tr.toString();
  }

  static List<Integer> visibleAll(int npcId) { List<Integer> l = new ArrayList<>(); for (var e : npcs.entrySet()) if (e.getValue()[0] == npcId && !died.contains(e.getKey())) l.add(e.getKey()); return l; }
  static final Map<String, Set<Integer>> productive = new HashMap<>();

  /** The common saga script registers these guardians outside the individual quest's mob list. */
  static boolean huntSagaGuardians(int qid, int cond, Set<Integer> qitems) throws IOException {
    return qid >= 70 && qid <= 100 && cond == 6 && hunt(qid, GUARDIAN_OF_FORBIDDEN_KNOWLEDGE, qitems, 3);
  }

  /** Kill batches of the target: //spawn_once 6 next to us, then target + //kill each (never a radius kill: that would also kill the quest NPCs and other players).
   *  patience = number of batches without a cond/quest item change before giving up. Returns true when the quest cond changed. */
  static boolean hunt(int qid, int mob, Set<Integer> qitems, int patience) throws IOException {
    boolean any = false; int fruitless = 0;
    for (int k = 0; k < 40 && fruitless < patience && !eof; k++) {
      int cond0 = cond(qid); Map<Integer, Long> inv0 = counts();
      List<Integer> objs = visibleAll(mob);
      if (objs.size() < 4) { c.target(c.myObj); Swarm.sleep(150); admin("spawn_once " + mob + " 6", 700); for (int i = 0; i < 25 && (objs = visibleAll(mob)).isEmpty(); i++) Swarm.sleep(100); }
      if (objs.isEmpty()) { log.println("[" + qid + "] could not spawn " + mob); return any; }
      for (int obj : objs) { c.target(obj); Swarm.sleep(100); c.admin("kill"); Swarm.sleep(200); }
      Swarm.sleep(400);
      int nc = cond(qid); Map<Integer, Long> d = diff(inv0, counts()); d.keySet().retainAll(qitems);
      if (nc != cond0 || !d.isEmpty()) { any = true; fruitless = 0; productive.computeIfAbsent(qid + ":" + cond0, x -> new LinkedHashSet<>()).add(mob); log.println("[" + qid + "] kills of " + mob + " -> cond " + nc + " items " + d); if (nc != cond0) return true; }
      else fruitless++;
    }
    return any;
  }
}
