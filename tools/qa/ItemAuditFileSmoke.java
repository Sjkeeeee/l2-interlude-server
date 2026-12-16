import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.FileHandler;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import org.l2jmobius.gameserver.util.GMAudit;
import org.l2jmobius.gameserver.util.ItemAuditLog;

class ItemAuditFileSmoke
{
    static void main(String[] args) throws Exception
    {
        final LogManager manager = LogManager.getLogManager();
        try (var config = Files.newInputStream(Path.of(args[0])))
        {
            manager.readConfiguration(config);
        }
        try
        {
            final Logger items = Logger.getLogger("item");
            switch (args[1])
            {
                case "disabled" -> ItemAuditLog.install(false);
                case "enabled" ->
                {
                    ItemAuditLog.install(true);
                    ItemAuditLog.install(true);
                    if (items.getUseParentHandlers() || items.getHandlers().length != 1)
                    {
                        throw new AssertionError("Expected one dedicated handler");
                    }
                    Logger.getLogger("org.l2jmobius.gameserver").info("L2DEX_ROOT_QA");
                    items.info("L2DEX_ITEM_QA");
                }
                case "custom" ->
                {
                    final var custom = new FileHandler("log/custom.log");
                    items.addHandler(custom);
                    ItemAuditLog.install(true);
                    if (items.getHandlers().length != 1 || items.getHandlers()[0] != custom)
                    {
                        throw new AssertionError("Custom handler was not preserved");
                    }
                    items.info("L2DEX_ITEM_QA");
                }
                case "gm" -> GMAudit.logAction("L2DexQA", "smoke", "synthetic");
                case "unavailable" ->
                {
                    ItemAuditLog.install(true);
                    if (items.getHandlers().length != 0)
                    {
                        throw new AssertionError("Failed handler must not be registered");
                    }
                }
                default -> throw new IllegalArgumentException(args[1]);
            }
        }
        finally
        {
            manager.reset();
        }
    }
}
