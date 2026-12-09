/*
 * Server stages (D -> C -> B -> A -> S) for L2J Mobius CT_0 Interlude.
 */
package handlers.chat.commands.admin;

import java.util.StringTokenizer;

import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IAdminCommandHandler;

/**
 * Server stage admin command.
 * <ul>
 * <li>//stage or //stage show - current stage, level cap, open grade, sealed bosses, closed zones</li>
 * <li>//stage set C (or a number 1-5) - switch to a stage (announced to everybody, saved in the database)</li>
 * <li>//stage next / //stage prev - next / previous stage</li>
 * </ul>
 */
public class AdminStage implements IAdminCommandHandler
{
	private static final String[] ADMIN_COMMANDS =
	{
		"admin_stage"
	};
	
	@Override
	public boolean onCommand(String command, Player activeChar)
	{
		final StringTokenizer st = new StringTokenizer(command, " ");
		st.nextToken();
		if (!ServerStage.enabled())
		{
			activeChar.sendSysMessage("Server stages are off (config/Custom/ServerStage.ini: Enabled = False).");
			return false;
		}
		
		final String action = st.hasMoreTokens() ? st.nextToken().toLowerCase() : "show";
		switch (action)
		{
			case "set":
			{
				final int stage = st.hasMoreTokens() ? ServerStageConfig.indexOf(st.nextToken()) : -1;
				if (stage < 0)
				{
					activeChar.sendSysMessage("Usage: //stage set " + String.join("|", ServerStageConfig.NAMES));
					return false;
				}
				ServerStage.set(stage, true);
				break;
			}
			case "next":
			{
				if (ServerStage.current() >= (ServerStage.count() - 1))
				{
					activeChar.sendSysMessage("Already at the last stage.");
					return false;
				}
				ServerStage.set(ServerStage.current() + 1, true);
				break;
			}
			case "prev":
			{
				if (ServerStage.current() <= 0)
				{
					activeChar.sendSysMessage("Already at the first stage.");
					return false;
				}
				ServerStage.set(ServerStage.current() - 1, true);
				break;
			}
			case "show":
			{
				break;
			}
			default:
			{
				activeChar.sendSysMessage("Usage: //stage [show|set X|next|prev]");
				return false;
			}
		}
		activeChar.sendSysMessage(ServerStage.status());
		return true;
	}
	
	@Override
	public String[] getCommandList()
	{
		return ADMIN_COMMANDS;
	}
}
