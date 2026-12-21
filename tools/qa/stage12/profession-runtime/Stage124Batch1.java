import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

public final class Stage124Batch1 {
    private static final int SWORD_B = 79;   // Damascus Sword
    private static final int STAFF_B = 7722; // Sword of Valhalla (magic)

    public static void runAll() throws Exception {
        // 1. Knight: Q212, Q226, Q229
        var knight = Stage124Util.createActor(PlayerClass.KNIGHT, "QaKnight124", 40, SWORD_B);
        runQ212(knight);
        runQ226(knight);
        runQ229(knight);

        // 2. Cleric: Q215, Q227
        var cleric = Stage124Util.createActor(PlayerClass.CLERIC, "QaCleric124", 40, STAFF_B);
        Stage124Util.learnSkill(cleric.player(), 1031, 8); // Disrupt Undead
        Stage124Util.learnSkill(cleric.player(), 1177, 5); // Wind Strike
        runQ215(cleric);
        runQ227(cleric);
    }

    public static void runQ212(RetailProfessionNative h) throws Exception {
        final String Q = "Q00212_TrialOfDuty";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30109, Q, "30109-04.htm"); // Hannavalt -> cond 1
        Stage124Util.talk(h, 30653, Q); // Sir Aron -> cond 2 + Old Knight Sword (3027)
        h.awaitCond(Q, 2);
        // Kill Skeleton Marauder/Raider (20190/20191) until Spirit of Sir Herod (27119) spawns, kill 27119 with OLD_KNIGHT_SWORD (3027)
        while (h.cond(Q) < 3) {
            Npc herod = Stage124Util.findNearestMob(h, java.util.List.of(27119), java.util.Set.of());
            if (herod != null) {
                Stage124Util.killMob(h, herod, "q212_herod", SWORD_B, 3027, 0);
            } else {
                Npc skel = Stage124Util.findNearestMob(h, java.util.List.of(20190, 20191), java.util.Set.of());
                if (skel == null) { Thread.sleep(500); continue; }
                Stage124Util.killMob(h, skel, "q212_skel", SWORD_B);
            }
        }
        Stage124Util.talk(h, 30653, Q); // Sir Aron -> cond 4
        Stage124Util.talk(h, 30654, Q); // Sir Kiel -> cond 5
        Stage124Util.huntCond(h, Q, 6, SWORD_B, 20200, 20201); // Strain/Ghoul -> 10 pieces -> cond 6
        Stage124Util.talk(h, 30654, Q); // Sir Kiel -> cond 7 + Mirror of Orpic
        Stage124Util.huntCond(h, Q, 8, SWORD_B, 20144); // Hangman Tree -> spawns Spirit of Sir Talianus (30656) + cond 8
        Stage124Util.talk(h, 30656, Q); // Spirit of Sir Talianus -> cond 9
        Stage124Util.talk(h, 30654, Q); // Sir Kiel -> cond 10
        Stage124Util.talk(h, 30655, Q); // Isael Silvershadow -> cond 11
        Stage124Util.huntCond(h, Q, 12, SWORD_B, 20577, 20578, 20579, 20580, 20581, 20582); // Leto Lizardmen -> 20 articles -> cond 12
        Stage124Util.talk(h, 30655, Q); // Isael Silvershadow -> cond 13
        Stage124Util.talkClick(h, 30116, Q, "30116-05.htm"); // Dustin -> cond 14
        Stage124Util.huntCond(h, Q, 15, SWORD_B, 20270); // Breka Orc Overlord -> skull/ribs/shin -> cond 15
        Stage124Util.talk(h, 30116, Q); // Dustin -> cond 16
        Stage124Util.talk(h, 30311, Q); // Sir Collin Windawood -> cond 17
        Stage124Util.talk(h, 30116, Q); // Dustin -> cond 18
        Stage124Util.talk(h, 30109, Q); // Hannavalt -> MARK_OF_DUTY (2633)
        Stage124Util.assertMark(h, Q, 2633);
    }

    public static void runQ226(RetailProfessionNative h) throws Exception {
        final String Q = "Q00226_TestOfTheHealer";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30473, Q, "30473-04.htm"); // Bandellos -> cond 1
        Stage124Util.talkClick(h, 30428, Q, "30428-02.htm"); // Perrin -> cond 2 + spawns Tatoma (27134)
        Npc tatoma = Stage124Util.findNpc(h, 27134);
        Stage124Util.killMob(h, tatoma, "q226_tatoma", SWORD_B); // -> cond 3
        h.awaitCond(Q, 3);
        Stage124Util.talk(h, 30428, Q); // Perrin -> cond 4
        Stage124Util.talk(h, 30424, Q); // Allana -> cond 5
        Stage124Util.talk(h, 30658, Q); // Gupu -> cond 6
        Stage124Util.talkClick(h, 30658, Q, "30658-03.htm"); // Gupu refuse 100k -> gupu=1
        Stage124Util.talk(h, 30658, Q); // Gupu -> cond 9
        h.awaitCond(Q, 9);
        Stage124Util.talk(h, 30327, Q); // Sorius -> cond 10
        Stage124Util.talkClick(h, 30674, Q, "30674-02.htm"); // Daurin Hammercrush -> cond 11 + spawns Leto Leader (27123)
        Npc leader = Stage124Util.findNpc(h, 27123);
        Stage124Util.killMob(h, leader, "q226_leader", SWORD_B); // -> cond 12
        h.awaitCond(Q, 12);
        Stage124Util.talk(h, 30674, Q); // Daurin -> cond 13
        Stage124Util.talk(h, 30661, Q); // Mysterious Darkelf -> cond 14 + spawns 3x Leto Assassin (27124)
        Stage124Util.huntCond(h, Q, 15, SWORD_B, 27124);
        Stage124Util.talk(h, 30661, Q); // Mysterious Darkelf -> cond 16 + spawns 3x Leto Sniper (27125)
        Stage124Util.huntCond(h, Q, 17, SWORD_B, 27125);
        Stage124Util.talk(h, 30661, Q); // Mysterious Darkelf -> cond 18 + spawns Wizards + Leto Lord (27127)
        Stage124Util.huntCond(h, Q, 19, SWORD_B, 27127);
        Stage124Util.talk(h, 30661, Q); // Mysterious Darkelf -> cond 20
        Stage124Util.talk(h, 30662, Q); // Piper Longbow -> cond 21
        Stage124Util.talkClick(h, 30665, Q, "30665-02.htm"); // Saint Kristina -> cond 22
        Stage124Util.talk(h, 30327, Q); // Sorius -> cond 23
        Stage124Util.talk(h, 30473, Q); // Bandellos -> MARK_OF_HEALER (2820)
        Stage124Util.assertMark(h, Q, 2820);
    }

    public static void runQ229(RetailProfessionNative h) throws Exception {
        final String Q = "Q00229_TestOfWitchcraft";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30630, Q, "30630-08.htm"); // Orim -> cond 1
        Stage124Util.talkClick(h, 30098, Q, "30098-03.htm"); // Alexandria -> cond 2
        // Gem 1: Iker (30110) -> 20 Dire Wyrm Fang (3314), 20 En Golem Heartstone (3315), 20 Leto Charm (3316)
        Stage124Util.talkClick(h, 30110, Q, "30110-03.htm");
        Stage124Util.huntItem(h, 3311, 20, SWORD_B, 20557); // Dire Wyrm
        Stage124Util.huntItem(h, 3313, 20, SWORD_B, 20565); // Enchanted Stone Golem
        Stage124Util.huntItem(h, 3312, 20, SWORD_B, 20577, 20578, 20579, 20580, 20581, 20582); // Leto Lizardmen
        Stage124Util.talk(h, 30110, Q); // Iker -> Gem 1
        // Gem 2: Kaira (30476)
        Stage124Util.talkClick(h, 30476, Q, "30476-02.htm"); // -> Gem 2
        // Gem 3: Lara (30063) -> Nameless Revenant (27099)
        Stage124Util.talkClick(h, 30063, Q, "30063-02.htm");
        Stage124Util.huntItem(h, 3319, 1, SWORD_B, 27099); // AKLANTOTH_GEM_3
        // Gems 4,5,6: Nestle (30314) -> Leopold (30435) -> 3x Skeletal Mercenary (27100)
        Stage124Util.talkClick(h, 30314, Q, "30314-02.htm");
        Stage124Util.talkClick(h, 30435, Q, "30435-02.htm");
        Stage124Util.huntCond(h, Q, 3, SWORD_B, 27100); // Gems 4,5,6 -> cond 3
        // Orim -> cond 4 + spawns Drevanul Prince Zeruel (27095)
        Stage124Util.talkClick(h, 30630, Q, "30630-14.htm");
        Npc zeruel1 = Stage124Util.findNpc(h, 27101);
        Stage124Util.hitOnce(h, zeruel1, "q229_zeruel1", SWORD_B, 0);
        h.awaitCond(Q, 5);
        Stage124Util.talkClick(h, 30630, Q, "30630-16.htm"); // Orim -> cond 6
        // Sir Klaus Vasper (30417) -> Vadin (30188) -> 20 Tamlin Orc Amulet (3328) -> Vadin -> Vasper (Sword of Binding 3029)
        Stage124Util.talkClick(h, 30417, Q, "30417-03.htm");
        Stage124Util.talk(h, 30188, Q); // Vadin -> Crucifix
        Stage124Util.huntItem(h, 3329, 20, SWORD_B, 20601, 20602); // Tamlin Orc
        Stage124Util.talk(h, 30188, Q); // Vadin -> Sanctions
        Stage124Util.talk(h, 30417, Q); // Vasper -> Sword of Binding (3029)
        // Iker (30110) -> Soultrap Crystal -> cond 7
        Stage124Util.talkClick(h, 30110, Q, "30110-08.htm");
        h.awaitCond(Q, 7);
        Stage124Util.talk(h, 30630, Q); // Orim -> cond 8
        Stage124Util.talkClick(h, 30633, Q, "30633-02.htm"); // Evert -> cond 9 + spawns Zeruel (27095)
        Npc zeruel2 = Stage124Util.findNpc(h, 27101);
        Stage124Util.killMob(h, zeruel2, "q229_zeruel2", SWORD_B, 3029, 0); // MUST kill with SWORD_OF_BINDING (3029)
        h.awaitCond(Q, 10);
        Stage124Util.talkClick(h, 30630, Q, "30630-22.htm"); // Orim -> MARK_OF_WITCHCRAFT (3307)
        Stage124Util.assertMark(h, Q, 3307);
    }

    public static void runQ215(RetailProfessionNative h) throws Exception {
        final String Q = "Q00215_TrialOfThePilgrim";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30648, Q, "30648-04.htm"); // Santiago -> cond 1
        Stage124Util.talk(h, 30571, Q); // Tanapi -> cond 2
        Stage124Util.talk(h, 30649, Q); // Ancestor Martankus -> cond 3
        Stage124Util.huntCond(h, Q, 4, STAFF_B, 27116); // Lava Salamander -> cond 4
        Stage124Util.talkClick(h, 30649, Q, "30649-04.htm"); // Ancestor Martankus -> cond 5
        Stage124Util.talk(h, 30571, Q); // Tanapi -> cond 6
        Stage124Util.talk(h, 30550, Q); // Gauri Twinklerock -> cond 7
        Stage124Util.talk(h, 30651, Q); // Dorf -> cond 8
        Stage124Util.talk(h, 30117, Q); // Primos -> cond 9
        Stage124Util.talk(h, 30036, Q); // Petron -> cond 10
        Stage124Util.huntCond(h, Q, 11, STAFF_B, 27117); // Nahir -> cond 11
        Stage124Util.talk(h, 30036, Q); // Petron -> cond 12
        Stage124Util.talk(h, 30362, Q); // Andellia -> cond 13
        Stage124Util.huntCond(h, Q, 14, STAFF_B, 27118); // Black Willow -> cond 14
        Stage124Util.talkClick(h, 30652, Q, "30652-02.htm"); // Uruha -> cond 15
        Stage124Util.talkClick(h, 30362, Q, "30362-04.htm"); // Andellia -> cond 16
        Stage124Util.talk(h, 30612, Q); // Casian -> cond 17
        Stage124Util.talk(h, 30648, Q); // Santiago -> MARK_OF_PILGRIM (2721)
        Stage124Util.assertMark(h, Q, 2721);
    }

    public static void runQ227(RetailProfessionNative h) throws Exception {
        final String Q = "Q00227_TestOfTheReformer";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30118, Q, "30118-04.htm"); // Pupina -> cond 1
        // Kill Nameless Revenant (27099) with Disrupt Undead (1031) until 7 Ripped Diary -> spawns Aruraune (27128) + cond 2
        Stage124Util.huntCondWithSkill(h, Q, 2, STAFF_B, 0, 1031, 27099);
        Npc aruraune = Stage124Util.findNpc(h, 27128);
        Stage124Util.killMob(h, aruraune, "q227_aruraune", STAFF_B); // -> cond 3
        h.awaitCond(Q, 3);
        Stage124Util.talkClick(h, 30118, Q, "30118-06.htm"); // Pupina -> cond 4
        Stage124Util.talkClick(h, 30666, Q, "30666-04.htm"); // Sla -> cond 5
        Stage124Util.talk(h, 30668, Q); // Katari -> cond 6 + spawns Ol Mahum Pilgrim (30732) & Inspector (27129)
        Npc inspector = Stage124Util.findNpc(h, 27129);
        Stage124Util.killMob(h, inspector, "q227_inspector", STAFF_B); // -> cond 7
        h.awaitCond(Q, 7);
        Stage124Util.talk(h, 30668, Q); // Katari (ensures pilgrim alive)
        Stage124Util.talk(h, 30732, Q); // Ol Mahum Pilgrim -> cond 8
        Stage124Util.talk(h, 30668, Q); // Katari -> spawns Ol Mahum Betrayer (27130)
        Npc betrayer = Stage124Util.findNpc(h, 27130);
        Stage124Util.killMob(h, betrayer, "q227_betrayer", STAFF_B); // -> cond 9
        h.awaitCond(Q, 9);
        Stage124Util.talk(h, 30668, Q); // Katari -> cond 10
        Stage124Util.talk(h, 30666, Q); // Sla -> cond 11
        Stage124Util.talkClick(h, 30669, Q, "30669-03.htm"); // Kakan -> cond 12 + spawns Crimson Werewolf (27131)
        Npc werewolf = Stage124Util.findNpc(h, 27131);
        Stage124Util.killMob(h, werewolf, "q227_werewolf", STAFF_B, 0, 1177); // MUST use ALLOWED_SKILLS (Wind Strike 1177)
        h.awaitCond(Q, 13);
        Stage124Util.talk(h, 30669, Q); // Kakan -> cond 14
        Stage124Util.talkClick(h, 30670, Q, "30670-03.htm"); // Nyakuri -> cond 15 + spawns Krudel Lizardman (27132)
        Npc krudel = Stage124Util.findNpc(h, 27132);
        Stage124Util.killMob(h, krudel, "q227_krudel", STAFF_B); // -> cond 16
        h.awaitCond(Q, 16);
        Stage124Util.talk(h, 30670, Q); // Nyakuri -> cond 17
        Stage124Util.talk(h, 30667, Q); // Ramus -> cond 18
        Stage124Util.huntItem(h, 2834, 1, STAFF_B, 20404); // Silent Horror -> Bone Fragment 4
        Stage124Util.huntItem(h, 2835, 1, STAFF_B, 20104); // Skeleton Lord -> Bone Fragment 5
        Stage124Util.huntItem(h, 2836, 1, STAFF_B, 20102); // Skeleton Marksman -> Bone Fragment 6
        Stage124Util.huntItem(h, 2837, 1, STAFF_B, 20022); // Misery Skeleton -> Bone Fragment 7
        Stage124Util.huntItem(h, 2838, 1, STAFF_B, 20100); // Skeleton Archer -> Bone Fragment 8
        h.awaitCond(Q, 19);
        Stage124Util.talk(h, 30667, Q); // Ramus -> cond 20
        Stage124Util.talk(h, 30666, Q); // Sla -> MARK_OF_REFORMER (2821)
        Stage124Util.assertMark(h, Q, 2821);
    }
}
