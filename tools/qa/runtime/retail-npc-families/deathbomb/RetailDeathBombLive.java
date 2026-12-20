import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.commons.network.buffer.WriteBuffer;
import org.l2jmobius.commons.network.pool.ResourcePool;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.npc.AISkillScope;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

public final class RetailDeathBombLive {
    private static final int BOMB=4614, RESPAWN_SECONDS=60;
    private record Subject(int id,int x,int y,int z,int heading,int highPercent,int lowPercent) { }
    private static Subject subject(int id){
        return switch(id) {
            case 22128 -> new Subject(22128,118670,-76774,-3402,11759,55,15);
            case 22133 -> new Subject(22133,113204,-81223,-1629,60543,55,15);
            default -> throw new IllegalArgumentException("fixture supports 22128 or 22133");
        };
    }
    private static final ResourcePool POOL=new ResourcePool();
    private record Cast(int actor,int target,int skill,int level,long ms) { }
    private static final CopyOnWriteArrayList<Cast> seen=new CopyOnWriteArrayList<>();
    private static final AtomicReference<String> wireError=new AtomicReference<>();
    private static long now(){ return System.nanoTime()/1_000_000L; }
    private static void ck(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    private static void until(BooleanSupplier b,long timeout,String s)throws Exception{
        final long deadline=now()+timeout; while(!b.getAsBoolean()){ck(now()<deadline,s);Thread.sleep(100);}
    }
    private static void bind(Player actor){
        final Connection<GameClient> c=new Connection<>(null,null,null,null){
            @Override public boolean isOpen(){return true;}
            @Override public String getRemoteAddress(){return "127.0.0.1";}
            @Override public void close(){}
        };
        final GameClient wire=new GameClient(c){
            @Override public void sendPacket(ServerPacket p){
                if(p instanceof MagicSkillUse m){
                    final var wb=new WriteBuffer(POOL,MagicSkillUse.class);
                    try{
                        m.writeImpl(this,wb);wb.mark();
                        final var bb=ByteBuffer.wrap(wb.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
                        if (bb.remaining()<17 || Byte.toUnsignedInt(bb.get())!=0x48) {
                            wireError.compareAndSet(null,"native skill packet length/opcode");
                        } else {
                            seen.add(new Cast(bb.getInt(),bb.getInt(),bb.getInt(),bb.getInt(),now()));
                        }
                    }catch(RuntimeException e){
                        wireError.compareAndSet(null,e.toString());
                    }finally{wb.releaseResources();}
                }
                if(p!=null)p.runImpl(getPlayer());
            }
            @Override public void closeNow(){}
        };
        c.setClient(wire);wire.setAccountName(actor.getAccountName());wire.setPlayer(actor);
        wire.setConnectionState(ConnectionState.IN_GAME);actor.setClient(wire);
        actor.setOnlineStatus(true,false);actor.spawnMe(actor.getX(),actor.getY(),actor.getZ());
    }
    private static Cast bomb(Monster n){ return seen.stream().filter(c->c.actor==n.getObjectId()&&c.skill==BOMB).findFirst().orElse(null); }
    private static void keepObserver(Player p){
        ck(!p.isAlikeDead(),"observer died");p.setCurrentHp(p.getMaxHp());p.setCurrentCp(p.getMaxCp());
    }
    private static int percent(Monster n){return (int)(100*n.getCurrentHp()/n.getMaxHp());}
    private static Spawn nativeSpawn(Subject profile) throws Exception {
        var factory=DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        var doc=factory.newDocumentBuilder().parse(Path.of("data/spawns/Goddard/MonasteryOfSilence.xml").toFile());
        var nodes=doc.getElementsByTagName("npc");
        for (int i=0;i<nodes.getLength();i++) {
            var row=(Element)nodes.item(i);
            if (!Integer.toString(profile.id).equals(row.getAttribute("id"))) continue;
            if (!Integer.toString(profile.x).equals(row.getAttribute("x")) ||
                !Integer.toString(profile.y).equals(row.getAttribute("y")) ||
                !Integer.toString(profile.z).equals(row.getAttribute("z"))) continue;
            int seconds=Integer.parseInt(row.getAttribute("respawnDelay"));
            ck(seconds==RESPAWN_SECONDS&&!row.hasAttribute("respawnRandom"),"native spawn delay drift");
            ck(Integer.parseInt(row.getAttribute("heading"))==profile.heading,"native spawn heading drift");
            var spawn=new Spawn(profile.id);
            spawn.setXYZ(Integer.parseInt(row.getAttribute("x")),Integer.parseInt(row.getAttribute("y")),Integer.parseInt(row.getAttribute("z")));
            spawn.setHeading(Integer.parseInt(row.getAttribute("heading")));
            spawn.setAmount(1);
            spawn.setRespawnDelay(seconds,0);
            return spawn;
        }
        throw new AssertionError("native Monastery row missing " + profile.id);
    }

    private static boolean observedCombat(Monster n,Player p,int range,GeoEngine geo){
        var r=n.getWorldRegion();
        return r!=null&&r.isAIActive()&&r.areNeighborsActive()&&n.hasAI()&&
            "ATTACK".equals(n.getAI().getIntention().name())&&n.getMostHated()==p&&
            n.calculateDistance2D(p)<range&&geo.canSeeTarget(n,p);
    }

    private static void controlledInjury(Monster n,Player p,double fraction){
        final double damage=n.getCurrentHp()-n.getMaxHp()*fraction;
        ck(damage>0,"setup cannot injure to requested threshold");
        n.reduceCurrentHp(damage,p,null);
    }

    public static void main(String[] args) {
        try {
            ck(args.length==2,"pass native NPC ID and expected loaded/packet skill level");
            final var profile=subject(Integer.parseInt(args[0]));
            final int expectedLevel=Integer.parseInt(args[1]);
            ck(expectedLevel==1||expectedLevel==8,"fixture supports expected skill level 1 or 8");
            final boolean accepted=run(profile,expectedLevel);
            System.out.println("RETAIL_DEATHBOMB_FIXTURE_COMPLETE");
            if(accepted)System.out.println("RETAIL_DEATHBOMB_CONTRACT_PASS");
            System.exit(0); // Native shutdown hook completes before the shell restores the DB.
        } catch(Exception|AssertionError e) {
            System.out.println("RETAIL_DEATHBOMB_FIXTURE_ERROR "+e);
            e.printStackTrace();
            System.exit(1); // Never leave non-daemon engine workers behind on a failed assertion.
        }
    }

    private static boolean run(Subject profile,int expectedLevel)throws Exception {
        ck(Boolean.getBoolean("retail.deathbomb.isolated"),"isolated use only");
        new GameServer();
        until(()->LoginServerThread.getInstance().getServerName()!=null,30000,"login registration");
        ck(ServerStage.current()==0,"expected stage D");
        final Player p=Player.load(268502002);
        ck(p!=null&&!p.isGM(),"ordinary observer");
        Spawn s=null;
        Monster mob=null;
        boolean observerRemoved=false;
        try {
            ck(p.getX()==profile.x+60&&p.getY()==profile.y&&p.getZ()==profile.z,"profile observer coordinates drift");
            bind(p);
            s=nativeSpawn(profile);
            ck(s.init()==1,"native spawn initialization");
            mob=s.getSpawnedNpcs().getFirst().asMonster();
            final Monster subject=mob;
            final var geo=GeoEngine.getInstance();
            ck(geo.canSeeTarget(mob,p)&&mob.calculateDistance2D(p)<200,"initial LoS/close geometry");
            final var eligibleSkills=mob.getTemplate().getAISkills(AISkillScope.SUICIDE).stream().filter(x->x.getId()==BOMB).toList();
            ck(eligibleSkills.size()==1,"missing/ambiguous native DeathBomb scope");
            final var skill=eligibleSkills.getFirst();
            System.out.printf("RETAIL_DEATHBOMB_LOADED npc=%d object=%d native_level=%d expected_level=%d range=%d chance_min=%d chance_max=%d leader_delay_s=%d controlled_damage=true observer_hp_cp_restored=true geodata=%b native_xyz=%d,%d,%d%n",
                profile.id,mob.getObjectId(),skill.getLevel(),expectedLevel,skill.getAffectRange(),mob.getMinSkillChance(),mob.getMaxSkillChance(),
                RESPAWN_SECONDS,geo.hasGeo(mob.getX(),mob.getY()),profile.x,profile.y,profile.z);
            ck(skill.getLevel()==expectedLevel,"native loaded DeathBomb level differs from expected " + expectedLevel);
            controlledInjury(mob,p,profile.highPercent/100.0);
            ck(Math.abs(percent(mob)-profile.highPercent)<=2,"high HP control not established");
            final long highStart=now();
            long highSamples=0;
            while(now()-highStart<8000){
                keepObserver(p);
                ck(!mob.isAlikeDead()&&bomb(mob)==null&&percent(mob)>=30,"unexpected suicide above threshold");
                ck(wireError.get()==null,"outbound decode error "+wireError.get());
                if(observedCombat(mob,p,skill.getAffectRange(),geo))highSamples++;
                Thread.sleep(100);
            }
            System.out.printf("RETAIL_DEATHBOMB_NEGATIVE above_30_window_ms=%d eligible_samples=%d no_bomb=true%n",
                now()-highStart,highSamples);
            System.out.printf("RETAIL_DEATHBOMB_HP_CONTROL npc=%d high_target_percent=%d low_target_percent=%d%n",profile.id,profile.highPercent,profile.lowPercent);
            if(highSamples<40){
                System.out.printf("RETAIL_DEATHBOMB_INCONCLUSIVE phase=high reason=insufficient_eligible_combat_samples eligible_samples=%d%n",highSamples);
                return false;
            }
            final long lowStart=now();
            controlledInjury(mob,p,profile.lowPercent/100.0);
            ck(Math.abs(percent(mob)-profile.lowPercent)<=2&&!mob.isAlikeDead(),"low HP nonlethal control not established");
            long eligible=0;
            while(now()-lowStart<32000&&!mob.isAlikeDead()){
                keepObserver(p);
                ck(wireError.get()==null,"outbound decode error "+wireError.get());
                if(percent(mob)<30&&observedCombat(mob,p,skill.getAffectRange(),geo))eligible++;
                Thread.sleep(100);
            }
            final Cast cast=bomb(mob);
            final long dead=now();
            if(cast==null||!mob.isAlikeDead()){
                System.out.printf("RETAIL_DEATHBOMB_INCONCLUSIVE phase=low seen_cast=%s dead=%s eligible_samples=%d observed_ms=%d%n",
                    cast!=null,mob.isAlikeDead(),eligible,dead-lowStart);
                return false;
            }
            ck(wireError.get()==null&&cast.level==skill.getLevel()&&cast.level==expectedLevel,"wire/native or expected identity differs");
            ck(cast.ms>=lowStart && cast.ms<=dead && mob.isDead() && mob.getCurrentHp()==0.0,"native order or HP/death mismatch");
            System.out.printf("RETAIL_DEATHBOMB_POSITIVE cast_skill=%d cast_level=%d source_object=%d target_object=%d cast_ms=%d observed_dead_ms=%d caster_hp=%.1f eligible_samples=%d no_forced_cast=true%n",
                cast.skill,cast.level,cast.actor,cast.target,cast.ms-lowStart,dead-lowStart,mob.getCurrentHp(),eligible);
            p.deleteMe();
            observerRemoved=true;
            until(()->!subject.isSpawned(),45000,"stock corpse decay");
            final long decay=now();
            final Spawn nativeSpawn=s;
            until(()->nativeSpawn.getSpawnedNpcs().stream().anyMatch(n->n.isSpawned()&&!n.isAlikeDead()),90000,"ordinary 60s respawn");
            final long elapsed=now()-decay;
            ck(elapsed>=59500,"returned earlier than native 60s delay");
            System.out.printf("RETAIL_DEATHBOMB_RESPAWN configured_s=%d observed_after_decay_ms=%d observed_after_dead_ms=%d%n",
                RESPAWN_SECONDS,elapsed,now()-dead);
            return true;
        } finally {
            if(s!=null) {
                s.stopRespawn();
                for(var n:s.getSpawnedNpcs())if(n.isSpawned())n.deleteMe();
                if(mob!=null&&mob.isSpawned())mob.deleteMe();
            }
            if(!observerRemoved&&p.isSpawned())p.deleteMe();
        }
    }
}
