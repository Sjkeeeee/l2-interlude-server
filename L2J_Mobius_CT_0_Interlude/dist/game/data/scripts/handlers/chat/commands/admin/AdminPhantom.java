/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package handlers.chat.commands.admin;

import java.util.StringTokenizer;

import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomInspector;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;
import org.l2jmobius.gameserver.custom.phantom.PhantomStage;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomImitationRecorder;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IAdminCommandHandler;

/**
 * Phantom players admin commands.
 * <ul>
 * <li>//phantom_spawn [count] [level] [town] - bring phantoms into the world (stored ones first, then level 1 newbies at their race start); with a level: GM test characters of that level in a town</li>
 * <li>//phantom_despawn [count|all] - take phantoms out of the world (they stay stored)</li>
 * <li>//phantom_info [name] - counters, CPU of the phantom decisions, chat counters; or one phantom's state</li>
 * <li>//phantom_goto name - teleport to a phantom</li>
 * <li>//phantom_reload - reload Phantom.ini and the chat files</li>
 * <li>//phantom_purge - despawn and DELETE all phantom characters</li>
 * </ul>
 */
public class AdminPhantom implements IAdminCommandHandler
{
	private static final String[] ADMIN_COMMANDS =
	{
		"admin_phantom",
		"admin_phantom_telemetry",
		"admin_phantom_inspect",
		"admin_phantom_learning",
		"admin_phantom_learn",
		"admin_phantom_record",
		"admin_phantom_mind",
		"admin_phantom_psychology",
		"admin_phantom_spawn",
		"admin_phantom_despawn",
		"admin_phantom_info",
		"admin_phantom_goto",
		"admin_phantom_reload",
		"admin_phantom_purge",
		"admin_phantom_stage",
		"admin_phantom_event"
	};
	
	@Override
	public boolean onCommand(String command, Player activeChar)
	{
		final StringTokenizer st = new StringTokenizer(command, " ");
		final String cmd = st.nextToken();
		final PhantomManager manager = PhantomManager.getInstance();
		if (!manager.isInitialized())
		{
			if (!PhantomConfig.ENABLED)
			{
				activeChar.sendSysMessage("Phantoms are disabled (config/Custom/Phantom.ini: Enabled = False).");
				return false;
			}
			manager.init();
		}
		
		switch (cmd)
		{
			case "admin_phantom":
			{
				final String sub = st.hasMoreTokens() ? st.nextToken().toLowerCase() : "telemetry";
				if ("telemetry".equals(sub))
				{
					sendHtml(activeChar, PhantomInspector.buildTelemetryHtml());
				}
				else if ("inspect".equals(sub))
				{
					if (!st.hasMoreTokens())
					{
						activeChar.sendSysMessage("Usage: //phantom inspect <name>");
						return false;
					}
					final Player target = World.getPlayer(st.nextToken());
					sendHtml(activeChar, PhantomInspector.buildInspectHtml(target, manager.getBrain(target)));
				}
				else if ("learning".equals(sub))
				{
					sendHtml(activeChar, PhantomInspector.buildLearningHtml());
				}
				else if ("learn".equals(sub))
				{
					handleLearnCommand(activeChar, st);
				}
				else if ("record".equals(sub))
				{
					handleRecordCommand(activeChar, st);
				}
				else if ("mind".equals(sub) || "psychology".equals(sub))
				{
					final Player target = st.hasMoreTokens() ? World.getPlayer(st.nextToken()) : null;
					sendHtml(activeChar, PhantomInspector.buildPsychologyHtml(target));
				}
				else
				{
					activeChar.sendSysMessage("Usage: //phantom telemetry | //phantom inspect <name> | //phantom learning | //phantom mind [name]");
				}
				break;
			}
			case "admin_phantom_telemetry":
			{
				sendHtml(activeChar, PhantomInspector.buildTelemetryHtml());
				break;
			}
			case "admin_phantom_learning":
			{
				sendHtml(activeChar, PhantomInspector.buildLearningHtml());
				break;
			}
			case "admin_phantom_learn":
			{
				handleLearnCommand(activeChar, st);
				break;
			}
			case "admin_phantom_record":
			{
				handleRecordCommand(activeChar, st);
				break;
			}
			case "admin_phantom_mind":
			case "admin_phantom_psychology":
			{
				final Player target = st.hasMoreTokens() ? World.getPlayer(st.nextToken()) : null;
				sendHtml(activeChar, PhantomInspector.buildPsychologyHtml(target));
				break;
			}
			case "admin_phantom_inspect":
			{
				if (!st.hasMoreTokens())
				{
					activeChar.sendSysMessage("Usage: //phantom_inspect <name>");
					return false;
				}
				final Player target = World.getPlayer(st.nextToken());
				sendHtml(activeChar, PhantomInspector.buildInspectHtml(target, manager.getBrain(target)));
				break;
			}
			case "admin_phantom_spawn":
			{
				// //phantom_spawn [count] -> players joining (stored ones, then level 1 newbies at their race start)
				// //phantom_spawn <count> <level> [town] -> GM test: new characters of that level in a town
				final int count = st.hasMoreTokens() ? parse(st.nextToken(), 1) : 1;
				final int level = st.hasMoreTokens() ? Math.max(0, Math.min(80, parse(st.nextToken(), 0))) : 0;
				final String town = st.hasMoreTokens() ? st.nextToken().toLowerCase() : null;
				final int queued = manager.spawn(count, town, level);
				activeChar.sendSysMessage("Phantoms: " + queued + " queued" + (level > 0 ? " (test level " + level + ")" : " (newbies at their race start)") + ", max " + PhantomConfig.MAX_COUNT + ".");
				break;
			}
			case "admin_phantom_despawn":
			{
				final String arg = st.hasMoreTokens() ? st.nextToken() : "all";
				final int n = manager.despawn("all".equalsIgnoreCase(arg) ? -1 : parse(arg, 1));
				activeChar.sendSysMessage("Phantoms: " + n + " despawned.");
				break;
			}
			case "admin_phantom_info":
			{
				if (st.hasMoreTokens())
				{
					final Player p = World.getPlayer(st.nextToken());
					final PhantomBrain b = manager.getBrain(p);
					if (b == null)
					{
						activeChar.sendSysMessage("Not a phantom.");
						return false;
					}
					activeChar.sendSysMessage(p.getName() + " lv" + p.getLevel() + " " + p.getPlayerClass() + " state=" + b.getState() + (b.getTask() != null ? " task=" + b.getTask().name() : "") + " town=" + b.getHomeTown() + " at=" + p.getX() + "," + p.getY() + "," + p.getZ() + " spot=" + (b.getSpot() == null ? "-" : b.getSpot().key()) + " kills=" + b.getKills() + " deaths=" + b.getDeaths() + " pickups=" + b.getPickups() + " potions=" + b.getPotions() + " trips=" + b.getTrips());
					break;
				}
				for (String line : manager.summary())
				{
					activeChar.sendSysMessage(line);
				}
				break;
			}
			case "admin_phantom_goto":
			{
				final Player p = st.hasMoreTokens() ? World.getPlayer(st.nextToken()) : null;
				if ((p == null) || (manager.getBrain(p) == null))
				{
					activeChar.sendSysMessage("Usage: //phantom_goto <phantom name>");
					return false;
				}
				activeChar.teleToLocation(p, false);
				break;
			}
			case "admin_phantom_reload":
			{
				PhantomConfig.load();
				PhantomChat.load();
				PhantomEconomy.load();
				org.l2jmobius.gameserver.custom.phantom.PhantomSpots.load();
				org.l2jmobius.gameserver.custom.phantom.PhantomWorld.clear();
				activeChar.sendSysMessage("Phantoms: config, chat, zones and routes reloaded.");
				break;
			}
			case "admin_phantom_purge":
			{
				final int n = manager.purge();
				activeChar.sendSysMessage("Phantoms: all despawned, " + n + " phantom characters deleted.");
				break;
			}
			case "admin_phantom_event":
			{
				// //phantom_event raid [npcId] | market | siege | oly | clans [n] | status
				final String what = st.hasMoreTokens() ? st.nextToken().toLowerCase() : "status";
				final String result = switch (what)
				{
					case "raid" -> org.l2jmobius.gameserver.custom.phantom.PhantomEndgame.raidTick(true, st.hasMoreTokens() ? parse(st.nextToken(), 0) : 0);
					case "market" -> org.l2jmobius.gameserver.custom.phantom.PhantomEndgame.marketTick(true);
					case "siege" -> org.l2jmobius.gameserver.custom.phantom.PhantomEndgame.siegeTick();
					case "oly" -> org.l2jmobius.gameserver.custom.phantom.PhantomEndgame.olympiadTick(true);
					case "store" ->
					{
						int n = st.hasMoreTokens() ? parse(st.nextToken(), 1) : 1;
						int opened = 0;
						final StringBuilder names = new StringBuilder();
						for (org.l2jmobius.gameserver.custom.phantom.PhantomBrain b : manager.getActive())
						{
							if ((opened < n) && (b.getPlayer().getLevel() >= 20) && (b.getPlayer().getAdena() < 100_000))
							{
								b.getPlayer().addAdena(org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.NONE, 200_000, null, false);
							}
							if ((opened < n) && (b.getPlayer().getLevel() >= 20) && b.forceStore(activeChar))
							{
								opened++;
								names.append(' ').append(b.getPlayer().getName()).append('(').append(b.getPlayer().getPrivateStoreType()).append(')');
							}
						}
						yield "stores opened " + opened + ":" + names;
					}
					case "clangrant" ->
					{
						org.l2jmobius.gameserver.custom.phantom.PhantomClans.grantForTest();
						yield "clan leaders got 6M SP and 4M adena (test)";
					}
					case "clans" ->
					{
						org.l2jmobius.gameserver.custom.phantom.PhantomClans.fastForward(st.hasMoreTokens() ? parse(st.nextToken(), 10) : 10);
						yield org.l2jmobius.gameserver.custom.phantom.PhantomClans.stats();
					}
					default -> org.l2jmobius.gameserver.custom.phantom.PhantomEndgame.stats();
				};
				activeChar.sendSysMessage("Phantoms: " + result);
				for (String r : org.l2jmobius.gameserver.custom.phantom.PhantomEndgame.raidSummary())
				{
					activeChar.sendSysMessage("Raid: " + r);
				}
				break;
			}
			case "admin_phantom_stage":
			{
				if (st.hasMoreTokens())
				{
					if (!PhantomStage.enabled())
					{
						activeChar.sendSysMessage("Stages are off (Phantom.ini: StageEnabled = False).");
						return false;
					}
					if (!"manual".equalsIgnoreCase(PhantomConfig.STAGE_MODE))
					{
						activeChar.sendSysMessage("StageMode is " + PhantomConfig.STAGE_MODE + ": the stage follows the calendar.");
						return false;
					}
					final String arg = st.nextToken();
					PhantomStage.set("next".equalsIgnoreCase(arg) ? PhantomStage.current() + 1 : parse(arg, PhantomStage.current()));
				}
				activeChar.sendSysMessage("Phantoms: " + PhantomStage.status());
				break;
			}
		}
		return true;
	}
	
	private static void sendHtml(Player activeChar, String html)
	{
		final NpcHtmlMessage msg = new NpcHtmlMessage();
		msg.setHtml(html);
		activeChar.sendPacket(msg);
	}
	
	private static int parse(String s, int def)
	{
		try
		{
			return Integer.parseInt(s);
		}
		catch (NumberFormatException e)
		{
			return def;
		}
	}
	
	private static void handleLearnCommand(Player activeChar, StringTokenizer st)
	{
		final String action = st.hasMoreTokens() ? st.nextToken().toLowerCase() : "stats";
		switch (action)
		{
			case "stats":
			{
				sendHtml(activeChar, PhantomInspector.buildEpisodeLearnStatsHtml());
				activeChar.sendSysMessage("Phantom Learn: " + PhantomEpisodeJournal.getInstance().stats() + " " + PhantomTacticEvolution.getInstance().stats());
				break;
			}
			case "reset":
			{
				PhantomEpisodeJournal.getInstance().reset(true);
				activeChar.sendSysMessage("Phantom episode journal, rolled-up aggregates, bandit arms, and avoidances have been reset.");
				break;
			}
			case "export":
			{
				try
				{
					final java.nio.file.Path out = PhantomEpisodeJournal.getInstance().exportToFile(null);
					activeChar.sendSysMessage("Exported phantom episode journal to " + out.toAbsolutePath() + " (" + PhantomEpisodeJournal.getInstance().stats() + ")");
					try
					{
						final java.nio.file.Path csv = org.l2jmobius.gameserver.custom.phantom.PhantomLevelingMeasurements.exportToFile(null);
						activeChar.sendSysMessage("Exported leveling measurements (Dot sheet columns) to " + csv.toAbsolutePath());
					}
					catch (Exception e)
					{
						activeChar.sendSysMessage("Failed to export leveling measurements: " + e.getMessage());
					}
				}
				catch (Exception e)
				{
					activeChar.sendSysMessage("Failed to export phantom episode journal: " + e.getMessage());
				}
				break;
			}
			default:
			{
				activeChar.sendSysMessage("Usage: //phantom learn stats | reset | export");
				break;
			}
		}
	}
	
	private static void handleRecordCommand(Player activeChar, StringTokenizer st)
	{
		if (!PhantomConfig.IMITATION_LEARNING_ENABLED)
		{
			activeChar.sendSysMessage("Imitation learning is disabled (Phantom.ini: ImitationLearningEnabled = False).");
			return;
		}
		final PhantomImitationRecorder rec = PhantomImitationRecorder.getInstance();
		final String action = st.hasMoreTokens() ? st.nextToken().toLowerCase() : "status";
		switch (action)
		{
			case "on":
			{
				if (rec.startRecording(activeChar))
				{
					activeChar.sendSysMessage("Phantom recording STARTED for " + activeChar.getName() + ". Play normally; GM commands, invis/invul, and AFK are excluded.");
				}
				else
				{
					activeChar.sendSysMessage("Recording is already active for " + activeChar.getName() + ".");
				}
				break;
			}
			case "off":
			{
				final PhantomImitationRecorder.ImitationProfile p = rec.stopRecording(activeChar);
				if (p == null)
				{
					activeChar.sendSysMessage("No active recording for " + activeChar.getName() + ".");
				}
				else
				{
					activeChar.sendSysMessage("Recording saved as " + p.profileId() + " v" + p.version() + " (waypoints=" + p.waypoints().size() + ", mobs=" + p.targetMobIds().size() + ", route=" + p.preferredRouteKey() + ", rot=" + p.preferredRotationProfile() + "). Use //phantom record apply " + p.profileId());
				}
				break;
			}
			case "status":
			{
				final PhantomImitationRecorder.RecordingSession s = rec.getSession(activeChar.getObjectId());
				if (s == null)
				{
					activeChar.sendSysMessage("Phantom record status: IDLE. " + rec.stats());
				}
				else
				{
					final long sec = Math.max(0L, (System.currentTimeMillis() - s.startedAtMs()) / 1000L);
					activeChar.sendSysMessage("Phantom record status: RECORDING (" + sec + "s, events=" + s.eventCount() + ", gmExcluded=" + s.gmExcludedLive() + ", arch=" + s.archetype() + " L" + s.levelBand() + ").");
				}
				break;
			}
			case "list":
			{
				final var profiles = rec.listLatestProfiles();
				if (profiles.isEmpty())
				{
					activeChar.sendSysMessage("No imitation profiles recorded yet.");
				}
				else
				{
					activeChar.sendSysMessage("Imitation profiles (" + profiles.size() + "):");
					for (var p : profiles)
					{
						activeChar.sendSysMessage("  " + p.profileId() + " v" + p.version() + (p.active() ? " [ACTIVE]" : "") + " wp=" + p.waypoints().size() + " spot=" + p.preferredSpotKey() + " rot=" + p.preferredRotationProfile());
					}
				}
				break;
			}
			case "apply":
			{
				if (!st.hasMoreTokens())
				{
					activeChar.sendSysMessage("Usage: //phantom record apply <profileId>");
					return;
				}
				final String pid = st.nextToken();
				final var applied = rec.applyProfile(pid);
				if (applied == null)
				{
					activeChar.sendSysMessage("Profile not found: " + pid);
				}
				else
				{
					activeChar.sendSysMessage("Applied imitation profile " + applied.profileId() + " v" + applied.version() + " as decaying prior & template.");
				}
				break;
			}
			case "discard":
			{
				if (!st.hasMoreTokens())
				{
					activeChar.sendSysMessage("Usage: //phantom record discard <profileId>");
					return;
				}
				final String pid = st.nextToken();
				if (rec.discardProfile(pid))
				{
					activeChar.sendSysMessage("Discarded imitation profile " + pid + " and cleared its priors.");
				}
				else
				{
					activeChar.sendSysMessage("Profile not found: " + pid);
				}
				break;
			}
			case "rollback":
			{
				final String pid = st.hasMoreTokens() ? st.nextToken() : null;
				final var rolled = rec.rollbackProfile(pid);
				if (rolled == null)
				{
					activeChar.sendSysMessage("Cannot rollback: no previous version found.");
				}
				else
				{
					activeChar.sendSysMessage("Rolled back " + rolled.profileId() + " to v" + rolled.version() + " [ACTIVE].");
				}
				break;
			}
			default:
			{
				activeChar.sendSysMessage("Usage: //phantom record on|off|status|list|apply <profile>|discard <profile>|rollback [profile]");
				break;
			}
		}
	}
	
	@Override
	public String[] getCommandList()
	{
		return ADMIN_COMMANDS;
	}
}
