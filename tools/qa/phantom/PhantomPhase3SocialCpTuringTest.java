import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomPersona;
import org.l2jmobius.gameserver.custom.phantom.PhantomTuringGuard;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager.MemberCandidate;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomConstantPartyManager.Role;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomInteractionHandler;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomInteractionHandler.Decision;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory.RelationshipEntry;
import org.l2jmobius.gameserver.custom.phantom.social.PhantomRelationshipMemory.RelationshipTier;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomCrestFactory;
import org.l2jmobius.gameserver.custom.phantom.visual.PhantomPathHumanizer;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Automated verification suite for Phantom Players Phase 3:
 * RelationshipMemory, InteractionHandler, ConstantPartyManager, CrestFactory, PathHumanizer, TuringGuard, and production invariants.
 */
public final class PhantomPhase3SocialCpTuringTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	
	private static void check(String name, boolean cond)
	{
		if (cond)
		{
			_passed++;
			System.out.println("  [PASS] " + name);
		}
		else
		{
			_failed++;
			System.err.println("  [FAIL] " + name);
		}
	}
	
	private static PhantomPersona personaOfArchetype(PhantomPersona.Archetype wanted)
	{
		for (int id = 1000; id < 20000; id++)
		{
			final PhantomPersona p = PhantomPersona.of(id, "TestChar" + id);
			if (p.archetype() == wanted)
			{
				return p;
			}
		}
		throw new IllegalStateException("Could not find persona for " + wanted);
	}
	
	public static void main(String[] args) throws Exception
	{
		System.out.println("=== Phantom Phase 3: Social, CP, Crests, PathHumanizer & TuringGuard Tests ===");
		
		// 1. PhantomRelationshipMemory: sentiment clamping & tier transitions
		{
			final PhantomRelationshipMemory mem = PhantomRelationshipMemory.getInstance();
			mem.clear();
			check("Relationship default neutral sentiment", Math.abs(mem.getSentiment(1, 2) - 0.50) < 0.001 && (mem.getTier(1, 2) == RelationshipTier.NEUTRAL));
			
			// Raise to ALLY
			mem.recordBuff(1, 2); // 0.58
			mem.recordHeal(1, 2); // 0.68 -> FRIENDLY
			check("Relationship transitions to FRIENDLY after buff+heal", mem.getTier(1, 2) == RelationshipTier.FRIENDLY);
			mem.recordRes(1, 2); // 0.83 -> ALLY
			check("Relationship transitions to ALLY after res", mem.getTier(1, 2) == RelationshipTier.ALLY);
			for (int i = 0; i < 10; i++)
			{
				mem.recordRes(1, 2);
			}
			final RelationshipEntry e = mem.get(1, 2);
			check("Relationship sentiment clamped at 1.0", e.getSentiment() <= 1.0 && e.getSentiment() >= 0.999);
			check("Relationship recent events bounded to 5", e.getRecentEvents().size() == PhantomRelationshipMemory.MAX_RECENT_EVENTS);
			check("Relationship counters accurate", (e.getBuffsReceived() == 1) && (e.getHealsReceived() == 1) && (e.getRessesReceived() == 11));
			
			// Drop to ENEMY
			mem.recordKs(1, 3); // 0.42
			mem.recordPvpAttack(1, 3); // 0.24 -> ENEMY
			check("Relationship transitions to ENEMY after KS+PvP", mem.getTier(1, 3) == RelationshipTier.ENEMY);
			for (int i = 0; i < 5; i++)
			{
				mem.recordPk(1, 3);
			}
			check("Relationship sentiment clamped at 0.0", mem.getSentiment(1, 3) >= 0.0 && mem.getSentiment(1, 3) <= 0.001);
			check("Relationship Russian description non-empty", !mem.describeRelationshipRu(1, 3).isEmpty());
			check("Gear inspection null-safe", "".equals(PhantomRelationshipMemory.inspectPlayerGearSummary(null)));
			
			// Bounded memory cap eviction
			mem.clear();
			mem.setMaxPairs(20);
			for (int i = 1; i <= 35; i++)
			{
				mem.recordChat(100, i);
			}
			check("Relationship memory bounded by cap", mem.pairCount() <= 21);
			mem.setMaxPairs(16384);
			mem.clear();
		}
		
		// 2. PhantomInteractionHandler: decision matrix & human delay bounds
		{
			final PhantomPersona social = personaOfArchetype(PhantomPersona.Archetype.PARTY_SOCIAL);
			final PhantomPersona solo = personaOfArchetype(PhantomPersona.Archetype.SOLO_GRINDER);
			final PhantomPersona pvp = personaOfArchetype(PhantomPersona.Archetype.PVP_HUNTER);
			final PhantomPersona trader = personaOfArchetype(PhantomPersona.Archetype.TRADER_CRAFTER);
			
			check("PARTY_SOCIAL higher party accept chance than SOLO_GRINDER", PhantomInteractionHandler.partyAcceptChance(social, 0.50) > PhantomInteractionHandler.partyAcceptChance(solo, 0.50));
			check("ENEMY party invite always declined as hostile", PhantomInteractionHandler.decidePartyInvite(social, 0.15, 0, false, false, false, 0) == Decision.DECLINE_HOSTILE);
			check("Level gap > 15 declined as DECLINE_LEVEL", PhantomInteractionHandler.decidePartyInvite(social, 0.85, 20, false, false, false, 0) == Decision.DECLINE_LEVEL);
			check("PVP_HUNTER high duel accept at full HP", PhantomInteractionHandler.duelAcceptChance(pvp, 0.50, 0.95, false) >= 80);
			check("Low HP (<70%) declines duel", PhantomInteractionHandler.decideDuelRequest(pvp, 0.90, 0.55, false, false, 0) == Decision.DECLINE_BUSY);
			check("TRADER_CRAFTER higher trade accept than SOLO_GRINDER", PhantomInteractionHandler.tradeAcceptChance(trader, 0.50, false) > PhantomInteractionHandler.tradeAcceptChance(solo, 0.50, false));
			
			boolean allDelaysInRange = true;
			for (int i = 0; i < 100; i++)
			{
				final long d = PhantomInteractionHandler.computeInteractionDelayMs();
				if ((d < 1500) || (d > 4500))
				{
					allDelaysInRange = false;
					break;
				}
			}
			check("Interaction delay strictly in [1500..4500] ms", allDelaysInRange);
		}
		
		// 3. PhantomConstantPartyManager: role classification, composition scoring, MA selection, level brackets
		{
			boolean allClassesMapped = true;
			for (PlayerClass pc : PlayerClass.values())
			{
				if (PhantomConstantPartyManager.classifyRole(pc) == null)
				{
					allClassesMapped = false;
					break;
				}
			}
			check("All 89 PlayerClass values map to a CP Role", allClassesMapped);
			
			final int balancedScore = PhantomConstantPartyManager.scoreComposition(List.of(Role.TANK, Role.HEALER, Role.BUFFER, Role.BARD, Role.DD_ARCHER, Role.DD_MELEE));
			final int unbalancedScore = PhantomConstantPartyManager.scoreComposition(List.of(Role.DD_MELEE, Role.DD_MELEE, Role.DD_MELEE));
			check("Balanced CP scores higher than mono-DD group (" + balancedScore + " > " + unbalancedScore + ")", balancedScore > unbalancedScore);
			
			final List<MemberCandidate> cpMembers = List.of(
				new MemberCandidate(10, 62, PlayerClass.BISHOP),
				new MemberCandidate(11, 65, PlayerClass.HAWKEYE),
				new MemberCandidate(12, 60, PlayerClass.PALADIN),
				new MemberCandidate(13, 64, PlayerClass.PROPHET),
				new MemberCandidate(14, 63, PlayerClass.BLADEDANCER));
			final MemberCandidate ma = PhantomConstantPartyManager.selectMainAssist(cpMembers);
			check("Main Assist selects Tank (Paladin) over higher-level Healer/Archer", (ma != null) && (ma.objectId() == 12));
			
			final List<MemberCandidate> pool = new ArrayList<>();
			for (int i = 0; i < 6; i++)
			{
				pool.add(new MemberCandidate(100 + i, 25 + (i % 3), PlayerClass.values()[i]));
			}
			for (int i = 0; i < 6; i++)
			{
				pool.add(new MemberCandidate(200 + i, 60 + (i % 3), PlayerClass.values()[10 + i]));
			}
			final List<List<MemberCandidate>> groups = PhantomConstantPartyManager.groupByLevelBracket(pool, 9, 4, 9);
			check("Level-bracket grouping splits lvl 25 and lvl 60 into 2 distinct CPs", groups.size() == 2);
		}
		
		// 4. PhantomCrestFactory: valid 16x12 8-bit BMP headers & distinct crests
		{
			final byte[] c1 = PhantomCrestFactory.generateBmp("DarkLegion");
			final byte[] c2 = PhantomCrestFactory.generateBmp("SilverWolves");
			final byte[] c3 = PhantomCrestFactory.generateBmp("IronOrder");
			check("Crest BMP passes structural validation (BM, 16x12, 8-bit, 1270 bytes <= 2176)", PhantomCrestFactory.isValidCrestBmp(c1) && PhantomCrestFactory.isValidCrestBmp(c2) && PhantomCrestFactory.isValidCrestBmp(c3));
			check("Crest BMP header exact fields", (c1[0] == 'B') && (c1[1] == 'M') && (PhantomCrestFactory.readIntLE(c1, 18) == 16) && (PhantomCrestFactory.readIntLE(c1, 22) == 12) && (PhantomCrestFactory.readShortLE(c1, 28) == 8));
			check("Distinct clan names produce distinct crests", !Arrays.equals(c1, c2) && !Arrays.equals(c2, c3));
		}
		
		// 5. PhantomPathHumanizer: curved waypoint bounds & fallback when blocked
		{
			final Location shortLeg = PhantomPathHumanizer.computeCurvedMidpoint(0, 0, 200, 0, -3400, 42);
			final Location longLeg = PhantomPathHumanizer.computeCurvedMidpoint(0, 0, 2500, 0, -3400, 42);
			final Location midLeg = PhantomPathHumanizer.computeCurvedMidpoint(0, 0, 1000, 0, -3400, 42);
			check("Short (<350) and long (>1800) legs return null (no curve)", (shortLeg == null) && (longLeg == null));
			final double lateral = midLeg == null ? -1 : Math.abs(midLeg.getY());
			check("Medium leg (1000) produces lateral offset in [40..130] (" + lateral + ")", (midLeg != null) && (lateral >= 40) && (lateral <= 130));
			final Location blocked = PhantomPathHumanizer.computeValidatedMidpoint(0, 0, -3400, 1000, 0, -3400, 42, (x1, y1, z1, x2, y2, z2) -> false);
			final Location clear = PhantomPathHumanizer.computeValidatedMidpoint(0, 0, -3400, 1000, 0, -3400, 42, (x1, y1, z1, x2, y2, z2) -> true);
			check("Blocked curve gracefully falls back to null; clear curve returns midpoint", (blocked == null) && (clear != null));
		}
		
		// 6. PhantomTuringGuard: chat dedup, sync desync trigger, overstack guard, score bounds
		{
			final PhantomTuringGuard tg = PhantomTuringGuard.getInstance();
			tg.clear();
			final long now = 1_700_000_000_000L;
			check("First chat phrase allowed", tg.allowChatLine("всем привет на споте!", now));
			check("Duplicate chat phrase blocked within window", !tg.allowChatLine("  Всем  привет на споте! ", now + 5_000L));
			check("Same chat phrase allowed after dedup window", tg.allowChatLine("всем привет на споте!", now + 60_000L));
			
			long desyncHit = 0;
			for (int i = 0; i < 12; i++)
			{
				desyncHit = Math.max(desyncHit, tg.recordDecisionAndDesyncMs(now));
			}
			check("Synchronized 50ms bucket triggers desync jitter in [50..350]ms (" + desyncHit + ")", (desyncHit >= 50) && (desyncHit <= 350));
			
			tg.registerSoloTarget(1, 9001, false);
			tg.registerSoloTarget(2, 9001, false);
			check("3rd solo phantom blocked from overstacking same mob", tg.isTargetOverstacked(3, 9001, false));
			check("Party member allowed to assist on same mob", !tg.isTargetOverstacked(3, 9001, true));
			
			final int score = tg.humanLikenessScore();
			check("Composite humanLikenessScore within [0..100] (" + score + ")", (score >= 0) && (score <= 100));
			tg.clear();
		}
		
		// 7. Production invariants check
		{
			final String ini = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/Phantom.ini"));
			final String fakeIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Custom/FakePlayers.ini"));
			final String ratesIni = Files.readString(Path.of("L2J_Mobius_CT_0_Interlude/dist/game/config/Rates.ini"));
			final boolean pDisabled = ini.contains("Enabled = False");
			final boolean zeroAuto = ini.contains("AutoSpawnCount = 0");
			final boolean tmplBrain = ini.contains("ChatBrain = template");
			final boolean emptyKey = ini.lines().anyMatch(l -> l.trim().equals("GrokApiKey =") || l.trim().equals("GrokApiKey="));
			final boolean fakeOff = fakeIni.contains("EnableFakePlayers = False");
			final boolean x1Rate = ratesIni.contains("RateXp = 1");
			check("Production invariants preserved (Phantom=False, AutoSpawn=0, template, empty key, FakePlayers=False, x1)", pDisabled && zeroAuto && tmplBrain && emptyKey && fakeOff && x1Rate);
		}
		
		System.out.println("=== RESULT: " + _passed + " passed, " + _failed + " failed ===");
		if (_failed > 0)
		{
			System.exit(1);
		}
	}
}
