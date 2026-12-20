import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;

/** Installed only in disposable quest acceptance harness; no player skills or production config change. */
final class RetailLoadout {
    private static final int[][] PHYSICAL={
        {1068,3},{1040,3},{1086,2},{1204,2},{1045,6},{1036,2},{1077,3},{1240,3},{1242,3},{1389,3},
        {1268,4},{271,1},{272,1},{274,1},{275,1},{310,1},{4699,3},{4700,3}
    };
    private static final int[][] MAGIC={
        {1040,3},{1204,2},{1045,6},{1036,2},{1085,3},{1078,6},{1059,3},{1389,3},
        {273,1},{276,1},{4702,3},{4703,3}
    };
    static int refresh(Player p,boolean magic){
        isolated();
        int n=0;
        for(var pair:magic?MAGIC:PHYSICAL){
            var s=SkillData.getInstance().getSkill(pair[0],pair[1]);
            if(s==null)throw new IllegalStateException("missing retail buff "+pair[0]+"/"+pair[1]);
            if(!p.isAffectedBySkill(pair[0]))s.applyEffects(p,p);
            if(p.isAffectedBySkill(pair[0]))n++;
        }
        return n;
    }
    static void stop(Player p){for(var pair:PHYSICAL)p.stopSkillEffects(SkillFinishType.REMOVED,pair[0]);}
    static void stageD(Player p){
        equip(p,2499,352,2378,2411,2425,2449,2493,850,850,881,881,913);shots(p,1463);
    }
    static void stageS(Player p){
        equip(p,6583,6373,6374,6375,6376,6377,6378,6656,6659,6657,6658,6660);shots(p,1467);
    }
    static void supportRecovery(Player p) throws InterruptedException { supportRecovery(p,0.79); }
    static void supportRecovery(Player p,double target) throws InterruptedException {
        isolated();
        if(p.isDead())throw new IllegalStateException("support recovery cannot resurrect actor");
        var heal=SkillData.getInstance().getSkill(1217,29);
        if(heal==null)throw new IllegalStateException("missing Shillien Elder Greater Heal 29");
        double before=p.getCurrentHp();
        for(int i=0;i<8 && p.getCurrentHp()<p.getMaxHp()*target;i++){
            // QA support uses the server effect, not a forged quest/combat outcome.
            heal.applyEffects(p,p);
            Thread.sleep(250);
        }
        System.out.println("RETAIL_12_SUPPORT_RECOVERY skill=1217/29 before="+before+" after="+p.getCurrentHp()+" max="+p.getMaxHp());
        if(p.getCurrentHp()<p.getMaxHp()*(target-0.05))throw new IllegalStateException("native healer effect did not restore HP");
    }
    static void supply(Player p,int shot){
        isolated();
        if(p.getInventory().getInventoryItemCount(shot,-1)<80)shots(p,shot);
        if(p.getInventory().getInventoryItemCount(1539,-1)<5)p.addItem(ItemProcessType.REWARD,1539,30,null,false);
    }
    static void assertQuestInventory(Player p){
        if(p.getWeightPenalty()>=3||!p.isInventoryUnder90(true))throw new IllegalStateException("normal quest gate: loadout overweight or full");
        System.out.println("RETAIL_12_LOADOUT quest_weight_penalty="+p.getWeightPenalty()+" quest_inventory_ok=true");
    }
    private static void shots(Player p,int id){
        if(p.addItem(ItemProcessType.REWARD,id,1000,null,false)==null)throw new IllegalStateException("cannot prepare shot "+id);
        p.addAutoSoulShot(id);
    }
    private static void equip(Player p,int... items){
        isolated();
        StringBuilder ids=new StringBuilder();
        for(int id:items){
            var it=p.addItem(ItemProcessType.REWARD,id,1,null,false);
            if(it==null)throw new IllegalStateException("missing QA gear "+id);
            p.useEquippableItem(it,false);
            if(!it.isEquipped())throw new IllegalStateException("gear not equipped "+id);
            ids.append(id).append(',');
        }
        int buffs=refresh(p,false);
        System.out.println("RETAIL_12_LOADOUT gear="+ids+" observed_buffs="+buffs+"/"+PHYSICAL.length+" profile=PP_SE_BD_QUEEN native_effects_fixture=true");
    }
    private static void isolated(){
        if(!Boolean.getBoolean("retail.second.isolated")&&!Boolean.getBoolean("retail.saga.isolated"))throw new IllegalStateException("test fixture only");
    }
}
