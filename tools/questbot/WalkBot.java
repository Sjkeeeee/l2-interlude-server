import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Plays ordered quest walkthroughs (walkgen.py -> walk.tsv, from the quest YAMLs) on a GM character, step by step:
 * talk/event/deliver = go to the NPC and click the step's dialog pages; kill = kill the step's mobs (at their YAML spawn point when known)
 * until the step's drop items reach their counts or the cond reaches cond_to, with an attack mode where the script needs a real hit
 * (onAttack / skill / spoil / equipped weapon). Progress is judged per step (cond, given/taken items), so sub-steps with an unchanged
 * cond are followed. GM help used: teleport, set class/level, spawn+kill; a craft step's product is GM-created (logged as "assisted").
 * Usage: java -cp GameServer.jar:swarm-classes:questbot-classes WalkBot walk.tsv account char passfile outdir minutesPerQuest scenarios.tsv [ids|all]
 */
public class WalkBot {
  // quests whose kill steps need a real hit before //kill (onAttack spawns/flags), skill per quest when the script checks one
  static final Set<Integer> REAL_HIT = Set.of(220, 223, 225, 229, 234, 216, 417);
  static final Map<Integer, Integer> SKILL = Map.of(227, 1031, 417, 254);
  static final Set<Integer> SUBQ = Set.of(241, 242, 246, 247); static boolean subDone;
  /** Possessor of a Precious Soul needs an active subclass: add one at a village master (Mimir's Elixir + Fate's Whisper completed earlier on this char; GM noble only as a fallback). */
  static boolean sub(List<String> notes) throws IOException {
    var c = QuestBot.c;
    for (int t = 0; t < 2; t++) {
      if (t == 1) { notes.add("subclass refused (234/235 not both completed on this char; //setnoble needs a confirm dialog, not used)"); return false; }
      c.target(c.myObj); Swarm.sleep(300); QuestBot.admin("set_level 76", 1500);
      int obj = QuestBot.reach(30120, new int[] {87058, 148634, -3392}); if (obj == 0) { notes.add("village master 30120 not reached"); return false; }
      QuestBot.html = null; c.target(obj); Swarm.sleep(300); c.action(obj); for (int i = 0; i < 30 && QuestBot.html == null; i++) Swarm.sleep(100);
      boolean ok = true;
      if (t == 0) { // already has a subclass from an earlier run: switch to index 1 (or stay on it) instead of adding another
        QuestBot.html = null; c.bypass("npc_" + obj + "_Subclass 5 1"); for (int i = 0; i < 40 && QuestBot.html == null; i++) Swarm.sleep(100);
        String h = QuestBot.html == null ? "" : QuestBot.html;
        if (h.contains("current subclass")) { notes.add("already on the subclass"); return true; }
        if (h.isEmpty()) { Swarm.sleep(4000); notes.add("switched to the existing subclass"); return true; }
        log.println("  subclass switch: " + QuestBot.snippet(h));
        QuestBot.html = null; c.target(obj); Swarm.sleep(300); c.action(obj); for (int i = 0; i < 30 && QuestBot.html == null; i++) Swarm.sleep(100);
      }
      for (String want : new String[] {"_Subclass 0", "_Subclass 1", "_Subclass 4 "}) {
        String link = null; if (QuestBot.html != null) for (String l : QuestBot.links(QuestBot.html)) if (l.contains(want)) { link = l; break; }
        if (link == null) { log.println("  subclass: no link " + want + " in " + QuestBot.snippet(QuestBot.html)); ok = false; break; }
        QuestBot.html = null; c.bypass(link); for (int i = 0; i < 40 && QuestBot.html == null; i++) Swarm.sleep(100);
      }
      log.println("  subclass try " + t + ": " + QuestBot.snippet(QuestBot.html));
      if (ok && QuestBot.html != null && QuestBot.html.contains("Congratulations")) { notes.add("subclass added at village master"); Swarm.sleep(5000); return true; }
    }
    return false;
  }
  static PrintWriter log; static final List<String> gmNpc = new ArrayList<>();

  public static void main(String[] a) throws Exception {
    Map<Integer, String[]> head = new LinkedHashMap<>(); Map<Integer, List<String[]>> steps = new HashMap<>();
    for (String l : Files.readAllLines(Path.of(a[0]))) { if (l.isBlank()) continue; String[] f = l.split("\t", -1); int q = Integer.parseInt(f[1]); if (f[0].equals("Q")) head.put(q, f); else steps.computeIfAbsent(q, k -> new ArrayList<>()).add(f); }
    QuestBot.charName = a[2]; String out = a[4]; double minutes = Double.parseDouble(a[5]);
    Map<String, String[]> sc = new HashMap<>(); // scenarios.tsv (quest class name, rewards) for the reset and reward verdict
    Set<String> only = null; if (a.length > 7 && !a[7].equals("all")) only = new HashSet<>(Arrays.asList(a[7].split(",")));
    for (String l : Files.readAllLines(Path.of(a[6]))) { String[] f = l.split("\t", -1); if (f.length > 11) sc.put(f[0], f); }
    Files.createDirectories(Path.of(out));
    log = new PrintWriter(new FileWriter(out + "/walkbot.log", true), true); QuestBot.log = log;
    PrintWriter res = new PrintWriter(new FileWriter(out + "/results.tsv", true), true);
    QuestBot.c = Swarm.Conn.open(a[1], Files.readString(Path.of(a[3])).trim()); QuestBot.c.enter();
    Thread.ofVirtual().start(QuestBot::reader);
    Swarm.sleep(2000); QuestBot.c.target(QuestBot.c.myObj); Swarm.sleep(300); QuestBot.c.admin("invul"); Swarm.sleep(600);
    for (int qid : head.keySet()) {
      if (only != null && !only.contains(String.valueOf(qid))) continue;
      String[] s = sc.get(String.valueOf(qid)); if (s == null) { res.println(qid + "\t?\tSKIP\tno scenario row"); continue; }
      String r; try { r = play(head.get(qid), steps.get(qid), s, (long) (minutes * 60000)); } catch (Exception e) { r = "FAIL\t-\texception " + e; }
      try { if (QuestBot.cond(qid) >= 0) QuestBot.admin("setcharquest " + QuestBot.charName + " " + s[1] + " state DELETE", 800); } catch (Exception e) { }
      res.println(qid + "\t" + s[2] + "\t" + r); log.println("== " + qid + " " + s[2] + " -> " + r);
    }
    QuestBot.c.logout(); Swarm.sleep(1500); System.exit(0);
  }

  static int[] xyz(String v) { if (v.equals("-")) return null; String[] p = v.split(":"); return new int[] {Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])}; }
  static Map<Integer, Long> items(String v) { Map<Integer, Long> m = new LinkedHashMap<>(); if (!v.equals("-")) for (String p : v.split(",")) { String[] x = p.split(":"); m.put(Integer.parseInt(x[0]), Long.parseLong(x[1])); } return m; }
  static int condNum(String v) { return v.equals("created") ? -1 : v.equals("completed") ? -2 : Integer.parseInt(v); }

  static String play(String[] h, List<String[]> steps, String[] s, long budget) throws IOException {
    List<String> notes0 = new ArrayList<>(); int qid = Integer.parseInt(h[1]), cls = Integer.parseInt(h[3]), lvl = Integer.parseInt(h[4]); var c = QuestBot.c;
    Set<Integer> qitems = new HashSet<>(); for (int i : QuestBot.ints(s[9])) qitems.add(i);
    if (QuestBot.dead) { QuestBot.admin("res", 1500); QuestBot.dead = false; }
    c.target(c.myObj); Swarm.sleep(300);
    if (QuestBot.cond(qid) >= 0) QuestBot.admin("setcharquest " + QuestBot.charName + " " + s[1] + " state DELETE", 800);
    for (String r : s[10].split(",")) { if (!r.contains(":")) continue; int rid; try { rid = Integer.parseInt(r.split(":")[0]); } catch (NumberFormatException e) { continue; } if (rid == 57) continue;
      for (var e : new ArrayList<>(QuestBot.inv.entrySet())) if (e.getValue()[0] == rid) { c.send(Swarm.buf(9).put((byte) 0x59).putInt(e.getKey()).putInt(e.getValue()[1])); Swarm.sleep(500); QuestBot.inv.remove(e.getKey()); } }
    if (SUBQ.contains(qid) && !subDone) { subDone = sub(notes0); }
    if (cls >= 0) QuestBot.admin("setclass " + cls, 1500); QuestBot.admin("set_level " + lvl, 1500); QuestBot.admin("heal", 500);
    if (QuestBot.counts().getOrDefault(57, 0L) < 500000) { c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("create_item 57 1000000", 500); } // fees / adena prerequisites
    long end = System.currentTimeMillis() + budget; int done = 0; boolean started = false; List<String> notes = new ArrayList<>(notes0); notes0.clear(); gmNpc.clear(); String lastNpcXyz = null;
    for (String[] st : steps) {
      String sid = st[3], type = st[4]; int cf = condNum(st[5]), ct = condNum(st[6]); boolean optional = st[19].equals("1");
      if (type.equals("other") || optional) continue;
      if (QuestBot.dead) { QuestBot.admin("res", 1500); QuestBot.dead = false; QuestBot.admin("heal", 500); }
      if (System.currentTimeMillis() > end) return "FAIL\t" + done + " steps\ttime budget used before step " + sid + " (cond " + QuestBot.cond(qid) + ")" + tail(notes);
      int cond = QuestBot.cond(qid);
      if ((cf == -1 && cond >= 0) || (cf >= 0 && cond >= 0 && cond > cf)) { log.println("[" + qid + "] skip " + sid + " (cond already " + cond + ")"); continue; } // behind us or another branch
      log.println("[" + qid + "] step " + st[2] + " " + sid + " " + type + " " + st[5] + "->" + st[6] + " cond " + cond);
      if (st.length > 20 && !st[20].equals("-")) for (String rq : st[20].split(",")) { boolean force = rq.endsWith("f"); String[] rp = rq.replace("f", "").split(":"); var q = Map.entry(Integer.parseInt(rp[0]), Long.parseLong(rp[1]));
        long have = QuestBot.counts().getOrDefault(q.getKey(), 0L); // materials a player buys or farms outside the quest ('f' = brought from outside even if registered)
        if ((force || !qitems.contains(q.getKey())) && have < q.getValue()) { c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("create_item " + q.getKey() + " " + (q.getValue() - have), 500); if (q.getKey() != 57) notes.add("GM-supplied " + q.getKey() + " x" + (q.getValue() - have)); } }
      Map<Integer, Long> inv0 = QuestBot.counts(); long e0 = QuestBot.exp, s0 = QuestBot.sp;
      String r;
      if (type.equals("kill")) r = kill(qid, st, qitems, Math.min(end, System.currentTimeMillis() + 420000));
      else if (type.equals("craft")) { for (var g : items(st[13]).entrySet()) { c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("create_item " + g.getKey() + " " + g.getValue(), 500); } notes.add("craft " + sid + " GM-assisted"); r = null; }
      else r = talk(qid, s[1], st, ct);
      int nowc = QuestBot.cond(qid); if (nowc >= 0) started = true;
      if (started && nowc < 0) { // left the quest list: finished
        {
          Map<Integer, Long> got = QuestBot.diff(inv0, QuestBot.counts()); got.keySet().removeAll(qitems);
          return "PASS\t" + (done + 1) + " steps\titems " + got + " exp " + (QuestBot.exp - e0) + " sp " + (QuestBot.sp - s0) + "\texpected items " + s[10] + " exp/sp " + s[11] + "\t" + QuestBot.verdict(got, QuestBot.exp - e0, QuestBot.sp - s0, s[10], s[11]) + tail(notes);
        }
      }
      if (r != null) return "FAIL\t" + done + " steps\tstep " + sid + " (" + type + " " + st[5] + "->" + st[6] + "): " + r + tail(notes);
      done++;
    }
    return "FAIL\t" + done + " steps\tall steps played but the quest is still open at cond " + QuestBot.cond(qid) + tail(notes);
  }
  static String tail(List<String> n) { List<String> a = new ArrayList<>(n); if (!gmNpc.isEmpty()) a.add("GM-spawned NPC " + gmNpc); return a.isEmpty() ? "" : "\t[" + String.join("; ", a) + "]"; }

  /** Talk step: returns null on success, else a reason. */
  static String talk(int qid, String qn, String[] st, int ct) throws IOException {
    int npc = Integer.parseInt(st[7]); int[] loc = xyz(st[8]);
    Map<Integer, Long> give = items(st[13]), take = items(st[14]);
    List<String> want = new ArrayList<>(); if (!st[10].equals("-")) want.addAll(Arrays.asList(st[10].split(","))); if (!st[9].equals("-")) want.add(st[9]);
    for (int attempt = 0; attempt < 3; attempt++) {
      int obj = QuestBot.reach(npc, loc);
      if (obj == 0) { for (int i = 0; i < 30 && (obj = QuestBot.visible(npc)) == 0; i++) Swarm.sleep(200); if (obj != 0) obj = QuestBot.reach(npc, null); }
      if (obj == 0 && attempt == 0) { var c = QuestBot.c; c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("spawn_once " + npc + " 1", 1200); for (int i = 0; i < 20 && (obj = QuestBot.visible(npc)) == 0; i++) Swarm.sleep(100); if (obj != 0) { gmNpc.add(npc + ""); obj = QuestBot.reach(npc, null); } }
      if (obj == 0) return "NPC " + npc + " not found" + (loc == null ? " (script-spawned, not present)" : " at " + st[8]);
      int cond0 = QuestBot.cond(qid); Map<Integer, Long> inv0 = QuestBot.counts();
      String tr = converse(qid, qn, obj, npc, want);
      Swarm.sleep(attempt == 0 ? 400 : 2500);
      int nc = QuestBot.cond(qid); Map<Integer, Long> d = QuestBot.diff(inv0, QuestBot.counts());
      boolean gave = give.isEmpty() || give.keySet().stream().anyMatch(i -> d.getOrDefault(i, 0L) > 0), took = take.isEmpty() || take.keySet().stream().anyMatch(i -> d.getOrDefault(i, 0L) < 0);
      boolean condOk = ct == -2 ? nc < 0 : (ct >= 0 && ct != cond0 ? nc >= ct : true); // past ct = the dialog also did the next sub-step (it is then skipped)
      boolean anyChange = nc != cond0 || !d.isEmpty();
      log.println("[" + qid + "] talk " + npc + " " + tr + " -> cond " + nc + " items " + d);
      if (condOk && (gave || took || nc != cond0) && (anyChange || (give.isEmpty() && take.isEmpty() && ct == cond0))) return null;
      if (condOk && give.isEmpty() && take.isEmpty() && tr.contains(">")) return null; // dialog-only sub-step (e.g. a marker page)
    }
    return "no expected change after talking to " + npc + " (html: " + QuestBot.snippet(QuestBot.html) + ")";
  }

  /** Open the chat and click the step's pages (dialog_via..., bypass) first, then any unvisited quest link. */
  static String converse(int qid, String qn, int obj, int npc, List<String> want) throws IOException {
    var c = QuestBot.c; QuestBot.html = null; c.target(obj); Swarm.sleep(300); c.action(obj);
    for (int i = 0; i < 30 && QuestBot.html == null; i++) Swarm.sleep(100);
    for (int hop = 0; hop < 3 && QuestBot.html != null && !QuestBot.html.contains(qn + " "); hop++) {
      Matcher q = Pattern.compile("bypass (?:-h )?(Script|npc_\\d+_(?:Quest|Script)(?: " + Pattern.quote(qn) + ")?|(?:Quest|Script) " + Pattern.quote(qn) + ")\"").matcher(QuestBot.html); String link = null;
      while (q.find()) if (link == null || q.group(1).contains(qn)) link = q.group(1);
      if (link == null) break;
      QuestBot.html = null; c.bypass(link); for (int i = 0; i < 30 && QuestBot.html == null; i++) Swarm.sleep(100);
    }
    if (QuestBot.html == null) return "no html";
    StringBuilder tr = new StringBuilder("talk"); Set<String> clicked = new HashSet<>();
    Pattern p = Pattern.compile("bypass (?:-h )?((?:Quest|Script) " + Pattern.quote(qn) + " ([^\"]+))\"");
    for (int depth = 0; depth < 10; depth++) {
      Matcher m = p.matcher(QuestBot.html); List<String[]> ls = new ArrayList<>(); while (m.find()) ls.add(new String[] {m.group(1), m.group(2).trim()});
      String pick = null;
      for (String w : want) for (String[] l : ls) if (pick == null && l[1].equals(w) && !clicked.contains(l[0])) pick = l[0];
      if (pick == null && want.isEmpty()) for (String[] l : ls) if (pick == null && !clicked.contains(l[0])) pick = l[0];
      if (pick == null) for (String[] l : ls) if (pick == null && !clicked.contains(l[0])) pick = l[0];
      if (pick == null) break;
      clicked.add(pick); QuestBot.html = null; c.bypass(pick); tr.append(" > ").append(pick.substring(pick.lastIndexOf(' ') + 1));
      for (int i = 0; i < 30 && QuestBot.html == null; i++) Swarm.sleep(100);
      if (QuestBot.html == null) break;
    }
    log.println("    html: " + QuestBot.snippet(QuestBot.html));
    return tr.toString();
  }

  /** Kill step: returns null on success, else a reason. */
  static String kill(int qid, String[] st, Set<Integer> qitems, long end) throws IOException {
    var c = QuestBot.c; int ct = condNum(st[6]), cf = condNum(st[5]);
    int[] mobs = st[11].equals("-") ? new int[0] : Arrays.stream(st[11].split(",")).mapToInt(Integer::parseInt).toArray();
    if (mobs.length == 0) return null;
    Map<Integer, Long> drops = items(st[12]); int[] at = xyz(st[15]);
    String equip = st[16]; int dmg = st[17].equals("-") ? SKILL.getOrDefault(qid, 0) : Integer.parseInt(st[17]); int ctrl = st[18].equals("-") ? 0 : Integer.parseInt(st[18]);
    if (!equip.equals("-")) for (var e : QuestBot.inv.entrySet()) if (e.getValue()[0] == Integer.parseInt(equip)) { c.send(Swarm.buf(9).put((byte) 0x14).putInt(e.getKey()).putInt(0)); Swarm.sleep(800); log.println("[" + qid + "] equip " + equip); }
    for (int sk : new int[] {dmg, ctrl}) if (sk > 0) { c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("add_skill " + sk + " 1", 500); }
    if (at != null) QuestBot.admin("move_to " + at[0] + " " + at[1] + " " + at[2], 2500);
    int kills = 0, maxKills = 40 + (int) Math.min(300, drops.values().stream().mapToLong(Long::longValue).sum() * 8);
    boolean single = Arrays.stream(mobs).allMatch(m -> m >= 27000 && m < 28000); int batch = 0;
    boolean once = drops.isEmpty() && ct == cf; // spawn trigger / respawn sub-step: one kill is the step
    while (System.currentTimeMillis() < end && kills < maxKills && !QuestBot.eof) {
      if (done(qid, cf, ct, drops)) return null;
      List<Integer> objs = new ArrayList<>(); for (int m : mobs) objs.addAll(QuestBot.visibleAll(m));
      if (objs.isEmpty() && Arrays.stream(mobs).anyMatch(m -> m >= 25000 && m < 26000)) for (int i = 0; i < 80 && objs.isEmpty(); i++) { Swarm.sleep(100); for (int m : mobs) objs.addAll(QuestBot.visibleAll(m)); } // raid at its DB spawn: give the knownlist time
      if (objs.isEmpty() && at != null && Arrays.stream(mobs).anyMatch(m -> m >= 25000 && m < 26000)) { c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("spawnat " + mobs[0] + " " + at[0] + " " + at[1] + " " + at[2], 1000); log.println("  raid dead/not visible: GM //spawnat (raid respawn_time is in the future)"); for (int i = 0; i < 40 && objs.isEmpty(); i++) { Swarm.sleep(100); for (int m : mobs) objs.addAll(QuestBot.visibleAll(m)); } }
      if (objs.isEmpty()) { c.target(c.myObj); Swarm.sleep(150); QuestBot.admin("spawn_once " + mobs[batch++ % mobs.length] + " " + (single ? 1 : 4), 700); for (int i = 0; i < 25 && objs.isEmpty(); i++) { Swarm.sleep(100); for (int m : mobs) objs.addAll(QuestBot.visibleAll(m)); } }
      if (objs.isEmpty()) return "could not find or spawn " + st[11];
      for (int obj : objs) {
        c.target(obj); Swarm.sleep(150);
        if (ctrl > 0) { cast(ctrl); }
        if (dmg > 0) { cast(dmg); }
        if (REAL_HIT.contains(qid)) { c.attack(obj); Swarm.sleep(1500); }
        c.target(obj); Swarm.sleep(100); c.admin("kill"); Swarm.sleep(250); kills++;
        if (done(qid, cf, ct, drops)) break;
      }
      Swarm.sleep(500);
      if (once) { Swarm.sleep(1500); return null; }
      if (single && kills >= 40 && !done(qid, cf, ct, drops)) break;
    }
    Swarm.sleep(1500); // the cond can arrive before the item (packet order): look again
    if (done(qid, cf, ct, drops)) return null;
    Map<Integer, Long> have = QuestBot.counts(); StringBuilder b = new StringBuilder();
    for (var d : drops.entrySet()) b.append(d.getKey()).append(' ').append(have.getOrDefault(d.getKey(), 0L)).append('/').append(d.getValue()).append(' ');
    return "after " + kills + " kills cond " + QuestBot.cond(qid) + (drops.isEmpty() ? "" : ", items " + b.toString().trim());
  }
  static void cast(int skill) throws IOException { QuestBot.admin("heal", 200); QuestBot.c.send(Swarm.buf(10).put((byte) 0x2f).putInt(skill).putInt(1).put((byte) 0)); Swarm.sleep(2500); }

  static boolean done(int qid, int cf, int ct, Map<Integer, Long> drops) throws IOException {
    int cond = QuestBot.cond(qid);
    if (ct >= 0 && ct != cf && cond == ct) return true;
    if (ct == -2 && cond < 0) return true;
    if (drops.isEmpty()) return ct == cf && cond >= 0 && false;
    Map<Integer, Long> have = QuestBot.counts();
    for (var d : drops.entrySet()) if (have.getOrDefault(d.getKey(), 0L) < d.getValue()) return false;
    return true;
  }
}
