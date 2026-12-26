import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.*;
import org.l2jmobius.gameserver.custom.phantom.PhantomLodManager.LodTier;
import org.l2jmobius.gameserver.custom.phantom.combat.*;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentGoal;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.*;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

public final class BrandedPartyLive {
    private record Scenario(PhantomCatacombRoute route, int stage, int level, int entryId, Location entry, int exitId, Location exit) {}
    private static final Scenario BRANDED = new Scenario(PhantomCatacombRoute.BRANDED, 1, 44, 31115,
        new Location(45808, 170304, -4979), 31121, new Location(46576, 170304, -4977));
    private static final Scenario HERETIC = new Scenario(PhantomCatacombRoute.HERETIC, 0, 36, 31114,
        new Location(42608, 143952, -5379), 31120, new Location(-52832, -250272, -7905));

    static final List<Player> players=new ArrayList<>();
    static final List<Monster> mobs=new ArrayList<>();
    static Map<Integer,PhantomBrain> active;
    static void chk(boolean ok,String step){ if(!ok)throw new AssertionError(step); }
    static void equip(Player p, int... items){
        for(int id:items){
            var it=p.getInventory().addItem(ItemProcessType.REWARD,id,1,p,null);
            chk(it!=null,"fixture equipment " + id);
            p.getInventory().equipItem(it);
            chk(it.isEquipped(),"equipped " + id);
        }
    }
    static Player actor(Scenario scenario,String name,int cls,int offset) {
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(cls),"qa"+name,name,new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        chk(p!=null&&!p.isGM(),"ordinary actor "+name);
        p.getStat().setLevel((byte)scenario.level());
        p.setEnteredWorld();
        p.setOnlineStatus(true,false);
        final Location entry=scenario.entry();
        p.spawnMe(entry.getX()+9,entry.getY()+offset,entry.getZ());
        p.setRunning();
        players.add(p);
        PhantomGear.learnSkills(p);
        active.put(p.getObjectId(),new PhantomBrain(p,"dion",false,false));
        return p;
    }
    static void full(Player p){p.setCurrentHp(p.getMaxHp());p.setCurrentMp(p.getMaxMp());}
    static void mob(int id,int x,int y,int z) throws Exception {
        var s=new Spawn(id);
        s.setXYZ(x,y,z);
        var m=s.doSpawn(false).asMonster();
        s.stopRespawn();
        m.setMustRewardExpSp(false);
        mobs.add(m);
    }
    static void printCandidates(Scenario scenario, String phase) {
        for (Player player : players)
        {
            final var brain = active.get(player.getObjectId());
            final var role = PhantomPartyRecruiter.classifyRole(player.getPlayerClass(), RecruitmentGoal.CATACOMB_TRAIN);
            final Party party = player.getParty();
            System.out.printf("BRANDED_PARTY_CANDIDATE phase=%s role=%s level=%d free=%s local=%s party=%s leader=%s state=%s position=%s%n",
                phase, role, player.getLevel(), brain.isFree(), scenario.route().canGather(player),
                party == null ? "none" : party.getDistributionType(),
                party == null ? "none" : party.getLeader().getPlayerClass(),
                brain.getState(), player.getLocation());
        }
    }
    @SuppressWarnings("unchecked")
    static void run(Scenario scenario) throws Exception {
        chk(Boolean.getBoolean("branded.party.isolated"),"disposable only");
        new GameServer();
        long wait=System.currentTimeMillis()+30_000;
        while(LoginServerThread.getInstance().getServerName()==null&&System.currentTimeMillis()<wait)Thread.sleep(100);
        chk(LoginServerThread.getInstance().getServerName()!=null&&World.getPlayers().isEmpty(),"empty stand");
        ServerStage.set(scenario.stage(),false);
        var f=PhantomManager.class.getDeclaredField("_active");
        f.setAccessible(true);
        active=(Map<Integer,PhantomBrain>)f.get(PhantomManager.getInstance());
        chk(active.isEmpty(),"no unrelated phantoms");
        PhantomConfig.ENABLED=true;
        final boolean heretic=scenario==HERETIC;
        if (heretic)
        {
            // Exercise the catacomb recruiter with these four actors in this disposable JVM.
            PhantomConfig.CP_ENABLED = false;
            PhantomConfig.GROUP_PERCENT = 0;
            PhantomConfig.DYNAMIC_LFP_MAX_OPEN = 1;
        }
        final Location room=scenario.route().room();
        var leader=actor(scenario,heretic?"PackRaider":"PackWarlord",heretic?45:3,0);
        var healer=actor(scenario,heretic?"PackCleric":"PackBishop",heretic?15:16,-16);
        var guard=actor(scenario,heretic?"PackWarrior":"PackGladiator",heretic?1:2,16);
        if (heretic)
        {
            final Player shaman=actor(scenario,"PackShaman",50,32);
            equip(leader,297,352,2378,2411,2425,2449);
            equip(guard,159,352,2378,2411,2425,2449);
            PhantomGear.equipForLevel(healer,false);
            PhantomGear.equipForLevel(shaman,false);
        }
        else
        {
            equip(leader,299,356,2414,2462,2438);
            equip(guard,2503,356,2414,2462,2438);
            equip(healer,84,439,471,2430,2454);
        }
        for(Player p:players) {
            if (!heretic)
            {
                var skillData=org.l2jmobius.gameserver.data.xml.SkillData.getInstance();
                for(int[] buff:new int[][]{{1040,3},{1045,4},{1068,3},{1086,2},{1204,2},{1268,2},{1085,3},{1048,4}}){
                    skillData.getSkill(buff[0],buff[1]).applyEffects(p,p);
                    chk(p.isAffectedBySkill(buff[0]),"stock applied buff "+buff[0]);
                }
            }
            final boolean mystic=p!=leader && p!=guard;
            final int shot=heretic?(mystic?3948:1463):(mystic?3949:1464);
            p.getInventory().addItem(ItemProcessType.REWARD,shot,500,p,null);
            p.addAutoSoulShot(shot);
            full(p);
        }
        if (heretic)
        {
            chk(leader.getKnownSkill(216)!=null && leader.getActiveWeaponItem().getItemType()==WeaponType.POLE,
                "Raider has Polearm Mastery and a D-grade polearm");
        }
        else
        {
            chk((leader.getKnownSkill(36)!=null)||(leader.getKnownSkill(48)!=null),"native AoE skill learned");
        }
        chk((healer.getKnownSkill(1218)!=null)||(healer.getKnownSkill(1217)!=null)||(healer.getKnownSkill(1015)!=null),"native heal known");
        var spawn=new Spawn(scenario.entryId());
        spawn.setXYZ(scenario.entry().getX(),scenario.entry().getY(),scenario.entry().getZ());
        spawn.doSpawn(false);
        spawn.stopRespawn();
        final Spawn exit = new Spawn(scenario.exitId());
        exit.setXYZ(scenario.exit().getX(),scenario.exit().getY(),scenario.exit().getZ());
        exit.doSpawn(false);
        exit.stopRespawn();
        var signs=SevenSigns.getInstance();
        int cabal=signs.getCabalHighestScore();
        if(cabal==SevenSigns.CABAL_NULL)cabal=SevenSigns.CABAL_DAWN;
        for(var p:players){
            chk(signs.setPlayerInfo(p.getObjectId(),cabal,SevenSigns.SEAL_GNOSIS)==cabal,"normal sign registration API");
        }
        final var recruiter=PhantomPartyRecruiter.getInstance();
        PhantomConfig.DYNAMIC_LFP_ENABLED=true;
        PhantomConfig.TRAIN_FARMING_ENABLED=true;
        printCandidates(scenario, "before");
        final var session=recruiter.tryOpenCatacombTrainSession();
        chk(session!=null && scenario.route().isRoom(session.getTargetLocation()),"real recruiter must choose stock-gate route");
        long recruitEnd=System.currentTimeMillis()+55_000;
        while (System.currentTimeMillis() < recruitEnd && session.getState().name().equals("RECRUITING"))
        {
            Thread.sleep(250);
        }
        final Party party=leader.getParty();
        final int partySize=players.size();
        final boolean recruited = party != null && party.getMemberCount() == partySize && party.isLeader(leader)
            && !session.getState().name().equals("CANCELLED");
        if (!recruited)
        {
            printCandidates(scenario, "after");
        }
        chk(recruited,
            "recruiter must form native Party of "+partySize+", session="+session.getState()+" members="+(party==null?0:party.getMemberCount()));
        System.out.println("BRANDED_PARTY_RECRUIT route="+scenario.route()+" all="+party.getMemberCount()+" state="+session.getState());
        final var think=PhantomBrain.class.getDeclaredMethod("tick",long.class);
        think.setAccessible(true);
        long travel=System.currentTimeMillis()+100_000;
        boolean enteredPrinted=false;
        while(System.currentTimeMillis()<travel){
            for(var p:players)think.invoke(active.get(p.getObjectId()),System.currentTimeMillis());
            if(!enteredPrinted && players.stream().allMatch(p->p.isIn7sDungeon()&&!p.isTeleporting()&&p.isSpawned())){
                enteredPrinted=true;
                System.out.println("BRANDED_PARTY_PORT all="+partySize+"/"+partySize+" party="+party.getMemberCount());
            }
            if(enteredPrinted && leader.calculateDistance2D(room)<=160&&players.stream().allMatch(p->p.calculateDistance2D(leader)<=550
                &&p.getParty()==party&&GeoEngine.getInstance().canSeeTarget(leader,p)))break;
            Thread.sleep(150);
        }
        chk(enteredPrinted&&leader.calculateDistance2D(room)<=160&&players.stream().allMatch(p->p.calculateDistance2D(leader)<=550
            &&p.getParty()==party&&GeoEngine.getInstance().canSeeTarget(leader,p)),"party ready inside, positions="+players.stream().map(Player::getLocation).toList());
        System.out.println("BRANDED_PARTY_WALK all="+partySize+"/"+partySize+" positions="+players.stream().map(Player::getLocation).toList());
        // Positions within each dungeon's stock room polygon, with stock NPC attributes.
        if (heretic)
        {
            mob(21236,-50910,-249520,-7900);
            mob(21236,-50820,-249455,-7900);
            mob(21237,-50860,-249635,-7900);
        }
        else
        {
            mob(21240,49208,170300,-4974);
            mob(21240,49304,170208,-4974);
            mob(21241,49400,170384,-4974);
        }
        chk(mobs.stream().allMatch(m->GeoEngine.getInstance().hasGeo(m.getX(),m.getY())),"geo valid at all mobs");
        chk(mobs.stream().allMatch(m -> m.getLevel() >= leader.getLevel() - PhantomConfig.FARM_LEVEL_BELOW
            && m.getLevel() <= leader.getLevel() + PhantomConfig.FARM_LEVEL_ABOVE),
            "stock room monsters are in the party's farming level range");
        var trains=PhantomTrainFarmer.getInstance();
        var combat=PhantomCombatEngine.getInstance();
        final boolean lossControl=Boolean.getBoolean("branded.party.lossControl");
        boolean inducedLoss=false;
        PhantomTrainFarmer.TrainSession train=null;
        var states=new TreeSet<String>();
        double hpBefore=leader.getCurrentHp(), minHp=hpBefore;
        int confirmedHeal=0, healsStarted=0;
        long lastHeal=0, battleEnd=System.currentTimeMillis()+110_000;
        String oldState=""; long nextLog=0;
        while(System.currentTimeMillis()<battleEnd&&players.stream().noneMatch(Player::isDead)){
            for(var p:players)think.invoke(active.get(p.getObjectId()),System.currentTimeMillis());
            var current=trains.getSession(leader.getObjectId());
            if(current!=null){
                train=current;
                var state=train.getState().name();
                if(!state.equals(oldState)){
                    states.add(state);oldState=state;
                    System.out.printf("BRANDED_PARTY_STATE %s pulled=%d confirmed=%d leaderHP=%.0f%n",state,train.pulledCount(),train.confirmedKillCount(),leader.getCurrentHp());
                }
            }
            if(lossControl && !inducedLoss && current!=null && current.pulledCount()==3 && current.confirmedKillCount()==0
                && current.getState()==PhantomTrainFarmer.TrainState.PULLING){
                // Deliberate negative fixture only: one real group death, two living targets vanish from the world.
                Monster confirmed=mobs.get(0);
                confirmed.reduceCurrentHp(confirmed.getCurrentHp()+1,leader,true,false,null);
                mobs.get(1).deleteMe();
                mobs.get(2).deleteMe();
                inducedLoss=true;
            }
            double hp=leader.getCurrentHp();
            if(hp-hpBefore>100&&System.currentTimeMillis()-lastHeal<3000&&healer.getTarget()==leader)confirmedHeal++;
            hpBefore=hp; minHp=Math.min(minHp,hp);
            long count=combat.healsCast.get();
            if(count>healsStarted){healsStarted=(int)count;lastHeal=System.currentTimeMillis();}
            if (System.currentTimeMillis() > nextLog) {
                System.out.printf("BRANDED_PARTY_DIAG state=%s leader=%s hp=%.0f wSkill=%s caster=%s att=%s target=%s heal=%s healTarget=%s mobs=%s%n",
                    oldState,leader.getLocation(),hp,leader.getLastSkillCast(),leader.isCastingNow(),leader.isAttackingNow(),leader.getTarget(),
                    healer.getLastSkillCast(),healer.getTarget(),mobs.stream().map(m-> m.getId()+"@"+m.getX()+","+m.getY()+"/"+Math.round(m.getCurrentHp())+"/"+Math.round(m.getMaxHp())+" "+m.getTarget()).toList());
                nextLog = System.currentTimeMillis() + 2000;
            }
            if(train!=null&&current==null)break;
            Thread.sleep(250);
        }
        int dead=(int)mobs.stream().filter(Monster::isDead).count();
        int pulled=train==null?0:train.pulledCount();
        int confirmed=train==null?0:train.confirmedKillCount();
        System.out.printf("BRANDED_PARTY_RESULT dead=%d pulled=%d confirmed=%d states=%s healCasts=%d healObserved=%d minLeaderHp=%.1f leaderHP=%.1f healerMP=%.1f timeout=%s%n",
            dead,pulled,confirmed,states,healsStarted,confirmedHeal,minHp,leader.getCurrentHp(),healer.getCurrentMp(),train==null||train.isTimedOut());
        if(lossControl){
            chk(inducedLoss && train!=null && train.result()!=null && train.result().pulled()==3 && train.result().killed()==1
                && train.result().unconfirmed()==2 && !train.result().fullClear(),
                "one kill and two disappearances must not be a victory: "+(train==null?null:train.result()));
            System.out.println("BRANDED_PARTY_LOSS_CONTROL "+train.result());
        } else {
            chk(train!=null && pulled>=3 && confirmed==pulled && dead==3 && !train.isTimedOut() && train.result()!=null && train.result().fullClear(),
                "success requires all native deaths and train credit");
        }
        chk(players.stream().noneMatch(Player::isDead),"all party members alive");
        final long retreatEnd = System.currentTimeMillis() + 120_000;
        while (players.stream().anyMatch(Player::isIn7sDungeon) && (System.currentTimeMillis() < retreatEnd))
        {
            for (Player member : players)
            {
                think.invoke(active.get(member.getObjectId()), System.currentTimeMillis());
            }
            Thread.sleep(180);
        }
        chk(players.stream().noneMatch(Player::isIn7sDungeon), "whole party took the stock exit: " + players.stream().map(Player::getLocation).toList());
        System.out.println("BRANDED_PARTY_EXIT all="+partySize+"/"+partySize);
        System.out.println("BRANDED_PARTY_PASS");
    }
    public static void main(String[] args){
        int status=1;
        try{run(args.length==1 && "heretic-party".equals(args[0]) ? HERETIC : BRANDED);status=0;}catch(Exception|AssertionError e){e.printStackTrace();}
        finally{
            for(var m:mobs)if(m.isSpawned())m.deleteMe();
            for(var p:players){if(active!=null)active.remove(p.getObjectId());if(p.isSpawned())p.deleteMe();}
        }
        System.exit(status);
    }
}
