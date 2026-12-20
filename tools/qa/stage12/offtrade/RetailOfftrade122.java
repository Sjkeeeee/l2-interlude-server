import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.config.custom.OfflineTradeConfig;
import org.l2jmobius.gameserver.config.custom.PrivateStoreRangeConfig;
import org.l2jmobius.gameserver.data.sql.OfflineTraderTable;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.NoStoreZone;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.clientpackets.*;
import org.l2jmobius.gameserver.network.serverpackets.*;

public final class RetailOfftrade122 {
    record P(int x,int y,int z) {}
    record StoreRow(long time,int type,int online,int x,int y,int z,int item,int count,int price) {}
    static final P PLAZA=new P(82300,148450,-3460), TEMPLE=new P(83500,148700,-3440);
    static final P ADEN=new P(147000,25800,-2013), HARBOR_SQUARE=new P(48200,185790,-3500),
        HARBOR_ENTRY=new P(47439,185626,-3500);
    static final String[] NAMES={"QaSell","QaBuy","QaCraft","QaAge"};
    static final PrivateStoreType[] TYPES={PrivateStoreType.SELL,PrivateStoreType.BUY,PrivateStoreType.MANUFACTURE,PrivateStoreType.SELL};
    static final List<P> USED=new ArrayList<>();
    static void report(String fmt,Object...args) {System.out.printf(Locale.ROOT,"STORE122 "+fmt+"%n",args);}
    static void check(boolean yes,String message) {if(!yes)throw new IllegalStateException(message);}
    static P pos(org.l2jmobius.gameserver.interfaces.ILocational p){return new P(p.getX(),p.getY(),p.getZ());}
    static P ground(P p){return new P(p.x,p.y,GeoEngine.getInstance().getHeight(p.x,p.y,p.z));}
    static double distance(P a,P b){return Math.hypot(Math.hypot(a.x-b.x,a.y-b.y),a.z-b.z);}
    static boolean noStore(P p){return ZoneManager.getInstance().getZones(p.x,p.y,p.z).stream().anyMatch(z->z instanceof NoStoreZone || z instanceof PeaceZone && !z.getAllowStore());}
    static boolean peace(P p){return ZoneManager.getInstance().getZones(p.x,p.y,p.z).stream().anyMatch(PeaceZone.class::isInstance);}
    static double nearNpc(P p) {return World.getVisibleObjects().stream().filter(Npc.class::isInstance).map(Npc.class::cast).mapToDouble(n->distance(p,pos(n))).min().orElse(Double.POSITIVE_INFINITY);}
    static P plaza(int idx) {
        P desired = new P(PLAZA.x+idx*160,PLAZA.y,PLAZA.z);
        for(int ring=0;ring<=336;ring+=24)for(int dx=-ring;dx<=ring;dx+=24)for(int dy=-ring;dy<=ring;dy+=24){
            P p=ground(new P(desired.x+dx,desired.y+dy,desired.z));
            if(!noStore(p)&&peace(p)&&nearNpc(p)>112&&USED.stream().allMatch(a->distance(p,a)>80)){
                USED.add(p);return p;
            }
        }
        throw new IllegalStateException("no ordinary free market point "+idx);
    }
    static void audit(String name,P p) {
        var g=ground(p);
        report("MAP %s sample=%s grounded=%s explicit_no_store=%b peace_geometry=%b npc_distance=%.1f",name,p,g,noStore(g),peace(g),nearNpc(g));
    }
    static void npcClearance(int id,String name) {
        var n=World.getVisibleObjects().stream().filter(Npc.class::isInstance).map(Npc.class::cast).filter(a->a.getId()==id).findFirst().orElseThrow();
        P actual=pos(n), close=ground(new P(actual.x+28,actual.y+8,actual.z));
        var p=actor("Q"+name,close);
        var c=(Recorder)p.getClient();
        p.tryOpenPrivateSellStore(false);
        check(!p.isInsideZone(ZoneId.NO_STORE)&&distance(close,actual)<100&&!p.isInStoreMode()&&p.getPrivateStoreType()==PrivateStoreType.NONE&&c.message(SystemMessageId.YOU_CANNOT_OPEN_A_PRIVATE_STORE_HERE),"NPC clearance "+name+" "+close+" "+actual);
        report("NPC_CLEARANCE %s npc=%s actor=%s distance=%.1f explicit_no_store=false native_refused=true",name,actual,close,distance(close,actual));
        p.setClient(null);p.deleteMe();
    }
    static class Recorder extends GameClient {
        final Player p;
        final List<ServerPacket> sent=new ArrayList<>();
        boolean logout;
        Recorder(Player actor) {
            super(new Connection<GameClient>(null,null,null,null){
                @Override public boolean isOpen(){return true;}
                @Override public String getRemoteAddress(){return "local-fixture";}
            });
            p=actor;
        }
        @Override public Player getPlayer(){return p;}
        @Override public void sendPacket(ServerPacket packet){sent.add(packet);}
        @Override public void close(ServerPacket packet){logout=true;sent.add(packet);}
        boolean message(SystemMessageId id){
            return sent.stream().filter(SystemMessage.class::isInstance).map(SystemMessage.class::cast).anyMatch(m->m.getId()==id.getId());
        }
    }
    static Player actor(String name,P p) {
        var player=Player.create(PlayerTemplateData.getInstance().getTemplate(53),"storetest_"+name,name,new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        check(player!=null,"create "+name);
        player.getStat().setLevel((byte)24);
        player.setClient(new Recorder(player));
        player.setOnlineStatus(true,false);
        player.setCurrentHpMp(player.getMaxHp(),player.getMaxMp());
        player.spawnMe(p.x,p.y,p.z);
        player.revalidateZone(true);
        check(!player.isGM() && !player.isInvul(),"normal participant");
        return player;
    }
    static void field(Object target,Class<?> owner,String name,Object value){
        try {Field f=owner.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
        catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    static Object validRow(Class<?> type,int id,int count,int price) throws Exception {
        Field field=type.getDeclaredField("_items");
        Class<?> row=field.getType().componentType();
        var c=row.getDeclaredConstructor(int.class,int.class,int.class);
        c.setAccessible(true);
        var arr=Array.newInstance(row,1); Array.set(arr,0,c.newInstance(id,count,price));
        return arr;
    }
    static void open(Player p,PrivateStoreType type,boolean expect) throws Exception {
        Recorder r=(Recorder)p.getClient();
        if(type==PrivateStoreType.SELL){
            p.tryOpenPrivateSellStore(false);
            if(p.getPrivateStoreType()==PrivateStoreType.SELL_MANAGE){
                var item=p.addItem(ItemProcessType.REWARD,1864,4,null,false);
                var request=new SetPrivateStoreListSell(){@Override public GameClient getClient(){return r;}};
                field(request,SetPrivateStoreListSell.class,"_items",validRow(SetPrivateStoreListSell.class,item.getObjectId(),2,17));
                request.run();
            }
        } else if(type==PrivateStoreType.BUY){
            p.tryOpenPrivateBuyStore();
            if(p.getPrivateStoreType()==PrivateStoreType.BUY_MANAGE){
                p.addItem(ItemProcessType.REWARD,57,1000,null,false);
                var request=new SetPrivateStoreListBuy(){@Override public GameClient getClient(){return r;}};
                field(request,SetPrivateStoreListBuy.class,"_items",validRow(SetPrivateStoreListBuy.class,1864,3,19));
                request.run();
            }
        } else {
            var recipe=RecipeData.getInstance().getRecipeList(1);
            check(recipe!=null,"native recipe missing");
            p.registerDwarvenRecipeList(recipe,true);
            new RequestRecipeShopManageList(){@Override public GameClient getClient(){return r;}}.run();
            var request=new RequestRecipeShopListSet(){@Override public GameClient getClient(){return r;}};
            field(request,RequestRecipeShopListSet.class,"_items",new ManufactureItem[]{new ManufactureItem(1,23)});
            request.run();
        }
        boolean denied=r.message(type==PrivateStoreType.MANUFACTURE?SystemMessageId.YOU_CANNOT_OPEN_A_PRIVATE_WORKSHOP_HERE:SystemMessageId.YOU_CANNOT_OPEN_A_PRIVATE_STORE_HERE);
        report("OPEN actor=%s expected_type=%s actual=%s position=%s flag_no_store=%b peace=%b native_denial=%b",p.getName(),type,p.getPrivateStoreType(),pos(p),p.isInsideZone(ZoneId.NO_STORE),p.isInsideZone(ZoneId.PEACE),denied);
        check(expect ? p.getPrivateStoreType()==type && p.isSitting() && !denied : p.getPrivateStoreType()==PrivateStoreType.NONE && !p.isSitting() && denied,"native store outcome "+p.getName());
    }
    static void offline(Player p) {
        var r=(Recorder)p.getClient();
        var handler=VoicedCommandHandler.getInstance().getHandler("offline");
        check(handler!=null && handler.onCommand("offline",p,"") && r.sent.stream().anyMatch(ConfirmDlg.class::isInstance),"native .offline confirmation");
        var answer=new DlgAnswer(){@Override public GameClient getClient(){return r;}};
        field(answer,DlgAnswer.class,"_messageId",SystemMessageId.S1_3.getId());
        field(answer,DlgAnswer.class,"_answer",1);
        answer.run();
        check(r.logout&&r.isDetached()&&p.isInStoreMode()&&p.getOfflineStartTime()>0,"normal offline handoff");
    }
    static StoreRow row(String name) throws Exception {
        try(var con=DatabaseFactory.getConnection();var q=con.prepareStatement("SELECT s.time,s.type,c.online,c.x,c.y,c.z,i.item,i.count,i.price FROM characters c JOIN character_offline_trade s ON s.charId=c.charId JOIN character_offline_trade_items i ON s.charId=i.charId WHERE c.char_name=?")){
            q.setString(1,name);
            try(var r=q.executeQuery()){
                check(r.next(),"missing durable row "+name);
                var rec=new StoreRow(r.getLong(1),r.getInt(2),r.getInt(3),r.getInt(4),r.getInt(5),r.getInt(6),r.getInt(7),r.getInt(8),r.getInt(9));
                check(!r.next(),"duplicate row "+name);
                return rec;
            }
        }
    }
    static void prepare() throws Exception {
        audit("GiranPlaza",PLAZA);audit("GiranTemple",TEMPLE);audit("AdenAvenue",ADEN);audit("HarborSquare",HARBOR_SQUARE);audit("HarborEntrance",HARBOR_ENTRY);
        npcClearance(30177,"Valentina");npcClearance(31275,"Tatiana");
        for(int i=0;i<3;i++){
            Player no=actor("QaNo"+("ABC".charAt(i)),ground(TEMPLE));
            check(no.isInsideZone(ZoneId.NO_STORE),"native temple fixture is not NO_STORE");
            open(no,TYPES[i],false);
            no.setClient(null);no.deleteMe();
        }
        for(int i=0;i<NAMES.length;i++){
            Player p=actor(NAMES[i],plaza(i));
            open(p,TYPES[i],true);
            offline(p);
            StoreRow s=row(NAMES[i]); final String name = NAMES[i];
            check(s.time==p.getOfflineStartTime() && s.type==TYPES[i].getId()&&s.item>0&&s.price==new int[]{17,19,23,17}[i]&&s.count==new int[]{2,3,0,2}[i],"durable content mismatch");
            report("SAVED %s %s",NAMES[i],s);
        }
        check(OfflineTraderTable.getInstance().storeOffliners(),"stock shutdown snapshot");
        report("PREPARE PASS");
    }
    static void restore(String mode) throws Exception {
        int count=0;
        for(int i=0;i<NAMES.length;i++){
            StoreRow s=row(NAMES[i]); final String name = NAMES[i];
            Player p=World.getPlayers().stream().filter(a->a.getName().equals(name)).findFirst().orElse(null);
            boolean shouldExist=mode.equals("native")||i==0||i==2;
            boolean policy=noStore(ground(new P(s.x,s.y,s.z)));
            report("RESTORE mode=%s actor=%s present=%b current_explicit_no_store=%b persisted_start=%d",mode,NAMES[i],p!=null,policy,s.time);
            check((p!=null)==shouldExist,"wrong restore presence "+NAMES[i]);
            if(shouldExist){
                count++;
                check(p.getPrivateStoreType()==TYPES[i]&&p.isSitting()&&p.getClient()==null&&!p.isInsideZone(ZoneId.NO_STORE)&&p.getOfflineStartTime()==s.time&&pos(p).equals(ground(new P(s.x,s.y,s.z))),"restore state "+NAMES[i]);
                boolean restored=switch(TYPES[i]){
                    case SELL -> p.getSellList().getItems().size()==1 && p.getSellList().getItems().iterator().next().getPrice()==s.price;
                    case BUY -> p.getBuyList().getItems().size()==1 && p.getBuyList().getItems().iterator().next().getPrice()==s.price;
                    case MANUFACTURE -> p.getManufactureItems().size()==1 && p.getManufactureItems().get(s.item).getCost()==s.price;
                    default -> false;
                };
                check(restored,"durable list "+NAMES[i]);
            } else {
                check(s.online==0,"skipped row marked online");
                check(i==1?policy:!policy,"administrative policy/age separation");
            }
        }
        check(World.OFFLINE_TRADE_COUNT==count,"offline counter");
        report("RESTORE PASS mode=%s count=%d max_days=%d",mode,count,OfflineTradeConfig.OFFLINE_MAX_DAYS);
    }
    public static void main(String[] args) {
        try{
            check(Boolean.getBoolean("l2dex.store122.isolated"),"isolated test only");
            new GameServer();
            report("CONFIG max_days=%d offline_trade=%b craft=%b protected_peace=%b npc_range=%d player_range=%d",OfflineTradeConfig.OFFLINE_MAX_DAYS,OfflineTradeConfig.OFFLINE_TRADE_ENABLE,OfflineTradeConfig.OFFLINE_CRAFT_ENABLE,OfflineTradeConfig.OFFLINE_MODE_IN_PEACE_ZONE,PrivateStoreRangeConfig.SHOP_MIN_RANGE_FROM_NPC,PrivateStoreRangeConfig.SHOP_MIN_RANGE_FROM_PLAYER);
            if(args[0].equals("prepare"))prepare(); else restore(args[0]);
            System.exit(0);
        }catch(Throwable e){e.printStackTrace();System.exit(1);}
    }
}
