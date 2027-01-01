/*
 * Phantom players for L2J Mobius CT_0 Interlude (buff system).
 */
package org.l2jmobius.gameserver.custom.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.custom.phantom.chat.PhantomChat;
import org.l2jmobius.gameserver.custom.phantom.combat.CombatHelpers;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.data.enums.CategoryType;
import org.l2jmobius.gameserver.data.xml.CategoryData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.actor.holders.creature.EffectList;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.handler.BypassHandler;
import org.l2jmobius.gameserver.handler.IBypassHandler;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.entity.World;

/**
 * Buffs for phantoms, done the way a real player gets them:<br>
 * - Newbie Helper (Newbie Guide) support magic: the phantom walks to the guide and the server runs the same dialog bypass a player's click sends
 *   ({@code npc_<id>_SupportMagic}, handlers.bypass.npc.SupportMagic), so the NPC itself casts its level-dependent buffs.
 * - Own learned self-buffs, kept up before pulling a mob.
 * - Party buffers (Prophet, Elders, Bladedancer, Swordsinger, Warcryer, Overlord and their 3rd classes) buff party members with the warrior or
 *   mage set and keep songs/dances/chants up, re-buffing before expiry.
 * - Buff potions (Haste Potion, Potion of Alacrity, Magic Haste Potion) bought with the phantom's own adena in town and drunk through the normal
 *   item handler.
 */
public final class PhantomBuffEngine
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBuffEngine.class.getName());

	/** Newbie Guide NPCs whose dialog offers "support magic" (30598-30602 in the race villages, 31076/31077). */
	public static final int[] NEWBIE_GUIDES =
	{
		30598,
		30599,
		30600,
		30601,
		30602,
		31076,
		31077
	};

	// SupportMagic handler limits (dist/game/data/scripts/handlers/bypass/npc/SupportMagic.java).
	public static final int NEWBIE_BUFF_MIN_LEVEL = 8;
	public static final int NEWBIE_BUFF_MAX_LEVEL = 25;

	// Beginner buffs cast by the Newbie Guide.
	public static final int NB_WIND_WALK = 4322;
	public static final int NB_SHIELD = 4323;
	public static final int NB_BLESS_BODY = 4324;
	public static final int NB_VAMPIRIC = 4325;
	public static final int NB_REGEN = 4326;
	public static final int NB_HASTE = 4327;
	public static final int NB_BLESS_SOUL = 4328;
	public static final int NB_ACUMEN = 4329;
	public static final int NB_CONCENTRATION = 4330;
	public static final int NB_EMPOWER = 4331;

	// Buff potions sold by grocers.
	public static final int HASTE_POTION = 734; // movement speed, skill 2011 SPEED_UP
	public static final int POTION_OF_ALACRITY = 735; // attack speed, skill 2012 ATTACK_TIME_DOWN
	public static final int MAGIC_HASTE_POTION = 6035; // casting speed, skill 2169 CASTING_TIME_DOWN

	public enum HuntDecision
	{
		/** Key buffs are up (or cannot be had): hunt normally. */
		HUNT,
		/** Key buffs missing and the phantom is in or near town: go to the Newbie Guide first. */
		REBUFF_FIRST,
		/** Key buffs missing but far from town: keep hunting, prefer safer mobs. */
		HUNT_CAREFUL,
		/** Key buffs missing: do not pull; go and get buffs (Newbie Guide, buffer partner, party). */
		GET_BUFFS
	}

	// Counters for logs / QA.
	public static final AtomicLong NEWBIE_BUFF_REQUESTS = new AtomicLong();
	public static final AtomicLong NEWBIE_BUFF_RECEIVED = new AtomicLong();
	public static final AtomicLong SELF_BUFFS_CAST = new AtomicLong();
	public static final AtomicLong PARTY_BUFFS_CAST = new AtomicLong();
	public static final AtomicLong BUFF_POTIONS_BOUGHT = new AtomicLong();
	public static final AtomicLong BUFF_POTIONS_USED = new AtomicLong();

	private final Map<Integer, Long> _nextPartyBuffAt = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextPotionAt = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _guideRetryAfter = new ConcurrentHashMap<>();

	private PhantomBuffEngine()
	{
	}

	private static final class Holder
	{
		static final PhantomBuffEngine INSTANCE = new PhantomBuffEngine();
	}

	public static PhantomBuffEngine getInstance()
	{
		return Holder.INSTANCE;
	}

	// ------------------------------------------------------------------ pure rules (unit tested)

	public static boolean isNewbieGuide(int npcId)
	{
		for (int id : NEWBIE_GUIDES)
		{
			if (id == npcId)
			{
				return true;
			}
		}
		return false;
	}

	/** @return true when the Newbie Guide's SupportMagic would buff a character of this level and class tier (classTier 3 = 3rd class). */
	public static boolean newbieBuffEligible(int level, int classTier)
	{
		return (level >= NEWBIE_BUFF_MIN_LEVEL) && (level <= NEWBIE_BUFF_MAX_LEVEL) && (classTier != 3);
	}

	/**
	 * The buffs the Newbie Guide casts at this level, exactly as SupportMagic decides them.
	 * @param level character level
	 * @param beginnerMage in category BEGINNER_MAGE (human/elf/dark elf mystics; orc mystics get the fighter set)
	 * @return skill ids
	 */
	public static int[] expectedNewbieBuffs(int level, boolean beginnerMage)
	{
		if ((level < NEWBIE_BUFF_MIN_LEVEL) || (level > NEWBIE_BUFF_MAX_LEVEL))
		{
			return new int[0];
		}
		final List<Integer> out = new ArrayList<>();
		if ((level >= 8) && (level <= 24))
		{
			out.add(NB_WIND_WALK);
		}
		if ((level >= 11) && (level <= 23))
		{
			out.add(NB_SHIELD);
		}
		if (beginnerMage)
		{
			if ((level >= 12) && (level <= 22))
			{
				out.add(NB_BLESS_SOUL);
			}
			if ((level >= 13) && (level <= 21))
			{
				out.add(NB_ACUMEN);
			}
			if ((level >= 14) && (level <= 20))
			{
				out.add(NB_CONCENTRATION);
			}
			if ((level >= 15) && (level <= 19))
			{
				out.add(NB_EMPOWER);
			}
		}
		else
		{
			if ((level >= 12) && (level <= 22))
			{
				out.add(NB_BLESS_BODY);
			}
			if ((level >= 13) && (level <= 21))
			{
				out.add(NB_VAMPIRIC);
			}
			if ((level >= 14) && (level <= 20))
			{
				out.add(NB_REGEN);
			}
			if ((level >= 15) && (level <= 19))
			{
				out.add(NB_HASTE);
			}
		}
		final int[] arr = new int[out.size()];
		for (int i = 0; i < arr.length; i++)
		{
			arr[i] = out.get(i);
		}
		return arr;
	}

	/** @return true if a buff with this remaining time (seconds, &lt;= 0 when absent) is missing or about to expire. */
	public static boolean missingOrExpiring(int remainingSeconds, int refreshSeconds)
	{
		return remainingSeconds <= Math.max(0, refreshSeconds);
	}

	/**
	 * Hunting decision before a pull.
	 * @param keyBuffsMissing the key buffs this phantom could get (Newbie Guide / party buffer) are missing
	 * @param buffSourceReachable a guide or buffer that can give them is in or near the current town
	 * @param inOrNearTown the phantom is in or near town
	 */
	public static HuntDecision decideHunt(boolean keyBuffsMissing, boolean buffSourceReachable, boolean inOrNearTown)
	{
		if (!keyBuffsMissing)
		{
			return HuntDecision.HUNT;
		}
		if (inOrNearTown && buffSourceReachable)
		{
			return HuntDecision.REBUFF_FIRST;
		}
		// Never hunt unbuffed, even far from town.
		return HuntDecision.GET_BUFFS;
	}

	/**
	 * Whether a buff potion is worth buying: affordable and leaving the reserve for shots, healing potions and scrolls.
	 * @param adena the phantom's adena
	 * @param price potion price
	 * @param reserve adena kept for essentials
	 */
	public static boolean canAffordBuffPotion(long adena, long price, long reserve)
	{
		return (price > 0) && (adena >= (price + Math.max(0, reserve)));
	}

	public enum BufferKind
	{
		NONE,
		/** Single-target buffers: Prophet, Elven Elder, Shillien Elder (+ 3rd classes). */
		PROPHET,
		/** Dances. */
		BLADEDANCER,
		/** Songs. */
		SWORDSINGER,
		/** Orc mystic chants. */
		WARCRYER,
		/** Orc overlord Pa'agrio buffs. */
		OVERLORD
	}

	public static BufferKind bufferKind(PlayerClass pc)
	{
		if (pc == null)
		{
			return BufferKind.NONE;
		}
		return switch (pc)
		{
			case CLERIC, PROPHET, HIEROPHANT, ORACLE, ELDER, EVA_SAINT, SHILLIEN_ORACLE, SHILLIEN_ELDER, SHILLIEN_SAINT -> BufferKind.PROPHET;
			case BLADEDANCER, SPECTRAL_DANCER -> BufferKind.BLADEDANCER;
			case SWORDSINGER, SWORD_MUSE -> BufferKind.SWORDSINGER;
			case ORC_MAGE, ORC_SHAMAN, WARCRYER, DOOMCRYER -> BufferKind.WARCRYER;
			case OVERLORD, DOMINATOR -> BufferKind.OVERLORD;
			default -> BufferKind.NONE;
		};
	}

	// Prophet-type single target buffs, in priority order.
	static final int[] PROPHET_WARRIOR_SET =
	{
		1204, // Wind Walk
		1068, // Might
		1040, // Shield
		1086, // Haste
		1240, // Guidance
		1077, // Focus
		1242, // Death Whisper
		1045, // Blessed Body
		1268, // Vampiric Rage
		1036, // Magic Barrier
		1388, // Greater Might
		1389 // Greater Shield
	};
	static final int[] PROPHET_MAGE_SET =
	{
		1204, // Wind Walk
		1040, // Shield
		1059, // Empower
		1085, // Acumen
		1078, // Concentration
		1303, // Wild Magic
		1048, // Blessed Soul
		1036, // Magic Barrier
		1035 // Mental Shield
	};
	static final int[] BLADEDANCER_DANCES =
	{
		271, // Dance of the Warrior
		275, // Dance of Fury
		274, // Dance of Fire
		310, // Dance of the Vampire
		272, // Dance of Inspiration
		276, // Dance of Concentration
		273, // Dance of the Mystic
		277, // Dance of Light
		311, // Dance of Protection
		365 // Siren's Dance
	};
	static final int[] SWORDSINGER_SONGS =
	{
		269, // Song of Hunter
		264, // Song of Earth
		268, // Song of Wind
		267, // Song of Warding
		304, // Song of Vitality
		349, // Song of Renewal
		270, // Song of Invocation
		265, // Song of Life
		364, // Song of Champion
		363 // Song of Meditation
	};
	static final int[] WARCRYER_CHANTS =
	{
		1007, // Chant of Battle
		1009, // Chant of Shielding
		1251, // Chant of Fury
		1310, // Chant of Vampire
		1006, // Chant of Fire
		1252, // Chant of Evasion
		1309, // Chant of Eagle
		1308, // Chant of Predator
		1253, // Chant of Rage
		1362 // Chant of Spirit
	};
	static final int[] OVERLORD_BUFFS =
	{
		1007, // Chant of Battle
		1009, // Chant of Shielding
		1251, // Chant of Fury
		1310, // Chant of Vampire
		1252 // Chant of Evasion
	};

	/** @return the buff set a buffer of this kind gives a member (warrior or mage set for Prophet-type buffers). */
	public static int[] partyBuffSet(BufferKind kind, boolean memberIsMage)
	{
		return switch (kind)
		{
			case PROPHET -> memberIsMage ? PROPHET_MAGE_SET : PROPHET_WARRIOR_SET;
			case BLADEDANCER -> BLADEDANCER_DANCES;
			case SWORDSINGER -> SWORDSINGER_SONGS;
			case WARCRYER -> WARCRYER_CHANTS;
			case OVERLORD -> OVERLORD_BUFFS;
			default -> new int[0];
		};
	}

	/** Buff potions a phantom of this kind wants, in priority order. */
	public static int[] wantedBuffPotions(boolean mage)
	{
		return mage ? new int[]
		{
			MAGIC_HASTE_POTION,
			HASTE_POTION
		} : new int[]
		{
			POTION_OF_ALACRITY,
			HASTE_POTION
		};
	}

	/** Skill (effect) given by a buff potion. */
	public static int buffPotionSkill(int itemId)
	{
		return switch (itemId)
		{
			case HASTE_POTION -> 2011;
			case POTION_OF_ALACRITY -> 2012;
			case MAGIC_HASTE_POTION -> 2169;
			default -> 0;
		};
	}

	// ------------------------------------------------------------------ helpers

	/** Remaining seconds of a buff on the player, 0 if absent. */
	public static int remainingSeconds(Player player, int skillId)
	{
		if ((player == null) || (player.getEffectList() == null))
		{
			return 0;
		}
		final BuffInfo info = player.getEffectList().getBuffInfoBySkillId(skillId);
		return info == null ? 0 : Math.max(0, info.getTime());
	}

	/** @return true if the player has any buff with the same abnormal type (e.g. Wind Walk or a Haste Potion, both SPEED_UP). */
	public static boolean hasAbnormalLike(Player player, int skillId)
	{
		final Skill skill = org.l2jmobius.gameserver.data.xml.SkillData.getInstance().getSkill(skillId, 1);
		if ((skill == null) || (player.getEffectList() == null))
		{
			return player.isAffectedBySkill(skillId);
		}
		final EffectList list = player.getEffectList();
		for (BuffInfo info : list.getBuffs())
		{
			if ((info != null) && (info.getSkill() != null) && (info.getSkill().getAbnormalType() == skill.getAbnormalType()))
			{
				return true;
			}
		}
		return false;
	}

	public static boolean isBeginnerMage(Player player)
	{
		return CategoryData.getInstance().isInCategory(CategoryType.BEGINNER_MAGE, player.getPlayerClass().getId());
	}

	/** Number of active buffs on the player. */
	public static int buffCount(Player player)
	{
		return (player.getEffectList() == null) ? 0 : player.getEffectList().getBuffs().size();
	}

	// ------------------------------------------------------------------ Newbie Helper

	/** @return true if this phantom is in the Newbie Guide buff range and misses (or is about to lose) a buff the guide gives at its level. */
	public boolean needsNewbieBuff(Player player)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.NEWBIE_HELPER_BUFFS_ENABLED || (player == null) || player.isDead())
		{
			return false;
		}
		final int level = player.getLevel();
		if (!newbieBuffEligible(level, player.getPlayerClass().level()))
		{
			return false;
		}
		final Long retry = _guideRetryAfter.get(player.getObjectId());
		if ((retry != null) && (System.currentTimeMillis() < retry))
		{
			return false;
		}
		for (int id : expectedNewbieBuffs(level, isBeginnerMage(player)))
		{
			if (missingOrExpiring(remainingSeconds(player, id), PhantomConfig.BUFF_REFRESH_SECONDS))
			{
				return true;
			}
		}
		return false;
	}

	/** Nearest spawned Newbie Guide around the player within radius, or null. */
	public Npc findNearbyGuide(Player player, int radius)
	{
		Npc best = null;
		double bestDist = Double.MAX_VALUE;
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, radius))
		{
			if ((npc == null) || npc.isDead() || !npc.isSpawned() || !isNewbieGuide(npc.getId()))
			{
				continue;
			}
			final double d = player.calculateDistance2D(npc);
			if (d < bestDist)
			{
				bestDist = d;
				best = npc;
			}
		}
		if (best == null)
		{
			// Not in the visible range: resolve from the live spawn table so the phantom can still walk to the guide.
			best = findSpawnedGuide(player, radius);
		}
		return best;
	}

	/** Towns where a lv8-25 phantom can stand and must be able to reach a Newbie Guide on foot. */
	public static final String[] NEWBIE_GUIDE_TOWNS =
	{
		"talkingisland", "elven", "darkelven", "orc", "dwarven", "gludin", "gludio"
	};

	/**
	 * Startup self-check: for every racial starter village and town a lv8-25 phantom can be in, a Newbie Guide must be
	 * resolvable from the live spawns near the town point and reachable on foot (geodata path). Logs a WARNING per gap.
	 * @return number of gaps
	 */
	public int selfCheckNewbieGuides()
	{
		int gaps = 0;
		final org.l2jmobius.gameserver.geoengine.GeoEngine geo = org.l2jmobius.gameserver.geoengine.GeoEngine.getInstance();
		for (String town : NEWBIE_GUIDE_TOWNS)
		{
			final org.l2jmobius.gameserver.entity.Location c = PhantomConfig.TOWNS.get(town);
			if (c == null)
			{
				gaps++;
				LOGGER.warning("Phantoms: Newbie Guide self-check: town " + town + " is not configured.");
				continue;
			}
			Npc guide = null;
			double best = Double.MAX_VALUE;
			for (int id : NEWBIE_GUIDES)
			{
				for (org.l2jmobius.gameserver.entity.spawns.Spawn sp : org.l2jmobius.gameserver.data.SpawnTable.getInstance().getSpawns(id))
				{
					final Npc npc = sp.getLastSpawn();
					if ((npc == null) || !npc.isSpawned())
					{
						continue;
					}
					final double d = Math.hypot(npc.getX() - c.getX(), npc.getY() - c.getY());
					if ((d <= 6000) && (d < best))
					{
						best = d;
						guide = npc;
					}
				}
			}
			if (guide == null)
			{
				gaps++;
				LOGGER.warning("Phantoms: Newbie Guide self-check: no spawned Newbie Guide within 6000 of " + town + ".");
				continue;
			}
			final org.l2jmobius.gameserver.entity.Location reached = geo.getValidLocation(c.getX(), c.getY(), c.getZ(), guide.getX(), guide.getY(), guide.getZ(), 0);
			final boolean path = !geo.hasGeo(c.getX(), c.getY()) || geo.canMoveToTarget(c.getX(), c.getY(), c.getZ(), guide.getX(), guide.getY(), guide.getZ(), 0)
				|| ((reached != null) && (Math.hypot(reached.getX() - guide.getX(), reached.getY() - guide.getY()) < 250));
			if (!path)
			{
				gaps++;
				LOGGER.warning("Phantoms: Newbie Guide self-check: guide " + guide.getId() + " in " + town + " is not reachable on foot from the town point (" + (int) best + " away).");
			}
			else
			{
				LOGGER.info("Phantoms: Newbie Guide self-check: " + town + " -> guide " + guide.getId() + " (" + (int) best + " away), reachable.");
			}
		}
		if (gaps == 0)
		{
			LOGGER.info("Phantoms: Newbie Guide self-check passed for " + NEWBIE_GUIDE_TOWNS.length + " towns.");
		}
		return gaps;
	}

	/** Nearest spawned Newbie Guide from the spawn table within radius (independent of visibility). */
	public Npc findSpawnedGuide(Player player, int radius)
	{
		Npc best = null;
		double bestDist = Double.MAX_VALUE;
		for (int id : NEWBIE_GUIDES)
		{
			for (org.l2jmobius.gameserver.entity.spawns.Spawn sp : org.l2jmobius.gameserver.data.SpawnTable.getInstance().getSpawns(id))
			{
				final Npc npc = sp.getLastSpawn();
				if ((npc == null) || npc.isDead() || !npc.isSpawned() || (npc.getInstanceId() != player.getInstanceId()))
				{
					continue;
				}
				final double d = player.calculateDistance2D(npc);
				if ((d <= radius) && (d < bestDist))
				{
					bestDist = d;
					best = npc;
				}
			}
		}
		return best;
	}

	/**
	 * Standing in front of a Newbie Guide: ask for support magic exactly like a player's clicks (talk, "Receive help from beneficial magic",
	 * "Receive supplemental magic"). The server's SupportMagic bypass handler makes the NPC cast its buffs.
	 * @return true if the request was sent to the handler
	 */
	public boolean requestNewbieSupport(Player player, Npc guide)
	{
		if ((player == null) || (guide == null) || !isNewbieGuide(guide.getId()) || player.isDead())
		{
			return false;
		}
		if (player.isSitting())
		{
			player.standUp();
		}
		if (!guide.canInteract(player))
		{
			return false;
		}
		player.setTarget(guide);
		player.setLastFolkNPC(guide);
		// Talking to the guide (first talk / chat window), as a client does before the dialog links.
		guide.onAction(player, false);
		ensureNoviceCharacter(player);
		final IBypassHandler link = BypassHandler.getInstance().getHandler("Link");
		if (link != null)
		{
			link.onCommand("Link default/SupportMagic.htm", player, guide);
		}
		final IBypassHandler support = BypassHandler.getInstance().getHandler("SupportMagic");
		if (support == null)
		{
			LOGGER.warning("Phantoms: SupportMagic bypass handler is not loaded; " + player.getName() + " cannot get Newbie Guide buffs.");
			return false;
		}
		NEWBIE_BUFF_REQUESTS.incrementAndGet();
		final int before = countExpectedNewbieBuffs(player);
		support.onCommand("SupportMagic", player, guide);
		final int after = countExpectedNewbieBuffs(player);
		if (after > before)
		{
			NEWBIE_BUFF_RECEIVED.incrementAndGet();
			LOGGER.info("Phantoms: " + player.getName() + " (lv" + player.getLevel() + ") got Newbie Guide support magic at NPC " + guide.getId() + " (" + before + " -> " + after + " beginner buffs).");
		}
		else
		{
			// The NPC casts with a cast time; count it shortly after, and do not loop on a guide that refused.
			_guideRetryAfter.put(player.getObjectId(), System.currentTimeMillis() + 60_000L);
		}
		return true;
	}

	/** Counts the beginner buffs the guide gives at this level that are currently on the player. */
	public int countExpectedNewbieBuffs(Player player)
	{
		int n = 0;
		for (int id : expectedNewbieBuffs(player.getLevel(), isBeginnerMage(player)))
		{
			if (player.isAffectedBySkill(id))
			{
				n++;
			}
		}
		return n;
	}

	/**
	 * Retail rule: support magic is for the "novice character", the first character of an account. All phantoms share the service account
	 * {@code #phantoms}, so only the very first phantom ever created would be flagged novice. Each phantom stands for a separate player, so a
	 * phantom that is not flagged gets the flag its own first character would have. Nothing else is changed and no buff is granted here.
	 */
	private static void ensureNoviceCharacter(Player player)
	{
		if (PhantomConfig.NEWBIE_HELPER_TREAT_PHANTOMS_AS_NOVICES && PhantomManager.isPhantom(player) && !player.isNewbie())
		{
			player.setNewbie(true);
		}
	}

	/** Called after a guide visit: if the buffs arrived, clear the retry timer. */
	public void noteGuideResult(Player player)
	{
		if (countExpectedNewbieBuffs(player) > 0)
		{
			_guideRetryAfter.remove(player.getObjectId());
		}
	}

	// ------------------------------------------------------------------ self buffs

	/**
	 * Keeps the phantom's own learned self-buffs up (before a pull). Casts one missing or expiring self-buff per call through useMagic.
	 * @return true if a buff was cast (the phantom is busy casting)
	 */
	public boolean maintainSelfBuffs(Player player)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.SELF_BUFFS_ENABLED || (player == null) || player.isDead() || player.isCastingNow())
		{
			return false;
		}
		for (Skill s : player.getAllSkills())
		{
			if (!isSelfBuff(player, s))
			{
				continue;
			}
			final int remaining = remainingSeconds(player, s.getId());
			if (!missingOrExpiring(remaining, Math.min(PhantomConfig.BUFF_REFRESH_SECONDS, Math.max(10, s.getAbnormalTime() / 10))))
			{
				continue;
			}
			if (CombatHelpers.castOnSelf(player, s.getId()))
			{
				SELF_BUFFS_CAST.incrementAndGet();
				return true;
			}
		}
		return false;
	}

	private static boolean isSelfBuff(Player player, Skill s)
	{
		return (s != null) && CombatHelpers.canCast(player, s.getId()) && (s.getTargetType() == org.l2jmobius.gameserver.mechanics.skill.targets.TargetType.SELF) && s.isContinuous() && !s.isDebuff() && !s.isDamage() && !s.isToggle() && (s.getReuseDelay() <= 60_000) && (s.getAbnormalTime() >= 60);
	}

	// ------------------------------------------------------------------ party buffers

	/**
	 * A buffer phantom in a party buffs its members (warrior or mage set), songs/dances/chants for the party, re-buffing before expiry.
	 * One cast per call.
	 * @return true if a buff was cast
	 */
	public boolean tickPartyBuffs(Player player, long now)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.PARTY_BUFFS_ENABLED || (player == null) || player.isDead() || player.isCastingNow() || !player.isInParty() || (player.getParty() == null))
		{
			return false;
		}
		final BufferKind kind = bufferKind(player.getPlayerClass());
		if (kind == BufferKind.NONE)
		{
			return false;
		}
		final Long next = _nextPartyBuffAt.get(player.getObjectId());
		if ((next != null) && (now < next))
		{
			return false;
		}
		final List<Player> members = player.getParty().getMembers();
		final int refresh = PhantomConfig.BUFF_REFRESH_SECONDS;
		if (kind == BufferKind.PROPHET)
		{
			// Members missing the most important buffs first: scan by buff priority, then by member.
			for (int pass = 0; pass < 2; pass++)
			{
				final int[] order = pass == 0 ? PROPHET_WARRIOR_SET : PROPHET_MAGE_SET;
				for (int skillId : order)
				{
					if (player.getKnownSkill(skillId) == null)
					{
						continue;
					}
					for (Player m : members)
					{
						if ((m == null) || m.isDead() || (player.calculateDistance2D(m) > 900))
						{
							continue;
						}
						final int[] set = partyBuffSet(kind, m.isMageClass());
						if (!contains(set, skillId))
						{
							continue;
						}
						if (missingOrExpiring(remainingSeconds(m, skillId), refresh) && !hasStrongerSameType(m, skillId))
						{
							if (CombatHelpers.castOnTarget(player, m, skillId))
							{
								PARTY_BUFFS_CAST.incrementAndGet();
								_nextPartyBuffAt.put(player.getObjectId(), now + 1500L);
								return true;
							}
						}
					}
				}
			}
		}
		else
		{
			// Songs, dances and chants are party-wide: keep them on the buffer itself (they cover the party).
			for (int skillId : partyBuffSet(kind, false))
			{
				if (player.getKnownSkill(skillId) == null)
				{
					continue;
				}
				final Skill s = player.getKnownSkill(skillId);
				final int songRefresh = Math.min(refresh, Math.max(10, s.getAbnormalTime() / 6));
				if (missingOrExpiring(remainingSeconds(player, skillId), songRefresh) && CombatHelpers.castOnSelf(player, skillId))
				{
					PARTY_BUFFS_CAST.incrementAndGet();
					_nextPartyBuffAt.put(player.getObjectId(), now + 1500L);
					return true;
				}
			}
		}
		_nextPartyBuffAt.put(player.getObjectId(), now + 5000L);
		return false;
	}

	private static boolean contains(int[] arr, int v)
	{
		for (int a : arr)
		{
			if (a == v)
			{
				return true;
			}
		}
		return false;
	}

	/** A buff of the same abnormal type from another source (e.g. Newbie Guide Wind Walk) is already on the member. */
	private static boolean hasStrongerSameType(Player m, int skillId)
	{
		return !m.isAffectedBySkill(skillId) && hasAbnormalLike(m, skillId);
	}

	// ------------------------------------------------------------------ buff potions

	/** In town: buy buff potions with own adena when affordable (never free, keeps a reserve for essentials). */
	public void buyBuffPotions(Player player)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.BUFF_POTIONS_ENABLED || (player == null))
		{
			return;
		}
		for (int itemId : wantedBuffPotions(player.getPlayerClass().isMage()))
		{
			final int have = PhantomEconomy.count(player, itemId);
			if (have >= PhantomConfig.BUFF_POTION_STOCK)
			{
				continue;
			}
			final int price = PhantomEconomy.basePrice(itemId);
			final int want = PhantomConfig.BUFF_POTION_STOCK - have;
			int bought = 0;
			for (int i = 0; i < want; i++)
			{
				if (!canAffordBuffPotion(player.getAdena(), price, PhantomConfig.BUFF_POTION_RESERVE_ADENA))
				{
					break;
				}
				// Live-player-like: buff potions are bought only at a shop NPC next to the phantom.
				final int got = (PhantomConfig.GEAR_NPC_TRADE_ENABLED && PhantomConfig.GEAR_PROGRESSION_ENABLED) ? PhantomGearProgression.buyFromNpc(player, itemId, 1, PhantomConfig.BUFF_POTION_RESERVE_ADENA) : PhantomEconomy.buy(player, itemId, 1, price);
				if (got <= 0)
				{
					break;
				}
				bought++;
			}
			if (bought > 0)
			{
				BUFF_POTIONS_BOUGHT.addAndGet(bought);
			}
		}
	}

	/** Before a pull: drink a buff potion if its effect (same abnormal type) is not already on the phantom. */
	public boolean useBuffPotionIfUseful(Player player, long now)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.BUFF_POTIONS_ENABLED || (player == null) || player.isDead() || player.isCastingNow())
		{
			return false;
		}
		final Long next = _nextPotionAt.get(player.getObjectId());
		if ((next != null) && (now < next))
		{
			return false;
		}
		_nextPotionAt.put(player.getObjectId(), now + 10_000L);
		for (int itemId : wantedBuffPotions(player.getPlayerClass().isMage()))
		{
			final Item item = player.getInventory().getItemByItemId(itemId);
			if (item == null)
			{
				continue;
			}
			final int skillId = buffPotionSkill(itemId);
			if ((skillId <= 0) || hasAbnormalLike(player, skillId))
			{
				continue;
			}
			final int reuse = item.getReuseDelay();
			if ((reuse > 0) && (player.getItemRemainingReuseTime(item.getObjectId()) > 0))
			{
				continue;
			}
			final IItemHandler handler = ItemHandler.getInstance().getHandler(item.getEtcItem());
			if ((handler != null) && handler.onItemUse(player, item, false))
			{
				if (reuse > 0)
				{
					player.addTimeStampItem(item, reuse);
				}
				BUFF_POTIONS_USED.incrementAndGet();
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------ hunting

	/** @return true if the phantom stands in a town (peace zone) or within BuffTownRadius of its home town centre. */
	public boolean inOrNearTown(Player player, String homeTown)
	{
		if (player.isInsideZone(ZoneId.PEACE))
		{
			return true;
		}
		final org.l2jmobius.gameserver.entity.Location town = homeTown == null ? null : PhantomConfig.TOWNS.get(homeTown);
		return (town != null) && (player.calculateDistance2D(town) <= PhantomConfig.BUFF_TOWN_RADIUS);
	}

	/** Hunting decision for this phantom right now. */
	public HuntDecision huntDecision(Player player, String homeTown)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || (player == null))
		{
			return HuntDecision.HUNT;
		}
		final boolean needs = needsNewbieBuff(player);
		final boolean reachable = needs && (findNearbyGuide(player, PhantomConfig.BUFF_TOWN_RADIUS * 2) != null);
		return decideHunt(needs, reachable, inOrNearTown(player, homeTown));
	}

	public void remove(int objectId)
	{
		_nextPartyBuffAt.remove(objectId);
		_nextPotionAt.remove(objectId);
		_guideRetryAfter.remove(objectId);
	}

	public static String stats()
	{
		return "Buffs: newbieRequests=" + NEWBIE_BUFF_REQUESTS.get() + " newbieReceived=" + NEWBIE_BUFF_RECEIVED.get() + " selfBuffs=" + SELF_BUFFS_CAST.get() + " partyBuffs=" + PARTY_BUFFS_CAST.get() + " potionsBought=" + BUFF_POTIONS_BOUGHT.get() + " potionsUsed=" + BUFF_POTIONS_USED.get();
	}

	// ------------------------------------------------------------------ buffer sources & pre-pull gate

	public enum BuffSource
	{
		/** Below the Newbie Guide range and no buffs exist for the character yet. */
		NONE_AVAILABLE_YET,
		NEWBIE_GUIDE,
		/** The phantom is itself a buffer class and buffs itself. */
		SELF_BUFFER,
		PARTY_BUFFER,
		/** No buffer: must get one before hunting. */
		MISSING
	}

	/** Level from which the Newbie Guide no longer buffs (26). */
	public static final int BUFFER_REQUIRED_FROM_LEVEL = NEWBIE_BUFF_MAX_LEVEL + 1;

	public static boolean isBufferClass(PlayerClass pc)
	{
		return bufferKind(pc) != BufferKind.NONE;
	}

	/** Preferred buffer classes for a member: Prophet line for fighters/orcs/dwarves, Elder lines for elf/dark elf mystics. */
	public static boolean preferredBufferFor(PlayerClass member, PlayerClass buffer)
	{
		final BufferKind bk = bufferKind(buffer);
		if (bk == BufferKind.NONE)
		{
			return false;
		}
		if (member == null)
		{
			return true;
		}
		final boolean elfMystic = switch (member)
		{
			case ELVEN_MAGE, ELVEN_WIZARD, SPELLSINGER, MYSTIC_MUSE, ELEMENTAL_SUMMONER, ELEMENTAL_MASTER, ORACLE, ELDER, EVA_SAINT -> true;
			default -> false;
		};
		final boolean darkMystic = switch (member)
		{
			case DARK_MAGE, DARK_WIZARD, SPELLHOWLER, STORM_SCREAMER, PHANTOM_SUMMONER, SPECTRAL_MASTER, SHILLIEN_ORACLE, SHILLIEN_ELDER, SHILLIEN_SAINT -> true;
			default -> false;
		};
		if (elfMystic)
		{
			return (buffer == PlayerClass.ORACLE) || (buffer == PlayerClass.ELDER) || (buffer == PlayerClass.EVA_SAINT) || (bk == BufferKind.PROPHET);
		}
		if (darkMystic)
		{
			return (buffer == PlayerClass.SHILLIEN_ORACLE) || (buffer == PlayerClass.SHILLIEN_ELDER) || (buffer == PlayerClass.SHILLIEN_SAINT) || (bk == BufferKind.PROPHET);
		}
		return true;
	}

	/**
	 * Pure rule: which buff source a phantom of this level must have.
	 * @param level phantom level
	 * @param selfBuffer the phantom is a buffer class
	 * @param partyHasBuffer a buffer is in the phantom's party
	 */
	public static BuffSource requiredSource(int level, int classTier, boolean selfBuffer, boolean partyHasBuffer)
	{
		if (selfBuffer && (level >= 7))
		{
			return BuffSource.SELF_BUFFER;
		}
		if (partyHasBuffer && (level >= BUFFER_REQUIRED_FROM_LEVEL))
		{
			return BuffSource.PARTY_BUFFER;
		}
		if (newbieBuffEligible(level, classTier))
		{
			return partyHasBuffer ? BuffSource.PARTY_BUFFER : BuffSource.NEWBIE_GUIDE;
		}
		if (level < NEWBIE_BUFF_MIN_LEVEL)
		{
			return partyHasBuffer ? BuffSource.PARTY_BUFFER : BuffSource.NONE_AVAILABLE_YET;
		}
		if (partyHasBuffer)
		{
			return BuffSource.PARTY_BUFFER;
		}
		return BuffSource.MISSING;
	}

	/** Core buffs (by abnormal type group) a level 26+ phantom must have before pulling. */
	public static int[] coreBuffsFor(boolean mage)
	{
		return mage ? new int[]
		{
			1204, // Wind Walk
			1040, // Shield
			1059, // Empower
			1085 // Acumen
		} : new int[]
		{
			1204, // Wind Walk
			1068, // Might
			1040, // Shield
			1086 // Haste
		};
	}

	/**
	 * Core buffs for this phantom: the Dot buff needs for its archetype (required first), falling back to the legacy mage/warrior set.
	 */
	public static int[] coreBuffsFor(Player p)
	{
		if ((p != null) && PhantomGearProgression.buffDataEnabled())
		{
			final int[] dot = PhantomGearProgression.wantedBuffs(p, Math.max(p.getLevel(), 40));
			if (dot.length >= CORE_BUFFS_REQUIRED)
			{
				return dot.length > 8 ? java.util.Arrays.copyOf(dot, 8) : dot;
			}
		}
		return coreBuffsFor((p != null) && p.getPlayerClass().isMage());
	}
	
	/** Minimum core buffs that must be active for a lv26+ phantom (of the core set). */
	public static final int CORE_BUFFS_REQUIRED = 2;

	public static boolean coreBuffsSatisfied(int activeCoreBuffs, int required)
	{
		return activeCoreBuffs >= required;
	}

	/** Shot grade index for a weapon crystal grade: 0 NG, 1 D, 2 C, 3 B, 4 A, 5 S. */
	public static int shotGradeIndex(String crystalType)
	{
		if (crystalType == null)
		{
			return 0;
		}
		return switch (crystalType)
		{
			case "D" -> 1;
			case "C" -> 2;
			case "B" -> 3;
			case "A" -> 4;
			case "S", "S80", "S84" -> 5;
			default -> 0;
		};
	}

	static final int[] SOULSHOT_BY_GRADE = { 1835, 1463, 1464, 1465, 1466, 1467 };
	static final int[] BLESSED_SPIRITSHOT_BY_GRADE = { 3947, 3948, 3949, 3950, 3951, 3952 };

	public static int shotForGrade(int gradeIndex, boolean mage)
	{
		final int[] t = mage ? BLESSED_SPIRITSHOT_BY_GRADE : SOULSHOT_BY_GRADE;
		return t[Math.max(0, Math.min(t.length - 1, gradeIndex))];
	}

	public enum PullBlock
	{
		NONE,
		BUFFS,
		NO_BUFFER,
		SHOTS,
		POTIONS
	}

	/**
	 * Pure pre-pull gate.
	 * @param buffsOk required buff set active with enough remaining time
	 * @param bufferMissing level 26+ and no buffer source
	 * @param shotsOk correct-grade shots in inventory and auto-shot enabled
	 * @param potionsOk healing potions (and SoE) stocked
	 * @param canAffordSupplies the phantom can afford the missing supplies (otherwise it may farm cheap mobs to earn adena)
	 */
	public static PullBlock prePullGate(boolean buffsOk, boolean bufferMissing, boolean shotsOk, boolean potionsOk, boolean canAffordSupplies)
	{
		if (bufferMissing)
		{
			return PullBlock.NO_BUFFER;
		}
		if (!buffsOk)
		{
			return PullBlock.BUFFS;
		}
		if (!shotsOk && canAffordSupplies)
		{
			return PullBlock.SHOTS;
		}
		if (!potionsOk && canAffordSupplies)
		{
			return PullBlock.POTIONS;
		}
		return PullBlock.NONE;
	}

	private final Map<Integer, Integer> _bufferOf = new ConcurrentHashMap<>(); // farmer -> buffer
	private final Map<Integer, Integer> _clientOf = new ConcurrentHashMap<>(); // buffer -> farmer
	public static final AtomicLong BUFFER_PAIRS = new AtomicLong();
	public static final AtomicLong PULLS_BLOCKED = new AtomicLong();

	public boolean partyHasBuffer(Player p)
	{
		if (!p.isInParty() || (p.getParty() == null))
		{
			return false;
		}
		for (Player m : p.getParty().getMembers())
		{
			if ((m != null) && (m != p) && m.isOnline() && !m.isDead() && isBufferClass(m.getPlayerClass()) && (m.getLevel() >= 20) && (Math.abs(m.getLevel() - p.getLevel()) <= 9))
			{
				return true;
			}
		}
		return false;
	}

	public BuffSource sourceOf(Player p)
	{
		return requiredSource(p.getLevel(), p.getPlayerClass().level(), isBufferClass(p.getPlayerClass()), partyHasBuffer(p));
	}

	/** Count of core buffs active with more than the refresh threshold left (same abnormal type counts, e.g. buff potions / beginner buffs). */
	public int activeCoreBuffs(Player p)
	{
		int n = 0;
		for (int id : coreBuffsFor(p))
		{
			if (p.isAffectedBySkill(id) ? !missingOrExpiring(remainingSeconds(p, id), PhantomConfig.BUFF_REFRESH_SECONDS) : hasAbnormalLike(p, id))
			{
				n++;
			}
		}
		return n;
	}

	/** Expected shot id for the equipped weapon grade (uses beginner 5789/5790 when NG and carried). */
	public static int expectedShot(Player p)
	{
		final var w = p.getActiveWeaponItem();
		final int grade = (w == null) ? 0 : shotGradeIndex(w.getCrystalType().name());
		if (grade == 0)
		{
			final int beginner = p.getPlayerClass().isMage() ? PhantomGear.NEWBIE_SPIRITSHOT : PhantomGear.NEWBIE_SOULSHOT;
			if (PhantomEconomy.count(p, beginner) > 0)
			{
				return beginner;
			}
		}
		return shotForGrade(grade, p.getPlayerClass().isMage());
	}

	public static boolean shotsOk(Player p)
	{
		if (!PhantomConfig.USE_SHOTS)
		{
			return true;
		}
		final int shot = expectedShot(p);
		if (PhantomEconomy.count(p, shot) <= 0)
		{
			return false;
		}
		if (!p.getAutoSoulShot().contains(shot))
		{
			p.addAutoSoulShot(shot);
			p.rechargeShots(true, true);
		}
		return p.getAutoSoulShot().contains(shot);
	}

	public static boolean potionsOk(Player p)
	{
		final int hp = PhantomGear.potionFor(p);
		return (PhantomEconomy.count(p, hp) > 0) && (PhantomEconomy.count(p, PhantomGear.SOE) > 0);
	}

	static long suppliesCost(Player p)
	{
		final int shot = expectedShot(p);
		return ((long) PhantomEconomy.basePrice(shot) * 50) + ((long) PhantomEconomy.basePrice(PhantomGear.potionFor(p)) * 5) + PhantomEconomy.basePrice(PhantomGear.SOE);
	}

	static boolean canAffordSupplies(Player p)
	{
		return (p.getAdena() + sellableLootValue(p)) >= suppliesCost(p);
	}

	/** Pure check: adena plus expected NPC sale value of sellable loot covers basic supplies. */
	public static boolean canCoverSupplies(long adena, long sellableLootAdena, long suppliesCost)
	{
		return (adena + sellableLootAdena) >= suppliesCost;
	}

	/** Expected NPC sale value (adena) of loot items that sellLoot() would actually sell. */
	static long sellableLootValue(Player p)
	{
		long total = 0;
		for (Item item : p.getInventory().getItems())
		{
			if ((item != null) && item.isSellable() && !item.isEquipped() && (item.getId() != PhantomGear.ADENA)
				&& !PhantomGear.keepEndgameCurrency(item.getId()) && (item.getReferencePrice() > 0) && !item.isQuestItem()
				&& !PhantomGear.isFarmSupply(item.getId()) && (item.getEtcItem() != null)
				&& !org.l2jmobius.gameserver.custom.phantom.world.PhantomWeaponCoupons.protect(p, item)
				&& !PhantomCrafting.keepMaterial(p, item.getId()) && (item.getId() != 5588))
			{
				total += (item.getReferencePrice() / 2L) * item.getCount();
			}
		}
		return total;
	}

	/** True if the phantom carries loot worth enough to cover basic supplies. */
	static boolean hasSellableLoot(Player p)
	{
		return sellableLootValue(p) >= suppliesCost(p);
	}

	/** Required buff set check for the phantom's source. */
	public boolean buffsOk(Player p)
	{
		final BuffSource src = sourceOf(p);
		switch (src)
		{
			case NONE_AVAILABLE_YET ->
			{
				return true;
			}
			case NEWBIE_GUIDE ->
			{
				for (int id : expectedNewbieBuffs(p.getLevel(), isBeginnerMage(p)))
				{
					if (missingOrExpiring(remainingSeconds(p, id), PhantomConfig.BUFF_REFRESH_SECONDS))
					{
						return false;
					}
				}
				return true;
			}
			default ->
			{
				return coreBuffsSatisfied(activeCoreBuffs(p), CORE_BUFFS_REQUIRED);
			}
		}
	}

	/**
	 * Pre-pull gate for a phantom. Also fixes what can be fixed on the spot: enables auto-shot, buys supplies is done in town.
	 */
	/**
	 * Whether the pre-pull gate must be evaluated before attacking this mob. Only defence is exempt: the mob targets this
	 * phantom and is attacking. The player's combat flag stays set for seconds after a kill and must not exempt the next pull.
	 */
	public static boolean gateAppliesToAttack(boolean mobTargetsSelf, boolean mobAttackingNow)
	{
		return !(mobTargetsSelf && mobAttackingNow);
	}

	/** Soulshots cannot be used unarmed; the Orc Monk path quest requires fighting unarmed, so SHOTS does not block there. */
	public static boolean shotsRequired(boolean weaponEquipped, boolean questRequiresUnarmed)
	{
		return weaponEquipped || !questRequiresUnarmed;
	}


	/** Group leader returning to town keeps a companion pair or a buffer party together instead of disbanding it. */
	public static boolean keepPartyOnTownReturn(boolean ownCompanionInParty, boolean selfCompanion, boolean partyHasBufferMember, int partySize)
	{
		return ownCompanionInParty || selfCompanion || (partyHasBufferMember && (partySize >= 2));
	}

	/** A main and its buff-capable companion that are not in the same party should be reunited (unless the companion is catching up). */
	public static boolean shouldReuniteCompanion(boolean companionCanBuff, boolean companionCatchUp, boolean sameParty)
	{
		return companionCanBuff && !companionCatchUp && !sameParty;
	}

	/** A non-leader member of a phantom buffer party that is busy with a class/side quest drops the quest and follows the leader. */
	public static boolean shouldDropQuestToFollowParty(boolean inParty, boolean partyLeader, boolean leaderIsPhantom, boolean bufferParty, boolean onQuestTask)
	{
		return inParty && !partyLeader && leaderIsPhantom && bufferParty && onQuestTask;
	}

	/** A buffer-party leader (party of 2+) on a first class-change quest at lv24+ hunts lv12-19 quest mobs; it pauses the quest and farms a level spot with the party. */
	public static boolean shouldDeferUnderleveledQuest(boolean inParty, boolean partyLeader, boolean bufferParty, int partySize, int level, boolean onClassQuest)
	{
		return inParty && partyLeader && bufferParty && (partySize >= 2) && (level >= 24) && (level < 40) && onClassQuest;
	}

	/** Phantoms bound to a buffer companion (the companion itself or a main that owns one) are not picked for random town groups. */
	public static boolean boundToCompanion(boolean selfCompanion, boolean ownsCompanion)
	{
		return selfCompanion || ownsCompanion;
	}

	/** A non-leader member of a phantom buffer party that is not following should go back to following the leader. */
	public static boolean shouldResumePartyFollow(boolean inParty, boolean partyLeader, boolean following, boolean hasOwnTask, boolean leaderIsPhantom, boolean bufferParty)
	{
		return inParty && !partyLeader && !following && !hasOwnTask && leaderIsPhantom && bufferParty;
	}

	public PullBlock checkBeforePull(Player p)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.NEVER_FIGHT_UNBUFFED || (p == null))
		{
			return PullBlock.NONE;
		}
		final BuffSource src = sourceOf(p);
		final boolean bufferMissing = src == BuffSource.MISSING;
		final boolean shots = shotsOk(p);
		final boolean pots = potionsOk(p);
		final boolean afford = (p.getLevel() >= 6) && (canAffordSupplies(p) || hasSellableLoot(p));
		final PullBlock block = prePullGate(bufferMissing || buffsOk(p), bufferMissing, shots, pots, afford);
		if (block != PullBlock.NONE)
		{
			PULLS_BLOCKED.incrementAndGet();
		}
		return block;
	}

	/** Raid/epic: every party member must have its core buffs before engaging. */
	public boolean raidBuffsReady(Player p)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.NEVER_FIGHT_UNBUFFED)
		{
			return true;
		}
		final List<Player> members = (p.isInParty() && (p.getParty() != null)) ? p.getParty().getMembers() : List.of(p);
		for (Player m : members)
		{
			if ((m != null) && !m.isDead() && (m.getLevel() >= NEWBIE_BUFF_MIN_LEVEL) && !coreBuffsSatisfied(activeCoreBuffs(m), CORE_BUFFS_REQUIRED))
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * Buffer pairing: every lv26+ non-buffer phantom without a buffer gets a free buffer phantom of suitable level as a party partner
	 * ("second window" buffer) that follows and buffs it. Buffers cast their own real skills; nothing is granted.
	 */
	public void assignBuffers(long now)
	{
		if (!PhantomConfig.BUFF_SYSTEM_ENABLED || !PhantomConfig.BUFFER_PAIRING_ENABLED)
		{
			return;
		}
		final List<PhantomBrain> active = new ArrayList<>(PhantomManager.getInstance().getActive());
		// Drop stale pairs.
		for (Map.Entry<Integer, Integer> e : new ArrayList<>(_bufferOf.entrySet()))
		{
			final PhantomBrain f = PhantomManager.getInstance().getBrain(org.l2jmobius.gameserver.entity.World.getPlayer(e.getKey()));
			final PhantomBrain b = PhantomManager.getInstance().getBrain(org.l2jmobius.gameserver.entity.World.getPlayer(e.getValue()));
			if ((f == null) || (b == null) || (f.getPlayer().getParty() == null) || (f.getPlayer().getParty() != b.getPlayer().getParty()))
			{
				_bufferOf.remove(e.getKey());
				_clientOf.remove(e.getValue());
			}
		}
		if (PhantomConfig.BUFFER_ALTS_ENABLED)
		{
			for (PhantomBrain fb : active)
			{
				try
				{
					tickEarlyCompanion(fb, active, now);
				}
				catch (Exception e)
				{
					LOGGER.warning("Phantoms: companion tick error: " + e);
				}
			}
		}
		for (PhantomBrain fb : active)
		{
			final Player f = fb.getPlayer();
			if ((f == null) || f.isDead() || (f.getLevel() < BUFFER_REQUIRED_FROM_LEVEL) || isBufferClass(f.getPlayerClass()) || partyHasBuffer(f) || f.isInParty() || f.isInStoreMode())
			{
				continue;
			}
			PhantomBrain best = null;
		int bestScore = Integer.MIN_VALUE;
			for (PhantomBrain bb : active)
			{
				final Player b = bb.getPlayer();
				if ((b == null) || (b == f) || b.isDead() || b.isInParty() || b.isInStoreMode() || !isBufferClass(b.getPlayerClass()) || _clientOf.containsKey(b.getObjectId()) || isCompanion(b))
				{
					continue;
				}
				final int gap = f.getLevel() - b.getLevel();
				if ((gap > 9) || (gap < -9) || (b.getLevel() < 20))
				{
					continue;
				}
				int score = (b.getLevel() * 10) - Math.abs(gap); // best buff quality: the highest-level buffer wins
				if (preferredBufferFor(f.getPlayerClass(), b.getPlayerClass()))
				{
					score += 5;
				}
				if (score > bestScore)
				{
					bestScore = score;
					best = bb;
				}
			}
			if (best == null)
			{
				ensureBufferSource(fb, active, now);
				continue;
			}
			final Player b = best.getPlayer();
			final org.l2jmobius.gameserver.entity.groups.Party party = new org.l2jmobius.gameserver.entity.groups.Party(f, org.l2jmobius.gameserver.entity.groups.PartyDistributionType.FINDERS_KEEPERS);
			f.setParty(party);
			b.joinParty(party);
			fb.setGroupLeader(true);
			best.followLeader(f, Long.MAX_VALUE);
			_bufferOf.put(f.getObjectId(), b.getObjectId());
			_clientOf.put(b.getObjectId(), f.getObjectId());
			BUFFER_PAIRS.incrementAndGet();
			LOGGER.info("Phantoms: buffer " + b.getName() + " (" + b.getPlayerClass() + " lv" + b.getLevel() + ") paired with " + f.getName() + " (" + f.getPlayerClass() + " lv" + f.getLevel() + ").");
		}
	}

	public Integer assignedBuffer(int farmerId)
	{
		return _bufferOf.get(farmerId);
	}

	// ------------------------------------------------------------------ own buffer companion ("second window") & LFP

	public static final String VAR_BUFFER_ALT = "PHANTOM_BUFFER_ALT";
	public static final String VAR_BUFFER_MAIN = "PHANTOM_BUFFER_MAIN";

	public enum BufferPlan
	{
		NONE_NEEDED,
		PARTY_BUFFER,
		OWN_ALT,
		LFP,
		WAIT_IN_TOWN
	}

	/** Pure preference order: party buffer, then own alt, then LFP, else useful town activities. */
	public static BufferPlan planBufferSource(boolean hasPartyBuffer, boolean altEnabled, boolean altPossible, boolean lfpEnabled, boolean lfpCandidates)
	{
		if (hasPartyBuffer)
		{
			return BufferPlan.PARTY_BUFFER;
		}
		if (altEnabled && altPossible)
		{
			return BufferPlan.OWN_ALT;
		}
		if (lfpEnabled && lfpCandidates)
		{
			return BufferPlan.LFP;
		}
		return BufferPlan.WAIT_IN_TOWN;
	}

	/** Base class of the buffer companion for a main: EE line for elf mystics, SE line for dark elf mystics, Prophet line otherwise. */
	public static PlayerClass bufferAltBaseClass(PlayerClass main)
	{
		if (main == null)
		{
			return PlayerClass.MAGE;
		}
		return switch (main)
		{
			case ELVEN_MAGE, ELVEN_WIZARD, SPELLSINGER, MYSTIC_MUSE, ELEMENTAL_SUMMONER, ELEMENTAL_MASTER, ORACLE, ELDER, EVA_SAINT -> PlayerClass.ELVEN_MAGE;
			case DARK_MAGE, DARK_WIZARD, SPELLHOWLER, STORM_SCREAMER, PHANTOM_SUMMONER, SPECTRAL_MASTER, SHILLIEN_ORACLE, SHILLIEN_ELDER, SHILLIEN_SAINT -> PlayerClass.DARK_MAGE;
			default -> PlayerClass.MAGE;
		};
	}

	/** A companion can serve as the buffer once it is a buffer class (1st class at 20: Cleric / Oracle / Shillien Oracle) and within party range. */
	public static boolean companionCanBuff(int altLevel, boolean altIsBufferClass, int mainLevel)
	{
		return altIsBufferClass && (altLevel >= 20) && (Math.abs(mainLevel - altLevel) <= 9);
	}

	/** Population room for a new companion. */
	public static boolean altAllowedByPopulation(int active, int autoSpawnCount, int maxCount, boolean countTowardCap)
	{
		if (active >= maxCount)
		{
			return false;
		}
		return !countTowardCap || (autoSpawnCount <= 0) || (active < autoSpawnCount);
	}

	/** Extra roles wanted in a levelling LFP party: bigger parties at higher levels add BD/SWS (and WC for orcs). */
	public static boolean wantsBard(int leaderLevel, int partySize)
	{
		return (leaderLevel >= 40) && (partySize >= 3);
	}

	public static final AtomicLong ALTS_CREATED = new AtomicLong();
	public static final AtomicLong ALTS_RESTORED = new AtomicLong();
	public static final AtomicLong LFP_SESSIONS = new AtomicLong();
	private final Map<Integer, Long> _nextLfpShoutAt = new ConcurrentHashMap<>();

	/** @return true if this phantom is somebody's buffer companion. */
	public static boolean isCompanion(Player p)
	{
		return (p != null) && (p.getVariables().getInt(VAR_BUFFER_MAIN, 0) > 0);
	}

	private PhantomBrain companionOf(Player main)
	{
		final int altId = main.getVariables().getInt(VAR_BUFFER_ALT, 0);
		if (altId <= 0)
		{
			return null;
		}
		PhantomBrain b = PhantomManager.getInstance().getBrain(org.l2jmobius.gameserver.entity.World.getPlayer(altId));
		if (b == null)
		{
			b = PhantomManager.getInstance().restoreStoredPhantom(altId);
			if (b != null)
			{
				ALTS_RESTORED.incrementAndGet();
			}
		}
		return b;
	}

	private void linkCompanion(Player main, Player alt)
	{
		main.getVariables().set(VAR_BUFFER_ALT, alt.getObjectId());
		alt.getVariables().set(VAR_BUFFER_MAIN, main.getObjectId());
	}

	private static void joinAsFollower(PhantomBrain leaderBrain, PhantomBrain memberBrain)
	{
		final Player leader = leaderBrain.getPlayer();
		final Player member = memberBrain.getPlayer();
		org.l2jmobius.gameserver.entity.groups.Party party = leader.getParty();
		if (party == null)
		{
			party = new org.l2jmobius.gameserver.entity.groups.Party(leader, org.l2jmobius.gameserver.entity.groups.PartyDistributionType.FINDERS_KEEPERS);
			leader.setParty(party);
			leaderBrain.setGroupLeader(true);
		}
		if (member.getParty() != party)
		{
			member.joinParty(party);
		}
		memberBrain.followLeader(leader, Long.MAX_VALUE);
	}

	/**
	 * For a lv26+ phantom without a buffer: own companion first (restored from DB, or created at lv1), then LFP gathering.
	 */
	private void ensureBufferSource(PhantomBrain fb, List<PhantomBrain> active, long now)
	{
		final Player f = fb.getPlayer();
		if (f.isInParty() || isCompanion(f))
		{
			return;
		}
		boolean altPossible = false;
		if (PhantomConfig.BUFFER_ALTS_ENABLED)
		{
			PhantomBrain alt = companionOf(f);
			if (alt == null)
			{
				final int storedAlt = f.getVariables().getInt(VAR_BUFFER_ALT, 0);
				final boolean waitingForStored = (storedAlt > 0) && PhantomManager.getInstance().isStoredPhantom(storedAlt);
				if (!waitingForStored && altAllowedByPopulation(active.size(), PhantomConfig.AUTO_SPAWN_COUNT, PhantomConfig.MAX_COUNT, PhantomConfig.BUFFER_ALTS_COUNT_TOWARD_POPULATION))
				{
					alt = PhantomManager.getInstance().createBufferCompanion(bufferAltBaseClass(f.getPlayerClass()));
					if (alt != null)
					{
						linkCompanion(f, alt.getPlayer());
						ALTS_CREATED.incrementAndGet();
					}
				}
			}
			if (alt != null)
			{
				altPossible = true;
				final Player a = alt.getPlayer();
				if (a.getVariables().getInt(VAR_BUFFER_MAIN, 0) != f.getObjectId())
				{
					linkCompanion(f, a);
				}
				if (!a.isDead() && !a.isInStoreMode() && (!a.isInParty() || (a.getParty() == f.getParty())) && companionCanBuff(a.getLevel(), isBufferClass(a.getPlayerClass()), f.getLevel()))
				{
					joinAsFollower(fb, alt);
					_bufferOf.put(f.getObjectId(), a.getObjectId());
					_clientOf.put(a.getObjectId(), f.getObjectId());
					LOGGER.info("Phantoms: " + f.getName() + " takes its buffer companion " + a.getName() + " (" + a.getPlayerClass() + " lv" + a.getLevel() + ") into the party.");
					return;
				}
			}
		}
		// LFP: open a levelling recruitment session in the shared PhantomPartyRecruiter (DynamicLfp); its tick recruits and launches.
		if (PhantomConfig.BUFFER_LFP_ENABLED && PhantomConfig.DYNAMIC_LFP_ENABLED && fb.isFree())
		{
			if (org.l2jmobius.gameserver.custom.phantom.social.PhantomPartyRecruiter.getInstance().openLevelingSession(f, now) != null)
			{
				LFP_SESSIONS.incrementAndGet();
			}
		}
	}

	/** While waiting for a buffer: useful town activity instead of AFK (sell loot). @return true if something was done */
	public boolean doWaitingTownActivity(Player p)
	{
		if ((p == null) || p.isDead() || !p.isInsideZone(org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE))
		{
			return false;
		}
		if (hasSellableLoot(p))
		{
			PhantomGear.sellLoot(p, false);
			return true;
		}
		return false;
	}

	/** @return true if the phantom is lv26+ and still has no buffer source (waiting). */
	public boolean waitingForBuffer(Player p)
	{
		return PhantomConfig.BUFF_SYSTEM_ENABLED && PhantomConfig.NEVER_FIGHT_UNBUFFED && (p != null) && (sourceOf(p) == BuffSource.MISSING);
	}

	// ------------------------------------------------------------------ early companions, level gap, safe fallback

	/** Party XP cutoff on this server (Player.ini PartyXpCutoffMethod = level, PartyXpCutoffLevel = 20): a member more than 20 levels below the top gets no party XP. */
	public static final int PARTY_XP_MAX_LEVEL_GAP = 20;
	public static final int COMPANION_CATCHUP_GAP = 5;
	public static final java.util.concurrent.atomic.AtomicLong COMPANION_CATCHUP_HUNTS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong COMPANION_REGROUPS = new java.util.concurrent.atomic.AtomicLong();
	public static final java.util.concurrent.atomic.AtomicLong COMPANION_REUNITES = new java.util.concurrent.atomic.AtomicLong();
	
	/** A lagging companion that is idle in town and not following must be sent to hunt on its own. */
	public static boolean companionShouldHuntAlone(boolean inTown, boolean resting, boolean following, boolean dead)
	{
		return !dead && !following && (inTown || resting);
	}

	/**
	 * When to create a companion: a fresh lv1 main right away (if a slot allows), otherwise a solo main from BufferAltCreateLevel.
	 */
	public static boolean shouldCreateCompanion(int mainLevel, boolean freshMain, int createLevel, boolean slotAvailable)
	{
		if (!slotAvailable)
		{
			return false;
		}
		return freshMain || (mainLevel >= createLevel);
	}

	/** Companion shares party XP while it is at most the cutoff gap below the main. */
	public static boolean sharesPartyXp(int mainLevel, int altLevel, int cutoffGap)
	{
		return (mainLevel - altLevel) <= cutoffGap;
	}

	/** Companion should leave the party and solo-catch-up near the main when it fell behind by more than the catch-up gap. */
	public static boolean companionNeedsCatchUp(int mainLevel, int altLevel, int catchUpGap)
	{
		return (mainLevel - altLevel) > catchUpGap;
	}

	public enum WaitFallback
	{
		SAFE_FARM,
		SELL,
		CRAFT,
		GUIDE
	}

	/** Pure fallback choice while waiting for a buffer. */
	public static WaitFallback waitFallback(boolean selfBuffsAndPotionsOk, boolean hasLoot, boolean dwarf)
	{
		if (selfBuffsAndPotionsOk)
		{
			return WaitFallback.SAFE_FARM;
		}
		if (hasLoot)
		{
			return WaitFallback.SELL;
		}
		if (dwarf)
		{
			return WaitFallback.CRAFT;
		}
		return WaitFallback.GUIDE;
	}

	/** Self-buffs known by the phantom are all active, and potions are stocked (or it cannot afford them). */
	public boolean selfBuffsAndPotionsOk(Player p)
	{
		for (Skill s : p.getAllSkills())
		{
			if ((s != null) && (s.getTargetType() == org.l2jmobius.gameserver.mechanics.skill.targets.TargetType.SELF) && s.isContinuous() && !s.isDebuff() && !s.isDamage() && !s.isToggle() && !s.isPassive() && (s.getAbnormalTime() >= 60) && (s.getReuseDelay() <= 60_000) && !p.isAffectedBySkill(s.getId()))
			{
				return false;
			}
		}
		maintainSelfBuffs(p);
		return potionsOk(p) || !canAffordSupplies(p);
	}

	private final Set<Integer> _safeFallback = ConcurrentHashMap.newKeySet();

	public boolean isSafeFallback(Player p)
	{
		return (p != null) && _safeFallback.contains(p.getObjectId()) && waitingForBuffer(p);
	}

	/** Decide and record the waiting fallback for this phantom. */
	public WaitFallback chooseWaitFallback(Player p)
	{
		final boolean dwarf = p.getRace() == org.l2jmobius.gameserver.entity.actor.enums.creature.Race.DWARF;
		final WaitFallback f = waitFallback(selfBuffsAndPotionsOk(p), hasSellableLoot(p), dwarf);
		if (f == WaitFallback.SAFE_FARM)
		{
			_safeFallback.add(p.getObjectId());
		}
		else
		{
			_safeFallback.remove(p.getObjectId());
		}
		return f;
	}

	/** Safe fallback mob: at least 5 levels below the phantom. */
	public static boolean safeFallbackMob(int mobLevel, int playerLevel)
	{
		return mobLevel <= (playerLevel - 5);
	}

	/**
	 * Early companion: a solo main gets its buffer companion at lv1 (fresh) or from BufferAltCreateLevel, and they level together in one party.
	 * If the companion falls behind by more than COMPANION_CATCHUP_GAP it leaves and solo-catches up near the main, then rejoins.
	 */
	private void tickEarlyCompanion(PhantomBrain fb, List<PhantomBrain> active, long now)
	{
		final Player f = fb.getPlayer();
		if ((f == null) || f.isDead() || isCompanion(f) || isBufferClass(f.getPlayerClass()) || fb.isMerchant())
		{
			return;
		}
		PhantomBrain alt = companionOf(f);
		if (alt == null)
		{
			final int storedAlt = f.getVariables().getInt(VAR_BUFFER_ALT, 0);
			if ((storedAlt > 0) && PhantomManager.getInstance().isStoredPhantom(storedAlt))
			{
				return; // restored on a later tick
			}
			if (storedAlt > 0)
			{
				return; // companion exists but is offline for another reason
			}
			// Solo-oriented: not in a party with other players/phantoms.
			if (f.isInParty())
			{
				return;
			}
			final boolean slot = altAllowedByPopulation(PhantomManager.getInstance().getActive().size(), PhantomConfig.AUTO_SPAWN_COUNT, PhantomConfig.MAX_COUNT, PhantomConfig.BUFFER_ALTS_COUNT_TOWARD_POPULATION);
			if (!shouldCreateCompanion(f.getLevel(), f.getLevel() <= 1, PhantomConfig.BUFFER_ALT_CREATE_LEVEL, slot))
			{
				return;
			}
			alt = PhantomManager.getInstance().createBufferCompanion(bufferAltBaseClass(f.getPlayerClass()));
			if (alt == null)
			{
				return;
			}
			linkCompanion(f, alt.getPlayer());
			ALTS_CREATED.incrementAndGet();
		}
		final Player a = alt.getPlayer();
		if ((a == null) || a.isDead() || f.isInStoreMode())
		{
			return;
		}
		if (a.getVariables().getInt(VAR_BUFFER_MAIN, 0) != f.getObjectId())
		{
			linkCompanion(f, a);
		}
		// Companion doing its own class quest: leave it alone until done.
		if (PhantomConfig.REAL_CLASS_QUESTS_ENABLED && org.l2jmobius.gameserver.custom.phantom.world.PhantomClassQuestEngine.getInstance().needsClassQuest(a) && (a.getLevel() >= 20))
		{
			if (alt.isFollowing())
			{
				alt.stopFollowingKeepParty();
			}
			return;
		}
		if (companionNeedsCatchUp(f.getLevel(), a.getLevel(), COMPANION_CATCHUP_GAP))
			{
			if ((a.getParty() != null) && (a.getParty() == f.getParty()))
			{
				PhantomParty.leave(a, false);
			}
			if (alt.isFollowing())
			{
				alt.stopFollowingKeepParty();
			}
			// Do not pull the companion back to the main: a main that jumped ahead (or quests far away) would keep
			// yanking the lv-low companion out of its own level-appropriate hunting spot, so it never gains EXP and
			// never becomes the buffer. It catches up by farming on its own and rejoins once the gap is small.
			// A lagging companion must never sit idle in town: send it hunting level-appropriate mobs.
			if (companionShouldHuntAlone(alt.getState() == org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.TOWN, alt.getState() == org.l2jmobius.gameserver.custom.phantom.PhantomBrain.State.REST, alt.isFollowing(), a.isDead()))
			{
				if (alt.huntToCatchUp(now))
				{
					COMPANION_CATCHUP_HUNTS.incrementAndGet();
				}
			}
			return;
		}
		final boolean sameParty = (f.getParty() != null) && (f.getParty() == a.getParty());
		if (!sameParty && shouldReuniteCompanion(companionCanBuff(a.getLevel(), isBufferClass(a.getPlayerClass()), f.getLevel()), false, sameParty))
		{
			// The pair was split (e.g. the main returned to town and its party was disbanded, then both joined other parties):
			// the companion leaves the other party and rejoins its main, joining the main's current party if it has one.
			if (a.isInParty())
			{
				PhantomParty.leave(a, false);
			}
			if (alt.isFollowing())
			{
				alt.stopFollowingKeepParty();
			}
			joinAsFollower(fb, alt);
			_bufferOf.put(f.getObjectId(), a.getObjectId());
			_clientOf.put(a.getObjectId(), f.getObjectId());
			if ((a.getParty() == f.getParty()) && (f.calculateDistance2D(a) > 3000) && !a.isInCombat() && !a.isCastingNow())
			{
				// Bring the companion to its main right away; left far away it used to drop out again.
				alt.teleportNear(f);
			}
			COMPANION_REUNITES.incrementAndGet();
			LOGGER.info("Phantoms: buffer companion " + a.getName() + " rejoined its main " + f.getName() + ".");
			return;
		}
		if (f.isInParty() && (f.getParty() != a.getParty()))
			{
			return;
		}
		if (a.isInParty() && (a.getParty() != f.getParty()))
			{
			return;
		}
		if ((f.getParty() == null) || (a.getParty() != f.getParty()) || !alt.isFollowing())
		{
			joinAsFollower(fb, alt);
			_bufferOf.put(f.getObjectId(), a.getObjectId());
			_clientOf.put(a.getObjectId(), f.getObjectId());
		}
		// A companion that can buff and is not lagging must stay with its main: when the main travels or teleports far
		// (class quest NPCs in other towns), the companion follows it there instead of idling in the old town.
		if (!a.isDead() && alt.isFollowing() && (a.getParty() == f.getParty()) && companionCanBuff(a.getLevel(), isBufferClass(a.getPlayerClass()), f.getLevel())
			&& (f.calculateDistance2D(a) > 3000) && !a.isCastingNow())
		{
			regroupCompanion(alt, f);
		}
	}

	/** Bring a buffer companion back to its own main without blinking ordinary party followers. */
	public static void regroupCompanion(PhantomBrain alt, Player main)
	{
		if ((alt == null) || (main == null) || !isCompanion(alt.getPlayer()))
		{
			return;
		}
		alt.teleportNear(main);
		COMPANION_REGROUPS.incrementAndGet();
	}
}
