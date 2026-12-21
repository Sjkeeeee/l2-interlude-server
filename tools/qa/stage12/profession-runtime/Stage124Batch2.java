import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

public final class Stage124Batch2 {
    private static final int DAGGER_B = 229; // Kris

    public static void runAll() throws Exception {
        // Rogue: Q213, Q224, Q225
        var rogue = Stage124Util.createActor(PlayerClass.ROGUE, "QaRogue124", 40, DAGGER_B);
        runQ213(rogue);
        runQ224(rogue);
        runQ225(rogue);
    }

    public static void runQ213(RetailProfessionNative h) throws Exception {
        final String Q = "Q00213_TrialOfTheSeeker";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30106, Q, "30106-05.htm"); // Dufner -> cond 1
        Stage124Util.talkClick(h, 30064, Q, "30064-03.htm"); // Terry -> cond 2
        Stage124Util.huntCond(h, Q, 3, DAGGER_B, 20198); // Neer Ghoul Berserker -> cond 3
        Stage124Util.talkClick(h, 30064, Q, "30064-06.htm"); // Terry -> cond 4
        Stage124Util.huntItem(h, 2654, 1, DAGGER_B, 20211); // Ol Mahum Captain
        Stage124Util.huntItem(h, 2655, 1, DAGGER_B, 20495); // Turek Orc Warlord
        Stage124Util.huntItem(h, 2656, 1, DAGGER_B, 20080); // Ant Captain
        Stage124Util.huntItem(h, 2657, 1, DAGGER_B, 20249); // Turak Bugbear Warrior
        h.awaitCond(Q, 5);
        Stage124Util.talkClick(h, 30064, Q, "30064-10.htm"); // Terry -> cond 6
        Stage124Util.talkClick(h, 30684, Q, "30684-05.htm"); // Viktor -> cond 7
        Stage124Util.talk(h, 30064, Q); // Terry -> cond 8
        Stage124Util.talkClick(h, 30684, Q, "30684-11.htm"); // Viktor -> cond 9
        Stage124Util.huntItem(h, 2660, 10, DAGGER_B, 20158); // Medusa -> 10 scales -> cond 10
        h.awaitCond(Q, 10);
        Stage124Util.talkClick(h, 30684, Q, "30684-15.htm"); // Viktor -> cond 11
        Stage124Util.talkClick(h, 30715, Q, "30715-02.htm"); // Marina -> cond 12
        Stage124Util.talk(h, 30526, Q); // Brunon -> cond 13
        Stage124Util.talkClick(h, 30715, Q, "30715-05.htm"); // Marina -> cond 14
        Stage124Util.talkClick(h, 30064, Q, "30064-18.htm"); // Terry (lv>=36) -> cond 16
        Stage124Util.huntItem(h, 2668, 1, DAGGER_B, 20234); // Marsh Stakato Drone
        Stage124Util.huntItem(h, 2669, 1, DAGGER_B, 20270); // Breka Orc Overlord
        Stage124Util.huntItem(h, 2670, 1, DAGGER_B, 20088); // Ant Warrior Captain
        Stage124Util.huntItem(h, 2671, 1, DAGGER_B, 20580); // Leto Lizardman Warrior
        h.awaitCond(Q, 17);
        Stage124Util.talk(h, 30064, Q); // Terry -> cond 18
        Stage124Util.talk(h, 30106, Q); // Dufner -> MARK_OF_SEEKER (2673)
        Stage124Util.assertMark(h, Q, 2673);
    }

    public static void runQ224(RetailProfessionNative h) throws Exception {
        final String Q = "Q00224_TestOfSagittarius";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30702, Q, "30702-04.htm"); // Bernard -> cond 1
        Stage124Util.talkClick(h, 30626, Q, "30626-03.htm"); // Hamil -> cond 2
        Stage124Util.talkClick(h, 30653, Q, "30653-02.htm"); // Sir Aron Tanford -> cond 3
        Stage124Util.huntCond(h, Q, 4, DAGGER_B, 20079, 20080, 20081, 20082, 20084, 20086, 20089, 20090); // Ants -> 10 Hunter Rune 1 -> cond 4
        Stage124Util.talkClick(h, 30626, Q, "30626-07.htm"); // Hamil -> cond 5
        Stage124Util.talkClick(h, 30514, Q, "30514-02.htm"); // Vokian -> cond 6
        Stage124Util.huntCond(h, Q, 7, DAGGER_B, 20269, 20270); // Breka Orc Shaman/Overlord -> 10 Hunter Rune 2 -> cond 7
        Stage124Util.talk(h, 30514, Q); // Vokian -> cond 8
        Stage124Util.talk(h, 30626, Q); // Hamil -> cond 9
        Stage124Util.talk(h, 30717, Q); // Gauen -> cond 10
        Stage124Util.huntItem(h, 3303, 1, DAGGER_B, 20230, 20232, 20234); // Stakato Chitin
        Stage124Util.huntItem(h, 3304, 1, DAGGER_B, 20233); // Marsh Spider -> Reinforced Bowstring
        Stage124Util.huntItem(h, 3302, 1, DAGGER_B, 20551); // Road Scavenger -> Mithril Clip
        Stage124Util.huntItem(h, 3305, 1, DAGGER_B, 20563); // Manashen Gargoyle -> Manashen Horn
        h.awaitCond(Q, 11);
        Stage124Util.talk(h, 30717, Q); // Gauen -> cond 12 + Crescent Moon Bow (3028)
        Stage124Util.talk(h, 30626, Q); // Hamil -> cond 13
        // Kill Leto Lizardmen until Serpent Demon Kadesh (27090) spawns, then kill Kadesh with CRESCENT_MOON_BOW (3028)
        while (h.cond(Q) < 14) {
            Npc kadesh = Stage124Util.findNearestMob(h, java.util.List.of(27090), java.util.Set.of());
            if (kadesh != null) {
                Stage124Util.killMob(h, kadesh, "q224_kadesh", DAGGER_B, 3028, 0);
            } else {
                Npc leto = Stage124Util.findNearestMob(h, java.util.List.of(20577, 20578, 20579, 20580, 20581, 20582), java.util.Set.of());
                if (leto == null) { Thread.sleep(500); continue; }
                Stage124Util.killMob(h, leto, "q224_leto", DAGGER_B);
            }
        }
        Stage124Util.talk(h, 30626, Q); // Hamil -> MARK_OF_SAGITTARIUS (3293)
        Stage124Util.assertMark(h, Q, 3293);
    }

    public static void runQ225(RetailProfessionNative h) throws Exception {
        final String Q = "Q00225_TestOfTheSearcher";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30690, Q, "30690-05.htm"); // Luther -> cond 1
        Stage124Util.talk(h, 30291, Q); // Alex -> cond 2
        Stage124Util.talk(h, 30728, Q); // Leirynn -> cond 3
        Stage124Util.huntCond(h, Q, 4, DAGGER_B, 20781); // Delu Lizardman Shaman -> 10 totems -> cond 4
        Stage124Util.talk(h, 30728, Q); // Leirynn -> cond 5
        Stage124Util.huntCond(h, Q, 6, DAGGER_B, 27093); // Delu Chief Kalkis -> cond 6
        Stage124Util.talk(h, 30728, Q); // Leirynn -> cond 7
        Stage124Util.talkClick(h, 30291, Q, "30291-07.htm"); // Alex -> cond 8
        Stage124Util.talk(h, 30729, Q); // Borys -> cond 9
        Stage124Util.talkClick(h, 30420, Q, "30420-01a.htm"); // Tyra -> cond 10
        Stage124Util.huntCond(h, Q, 11, DAGGER_B, 20555); // Giant Fungus -> 10 Red Spore Dust -> cond 11
        Stage124Util.talk(h, 30420, Q); // Tyra -> cond 12
        Stage124Util.talk(h, 30729, Q); // Borys -> cond 13
        Stage124Util.talkClick(h, 30730, Q, "30730-01d.htm"); // Jax -> cond 14
        Stage124Util.huntItem(h, 2803, 1, DAGGER_B, 20551); // Hangman Tree -> 4 pieces -> Solt's Map
        Stage124Util.huntItem(h, 2804, 1, DAGGER_B, 20144); // Road Scavenger -> 4 pieces -> Makel's Map
        h.awaitCond(Q, 15);
        Stage124Util.talk(h, 30730, Q); // Jax -> cond 16
        Stage124Util.talkClick(h, 30627, Q, "30627-01a.htm"); // Tree -> cond 17 + spawns Strong Wooden Chest (30628)
        Stage124Util.talkClick(h, 30628, Q, "30628-01a.htm"); // Chest -> cond 18
        Stage124Util.talk(h, 30291, Q); // Alex -> cond 19
        Stage124Util.talk(h, 30690, Q); // Luther -> MARK_OF_SEARCHER (2809)
        Stage124Util.assertMark(h, Q, 2809);
    }
}
