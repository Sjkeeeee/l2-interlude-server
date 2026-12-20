import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.creature.InstanceType;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.handler.ActionClickHandler;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

public class RetailLootLive {
    static final int NPC=20223, ADENA=57, X=118730,Y=-76774,Z=-3402;
    static final List<Player> ACTORS = new ArrayList<>();
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    static long now(){return System.currentTimeMillis();}
    static void until(BooleanSupplier match,long timeout,String msg)throws Exception{
        long end=System.nanoTime()+timeout*1_000_000;
        while(!match.getAsBoolean()){check(System.nanoTime()<end,msg);Thread.sleep(50);}
    }
    static void waitAt(long t)throws Exception{while(now()<t)Thread.sleep(50);}
    static long amount(Player p,int id){return p.getInventory().getInventoryItemCount(id,-1);}
    static boolean ground(Item i){return i.isSpawned()&&World.findObject(i.getObjectId())==i;}
    static Set<Item> groundAdena(){
        return World.getVisibleObjects().stream().filter(o->o instanceof Item).map(o->(Item)o)
            .filter(i->i.getId()==ADENA&&ground(i)).collect(Collectors.toSet());
    }
    static Player actor(String name){
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(54),"stage12"+name,name,new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        check(p!=null&&!p.isGM(),"ordinary Scavenger");
        final Connection<GameClient> c=new Connection<>(null,null,null,null){
            @Override public boolean isOpen(){return true;}
            @Override public String getRemoteAddress(){return "127.0.0.1";}
            @Override public void close(){}
        };
        final GameClient wire=new GameClient(c){
            @Override public void sendPacket(ServerPacket packet){if(packet!=null)packet.runImpl(getPlayer());}
            @Override public void closeNow(){}
        };
        c.setClient(wire);wire.setAccountName(p.getAccountName());wire.setPlayer(p);wire.setConnectionState(ConnectionState.IN_GAME);
        p.setClient(wire);p.setEnteredWorld();p.setOnlineStatus(true,false);p.spawnMe(X,Y,Z);ACTORS.add(p);
        check(p.getStat().addExp(p.getStat().getExpForLevel(20)+100)&&p.getLevel()==20,"Lv20 seed under D");
        for(int id:new int[]{254,42})p.addSkill(SkillData.getInstance().getSkill(id,1),false);
        p.setCurrentHpMp(p.getMaxHp(),p.getMaxMp());
        return p;
    }
    static Monster mob()throws Exception{
        var s=new Spawn(NPC);s.setXYZ(X+35,Y,Z);
        var m=s.doSpawn(false).asMonster();s.stopRespawn();return m;
    }
    static Item drop(Player damage,Player finisher)throws Exception{
        long beforeInventory=ACTORS.stream().mapToLong(p->amount(p,ADENA)).sum();
        for(int n=0;n<14;n++){
            var before=groundAdena();
            var m=mob();
            try{
                double dealt=Math.floor(m.getCurrentHp()*.8);
                m.reduceCurrentHp(dealt,damage,null);
                double last=Math.ceil(m.getCurrentHp())+1;
                check(!m.isDead()&&last<dealt,"distinct top damage/last hit");
                m.reduceCurrentHp(last,finisher,null);
                check(m.isDead(),"controlled damage did not kill");
                check(ACTORS.stream().mapToLong(p->amount(p,ADENA)).sum()==beforeInventory,"unexpected auto-loot");
                var newAdena=groundAdena();newAdena.removeAll(before);
                if(newAdena.isEmpty())continue;
                check(newAdena.size()==1,"ambiguous Adena drop");
                var i=newAdena.iterator().next();
                check(i.getDropTime()>0&&i.getDropProtection().isProtected()&&i.getDropProtection().getOwner()==damage,"damage party did not own ground loot");
                System.out.printf("RETAIL_LOOT_DROP npc=%d amount=%d top=%.0f last=%.0f autoloot=false%n",NPC,i.getCount(),dealt,last);
                return i;
            }finally{if(m.isSpawned())m.deleteMe();}
        }
        throw new AssertionError("INCONCLUSIVE no Adena after bounded native attempts");
    }
    static void pick(Player p,Item i){
        var h=ActionClickHandler.getInstance().getHandler(InstanceType.Item);
        check(h!=null&&h.onAction(p,i,true),"native click did not dispatch");
    }
    static void sweep(Player p,Player ally,Player outsider)throws Exception{
        var spoil=SkillData.getInstance().getSkill(254,1);
        var sweep=SkillData.getInstance().getSkill(42,1);
        for(int attempt=1;attempt<=16;attempt++){
            until(()->!p.isCastingNow()&&!p.isSkillDisabled(spoil),20_000,"Spoil reuse");
            var m=mob();
            try{
                p.setCurrentHpMp(p.getMaxHp(),p.getMaxMp());
                p.setTarget(m);p.useMagic(spoil,false,false);
                Thread.sleep(1500);until(()->!p.isCastingNow(),6000,"native Spoil cast");
                if(!m.isSpoiled())continue;
                m.reduceCurrentHp(m.getCurrentHp()*2+1,p,null);
                if(!m.isDead()||!m.isSweepActive()||m.getSpoilLootItems().isEmpty())continue;
                var expected=m.getSpoilLootItems().stream().collect(Collectors.groupingBy(h->h.getId(),Collectors.counting()));
                var a=new java.util.HashMap<Integer,Long>(); var b=new java.util.HashMap<Integer,Long>();
                expected.keySet().forEach(id->{a.put(id,amount(outsider,id));b.put(id,amount(p,id)+amount(ally,id));});
                outsider.setTarget(m);outsider.useMagic(sweep,false,false);
                Thread.sleep(1200);
                check(m.isSweepActive()&&expected.keySet().stream().allMatch(id->amount(outsider,id)==a.get(id)),"outsider obtained spoil");
                ally.setTarget(m);ally.useMagic(sweep,false,false);
                until(()->!m.isSweepActive(),5000,"allied native sweep");
                check(expected.entrySet().stream().allMatch(e->amount(p,e.getKey())+amount(ally,e.getKey())==b.get(e.getKey())+e.getValue()),"wrong spoil");
                System.out.printf("RETAIL_LOOT_SPOIL attempt=%d rewards=%d outsider_denied=true allied_party_received=true%n",attempt,expected.size());
                return;
            }finally{if(m.isSpawned())m.deleteMe();}
        }
        throw new AssertionError("INCONCLUSIVE native spawn never yielded sweepable spoil");
    }
    static void run()throws Exception{
        check(Boolean.getBoolean("retail.loot.isolated"),"isolated only");
        new GameServer();
        until(()->LoginServerThread.getInstance().getServerName()!=null,30000,"LS registration");
        check(ServerStage.current()==0&&World.getPlayers().isEmpty(),"empty Stage D");
        check(!PlayerConfig.AUTO_LOOT&&!PlayerConfig.AUTO_LOOT_RAIDS&&!PlayerConfig.AUTO_LOOT_HERBS&&!PlayerConfig.AUTO_LOOT_ITEM_IDS.contains(ADENA),"stock autoloot off");
        check(GeneralConfig.AUTODESTROY_ITEM_AFTER==600&&!GeneralConfig.LIST_PROTECTED_ITEMS.contains(ADENA),"stock 600s cleanup");
        var p=actor("LootCredit"); var ally=actor("LootAlly"); var foe=actor("LootFinisher");
        var party=new Party(p,PartyDistributionType.FINDERS_KEEPERS);
        p.setParty(party);ally.joinParty(party);
        check(p.getParty()==party&&ally.getParty()==party&&foe.getParty()==null,"test group and outsider");
        var timer=drop(p,foe);
        check(timer.getTemplate().getAutoDestroyTime()<=0&&!timer.getTemplate().hasExImmediateEffect(),"ordinary drop no special timer");
        var allied=drop(p,foe);
        long p0=amount(p,ADENA)+amount(ally,ADENA), f0=amount(foe,ADENA), earned=allied.getCount(), t1=allied.getDropTime();
        pick(foe,allied);Thread.sleep(900);
        check(ground(allied)&&allied.getDropProtection().isProtected()&&amount(foe,ADENA)==f0,"foreign click must be denied");
        pick(ally,allied);until(()->!ground(allied)&&amount(p,ADENA)+amount(ally,ADENA)==p0+earned,4000,"ally click and inventory commit");
        check(amount(p,ADENA)+amount(ally,ADENA)==p0+earned&&now()-t1<15000,"protected party item award");
        var later=drop(p,foe);
        long stamp=later.getDropTime(), publicCount=later.getCount();
        waitAt(stamp+14200);check(later.getDropProtection().isProtected()&&ground(later),"early opening");
        until(()->!later.getDropProtection().isProtected(),3000,"stock pickup lock expiry");
        long dt=now()-stamp;check(dt>=14900&&dt<=17500,"window out of range");
        pick(foe,later);until(()->!ground(later)&&amount(foe,ADENA)==f0+publicCount,4000,"post-expiry foreign click and inventory commit");
        check(amount(foe,ADENA)==f0+publicCount,"foreign award after expiry");
        System.out.printf("RETAIL_LOOT_RIGHTS ally=true foreign_before=false foreign_after=true release_ms=%d%n",dt);
        sweep(p,ally,foe);
        long t0=timer.getDropTime();
        waitAt(t0+598000);check(ground(timer),"dropped item cleaned before stock period");
        until(()->!ground(timer),10000,"native cleanup didn't delete");
        check(now()-t0>=600000,"early cleanup");
        System.out.printf("RETAIL_LOOT_CLEANUP configured_s=600 observed_ms=%d real_scheduler=true%n",now()-t0);
        System.out.println("RETAIL_LOOT_PASS");
    }
    public static void main(String[] args){
        int result=1;
        try{run();result=0;}catch(Exception|AssertionError e){System.out.println("RETAIL_LOOT_FIXTURE_ERROR "+e);e.printStackTrace();}
        finally{for(var p:ACTORS)if(p.isSpawned())p.deleteMe();}
        System.exit(result);
    }
}
