import java.io.*;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import org.l2jmobius.commons.crypt.NewCrypt;

/**
 * Headless bot swarm for the Interlude (protocol 746) Mobius server. One virtual thread reads each connection, one runs the bot's behaviour.
 * Usage: java -cp GameServer.jar:. Swarm key=value ...
 *   mode=create|closed|open  bots=50 seed=1 minutes=30 first=1 host=127.0.0.1 out=DIR passfile=FILE gm=account:char:passfile
 * create: makes accounts swbotNNN (AutoCreateAccounts) with one character SwBotNNN of a rotating base class, then logs out.
 * closed: only player-to-player economy (trade, private store, warehouse, drop/pickup, party, skills, moves, relog): item totals must stay constant
 *         (the warehouse fee of 30 adena per deposited stack is the only sink and is counted).
 * open:   adds mob fights (GM spawns them), NPC buy/sell and multisell.
 * Writes OUT/stats.log (one line per 30 s), OUT/findings.log (anomalies) and OUT/summary.txt.
 */
public class Swarm {
  static final byte[] STATIC_BF = {0x6b, 0x60, (byte) 0xcb, 0x5b, (byte) 0x82, (byte) 0xce, (byte) 0x90, (byte) 0xb1, (byte) 0xcc, 0x2b, 0x6c, 0x55, 0x6c, 0x6c, 0x6c, 0x6c};
  static final byte[] GAME_KEY_TAIL = {(byte) 0xc8, 0x27, (byte) 0x93, 0x01, (byte) 0xa1, 0x6c, 0x31, (byte) 0x97};
  static final int[] CLASSES = {0, 10, 18, 25, 31, 38, 44, 49, 53}; // human/elf/dark elf/orc fighter+mystic, dwarf
  static final int HX = 82050, HY = 148600, HZ = -3464; // Giran square hub (outside the NoStore zones)
  static final int[] WAREHOUSE = {30103, 30104}, MERCHANT = {31419, 30081, 30082}, MULTISELL = {30080};
  static String host = "127.0.0.1", mode = "closed", password, out = ".";
  static int bots = 50, first = 1; static long seed = 1, endAt;
  static final ConcurrentHashMap<String, LongAdder> C = new ConcurrentHashMap<>();
  static final ConcurrentLinkedQueue<Integer> RTT = new ConcurrentLinkedQueue<>();
  static final AtomicInteger online = new AtomicInteger();
  static PrintWriter findings;
  static final Object loginLock = new Object(); static long lastLogin;

  static void inc(String k) { C.computeIfAbsent(k, x -> new LongAdder()).increment(); }
  static void add(String k, long v) { C.computeIfAbsent(k, x -> new LongAdder()).add(v); }
  static synchronized void finding(String s) { findings.println(new Date() + " " + s); findings.flush(); inc("finding"); }
  static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

  public static void main(String[] a) throws Exception {
    Map<String, String> o = new HashMap<>();
    for (String s : a) { int i = s.indexOf('='); o.put(s.substring(0, i), s.substring(i + 1)); }
    host = o.getOrDefault("host", host); mode = o.getOrDefault("mode", mode); out = o.getOrDefault("out", out);
    bots = Integer.parseInt(o.getOrDefault("bots", "50")); first = Integer.parseInt(o.getOrDefault("first", "1"));
    seed = Long.parseLong(o.getOrDefault("seed", "1"));
    password = Files.readString(Path.of(o.get("passfile"))).trim();
    double minutes = Double.parseDouble(o.getOrDefault("minutes", "30"));
    Files.createDirectories(Path.of(out));
    findings = new PrintWriter(new FileWriter(out + "/findings.log", true));
    long t0 = System.currentTimeMillis(); endAt = t0 + (long) (minutes * 60000);
    List<Thread> threads = new ArrayList<>();
    if (mode.equals("create")) {
      for (int i = first; i < first + bots; i++) { final int idx = i; threads.add(Thread.ofVirtual().start(() -> create(idx))); }
      for (Thread t : threads) t.join();
      System.out.println("created: " + C); return;
    }
    Thread reporter = Thread.ofVirtual().start(() -> { try (PrintWriter st = new PrintWriter(new FileWriter(out + "/stats.log", true))) { while (System.currentTimeMillis() < endAt + 60000) { sleep(30000); st.println(statLine(t0)); st.flush(); } } catch (IOException e) { } });
    if (o.containsKey("gm") && mode.equals("open")) { String[] g = o.get("gm").split(":"); threads.add(Thread.ofVirtual().start(() -> gmLoop(g[0], g[1], g[2]))); }
    for (int i = first; i < first + bots; i++) { Bot b = new Bot(i); threads.add(Thread.ofVirtual().start(b::run)); }
    for (Thread t : threads) t.join();
    String line = statLine(t0);
    try (PrintWriter s = new PrintWriter(new FileWriter(out + "/summary.txt"))) { s.println("mode=" + mode + " bots=" + bots + " seed=" + seed + " minutes=" + minutes); s.println(line); new TreeMap<>(C).forEach((k, v) -> s.println(k + " " + v.sum())); }
    System.out.println(line); findings.close(); System.exit(0);
  }

  static String statLine(long t0) {
    List<Integer> r = new ArrayList<>(); Integer x; while ((x = RTT.poll()) != null) r.add(x); Collections.sort(r);
    long acts = C.entrySet().stream().filter(e -> e.getKey().startsWith("act.")).mapToLong(e -> e.getValue().sum()).sum();
    return String.format("t=%ds online=%d actions=%d rtt_n=%d p50=%d p95=%d max=%d disconnects=%d findings=%d", (System.currentTimeMillis() - t0) / 1000, online.get(), acts, r.size(),
      r.isEmpty() ? -1 : r.get(r.size() / 2), r.isEmpty() ? -1 : r.get(r.size() * 95 / 100), r.isEmpty() ? -1 : r.get(r.size() - 1), get("disconnect"), get("finding"));
  }
  static long get(String k) { LongAdder v = C.get(k); return v == null ? 0 : v.sum(); }

  static void create(int idx) {
    String acct = String.format("swbot%03d", idx), name = String.format("SwBot%03d", idx);
    try { Conn c = Conn.open(acct, password); int chars = c.charCount;
      if (chars == 0) c.createChar(name, CLASSES[idx % CLASSES.length], idx % 2); inc(chars == 0 ? "created" : "existed"); c.close(); }
    catch (Exception e) { inc("create_fail"); System.out.println(acct + " " + e); }
  }

  /** GM character keeps a few monsters (no respawn: //spawn_once) around the hub for the fighters. */
  static void gmLoop(String acct, String name, String passFile) {
    try {
      Conn c = Conn.open(acct, Files.readString(Path.of(passFile)).trim()); c.enter(); Bot.Reader st = new Bot.Reader(c, null); Thread.ofVirtual().start(st);
      Random r = new Random(seed * 7919);
      c.admin("invul"); sleep(500); c.admin("visible"); 
      int target = Math.max(6, bots / 4);
      while (System.currentTimeMillis() < endAt) {
        long alive = st.npcs.values().stream().filter(n -> n[1] == 1).count();
        for (int i = 0; i < Math.min(5, target - alive); i++) {
          c.admin("move_to " + (HX + r.nextInt(700) - 350) + " " + (HY + r.nextInt(700) - 350) + " " + HZ); sleep(1500);
          c.target(c.myObj); c.admin("spawn_once 20001 1"); inc("gm.spawn"); sleep(800);
        }
        sleep(15000);
      }
      c.admin("move_to " + HX + " " + HY + " " + HZ); sleep(1500); c.logout();
    } catch (Exception e) { finding("gm controller stopped: " + e); }
  }

  // ---------------------------------------------------------------- connection
  static final class Conn {
    Socket s; DataInputStream in; OutputStream os; byte[] inKey, outKey; int charCount, myObj, x, y, z; String acct;
    int[] play = new int[2], login = new int[2];
    static Conn open(String acct, String pass) throws IOException {
      synchronized (loginLock) { long w = lastLogin + 800 - System.currentTimeMillis(); if (w > 0) sleep(w); lastLogin = System.currentTimeMillis(); }
      Conn c = new Conn(); c.acct = acct; int port = c.loginServer(acct, pass); c.gameServer(port); return c;
    }
    int loginServer(String account, String pass) throws IOException {
      try (Socket ls = new Socket(host, 2106)) {
        ls.setSoTimeout(15000);
        DataInputStream lin = new DataInputStream(ls.getInputStream()); OutputStream lout = ls.getOutputStream();
        byte[] init = readFrame(lin); new NewCrypt(STATIC_BF).decrypt(init, 0, init.length); decXORPass(init);
        ByteBuffer b = le(init); if (b.get() != 0) throw new IOException("Init expected");
        int sessionId = b.getInt(); b.getInt(); byte[] mod = new byte[128]; b.get(mod); b.position(b.position() + 16); byte[] bf = new byte[16]; b.get(bf);
        NewCrypt crypt = new NewCrypt(bf);
        sendLogin(lout, crypt, buf(21).put((byte) 0x07).putInt(sessionId).putInt(0).putInt(0).putInt(0).putInt(0));
        expect(readLogin(lin, crypt), 0x0b, "GGAuth");
        byte[] block = new byte[128]; byte[] u = account.getBytes(StandardCharsets.US_ASCII), p = pass.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(u, 0, block, 0x5E, Math.min(14, u.length)); System.arraycopy(p, 0, block, 0x6C, Math.min(16, p.length));
        try {
          RSAPublicKey pub = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(new BigInteger(1, unscramble(mod)), BigInteger.valueOf(65537)));
          Cipher ci = Cipher.getInstance("RSA/ECB/nopadding"); ci.init(Cipher.ENCRYPT_MODE, pub); byte[] enc = ci.doFinal(block);
          sendLogin(lout, crypt, buf(1 + 128 + 16).put((byte) 0x00).put(enc, enc.length - 128, 128).putInt(sessionId));
        } catch (java.security.GeneralSecurityException e) { throw new IOException(e); }
        ByteBuffer r = readLogin(lin, crypt); int op = r.get() & 0xff;
        if (op != 0x03) throw new IOException("login failed op 0x" + Integer.toHexString(op) + (op == 0x01 ? " reason " + r.getInt() : ""));
        login[0] = r.getInt(); login[1] = r.getInt();
        sendLogin(lout, crypt, buf(10).put((byte) 0x05).putInt(login[0]).putInt(login[1]).put((byte) 4));
        r = readLogin(lin, crypt); expect(r, 0x04, "ServerList"); r.get(); r.get(); int serverId = r.get() & 0xff; r.position(r.position() + 4); int port = r.getInt();
        sendLogin(lout, crypt, buf(10).put((byte) 0x02).putInt(login[0]).putInt(login[1]).put((byte) serverId));
        r = readLogin(lin, crypt); op = r.get() & 0xff; if (op != 0x07) throw new IOException("PlayFail 0x" + Integer.toHexString(op) + " " + (r.remaining() > 0 ? r.get() : 0));
        play[0] = r.getInt(); play[1] = r.getInt(); return port;
      }
    }
    void gameServer(int port) throws IOException {
      s = new Socket(host, port); s.setSoTimeout(20000); s.setTcpNoDelay(true);
      in = new DataInputStream(new BufferedInputStream(s.getInputStream())); os = s.getOutputStream();
      send(buf(5).put((byte) 0x00).putInt(746));
      ByteBuffer r = read(); expect(r, 0x00, "KeyPacket"); if (r.get() != 1) throw new IOException("Protocol refused");
      byte[] key = new byte[16]; r.get(key, 0, 8); System.arraycopy(GAME_KEY_TAIL, 0, key, 8, 8); if (r.getInt() != 0) { inKey = key.clone(); outKey = key.clone(); }
      ByteBuffer al = buf(256).put((byte) 0x08); putString(al, acct); al.putInt(play[1]).putInt(play[0]).putInt(login[0]).putInt(login[1]); send(al);
      charCount = waitFor(0x13).getInt();
    }
    void createChar(String name, int cls, int sex) throws IOException {
      send(buf(1).put((byte) 0x0e)); waitFor(0x17);
      int race = (cls < 18) ? 0 : (cls < 31) ? 1 : (cls < 44) ? 2 : (cls < 53) ? 3 : 4;
      ByteBuffer cc = buf(256).put((byte) 0x0b); putString(cc, name);
      cc.putInt(race).putInt(sex).putInt(cls).putInt(21).putInt(40).putInt(43).putInt(25).putInt(30).putInt(11).putInt(0).putInt(0).putInt(0); send(cc);
      ByteBuffer res = waitFor(0x19, 0x1a); if ((res.get(0) & 0xff) == 0x1a) throw new IOException("CharCreateFail reason " + res.getInt());
    }
    void enter() throws IOException {
      send(buf(19).put((byte) 0x0d).putInt(0).putShort((short) 0).putInt(0).putInt(0).putInt(0)); waitFor(0x15);
      send(buf(1 + 104).put((byte) 0x03).put(new byte[104]));
      ByteBuffer ui = waitFor(0x04); x = ui.getInt(); y = ui.getInt(); z = ui.getInt(); ui.getInt(); myObj = ui.getInt();
      s.setSoTimeout(0);
    }
    synchronized void send(ByteBuffer b) throws IOException {
      byte[] d = Arrays.copyOf(b.array(), b.position());
      if (outKey != null) { int t = 0; for (int i = 0; i < d.length; i++) { int v = d[i] & 0xff; t = v ^ (outKey[i & 15] & 0xff) ^ t; d[i] = (byte) t; } shift(outKey, d.length); }
      byte[] f = new byte[d.length + 2]; f[0] = (byte) f.length; f[1] = (byte) (f.length >> 8); System.arraycopy(d, 0, f, 2, d.length); os.write(f); os.flush();
    }
    ByteBuffer read() throws IOException {
      byte[] d = readFrame(in);
      if (inKey != null) { int t = 0; for (int i = 0; i < d.length; i++) { int v = d[i] & 0xff; d[i] = (byte) (v ^ (inKey[i & 15] & 0xff) ^ t); t = v; } shift(inKey, d.length); }
      return le(d);
    }
    ByteBuffer waitFor(int... ops) throws IOException { while (true) { ByteBuffer r = read(); int op = r.get() & 0xff; for (int o : ops) if (o == op) return r; } }
    void admin(String cmd) throws IOException { ByteBuffer b = buf(512).put((byte) 0x5b); putString(b, cmd); send(b); }
    void bypass(String cmd) throws IOException { ByteBuffer b = buf(512).put((byte) 0x21); putString(b, cmd); send(b); }
    void action(int obj) throws IOException { send(buf(18).put((byte) 0x04).putInt(obj).putInt(x).putInt(y).putInt(z).put((byte) 0)); }
    void target(int obj) throws IOException { action(obj); }
    void attack(int obj) throws IOException { send(buf(18).put((byte) 0x0a).putInt(obj).putInt(x).putInt(y).putInt(z).put((byte) 0)); }
    void move(int tx, int ty, int tz) throws IOException { send(buf(29).put((byte) 0x01).putInt(tx).putInt(ty).putInt(tz).putInt(x).putInt(y).putInt(z).putInt(1)); }
    void logout() throws IOException { send(buf(1).put((byte) 0x09)); }
    void close() { try { s.close(); } catch (IOException e) { } }
    static void shift(byte[] k, int n) { int o = (k[8] & 0xff) | (k[9] & 0xff) << 8 | (k[10] & 0xff) << 16 | (k[11] & 0xff) << 24; o += n; k[8] = (byte) o; k[9] = (byte) (o >> 8); k[10] = (byte) (o >> 16); k[11] = (byte) (o >> 24); }
  }

  // ---------------------------------------------------------------- bot
  static final class Bot {
    final int idx; final String acct, name; final Random rnd; Conn c; Reader st; boolean everIn; volatile int fightTarget; int dropCount;
    Bot(int idx) { this.idx = idx; acct = String.format("swbot%03d", idx); name = String.format("SwBot%03d", idx); rnd = new Random(seed * 1000003L + idx); }

    /** Packet reader: keeps the bot's view of the world and answers party/trade requests. */
    static final class Reader implements Runnable {
      final Conn c; final Bot bot; volatile boolean closing, dead, eof;
      final Map<Integer, int[]> npcs = new ConcurrentHashMap<>(); // obj -> npcId, attackable, x, y, z
      final Map<Integer, Object[]> players = new ConcurrentHashMap<>(); // obj -> name, x, y, z
      final Map<Integer, int[]> inv = new ConcurrentHashMap<>(); // obj -> itemId, count, equipped
      final Map<Integer, int[]> ground = new ConcurrentHashMap<>(); // obj -> itemId, dropper
      final Set<Integer> stores = ConcurrentHashMap.newKeySet();
      final List<Integer> skills = new CopyOnWriteArrayList<>();
      volatile String html = null; volatile ByteBuffer list; volatile int listOp, tradeDone = -1, lastDrop, lastPickup, sysmsg; volatile boolean inTrade, inParty, skillsSeen;
      volatile long moveSent;
      Reader(Conn c, Bot bot) { this.c = c; this.bot = bot; }
      public void run() {
        try { while (true) handle(c.read()); }
        catch (Exception e) { eof = true; if (!closing) { inc("disconnect"); finding((bot == null ? "gm" : bot.name) + " disconnected: " + e); } }
      }
      void handle(ByteBuffer m) throws IOException {
        int op = m.get() & 0xff;
        switch (op) {
          case 0x28 -> { int o = m.getInt(), x = m.getInt(), y = m.getInt(), z = m.getInt(); if (o == c.myObj) { c.x = x; c.y = y; c.z = z; c.send(buf(1).put((byte) 0x30)); inc("teleport"); checkPos("teleport"); } }
          case 0x04 -> { c.x = m.getInt(); c.y = m.getInt(); c.z = m.getInt(); checkPos("userinfo"); }
          case 0x01 -> { int o = m.getInt(), x = m.getInt(), y = m.getInt(), z = m.getInt();
            if (o == c.myObj) { long ms = moveSent; if (ms > 0) { RTT.add((int) (System.currentTimeMillis() - ms)); moveSent = 0; } c.x = x; c.y = y; c.z = z; }
            else { int[] n = npcs.get(o); if (n != null) { n[2] = x; n[3] = y; n[4] = z; } Object[] p = players.get(o); if (p != null) { p[1] = x; p[2] = y; p[3] = z; } } }
          case 0x61, 0x47 -> { int o = m.getInt(), x = m.getInt(), y = m.getInt(), z = m.getInt(); if (o == c.myObj) { c.x = x; c.y = y; c.z = z; checkPos("validate"); } else { Object[] p = players.get(o); if (p != null) { p[1] = x; p[2] = y; p[3] = z; } int[] n = npcs.get(o); if (n != null) { n[2] = x; n[3] = y; n[4] = z; } } }
          case 0x16 -> { int o = m.getInt(), id = m.getInt() - 1000000, att = m.getInt(); npcs.put(o, new int[] {id, att, m.getInt(), m.getInt(), m.getInt()}); }
          case 0x03 -> { int x = m.getInt(), y = m.getInt(), z = m.getInt(); m.getInt(); int o = m.getInt(); players.put(o, new Object[] {readString(m), x, y, z}); }
          case 0x12 -> { int o = m.getInt(); npcs.remove(o); players.remove(o); ground.remove(o); stores.remove(o); }
          case 0x0b -> { int o = m.getInt(); ground.put(o, new int[] {m.getInt(), 0}); }
          case 0x0c -> { int who = m.getInt(), o = m.getInt(); ground.put(o, new int[] {m.getInt(), who}); if (who == c.myObj) lastDrop = o; }
          case 0x0d -> { int who = m.getInt(), o = m.getInt(); ground.remove(o); if (who == c.myObj) lastPickup = o; }
          case 0x1b, 0x27 -> {
            if (op == 0x1b) { m.getShort(); inv.clear(); } int n = m.getShort() & 0xffff;
            for (int i = 0; i < n && m.remaining() >= 36; i++) {
              int change = op == 0x27 ? m.getShort() : 1; m.getShort(); int o = m.getInt(), id = m.getInt(), cnt = m.getInt(); m.getShort(); m.getShort(); int eq = m.getShort(); m.getInt(); m.getShort(); m.getShort(); m.getInt(); m.getInt();
              if (cnt < 0) finding((bot == null ? "gm" : bot.name) + " negative item count " + id + " x" + cnt);
              if (change == 3) inv.remove(o); else inv.put(o, new int[] {id, cnt, eq});
            } }
          case 0x58 -> { int n = m.getInt(); skills.clear(); for (int i = 0; i < n; i++) { int passive = m.getInt(); m.getInt(); int id = m.getInt(); m.get(); if (passive == 0) skills.add(id); } skillsSeen = true; }
          case 0x06 -> { int o = m.getInt(); if (o == c.myObj) { dead = true; inc("bot.died"); } else { npcs.remove(o); if (bot != null && o == bot.fightTarget) inc("mob.killed_by_target"); } }
          case 0x0f -> { m.getInt(); html = readString(m); }
          case 0x10, 0x11, 0x41, 0x42, 0x9b, 0xd0 -> { listOp = op; list = m; }
          case 0x5e -> { if (bot != null && !inTrade) { c.send(buf(5).put((byte) 0x44).putInt(1)); inc("trade.accepted"); } }
          case 0x1e -> { inTrade = true; tradeDone = -1; if (bot != null) Thread.ofVirtual().start(bot::tradeSide); }
          case 0x22 -> { tradeDone = m.getInt(); inTrade = false; inc(tradeDone == 1 ? "trade.ok" : "trade.cancel"); }
          case 0x39 -> { if (bot != null) { c.send(buf(5).put((byte) 0x2a).putInt(1)); inc("party.accepted"); } }
          case 0x4e, 0x4f -> inParty = true;
          case 0x50 -> inParty = false; // PartySmallWindowDeleteAll
          case 0x9c -> { int o = m.getInt(); if (readString(m).startsWith("sw")) stores.add(o); }
          case 0x64 -> { sysmsg = m.getInt(); inc("sysmsg." + sysmsg); }
          case 0x7e, 0x5f -> closing = true;
          default -> { }
        }
      }
      void checkPos(String why) {
        if (bot == null) return;
        if (Math.abs(c.x - HX) > 6000 || Math.abs(c.y - HY) > 6000 || c.z < HZ - 400 || c.z > HZ + 400) finding(bot.name + " outside the hub after " + why + ": " + c.x + " " + c.y + " " + c.z);
      }
    }

    void run() {
      sleep((idx - first) * 50L);
      while (System.currentTimeMillis() < endAt) {
        try {
          if (c == null || st.eof) connect();
          if (st.dead) { c.send(buf(5).put((byte) 0x6d).putInt(0)); st.dead = false; sleep(3000); }
          String act = pick(); long t = System.currentTimeMillis();
          boolean ok = switch (act) {
            case "move" -> move(); case "fight" -> fight(); case "skill" -> skill(); case "party" -> party(); case "trade" -> trade();
            case "store" -> store(); case "buystore" -> buyStore(); case "warehouse" -> warehouse(); case "npcbuy" -> npcBuy(); case "npcsell" -> npcSell();
            case "multisell" -> multisell(); case "drop" -> dropPickup(); case "relog" -> relog(); default -> false; };
          inc("act." + act + (ok ? ".ok" : ".fail")); add("ms." + act, System.currentTimeMillis() - t);
          sleep(800 + rnd.nextInt(2500));
        } catch (Exception e) { inc("bot.error"); if (c != null && !st.eof) finding(name + " error: " + e); if (c != null) { c.close(); c = null; online.decrementAndGet(); } sleep(5000); }
      }
      if (c != null) { try { st.closing = true; c.logout(); sleep(1500); } catch (IOException e) { } c.close(); online.decrementAndGet(); }
    }

    void connect() throws IOException {
      if (c != null) { c.close(); c = null; online.decrementAndGet(); }
      Conn n = Conn.open(acct, password); if (n.charCount == 0) { n.close(); throw new IOException("no character"); }
      n.enter(); c = n; st = new Reader(n, this); Thread.ofVirtual().start(st); online.incrementAndGet(); inc(everIn ? "relogin" : "login"); everIn = true;
      sleep(1500);
    }

    static final String[] CLOSED = {"move", "move", "skill", "party", "trade", "trade", "store", "buystore", "buystore", "warehouse", "warehouse", "drop", "relog"};
    static final String[] OPEN = {"move", "fight", "fight", "fight", "skill", "party", "trade", "store", "buystore", "warehouse", "npcbuy", "npcsell", "multisell", "drop", "relog"};
    String pick() { String[] w = mode.equals("open") ? OPEN : CLOSED; String a = w[rnd.nextInt(w.length)]; return a.equals("relog") && rnd.nextInt(3) != 0 ? "move" : a; }

    boolean await(BooleanSupplier cond, long ms) { long end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { if (cond.getAsBoolean()) return true; if (st.eof) return false; sleep(100); } return false; }
    int[] item(boolean stackableOnly, boolean adenaOk) { // a random unequipped item
      List<Map.Entry<Integer, int[]>> l = new ArrayList<>(); for (var e : st.inv.entrySet()) { int[] v = e.getValue(); if (v[2] == 0 && (adenaOk || v[0] != 57) && (!stackableOnly || v[1] > 1 || v[0] == 57)) l.add(e); }
      if (l.isEmpty()) return null; l.sort(Map.Entry.comparingByKey()); var e = l.get(rnd.nextInt(l.size())); return new int[] {e.getKey(), e.getValue()[0], e.getValue()[1]};
    }
    Map.Entry<Integer, Object[]> nearBot() { List<Map.Entry<Integer, Object[]>> l = new ArrayList<>(); for (var e : st.players.entrySet()) if (((String) e.getValue()[0]).startsWith("SwBot")) l.add(e); if (l.isEmpty()) return null; l.sort(Map.Entry.comparingByKey()); return l.get(rnd.nextInt(l.size())); }
    int npcOf(int[] ids) { for (var e : st.npcs.entrySet()) for (int id : ids) if (e.getValue()[0] == id) return e.getKey(); return 0; }

    boolean move() throws IOException {
      int tx = HX + rnd.nextInt(700) - 350, ty = HY + rnd.nextInt(700) - 350; st.moveSent = System.currentTimeMillis(); c.move(tx, ty, HZ);
      int sx = c.x, sy = c.y; sleep(4000); st.moveSent = 0; // only an echo within 4 s counts (a stale timestamp inflated the max)
      if (sx == c.x && sy == c.y && Math.hypot(tx - sx, ty - sy) > 100) { inc("move.stuck"); return false; } return true;
    }
    boolean fight() throws IOException {
      int best = 0; double bd = 1e9; for (var e : st.npcs.entrySet()) { int[] n = e.getValue(); if (n[1] != 1) continue; double d = Math.hypot(n[2] - c.x, n[3] - c.y); if (d < bd) { bd = d; best = e.getKey(); } }
      if (best == 0 || bd > 2500) return false;
      final int t = best; fightTarget = t; c.action(t); sleep(400); c.attack(t);
      long end = System.currentTimeMillis() + 25000; int casts = 0;
      while (System.currentTimeMillis() < end && st.npcs.containsKey(t) && !st.eof) {
        sleep(2500);
        if (!st.skills.isEmpty() && rnd.nextInt(2) == 0) { int id = st.skills.get(rnd.nextInt(st.skills.size())); c.send(buf(10).put((byte) 0x2f).putInt(id).putInt(0).put((byte) 0)); casts++; inc("skill.cast_in_fight"); }
        else c.attack(t);
      }
      return !st.npcs.containsKey(t);
    }
    boolean skill() throws IOException {
      if (st.skills.isEmpty()) return false; c.action(c.myObj); sleep(300);
      int id = st.skills.get(rnd.nextInt(st.skills.size())); st.sysmsg = 0; c.send(buf(10).put((byte) 0x2f).putInt(id).putInt(0).put((byte) 0)); sleep(2500); return true;
    }
    boolean party() throws IOException {
      if (st.inParty && rnd.nextInt(3) == 0) { c.send(buf(1).put((byte) 0x2b)); inc("party.left"); sleep(1000); return true; }
      var p = nearBot(); if (p == null) return false; ByteBuffer b = buf(64).put((byte) 0x29); putString(b, (String) p.getValue()[0]); b.putInt(0); c.send(b);
      return await(() -> st.inParty, 6000);
    }
    boolean walkTo(int x, int y) throws IOException { double d = Math.hypot(c.x - x, c.y - y); if (d < 100) return true; c.move(x, y, HZ); sleep(Math.min(9000, (long) (d * 9) + 400)); return true; } // ~110 units/s run speed
    boolean trade() throws IOException {
      if (st.inTrade) return false; var p = nearBot(); if (p == null) return false;
      walkTo((int) p.getValue()[1] + 40, (int) p.getValue()[2]); walkTo((int) p.getValue()[1] + 40, (int) p.getValue()[2]);
      st.sysmsg = 0; c.send(buf(5).put((byte) 0x15).putInt(p.getKey()));
      if (!await(() -> st.inTrade, 6000)) { inc("trade.no_start." + st.sysmsg); return false; }
      return await(() -> !st.inTrade, 15000) && st.tradeDone == 1;
    }
    /** Both partners: put one random item (or some adena) on the table, then confirm. */
    void tradeSide() {
      try { sleep(300 + rnd.nextInt(700)); int[] it = item(false, true);
        if (it != null) { int cnt = it[1] == 57 ? 1 + rnd.nextInt(Math.max(1, Math.min(it[2], 5000))) : 1 + rnd.nextInt(Math.max(1, Math.min(it[2], 10))); c.send(buf(13).put((byte) 0x16).putInt(0).putInt(it[0]).putInt(cnt)); inc("trade.item_added"); }
        sleep(800 + rnd.nextInt(800)); if (rnd.nextInt(20) == 0) { c.send(buf(5).put((byte) 0x17).putInt(0)); inc("trade.declined"); } else c.send(buf(5).put((byte) 0x17).putInt(1));
      } catch (IOException | NullPointerException e) { inc("trade.side_lost_conn"); } // the bot relogged meanwhile
    }
    boolean store() throws IOException {
      int[] it = item(true, false); if (it == null) return false; move();
      st.sysmsg = 0; c.send(buf(1).put((byte) 0x73)); sleep(300);
      ByteBuffer msg = buf(64).put((byte) 0x77); putString(msg, "sw" + idx); c.send(msg); sleep(200);
      int cnt = 1 + rnd.nextInt(Math.min(it[2], 5)); c.send(buf(21).put((byte) 0x74).putInt(0).putInt(1).putInt(it[0]).putInt(cnt).putInt(1 + rnd.nextInt(100)));
      sleep(1000); if (st.sysmsg == 1296) { inc("store.refused_here"); c.send(buf(1).put((byte) 0x76)); return false; }
      long end = System.currentTimeMillis() + 30000 + rnd.nextInt(60000); while (System.currentTimeMillis() < end && !st.eof) sleep(1000);
      c.send(buf(1).put((byte) 0x76)); sleep(800); return true;
    }
    boolean buyStore() throws IOException {
      List<Integer> l = new ArrayList<>(st.stores); l.removeIf(o -> !st.players.containsKey(o)); if (l.isEmpty()) return false; Collections.sort(l);
      int seller = l.get(rnd.nextInt(l.size())); st.list = null; c.action(seller); sleep(400); c.action(seller);
      if (!await(() -> st.list != null && st.listOp == 0x9b, 12000)) return false;
      ByteBuffer m = st.list; m.getInt(); m.getInt(); m.getInt(); int n = m.getInt(); if (n < 1) return false;
      m.getInt(); int obj = m.getInt(); m.getInt(); int cnt = m.getInt(); m.getShort(); m.getShort(); m.getShort(); m.getInt(); int price = m.getInt();
      c.send(buf(21).put((byte) 0x79).putInt(seller).putInt(1).putInt(obj).putInt(1 + rnd.nextInt(Math.max(1, cnt))).putInt(price)); sleep(800); return true;
    }
    /** Talk to the nearest NPC of the given ids and follow the html link containing the given text. */
    boolean talk(int[] ids, String linkPart) throws IOException {
      int npc = npcOf(ids); if (npc == 0) return false; st.html = null; c.action(npc); sleep(400); c.action(npc);
      if (!await(() -> st.html != null, 25000)) { inc("talk.no_html"); return false; }
      java.util.regex.Matcher mt = java.util.regex.Pattern.compile("bypass (?:-h )?(npc_\\d+_[^\"]*" + linkPart + "[^\"]*)\"").matcher(st.html);
      List<String> links = new ArrayList<>(); while (mt.find()) links.add(mt.group(1)); if (links.isEmpty()) { inc("talk.no_link"); return false; }
      st.list = null; c.bypass(links.get(rnd.nextInt(links.size()))); return true;
    }
    boolean warehouse() throws IOException {
      boolean dep = rnd.nextBoolean(); if (!talk(WAREHOUSE, dep ? "DepositP" : "WithdrawP")) return false;
      if (!await(() -> st.list != null && st.listOp == (dep ? 0x41 : 0x42), 8000)) return false;
      if (dep) { int[] it = item(false, true); if (it == null) return false; int cnt = it[1] == 57 ? 1 + rnd.nextInt(Math.min(it[2], 2000)) : 1 + rnd.nextInt(Math.min(it[2], 10));
        c.send(buf(13).put((byte) 0x31).putInt(1).putInt(it[0]).putInt(cnt)); inc("wh.deposit_stacks"); }
      else { ByteBuffer m = st.list; m.getShort(); m.getInt(); int n = m.getShort(); if (n < 1) return false; int k = rnd.nextInt(n), obj = 0, cnt = 0;
        for (int i = 0; i <= k; i++) { m.getShort(); obj = m.getInt(); m.getInt(); cnt = m.getInt(); m.position(m.position() + 26); } // record size 40
        c.send(buf(13).put((byte) 0x32).putInt(1).putInt(obj).putInt(1 + rnd.nextInt(Math.max(1, Math.min(cnt, 10))))); }
      sleep(800); return true;
    }
    boolean npcBuy() throws IOException {
      if (!talk(MERCHANT, "Buy")) return false; if (!await(() -> st.list != null && st.listOp == 0x11, 8000)) return false;
      ByteBuffer m = st.list; m.getInt(); int listId = m.getInt(); int n = m.getShort(); if (n < 1) return false; m.getShort(); m.getInt(); int itemId = m.getInt();
      c.send(buf(17).put((byte) 0x1f).putInt(listId).putInt(1).putInt(itemId).putInt(1)); sleep(800); return true;
    }
    boolean npcSell() throws IOException {
      int[] it = item(true, false); if (it == null || !talk(MERCHANT, "Sell")) return false; if (!await(() -> st.list != null && st.listOp == 0x10, 8000)) return false;
      c.send(buf(21).put((byte) 0x1e).putInt(0).putInt(1).putInt(it[0]).putInt(it[1]).putInt(1)); sleep(800); return true;
    }
    boolean multisell() throws IOException {
      if (!talk(MULTISELL, "multisell")) return false; if (!await(() -> st.list != null && st.listOp == 0xd0, 8000)) return false;
      ByteBuffer m = st.list; int listId = m.getInt(); m.getInt(); m.getInt(); m.getInt(); int size = m.getInt(); if (size < 1) return false; int entry = m.getInt();
      c.send(buf(13).put((byte) 0xa7).putInt(listId).putInt(entry).putInt(1)); sleep(800); return true;
    }
    boolean dropPickup() throws IOException {
      int[] it = item(true, true); if (it == null) return false; st.lastDrop = 0; final int dc = 1 + rnd.nextInt(Math.min(it[2], 5)); dropCount = dc;
      c.send(buf(21).put((byte) 0x12).putInt(it[0]).putInt(dc).putInt(c.x + 30).putInt(c.y).putInt(c.z));
      if (!await(() -> st.lastDrop != 0, 5000)) return false; int o = st.lastDrop; st.lastPickup = 0; sleep(500 + rnd.nextInt(1500));
      st.sysmsg = 0; c.action(o); if (await(() -> st.lastPickup == o, 8000)) return true; inc("drop.not_picked_up." + st.sysmsg); add("drop.lost_item_" + it[1], dropCount); finding(name + " could not pick up its dropped item " + o + " (item " + it[1] + ", last sysmsg " + st.sysmsg + ", inTrade " + st.inTrade + ")"); return false;
    }
    boolean relog() throws IOException {
      st.closing = true; c.logout(); await(() -> st.eof, 5000); c.close(); c = null; online.decrementAndGet(); sleep(2000 + rnd.nextInt(6000)); connect(); return true;
    }
  }

  // ---------------------------------------------------------------- helpers
  static byte[] readFrame(DataInputStream in) throws IOException {
    int lo = in.readUnsignedByte(), hi = in.readUnsignedByte(); byte[] d = new byte[(lo | hi << 8) - 2]; in.readFully(d); return d;
  }
  static void sendLogin(OutputStream out, NewCrypt crypt, ByteBuffer b) throws IOException {
    int len = b.position(); int size = ((len + 4 + 7) / 8) * 8; byte[] d = Arrays.copyOf(b.array(), size);
    NewCrypt.appendChecksum(d, 0, size); crypt.crypt(d, 0, size);
    byte[] f = new byte[size + 2]; f[0] = (byte) f.length; f[1] = (byte) (f.length >> 8); System.arraycopy(d, 0, f, 2, size); out.write(f); out.flush();
  }
  static ByteBuffer readLogin(DataInputStream in, NewCrypt crypt) throws IOException { byte[] d = readFrame(in); crypt.decrypt(d, 0, d.length); return le(d); }
  static void decXORPass(byte[] d) { ByteBuffer b = le(d); int pos = d.length - 8; int ecx = b.getInt(pos); for (int p = pos - 4; p >= 4; p -= 4) { int edx = b.getInt(p) ^ ecx; ecx -= edx; b.putInt(p, edx); } }
  static byte[] unscramble(byte[] m) {
    m = m.clone(); for (int i = 0; i < 0x40; i++) m[0x40 + i] ^= m[i]; for (int i = 0; i < 4; i++) m[0x0d + i] ^= m[0x34 + i];
    for (int i = 0; i < 0x40; i++) m[i] ^= m[0x40 + i]; for (int i = 0; i < 4; i++) { byte t = m[i]; m[i] = m[0x4d + i]; m[0x4d + i] = t; } return m;
  }
  static ByteBuffer buf(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }
  static ByteBuffer le(byte[] d) { return ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN); }
  static void putString(ByteBuffer b, String s) { for (char ch : s.toCharArray()) b.putChar(ch); b.putChar((char) 0); }
  static String readString(ByteBuffer b) { StringBuilder sb = new StringBuilder(); char ch; while (b.remaining() >= 2 && (ch = b.getChar()) != 0) sb.append(ch); return sb.toString(); }
  static void expect(ByteBuffer r, int op, String name) throws IOException { int o = r.get() & 0xff; if (o != op) throw new IOException(name + " expected, got 0x" + Integer.toHexString(o)); }
}
