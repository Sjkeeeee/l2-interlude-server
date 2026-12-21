import java.time.Duration;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

public final class Stage124Batch3 {
    private static final int STAFF_B = 7722; // Sword of Valhalla

    public static void runQ230Only() throws Exception {
        var wiz = Stage124Util.createActor(PlayerClass.WIZARD, "QaWizard230", 40, STAFF_B);
        Stage124Util.learnSkill(wiz.player(), 1111, 4);
        runQ230(wiz);
    }

    public static void runAll() throws Exception {
        var wiz = Stage124Util.createActor(PlayerClass.WIZARD, "QaWizard124", 40, STAFF_B);
        Stage124Util.learnSkill(wiz.player(), 1111, 4); // Summon Kat the Cat
        runQ214(wiz);
        runQ228(wiz);
        runQ230(wiz);
    }

    public static void runQ214(RetailProfessionNative h) throws Exception {
        final String Q = "Q00214_TrialOfTheScholar";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30461, Q, "30461-04.htm"); // Mirien -> cond 1
        Stage124Util.talkClick(h, 30070, Q, "30070-02.htm"); // Sylvain -> cond 2
        Stage124Util.talkClick(h, 30608, Q, "30608-02.htm"); // Maria -> cond 3
        Stage124Util.talk(h, 30071, Q); // Lucas -> cond 4
        Stage124Util.talk(h, 30608, Q); // Maria -> cond 5
        Stage124Util.talkClick(h, 30609, Q, "30609-05.htm"); // Creta -> cond 6
        Stage124Util.talkClick(h, 30608, Q, "30608-08.htm"); // Maria -> cond 7
        Stage124Util.talkClick(h, 30609, Q, "30609-09.htm"); // Creta -> cond 8
        Stage124Util.talk(h, 30608, Q); // Maria -> cond 9
        Stage124Util.talkClick(h, 30071, Q, "30071-04.htm"); // Lucas -> cond 10
        Stage124Util.talk(h, 30608, Q); // Maria -> cond 11
        Stage124Util.huntCond(h, Q, 12, STAFF_B, 20580); // Leto Lizardman Warrior -> 5 Brown Scroll Scrap -> cond 12
        Stage124Util.talkClick(h, 30608, Q, "30608-14.htm"); // Maria -> cond 13
        Stage124Util.talk(h, 30070, Q); // Sylvain -> cond 14
        Stage124Util.talk(h, 30461, Q); // Mirien -> cond 15
        Stage124Util.talkClick(h, 30115, Q, "30115-03.htm"); // Jurek -> cond 16
        Stage124Util.huntItem(h, 2695, 5, STAFF_B, 20068); // Monster Eye Destroyer Skin x5
        Stage124Util.huntItem(h, 2696, 5, STAFF_B, 20269); // Breka Orc Shaman Necklace x5
        Stage124Util.huntItem(h, 2697, 2, STAFF_B, 20235, 20279); // Shackle Scalp x2
        h.awaitCond(Q, 17);
        Stage124Util.talk(h, 30115, Q); // Jurek -> cond 18
        Stage124Util.talkClick(h, 30461, Q, "30461-09.htm"); // Mirien -> cond 19
        Stage124Util.talkClick(h, 30610, Q, "30610-10.htm"); // Cronos -> cond 20
        Stage124Util.talkClick(h, 30111, Q, "30111-05.htm"); // Dieter -> cond 21
        Stage124Util.talkClick(h, 30609, Q, "30609-14.htm"); // Creta -> cond 22
        Stage124Util.talkClick(h, 30111, Q, "30111-09.htm"); // Dieter -> cond 23
        Stage124Util.talkClick(h, 30230, Q, "30230-02.htm"); // Edroc -> cond 24
        Stage124Util.talkClick(h, 30316, Q, "30316-02.htm"); // Raut -> cond 25 + Chapter 1
        Stage124Util.talkClick(h, 30611, Q, "30611-04.htm"); // Triff -> cond 26 + Triff Ring
        // Chapter 2: Valkon -> Maria -> Valkon
        Stage124Util.talkClick(h, 30103, Q, "30103-04.htm"); // Valkon -> Request
        Stage124Util.talk(h, 30608, Q); // Maria -> Crystal of Purity 2
        Stage124Util.talk(h, 30103, Q); // Valkon -> Chapter 2 (2707)
        // Chapter 3: Grandis (20554)
        Stage124Util.huntItem(h, 2708, 1, STAFF_B, 20554); // Chapter 3
        // Chapter 4: Poitan -> Casian -> hunt -> Casian
        Stage124Util.talk(h, 30458, Q); // Poitan -> Poitan Notes
        Stage124Util.talk(h, 30612, Q); // Casian -> cond 27
        Stage124Util.talkClick(h, 30612, Q, "30612-04.htm"); // Casian -> cond 28
        Stage124Util.huntItem(h, 2716, 10, STAFF_B, 20201); // Ghoul Skin x10
        Stage124Util.huntItem(h, 2717, 12, STAFF_B, 20158); // Medusa Blood x12
        Stage124Util.huntItem(h, 2718, 5, STAFF_B, 20552);  // Fettered Soul Ichor x5
        Stage124Util.huntItem(h, 2719, 5, STAFF_B, 20567);  // Enchanted Gargoyle Nail x5
        h.awaitCond(Q, 29);
        Stage124Util.talkClick(h, 30612, Q, "30612-07.htm"); // Casian -> cond 30 + Chapter 4
        Stage124Util.talkClick(h, 30610, Q, "30610-14.htm"); // Cronos -> cond 31 + Symbol of Cronos
        Stage124Util.talk(h, 30461, Q); // Mirien -> MARK_OF_SCHOLAR (2674)
        Stage124Util.assertMark(h, Q, 2674);
    }

    public static void runQ228(RetailProfessionNative h) throws Exception {
        final String Q = "Q00228_TestOfMagus";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30629, Q, "30629-04.htm"); // Rukal -> cond 1
        Stage124Util.talkClick(h, 30391, Q, "30391-02.htm"); // Parina -> cond 2
        Stage124Util.talkClick(h, 30612, Q, "30612-02.htm"); // Casian -> cond 3
        Stage124Util.huntItem(h, 2844, 1, STAFF_B, 27095); // Singing Flower Phantasm -> Golden Seed 1
        Stage124Util.huntItem(h, 2845, 1, STAFF_B, 27096); // Singing Flower Nightmare -> Golden Seed 2
        Stage124Util.huntItem(h, 2846, 1, STAFF_B, 27097); // Singing Flower Darkling -> Golden Seed 3
        h.awaitCond(Q, 4);
        Stage124Util.talkClick(h, 30629, Q, "30629-10.htm"); // Rukal -> cond 5
        // Water Undine (30413)
        Stage124Util.talk(h, 30413, Q);
        Stage124Util.huntItem(h, 2848, 20, STAFF_B, 20157, 20230, 20231, 20232, 20234); // Dazzling Drop x20
        Stage124Util.talk(h, 30413, Q); // -> Tone of Water
        // Flame Salamander (30411)
        Stage124Util.talk(h, 30411, Q);
        Stage124Util.huntItem(h, 2849, 5, STAFF_B, 27098); // Ghost Fire -> Flame Crystal x5
        Stage124Util.talk(h, 30411, Q); // -> Tone of Fire
        // Wind Sylph (30412)
        Stage124Util.talkClick(h, 30412, Q, "30412-02.htm");
        Stage124Util.huntItem(h, 2850, 20, STAFF_B, 20145); // Harpy Feather x20
        Stage124Util.huntItem(h, 2851, 10, STAFF_B, 20176); // Wyrm Wingbone x10
        Stage124Util.huntItem(h, 2852, 10, STAFF_B, 20553); // Windsus Mane x10
        Stage124Util.talk(h, 30412, Q); // -> Tone of Wind
        // Earth Snake (30409)
        Stage124Util.talkClick(h, 30409, Q, "30409-03.htm");
        Stage124Util.huntItem(h, 2853, 10, STAFF_B, 20564); // Enchanted Monstereye Shell x10
        Stage124Util.huntItem(h, 2854, 10, STAFF_B, 20565); // Enchanted Stone Golem Powder x10
        Stage124Util.huntItem(h, 2855, 10, STAFF_B, 20566); // Enchanted Iron Golem Scrap x10
        Stage124Util.talk(h, 30409, Q); // -> Tone of Earth + cond 6
        h.awaitCond(Q, 6);
        Stage124Util.talk(h, 30629, Q); // Rukal -> MARK_OF_MAGUS (2840)
        Stage124Util.assertMark(h, Q, 2840);
    }

    private static void doLaraList(RetailProfessionNative h, String Q) throws Exception {
        int list = h.player().getQuestState(Q).getInt("Lara");
        switch (list) {
            case 1 -> {
                Stage124Util.huntItem(h, 3338, 30, STAFF_B, 20555); // Sac of Redspores
                Stage124Util.huntItem(h, 3337, 30, STAFF_B, 20577, 20578, 20579, 20580, 20581, 20582); // Leto Lizardman Amulet
            }
            case 2 -> {
                Stage124Util.huntItem(h, 3339, 30, STAFF_B, 20600); // Karul Bugbear Totem
                Stage124Util.huntItem(h, 3340, 30, STAFF_B, 20563); // Shards of Manashen
            }
            case 3 -> {
                Stage124Util.huntItem(h, 3342, 30, STAFF_B, 20552); // Crimson Bloodstone
                Stage124Util.huntItem(h, 3341, 30, STAFF_B, 20267, 20268, 20269, 20270, 20271); // Breka Orc Totem
            }
            case 4 -> {
                Stage124Util.huntItem(h, 3345, 30, STAFF_B, 20553); // Tusk of Windsus
                Stage124Util.huntItem(h, 3343, 30, STAFF_B, 20192, 20193); // Talons of Tyrant
            }
            case 5 -> {
                Stage124Util.huntItem(h, 3344, 30, STAFF_B, 20089, 20090); // Wings of Droneant
                Stage124Util.huntItem(h, 3346, 30, STAFF_B, 20176); // Fangs of Wyrm
            }
            default -> throw new IllegalStateException("Unexpected Lara list: " + list);
        }
        Stage124Util.talk(h, 30063, Q); // Lara -> +2 Beginner Arcana (3353)
    }

    private static void ensureSummon(RetailProfessionNative h) throws Exception {
        var p = h.player();
        if (p.getSummon() == null || p.getSummon().isDead()) {
            p.setCurrentMp(p.getMaxMp());
            var sk = SkillData.getInstance().getSkill(1111, 4);
            p.useMagic(sk, true, false);
            h.waitFor(() -> p.getSummon() != null && !p.getSummon().isDead(), Duration.ofSeconds(15), "summon Kat the Cat");
        }
        Summon s = p.getSummon();
        int[][] buffs = {{7029, 4}, {1040, 3}, {1204, 2}, {1045, 6}};
        for (int[] b : buffs) {
            var sk = SkillData.getInstance().getSkill(b[0], b[1]);
            if (sk != null) sk.applyEffects(s, s);
        }
        s.setCurrentHpMp(s.getMaxHp(), s.getMaxMp());
    }

    private static void runDuel(RetailProfessionNative h, String Q, int summonerNpc, String startEvent, int duelMobId, String stateVar) throws Exception {
        Stage124Util.talkClick(h, summonerNpc, Q, startEvent);
        ensureSummon(h);
        Npc enemy = Stage124Util.findNpc(h, duelMobId);
        h.prepareNear(enemy, "q230_duel_" + duelMobId);
        Summon s = h.player().getSummon();
        s.teleToLocation(enemy.getX() + 30, enemy.getY(), enemy.getZ(), false);
        Thread.sleep(200);
        long deadline = System.nanoTime() + 40_000_000_000L;
        while (!enemy.isDead() && enemy.isSpawned() && System.nanoTime() < deadline) {
            h.ck(s != null && !s.isDead(), "summon died in duel " + duelMobId);
            if (s.getCurrentHp() < s.getMaxHp() * 0.6) s.setCurrentHp(s.getMaxHp());
            s.setTarget(enemy);
            s.doAttack(enemy);
            Thread.sleep(250);
        }
        h.ck(enemy.isDead() || !enemy.isSpawned(), "duel timeout " + duelMobId);
        h.waitFor(() -> h.player().getQuestState(Q).getInt(stateVar) == 6, Duration.ofSeconds(12), "duel victory " + stateVar);
        h.say("DUEL_AFTER_KILL", stateVar + "=" + h.player().getQuestState(Q).getInt(stateVar));
        Stage124Util.talk(h, summonerNpc, Q); // collect summoner's Arcana
        h.ck(h.player().getQuestState(Q).getInt(stateVar) == 7, "Duel failed for " + stateVar + " val=" + h.player().getQuestState(Q).getInt(stateVar));
    }

    public static void runQ230(RetailProfessionNative h) throws Exception {
        final String Q = "Q00230_TestOfTheSummoner";
        h.say("START", Q);
        Stage124Util.talkClick(h, 30634, Q, "30634-08.htm"); // Galatea -> cond 1
        Stage124Util.talkClick(h, 30063, Q, "30063-02.htm"); // Lara -> cond 2 + list 1
        doLaraList(h, Q); // 2 Beginner Arcana
        Stage124Util.talkClick(h, 30063, Q, "30063-04.htm"); // Lara -> list 2
        doLaraList(h, Q); // 4 Beginner Arcana
        Stage124Util.talkClick(h, 30063, Q, "30063-04.htm"); // Lara -> list 3
        doLaraList(h, Q); // 6 Beginner Arcana
        h.ck(h.count(3353) >= 6, "Need 6 Beginner Arcana, got " + h.count(3353));
        // 6 Summoner Duels
        runDuel(h, Q, 30635, "30635-04.htm", 27102, "Almors"); // Almors / Pako the Cat
        runDuel(h, Q, 30636, "30636-04.htm", 27103, "Camoniell"); // Camoniell / Unicorn Racer
        runDuel(h, Q, 30637, "30637-04.htm", 27104, "Belthus"); // Belthus / Shadow Turen
        runDuel(h, Q, 30638, "30638-04.htm", 27105, "Basilla"); // Basilla / Mimi the Cat
        runDuel(h, Q, 30639, "30639-04.htm", 27106, "Celestiel"); // Celestiel / Unicorn Phantasm
        runDuel(h, Q, 30640, "30640-04.htm", 27107, "Brynthea"); // Brynthea / Silhouette Tilfo
        h.awaitCond(Q, 4);
        if (h.player().getSummon() != null) h.player().getSummon().unSummon(h.player());
        Stage124Util.talk(h, 30634, Q); // Galatea -> MARK_OF_SUMMONER (3336)
        Stage124Util.assertMark(h, Q, 3336);
    }
}
