import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Pattern;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.network.buffer.ReadBuffer;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.clientpackets.*;

final class RetailSecondFinish {
    enum Route {
        GL(1,2,30109,2734,"ElfHumanFighterChange2","30109-03.htm","2","30109-40.htm","30109-42.htm","Q00217_TestimonyOfTrust",229,72),
        SS(19,21,30109,3140,"ElfHumanFighterChange2","30109-27.htm","21","30109-68.htm","30109-70.htm","Q00218_TestimonyOfLife",235,72),
        BD(32,34,30474,3172,"DarkElfChange2","30474-05.html","1","30474-31.html","30474-33.html","Q00219_TestimonyOfFate",263,104);
        final int source,target,npc,mark,diamonds,duelistDiamonds;
        final String script,select,event,deny,success,raceQuest;
        Route(int s,int t,int n,int m,String rs,String ps,String e,String d,String ok,String q,int dj,int dd) {
            source=s;target=t;npc=n;mark=m;script=rs;select=ps;event=e;deny=d;success=ok;raceQuest=q;diamonds=dj;duelistDiamonds=dd;
        }
        int[] marks(){return new int[]{2627,mark,2762};}
    }
    interface Advance { void reach(int level)throws Exception; }
    private static final Pattern RUINS=Pattern.compile("action=\"bypass(?: -h)? ([^\"]+)\"[^>]*>\\s*Ruins of Agony(?: - (\\d+) Adena)?\\s*</a>",Pattern.CASE_INSENSITIVE);
    private static void state(RetailProfessionNative h,int level,int klass){
        var p=h.player();
        h.ck(p.getLevel()==level&&p.getPlayerClass().getId()==klass&&p.getBaseClass()==klass&&!p.isSubClassActive()&&!p.isGM()&&!p.isInvisible(),
                "unexpected actor state "+p.getLevel()+"/"+p.getPlayerClass().getId()+" expected "+level+"/"+klass);
    }
    private static void completed(RetailProfessionNative h,Player p,Route r){
        for(String q:new String[]{"Q00211_TrialOfTheChallenger",r.raceQuest,"Q00222_TestOfTheDuelist"}){
            var st=p.getQuestState(q);h.ck(st!=null&&st.isCompleted(),"missing native completed quest "+q);
        }
    }
    private static void packet(RetailProfessionNative h,ClientPacket packet,ByteBuffer payload){
        payload.flip();
        packet.init(h.player().getClient(),ReadBuffer.of(payload));
        h.ck(packet.read(),"native packet could not be decoded "+packet.getClass().getSimpleName());
        packet.run();
    }
    private static void dispatch(RetailProfessionNative h,ClientPacket packet,int... words){
        var payload=ByteBuffer.allocate(4*words.length).order(ByteOrder.LITTLE_ENDIAN);
        for(int word:words)payload.putInt(word);
        packet(h,packet,payload);
    }
    private static void click(RetailProfessionNative h,Npc n,String command)throws Exception{
        Thread.sleep(425); // Stock 300 ms native server bypass flood guard.
        h.ck(h.has(command)&&n.canInteract(h.player()),"native interaction/action missing: "+command);
        byte[] raw=(command+"\0").getBytes(StandardCharsets.UTF_16LE);
        packet(h,new RequestBypassToServer(),ByteBuffer.allocate(raw.length).order(ByteOrder.LITTLE_ENDIAN).put(raw));
    }
    private static void page(RetailProfessionNative h, Route r, String file)throws Exception{
        String expected=h.text(Files.readString(Path.of("data","scripts","village_master",r.script,file)));
        h.ck(!expected.isBlank(),"empty reference for "+file);
        h.waitFor(()->h.text(h.html()).contains(expected),Duration.ofSeconds(6),"native class page "+file);
    }
    private static void classDialog(RetailProfessionNative h,Npc n,Route r,String outcome)throws Exception{
        h.prepareNear(n,"class change qualification");
        h.show(n);click(h,n,"Script "+r.script);click(h,n,"Script "+r.script+" "+r.select);
        page(h,r,r.select);
        click(h,n,"Script "+r.script+" "+r.event);page(h,r,outcome);
        h.say("CLASS_DIALOG","route="+r+" page="+outcome+" classId="+h.player().getPlayerClass().getId());
    }
    private static boolean near(Player p,int x,int y,int z){
        return Math.hypot((double)p.getX()-x,(double)p.getY()-y)<=115&&Math.abs(p.getZ()-z)<=160;
    }
    private static void arrive(RetailProfessionNative h,int prior,int x,int y,int z)throws Exception{
        Player p=h.player();
        h.waitFor(()->h.teleportPackets>prior&&p.isTeleporting()&&near(p,x,y,z),Duration.ofSeconds(35),"native teleport/cast destination");
        dispatch(h,new Appearing());
        h.waitFor(()->!p.isTeleporting()&&p.isSpawned(),Duration.ofSeconds(5),"native Appearing acknowledgement");
        h.ck(near(p,x,y,z),"actual wrong landing");
        h.say("LANDING","xyz="+p.getX()+","+p.getY()+","+p.getZ());
    }
    private static void diamond(RetailProfessionNative h,Npc bella,int starting)throws Exception{
        h.prepareNear(bella,"Dimensional Diamond merchant");
        h.ck(h.count(7562)==starting&&h.count(7124)==0,"unexpected earned exchange balance");
        int listBefore=h.multiSellPackets;
        h.show(bella);click(h,bella,"npc_"+bella.getObjectId()+"_multisell 002");
        h.ck(h.multiSellPackets>listBefore,"no native MultiSellList packet");
        var list=h.player().getMultiSell();
        h.ck(list!=null&&list.getListId()==2&&list.getNpcObjectId()==bella.getObjectId(),"wrong native multisell context");
        var entry=list.getEntries().stream().filter(e->e.getIngredients().size()==1&&e.getProducts().size()==1&&
            e.getIngredients().stream().anyMatch(x->x.getItemId()==7562&&x.getItemCount()==8)&&
            e.getProducts().stream().anyMatch(x->x.getItemId()==7124&&x.getItemCount()==1)).findFirst().orElseThrow();
        dispatch(h,new MultiSellChoose(),list.getListId(),entry.getEntryId(),1);
        h.waitFor(()->h.count(7562)==starting-8&&h.count(7124)==1,Duration.ofSeconds(5),"native Diamond exchange");
        var scroll=h.player().getInventory().getItemByItemId(7124);
        int prior=h.teleportPackets;
        dispatch(h,new UseItem(),scroll.getObjectId(),0);
        arrive(h,prior,15633,142962,-2696);
        h.ck(h.count(7124)==0,"native scroll not consumed");
        h.say("DIAMOND","exact_delta=-8 scroll=+1_then_-1 destination=Dion");
    }
    private static void tp(RetailProfessionNative h,Npc bella,int level)throws Exception{
        h.prepareNear(bella,"Gatekeeper fee fixture "+level);
        h.show(bella);click(h,bella,"npc_"+bella.getObjectId()+"_showTeleports");
        var m=RUINS.matcher(h.html());h.ck(m.find(),"Ruins of Agony option was not emitted");
        int fee=m.group(2)==null?0:Integer.parseInt(m.group(2));
        h.ck(level==40?fee==0:fee==395||fee==790,"unexpected native fee "+fee);
        int prior=h.teleportPackets,balance=h.count(57);
        h.ck(balance>=fee,"inadequate ordinary travel adena");
        click(h,bella,m.group(1));arrive(h,prior,-41248,122848,-2904);
        h.ck(h.count(57)==balance-fee,"actual adena debit differs from menu");
        h.say("NORMAL_TP","level="+level+" adena_debit="+fee);
    }
    static void run(RetailProfessionNative h,Route r,Advance advance)throws Exception{
        h.ck(Boolean.getBoolean("retail.second.isolated")&&ServerStage.currentName().equals("C"),"isolated Stage C fixture only");
        Player p=h.player();
        state(h,39,r.source);completed(h,p,r);
        for(int mark:r.marks())h.ck(h.count(mark)==1,"missing earned mark "+mark);
        h.ck(h.count(7562)==r.diamonds&&h.count(8870)==0,"reward preconditions");
        for(int l:new int[]{35,37,39})h.ck(p.getVariables().getBoolean("secondClassChange"+l,false),"missing Diamond memo "+l);
        Npc master=h.nativeNpc(r.npc);
        classDialog(h,master,r,r.deny);state(h,39,r.source);
        for(int mark:r.marks())h.ck(h.count(mark)==1,"premature mark removal");
        advance.reach(40);state(h,40,r.source);
        classDialog(h,master,r,r.success);state(h,40,r.target);
        for(int mark:r.marks())h.ck(h.count(mark)==0,"mark retained "+mark);
        h.ck(h.count(8870)==15,"15 C-grade coupons missing");
        h.say("PHASE","native_class_change route="+r+" from="+r.source+" to="+r.target+" level=40 redeemed_marks=3 coupons=15");
        int id=p.getObjectId(),money=h.count(57);
        h.ck(Disconnection.of(p.getClient(),p).storeAndDelete(),"normal logout failed");
        try(var c=DatabaseFactory.getConnection();var q=c.prepareStatement("SELECT classid,base_class FROM characters WHERE charId=?")){
            q.setInt(1,id);
            try(var rs=q.executeQuery()){h.ck(rs.next()&&rs.getInt(1)==r.target&&rs.getInt(2)==r.target,"cold SQL classid/base_class mismatch");}
        }
        var fresh=RetailProfessionNative.reloadPersistedActor(id);
        h.ck(fresh.getLevel()==40&&fresh.getPlayerClass().getId()==r.target&&fresh.getBaseClass()==r.target,"cold load class lost");
        completed(h,fresh,r);
        for(int mark:r.marks())h.ck(h.count(fresh,mark)==0,"reloaded mark "+mark);
        h.ck(h.count(fresh,7562)==r.diamonds&&h.count(fresh,7124)==0&&h.count(fresh,8870)==15&&h.count(fresh,57)==money,"reloaded inventory mismatch");
        h.say("SECOND_FINISH_PASS","route="+r+" sql_reload=true classId="+r.target+" earned_diamonds="+r.diamonds);
    }
}
