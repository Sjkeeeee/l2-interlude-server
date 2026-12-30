/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSpotIntelligence;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomEpisodeJournal;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomLearningEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticEvolution;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomPsychologyEngine;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomEpicTactics;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomInterludeAtlas;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomTacticalBrain;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomThreatAssessor;
import org.l2jmobius.gameserver.custom.phantom.ai.PhantomUtilityPlanner;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChatActionBridge;
import org.l2jmobius.gameserver.custom.phantom.chat.PhantomConversationMemory;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomTradeNegotiator;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomSpatialChoreography;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatStrategy;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomClassRegistry;
import org.l2jmobius.gameserver.custom.phantom.combat.PhantomTrainFarmer;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomCraftShopManager;
import org.l2jmobius.gameserver.custom.phantom.economy.PhantomMarketPricing;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomPoliticsEngine;
import org.l2jmobius.gameserver.custom.phantom.endgame.PhantomSevenSignsManor;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager.ConstantParty;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomMemoryPersistence;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory.RelationshipEntry;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomEventDirector;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomProgressionEngine;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomRaidBossCoordinator;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;

/**
 * Phase 5: Null-safe GM Live Inspector HTML builder for {@code //phantom telemetry} and {@code //phantom inspect <name>}.
 * Outputs compact L2 Interlude {@code NpcHtmlMessage}-compatible HTML dashboards.
 */
public final class PhantomInspector
{
	private PhantomInspector()
	{
	}
	
	/**
	 * Builds the full live telemetry dashboard HTML for {@code //phantom telemetry}.
	 */
	public static String buildTelemetryHtml()
	{
		final PhantomManager manager = PhantomManager.getInstance();
		final World.OnlineBreakdown ob = World.getOnlineBreakdown();
		final PhantomLodManager lod = PhantomLodManager.getInstance();
		final PhantomTuringGuard turing = PhantomTuringGuard.getInstance();
		final PhantomConstantPartyManager cp = PhantomConstantPartyManager.getInstance();
		final PhantomPoliticsEngine pol = PhantomPoliticsEngine.getInstance();
		final PhantomMarketPricing market = PhantomMarketPricing.getInstance();
		final PhantomSevenSignsManor ssm = PhantomSevenSignsManor.getInstance();
		final PhantomProgressionEngine prog = PhantomProgressionEngine.getInstance();
		final PhantomRaidBossCoordinator rb = PhantomRaidBossCoordinator.getInstance();
		final PhantomEventDirector ev = PhantomEventDirector.getInstance();
		final PhantomMemoryPersistence persist = PhantomMemoryPersistence.getInstance();
		final PhantomTaskManager tm = PhantomTaskManager.getInstance();
		
		final Map<PhantomPersona.Archetype, Integer> personas = new EnumMap<>(PhantomPersona.Archetype.class);
		for (PhantomBrain b : manager.getActive())
		{
			if ((b != null) && (b.getPersona() != null))
			{
				personas.merge(b.getPersona().archetype(), 1, Integer::sum);
			}
		}
		
		final StringBuilder sb = new StringBuilder(2048);
		sb.append("<html><title>Phantom AI Live Telemetry</title><body>");
		sb.append("<center><font color=\"LEVEL\">Phantom Players Telemetry Dashboard</font></center><br>");
		sb.append("<table width=280 bgcolor=111111>");
		sb.append("<tr><td>Online Phantoms:</td><td><font color=\"00FF00\">").append(manager.getActiveCount()).append("</font> (live=").append(ob.livePlayers()).append(")</td></tr>");
		sb.append("<tr><td>Decision CPU:</td><td>").append(String.format(Locale.ROOT, "%.2f%%", tm.thinkLoad() * 100.0)).append(" (ticks=").append(tm.thinks.get()).append(")</td></tr>");
		sb.append("<tr><td>LOD Tiers:</td><td>MICRO=").append(lod.getMicroCount()).append(" MESO=").append(lod.getMesoCount()).append(" MACRO=").append(lod.getMacroCount()).append("</td></tr>");
		sb.append("<tr><td>TuringGuard Score:</td><td><font color=\"00FFFF\">").append(turing.humanLikenessScore()).append("/100</font> (stuck=").append(PhantomWorld.STUCK_COUNT.get()).append(")</td></tr>");
		sb.append("</table><br>");
		
		sb.append("<font color=\"LEVEL\">Personas:</font><br1>");
		for (PhantomPersona.Archetype a : PhantomPersona.Archetype.values())
		{
			sb.append(a.name()).append("=").append(personas.getOrDefault(a, 0)).append(" ");
		}
		sb.append("<br><br>");
		
		sb.append("<font color=\"LEVEL\">Social, Endgame &amp; Living World:</font><br1>");
		sb.append("Constant Parties: ").append(cp.getActiveCpCount()).append(" (members=").append(cp.getActiveCpMemberCount()).append(")<br1>");
		sb.append("Politics: activeWars=").append(pol.activeWarCount()).append(" totalDeclared=").append(pol.warsDeclaredTotal()).append("<br1>");
		sb.append("Economy: ").append(escapeHtml(market.stats())).append(" | ").append(escapeHtml("craftShops=" + PhantomCraftShopManager.getInstance().openCount())).append("<br1>");
		sb.append("Seven Signs &amp; Manor: ").append(escapeHtml(ssm.stats())).append("<br1>");
		sb.append("RB Coordinator: active=").append(rb.getActiveExpeditionCount()).append(" started=").append(rb.getRaidsStarted()).append(" killed=").append(rb.getRaidsSucceeded()).append("<br1>");
		sb.append("Progression: active=").append(prog.getCeremoniesActive()).append(" transfers=").append(prog.getClassTransfers()).append("<br1>");
		sb.append("Event Director: ").append(escapeHtml(ev.stats())).append("<br1>");
		sb.append("Memory Persistence: ").append(escapeHtml(persist.stats())).append("<br><br>");
		sb.append("<font color=\"LEVEL\">Cognitive &amp; Tactical AI (Phase 6):</font><br1>");
		sb.append("Utility AI: ").append(escapeHtml(PhantomUtilityPlanner.getInstance().stats())).append("<br1>");
		sb.append("Threat &amp; Focus: ").append(escapeHtml(PhantomThreatAssessor.getInstance().stats())).append(" | ").append(escapeHtml(PhantomTacticalBrain.getInstance().stats())).append("<br1>");
		sb.append("Spot Heatmap: ").append(escapeHtml(PhantomSpotIntelligence.getInstance().stats())).append("<br1>");
		sb.append("Supply / Shots: ").append(escapeHtml(PhantomSupplyManager.getInstance().stats())).append("<br1>");
		sb.append("Dialogue &amp; World: ").append(escapeHtml(PhantomConversationMemory.getInstance().stats())).append(" | ").append(escapeHtml(PhantomWorldPopulator.getInstance().stats())).append("<br>");
		sb.append("Action Chat &amp; Trade: ").append(escapeHtml(PhantomChatActionBridge.getInstance().stats())).append(" | ").append(escapeHtml(PhantomTradeNegotiator.getInstance().stats())).append("<br1>");
		sb.append("3D Choreography: ").append(escapeHtml(PhantomSpatialChoreography.getInstance().stats())).append("<br1>");
		sb.append("Trains &amp; LFP (Phase 9): ").append(escapeHtml(PhantomTrainFarmer.getInstance().stats())).append(" | ").append(escapeHtml(PhantomPartyRecruiter.getInstance().stats())).append("<br1>");
		sb.append("Psychology (Phase 12): ").append(escapeHtml(PhantomPsychologyEngine.getInstance().compactSummary())).append("<br>");
		sb.append("</body></html>");
		return sb.toString();
	}
	
	/**
	 * Builds a null-safe per-phantom inspector HTML panel for {@code //phantom inspect <name>}.
	 */
	public static String buildInspectHtml(Player phantom, PhantomBrain brain)
	{
		if ((phantom == null) || (brain == null))
		{
			return "<html><title>Phantom Inspector</title><body><font color=\"FF5555\">Phantom not found or not active.</font></body></html>";
		}
		final PhantomPersona persona = brain.getPersona();
		final PhantomLodManager.LodTier lod = brain.getLodTier();
		final CombatStrategy strategy = PhantomClassRegistry.strategyFor(phantom.getPlayerClass());
		final ConstantParty cp = PhantomConstantPartyManager.getInstance().getConstantParty(phantom.getObjectId());
		final Clan clan = phantom.getClan();
		final List<RelationshipEntry> rels = PhantomRelationshipMemory.getInstance().getRelationshipsForPhantom(phantom.getObjectId(), 5);
		
		final StringBuilder sb = new StringBuilder(2048);
		sb.append("<html><title>Phantom Inspector: ").append(escapeHtml(phantom.getName())).append("</title><body>");
		sb.append("<center><font color=\"LEVEL\">").append(escapeHtml(phantom.getName())).append("</font> (Lv ").append(phantom.getLevel()).append(" ").append(escapeHtml(String.valueOf(phantom.getPlayerClass()))).append(")</center><br>");
		
		sb.append("<table width=280 bgcolor=111111>");
		sb.append("<tr><td>State / Town:</td><td>").append(escapeHtml(String.valueOf(brain.getState()))).append(" / ").append(escapeHtml(brain.getHomeTown())).append("</td></tr>");
		sb.append("<tr><td>Spot / Task:</td><td>").append(escapeHtml(brain.getSpot() == null ? "-" : brain.getSpot().key())).append(" / ").append(escapeHtml(brain.getTask() == null ? "-" : brain.getTask().name())).append("</td></tr>");
		sb.append("<tr><td>LOD Tier:</td><td><font color=\"00FFFF\">").append(lod == null ? "-" : lod.name()).append("</font></td></tr>");
		sb.append("<tr><td>Combat Profile:</td><td>").append(escapeHtml(strategy == null ? "-" : strategy.id())).append("</td></tr>");
		if (persona != null)
		{
			sb.append("<tr><td>Persona:</td><td>").append(persona.archetype().name()).append(" (").append(persona.pvpStyle().name()).append(")</td></tr>");
			sb.append("<tr><td>Peak / GearVar:</td><td>").append(persona.peakHour()).append(":00 / ").append(persona.gearVarianceOffset() >= 0 ? "+" : "").append(persona.gearVarianceOffset()).append("</td></tr>");
		}
		if (cp != null)
		{
			final var role = PhantomConstantPartyManager.classifyRole(phantom.getPlayerClass());
			sb.append("<tr><td>Constant Party:</td><td>CP#").append(cp.getCpId()).append(" role=").append(role.name()).append(" size=").append(cp.size()).append("</td></tr>");
		}
		else
		{
			sb.append("<tr><td>Constant Party:</td><td>None</td></tr>");
		}
		if (clan != null)
		{
			sb.append("<tr><td>Clan / Crest:</td><td>").append(escapeHtml(clan.getName())).append(" Lv").append(clan.getLevel()).append(" crest=").append(clan.getCrestId() > 0 ? "YES" : "NO").append("</td></tr>");
		}
		else
		{
			sb.append("<tr><td>Clan / Crest:</td><td>None</td></tr>");
		}
		sb.append("<tr><td>Combat Stats:</td><td>kills=").append(brain.getKills()).append(" deaths=").append(brain.getDeaths()).append(" trips=").append(brain.getTrips()).append("</td></tr>");
		sb.append("<tr><td>Vitals / Adena:</td><td>HP ").append((int) phantom.getCurrentHp()).append("/").append(phantom.getMaxHp()).append(" | ").append(phantom.getAdena()).append("a</td></tr>");
		if (PhantomConfig.LIFE_GOALS_ENABLED)
		{
			final PhantomLifeGoals.Goal goal = PhantomLifeGoals.getInstance().get(phantom.getObjectId());
			if (goal != null)
			{
				sb.append("<tr><td>Weapon goal:</td><td>#").append(goal.itemId()).append(" | ").append(goal.status())
					.append(" | cap ").append(goal.ceiling()).append("a | supplies ").append(goal.supplyReserve()).append("a | paid ")
					.append(goal.paid()).append("a</td></tr>");
			}
		}
		final PhantomUtilityPlanner.Goal uGoal = PhantomUtilityPlanner.getInstance().getCurrentGoal(phantom.getObjectId());
		final String uGoalRu = PhantomUtilityPlanner.describeCurrentGoalRu(uGoal, PhantomCraftShopManager.isCrafterClass(phantom.getPlayerClass()));
		final PhantomThreatAssessor.Assessment lastThreat = PhantomThreatAssessor.getInstance().getLastAssessment(phantom.getObjectId());
		sb.append("<tr><td>Utility Goal:</td><td>").append(escapeHtml(uGoal.name())).append(" (").append(escapeHtml(uGoalRu)).append(")</td></tr>");
		sb.append("<tr><td>Threat Verdict:</td><td>").append(escapeHtml(lastThreat == null ? "NONE" : (lastThreat.verdict().name() + " (" + String.format(Locale.ROOT, "%.2f", lastThreat.powerRatio()) + ")"))).append("</td></tr>");
		sb.append("<tr><td>Supplies / Shots:</td><td>").append(escapeHtml(PhantomSupplyManager.getInstance().describeShotStatus(phantom))).append("</td></tr>");
		final PhantomPsychologyEngine.PsychologyState psych = PhantomPsychologyEngine.getInstance().get(phantom.getObjectId());
		if (psych != null)
		{
			sb.append("<tr><td>Mood / Focus:</td><td>").append(psych.getMood().name()).append(" (fat=").append(String.format(Locale.ROOT, "%.0f%%", psych.getFatigue() * 100.0)).append(" foc=").append(String.format(Locale.ROOT, "%.0f%%", psych.getFocus() * 100.0)).append(" conf=").append(String.format(Locale.ROOT, "%.0f%%", psych.getConfidence() * 100.0)).append(")</td></tr>");
			sb.append("<tr><td>Coping Style:</td><td>").append(psych.getTraits().copingStyle().name()).append("</td></tr>");
		}
		sb.append("</table><br>");
		
		sb.append("<font color=\"LEVEL\">Top Relationships (").append(rels.size()).append("):</font><br1>");
		if (rels.isEmpty())
		{
			sb.append("No recorded live-player interactions yet.<br>");
		}
		else
		{
			for (RelationshipEntry r : rels)
			{
				sb.append("Target#").append(r.getTargetId()).append(" ").append(r.getTier().name()).append(" (").append(String.format(Locale.ROOT, "%.2f", r.getSentiment())).append(")<br1>");
			}
		}
		sb.append("</body></html>");
		return sb.toString();
	}
	
	/**
	 * Phase 12: Builds the GM {@code //phantom mind [name]} or {@code //phantom psychology [name]} HTML panel.
	 * Shows server-wide mood/fatigue overview when {@code target} is null, or detailed traits &amp; state for a phantom.
	 */
	public static String buildPsychologyHtml(Player target)
	{
		final PhantomPsychologyEngine pe = PhantomPsychologyEngine.getInstance();
		final StringBuilder sb = new StringBuilder(1536);
		sb.append("<html><body><title>Phantom Psychology (Phase 12)</title>");
		if (target == null)
		{
			sb.append("<center><font color=\"LEVEL\">Phantom Psychology Overview</font></center><br>");
			sb.append("Enabled: ").append(PhantomConfig.PSYCHOLOGY_ENABLED).append(" | Tracked: ").append(pe.trackedCount()).append(" | Avg Fatigue: ").append(String.format(Locale.ROOT, "%.1f%%", pe.averageFatigue() * 100.0)).append("<br1>");
			sb.append("Ticks: ").append(pe.ticksProcessed.get()).append(" | Kills: ").append(pe.killsProcessed.get()).append(" | Deaths: ").append(pe.deathsProcessed.get()).append(" | KS: ").append(pe.ksProcessed.get()).append("<br1>");
			sb.append("Train Setbacks: pull=").append(pe.setbackReducePull.get()).append(" spot=").append(pe.setbackSwitchSpot.get()).append(" healer=").append(pe.setbackSeekHealer.get()).append(" | Fatigue Breaks: ").append(pe.fatigueTownBreaks.get()).append("<br><br>");
			sb.append("<font color=\"LEVEL\">Mood Distribution:</font><br1>");
			for (var e : pe.moodDistribution().entrySet())
			{
				sb.append(e.getKey().name()).append(": ").append(e.getValue()).append("<br1>");
			}
			sb.append("</body></html>");
			return sb.toString();
		}
		final PhantomPsychologyEngine.PsychologyState s = pe.get(target.getObjectId());
		if (s == null)
		{
			sb.append("<font color=\"FF5555\">No psychology state tracked for ").append(escapeHtml(target.getName())).append(".</font></body></html>");
			return sb.toString();
		}
		final var t = s.getTraits();
		sb.append("<center><font color=\"LEVEL\">Mind: ").append(escapeHtml(s.getCharacterName())).append("</font></center><br>");
		sb.append("<table width=280 bgcolor=111111>");
		sb.append("<tr><td>Mood:</td><td><font color=\"00FFFF\">").append(s.getMood().name()).append("</font></td></tr>");
		sb.append("<tr><td>Fatigue / Focus:</td><td>").append(String.format(Locale.ROOT, "%.1f%% / %.1f%%", s.getFatigue() * 100.0, s.getFocus() * 100.0)).append("</td></tr>");
		sb.append("<tr><td>Confidence:</td><td>").append(String.format(Locale.ROOT, "%.1f%% (base %.0f%%)", s.getConfidence() * 100.0, t.baselineConfidence() * 100.0)).append("</td></tr>");
		sb.append("<tr><td>Traits (P/G/C/R):</td><td>").append(String.format(Locale.ROOT, "%.2f / %.2f / %.2f / %.2f", t.patience(), t.greed(), t.caution(), t.riskAppetite())).append("</td></tr>");
		sb.append("<tr><td>Coping Style:</td><td>").append(t.copingStyle().name()).append("</td></tr>");
		sb.append("<tr><td>Streaks (K/D/T/KS):</td><td>").append(s.getRecentKills()).append(" / ").append(s.getRecentDeaths()).append(" / ").append(s.getRecentTrainSetbacks()).append(" / ").append(s.getRecentKsEvents()).append("</td></tr>");
		sb.append("<tr><td>Session Minutes:</td><td>").append(String.format(Locale.ROOT, "%.1f min", s.getActiveSessionMinutes())).append("</td></tr>");
		sb.append("</table></body></html>");
		return sb.toString();
	}
	
	/** Builds the GM //phantom learning dashboard HTML (null-safe, never throws). */
	public static String buildLearningHtml()
	{
		final PhantomLearningEngine le = PhantomLearningEngine.getInstance();
		final StringBuilder sb = new StringBuilder(2048);
		sb.append("<html><body><title>Phantom Self-Learning AI</title>");
		sb.append("<center><font color=\"LEVEL\">Phantom Self-Learning Dashboard (Phase 8)</font></center><br>");
		sb.append("<table width=290>");
		sb.append("<tr><td>Generation:</td><td>").append(le.learningGeneration()).append("</td></tr>");
		sb.append("<tr><td>Total Episodes:</td><td>").append(le.totalEpisodes.get()).append("</td></tr>");
		sb.append("<tr><td>Deaths Analyzed:</td><td>").append(le.deathsAnalyzed.get()).append("</td></tr>");
		sb.append("<tr><td>Q-Rules / Spots / Mkt:</td><td>").append(le.snapshotQTable().size()).append(" / ").append(le.snapshotSpotBandits().size()).append(" / ").append(le.snapshotMarketMargins().size()).append("</td></tr>");
		sb.append("<tr><td>Nav Avoidance Zones:</td><td>").append(le.avoidanceZoneCount()).append("</td></tr>");
		sb.append("<tr><td>World Atlas / Epics:</td><td>").append(PhantomInterludeAtlas.getAllTownHubs().size()).append(" hubs, ").append(PhantomInterludeAtlas.getAllSpots().size()).append(" spots, ").append(PhantomEpicTactics.allProfiles().size()).append(" epics</td></tr>");
		sb.append("</table><br>");
		
		sb.append("<font color=\"LEVEL\">Top Learned Combat Rules:</font><br1>");
		final List<PhantomLearningEngine.RankedQRule> rules = le.topLearnedRules(6);
		if (rules.isEmpty())
		{
			sb.append("No Q-learning combat updates yet.<br>");
		}
		else
		{
			for (PhantomLearningEngine.RankedQRule r : rules)
			{
				sb.append(escapeHtml(r.key())).append(" Q=").append(String.format(Locale.ROOT, "%.2f", r.qValue())).append(" (prio ").append(r.priorityBonus() >= 0 ? "+" : "").append(r.priorityBonus()).append(", n=").append(r.updates()).append(")<br1>");
			}
		}
		
		sb.append("<br><font color=\"LEVEL\">Top UCB1 Hunting Spots:</font><br1>");
		final List<PhantomLearningEngine.RankedSpot> spots = le.topLearnedSpots(6);
		if (spots.isEmpty())
		{
			sb.append("No UCB1 spot trials yet.<br>");
		}
		else
		{
			for (PhantomLearningEngine.RankedSpot s : spots)
			{
				sb.append(escapeHtml(s.key())).append(" score=").append(String.format(Locale.ROOT, "%.2f", s.ucbScore())).append(" v=").append(s.visits()).append(" death=").append(String.format(Locale.ROOT, "%.0f%%", s.deathRate() * 100.0)).append("<br1>");
			}
		}
		
		sb.append("<br><font color=\"LEVEL\">Adaptive Survival Thresholds:</font><br1>");
		final var profiles = le.snapshotSurvivalProfiles();
		if (profiles.isEmpty())
		{
			sb.append("Default thresholds active (no deaths/victories recorded yet).<br>");
		}
		else
		{
			int shown = 0;
			for (var e : profiles.entrySet())
			{
				if (++shown > 6)
				{
					break;
				}
				final var p = e.getValue();
				sb.append(escapeHtml(e.getKey())).append(" heal=").append(String.format(Locale.ROOT, "%.0f%%", p.healThresholdPct())).append(" retreat=").append(String.format(Locale.ROOT, "%.0f%%", p.retreatThresholdPct())).append(" agg=").append(String.format(Locale.ROOT, "%+.2f", p.aggressionBias())).append("<br1>");
			}
		}
		final PhantomEpisodeJournal ej = PhantomEpisodeJournal.getInstance();
		final PhantomTacticEvolution te = PhantomTacticEvolution.getInstance();
		sb.append("<br><font color=\"LEVEL\">Episode Journal &amp; Tactic Evolution (Stage 2):</font><br1>");
		sb.append("Recorded=").append(ej.totalRecorded.get()).append(" mem=").append(ej.recentEpisodeCount()).append("/").append(ej.maxJournalSize()).append(" rolledUp=").append(ej.totalRolledUp.get()).append(" aggs=").append(ej.aggregateCount()).append("<br1>");
		sb.append("Arms=").append(te.armCount()).append(" decisions=").append(te.decisionsMade.get()).append(" avoidances=").append(te.activeAvoidanceCount(System.currentTimeMillis())).append("<br1>");
		final List<PhantomTacticEvolution.RankedOption> topOpts = te.topOptions(null, 5);
		for (PhantomTacticEvolution.RankedOption o : topOpts)
		{
			sb.append(escapeHtml(o.dimension())).append(" ").append(escapeHtml(o.archetype())).append("@").append(o.levelBand()).append(" ").append(escapeHtml(o.optionKey())).append(" r=").append(String.format(Locale.ROOT, "%.2f", o.meanReward())).append(" n=").append(o.pulls()).append("<br1>");
		}
		sb.append("</body></html>");
		return sb.toString();
	}
	
	/** Builds HTML stats for //phantom learn stats. */
	public static String buildEpisodeLearnStatsHtml()
	{
		final PhantomEpisodeJournal ej = PhantomEpisodeJournal.getInstance();
		final PhantomTacticEvolution te = PhantomTacticEvolution.getInstance();
		final StringBuilder sb = new StringBuilder(2048);
		sb.append("<html><body><title>Phantom Episode Learning</title>");
		sb.append("<center><font color=\"LEVEL\">Phantom Episode Journal &amp; Evolution</font></center><br>");
		sb.append("<table width=290>");
		sb.append("<tr><td>Enabled:</td><td>").append(PhantomConfig.EPISODE_LEARNING_ENABLED).append("</td></tr>");
		sb.append("<tr><td>Recorded / Persisted:</td><td>").append(ej.totalRecorded.get()).append(" / ").append(ej.totalPersisted.get()).append("</td></tr>");
		sb.append("<tr><td>In-Memory / Max:</td><td>").append(ej.recentEpisodeCount()).append(" / ").append(ej.maxJournalSize()).append("</td></tr>");
		sb.append("<tr><td>Rolled Up / Aggregates:</td><td>").append(ej.totalRolledUp.get()).append(" / ").append(ej.aggregateCount()).append("</td></tr>");
		sb.append("<tr><td>Bandit Arms / Decisions:</td><td>").append(te.armCount()).append(" / ").append(te.decisionsMade.get()).append("</td></tr>");
		sb.append("<tr><td>Active Avoidances:</td><td>").append(te.activeAvoidanceCount(System.currentTimeMillis())).append(" (hits=").append(te.avoidanceHits.get()).append(")</td></tr>");
		sb.append("</table><br><font color=\"LEVEL\">Top Learned Options:</font><br1>");
		final List<PhantomTacticEvolution.RankedOption> top = te.topOptions(null, 10);
		if (top.isEmpty())
		{
			sb.append("No episodes recorded yet.<br>");
		}
		else
		{
			for (PhantomTacticEvolution.RankedOption o : top)
			{
				sb.append(escapeHtml(o.dimension())).append(" [").append(escapeHtml(o.archetype())).append(" L").append(o.levelBand()).append("] ").append(escapeHtml(o.optionKey())).append(" reward=").append(String.format(Locale.ROOT, "%.2f", o.meanReward())).append(" n=").append(o.pulls()).append(" death=").append(String.format(Locale.ROOT, "%.0f%%", o.deathRate() * 100.0)).append("<br1>");
			}
		}
		sb.append("</body></html>");
		return sb.toString();
	}
	
	private static String escapeHtml(String s)
	{
		if (s == null)
		{
			return "-";
		}
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
