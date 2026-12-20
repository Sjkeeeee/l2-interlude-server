import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.RaidBossSpawnManager;
import org.l2jmobius.gameserver.managers.WalkingManager;

public final class RetailGordonLive {
    static final int ID=29095;
    static final int[] HOME={147408,-43552,-2328};
    // Route point 0 has home XY and is skipped by native WalkingManager on spawn.
    static final int[][] P={{147927,-43264,-2296},{148668,-43435,-2312},{149308,-43910,-2464},{150447,-44190,-2608},{151346,-44070,-2736},{152074,-43362,-2816}};
    static long ms(){ return System.nanoTime()/1_000_000L; }
    static boolean near(int x,int y,int z,int[] p){ return Math.hypot(x-p[0],y-p[1])<=48&&Math.abs(z-p[2])<=128; }
    public static void main(String[] args) {
        int result=1;
        try { result=run(args); }
        catch(Throwable ex){ System.out.println("GORDON_ERROR "+ex); ex.printStackTrace(); }
        System.exit(result);
    }
    static int run(String[] args)throws Exception {
        if(!Boolean.getBoolean("retail.gordon.isolated")||args.length!=1||!(args[0].equals("stock")||args[0].equals("opened"))) throw new IllegalArgumentException("isolated only: stock|opened");
        final boolean stock=args[0].equals("stock");
        new GameServer();
        var geo=GeoEngine.getInstance();
        if(!geo.hasGeo(HOME[0],HOME[1]))throw new IllegalStateException("missing pinned geodata at home");
        for(int[] p:P)if(!geo.hasGeo(p[0],p[1]))throw new IllegalStateException("missing pinned waypoint geodata");
        var manager=RaidBossSpawnManager.getInstance();
        var boss=manager.getBosses().get(ID);
        var home=manager.getSpawns().get(ID);
        if(boss==null||home==null||home.getX()!=HOME[0]||home.getY()!=HOME[1]||home.getZ()!=HOME[2]||boss.getSpawn()!=home)throw new IllegalStateException("native raid SQL object/home not found");
        var walker=WalkingManager.getInstance();
        final int oid=boss.getObjectId();
        long start=ms(), next=start, stop=-1, longest=0;
        int index=0, stopX=0,stopY=0,stopZ=0;
        while(ms()-start<(stock?7_000:240_000)){
            long now=ms();
            if(!World.getPlayers().isEmpty()||manager.getBosses().get(ID)!=boss||!boss.isSpawned()||boss.isDead()||boss.isInCombat())throw new IllegalStateException("non-empty or changed native subject");
            boolean sealed=ServerStage.isSealed(boss), moving=boss.isMoving();
            int x=boss.getX(), y=boss.getY(), z=boss.getZ();
            String route=walker.getRouteName(boss);
            if(sealed!=stock)throw new IllegalStateException("unexpected sealed state mode="+args[0]+" sealed="+sealed);
            if(now>=next){ System.out.printf("GORDON_SAMPLE mode=%s elapsed_ms=%d oid=%d sealed=%b route=%s moving=%b x=%d y=%d z=%d heading=%d players=0%n",args[0],now-start,oid,sealed,route,moving,x,y,z,boss.getHeading()); next=now+1000; }
            if(stock){ if(!near(x,y,z,HOME)||!boss.isImmobilized()||!boss.isInvisible())throw new IllegalStateException("stock sealed boss did not remain concealed near home"); }
            else if(route.equals("gordon")&&boss.isWalker()){
                if(index<P.length&&near(x,y,z,P[index])){
                    ++index;
                    System.out.printf("GORDON_WAYPOINT elapsed_ms=%d oid=%d index=%d x=%d y=%d z=%d%n",now-start,oid,index,x,y,z);
                }
                if(index>=5&&!moving&&near(x,y,z,P[4])){
                    if(stop<0||x!=stopX||y!=stopY||z!=stopZ){stop=now;stopX=x;stopY=y;stopZ=z;}
                    longest=Math.max(longest,now-stop);
                }else{ stop=-1; }
                if(index==P.length){
                    if(longest<3600){System.out.printf("GORDON_INCONCLUSIVE first_stop_ms=%d configured_ms=4000%n",longest);return 2;}
                    System.out.printf("GORDON_PASS mode=opened oid=%d waypoints=%d first_stop_ms=%d configured_ms=4000 resumed=true full_lap=false%n",oid,index,longest);return 0;
                }
            }
            Thread.sleep(100);
        }
        if(stock){System.out.printf("GORDON_PASS mode=stock oid=%d sealed=true stayed_home=true%n",oid);return 0;}
        System.out.printf("GORDON_INCONCLUSIVE mode=opened oid=%d waypoints=%d first_stop_ms=%d%n",oid,index,longest);return 2;
    }
}
