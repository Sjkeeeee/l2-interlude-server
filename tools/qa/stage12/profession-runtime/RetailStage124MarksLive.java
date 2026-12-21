import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.LoginServerThread;
import org.l2jmobius.gameserver.custom.stage.ServerStage;

public final class RetailStage124MarksLive {
    public static void main(String[] args) {
        try {
            if (!Boolean.getBoolean("retail.second.isolated") || args.length < 1) {
                throw new IllegalArgumentException("Usage: RetailStage124MarksLive <batch1|batch2|batch3|batch4>");
            }
            new GameServer();
            for (int i = 0; i < 200 && LoginServerThread.getInstance().getServerName() == null; i++) {
                Thread.sleep(100);
            }
            if (LoginServerThread.getInstance().getServerName() == null || !ServerStage.currentName().equals("C")) {
                throw new IllegalStateException("isolated Stage C registration failed");
            }
            for (String arg : args) {
                switch (arg) {
                    case "batch1" -> Stage124Batch1.runAll();
                    case "batch2" -> Stage124Batch2.runAll();
                    case "batch3" -> Class.forName("Stage124Batch3").getMethod("runAll").invoke(null);
                    case "batch3_q230" -> Class.forName("Stage124Batch3").getMethod("runQ230Only").invoke(null);
                    case "batch4a" -> Class.forName("Stage124Batch4A").getMethod("runAll").invoke(null);
                    case "batch4a_q231" -> Class.forName("Stage124Batch4A").getMethod("runQ231Only").invoke(null);
                    case "batch4b" -> Class.forName("Stage124Batch4B").getMethod("runAll").invoke(null);
                    case "batch4b_shaman" -> Class.forName("Stage124Batch4B").getMethod("runShamanOnly").invoke(null);
                    default -> throw new IllegalArgumentException("Unknown batch: " + arg);
                }
            }
            System.out.println("STAGE124_BATCH_PASS " + String.join(",", args));
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
