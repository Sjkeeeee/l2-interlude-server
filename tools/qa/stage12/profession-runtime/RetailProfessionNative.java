import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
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

public final class RetailProfessionNative {

    private final Player player;
    private volatile String html="";
    public volatile int multiSellPackets, teleportPackets, skillListPackets;
    private String scope="PROF";
    public RetailProfessionNative(Player player) { this.player=player; bind(); }
    public Player player(){return player;}
    public static Player reloadPersistedActor(int actorId) {
        var player=Player.load(actorId);
        if(player==null)throw new IllegalStateException("actor restore failed "+actorId);
        org.l2jmobius.gameserver.mechanics.script.Quest.playerEnter(player);
        return player;
    }
    public String html(){return html;}
    public void setScope(String scope){this.scope=scope;}
    public int count(int id){return count(player,id);}
    public int cond(String quest){var st=player.getQuestState(quest);return st==null?0:st.getCond();}
    public void waitFor(BooleanSupplier condition,Duration timeout,String label)throws Exception{
        long end=System.nanoTime()+timeout.toNanos();
        while(!condition.getAsBoolean()&&System.nanoTime()<end){
            ck(!player.isDead(),"actor died waiting "+label);Thread.sleep(100);
        }
        ck(condition.getAsBoolean(),"timeout "+label);
    }
    public void awaitCond(String quest,int expected)throws Exception {
        waitFor(()->cond(quest)==expected,Duration.ofSeconds(8),quest+" cond "+expected);
        say("STEP","cond="+expected);
    }
    public void awaitItem(int itemId,int expected)throws Exception {
        waitFor(()->count(itemId)==expected,Duration.ofSeconds(8),"item "+itemId+" expected "+expected);
    }
    public boolean useItem(int id) {
        var item=player.getInventory().getItemByItemId(id);
        if(item==null||item.getEtcItem()==null)return false;
        var handler=org.l2jmobius.gameserver.handler.ItemHandler.getInstance().getHandler(item.getEtcItem());
        return handler!=null&&handler.onItemUse(player,item,false);
    }
    public List<Npc> liveNpcs(Collection<Integer> ids,Set<Integer> excludedObjectIds) {
        var found=new ArrayList<Npc>();
        var objects=new HashSet<Integer>();
        for(int id:ids)for(var sp:SpawnTable.getInstance().getSpawns(id))for(var n:sp.getSpawnedNpcs())
            if(n.getInstanceId()==player.getInstanceId()&&n.isSpawned()&&!n.isDead()&&
               !excludedObjectIds.contains(n.getObjectId())&&objects.add(n.getObjectId())&&
               World.findObject(n.getObjectId())==n)found.add(n);
        found.sort(Comparator.comparingInt(Npc::getId).thenComparingInt(Npc::getX)
            .thenComparingInt(Npc::getY).thenComparingInt(Npc::getZ).thenComparingInt(Npc::getObjectId));
        return List.copyOf(found);
    }
    public Npc nativeNpc(int id)throws Exception{return nativeNpc(id,Set.of(),Duration.ofSeconds(8));}
    public Npc nativeNpc(int id,Set<Integer> excludedObjectIds,Duration timeout)throws Exception{
        long deadline=System.nanoTime()+timeout.toNanos();
        do {
            var found=liveNpcs(List.of(id),excludedObjectIds);
            if(!found.isEmpty())return found.getFirst();
            Thread.sleep(125);
        }while(System.nanoTime()<deadline);
        throw new IllegalStateException("no live native npc id="+id+" excluded="+excludedObjectIds);
    }
    public HashSet<Integer> nearbyNpcIds(Npc anchor,int id,int distance){
        var set=new HashSet<Integer>();
        for(var n:World.getVisibleObjectsInRange(anchor,Npc.class,distance, q->q.getId()==id))set.add(n.getObjectId());
        return set;
    }
    public Npc newlySpawned(int id,Npc anchor,Set<Integer> before,int distance)throws Exception {
        long deadline=System.nanoTime()+5_000_000_000L;
        while(System.nanoTime()<deadline){
            var n=World.getVisibleObjectsInRange(player,Npc.class,600,
                q->q.getId()==id&&!before.contains(q.getObjectId())&&q.isSpawned()&&!q.isDead()&&
                   q.calculateDistance3D(anchor)<=distance);
            if(n.size()==1){say("QUEST_SPAWN","id="+id+" obj="+n.getFirst().getObjectId()+" from="+anchor.getId());return n.getFirst();}
            ck(n.size()<2,"ambiguous new NPC "+id);
            Thread.sleep(75);
        }
        throw new IllegalStateException("native NPC not spawned id="+id+" during "+anchor.getId());
    }
    private static final Pattern ACTION=Pattern.compile("action=\"bypass(?: -h)? ([^\"]+)\"",Pattern.CASE_INSENSITIVE);
    public void ck(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
    public void say(String key,String body){System.out.println(scope+"_"+key+" "+body);System.out.flush();}
    public int count(Player p,int id){return p.getInventory().getInventoryItemCount(id,-1);}
    private void bind() {
        ck(player.getClient()==null,"refusing to replace non-fixture client; reuse shared context");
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
                    if(packet instanceof org.l2jmobius.gameserver.network.serverpackets.MultiSellList)multiSellPackets++;
                    if(packet instanceof org.l2jmobius.gameserver.network.serverpackets.AcquireSkillList)skillListPackets++;
                    if(packet instanceof org.l2jmobius.gameserver.network.serverpackets.TeleportToLocation)teleportPackets++;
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
    public String text(String source) {
        return source.replaceAll("(?s)<[^>]*>"," ").replaceAll("\\s+"," ").trim();
    }
    public void page(String quest,String expected) throws Exception {
        var data=Files.readString(Path.of("data","scripts","quests",quest,expected+".htm"));
        String signature=text(data);
        String actual=text(html);
        ck(!actual.isEmpty()&&actual.contains(signature), "HTML expected="+expected+" actual="+actual.substring(0,Math.min(190,actual.length())));
        say("HTML",expected);
    }
    public boolean has(String command) {
        var m=ACTION.matcher(html);
        while(m.find())if(m.group(1).trim().equals(command))return true;
        return false;
    }
    public void click(Npc npc,String command) {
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
    public void questClick(Npc npc,String quest,String suffix){click(npc,"Script "+quest+" "+(suffix.endsWith(".htm")?suffix:suffix+".htm"));}
    public void show(Npc npc) throws Exception {
        waitFor(() -> npc.isSpawned() && npc.canInteract(player),Duration.ofSeconds(8),"native interaction gate npc="+npc.getId());
        player.setTarget(npc);
        html="";
        Thread.sleep(650);
        var b=java.nio.ByteBuffer.allocate(17).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putInt(npc.getObjectId()).putInt(player.getX()).putInt(player.getY()).putInt(player.getZ()).put((byte)0).flip();
        var action=new org.l2jmobius.gameserver.network.clientpackets.Action();
        action.init(player.getClient(),org.l2jmobius.commons.network.buffer.ReadBuffer.of(b));
        ck(action.read(),"native Action decode");
        action.run();
        waitFor(()->!html.isBlank(),Duration.ofSeconds(6),"native NPC Action HTML id="+npc.getId());
    }
    public void chat(Npc npc,String quest) throws Exception {
        waitFor(() -> npc.isSpawned() && npc.canInteract(player),Duration.ofSeconds(8),"native interaction gate npc="+npc.getId());
        player.setTarget(npc);
        ck(npc.canInteract(player),"cannot interact "+npc.getId());
        html="";
        String menu="npc_"+npc.getObjectId()+"_Script";
        // Scripted trainers often have no generic trainer/<id>.htm. Use native first talk instead.
        boolean nativeFirstTalk = npc.getId()==30464 || npc.getId()==30375 || npc.getId()==30476;
        if(nativeFirstTalk)show(npc);
        else npc.showChatWindow(player);
        if(!nativeFirstTalk||has(menu)||has("Script")){
            click(npc,has(menu)?menu:"Script");
            waitFor(()->!html.isBlank(),Duration.ofSeconds(5),"NPC quest menu "+npc.getId());
        }
        String select=menu+" "+quest;
        if(has(select)){
            click(npc,select);
            waitFor(()->!html.isBlank(),Duration.ofSeconds(5),"NPC quest page "+npc.getId());
        }
        ck(!html.isBlank(),"no native quest HTML id="+npc.getId());
    }

    public void prepareNear(Npc n,String phase)throws Exception{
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
    public void kill(Npc npc,String phase)throws Exception{
        kill(npc,phase,0);
    }
    public void kill(Npc npc,String phase,int healingItem)throws Exception{
        ck(npc instanceof Attackable,"not attackable "+npc.getId());
        if(healingItem>0){RetailLoadout.supply(player,1463);RetailLoadout.refresh(player,false);}
        if(healingItem>0 && player.getCurrentHp()<player.getMaxHp()*0.87){
            RetailLoadout.supportRecovery(player,0.93);
        }
        prepareNear(npc,phase);
        long oldXp=player.getExp();
        double hp=npc.getCurrentHp();
        ck(hp>0,"target not alive "+npc.getId());
        ck(!player.isGM()&&!player.isInvisible(),"invalid combat actor flags");
        player.setTarget(npc);
        long deadline=System.nanoTime()+12_000_000_000L;
        int attacks=0;
        while(!npc.isDead()&&System.nanoTime()<deadline){
            ck(!player.isDead(),"actor died at "+phase);
            if(healingItem>0&&player.getCurrentHp()<player.getMaxHp()*0.72)useItem(healingItem);
            if(healingItem>0&&player.getCurrentHp()<player.getMaxHp()*0.47)RetailLoadout.supportRecovery(player,0.90);
            double distance=player.calculateDistance3D(npc);
            if(distance>80&&distance<=500&&GeoEngine.getInstance().canSeeTarget(player,npc)){
                player.moveToLocation(npc.getX(),npc.getY(),npc.getZ(),28);
                Thread.sleep(140);
                continue;
            }
            if(distance<=80&&GeoEngine.getInstance().canSeeTarget(player,npc)){
                player.doAttack(npc);attacks++;
            }
            Thread.sleep(375);
        }
        ck(npc.isDead()&&attacks>0,"normal attack failed "+phase+" hp="+npc.getCurrentHp()+" range="+player.calculateDistance3D(npc));
        Thread.sleep(400);
        say("KILL",phase+" id="+npc.getId()+" obj="+npc.getObjectId()+" native_attacks="+attacks+" xp_delta="+(player.getExp()-oldXp)+" level="+player.getLevel());
    }
}

