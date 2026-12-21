import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.regex.Pattern;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.commons.network.buffer.ReadBuffer;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.BypassHandler;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.clientpackets.Action;
import org.l2jmobius.gameserver.network.clientpackets.ClientPacket;
import org.l2jmobius.gameserver.network.clientpackets.MultiSellChoose;
import org.l2jmobius.gameserver.network.clientpackets.UseItem;
import org.l2jmobius.gameserver.network.serverpackets.AbstractHtmlPacket;
import org.l2jmobius.gameserver.network.serverpackets.MultiSellList;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

public final class RetailGatekeeperLive {
    static final Pattern ACTION = Pattern.compile("action=\"bypass(?: -h)? ([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    static Player player;
    static volatile String html = "";
    static volatile boolean multisellReceived = false;

    static void ck(boolean ok, String msg) {
        if (!ok) {
            throw new IllegalStateException(msg);
        }
    }

    static void say(String key, String body) {
        System.out.println("GATEKEEPER_" + key + " " + body);
        System.out.flush();
    }

    static int count(Player p, int itemId) {
        return p.getInventory().getInventoryItemCount(itemId, -1);
    }

    static double dist2d(int x1, int y1, int x2, int y2) {
        return Math.hypot((double) x1 - x2, (double) y1 - y2);
    }

    static boolean await(java.util.function.BooleanSupplier cond, long ms) throws Exception {
        long end = System.nanoTime() + ms * 1_000_000L;
        do {
            if (cond.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < end);
        return cond.getAsBoolean();
    }

    static void bind(Player p) {
        var connection = new Connection<GameClient>(null, null, null, null) {
            @Override public boolean isOpen() { return true; }
            @Override public String getRemoteAddress() { return "127.0.0.1"; }
            @Override public void close() {}
        };
        var client = new GameClient(connection) {
            @Override public void sendPacket(ServerPacket packet) {
                if (packet != null) {
                    packet.runImpl(getPlayer());
                    if (packet instanceof AbstractHtmlPacket h) {
                        html = h.getHtml();
                    }
                    if (packet instanceof MultiSellList) {
                        multisellReceived = true;
                    }
                }
            }
            @Override public void closeNow() {}
        };
        connection.setClient(client);
        client.setAccountName(p.getAccountName());
        client.setPlayer(p);
        client.setConnectionState(ConnectionState.IN_GAME);
        p.setClient(client);
        p.setOnlineStatus(true, false);
    }

    static boolean has(String command) {
        var m = ACTION.matcher(html);
        while (m.find()) {
            if (m.group(1).trim().equals(command)) {
                return true;
            }
        }
        return false;
    }

    static void click(Npc npc, String command) {
        ck(has(command), "missing native HTML action: " + command + " html=" + html.replaceAll("(?s)<[^>]*>", " ").replaceAll("\\s+", " "));
        int origin = player.validateHtmlAction(command);
        ck(origin == 0 || origin == npc.getObjectId(), "action origin mismatch: " + origin + " expected " + npc.getObjectId());
        ck(npc.canInteract(player) && player.getInstanceId() == npc.getInstanceId(), "native interaction gate " + npc.getId());
        html = "";
        if (command.startsWith("npc_" + npc.getObjectId() + "_")) {
            npc.onBypassFeedback(player, command.substring(("npc_" + npc.getObjectId() + "_").length()));
        } else {
            var handler = BypassHandler.getInstance().getHandler(command);
            ck(handler != null, "missing native bypass handler " + command);
            handler.onCommand(command, player, npc);
        }
    }

    static void packet(ClientPacket p, int... args) throws Exception {
        var b = ByteBuffer.allocate(args.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int n : args) {
            b.putInt(n);
        }
        b.flip();
        p.init(player.getClient(), ReadBuffer.of(b));
        ck(p.read(), "native packet read failed " + p.getClass().getSimpleName());
        p.run();
    }

    static Npc nativeNpc(int id) throws Exception {
        long deadline = System.nanoTime() + 6_000_000_000L;
        do {
            var found = new ArrayList<Npc>();
            for (var sp : SpawnTable.getInstance().getSpawns(id)) {
                for (var n : sp.getSpawnedNpcs()) {
                    if (n.isSpawned() && !n.isDead() && World.findObject(n.getObjectId()) == n) {
                        found.add(n);
                    }
                }
            }
            if (!found.isEmpty()) {
                found.sort(Comparator.comparingInt(Npc::getX).thenComparingInt(Npc::getY).thenComparingInt(Npc::getZ));
                return found.getFirst();
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("No live native spawn id=" + id);
    }

    static void prepareNear(Npc n, String phase) throws Exception {
        ck(n.isSpawned() && !n.isDead(), "subject not alive " + n.getId());
        if (player.calculateDistance3D(n) > 140) {
            int xa = n.getX() + 28, ya = n.getY(), za = n.getZ();
            var g = GeoEngine.getInstance();
            if (g.hasGeo(xa, ya)) {
                za = g.getNearestZ(GeoEngine.getGeoX(xa), GeoEngine.getGeoY(ya), za);
            }
            say("RELOCATE", phase + " to=" + xa + "," + ya + "," + za + " npc=" + n.getId());
            player.getAI().setIntentionIdle();
            player.teleToLocation(xa, ya, za, false);
            if (player.isTeleporting()) {
                player.onTeleported();
            }
            Thread.sleep(150);
        }
        ck(player.calculateDistance3D(n) <= 140, "proximity failed " + n.getId());
    }

    static void firstTalk(Npc n) throws Exception {
        prepareNear(n, "npc_action_" + n.getId());
        player.setTarget(n);
        html = "";
        Thread.sleep(650);
        var b = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(n.getObjectId()).putInt(player.getX()).putInt(player.getY()).putInt(player.getZ()).put((byte) 0).flip();
        var p = new Action();
        p.init(player.getClient(), ReadBuffer.of(b));
        ck(p.read(), "Action read failed");
        p.run();
        ck(await(() -> !html.isBlank(), 3000), "native first-talk missing npc=" + n.getId());
    }

    static long sqlItemCount(int charId, int itemId) throws Exception {
        try (var c = DatabaseFactory.getConnection();
             var ps = c.prepareStatement("SELECT COALESCE(SUM(count), 0) FROM items WHERE owner_id=? AND item_id=?")) {
            ps.setInt(1, charId);
            ps.setInt(2, itemId);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static Player relogin(int actorId) throws Exception {
        player.store(false);
        player.setClient(null);
        player.deleteMe();
        Thread.sleep(300);
        player = RetailProfessionNative.reloadPersistedActor(actorId);
        bind(player);
        player.spawnMe(player.getX(), player.getY(), player.getZ());
        Thread.sleep(200);
        return player;
    }

    static boolean awaitStartup() throws InterruptedException {
        for (int i = 0; i < 200 && LoginServerThread.getInstance().getServerName() == null; i++) {
            Thread.sleep(100);
        }
        return LoginServerThread.getInstance().getServerName() != null;
    }

    public static void main(String[] args) {
        try {
            ck(Boolean.getBoolean("retail.saga.isolated"), "isolated only");
            new GameServer();
            ck(awaitStartup(), "GameServer failed to register on LoginServer");

            Npc clarissa = nativeNpc(30080); // Gatekeeper Clarissa (Giran)
            player = Player.create(
                PlayerTemplateData.getInstance().getTemplate(24),
                "gkqa",
                "GatekeeperQA",
                new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false)
            );
            ck(player != null && !player.isGM() && !player.isInvisible() && !player.isNoble(), "ordinary non-GM non-noble actor required");
            int actorId = player.getObjectId();
            var xp = ExperienceData.getInstance();
            player.getStat().setLevel((byte) 45);
            player.setExp(xp.getExpForLevel(45));
            player.addItem(ItemProcessType.REWARD, 57, 100_000, null, false);
            player.addItem(ItemProcessType.REWARD, 7562, 20, null, false);
            player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
            bind(player);
            player.spawnMe(clarissa.getX() + 28, clarissa.getY(), clarissa.getZ());
            Thread.sleep(200);

            say("PHASE", "INIT actorId=" + actorId + " level=" + player.getLevel()
                + " adena=" + player.getAdena() + " diamonds_7562=" + count(player, 7562)
                + " scroll_7117=" + count(player, 7117)
                + " pos=" + player.getX() + "," + player.getY() + "," + player.getZ());

            // 1. Dimensional Diamond Exchange at Gatekeeper Clarissa (NPC 30080, multisell 002)
            firstTalk(clarissa);
            multisellReceived = false;
            click(clarissa, "npc_" + clarissa.getObjectId() + "_multisell 002");
            ck(await(() -> multisellReceived, 3000), "MultiSellList packet not sent for multisell 002");
            var msList = player.getMultiSell();
            ck(msList != null && msList.getListId() == 2, "multisell 002 not open on player");
            int entryId7117 = -1;
            for (var e : msList.getEntries()) {
                for (var prod : e.getProducts()) {
                    if (prod.getItemId() == 7117) {
                        entryId7117 = e.getEntryId();
                        break;
                    }
                }
                if (entryId7117 >= 0) break;
            }
            ck(entryId7117 >= 0, "entry for product 7117 not found in multisell 002");
            Thread.sleep(500);
            packet(new MultiSellChoose(), 2, entryId7117, 1);
            ck(count(player, 7562) == 15, "expected 15 Dimensional Diamonds after exchange, got " + count(player, 7562));
            ck(count(player, 7117) == 1, "expected 1 Scroll of Escape to Talking Island (7117), got " + count(player, 7117));
            say("PHASE", "DIMENSIONAL_DIAMOND_EXCHANGE_OK npc=30080 multisell=002 7562:20->15 7117:0->1");

            // Verify persistence across full relogin after Dimensional Diamond exchange
            relogin(actorId);
            ck(sqlItemCount(actorId, 7562) == 15 && sqlItemCount(actorId, 7117) == 1, "SQL persistence mismatch after diamond exchange");
            ck(count(player, 7562) == 15 && count(player, 7117) == 1, "reloaded inventory mismatch after diamond exchange");
            say("PHASE", "DIMENSIONAL_DIAMOND_RELOGIN_PERSIST_OK sql_7562=15 sql_7117=1 reloaded_7562=" + count(player, 7562) + " reloaded_7117=" + count(player, 7117));

            // 2. Scroll of Escape (item 7117 obtained from Dimensional Diamond exchange)
            int beforeScrollX = player.getX(), beforeScrollY = player.getY(), beforeScrollZ = player.getZ();
            var scrollItem = player.getInventory().getItemByItemId(7117);
            ck(scrollItem != null, "scroll 7117 missing before use");
            packet(new UseItem(), scrollItem.getObjectId(), 0);
            boolean teleportedByScroll = await(() -> {
                if (player.isTeleporting()) {
                    player.onTeleported();
                }
                return dist2d(player.getX(), player.getY(), -84318, 244579) < 5000;
            }, 35_000);
            if (player.isTeleporting()) {
                player.onTeleported();
            }
            ck(teleportedByScroll, "scroll 7117 did not teleport player to Talking Island; pos=" + player.getX() + "," + player.getY() + "," + player.getZ() + " count=" + count(player, 7117));
            ck(count(player, 7117) == 0, "scroll 7117 was not consumed; remaining=" + count(player, 7117));
            double scrollDistFromGiran = dist2d(beforeScrollX, beforeScrollY, player.getX(), player.getY());
            ck(scrollDistFromGiran > 50_000, "scroll teleport distance too small: " + scrollDistFromGiran);
            say("PHASE", "SCROLL_TP_OK item=7117 consumed=true from=" + beforeScrollX + "," + beforeScrollY + "," + beforeScrollZ
                + " to=" + player.getX() + "," + player.getY() + "," + player.getZ()
                + " dist_from_giran=" + Math.round(scrollDistFromGiran));

            // 3. Paid Gatekeeper Teleport (NPC 30006 Roxxy in Talking Island -> The Village of Gludin, 18000 Adena)
            Npc roxxy = nativeNpc(30006);
            firstTalk(roxxy);
            click(roxxy, "npc_" + roxxy.getObjectId() + "_showTeleports");
            String tpBypass = "npc_" + roxxy.getObjectId() + "_teleport NORMAL 0";
            ck(has(tpBypass), "missing paid teleport bypass " + tpBypass);
            ck(html.contains("18000"), "expected 18000 Adena fee in Gatekeeper HTML for level 45 player");
            long adenaBefore = player.getAdena();
            int beforeTpX = player.getX(), beforeTpY = player.getY(), beforeTpZ = player.getZ();
            click(roxxy, tpBypass);
            if (player.isTeleporting()) {
                player.onTeleported();
            }
            Thread.sleep(200);
            long adenaAfter = player.getAdena();
            ck(adenaBefore - adenaAfter == 18_000L, "expected 18000 Adena fee deduction, before=" + adenaBefore + " after=" + adenaAfter);
            double distToGludin = dist2d(player.getX(), player.getY(), -80749, 149834);
            ck(distToGludin < 500, "paid teleport destination mismatch; pos=" + player.getX() + "," + player.getY() + "," + player.getZ() + " distToGludin=" + distToGludin);
            say("PHASE", "PAID_GATEKEEPER_TP_OK npc=30006 dest=Gludin adena=" + adenaBefore + "->" + adenaAfter
                + " fee=" + (adenaBefore - adenaAfter)
                + " from=" + beforeTpX + "," + beforeTpY + "," + beforeTpZ
                + " to=" + player.getX() + "," + player.getY() + "," + player.getZ());

            // Final relogin persistence verification
            relogin(actorId);
            ck(sqlItemCount(actorId, 57) == 82_000L && player.getAdena() == 82_000L, "persisted Adena mismatch: " + player.getAdena());
            ck(sqlItemCount(actorId, 7562) == 15L && count(player, 7562) == 15, "persisted Diamonds mismatch: " + count(player, 7562));
            ck(sqlItemCount(actorId, 7117) == 0L && count(player, 7117) == 0, "persisted Scroll mismatch: " + count(player, 7117));
            ck(dist2d(player.getX(), player.getY(), -80749, 149834) < 500, "persisted Gludin coords mismatch: " + player.getX() + "," + player.getY() + "," + player.getZ());
            say("PASS", "diamond_exchange=PASS scroll_7117=PASS paid_tp_30006_gludin=PASS relogin_persist=PASS adena=82000 diamonds=15 pos="
                + player.getX() + "," + player.getY() + "," + player.getZ());
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
