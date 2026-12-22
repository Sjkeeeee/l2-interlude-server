import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.commons.network.buffer.ReadBuffer;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.Disconnection;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.clientpackets.ClientPacket;
import org.l2jmobius.gameserver.network.clientpackets.RequestBypassToServer;
import org.l2jmobius.gameserver.network.clientpackets.Say2;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

public final class RetailPlayerMenuLive {
    private static final int X=70400,Y=100300,Z=-3514;
    private static final String SHARED="192.0.2.10"; // fixture-only RFC 5737, never printed
    private static final AtomicReference<String> html=new AtomicReference<>();
    private static final ArrayList<Player> players=new ArrayList<>();
    private static void ck(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    private static void spawnPlayer(Player p,String peer,boolean detached,boolean capture){
        if(peer!=null){
            Connection<GameClient> c=new Connection<>(null,null,null,null){
                @Override public boolean isOpen(){return true;}
                @Override public String getRemoteAddress(){return peer;}
                @Override public void close(){}
            };
            GameClient wire=new GameClient(c){
                @Override public void sendPacket(ServerPacket packet){
                    if(packet==null)return;
                    if(capture&&packet instanceof NpcHtmlMessage page)html.set(page.getHtml());
                    packet.runImpl(getPlayer());
                }
                @Override public void closeNow(){}
            };
            c.setClient(wire);wire.setAccountName(p.getAccountName());wire.setPlayer(p);wire.setConnectionState(ConnectionState.IN_GAME);
            wire.setDetached(detached);p.setClient(wire);
        }
        p.setEnteredWorld();p.setOnlineStatus(true,false);p.spawnMe(X,Y,Z);players.add(p);
    }
    private static Player create(String account,String name,String peer,boolean detached,boolean capture){
        Player p=Player.create(PlayerTemplateData.getInstance().getTemplate(0),account,name,new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        ck(p!=null&&!p.isGM(),"ordinary fixture character");
        spawnPlayer(p,peer,detached,capture);
        return p;
    }
    private static void packet(Player p,ClientPacket packet,String text,boolean chat) throws InterruptedException {
        Thread.sleep(650); // respect stock chat/bypass flood gate; no production setting overrides
        ByteBuffer b=ByteBuffer.allocate(2*(text.length()+1)+(chat?4:0)).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<text.length();i++) b.putChar(text.charAt(i));
        b.putChar((char)0);
        if(chat) b.putInt(ChatType.GENERAL.getClientId());
        b.flip();
        packet.init(p.getClient(),ReadBuffer.of(b));
        ck(packet.read(),"normal client packet decoding");
        packet.run();
    }
    private static void chat(Player p,String text) throws InterruptedException {
        packet(p,new Say2(),text,true);
    }
    private static void click(Player p,String action) throws InterruptedException {
        ck(p.validateHtmlAction(action)==0,"native HTML action absent from actual emitted menu");
        packet(p,new RequestBypassToServer(),action,false);
    }
    private static boolean await(java.util.function.BooleanSupplier check,long ms) throws InterruptedException {
        long end=System.nanoTime()+ms*1_000_000;
        do{if(check.getAsBoolean())return true;Thread.sleep(60);}while(System.nanoTime()<end);
        return check.getAsBoolean();
    }
    private static Monster mob(Player player){
        try{
            final Spawn s=new Spawn(20099);
            // This test measures experience, not pathfinding. Start in melee reach
            // of this player object, including immediately after an SQL reload.
            s.setXYZ(player.getX()+30,player.getY(),player.getZ());
            final Monster m=s.doSpawn(false).asMonster();s.stopRespawn();return m;
        }catch(Exception e){throw new IllegalStateException("native mob spawn fixture",e);}
    }
    private static void mobReward(Player p,boolean allow) throws Exception {
        Monster m=mob(p);
        try{
            long xp=p.getExp(),sp=p.getStat().getSp();
            ck(!p.isDead(),"D test player's HP not safe");
            p.setCurrentHp(p.getMaxHp()); // reset health between independent QA windows
            p.setTarget(m);
            p.getAI().setIntentionAttack(m);
            if (!await(()->m.isDead()||p.isDead(),18000) || !m.isDead() || p.isDead()) {
                throw new AssertionError("native timed attacks must kill the monster: playerHp=" + p.getCurrentHp()
                    + ", mobHp=" + m.getCurrentHp() + ", player=" + p.getLocation() + ", mob=" + m.getLocation()
                    + ", intention=" + p.getAI().getIntention() + ", attacking=" + p.isAttackingNow()
                    + ", skillsDisabled=" + p.isAllSkillsDisabled() + ", controlBlocked=" + p.isControlBlocked()
                    + ", weaponEquipped=" + (p.getActiveWeaponInstance() != null));
            }
            ck(await(()->p.getStat().getSp()>sp,2000),"real NPC death and SP reward required");
            long dx=p.getExp()-xp, ds=p.getStat().getSp()-sp;
            ck(allow?dx>0:dx==0,"mob XP award wrong");
            System.out.printf("RETAIL_MENU_REWARD mob=20099 lock=%s xp_delta=%d sp_delta=%d real_player_combat=true%n",!allow,dx,ds);
        }finally{p.abortAttack();p.getAI().setIntentionActive();if(m.isSpawned())m.deleteMe();}
    }
    private static void equip(Player p) {
        var weapon=p.addItem(ItemProcessType.REWARD,2,1,null,false); // ordinary no-grade Long Sword
        ck(weapon!=null,"ordinary weapon");
        p.useEquippableItem(weapon,false);
        ck(weapon.isEquipped(),"ordinary weapon equip");
    }
    private static void questTurnIn(Player p,boolean allow) throws Exception {
        var q=ScriptManager.getInstance().getQuest(261);
        ck(q!=null,"Q261 must be loaded");
        var s=new Spawn(30222);s.setXYZ(p.getX()+30,p.getY(),p.getZ()); var n=s.doSpawn(false);s.stopRespawn();
        try {
            var st=q.getQuestState(p,true);st.startQuest();
            Quest.giveItems(p,1087,8);st.setCond(2); // separately labelled prepared turn-in, no hunt claim
            long xp=p.getExp(),adena=p.getInventory().getInventoryItemCount(57,-1);
            String page=q.onTalk(n,p);
            long e=p.getExp()-xp,a=p.getInventory().getInventoryItemCount(57,-1)-adena;
            ck("30222-05.htm".equals(page)&&a==1000&&p.getInventory().getInventoryItemCount(1087,-1)==0
                && e==(allow?2000:0),"native Q261 reward/consumption");
            System.out.printf("RETAIL_MENU_QUEST q261=true mode=prepared_native_turnin lock=%s xp_delta=%d adena_delta=%d objective_items_consumed=true%n",!allow,e,a);
        } finally {if(n.isSpawned())n.deleteMe();}
    }
    private static void lockedQuest(Player p){
        long xp=p.getExp(),sp=p.getStat().getSp(),adena=p.getInventory().getInventoryItemCount(57,-1);
        Quest.addExpAndSp(p,100,10);
        Quest.giveItems(p,57,1);
        ck(p.getExp()==xp&&p.getStat().getSp()>sp&&p.getInventory().getInventoryItemCount(57,-1)>adena,
            "blocked XP or unblocked native quest rewards wrong");
    }
    private static void run() throws Exception {
        ck(Boolean.getBoolean("retail.menu.isolated"),"isolated only");
        new GameServer();
        long end=System.nanoTime()+30_000_000_000L;
        while(LoginServerThread.getInstance().getServerName()==null&&System.nanoTime()<end)Thread.sleep(100);
        ck(LoginServerThread.getInstance().getServerName()!=null&&ServerStage.current()==0,"normal login registration at D required");
        ck(World.getPlayers().isEmpty(),"no real players on disposable test server");
        Player p=create("retailmenup","MenuPlayer",SHARED,false,true);
        ck(!p.isExpGainDisabled(),"default XP should be unblocked");
        ck(p.getStat().addExp(p.getStat().getExpForLevel(15)+1000),"legal unblocked XP seed for Lv15 fixture");
        ck(p.getLevel()==15,"legitimate stage/level fixture");
        equip(p);
        var connectedShop=create("retailmenuc","MenuConnected",SHARED,false,false);
        connectedShop.setPrivateStoreType(PrivateStoreType.SELL);
        create("retailmenuu","MenuUnknown","",false,false);
        var shop=create("retailmenus","MenuDetached","192.0.2.20",true,false);
        shop.setPrivateStoreType(PrivateStoreType.SELL);
        var offlinePve=create("retailmenuo","MenuOfflinePlay","192.0.2.30",true,false);
        offlinePve.setPrivateStoreType(PrivateStoreType.SELL);
        offlinePve.setOfflinePlay(true);
        create(PhantomConfig.ACCOUNT,"MenuPhantom",null,false,false).setPrivateStoreType(PrivateStoreType.SELL);
        chat(p,".menu");
        String page=html.get();
        ck(page!=null&&page.contains("Активные уникальные IP: 1<br>")&&page.contains("Активные персонажи: 3<br>")
            &&page.contains("Активные без определённого IP: 1<br>")&&page.contains("Офлайн-торговцы: 1<br>")
            &&!page.contains("192.0.2."),"aggregate partition, dedupe, unknown or privacy failed");
        System.out.println("RETAIL_MENU_ONLINE ips=1 active=3 unknown=1 offline_trade=1 no_raw_addresses=true");
        mobReward(p,true);
        ck(page.contains("voice .menu xp_off"),"actual off link not offered");
        click(p,"voice .menu xp_off");
        System.out.println("RETAIL_MENU_ENTRY say2_and_request_bypass=true in_process_client_packet_handler=true");
        ck(p.isExpGainDisabled(),"personal validated HTML action did not lock");
        long xp=p.getExp(); ck(!p.getStat().addExp(500)&&p.getExp()==xp,"direct earned XP bypassed lock");
        mobReward(p,false); lockedQuest(p);questTurnIn(p,false);
        Monster killer=mob(p);
        try{
            long pre=p.getExp();
            ck(p.doDie(killer)&&p.isDead(),"native controlled PvE death");
            long lower=p.getExp(); ck(lower<pre,"negative XP death loss not preserved");
            lockedQuest(p);
            p.doRevive(50.0);
            ck(!p.isDead()&&p.getExp()==lower+Math.round((pre-lower)*0.50)&&p.isExpGainDisabled(),
                "native recovery while earned XP locked");
            System.out.printf("RETAIL_MENU_DEATH pve_loss=%d restored=%d lock_stays=true%n",pre-lower,p.getExp()-lower);
        }finally{if(killer.isSpawned())killer.deleteMe();}
        int oid=p.getObjectId();
        ck(Disconnection.of(p).storeAndDelete()&&!p.isSpawned(),"normal logout did not persist/remove first object");
        Player again=Player.load(oid);
        ck(again!=null&&again!=p&&again.getObjectId()==oid,"same character not reloaded from SQL");
        spawnPlayer(again,SHARED,false,true);
        ck(again.isExpGainDisabled(),"persisted OFF missing on relog");
        mobReward(again,false); lockedQuest(again);
        chat(again,".expon"); ck(!again.isExpGainDisabled(),"legacy .expon");
        mobReward(again,true);
        chat(again,".expoff"); ck(again.isExpGainDisabled(),"legacy .expoff");
        chat(again,".menu"); click(again,"voice .menu xp_on");
        ck(!again.isExpGainDisabled(),"validated personal HTML enable");
        questTurnIn(again,true);
        long prior=again.getExp();Quest.addExpAndSp(again,100,10);ck(again.getExp()>prior,"native quest XP did not resume");
        ck(Disconnection.of(again).storeAndDelete(),"normal second logout");
        Player last=Player.load(oid);
        ck(last!=null&&!last.isExpGainDisabled(),"persisted ON missing after second relog");
        System.out.println("RETAIL_MENU_EXP default_off=true lock_mob=true lock_quest=true sp_and_items=true death_recovery=true relog_both_modes=true legacy_commands=true");
        System.out.println("RETAIL_MENU_PASS");
    }
    public static void main(String[] args){
        int result=1;
        try{run();result=0;}catch(Exception|AssertionError e){System.out.println("RETAIL_MENU_FIXTURE_ERROR "+e);e.printStackTrace();}
        finally{for(Player p:players)if(p.isSpawned())p.deleteMe();}
        System.exit(result);
    }
}
