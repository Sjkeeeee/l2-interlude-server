import java.nio.*;
import java.util.*;
import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.commons.network.buffer.*;
import org.l2jmobius.commons.network.pool.ResourcePool;
import org.l2jmobius.gameserver.*;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.AugmentationData;
import org.l2jmobius.gameserver.data.xml.*;
import org.l2jmobius.gameserver.entity.actor.*;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.mechanics.options.*;
import org.l2jmobius.gameserver.network.*;
import org.l2jmobius.gameserver.network.clientpackets.*;
import org.l2jmobius.gameserver.network.serverpackets.*;
import org.l2jmobius.gameserver.mechanics.stats.Stat;

public final class RetailAugmentationLive {
    static final int X=-14202,Y=123451,Z=-3112;
    static final int[] STONES={8723,8732,8733,8742,8743,8752,8753,8762};
    static final ResourcePool POOL=new ResourcePool();
    static final List<Player> actors=new ArrayList<>();
    static Npc smith;
    static void req(boolean b,String why){if(!b)throw new AssertionError(why);}
    static int oid(Item item){return item.getObjectId();}
    static byte[] encode(ServerPacket p,GameClient client){
        try { var b=p.writeData(client); try { return b.toByteArray(); } finally {b.releaseResources();} }
        catch(Exception e){throw new IllegalStateException("wire serialization "+p.getClass().getSimpleName(),e);}
    }
    static class Wire extends GameClient{
        byte[] refine,cancel;
        String html;
        int makeWindow, cancelWindow;
        final ArrayList<String> variationFrames=new ArrayList<>();
        Wire(Connection<GameClient> c){super(c);}
        @Override public ResourcePool getResourcePool(){return POOL;}
        @Override public void sendPacket(ServerPacket packet){
            if(packet==null)return;
            packet.runImpl(getPlayer());
            if(packet instanceof NpcHtmlMessage page)html=page.getHtml();
            if(packet.getClass().getSimpleName().contains("Variation"))variationFrames.add(packet.getClass().getSimpleName());
            if(packet instanceof SystemMessage m)variationFrames.add("message_"+m.getId());
            if(packet instanceof ExVariationResult)refine=encode(packet,this);
            if(packet instanceof ExVariationCancelResult)cancel=encode(packet,this);
            if(packet instanceof ExShowVariationMakeWindow)makeWindow++;
            if(packet instanceof ExShowVariationCancelWindow)cancelWindow++;
        }
        @Override public void closeNow(){}
    }
    static void attach(Player p) {
        Connection<GameClient> c=new Connection<>(null,null,null,null){
            @Override public boolean isOpen(){return true;}
            @Override public String getRemoteAddress(){return "192.0.2.40";}
            @Override public void close(){}
        };
        var client=new Wire(c);c.setClient(client);client.setPlayer(p);client.setAccountName(p.getAccountName());
        client.setConnectionState(ConnectionState.IN_GAME);
        p.setClient(client);p.setEnteredWorld();p.setOnlineStatus(true,false);p.spawnMe(X,Y,Z);actors.add(p);
    }
    static Player create(int id,String name) {
        Player p=Player.create(PlayerTemplateData.getInstance().getTemplate(id),"retail122_qa",name,
            new PlayerAppearance((byte)0,(byte)0,(byte)0,false));
        req(p!=null&&!p.isGM(),"new ordinary QA actor");
        p.getStat().setExp(ExperienceData.getInstance().getExpForLevel(76));p.getStat().setLevel((byte)76);p.setCurrentHpMp(p.getMaxHp(),p.getMaxMp());attach(p);return p;
    }
    static Wire wire(Player p){return (Wire)p.getClient();}
    static void send(Player p,ClientPacket request,ByteBuffer b){
        b.flip();request.init(p.getClient(),ReadBuffer.of(b));req(request.read(),"client packet decode "+request.getClass().getName());request.run();
    }
    static void ints(Player p,ClientPacket request,int... ints){
        var b=ByteBuffer.allocate(4*ints.length).order(ByteOrder.LITTLE_ENDIAN);
        for(int i:ints)b.putInt(i);
        send(p,request,b);
    }
    static void text(Player p,String action)throws Exception{
        Thread.sleep(310);
        req(p.validateHtmlAction(action)>=0,"not emitted as native NPC HTML: "+action);
        var b=ByteBuffer.allocate(2*(action.length()+1)).order(ByteOrder.LITTLE_ENDIAN);
        for(char ch:action.toCharArray())b.putChar(ch);b.putChar((char)0);
        send(p,new RequestBypassToServer(),b);
    }
    static void window(Player p,boolean remove)throws Exception{
        smith.showChatWindow(p); // native blacksmith HTML; both links must be issued to same actor
        String prefix="npc_"+smith.getObjectId()+"_";
        var w=wire(p);int before=remove?w.cancelWindow:w.makeWindow;
        text(p,prefix+"Link common/augmentation_0"+(remove?"2":"1")+".htm");
        text(p,prefix+"Augment "+(remove?2:1));
        req((remove?w.cancelWindow:w.makeWindow)==before+1,"native blacksmith variation window "+remove);
    }
    static int fromTail(byte[] b,int previousInt){return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(b.length-4*(1+previousInt));}
    static int occurrences(byte[] b,int n){
        var buf=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int count=0; for(int i=0;i+4<=b.length;i++) if(buf.getInt(i)==n) count++;
        return count;
    }
    static double[] stats(Player p){
        return Arrays.stream(Stat.values()).mapToDouble(s->p.calcStat(s,100)).toArray();
    }
    static Player reopen(Player p) {
        int id=p.getObjectId();
        req(Disconnection.of(p).storeAndDelete()&&!p.isSpawned(),"native logout");
        var restored=Player.load(id);req(restored!=null&&restored!=p&&restored.getObjectId()==id,"new object from DB");
        attach(restored);return restored;
    }
    static void equip(Player p,Item weapon)throws Exception{
        Thread.sleep(240);ints(p,new UseItem(),oid(weapon),0);
        long end=System.nanoTime()+1_000_000_000L;
        while(!weapon.isEquipped()&&System.nanoTime()<end)Thread.sleep(40);
        req(weapon.isEquipped(),"normal UseItem equips weapon "+weapon.getId());
    }
    static void checkOption(Player p,Augmentation aug,boolean present,Set<String> seen) {
        for(int id:new int[]{aug.getAugmentationId()&65535,aug.getAugmentationId()>>>16}){
            var o=OptionData.getInstance().getOptions(id);req(o!=null,"missing loaded option "+id);
            if(o.hasActiveSkill()){
                req((p.getSkillLevel(o.getActiveSkill().getId())==o.getActiveSkill().getLevel())==present,"active skill grant/remove "+id);
                if(present){seen.add("active");System.out.printf("RETAIL_AUG_SKILL kind=active option=%d skill=%d level=%d%n",id,o.getActiveSkill().getId(),o.getActiveSkill().getLevel());}
            }
            if(o.hasPassiveSkill()){
                req((p.getSkillLevel(o.getPassiveSkill().getId())==o.getPassiveSkill().getLevel())==present,"passive skill grant/remove "+id);
                if(present){seen.add("passive");System.out.printf("RETAIL_AUG_SKILL kind=passive option=%d skill=%d level=%d%n",id,o.getPassiveSkill().getId(),o.getPassiveSkill().getLevel());}
            }
            for(var h:o.getActivationSkills()){
                req(p.getTriggerSkills().containsKey(h.getSkill().getId())==present,"chance-type trigger grant/remove "+id);
                if(present){seen.add("chance");System.out.printf("RETAIL_AUG_SKILL kind=chance option=%d skill=%d level=%d trigger=%s%n",id,h.getSkill().getId(),h.getSkill().getLevel(),h.getSkillType());}
            }
        }
    }
    static void cancel(Player p,Item weapon,Augmentation aug,Set<String> seen)throws Exception{
        int adena=p.getAdena();
        window(p,true);ints(p,new RequestConfirmCancelItem(),oid(weapon));
        wire(p).cancel=null;Thread.sleep(1050);
        ints(p,new RequestRefineCancel(),oid(weapon));
        req(wire(p).cancel!=null&&fromTail(wire(p).cancel,0)==1,"native cancel success packet");
        req(!weapon.isAugmented()&&!weapon.isEquipped()&&p.getAdena()==adena-480000,"S removal/fee/unequip");
        checkOption(p,aug,false,seen);
    }
    static void catalog(Player p,Set<String> seen)throws Exception{
        var item=p.addItem(ItemProcessType.REWARD,6579,1,null,false);
        p.addItem(ItemProcessType.REWARD,57,3_000_000,null,false);
        equip(p,item);double pdef=p.calcStat(Stat.POWER_DEFENCE,100);
        for(int known:new int[]{14584,14648,14636,14642,14671}) {
            if(item.isEquipped()){Thread.sleep(280);ints(p,new UseItem(),oid(item),0);}
            req(!item.isEquipped(),"normal UseItem before controlled option");
            var aug=new Augmentation((known<<16)|1); // known reachable catalog pair, separate from natural material/RNG lane
            req(item.setAugmentation(aug),"control-only known OptionData pair");
            equip(p,item);checkOption(p,aug,true,seen);
            req(Math.abs(p.calcStat(Stat.POWER_DEFENCE,100)-pdef-15.45)<.00001,"loaded known +15.45 P.Def applies");
            if(known==14584){
                var k=p.getKnownSkill(3165);
                req(k!=null&&k.getLevel()==1&&p.getKnownSkill(3173)==null,"OptionData wins over legacy mapping");
                var ss=new Spawn(20556);ss.setXYZ(X+62,Y,Z);
                var target=ss.doSpawn(false);
                try {
                   ss.stopRespawn();target.disableCoreAI(true);p.setTarget(target);
                   var packet=ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(3165).putInt(0).put((byte)0);
                   double hp=target.getCurrentHp();
                   send(p,new RequestMagicSkillUse(),packet);
                   long end=System.nanoTime()+7_000_000_000L;
                   while(target.getCurrentHp()>=hp&&System.nanoTime()<end)Thread.sleep(80);
                   System.out.printf("RETAIL_AUG_ACTIVE_CAST id=3165 applied_damage=%s hp_before=%.3f hp_after=%.3f%n",target.getCurrentHp()<hp,hp,target.getCurrentHp());
                }finally{target.deleteMe();p.setTarget(null);}
                System.out.printf("RETAIL_AUG_CATALOG_PROVENANCE option=14584 actual=3165/1 target=%s legacy=3173/1 absent=true controlled_pair=true%n",k.getTargetType());
            }
            cancel(p,item,aug,seen);equip(p,item);
            req(Math.abs(p.calcStat(Stat.POWER_DEFENCE,100)-pdef)<.00001,"cancel removed +15.45 P.Def");
        }
        req(seen.containsAll(Set.of("active","passive","chance")),"loaded categories");
        System.out.printf("RETAIL_AUG_CONTROLLED_CATALOG kinds=%s chance_trigger_register_and_remove=true no_rng_override=true%n",seen);
    }
    static void accessory(Player p,Set<String> seen)throws Exception{
        var ring=p.addItem(ItemProcessType.REWARD,889,1,null,false); // stock non-epic Tateossian Ring, S
        var gem=p.addItem(ItemProcessType.REWARD,2131,35,null,false);
        var ls=p.addItem(ItemProcessType.REWARD,8762,1,null,false);
        long g0=gem.getCount();
        window(p,false);
        ints(p,new RequestConfirmTargetItem(),oid(ring));
        ints(p,new RequestConfirmRefinerItem(),oid(ring),oid(ls));
        ints(p,new RequestConfirmGemStone(),oid(ring),oid(ls),oid(gem),25);
        wire(p).refine=null;Thread.sleep(1100);ints(p,new RequestRefine(),oid(ring),oid(ls),oid(gem),25);
        var frames=wire(p).variationFrames;
        System.out.printf("RETAIL_AUG_ACCESSORY_TRACE stage=%d level=%d location=%s body=%s packets=%s success_code=%s%n",ServerStage.current(),p.getLevel(),ring.getItemLocation(),ring.getTemplate().getBodyPart(),frames.subList(Math.max(0,frames.size()-12),frames.size()),wire(p).refine!=null?fromTail(wire(p).refine,0):null);
        req(ring.isAugmented()&&fromTail(wire(p).refine,0)==1&&p.getInventory().getItemByItemId(8762)==null&&gem.getCount()==g0-25,"stock accessory native transaction");
        var aug=ring.getAugmentation();
        System.out.printf("RETAIL_AUG_ACCESSORY_BASELINE item=889 stock_native_refine=true stone=8762 gems_C=25 aug=%d%n",aug.getAugmentationId());
        cancel(p,ring,aug,seen);
    }
    static void deniedThenLegacy(Player p,Set<String> seen)throws Exception{
        var ring=p.addItem(ItemProcessType.REWARD,889,1,null,false);
        var gem=p.addItem(ItemProcessType.REWARD,2131,35,null,false);
        var ls=p.addItem(ItemProcessType.REWARD,8762,1,null,false);
        int a0=p.getAdena();long g0=gem.getCount(),l0=ls.getCount();
        window(p,false);
        req(wire(p).html!=null&&wire(p).html.contains("augment a weapon")&&!wire(p).html.contains("accessories"),"weapons-only dialog");
        var frames=wire(p).variationFrames;int at=frames.size();
        // This is the valid normal target selection in the UI. After rejection the client does not submit materials or refine.
        ints(p,new RequestConfirmTargetItem(),oid(ring));
        var responses=new ArrayList<>(frames.subList(at,frames.size()));
        req(responses.contains("message_"+SystemMessageId.THIS_IS_NOT_A_SUITABLE_ITEM.getId())&&!responses.contains("ExPutItemResultForVariationMake"),
            "ordinary new ring must be rejected at target selection "+responses);
        req(!ring.isAugmented()&&gem.getCount()==g0&&ls.getCount()==l0&&p.getAdena()==a0,"ring refusal does not consume any material or adena");
        System.out.printf("RETAIL_AUG_NEW_RING_DENIED item=889 result=inappropriate_target gem_delta=0 stone_delta=0 adena_delta=0 normal_selection_only=true%n");
        int ringId=oid(ring),historic=531172867; // actual stock A ID from live-v5, persisted fixture legacy only
        req(ring.setAugmentation(new Augmentation(historic)),"import known pre-existing A ring entry into disposable DB");
        p=reopen(p);ring=p.getInventory().getItemByObjectId(ringId);
        req(ring!=null&&ring.isAugmented()&&ring.getAugmentation().getAugmentationId()==historic,"existing ring still loads same A packed ID from DB");
        equip(p,ring);checkOption(p,ring.getAugmentation(),true,seen);
        cancel(p,ring,ring.getAugmentation(),seen);
        p=reopen(p);ring=p.getInventory().getItemByObjectId(ringId);
        req(ring!=null&&!ring.isAugmented()&&p.getAdena()==a0-480000,"legacy ring clean native removal persists");
        System.out.printf("RETAIL_AUG_LEGACY_RING_REMOVED item=889 packed_A_id=%d restored_existing=true equip=true cancel_adena=480000 reloaded_clear=true%n",historic);
    }
    static void run()throws Exception{
        req(Boolean.getBoolean("retail.aug.isolated"),"isolated test only");
        new GameServer();
        for(int n=0;n<150&&LoginServerThread.getInstance().getServerName()==null;n++)Thread.sleep(100);
        req(LoginServerThread.getInstance().getServerName()!=null&&ServerStage.current()==4&&PlayerConfig.RETAIL_LIKE_AUGMENTATION,"true stock augmentation/S scratch stage");
        var source=new Spawn(30298);source.setXYZ(X+30,Y,Z);smith=source.doSpawn(false);source.stopRespawn();
        var ps=new Player[]{create(10,"AugQaMage"),create(0,"AugQaFighter")};
        var controlSeen=new HashSet<String>();
        var catalogs=reopen(create(10,"AugQaCatalog"));
        catalog(catalogs,controlSeen);
        if(Boolean.getBoolean("retail.aug.expectWeaponsOnly"))deniedThenLegacy(catalogs,controlSeen);
        else accessory(catalogs,controlSeen);
        var seen=new HashSet<String>();
        int[] weapons={6579,6364}; // Arcana Mace and Forgotten Blade, ordinary unenchanted S weapons
        for(int i=0;i<ps.length;i++){
            var p=ps[i];p.addItem(ItemProcessType.REWARD,57,15_000_000,null,false);
            p.addItem(ItemProcessType.REWARD,2131,320,null,false);
            p.addItem(ItemProcessType.REWARD,weapons[i],1,null,false);
            var weap=p.getInventory().getItemByItemId(weapons[i]);
            req(weap.getTemplate().isMagicWeapon()==(i==0),"weapon classification");
            equip(p,weap);
            int plainOid=oid(weap);
            p=reopen(p);ps[i]=p;weap=p.getInventory().getItemByObjectId(plainOid);
            req(weap!=null&&weap.isEquipped()&&!weap.isAugmented()&&p.getExpertiseWeaponPenalty()==0,"plain baseline after normal restore/expertise");
            double[] baseline=stats(p);
            for(int j=0;j<STONES.length;j++){
                if(!weap.isEquipped())equip(p,weap);
                var stone=p.addItem(ItemProcessType.REWARD,STONES[j],1,null,false);
                var gems=p.getInventory().getItemByItemId(2131);long gemsBefore=gems.getCount();
                int weaponOid=oid(weap);int adena=p.getAdena();
                window(p,false);
                ints(p,new RequestConfirmTargetItem(),weaponOid);
                ints(p,new RequestConfirmRefinerItem(),weaponOid,oid(stone));
                ints(p,new RequestConfirmGemStone(),weaponOid,oid(stone),oid(gems),25);
                wire(p).refine=null;Thread.sleep(1100);
                ints(p,new RequestRefine(),weaponOid,oid(stone),oid(gems),25);
                req(weap.isAugmented()&&!weap.isEquipped()&&p.getAdena()==adena,"native refine own item/equipped path");
                req(p.getInventory().getItemByItemId(STONES[j])==null&&gems.getCount()==gemsBefore-25,"natural material consumption");
                var a=weap.getAugmentation();int id=a.getAugmentationId();
                byte[] refine=wire(p).refine;
                req(refine!=null&&fromTail(refine,0)==1&&fromTail(refine,2)==(id&65535)&&fromTail(refine,1)==(id>>>16),"refine packet values");
                equip(p,weap);
                checkOption(p,a,true,seen);
                var augmented=stats(p);boolean changed=!Arrays.equals(baseline,augmented);
                req(occurrences(encode(new UserInfo(p),p.getClient()),id)>=2,"outgoing UserInfo had no packed worn augmentation");
                if(j==0){
                    p=reopen(p);ps[i]=p;weap=p.getInventory().getItemByObjectId(weaponOid);
                    req(weap!=null&&weap.isEquipped()&&weap.isAugmented()&&weap.getAugmentation().getAugmentationId()==id,"SQL reload augmented same worn item/packed ID");
                    req(p.getInventory().getItemByItemId(STONES[j])==null&&p.getInventory().getItemByItemId(2131).getCount()==gemsBefore-25,"SQL consumption");
                    checkOption(p,weap.getAugmentation(),true,seen);
                }
                cancel(p,weap,a,seen);equip(p,weap);
                req(p.getInventory().getPaperdollAugmentationId(Inventory.PAPERDOLL_RHAND)==0,"clear worn augmentation after cancel");
                req(occurrences(encode(new UserInfo(p),p.getClient()),id)==0,"old packed augmentation remained in UserInfo");
                var after=stats(p);
                if(!Arrays.equals(after,baseline)){
                   for(int q=0;q<after.length;q++)if(Math.abs(after[q]-baseline[q])>0.00001)
                       System.out.printf("RETAIL_AUG_STAT_DIFF %s %.8f -> %.8f aug=%.8f level=%d%n",Stat.values()[q],baseline[q],after[q],augmented[q],p.getLevel());
                }
                req(java.util.stream.IntStream.range(0,after.length).allMatch(q->Math.abs(after[q]-baseline[q])<.00001),"cancel did not restore plain weapon stat vector");
                if(j==0){
                    p=reopen(p);ps[i]=p;weap=p.getInventory().getItemByObjectId(weaponOid);
                    req(weap!=null&&!weap.isAugmented()&&p.getAdena()==adena-480000,"SQL reload unrefined same item/fee");
                }
                System.out.printf("RETAIL_AUG_NATIVE weapon=%d magic=%s stone=%d stat12=%d stat34=%d gems_C=25 cancel_adena=480000 stats_changed=%s packed_userinfo=true logout_reload_both=%s%n",
                    weapons[i],i==0,STONES[j],id&65535,id>>>16,changed,j==0);
            }
        }
        System.out.printf("RETAIL_AUG_NATIVE_SKILLS kinds=%s native_dialog_requests=16%n",seen);
        System.out.println("RETAIL_AUG_COMPLETE");
    }
    public static void main(String[] args) {
        int status=0;
        try{run();}catch(Throwable e){System.out.println("RETAIL_AUG_FIXTURE_ERROR "+e);e.printStackTrace();status=2;}
        finally{
            if(smith!=null&&smith.isSpawned())smith.deleteMe();
            for(var p:actors)if(p.isSpawned())p.deleteMe();
        }
        System.exit(status);
    }
}
