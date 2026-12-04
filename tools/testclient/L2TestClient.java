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
 * Usage: java -cp GameServer.jar:. L2TestClient <host> <account> <password> <charName> [chatBurst]
 */
public class L2TestClient {
  static final byte[] STATIC_BF = {0x6b, 0x60, (byte) 0xcb, 0x5b, (byte) 0x82, (byte) 0xce, (byte) 0x90, (byte) 0xb1, (byte) 0xcc, 0x2b, 0x6c, 0x55, 0x6c, 0x6c, 0x6c, 0x6c};
  static final byte[] GAME_KEY_TAIL = {(byte) 0xc8, 0x27, (byte) 0x93, 0x01, (byte) 0xa1, 0x6c, 0x31, (byte) 0x97};

  public static void main(String[] a) throws Exception {
    String host = a[0], account = a[1], password = a[2], charName = a[3];
    int burst = a.length > 4 ? Integer.parseInt(a[4]) : 0;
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
        cc.putInt(0).putInt(0).putInt(0).putInt(21).putInt(40).putInt(43).putInt(25).putInt(30).putInt(11).putInt(0).putInt(0).putInt(0);
        g.send(cc);
        ByteBuffer res = g.waitFor(0x19, 0x1a);
        if ((res.get(0) & 0xff) == 0x1a) throw new IOException("CharCreateFail reason " + res.getInt());
        // The server sends the new CharSelectInfo before CharCreateOk.
        System.out.println("[game] character " + charName + " created");
      }
      g.send(buf(19).put((byte) 0x0d).putInt(0).putShort((short) 0).putInt(0).putInt(0).putInt(0));
      g.waitFor(0x15);
      g.send(buf(1 + 104).put((byte) 0x03).put(new byte[104]));
      g.waitFor(0x04);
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
      g.send(buf(1).put((byte) 0x09)); // Logout
      try { g.read(); } catch (IOException ignored) {}
      System.out.println("[game] logout (" + (System.currentTimeMillis() - t0) + " ms)");
    }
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
    int lo = in.readUnsignedByte(), hi = in.readUnsignedByte();
    byte[] d = new byte[(lo | hi << 8) - 2]; in.readFully(d); return d;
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
