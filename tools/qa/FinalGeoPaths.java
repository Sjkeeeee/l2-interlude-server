import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.data.xml.FenceData;
import org.l2jmobius.gameserver.entity.actor.enums.creature.FenceState;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.geoengine.pathfinding.PathFinding;
import org.l2jmobius.gameserver.geoengine.pathfinding.GeoLocation;

public class FinalGeoPaths {
    record Point(int x,int y,int z) {}
    record Region(String name, Point clearA, Point clearB, Point blockedB) {}

    private static Point p(int x,int y,int z) { return new Point(x,y,z); }
    private static final Region[] REGIONS = {
        new Region("Catacomb", p(49450,170287,-4976), p(49482,170287,-4976), p(49770,169967,-4960)),
        new Region("ToI", p(113478,15004,-5096), p(113510,15004,-5096), p(113862,15388,-5096)),
        new Region("LoA", p(135600,114380,-3720), p(135632,114380,-3720), p(135920,114380,-3720)),
        new Region("FoG", p(179433,-117132,-3608), p(179465,-117132,-3608), p(179113,-117452,-3608)),
        new Region("MoS", p(118885,-76035,-3392), p(118917,-76035,-3392), p(119077,-75843,-3360))
    };

    private static void check(boolean result,String name) {
        if (!result) throw new AssertionError(name);
        System.out.println("FINAL_GEO PASS "+name);
    }
    private static List<GeoLocation> path(Point a,Point b,int instance) {
        return PathFinding.getInstance().findPath(a.x,a.y,a.z,b.x,b.y,b.z,instance,false);
    }
    private static boolean canMove(GeoEngine g,Point a,Point b,int instance) {
        return g.canMoveToTarget(a.x,a.y,a.z,b.x,b.y,b.z,instance);
    }
    private static boolean canSee(GeoEngine g,Point a,Point b,int instance) {
        return g.canSeeTarget(a.x,a.y,a.z,b.x,b.y,b.z,instance);
    }
    private static void terrain(GeoEngine g,Region r) {
        var a=r.clearA; var b=r.clearB; var blocked=r.blockedB;
        check(g.hasGeo(a.x,a.y) && g.hasGeo(b.x,b.y) && g.hasGeo(blocked.x,blocked.y),r.name+" mapped");
        check(g.getHeight(a.x,a.y,a.z)==a.z && g.getHeight(b.x,b.y,b.z)==b.z,r.name+" known terrain levels");
        check(canMove(g,a,b,0) && canSee(g,a,b,0) && path(a,b,0)!=null,r.name+" valid route");
        check(!canMove(g,a,blocked,0) && !canSee(g,a,blocked,0),r.name+" direct obstacle");
    }
    private static void floors(GeoEngine g) {
        for (var region : REGIONS) {
            var a=region.clearA;
            for (int dx=-768;dx<=768;dx+=16) for (int dy=-768;dy<=768;dy+=16) {
                var x=a.x+dx; var y=a.y+dy;
                if(!g.hasGeo(x,y)) continue;
                var low=g.getHeight(x,y,-12_000);
                var high=g.getHeight(x,y,12_000);
                if(high-low<176) continue;
                var from=p(x,y,low); var to=p(x,y,high);
                var loc=g.getValidLocation(from.x,from.y,from.z,to.x,to.y,to.z,0);
                check(!canMove(g,from,to,0) && !canMove(g,to,from,0) && loc.getZ()==low,"separate terrain floors cannot be traversed as the same point: "+region.name);
                return;
            }
        }
        throw new AssertionError("Fixture did not find split-level terrain in the six verified tiles");
    }
    private static void dynamic(GeoEngine g,boolean expectSafePath) {
        var a=REGIONS[0].clearA;
        var b=REGIONS[0].clearB;
        var fence=FenceData.getInstance().spawnFence((a.x+b.x)/2,a.y,a.z,8,96,1,0,FenceState.OPENED);
        try {
            check(canMove(g,a,b,0) && canSee(g,a,b,0) && path(a,b,0)!=null,"open fence");
            fence.setState(FenceState.CLOSED);
            check(!canMove(g,a,b,0) && !canMove(g,b,a,0) && !canSee(g,a,b,0) && !canSee(g,b,a,0),"closed fence blocks direct route and sight in both directions");
            check(canMove(g,a,b,1) && canSee(g,a,b,1) && path(a,b,1)!=null,"closed fence belongs to its own instance");
            var calculated=path(a,b,0);
            var safe=calculated==null;
            if(calculated!=null) {
                safe=true; var start=a;
                for(var node:calculated) {
                    var next=p(node.getX(),node.getY(),node.getZ());
                    if(!canMove(g,start,next,0)) safe=false;
                    start=next;
                }
                if(!canMove(g,start,b,0)) safe=false;
            }
            System.out.println("FINAL_GEO dynamic route accepts only usable segments="+safe);
            if(expectSafePath) check(safe,"pathfinding does not return a route through closed fence");
            fence.setState(FenceState.OPENED);
            check(canMove(g,a,b,0) && canSee(g,a,b,0) && path(a,b,0)!=null,"reopening restores direct route");
        } finally {
            fence.deleteMe();
        }
    }
    private static void gate(GeoEngine g) {
        var door=DoorData.getInstance().getDoor(19210001);
        check(door!=null,"native Gludio door loaded");
        var open=door.isOpen();
        var a=p(-18416,113023,-2768); var b=p(-18416,113107,-2768);
        try {
            door.openMe();
            check(canMove(g,a,b,0)&&canSee(g,a,b,0),"open native door");
            door.closeMe();
            check(!canMove(g,a,b,0)&&!canSee(g,a,b,0),"closed native door");
        } finally {
            if(open) door.openMe(); else door.closeMe();
        }
    }
    public static void main(String[] args) throws Exception {
        var config=Files.readString(Path.of("config","Database.ini"));
        var privateDb=Pattern.compile("(?m)^URL[ \t]*=[ \t]*jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/l2dex_test_[a-zA-Z0-9_]+[ \t]*$");
        if (!privateDb.matcher(config).find()) {
            throw new IllegalStateException("Use an isolated loopback l2dex_test_* schema");
        }
        new GameServer();
        var g=GeoEngine.getInstance();
        for(var r:REGIONS) terrain(g,r);
        floors(g);
        gate(g);
        dynamic(g,args.length==0);
        System.out.println("FINAL_GEO DONE");
    }
}
