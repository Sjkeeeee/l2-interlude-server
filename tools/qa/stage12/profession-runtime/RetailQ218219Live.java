import java.time.Duration;
import org.l2jmobius.gameserver.entity.actor.Npc;
public final class RetailQ218219Live {
 static final String A="Q00218_TestimonyOfLife",B="Q00219_TestimonyOfFate";
 static Npc chat(RetailProfessionNative h,String q,int id,String pg)throws Exception{Npc n=h.nativeNpc(id);h.prepareNear(n,q+":"+pg);h.chat(n,q);h.page(q,pg);return n;}
 static void click(RetailProfessionNative h,String q,Npc n,String link,String output)throws Exception{h.questClick(n,q,link);h.page(q,output);}
 static void links(RetailProfessionNative h,String q,Npc n,String... ps)throws Exception{for(String p:ps)click(h,q,n,p,p);}
 static void c(RetailProfessionNative h,String q,int i)throws Exception{h.awaitCond(q,i);h.say("PHASE",q+" cond="+i);}
 static void kill(RetailProfessionNative h,int id,String s)throws Exception{h.kill(h.nativeNpc(id,java.util.Set.of(),Duration.ofSeconds(200)),s,1539);}
 static void hunt(RetailProfessionNative h,int item,int qty,int... ids)throws Exception{RetailStage12Hunt.items(h,item,qty,140,ids);}
 static void start(RetailProfessionNative h,String q,int cls,int mark){h.setScope(q.equals(A)?"Q218":"Q219");var p=h.player();h.ck(!p.isGM()&&!p.isInvisible()&&p.getLevel()==37&&p.getPlayerClass().getId()==cls&&p.getQuestState(q)==null&&h.count(mark)==0&&!p.getVariables().getBoolean("secondClassChange37",false),"not a fresh Lv37 native actor "+q);}
 static void diamonds(RetailProfessionNative h,int expected){h.ck(h.count(7562)==expected&&h.player().getVariables().getBoolean("secondClassChange37",false),"wrong first Lv37 diamond reward");}
 static void level38(RetailProfessionNative h,int id1,int id2)throws Exception{for(int i=0;i<180&&h.player().getLevel()<38;i++)kill(h,(i%2==0?id1:id2),"ordinary XP to 38");h.ck(h.player().getLevel()>=38,"level 38 gate not reached");}
 static void end(RetailProfessionNative h,String q,int mark,int diamonds,long xp0,long sp0,int wantXp,int wantSp){var p=h.player();h.ck(p.getQuestState(q).isCompleted()&&h.count(mark)==1&&h.count(7562)==diamonds,"completion/items "+q);long xp=p.getExp()-xp0,sp=p.getSp()-sp0;h.ck(xp==wantXp&&sp==wantSp,"turn-in XP/SP "+xp+"/"+sp);h.say("ROUTE_COMPLETE",q+" mark="+mark+" diamonds="+diamonds+" xp="+xp+" sp="+sp);}
 public static void q218(RetailProfessionNative h)throws Exception{
 start(h,A,19,3140);int d=h.count(7562)+102;
 click(h,A,chat(h,A,30460,"30460-03"),"30460-04","30460-04a");c(h,A,1);diamonds(h,d);
 links(h,A,chat(h,A,30154,"30154-01"),"30154-02","30154-04","30154-05","30154-06","30154-07");c(h,A,2);
 links(h,A,chat(h,A,30371,"30371-01"),"30371-02","30371-03");c(h,A,3);
 links(h,A,chat(h,A,30300,"30300-01"),"30300-02","30300-03","30300-04","30300-05","30300-06");c(h,A,4);
 hunt(h,3161,10,20550);hunt(h,3163,20,20176);hunt(h,3162,20,20082,20084,20086,20087,20088);c(h,A,5);
 links(h,A,chat(h,A,30300,"30300-08"),"30300-09","30300-10");c(h,A,6);
 chat(h,A,30371,"30371-06");c(h,A,7);
 links(h,A,chat(h,A,30419,"30419-01"),"30419-02","30419-03","30419-04");c(h,A,8);
 links(h,A,chat(h,A,30375,"30375-01"),"30375-02");c(h,A,9);
 hunt(h,3164,20,20233);hunt(h,3165,20,20145);c(h,A,10);
 chat(h,A,30375,"30375-04");c(h,A,11);chat(h,A,30419,"30419-06");c(h,A,12);
 var thalia=chat(h,A,30371,"30371-09");boolean low=h.player().getLevel()<38;
 click(h,A,thalia,"30371-11",low?"30371-10":"30371-11");if(low){c(h,A,13);level38(h,20145,20233);chat(h,A,30371,"30371-13");}c(h,A,14);
 links(h,A,chat(h,A,30655,"30655-01"),"30655-02");c(h,A,15);
 for(int id=3166;id<=3171;id++)hunt(h,id,1,20581,20582);
 for(int i=0;i<35&&h.cond(A)==15;i++)kill(h,i%2==0?20581:20582,"seventh Talin roll");c(h,A,16);
 chat(h,A,30655,"30655-04");c(h,A,17);chat(h,A,30371,"30371-16");c(h,A,18);
 var p=h.player();var spear=p.getInventory().getItemByItemId(3026);h.ck(spear!=null,"native Talin spear missing");p.useEquippableItem(spear,false);
 h.ck(p.getActiveWeaponItem()!=null&&p.getActiveWeaponItem().getId()==3026,"Talin spear not equipped");
 kill(h,27077,"Unicorn of Eva with Talin spear");c(h,A,19);h.ck(h.count(3159)==1&&h.count(3026)==0,"native tears and consumed spear");
 chat(h,A,30371,"30371-18");c(h,A,20);chat(h,A,30154,"30154-09");c(h,A,21);
 long xp=p.getExp(),sp=p.getSp();chat(h,A,30460,"30460-07");end(h,A,3140,d,xp,sp,104591,11250);
 }
 public static void q219(RetailProfessionNative h)throws Exception{
 start(h,B,32,3172);int d=h.count(7562)+98;
 var kaira=chat(h,B,30476,"30476-03");links(h,B,kaira,"30476-04");click(h,B,kaira,"30476-05","30476-05a");c(h,B,1);diamonds(h,d);
 chat(h,B,30614,"30614-01");c(h,B,2);kill(h,20144,"Kasandra remains");c(h,B,3);
 chat(h,B,30614,"30614-03");c(h,B,5);chat(h,B,30463,"30463-01");c(h,B,6);
 hunt(h,3178,10,20158);hunt(h,3179,10,20233);hunt(h,3180,10,20202);hunt(h,3181,10,20193,20192);hunt(h,3182,10,20234,20232,20157,20230);c(h,B,7);
 chat(h,B,30463,"30463-03");c(h,B,8);chat(h,B,30614,"30614-05");c(h,B,9);
 kaira=h.nativeNpc(30476);var before=h.nearbyNpcIds(kaira,30613,500);chat(h,B,30476,"30476-09");c(h,B,10);
 var spirit=h.newlySpawned(30613,kaira,before,500);h.prepareNear(spirit,"Alder Spirit");h.chat(spirit,B);h.page(B,"30613-01");c(h,B,11);h.waitFor(()->!spirit.isSpawned(),Duration.ofSeconds(5),"native Alder Spirit disappearance");
 links(h,B,chat(h,B,30114,"30114-01"),"30114-02","30114-04");c(h,B,12);chat(h,B,30210,"30210-01");c(h,B,13);
 kaira=chat(h,B,30476,"30476-11");boolean low=h.player().getLevel()<38;
 click(h,B,kaira,"30476-12",low?"30476-13":"30476-12");if(low){c(h,B,14);level38(h,20158,20233);chat(h,B,30476,"30476-12");}c(h,B,15);
 chat(h,B,30358,"30358-01");c(h,B,16);links(h,B,chat(h,B,30419,"30419-01"),"30419-02");c(h,B,17);
 links(h,B,chat(h,B,31845,"31845-01"),"31845-02");links(h,B,chat(h,B,31850,"31850-01"),"31850-02");
 hunt(h,3194,10,20554);hunt(h,3195,10,20600);hunt(h,3196,10,20270);hunt(h,3197,10,20582);hunt(h,3200,1,27079);
 chat(h,B,31845,"31845-04");chat(h,B,31850,"31850-04");links(h,B,chat(h,B,30419,"30419-04"),"30419-05");c(h,B,18);
 var p=h.player();long xp=p.getExp(),sp=p.getSp();chat(h,B,30358,"30358-04");end(h,B,3172,d,xp,sp,68183,1750);
 }
}
