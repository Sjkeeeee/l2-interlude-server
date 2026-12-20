import java.util.ArrayList;
import java.util.TreeMap;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.instance.Chest;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
public final class RetailChestCensus {
    static boolean box(int i){return i>=18265&&i<=18298;}
    static boolean mimic(int i){return (i>=21801&&i<=21822)||i==21671||i==21694||i==21717||i==21740||i==21763||i==21786;}
    public static void main(String[] args) {
        try {
            if(!Boolean.getBoolean("retail.chest.isolated"))throw new IllegalStateException("isolated QA only");
            new GameServer();
            var login=LoginServerThread.getInstance();
            for(int i=0;i<100 && login.getServerName()==null;i++)Thread.sleep(100);
            if(login.getServerName()==null)throw new IllegalStateException("LoginServer registration missing");
            var counts=new TreeMap<Integer,String>(); int boxes=0,mimics=0,liveBoxes=0,liveMimics=0;
            for(var e:SpawnTable.getInstance().getSpawnTable().entrySet()) {
                int i=e.getKey();
                if(!box(i)&&!mimic(i))continue;
                int live=0;
                for(Spawn s:e.getValue()) for(var n:s.getSpawnedNpcs())
                    if(n instanceof Chest c && c.isSpawned() && !c.isDead() && World.findObject(c.getObjectId())==c)live++;
                if(box(i)){boxes+=e.getValue().size();liveBoxes+=live;}
                else {mimics+=e.getValue().size();liveMimics+=live;}
                counts.put(i,e.getValue().size()+"/"+live);
            }
            System.out.printf("CHEST_NATIVE_CENSUS box_slots=%d box_world_objects=%d mimic_slots=%d mimic_world_objects=%d per_id_slot_live=%s%n",
                boxes,liveBoxes,mimics,liveMimics,counts);
            if(boxes==0||liveBoxes==0)throw new IllegalStateException("NoSpawns accidentally enabled or census incomplete");
            System.out.println("CHEST_NATIVE_CENSUS_PASS");System.out.flush();System.exit(0);
        } catch(Throwable ex){System.out.println("CHEST_ERROR");ex.printStackTrace();System.out.flush();System.exit(1);}
    }
}

