import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.*;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.Boat;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.managers.BoatManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;
import org.l2jmobius.gameserver.network.serverpackets.CharInfo;
import org.l2jmobius.gameserver.network.serverpackets.GetOnVehicle;
import org.l2jmobius.gameserver.network.clientpackets.RequestGetOnVehicle;
import org.l2jmobius.gameserver.network.clientpackets.RequestGetOffVehicle;

public final class RetailBoats121 {
    record P(int x,int y,int z) {}
    record Port(String name,P boat,P rejectedAt) {}
    record Route(int id,Port a,Port b,int ab,int ba) {}
    static final Port TI=new Port("TalkingIsland",new P(-96622,261660,-3610),new P(-96777,258970,-3623));
    static final Port GL=new Port("Gludin",new P(-95686,150514,-3610),new P(-90015,150422,-3610));
    static final Port RU=new Port("Rune",new P(34381,-37680,-3610),new P(34513,-38009,-3640));
    static final Port PI=new Port("Primeval",new P(10342,-27279,-3610),new P(10447,-24982,-3664));
    static final Port GI=new Port("Giran",new P(48950,190613,-3610),new P(46763,187041,-3451));
    static final Route[] ROUTES={new Route(1,TI,GL,1074,1075),new Route(3,GL,RU,7905,7904),new Route(5,RU,PI,8925,8924)};
    static final List<Player> ACTORS=new CopyOnWriteArrayList<>();
    static final Object ACTOR_LOCK=new Object();
    static void report(String fmt,Object...args) {System.out.printf(Locale.ROOT,"BOAT121 "+fmt+"%n",args);}
    static void require(boolean b,String why) {if(!b)throw new IllegalStateException(why);}
    static P pos(org.l2jmobius.gameserver.interfaces.ILocational a) {return new P(a.getX(),a.getY(),a.getZ());}
    static double distance(P a,P b) {return Math.hypot(Math.hypot(a.x-b.x,a.y-b.y),a.z-b.z);}
    static boolean water(P p) {return ZoneManager.getInstance().getZones(p.x,p.y,p.z).stream().anyMatch(WaterZone.class::isInstance);}
    static P pier(Port port) {
        GeoEngine geo=GeoEngine.getInstance();
        P d=port.boat;
        var choices=new ArrayList<P>();
        for(int dx=-920;dx<=920;dx+=16) for(int dy=-920;dy<=920;dy+=16) {
            if(!geo.hasGeo(d.x+dx,d.y+dy)) continue;
            int x=d.x+dx,y=d.y+dy,z=geo.getHeight(x,y,d.z+450);
            P p=new P(x,y,z);
            if(Math.abs(z-d.z)>180 || distance(d,p)>975 || water(p) || water(new P(x,y,z-15))) continue;
            var neighbor = new P(x+16,y,geo.getHeight(x+16,y,z));
            if (Math.abs(z-neighbor.z)>25 || water(neighbor)) continue;
            choices.add(p);
        }
        var best=choices.stream().min(Comparator.comparingDouble(p->distance(p,d))).orElseThrow(()->new IllegalStateException("no dry native pier within boarding radius: "+port));
        report("pier name=%s boat=%s shore=%s distance=%.1f zones=%s",port.name,d,best,distance(d,best),
            ZoneManager.getInstance().getZones(best.x,best.y,best.z).stream().map(z->z.getClass().getSimpleName()).toList());
        return best;
    }
    static int routeId(Boat b) {
        try {
            Field f=org.l2jmobius.gameserver.entity.actor.Vehicle.class.getDeclaredField("_engine");
            f.setAccessible(true);
            return switch (f.get(b).getClass().getSimpleName()) {
                case "BoatTalkingGludin" -> 1;
                case "BoatGiranTalking" -> 2;
                case "BoatGludinRune" -> 3;
                case "BoatInnadrilTour" -> 4;
                case "BoatRunePrimeval" -> 5;
                default -> throw new IllegalStateException("unknown stock boat engine");
            };
        } catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    static void field(Object target,Class<?> owner,String name,Object value) {
        try {Field f=owner.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
        catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    // Local decoded-handler fixture only: no wire encoding, traffic, login bypass, or remote endpoint.
    static void board(Player p,Boat b) {
        var request=new RequestGetOnVehicle(){@Override protected Player getPlayer(){return p;}};
        field(request,RequestGetOnVehicle.class,"_boatId",b.getObjectId());
        field(request,RequestGetOnVehicle.class,"_pos",new Location(0,0,0));
        request.run();
    }
    static void off(Player p,Boat b,P q) {
        var request=new RequestGetOffVehicle(){@Override protected Player getPlayer(){return p;}};
        field(request,RequestGetOffVehicle.class,"_boatId",b.getObjectId());
        field(request,RequestGetOffVehicle.class,"_x",q.x);
        field(request,RequestGetOffVehicle.class,"_y",q.y);
        field(request,RequestGetOffVehicle.class,"_z",q.z);
        request.run();
    }
    static Object inspect(Object packet,String name) {
        try {
            var f=packet.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(packet);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    static void normalVisibility(Player rider,Player observer,Boat vessel,String point) {
        // Observes real outgoing packet objects; the stub has no socket or encode/read path.
        var emitted=new ArrayList<ServerPacket>();
        var recorder=new GameClient(new Connection<GameClient>(null,null,null,null) {
            @Override public boolean isOpen(){return true;}
            @Override public String getRemoteAddress(){return "local-fixture";}
        }) {
            @Override public void sendPacket(ServerPacket packet){emitted.add(packet);}
        };
        var before=pos(rider);
        var beforeZone=rider.getWorldRegion();
        require(observer.getClient()==null,"expected server-side observer");
        observer.setClient(recorder);
        try {rider.sendInfo(observer);} finally {observer.setClient(null);}
        require(before.equals(pos(rider)) && beforeZone==rider.getWorldRegion(),"visibility changed world coordinates/region");
        require(!emitted.isEmpty() && emitted.get(0) instanceof CharInfo,"no CharInfo at "+point);
        var ci=emitted.get(0);
        require((int)inspect(ci,"_objId")==rider.getObjectId(),"CharInfo rider mismatch");
        P payload=new P((int)inspect(ci,"_x"),(int)inspect(ci,"_y"),(int)inspect(ci,"_z"));
        if(vessel!=null) {
            require(emitted.size()>=2 && emitted.get(1) instanceof GetOnVehicle,"GetOnVehicle not sent in order");
            var getOn=emitted.get(1);
            require((int)inspect(ci,"_vehicleId")==vessel.getObjectId() &&
                (int)inspect(getOn,"_boatObjId")==vessel.getObjectId() &&
                (int)inspect(getOn,"_objectId")==rider.getObjectId() &&
                pos((Location)inspect(getOn,"_pos")).equals(payload) &&
                pos(rider.getInVehiclePosition()).equals(payload),"boat relative payload / attachment mismatch");
        } else {
            require((int)inspect(ci,"_vehicleId")==0 && payload.equals(before) &&
                emitted.stream().noneMatch(GetOnVehicle.class::isInstance),"ground world payload / attachment mismatch");
        }
        report("VISIBILITY point=%s observer=%d rider=%d position=%s payload=%s vehicle=%d charinfo=true getonvehicle=%b world_unchanged=true",
            point,observer.getObjectId(),rider.getObjectId(),before,payload,(int)inspect(ci,"_vehicleId"),vessel!=null);
    }
    static Player actor(String name,P point,int item) {
        synchronized(ACTOR_LOCK) {
            var p=Player.create(PlayerTemplateData.getInstance().getTemplate(0),"boats121_"+name,name,
                new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
            p.getStat().setLevel((byte)19);
            p.setOnlineStatus(true,false);
            p.setCurrentHpMp(p.getMaxHp(),p.getMaxMp());
            p.spawnMe(point.x,point.y,point.z);
            p.revalidateZone(true);
            if(item>0) require(p.addItem(ItemProcessType.REWARD,item,1,null,false)!=null,"ticket fixture failed");
            require(!p.isGM()&&!p.isInvul(),"normal actor required");
            ACTORS.add(p);
            return p;
        }
    }
    static long count(Player p,int id) {var i=p.getInventory().getItemByItemId(id);return i==null?0:i.getCount();}
    static void leg(Boat b,Port src,Port dst,int ticket,int wrong,String serial) throws Exception {
        P srcPier=pier(src), destPier=pier(dst);
        require(!b.isMoving()&&distance(pos(b),src.boat)<24,"source not docked "+serial+" "+pos(b));
        Player payer=actor("Ride"+serial,srcPier,ticket), rejected=actor("Wrong"+serial,srcPier,wrong);
        Player observer=actor("Shore"+serial,srcPier,0);
        board(payer,b);board(rejected,b);
        require(payer.getBoat()==b && rejected.getBoat()==b,"native board failed "+serial);
        report("board route=%d oid=%d %s>%s correct=%d wrong=%d payer_pos=%s",routeId(b),b.getObjectId(),src.name,dst.name,ticket,wrong,pos(payer));
        normalVisibility(payer,observer,b,serial+":boarding");
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(Boolean.getBoolean("l2dex.boat121.native")?560:150);
        int samples=0;boolean departed=false,charged=false,ejected=false,movingOffDenied=false;
        P prev=pos(b);
        double maxHealthLoss=0;
        while(System.nanoTime()<until) {
            P bp=pos(b);
            if(!ejected && !rejected.isInBoat()) {
                rejected.revalidateZone(true);
                P q=pos(rejected);
                ejected=distance(q,src.rejectedAt)<100 && !rejected.isInsideZone(ZoneId.WATER) && !water(q) && count(rejected,wrong)==1;
                report("wrong_ticket route=%d %s pos=%s target=%s water=%b geo=%b local_height=%d still_onboard=%b wrong_count=%d pass=%b",routeId(b),src.name,q,src.rejectedAt,water(q),GeoEngine.getInstance().hasGeo(q.x,q.y),GeoEngine.getInstance().getHeight(q.x,q.y,q.z),rejected.isInBoat(),count(rejected,wrong),ejected);
                require(ejected,"wrong ticket ejection not dry/source "+serial);
            }
            if(b.isMoving() || distance(bp,src.boat)>32) departed=true;
            if(departed && !charged) {
                charged=count(payer,ticket)==0 && b.getPassengers().contains(payer);
                if(charged){
                    var bm=BoatManager.getInstance();
                    boolean talking=bm.dockBusy(BoatManager.TALKING_ISLAND), gludin=bm.dockBusy(BoatManager.GLUDIN_HARBOR), rune=bm.dockBusy(BoatManager.RUNE_HARBOR);
                    report("paid route=%d %s ticket=%d count=0 passengers=%d position=%s dock_talking=%b dock_gludin=%b dock_rune=%b",routeId(b),src.name,ticket,b.getPassengers().size(),bp,talking,gludin,rune);
                    if(routeId(b)==5 && src==RU) require(!rune,"Rune departure did not clear dock");
                }
            }
            if(charged && b.isMoving() && !movingOffDenied && distance(bp,src.boat)>50) {
                off(payer,b,srcPier);
                movingOffDenied=payer.getBoat()==b;
                require(movingOffDenied,"departed passenger could not remain aboard");
            }
            if(charged && !bp.equals(prev)) {
                if(samples%15==0)report("sailing route=%d %s>%s boat=%s player=%s hp=%.1f attached=%b water_task=%b",routeId(b),src.name,dst.name,bp,pos(payer),payer.getCurrentHp(),payer.getBoat()==b,payer.isInWater());
                samples++;
                require(payer.getBoat()==b && b.getPassengers().contains(payer) && !payer.isDead(),"payer detached/died "+serial);
                maxHealthLoss=Math.max(maxHealthLoss,payer.getMaxHp()-payer.getCurrentHp());
            }
            if(departed && !b.isMoving() && distance(bp,dst.boat)<12) {
                require(samples>=3 && charged && ejected && movingOffDenied,"missing ride audit "+serial+" samples="+samples+" charged="+charged+" rejected="+ejected+" movingOffDenied="+movingOffDenied);
                off(payer,b,destPier);
                var actual=pos(payer);
                require(!payer.isInBoat()&&!b.getPassengers().contains(payer)&&actual.equals(destPier)&&!payer.isInsideZone(ZoneId.WATER)&&!water(actual),"landing not dry "+serial+" "+actual);
                require(maxHealthLoss==0,"payer hurt aboard "+serial+" hp lost "+maxHealthLoss);
                var arrivalObserver=actor("Land"+serial,destPier,0);
                normalVisibility(payer,arrivalObserver,null,serial+":disembarked");
                report("PASS route=%d %s>%s boat=%s player=%s no_water=true moving_off_denied=true sail_samples=%d hp_loss=%.1f",routeId(b),src.name,dst.name,bp,actual,samples,maxHealthLoss);
                return;
            }
            prev=bp;
            Thread.sleep(100);
        }
        throw new IllegalStateException("arrival timeout "+serial+" at "+pos(b));
    }
    static void work(Route r,Boat b) throws Exception {
        leg(b,r.a,r.b,r.ab,r.ba,r.id+"Out");
        leg(b,r.b,r.a,r.ba,r.ab,r.id+"Back");
    }
    public static void main(String[] args) {
        try { execute(args); }
        catch(Throwable e){ e.printStackTrace(); System.exit(2); }
    }
    static void execute(String[] args) throws Exception {
        require(Boolean.getBoolean("l2dex.boat121.isolated"),"isolated only");
        new GameServer();
        var bm=BoatManager.getInstance();
        var ships=World.getVisibleObjects().stream().filter(Boat.class::isInstance).map(Boat.class::cast).toList();
        report("registry=%s",ships.stream().map(b->routeId(b)+":"+b.getObjectId()+":"+pos(b)).sorted().toList());
        require(ships.size()==5,"unexpected native fleet");
        report("native_initial_docks talking=%b gludin=%b rune=%b",bm.dockBusy(BoatManager.TALKING_ISLAND),bm.dockBusy(BoatManager.GLUDIN_HARBOR),bm.dockBusy(BoatManager.RUNE_HARBOR));
        boolean runtimeRune=bm.dockBusy(BoatManager.RUNE_HARBOR);
        require(runtimeRune==args[0].equals("candidate"),"unexpected Rune dock startup result");
        var pool=Executors.newFixedThreadPool(3);
        List<Future<?>> checks=new ArrayList<>();
        for(var r:ROUTES) {
            if(args[0].equals("native") && r.id!=5) continue;
            var b=ships.stream().filter(s->routeId(s)==r.id).findFirst().orElseThrow();
            checks.add(pool.submit(()->{if(args[0].equals("native")) leg(b,r.a,r.b,r.ab,r.ba,"5Nat"); else work(r,b);return null;}));
        }
        int failures=0;
        for(var f:checks) try{ f.get(); } catch(ExecutionException e){ failures++; report("FAIL %s",e.getCause()); }
        for(var p:ACTORS)p.deleteMe();
        report("DONE route_failures=%d mode=%s",failures,args[0]);
        System.exit(failures==0?0:1);
    }
}
