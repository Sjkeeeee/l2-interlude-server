package qa.stage16;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.NpcConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ChampionMonstersConfig;
import org.l2jmobius.gameserver.config.custom.FakePlayersConfig;
import org.l2jmobius.gameserver.config.custom.PremiumSystemConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStageConfig;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.AdminData;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.npc.DropType;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.holders.npc.DropGroupHolder;
import org.l2jmobius.gameserver.entity.actor.holders.npc.DropHolder;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.instance.RaidBoss;
import org.l2jmobius.gameserver.entity.actor.instance.Servitor;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.actor.templates.PlayerTemplate;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.type.CrystalType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.holders.ItemHolder;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.IdManager;
import org.l2jmobius.gameserver.mechanics.events.EventDispatcher;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.npc.attackable.OnAttackableKill;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.script.State;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.stats.Formulas;
import org.l2jmobius.gameserver.taskmanagers.GameTimeTaskManager;
import org.l2jmobius.gameserver.taskmanagers.ItemsAutoDestroyTaskManager;
import org.l2jmobius.gameserver.util.MathUtil;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Stage 16.1 Automated Verification Harness (MT16-001 .. MT16-011).
 *
 * Covers the 5 separated contracts:
 *  1. Drop/spoil generation (NpcTemplate.calculateDrops / calculateGroupDrops / calculateUngroupedDrops / ServerStage.filterDrops)
 *  2. Reward eligibility (Attackable.calculateRewards: contributor vs last-hit, party vs solo, pet/summon owner credit, ALT_PARTY_RANGE)
 *  3. Physical delivery & pickup (Npc.dropItem / Item.dropMe / DropProtection / Player.doPickupItem / ItemsAutoDestroyTaskManager)
 *  4. Spoil / seed state lifecycle (Spoil / Sweeper / takeSweep / takeHarvest / onSpawn reset)
 *  5. Level-difference independent expected-value tables (Normal vs Raid shift 3 vs Spoil) & Quest independence
 */
public class Stage16DropsAndSpoilTest
{
	private static int _passed = 0;
	private static int _failed = 0;
	private static int _nextObjId = 269_900_000;
	private static final long START_NS = System.nanoTime();
	
	private static double monoMs()
	{
		return (System.nanoTime() - START_NS) / 1_000_000.0;
	}
	
	private static void check(String id, boolean cond, String detail)
	{
		final String stamp = String.format("t=%.2fms", monoMs());
		if (cond)
		{
			_passed++;
			System.out.println("[PASS] " + id + " (" + stamp + ") :: " + detail);
		}
		else
		{
			_failed++;
			System.out.println("[FAIL] " + id + " (" + stamp + ") :: " + detail);
		}
	}
	
	private static boolean near(double actual, double expected, double eps)
	{
		return Math.abs(actual - expected) <= eps;
	}
	
	private static Player makePlayer(String name, PlayerClass pClass, int level, int x, int y, int z) throws Exception
	{
		final PlayerTemplate pt = PlayerTemplateData.getInstance().getTemplate(pClass);
		final Constructor<Player> ctor = Player.class.getDeclaredConstructor(int.class, PlayerTemplate.class, String.class, PlayerAppearance.class);
		ctor.setAccessible(true);
		final Player p = ctor.newInstance(++_nextObjId, pt, "acc_" + name, new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false));
		final Field nameField = WorldObject.class.getDeclaredField("_name");
		nameField.setAccessible(true);
		nameField.set(p, name);
		final Field accessField = Player.class.getDeclaredField("_accessLevel");
		accessField.setAccessible(true);
		accessField.set(p, AdminData.getInstance().getAccessLevel(0));
		final Field onlineField = Player.class.getDeclaredField("_isOnline");
		onlineField.setAccessible(true);
		onlineField.set(p, true);
		p.getStat().setLevel((byte) level);
		p.setCurrentHp(p.getMaxHp());
		p.setCurrentMp(p.getMaxMp());
		p.setXYZInvisible(x, y, z);
		p.spawnMe(x, y, z);
		return p;
	}
	
	private static NpcTemplate makeNpcTemplate(int npcId, String type, String name, int level)
	{
		final StatSet set = new StatSet();
		set.set("id", npcId);
		set.set("type", type);
		set.set("name", name);
		set.set("level", level);
		set.set("baseHpMax", 10000.0f);
		set.set("baseMpMax", 1000.0f);
		set.set("baseHpReg", 5.0f);
		set.set("baseMpReg", 3.0f);
		set.set("basePAtk", 100.0f);
		set.set("baseMAtk", 50.0f);
		set.set("basePDef", 100.0f);
		set.set("baseMDef", 100.0f);
		set.set("basePAtkSpd", 253);
		set.set("baseMAtkSpd", 333);
		set.set("baseWalkSpd", 50.0);
		set.set("baseRunSpd", 120.0);
		set.set("baseSTR", 40);
		set.set("baseINT", 21);
		set.set("baseDEX", 30);
		set.set("baseWIT", 20);
		set.set("baseCON", 43);
		set.set("baseMEN", 20);
		set.set("radius", 12.0);
		set.set("height", 24.0);
		final NpcTemplate tpl = new NpcTemplate(set);
		tpl.setSkills(Collections.emptyMap());
		tpl.setParameters(StatSet.EMPTY_STATSET);
		try
		{
			final Field f = NpcTemplate.class.getDeclaredField("_aiSkillLists");
			f.setAccessible(true);
			f.set(tpl, Collections.emptyMap());
		}
		catch (Exception ignored)
		{
		}
		return tpl;
	}
	
	private static Monster spawnMonster(NpcTemplate tpl, int x, int y, int z) throws Exception
	{
		final Monster m = new Monster(tpl);
		final Spawn sp = new Spawn(tpl);
		sp.setXYZ(x, y, z);
		m.setSpawn(sp);
		m.setCurrentHp(m.getMaxHp());
		m.setCurrentMp(m.getMaxMp());
		m.setXYZInvisible(x, y, z);
		m.spawnMe(x, y, z);
		return m;
	}
	
	private static RaidBoss spawnRaidBoss(NpcTemplate tpl, int x, int y, int z) throws Exception
	{
		final RaidBoss r = new RaidBoss(tpl);
		final Spawn sp = new Spawn(tpl);
		sp.setXYZ(x, y, z);
		r.setSpawn(sp);
		r.setCurrentHp(r.getMaxHp());
		r.setCurrentMp(r.getMaxMp());
		r.setXYZInvisible(x, y, z);
		r.spawnMe(x, y, z);
		return r;
	}
	
	private static Servitor spawnServitor(Player owner, int level, int x, int y, int z) throws Exception
	{
		final NpcTemplate tpl = makeNpcTemplate(99099, "Servitor", "TestServitor", level);
		final Servitor s = new Servitor(tpl, owner);
		s.setLifeTime(300_000);
		s.setLifeTimeRemaining(300_000);
		s.setCurrentHp(s.getMaxHp());
		s.setCurrentMp(s.getMaxMp());
		s.setXYZInvisible(x, y, z);
		s.spawnMe(x, y, z);
		return s;
	}
	
	private static void invokeCalculateRewards(Attackable mob, Creature lastAttacker) throws Exception
	{
		final Method m = Attackable.class.getDeclaredMethod("calculateRewards", Creature.class);
		m.setAccessible(true);
		m.invoke(mob, lastAttacker);
	}
	
	private static List<Item> findNearbyGroundItems(WorldObject center, int radius, int itemId)
	{
		final List<Item> result = new ArrayList<>();
		World.forEachVisibleObjectInRange(center, Item.class, radius, it ->
		{
			if ((it.getId() == itemId) && it.isSpawned())
			{
				result.add(it);
			}
		});
		return result;
	}
	
	private static int findItemByGrade(CrystalType grade)
	{
		for (int id = 1; id < 9500; id++)
		{
			final ItemTemplate tpl = ItemData.getInstance().getTemplate(id);
			if ((tpl != null) && (tpl.getCrystalType() == grade) && !tpl.isQuestItem())
			{
				return id;
			}
		}
		return -1;
	}
	
	private static Party createParty(PartyDistributionType type, Player leader, Player... others) throws Exception
	{
		final Party party = new Party(leader, type);
		leader.setParty(party);
		final Field membersField = Party.class.getDeclaredField("_members");
		membersField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final List<Player> members = (List<Player>) membersField.get(party);
		for (Player p : others)
		{
			members.add(p);
			p.setParty(party);
		}
		return party;
	}
	
	private static double expectedLevelGapChance(int victimLevel, int killerLevel, boolean raid)
	{
		int diff = victimLevel - killerLevel;
		if (raid && (diff < 0))
		{
			diff -= 3;
		}
		if (diff >= -5)
		{
			return 100.0;
		}
		if (diff <= -10)
		{
			return 10.0;
		}
		// Linear interpolation on [-10, -5] -> [10.0, 100.0]
		return 10.0 + ((diff - (-10)) * 90.0 / 5.0);
	}
	
	// =========================================================================
	// MT16-001 (P0): Separation of normal drop, raid drop, quest drop, and spoil
	// =========================================================================
	private static void testMT16_001_FourRewardPipelines() throws Exception
	{
		// 1. Verify Rates.ini x1 baseline and distinct rate knobs
		final boolean ratesX1 = near(RatesConfig.RATE_DEATH_DROP_CHANCE_MULTIPLIER, 1.0, 1e-9)
			&& near(RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER, 1.0, 1e-9)
			&& near(RatesConfig.RATE_RAID_DROP_CHANCE_MULTIPLIER, 1.0, 1e-9)
			&& near(RatesConfig.RATE_RAID_DROP_AMOUNT_MULTIPLIER, 1.0, 1e-9)
			&& near(RatesConfig.RATE_SPOIL_DROP_CHANCE_MULTIPLIER, 1.0, 1e-9)
			&& near(RatesConfig.RATE_SPOIL_DROP_AMOUNT_MULTIPLIER, 1.0, 1e-9)
			&& near(RatesConfig.QUEST_ITEM_DROP_AMOUNT_MULTIPLIER, 1.0, 1e-9)
			&& (RatesConfig.DROP_MAX_OCCURRENCES_NORMAL == 2)
			&& (RatesConfig.DROP_MAX_OCCURRENCES_RAIDBOSS == 7);
		check("MT16-001.rates_x1_separation", ratesX1,
			String.format("death=%.1f/%.1f, raid=%.1f/%.1f, spoil=%.1f/%.1f, quest=%.1f, maxOcc=%d/%d",
				RatesConfig.RATE_DEATH_DROP_CHANCE_MULTIPLIER, RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER,
				RatesConfig.RATE_RAID_DROP_CHANCE_MULTIPLIER, RatesConfig.RATE_RAID_DROP_AMOUNT_MULTIPLIER,
				RatesConfig.RATE_SPOIL_DROP_CHANCE_MULTIPLIER, RatesConfig.RATE_SPOIL_DROP_AMOUNT_MULTIPLIER,
				RatesConfig.QUEST_ITEM_DROP_AMOUNT_MULTIPLIER, RatesConfig.DROP_MAX_OCCURRENCES_NORMAL, RatesConfig.DROP_MAX_OCCURRENCES_RAIDBOSS));
		
		// 2. Four distinct item IDs: normal=1864 (Stem), raid=1865 (Varnish), spoil=1866 (Suede), quest=1867 (Animal Skin)
		final int ITEM_NORMAL = 1864;
		final int ITEM_RAID = 1865;
		final int ITEM_SPOIL = 1866;
		final int ITEM_QUEST = 1867;
		
		final Player killer = makePlayer("Killer001", PlayerClass.FIGHTER, 30, 10000, 10000, 0);
		
		final NpcTemplate normalTpl = makeNpcTemplate(99001, "Monster", "NormalMob001", 30);
		normalTpl.addDrop(new DropHolder(DropType.DROP, ITEM_NORMAL, 2, 2, 100.0));
		normalTpl.addDrop(new DropHolder(DropType.DROP, 57, 100, 100, 100.0));
		normalTpl.addSpoil(new DropHolder(DropType.SPOIL, ITEM_SPOIL, 3, 3, 100.0));
		final Monster mob = spawnMonster(normalTpl, 10050, 10000, 0);
		
		final NpcTemplate raidTpl = makeNpcTemplate(99002, "RaidBoss", "RaidMob001", 30);
		raidTpl.addDrop(new DropHolder(DropType.DROP, ITEM_RAID, 4, 4, 100.0));
		final RaidBoss raid = spawnRaidBoss(raidTpl, 10100, 10000, 0);
		
		final List<ItemHolder> normalDrops = normalTpl.calculateDrops(DropType.DROP, mob, killer);
		final List<ItemHolder> spoilDrops = normalTpl.calculateDrops(DropType.SPOIL, mob, killer);
		final List<ItemHolder> raidDrops = raidTpl.calculateDrops(DropType.DROP, raid, killer);
		final List<ItemHolder> raidSpoil = raidTpl.calculateDrops(DropType.SPOIL, raid, killer);
		
		final boolean normalHasOnlyDrop = (normalDrops != null) && (normalDrops.size() == 2)
			&& normalDrops.stream().anyMatch(h -> (h.getId() == ITEM_NORMAL) && (h.getCount() == 2))
			&& normalDrops.stream().noneMatch(h -> (h.getId() == ITEM_SPOIL) || (h.getId() == ITEM_QUEST));
		final boolean spoilHasOnlySpoil = (spoilDrops != null) && (spoilDrops.size() == 1)
			&& (spoilDrops.get(0).getId() == ITEM_SPOIL) && (spoilDrops.get(0).getCount() == 3);
		final boolean raidHasOnlyRaid = (raidDrops != null) && (raidDrops.size() == 1)
			&& (raidDrops.get(0).getId() == ITEM_RAID) && (raidDrops.get(0).getCount() == 4)
			&& (raidSpoil == null);
		
		// Seeded filter removes normal non-Adena drops, keeps Adena, does NOT strip SPOIL
		final Field seededField = Attackable.class.getDeclaredField("_seeded");
		seededField.setAccessible(true);
		seededField.set(mob, true);
		final List<ItemHolder> seededDrops = normalTpl.calculateDrops(DropType.DROP, mob, killer);
		final List<ItemHolder> seededSpoil = normalTpl.calculateDrops(DropType.SPOIL, mob, killer);
		seededField.set(mob, false);
		final boolean seededSeparatesDropAndSpoil = (seededDrops != null) && (seededDrops.size() == 1)
			&& (seededDrops.get(0).getId() == 57)
			&& (seededSpoil != null) && (seededSpoil.size() == 1) && (seededSpoil.get(0).getId() == ITEM_SPOIL);
		
		// Quest event pipeline fires independently of calculateDrops
		final AtomicInteger questEvents = new AtomicInteger(0);
		final ConsumerEventListener listener = new ConsumerEventListener(mob, EventType.ON_ATTACKABLE_KILL, event ->
		{
			final OnAttackableKill killEv = (OnAttackableKill) event;
			if ((killEv.getAttacker() == killer) && (killEv.getTarget() == mob))
			{
				questEvents.incrementAndGet();
				killer.addItem(ItemProcessType.QUEST, ITEM_QUEST, 1, mob, false);
			}
		}, mob);
		mob.addListener(listener);
		EventDispatcher.getInstance().notifyEvent(new OnAttackableKill(killer, mob, false), mob);
		final long questItemCount = killer.getInventory().getInventoryItemCount(ITEM_QUEST, -1);
		
		check("MT16-001.four_reward_pipelines",
			normalHasOnlyDrop && spoilHasOnlySpoil && raidHasOnlyRaid && seededSeparatesDropAndSpoil && (questEvents.get() == 1) && (questItemCount == 1),
			String.format("normalOnly=%s, spoilOnly=%s, raidOnly=%s, seededSep=%s, questEvents=%d, questCount=%d",
				normalHasOnlyDrop, spoilHasOnlySpoil, raidHasOnlyRaid, seededSeparatesDropAndSpoil, questEvents.get(), questItemCount));
		
		mob.deleteMe();
		raid.deleteMe();
	}
	
	// =========================================================================
	// MT16-002 (P0): Group & ungrouped drop rolls, ServerStage.filterDrops, x1 stats
	// =========================================================================
	private static void testMT16_002_GroupDropsAndStageFilter() throws Exception
	{
		final Player killer = makePlayer("Killer002", PlayerClass.FIGHTER, 40, 12000, 10000, 0);
		
		// 1. Empty group edge case
		final NpcTemplate emptyTpl = makeNpcTemplate(99003, "Monster", "EmptyGroupMob", 40);
		emptyTpl.setDropGroups(Collections.singletonList(new DropGroupHolder(100.0)));
		final Monster emptyMob = spawnMonster(emptyTpl, 12050, 10000, 0);
		final List<ItemHolder> emptyRes = emptyTpl.calculateDrops(DropType.DROP, emptyMob, killer);
		check("MT16-002.empty_group", (emptyRes == null) || emptyRes.isEmpty(), "emptyGroupResult=" + emptyRes);
		emptyMob.deleteMe();
		
		// 2. Single-item group with min=3, max=7, chance=100%
		final NpcTemplate singleTpl = makeNpcTemplate(99004, "Monster", "SingleGroupMob", 40);
		final DropGroupHolder singleGroup = new DropGroupHolder(100.0);
		singleGroup.addDrop(new DropHolder(DropType.DROP, 1864, 3, 7, 100.0));
		singleTpl.setDropGroups(Collections.singletonList(singleGroup));
		final Monster singleMob = spawnMonster(singleTpl, 12060, 10000, 0);
		int minObs = Integer.MAX_VALUE;
		int maxObs = Integer.MIN_VALUE;
		long sumObs = 0;
		final int N_SINGLE = 2000;
		boolean alwaysOne = true;
		for (int i = 0; i < N_SINGLE; i++)
		{
			final List<ItemHolder> res = singleTpl.calculateDrops(DropType.DROP, singleMob, killer);
			if ((res == null) || (res.size() != 1))
			{
				alwaysOne = false;
				break;
			}
			final int c = (int) res.get(0).getCount();
			minObs = Math.min(minObs, c);
			maxObs = Math.max(maxObs, c);
			sumObs += c;
		}
		final double meanObs = (double) sumObs / N_SINGLE;
		check("MT16-002.single_group_bounds",
			alwaysOne && (minObs == 3) && (maxObs == 7) && near(meanObs, 5.0, 0.2),
			String.format("alwaysOne=%s, min=%d, max=%d, mean=%.3f (exp 5.0)", alwaysOne, minObs, maxObs, meanObs));
		singleMob.deleteMe();
		
		// 3. Multi-item weighted group statistical verification at N=40,000
		// Independent expectation: groupChance=50%, weights A=60%, B=30%, C=10%
		// => P(A)=0.30, P(B)=0.15, P(C)=0.05, P(none)=0.50; max 1 item per roll
		final NpcTemplate multiTpl = makeNpcTemplate(99005, "Monster", "MultiGroupMob", 40);
		final DropGroupHolder multiGroup = new DropGroupHolder(50.0);
		multiGroup.addDrop(new DropHolder(DropType.DROP, 1864, 1, 1, 60.0));
		multiGroup.addDrop(new DropHolder(DropType.DROP, 1865, 1, 1, 30.0));
		multiGroup.addDrop(new DropHolder(DropType.DROP, 1866, 1, 1, 10.0));
		multiTpl.setDropGroups(Collections.singletonList(multiGroup));
		final Monster multiMob = spawnMonster(multiTpl, 12070, 10000, 0);
		final int N_MULTI = 40_000;
		int cA = 0, cB = 0, cC = 0, cNone = 0;
		boolean maxOnePerRoll = true;
		for (int i = 0; i < N_MULTI; i++)
		{
			final List<ItemHolder> res = multiTpl.calculateDrops(DropType.DROP, multiMob, killer);
			if ((res == null) || res.isEmpty())
			{
				cNone++;
			}
			else
			{
				if (res.size() > 1)
				{
					maxOnePerRoll = false;
				}
				final int id = res.get(0).getId();
				if (id == 1864) cA++;
				else if (id == 1865) cB++;
				else if (id == 1866) cC++;
			}
		}
		final double zA = (cA - N_MULTI * 0.30) / Math.sqrt(N_MULTI * 0.30 * 0.70);
		final double zB = (cB - N_MULTI * 0.15) / Math.sqrt(N_MULTI * 0.15 * 0.85);
		final double zC = (cC - N_MULTI * 0.05) / Math.sqrt(N_MULTI * 0.05 * 0.95);
		final double zNone = (cNone - N_MULTI * 0.50) / Math.sqrt(N_MULTI * 0.50 * 0.50);
		check("MT16-002.weighted_group_stats_x1",
			maxOnePerRoll && (Math.abs(zA) < 4.5) && (Math.abs(zB) < 4.5) && (Math.abs(zC) < 4.5) && (Math.abs(zNone) < 4.5),
			String.format("N=%d, maxOne=%s, pA=%.4f(z=%.2f), pB=%.4f(z=%.2f), pC=%.4f(z=%.2f), pNone=%.4f(z=%.2f)",
				N_MULTI, maxOnePerRoll, (double) cA / N_MULTI, zA, (double) cB / N_MULTI, zB, (double) cC / N_MULTI, zC, (double) cNone / N_MULTI, zNone));
		multiMob.deleteMe();
		
		// 4. Ungrouped occurrence cap: normal=2 vs raid=7 (for <100% chance items), 100% bypasses cap
		final NpcTemplate capNormalTpl = makeNpcTemplate(99006, "Monster", "CapNormalMob", 40);
		final NpcTemplate capRaidTpl = makeNpcTemplate(99007, "RaidBoss", "CapRaidMob", 40);
		final int[] capItems = { 1864, 1865, 1866, 1867, 1868 };
		for (int id : capItems)
		{
			capNormalTpl.addDrop(new DropHolder(DropType.DROP, id, 1, 1, 99.99));
			capRaidTpl.addDrop(new DropHolder(DropType.DROP, id, 1, 1, 99.99));
		}
		capNormalTpl.addDrop(new DropHolder(DropType.DROP, 57, 10, 10, 100.0));
		final Monster capNormalMob = spawnMonster(capNormalTpl, 12080, 10000, 0);
		final RaidBoss capRaidMob = spawnRaidBoss(capRaidTpl, 12090, 10000, 0);
		final List<ItemHolder> normCapRes = capNormalTpl.calculateDrops(DropType.DROP, capNormalMob, killer);
		final List<ItemHolder> raidCapRes = capRaidTpl.calculateDrops(DropType.DROP, capRaidMob, killer);
		final long normNon100 = normCapRes == null ? 0 : normCapRes.stream().filter(h -> h.getId() != 57).count();
		final long normAdena = normCapRes == null ? 0 : normCapRes.stream().filter(h -> h.getId() == 57).count();
		final long raidCount = raidCapRes == null ? 0 : raidCapRes.size();
		check("MT16-002.ungrouped_occurrence_cap",
			(normNon100 <= RatesConfig.DROP_MAX_OCCURRENCES_NORMAL) && (normNon100 == 2) && (normAdena == 1) && (raidCount == 5),
			String.format("normal(<100%%)=%d (cap=%d), normal(100%% adena)=%d, raid(<100%%)=%d (cap=%d)",
				normNon100, RatesConfig.DROP_MAX_OCCURRENCES_NORMAL, normAdena, raidCount, RatesConfig.DROP_MAX_OCCURRENCES_RAIDBOSS));
		capNormalMob.deleteMe();
		capRaidMob.deleteMe();
		
		// 5. ServerStage.filterDrops on default StartStage=D (LOCK_DROPS=true)
		final int itemD = findItemByGrade(CrystalType.D);
		final int itemC = findItemByGrade(CrystalType.C);
		final int itemS = findItemByGrade(CrystalType.S);
		final NpcTemplate stageTpl = makeNpcTemplate(99008, "Monster", "StageFilterMob", 40);
		stageTpl.addDrop(new DropHolder(DropType.DROP, 1864, 1, 1, 100.0)); // NONE
		stageTpl.addDrop(new DropHolder(DropType.DROP, itemD, 1, 1, 100.0)); // D
		stageTpl.addDrop(new DropHolder(DropType.DROP, itemC, 1, 1, 100.0)); // C (locked at stage D)
		stageTpl.addDrop(new DropHolder(DropType.DROP, itemS, 1, 1, 100.0)); // S (locked at stage D)
		final Monster stageMob = spawnMonster(stageTpl, 12100, 10000, 0);
		final List<ItemHolder> stageRes = stageTpl.calculateDrops(DropType.DROP, stageMob, killer);
		final boolean hasNone = stageRes != null && stageRes.stream().anyMatch(h -> h.getId() == 1864);
		final boolean hasD = stageRes != null && stageRes.stream().anyMatch(h -> h.getId() == itemD);
		final boolean hasC = stageRes != null && stageRes.stream().anyMatch(h -> h.getId() == itemC);
		final boolean hasS = stageRes != null && stageRes.stream().anyMatch(h -> h.getId() == itemS);
		check("MT16-002.server_stage_filter_D",
			ServerStageConfig.ENABLED && ServerStageConfig.LOCK_DROPS && ("D".equals(ServerStage.currentName()))
				&& hasNone && hasD && !hasC && !hasS,
			String.format("stage=%d (D), lockDrops=%s, NONE=%s, D(%d)=%s, C(%d)=%s, S(%d)=%s",
				ServerStage.current(), ServerStageConfig.LOCK_DROPS, hasNone, itemD, hasD, itemC, hasC, itemS, hasS));
		stageMob.deleteMe();
	}
	
	// =========================================================================
	// MT16-003 (P0): Contributor vs last-hit ownership & pickup protection
	// =========================================================================
	private static void testMT16_003_ContributorVsLastHit() throws Exception
	{
		final int ITEM_TEST = 1868; // Thread
		final Player contributor = makePlayer("Contrib003", PlayerClass.FIGHTER, 30, 14000, 10000, 0);
		final Player lastHitter = makePlayer("LastHit003", PlayerClass.FIGHTER, 30, 14020, 10000, 0);
		
		final NpcTemplate tpl = makeNpcTemplate(99009, "Monster", "ContribMob003", 30);
		tpl.addDrop(new DropHolder(DropType.DROP, ITEM_TEST, 5, 5, 100.0));
		final Monster mob = spawnMonster(tpl, 14010, 10000, 0);
		
		mob.addDamageHate(contributor, 800, 800);
		mob.addDamageHate(lastHitter, 100, 100);
		invokeCalculateRewards(mob, lastHitter);
		
		final List<Item> dropped = findNearbyGroundItems(mob, 200, ITEM_TEST);
		final Item it = dropped.isEmpty() ? null : dropped.get(0);
		final boolean ownerIsContributor = (it != null) && it.getDropProtection().isProtected()
			&& (it.getDropProtection().getOwner() == contributor);
		final boolean contribCanPickup = (it != null) && it.getDropProtection().tryPickUp(contributor);
		final boolean lastHitBlocked = (it != null) && !it.getDropProtection().tryPickUp(lastHitter);
		
		// After protection expires (unprotect), lastHitter can pick up
		if (it != null)
		{
			it.getDropProtection().unprotect();
		}
		final boolean lastHitAfterExpire = (it != null) && it.getDropProtection().tryPickUp(lastHitter);
		
		check("MT16-003.contributor_vs_lasthit",
			(dropped.size() == 1) && ownerIsContributor && contribCanPickup && lastHitBlocked && lastHitAfterExpire,
			String.format("dropped=%d, owner=%s (exp Contrib003), contribTry=%s, lastHitBlocked=%s, afterExpire=%s",
				dropped.size(), it == null ? "null" : (ownerIsContributor ? "Contrib003" : "other"), contribCanPickup, lastHitBlocked, lastHitAfterExpire));
		
		if (it != null) it.decayMe();
		mob.deleteMe();
	}
	
	// =========================================================================
	// MT16-004 (P1): Quest item eligibility, active/inactive, distance, level independence
	// =========================================================================
	private static void testMT16_004_QuestDistanceAndLevelIndependence() throws Exception
	{
		final Field execField = org.l2jmobius.gameserver.scripting.ScriptEngine.class.getDeclaredField("SCRIPT_EXECUTOR");
		execField.setAccessible(true);
		final Object executor = execField.get(null);
		final Field curField = executor.getClass().getDeclaredField("_currentExecutingScript");
		curField.setAccessible(true);
		curField.set(executor, java.nio.file.Path.of("Q99904_Stage16Test.java").toAbsolutePath());
		final Quest testQuest = new Quest(99904, "Q99904_Stage16Test") {};
		curField.set(executor, null);
		final Player pActiveInRange = makePlayer("QuestIn004", PlayerClass.FIGHTER, 20, 16000, 10000, 0);
		final Player pActiveOutRange = makePlayer("QuestOut004", PlayerClass.FIGHTER, 20, 16000 + PlayerConfig.ALT_PARTY_RANGE + 200, 10000, 0);
		final Player pInactiveInRange = makePlayer("QuestNo004", PlayerClass.FIGHTER, 20, 16020, 10000, 0);
		final Player pHighLevel = makePlayer("QuestHi004", PlayerClass.FIGHTER, 75, 16010, 10000, 0);
		
		createParty(PartyDistributionType.FINDERS_KEEPERS, pActiveInRange, pActiveOutRange, pInactiveInRange);
		
		final QuestState qsIn = new QuestState(testQuest, pActiveInRange, State.STARTED);
		qsIn.set("cond", "1");
		final QuestState qsOut = new QuestState(testQuest, pActiveOutRange, State.STARTED);
		qsOut.set("cond", "1");
		final QuestState qsInactive = new QuestState(testQuest, pInactiveInRange, State.STARTED);
		qsInactive.set("cond", "2"); // wrong cond
		
		final NpcTemplate mobTpl = makeNpcTemplate(99010, "Monster", "QuestMob004", 20);
		final Monster mob = spawnMonster(mobTpl, 16010, 10000, 0);
		pActiveInRange.setTarget(mob);
		
		// Repeated calls must ONLY ever select pActiveInRange (excluding out-of-range & cond!=1)
		boolean onlyEligibleSelected = true;
		for (int i = 0; i < 50; i++)
		{
			final Player chosen = testQuest.getRandomPartyMember(pActiveInRange, 1);
			if (chosen != pActiveInRange)
			{
				onlyEligibleSelected = false;
				break;
			}
		}
		
		// Solo inactive player returns null
		final Player soloInactive = testQuest.getRandomPartyMember(pHighLevel, 1);
		
		// Activate quest on high-level player (+55 levels above mob where normal drop is 10% floor)
		final QuestState qsHi = new QuestState(testQuest, pHighLevel, State.STARTED);
		qsHi.set("cond", "1");
		final Player soloHighEligible = testQuest.getRandomPartyMember(pHighLevel, 1);
		final AtomicInteger questOps = new AtomicInteger(0);
		if (soloHighEligible != null)
		{
			questOps.incrementAndGet();
			soloHighEligible.addItem(ItemProcessType.QUEST, 1869, 1, mob, false);
		}
		final long hiQuestCount = pHighLevel.getInventory().getInventoryItemCount(1869, -1);
		final double normalDropGapAtPlus55 = expectedLevelGapChance(20, 75, false);
		
		check("MT16-004.quest_active_range_level_independence",
			onlyEligibleSelected && (soloInactive == null) && (soloHighEligible == pHighLevel)
				&& (questOps.get() == 1) && (hiQuestCount == 1) && near(normalDropGapAtPlus55, 10.0, 1e-9),
			String.format("onlyEligible=%s (ALT_PARTY_RANGE=%d), soloInactive=%s, highLvlEligible=%s, questOps=%d, normalDropFloor=%.1f%%",
				onlyEligibleSelected, PlayerConfig.ALT_PARTY_RANGE, soloInactive, soloHighEligible == pHighLevel, questOps.get(), normalDropGapAtPlus55));
		
		mob.deleteMe();
	}
	
	// =========================================================================
	// MT16-005 (P0): Pet/Summon contribution, owner credit, survival after NPC delete,
	//                AND party summon contribution regression
	// =========================================================================
	private static void testMT16_005_PetSummonContribution() throws Exception
	{
		final int ITEM_SOLO = 1870; // Coal
		final int ITEM_PARTY = 1871; // Charcoal
		
		// 1. Solo owner whose Servitor does 100% of damage (600) vs rival solo player (200, last hit)
		final Player owner = makePlayer("SummOwner005", PlayerClass.WARLOCK, 40, 18000, 10000, 0);
		final Servitor servitor = spawnServitor(owner, 40, 18010, 10000, 0);
		final Player rival = makePlayer("Rival005", PlayerClass.FIGHTER, 40, 18020, 10000, 0);
		
		final NpcTemplate tpl1 = makeNpcTemplate(99011, "Monster", "SummonMobSolo", 40);
		tpl1.addDrop(new DropHolder(DropType.DROP, ITEM_SOLO, 3, 3, 100.0));
		final Monster mob1 = spawnMonster(tpl1, 18015, 10000, 0);
		
		mob1.addDamageHate(servitor, 600, 600);
		mob1.addDamageHate(rival, 200, 200);
		invokeCalculateRewards(mob1, rival);
		
		final List<Item> soloItems = findNearbyGroundItems(mob1, 200, ITEM_SOLO);
		final Item soloDrop = soloItems.isEmpty() ? null : soloItems.get(0);
		final boolean soloOwnerOk = (soloDrop != null) && (servitor.asPlayer() == owner)
			&& (soloDrop.getDropProtection().getOwner() == owner)
			&& soloDrop.getDropProtection().tryPickUp(owner)
			&& !soloDrop.getDropProtection().tryPickUp(rival);
		
		// Delete monster -> ground item must survive and remain pickable by owner
		mob1.deleteMe();
		final boolean survivesDelete = (soloDrop != null) && soloDrop.isSpawned()
			&& (World.findObject(soloDrop.getObjectId()) == soloDrop)
			&& soloDrop.getDropProtection().tryPickUp(owner);
		if (soloDrop != null)
		{
			owner.doPickupItem(soloDrop);
		}
		final long ownerPicked = owner.getInventory().getInventoryItemCount(ITEM_SOLO, -1);
		check("MT16-005.solo_summon_owner_and_npc_delete",
			soloOwnerOk && survivesDelete && (ownerPicked == 3),
			String.format("soloOwnerOk=%s, survivesDelete=%s, ownerPicked=%d", soloOwnerOk, survivesDelete, ownerPicked));
		servitor.deleteMe();
		
		// 2. REGRESSION: Party (Leader A's Servitor=400 dmg + Member B=400 dmg = 800) vs Solo C (500 dmg, last hit)
		final Player leaderA = makePlayer("LeaderA005", PlayerClass.WARLOCK, 40, 18500, 10000, 0);
		final Player memberB = makePlayer("MemberB005", PlayerClass.FIGHTER, 40, 18510, 10000, 0);
		final Player soloC = makePlayer("SoloC005", PlayerClass.FIGHTER, 40, 18520, 10000, 0);
		createParty(PartyDistributionType.FINDERS_KEEPERS, leaderA, memberB);
		final Servitor servitorA = spawnServitor(leaderA, 40, 18505, 10000, 0);
		
		final NpcTemplate tpl2 = makeNpcTemplate(99012, "Monster", "SummonMobParty", 40);
		tpl2.addDrop(new DropHolder(DropType.DROP, ITEM_PARTY, 4, 4, 100.0));
		final Monster mob2 = spawnMonster(tpl2, 18515, 10000, 0);
		
		// Leader A's servitor deals 400 (A deals 0), Member B deals 400 -> Party total = 800 > Solo C 500
		mob2.addDamageHate(servitorA, 400, 400);
		mob2.addDamageHate(memberB, 400, 400);
		mob2.addDamageHate(soloC, 500, 500);
		invokeCalculateRewards(mob2, soloC);
		
		final List<Item> partyItems = findNearbyGroundItems(mob2, 200, ITEM_PARTY);
		final Item partyDrop = partyItems.isEmpty() ? null : partyItems.get(0);
		final Creature actualOwner = partyDrop == null ? null : partyDrop.getDropProtection().getOwner();
		final boolean partyWins = (partyDrop != null) && (actualOwner == leaderA)
			&& partyDrop.getDropProtection().tryPickUp(leaderA)
			&& partyDrop.getDropProtection().tryPickUp(memberB)
			&& !partyDrop.getDropProtection().tryPickUp(soloC);
		check("MT16-005.party_summon_contribution_regression",
			partyWins,
			String.format("partyDmg=400(servitor)+400(member)=800 vs solo=500 -> actualOwner=%s (exp LeaderA005), memberBCanPickup=%s, soloCBlocked=%s",
				actualOwner == null ? "null" : actualOwner.getName(),
				partyDrop != null && partyDrop.getDropProtection().tryPickUp(memberB),
				partyDrop != null && !partyDrop.getDropProtection().tryPickUp(soloC)));
		
		if (partyDrop != null) partyDrop.decayMe();
		servitorA.deleteMe();
		mob2.deleteMe();
	}
	
	// =========================================================================
	// MT16-006 (P1): Level-difference penalty table (Normal vs Raid shift 3)
	// =========================================================================
	private static void testMT16_006_LevelDifferenceTable() throws Exception
	{
		// 1. Independent expected-value table check for every delta in [-10 .. +15]
		final int victimLvl = 50;
		boolean tableMatch = true;
		final StringBuilder log = new StringBuilder();
		for (int delta = -10; delta <= 15; delta++)
		{
			final int killerLvl = victimLvl + delta;
			final int normalDiff = NpcTemplate.getDropLevelDifference(victimLvl, killerLvl, false);
			final int raidDiff = NpcTemplate.getDropLevelDifference(victimLvl, killerLvl, true);
			final int expNormalDiff = -delta;
			final int expRaidDiff = (delta > 0) ? (-delta - 3) : -delta;
			
			final double normScale = MathUtil.scaleToRange(normalDiff, -RatesConfig.DROP_ITEM_MAX_LEVEL_DIFFERENCE, -RatesConfig.DROP_ITEM_MIN_LEVEL_DIFFERENCE, RatesConfig.DROP_ITEM_MIN_LEVEL_GAP_CHANCE, 100d);
			final double raidScale = MathUtil.scaleToRange(raidDiff, -RatesConfig.DROP_ITEM_MAX_LEVEL_DIFFERENCE, -RatesConfig.DROP_ITEM_MIN_LEVEL_DIFFERENCE, RatesConfig.DROP_ITEM_MIN_LEVEL_GAP_CHANCE, 100d);
			final double expNormScale = expectedLevelGapChance(victimLvl, killerLvl, false);
			final double expRaidScale = expectedLevelGapChance(victimLvl, killerLvl, true);
			
			if ((normalDiff != expNormalDiff) || (raidDiff != expRaidDiff) || !near(normScale, expNormScale, 1e-9) || !near(raidScale, expRaidScale, 1e-9))
			{
				tableMatch = false;
				log.append(String.format("MISMATCH delta=%+d: norm=%d/%.1f(exp %d/%.1f) raid=%d/%.1f(exp %d/%.1f); ",
					delta, normalDiff, normScale, expNormalDiff, expNormScale, raidDiff, raidScale, expRaidDiff, expRaidScale));
			}
		}
		check("MT16-006.level_gap_independent_table", tableMatch,
			tableMatch ? "26/26 deltas [-10..+15] match exact Normal & Raid(shift=3) scales (100%..82/64/46/28%..10%)" : log.toString());
		
		// 2. Statistical verification at key boundary points (N=20,000 each)
		final NpcTemplate normTpl = makeNpcTemplate(99013, "Monster", "GapNormMob", 50);
		normTpl.addDrop(new DropHolder(DropType.DROP, 1864, 1, 1, 100.0));
		final Monster normMob = spawnMonster(normTpl, 20000, 10000, 0);
		
		final NpcTemplate raidTpl = makeNpcTemplate(99014, "RaidBoss", "GapRaidMob", 50);
		raidTpl.addDrop(new DropHolder(DropType.DROP, 1864, 1, 1, 100.0));
		final RaidBoss raidMob = spawnRaidBoss(raidTpl, 20050, 10000, 0);
		
		final Player killer = makePlayer("GapKiller006", PlayerClass.FIGHTER, 50, 20020, 10000, 0);
		final int N = 20_000;
		final int[][] cases = {
			{ 0, 55, 100 }, // normal +5 -> 100%
			{ 0, 58, 46 },  // normal +8 -> 46%
			{ 0, 62, 10 },  // normal +12 -> 10%
			{ 1, 52, 100 }, // raid +2 -> 100%
			{ 1, 55, 46 },  // raid +5 -> 46% (shift 3 -> eff +8)
			{ 1, 58, 10 }   // raid +8 -> 10% (shift 3 -> eff +11)
		};
		boolean statsOk = true;
		final StringBuilder statSummary = new StringBuilder();
		for (int[] c : cases)
		{
			final boolean isRaid = c[0] == 1;
			final int kLvl = c[1];
			final double expP = c[2] / 100.0;
			killer.getStat().setLevel((byte) kLvl);
			int hits = 0;
			for (int i = 0; i < N; i++)
			{
				final List<ItemHolder> drops = isRaid
					? raidTpl.calculateDrops(DropType.DROP, raidMob, killer)
					: normTpl.calculateDrops(DropType.DROP, normMob, killer);
				if ((drops != null) && !drops.isEmpty())
				{
					hits++;
				}
			}
			final double obsP = (double) hits / N;
			final double z = expP == 1.0 ? (hits == N ? 0.0 : 99.0) : (hits - N * expP) / Math.sqrt(N * expP * (1.0 - expP));
			if (Math.abs(z) >= 4.5)
			{
				statsOk = false;
			}
			statSummary.append(String.format("%s(+%d)=%.3f(exp %.2f,z=%.1f) ", isRaid ? "R" : "N", kLvl - 50, obsP, expP, z));
		}
		check("MT16-006.level_gap_statistical", statsOk, statSummary.toString().trim());
		normMob.deleteMe();
		raidMob.deleteMe();
	}
	
	// =========================================================================
	// MT16-007 (P0): Party vs solo rights, ALT_PARTY_RANGE exclusion, distribution conservation
	// =========================================================================
	private static void testMT16_007_PartyRightsAndConservation() throws Exception
	{
		final int ITEM_P = 1872; // Animal Bone
		final int ITEM_OOR = 1873; // Silver Nugget
		
		// 1. Party (A=350 + B=350 = 700) vs Solo C (500) -> Party wins
		final Player pA = makePlayer("PartyA007", PlayerClass.FIGHTER, 35, 22000, 10000, 0);
		final Player pB = makePlayer("PartyB007", PlayerClass.FIGHTER, 35, 22020, 10000, 0);
		final Player soloC = makePlayer("SoloC007", PlayerClass.FIGHTER, 35, 22040, 10000, 0);
		final Party party = createParty(PartyDistributionType.RANDOM, pA, pB);
		
		final NpcTemplate tpl1 = makeNpcTemplate(99015, "Monster", "PartyMob007", 35);
		tpl1.addDrop(new DropHolder(DropType.DROP, ITEM_P, 6, 6, 100.0));
		final Monster mob1 = spawnMonster(tpl1, 22010, 10000, 0);
		mob1.addDamageHate(pA, 350, 350);
		mob1.addDamageHate(pB, 350, 350);
		mob1.addDamageHate(soloC, 500, 500);
		invokeCalculateRewards(mob1, soloC);
		
		final List<Item> pItems = findNearbyGroundItems(mob1, 200, ITEM_P);
		final Item pDrop = pItems.isEmpty() ? null : pItems.get(0);
		final boolean partyWins = (pDrop != null) && (pDrop.getDropProtection().getOwner() == pA)
			&& pDrop.getDropProtection().tryPickUp(pA) && pDrop.getDropProtection().tryPickUp(pB)
			&& !pDrop.getDropProtection().tryPickUp(soloC);
		check("MT16-007.party_vs_solo_rights", partyWins,
			String.format("party=700 vs solo=500 -> owner=%s, pB=%s, soloCBlocked=%s",
				pDrop == null ? "null" : pDrop.getDropProtection().getOwner().getName(),
				pDrop != null && pDrop.getDropProtection().tryPickUp(pB),
				pDrop != null && !pDrop.getDropProtection().tryPickUp(soloC)));
		if (pDrop != null) pDrop.decayMe();
		mob1.deleteMe();
		
		// 2. Out-of-range party member excluded from party damage aggregation
		final Player oorA = makePlayer("OorA007", PlayerClass.FIGHTER, 35, 22500, 10000, 0);
		final Player oorB = makePlayer("OorB007", PlayerClass.FIGHTER, 35, 22500 + PlayerConfig.ALT_PARTY_RANGE + 500, 10000, 0);
		final Player soloD = makePlayer("SoloD007", PlayerClass.FIGHTER, 35, 22520, 10000, 0);
		createParty(PartyDistributionType.FINDERS_KEEPERS, oorA, oorB);
		final NpcTemplate tpl2 = makeNpcTemplate(99016, "Monster", "OorMob007", 35);
		tpl2.addDrop(new DropHolder(DropType.DROP, ITEM_OOR, 2, 2, 100.0));
		final Monster mob2 = spawnMonster(tpl2, 22510, 10000, 0);
		mob2.addDamageHate(oorA, 200, 200);
		mob2.addDamageHate(oorB, 600, 600); // out of range (> ALT_PARTY_RANGE)
		mob2.addDamageHate(soloD, 500, 500);
		invokeCalculateRewards(mob2, soloD);
		final List<Item> oorItems = findNearbyGroundItems(mob2, 200, ITEM_OOR);
		final Item oorDrop = oorItems.isEmpty() ? null : oorItems.get(0);
		final boolean soloWinsWhenMemberOor = (oorDrop != null) && (oorDrop.getDropProtection().getOwner() == soloD);
		check("MT16-007.out_of_range_party_member_excluded", soloWinsWhenMemberOor,
			String.format("oorA(200 in-range)+oorB(600 out-of-range) vs soloD(500) -> owner=%s (exp SoloD007)",
				oorDrop == null ? "null" : oorDrop.getDropProtection().getOwner().getName()));
		if (oorDrop != null) oorDrop.decayMe();
		mob2.deleteMe();
		
		// 3. Distribution conservation across RANDOM, BY_TURN, and Adena split
		final int ITEM_DIST = 1874; // Oriharukon Ore
		final Monster dummyMob = spawnMonster(tpl1, 22015, 10000, 0);
		final int generatedCount = 17;
		party.distributeItem(pA, ITEM_DIST, generatedCount, false, dummyMob);
		final long totalItemsAfter = pA.getInventory().getInventoryItemCount(ITEM_DIST, -1)
			+ pB.getInventory().getInventoryItemCount(ITEM_DIST, -1);
		
		final long adenaBefore = pA.getAdena() + pB.getAdena();
		final int generatedAdena = 1001;
		party.distributeItem(pA, 57, generatedAdena, false, dummyMob);
		final long adenaAdded = (pA.getAdena() + pB.getAdena()) - adenaBefore;
		
		// BY_TURN mode check
		final Player tA = makePlayer("TurnA007", PlayerClass.FIGHTER, 35, 22100, 10000, 0);
		final Player tB = makePlayer("TurnB007", PlayerClass.FIGHTER, 35, 22110, 10000, 0);
		final Party turnParty = createParty(PartyDistributionType.BY_TURN, tA, tB);
		turnParty.distributeItem(tA, 1875, 5, false, dummyMob);
		turnParty.distributeItem(tA, 1875, 5, false, dummyMob);
		final long turnA = tA.getInventory().getInventoryItemCount(1875, -1);
		final long turnB = tB.getInventory().getInventoryItemCount(1875, -1);
		
		check("MT16-007.party_distribution_conservation",
			(totalItemsAfter == generatedCount) && (adenaAdded == generatedAdena) && (turnA == 5) && (turnB == 5),
			String.format("itemConserved=%d/%d, adenaConserved=%d/%d, byTurn=(A:%d,B:%d)",
				totalItemsAfter, generatedCount, adenaAdded, generatedAdena, turnA, turnB));
		dummyMob.deleteMe();
	}
	
	// =========================================================================
	// MT16-008 (P2): Ground drop geometry & pickup validity
	// =========================================================================
	private static void testMT16_008_GroundDropGeometry() throws Exception
	{
		final int[][] points = {
			{ 83400, 148600, -3400 },  // Giran
			{ -14200, 123500, -3120 }, // Gludio
			{ -84300, 244500, -3730 }  // Talking Island
		};
		final NpcTemplate tpl = makeNpcTemplate(99017, "Monster", "GeoMob008", 25);
		boolean allValid = true;
		final StringBuilder detail = new StringBuilder();
		for (int i = 0; i < points.length; i++)
		{
			final int x = points[i][0], y = points[i][1], z = points[i][2];
			final Player p = makePlayer("GeoP008_" + i, PlayerClass.FIGHTER, 25, x + 20, y, z);
			final Monster mob = spawnMonster(tpl, x, y, z);
			final Item dropped = mob.dropItem(p, 1876, 2);
			final double dist2D = dropped == null ? 9999 : dropped.calculateDistance2D(mob);
			final boolean inBounds = (dropped != null) && dropped.isSpawned()
				&& (dropped.getWorldRegion() != null)
				&& (dist2D <= Math.hypot(Npc.RANDOM_ITEM_DROP_LIMIT, Npc.RANDOM_ITEM_DROP_LIMIT) + 1.0);
			if (dropped != null)
			{
				p.doPickupItem(dropped);
			}
			final long picked = p.getInventory().getInventoryItemCount(1876, -1);
			final boolean ok = inBounds && (dropped != null) && !dropped.isSpawned() && (picked == 2);
			if (!ok)
			{
				allValid = false;
			}
			detail.append(String.format("pt%d(d2D=%.1f,picked=%d,ok=%s) ", i, dist2D, picked, ok));
			mob.deleteMe();
		}
		check("MT16-008.drop_geometry_and_pickup", allValid, detail.toString().trim());
	}
	
	// =========================================================================
	// MT16-009 (P1): Drop -> Spawn -> Pickup / Expire unambiguous state machine
	// =========================================================================
	private static void testMT16_009_DropLifecycleStates() throws Exception
	{
		final int ITEM_LC = 1877; // Adamantite Nugget
		final Player owner = makePlayer("LcOwner009", PlayerClass.FIGHTER, 30, 26000, 10000, 0);
		final Player outsider = makePlayer("LcOut009", PlayerClass.FIGHTER, 30, 26010, 10000, 0);
		final NpcTemplate tpl = makeNpcTemplate(99018, "Monster", "LcMob009", 30);
		final Monster mob = spawnMonster(tpl, 26005, 10000, 0);
		
		// State 1: DROPPED_PROTECTED -> outsider pickup rejected, item stays spawned
		final Item it1 = mob.dropItem(owner, ITEM_LC, 3);
		outsider.doPickupItem(it1);
		final boolean state1Blocked = it1.isSpawned() && (outsider.getInventory().getInventoryItemCount(ITEM_LC, -1) == 0);
		
		// State 2: AVAILABLE_UNPROTECTED -> after 15s DropProtection + ResetOwner expiry, outsider pickup succeeds
		final boolean hadLootSchedule = it1.getItemLootShedule() != null;
		it1.getDropProtection().unprotect();
		it1.resetOwnerTimer();
		it1.setOwnerId(0);
		outsider.doPickupItem(it1);
		final boolean state2Picked = hadLootSchedule && !it1.isSpawned() && (outsider.getInventory().getInventoryItemCount(ITEM_LC, -1) == 3);
		
		// State 3: EXPIRED_AUTODESTROY -> backdated dropTime expired by ItemsAutoDestroyTaskManager
		final Item it2 = mob.dropItem(owner, ITEM_LC, 2);
		it2.setDropTime(System.currentTimeMillis() - (GeneralConfig.AUTODESTROY_ITEM_AFTER * 1000L) - 5000L);
		ItemsAutoDestroyTaskManager.getInstance().run();
		final boolean state3Expired = !it2.isSpawned() && (World.findObject(it2.getObjectId()) == null);
		// Attempt pickup on expired item must fail cleanly with no inventory change
		owner.doPickupItem(it2);
		final boolean state3NoPickup = owner.getInventory().getInventoryItemCount(ITEM_LC, -1) == 0;
		
		check("MT16-009.drop_lifecycle_states",
			state1Blocked && state2Picked && state3Expired && state3NoPickup,
			String.format("protectedBlocksOutsider=%s, unprotectedPicked=%s, autoDestroyExpired=%s, expiredPickupRejected=%s",
				state1Blocked, state2Picked, state3Expired, state3NoPickup));
		mob.deleteMe();
	}
	
	// =========================================================================
	// MT16-010 (P0): Spoil/Sweep lifecycle & independence from Seed/Drop
	// =========================================================================
	private static void testMT16_010_SpoilSweepLifecycle() throws Exception
	{
		final int ITEM_DROP = 1864;
		final int ITEM_SPOIL = 1878; // Braided Hemp
		final Player spoiler = makePlayer("Spoiler010", PlayerClass.BOUNTY_HUNTER, 40, 28000, 10000, 0);
		final Player partyMate = makePlayer("PartyMate010", PlayerClass.FIGHTER, 40, 28010, 10000, 0);
		final Player outsider = makePlayer("Outsider010", PlayerClass.BOUNTY_HUNTER, 40, 28020, 10000, 0);
		createParty(PartyDistributionType.FINDERS_KEEPERS, spoiler, partyMate);
		
		final NpcTemplate tpl = makeNpcTemplate(99019, "Monster", "SpoilMob010", 40);
		tpl.addDrop(new DropHolder(DropType.DROP, ITEM_DROP, 1, 1, 100.0));
		tpl.addSpoil(new DropHolder(DropType.SPOIL, ITEM_SPOIL, 4, 4, 100.0));
		
		// Negative fixture: unspoiled mob dies -> no sweep items
		final Monster unspoiledMob = spawnMonster(tpl, 28005, 10000, 0);
		unspoiledMob.doItemDrop(spoiler);
		final boolean negOk = !unspoiledMob.isSpoiled() && !unspoiledMob.isSweepActive() && (unspoiledMob.takeSweep() == null);
		for (Item it : findNearbyGroundItems(unspoiledMob, 200, ITEM_DROP)) it.decayMe();
		unspoiledMob.deleteMe();
		
		// Positive fixture: spoiled while alive -> dies -> single atomic takeSweep(), independent of harvest & ground drop
		final Monster spoiledMob = spawnMonster(tpl, 28015, 10000, 0);
		spoiledMob.setSpoilerObjectId(spoiler.getObjectId());
		final boolean spoiledAlive = spoiledMob.isSpoiled() && (spoiledMob.getSpoilerObjectId() == spoiler.getObjectId());
		
		// Seed/harvest independence: set _harvestItem separately
		final Field harvestField = Attackable.class.getDeclaredField("_harvestItem");
		harvestField.setAccessible(true);
		@SuppressWarnings("unchecked")
		final java.util.concurrent.atomic.AtomicReference<ItemHolder> harvestRef =
			(java.util.concurrent.atomic.AtomicReference<ItemHolder>) harvestField.get(spoiledMob);
		harvestRef.set(new ItemHolder(1879, 2));
		
		spoiledMob.doItemDrop(spoiler);
		final boolean sweepActive = spoiledMob.isSweepActive();
		final boolean ownerChecks = spoiledMob.checkSpoilOwner(spoiler, false)
			&& spoiledMob.checkSpoilOwner(partyMate, false)
			&& !spoiledMob.checkSpoilOwner(outsider, false);
		
		// Harvest consumption does NOT touch sweep
		final ItemHolder harvested = spoiledMob.takeHarvest();
		final boolean harvestIndependent = (harvested != null) && (harvested.getId() == 1879) && spoiledMob.isSweepActive();
		
		// First takeSweep returns spoil items; second takeSweep returns null (single atomic transition)
		final Collection<ItemHolder> firstSweep = spoiledMob.takeSweep();
		final Collection<ItemHolder> secondSweep = spoiledMob.takeSweep();
		final boolean singleSweepOk = (firstSweep != null) && (firstSweep.size() == 1)
			&& (firstSweep.iterator().next().getId() == ITEM_SPOIL)
			&& (firstSweep.iterator().next().getCount() == 4)
			&& !spoiledMob.isSweepActive() && (secondSweep == null);
		
		// Respawn onSpawn() resets spoil & sweep & harvest states
		spoiledMob.setSpoilerObjectId(spoiler.getObjectId());
		spoiledMob.onSpawn();
		final boolean respawnReset = !spoiledMob.isSpoiled() && (spoiledMob.getSpoilerObjectId() == 0)
			&& !spoiledMob.isSweepActive() && (spoiledMob.takeHarvest() == null);
		
		for (Item it : findNearbyGroundItems(spoiledMob, 200, ITEM_DROP)) it.decayMe();
		spoiledMob.deleteMe();
		
		check("MT16-010.spoil_sweep_lifecycle",
			negOk && spoiledAlive && sweepActive && ownerChecks && harvestIndependent && singleSweepOk && respawnReset,
			String.format("neg=%s, spoiledAlive=%s, sweepActive=%s, owners=%s, harvestIndep=%s, singleSweep=%s, respawnReset=%s",
				negOk, spoiledAlive, sweepActive, ownerChecks, harvestIndependent, singleSweepOk, respawnReset));
	}
	
	// =========================================================================
	// MT16-011 (P1): Spoil level-difference scale (cast success + spoil drop roll)
	// =========================================================================
	private static void testMT16_011_SpoilLevelScale() throws Exception
	{
		final Player spoiler = makePlayer("Spoiler011", PlayerClass.BOUNTY_HUNTER, 40, 30000, 10000, 0);
		final NpcTemplate spoilTpl = makeNpcTemplate(99020, "Monster", "SpoilScaleMob", 40);
		spoilTpl.addSpoil(new DropHolder(DropType.SPOIL, 1878, 1, 1, 100.0));
		final Monster mob = spawnMonster(spoilTpl, 30010, 10000, 0);
		
		// 1. Death-time spoil drop level-gap statistical verification across both signs of (victim - killer)
		final int N = 20_000;
		final int[][] spoilCases = {
			{ 35, 100 }, // killer 35 vs mob 40 (diff +5, mob higher) -> 100%
			{ 40, 100 }, // killer 40 vs mob 40 (diff  0) -> 100%
			{ 45, 100 }, // killer 45 vs mob 40 (diff -5) -> 100%
			{ 48, 46 },  // killer 48 vs mob 40 (diff -8) -> 46%
			{ 52, 10 }   // killer 52 vs mob 40 (diff -12) -> 10%
		};
		boolean spoilScaleOk = true;
		final StringBuilder sb = new StringBuilder();
		for (int[] c : spoilCases)
		{
			final int kLvl = c[0];
			final double expP = c[1] / 100.0;
			spoiler.getStat().setLevel((byte) kLvl);
			int hits = 0;
			for (int i = 0; i < N; i++)
			{
				final List<ItemHolder> res = spoilTpl.calculateDrops(DropType.SPOIL, mob, spoiler);
				if ((res != null) && !res.isEmpty())
				{
					hits++;
				}
			}
			final double obsP = (double) hits / N;
			final double z = expP == 1.0 ? (hits == N ? 0.0 : 99.0) : (hits - N * expP) / Math.sqrt(N * expP * (1.0 - expP));
			if (Math.abs(z) >= 4.5)
			{
				spoilScaleOk = false;
			}
			sb.append(String.format("diff=%+d:%.3f(exp %.2f,z=%.1f) ", 40 - kLvl, obsP, expP, z));
		}
		
		// 2. Cast-time Spoil skill (id=254, lvl=5, magicLevel=40) via Formulas.calcMagicSuccess
		final Skill spoilSkill = SkillData.getInstance().getSkill(254, 5);
		int castSuccessLowMob = 0;
		int castSuccessHighMob = 0;
		if (spoilSkill != null)
		{
			spoiler.getStat().setLevel((byte) 40);
			final NpcTemplate lowMobTpl = makeNpcTemplate(99021, "Monster", "SpoilLowMob", 30);
			final NpcTemplate highMobTpl = makeNpcTemplate(99022, "Monster", "SpoilHighMob", 60);
			final Monster lowMob = spawnMonster(lowMobTpl, 30020, 10000, 0);
			final Monster highMob = spawnMonster(highMobTpl, 30030, 10000, 0);
			for (int i = 0; i < 1000; i++)
			{
				if (Formulas.calcMagicSuccess(spoiler, lowMob, spoilSkill)) castSuccessLowMob++;
				if (Formulas.calcMagicSuccess(spoiler, highMob, spoilSkill)) castSuccessHighMob++;
			}
			lowMob.deleteMe();
			highMob.deleteMe();
		}
		final boolean castMonotonic = (spoilSkill != null) && (castSuccessLowMob > castSuccessHighMob);
		check("MT16-011.spoil_level_gap_scale",
			spoilScaleOk && castMonotonic,
			sb.toString().trim() + String.format(" | cast(254/5): lowMob=%d/1000 > highMob=%d/1000", castSuccessLowMob, castSuccessHighMob));
		mob.deleteMe();
	}
	
	public static void main(String[] args) throws Exception
	{
		java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.OFF);
		ServerConfig.load();
		GeneralConfig.load();
		PlayerConfig.load();
		NpcConfig.load();
		RatesConfig.load();
		GeoEngineConfig.load();
		ChampionMonstersConfig.load();
		PremiumSystemConfig.load();
		FakePlayersConfig.load();
		ServerStageConfig.load();
		GeoEngineConfig.PATHFINDING = 0;
		GeneralConfig.GRIDS_ALWAYS_ON = true;
		GeneralConfig.SAVE_DROPPED_ITEM = false;
		PlayerConfig.AUTO_LOOT = false;
		PlayerConfig.AUTO_LOOT_RAIDS = false;
		ThreadPool.init();
		GameTimeTaskManager.getInstance();
		World.init();
		GeoEngine.getInstance();
		CategoryData.getInstance();
		ItemData.getInstance();
		SkillData.getInstance();
		ExperienceData.getInstance();
		PlayerTemplateData.getInstance();
		NpcData.getInstance();
		{
			final Field stField = ServerStage.class.getDeclaredField("_stage");
			stField.setAccessible(true);
			stField.setInt(null, ServerStageConfig.DEFAULT_STAGE);
		}
		ItemsAutoDestroyTaskManager.getInstance();
		
		try
		{
			System.out.println("=== Stage 16.1 Drops & Spoil Automated Verification (MT16-001 .. MT16-011) ===");
			testMT16_001_FourRewardPipelines();
			testMT16_002_GroupDropsAndStageFilter();
			testMT16_003_ContributorVsLastHit();
			testMT16_004_QuestDistanceAndLevelIndependence();
			testMT16_005_PetSummonContribution();
			testMT16_006_LevelDifferenceTable();
			testMT16_007_PartyRightsAndConservation();
			testMT16_008_GroundDropGeometry();
			testMT16_009_DropLifecycleStates();
			testMT16_010_SpoilSweepLifecycle();
			testMT16_011_SpoilLevelScale();
			System.out.println("=== SUMMARY: passed=" + _passed + ", failed=" + _failed + " ===");
		}
		finally
		{
			ThreadPool.shutdown();
		}
		System.exit(_failed == 0 ? 0 : 1);
	}
}
