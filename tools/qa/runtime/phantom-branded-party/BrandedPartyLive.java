import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.phantom.*;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.combat.*;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.RecruitmentGoal;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.instance.*;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

public final class BrandedPartyLive {
    private record Scenario(PhantomCatacombRoute route, int stage, int level, int entryId, Location entry, int exitId,
        Location exit, List<Integer> stockMobs) {}

    private static final Scenario BRANDED = new Scenario(PhantomCatacombRoute.BRANDED, 1, 44, 31115,
        new Location(45808, 170304, -4979), 31121, new Location(46576, 170304, -4977), List.of());
    private static final Scenario HERETIC = new Scenario(PhantomCatacombRoute.HERETIC, 0, 36, 31114,
        new Location(42608, 143952, -5379), 31120, new Location(-52832, -250272, -7905), List.of());
    private static final List<Scenario> UPPER_ROUTES = List.of(
        new Scenario(PhantomCatacombRoute.APOSTATE, 2, 54, 31116, new Location(77312, 78400, -5123),
            31122, new Location(-20208, -250784, -8161), List.of(21244, 21244, 21245)),
        new Scenario(PhantomCatacombRoute.WITCH, 3, 64, 31117, new Location(140032, 79680, -5427),
            31123, new Location(140784, 79680, -5425), List.of(21248, 21156, 21179)),
        new Scenario(PhantomCatacombRoute.DARK_OMENS, 4, 76, 31118, new Location(-19888, 13504, -4899),
            31124, new Location(-19072, 13504, -4897), List.of(21253, 21162, 21184)),
        new Scenario(PhantomCatacombRoute.FORBIDDEN_PATH, 4, 78, 31119, new Location(113552, 84544, -6544),
            31125, new Location(12944, -248480, -9577), List.of(21254, 21163, 21185)));

    static final List<Player> players=new ArrayList<>();
    static final List<Monster> mobs=new ArrayList<>();
    private static final List<Npc> gates = new ArrayList<>();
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
        p.getStat().setExp(ExperienceData.getInstance().getExpForLevel(scenario.level()));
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
    private static void boot() throws Exception {
        chk(Boolean.getBoolean("branded.party.isolated"),"disposable only");
        new GameServer();
        long wait=System.currentTimeMillis()+30_000;
        while(LoginServerThread.getInstance().getServerName()==null&&System.currentTimeMillis()<wait)Thread.sleep(100);
        chk(LoginServerThread.getInstance().getServerName()!=null&&World.getPlayers().isEmpty(),"empty stand");
        var f=PhantomManager.class.getDeclaredField("_active");
        f.setAccessible(true);
        active=(Map<Integer,PhantomBrain>)f.get(PhantomManager.getInstance());
    }

    private static void run(Scenario scenario) throws Exception {
        chk(active.isEmpty(),"no unrelated phantoms");
        final var recruiter = PhantomPartyRecruiter.getInstance();
        final long cleanupDeadline = System.currentTimeMillis() + 12_000;
        while (recruiter.getOpenCount() > 0 && System.currentTimeMillis() < cleanupDeadline)
        {
            Thread.sleep(200);
        }
        chk(recruiter.getOpenCount() == 0, "the previous recruitment has ended");
        ServerStage.set(scenario.stage(), false);
        PhantomConfig.ENABLED=true;
        final boolean heretic = scenario == HERETIC;
        final boolean upper = !scenario.stockMobs().isEmpty();
        if (scenario != BRANDED)
        {
            // Exercise the catacomb recruiter with these four actors in this disposable JVM.
            PhantomConfig.CP_ENABLED = false;
            PhantomConfig.GROUP_PERCENT = 0;
            PhantomConfig.DYNAMIC_LFP_MAX_OPEN = 1;
        }
        final Location room=scenario.route().room();
        final String prefix = "Cata" + scenario.route().ordinal();
        final Player leader = actor(scenario, prefix + "Lead", heretic ? 45 : 3, 0);
        final Player healer = actor(scenario, prefix + "Heal", heretic ? 15 : 16, -16);
        final Player guard = actor(scenario, prefix + "Damage", heretic ? 1 : 2, 16);
        if (upper)
        {
            final Player support = actor(scenario, prefix + "Support", PlayerClass.PROPHET.getId(), 32);
            if (scenario.route().minimumPartySize() == 5)
            {
                actor(scenario, prefix + "Mage", PlayerClass.SPELLHOWLER.getId(), -32);
            }
            if (scenario.stage() >= 3)
            {
                for (Player member : players)
                {
                    for (int skillId : new int[] { 1035, 1040, 1045, 1068, 1085, 1086, 1204, 1240, 1242 })
                    {
                        final var buff = support.getKnownSkill(skillId);
                        chk(buff != null, "the support class learned its preparation buff " + skillId);
                        buff.applyEffects(support, member);
                    }
                }
            }
            for (Player member : players)
            {
                PhantomGear.equipForLevel(member, false);
                chk(member.getActiveWeaponItem() != null, "stage-legal weapon");
            }
        }
        else if (heretic)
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
            if (scenario == BRANDED)
            {
                var skillData=org.l2jmobius.gameserver.data.xml.SkillData.getInstance();
                for(int[] buff:new int[][]{{1040,3},{1045,4},{1068,3},{1086,2},{1204,2},{1268,2},{1085,3},{1048,4}}){
                    skillData.getSkill(buff[0],buff[1]).applyEffects(p,p);
                    chk(p.isAffectedBySkill(buff[0]),"stock applied buff "+buff[0]);
                }
            }
            final boolean mystic=p!=leader && p!=guard;
            final int shot = upper ? PhantomSupplyManager.primaryShotFor(p) : (heretic ? (mystic ? 3948 : 1463) : (mystic ? 3949 : 1464));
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
        gates.add(spawn.doSpawn(false));
        spawn.stopRespawn();
        final Spawn exit = new Spawn(scenario.exitId());
        exit.setXYZ(scenario.exit().getX(),scenario.exit().getY(),scenario.exit().getZ());
        gates.add(exit.doSpawn(false));
        exit.stopRespawn();
        var signs=SevenSigns.getInstance();
        int cabal=signs.getCabalHighestScore();
        if(cabal==SevenSigns.CABAL_NULL)cabal=SevenSigns.CABAL_DAWN;
        for(var p:players){
            chk(signs.setPlayerInfo(p.getObjectId(),cabal,SevenSigns.SEAL_GNOSIS)==cabal,"normal sign registration API");
        }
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
        long travel=System.currentTimeMillis()+100_000;
        boolean enteredPrinted=false;
        while(System.currentTimeMillis()<travel){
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
        if (upper)
        {
            mob(scenario.stockMobs().get(0), room.getX() + 90, room.getY(), room.getZ());
            mob(scenario.stockMobs().get(1), room.getX() + 155, room.getY() - 85, room.getZ());
            mob(scenario.stockMobs().get(2), room.getX() + 185, room.getY() + 85, room.getZ());
        }
        else if (heretic)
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
        final long openingHealCount = combat.healsCast.get();
        long lastHeal=0, battleEnd=System.currentTimeMillis()+110_000;
        String oldState=""; long nextLog=0;
        while(System.currentTimeMillis()<battleEnd&&players.stream().noneMatch(Player::isDead)){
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
            long count=combat.healsCast.get() - openingHealCount;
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
            Thread.sleep(180);
        }
        chk(players.stream().noneMatch(Player::isIn7sDungeon), "whole party took the stock exit: " + players.stream().map(Player::getLocation).toList());
        System.out.println("BRANDED_PARTY_EXIT all="+partySize+"/"+partySize);
        System.out.println("BRANDED_PARTY_PASS route=" + scenario.route());
    }


    private static void admissionControls() throws Exception
    {
        chk(active.isEmpty(), "admission controls need empty stand");
        final Scenario scenario = UPPER_ROUTES.get(1); // WITCH (stage A)
        ServerStage.set(scenario.stage(), false);
        PhantomConfig.ENABLED = true;
        PhantomConfig.DYNAMIC_LFP_ENABLED = true;
        PhantomConfig.TRAIN_FARMING_ENABLED = true;
        final Player leader = actor(scenario, "AdmLead", 3, 0);
        final Player healer = actor(scenario, "AdmHeal", 16, -16);
        final Player dd = actor(scenario, "AdmDd", 2, 16);
        final Player support = actor(scenario, "AdmSup", 17, 32);
        final Player intruder = actor(scenario, "AdmOther", 2, 64);
        for (Player p : players)
        {
            PhantomGear.equipForLevel(p, false);
            full(p);
        }
        try
        {
            // 1. Low MP control (< 35% healer MP blocks first pull)
            chk(!PhantomCatacombTask.readyForFirstPull(4, true, 0.34), "low healer MP (<35%) blocks first pull");
            chk(PhantomCatacombTask.readyForFirstPull(4, true, 0.35), "35% healer MP permits first pull");

            // 2. Missing stage-legal polearm control
            chk(PhantomCatacombTask.hasStagePolearm(leader), "leader starts with stage-legal polearm");
            final var pole = leader.getActiveWeaponInstance();
            leader.getInventory().unEquipItemInSlot(pole.getLocationSlot());
            chk(!PhantomCatacombTask.hasStagePolearm(leader), "unequipped polearm fails admission");
            // Stage-locked S-grade polearm on stage A must also fail admission
            final var lockedPole = leader.getInventory().addItem(ItemProcessType.REWARD, 6370, 1, leader, null);
            leader.getInventory().equipItem(lockedPole);
            chk(!PhantomCatacombTask.hasStagePolearm(leader), "stage-locked S-grade polearm on stage A fails admission");
            leader.getInventory().equipItem(pole);
            chk(PhantomCatacombTask.hasStagePolearm(leader), "restored stage-legal polearm passes admission");

            // 3. Occupied room + 4. Lost route / retreat & regroup
            final Party party = new Party(leader, PartyDistributionType.RANDOM);
            leader.setParty(party);
            healer.joinParty(party);
            dd.joinParty(party);
            support.joinParty(party);
            final Location room = scenario.route().room();
            for (Player member : party.getMembers())
            {
                member.teleToLocation(room.getX(), room.getY(), room.getZ());
            }
            intruder.teleToLocation(room.getX() + 80, room.getY(), room.getZ());
            awaitTeleport(leader, healer, dd, support, intruder);
            // Direct fixture teleport bypasses the Ziggurat script, so mark the Seven Signs dungeon flag explicitly.
            for (Player actor : List.of(leader, healer, dd, support, intruder))
            {
                actor.setIn7sDungeon(true);
            }
            chk(party.getMembers().stream().allMatch(p -> !p.isTeleporting() && p.isIn7sDungeon()) && !intruder.isTeleporting(), "admission actors arrived inside the catacomb");
            final var ctor = PhantomCatacombTask.class.getDeclaredConstructor(Party.class, Player.class, Location.class, long.class);
            ctor.setAccessible(true);
            final long t0 = System.currentTimeMillis();
            final PhantomCatacombTask task = ctor.newInstance(party, healer, room, t0);
            final var passedEntryField = PhantomCatacombTask.class.getDeclaredField("_passedEntry");
            passedEntryField.setAccessible(true);
            passedEntryField.setBoolean(task, true);
            final var leaderBrain = active.get(leader.getObjectId());
            // First tick reaches room; second tick sees occupied room (intruder inside FIRST_PULL_RANGE) -> must NOT start train!
            task.think(leaderBrain, t0 + 100);
            task.think(leaderBrain, t0 + 200);
            chk(PhantomTrainFarmer.getInstance().getSession(leader.getObjectId()) == null, "occupied room blocks first pull");
            // Timeout waiting on occupied room triggers retreat (returning=true)
            final var returningMethod = PhantomCatacombTask.class.getDeclaredMethod("returning");
            returningMethod.setAccessible(true);
            task.think(leaderBrain, t0 + 45_000L);
            chk((boolean) returningMethod.invoke(task), "occupied room timeout triggers retreat");

            // Lost route (approach timeout before reaching room) also triggers retreat
            final PhantomCatacombTask lostTask = ctor.newInstance(party, healer, room, t0);
            passedEntryField.setBoolean(lostTask, true);
            leader.teleToLocation(scenario.exit().getX(), scenario.exit().getY(), scenario.exit().getZ());
            awaitTeleport(leader);
            leader.setIn7sDungeon(true);
            lostTask.think(leaderBrain, t0 + 185_000L);
            final boolean lostReturning = (boolean) returningMethod.invoke(lostTask);
            System.out.printf("BRANDED_PARTY_ADMISSION_LOST returning=%s leader=%s in7s=%s teleporting=%s party=%s leaderIsLeader=%s phantom=%s healerParty=%s pole=%s%n",
                lostReturning, leader.getLocation(), leader.isIn7sDungeon(), leader.isTeleporting(), leader.getParty() == party,
                party.getLeader() == leader, active.containsKey(leader.getObjectId()), healer.getParty() == party, PhantomCatacombTask.hasStagePolearm(leader));
            chk(lostReturning, "lost route / approach timeout triggers retreat");

            // Clean regroup after retreat: disband & verify recruiter accepts fresh session
            party.disbandParty();
            for (Player member : List.of(leader, healer, dd, support))
            {
                member.teleToLocation(scenario.entry().getX() + 9, scenario.entry().getY(), scenario.entry().getZ());
            }
            awaitTeleport(leader, healer, dd, support);
            final var regroup = PhantomPartyRecruiter.getInstance().tryOpenCatacombTrainSession();
            chk(regroup != null && scenario.route().isRoom(regroup.getTargetLocation()), "regroup after retreat opens fresh catacomb session");
            System.out.println("BRANDED_PARTY_ADMISSION_PASS lowMp=blocked noPolearm=blocked stageLockedPolearm=blocked occupied=retreated lostRoute=retreated regroup=opened");
        }
        finally
        {
            clearTrial();
        }
    }

    private static void awaitTeleport(Player... actors) throws InterruptedException
    {
        final long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline)
        {
            boolean pending = false;
            for (Player actor : actors)
            {
                pending |= actor.isTeleporting();
            }
            if (!pending)
            {
                return;
            }
            Thread.sleep(100);
        }
        // Clientless fixture characters never confirm Appearing; finish the native teleport server-side.
        for (Player actor : actors)
        {
            if (actor.isTeleporting())
            {
                actor.onTeleported();
            }
        }
    }

    private static void clearTrial()
    {
        for (Player player : players)
        {
            final var brain = active.remove(player.getObjectId());
            if (brain != null)
            {
                brain.stop();
            }
            if (player.isSpawned())
            {
                player.deleteMe();
            }
        }
        for (Monster mob : mobs)
        {
            if (mob.isSpawned())
            {
                mob.deleteMe();
            }
        }
        gates.forEach(Npc::deleteMe);
        players.clear();
        mobs.clear();
        gates.clear();
    }

    public static void main(String[] args)
    {
        int status = 1;
        try
        {
            boot();
            final String mode = args.length == 0 ? "branded" : args[0];
            if ("mixed-party".equals(mode))
            {
                MixedPartyLive.run();
                System.exit(0);
                return;
            }
            if ("party-controls".equals(mode))
            {
                boolean limitsPassed = true;
                try
                {
                    DestroyerLimitsLive.partyControls();
                }
                catch (Exception | AssertionError problem)
                {
                    limitsPassed = false;
                    problem.printStackTrace();
                }
                MixedPartyLive.run();
                System.exit(limitsPassed ? 0 : 1);
                return;
            }
            final List<Scenario> scenarios = switch (mode)
            {
                case "branded" -> List.of(BRANDED);
                case "heretic-party" -> List.of(HERETIC);
                case "upper-parties" -> UPPER_ROUTES;
                case "upper-redo", "upper-followup" -> UPPER_ROUTES.stream().filter(scenario -> scenario.route() != PhantomCatacombRoute.APOSTATE).toList();
                default -> UPPER_ROUTES.stream().filter(scenario -> scenario.route().name().equalsIgnoreCase(mode)).toList();
            };
            chk(!scenarios.isEmpty(), "named catacomb scenario");
            int passed = 0;
            for (Scenario scenario : scenarios)
            {
                try
                {
                    run(scenario);
                    passed++;
                }
                catch (Exception | AssertionError problem)
                {
                    System.out.printf("BRANDED_PARTY_FAILED route=%s reason=%s%n", scenario.route(), problem.getMessage());
                    problem.printStackTrace();
                }
                finally
                {
                    clearTrial();
                }
            }
            System.out.printf("BRANDED_PARTY_BATCH=%d/%d%n", passed, scenarios.size());
            boolean limitsPassed = true;
            if ("upper-parties".equals(mode) || "upper-redo".equals(mode) || "upper-followup".equals(mode))
            {
                try
                {
                    admissionControls();
                }
                catch (Exception | AssertionError problem)
                {
                    limitsPassed = false;
                    problem.printStackTrace();
                }
                try
                {
                    DestroyerLimitsLive.partyControls();
                }
                catch (Exception | AssertionError problem)
                {
                    limitsPassed = false;
                    problem.printStackTrace();
                }
            }
            if ("upper-followup".equals(mode))
            {
                try
                {
                    MixedPartyLive.run();
                }
                catch (Exception | AssertionError problem)
                {
                    limitsPassed = false;
                    problem.printStackTrace();
                }
            }
            status = (passed == scenarios.size()) && limitsPassed ? 0 : 1;
        }
        catch (Exception | AssertionError problem)
        {
            problem.printStackTrace();
        }
        System.exit(status);
    }
}
