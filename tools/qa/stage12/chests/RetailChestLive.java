import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.instance.Chest;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.ItemHandler;

public final class RetailChestLive {
    record Trial(String label, int id, int playerLevel, int action, int key, int expectedCount) {}
    static final Trial[] TRIALS = {
        new Trial("deluxe_g2_lv21",18265,21,2229,6666,1),
        new Trial("deluxe_g3_lv36",18270,36,2229,6667,1),
        new Trial("deluxe_g4_lv45",18273,45,2229,6668,1),
        new Trial("deluxe_g5_lv51",18275,51,2229,6669,1),
        new Trial("deluxe_g6_lv66",18280,66,2229,6670,1),
        new Trial("deluxe_g7_lv75",18283,75,2229,6671,1),
        new Trial("deluxe_g8_lv81",18285,78,2229,6672,1),
        new Trial("deluxe_g1_lv66",18280,66,2229,6665,1),
        new Trial("deluxe_bad_g2_lv66",18280,66,2229,6666,1),
        new Trial("learned_unlock_rank1_lv21",18265,21,27,1661,2),
        new Trial("learned_unlock_rank1_lv75",18283,75,27,1661,2),
        new Trial("deluxe_attempt_mimic",21801,21,2229,6666,1),
        new Trial("physical_box",18265,21,0,0,0),
        new Trial("physical_mimic",21801,21,0,0,0)
    };
    static int items(Player p, int id) { return p.getInventory().getInventoryItemCount(id, -1); }
    static void run(Trial t,int i) throws Exception {
        int x=39900+(i%3)*400, y=145700+(i/3)*400, z=-3616;
        var player=Player.create(PlayerTemplateData.getInstance().getTemplate(8),
            "chest_qa_"+i, "ChestQa"+i, new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        check(player!=null,"create "+i);
        player.getStat().setLevel((byte)t.playerLevel);
        player.setOnlineStatus(true,false);
        player.setCurrentHpMp(player.getMaxHp(),player.getMaxMp());
        player.spawnMe(x+26,y,z);
        var spawn=new Spawn(t.id);
        spawn.setXYZ(x,y,z);
        var chest=(Chest)spawn.doSpawn(false);
        spawn.stopRespawn();
        player.setTarget(chest);
        var beforeGround=new HashSet<Integer>();
        for(var item:World.getVisibleObjectsInRange(player,Item.class,160))beforeGround.add(item.getObjectId());
        int beforeAdena=items(player,57); long beforeXp=player.getStat().getExp();
        boolean accepted=true;
        if(t.action==2229) {
            var key=player.addItem(ItemProcessType.REWARD,t.key,3,null,false);
            var handler=ItemHandler.getInstance().getHandler(key.getEtcItem());
            check(handler!=null,"real ItemSkills handler absent");
            accepted=handler.onItemUse(player,key,false);
        } else if(t.action==27) {
            player.addItem(ItemProcessType.REWARD,t.key,3,null,false);
            var skill=SkillData.getInstance().getSkill(27,1);
            player.addSkill(skill,false);
            accepted=player.useMagic(skill,false,true);
        } else {
            for(int j=0;j<4 && !chest.isInteracted() && chest.getMostHated()!=player && !chest.isDead();j++) {
                player.doAttack(chest);
                Thread.sleep(950);
            }
        }
        long end=System.nanoTime()+6_000_000_000L;
        while(System.nanoTime()<end && chest.isSpawned() && !chest.isDead() && (chest.isBox() || chest.getMostHated()!=player))Thread.sleep(100);
        Thread.sleep(500);
        var found=new ArrayList<String>();
        for(var item:World.getVisibleObjectsInRange(player,Item.class,160))
            if(!beforeGround.contains(item.getObjectId()))found.add(item.getId()+"x"+item.getCount());
        found.sort(Comparator.naturalOrder());
        int consumed=t.key==0?0:3-items(player,t.key);
        boolean alive=chest.isSpawned()&&!chest.isDead();
        boolean hostile=chest.getMostHated()==player;
        long xp=player.getStat().getExp()-beforeXp;
        System.out.printf("CHEST_CASE case=%s npc=%d level=%d actor=%d xyz=%d,%d,%d geo=%b accepted=%b consumed=%d box=%b alive=%b dead=%b spawned=%b interacted=%b hostile=%b xp=%d adenaInventory=%d ground=%s%n",
             t.label,t.id,chest.getLevel(),t.playerLevel,chest.getX(),chest.getY(),chest.getZ(),GeoEngine.getInstance().hasGeo(chest.getX(),chest.getY()),
             accepted,consumed,chest.isBox(),alive,chest.isDead(),chest.isSpawned(),chest.isInteracted(),hostile,xp,items(player,57)-beforeAdena,found);
        check(accepted && consumed==t.expectedCount, "native use / count "+t.label);
        switch(t.label) {
            case "physical_mimic", "deluxe_attempt_mimic" -> check(alive && hostile && found.isEmpty(), "mimic branch "+t.label);
            case "deluxe_bad_g2_lv66", "deluxe_g1_lv66" -> check(!alive && !chest.isDead() && !chest.isSpawned() && found.isEmpty() && xp==0,"mismatch branch");
            case "physical_box" -> check(!alive && chest.isInteracted(),"physical box bomb branch");
            default -> check(!alive && chest.isDead() && chest.isInteracted() && xp==0, "box unlock branch "+t.label);
        }
        if(chest.isSpawned())chest.deleteMe();
        player.deleteMe();
    }
    static void check(boolean ok,String message) { if(!ok)throw new IllegalStateException(message); }
    public static void main(String[] args) {
        try {
            check(Boolean.getBoolean("retail.chest.isolated"),"isolated QA only");
            new GameServer();
            for(int i=0;i<TRIALS.length;i++)run(TRIALS[i],i);
            System.out.printf("CHEST_PASS cases=%d%n",TRIALS.length);
            System.out.flush();
            System.exit(0);
        } catch(Throwable ex) {
            System.out.println("CHEST_ERROR");ex.printStackTrace();System.out.flush();System.exit(1);
        }
    }
}

