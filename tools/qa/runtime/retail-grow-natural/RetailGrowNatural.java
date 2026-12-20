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
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;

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
    static Player prepareActor(int serial, String mode) {
        String name = "GrowNatQA" + serial;
        Player actor = Player.create(PlayerTemplateData.getInstance().getTemplate(10), "grow_qa", name,
            new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
        actor.getStat().setLevel((byte) 58);
        actor.setOnlineStatus(true, false);
        actor.addSkill(SkillData.getInstance().getSkill(1177, 1), false);
        // Current unenchanted Stage D defensive kit; keep weapon empty for controlled low-damage input.
        for (int id : new int[]{352,2378,2411,2425,2449,2493,913,850,850,881,881}) {
            var item = actor.addItem(ItemProcessType.REWARD, id, 1, null, false);
            if (item == null) throw new IllegalStateException("Stage D kit item missing: " + id);
            actor.useEquippableItem(item, false);
            if (!item.isEquipped()) throw new IllegalStateException("Stage D kit equip failed: " + id);
        }
        int px = mode.equals("physical") ? x+36 : mode.equals("magic") ? x+320 : farX;
        int py = mode.equals("physical") || mode.equals("magic") ? y : farY;
        var geo = GeoEngine.getInstance();
        int pz = geo.hasGeo(px,py) ? geo.getNearestZ(GeoEngine.getGeoX(px),GeoEngine.getGeoY(py),z) :
            (mode.equals("physical") || mode.equals("magic") ? z : farZ);
        actor.setCurrentHpMp(actor.getMaxHp(), actor.getMaxMp());
        actor.spawnMe(px, py, pz);
        return actor;
    }
    static void selectWindow(String name) {
        RetailGrowTrace.window = new RetailGrowTrace.Window(name, System.nanoTime(), x, y, z, player);
        System.out.println("NAT begin=" + name);
    }
    static String observe(Attackable mob, String mode, boolean poly) throws Exception {
        final long start = System.nanoTime();
        final long end = start + windowMillis * 1_000_000;
        boolean arrived = false, inActiveRegion = false;
        int nextNearRetry = 0;
        long nextChase = 0;
        var geo = GeoEngine.getInstance();
        long nextAttack = 0;
        int previous = 0;
        int swings = 0;
        while (System.nanoTime() < end) {
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (player.isDead()) return "actor_died";
            if (player.getCurrentHp() <= player.getMaxHp() * 0.40) return "safety_cutoff";
            var region = mob.getWorldRegion();
            inActiveRegion |= region != null && region.isAIActive();
            if (mode.equals("far") && ms >= 10_000 && !inActiveRegion) return "region_not_active";
            if (mode.equals("near")) {
                arrived |= mob.calculateDistance3D(player) <= 800 && geo.canSeeTarget(mob, player);
                if (!arrived && ms >= 25_000) return "approach_not_arrived";
                if (!arrived && ms >= nextNearRetry && !player.isMoving()) {
                    if (!geo.canMoveToTarget(player.getX(), player.getY(), player.getZ(), x+36, y, z, player.getInstanceId()))
                        return "approach_geodata_blocked";
                    player.moveToLocation(x+36, y, z, 0);
                    nextNearRetry = (int)ms + 3_000;
                }
            }
            if (poly) {
                var current = World.getVisibleObjectsInRange(player, Attackable.class, 1200, a ->
                    a.isSpawned() && !a.isDead() && a.getId() >= 21261 && a.getId() <= 21264 &&
                    a.calculateDistance3D(x, y, z) < 1000);
                if (current.size() > 1) return "ambiguous_polymorph";
                if (current.isEmpty()) {Thread.sleep(150); continue;}
                mob = current.getFirst();
            }
            if (!mob.isSpawned() || mob.isDead()) return "subject_dead_or_despawned";
            if (mob.getId() != previous) {
                System.out.printf("NAT stage=%d obj=%d%n", mob.getId(), mob.getObjectId());
                previous = mob.getId();
            }
            RetailGrowTrace.record("SAMPLE", mob, 0, 0, 0);
            if ((!poly || mob.getId() < 21264) && (mode.equals("physical") || mode.equals("magic")) &&
                System.nanoTime() >= nextAttack && mob.getCurrentHp() > mob.getMaxHp() * 0.15) {
                player.setTarget(mob);
                boolean sight = GeoEngine.getInstance().canSeeTarget(player, mob);
                boolean range = player.calculateDistance3D(mob) <= (mode.equals("magic") ? 500 : 75);
                if ((!range || !sight) && !player.isMoving() && ms >= nextChase &&
                    geo.canMoveToTarget(player.getX(), player.getY(), player.getZ(),
                        mob.getX(), mob.getY(), mob.getZ(), player.getInstanceId())) {
                    player.moveToLocation(mob.getX(), mob.getY(), mob.getZ(), mode.equals("physical") ? 30 : 280);
                    nextChase = ms + 2_500;
                }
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
        if (poly && previous != 21264) return "polymorph_not_reached";
        if ((mode.equals("physical") || mode.equals("magic")) && swings == 0) return "no_attack_input";
        return "elapsed";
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
        int serial = 0;
        for (int i = 0; i < repeats; i++)
            for (int id : RetailGrowTrace.COHORT)
                for (String mode : id == 21261 ? new String[]{"physical", "magic"} :
                        new String[]{"far", "near", "physical", "magic"}) {
                    String name = id + "_" + mode + "_" + i;
                    player = prepareActor(++serial, mode);
                    var mob = spawn(id);
                    selectWindow(name);
                    String reason = "fixture_error";
                    try {
                        reason = observe(mob, mode, id == 21261);
                    } finally {
                        long duration = (System.nanoTime() - RetailGrowTrace.window.start()) / 1_000_000;
                        RetailGrowTrace.window = null;
                        System.out.printf(java.util.Locale.ROOT,
                            "NAT terminal=%s window=%s duration_ms=%d planned_ms=%d actor_hp=%.2f actor_max_hp=%d actor=%d%n",
                            reason, name, duration, windowMillis, player.getCurrentHp(), player.getMaxHp(), player.getObjectId());
                        player.abortAttack();
                        player.abortCast();
                        player.setTarget(null);
                        if (mob.isSpawned()) mob.deleteMe();
                        if (id == 21261)
                            for (var stage : World.getVisibleObjectsInRange(player, Attackable.class, 1400, a ->
                                    a.getId() >= 21261 && a.getId() <= 21264 && a.calculateDistance3D(x, y, z) < 1200))
                                stage.deleteMe();
                        player.deleteMe();
                    }
                }
        System.out.println("NAT DONE");
        System.exit(0);
    }
}
