import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;

public final class Stage124Batch4B {
    private static final int SWORD_B = 79;   // Damascus Sword
    private static final int STAFF_B = 7722; // Sword of Valhalla

    public static void runShamanOnly() throws Exception {
        var shaman = Stage124Util.createActor(PlayerClass.ORC_SHAMAN, "QaShaman124", 40, STAFF_B);
        shaman.player().addItem(ItemProcessType.REWARD, 1341, 1200, null, false);
        runQ232(shaman);
        runQ233(shaman);
    }

    public static void runAll() throws Exception {
        // 1. Orc Raider: Q220, Q223
        var raider = Stage124Util.createActor(PlayerClass.ORC_RAIDER, "QaRaider124", 40, SWORD_B);
        runQ220(raider);
        runQ223(raider);

        // 2. Orc Shaman: Q232, Q233
        var shaman = Stage124Util.createActor(PlayerClass.ORC_SHAMAN, "QaShaman124", 40, STAFF_B);
        shaman.player().addItem(ItemProcessType.REWARD, 1341, 1200, null, false); // Bone Arrows for Q232 Tantus
        runQ232(shaman);
        runQ233(shaman);
    }

    public static void runQ220(RetailProfessionNative h) throws Exception {
        final String Q = "Q00220_TestimonyOfGlory";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30514, Q, "30514-05.htm"); // Vokian -> cond 1
        Stage124Util.huntItem(h, 3205, 10, SWORD_B, 20563); // Manashen Gargoyle -> 10 Shards
        Stage124Util.huntItem(h, 3206, 10, SWORD_B, 20192); // Tyrant -> 10 Talons
        Stage124Util.huntItem(h, 3207, 10, SWORD_B, 20550); // Guardian Basilisk -> 10 Fangs
        h.awaitCond(Q, 2);
        Stage124Util.talk(h, 30514, Q); // Vokian -> cond 3
        Stage124Util.talkClick(h, 30642, Q, "30642-03.htm"); // Chianta -> cond 4
        // 5 Scepters:
        // 1) Breka (Manakia 30515 -> Voltar 30615 -> kill Pashika 27080 & Vultus 27081 -> Voltar)
        Stage124Util.talkClick(h, 30515, Q, "30515-02.htm");
        Stage124Util.talkClick(h, 30615, Q, "30615-04.htm");
        Stage124Util.huntItem(h, 3221, 1, SWORD_B, 27080); // Pashika Head
        Stage124Util.huntItem(h, 3222, 1, SWORD_B, 27081); // Vultus Head
        Stage124Util.talk(h, 30615, Q); // -> Scepter of Breka
        // 2) Enku (Manakia 30515 -> Kepra 30616 -> kill 4x Enku Orc Overlord 27082 -> Kepra)
        Stage124Util.talkClick(h, 30515, Q, "30515-05.htm");
        Stage124Util.talkClick(h, 30616, Q, "30616-05.htm");
        Stage124Util.huntItem(h, 3224, 4, SWORD_B, 27082); // 4x Enku Overlord Head
        Stage124Util.talk(h, 30616, Q); // -> Scepter of Enku
        // 3) Vuku (Kasman 30501 -> Driko 30619 -> 30 Stakato Drone Husks -> Driko)
        Stage124Util.talkClick(h, 30501, Q, "30501-02.htm");
        Stage124Util.talkClick(h, 30619, Q, "30619-03.htm");
        Stage124Util.huntItem(h, 3234, 30, SWORD_B, 20234); // Marsh Stakato Drone -> 30 Husks
        Stage124Util.talk(h, 30619, Q); // -> Scepter of Vuku
        // 4) Turek (Kasman 30501 -> Burai 30617 -> kill 2x Makum Bugbear Thug 27083 -> Burai)
        Stage124Util.talkClick(h, 30501, Q, "30501-05.htm");
        Stage124Util.talkClick(h, 30617, Q, "30617-04.htm");
        Stage124Util.huntItem(h, 3226, 2, SWORD_B, 27083); // 2x Makum Bugbear Head
        Stage124Util.talk(h, 30617, Q); // -> Scepter of Turek
        // 5) Tunath (Kasman 30501 -> Harak 30618 -> Scepter of Tunath + cond 5)
        Stage124Util.talkClick(h, 30501, Q, "30501-08.htm");
        Stage124Util.talkClick(h, 30618, Q, "30618-03.htm");
        h.awaitCond(Q, 5);
        Stage124Util.talkClick(h, 30642, Q, "30642-07.htm"); // Chianta (lv>=38) -> cond 6
        Stage124Util.huntItem(h, 3219, 20, SWORD_B, 20583, 20584, 20585, 20586, 20587, 20588); // Timak Orc Head x20
        Stage124Util.huntItem(h, 3218, 20, SWORD_B, 20601, 20602); // Tamlin Orc Skull x20
        h.awaitCond(Q, 7);
        Stage124Util.talk(h, 30642, Q); // Chianta -> cond 8 + Scepter Box
        Stage124Util.talkClick(h, 30571, Q, "30571-03.htm"); // Tanapi -> cond 9
        // Kill Ragna Orc Overlord/Seer (20778/20779) until Revenant of Tantos Chief (27086) spawns, kill it -> cond 10
        while (h.cond(Q) < 10) {
            Npc rev = Stage124Util.findNearestMob(h, java.util.List.of(27086), java.util.Set.of());
            if (rev != null) {
                Stage124Util.killMob(h, rev, "q220_revenant", SWORD_B);
            } else {
                Npc ragna = Stage124Util.findNearestMob(h, java.util.List.of(20778, 20779), java.util.Set.of());
                if (ragna == null) { Thread.sleep(500); continue; }
                Stage124Util.killMob(h, ragna, "q220_ragna", SWORD_B);
            }
        }
        Stage124Util.talk(h, 30571, Q); // Tanapi -> cond 11 + Ritual Box
        Stage124Util.talk(h, 30565, Q); // Kakai -> MARK_OF_GLORY (3203)
        Stage124Util.assertMark(h, Q, 3203);
    }

    public static void runQ223(RetailProfessionNative h) throws Exception {
        final String Q = "Q00223_TestOfTheChampion";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30624, Q, "30624-06.htm"); // Ascalon -> cond 1
        Stage124Util.talkClick(h, 30625, Q, "30625-03.htm"); // Mason -> cond 2
        Stage124Util.huntCond(h, Q, 3, SWORD_B, 20780); // Bloody Axe Elite -> 100 heads -> cond 3
        Stage124Util.talk(h, 30625, Q); // Mason -> cond 4
        Stage124Util.talkClick(h, 30624, Q, "30624-10.htm"); // Ascalon -> cond 5
        Stage124Util.talkClick(h, 30093, Q, "30093-02.htm"); // Groot -> cond 6
        Stage124Util.huntItem(h, 3287, 30, SWORD_B, 20145, 27088); // Harpy / Matriarch -> 30 Harpy Eggs
        Stage124Util.huntItem(h, 3288, 30, SWORD_B, 20158); // Medusa -> 30 Medusa Venom
        Stage124Util.huntItem(h, 3289, 30, SWORD_B, 20553); // Windsus -> 30 Windsus Bile
        h.awaitCond(Q, 7);
        Stage124Util.talk(h, 30093, Q); // Groot -> cond 8
        Stage124Util.talkClick(h, 30624, Q, "30624-14.htm"); // Ascalon -> cond 9
        Stage124Util.talkClick(h, 30196, Q, "30196-03.htm"); // Mouen -> cond 10
        Stage124Util.huntCond(h, Q, 11, SWORD_B, 20551, 27089); // Road Scavenger / Collector -> 100 heads -> cond 11
        Stage124Util.talkClick(h, 30196, Q, "30196-06.htm"); // Mouen -> cond 12
        Stage124Util.huntCond(h, Q, 13, SWORD_B, 20577, 20578, 20579, 20580, 20581, 20582); // Leto Lizardmen -> 100 fangs -> cond 13
        Stage124Util.talk(h, 30196, Q); // Mouen -> cond 14
        Stage124Util.talk(h, 30624, Q); // Ascalon -> MARK_OF_CHAMPION (3276)
        Stage124Util.assertMark(h, Q, 3276);
    }

    public static void runQ232(RetailProfessionNative h) throws Exception {
        final String Q = "Q00232_TestOfTheLord";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30565, Q, "30565-05.htm"); // Kakai -> cond 1
        // 1) Varkees (30566) -> Manakia (30515) -> 20 Breka Orc Fangs (3398) -> Manakia -> Varkees (Huge Orc Fang)
        Stage124Util.talkClick(h, 30566, Q, "30566-02.htm");
        Stage124Util.talk(h, 30515, Q);
        Stage124Util.huntItem(h, 3398, 20, STAFF_B, 20269, 20270);
        Stage124Util.talk(h, 30515, Q);
        Stage124Util.talk(h, 30566, Q);
        // 2) Tantus (30567) -> Jakal (30558, -1000 adena -> Neruga Axe Blade) -> Tantus (-1000 Bone Arrows -> Axe of Ceremony)
        Stage124Util.talkClick(h, 30567, Q, "30567-02.htm");
        Stage124Util.talkClick(h, 30558, Q, "30558-02.htm");
        Stage124Util.talk(h, 30567, Q);
        // 3) Hatos (30568) -> Sumari (30564) -> Somak (30510 -> Urutu Blade) + 10 Timak Orc Skulls (3403) -> Hatos (Sword into Skull)
        Stage124Util.talkClick(h, 30568, Q, "30568-02.htm");
        Stage124Util.talk(h, 30564, Q);
        Stage124Util.talk(h, 30510, Q);
        Stage124Util.huntItem(h, 3403, 10, STAFF_B, 20583, 20584, 20585, 20586, 20587, 20588);
        Stage124Util.talk(h, 30568, Q);
        // 4) Takuna (30641) -> 10 Marsh Spider Feelers (3407) & 10 Feet (3408) -> Takuna (Handiwork Spider Brooch)
        Stage124Util.talkClick(h, 30641, Q, "30641-02.htm");
        Stage124Util.huntItem(h, 3407, 10, STAFF_B, 20233);
        Stage124Util.huntItem(h, 3408, 10, STAFF_B, 20233);
        Stage124Util.talk(h, 30641, Q);
        // 5) Chianta (30642) -> 20 Enchanted Monstereye Corneas (3410) -> Chianta (Monstereye Woodcarving + cond 2)
        Stage124Util.talkClick(h, 30642, Q, "30642-02.htm");
        Stage124Util.huntItem(h, 3410, 20, STAFF_B, 20564);
        Stage124Util.talk(h, 30642, Q);
        h.awaitCond(Q, 2);
        // Kakai -> cond 3 -> Ancestor Martankus (30649) -> cond 4 -> Ragna Orc Overlord/Seer -> cond 5 -> Martankus -> cond 6 -> First Orc (30643) -> cond 7 -> Kakai
        Stage124Util.talkClick(h, 30565, Q, "30565-08.htm");
        Stage124Util.talkClick(h, 30649, Q, "30649-04.htm");
        Stage124Util.huntCond(h, Q, 5, STAFF_B, 20778, 20779); // Ragna Orc Head + Notice -> cond 5
        Stage124Util.talkClick(h, 30649, Q, "30649-07.htm"); // Martankus -> cond 6 + spawns First Orc (30643)
        Stage124Util.talkClick(h, 30643, Q, "30643-02.htm"); // First Orc -> cond 7
        Stage124Util.talk(h, 30565, Q); // Kakai -> MARK_LORD (3390)
        Stage124Util.assertMark(h, Q, 3390);
    }

    public static void runQ233(RetailProfessionNative h) throws Exception {
        final String Q = "Q00233_TestOfTheWarSpirit";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30510, Q, "30510-05.htm"); // Somak -> cond 1
        // 1) Braki: Orim (30630) -> 10 Porta Eye (2884), 10 Excuro Scale (2885), 10 Mordeo Talon (2886) -> Orim (Braki Remains 1)
        Stage124Util.talkClick(h, 30630, Q, "30630-04.htm");
        Stage124Util.huntItem(h, 2884, 10, STAFF_B, 20213); // Porta
        Stage124Util.huntItem(h, 2885, 10, STAFF_B, 20214); // Excuro
        Stage124Util.huntItem(h, 2886, 10, STAFF_B, 20215); // Mordeo
        Stage124Util.talk(h, 30630, Q);
        // 2) Kiruna: Racoy (30507) -> Vivyan (30030) -> Sarien (30436) -> Noble Ant / Leader (20089/20090) 5 bones -> Racoy
        Stage124Util.talkClick(h, 30507, Q, "30507-02.htm");
        Stage124Util.talkClick(h, 30030, Q, "30030-04.htm");
        Stage124Util.talk(h, 30436, Q);
        for (int bone : new int[]{2905, 2906, 2907, 2908, 2909}) {
            Stage124Util.huntItem(h, bone, 1, STAFF_B, 20089, 20090);
        }
        Stage124Util.talk(h, 30507, Q);
        // 3) Tonar: Pekiron (30682) -> Leto Shaman/Overlord (20581/20582) 5 bones -> Pekiron
        Stage124Util.talkClick(h, 30682, Q, "30682-02.htm");
        for (int bone : new int[]{2889, 2890, 2891, 2892, 2893}) {
            Stage124Util.huntItem(h, bone, 1, STAFF_B, 20581, 20582);
        }
        Stage124Util.talk(h, 30682, Q);
        // 4) Hermodt: Manakia (30515) -> Medusa (20158) 4 bones + Stenoa Gorgon Queen (27108) Skull (2896) -> Manakia -> cond 2
        Stage124Util.talkClick(h, 30515, Q, "30515-02.htm");
        for (int bone : new int[]{2897, 2898, 2899, 2900}) {
            Stage124Util.huntItem(h, bone, 1, STAFF_B, 20158);
        }
        Stage124Util.huntItem(h, 2896, 1, STAFF_B, 27108); // Stenoa Gorgon Queen -> Hermodt Skull
        Stage124Util.talk(h, 30515, Q);
        h.awaitCond(Q, 2);
        // Somak (30510) -> cond 3 -> 13 Tamlin Orc Heads -> cond 4 -> Somak -> cond 5 -> Ancestor Martankus (30649) -> MARK_OF_WARSPIRIT (2879)
        Stage124Util.talk(h, 30510, Q);
        Stage124Util.huntCond(h, Q, 4, STAFF_B, 20601, 20602);
        Stage124Util.talk(h, 30510, Q);
        Stage124Util.talkClick(h, 30649, Q, "30649-03.htm");
        Stage124Util.assertMark(h, Q, 2879);
    }
}
