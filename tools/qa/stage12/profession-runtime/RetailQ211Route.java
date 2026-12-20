import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.actor.Player;

public final class RetailQ211Route {
    static final String Q="Q00211_TrialOfTheChallenger";
    static final int[] QUEST_ITEMS={2628,2629,2630,2631,2632};

    private static void step(RetailProfessionNative h,int cond,String label)throws Exception {
        h.awaitCond(Q,cond);h.say("PATH",label+" cond="+cond);
    }
    public static void runQ211(Player player)throws Exception {
        runQ211(new RetailProfessionNative(player));
    }
    public static void runQ211(RetailProfessionNative h)throws Exception {
        h.setScope("Q211");
        Player player=h.player();
        int sourceClass=player.getPlayerClass().getId();
        int expectedDiamonds=61;
        long qualificationXp=ExperienceData.getInstance().getExpForLevel(36);
        h.ck((sourceClass==1||sourceClass==19||sourceClass==32)&&player.getLevel()==35
           &&!player.isInvisible()&&!player.isGM()&&player.isAffectedBySkill(7029)&&player.isSpawned(),
            "need live ordinary class 1/19/32 Lv35 with Super Haste 4 prepared by caller");
        h.ck(player.getExp()==qualificationXp-100,"prepare fixture XP once 100 below Lv36");
        h.ck(h.count(2627)==0&&h.count(7562)==0&&player.getQuestState(Q)==null
            &&!player.getVariables().getBoolean("secondClassChange35",false),"not a fresh Q211 actor");
        for(int id:QUEST_ITEMS)h.ck(h.count(id)==0,"seeded quest item "+id);
        var kash=h.nativeNpc(30644);
        h.prepareNear(kash,"Kash_start");
        h.chat(kash,Q);h.page(Q,"30644-03");h.questClick(kash,Q,"30644-04");h.page(Q,"30644-04");h.questClick(kash,Q,"30644-05");h.page(Q,"30644-05a");
        step(h,1,"accepted");h.ck(h.count(7562)==expectedDiamonds&&player.getVariables().getBoolean("secondClassChange35",false),"native diamonds not granted");
        var medusa=h.nativeNpc(27110,java.util.Set.of(),java.time.Duration.ofSeconds(300));h.kill(medusa,"Shyslassys");step(h,2,"Shyslassys");h.ck(h.count(2631)==1&&h.count(2632)==1,"loot 2631/2632");
        h.prepareNear(kash,"Kash_return");h.chat(kash,Q);h.page(Q,"30644-07");step(h,3,"Kash_return");h.ck(h.count(2631)==0&&h.count(2628)==1,"Kash exchange");
        var martien=h.nativeNpc(30645);h.prepareNear(martien,"Martien_start");h.chat(martien,Q);h.page(Q,"30645-01");h.questClick(martien,Q,"30645-02");
        step(h,4,"Martien_start");h.ck(h.count(2628)==0,"letter not consumed");
        h.kill(h.nativeNpc(27112,java.util.Set.of(),java.time.Duration.ofSeconds(300)),"Gorr");step(h,5,"Gorr");h.ck(h.count(2629)==1,"loot 2629");
        h.prepareNear(martien,"Martien_return");h.chat(martien,Q);h.page(Q,"30645-04");step(h,6,"Martien_return");h.ck(h.count(2629)==0,"eye1 not consumed");
        var baraham=h.nativeNpc(27113,java.util.Set.of(),java.time.Duration.ofSeconds(300));var old=h.nearbyNpcIds(baraham,30646,600);h.kill(baraham,"Baraham");step(h,7,"Baraham");h.ck(h.count(2630)==1,"loot 2630");
        var raldo=h.newlySpawned(30646,baraham,old,120);h.ck(player.calculateDistance3D(raldo)<=140,"Raldo not reachable near kill");
        h.chat(raldo,Q);h.page(Q,"30646-01");h.questClick(raldo,Q,"30646-02");h.page(Q,"30646-02");h.questClick(raldo,Q,"30646-03");h.page(Q,"30646-03");h.questClick(raldo,Q,"30646-04");
        step(h,8,"Raldo_agree");h.ck(h.count(2630)==0,"eye2 not consumed");
        var filaur=h.nativeNpc(30535);h.prepareNear(filaur,"Filaur_L35");
        h.ck(player.getLevel()==35,"Lv35 negative control was not reached");
        h.chat(filaur,Q);h.page(Q,"30535-03");step(h,8,"Filaur_L35_denied");
        h.kill(h.nativeNpc(20270),"ordinary_Breka_orc_L35_for_exp");h.ck(player.getLevel()==36&&player.getExp()>=qualificationXp,"ordinary native XP did not qualify");
        h.prepareNear(filaur,"Filaur_L36");h.chat(filaur,Q);h.page(Q,"30535-01");step(h,9,"Filaur_L36_qualified");
        var queen=h.nativeNpc(27114,java.util.Set.of(),java.time.Duration.ofSeconds(300));old=h.nearbyNpcIds(queen,30646,600);h.kill(queen,"Succubus_Queen");step(h,10,"Queen");
        var finalRaldo=h.newlySpawned(30646,queen,old,120);h.ck(finalRaldo.getObjectId()!=raldo.getObjectId(),"stale Raldo object");
        h.ck(player.calculateDistance3D(finalRaldo)<=140,"final Raldo not reachable near kill");
        h.chat(finalRaldo,Q);h.page(Q,"30646-07");
        h.ck(player.getQuestState(Q).isCompleted()&&h.count(2627)==1&&h.count(7562)==expectedDiamonds,"mark/complete status");
        for(int id:QUEST_ITEMS)h.ck(h.count(id)==0,"intermediate item retained "+id);
        h.ck(player.getPlayerClass().getId()==sourceClass&&player.getLevel()==36,"not a class change");
        player.store(false);
        h.say("COMPLETE","actor="+player.getObjectId()+" mark="+h.count(2627)+" diamonds="+h.count(7562)+" class="+sourceClass+" level="+player.getLevel());
    }
}

