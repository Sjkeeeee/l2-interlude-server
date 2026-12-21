import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;

public final class Stage124Batch4A {
    private static final int BLUNT_B = 79; // Damascus Sword

    public static void runQ231Only() throws Exception {
        var art = Stage124Util.createActor(PlayerClass.ARTISAN, "QaArtisan231", 40, BLUNT_B);
        runQ231(art);
    }

    public static void runAll() throws Exception {
        var art = Stage124Util.createActor(PlayerClass.ARTISAN, "QaArtisan124", 40, BLUNT_B);
        // Teach Create Item lv 5 (skill 172) for crafting Amber Beads, Journeyman Rings, and Key of Titan
        Stage124Util.learnSkill(art.player(), 172, 5);
        // Maryse Redbonnet in Q221 needs 100 Animal Skins (1867)
        art.player().addItem(ItemProcessType.REWARD, 1867, 100, null, false);
        runQ216(art);
        runQ221(art);
        runQ231(art);
    }

    public static void runQ216(RetailProfessionNative h) throws Exception {
        final String Q = "Q00216_TrialOfTheGuildsman";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30103, Q, "30103-06.htm"); // Valkon -> cond 1 (-2000 adena)
        Stage124Util.talk(h, 30283, Q); // Altran -> cond 2
        Stage124Util.talkClick(h, 30103, Q, "30103-07c.htm"); // Valkon -> cond 3
        Stage124Util.huntCond(h, Q, 4, BLUNT_B, 20154, 20155, 20156); // Mandragoras -> Mandragora Berry -> cond 4
        Stage124Util.talkClick(h, 30283, Q, "30283-03.htm"); // Altran -> cond 5 + Recipe Journeyman Ring (3024)
        // Branch 1: Norman (30210) -> Duning (30688) -> 30 Breka keys -> Duning -> Norman -> 4x70 items -> Norman (7 Journeyman Gem)
        Stage124Util.talkClick(h, 30210, Q, "30210-04.htm");
        Stage124Util.talkClick(h, 30688, Q, "30688-02.htm");
        Stage124Util.huntItem(h, 3128, 30, BLUNT_B, 20267, 20268, 20269, 20270, 20271); // Duning Key x30
        Stage124Util.talk(h, 30688, Q); // Duning
        Stage124Util.talkClick(h, 30210, Q, "30210-10.htm"); // Norman -> Norman List
        Stage124Util.huntItem(h, 3130, 70, BLUNT_B, 20200, 20201); // Gray Bone Powder x70
        Stage124Util.huntItem(h, 3131, 70, BLUNT_B, 20083);        // Granite Whetstone x70
        Stage124Util.huntItem(h, 3132, 70, BLUNT_B, 20202);        // Red Pigment x70
        Stage124Util.huntItem(h, 3133, 70, BLUNT_B, 20168);        // Braided Yarn x70
        Stage124Util.talk(h, 30210, Q); // Norman -> 7 Journeyman Gem (3134)
        // Branch 2: Pinter (30298) -> Recipe Amber Bead (3025) -> 14 Amber Lumps -> craft 70 Amber Beads -> Pinter (7 Journeyman Deco Beads)
        Stage124Util.talkClick(h, 30298, Q, "30298-04.htm");
        Stage124Util.huntItem(h, 3137, 14, BLUNT_B, 20079, 20080); // Ant / Ant Captain -> 14 Amber Lumps (each crafts 5 beads = 70)
        Stage124Util.craftRecipe(h, 3025, 316, 14); // Learn Recipe 3025 + craft 14x5 = 70 Amber Beads (3136)
        h.ck(h.count(3136) >= 70, "Amber Bead count=" + h.count(3136));
        Stage124Util.talk(h, 30298, Q); // Pinter -> 7 Journeyman Deco Beads (3138) + cond 6
        h.awaitCond(Q, 6);
        // Craft 7 Journeyman Rings (recipe item 3024, list id 315)
        Stage124Util.craftRecipe(h, 3024, 315, 7);
        h.ck(h.count(3139) >= 7, "Journeyman Ring count=" + h.count(3139));
        Stage124Util.talkClick(h, 30103, Q, "30103-09a.htm"); // Valkon -> MARK_OF_GUILDSMAN (3119)
        Stage124Util.assertMark(h, Q, 3119);
    }

    public static void runQ221(RetailProfessionNative h) throws Exception {
        final String Q = "Q00221_TestimonyOfProsperity";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30104, Q, "30104-04.htm"); // Parman -> cond 1
        // 1. Old Account Book: Lockirin (30531) -> 5 guild elders
        Stage124Util.talkClick(h, 30531, Q, "30531-03.htm"); // Lockirin -> 5 notices
        // Elder 1: Spiron (30532) -> Shari (30517) -> Spiron
        Stage124Util.talk(h, 30532, Q);
        Stage124Util.talk(h, 30517, Q);
        Stage124Util.talk(h, 30532, Q);
        // Elder 2: Balanki (30533) -> Mion (30519) + Maryse Redbonnet (30553, 100 Animal Skins) -> Balanki
        Stage124Util.talk(h, 30533, Q);
        Stage124Util.talk(h, 30519, Q);
        Stage124Util.talk(h, 30553, Q); // gets Maryse Request
        Stage124Util.talk(h, 30553, Q); // turns in 100 Animal Skins
        Stage124Util.talk(h, 30533, Q);
        // Elder 3: Keef (30534) -> Torocco (30555) -> Keef (5000 adena)
        Stage124Util.talk(h, 30534, Q);
        Stage124Util.talkClick(h, 30555, Q, "30555-02.htm");
        Stage124Util.talkClick(h, 30534, Q, "30534-03a.htm");
        // Elder 4: Filaur (30535) -> Bolter (30554) -> Filaur
        Stage124Util.talk(h, 30535, Q);
        Stage124Util.talk(h, 30554, Q);
        Stage124Util.talk(h, 30535, Q);
        // Elder 5: Arin (30536) -> Toma (30556) -> Arin
        Stage124Util.talk(h, 30536, Q);
        Stage124Util.talk(h, 30556, Q);
        Stage124Util.talk(h, 30536, Q);
        Stage124Util.talk(h, 30531, Q); // Lockirin -> Old Account Book
        // 2. Blessed Seed: Piotur (30597)
        Stage124Util.talkClick(h, 30597, Q, "30597-02.htm");
        // 3. Lilith's Elven Wafer: Wilford (30005) -> Lilith (30368)
        Stage124Util.talkClick(h, 30005, Q, "30005-04.htm");
        Stage124Util.talkClick(h, 30368, Q, "30368-03.htm");
        // 4. Emily's Recipe: Bright (30466) -> 20 Mandragora Petals + 10 Crimson Moss -> Bright -> Emily (30620)
        Stage124Util.talkClick(h, 30466, Q, "30466-03.htm");
        Stage124Util.huntItem(h, 3265, 20, BLUNT_B, 20155, 20156, 20154); // Mandragora Petal x20
        Stage124Util.huntItem(h, 3266, 10, BLUNT_B, 20228); // Giant Crimson Ant -> Crimson Moss x10
        Stage124Util.talk(h, 30466, Q); // Bright -> Mandragora Bouquet
        Stage124Util.talkClick(h, 30620, Q, "30620-03.htm"); // Emily -> Emily Recipe + cond 2
        h.awaitCond(Q, 2);
        // Part 2: Parman -> Nikola -> Box of Titan -> Nikola -> hunt -> craft Key of Titan -> Box of Titan -> Parman
        Stage124Util.talkClick(h, 30104, Q, "30104-07.htm"); // Parman (lv>=38) -> cond 4
        h.awaitCond(Q, 4);
        Stage124Util.talkClick(h, 30621, Q, "30621-04.htm"); // Nikola -> cond 5 + Clay Dough
        Stage124Util.talkClick(h, 30622, Q, "30622-02.htm"); // Box of Titan -> cond 6 + Pattern of Keyhole
        Stage124Util.talk(h, 30621, Q); // Nikola -> cond 7 + Recipe Titan Key (3023)
        Stage124Util.huntItem(h, 3273, 20, BLUNT_B, 20234, 20232, 20230, 20157); // Stakato Shell x20
        Stage124Util.huntItem(h, 3274, 10, BLUNT_B, 20231); // Toad Lord Sac x10
        Stage124Util.huntItem(h, 3275, 10, BLUNT_B, 20233); // Marsh Spider -> Spider Thorn x10
        h.awaitCond(Q, 8);
        Stage124Util.craftRecipe(h, 3023, 314, 1); // Craft Key of Titan (3030)
        h.ck(h.count(3030) >= 1, "Missing Key of Titan");
        Stage124Util.talkClick(h, 30622, Q, "30622-04.htm"); // Box of Titan -> cond 9 + Maphr Tablet Fragment
        Stage124Util.talk(h, 30104, Q); // Parman -> MARK_OF_PROSPERITY (3238)
        Stage124Util.assertMark(h, Q, 3238);
    }

    public static void runQ231(RetailProfessionNative h) throws Exception {
        final String Q = "Q00231_TestOfTheMaestro";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30531, Q, "30531-04.htm"); // Lockirin -> cond 1
        // 1. Balanki (30533) -> Croto (30671) -> Evil Eye Lord (27133) -> Croto -> Balanki
        Stage124Util.talkClick(h, 30533, Q, "30533-02.htm");
        Stage124Util.talkClick(h, 30671, Q, "30671-02.htm");
        Stage124Util.huntItem(h, 2870, 1, BLUNT_B, 27133); // Necklace of Kamuru
        Stage124Util.talk(h, 30671, Q); // Croto -> Letter of Solder Detachment
        Stage124Util.talk(h, 30533, Q); // Balanki -> Recommendation of Balanki
        // 2. Arin (30536) -> Toma (30556) -> TELEPORT -> Toma -> Arin
        Stage124Util.talk(h, 30536, Q); // Arin -> Paint of Teleport Device
        var toma = Stage124Util.talkClick(h, 30556, Q, "30556-02.htm");
        Stage124Util.clickToEvent(h, toma, Q, "30556-04.htm");
        Stage124Util.clickToEvent(h, toma, Q, "TELEPORT"); // Toma teleports + gives Broken Teleport Device
        Stage124Util.talk(h, 30556, Q); // Toma -> 5 Teleport Devices
        Stage124Util.talk(h, 30536, Q); // Arin -> Recommendation of Arin
        // 3. Filaur (30535) -> Lorain (30673) -> 3x10 items -> Lorain -> Filaur
        Stage124Util.talk(h, 30535, Q); // Filaur -> Architecture of Kruma
        Stage124Util.talk(h, 30673, Q); // Lorain -> Ingredients of Antidote
        Stage124Util.huntItem(h, 2878, 10, BLUNT_B, 20225); // Giant Mist Leech -> Blood of Leech x10
        Stage124Util.huntItem(h, 2876, 10, BLUNT_B, 20229); // Stinger Wasp -> Stinger Wasp Needle x10
        Stage124Util.huntItem(h, 2877, 10, BLUNT_B, 20233); // Marsh Spider -> Marsh Spider Web x10
        Stage124Util.talkClick(h, 30673, Q, "30673-04.htm"); // Lorain -> Report of Kruma
        Stage124Util.talk(h, 30535, Q); // Filaur -> Recommendation of Filaur + cond 2
        h.awaitCond(Q, 2);
        Stage124Util.talk(h, 30531, Q); // Lockirin -> MARK_OF_MAESTRO (2867)
        Stage124Util.assertMark(h, Q, 2867);
    }
}
