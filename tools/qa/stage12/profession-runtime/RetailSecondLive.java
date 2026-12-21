import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.LoginServerThread;

public final class RetailSecondLive {
    private static void reach(RetailProfessionNative h,int level)throws Exception{
        var p=h.player();
        h.ck(!p.isDead()&&p.getLevel()<=level,"fixture level would decrease or actor dead");
        if(p.getLevel()<level){
            p.getStat().setLevel((byte)level);
            p.setExp(ExperienceData.getInstance().getExpForLevel(level));
            h.say("PHASE","fixture_level="+level+" quest_state_and_items_untouched=true");
        }
    }
    private static void equip(RetailProfessionNative h,int id){
        var p=h.player(); var item=p.addItem(ItemProcessType.REWARD,id,1,null,false);
        h.ck(item!=null,"missing allowed gear "+id);p.useEquippableItem(item,false);
        h.ck(item.isEquipped(),"gear not equipped "+id);
    }
    private static Class<?> route(String name)throws Exception{
        long end=System.nanoTime()+java.time.Duration.ofMinutes(5).toNanos();
        while(true)try{return Class.forName(name);}
        catch(ClassNotFoundException e){if(System.nanoTime()>=end)throw e;Thread.sleep(1000);}
    }
    private static void run(RetailSecondFinish.Route r)throws Exception{
        var p=Player.create(PlayerTemplateData.getInstance().getTemplate(r.source),"retailstage12","Qaretail"+r.name().toLowerCase(),new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        if(p==null)throw new IllegalStateException("creation failed");
        p.getStat().setLevel((byte)35);
        p.setExp(ExperienceData.getInstance().getExpForLevel(36)-100);
        p.setCurrentHpMp(p.getMaxHp(),p.getMaxMp());
        var h=new RetailProfessionNative(p);
        var start=h.nativeNpc(30644);
        p.spawnMe(start.getX()+28,start.getY(),start.getZ());
        RetailLoadout.stageD(p);
        p.addItem(ItemProcessType.REWARD,57,200_000,null,false);
        p.addItem(ItemProcessType.REWARD,1539,35,null,false);
        RetailLoadout.assertQuestInventory(p);
        SkillData.getInstance().getSkill(7029,4).applyEffects(p,p);
        h.setScope("RETAIL_12_SECOND");
        h.say("PHASE","route="+r+" actor="+p.getObjectId()+" ordinary_access="+(!p.isGM())+" gear=D potions=35");
        RetailQ211Route.runQ211(h);
        reach(h,37);
        h.ck(p.getLevel()==37,"Lv37 phase");
        p.setExp(ExperienceData.getInstance().getExpForLevel(38)-100);
        if(r==RetailSecondFinish.Route.GL){
            route("RetailQ217Route").getDeclaredMethod("run",RetailProfessionNative.class).invoke(null,h);
        }else{
            route("RetailQ218219Live").getDeclaredMethod(r==RetailSecondFinish.Route.SS?"q218":"q219",RetailProfessionNative.class).invoke(null,h);
        }
        reach(h,39);
        RetailQ222Route.run(h);
        h.setScope("RETAIL_12_SECOND");
        RetailSecondFinish.run(h,r,level->reach(h,level));
    }
    public static void main(String[] args){
        try{
            if(!Boolean.getBoolean("retail.second.isolated")||args.length!=1)throw new IllegalArgumentException("single route, isolated instance");
            new GameServer();
            for(int i=0;i<200&&LoginServerThread.getInstance().getServerName()==null;i++)Thread.sleep(100);
            if(LoginServerThread.getInstance().getServerName()==null || !ServerStage.currentName().equals("C"))throw new IllegalStateException("isolated Stage C registration failed");
            run(RetailSecondFinish.Route.valueOf(args[0]));System.exit(0);
        }catch(Throwable failure){failure.printStackTrace();System.exit(1);}
    }
}
