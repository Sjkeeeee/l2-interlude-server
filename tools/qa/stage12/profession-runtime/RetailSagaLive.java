import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.regex.Pattern;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.AbstractHtmlPacket;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

public final class RetailSagaLive {
    static String Q="Q00211_TrialOfTheChallenger";
    static final Pattern ACTION=Pattern.compile("action=\"bypass(?: -h)? ([^\"]+)\"",Pattern.CASE_INSENSITIVE);
    static final int[] QUEST_ITEMS={2628,2629,2630,2631,2632};
    static Player player;
    static String html="";
    static int actorId, transitions;
    static void ck(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
    static void say(String key,String body){System.out.println("SAGA_"+key+" "+body);System.out.flush();}
    static int count(Player p,int id){return p.getInventory().getInventoryItemCount(id,-1);}
    static int cond(){QuestState st=player.getQuestState(Q);return st==null?0:st.getCond();}
    static void state(int expected,String label)throws Exception {
        long end=System.nanoTime()+8_000_000_000L;
        while(cond()!=expected&&System.nanoTime()<end){ck(!player.isDead(),"actor died waiting "+label);Thread.sleep(100);}
        ck(cond()==expected,label+" expected cond "+expected+" got "+cond());
        say("STEP",label+" cond="+cond());transitions++;
    }
    static void bind() {
        var connection=new Connection<GameClient>(null,null,null,null){
            @Override public boolean isOpen(){return true;}
            @Override public String getRemoteAddress(){return "127.0.0.1";}
            @Override public void close(){}
        };
        var client=new GameClient(connection){
            @Override public void sendPacket(ServerPacket packet){
                if(packet!=null) {
                    packet.runImpl(getPlayer());
                    if(packet instanceof AbstractHtmlPacket h)html=h.getHtml();
                    if(packet instanceof org.l2jmobius.gameserver.network.serverpackets.AcquireSkillList) skillList=true;
                }
            }
            @Override public void closeNow(){}
        };
        connection.setClient(client);
        client.setAccountName(player.getAccountName());
        client.setPlayer(player);
        client.setConnectionState(ConnectionState.IN_GAME);
        player.setClient(client);
        player.setOnlineStatus(true,false);
    }
    static String text(String source) {
        return source.replaceAll("(?s)<[^>]*>"," ").replaceAll("\\s+"," ").trim();
    }
    static void page(String expected) throws Exception {
        var data=Files.readString(Path.of("data","scripts","quests",Q,expected+".htm"));
        String signature=text(data);
        String actual=text(html);
        ck(!actual.isEmpty()&&actual.contains(signature), "HTML expected="+expected+" actual="+actual.substring(0,Math.min(190,actual.length())));
        say("HTML",expected);
    }
    static boolean has(String command) {
        var m=ACTION.matcher(html);
        while(m.find())if(m.group(1).trim().equals(command))return true;
        return false;
    }
    static void click(Npc npc,String command) {
        ck(has(command),"missing native HTML action: "+command+" html="+text(html).substring(0,Math.min(190,text(html).length())));
        int origin=player.validateHtmlAction(command);
        ck(origin==0||origin==npc.getObjectId(),"action origin mismatch: "+origin+" expected "+npc.getObjectId());
        ck(npc.canInteract(player)&&player.getInstanceId()==npc.getInstanceId(),"native interaction gate "+npc.getId());
        html="";
        if(command.startsWith("npc_"+npc.getObjectId()+"_")) {
            npc.onBypassFeedback(player,command.substring(("npc_"+npc.getObjectId()+"_").length()));
        } else {
            var handler=org.l2jmobius.gameserver.handler.BypassHandler.getInstance().getHandler(command);
            ck(handler!=null,"missing native script handler "+command);
            handler.onCommand(command,player,npc);
        }
    }
    static void stepClick(Npc npc,String suffix){click(npc,"Script "+Q+" "+suffix+".htm");}
    static void chat(Npc npc) throws Exception {
        waitCalm(npc);
        player.setTarget(npc);
        ck(npc.canInteract(player),"cannot interact "+npc.getId());
        html="";
        npc.showChatWindow(player);
        String menu="npc_"+npc.getObjectId()+"_Script";
        click(npc,has(menu)?menu:"Script");
        String select=menu+" "+Q;
        if(has(select))click(npc,select);
        ck(!html.isBlank(),"no native quest HTML id="+npc.getId());
    }
    static void waitCalm(Npc npc)throws Exception{
        long deadline=System.nanoTime()+30_000_000_000L;
        while(!npc.canInteract(player)&&System.nanoTime()<deadline){
            ck(!player.isDead(),"actor died waiting for dialogue "+npc.getId());
            if(npc.getId()==30646){
                var guards=World.getVisibleObjectsInRange(player,Attackable.class,76,
                    q->(q.getId()==27111||q.getId()==27115)&&q.isSpawned()&&!q.isDead()&&q.getMostHated()==player);
                if(!guards.isEmpty()){
                    var guard=guards.getFirst();
                    if(GeoEngine.getInstance().canSeeTarget(player,guard)&&!player.isAttackingNow()){
                        player.setTarget(guard);player.doAttack(guard);
                        say("NATIVE_SELF_DEFENCE","before_Raldo id="+guard.getId()+" obj="+guard.getObjectId());
                    }
                }
            }
            Thread.sleep(150);
            if(!npc.isSpawned())break;
        }
        ck(npc.isSpawned()&&!npc.isDead(),"NPC disappeared before talk "+npc.getId());
        ck(npc.canInteract(player),"native interaction timeout npc="+npc.getId());
        say("INTERACT_GATE","npc="+npc.getId()+" canInteract=true combatFlag="+player.isInCombat());
    }
    static Npc nativeNpc(int id)throws Exception{
        long deadline=System.nanoTime()+6_000_000_000L;
        do{
            var found=new ArrayList<Npc>();
            for(var sp:SpawnTable.getInstance().getSpawns(id))for(var n:sp.getSpawnedNpcs())
                if(n.isSpawned()&&!n.isDead()&&World.findObject(n.getObjectId())==n)found.add(n);
            if(!found.isEmpty()){
                found.sort(Comparator.comparingInt(Npc::getX).thenComparingInt(Npc::getY).thenComparingInt(Npc::getZ));
                return found.getFirst();
            }
            Thread.sleep(100);
        }while(System.nanoTime()<deadline);
        throw new IllegalStateException("No live native spawn id="+id);
    }
    static void prepareNear(Npc n,String phase)throws Exception{
        ck(n.isSpawned()&&!n.isDead(),"subject not alive "+n.getId());
        if(player.calculateDistance3D(n)>140){
            int xa=n.getX()+28,ya=n.getY(),za=n.getZ();
            var g=GeoEngine.getInstance();
            if(g.hasGeo(xa,ya))za=g.getNearestZ(GeoEngine.getGeoX(xa),GeoEngine.getGeoY(ya),za);
            say("FIXTURE_RELOCATION",phase+" from="+player.getX()+","+player.getY()+","+player.getZ()+" to="+xa+","+ya+","+za
                +" npc="+n.getId()+" obj="+n.getObjectId()+" geo="+g.hasGeo(xa,ya));
            player.getAI().setIntentionIdle();
            player.teleToLocation(xa,ya,za,false);
            if(player.isTeleporting())player.onTeleported();
            Thread.sleep(150);
        }
        ck(player.calculateDistance3D(n)<=140,"fixture proximity failed "+n.getId()+" distance="+player.calculateDistance3D(n));
    }
    static void kill(Npc npc,String phase)throws Exception{
        ck(npc instanceof Attackable,"not attackable "+npc.getId());
        RetailLoadout.supply(player,1467);
        prepareNear(npc,phase);
        long oldXp=player.getExp();
        double hp=npc.getCurrentHp();
        ck(hp>0,"target not alive "+npc.getId());
        ck(!player.isGM()&&!player.isInvisible(),"invalid combat actor flags");
        player.setTarget(npc);
        long deadline=System.nanoTime()+45_000_000_000L;
        int attacks=0;
        while(!npc.isDead()&&System.nanoTime()<deadline){
            ck(!player.isDead(),"actor died at "+phase);
            potion();
            double distance=player.calculateDistance3D(npc);
            if(distance>500){prepareNear(npc,phase);continue;}
            if(GeoEngine.getInstance().canSeeTarget(player,npc)){
                player.doAttack(npc);attacks++;
            }else if(!player.isMoving()){
                player.moveToLocation(npc.getX(),npc.getY(),npc.getZ(),28);
            }
            Thread.sleep(150);
        }
        ck(npc.isDead()&&attacks>0,"normal attack failed "+phase+" hp="+npc.getCurrentHp()+" range="+player.calculateDistance3D(npc));
        potion();
        Thread.sleep(150);
        RetailLoadout.refresh(player,false);
        say("KILL",phase+" id="+npc.getId()+" obj="+npc.getObjectId()+" native_attacks="+attacks+" xp_delta="+(player.getExp()-oldXp)+" level="+player.getLevel());
    }
    static Npc newlyRaldo(Npc from,HashSet<Integer> before)throws Exception{
        long deadline=System.nanoTime()+5_000_000_000L;
        while(System.nanoTime()<deadline){
            var n=World.getVisibleObjectsInRange(player,Npc.class,600,
                q->q.getId()==30646&&!before.contains(q.getObjectId())&&q.isSpawned()&&q.calculateDistance3D(from)<=120);
            if(n.size()==1){say("QUEST_SPAWN","Raldo obj="+n.getFirst().getObjectId()+" from="+from.getId());return n.getFirst();}
            ck(n.size()<2,"ambiguous freshly spawned Raldo");Thread.sleep(75);
        }
        throw new IllegalStateException("Raldo did not spawn normally from "+from.getId());
    }
    static HashSet<Integer> raldoAt(Npc n) {
        var result=new HashSet<Integer>();
        for(var r:World.getVisibleObjectsInRange(n,Npc.class,600,q->q.getId()==30646))result.add(r.getObjectId());
        return result;
    }
    record Saga(String q,int prev,int next,int start,int dessert,int messenger,int pilgrim,int ally,int t1,int t2,int t3,int t4,int t5,int t6,int shrine,int m1,int archon,int m3,int mark,int rewardStone,int questToken,int trainer,int skill,boolean ketra){}
    static final Saga MOON=new Saga("Q00083_SagaOfTheMoonlightSentinel",24,102,30702,31627,31604,31640,31634,31646,31648,31652,31654,31655,31658,31641,27297,27232,27306,7498,7436,7106,30692,343,true);
    static final Saga DANCE=new Saga("Q00096_SagaOfTheSpectralDancer",34,107,31582,31623,31284,31284,31611,31646,31649,31653,31654,31655,31656,31284,27272,27245,27264,7511,7449,7092,31582,329,false);
    static volatile boolean skillList;
    static long lastPot,lastQuickPot,lastCpPot;
    static void potion(){
        if(player.isDead())return;
        long now=System.nanoTime();
        if(player.getCurrentCp()<player.getMaxCp()-150&&now-lastCpPot>=520_000_000L){
            var cp=player.getInventory().getItemByItemId(5592);
            if(cp!=null){
                var h=org.l2jmobius.gameserver.handler.ItemHandler.getInstance().getHandler(cp.getEtcItem());
                if(h!=null&&h.onItemUse(player,cp,false))lastCpPot=now;
            }
        }
        if(player.getCurrentHp()<player.getMaxHp()*0.90&&now-lastQuickPot>=520_000_000L){
            var q=player.getInventory().getItemByItemId(1540);
            if(q!=null){
                var h=org.l2jmobius.gameserver.handler.ItemHandler.getInstance().getHandler(q.getEtcItem());
                if(h!=null&&h.onItemUse(player,q,false))lastQuickPot=now;
            }
        }
        if(player.getCurrentHp()<player.getMaxHp()*0.95&&!player.isAffectedBySkill(2037)&&now-lastPot>=2_000_000_000L){
            var item=player.getInventory().getItemByItemId(1539);
            if(item!=null){
                var handler=org.l2jmobius.gameserver.handler.ItemHandler.getInstance().getHandler(item.getEtcItem());
                if(handler!=null&&handler.onItemUse(player,item,false))lastPot=now;
            }
        }
    }
    static void topOffHp(String phase)throws Exception {
        for(int i=0;i<10&&!player.isDead()&&(player.getCurrentHp()<player.getMaxHp()*0.88||player.getCurrentCp()<player.getMaxCp()*0.70);i++){
            if(findAggroAttacker()!=null)return;
            potion();
            Thread.sleep(540);
        }
        ck(!player.isDead(),"actor died recovering at "+phase);
    }
    static Attackable findAggroAttacker(){
        return World.getVisibleObjectsInRange(player,Attackable.class,400,
            a->a.isSpawned()&&!a.isDead()&&!a.isAffectedBySkill(4576)&&a.getInstanceId()==player.getInstanceId()&&a.getTarget()==player)
            .stream().min(Comparator.comparingDouble(a->player.calculateDistance3D(a))).orElse(null);
    }
    static void clearAggro(String phase)throws Exception {
        for(int i=0;i<4&&!player.isDead();i++){
            Attackable attacker=findAggroAttacker();
            if(attacker==null)break;
            kill(attacker,phase+"_aggro");
        }
    }
    static boolean await(java.util.function.BooleanSupplier f,long ms)throws Exception {long end=System.nanoTime()+ms*1_000_000L;do{if(f.getAsBoolean())return true;ck(!player.isDead(),"actor died");Thread.sleep(100);}while(System.nanoTime()<end);return f.getAsBoolean();}
    static Npc go(int id,String phase)throws Exception {var n=nativeNpc(id);prepareNear(n,phase+"_test_travel");return n;}
    static void event(Npc npc,String suffix){click(npc,"Script "+Q+" "+suffix);}
    static Npc talk(int id,String suffix)throws Exception {var n=go(id,Q);chat(n);if(suffix!=null)event(n,suffix);return n;}
    static void packet(org.l2jmobius.gameserver.network.clientpackets.ClientPacket p,int... args)throws Exception {
        var b=java.nio.ByteBuffer.allocate(args.length*4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for(int n:args)b.putInt(n);b.flip();p.init(player.getClient(),org.l2jmobius.commons.network.buffer.ReadBuffer.of(b));ck(p.read(),"native packet read");p.run();
    }
    static Npc local(java.util.Set<Integer> ids,int radius) {
        return World.getVisibleObjectsInRange(player,Npc.class,radius,n->ids.contains(n.getId())&&n.isSpawned()&&!n.isDead()&&n.getInstanceId()==player.getInstanceId()).stream().min(Comparator.comparingDouble(n->player.calculateDistance3D(n))).orElse(null);
    }
    static double farmScore(Npc m){
        int neighbors=World.getVisibleObjectsInRange(m,Attackable.class,450,
            a->a!=m&&a.isSpawned()&&!a.isDead()&&a.getInstanceId()==player.getInstanceId()).size();
        return neighbors*10_000.0+player.calculateDistance3D(m);
    }
    static Npc anyFarm(java.util.Set<Integer> ids,int radius){
        var near=World.getVisibleObjectsInRange(player,Npc.class,radius,
            n->ids.contains(n.getId())&&n.isSpawned()&&!n.isDead()&&!n.isAffectedBySkill(4576)&&n.getInstanceId()==player.getInstanceId());
        if(!near.isEmpty())return near.stream().min(Comparator.comparingDouble(RetailSagaLive::farmScore)).orElse(null);
        return ids.stream().flatMap(id->SpawnTable.getInstance().getSpawns(id).stream())
            .flatMap(spawn->spawn.getSpawnedNpcs().stream())
            .filter(m->m.isSpawned()&&!m.isDead()&&!m.isAffectedBySkill(4576)&&m.getInstanceId()==player.getInstanceId())
            .min(Comparator.comparingDouble(RetailSagaLive::farmScore)).orElse(null);
    }
    static Npc wide(int id){return World.getVisibleObjects().stream().filter(o->o instanceof Npc).map(o->(Npc)o).filter(n->n.getId()==id&&n.isSpawned()&&!n.isDead()&&n.getInstanceId()==player.getInstanceId()&&player.calculateDistance3D(n)<=5000).min(Comparator.comparingDouble(n->player.calculateDistance3D(n))).orElse(null);}
    static Npc dynamic(int id,long wait)throws Exception {ck(await(()->wide(id)!=null,wait),"native quest spawn absent "+id);return wide(id);}
    static void farm(String name,java.util.Set<Integer> ids,java.util.function.BooleanSupplier done)throws Exception {
        int kills=0;long started=System.nanoTime(),last=started;
        while(!done.getAsBoolean()){
            ck(System.nanoTime()-started<7_200_000_000_000L&&kills<2500,"farm bound "+name);
            Npc m=anyFarm(ids,3400);if(m==null){ck(System.nanoTime()-last<200_000_000_000L,"native pulls exhausted "+name);Thread.sleep(250);continue;}
            kill(m,name);clearAggro(name);topOffHp(name);last=System.nanoTime();if(++kills%25==0)say("PHASE",name+" kills="+kills+" state="+cond()+" items_7202_7203_7204="+count(player,7202)+"/"+count(player,7203)+"/"+count(player,7204));
        }
        say("FARM_DONE",name+" native_kills="+kills);
    }
    static void crystal()throws Exception {
        final String save=Q;Q="Q00624_TheFinestIngredientsPart1";talk(31521,"31521-02.htm");state(1,"Jeremy");
        farm("nepenthes",java.util.Set.of(21319),()->count(player,7202)==50);
        farm("bandersnatch",java.util.Set.of(21314),()->count(player,7203)==50);
        farm("atrox",java.util.Set.of(21317,21321),()->count(player,7204)==50);
        state(2,"Jeremy_loot_50_50_50");talk(31521,"31521-05.htm");ck(count(player,7080)==1&&count(player,7202)==0&&count(player,7203)==0&&count(player,7204)==0,"Ice Crystal turn-in");Q=save;
    }
    static void stone(boolean ketra)throws Exception {
        final String save=Q;
        int leader=ketra?31371:31378, priest=ketra?31372:31379, box=ketra?31561:31559;
        int sol=ketra?7216:7226,off=ketra?7217:7227;
        var soldiers=ketra?java.util.Set.of(21350,21351,21353,21354,21355):java.util.Set.of(21324,21325,21327,21328,21329);
        var officers=ketra?java.util.Set.of(21357,21358,21361,21362,21364,21369,21370):java.util.Set.of(21331,21332,21335,21336,21338,21343,21344);
        Q=ketra?"Q00605_AllianceWithKetraOrcs":"Q00611_AllianceWithVarkaSilenos";
        talk(leader,leader+"-04.htm");state(1,"alliance");go(ketra?21350:21324,"enemy_outpost");
        farm("soldiers_I",soldiers,()->count(player,sol)>=100);talk(leader,leader+"-12.html");state(2,"friendship_I");
        go(ketra?21350:21324,"enemy_outpost");farm("soldiers_II",soldiers,()->count(player,sol)>=200);
        farm("officers_II",officers,()->count(player,off)>=100);talk(leader,leader+"-15.html");state(3,"friendship_II");
        var merchant=go(30150,"true_Thief_Key_purchase");firstTalk(merchant);
        click(merchant,"npc_"+merchant.getObjectId()+"_Buy 3015000");long adena=player.getAdena();
        packet(new org.l2jmobius.gameserver.network.clientpackets.RequestBuyItem(),3015000,1,1661,1);
        ck(count(player,1661)==1&&player.getAdena()<adena,"real Thief Key purchase");
        Q=ketra?"Q00609_MagicalPowerOfWaterPart1":"Q00615_MagicalPowerOfFirePart1";
        talk(leader,leader+"-02.html");state(1,"power_accepted");talk(priest,null);state(2,"priest_task");
        talk(box,"open_box");state(3,"native_box");ck(count(player,1661)==0,"key consumed");
        talk(priest,null);ck(count(player,7081)==1,"native Wisdom Stone");Q=save;
    }
    static void firstTalk(Npc n)throws Exception {
        prepareNear(n,"npc_action");player.setTarget(n);html="";Thread.sleep(650);
        var b=java.nio.ByteBuffer.allocate(17).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putInt(n.getObjectId()).putInt(player.getX()).putInt(player.getY()).putInt(player.getZ()).put((byte)0).flip();
        var p=new org.l2jmobius.gameserver.network.clientpackets.Action();p.init(player.getClient(),org.l2jmobius.commons.network.buffer.ReadBuffer.of(b));ck(p.read(),"Action bytes");p.run();
        ck(await(()->!html.isBlank(),3000),"native first-talk missing");
    }
    static void equip(int id){var i=player.addItem(ItemProcessType.REWARD,id,1,null,false);ck(i!=null,"fixture gear missing "+id);player.useEquippableItem(i,false);ck(i.isEquipped(),"fixture gear refused "+id);}
    static void lastEncounter(Saga s)throws Exception {
        RetailLoadout.refresh(player,true);
        topOffHp("pre_tablet6");
        player.stopSkillEffects(org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType.REMOVED,7029);
        player.removeAutoSoulShot(1467);
        ck(!player.isAffectedBySkill(7029)&&!player.isInvisible()&&!player.isGM(),"final encounter unaccelerated");
        equip(2);talk(s.t6,"10-1");
        var foe=dynamic(s.m3,5000);var ally=dynamic(s.ally,5000);
        ck(foe!=ally&&cond()==17,"live native pair");
        long end=System.nanoTime()+55_000_000_000L;int swings=0;
        player.setTarget(foe);
        while(foe.isSpawned()&&!foe.isDead()&&System.nanoTime()<end){
            ck(!player.isDead(),"actor died on tablet six");
            if(player.getCurrentHp()<player.getMaxHp()*0.80)potion();
            if(player.getTarget()!=foe)player.setTarget(foe);
            if(player.getAI().getIntention()!=org.l2jmobius.gameserver.ai.Intention.ATTACK||player.getAI().getCastTarget()!=foe){
                player.getAI().setIntentionAttack(foe);swings++;
            }
            Thread.sleep(150);
        }
        var stAfter=player.getQuestState(Q);
        say("PHASE","tablet6_after_fight swings="+swings+" foeSpawned="+foe.isSpawned()+" foeDead="+foe.isDead()+" tab="+(stAfter==null?-1:stAfter.getInt("Tab"))+" quest0="+(stAfter==null?-1:stAfter.getInt("Quest0")));
        ck(swings>0,"no normal attack input");ck(ally.isSpawned()&&!ally.isDead(),"ally lost before native turn-in");
        firstTalk(ally);
        if(has("Script "+Q+" 4-1"))event(ally,"4-1");
        if(has("Script "+Q+" 4-3"))event(ally,"4-3");else if(has("Script "+Q+" 4-2"))event(ally,"4-2");
        state(18,"tablet_six_native_event");ck(count(player,s.rewardStone)==1,"tablet stone missing");
        talk(s.t6,"10-2");state(19,"tablet_six_done");
    }
    static void run(Saga s,boolean resumeTablet6)throws Exception {
        ck(Boolean.getBoolean("retail.saga.isolated"),"isolated only");new GameServer();
        ck(awaitStartup()&&org.l2jmobius.gameserver.custom.stage.ServerStage.currentName().equals("S"),"Stage S not registered");Q=s.q;
        var start=nativeNpc(s.start);
        player=Player.create(PlayerTemplateData.getInstance().getTemplate(s.prev),"sagaqa","Saganative",new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        ck(player!=null&&!player.isGM()&&!player.isInvisible(),"ordinary actor required");actorId=player.getObjectId();
        var xp=ExperienceData.getInstance();
        player.getStat().setLevel((byte)76);player.setExp((xp.getExpForLevel(76)+xp.getExpForLevel(77))/2);
        player.getStat().setSp(20_000_000);player.addItem(ItemProcessType.REWARD,57,100_000,null,false);
        player.addItem(ItemProcessType.REWARD,1539,40,null,false);
        player.setCurrentHpMp(player.getMaxHp(),player.getMaxMp());bind();player.spawnMe(start.getX()+28,start.getY(),start.getZ());
        RetailLoadout.stageS(player);
        RetailLoadout.assertQuestInventory(player);
        SkillData.getInstance().getSkill(7029,4).applyEffects(player,player);
        // Once, before any quest/world interaction: the upgraded gear/buffs raise maximum HP.
        player.setCurrentHpMp(player.getMaxHp(),player.getMaxMp());
        say("PHASE","initial full HP after loadout="+player.getCurrentHp()+"/"+player.getMaxHp());

        ck(player.getLevel()==76&&player.getPlayerClass().getId()==s.prev&&player.getBaseClass()==s.prev&&player.isAffectedBySkill(7029)&&!player.isInParty(),"S fixture before saga");
        ck(player.getQuestState(Q)==null&&count(player,7080)==0&&count(player,7081)==0&&count(player,s.mark)==0&&count(player,s.rewardStone)==0,"fresh state without quest items");
        say("PHASE",Q+" class="+s.prev+" level76 initial_SP_and_adena_fixture=true nongm=true resume_tablet6="+resumeTablet6);
        if(resumeTablet6){
            var quest=org.l2jmobius.gameserver.managers.ScriptManager.getInstance().getQuest(Integer.parseInt(Q.substring(1,6)));
            ck(quest!=null,"quest not registered "+Q);
            var st=quest.newQuestState(player);
            st.startQuest();
            st.setCond(17,false);
            st.set("Quest0","0");
            st.set("Tab","0");
            player.addItem(ItemProcessType.REWARD,s.questToken,1,null,false);
            say("STEP","resume_post_tablet5 cond="+cond());
            lastEncounter(s);
        }else{
            var n=talk(s.start,"0-1");event(n,"accept");state(1,"accepted");
            talk(s.messenger,"2-1");state(2,"messenger");talk(s.dessert,"1-3");state(3,"Ice_Crystal_request");
            crystal();talk(s.dessert,"1-4");state(4,"Ice_Crystal_consumed");ck(count(player,7080)==0,"7080 consumed");
            talk(s.messenger,"2-2");state(5,"first_commune");talk(s.t1,"5-1");state(6,"tablet_1");
            talk(s.t2,null);farm("guardians_10",java.util.Set.of(27214,27215,27216),()->cond()==7);
            talk(s.t2,"6-1");state(8,"tablet_2");talk(s.t3,"7-1");kill(dynamic(s.m1,6000),"tablet3_owned_solo");state(9,"tablet3_earned");
            talk(s.t3,"7-2");state(10,"tablet_3");n=talk(s.pilgrim,"3-5");event(n,s.ketra?"3-6":"3-7");state(s.ketra?11:12,"alliance_branch");
            stone(s.ketra);talk(s.pilgrim,"3-8");state(13,"Wisdom_consumed");ck(count(player,7081)==0,"7081 consumed");
            talk(s.t4,"8-1");state(14,"tablet_4");talk(s.shrine,"11-9");state(15,"Shrine");
            var pool=java.util.Set.of(21646,21647,21648,21649,21650,21651);
            go(21646,"Shrine_native_farm_entry");farm("HalishaMarks700",pool,()->count(player,s.mark)==700);
            ck(local(java.util.Set.of(s.archon),1200)==null,"archon before 701st kill");
            ck(await(()->anyFarm(pool,3400)!=null,200_000),"native 701st spawn");kill(anyFarm(pool,3400),"701st_Archon_trigger");
            ck(await(()->count(player,s.mark)==680,3000),"native trigger consumes 20 marks");
            kill(dynamic(s.archon,5000),"owned_Archon");state(16,"Archon_defeated");ck(count(player,s.mark)==0,"remaining marks consumed");
            talk(s.t5,"9-1");state(17,"tablet_5");lastEncounter(s);
        }
        long money=player.getAdena();int books=count(player,6622);
        talk(s.start,"0-2");ck(player.getQuestState(Q).isCompleted()&&player.getPlayerClass().getId()==s.next&&player.getBaseClass()==s.next
            &&player.getAdena()-money==5_000_000&&count(player,6622)==books+1&&count(player,s.questToken)==0,"actual native transfer+rewards");
        say("PHASE","native_class_change="+s.prev+"->"+s.next+" quest="+Q+" level="+player.getLevel());
        ck(player.getSkillLevel(s.skill)<1,"native class skill must not be prelearned");
        var t=go(s.trainer,"native skill trainer");firstTalk(t);skillList=false;
        click(t,"npc_"+t.getObjectId()+"_SkillList");ck(skillList&&player.getLastFolkNPC()==t&&player.getLearningClass().getId()==s.next,"native skill list not offered");
        long sp=player.getSp();packet(new org.l2jmobius.gameserver.network.clientpackets.RequestAcquireSkill(),s.skill,1,0);
        ck(player.getSkillLevel(s.skill)==1&&sp-player.getSp()==12_500_000,"native trainer acquisition and SP cost");
        player.store(false);player.setClient(null);player.deleteMe();
        try(var c=org.l2jmobius.commons.database.DatabaseFactory.getConnection();var q=c.prepareStatement("SELECT classid,base_class FROM characters WHERE charId=?")){
            q.setInt(1,actorId);try(var rs=q.executeQuery()){ck(rs.next()&&rs.getInt(1)==s.next&&rs.getInt(2)==s.next,"cold saga SQL");}
        }
        var reload=RetailProfessionNative.reloadPersistedActor(actorId);
        ck(reload.getPlayerClass().getId()==s.next&&reload.getBaseClass()==s.next&&reload.getQuestState(Q)!=null&&reload.getQuestState(Q).isCompleted()&&reload.getSkillLevel(s.skill)==1,"cold saga actor class/skill/quest");
        say("PASS",Q+" class="+s.next+" native_skill="+s.skill+" actual_npc_training=true");
    }
    static boolean awaitStartup()throws InterruptedException {for(int i=0;i<200&&LoginServerThread.getInstance().getServerName()==null;i++)Thread.sleep(100);return LoginServerThread.getInstance().getServerName()!=null;}
    public static void main(String[] args){try{ck((args.length==1||(args.length==2&&args[1].equals("tablet6")))&&(args[0].equals("83")||args[0].equals("96")),"83|96 [tablet6]");run(args[0].equals("83")?MOON:DANCE,args.length==2);System.exit(0);}catch(Throwable e){e.printStackTrace();System.exit(1);}}
}
