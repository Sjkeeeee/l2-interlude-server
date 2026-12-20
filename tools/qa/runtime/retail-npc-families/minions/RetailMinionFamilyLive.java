import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;

/** Runtime fixture only. Selects native spawn rows; uses controlled server damage, not client attacks. */
public final class RetailMinionFamilyLive {
    private static final int ACTOR_ID=268502001;
    private record Case(int chief, String file, int leaderSeconds, Map<Integer, Long> census,
        int casualty, long memberSeconds) {}
    private record Group(Case fixture, Spawn spawn, Monster leader) {}

    private static void ck(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    private static long now() { return System.nanoTime()/1_000_000L; }
    private static void until(BooleanSupplier test,long ms,String reason) throws Exception {
        final long end=now()+ms;
        while (!test.getAsBoolean()) { ck(now()<end,reason); Thread.sleep(100); }
    }
    private static List<Monster> living(Monster leader) {
        return leader.getMinionList().getSpawnedMinions().stream()
            .filter(m -> m.getLeader()==leader && m.isSpawned() && !m.isAlikeDead()).toList();
    }
    private static Map<Integer,Long> census(Monster leader) {
        return living(leader).stream().collect(Collectors.groupingBy(Monster::getId,TreeMap::new,Collectors.counting()));
    }
    private static int number(Element e,String key) { return Integer.parseInt(e.getAttribute(key)); }

    private static Group open(Case c) throws Exception {
        var factory=DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setValidating(false);
        var ns=factory.newDocumentBuilder().parse(Path.of("data/spawns/Others",c.file()).toFile()).getElementsByTagName("npc");
        Element row=null;
        for(int i=0;i<ns.getLength();i++) {
            var n=(Element)ns.item(i);
            if(n.getAttribute("id").equals(Integer.toString(c.chief())) && n.hasAttribute("x")) { row=n; break; }
        }
        ck(row!=null,"native spawn row missing "+c.chief());
        int nativeSeconds=number(row,"respawnDelay");
        ck(nativeSeconds==c.leaderSeconds()&&!row.hasAttribute("respawnRandom"),"spawn data drift "+c.chief());
        var spawn=new Spawn(c.chief());
        spawn.setXYZ(number(row,"x"),number(row,"y"),number(row,"z"));
        spawn.setHeading(number(row,"heading"));
        spawn.setAmount(1);
        spawn.setRespawnDelay(nativeSeconds,0);
        ck(spawn.init()==1,"native Spawn.init failed for "+c.chief());
        var leader=(Monster)spawn.getSpawnedNpcs().getFirst();
        until(() -> census(leader).equals(c.census()),2500,"initial owned minion census "+c.chief());
        ck(!leader.isRaid()&&!NpcConfig.FORCE_DELETE_MINIONS,"not intended ordinary leader/default policy");
        var holder=leader.getTemplate().getParameters().getMinionList("Privates").stream()
            .filter(h -> h.getId()==c.casualty()).findFirst().orElseThrow();
        ck(holder.getRespawnTime()==c.memberSeconds(),"loaded member delay drift "+c.chief());
        ck(!NpcConfig.MINIONS_RESPAWN_TIME.containsKey(c.casualty()),"unexpected config override "+c.casualty());
        System.out.printf("RETAIL_MINION_LOADED leader=%d census=%s leader_s=%d member_xml_s=%d owner_valid=true xyz=%d,%d,%d%n",
            c.chief(),census(leader),nativeSeconds,holder.getRespawnTime(),leader.getX(),leader.getY(),leader.getZ());
        return new Group(c,spawn,leader);
    }

    private static void hit(Monster npc,Player actor,double damage) {
        double before=npc.getCurrentHp();
        npc.reduceCurrentHp(damage,actor,null);
        ck(npc.getCurrentHp()<before,"native damage did not change HP "+npc.getId());
    }
    private static Monster assist(Group g,Player actor,boolean hitLeader) throws Exception {
        var l=g.leader();
        var own=living(l);
        ck(l.getHating(actor)==0&&own.stream().allMatch(m -> m.getHating(actor)==0),"non-neutral setup");
        var member=own.stream().filter(m -> m.getId()==g.fixture().casualty()).findFirst().orElseThrow();
        hit(hitLeader?l:member,actor,10);
        long siblingCount=own.stream().filter(m -> m!=member && m.getHating(actor)>0).count();
        ck(l.getHating(actor)>0 && siblingCount==own.size()-1 &&
            (!hitLeader||member.getHating(actor)>0),"native assist propagation "+g.fixture().chief());
        System.out.printf("RETAIL_MINION_ASSIST leader=%d source=%s leader_hate=%d siblings_with_hate=%d controlled_damage=true%n",
            g.fixture().chief(),hitLeader?"leader":"member",l.getHating(actor),siblingCount);
        return member;
    }
    private static void kill(Monster npc,Player actor) throws Exception {
        hit(npc,actor,npc.getCurrentHp()*2+100);
        until(npc::isAlikeDead,1500,"native lethal callback "+npc.getId());
    }
    /** Read-only secondary guard for the native queue; elapsed durations/census remain independently observable. */
    private static ScheduledFuture<?> pending(Group g, Monster member) throws Exception {
        var list=g.leader().getMinionList();
        var field=list.getClass().getDeclaredField("_nativeRespawns");
        field.setAccessible(true);
        var map=(Map<?,?>)field.get(list);
        synchronized(map) {
            return (ScheduledFuture<?>)map.get(member);
        }
    }
    private static Monster liveLeader(Group g) {
        return (Monster)g.spawn().getSpawnedNpcs().stream()
            .filter(n -> n.isSpawned()&&!n.isAlikeDead()).findFirst().orElse(null);
    }
    public static void main(String[] args) throws Exception {
        try {
            run(args);
            System.out.println("RETAIL_MINION_FIXTURE_COMPLETE");
            System.exit(0);
        } catch(Exception|AssertionError e) {
            System.out.println("RETAIL_MINION_FIXTURE_ERROR "+e);
            e.printStackTrace();
            System.exit(1);
        }
    }
    private static void run(String[] args) throws Exception {
        ck(Boolean.getBoolean("retail.minions.isolated") && args.length==1 &&
            Set.of("baseline","contract").contains(args[0]),"isolated baseline/contract required");
        new GameServer();
        until(() -> LoginServerThread.getInstance().getServerName()!=null,30000,"registration");
        ck(ServerStage.current()==0,"stage D required");
        final var player=Player.load(ACTOR_ID);
        ck(player!=null&&!player.isGM(),"disposable ordinary actor required");
        InertActor.bind(player);
        final var delu=open(new Case(27093,"20_23.xml",60,Map.of(20253,4L),20253,60));
        final var snipe=open(new Case(20751,"20_21.xml",45,Map.of(20752,2L,21039,1L),20752,0));
        ck(player.calculateDistance2D(delu.leader())>3000&&player.calculateDistance2D(snipe.leader())>3000,
            "actor must be outside autonomous aggro; no natural attack range is being claimed");
        final var a=assist(delu,player,false);
        final var b=assist(snipe,player,true);
        final long deathA=now();
        kill(a,player);
        kill(b,player);
        ck(living(delu.leader()).size()==3&&living(snipe.leader()).size()==2,"owned census drop after death");
        final boolean contract="contract".equals(args[0]);
        long returned=-1;
        while(now()-deathA<70_000) {
            final int size=living(delu.leader()).size();
            ck(size==3||size==4,"Delu cohort overfilled or lost");
            if(census(delu.leader()).equals(delu.fixture().census())&&returned<0) returned=now()-deathA;
            if(contract&&returned>=0) ck(size==4,"replacement not stable with original leader alive");
            ck(living(snipe.leader()).size()==2,"zero-timer control respawned while original leader alive");
            ck(!delu.leader().isAlikeDead()&&!snipe.leader().isAlikeDead(),"leader died during member timer test");
            Thread.sleep(100);
        }
        System.out.printf("RETAIL_MINION_MEMBER_TIMER delu_first_ms=%d observed_window_ms=%d expected_ms=60000 snipe_zero_kept=true%n",
            returned,now()-deathA);
        Monster cancelMember=null;
        ScheduledFuture<?> cancelledTask=null;
        long cancelledMemberDiedAt=0;
        if(contract) {
            ck(returned>=59_800&&returned<=66_000,"Delu native 60s member contract not met: "+returned);
            // Start a second actual native timer, then kill the same ordinary leader ten seconds later.
            cancelMember=living(delu.leader()).getFirst();
            cancelledMemberDiedAt=now();
            kill(cancelMember,player);
            cancelledTask=pending(delu,cancelMember);
            ck(cancelledTask!=null && cancelledTask.getDelay(TimeUnit.MILLISECONDS)>58_000,
                "second member death did not enqueue a native 60s timer");
            while(now()-cancelledMemberDiedAt<10_000) {
                ck(living(delu.leader()).size()==3&&!cancelledTask.isDone(),"second member returned too early/cancelled before leader death");
                Thread.sleep(100);
            }
        }
        final var groups=List.of(delu,snipe);
        final var deaths=new long[groups.size()];
        final var decays=new long[groups.size()];
        final var returns=new long[groups.size()];
        for(int i=0;i<groups.size();i++) {
            final var g=groups.get(i);
            final var survivors=living(g.leader());
            deaths[i]=now();
            kill(g.leader(),player);
            if(contract&&i==0) {
                ck(cancelledTask.isCancelled() && pending(delu,cancelMember)==null,
                    "leader death did not invalidate its outstanding native task");
                System.out.printf("RETAIL_MINION_NATIVE_PENDING_CANCEL leader=%d member_dead_to_leader_death_ms=%d future_cancelled=true%n",
                    g.fixture().chief(),now()-cancelledMemberDiedAt);
            }
            final long kept=survivors.stream().filter(m -> m.isSpawned()&&!m.isAlikeDead()&&m.getLeader()==g.leader()).count();
            System.out.printf("RETAIL_MINION_LEADER_DEAD leader=%d live_owned_before=%d live_owned_after=%d%n",
                g.fixture().chief(),survivors.size(),kept);
        }
        until(() -> {
            for(int i=0;i<groups.size();i++) {
                final var g=groups.get(i);
                if(decays[i]==0&&!g.leader().isSpawned()) decays[i]=now();
                if(returns[i]==0&&liveLeader(g)!=null) returns[i]=now();
            }
            return Arrays.stream(returns).allMatch(t -> t>0);
        },110_000,"native leader respawns");
        for(int i=0;i<groups.size();i++) {
            final var g=groups.get(i);
            ck(decays[i]>0,"leader decay not observed");
            final var delay=returns[i]-decays[i];
            ck(delay>=g.fixture().leaderSeconds()*1000L-300,"leader returned before full native timer");
            final var lead=liveLeader(g);
            until(() -> census(lead).equals(g.fixture().census()),2500,"complete owned cohort at leader respawn");
            if(contract&&i==0) {
                ck(returns[i]-cancelledMemberDiedAt>60_000 && cancelledTask.isCancelled() &&
                    !cancelMember.isSpawned() && census(lead).equals(g.fixture().census()),
                    "old member task survived or republished across leader respawn");
                System.out.printf("RETAIL_MINION_NATIVE_GENERATION leader=%d past_old_window_ms=%d old_member_spawned=false exact_census=true%n",
                    g.fixture().chief(),returns[i]-cancelledMemberDiedAt);
            }
            System.out.printf("RETAIL_MINION_LEADER_RETURN leader=%d from_death_ms=%d from_decay_ms=%d census=%s%n",
                g.fixture().chief(),returns[i]-deaths[i],delay,census(lead));
            g.spawn().stopRespawn();
            lead.deleteMe();
        }
        player.deleteMe();

    }
}
