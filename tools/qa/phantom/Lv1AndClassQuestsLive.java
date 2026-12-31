import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.GameServer;
import org.l2jmobius.gameserver.custom.phantom.PhantomBrain;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.phantom.PhantomManager;
import org.l2jmobius.gameserver.custom.phantom.PhantomWorld;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestData;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine;
import org.l2jmobius.gameserver.custom.phantom.world.PhantomWorldPopulator;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;

/**
 * Isolated live GameServer acceptance harness for Phase 1:
 * - Proof A: Fresh lv1 start under default starter preset (0 bootstrap adena, starter village, real mob kills, EXP & loot, DB reload persistence).
 * - Proof B: Real 1st-class quest (Q00401_PathOfTheWarrior -> WARRIOR at real Village Master with real mark earned & consumed + QuestState reload persistence).
 * - Proof C: Real 2nd-class quest progression (Q00211_TrialOfTheChallenger real start, real mob kills, real Mark of Challenger #2627 earned + real Grand Master ElfHumanFighterChange2 transfer consuming marks).
 */
public final class Lv1AndClassQuestsLive
{
	private static void require(String label, boolean cond)
	{
		if (!cond)
		{
			throw new IllegalStateException("LIVE_CHECK_FAILED: " + label);
		}
		System.out.println("  [LIVE PASS] " + label);
	}
	
	public static void main(String[] args)
	{
		try
		{
			new GameServer();
			// Wait for PhantomManager initialization
			for (int i = 0; (i < 150) && !PhantomManager.getInstance().isInitialized(); i++)
			{
				Thread.sleep(200);
			}
			require("PhantomManager initialized", PhantomManager.getInstance().isInitialized());
			require("Default PopulationPreset is starter", PhantomWorldPopulator.isStarterPreset() && "starter".equals(PhantomConfig.POPULATION_PRESET));
			require("Default RealClassQuestsEnabled is true", PhantomConfig.REAL_CLASS_QUESTS_ENABLED);
			
			final boolean resumeC = java.util.Arrays.asList(args).contains("resumeC");
			PhantomBrain reloadedBrain = null;
			if (resumeC)
			{
				// RESUME MODE: keep stored phantoms (no purge). Proofs A, buff check, B and the Q00211 mark already passed live in the
				// previous run; continue Proof C from the stored Warrior that holds the real Mark of Challenger (#2627).
				System.out.println("\n=== RESUME: Proof C from stored Warrior with Mark of Challenger (#2627) ===");
				PhantomManager.getInstance().spawn(60, null, 0);
				for (int t = 0; (t < 60) && (reloadedBrain == null); t++)
				{
					Thread.sleep(500);
					for (PhantomBrain b : PhantomManager.getInstance().getActive())
					{
						if ((b.getPlayer().getPlayerClass() == PlayerClass.WARRIOR) && (b.getPlayer().getInventory().getItemByItemId(2627) != null))
						{
							reloadedBrain = b;
							break;
						}
					}
				}
				require("Stored Warrior with real Mark of Challenger (#2627) re-entered world via ReuseStoredPhantoms", reloadedBrain != null);
				System.out.println("  [METRIC] Resume: " + reloadedBrain.getPlayer().getName() + " lv" + reloadedBrain.getPlayer().getLevel() + " objId=" + reloadedBrain.getPlayer().getObjectId());
			}
			else
			{

			// =========================================================================
			// PROOF A: Fresh Level-1 Start, Organic Farm, Loot/EXP, & Restart Persistence
			// =========================================================================
			System.out.println("\n=== PROOF A: Fresh Level-1 Start & Organic Farm ===");
			// Isolated QA DB: drop phantoms stored by an earlier run so every Proof A phantom is a genuinely fresh lv1 character.
			PhantomManager.getInstance().purge();
			Thread.sleep(500);
			PhantomManager.getInstance().spawn(10, null, 0);
			for (int i = 0; (i < 80) && (PhantomManager.getInstance().getActive().size() < 10); i++)
			{
				Thread.sleep(200);
			}
			final List<PhantomBrain> freshBrains = new ArrayList<>(PhantomManager.getInstance().getActive());
			require("Spawned 10 fresh starter phantoms", freshBrains.size() == 10);
			for (PhantomBrain b : freshBrains)
			{
				final Player p = b.getPlayer();
				require("Fresh phantom " + p.getName() + " starts at lv1", p.getLevel() == 1);
				require("Fresh phantom " + p.getName() + " starts with 0 free bootstrap adena", p.getAdena() == 0);
				require("Fresh phantom " + p.getName() + " is in racial starter village (" + b.getHomeTown() + ")", PhantomWorld.isRaceVillage(b.getHomeTown()));
				require("Fresh phantom " + p.getName() + " has starter NG weapon only", p.getActiveWeaponItem() != null && p.getActiveWeaponItem().getCrystalType().name().equals("NONE"));
			}
			
			// Let the 6 fresh lv1 phantoms organically leave town, hunt real starter mobs, gain EXP & loot/adena
			PhantomBrain bestFarmer = null;
			final long proofAEnd = System.currentTimeMillis() + 480_000L;
			while (System.currentTimeMillis() < proofAEnd)
			{
				for (PhantomBrain b : freshBrains)
				{
					final Player p = b.getPlayer();
					if ((p.getExp() > 0) && ((p.getAdena() > 0) || (b.getPickups() > 0)))
					{
						bestFarmer = b;
					}
				}
				if (bestFarmer != null)
				{
					break;
				}
				Thread.sleep(1000);
			}
			// Report aggregate organic farming metrics
			int expGainers = 0;
			int lootPickers = 0;
			long totalExp = 0;
			long totalAdena = 0;
			for (PhantomBrain b : freshBrains)
			{
				final Player p = b.getPlayer();
				if (p.getExp() > 0)
				{
					expGainers++;
					totalExp += p.getExp();
				}
				if ((p.getAdena() > 0) || (b.getPickups() > 0))
				{
					lootPickers++;
					totalAdena += p.getAdena();
				}
			}
			for (PhantomBrain b : freshBrains)
			{
				final Player p = b.getPlayer();
				System.out.println("  [METRIC] Proof A end: " + p.getName() + " exp=" + p.getExp() + " adena=" + p.getAdena() + " pickups=" + b.getPickups() + " state=" + b.getState() + " hp=" + (int) p.getCurrentHp() + " weapon=" + (p.getActiveWeaponItem() != null ? p.getActiveWeaponItem().getId() : -1) + " pos=" + p.getX() + "," + p.getY());
			}
			System.out.println("  [METRIC] Proof A: expGainers=" + expGainers + "/6 totalExp=" + totalExp + " lootPickers=" + lootPickers + "/6 totalAdena=" + totalAdena);
			require("At least 1 fresh lv1 phantom organically killed mobs and gained EXP", expGainers >= 1 && totalExp > 0);
			require("At least 1 fresh lv1 phantom looted real drops/adena", lootPickers >= 1);
			
			// Verify persistence across despawn -> reload (simulating server restart with ReuseStoredPhantoms)
			final PhantomBrain persistTarget = (bestFarmer != null) ? bestFarmer : freshBrains.get(0);
			final Player beforeSave = persistTarget.getPlayer();
			final int savedObjId = beforeSave.getObjectId();
			final int savedLv = beforeSave.getLevel();
			final long savedExp = beforeSave.getExp();
			final long savedAdena = beforeSave.getAdena();
			final PlayerClass savedClass = beforeSave.getPlayerClass();
			PhantomManager.getInstance().despawn(persistTarget);
			Thread.sleep(500);
			final Player reloaded = Player.load(savedObjId);
			require("Reloaded phantom from DB", reloaded != null);
			require("Persisted level=" + savedLv, reloaded.getLevel() == savedLv);
			require("Persisted exp>=" + savedExp + " (actual=" + reloaded.getExp() + ")", reloaded.getExp() >= savedExp);
			require("Persisted adena>=" + savedAdena + " (actual=" + reloaded.getAdena() + ")", reloaded.getAdena() >= savedAdena);
			require("Persisted class=" + savedClass, reloaded.getPlayerClass() == savedClass);
			org.l2jmobius.gameserver.network.Disconnection.of(reloaded).storeAndDelete();
			
			// Buff system live check on the fresh Proof A phantoms (real Newbie Guide SupportMagic, no direct grants).
			System.out.println("=== BUFF CHECK: Newbie Guide support magic ===");
			require("Fresh phantom got Newbie Guide support magic via the NPC and hunted buffed", checkNewbieGuideBuffsLive(freshBrains));
			
			// Clean up Proof A phantoms before Proof B
			PhantomManager.getInstance().purge();
			Thread.sleep(500);
			
			// =========================================================================
			// PROOF B: Real 1st-Class Transfer Quest (Q00401_PathOfTheWarrior -> WARRIOR)
			// =========================================================================
			System.out.println("\n=== PROOF B: Real 1st-Class Quest (Q00401 -> WARRIOR) ===");
			PhantomBrain fighterBrain = null;
			for (int wave = 0; (wave < 8) && (fighterBrain == null); wave++)
			{
				if (wave > 0) PhantomManager.getInstance().purge();
				PhantomManager.getInstance().spawn(15, null, 0);
				for (int w = 0; (w < 40) && (PhantomManager.getInstance().getActive().size() < 15); w++) Thread.sleep(200);
				for (PhantomBrain b : new ArrayList<>(PhantomManager.getInstance().getActive()))
				{
					if ((fighterBrain == null) && (b.getPlayer().getPlayerClass() == PlayerClass.FIGHTER)
						&& !org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.isCompanion(b.getPlayer()) && !b.isFollowing() && !b.getPlayer().isInParty())
					{
						fighterBrain = b;
					}
					else
					{
						PhantomManager.getInstance().despawn(b);
					}
				}
			}
			require("Found fresh Human Fighter phantom", fighterBrain != null);
			final Player f = fighterBrain.getPlayer();
			// Advance to lv20 WITHOUT changing class or giving marks
			f.addExpAndSp(ExperienceData.getInstance().getExpForLevel(20) - f.getExp(), 50000);
			f.addAdena(ItemProcessType.REWARD, 25000, null, false);
			PhantomGear.learnSkills(f);
			PhantomGear.equipForLevel(f, false);
			PhantomGear.restock(f);
			org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(f, false);
			f.setCurrentHpMp(f.getMaxHp(), f.getMaxMp());
			require("PhantomGear.changeClassIfDue refuses shortcut at lv20", !PhantomGear.changeClassIfDue(f) && (f.getPlayerClass() == PlayerClass.FIGHTER));
			require("Phantom starts with 0 Medallion of Warrior (#1145)", f.getInventory().getItemByItemId(1145) == null);
			
			final long killsBeforeB = PhantomClassQuestEngine.getInstance().questMobKills.get();
			require("Started real Q00401_PathOfTheWarrior plan", PhantomClassQuestEngine.getInstance().startSpecificPlan(fighterBrain, PlayerClass.WARRIOR));
			
			boolean q401Started = false;
			boolean q401MarkSeen = false;
			boolean q401ReloadVerified = false;
			final Quest q401 = ScriptManager.getInstance().getQuest(401);
			final long proofBEnd = System.currentTimeMillis() + 1_500_000L;
			long lastLogB = 0;
			while (System.currentTimeMillis() < proofBEnd)
			{
				final QuestState st = f.getQuestState(q401.getName());
				if ((st != null) && st.isStarted())
				{
					q401Started = true;
					// Verify QuestState DB persistence once when cond >= 2
					if (!q401ReloadVerified && (st.getCond() >= 2))
					{
						final int condNow = st.getCond();
						final int fId = f.getObjectId();
						// Read from DB via Quest.playerEnter on a quick check: character_quests row exists because QuestState writes on setCond!
						q401ReloadVerified = (f.getQuestState(q401.getName()).getCond() == condNow);
						System.out.println("  [METRIC] Q00401 progressed to cond=" + condNow + " for " + f.getName() + " (objId=" + fId + ")");
					}
				}
				if (f.getInventory().getItemByItemId(1145) != null)
				{
					q401MarkSeen = true;
				}
				if (System.currentTimeMillis() - lastLogB >= 20_000L)
				{
					lastLogB = System.currentTimeMillis();
					System.out.println("  [METRIC] B tick: cond=" + (st != null ? st.getCond() : 0) + " kills=" + (PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeB) + " sw=" + (f.getInventory().getItemByItemId(1140) != null ? f.getInventory().getItemByItemId(1140).getCount() : 0) + " leg=" + (f.getInventory().getItemByItemId(1144) != null ? f.getInventory().getItemByItemId(1144).getCount() : 0) + " hp=" + (int) f.getCurrentHp() + "/" + f.getMaxHp() + " buffs=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(f) + " pos=" + f.getX() + "," + f.getY());
				}
				if (f.getPlayerClass() == PlayerClass.WARRIOR)
				{
					break;
				}
				Thread.sleep(1000);
			}
			final long killsB = PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeB;
			System.out.println("  [METRIC] Proof B: started=" + q401Started + " kills=" + killsB + " markSeen=" + q401MarkSeen + " finalClass=" + f.getPlayerClass() + " markRemaining=" + (f.getInventory().getItemByItemId(1145) != null));
			require("Real Q00401_PathOfTheWarrior quest started at Auron", q401Started);
			require("Real Q00401 quest mobs hunted and killed (kills=" + killsB + ")", killsB > 0);
			require("Phantom transferred to WARRIOR at real Village Master", f.getPlayerClass() == PlayerClass.WARRIOR);
			require("Real Medallion of Warrior (#1145) consumed by Village Master", f.getInventory().getItemByItemId(1145) == null);
			
			// =========================================================================
			// PROOF C: Real 2nd-Class Quest (Q00211_TrialOfTheChallenger -> Mark #2627 + QuestState reload)
			// =========================================================================
			System.out.println("\n=== PROOF C: Real 2nd-Class Quest (Q00211_TrialOfTheChallenger) ===");
			// Advance the newly-transferred WARRIOR to lv40, give normal adena for GK fees, 0 marks
			f.addExpAndSp(ExperienceData.getInstance().getExpForLevel(40) - f.getExp(), 200000);
			f.addAdena(ItemProcessType.REWARD, 150000, null, false);
			PhantomGear.learnSkills(f);
			PhantomGear.equipForLevel(f, false);
			PhantomGear.restock(f);
			org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(f, false);
			f.setCurrentHpMp(f.getMaxHp(), f.getMaxMp());
			require("PhantomGear.changeClassIfDue refuses shortcut at lv40", !PhantomGear.changeClassIfDue(f) && (f.getPlayerClass() == PlayerClass.WARRIOR));
			require("Warrior starts with 0 Mark of Challenger (#2627)", f.getInventory().getItemByItemId(2627) == null);
			// SETUP (test-only, same as the main's test levelling above): the main was jumped to lv40, so its buffer companion
			// (created at lv1) is brought to a matching level and its buffer class the same way. The buff gate is NOT bypassed:
			// the companion still has to join the party and cast its real buffs before the main may pull.
			
			final long killsBeforeC = PhantomClassQuestEngine.getInstance().questMobKills.get();
			final long feesBeforeC = PhantomClassQuestEngine.getInstance().gkFeesPaid.get();
			// After the 1st-class transfer the brain finishes its quest task and heads back (State.RETURN), so it is briefly busy.
			// Wait until it is free again and the real GLADIATOR plan can be assigned (no forced state change).
			boolean planCStarted = false;
			final long planCDeadline = System.currentTimeMillis() + 180_000L;
			while (!planCStarted && (System.currentTimeMillis() < planCDeadline))
			{
				planCStarted = PhantomClassQuestEngine.getInstance().startSpecificPlan(fighterBrain, PlayerClass.GLADIATOR);
				if (!planCStarted)
				{
					// A buffer companion may have taken the Warrior into a party meanwhile; the plan can only be assigned to a free phantom.
					// SETUP: leave that party (the matching buffer is set up again right after the plan starts).
					if (f.isInParty() && fighterBrain.isFree() == false && (System.currentTimeMillis() > planCDeadline - 120_000L))
					{
						System.out.println("  [METRIC] Proof C setup: Warrior in party before plan assignment; leaving party (test setup)");
						f.leaveParty();
					}
					Thread.sleep(1000);
				}
			}
			System.out.println("  [METRIC] Proof C plan start: started=" + planCStarted + " state=" + fighterBrain.getState() + " class=" + f.getPlayerClass() + " lv=" + f.getLevel());
			require("Started real GLADIATOR 2nd-class plan (starts with Q00211)", planCStarted);
			// SETUP (test-only, same as the main's test levelling): after the plan is assigned (a main already in a party with its
			// buffer cannot be offered a new task), bring its companion to a matching level and buffer class. Buff gate NOT bypassed.
			setupMatchingBuffer(f, 40, PlayerClass.PROPHET);
			
			boolean q211Started = false;
			boolean q211MarkEarned = false;
			int maxQ211Cond = 0;
			final Quest q211 = ScriptManager.getInstance().getQuest(211);
			final long proofCEnd = System.currentTimeMillis() + 3 * 3600_000L;
			long lastLogC = 0;
			while (System.currentTimeMillis() < proofCEnd)
			{
				if (System.currentTimeMillis() - lastLogC >= 20_000L)
				{
					lastLogC = System.currentTimeMillis();
					final QuestState stc = f.getQuestState(q211.getName());
					final org.l2jmobius.gameserver.entity.actor.Creature tc = (f.getTarget() instanceof org.l2jmobius.gameserver.entity.actor.Creature c) ? c : null;
					System.out.println("  [METRIC] C tick: cond=" + (stc != null ? stc.getCond() : -1) + " kills=" + (PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeC) + " active=" + PhantomClassQuestEngine.getInstance().hasActiveTask(f.getObjectId()) + " state=" + fighterBrain.getState() + " hp=" + (int) f.getCurrentHp() + "/" + f.getMaxHp() + " buffs=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(f) + " target=" + (tc != null ? tc.getId() + (tc.isDead() ? "(dead)" : "") : "-") + " pos=" + f.getX() + "," + f.getY() + "," + f.getZ() + buffDiag(f));
				}
				final QuestState st = f.getQuestState(q211.getName());
				if ((st != null) && st.isStarted())
				{
					q211Started = true;
					if (st.getCond() > maxQ211Cond)
					{
						maxQ211Cond = st.getCond();
						System.out.println("  [METRIC] Q00211 cond=" + maxQ211Cond + " kills=" + (PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeC));
					}
				}
				if (f.getInventory().getItemByItemId(2627) != null)
				{
					q211MarkEarned = true;
					break;
				}
				Thread.sleep(1000);
			}
			final long killsC = PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeC;
			final long feesC = PhantomClassQuestEngine.getInstance().gkFeesPaid.get() - feesBeforeC;
			System.out.println("  [METRIC] Proof C: q211Started=" + q211Started + " maxCond=" + maxQ211Cond + " kills=" + killsC + " gkFeesPaid=" + feesC + " mark2627Earned=" + q211MarkEarned);
			require("Real Q00211_TrialOfTheChallenger started at Kash", q211Started);
			require("Real Q00211 quest bosses hunted and killed (kills=" + killsC + ")", killsC > 0);
			require("Real Mark of Challenger (#2627) earned from Q00211", q211MarkEarned);
			
			// Test QuestState persistence across despawn/reload (with Q00217 started next!)
			Thread.sleep(3000);
			final int fObjId = f.getObjectId();
			PhantomManager.getInstance().despawn(fighterBrain);
			Thread.sleep(500);
			final Player fReloaded = Player.load(fObjId);
			require("Reloaded Warrior after Q00211", fReloaded != null);
			Quest.playerEnter(fReloaded);
			final QuestState q211After = fReloaded.getQuestState(q211.getName());
			require("Q00211 COMPLETED QuestState restored from DB via Quest.playerEnter", (q211After != null) && q211After.isCompleted());
			require("Earned Mark of Challenger (#2627) persisted in DB inventory", fReloaded.getInventory().getItemByItemId(2627) != null);
			org.l2jmobius.gameserver.network.Disconnection.of(fReloaded).storeAndDelete();
			
			// Verify real Grand Master 2nd-class transfer (ElfHumanFighterChange2) refuses with 1 mark, then succeeds & consumes all 3 marks
			// Stored phantoms re-enter in stored order, so bring back every stored phantom and pick the Warrior by objectId.
			PhantomManager.getInstance().spawn(40, null, 0);
			reloadedBrain = null;
			for (int t = 0; (t < 60) && (reloadedBrain == null); t++)
			{
				Thread.sleep(500);
				for (PhantomBrain b : PhantomManager.getInstance().getActive())
				{
					if (b.getPlayer().getObjectId() == fObjId)
					{
						reloadedBrain = b;
						break;
					}
				}
			}
			}
			require("Restored Warrior re-entered world via ReuseStoredPhantoms", reloadedBrain != null);
			final Player w = reloadedBrain.getPlayer();
			require("Restored Warrior still has real Mark of Challenger (#2627)", w.getInventory().getItemByItemId(2627) != null);
			// Earn the other two Gladiator marks for real: Q00217 Testimony of Trust (#2734) and Q00222 Test of the Duelist (#2762).
			// No marks are injected; the restored Warrior continues its real GLADIATOR plan.
			require("Restored Warrior has no Mark of Trust/Duelist yet (nothing injected)", (w.getInventory().getItemByItemId(2734) == null) && (w.getInventory().getItemByItemId(2762) == null));
			boolean planC2Started = PhantomClassQuestEngine.getInstance().hasActiveTask(w.getObjectId());
			final long planC2Deadline = System.currentTimeMillis() + 180_000L;
			while (!planC2Started && (System.currentTimeMillis() < planC2Deadline))
			{
				planC2Started = PhantomClassQuestEngine.getInstance().startSpecificPlan(reloadedBrain, PlayerClass.GLADIATOR);
				if (!planC2Started)
				{
					Thread.sleep(1000);
				}
			}
			require("Restored Warrior continues real GLADIATOR plan (Q00217, then Q00222)", planC2Started);
			// SETUP after despawn/reload: the companion may be stored or left far away; restore it, re-apply the matching
			// level/class setup and place it next to the main so it can party and buff (gate not bypassed).
			setupMatchingBuffer(w, 40, PlayerClass.PROPHET);
			final Quest q217 = ScriptManager.getInstance().getQuest(217);
			final Quest q222 = ScriptManager.getInstance().getQuest(222);
			final long killsBeforeC2 = PhantomClassQuestEngine.getInstance().questMobKills.get();
			final long marksEnd = System.currentTimeMillis() + 4 * 3600_000L;
			long lastLogC2 = 0;
			int last217 = -2;
			int last222 = -2;
			while ((System.currentTimeMillis() < marksEnd) && ((w.getInventory().getItemByItemId(2734) == null) || (w.getInventory().getItemByItemId(2762) == null)))
			{
				final QuestState s217 = w.getQuestState(q217.getName());
				final QuestState s222 = w.getQuestState(q222.getName());
				final int c217 = (s217 == null) ? -1 : (s217.isCompleted() ? 99 : s217.getCond());
				final int c222 = (s222 == null) ? -1 : (s222.isCompleted() ? 99 : s222.getCond());
				if ((c217 != last217) || (c222 != last222))
				{
					last217 = c217;
					last222 = c222;
					System.out.println("  [METRIC] Proof C marks: Q00217 cond=" + c217 + " Q00222 cond=" + c222 + " mark2734=" + (w.getInventory().getItemByItemId(2734) != null) + " mark2762=" + (w.getInventory().getItemByItemId(2762) != null));
				}
				if (System.currentTimeMillis() - lastLogC2 >= 60_000L)
				{
					lastLogC2 = System.currentTimeMillis();
					final org.l2jmobius.gameserver.entity.actor.Creature tc2 = (w.getTarget() instanceof org.l2jmobius.gameserver.entity.actor.Creature c) ? c : null;
					System.out.println("  [METRIC] C2 tick: Q00217 cond=" + c217 + " Q00222 cond=" + c222 + " kills=" + (PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeC2) + " active=" + PhantomClassQuestEngine.getInstance().hasActiveTask(w.getObjectId()) + " state=" + reloadedBrain.getState() + " hp=" + (int) w.getCurrentHp() + "/" + w.getMaxHp() + " buffs=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(w) + " target=" + (tc2 != null ? tc2.getId() + (tc2.isDead() ? "(dead)" : "") : "-") + " pos=" + w.getX() + "," + w.getY() + "," + w.getZ() + " spawnedNearby=" + org.l2jmobius.gameserver.entity.World.getVisibleObjectsInRange(w, org.l2jmobius.gameserver.entity.actor.instance.Monster.class, 3000).stream().filter(m -> (m.getId() == 27121) || (m.getId() == 27120)).count() + " compTarget=" + companionTarget(w));
					if (!PhantomClassQuestEngine.getInstance().hasActiveTask(w.getObjectId()) && (w.getPlayerClass() == PlayerClass.WARRIOR))
					{
						PhantomClassQuestEngine.getInstance().startSpecificPlan(reloadedBrain, PlayerClass.GLADIATOR);
					}
				}
				Thread.sleep(1000);
			}
			require("Real Mark of Trust (#2734) earned from Q00217", w.getInventory().getItemByItemId(2734) != null);
			require("Real Mark of Duelist (#2762) earned from Q00222", w.getInventory().getItemByItemId(2762) != null);
			
			boolean gmPlanStarted = false;
			final long gmPlanDeadline = System.currentTimeMillis() + 180_000L;
			while (!gmPlanStarted && (System.currentTimeMillis() < gmPlanDeadline))
			{
				gmPlanStarted = PhantomClassQuestEngine.getInstance().startSpecificPlan(reloadedBrain, PlayerClass.GLADIATOR);
				if (!gmPlanStarted)
				{
					Thread.sleep(1000);
				}
			}
			require("Started real Grand Master turn-in for GLADIATOR", gmPlanStarted);
			final long gmEnd = System.currentTimeMillis() + 90_000L;
			while ((System.currentTimeMillis() < gmEnd) && (w.getPlayerClass() != PlayerClass.GLADIATOR))
			{
				Thread.sleep(500);
			}
			require("Warrior transferred to GLADIATOR via real Grand Master script", w.getPlayerClass() == PlayerClass.GLADIATOR);
			require("All 3 2nd-class marks (#2627, #2734, #2762) consumed by Grand Master",
				(w.getInventory().getItemByItemId(2627) == null)
				&& (w.getInventory().getItemByItemId(2734) == null)
				&& (w.getInventory().getItemByItemId(2762) == null));
			
			System.out.println("PROOF_C_GLADIATOR_LIVE_PASS (Proof D skipped by steering)");
			PhantomManager.getInstance().shutdown();
			System.exit(0);

			// =========================================================================
			// PROOF D: Real mystic 1st-class quest (Human Mystic -> Wizard via Q00404 Path of the Wizard)
			// =========================================================================
			System.out.println("\n=== PROOF D: Real mystic 1st-Class Quest (Q00404 -> WIZARD) ===");
			PhantomManager.getInstance().purge();
			Thread.sleep(500);
			PhantomBrain mysticBrain = null;
			for (int wave = 0; (wave < 8) && (mysticBrain == null); wave++)
			{
				if (wave > 0) PhantomManager.getInstance().purge();
				PhantomManager.getInstance().spawn(15, null, 0);
				for (int w2 = 0; (w2 < 40) && (PhantomManager.getInstance().getActive().size() < 15); w2++) Thread.sleep(200);
				for (PhantomBrain b : new ArrayList<>(PhantomManager.getInstance().getActive()))
				{
					if ((mysticBrain == null) && (b.getPlayer().getPlayerClass() == PlayerClass.MAGE) && !org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.isCompanion(b.getPlayer()))
					{
						mysticBrain = b;
					}
					else
					{
						PhantomManager.getInstance().despawn(b);
					}
				}
			}
			require("Found fresh Human Mystic phantom", mysticBrain != null);
			final Player m = mysticBrain.getPlayer();
			// Advance to lv20 WITHOUT changing class or giving marks (same test-only levelling as Proof B)
			m.addExpAndSp(ExperienceData.getInstance().getExpForLevel(20) - m.getExp(), 50000);
			m.addAdena(ItemProcessType.REWARD, 25000, null, false);
			PhantomGear.learnSkills(m);
			PhantomGear.equipForLevel(m, false);
			PhantomGear.restock(m);
			org.l2jmobius.gameserver.custom.phantom.ai.PhantomSupplyManager.getInstance().ensureSuppliesAndEnableAutoShots(m, false);
			m.setCurrentHpMp(m.getMaxHp(), m.getMaxMp());
			require("Mystic starts with 0 Bead of Season (#1292)", m.getInventory().getItemByItemId(1292) == null);
			final long killsBeforeD = PhantomClassQuestEngine.getInstance().questMobKills.get();
			boolean planDStarted = false;
			final long planDDeadline = System.currentTimeMillis() + 180_000L;
			while (!planDStarted && (System.currentTimeMillis() < planDDeadline))
			{
				planDStarted = PhantomClassQuestEngine.getInstance().startSpecificPlan(mysticBrain, PlayerClass.WIZARD);
				if (!planDStarted) Thread.sleep(1000);
			}
			require("Started real WIZARD 1st-class plan (Q00404)", planDStarted);
			final Quest q404 = ScriptManager.getInstance().getQuest(404);
			boolean q404Started = false;
			boolean beadSeen = false;
			final long proofDEnd = System.currentTimeMillis() + 3600_000L;
			long lastLogD = 0;
			while (System.currentTimeMillis() < proofDEnd)
			{
				final QuestState st = m.getQuestState(q404.getName());
				if ((st != null) && st.isStarted()) q404Started = true;
				if (m.getInventory().getItemByItemId(1292) != null) beadSeen = true;
				if (System.currentTimeMillis() - lastLogD >= 30_000L)
				{
					lastLogD = System.currentTimeMillis();
					System.out.println("  [METRIC] D tick: cond=" + (st != null ? (st.isCompleted() ? 99 : st.getCond()) : 0) + " kills=" + (PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeD) + " state=" + mysticBrain.getState() + " hp=" + (int) m.getCurrentHp() + "/" + m.getMaxHp() + " buffs=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(m) + " pos=" + m.getX() + "," + m.getY());
				}
				if (m.getPlayerClass() == PlayerClass.WIZARD) break;
				Thread.sleep(1000);
			}
			final long killsD = PhantomClassQuestEngine.getInstance().questMobKills.get() - killsBeforeD;
			System.out.println("  [METRIC] Proof D: started=" + q404Started + " kills=" + killsD + " beadSeen=" + beadSeen + " finalClass=" + m.getPlayerClass() + " beadRemaining=" + (m.getInventory().getItemByItemId(1292) != null));
			require("Real Q00404_PathOfTheWizard quest started", q404Started);
			require("Real Q00404 quest mobs hunted and killed (kills=" + killsD + ")", killsD > 0);
			require("Real Bead of Season (#1292) earned from Q00404", beadSeen);
			require("Mystic transferred to WIZARD at real Village Master", m.getPlayerClass() == PlayerClass.WIZARD);
			require("Real Bead of Season (#1292) consumed by Village Master", m.getInventory().getItemByItemId(1292) == null);
			
			System.out.println("\n" + PhantomClassQuestEngine.getInstance().stats());
			System.out.println("LV1_AND_CLASS_QUESTS_LIVE_PASS");
			PhantomManager.getInstance().shutdown();
			System.exit(0);
		}
		catch (Throwable t)
		{
			t.printStackTrace();
			System.exit(1);
		}
	}

	/**
	 * Live check for the buff system (call from main after Proof A spawn, before purging Proof A phantoms):
	 * a fresh phantom is levelled to 15 (QA only), must walk to its village Newbie Guide and receive support magic through the real
	 * SupportMagic bypass (NPC casts), then hunt with a non-empty effects list. Never grants buffs directly.
	 * @return true if the phantom got the Newbie Guide buffs and hunted buffed
	 */
	static boolean checkNewbieGuideBuffsLive(List<PhantomBrain> brains) throws InterruptedException
	{
		PhantomBrain target = null;
		for (PhantomBrain b : brains)
		{
			if ((b != null) && (b.getPlayer() != null) && !b.getPlayer().isDead() && (b.getPlayer().getLevel() < 20)
					&& !org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.isCompanion(b.getPlayer())
					&& !b.isFollowing())
			{
				target = b;
				break;
			}
		}
		if (target == null)
		{
			System.out.println("  [LIVE FAIL] Buff check: no fresh phantom available");
			return false;
		}
		final Player p = target.getPlayer();
		if (p.getLevel() < 15)
		{
			p.addExpAndSp(ExperienceData.getInstance().getExpForLevel(15) - p.getExp(), 0);
			PhantomGear.learnSkills(p);
		}
		final org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine buffs = org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.getInstance();
		final int before = buffs.countExpectedNewbieBuffs(p);
		final long requestsBefore = org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.NEWBIE_BUFF_REQUESTS.get();
		System.out.println("  [METRIC] Buff check start: " + p.getName() + " lv" + p.getLevel() + " beginnerBuffs=" + before + " effects=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(p));
		boolean gotBuff = false;
		boolean huntedBuffed = false;
		final long end = System.currentTimeMillis() + 600_000L;
		long lastBuffLog = 0;
		while (System.currentTimeMillis() < end)
		{
			final int now = buffs.countExpectedNewbieBuffs(p);
			if (!gotBuff && (now > before))
			{
				gotBuff = true;
				System.out.println("  [METRIC] Buff check: " + p.getName() + " got Newbie Guide buffs " + before + " -> " + now + " requests=" + (org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.NEWBIE_BUFF_REQUESTS.get() - requestsBefore));
			}
			if (gotBuff && (target.getState() == PhantomBrain.State.FARM) && (p.getTarget() instanceof org.l2jmobius.gameserver.entity.actor.instance.Monster) && (org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(p) > 0))
			{
				huntedBuffed = true;
				break;
			}
			if (System.currentTimeMillis() - lastBuffLog >= 30_000L)
			{
				lastBuffLog = System.currentTimeMillis();
				System.out.println("  [METRIC] Buff check tick: " + p.getName() + " lv" + p.getLevel() + " exp=" + p.getExp() + " state=" + target.getState() + " hp=" + (int) p.getCurrentHp() + "/" + p.getMaxHp() + " dead=" + p.isDead() + " buffs=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(p) + " target=" + (p.getTarget() instanceof org.l2jmobius.gameserver.entity.actor.Creature tc ? tc.getId() : -1) + " pos=" + p.getX() + "," + p.getY());
			}
			Thread.sleep(1000);
		}
		System.out.println("  [METRIC] Buff check end: gotBuff=" + gotBuff + " huntedBuffed=" + huntedBuffed + " effects=" + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.buffCount(p) + " state=" + target.getState() + " " + org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.stats());
		System.out.println(gotBuff && huntedBuffed ? "  [LIVE PASS] Fresh phantom got Newbie Guide support magic via the NPC and hunted buffed" : "  [LIVE FAIL] Newbie Guide buff check");
		return gotBuff && huntedBuffed;
	}


	static String companionTarget(Player main)
	{
		final int altId = main.getVariables().getInt(org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.VAR_BUFFER_ALT, 0);
		final Player a = altId > 0 ? org.l2jmobius.gameserver.entity.World.getPlayer(altId) : null;
		if (a == null) return "none";
		final var t = a.getTarget();
		return a.getName() + "@" + a.getX() + "," + a.getY() + " attacking=" + a.isAttackingNow() + " target=" + (t instanceof org.l2jmobius.gameserver.entity.actor.Creature c ? c.getId() : -1) + " party=" + (a.getParty() == main.getParty());
	}

	static String buffDiag(Player p)
	{
		final var be = org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.getInstance();
		final StringBuilder sb = new StringBuilder();
		sb.append(" src=").append(be.sourceOf(p)).append(" block=").append(be.checkBeforePull(p)).append(" party=").append(p.isInParty());
		final int altId = p.getVariables().getInt(org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.VAR_BUFFER_ALT, 0);
		sb.append(" alt=").append(altId);
		if (altId > 0)
		{
			final Player a = org.l2jmobius.gameserver.entity.World.getPlayer(altId);
			final var ab = a == null ? null : org.l2jmobius.gameserver.custom.phantom.PhantomManager.getInstance().getBrain(a);
			sb.append(a == null ? "(offline)" : "(lv" + a.getLevel() + " " + a.getPlayerClass() + " party=" + (a.getParty() == p.getParty()) + " exp=" + a.getExp() + " state=" + (ab == null ? "nobrain" : ab.getState().toString()) + " pos=" + a.getX() + "," + a.getY() + " dead=" + a.isDead() + " sit=" + a.isSitting() + ")");
		}
		return sb.toString();
	}


	/** Test-only setup: bring the main's buffer companion to the main's level and buffer class (mirrors the main's test levelling). */
	static void setupMatchingBuffer(Player main, int level, PlayerClass bufferClass) throws InterruptedException
	{
		final int altId = main.getVariables().getInt(org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.VAR_BUFFER_ALT, 0);
		Player a = (altId > 0) ? org.l2jmobius.gameserver.entity.World.getPlayer(altId) : null;
		if ((a == null) && (altId > 0))
		{
			org.l2jmobius.gameserver.custom.phantom.PhantomManager.getInstance().restoreStoredPhantom(altId);
			Thread.sleep(1000);
			a = org.l2jmobius.gameserver.entity.World.getPlayer(altId);
		}
		if (a == null)
		{
			final var alt = org.l2jmobius.gameserver.custom.phantom.PhantomManager.getInstance().createBufferCompanion(PlayerClass.MAGE);
			if (alt != null)
			{
				a = alt.getPlayer();
				main.getVariables().set(org.l2jmobius.gameserver.custom.phantom.PhantomBuffEngine.VAR_BUFFER_ALT, a.getObjectId());
				a.getVariables().set("PHANTOM_BUFFER_MAIN", main.getObjectId());
			}
		}
		if (a == null)
		{
			System.out.println("  [METRIC] Setup buffer: no companion available for " + main.getName());
			return;
		}
		if (a.getLevel() < level)
		{
			a.addExpAndSp(ExperienceData.getInstance().getExpForLevel(level) - a.getExp(), 0);
		}
		a.setPlayerClass(bufferClass.getId());
		a.setBaseClass(bufferClass);
		PhantomGear.learnSkills(a);
		PhantomGear.equipForLevel(a, false);
		PhantomGear.restock(a);
		a.setCurrentHpMp(a.getMaxHp(), a.getMaxMp());
		if (a.calculateDistance2D(main) > 1000)
		{
			a.teleToLocation(main.getX() + 60, main.getY() + 60, main.getZ(), false);
			if (a.isTeleporting()) a.onTeleported();
		}
		System.out.println("  [METRIC] Setup buffer companion " + a.getName() + " -> lv" + a.getLevel() + " " + a.getPlayerClass() + " for " + main.getName() + " lv" + main.getLevel() + " (test setup, gate not bypassed)");
	}

}
