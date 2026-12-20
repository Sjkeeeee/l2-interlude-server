import java.time.Duration;
import java.util.Comparator;
import java.util.List;

public final class RetailQ222Route {
    private static final String Q="Q00222_TestOfTheDuelist";
    private static final int[][] FIRST={
        {20085,2768,10},{20090,2769,10},{20234,2770,10},{20202,2771,10},{20270,2772,10},
        {20552,2773,10},{20582,2774,10},{20564,2775,10},{20601,2776,10},{20602,2777,10}};
    private static final int[][] LAST={
        {20214,2779,3},{20217,2780,3},{20554,2781,3},{20588,2782,3},{20604,2783,3}};
    private static void collect(RetailProfessionNative h,int[][] table)throws Exception{
        for(var row:table){
            int monster=row[0],item=row[1],required=row[2];
            h.ck(h.count(item)==0,"unexpected pre-existing item "+item);
            for(int i=1;i<=required;i++){
                if(monster==20090 && i==6){
                    // Nine native slots exist, so ten creditable kills need a natural respawn.
                    // Schedule the wait before exhausting all slots; do not idle in the nest.
                    h.prepareNear(h.nativeNpc(30256),"Noble_Ant_Leader_scheduled_respawn_wait");
                    h.say("PHASE","Noble Ant Leader first wave=5, waiting for natural respawn outside the nest; no HP checks or healing");
                    h.waitFor(()->h.liveNpcs(List.of(monster),java.util.Set.of()).size()>=5,
                        Duration.ofSeconds(110),"natural Noble Ant Leader respawn");
                }
                var targets=h.liveNpcs(List.of(monster),java.util.Set.of());
                var next=targets.stream().min(Comparator.comparingDouble(n->h.player().calculateDistance3D(n)))
                    .orElse(null);
                if(next==null)next=h.nativeNpc(monster,java.util.Set.of(),Duration.ofSeconds(200));
                h.kill(next,"item_"+item+"_"+i+"_of_"+required,1539);
                h.awaitItem(item,i);
            }
            h.say("PHASE","native_item="+item+" count="+required+" mob="+monster);
        }
    }
    public static void run(RetailProfessionNative h)throws Exception{
        h.setScope("Q222");
        var p=h.player();
        int expected=p.getPlayerClass().getId()==32?104:72;
        h.ck(p.getLevel()==39 && p.getQuestState(Q)==null && h.count(2762)==0
            && !p.getVariables().getBoolean("secondClassChange39",false),"fresh Q222 Lv39");
        long old=h.count(7562);
        var kaien=h.nativeNpc(30623);
        h.prepareNear(kaien,"Kaien_accept");h.chat(kaien,Q);h.page(Q,"30623-03");
        for(String event:List.of("30623-04","30623-06","30623-07"))h.questClick(kaien,Q,event);
        h.awaitCond(Q,2);
        h.ck(h.count(7562)-old==expected&&p.getVariables().getBoolean("secondClassChange39",false),"native diamonds");
        for(int i=2763;i<=2767;i++)h.ck(h.count(i)==1,"missing native order "+i);
        h.say("PHASE","accepted level=39 diamonds="+expected);
        collect(h,FIRST);h.awaitCond(Q,3);
        h.prepareNear(kaien,"Kaien_first_turnin");h.chat(kaien,Q);h.page(Q,"30623-13");
        h.questClick(kaien,Q,"30623-15");h.questClick(kaien,Q,"30623-16");h.awaitCond(Q,4);
        for(var row:FIRST)h.ck(h.count(row[1])==0,"first drops not consumed");
        h.awaitItem(2778,1);
        collect(h,LAST);h.awaitCond(Q,5);
        h.prepareNear(kaien,"Kaien_last_turnin");h.chat(kaien,Q);h.page(Q,"30623-18");
        h.ck(p.getQuestState(Q).isCompleted() && h.count(2762)==1 && h.count(2778)==0,"mark not awarded");
        for(var row:LAST)h.ck(h.count(row[1])==0,"final drops not consumed");
        h.say("COMPLETE","actor="+p.getObjectId()+" native_mark=2762 diamonds="+expected);
    }
}
