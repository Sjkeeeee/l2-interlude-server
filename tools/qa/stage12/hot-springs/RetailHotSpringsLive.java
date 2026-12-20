import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedDeque;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.WaterZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.serverpackets.SetupGauge;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;

public final class RetailHotSpringsLive {
    record Hit(long when,double hp) {}
    record Gauge(long when,int ms) {}
    static final class Wire {
        final ConcurrentLinkedDeque<Gauge> gauges=new ConcurrentLinkedDeque<>();
        final ConcurrentLinkedDeque<Hit> drown=new ConcurrentLinkedDeque<>();
    }
    static final ArrayList<Player> players=new ArrayList<>();
    static final ArrayList<Npc> npcs=new ArrayList<>();
    static final int[] DISEASES={4551,4552,4553,4554};
    static final String[] SLOTS={"SPA_DISEASE_A","SPA_DISEASE_B","SPA_DISEASE_C","SPA_DISEASE_D"};
    static void ck(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static int gaugeTime(SetupGauge g) {
        try {
            var field=SetupGauge.class.getDeclaredField("_time");field.setAccessible(true);
            return field.getInt(g);
        } catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    static Player player(int classId,int x,int y,int z,int serial,Wire captured) {
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(classId),"retail121_qa","HotQaActor"+serial,
            new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        ck(p!=null&&!p.isGM(),"ordinary player");
        players.add(p);
        if(captured!=null) {
            var socket=new Connection<GameClient>(null,null,null,null){
                @Override public boolean isOpen(){return true;}
                @Override public String getRemoteAddress(){return "192.0.2.30";}
                @Override public void close(){}
            };
            var wire=new GameClient(socket){
                @Override public void sendPacket(ServerPacket packet){
                    if(packet instanceof SetupGauge g)captured.gauges.add(new Gauge(System.nanoTime(),gaugeTime(g)));
                    if(packet instanceof SystemMessage sm && sm.getId()==SystemMessageId.YOU_HAVE_TAKEN_S1_DAMAGE_BECAUSE_YOU_WERE_UNABLE_TO_BREATHE.getId())
                        captured.drown.add(new Hit(System.nanoTime(),p.getCurrentHp()));
                    if(packet!=null)packet.runImpl(p);
                }
                @Override public void closeNow(){}
            };
            socket.setClient(wire);wire.setAccountName(p.getAccountName());wire.setPlayer(p);
            wire.setConnectionState(ConnectionState.IN_GAME);p.setClient(wire);
        }
        p.getStat().setLevel((byte)76);p.setCurrentHpMp(p.getMaxHp(),p.getMaxMp());
        p.setEnteredWorld();p.setOnlineStatus(true,false);p.spawnMe(x,y,z);p.revalidateZone(true);
        return p;
    }
    static Npc mob(int id,int x,int y,int z)throws Exception {
        var s=new Spawn(id);s.setXYZ(x,y,z);
        var m=s.doSpawn(false);
        s.stopRespawn();
        m.disableCoreAI(true); // ordinary attacks/movement out; native Hot Springs script, rolls, cast and effects untouched
        m.setRandomWalking(false);
        npcs.add(m);return m;
    }
    static int level(Player p,int id) {
        var v=p.getEffectList().getBuffInfoBySkillId(id);
        return (v!=null&&v.isInUse())?v.getSkill().getLevel():0;
    }
    static double[] stats(Player p,Npc neutral) {
        return new double[]{p.getPDef(neutral),p.getCriticalHit(neutral,null),p.getAccuracy(),p.getEvasionRate(neutral),
            p.getPAtk(neutral),p.getPAtkSpd(),p.getMAtkSpd(),p.calcStat(Stat.MAGICAL_MP_CONSUME_RATE,100)};
    }
    static void diseases()throws Exception {
        int x=70400,y=100300,z=-3514;
        var p=player(0,x,y,z,1,null);
        var neutral=mob(20099,x+50,y,z);
        var side=new Npc[]{mob(21314,x+70,y,z),mob(21316,x,y+80,z),mob(21317,x-80,y,z)};
        double[] base=stats(p,neutral);
        System.out.printf(Locale.ROOT,"RETAIL_HOT_BASE stats=%s%n",Arrays.toString(base));
        for(int i=0;i<30;i++){neutral.reduceCurrentHp(1,p,null);Thread.sleep(40);}
        for(int id:DISEASES)ck(level(p,id)==0,"non-Hot-Springs damage control "+id);
        int[] seen=new int[4], count=new int[3];
        double[][] lv4=new double[4][];
        for(int spin=0;spin<630;spin++) {
            for(int lane=0;lane<3;lane++) {
                if(level(p,DISEASES[lane])>=5 && !(lane==0&&level(p,4554)<10)) continue;
                if(!side[lane].isCastingNow()&&side[lane].getCurrentMp()<90) {
                    int id=side[lane].getId();int nx=side[lane].getX(),ny=side[lane].getY(),nz=side[lane].getZ();
                    side[lane].deleteMe();side[lane]=mob(id,nx,ny,nz);
                    System.out.printf("RETAIL_HOT_FRESH_SOURCE npc=%d reason=natural_mp_exhausted%n",id);
                }
                // One native damage event at a time: simultaneous sources can publish two successive ranks before one poll.
                side[lane].reduceCurrentHp(1,p,null);count[lane]++;
                Thread.sleep(185);
                for(int i=0;i<4;i++){
                    int rank=level(p,DISEASES[i]);if(rank==0 || seen[i]==rank)continue;
                    ck(rank==seen[i]+1,"observer missed rank "+DISEASES[i]+" observed "+seen[i]+"->"+rank);
                    var b=p.getEffectList().getBuffInfoBySkillId(DISEASES[i]);
                    ck(b.getEffector().isNpc()&&Arrays.stream(side).anyMatch(m->m.getId()==b.getEffector().asNpc().getId()),"native NPC effector");
                    ck(b.getSkill().getAbnormalType().name().equals(SLOTS[i]),"wrong disease slot");
                    if(i<3)ck(b.getEffector().asNpc().getId()==side[i].getId(),"disease family source");
                    seen[i]=rank;
                    if(rank==4)lv4[i]=stats(p,neutral);
                    System.out.printf(Locale.ROOT,"RETAIL_HOT_RANK id=%d rank=%d slot=%s npc=%d oid=%d duration=%d stats=%s%n",
                        DISEASES[i],rank,SLOTS[i],b.getEffector().asNpc().getId(),b.getEffector().getObjectId(),
                        b.getSkill().getAbnormalTime(),Arrays.toString(stats(p,neutral)));
                }
            }
            if(seen[0]>=5&&seen[1]>=5&&seen[2]>=5&&seen[3]>=10)break;
        }
        var debuffs=p.getEffectList().getDebuffs();
        for(int i=0;i<4;i++) {
            final int id=DISEASES[i];
            ck(debuffs.stream().filter(b->b.getSkill().getId()==id&&b.isInUse()).count()==1,"same-slot active count "+id);
        }
        ck(seen[0]>=5&&seen[1]>=5&&seen[2]>=5&&seen[3]==10,"did not prove native above-four ranks "+Arrays.toString(seen));
        double[][] expected={{.96,100},{10,-3},{.96,1.16},{1.16,.96}};
        for(int i=0;i<4;i++){
            int a=2*i;int b=a+1;var s=lv4[i];ck(s!=null,"missing level4 stats "+DISEASES[i]);
            double da=(i==1?s[a]-base[a]:s[a]/base[a]);
            double db=(i<=1?s[b]-base[b]:s[b]/base[b]);
            double tolA=(i<2?.025:.02),tolB=(i<2?.025:.02);
            ck(Math.abs(da-expected[i][0])<tolA && Math.abs(db-expected[i][1])<tolB,
                "rank4 changed stat mismatch "+DISEASES[i]+" "+da+"/"+db);
            System.out.printf(Locale.ROOT,"RETAIL_HOT_STAT4 id=%d measured=%.5f/%.5f slot=%s%n",DISEASES[i],da,db,SLOTS[i]);
        }
        System.out.printf("RETAIL_HOT_SLOTS active=4 ranks=%s hit_inputs=%s input=isolated_nonlethal_native_damage_api no_forced_casts=true%n",
            Arrays.toString(seen),Arrays.toString(count));
        capRefresh(p,mob(21314,x+70,y,z));
    }
    static void capRefresh(Player p,Npc source) throws Exception {
        var before=p.getEffectList().getBuffInfoBySkillId(4554);
        ck(before!=null&&before.getSkill().getLevel()==10,"cap precondition");
        Thread.sleep(2500);
        int aging=before.getTime();
        long tried=0;
        boolean expectNoRefresh=Boolean.getBoolean("retail.hot.expectNoRefresh");
        for(int i=0;i<100;++i) {
            if(source.getCurrentHp()<2||source.getCurrentMp()<90)break;
            source.reduceCurrentHp(1,p,null);tried++;
            Thread.sleep(185);
            var active=p.getEffectList().getBuffInfoBySkillId(4554);
            ck(active!=null&&active.getSkill().getLevel()==10,"rank changed above cap");
            if(active.getTime()>aging) {
                System.out.printf("RETAIL_HOT_CAP_REFRESH id=4554 rank=10 hit_inputs=%d aging_remaining=%d refreshed_remaining=%d buff_replaced=%s npc=%d%n",
                    tried,aging,active.getTime(),active!=before,active.getEffector().asNpc().getId());
                ck(!expectNoRefresh,"capped disease refreshed");
                return;
            }
        }
        var active=p.getEffectList().getBuffInfoBySkillId(4554);
        System.out.printf("RETAIL_HOT_CAP_NO_REFRESH_OBSERVED id=4554 hit_inputs=%d aging_remaining=%d final_remaining=%d same_instance=%s (not-proof-of-no-recast)%n",
            tried,aging,active.getTime(),before==active);
        if(expectNoRefresh) {
            ck(tried==100 && before==active && active.getTime()<aging && level(p,4551)>5,
                "cap negative control: expected 100 inputs, aged unchanged Malaria and incoming uncapped disease positive control");
            System.out.printf("RETAIL_HOT_CAP_GUARD_PASS hit_inputs=%d aging_remaining=%d final_remaining=%d uncapped_control_4551_rank=%d%n",
                tried,aging,active.getTime(),level(p,4551));
        }
    }
    record WaterRun(Player player,Wire wire,double hp,long start,int x,int y,int wet,int dry,String place) {}
    static WaterRun water(int classId,int x,int y,int wet,int dry,int serial,String place) {
        var g=GeoEngine.getInstance();
        var zone=ZoneManager.getInstance().getZone(x,y,wet,WaterZone.class);
        ck(zone!=null&&ZoneManager.getInstance().getZone(x,y,dry,WaterZone.class)==null,"native wet/dry control "+place);
        boolean geo=g.hasGeo(x,y);
        int height=geo?g.getNearestZ(GeoEngine.getGeoX(x),GeoEngine.getGeoY(y),wet):Integer.MIN_VALUE;
        var wire=new Wire();
        var p=player(classId,x,y,dry,serial,wire);
        ck(!p.isInsideZone(ZoneId.WATER)&&!p.isInWater(),"dry without timer");
        var first=wire.gauges.size();long start=System.nanoTime();double hp=p.getCurrentHp();
        p.setXYZ(x,y,wet);p.revalidateZone(true);
        ck(p.isInsideZone(ZoneId.WATER)&&p.isInWater()&&wire.gauges.size()==first+1,"native WaterZone enters timer");
        cf(place,geo,height,wet,zone.getWaterZ(),wire.gauges.getLast().ms);
        return new WaterRun(p,wire,hp,start,x,y,wet,dry,place);
    }
    static void cf(String place,boolean geo,int floor,int wet,int surface,int time) {
        System.out.printf("RETAIL_HOT_WATER_ENTER place=%s geo_loaded=%s nearest_geo_floor=%d wet_z=%d zone_surface=%d breath_ms=%d%n",place,geo,floor,wet,surface,time);
    }
    static void verifyWater(WaterRun r)throws Exception {
        int breath=r.wire.gauges.getFirst().ms;
        long timeout=r.start+(breath+8500L)*1_000_000L;
        while(r.wire.drown.size()<2&&System.nanoTime()<timeout)Thread.sleep(70);
        ck(r.wire.drown.size()>=2,"native water timer damage not observed "+r.place);
        var hit=r.wire.drown.getFirst();
        long first=(hit.when-r.start)/1_000_000L;
        double damage=r.hp-hit.hp,expected=Math.max(1,r.player.getMaxHp()/100d);
        ck(first>=breath-150&&first<breath+2800,"water startup boundary "+first);
        ck(Math.abs(damage-expected)<.025,"native water HP mismatch "+damage+" vs "+expected);
        r.player.setXYZ(r.x,r.y,r.dry);r.player.revalidateZone(true);
        ck(!r.player.isInWater()&&!r.player.isInsideZone(ZoneId.WATER)&&r.wire.gauges.getLast().ms==0,"exit native cancel/reset");
        int hits=r.wire.drown.size();
        Thread.sleep(2250);
        ck(hits==r.wire.drown.size(),"damage continued after dry exit");
        System.out.printf(Locale.ROOT,"RETAIL_HOT_WATER_PASS place=%s max_hp=%.2f damage=%.5f expected_stock_1pct=%.5f first_ms=%d gauge_reset=true post_exit_ticks=0%n",
            r.place,(double)r.player.getMaxHp(),damage,expected,first);
    }
    static void pondFloorCensus() {
        int[][] pools={{147290,-113079,147728,-113503,-2140,-2145},{142139,-116645,152831,-116245,-1412,-1413},
           {153464,-112547,152857,-113136,-1564,-1546},{157511,-115757,157929,-115061,-1803,-1807},
           {156846,-109278,157316,-109932,-2567,-2578},{152793,-108392,152228,-107872,-2703,-2715},
           {155457,-105825,156043,-105402,-2656,-2656}};
        var geo=GeoEngine.getInstance();
        for(int i=0;i<pools.length;i++){
            int[] k=pools[i];int low=Math.min(k[4],k[5]),high=Math.max(k[4],k[5]);
            int samples=0,wet=0,upper=0,lower=0;int dist=Integer.MAX_VALUE;
            for(int x=Math.min(k[0],k[2])+8;x<Math.max(k[0],k[2]);x+=16)
                for(int y=Math.min(k[1],k[3])+8;y<Math.max(k[1],k[3]);y+=16){
                    if(!geo.hasGeo(x,y))continue;
                    int z=geo.getNearestZ(GeoEngine.getGeoX(x),GeoEngine.getGeoY(y),(low+high)/2);
                    samples++;
                    if(ZoneManager.getInstance().getZone(x,y,z,WaterZone.class)!=null)wet++;
                    if(z>high)upper++;if(z<low)lower++;
                    dist=Math.min(dist,Math.max(0,Math.max(low-z,z-high)));
                }
            System.out.printf("RETAIL_HOT_POND_GEOMETRY pond=%d min=%d max=%d nearest_geodata_samples=%d native_water_at_floor=%d floor_above=%d floor_below=%d min_gap=%d%n",
                i+1,low,high,samples,wet,upper,lower,dist);
        }
    }
    static void run()throws Exception {
        ck(Boolean.getBoolean("retail.hot.isolated"),"isolation required");
        new GameServer();
        for(int i=0;i<140&&LoginServerThread.getInstance().getServerName()==null;i++)Thread.sleep(100);
        ck(LoginServerThread.getInstance().getServerName()!=null&&ServerStage.current()==0&&GeneralConfig.ALLOW_WATER,"startup/stock water/D");
        // Positive open-water control + real native Hot Springs pond using the legal narrow XML volume.
        var water1=water(0,-67000,230000,-4180,-3650,2,"open_human_fighter");
        var water2=water(10,-67100,230100,-4180,-3650,3,"open_human_mystic");
        var water3=water(0,147500,-113300,-2143,-2040,4,"hot_springs_pond_1");
        pondFloorCensus();
        boolean clean=true;
        try{diseases();}catch(Throwable e){System.out.println("RETAIL_HOT_DISEASE_BLOCK "+e);e.printStackTrace();clean=false;}
        for(var water:List.of(water1,water2,water3)) {
            try{verifyWater(water);}catch(Throwable e){System.out.println("RETAIL_HOT_WATER_BLOCK "+e);e.printStackTrace();clean=false;}
        }
        ck(clean,"one or more independent families inconclusive");
        System.out.println("RETAIL_HOT_COMPLETE");
    }
    public static void main(String[] args) {
        int status=0;
        try{run();}catch(Throwable e){System.out.println("RETAIL_HOT_FIXTURE_ERROR "+e);e.printStackTrace();status=2;}
        finally{
            for(var n:npcs)if(n.isSpawned())n.deleteMe();
            for(var p:players)if(p.isSpawned())p.deleteMe();
        }
        System.exit(status);
    }
}
