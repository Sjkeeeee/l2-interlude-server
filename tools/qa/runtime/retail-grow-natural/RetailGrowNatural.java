import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.ai.RetailGrowTrace;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

public final class RetailGrowNatural {
    static int x, y, z, farX, farY, farZ;
    static long windowMillis;
    static Player player;
    static Attackable spawn(int id) throws Exception {
        Spawn s = new Spawn(id);
        s.setXYZ(x, y, z);
        var mob = s.doSpawn(false).asAttackable();
        s.stopRespawn();
        return mob;
    }
    static void preparation(boolean close) {
        player.teleToLocation(close ? x + 36 : farX, close ? y : farY, close ? z : farZ);
        player.onTeleported();
        player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
    }
    static void selectWindow(String name) {
        RetailGrowTrace.window = new RetailGrowTrace.Window(name, System.nanoTime(), x, y, z, player);
        System.out.println("NAT begin=" + name);
    }
    static void observe(Attackable mob, String mode, boolean poly) throws Exception {
        final long end = System.nanoTime() + windowMillis * 1_000_000;
        long nextAttack = 0;
        int previous = 0;
        int swings = 0;
        while (System.nanoTime() < end) {
            if (player.isDead()) throw new IllegalStateException("normal test actor died");
            if (poly) {
                var current = World.getVisibleObjectsInRange(player, Attackable.class, 1200, a ->
                    a.isSpawned() && !a.isDead() && a.getId() >= 21261 && a.getId() <= 21264 &&
                    a.calculateDistance3D(x, y, z) < 1000);
                if (current.size() > 1) throw new IllegalStateException("more than one candidate in polymorph area");
                if (current.isEmpty()) {Thread.sleep(150); continue;}
                mob = current.getFirst();
            }
            if (!mob.isSpawned() || mob.isDead()) throw new IllegalStateException("unexpected target death/despawn");
            if (mob.getId() != previous) {
                System.out.printf("NAT stage=%d obj=%d%n", mob.getId(), mob.getObjectId());
                previous = mob.getId();
            }
            RetailGrowTrace.record("SAMPLE", mob, 0, 0, 0);
            if ((!poly || mob.getId() < 21264) && (mode.equals("physical") || mode.equals("magic")) &&
                System.nanoTime() >= nextAttack && mob.getCurrentHp() > mob.getMaxHp() * 0.15) {
                player.setTarget(mob);
                boolean sight = GeoEngine.getInstance().canSeeTarget(player, mob);
                boolean range = player.calculateDistance3D(mob) <= 75;
                if (sight && range && !player.isCastingNow()) {
                    if (mode.equals("physical")) player.doAttack(mob);
                    else player.useMagic(player.getKnownSkill(1177), false, true);
                    System.out.printf("NAT input=%s number=%d npc=%d obj=%d actor=%d%n",
                        mode, ++swings, mob.getId(), mob.getObjectId(), player.getObjectId());
                    nextAttack = System.nanoTime() + 2_500_000_000L;
                }
            }
            Thread.sleep(250);
        }
        if (poly && previous != 21264) System.out.println("NAT inconclusive=polymorph_not_reached last=" + previous);
        if ((mode.equals("physical") || mode.equals("magic")) && swings == 0) throw new IllegalStateException("no qualifying attack input");
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 7 || !Boolean.getBoolean("retail.grow.isolated")) {
            throw new IllegalArgumentException("isolated only: x y z farX farY seconds repeats");
        }
        x = Integer.parseInt(args[0]); y = Integer.parseInt(args[1]); z = Integer.parseInt(args[2]);
        farX = Integer.parseInt(args[3]); farY = Integer.parseInt(args[4]);
        windowMillis = Integer.parseInt(args[5]) * 1000L;
        int repeats = Integer.parseInt(args[6]);
        if (windowMillis < 120_000L || repeats < 1 || Math.hypot(farX - x, farY - y) < 1500)
            throw new IllegalArgumentException("use >=120s windows, >=1 trials and >=1500 range for far actor");
        new GameServer();
        farZ = z;
        var geo = GeoEngine.getInstance();
        if ("required".equals(System.getProperty("retail.grow.geo", "required"))) {
            if (!geo.hasGeo(x,y) || !geo.hasGeo(x+36,y) || !geo.hasGeo(farX,farY))
                throw new IllegalStateException("geodata absent at measured/approach/far point");
            int spawnZ = geo.getNearestZ(GeoEngine.getGeoX(x), GeoEngine.getGeoY(y), z);
            int peerZ = geo.getNearestZ(GeoEngine.getGeoX(farX), GeoEngine.getGeoY(farY), z);
            if (Math.abs(spawnZ - z) > 250 || Math.abs(peerZ - z) > 250)
                throw new IllegalStateException("no plausible ground in the pinned territory band");
            z = spawnZ;
            farZ = peerZ;
        }
        if (RetailGrowTrace.COHORT.isEmpty() || RetailGrowTrace.COHORT.size() > 8 ||
            RetailGrowTrace.COHORT.stream().anyMatch(id -> id >= 21262 && id <= 21264))
            throw new IllegalArgumentException("pick 1..8 NPCs; 21264 via cohort 21261 only");
        System.out.printf("NAT coordinates=%d,%d,%d far=%d,%d,%d%n",x,y,z,farX,farY,farZ);
        player = Player.create(PlayerTemplateData.getInstance().getTemplate(10), "grow_qa", "GrowNatQA",
            new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
        player.getStat().setLevel((byte) 58);
        player.setOnlineStatus(true, false);
        player.addSkill(SkillData.getInstance().getSkill(1177, 1), false);
        player.spawnMe(farX, farY, farZ);
        try {
            for (int i = 0; i < repeats; i++)
                for (int id : RetailGrowTrace.COHORT)
                    for (String mode : id == 21261 ? new String[]{"physical", "magic"} :
                            new String[]{"far", "near", "physical", "magic"}) {
                        preparation(!mode.equals("far") && !mode.equals("near"));
                        var mob = spawn(id);
                        selectWindow(id + "_" + mode + "_" + i);
                        if (mode.equals("near")) player.moveToLocation(x + 36, y, z, 0);
                        try {observe(mob, mode, id == 21261);}
                        finally {
                            RetailGrowTrace.window = null;
                            if (mob.isSpawned()) mob.deleteMe();
                            if (id == 21261)
                                for (var stage : World.getVisibleObjectsInRange(player, Attackable.class, 1200, a ->
                                        a.getId() >= 21261 && a.getId() <= 21264 && a.calculateDistance3D(x, y, z) < 1000))
                                    stage.deleteMe();
                            player.abortAttack();
                            player.abortCast();
                            player.setTarget(null);
                        }
                    }
            System.out.println("NAT DONE");
        } finally {player.deleteMe();}
        System.exit(0);
    }
}
