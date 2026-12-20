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
        if(!Boolean.getBoolean("retail.gordon.isolated")||args.length!=1||!(args[0].equals("stock")||args[0].equals("opened")||args[0].equals("promote"))) throw new IllegalArgumentException("isolated only: stock|opened");
        final boolean stock=args[0].equals("stock"), promote=args[0].equals("promote");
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
        if (promote) {
            long start=ms();
            int samples=0;
            while(ms()-start<15_000){
                if(ServerStage.current()!=0||World.findObject(oid)!=boss||!boss.isStageSealed()||!boss.isInvisible()||!boss.isImmobilized()
                   ||!boss.isCoreAIDisabled()||boss.isMoving()||Math.hypot(boss.getX()-HOME[0],boss.getY()-HOME[1])>2)
                    throw new IllegalStateException("promote fixture stock stage sealed state moved or changed");
                samples++;
                Thread.sleep(100);
            }
            System.out.printf("GORDON_PROMOTE_SEALED samples=%d oid=%d stationary=true%n",samples,oid);
            int nextStage=ServerStage.count()-1;
            ServerStage.set(nextStage,false);
            if(ServerStage.current()!=nextStage||boss.isStageSealed()
                ||ServerStage.isSealed(boss)||World.findObject(oid)!=boss||manager.getBosses().get(ID)!=boss)
                throw new IllegalStateException("same-object native stage transition did not open Gordon");
            System.out.printf("GORDON_PROMOTE_UNSEALED oid=%d same_world_object=true stage=%d%n",oid,nextStage);
        }
        long start=ms(), next=start, stop=-1, longest=0, lastXY=start;
        int index=0, stopX=0,stopY=0,stopZ=0,baselineX=boss.getX(),baselineY=boss.getY(),priorX=baselineX,priorY=baselineY,changes=0;
        double maxDelta=0,maxFromHome=0;
        boolean flagsHeld=true,seenFirst=false,everMoving=false;
        boolean resealed=false;
        while(ms()-start<(stock?15_000:240_000)){
            long now=ms();
            if(!World.getPlayers().isEmpty()||manager.getBosses().get(ID)!=boss||!boss.isSpawned()||boss.isDead()||boss.isInCombat())throw new IllegalStateException("non-empty or changed native subject");
            boolean sealed=ServerStage.isSealed(boss), moving=boss.isMoving();
            int x=boss.getX(), y=boss.getY(), z=boss.getZ();
            String route=walker.getRouteName(boss);
            if(sealed!=stock)throw new IllegalStateException("unexpected sealed state mode="+args[0]+" sealed="+sealed);
            if(now>=next){ System.out.printf("GORDON_SAMPLE mode=%s elapsed_ms=%d oid=%d sealed=%b route=%s moving=%b x=%d y=%d z=%d heading=%d players=0%n",args[0],now-start,oid,sealed,route,moving,x,y,z,boss.getHeading()); next=now+1000; }
            if(stock){
                boolean worldSame=World.findObject(oid)==boss;
                if(x!=priorX||y!=priorY){changes++;lastXY=now;priorX=x;priorY=y;}
                maxDelta=Math.max(maxDelta,Math.hypot(x-baselineX,y-baselineY));
                maxFromHome=Math.max(maxFromHome,Math.hypot(x-HOME[0],y-HOME[1]));
                flagsHeld&=sealed&&boss.isStageSealed()&&boss.isInvisible()&&boss.isImmobilized()&&boss.isCoreAIDisabled()&&worldSame;
                seenFirst|=near(x,y,z,P[0]);
                everMoving|=moving;
                if(now>=next-1000&&now<next-900)System.out.printf("GORDON_STOCK_FLAGS elapsed_ms=%d stage_sealed=%b invisible=%b immobilized=%b core_disabled=%b world_same=%b changes=%d%n",
                  now-start,boss.isStageSealed(),boss.isInvisible(),boss.isImmobilized(),boss.isCoreAIDisabled(),worldSame,changes);
            }
            else if(route.equals("gordon")&&boss.isWalker()){
                if(index<P.length&&near(x,y,z,P[index])){
                    ++index;
                    System.out.printf("GORDON_WAYPOINT elapsed_ms=%d oid=%d index=%d x=%d y=%d z=%d%n",now-start,oid,index,x,y,z);
                }
                if(promote && index==2 && !resealed && moving){
                    resealed=true;
                    long sealStart=ms();
                    ServerStage.set(0,false);
                    Thread.sleep(200);
                    int sealX=boss.getX(),sealY=boss.getY(),samples=0;
                    while(ms()-sealStart<12_000){
                        if(ServerStage.current()!=0||World.findObject(oid)!=boss||!boss.isStageSealed()||!boss.isInvisible()
                            ||!boss.isImmobilized()||boss.isMoving()||boss.getX()!=sealX||boss.getY()!=sealY)
                            throw new IllegalStateException("same object moved or changed while resealed mid-patrol");
                        samples++;
                        Thread.sleep(100);
                    }
                    System.out.printf("GORDON_PROMOTE_MID_SEAL oid=%d samples=%d stopped_at=%d,%d stationary=true%n",oid,samples,sealX,sealY);
                    ServerStage.set(ServerStage.count()-1,false);
                    if(World.findObject(oid)!=boss||manager.getBosses().get(ID)!=boss||boss.isStageSealed())
                        throw new IllegalStateException("same-object native second stage wake failed");
                    System.out.printf("GORDON_PROMOTE_MID_WAKE oid=%d same_world_object=true%n",oid);
                    continue;
                }
                if(index>=5&&!moving&&near(x,y,z,P[4])){
                    if(stop<0||x!=stopX||y!=stopY||z!=stopZ){stop=now;stopX=x;stopY=y;stopZ=z;}
                    longest=Math.max(longest,now-stop);
                }else{ stop=-1; }
                if(index==P.length){
                    if(promote && !resealed)throw new IllegalStateException("same-object reseal control not exercised");
                    if(longest<3600){System.out.printf("GORDON_INCONCLUSIVE first_stop_ms=%d configured_ms=4000%n",longest);return 2;}
                    System.out.printf("GORDON_PASS mode=%s oid=%d waypoints=%d first_stop_ms=%d configured_ms=4000 resumed=true full_lap=false%n",args[0],oid,index,longest);return 0;
                }
            }
            Thread.sleep(100);
        }
        if(stock){
            long quiet=ms()-lastXY;
            String state=changes==0?"stable":quiet>=2000?"queued_leg_continued_then_stopped":"movement_still_observed_at_15s";
            System.out.printf(java.util.Locale.ROOT,"GORDON_STOCK_OUTCOME flags=%b max_delta=%.1f max_from_home=%.1f changes=%d quiet_ms=%d first_waypoint=%b state=%s%n",
                flagsHeld,maxDelta,maxFromHome,changes,quiet,seenFirst,state);
            if(!flagsHeld||changes!=0||everMoving||maxFromHome>2||seenFirst)return 1;
            System.out.printf("GORDON_PASS mode=stock_hidden_control oid=%d seal_flags_held=true motion_leak_observed=%b%n",oid,changes!=0);
            return 0;
        }
        System.out.printf("GORDON_INCONCLUSIVE mode=opened oid=%d waypoints=%d first_stop_ms=%d%n",oid,index,longest);return 2;
    }
}
