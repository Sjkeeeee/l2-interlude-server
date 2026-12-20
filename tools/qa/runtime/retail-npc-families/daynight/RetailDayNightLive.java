import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;

public final class RetailDayNightLive {
    static Spawn find(int id, int x, int y, int z) {
        var rows=SpawnTable.getInstance().getSpawns(id).stream().filter(s->{
            var p=s.getSpawnLocation();
            return p!=null ? p.getX()==x&&p.getY()==y&&p.getZ()==z : s.getX()==x&&s.getY()==y&&s.getZ()==z;
        }).toList();
        if(rows.size()!=1)throw new IllegalStateException("expected one XML slot id="+id+" xyz="+x+","+y+","+z+" found="+rows.size());
        return rows.getFirst();
    }
    static Npc active(Spawn slot) {
        var n=slot.getLastSpawn();
        return n!=null&&n.isSpawned()&&!n.isDead()&&World.findObject(n.getObjectId())==n?n:null;
    }
    static int id(Npc n){return n==null?0:n.getObjectId();}
    public static void main(String[] args) {
        int result=1;
        try { result=run(args); }
        catch(Throwable ex){ System.out.println("DAYNIGHT_ERROR"); ex.printStackTrace(); }
        finally { System.out.flush(); System.err.flush(); }
        System.exit(result);
    }
    static int run(String[] args)throws Exception {
        if(!Boolean.getBoolean("retail.daynight.isolated")||args.length!=1)
            throw new IllegalArgumentException("isolated only, specify positive wall seconds");
        int seconds=Integer.parseInt(args[0]);
        if(seconds<15)throw new IllegalArgumentException("need at least 15 wall seconds");
        new GameServer();
        var clock=GameTimeTaskManager.getInstance();
        Spawn day=find(21547,48027,-56062,-2532);
        Spawn night=find(21547,47005,-58115,-2294);
        Spawn heathen=find(21438,98868,-61027,-2773);
        Spawn control=find(31509,97264,-90784,-2786);
        long deadline=System.nanoTime()+seconds*1_000_000_000L;
        Boolean before=null;
        Npc outgoing=null,outgoingHeathen=null,controlActor=null;
        long edge=0;
        int stable=0;
        while(System.nanoTime()<deadline){
            int time=clock.getGameTime();
            boolean isNight=clock.isNight();
            Npc d=active(day),n=active(night),h=active(heathen),c=active(control);
            boolean matches=isNight?d==null&&n!=null&&h!=null:d!=null&&n==null&&h==null;
            if(before==null){
                if(matches&&c!=null&&isNight==(time<360)){
                    before=isNight;outgoing=isNight?n:d;outgoingHeathen=h;controlActor=c;
                    System.out.printf("DAYNIGHT_BASE minute=%d night=%b dayObj=%d nightObj=%d heathenObj=%d control=%d zone=%s%n",time,isNight,id(d),id(n),id(h),id(c),java.util.TimeZone.getDefault().getID());
                }
            }else if(isNight!=before){
                if(edge==0){
                    int boundary=isNight?0:360;
                    if(time<boundary||time>boundary+1)throw new IllegalStateException("bad boundary at minute "+time);
                    edge=System.nanoTime();
                    System.out.printf("DAYNIGHT_EDGE minute=%d night=%b%n",time,isNight);
                }
                boolean retired=!outgoing.isSpawned()&&World.findObject(outgoing.getObjectId())!=outgoing
                    &&(outgoingHeathen==null||(!outgoingHeathen.isSpawned()&&World.findObject(outgoingHeathen.getObjectId())!=outgoingHeathen));
                if(matches&&retired&&c==controlActor){
                    if(++stable==3){
                        System.out.printf("DAYNIGHT_PASS minute=%d night=%b dayObj=%d nightObj=%d heathenObj=%d control=%d%n",time,isNight,id(d),id(n),id(h),id(c));
                        return 0;
                    }
                } else stable=0;
                if(System.nanoTime()-edge>15_000_000_000L)throw new IllegalStateException("clock edge observed but XML spawn retirement/activation failed");
            }else if(c!=controlActor){
                throw new IllegalStateException("always-on control changed");
            }
            Thread.sleep(250);
        }
        if(edge==0)System.out.println("DAYNIGHT_INCONCLUSIVE no natural edge or valid startup census in budget");
        else System.out.println("DAYNIGHT_INCONCLUSIVE transition at timeout");
        return 2;
    }
}
