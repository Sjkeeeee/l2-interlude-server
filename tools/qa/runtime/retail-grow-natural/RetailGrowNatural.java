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
    static final boolean FOCUS_OL = "ol_mahum".equals(System.getProperty("retail.grow.focus"));
    static int actorX, actorY, actorZ;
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
        actor.spawnMe(FOCUS_OL ? actorX : px, FOCUS_OL ? actorY : py, FOCUS_OL ? actorZ : pz);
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
    // Exact OutlawForest.xml oren31_2217_01 polygon containing native 21261.
    static boolean insideOl(int px, int py) {
        int[][] vertices = {{89692,-19820},{90856,-20476},{91644,-18468},{90920,-18228}};
        long sign = 0;
        for (int i=0; i<vertices.length; i++) {
            int[] a=vertices[i], b=vertices[(i+1)%vertices.length];
            long cross=(long)(b[0]-a[0])*(py-a[1])-(long)(b[1]-a[1])*(px-a[0]);
            if (cross==0) continue;
            if (sign!=0 && Long.signum(cross)!=sign) return false;
            sign=Long.signum(cross);
        }
        return true;
    }

    static boolean chooseOlGround(GeoEngine geo) {
        if (!insideOl(x,y) || z < -2124 || z > -1824 || !geo.hasGeo(x,y)) return false;
        int ground=geo.getNearestZ(GeoEngine.getGeoX(x),GeoEngine.getGeoY(y),z);
        if (ground < -2124 || ground > -1824) return false;
        for (int[] offset : new int[][]{{140,0},{-140,0},{0,140},{0,-140},{120,120},{-120,-120}}) {
            int px=x+offset[0], py=y+offset[1];
            if (!insideOl(px,py) || !geo.hasGeo(px,py)) continue;
            int pz=geo.getNearestZ(GeoEngine.getGeoX(px),GeoEngine.getGeoY(py),ground);
            if (pz < -2124 || pz > -1824 || Math.abs(pz-ground)>48) continue;
            if (!geo.canSeeTarget(px,py,pz,x,y,ground,0) ||
                !geo.canMoveToTarget(px,py,pz,x,y,ground,0)) continue;
            z=ground; actorX=px; actorY=py; actorZ=pz;
            return true;
        }
        return false;
    }

    static boolean olStage(Attackable a) {
        return a.getId()>=21261 && a.getId()<=21264 &&
            a.calculateDistance3D(x,y,z)<1500;
    }

    static String observeOl(Attackable initial) throws Exception {
        long start=System.nanoTime();
        long oidStart=start;
        int lastOid=0;
        int lastStage=0;
        boolean actualHit=false;
        long lastCommand=0;
        while ((System.nanoTime()-start)/1_000_000 < windowMillis) {
            long now=System.nanoTime();
            long ms=(now-start)/1_000_000;
            if (player.isDead()) return "actor_died";
            if (player.getCurrentHp()<=player.getMaxHp()*0.40) return "safety_cutoff_no_retreat_claim";
            var found=World.getVisibleObjects().stream().filter(o -> o instanceof Attackable)
                .map(o -> (Attackable)o).filter(a -> a.isSpawned() && !a.isDead() && olStage(a)).toList();
            if (found.size()>1) return "ambiguous_polymorph";
            if (found.isEmpty()) {
                if (!actualHit && ms>=15_000) return "no_confirmed_hit_initial";
                if (now-oidStart>15_000_000_000L) return "subject_disappeared";
                Thread.sleep(100);
                continue;
            }
            Attackable mob=found.getFirst();
            int oid=mob.getObjectId();
            if (oid!=lastOid) {
                if (lastStage==0 && oid!=initial.getObjectId() ||
                    lastStage!=0 && mob.getId()!=lastStage+1) return "unexpected_stage_sequence";
                lastOid=oid;
                lastStage=mob.getId();
                oidStart=now;
                lastCommand=0;
                System.out.printf("NAT stage=%d obj=%d stage_ms=%d%n",lastStage,oid,ms);
            }
            RetailGrowTrace.record("SAMPLE",mob,0,0,0);
            actualHit |= RetailGrowTrace.focusTotalHits()>0;
            if (!actualHit && ms>=15_000) return "no_confirmed_hit_initial";
            long phaseMs=(now-oidStart)/1_000_000;
            if (lastStage==21264) {
                if (lastCommand==0) {
                    player.getAI().setIntentionIdle();
                    player.abortAttack();
                    player.setTarget(null);
                    lastCommand=now;
                }
                // Do not attack final form or claim retreat; record 3 seconds of final-form state.
                if (phaseMs>=3_000) return actualHit ? "native_transform_21264" : "transformed_without_attributed_hit";
            } else {
                if (lastStage>21261 && RetailGrowTrace.focusHits(oid)==0 && phaseMs>=15_000)
                    return "no_confirmed_hit_stage_"+lastStage;
                if (mob.getCurrentHp()<=mob.getMaxHp()*0.08) return "subject_low_hp_before_transform";
                if (lastCommand==0 || now-lastCommand>=2_500_000_000L &&
                    !player.getAI().getIntention().name().equals("ATTACK")) {
                    player.setTarget(mob);
                    player.getAI().setIntentionAttack(mob);
                    lastCommand=now;
                    System.out.printf(java.util.Locale.ROOT,
                        "NAT chase=native_player_ai ms=%d npc=%d obj=%d actor=%d dist=%.1f los=%b actor_mp=%.3f npc_mp=%.3f%n",
                        ms,lastStage,oid,player.getObjectId(),player.calculateDistance3D(mob),
                        GeoEngine.getInstance().canSeeTarget(player,mob),player.getCurrentMp(),mob.getCurrentMp());
                }
            }
            Thread.sleep(100);
        }
        return actualHit ? "polymorph_not_reached" : "no_confirmed_hit_initial";
    }

    static void runOlFocus(GeoEngine geo) throws Exception {
        if (!RetailGrowTrace.COHORT.equals(java.util.List.of(21261)) ||
            !"required".equals(System.getProperty("retail.grow.geo","required")))
            throw new IllegalArgumentException("Ol focus requires exactly cohort 21261 and real geodata");
        String name="21261_physical_0";
        if (!chooseOlGround(geo)) {
            System.out.println("NAT begin="+name);
            System.out.printf("NAT terminal=outlaw_ground_or_path_invalid window=%s duration_ms=0 planned_ms=%d actor=0%n",name,windowMillis);
            return;
        }
        System.out.printf("NAT focus=ol_mahum zone=oren31_2217_01 spawn=%d,%d,%d initial_actor=%d,%d,%d prep=ground_validated_prepositioned_chase%n",
            x,y,z,actorX,actorY,actorZ);
        player=prepareActor(1,"physical");
        player.setRunning();
        var initial=spawn(21261);
        selectWindow(name);
        String reason="fixture_error";
        try {
            reason=observeOl(initial);
        } finally {
            long duration=(System.nanoTime()-RetailGrowTrace.window.start())/1_000_000;
            RetailGrowTrace.window=null;
            System.out.printf(java.util.Locale.ROOT,
                "NAT terminal=%s window=%s duration_ms=%d planned_ms=%d actor_hp=%.2f actor_max_hp=%d actor=%d real_hits=%d%n",
                reason,name,duration,windowMillis,player.getCurrentHp(),player.getMaxHp(),player.getObjectId(),RetailGrowTrace.focusTotalHits());
            player.getAI().setIntentionIdle();
            player.abortAttack();
            player.setTarget(null);
            for (var o:World.getVisibleObjects())
                if (o instanceof Attackable a && olStage(a)) a.deleteMe();
            player.deleteMe();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 7 || !Boolean.getBoolean("retail.grow.isolated")) {
            throw new IllegalArgumentException("isolated only: x y z farX farY seconds repeats");
        }
        x = Integer.parseInt(args[0]); y = Integer.parseInt(args[1]); z = Integer.parseInt(args[2]);
        farX = Integer.parseInt(args[3]); farY = Integer.parseInt(args[4]);
        windowMillis = Integer.parseInt(args[5]) * 1000L;
        int repeats = Integer.parseInt(args[6]);
        if (windowMillis < 120_000L || repeats < 1 || (!FOCUS_OL && Math.hypot(farX - x, farY - y) < 1500))
            throw new IllegalArgumentException("use >=120s windows, >=1 trials and >=1500 range for far actor");
        new GameServer();
        farZ = z;
        var geo = GeoEngine.getInstance();
        if (FOCUS_OL) {
            runOlFocus(geo);
            System.out.println("NAT DONE");
            System.exit(0);
            return;
        }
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
