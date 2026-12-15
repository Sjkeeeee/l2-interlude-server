import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Handler;
import java.util.logging.LogManager;
import java.util.logging.Logger;

class LoggingSmoke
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
            for (int i = 1; i < args.length; i++)
            {
                final Logger logger = Logger.getLogger(args[i]);
                logger.info("L2DEX_LOG_QA_[" + args[i] + "]");
                for (Handler handler : logger.getHandlers())
                {
                    handler.flush();
                }
            }
        }
        finally
        {
            manager.reset();
        }
    }
}
