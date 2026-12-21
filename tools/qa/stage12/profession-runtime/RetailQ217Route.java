import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.SpawnData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/** Q217 only. Uses native HTML, live world actors, player attacks and native timed kill rewards. */
public final class RetailQ217Route {
    private static final String Q = "Q00217_TestimonyOfTrust";
    private static final int DIAMONDS = 7562, MARK = 2734, HEAL = 1539;
    private static final Duration HUNT_LIMIT = Duration.ofSeconds(100);
    private static final boolean FLOOR_QA = Boolean.getBoolean("retail.q217.allowCrumaFloorQaRelocation");
    private static final List<Integer> DRYADS = List.of(20013, 20019), LIREINS = List.of(20036, 20044);
    private static final List<Integer> ANTS = List.of(20082, 20084, 20086, 20087, 20088);
    private static final List<Integer> STAKATOS = List.of(20157, 20230, 20232, 20234);
    private static final Predicate<Npc> ANY = npc -> true;

    private RetailQ217Route() {}

    private static boolean from(Npc npc, String suffix) {
        if (npc.getSpawn() == null) return false;
        String p = SpawnData.getInstance().getSpawnFile(npc.getSpawn().getNpcSpawnTemplateId());
        return p != null && p.replace('\\', '/').endsWith("/" + suffix);
    }

    private static void item(RetailProfessionNative h, int id, int expected) {
        h.ck(h.count(id) == expected, "item " + id + " expected=" + expected + " actual=" + h.count(id));
    }

    private static Npc chat(RetailProfessionNative h, int npcId, String expected) throws Exception {
        Npc npc = h.nativeNpc(npcId);
        h.prepareNear(npc, "Q217 talk " + npcId);
        h.chat(npc, Q);
        h.page(Q, expected);
        return npc;
    }

    private static void click(RetailProfessionNative h, Npc npc, String event, String expected) throws Exception {
        h.questClick(npc, Q, event);
        h.page(Q, expected);
    }

    /**
     * For repeated hunts prefer nearby real world templates and no reused object during the current sweep.
     * If there are none left, let the same native slot respawn and get a new live actor; do not make a clone.
     */
    private static Npc target(RetailProfessionNative h, List<Integer> ids, Set<Integer> excluded,
                              Predicate<Npc> allowed, String label) throws Exception {
        long end = System.nanoTime() + HUNT_LIMIT.toNanos();
        do {
            List<Npc> live = h.liveNpcs(ids, Set.of()).stream().filter(allowed).toList();
            var fresh = live.stream().filter(n -> !excluded.contains(n.getObjectId())).min(nearest(h.player()));
            if (fresh.isPresent()) return fresh.get();
            if (!live.isEmpty()) {
                for (Npc n : live) excluded.remove(n.getObjectId());
                return live.stream().min(nearest(h.player())).orElseThrow();
            }
            h.ck(!h.player().isDead(), "died waiting native respawn " + label);
            Thread.sleep(250);
        } while (System.nanoTime() < end);
        throw new IllegalStateException("Q217 native hunt no eligible spawn " + label + " ids=" + ids);
    }

    private static Comparator<Npc> nearest(Player p) {
        return Comparator.comparingDouble((Npc n) -> p.calculateDistance3D(n))
            .thenComparingInt(Npc::getId).thenComparingInt(Npc::getObjectId);
    }

    private static void waitKillDispatch() throws InterruptedException {
        // Attackable schedules native ON_ATTACKABLE_KILL after 2500 ms. This is observation, not dispatch.
        Thread.sleep(3000);
    }

    private static void elemental(RetailProfessionNative h, List<Integer> bases, int special, int item,
                                   String label) throws Exception {
        Set<Integer> used = new HashSet<>();
        for (int attempt = 1; attempt <= 40; attempt++) {
            Npc base = target(h, bases, used, n -> from(n, "ElvenTerritory/ElvenStarting.xml"), label);
            used.add(base.getObjectId());
            h.prepareNear(base, "Elven Forest/" + label);
            Set<Integer> before = h.nearbyNpcIds(base, special, 600);
            h.kill(base, label + "/trigger", HEAL);
            waitKillDispatch();
            // The quest creates a fresh visible NPC around this kill on a 33% roll.
            // Requiring the actual object rather than manually calling onKill or injecting a spawn.
            List<Npc> fresh = org.l2jmobius.gameserver.entity.World.getVisibleObjectsInRange(h.player(),
                Npc.class, 600, n -> n.getId() == special && !before.contains(n.getObjectId())
                    && n.isSpawned() && !n.isDead() && n.calculateDistance3D(base) <= 300
                    && n.getInstanceId() == h.player().getInstanceId());
            if (fresh.isEmpty()) {
                h.say("RNG",label + " no observed elemental at attempt=" + attempt);
                continue;
            }
            h.ck(fresh.size() == 1, "Q217 ambiguous native elemental " + label + " count=" + fresh.size());
            Npc element = fresh.getFirst();
            h.say("NATIVE_SPAWN",label + " id=" + element.getId() + " oid=" + element.getObjectId());
            approachLocal(h, element, false, "elemental approach/" + label);
            h.kill(element, label + "/elemental", HEAL);
            h.awaitItem(item, 1);
            return;
        }
        throw new IllegalStateException("Q217 no native " + label + " trigger observed in 40 ordinary kills");
    }

    /** Normal movement when possible; never call a fixture teleport unless an explicit room-QA mode permits it. */
    private static void approachLocal(RetailProfessionNative h, Npc n, boolean insideCruma, String label) throws Exception {
        Player p = h.player();
        if (insideCruma) {
            h.ck(firstFloor(p.getZ()) && firstFloor(n.getZ()), "Cruma transport/floor guard " + label);
        }
        GeoEngine g = GeoEngine.getInstance();
        if (insideCruma && !(g.hasGeo(p.getX(), p.getY()) && g.hasGeo(n.getX(), n.getY()))) {
            h.ck(FLOOR_QA,"Cruma geodata absent: use approved tile or explicitly enable floor QA relocation (no geometry claim)");
            h.say("FLOOR_QA","explicit within-floor fixture relocation after native Mozella entry; " + label);
            h.prepareNear(n,"Q217 Cruma first-floor only " + label);
            return;
        }
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (p.calculateDistance3D(n) > 65 && System.nanoTime() < end) {
            h.ck(!p.isDead() && n.isSpawned() && !n.isDead(), "lost approach actor " + label);
            if (!p.isMoving()) p.moveToLocation(n.getX(), n.getY(), n.getZ(), 42);
            Thread.sleep(160);
        }
        if (p.calculateDistance3D(n) > 65 && insideCruma && FLOOR_QA) {
            h.say("FLOOR_QA","native local approach did not arrive; explicit within-floor placement " + label);
            h.prepareNear(n,"Q217 Cruma first-floor only " + label);
            return;
        }
        h.ck(p.calculateDistance3D(n) <= 65, "native approach did not arrive: " + label);
    }

    private static void gatherSet(RetailProfessionNative h, List<Integer> ids, Predicate<Npc> allowed,
                                  int raw, int cooked, String label) throws Exception {
        Set<Integer> used = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            int before = h.count(raw);
            Npc mob = target(h, ids, used, allowed, label);
            used.add(mob.getObjectId());
            h.kill(mob, label + " " + (i + 1) + "/10", HEAL);
            h.waitFor(() -> h.count(raw) == before + 1 || h.count(cooked) == 1,
                Duration.ofSeconds(8),"native gather " + label + " kill " + (i+1));
            if (i < 9) item(h, raw, i+1);
            else { item(h, raw, 0); item(h, cooked, 1); }
        }
        h.say("LOOT",label + " confirmed 10 native kills -> item " + cooked);
    }

    private static void enterOrExitCruma(RetailProfessionNative h, boolean enter) throws Exception {
        Player p = h.player();
        Npc keeper = h.nativeNpc(enter ? 30483 : 30484);
        h.ck(enter ? !firstFloor(p.getZ()) : firstFloor(p.getZ()),"wrong initial Cruma side");
        if (enter) h.prepareNear(keeper,"Q217 approach Mozella outside");
        else approachLocal(h, keeper, true, "Ponti exit");
        p.setTarget(keeper);
        keeper.onAction(p,true);
        String action = enter ? "Script CrumaTower ENTER" : "npc_" + keeper.getObjectId() + "_teleport OTHER 0";
        h.waitFor(() -> h.has(action),Duration.ofSeconds(6),"native visible Cruma transporter action " + keeper.getId());
        h.click(keeper,action);
        BooleanSupplier arrived = enter ?
            () -> firstFloor(p.getZ()) && p.calculateDistance3D(17728,113968,-11671)<130 :
            () -> !firstFloor(p.getZ()) && p.calculateDistance3D(17253,114232,-3440)<130;
        h.waitFor(arrived, Duration.ofSeconds(8), "native Cruma transport " + keeper.getId());
        if (p.isTeleporting()) p.onTeleported(); // native client arrival acknowledgment, no second teleport
        h.say("TRANSPORT",keeper.getId()+" HTML -> native landing "+p.getX()+","+p.getY()+","+p.getZ());
    }

    private static boolean firstFloor(int z) { return z >= -12350 && z <= -11200; }

    /** Requires a fresh eligible Human first-class actor (Lv37+); caller supplies equipment, not quest state. */
    public static void run(RetailProfessionNative h) throws Exception {
        h.setScope("Q217");
        Player p=h.player();
        int sourceClass=p.getPlayerClass().getId(), initialDiamonds=h.count(DIAMONDS);
        h.say("PHASE","preflight actor="+p.getObjectId()+" level="+p.getLevel()+" class="+sourceClass
            +" race="+p.getRace()+" hierarchy="+p.getPlayerClass().level()+" spawned="+p.isSpawned()+" dead="+p.isDead());
        h.ck(!p.isDead()&&!p.isGM()&&!p.isInvisible()&&sourceClass==1&&p.getLevel()>=37&&p.getLevel()<=55,
             "Q217 needs a living ordinary Warrior Lv37–55");
        h.ck(p.getQuestState(Q)==null&&!p.getVariables().getBoolean("secondClassChange37",false),
            "Q217 and native class-change-37 Diamond flag must be fresh");
        item(h,MARK,0);
        for (int id=2735;id<=2761;id++) item(h,id,0);

        Npc hollint=chat(h,30191,"30191-03");
        click(h,hollint,"30191-04","30191-04a"); h.awaitCond(Q,1);
        item(h,2735,1); item(h,2736,1); item(h,DIAMONDS,initialDiamonds+96);
        h.ck(p.getVariables().getBoolean("secondClassChange37",false),"native Diamond flag not set");

        Npc asterios=chat(h,30154,"30154-01");
        click(h,asterios,"30154-02","30154-02"); click(h,asterios,"30154-03","30154-03");
        h.awaitCond(Q,2); item(h,2735,0); item(h,2745,1);
        elemental(h,DRYADS,27121,2747,"Actea");
        elemental(h,LIREINS,27120,2746,"Luell");
        h.awaitCond(Q,3);
        chat(h,30154,"30154-05"); h.awaitCond(Q,4);
        item(h,2745,0); item(h,2746,0); item(h,2747,0); item(h,2741,1);

        Npc thifiell=chat(h,30358,"30358-01");
        click(h,thifiell,"30358-02","30358-02"); h.awaitCond(Q,5); item(h,2736,0); item(h,2748,1);
        chat(h,30464,"30464-01"); h.awaitCond(Q,6); item(h,2748,0); item(h,2755,1);
        gatherSet(h,List.of(20550),n->from(n,"Giran/DeathPass.xml"),2749,2752,"Guardian Basilisk");
        gatherSet(h,ANTS,n->from(n,"Gludio/Wasteland.xml"),2750,2753,"Wasteland ant");
        gatherSet(h,STAKATOS,n->from(n,"Dion/CrumaMarshlands.xml"),2751,2754,"Marsh Stakato");
        h.awaitCond(Q,7);
        chat(h,30464,"30464-03"); h.awaitCond(Q,8); item(h,2755,0);
        chat(h,30358,"30358-03"); h.awaitCond(Q,9);
        item(h,2752,0); item(h,2753,0); item(h,2754,0); item(h,2740,1);
        chat(h,30191,"30191-05"); h.awaitCond(Q,10); item(h,2740,0); item(h,2741,0); item(h,2739,1);

        Npc seresin=chat(h,30657,"30657-01");
        if (p.getLevel()<38) {
            click(h,seresin,"30657-03","30657-02"); h.awaitCond(Q,11); item(h,2739,1);
            var xp38=ExperienceData.getInstance().getExpForLevel(38);
            Set<Integer> trained=new HashSet<>();
            for(int i=0;p.getLevel()<38&&i<40;i++) {
                Npc mob=target(h,List.of(20270),trained,n->from(n,"Giran/BrekasStronghold.xml"),"Seresin ordinary XP");
                trained.add(mob.getObjectId());
                long before=p.getExp(); h.kill(mob,"ordinary pre-Lv38 native qualification",HEAL);
                h.ck(p.getExp()>before,"normal training gave no EXP (check XP lock/Stage)");
            }
            h.ck(p.getLevel()>=38&&p.getExp()>=xp38,"Lv38 not reached within native training budget; continue legitimate leveling");
            seresin=chat(h,30657,"30657-01");
        } else h.say("GATE","already Lv38+ from regular XP; skipped only negative control, not the Seresin action");
        click(h,seresin,"30657-03","30657-03"); h.awaitCond(Q,12); item(h,2739,0); item(h,2737,1); item(h,2738,1);

        Npc kakai=chat(h,30565,"30565-01");
        click(h,kakai,"30565-02","30565-02"); h.awaitCond(Q,13); item(h,2738,0); item(h,2757,1);
        Npc manakia=chat(h,30515,"30515-01");
        click(h,manakia,"30515-02","30515-02"); h.awaitCond(Q,14); item(h,2757,0);
        Set<Integer> winds=new HashSet<>();
        for(int i=0;h.count(2756)<10&&i<52;i++){
            int old=h.count(2756);
            Npc mob=target(h,List.of(20553),winds,n->from(n,"Giran/HardinsAcademy.xml"),"Windsus");
            winds.add(mob.getObjectId()); h.kill(mob,"Windsus native roll",HEAL); waitKillDispatch();
            h.ck(h.count(2756)==old||h.count(2756)==old+1,"unexpected Windsus item delta");
            h.say("RNG","Windsus roll "+(i+1)+" total="+h.count(2756));
        }
        h.awaitCond(Q,15); item(h,2756,10);
        chat(h,30515,"30515-04"); h.awaitCond(Q,16); item(h,2756,0); item(h,2758,1);
        chat(h,30565,"30565-04"); h.awaitCond(Q,17); item(h,2758,0); item(h,2743,1);

        Npc lockirin=chat(h,30531,"30531-01");
        click(h,lockirin,"30531-02","30531-02"); h.awaitCond(Q,18); item(h,2737,0); item(h,2759,1);
        Npc nikola=chat(h,30621,"30621-01");
        click(h,nikola,"30621-02","30621-02"); h.awaitCond(Q,19); item(h,2759,0); item(h,2760,1);
        enterOrExitCruma(h,true);
        Set<Integer> portas=new HashSet<>();
        for(int i=1;i<=10;i++) {
            Npc porta=target(h,List.of(20213),portas,n->firstFloor(n.getZ())&&from(n,"Others/20_21.xml"),"Cruma Porta");
            portas.add(porta.getObjectId());
            approachLocal(h,porta,true,"Porta " + i + "/10");
            h.kill(porta,"Porta " + i + "/10",HEAL);
            h.awaitItem(2761,i);
        }
        h.awaitCond(Q,20);
        enterOrExitCruma(h,false);

        chat(h,30621,"30621-04"); h.awaitCond(Q,21); item(h,2760,0); item(h,2761,0);
        chat(h,30531,"30531-04"); h.awaitCond(Q,22); item(h,2742,1);
        chat(h,30191,"30191-06"); h.awaitCond(Q,23); item(h,2742,0); item(h,2743,0); item(h,2744,1);
        chat(h,30031,"30031-01"); h.awaitItem(MARK,1);
        h.ck(p.getQuestState(Q)!=null&&p.getQuestState(Q).isCompleted()&&p.getPlayerClass().getId()==sourceClass,
            "Q217 completion / unchanged class not confirmed");
        for (int id=2735;id<=2761;id++) item(h,id,0);
        item(h,DIAMONDS,initialDiamonds+96);
        p.store(false);
        h.say("COMPLETE","mark="+MARK+"x1 diamonds_delta=96 class="+sourceClass+" level="+p.getLevel());
    }
}

