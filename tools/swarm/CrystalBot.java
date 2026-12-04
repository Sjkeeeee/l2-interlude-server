import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Crystallization check on a GM character: for each case (tools/crystaldiff/cases.py) set the Crystallize skill (248) level, create the item,
 * equip and //set...-enchant it when needed, crystallize it (RequestCrystallizeItem 0x72) and compare the crystals received with the expected count.
 * Usage: java -cp GameServer.jar:classes CrystalBot cases.tsv account char passfile out.tsv
 */
public class CrystalBot {
  static Swarm.Conn c; static final Map<Integer, int[]> inv = new ConcurrentHashMap<>(); static volatile int lastMsg; static volatile long invSeq;
  static final int[] CRYSTAL = {0, 1458, 1459, 1460, 1461, 1462};

  public static void main(String[] a) throws Exception {
    c = Swarm.Conn.open(a[1], Files.readString(Path.of(a[3])).trim()); c.enter();
    Thread.ofVirtual().start(() -> { try { while (true) { ByteBuffer m = c.read(); int op = m.get() & 0xff;
      if (op == 0x64) lastMsg = m.getInt();
      else if (op == 0x28) { if (m.getInt() == c.myObj) c.send(Swarm.buf(1).put((byte) 0x30)); }
      else if (op == 0x1b || op == 0x27) { if (op == 0x1b) { m.getShort(); inv.clear(); } int n = m.getShort() & 0xffff;
        for (int i = 0; i < n && m.remaining() >= 36; i++) { int ch = op == 0x27 ? m.getShort() : 1; m.getShort(); int o = m.getInt(), id = m.getInt(), cnt = m.getInt(); m.getShort(); m.getShort(); int eq = m.getShort(); m.position(m.position() + 4 + 2 + 2 + 4 + 4); if (ch == 3) inv.remove(o); else inv.put(o, new int[] {id, cnt, eq}); }
        invSeq++; } } } catch (Exception e) { } });
    Swarm.sleep(2000);
    PrintWriter out = new PrintWriter(new FileWriter(a[4]), true); int pass = 0, fail = 0;
    c.target(c.myObj); Swarm.sleep(300);
    for (String line : Files.readAllLines(Path.of(a[0]))) {
      String[] v = line.split("\t"); if (v.length < 9) continue;
      int id = Integer.parseInt(v[0]), ench = Integer.parseInt(v[6]), lvl = Integer.parseInt(v[7]); String grade = v[2], slot = v[4], exp = v[8];
      int crystal = CRYSTAL["NDCBAS".indexOf(grade)];
      c.target(c.myObj); Swarm.sleep(200); c.admin("add_skill 248 " + lvl); Swarm.sleep(700);
      Set<Integer> before = new HashSet<>(inv.keySet()); c.admin("create_item " + id + " 1"); int obj = 0;
      for (int i = 0; i < 30 && obj == 0; i++) { Swarm.sleep(100); for (var e : inv.entrySet()) if (e.getValue()[0] == id && !before.contains(e.getKey())) obj = e.getKey(); }
      if (obj == 0) { out.println(line + "\tFAIL\tcould not create"); fail++; continue; }
      if (ench > 0) { c.send(Swarm.buf(9).put((byte) 0x14).putInt(obj).putInt(0)); Swarm.sleep(900); c.admin(slot + " " + ench); Swarm.sleep(900); }
      long cr0 = count(crystal); lastMsg = 0;
      c.send(Swarm.buf(9).put((byte) 0x72).putInt(obj).putInt(1)); Swarm.sleep(1500);
      long got = count(crystal) - cr0; boolean gone = !inv.containsKey(obj);
      boolean ok = exp.equals("refuse") ? (got == 0 && !gone) : (got == Long.parseLong(exp) && gone);
      out.println(line + "\t" + (ok ? "PASS" : "FAIL") + "\tgot " + got + (gone ? "" : " (item kept, sysmsg " + lastMsg + ")"));
      if (ok) pass++; else fail++;
      if (!gone) { c.send(Swarm.buf(5 + 4).put((byte) 0x59).putInt(obj).putInt(1)); Swarm.sleep(500); } // RequestDestroyItem the leftover
      if (cr0 + got > 0) { for (var e : inv.entrySet()) if (e.getValue()[0] == crystal) { c.send(Swarm.buf(9).put((byte) 0x59).putInt(e.getKey()).putInt(e.getValue()[1])); Swarm.sleep(400); } }
    }
    out.println("# pass " + pass + " fail " + fail); System.out.println("pass " + pass + " fail " + fail);
    c.target(c.myObj); c.admin("remove_skill 248"); Swarm.sleep(700); c.logout(); Swarm.sleep(1000); System.exit(0);
  }
  static long count(int itemId) { long n = 0; for (int[] v : inv.values()) if (v[0] == itemId) n += v[1]; return n; }
}
