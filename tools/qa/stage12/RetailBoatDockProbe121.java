import org.l2jmobius.gameserver.managers.BoatManager;
public final class RetailBoatDockProbe121 {
    public static void main(String[] args) {
        var m=BoatManager.getInstance();
        int[] ids={BoatManager.TALKING_ISLAND,BoatManager.GLUDIN_HARBOR,BoatManager.RUNE_HARBOR};
        boolean candidate=args[0].equals("candidate");
        for (int id:ids) if(m.dockBusy(id))throw new IllegalStateException("nonempty fresh dock "+id);
        for (int id:ids) m.dockShip(id,true);
        boolean talking=m.dockBusy(ids[0]), gludin=m.dockBusy(ids[1]), rune=m.dockBusy(ids[2]);
        System.out.printf("DOCK121 mode=%s acquire talking=%b gludin=%b rune=%b%n",args[0],talking,gludin,rune);
        if(!talking||!gludin||rune!=candidate)throw new IllegalStateException("acquire differential failed");
        m.dockShip(BoatManager.RUNE_HARBOR,false);
        talking=m.dockBusy(ids[0]); gludin=m.dockBusy(ids[1]); rune=m.dockBusy(ids[2]);
        System.out.printf("DOCK121 mode=%s release_rune talking=%b gludin=%b rune=%b%n",args[0],talking,gludin,rune);
        if(!talking||!gludin||rune)throw new IllegalStateException("rune release affected peer docks");
        m.dockShip(BoatManager.GLUDIN_HARBOR,false);
        m.dockShip(BoatManager.TALKING_ISLAND,false);
        for(int id:ids) if(m.dockBusy(id))throw new IllegalStateException("leftover dock "+id);
        System.out.printf("DOCK121 mode=%s all_release=true PASS%n",args[0]);
    }
}
