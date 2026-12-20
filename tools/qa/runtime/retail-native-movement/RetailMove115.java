import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.Door;
import org.l2jmobius.gameserver.entity.actor.templates.DoorTemplate;
import org.l2jmobius.gameserver.entity.actor.enums.creature.FenceState;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.data.xml.*;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.util.StatSet;

public final class RetailMove115 {
    static final int WALL = 0, DOOR = 1, FENCE = 2;
    static final java.util.Locale LOCALE = java.util.Locale.ROOT;
    static GeoEngine GEO;
    static PathFinding PF;
    record Point(int x,int y,int z) {}
    record Pair(Point a,Point b) {}
    static String label;
    static int actorSerial;
    static int failures;
    static boolean good(boolean yes,String message) {
        if (!yes) { failures++; System.out.println("MOVE115 FAIL "+message); }
        return yes;
    }
    static void admit(boolean yes,String message) {
        if (!yes) throw new IllegalStateException(message);
    }
    static Point pp(Creature a) { return new Point(a.getX(),a.getY(),a.getZ()); }
    static boolean clear(Point a,Point b) { return GEO.canMoveToTarget(a.x,a.y,a.z,b.x,b.y,b.z,0); }
    static boolean dynamic(Point a,Point b) { return GEO.isMovementObstacleBetween(a.x,a.y,a.z,b.x,b.y,b.z,0); }
    static double distance(Point a,Point b) { return Math.hypot(a.x-b.x,a.y-b.y); }
    static Point flat(int x,int y,int z) { return new Point(x,y,GEO.getHeight(x,y,z)); }

    static Pair find(boolean corner) {
        java.util.Random random=new java.util.Random(corner ? 115001 : 115002);
        for (int i=0;i<5000;i++) {
            int x=70400 + random.nextInt(7800), y=98500 + random.nextInt(4900);
            Point a=flat(x,y,-3500);
            if (!GEO.hasGeo(x,y)) continue;
            Point b=flat(x+192+random.nextInt(256),y+(corner ? random.nextInt(500)-250 : 0),a.z);
            if (!GEO.hasGeo(b.x,b.y) || Math.abs(a.z-b.z)>60 ||
                GEO.isMovementObstacleBetween(a.x,a.y,a.z,b.x,b.y,b.z,0)) continue;
            boolean ab=clear(a,b);
            if (corner ? ab : !ab) continue;
            if (corner) {
                var clip=GEO.getValidLocation(a.x,a.y,a.z,b.x,b.y,b.z,0);
                if (distance(a,b)-Math.hypot(a.x-clip.getX(),a.y-clip.getY())<=45) continue;
                var playerPath=PF.findPath(a.x,a.y,a.z,b.x,b.y,b.z,0,true);
                var mobPath=PF.findPath(a.x,a.y,a.z,b.x,b.y,b.z,0,false);
                if (playerPath==null || mobPath==null || playerPath.size()<2 || mobPath.size()<2) continue;
                if (playerPath.size()>5 || mobPath.size()>5) continue;
                System.out.printf("MOVE115 route player_points=%d npc_points=%d%n",playerPath.size(),mobPath.size());
            }
            System.out.printf("MOVE115 fixture kind=%s start=%s target=%s attempts=%d%n",corner?"corner":"open",a,b,i+1);
            return new Pair(a,b);
        }
        throw new IllegalStateException("Pinned tile search did not find candidate");
    }
    static Player player(Point a) {
        String nm="Mv115P"+(++actorSerial);
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(0),"move115",nm,
            new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        p.setOnlineStatus(true,false);
        p.spawnMe(a.x,a.y,a.z);
        p.setRunning();
        return p;
    }
    static Creature actor(boolean isPlayer,Point at,Player observer) {
        if (isPlayer) return observer;
        var npc=new Monster(NpcData.getInstance().getTemplate(22009));
        npc.spawnMe(at.x,at.y,at.z);
        npc.setRunning();
        return npc;
    }
    static void remove(Creature actor,Player observer) {
        if (actor!=null && actor!=observer) actor.deleteMe();
        observer.deleteMe();
    }
    static void request(Creature act,Point b) {
        act.getAI().setIntentionMoveTo(new Location(b.x,b.y,b.z));
    }
    static void corner(boolean isPlayer,Pair p) throws Exception {
        Player observer=player(isPlayer ? p.a : new Point(p.a.x-80,p.a.y-80,p.a.z));
        Creature act=null;
        try {
            act=actor(isPlayer,p.a,observer); Thread.sleep(500); request(act,p.b);
            long end=System.nanoTime()+8_000_000_000L;
            boolean routed=false, crossed=false;
            Point prev=pp(act);
            int steps=0;
            while (System.nanoTime()<end && distance(pp(act),p.b)>20) {
                routed |= act.isOnGeodataPath();
                Thread.sleep(25);
                Point now=pp(act);
                if (!now.equals(prev)) {
                    steps++;
                    crossed |= !clear(prev,now);
                    prev=now;
                }
            }
            boolean reached=distance(pp(act),p.b)<=20;
            System.out.printf("MOVE115 corner actor=%s routed=%b reached=%b unsafe_step=%b sampled_steps=%d final=%s%n",
                isPlayer?"player":"npc",routed,reached,crossed,steps,pp(act));
            good(routed && reached && !crossed && steps>3,"corner "+(isPlayer?"player":"npc"));
        } finally { remove(act,observer); }
    }

    static Door closedDoor(Point c) {
        StatSet s=new StatSet();
        s.set("id",99011501); s.set("name","QA_MOVE115_DOOR"); s.set("height",180);
        s.set("baseHpMax",100); s.set("open_method",0); s.set("default_status","close");
        s.set("pos",c.x+","+c.y+","+c.z); s.set("nodeZ",c.z);
        s.set("node1",(c.x-12)+","+(c.y-80)); s.set("node2",(c.x+12)+","+(c.y-80));
        s.set("node3",(c.x+12)+","+(c.y+80)); s.set("node4",(c.x-12)+","+(c.y+80));
        DoorData.getInstance().insertCollisionData(s);
        Door d=new Door(new DoorTemplate(s));
        d.setCurrentHp(d.getMaxHp()); d.spawnMe(c.x,c.y,c.z);
        return d;
    }
    static void blocker(boolean isPlayer,Pair p,int kind,boolean late) throws Exception {
        Player observer=player(isPlayer ? p.a : new Point(p.a.x-70,p.a.y-70,p.a.z));
        Creature act=null;
        Door d=null;
        org.l2jmobius.gameserver.entity.actor.instance.Fence f=null;
        String nm=kind==DOOR?"door":"fence";
        Point mid=flat((p.a.x+p.b.x)/2,p.a.y,p.a.z);
        try {
            act=actor(isPlayer,p.a,observer); Thread.sleep(500);
            if (late) {request(act,p.b); Thread.sleep(140);}
            if (kind==DOOR) d=closedDoor(mid);
            else f=FenceData.getInstance().spawnFence(mid.x,mid.y,mid.z,24,160,1,0,FenceState.CLOSED);
            admit(dynamic(p.a,p.b),"native "+nm+" detector did not see fixture barrier");
            if (!late) request(act,p.b);
            Point prev=pp(act);
            boolean crossed=false;
            double farX=prev.x;
            int samples=0;
            long end=System.nanoTime()+4_500_000_000L;
            while (System.nanoTime()<end) {
                Thread.sleep(25);
                Point now=pp(act);
                if (!now.equals(prev)) { samples++; crossed |= dynamic(prev,now); prev=now; }
                farX=Math.max(farX,now.x);
                if (!act.isMoving() && samples>0) break;
            }
            boolean stoppedBefore=farX<mid.x;
            System.out.printf(LOCALE,"MOVE115 blocker actor=%s type=%s late=%b crossed_segment=%b before_plane=%b far_x=%.0f barrier_x=%d final=%s%n",
                isPlayer?"player":"npc",nm,late,crossed,stoppedBefore,farX,mid.x,pp(act));
            good(!crossed && stoppedBefore,nm+" "+(isPlayer?"player":"npc")+" late="+late);
        } finally {
            if (d!=null) d.decayMe();
            if (f!=null) {f.decayMe(); FenceData.getInstance().removeFence(f);}
            remove(act,observer);
        }
    }

    static void perf(Pair corner,Pair open) {
        var clock=java.lang.management.ManagementFactory.getThreadMXBean();
        admit(clock.isCurrentThreadCpuTimeSupported(),"CPU-time measurement unsupported");
        if (!clock.isThreadCpuTimeEnabled()) clock.setThreadCpuTimeEnabled(true);
        long total=0L;
        for(int batch=-1;batch<5;batch++) {
            int count=0;
            long t=clock.getCurrentThreadCpuTime();
            for(int i=0;i<500;i++) {
                Pair p=(i%2==0)?corner:open;
                var r=PF.findPath(p.a.x,p.a.y,p.a.z,p.b.x,p.b.y,p.b.z,0,(i%4<2));
                if (r!=null) count+=r.size();
            }
            long elapsed=clock.getCurrentThreadCpuTime()-t;
            if (batch>=0) {
                total+=elapsed;
                System.out.printf("MOVE115 cpu bench=path_queries batch=%d queries=500 cpu_ns=%d checksum=%d%n",batch,elapsed,count);
            }
        }
        System.out.printf("MOVE115 cpu_total queries=2500 cpu_ns=%d%n",total);
    }
    public static void main(String[] args) throws Exception {
        label=args[0];
        admit(Boolean.getBoolean("l2dex.move115.isolated"),"isolated QA only");
        new GameServer();
        GEO=GeoEngine.getInstance(); PF=PathFinding.getInstance();
        admit(GeoEngineConfig.PATHFINDING==2,"unexpected packaged pathfinding setting");
        admit(GEO.hasGeo(70400,100300),"required pinned 22_21 tile not loaded");
        Pair corner=find(true), open=find(false);
        perf(corner,open);
        for(boolean actor : new boolean[]{true,false}) {
            corner(actor,corner);
            for (int obstacle : new int[]{DOOR,FENCE})
                for (boolean late : new boolean[]{false,true}) blocker(actor,open,obstacle,late);
        }
        System.out.printf("MOVE115 DONE mode=%s failures=%d%n",label,failures);
        System.exit(failures==0 ? 0 : 1);
    }
}
