import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.managers.ZoneManager;

public final class RetailAllyAssist {
    private static final List<Attackable> mobs = new ArrayList<>();
    private static Player actor;
    private static int x, y, z;
    private static void ck(boolean ok, String detail) { if (!ok) throw new AssertionError(detail); }
    private static boolean await(BooleanSupplier done, long ms) throws InterruptedException {
        final long until = System.nanoTime() + ms * 1_000_000;
        do { if (done.getAsBoolean()) return true; Thread.sleep(25); } while (System.nanoTime() < until);
        return done.getAsBoolean();
    }
    private static int floor(int px, int py) {
        var g=GeoEngine.getInstance();
        if (!Boolean.getBoolean("fixture.geo.required")) return z;
        ck(g.hasGeo(px,py), "missing geodata "+px+","+py);
        int pz=g.getNearestZ(GeoEngine.getGeoX(px),GeoEngine.getGeoY(py),z);
        ck(Math.abs(pz-z)<=100, "different geodata layer "+px+","+py+","+pz);
        return pz;
    }
    private static Attackable spawn(int id,int dx,int dy) throws Exception {
        var s=new Spawn(id);
        s.setXYZ(x+dx,y+dy,floor(x+dx,y+dy));
        var n=s.doSpawn().asAttackable();
        s.stopRespawn();
        n.setRandomWalking(false);
        mobs.add(n);
        return n;
    }
    private static void prepActor(int dx,int dy) throws Exception {
        actor=Player.create(PlayerTemplateData.getInstance().getTemplate(0), "retail113_qa", "RetailClanQA",
            new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        ck(actor!=null && !actor.isGM(),"ordinary player");
        actor.getStat().setLevel((byte)58);
        actor.setOnlineStatus(true,false);
        actor.addSkill(SkillData.getInstance().getSkill(1177,1),false);
        for(int id:new int[]{352,2378,2411,2425,2449,2493,913,850,850,881,881}) {
            var item=actor.addItem(ItemProcessType.REWARD,id,1,null,false);
            ck(item!=null,"missing D equipment "+id);
            actor.useEquippableItem(item,false);
            ck(item.isEquipped(),"equipment blocked "+id);
        }
        actor.setCurrentHpMp(actor.getMaxHp(),actor.getMaxMp());
        actor.spawnMe(x+dx,y+dy,floor(x+dx,y+dy));
        actor.revalidateZone(true);
    }
    private static void clean() {
        for(var n:mobs) if(n.isSpawned()) n.deleteMe();
        mobs.clear();
        if(actor!=null) { actor.abortAttack(); actor.abortCast(); actor.deleteMe(); actor=null; }
    }
    private static void assist() throws Exception {
        try {
            prepActor(-35,0);
            var caller=spawn(20437,0,0);
            var ally=spawn(20437,160,20);
            var far=spawn(20437,700,25);
            var stranger=spawn(20515,160,-20);
            ck(!caller.isAggressive() && !ally.isAggressive() && !far.isAggressive()
                && !stranger.isAggressive(),"no baseline sight aggro");
            ck(caller.isInMyClan(ally) && caller.isInMyClan(far) && !caller.isInMyClan(stranger),"faction matrix");
            int radius=caller.getTemplate().getClanHelpRange()+caller.getTemplate().getCollisionRadius();
            ck(caller.calculateDistance3D(ally)<radius && caller.calculateDistance3D(stranger)<radius
                && caller.calculateDistance3D(far)>radius,"help geometry");
            var g=GeoEngine.getInstance();
            ck(g.canSeeTarget(ally,actor)&&g.canSeeTarget(stranger,actor)&&g.canSeeTarget(far,actor),"LoS confound");
            Thread.sleep(7800);
            for(var n:mobs) ck(n.getHating(actor)==0,"positive hate before HIT "+n.getObjectId());
            double callerHp=caller.getCurrentHp();
            actor.setTarget(caller);
            actor.getAI().setIntentionAttack(caller);
            boolean hit=await(()->caller.getCurrentHp()<callerHp || !caller.isSpawned(),4000);
            actor.abortAttack(); actor.getAI().setIntentionActive();
            ck(hit && caller.isSpawned() && !caller.isDead() && caller.getAttackByList().contains(actor),"actual nonlethal player HIT");
            boolean helped=await(()->ally.getHating(actor)>0,3500);
            for(var n:mobs) System.out.printf("QA ASSIST npc=%d oid=%d hate=%d intent=%s distance=%.1f%n",
                n.getId(),n.getObjectId(),n.getHating(actor),n.getAI().getIntention(),caller.calculateDistance3D(n));
            ck(helped && far.getHating(actor)==0 && stranger.getHating(actor)==0,"clan help expected controls");
        } finally {clean();}
    }
    private static Player controlPlayer(String name,int dx,int dy) {
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(0),"retail113_qa",name,
            new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        ck(p!=null && !p.isGM(),"ordinary player selector control");
        p.getStat().setLevel((byte)20);
        p.setOnlineStatus(true,false);p.spawnMe(x+dx,y+dy,floor(x+dx,y+dy));
        return p;
    }
    private static void playerControls(org.l2jmobius.gameserver.mechanics.skill.Skill buff) {
        var p=controlPlayer("ClanQALeader",-200,0);
        var ally=controlPlayer("ClanQANear",-100,30);
        var far=controlPlayer("ClanQAFar",-1200,0);
        var stranger=controlPlayer("ClanQAStranger",-100,-30);
        try {
            var clan=ClanTable.getInstance().createClan(p,"QAClanTest");
            ck(clan!=null,"real temporary clan");
            clan.addClanMember(ally);clan.addClanMember(far);
            // No player learns this NPC-only skill. Invoke the unchanged player target resolver as an API control.
            var recipients=buff.getTargetList(p,false,p);
            ck(recipients.contains(p)&&recipients.contains(ally)&&!recipients.contains(far)
                &&!recipients.contains(stranger)&&recipients.size()==2,"player CLAN target resolution");
            System.out.printf("QA PLAYER_CLAN recipients=%d self=true near=true far=false stranger=false control=selector_only%n",recipients.size());
        } finally {for(var q:List.of(p,ally,far,stranger)) q.deleteMe();}
    }
    private static void support() throws Exception {
        try {
            var caster=spawn(21412,0,0);
            var wounded=spawn(21420,100,60);
            var healthy=spawn(21420,130,-55);
            var mid=spawn(21420,615,40);
            var far=spawn(21420,980,60);
            var stranger=spawn(20810,105,-90);
            ck(caster.isInMyClan(wounded)&&caster.isInMyClan(healthy)&&caster.isInMyClan(far)
                &&!caster.isInMyClan(stranger),"TOMB controls");
            for(var n:mobs) { n.getAI().stopAITask(); }
            for(var n:List.of(caster,wounded,far,stranger)) n.setCurrentHp(n.getMaxHp()*.3);
            // Setup wounds only. The cast and receiving heal/buff effects are native; no AI-autonomy claim.
            var heal=SkillData.getInstance().getSkill(4613,9);
            var buff=SkillData.getInstance().getSkill(4575,2);
            boolean candidate=Boolean.getBoolean("fixture.expectHasteAlly");
            ck(heal.getAffectRange()==900 && buff.getAffectRange()==900 && heal.getCastRange()<0
                && (candidate ? buff.getCastRange()==900 : buff.getCastRange()<0),"skill parameters");
            var p30=SkillData.getInstance().getSkill(4030,3);
            var fixed=p30.getTargetList(caster,false,caster);
            ck(p30.getCastRange()==400 && fixed.contains(caster)&&fixed.contains(wounded)
                &&!fixed.contains(mid)&&!fixed.contains(far)&&!fixed.contains(stranger),"explicit NPC CLAN radius 400");
            var selfSkill=SkillData.getInstance().getSkill(4089,1);
            var selfTargets=selfSkill.getTargetList(caster,false,caster);
            ck(selfTargets.size()==1 && selfTargets.contains(caster),"NPC SELF target control");
            System.out.println("QA NPC_SELECTORS explicit_4030_400=true self_4089_one=true");
            ck(caster.calculateDistance3D(far)>900 && caster.calculateDistance3D(wounded)<900,"support range");
            double self0=caster.getCurrentHp(), near0=wounded.getCurrentHp(),
                far0=far.getCurrentHp(), other0=stranger.getCurrentHp();
            caster.setTarget(caster); caster.doCast(heal);
            ck(await(()->caster.getCurrentHp()-self0>400,6000),"native heal did not resolve");
            Thread.sleep(250);
            double self=caster.getCurrentHp()-self0, near=wounded.getCurrentHp()-near0;
            double farHeal=far.getCurrentHp()-far0, other=stranger.getCurrentHp()-other0;
            System.out.printf(Locale.ROOT,"QA HEAL native_cast=true self=%.2f wounded=%.2f healthy=%.2f/%.2f far=%.2f stranger=%.2f%n",
                self,near,healthy.getCurrentHp(),(double)healthy.getMaxHp(),farHeal,other);
            ck(near>400 && farHeal<200 && other<200 && healthy.getCurrentHp()==healthy.getMaxHp(),"native clan HP controls");
            ck(await(()->!caster.isCastingNow(),5000),"prior cast still active");
            double speed=wounded.getPAtkSpd();
            caster.setTarget(caster); caster.doCast(buff);
            ck(await(()->caster.isAffectedBySkill(4575),6000),"native haste cast did not resolve");
            Thread.sleep(200);
            for(var n:mobs) System.out.printf("QA BUFF npc=%d oid=%d has4575=%s speed=%.1f%n",
                n.getId(),n.getObjectId(),n.isAffectedBySkill(4575),n.getPAtkSpd());
            System.out.printf("QA BUFF_SUMMARY near=%s healthy=%s far=%s stranger=%s wounded_base_spd=%.1f%n",
                wounded.isAffectedBySkill(4575),healthy.isAffectedBySkill(4575),far.isAffectedBySkill(4575),
                stranger.isAffectedBySkill(4575),speed);
            ck(wounded.isAffectedBySkill(4575)==candidate && healthy.isAffectedBySkill(4575)==candidate
                && mid.isAffectedBySkill(4575)==candidate && !far.isAffectedBySkill(4575)
                && !stranger.isAffectedBySkill(4575),"buff recipients and exclusion controls");
            ck(candidate ? wounded.getPAtkSpd()>speed : wounded.getPAtkSpd()==speed,"ordinary attack speed effect");
            playerControls(buff);
        } finally {clean();}
    }
    private static void pickLeashPath(int range) {
        final var geo=GeoEngine.getInstance();
        final var zones=ZoneManager.getInstance();
        for(int step=0;step<=8;step++) for(int dx=-step;dx<=step;dx++) for(int dy=-step;dy<=step;dy++) {
            if(Math.max(Math.abs(dx),Math.abs(dy))!=step) continue;
            int sx=x+dx*384, sy=y+dy*384, ex=sx+range+220;
            if(!geo.hasGeo(sx,sy)||!geo.hasGeo(ex,sy)) continue;
            int sz=geo.getNearestZ(GeoEngine.getGeoX(sx),GeoEngine.getGeoY(sy),z);
            int ez=geo.getNearestZ(GeoEngine.getGeoX(ex),GeoEngine.getGeoY(sy),sz);
            if(Math.abs(sz-z)>400 || Math.abs(ez-sz)>100) continue;
            if(!geo.canMoveToTarget(sx,sy,sz,ex,sy,ez,0)||!geo.canMoveToTarget(ex,sy,ez,sx,sy,sz,0)) continue;
            boolean peace=false;
            for(int px=sx;px<=ex;px+=64) {
                int pz=geo.getNearestZ(GeoEngine.getGeoX(px),GeoEngine.getGeoY(sy),sz);
                if(zones.getZone(px,sy,pz,PeaceZone.class)!=null || Math.abs(pz-sz)>96) {peace=true;break;}
            }
            if(peace) continue;
            x=sx;y=sy;z=sz;
            System.out.printf("QA LEASH_PATH home=%d,%d,%d exit=%d,%d,%d verify=bidirectional_geodata_outside_peace%n",x,y,z,ex,sy,ez);
            return;
        }
        throw new AssertionError("no level, bidirectional native-geodata path outside peace found around seed");
    }
    private static void leash() throws Exception {
        if(!NpcConfig.AGGRO_DISTANCE_CHECK_ENABLED) {
            System.out.println("QA LEASH_DEFAULT disabled=true verdict=CONFIG_ONLY");return;
        }
        ck(Boolean.getBoolean("fixture.geo.required"),"distance-leash needs pinned geodata");
        Player anchor=null;
        try {
            final int range=NpcConfig.AGGRO_DISTANCE_CHECK_RANGE;
            pickLeashPath(range);
            prepActor(35,0);
            anchor=controlPlayer("ClanQAHomer",-35,0);
            var n=spawn(20437,0,0);
            int endX=x+range+220, endZ=floor(endX,y);
            ck(GeoEngine.getInstance().canMoveToTarget(x,y,z,endX,y,endZ,0),"leash path is not a connected native segment");
            double before=n.getCurrentHp();
            actor.setTarget(n); actor.getAI().setIntentionAttack(n);
            ck(await(()->n.getCurrentHp()<before,4000),"native opening HIT");
            actor.abortAttack(); actor.getAI().setIntentionActive();
            ck(await(()->n.getHating(actor)>0 && n.getAI().getIntention()==Intention.ATTACK,3000),"native chase started");
            actor.setRunning(); actor.moveToLocation(endX,y,endZ,0);
            double max=0; boolean reset=false; boolean moved=false;
            long start=System.nanoTime(), nextReport=start;
            long deadline=start+108_000_000_000L;
            while(System.nanoTime()<deadline && actor.getCurrentHp()>actor.getMaxHp()*.4) {
                double d=n.calculateDistance2D(x,y,0);
                max=Math.max(max,d);
                long now=System.nanoTime();
                if(now>=nextReport) {
                    var r=n.getWorldRegion();
                    System.out.printf(Locale.ROOT,"QA LEASH_SAMPLE ms=%d npc=%d,%d,%d actor=%d,%d,%d distance=%.1f hate=%d intent=%s moving=%s region=%s neighbors=%s remain_hp=%.1f%n",
                        (now-start)/1_000_000,n.getX(),n.getY(),n.getZ(),actor.getX(),actor.getY(),actor.getZ(),d,n.getHating(actor),
                        n.getAI().getIntention(),n.isMoving(),r!=null&&r.isAIActive(),r!=null&&r.areNeighborsActive(),actor.getCurrentHp());
                    nextReport=now+5_000_000_000L;
                }
                if(n.getHating(actor)==0 && max>=range) {
                    moved |= n.getAI().getIntention()==Intention.MOVE_TO;
                    if(d<48) {reset=true;break;}
                }
                Thread.sleep(25);
            }
            System.out.printf(Locale.ROOT,"QA LEASH opt_in=true range=%d max=%.1f remaining=%.1f hate=%d movement=%s returned=%s hp=%.1f%n",
                range,max,n.calculateDistance2D(x,y,0),n.getHating(actor),moved,reset,n.getCurrentHp());
            ck(reset && moved,"did not observe threshold, hate reset and native return");
            ck(n.getHating(anchor)==0,"passive stationary witness acquired hate");
        } finally {if(anchor!=null) anchor.deleteMe();clean();}
    }
    public static void main(String[] args) {
        try { execute(args); } catch (Throwable ex) { ex.printStackTrace(); System.exit(2); }
    }
    private static void execute(String[] args) throws Exception {
        if(!Boolean.getBoolean("retail.fixture.isolated") || args.length!=4)
            throw new IllegalArgumentException("isolated only: assist|support|leash x y z");
        x=Integer.parseInt(args[1]);y=Integer.parseInt(args[2]);z=Integer.parseInt(args[3]);
        new GameServer();
        ck(await(()->LoginServerThread.getInstance().getServerName()!=null,10000),"register");
        ck(ServerStage.current()==0,"stage D");
        switch(args[0]) { case "assist" -> assist(); case "support" -> support(); case "leash" -> leash();
            default -> throw new IllegalArgumentException("unknown mode"); }
        System.out.println("QA FIXTURE_COMPLETE mode="+args[0]);
        System.exit(0);
    }
}
