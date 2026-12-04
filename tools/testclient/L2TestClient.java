import java.io.*;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.*;
import javax.crypto.Cipher;

import org.l2jmobius.commons.crypt.NewCrypt;

/**
 * Minimal Interlude test client (protocol 746) for the box: login server handshake, game server login,
 * character creation/selection, EnterWorld, then an optional order test that sends N chat packets in one
 * TCP write and checks that the server echoes them back in the same order.
 * Usage: java -cp GameServer.jar:. L2TestClient <host> <account> <password> <charName> [chatBurst | qa:seconds | look:x:y:z | aggro:x:y:z:seconds | script:step|step...]
 * The qa mode needs a GM character (test server only): it teleports to the Queen Ant nest, counts her minions,
 * attacks her for the given time and counts the skills she and her nurses cast (MagicSkillUse packets).
 * The look mode (GM only) teleports to x y z and prints the NPC ids seen there.
 */
public class L2TestClient {
  static final byte[] STATIC_BF = {0x6b, 0x60, (byte) 0xcb, 0x5b, (byte) 0x82, (byte) 0xce, (byte) 0x90, (byte) 0xb1, (byte) 0xcc, 0x2b, 0x6c, 0x55, 0x6c, 0x6c, 0x6c, 0x6c};
  static final byte[] GAME_KEY_TAIL = {(byte) 0xc8, 0x27, (byte) 0x93, 0x01, (byte) 0xa1, 0x6c, 0x31, (byte) 0x97};

  public static void main(String[] a) throws Exception {
    String host = a[0], account = a[1], password = a[2], charName = a[3];
    myName = charName;
    String mode = a.length > 4 ? a[4] : "0";
    int qaSeconds = mode.startsWith("qa:") ? Integer.parseInt(mode.substring(3)) : 0;
    String look = mode.startsWith("look:") ? mode.substring(5).replace(':', ' ') : null;
    String aggro = mode.startsWith("aggro:") ? mode.substring(6).replace(':', ' ') : null;
    String script = mode.startsWith("script:") ? mode.substring(7) : null;
    int burst = (qaSeconds > 0) || (look != null) || (aggro != null) || (script != null) ? 0 : Integer.parseInt(mode);
    long t0 = System.currentTimeMillis();

    // ---------- Login server ----------
    int[] play = new int[2];
    int gamePort;
    int[] login = new int[2];
    try (Socket s = new Socket(host, 2106)) {
      s.setSoTimeout(10000);
      DataInputStream in = new DataInputStream(s.getInputStream());
      OutputStream out = s.getOutputStream();
      byte[] init = readFrame(in);
      new NewCrypt(STATIC_BF).decrypt(init, 0, init.length);
      decXORPass(init);
      ByteBuffer b = le(init);
      if (b.get() != 0) throw new IOException("Init expected");
      int sessionId = b.getInt();
      b.getInt(); // protocol
      byte[] mod = new byte[128]; b.get(mod);
      b.position(b.position() + 16);
      byte[] bfKey = new byte[16]; b.get(bfKey);
      NewCrypt crypt = new NewCrypt(bfKey);

      sendLogin(out, crypt, buf(21).put((byte) 0x07).putInt(sessionId).putInt(0).putInt(0).putInt(0).putInt(0));
      ByteBuffer r = readLogin(in, crypt);
      expect(r, 0x0b, "GGAuth");

      byte[] block = new byte[128];
      byte[] u = account.getBytes(StandardCharsets.US_ASCII), p = password.getBytes(StandardCharsets.US_ASCII);
      System.arraycopy(u, 0, block, 0x5E, Math.min(14, u.length));
      System.arraycopy(p, 0, block, 0x6C, Math.min(16, p.length));
      RSAPublicKey pub = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(new BigInteger(1, unscramble(mod)), BigInteger.valueOf(65537)));
      Cipher c = Cipher.getInstance("RSA/ECB/nopadding");
      c.init(Cipher.ENCRYPT_MODE, pub);
      byte[] enc = c.doFinal(block);
      ByteBuffer auth = buf(1 + 128 + 16).put((byte) 0x00).put(enc, enc.length - 128, 128).putInt(sessionId);
      sendLogin(out, crypt, auth);
      r = readLogin(in, crypt);
      int op = r.get() & 0xff;
      if (op != 0x03) throw new IOException("Login failed, opcode 0x" + Integer.toHexString(op) + (op == 0x01 ? " reason " + r.getInt() : ""));
      login[0] = r.getInt(); login[1] = r.getInt();

      sendLogin(out, crypt, buf(10).put((byte) 0x05).putInt(login[0]).putInt(login[1]).put((byte) 4));
      r = readLogin(in, crypt);
      expect(r, 0x04, "ServerList");
      int count = r.get() & 0xff; r.get();
      int serverId = r.get() & 0xff; r.position(r.position() + 4); gamePort = r.getInt();
      if (count < 1) throw new IOException("No game server registered");

      sendLogin(out, crypt, buf(10).put((byte) 0x02).putInt(login[0]).putInt(login[1]).put((byte) serverId));
      r = readLogin(in, crypt);
      op = r.get() & 0xff;
      if (op != 0x07) throw new IOException("PlayFail opcode 0x" + Integer.toHexString(op));
      play[0] = r.getInt(); play[1] = r.getInt();
    }
    System.out.println("[login] ok, game server port " + gamePort + " (" + (System.currentTimeMillis() - t0) + " ms)");

    // ---------- Game server ----------
    try (Socket s = new Socket(host, gamePort)) {
      s.setSoTimeout(15000);
      s.setTcpNoDelay(true);
      DataInputStream in = new DataInputStream(s.getInputStream());
      OutputStream out = s.getOutputStream();
      Game g = new Game(in, out);
      g.send(buf(5).put((byte) 0x00).putInt(746));
      ByteBuffer r = g.read();
      expect(r, 0x00, "KeyPacket");
      if (r.get() != 1) throw new IOException("Protocol refused");
      byte[] key = new byte[16]; r.get(key, 0, 8); System.arraycopy(GAME_KEY_TAIL, 0, key, 8, 8);
      if (r.getInt() != 0) g.enableCrypt(key);

      ByteBuffer al = buf(256).put((byte) 0x08); putString(al, account); al.putInt(play[1]).putInt(play[0]).putInt(login[0]).putInt(login[1]);
      g.send(al);
      r = g.waitFor(0x13);
      int chars = r.getInt();
      if (chars == 0) {
        g.send(buf(1).put((byte) 0x0e));
        g.waitFor(0x17);
        ByteBuffer cc = buf(256).put((byte) 0x0b); putString(cc, charName);
        int newClass = Integer.getInteger("l2tc.class", 0); // base class of a new character, e.g. 10 = human mystic (race follows from the class)
        int newRace = (newClass < 18) ? 0 : (newClass < 31) ? 1 : (newClass < 44) ? 2 : (newClass < 53) ? 3 : 4;
        cc.putInt(newRace).putInt(0).putInt(newClass).putInt(21).putInt(40).putInt(43).putInt(25).putInt(30).putInt(11).putInt(0).putInt(0).putInt(0);
        g.send(cc);
        ByteBuffer res = g.waitFor(0x19, 0x1a);
        if ((res.get(0) & 0xff) == 0x1a) throw new IOException("CharCreateFail reason " + res.getInt());
        // The server sends the new CharSelectInfo before CharCreateOk.
        System.out.println("[game] character " + charName + " created");
      }
      g.send(buf(19).put((byte) 0x0d).putInt(0).putShort((short) 0).putInt(0).putInt(0).putInt(0));
      g.waitFor(0x15);
      g.send(buf(1 + 104).put((byte) 0x03).put(new byte[104]));
      ByteBuffer ui = g.waitFor(0x04);
      ui.getInt(); ui.getInt(); ui.getInt(); ui.getInt();
      myObjectId = ui.getInt();
      System.out.println("[game] in world (" + (System.currentTimeMillis() - t0) + " ms)");

      if (burst > 0) {
        // N chat packets in one write: the server must execute and echo them in order.
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (int i = 0; i < burst; i++) {
          ByteBuffer say = buf(64).put((byte) 0x38); putString(say, String.format("seq-%04d", i)); say.putInt(0);
          all.write(g.frame(say));
        }
        long ts = System.nanoTime();
        out.write(all.toByteArray()); out.flush();
        List<Integer> got = new ArrayList<>();
        while (got.size() < burst) {
          ByteBuffer m;
          try { m = g.read(); } catch (IOException e) { break; }
          if ((m.get() & 0xff) != 0x4a) continue;
          m.getInt(); m.getInt(); String sender = readString(m); String text = readString(m);
          if (sender.equalsIgnoreCase(charName) && text.startsWith("seq-")) got.add(Integer.parseInt(text.substring(4)));
        }
        int inversions = 0, firstBad = -1;
        for (int i = 1; i < got.size(); i++) if (got.get(i) < got.get(i - 1)) { inversions++; if (firstBad < 0) firstBad = i; }
        System.out.printf("[order] sent %d chat packets in one write, echoed %d in %.0f ms, out of order: %d%s%n", burst, got.size(), (System.nanoTime() - ts) / 1e6, inversions,
          firstBad < 0 ? "" : " (first at position " + firstBad + ": " + got.subList(Math.max(0, firstBad - 3), Math.min(got.size(), firstBad + 3)) + ")");
      }
      if (qaSeconds > 0) queenAntCheck(g, s, qaSeconds, "-21610 181594 -5734");
      if (look != null) queenAntCheck(g, s, 0, look);
      if (aggro != null) aggroCheck(g, s, aggro);
      if (script != null) runScript(g, s, script);
      g.send(buf(1).put((byte) 0x09)); // Logout
      try { g.read(); } catch (IOException ignored) {}
      System.out.println("[game] logout (" + (System.currentTimeMillis() - t0) + " ms)");
    }
  }

  static void adminCommand(Game g, String cmd) throws IOException { // SendBypassBuildCmd, what the client sends for //cmd
    ByteBuffer b = buf(512).put((byte) 0x5b); putString(b, cmd); g.send(b);
  }

  static int myObjectId;

  /** GM only: level 45, teleport to x y z, drop invulnerability for the given seconds and log which monsters attack us and when. */
  static void aggroCheck(Game g, Socket s, String args) throws IOException {
    String[] v = args.split(" ");
    String where = v[0] + " " + v[1] + " " + v[2];
    int seconds = Integer.parseInt(v[3]);
    s.setSoTimeout(500);
    g.send(buf(18).put((byte) 0x04).putInt(myObjectId).putInt(0).putInt(0).putInt(0).put((byte) 0)); // target self
    pause(1500); adminCommand(g, "visible"); adminCommand(g, "res " + myName); // a test character killed in an earlier run comes back first
    pause(1500); adminCommand(g, "set_level 45");
    pause(1500); adminCommand(g, "move_to " + where);
    Map<Integer, Integer> npcs = new HashMap<>();
    Map<Integer, Long> firstHit = new TreeMap<>();
    long appeared = 0, end = Long.MAX_VALUE;
    while (System.currentTimeMillis() < end) {
      ByteBuffer m;
      try { m = g.read(); } catch (java.net.SocketTimeoutException e) { continue; }
      int op = m.get() & 0xff;
      if (System.getenv("L2TC_DEBUG") != null && op == 0x4a) { int p0 = m.position(); m.getInt(); m.getInt(); System.out.println("[aggro] " + readString(m) + ": " + readString(m)); m.position(p0); }
      if (System.getenv("L2TC_DEBUG") != null && op == 0x64) { int p0 = m.position(); System.out.println("[aggro] sysmsg " + m.getInt()); m.position(p0); }
      if (op == 0x28 && appeared == 0) {
        g.send(buf(1).put((byte) 0x30));
        pause(1000); adminCommand(g, "invul"); // invulnerability off: GMs under invul get no aggro
        // A short step ends the login spawn protection (PlayerSpawnProtection), which also blocks aggro.
        int x = Integer.parseInt(v[0]), y = Integer.parseInt(v[1]), z = Integer.parseInt(v[2]);
        g.send(buf(29).put((byte) 0x01).putInt(x + 40).putInt(y).putInt(z).putInt(x).putInt(y).putInt(z).putInt(1));
        appeared = System.currentTimeMillis(); end = appeared + seconds * 1000L;
      } else if (op == 0x16) { int obj = m.getInt(); npcs.put(obj, m.getInt() - 1000000); }
      else if (op == 0x05 && appeared > 0) {
        int attacker = m.getInt(), target = m.getInt();
        if (target == myObjectId && npcs.containsKey(attacker)) firstHit.putIfAbsent(attacker, System.currentTimeMillis() - appeared);
      }
    }
    adminCommand(g, "invul"); pause(1500); adminCommand(g, "heal");
    s.setSoTimeout(15000);
    Map<String, Integer> who = new TreeMap<>();
    for (int obj : firstHit.keySet()) who.merge(String.valueOf(npcs.get(obj)), 1, Integer::sum);
    long first = firstHit.values().stream().min(Long::compare).orElse(-1L);
    System.out.println("[aggro] " + firstHit.size() + " monsters attacked us within " + seconds + " s, first after " + first + " ms, by npc id: " + who);
  }

  static String myName = "";

  /**
   * GM only: runs steps separated by '|' while logging what the server shows: a:cmd (admin command), w:ms (wait),
   * seen:npcId:ms (wait until that npc is visible), act:npcId (click the last seen npc of that id: target, then talk),
   * b:bypass (RequestBypassToServer). Prints teleports, new npc ids, npc deaths, npc skill casts, chat, html and system messages.
   */
  static void runScript(Game g, Socket s, String script) throws IOException {
    s.setSoTimeout(200);
    String[] steps = script.split("\\|");
    Map<Integer, Integer> npcs = new HashMap<>(); // objectId -> npcId
    Map<Integer, int[]> lastById = new HashMap<>(); // npcId -> {objectId, x, y, z}
    Map<String, Integer> casts = new TreeMap<>();
    Map<Integer, Integer> deaths = new TreeMap<>();
    long t0 = System.currentTimeMillis(), nextAt = t0 + 1000;
    int myHits = 0; int watchObj = 0; long castSent = 0; Map<Integer, Integer> items = new HashMap<>(); java.util.Set<Integer> equipped = new java.util.HashSet<>(); Map<Integer, Integer> equippedObj = new HashMap<>();
    int step = 0; int waitNpc = 0; long waitUntil = 0; int[] attackObj = null; long attackUntil = 0, nextAttack = 0;
    while (true) {
      long now = System.currentTimeMillis();
      if (waitNpc != 0 && (lastById.containsKey(waitNpc) || now > waitUntil)) { System.out.println("[script] npc " + waitNpc + (lastById.containsKey(waitNpc) ? " seen" : " NOT seen")); waitNpc = 0; nextAt = now + 500; }
      if (waitNpc == 0 && now >= nextAt) {
        if (step >= steps.length) break;
        String st = steps[step++]; System.out.println("[script] +" + (now - t0) / 1000 + "s " + st);
        if (st.startsWith("a:")) { adminCommand(g, st.substring(2)); nextAt = now + 1200; }
        else if (st.startsWith("w:")) nextAt = now + Long.parseLong(st.substring(2));
        else if (st.startsWith("seen:")) { String[] v = st.split(":"); waitNpc = Integer.parseInt(v[1]); waitUntil = now + Long.parseLong(v[2]); }
        else if (st.startsWith("b:")) { // b:bypass, "{obj:npcId}" is replaced by the object id of the last seen npc with that id
          String bp = st.substring(2); java.util.regex.Matcher om = java.util.regex.Pattern.compile("\\{obj:(\\d+)\\}").matcher(bp);
          while (om.find()) { int[] o = lastById.get(Integer.parseInt(om.group(1))); bp = bp.replace(om.group(), String.valueOf(o == null ? 0 : o[0])); om = java.util.regex.Pattern.compile("\\{obj:(\\d+)\\}").matcher(bp); }
          ByteBuffer b = buf(512).put((byte) 0x21); putString(b, bp); g.send(b); nextAt = now + 1500; }
        else if (st.startsWith("atk:")) { // atk:npcId:seconds, attack requests every 2 s
          String[] v = st.split(":"); int[] o = lastById.get(Integer.parseInt(v[1])); long until = now + Long.parseLong(v[2]) * 1000L;
          if (o == null) System.out.println("[script] npc not seen, cannot attack");
          else { attackObj = o; attackUntil = until; }
          nextAt = until;
        }
        else if (st.startsWith("q:")) { adminCommand(g, st.substring(2)); nextAt = now + 350; } // admin command with a short wait
        else if (st.startsWith("equip:")) { // equip:itemId, uses the inventory object of that item id (ItemList / InventoryUpdate)
          Integer obj = items.get(Integer.parseInt(st.substring(6)));
          if (obj == null) System.out.println("[script] item not in inventory");
          else if (equipped.contains(Integer.parseInt(st.substring(6)))) System.out.println("[script] item already equipped");
          else g.send(buf(9).put((byte) 0x14).putInt(obj).putInt(0));
          nextAt = now + 1000;
        }
        else if (st.equals("tself")) { g.send(buf(18).put((byte) 0x04).putInt(myObjectId).putInt(0).putInt(0).putInt(0).put((byte) 0)); nextAt = now + 800; }
        else if (st.startsWith("tgt:")) { // tgt:npcId, select the last seen npc of that id as target
          int[] o = lastById.get(Integer.parseInt(st.substring(4)));
          if (o == null) System.out.println("[script] npc not seen, cannot target");
          else { g.send(buf(18).put((byte) 0x04).putInt(o[0]).putInt(o[1]).putInt(o[2]).putInt(o[3]).put((byte) 1)); watchObj = o[0]; } // shift click: select without attacking
          nextAt = now + 800;
        }
        else if (st.startsWith("cast:")) { castSent = now; g.send(buf(10).put((byte) 0x2f).putInt(Integer.parseInt(st.substring(5))).putInt(1).put((byte) 0)); nextAt = now + 300; } // RequestMagicSkillUse, ctrl pressed
        else if (st.startsWith("act:")) {
          int[] o = lastById.get(Integer.parseInt(st.substring(4)));
          if (o == null) System.out.println("[script] npc not seen, cannot click");
          else for (int i = 0; i < 2; i++) { g.send(buf(18).put((byte) 0x04).putInt(o[0]).putInt(o[1]).putInt(o[2]).putInt(o[3]).put((byte) 0)); pause(700); }
          nextAt = now + 1500;
        }
      }
      if (attackObj != null && now < attackUntil && now >= nextAttack) { g.send(buf(18).put((byte) 0x0a).putInt(attackObj[0]).putInt(attackObj[1]).putInt(attackObj[2]).putInt(attackObj[3]).put((byte) 0)); nextAttack = now + 2000; }
      ByteBuffer m;
      try { m = g.read(); } catch (java.net.SocketTimeoutException e) { continue; }
      int op = m.get() & 0xff; long rel = (System.currentTimeMillis() - t0) / 1000;
      if (op == 0x28) { int obj = m.getInt(), x = m.getInt(), y = m.getInt(), z = m.getInt(); if (obj == myObjectId) { System.out.println("[tele] +" + rel + "s server placed the character at " + x + " " + y + " " + z); g.send(buf(1).put((byte) 0x30)); } }
      else if (op == 0x16) {
        int obj = m.getInt(), npcId = m.getInt() - 1000000; m.getInt(); int x = m.getInt(), y = m.getInt(), z = m.getInt();
        if (!lastById.containsKey(npcId)) System.out.println("[npc] +" + rel + "s first seen " + npcId + " at " + x + " " + y + " " + z);
        npcs.put(obj, npcId); lastById.put(npcId, new int[] {obj, x, y, z});
      }
      else if (op == 0x06) { int obj = m.getInt(); Integer id = npcs.get(obj); if (id != null) { deaths.merge(id, 1, Integer::sum); System.out.println("[die] +" + rel + "s npc " + id); } else if (obj == myObjectId) System.out.println("[die] +" + rel + "s our character died"); }
      else if (op == 0x48 && m.getInt(1) == myObjectId) { m.getInt(); m.getInt(); int skill = m.getInt(), lvl = m.getInt(), hit = m.getInt(), reuse = m.getInt(); System.out.println("[mycast] +" + rel + "s skill " + skill + " lvl " + lvl + " hitTime " + hit + " ms, reuse " + reuse + " ms (" + (System.currentTimeMillis() - castSent) + " ms after request)"); }
      else if (op == 0x1b || op == 0x27) { // ItemList (h window, h count) / InventoryUpdate (h count): remember object id per item id
        if (op == 0x1b) m.getShort(); int n = m.getShort();
        for (int i = 0; i < n && m.remaining() >= 36; i++) { if (op == 0x27) m.getShort(); m.getShort(); int obj = m.getInt(), itemId = m.getInt(); m.getInt(); m.getShort(); m.getShort(); int eq = m.getShort(); m.getInt(); m.getShort(); m.getShort(); m.getInt(); m.getInt(); items.put(itemId, obj); if (eq != 0) equipped.add(itemId); else if (Integer.valueOf(obj).equals(equippedObj.get(itemId))) equipped.remove(itemId); if (eq != 0) equippedObj.put(itemId, obj); }
      }
      else if (op == 0x0e) { int obj = m.getInt(), n = m.getInt(); for (int i = 0; i < n; i++) { int at = m.getInt(), val = m.getInt(); if (at == 9 && (obj == watchObj || obj == myObjectId)) System.out.println("[hp] +" + rel + "s " + (obj == myObjectId ? "self" : "target") + " HP " + val); } }
      else if (op == 0x48) { int caster = m.getInt(); m.getInt(); int skill = m.getInt(); Integer id = npcs.get(caster); if (id != null) { String k = id + "/" + skill; if (!casts.containsKey(k)) System.out.println("[cast] +" + rel + "s npc " + id + " skill " + skill); casts.merge(k, 1, Integer::sum); } }
      else if (op == 0x4a) { m.getInt(); m.getInt(); System.out.println("[say] +" + rel + "s " + readString(m) + ": " + readString(m)); }
      else if (op == 0x0f) { m.getInt(); String h = readString(m); System.out.println("[html] +" + rel + "s " + h.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim()); }
      else if (op == 0x64) { int id = m.getInt(), n = m.getInt(); StringBuilder pr = new StringBuilder(); for (int i = 0; i < n && m.remaining() >= 8; i++) { int t = m.getInt(); if (t == 0) pr.append(' ').append(readString(m)); else if (t == 1 || t == 4 || t == 5) pr.append(' ').append(m.getInt()); else if (t == 2 || t == 3) { pr.append(' ').append(m.getInt()); } else if (t == 6) pr.append(' ').append(m.getLong()); else break; } System.out.println("[sysmsg] +" + rel + "s " + id + pr); }
      else if (op == 0x05) { if (m.getInt() == myObjectId) myHits++; }
    }
    System.out.println("[script] our attack animations: " + myHits);
    s.setSoTimeout(15000);
    System.out.println("[script] npc skill casts (npc/skill=count): " + casts);
    System.out.println("[script] npc deaths by id: " + deaths);
  }

  static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

  static void queenAntCheck(Game g, Socket s, int seconds, String where) throws IOException {
    s.setSoTimeout(500);
    adminCommand(g, "visible"); adminCommand(g, "res " + myName); // a test character killed in an earlier run comes back first
    try { Thread.sleep(1500); } catch (InterruptedException e) { return; } 
    adminCommand(g, "move_to " + where);
    Map<Integer, Integer> npcs = new HashMap<>(); // objectId -> npcId
    Map<String, Integer> casts = new TreeMap<>();
    int queen = 0, qx = 0, qy = 0, qz = 0, attacks = 0;
    long end = System.currentTimeMillis() + 5000L, nextAttack = 0, attackEnd = 0;
    boolean teleported = false;
    while (true) {
      long now = System.currentTimeMillis();
      if (attackEnd == 0 && now > end) {
        Map<Integer, Integer> count = new TreeMap<>();
        for (int id : npcs.values()) count.merge(id, 1, Integer::sum);
        System.out.println("[qa] npcs seen by id: " + count + (queen == 0 ? " (queen not seen)" : ""));
        if ((queen == 0) || (seconds == 0)) return;
        attackEnd = now + seconds * 1000L;
      }
      if (attackEnd > 0) {
        if (now > attackEnd) break;
        if (now > nextAttack) {
          ByteBuffer ar = buf(18).put((byte) 0x0a).putInt(queen).putInt(qx).putInt(qy).putInt(qz).put((byte) 0);
          g.send(ar); attacks++; nextAttack = now + 2000;
        }
      }
      ByteBuffer m;
      try { m = g.read(); } catch (java.net.SocketTimeoutException e) { continue; }
      int op = m.get() & 0xff;
      if (System.getenv("L2TC_DEBUG") != null) {
        String extra = "";
        if (op == 0x4a) { int p0 = m.position(); m.getInt(); m.getInt(); extra = readString(m) + ": " + readString(m); m.position(p0); }
        if (op == 0x64) { int p0 = m.position(); extra = "sysmsg " + m.getInt(); m.position(p0); }
        System.out.println("[qa] op 0x" + Integer.toHexString(op) + " len " + m.remaining() + " " + extra);
      }
      if (op == 0x28 && !teleported) { int tobj = m.getInt(), tx = m.getInt(), ty = m.getInt(), tz = m.getInt(); m.position(1); System.out.println("[tele] server placed the character at " + tx + " " + ty + " " + tz); teleported = true; g.send(buf(1).put((byte) 0x30)); } // TeleportToLocation -> Appearing
      else if (op == 0x16) {
        int obj = m.getInt(), npcId = m.getInt() - 1000000; m.getInt(); int x = m.getInt(), y = m.getInt(), z = m.getInt();
        npcs.put(obj, npcId);
        if (npcId == 29001) { queen = obj; qx = x; qy = y; qz = z; }
      } else if (op == 0x48) {
        int caster = m.getInt(); m.getInt(); int skill = m.getInt();
        Integer id = npcs.get(caster);
        if (id != null && (id == 29001 || id == 29003)) casts.merge((id == 29001 ? "queen " : "nurse ") + skill, 1, Integer::sum);
      }
    }
    s.setSoTimeout(15000);
    System.out.println("[qa] attacked the queen for " + seconds + " s (" + attacks + " attack requests), skills cast: " + casts);
  }

  static class Game {
    final DataInputStream in; final OutputStream out; byte[] inKey, outKey;
    Game(DataInputStream in, OutputStream out) { this.in = in; this.out = out; }
    void enableCrypt(byte[] key) { inKey = key.clone(); outKey = key.clone(); }
    byte[] frame(ByteBuffer b) {
      byte[] d = Arrays.copyOf(b.array(), b.position());
      if (outKey != null) { int t = 0; for (int i = 0; i < d.length; i++) { int x = d[i] & 0xff; t = x ^ (outKey[i & 15] & 0xff) ^ t; d[i] = (byte) t; } shift(outKey, d.length); }
      byte[] f = new byte[d.length + 2]; f[0] = (byte) f.length; f[1] = (byte) (f.length >> 8); System.arraycopy(d, 0, f, 2, d.length); return f;
    }
    void send(ByteBuffer b) throws IOException { out.write(frame(b)); out.flush(); }
    ByteBuffer read() throws IOException {
      byte[] d = readFrame(in);
      if (inKey != null) { int t = 0; for (int i = 0; i < d.length; i++) { int x = d[i] & 0xff; d[i] = (byte) (x ^ (inKey[i & 15] & 0xff) ^ t); t = x; } shift(inKey, d.length); }
      return le(d);
    }
    ByteBuffer waitFor(int... ops) throws IOException {
      while (true) { ByteBuffer r = read(); int op = r.get() & 0xff; for (int o : ops) if (o == op) return r; }
    }
    static void shift(byte[] k, int n) { int o = (k[8] & 0xff) | (k[9] & 0xff) << 8 | (k[10] & 0xff) << 16 | (k[11] & 0xff) << 24; o += n; k[8] = (byte) o; k[9] = (byte) (o >> 8); k[10] = (byte) (o >> 16); k[11] = (byte) (o >> 24); }
  }

  static byte[] readFrame(DataInputStream in) throws IOException {
    // A read timeout may only interrupt before the first byte; once a frame has started it is read to the end (else the stream desyncs).
    int lo = in.readUnsignedByte(), hi = -1;
    while (hi < 0) { try { hi = in.readUnsignedByte(); } catch (java.net.SocketTimeoutException e) { } }
    byte[] d = new byte[(lo | hi << 8) - 2]; int off = 0;
    while (off < d.length) { try { int n = in.read(d, off, d.length - off); if (n < 0) throw new java.io.EOFException(); off += n; } catch (java.net.SocketTimeoutException e) { } }
    return d;
  }
  static void sendLogin(OutputStream out, NewCrypt crypt, ByteBuffer b) throws IOException {
    int len = b.position(); int size = ((len + 4 + 7) / 8) * 8;
    byte[] d = Arrays.copyOf(b.array(), size);
    NewCrypt.appendChecksum(d, 0, size);
    crypt.crypt(d, 0, size);
    byte[] f = new byte[size + 2]; f[0] = (byte) f.length; f[1] = (byte) (f.length >> 8); System.arraycopy(d, 0, f, 2, size);
    out.write(f); out.flush();
  }
  static ByteBuffer readLogin(DataInputStream in, NewCrypt crypt) throws IOException { byte[] d = readFrame(in); crypt.decrypt(d, 0, d.length); return le(d); }
  static void decXORPass(byte[] d) {
    ByteBuffer b = le(d); int pos = d.length - 8; int ecx = b.getInt(pos);
    for (int p = pos - 4; p >= 4; p -= 4) { int edx = b.getInt(p) ^ ecx; ecx -= edx; b.putInt(p, edx); }
  }
  static byte[] unscramble(byte[] m) {
    m = m.clone();
    for (int i = 0; i < 0x40; i++) m[0x40 + i] ^= m[i];
    for (int i = 0; i < 4; i++) m[0x0d + i] ^= m[0x34 + i];
    for (int i = 0; i < 0x40; i++) m[i] ^= m[0x40 + i];
    for (int i = 0; i < 4; i++) { byte t = m[i]; m[i] = m[0x4d + i]; m[0x4d + i] = t; }
    return m;
  }
  static ByteBuffer buf(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }
  static ByteBuffer le(byte[] d) { return ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN); }
  static void putString(ByteBuffer b, String s) { for (char ch : s.toCharArray()) b.putChar(ch); b.putChar((char) 0); }
  static String readString(ByteBuffer b) { StringBuilder sb = new StringBuilder(); char ch; while ((ch = b.getChar()) != 0) sb.append(ch); return sb.toString(); }
  static void expect(ByteBuffer r, int op, String name) throws IOException { int o = r.get() & 0xff; if (o != op) throw new IOException(name + " expected, got 0x" + Integer.toHexString(o)); }
}
