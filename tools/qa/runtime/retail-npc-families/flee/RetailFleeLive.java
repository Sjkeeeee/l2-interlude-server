import java.awt.geom.Path2D;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.commons.network.buffer.WriteBuffer;
import org.l2jmobius.commons.network.pool.ResourcePool;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.MoveToLocation;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

public final class RetailFleeLive {
    private static final int ELPY=20432, KELTIR=20481, RAY=500;
    private static final String ZONE="gludio32_1725_02";
    private static final ResourcePool POOL=new ResourcePool();
    private record Ground(Path2D polygon,int minZ,int maxZ) {}
    private record Site(int x,int y,int z,int ax,int ay,int az) {}
    private record Move(long ns,int oid,int x,int y,int z,int dx,int dy,int dz) {}
    private static final ConcurrentLinkedQueue<Move> moves=new ConcurrentLinkedQueue<>();
    private static final AtomicReference<String> decodeError=new AtomicReference<>();
    private static void ck(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static int parse(Element elem,String attr){return Integer.parseInt(elem.getAttribute(attr));}
    private static long now(){return System.nanoTime();}
    private static double distance(int x,int y,int tx,int ty){return Math.hypot(tx-x,ty-y);}
    private static Ground terrain() throws Exception {
        var f=DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        var doc=f.newDocumentBuilder().parse(Path.of("data/spawns/TalkingIsland/TalkingIslandMonsters.xml").toFile());
        var spawns=doc.getElementsByTagName("spawn");
        for (int i=0;i<spawns.getLength();i++) {
            var n=(Element)spawns.item(i);
            if(!ZONE.equals(n.getAttribute("zone")))continue;
            var rows=n.getElementsByTagName("npc");
            boolean elpy=false,keltir=false;
            for(int j=0;j<rows.getLength();j++){
                var row=(Element)rows.item(j);
                if(parse(row,"id")==ELPY)elpy=parse(row,"count")==6&&parse(row,"respawnDelay")==25;
                if(parse(row,"id")==KELTIR)keltir=parse(row,"count")==6&&parse(row,"respawnDelay")==25;
            }
            ck(elpy&&keltir,"native matched Elpy/Keltir roster changed");
            var t=(Element)n.getElementsByTagName("territory").item(0);
            var vertices=t.getElementsByTagName("node");
            var bounds=new Path2D.Double();
            for(int j=0;j<vertices.getLength();j++) {
                var point=(Element)vertices.item(j);
                int x=parse(point,"x"),y=parse(point,"y");
                if(j==0)bounds.moveTo(x,y);else bounds.lineTo(x,y);
            }
            bounds.closePath();
            return new Ground(bounds,parse(t,"minZ"),parse(t,"maxZ"));
        }
        throw new AssertionError("native Elpy/Keltir territory row missing");
    }
    private static int floor(GeoEngine geo,int x,int y,int hint){
        return geo.getNearestZ(GeoEngine.getGeoX(x),GeoEngine.getGeoY(y),hint);
    }
    private static boolean goodFloor(GeoEngine geo,Ground g,int x,int y,int z){
        return geo.hasGeo(x,y)&&g.polygon.contains(x,y)&&z>=g.minZ&&z<=g.maxZ;
    }
    private static Site choose(GeoEngine geo,Ground g) {
        final var extent=g.polygon.getBounds();
        final int hint=(g.minZ+g.maxZ)/2;
        for(int x=extent.x+160;x<extent.x+extent.width-160;x+=64){
            for(int y=extent.y+160;y<extent.y+extent.height-160;y+=64){
                int z=floor(geo,x,y,hint);
                if(!goodFloor(geo,g,x,y,z))continue;
                for(int[] axis:new int[][]{{1,0},{-1,0},{0,1},{0,-1}}){
                    int ax=x-36*axis[0],ay=y-36*axis[1],az=floor(geo,ax,ay,z);
                    int tx=x+RAY*axis[0],ty=y+RAY*axis[1],tz=floor(geo,tx,ty,z);
                    if(!goodFloor(geo,g,ax,ay,az)||!goodFloor(geo,g,tx,ty,tz)||Math.abs(z-az)>35||Math.abs(z-tz)>60)continue;
                    if(!geo.canMoveToTarget(ax,ay,az,x,y,z,0))continue;
                    var dest=geo.getValidLocation(x,y,z,tx,ty,z,0);
                    if(distance(x,y,dest.getX(),dest.getY())>=460&&geo.canMoveToTarget(x,y,z,dest.getX(),dest.getY(),dest.getZ(),0))
                        return new Site(x,y,z,ax,ay,az);
                }
            }
        }
        return null;
    }
    private static Player observer(Site site,int index) {
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(0),"retail_flee_qa","QFlee"+index,
            new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        ck(p!=null&&!p.isGM()&&p.getLevel()==1,"ordinary unarmed level-one observer");
        final Connection<GameClient> connection=new Connection<>(null,null,null,null){
            @Override public boolean isOpen(){return true;}
            @Override public String getRemoteAddress(){return "127.0.0.1";}
            @Override public void close(){}
        };
        final GameClient wire=new GameClient(connection){
            @Override public void sendPacket(ServerPacket pkt){
                if(pkt instanceof MoveToLocation m){
                    final var wb=new WriteBuffer(POOL,m.getClass());
                    try{
                        m.writeImpl(this,wb);wb.mark();
                        final var b=ByteBuffer.wrap(wb.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
                        if(b.remaining()<29||Byte.toUnsignedInt(b.get())!=0x01)decodeError.compareAndSet(null,"MoveToLocation opcode/length");
                        else {
                            int oid=b.getInt(),dx=b.getInt(),dy=b.getInt(),dz=b.getInt();
                            moves.add(new Move(now(),oid,b.getInt(),b.getInt(),b.getInt(),dx,dy,dz));
                        }
                    }catch(RuntimeException e){decodeError.compareAndSet(null,e.toString());}
                    finally{wb.releaseResources();}
                }
                if(pkt!=null)pkt.runImpl(getPlayer());
            }
            @Override public void closeNow(){}
        };
        connection.setClient(wire);wire.setAccountName(p.getAccountName());wire.setPlayer(p);
        wire.setConnectionState(ConnectionState.IN_GAME);p.setClient(wire);p.setOnlineStatus(true,false);
        p.setCurrentHp(p.getMaxHp());p.spawnMe(site.ax,site.ay,site.az);
        return p;
    }
    private static boolean active(Monster n){
        var r=n.getWorldRegion();
        return r!=null&&r.isAIActive()&&r.areNeighborsActive();
    }
    private static void idle(Player actor){
        actor.getAI().setIntentionIdle();
        actor.abortAttack();
        actor.setTarget(null);
    }
    private static boolean attempt(Site site,int id,int serial,boolean natural) throws Exception {
        var p=observer(site,serial);
        Monster mob=null;
        String input=natural?"playerai":"controlled_damage";
        try{
            var spawn=new Spawn(id);
            spawn.setXYZ(site.x,site.y,site.z);
            mob=spawn.doSpawn(false).asMonster();
            spawn.stopRespawn();
            long wait=now()+4_000_000_000L;
            while(!active(mob)&&now()<wait)Thread.sleep(25);
            var geo=GeoEngine.getInstance();
            int nx=mob.getX(),ny=mob.getY(),nz=mob.getZ(),ax=p.getX(),ay=p.getY(),az=p.getZ();
            final double startDistance=distance(nx,ny,ax,ay);
            final double baseHP=mob.getCurrentHp();
            final double maxHP=mob.getMaxHp();
            if(!active(mob)||mob.isAggressive()||mob.isMoving()||!geo.canSeeTarget(mob,p)||startDistance<16||startDistance>80||
                mob.getCurrentHp()<0.99*maxHP||mob.isCoreAIDisabled()||!geo.canMoveToTarget(ax,ay,az,nx,ny,nz,0)){
                System.out.printf("RETAIL_FLEE_INCONCLUSIVE input=%s npc=%d reason=initial_geometry_or_reset state_active=%b moving=%b distance=%.1f%n",
                    input,id,active(mob),mob.isMoving(),startDistance);
                return false;
            }
            final double ux=(nx-ax)/startDistance,uy=(ny-ay)/startDistance;
            int requestX=(int)(nx+RAY*ux),requestY=(int)(ny+RAY*uy);
            var valid=geo.getValidLocation(nx,ny,nz,requestX,requestY,nz,0);
            if(distance(nx,ny,valid.getX(),valid.getY())<450){
                System.out.printf("RETAIL_FLEE_INCONCLUSIVE input=%s npc=%d reason=prepared_escape_ray_blocked%n",input,id);
                return false;
            }
            final int oid=mob.getObjectId();
            moves.clear();
            long mark=now(),hitAt=0;
            double postHit=Double.NaN,peakAway=0,peakSeparation=startDistance;
            boolean moving=false, coreDisabled=false;
            if(natural){p.setTarget(mob);p.getAI().setIntentionAttack(mob);}
            else {
                // Real NPC damage callback, but not a PlayerAI swing.
                mob.reduceCurrentHp(2.0,p,null);
                if(mob.getCurrentHp()<baseHP-0.01){hitAt=now();postHit=mob.getCurrentHp();}
            }
            while(now()-mark<(natural?12_000_000_000L:8_000_000_000L)){
                ck(decodeError.get()==null,"outbound MoveToLocation decode failure: "+decodeError.get());
                if (hitAt==0&&mob.getCurrentHp()<baseHP-0.01) {
                    hitAt=now();postHit=mob.getCurrentHp();idle(p);
                }
                if(hitAt>0){
                    peakAway=Math.max(peakAway,(mob.getX()-nx)*ux+(mob.getY()-ny)*uy);
                    peakSeparation=Math.max(peakSeparation,distance(mob.getX(),mob.getY(),ax,ay));
                    moving|=mob.isMoving();
                    coreDisabled|=mob.isCoreAIDisabled();
                    if(now()-hitAt>=7_000_000_000L)break;
                }
                if(mob.isDead()||p.isDead())break;
                Thread.sleep(25);
            }
            idle(p);
            Move packet=moves.stream().filter(m->m.oid==oid&&m.ns>=mark&&
                ((m.dx-m.x)*ux+(m.dy-m.y)*uy)>=300&&
                distance(m.x,m.y,m.dx,m.dy)<=RAY+30).findFirst().orElse(null);
            if(hitAt==0||mob.isDead()||p.isDead()){
                System.out.printf("RETAIL_FLEE_INCONCLUSIVE input=%s npc=%d reason=%s hp_before=%.2f hp_after=%.2f%n",
                    input,id,hitAt==0?"no_confirmed_hp_loss":"death_before_full_observation",baseHP,mob.getCurrentHp());
                return false;
            }
            if(packet!=null)System.out.printf("RETAIL_FLEE_WIRE input=%s npc=%d oid=%d opcode=01 from=%d,%d,%d to=%d,%d,%d validated_flee_ray=%d,%d,%d%n",
                input,id,oid,packet.x,packet.y,packet.z,packet.dx,packet.dy,packet.dz,valid.getX(),valid.getY(),valid.getZ());
            boolean pass=id==ELPY?packet!=null&&peakAway>=100&&moving&&coreDisabled:packet==null&&peakAway<100&&!coreDisabled;
            System.out.printf("RETAIL_FLEE_CASE input=%s npc=%d observed_hp_before=%.2f observed_hp_after=%.2f max_hp=%.2f hit_ms=%d distance_before=%.1f max_distance_from_attacker_start=%.1f peak_away_projection=%.1f moving=%b core_disabled=%b native_away_packet=%b valid=%b%n",
                input,id,baseHP,postHit,maxHP,(hitAt-mark)/1_000_000,startDistance,peakSeparation,peakAway,moving,coreDisabled,packet!=null,pass);
            return pass;
        }finally{
            idle(p);
            if(mob!=null&&mob.isSpawned())mob.deleteMe();
            if(p.isSpawned())p.deleteMe();
            moves.clear();
        }
    }
    private static boolean run(String[] args) throws Exception {
        ck(Boolean.getBoolean("retail.flee.isolated")&&args.length==1,"isolated only, specify controlled or playerai");
        ck("controlled".equals(args[0])||"playerai".equals(args[0]),"unknown input scenario");
        boolean natural="playerai".equals(args[0]);
        new GameServer();
        long ready=now()+30_000_000_000L;
        while(LoginServerThread.getInstance().getServerName()==null&&now()<ready)Thread.sleep(100);
        ck(LoginServerThread.getInstance().getServerName()!=null&&ServerStage.current()==0,"login registration, exact Stage D");
        var geo=GeoEngine.getInstance();
        var site=choose(geo,terrain());
        if(site==null){
            System.out.println("RETAIL_FLEE_INCONCLUSIVE reason=no_valid_native_17_25_lane");
            return false;
        }
        System.out.printf("RETAIL_FLEE_SITE territory=%s npc=%d,%d,%d actor=%d,%d,%d no_gm=true no_rng_change=true no_npc_movement_input=true%n",
            ZONE,site.x,site.y,site.z,site.ax,site.ay,site.az);
        return attempt(site,ELPY,1,natural)&attempt(site,KELTIR,2,natural);
    }
    public static void main(String[] args){
        try {
            boolean pass=run(args);
            System.out.println("RETAIL_FLEE_FIXTURE_COMPLETE");
            if(pass)System.out.println("RETAIL_FLEE_CONTRACT_PASS");
            System.exit(0);
        }catch(Exception|AssertionError e){
            System.out.println("RETAIL_FLEE_FIXTURE_ERROR "+e);
            e.printStackTrace();
            System.exit(1);
        }
    }
}
