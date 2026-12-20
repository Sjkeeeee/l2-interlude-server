import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Set;

public final class RetailStage12Hunt {
    public static void items(RetailProfessionNative h,int item,int total,int cap,int... ids)throws Exception{
        var targets=Arrays.stream(ids).boxed().toList();int kills=0;
        while(h.count(item)<total&&kills<cap){
            var n=h.liveNpcs(targets,Set.of()).stream()
                .min(Comparator.comparingDouble(p->h.player().calculateDistance3D(p))).orElse(null);
            if(n==null){h.waitFor(()->!h.liveNpcs(targets,Set.of()).isEmpty(),Duration.ofSeconds(200),"native respawns "+targets);continue;}
            h.kill(n,"item_"+item+"_of_"+total,1539);kills++;
        }
        h.ck(h.count(item)==total,"native item incomplete "+item+" count="+h.count(item)+" kills="+kills);
        h.say("PHASE","item="+item+" count="+total+" native_kills="+kills);
    }
}
