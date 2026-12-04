/*
 * Copyright (c) 2013 L2jMobius
 * 
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * 
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 * 
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package ai.bosses.Valakas;

import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.commons.time.TimeUtil;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.GrandBossConfig;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.MountType;
import org.l2jmobius.gameserver.entity.actor.instance.GrandBoss;
import org.l2jmobius.gameserver.entity.zone.type.BossZone;
import org.l2jmobius.gameserver.entity.zone.type.NoRestartZone;
import org.l2jmobius.gameserver.managers.GrandBossManager;
import org.l2jmobius.gameserver.managers.ZoneManager;
import org.l2jmobius.gameserver.mechanics.script.Script;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.holders.SkillHolder;
import org.l2jmobius.gameserver.network.serverpackets.ExShowScreenMessage;
import org.l2jmobius.gameserver.network.serverpackets.PlaySound;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.network.serverpackets.SpecialCamera;
import org.l2jmobius.gameserver.util.LocationUtil;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * Valakas grand boss AI handler.<br>
 * Controls Fire Dragon spawn, lair access, cinematics and combat AI.
 * <ul>
 * <li>Restores persisted Valakas state and schedules respawn.</li>
 * <li>Manages lair zone, entry window, inactivity reset and player ejection.</li>
 * <li>Implements HP-based regeneration, Lava Skin and skill rotation logic.</li>
 * </ul>
 * @author BazookaRpm
 */
public class Valakas extends Script
{
	// Logger.
	private static final Logger LOGGER = Logger.getLogger(Valakas.class.getName());
	
	// NPCs.
	private static final int VALAKAS = 29028;
	private static final int TELEPORT_CUBE = 31759;
	
	// Skills.
	private static final int SKILL_REGEN_ID = 4691;
	private static final SkillHolder SKILL_ANTI_STRIDER = new SkillHolder(4258, 1);
	
	// Interlude (aCis 409 / L2OFF valakas AI) combat skills.
	private static final SkillHolder POWER_UP = new SkillHolder(4680, 1); // After fleeing from flying attackers.
	private static final SkillHolder NORMAL_ATTACK_LEFT = new SkillHolder(4681, 1);
	private static final SkillHolder NORMAL_ATTACK_RIGHT = new SkillHolder(4682, 1);
	private static final SkillHolder BREATH_LOW = new SkillHolder(4683, 1);
	private static final SkillHolder BREATH_HIGH = new SkillHolder(4684, 1); // Against targets high above (flying, ledges).
	private static final SkillHolder REAR_STRIKE = new SkillHolder(4685, 1);
	private static final SkillHolder READY_REAR_ATTACK = new SkillHolder(4687, 1);
	private static final SkillHolder REAR_THROW = new SkillHolder(4688, 1);
	private static final SkillHolder FEAR = new SkillHolder(4689, 1);
	private static final SkillHolder METEOR = new SkillHolder(4690, 1);
	
	// Interlude (aCis 409) AI constants.
	private static final int HATE_FORGET_RANGE = 5000;
	private static final int AIR_Z_DIFFERENCE = 200;
	private static final int[] CLERIC_GROUP = // aCis "@cleric_group".
	{
		10, // Human Mystic.
		15, // Cleric.
		16, // Bishop.
		17, // Prophet.
		25, // Elven Mystic.
		29, // Elven Oracle.
		30, // Elven Elder.
		38, // Dark Mystic.
		42, // Shillien Oracle.
		43, // Shillien Elder.
		97, // Cardinal.
		98, // Hierophant.
		105, // Eva's Saint.
	};
	private static final Location[] FLEE_POINTS =
	{
		new Location(212496, -114480, -1636),
		new Location(213360, -114144, -1636),
		new Location(213424, -114816, -1636),
		new Location(212560, -115264, -1636),
		new Location(212896, -114592, -1636),
		new Location(215488, -115216, -1648),
		new Location(215424, -113984, -1636),
		new Location(211792, -112112, -1636),
		new Location(210608, -112816, -1636),
		new Location(211520, -116816, -1636),
		new Location(212608, -117280, -1636)
	};
	
	// Status.
	private static final byte STATUS_DORMANT = 0; // Spawned, no one inside, entry open.
	private static final byte STATUS_WAITING = 1; // Player entered, entry open, cinematic pending.
	private static final byte STATUS_FIGHTING = 2; // In combat, entry locked.
	private static final byte STATUS_DEAD = 3; // Dead, entry locked.
	
	// Zones.
	private static final int ZONE_ID_LAIR = 12010;
	private static final int ZONE_ID_GROUND = 13010;
	private static final BossZone ZONE_LAIR = ZoneManager.getInstance().getZoneById(ZONE_ID_LAIR, BossZone.class);
	private static final NoRestartZone ZONE_GROUND = ZoneManager.getInstance().getZoneById(ZONE_ID_GROUND, NoRestartZone.class);
	
	// Locations.
	private static final Location[] TELEPORT_CUBE_LOCATIONS =
	{
		new Location(214880, -116144, -1644),
		new Location(213696, -116592, -1644),
		new Location(212112, -116688, -1644),
		new Location(211184, -115472, -1664),
		new Location(210336, -114592, -1644),
		new Location(211360, -113904, -1644),
		new Location(213152, -112352, -1644),
		new Location(214032, -113232, -1644),
		new Location(214752, -114592, -1644),
		new Location(209824, -115568, -1421),
		new Location(210528, -112192, -1403),
		new Location(213120, -111136, -1408),
		new Location(215184, -111504, -1392),
		new Location(215456, -117328, -1392),
		new Location(213200, -118160, -1424)
	};
	
	private static final Location LOC_VALAKAS_HIDE = new Location(220963, -104895, -1620);
	private static final Location LOC_EJECT_ATTACKER = new Location(150037, -57255, -2976);
	private static final Location LOC_VALAKAS_LAIR = new Location(212852, -114842, -1632);
	private static final Location LOC_VALAKAS_REGEN = new Location(-105200, -253104, -15264);
	
	// Events.
	private static final String EVT_START = "VALAKAS_START_ENCOUNTER";
	private static final String EVT_REGEN_TICK = "VALAKAS_REGEN_TICK";
	private static final String EVT_SKILL_TICK = "VALAKAS_SKILL_TICK";
	private static final String EVT_BROADCAST_SPAWN = "VALAKAS_BROADCAST_SPAWN";
	private static final String EVT_UNLOCK = "VALAKAS_UNLOCK";
	private static final String EVT_REMOVE_PLAYERS = "VALAKAS_REMOVE_PLAYERS";
	private static final String EVT_LAVASAURUS_CHECK = "VALAKAS_LAVASAURUS_CHECK";
	
	// Interlude (aCis 409): Elderly Lavasaurus helpers, 2% chance per hit, spawned at the lair points closest to the attacker.
	private static final int LAVASAURUS = 29029;
	private static final int LAVASAURUS_CHANCE = 2;
	private static final long LAVASAURUS_CHECK_DELAY = 60000L;
	private static final Location[] LAVASAURUS_POS_LIST_1 =
	{
		new Location(211936, -117568, -1264),
		new Location(212224, -117696, -1264),
		new Location(212484, -117860, -1264),
		new Location(212800, -118080, -1199),
		new Location(213124, -118088, -1280),
		new Location(213424, -118160, -1264),
		new Location(213732, -118192, -1248),
		new Location(214656, -117792, -1183),
		new Location(214916, -117552, -1264),
		new Location(215104, -117344, -1280),
		new Location(215364, -117248, -1264),
		new Location(215440, -117072, -1248),
		new Location(215512, -116868, -1264),
		new Location(215560, -116736, -1264),
		new Location(215684, -116616, -1232),
		new Location(215824, -116464, -1199),
		new Location(215956, -116304, -1199),
		new Location(216048, -116128, -1240),
		new Location(216112, -115904, -1228),
		new Location(214000, -118240, -1251),
		new Location(214160, -118240, -1248),
		new Location(216208, -115680, -1252),
		new Location(216288, -115440, -1232),
		new Location(216288, -115120, -1244),
		new Location(216352, -114816, -1199),
		new Location(216328, -114472, -1199),
		new Location(216288, -114128, -1199),
		new Location(216248, -113760, -1256),
		new Location(216172, -113476, -1244),
		new Location(216144, -113232, -1254),
		new Location(215904, -113088, -1228),
		new Location(215840, -112688, -1248),
		new Location(215728, -112384, -1199),
		new Location(215480, -112288, -1248),
		new Location(215260, -112192, -1264),
		new Location(215184, -111920, -1261),
		new Location(214896, -111712, -1264),
		new Location(214640, -111520, -1199),
		new Location(214400, -111472, -1392),
		new Location(214176, -111408, -1264),
		new Location(213944, -111360, -1248),
		new Location(213728, -111216, -1264),
		new Location(213464, -111160, -1264),
		new Location(213288, -111328, -1248),
		new Location(213132, -111504, -1264),
		new Location(212928, -111608, -1280),
		new Location(212680, -111632, -1264),
		new Location(212492, -111392, -1199),
		new Location(212240, -111264, -1258),
		new Location(211996, -111308, -1251),
		new Location(211744, -111412, -1248),
		new Location(211472, -111392, -1248),
		new Location(211272, -111512, -1232),
		new Location(211268, -111768, -1199),
		new Location(211296, -112048, -1280),
		new Location(211120, -112072, -1264),
		new Location(210868, -112184, -1276),
		new Location(210608, -112292, -1248),
		new Location(210200, -112576, -1280),
		new Location(210055, -112568, -1264),
		new Location(209880, -112924, -1312),
		new Location(209744, -113216, -1309),
		new Location(209528, -113404, -1312),
		new Location(209616, -113712, -1323),
		new Location(209656, -114044, -1328),
		new Location(209760, -114240, -1328),
		new Location(209880, -114472, -1312),
		new Location(209792, -114752, -1296),
		new Location(209728, -115008, -1296),
		new Location(209824, -115232, -1296),
		new Location(209948, -115504, -1280),
		new Location(210128, -115760, -1280),
		new Location(210228, -116064, -1248),
		new Location(210448, -116272, -1248),
		new Location(210660, -116416, -1248),
		new Location(210800, -116624, -1199),
		new Location(210588, -116772, -1199),
		new Location(210720, -117072, -1232),
		new Location(210912, -117248, -1216),
		new Location(211104, -117408, -1223),
		new Location(211252, -117552, -1227),
		new Location(211488, -117632, -1199),
		new Location(214256, -118240, -1248),
		new Location(214432, -118176, -1242),
		new Location(214640, -118064, -1183),
		new Location(214704, -117976, -1244)
	};
	private static final Location[] LAVASAURUS_POS_LIST_2 =
	{
		new Location(212256, -118096, -1280),
		new Location(212576, -118272, -1280),
		new Location(212896, -118384, -1289),
		new Location(213200, -118400, -1296),
		new Location(213584, -118496, -1276),
		new Location(213872, -118448, -1264),
		new Location(214224, -118416, -1285),
		new Location(214480, -118416, -1270),
		new Location(214704, -118304, -1274),
		new Location(214960, -118048, -1264),
		new Location(215424, -117984, -1255),
		new Location(215264, -117568, -1264),
		new Location(215824, -117504, -1248),
		new Location(215600, -117648, -1255),
		new Location(215728, -117056, -1258),
		new Location(216000, -116752, -1248),
		new Location(216160, -116320, -1264),
		new Location(216384, -116000, -1264),
		new Location(216368, -115696, -1288),
		new Location(216512, -115312, -1284),
		new Location(216496, -114976, -1289),
		new Location(216496, -114560, -1242),
		new Location(216592, -114224, -1277),
		new Location(216464, -113984, -1289),
		new Location(216416, -113616, -1285),
		new Location(216352, -113216, -1280),
		new Location(216192, -112944, -1259),
		new Location(216112, -112560, -1280),
		new Location(215904, -112288, -1264),
		new Location(215680, -111936, -1248),
		new Location(215408, -111888, -1271),
		new Location(215440, -111488, -1258),
		new Location(214976, -111440, -1264),
		new Location(214672, -111136, -1280),
		new Location(214304, -111248, -1280),
		new Location(214032, -110848, -1264),
		new Location(213440, -110768, -1260),
		new Location(213760, -110640, -1240),
		new Location(213056, -111104, -1273),
		new Location(212672, -111008, -1264),
		new Location(212256, -111088, -1280),
		new Location(211920, -111168, -1287),
		new Location(211504, -111200, -1283),
		new Location(210912, -111536, -1264),
		new Location(211008, -111888, -1280),
		new Location(210528, -111728, -1275),
		new Location(210320, -112160, -1272),
		new Location(209888, -112048, -1291),
		new Location(209904, -112528, -1296),
		new Location(209536, -112880, -1328),
		new Location(209280, -113280, -1328),
		new Location(209296, -113696, -1344),
		new Location(209280, -114016, -1344),
		new Location(209360, -114272, -1338),
		new Location(209376, -114512, -1322),
		new Location(209376, -114752, -1306),
		new Location(209456, -115104, -1296),
		new Location(209296, -115520, -1264),
		new Location(209600, -115680, -1273),
		new Location(209600, -116048, -1264),
		new Location(209856, -116128, -1272),
		new Location(209648, -116352, -1264),
		new Location(209952, -116336, -1264),
		new Location(210112, -116416, -1264)
	};
	private static final String EVT_SPAWN_STEP_1 = "VALAKAS_SPAWN_1";
	private static final String EVT_SPAWN_STEP_2 = "VALAKAS_SPAWN_2";
	private static final String EVT_SPAWN_STEP_3 = "VALAKAS_SPAWN_3";
	private static final String EVT_SPAWN_STEP_4 = "VALAKAS_SPAWN_4";
	private static final String EVT_SPAWN_STEP_5 = "VALAKAS_SPAWN_5";
	private static final String EVT_SPAWN_STEP_6 = "VALAKAS_SPAWN_6";
	private static final String EVT_SPAWN_STEP_7 = "VALAKAS_SPAWN_7";
	private static final String EVT_SPAWN_STEP_8 = "VALAKAS_SPAWN_8";
	private static final String EVT_SPAWN_STEP_9 = "VALAKAS_SPAWN_9";
	private static final String EVT_SPAWN_STEP_10 = "VALAKAS_SPAWN_10";
	private static final String EVT_DIE_STEP_1 = "VALAKAS_DIE_1";
	private static final String EVT_DIE_STEP_2 = "VALAKAS_DIE_2";
	private static final String EVT_DIE_STEP_3 = "VALAKAS_DIE_3";
	private static final String EVT_DIE_STEP_4 = "VALAKAS_DIE_4";
	private static final String EVT_DIE_STEP_5 = "VALAKAS_DIE_5";
	private static final String EVT_DIE_STEP_6 = "VALAKAS_DIE_6";
	private static final String EVT_DIE_STEP_7 = "VALAKAS_DIE_7";
	private static final String EVT_DIE_STEP_8 = "VALAKAS_DIE_8";
	
	// Timings.
	private static final long MILLIS_PER_HOUR = 3600000L;
	private static final long INACTIVITY_TIMEOUT = 900000L; // 15 minutes.
	private static final long REGEN_TICK_DELAY = 60000L;
	private static final long SKILL_TICK_DELAY = 2000L;
	private static final long FLEE_TIMEOUT = 15000L;
	private static final long TELEPORT_CUBE_LIFETIME = 900000L;
	private static final long BROADCAST_SPAWN_DELAY = 100L;
	private static final long SPAWN_STEP_1_DELAY = 1700L;
	private static final long SPAWN_STEP_2_DELAY = 3200L;
	private static final long SPAWN_STEP_3_DELAY = 6500L;
	private static final long SPAWN_STEP_4_DELAY = 9400L;
	private static final long SPAWN_STEP_5_DELAY = 12100L;
	private static final long SPAWN_STEP_6_DELAY = 12430L;
	private static final long SPAWN_STEP_7_DELAY = 15430L;
	private static final long SPAWN_STEP_8_DELAY = 16830L;
	private static final long SPAWN_STEP_9_DELAY = 23530L;
	private static final long SPAWN_STEP_10_DELAY = 26000L;
	private static final long DIE_STEP_1_DELAY = 300L;
	private static final long DIE_STEP_2_DELAY = 600L;
	private static final long DIE_STEP_3_DELAY = 3800L;
	private static final long DIE_STEP_4_DELAY = 8200L;
	private static final long DIE_STEP_5_DELAY = 8700L;
	private static final long DIE_STEP_6_DELAY = 13300L;
	private static final long DIE_STEP_7_DELAY = 14000L;
	private static final long DIE_STEP_8_DELAY = 16500L;
	
	// Runtime state.
	private GrandBoss _valakas;
	private final List<Npc> _lavasaurs = new java.util.concurrent.CopyOnWriteArrayList<>();
	// aCis hate slots: _c_quest2.._c_quest4 / _i_quest2.._i_quest4.
	private final Creature[] _hateTarget = new Creature[3];
	private final int[] _hateValue = new int[3];
	// aCis _i_ai0 (damage from above), _i_ai1 (damage from the ground), _i_ai2 (fleeing).
	private int _airDamage;
	private int _groundDamage;
	private boolean _fleeing;
	private Location _fleePoint;
	private long _fleeStart;
	// aCis _i_ai3 (damage from behind), _i_ai4 (ground damage), _i_quest0 (rear attack readied).
	private int _rearDamage;
	private int _rearCheckDamage;
	private boolean _rearAttackReady;
	private long _lastAttackTime;
	
	private Valakas()
	{
		addAttackId(VALAKAS);
		addKillId(VALAKAS);
		addSpawnId(VALAKAS);
		addKillId(LAVASAURUS);
		addSpellFinishedId(VALAKAS);
		addCreatureSeeId(VALAKAS);
		addMoveFinishedId(VALAKAS);
		
		final GrandBossManager bossManager = GrandBossManager.getInstance();
		final StatSet info = bossManager.getStatSet(VALAKAS);
		final int status = bossManager.getStatus(VALAKAS);
		
		if (status == STATUS_DEAD)
		{
			final long respawnTime = info.getLong("respawn_time");
			final long remaining = respawnTime - System.currentTimeMillis();
			if (remaining > 0)
			{
				startQuestTimer(EVT_UNLOCK, remaining, null, null);
			}
			else
			{
				spawnDormantValakas();
			}
		}
		else
		{
			final int locX = info.getInt("loc_x");
			final int locY = info.getInt("loc_y");
			final int locZ = info.getInt("loc_z");
			final int heading = info.getInt("heading");
			final double currentHp = info.getDouble("currentHP");
			final double currentMp = info.getDouble("currentMP");
			
			_valakas = (GrandBoss) addSpawn(VALAKAS, locX, locY, locZ, heading, false, 0);
			bossManager.addBoss(_valakas);
			_valakas.setCurrentHpMp(currentHp, currentMp);
			_valakas.setRunning();
			
			if (status == STATUS_FIGHTING)
			{
				setHome(_valakas, LOC_VALAKAS_LAIR);
				_lastAttackTime = System.currentTimeMillis();
				startQuestTimer(EVT_REGEN_TICK, REGEN_TICK_DELAY, _valakas, null, true);
				startQuestTimer(EVT_SKILL_TICK, SKILL_TICK_DELAY, _valakas, null, true);
			}
			else
			{
				_valakas.teleToLocation(LOC_VALAKAS_HIDE);
				_valakas.setInvul(true);
				_valakas.getAI().setIntentionIdle();
				
				if (status == STATUS_WAITING)
				{
					final long waitMillis = GrandBossConfig.VALAKAS_WAIT_TIME * 60000L;
					startQuestTimer(EVT_START, waitMillis, _valakas, null);
				}
			}
		}
	}
	
	@Override
	public String onEvent(String event, Npc npc, Player player)
	{
		if (event == null)
		{
			return super.onEvent(null, npc, player);
		}
		
		if ((npc != null) && EVT_LAVASAURUS_CHECK.equals(event))
		{
			// aCis ValakasPrivateLavasaurus: removed once it is no longer attacking or casting.
			if (npc.isDead() || (!npc.isInCombat() && !npc.isCastingNow()))
			{
				cancelQuestTimer(EVT_LAVASAURUS_CHECK, npc, null);
				_lavasaurs.remove(npc);
				if (!npc.isDead())
				{
					npc.deleteMe();
				}
			}
			
			return super.onEvent(event, npc, player);
		}
		
		if (npc != null)
		{
			switch (event)
			{
				case EVT_START:
				{
					handleEncounterStart(npc);
					break;
				}
				case EVT_REGEN_TICK:
				{
					handleRegenTick(npc);
					break;
				}
				case EVT_SKILL_TICK:
				{
					handleSkillTick(npc);
					break;
				}
				case EVT_BROADCAST_SPAWN:
				{
					broadcastSpawnIntro(npc);
					break;
				}
				case EVT_SPAWN_STEP_1:
				{
					handleSpawnStep1(npc);
					break;
				}
				case EVT_SPAWN_STEP_2:
				{
					handleSpawnStep2(npc);
					break;
				}
				case EVT_SPAWN_STEP_3:
				{
					handleSpawnStep3(npc);
					break;
				}
				case EVT_SPAWN_STEP_4:
				{
					handleSpawnStep4(npc);
					break;
				}
				case EVT_SPAWN_STEP_5:
				{
					handleSpawnStep5(npc);
					break;
				}
				case EVT_SPAWN_STEP_6:
				{
					handleSpawnStep6(npc);
					break;
				}
				case EVT_SPAWN_STEP_7:
				{
					handleSpawnStep7(npc);
					break;
				}
				case EVT_SPAWN_STEP_8:
				{
					handleSpawnStep8(npc);
					break;
				}
				case EVT_SPAWN_STEP_9:
				{
					handleSpawnStep9(npc);
					break;
				}
				case EVT_SPAWN_STEP_10:
				{
					handleSpawnStep10(npc);
					break;
				}
				case EVT_DIE_STEP_1:
				{
					handleDieStep1(npc);
					break;
				}
				case EVT_DIE_STEP_2:
				{
					handleDieStep2(npc);
					break;
				}
				case EVT_DIE_STEP_3:
				{
					handleDieStep3(npc);
					break;
				}
				case EVT_DIE_STEP_4:
				{
					handleDieStep4(npc);
					break;
				}
				case EVT_DIE_STEP_5:
				{
					handleDieStep5(npc);
					break;
				}
				case EVT_DIE_STEP_6:
				{
					handleDieStep6(npc);
					break;
				}
				case EVT_DIE_STEP_7:
				{
					handleDieStep7(npc);
					break;
				}
				case EVT_DIE_STEP_8:
				{
					handleDieStep8(npc);
					break;
				}
				default:
				{
					break;
				}
			}
		}
		else
		{
			switch (event)
			{
				case EVT_UNLOCK:
				{
					spawnDormantValakas();
					break;
				}
				case EVT_REMOVE_PLAYERS:
				{
					oustPlayersFromLair();
					break;
				}
				default:
				{
					break;
				}
			}
		}
		
		return super.onEvent(event, npc, player);
	}
	
	@Override
	public void onSpawn(Npc npc)
	{
		if (npc == null)
		{
			return;
		}
		
		npc.asAttackable().setCanReturnToSpawnPoint(false);
		npc.setRandomWalking(false);
	}
	
	@Override
	public void onAttack(Npc npc, Player attacker, int damage, boolean isSummon, Skill skill)
	{
		if ((npc == null) || (attacker == null))
		{
			return;
		}
		
		if ((ZONE_LAIR != null) && !ZONE_LAIR.isInsideZone(attacker))
		{
			attacker.doDie(attacker);
			return;
		}
		
		if (npc.isInvul())
		{
			return;
		}
		
		if (GrandBossManager.getInstance().getStatus(VALAKAS) != STATUS_FIGHTING)
		{
			attacker.teleToLocation(LOC_EJECT_ATTACKER);
			return;
		}
		
		if ((attacker.getMountType() == MountType.STRIDER) && !attacker.isAffectedBySkill(SKILL_ANTI_STRIDER.getSkillId()))
		{
			npc.setTarget(attacker);
			npc.doCast(SKILL_ANTI_STRIDER.getSkill());
		}
		
		_lastAttackTime = System.currentTimeMillis();
		
		// aCis: damage from above (flying or ledges) and from the ground; damage from behind readies the rear attack.
		if (attacker.getZ() < (npc.getZ() + AIR_Z_DIFFERENCE))
		{
			if (!_fleeing)
			{
				_groundDamage += damage;
			}
			
			if (!_rearAttackReady)
			{
				_rearCheckDamage += damage;
				final double direction = relativeDirection(npc, attacker);
				if ((direction > (180 - 30)) && (direction < (180 + 30)))
				{
					_rearDamage += damage;
				}
			}
		}
		else if (!_fleeing)
		{
			_airDamage += damage;
		}
		
		if (getRandom(100) < LAVASAURUS_CHANCE)
		{
			spawnLavasaurs(npc, attacker, LAVASAURUS_POS_LIST_1);
			spawnLavasaurs(npc, attacker, LAVASAURUS_POS_LIST_2);
		}
		
		// aCis: hit hard from above (more than 3% of max HP and twice the ground damage, or more than 5% overall), Valakas runs to the closest flee point.
		if (!_fleeing)
		{
			final double percent = (((double) _airDamage + _groundDamage) / npc.getMaxHp()) * 100;
			if (((percent > 3) && (_airDamage > (_groundDamage * 2))) || (percent > 5))
			{
				_airDamage = 0;
				_groundDamage = 0;
				_fleeing = true;
				_fleePoint = closestFleePoint(npc);
				_fleeStart = System.currentTimeMillis();
				npc.asAttackable().clearAggroList();
				npc.getAI().setIntentionMoveTo(_fleePoint);
			}
		}
		
		// aCis: more than 1% of max HP taken, mostly from behind: ready the rear attack (enables Rear Strike).
		if (!_rearAttackReady && ((((double) _rearCheckDamage / npc.getMaxHp()) * 100) > 1) && (_rearDamage > (_rearCheckDamage - _rearDamage)))
		{
			_rearDamage = 0;
			_rearCheckDamage = 0;
			_rearAttackReady = true;
			castOn(npc, npc, READY_REAR_ATTACK);
		}
		
		// aCis: hate. Plain hits weigh damage x 1000, skills less the more HP Valakas has.
		final double hpRatio = npc.getCurrentHp() / npc.getMaxHp();
		final double divider = (skill == null) ? 1 : (hpRatio < 0.25) ? 30 : (hpRatio < 0.5) ? 50 : (hpRatio < 0.75) ? 100 : 150;
		refreshHate(attacker, (int) ((damage / divider) * 1000));
		
		if (isFree(npc))
		{
			chooseTargetAndCast(npc);
		}
	}
	
	@Override
	public void onCreatureSee(Npc npc, Creature creature)
	{
		final Player player = creature.isPlayable() ? creature.asPlayer() : null;
		if ((player == null) || (GrandBossManager.getInstance().getStatus(VALAKAS) != STATUS_FIGHTING) || npc.isInvul())
		{
			return;
		}
		
		// aCis: healers get extra hate, more the lower Valakas HP is.
		int value = 1;
		if (isCleric(player))
		{
			final double hpRatio = npc.getCurrentHp() / npc.getMaxHp();
			value = (hpRatio < 0.25) ? 10 : (hpRatio < 0.5) ? 6 : (hpRatio < 0.75) ? 3 : 2;
		}
		
		refreshHate(creature, value * 1000);
		if (isFree(npc))
		{
			chooseTargetAndCast(npc);
		}
	}
	
	@Override
	public void onMoveFinished(Npc npc)
	{
		if (_fleeing)
		{
			endFlee(npc);
		}
	}
	
	/**
	 * aCis: arrived at the flee point, Valakas powers up and fights again.
	 * @param npc Valakas instance.
	 */
	private void endFlee(Npc npc)
	{
		_fleeing = false;
		_fleePoint = null;
		castOn(npc, npc, POWER_UP);
	}
	
	/**
	 * Interlude (aCis 409): one Lavasaurus at the closest point of the list, and a second one at the next closest point with 50% chance.
	 * @param valakas Valakas instance.
	 * @param attacker the player who hit Valakas.
	 * @param positions the candidate spawn points.
	 */
	private void spawnLavasaurs(Npc valakas, Player attacker, Location[] positions)
	{
		Location closest = null;
		Location second = null;
		double closestDistance = Double.MAX_VALUE;
		double secondDistance = Double.MAX_VALUE;
		for (Location location : positions)
		{
			final double distance = attacker.calculateDistance3D(location);
			if (distance < closestDistance)
			{
				second = closest;
				secondDistance = closestDistance;
				closest = location;
				closestDistance = distance;
			}
			else if (distance < secondDistance)
			{
				second = location;
				secondDistance = distance;
			}
		}
		
		spawnLavasaurus(closest, attacker);
		if (getRandom(100) < 50)
		{
			spawnLavasaurus(second, attacker);
		}
	}
	
	private void spawnLavasaurus(Location location, Player attacker)
	{
		if (location == null)
		{
			return;
		}
		
		final Npc lavasaurus = addSpawn(LAVASAURUS, location, false, 0);
		lavasaurus.asAttackable().addDamageHate(attacker, 0, 1000000);
		lavasaurus.getAI().setIntentionAttack(attacker);
		_lavasaurs.add(lavasaurus);
		startQuestTimer(EVT_LAVASAURUS_CHECK, LAVASAURUS_CHECK_DELAY, lavasaurus, null, true);
	}
	
	private void despawnLavasaurs()
	{
		for (Npc lavasaurus : _lavasaurs)
		{
			cancelQuestTimer(EVT_LAVASAURUS_CHECK, lavasaurus, null);
			lavasaurus.deleteMe();
		}
		
		_lavasaurs.clear();
	}
	
	@Override
	public void onKill(Npc npc, Player killer, boolean isSummon)
	{
		if (npc == null)
		{
			return;
		}
		
		if (npc.getId() == LAVASAURUS)
		{
			cancelQuestTimer(EVT_LAVASAURUS_CHECK, npc, null);
			_lavasaurs.remove(npc);
			return;
		}
		
		despawnLavasaurs();
		resetCombatState();
		
		cancelQuestTimer(EVT_REGEN_TICK, npc, null);
		cancelQuestTimer(EVT_SKILL_TICK, npc, null);
		
		if (ZONE_LAIR != null)
		{
			ZONE_LAIR.broadcastPacket(new PlaySound(1, "B03_D", 0, 0, 0, 0, 0));
			ZONE_LAIR.broadcastPacket(new SpecialCamera(npc, 1200, 20, -10, 0, 10000, 13000, 0, 0, 0, 0, 0));
		}
		
		startQuestTimer(EVT_DIE_STEP_1, DIE_STEP_1_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_2, DIE_STEP_2_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_3, DIE_STEP_3_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_4, DIE_STEP_4_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_5, DIE_STEP_5_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_6, DIE_STEP_6_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_7, DIE_STEP_7_DELAY, npc, null);
		startQuestTimer(EVT_DIE_STEP_8, DIE_STEP_8_DELAY, npc, null);
		
		GrandBossManager.getInstance().setStatus(VALAKAS, STATUS_DEAD);
		
		final long baseIntervalMillis = GrandBossConfig.VALAKAS_SPAWN_INTERVAL * MILLIS_PER_HOUR;
		final long randomRangeMillis = GrandBossConfig.VALAKAS_SPAWN_RANDOM * MILLIS_PER_HOUR;
		final long respawnDelay = baseIntervalMillis + getRandom(-randomRangeMillis, randomRangeMillis);
		final long nextRespawnTime = System.currentTimeMillis() + respawnDelay;
		
		LOGGER.info("Valakas will respawn at: " + TimeUtil.getDateTimeString(nextRespawnTime));
		
		startQuestTimer(EVT_UNLOCK, respawnDelay, null, null);
		
		final StatSet info = GrandBossManager.getInstance().getStatSet(VALAKAS);
		info.set("respawn_time", nextRespawnTime);
		GrandBossManager.getInstance().setStatSet(VALAKAS, info);
	}
	
	@Override
	public void onSpellFinished(Npc npc, Player player, Skill skill)
	{
		if (npc == null)
		{
			return;
		}
		
		if (!npc.isInvul() && (GrandBossManager.getInstance().getStatus(VALAKAS) == STATUS_FIGHTING))
		{
			chooseTargetAndCast(npc);
		}
		
		if ((ZONE_GROUND != null) && !ZONE_GROUND.isCharacterInZone(npc) && (_valakas != null))
		{
			_valakas.teleToLocation(LOC_VALAKAS_LAIR);
		}
	}
	
	/**
	 * Moves the spawn point of Valakas. The Attackable AI teleports a monster back to its spawn point when its attack times out,
	 * which sent an awake Valakas back to the hidden position he was spawned at, outside the lair.
	 * @param npc Valakas instance.
	 * @param location new spawn point.
	 */
	private static void setHome(Npc npc, Location location)
	{
		if ((npc != null) && (npc.getSpawn() != null))
		{
			npc.getSpawn().setXYZ(location);
		}
	}
	
	/**
	 * Spawns dormant Valakas and initializes boss status to DORMANT.
	 */
	private void spawnDormantValakas()
	{
		_valakas = (GrandBoss) addSpawn(VALAKAS, LOC_VALAKAS_REGEN, false, 0);
		_valakas.teleToLocation(LOC_VALAKAS_HIDE);
		_valakas.setInvul(true);
		_valakas.setRunning();
		_valakas.getAI().setIntentionIdle();
		
		final GrandBossManager bossManager = GrandBossManager.getInstance();
		bossManager.addBoss(_valakas);
		bossManager.setStatus(VALAKAS, STATUS_DORMANT);
	}
	
	/**
	 * Starts encounter: moves Valakas into lair, runs intro cinematic and schedules AI tasks.
	 * @param npc Valakas instance.
	 */
	private void handleEncounterStart(Npc npc)
	{
		resetCombatState();
		_lastAttackTime = System.currentTimeMillis();
		npc.teleToLocation(LOC_VALAKAS_LAIR);
		setHome(npc, LOC_VALAKAS_LAIR);
		
		startQuestTimer(EVT_BROADCAST_SPAWN, BROADCAST_SPAWN_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_1, SPAWN_STEP_1_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_2, SPAWN_STEP_2_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_3, SPAWN_STEP_3_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_4, SPAWN_STEP_4_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_5, SPAWN_STEP_5_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_6, SPAWN_STEP_6_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_7, SPAWN_STEP_7_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_8, SPAWN_STEP_8_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_9, SPAWN_STEP_9_DELAY, npc, null);
		startQuestTimer(EVT_SPAWN_STEP_10, SPAWN_STEP_10_DELAY, npc, null);
	}
	
	/**
	 * Regeneration task and inactivity handling.
	 * @param npc Valakas instance.
	 */
	private void handleRegenTick(Npc npc)
	{
		final GrandBossManager bossManager = GrandBossManager.getInstance();
		if ((bossManager.getStatus(VALAKAS) == STATUS_FIGHTING) && ((_lastAttackTime + INACTIVITY_TIMEOUT) < System.currentTimeMillis()))
		{
			npc.getAI().setIntentionIdle();
			npc.teleToLocation(LOC_VALAKAS_REGEN);
			setHome(npc, LOC_VALAKAS_REGEN);
			bossManager.setStatus(VALAKAS, STATUS_DORMANT);
			npc.setCurrentHpMp(npc.getMaxHp(), npc.getMaxMp());
			despawnLavasaurs();
			resetCombatState();
			
			if (ZONE_LAIR != null)
			{
				ZONE_LAIR.oustAllPlayers();
			}
			
			cancelQuestTimer(EVT_REGEN_TICK, npc, null);
			cancelQuestTimer(EVT_SKILL_TICK, npc, null);
			return;
		}
		
		final BuffInfo effectInfo = npc.getEffectList().getBuffInfoBySkillId(SKILL_REGEN_ID);
		final int currentRegenLevel = (effectInfo != null) ? effectInfo.getSkill().getLevel() : 0;
		
		final double maxHp = npc.getMaxHp();
		final double currentHp = npc.getCurrentHp();
		
		if ((currentHp < (maxHp / 4.0)) && (currentRegenLevel != 4))
		{
			npc.setTarget(npc);
			npc.doCast(SkillData.getInstance().getSkill(SKILL_REGEN_ID, 4));
		}
		else if ((currentHp < ((maxHp * 2.0) / 4.0)) && (currentRegenLevel != 3))
		{
			npc.setTarget(npc);
			npc.doCast(SkillData.getInstance().getSkill(SKILL_REGEN_ID, 3));
		}
		else if ((currentHp < ((maxHp * 3.0) / 4.0)) && (currentRegenLevel != 2))
		{
			npc.setTarget(npc);
			npc.doCast(SkillData.getInstance().getSkill(SKILL_REGEN_ID, 2));
		}
		else if (currentRegenLevel != 1)
		{
			npc.setTarget(npc);
			npc.doCast(SkillData.getInstance().getSkill(SKILL_REGEN_ID, 1));
		}
	}
	
	/**
	 * Schedules skill AI evaluation.
	 * @param npc Valakas instance.
	 */
	private void handleSkillTick(Npc npc)
	{
		callSkillAI(npc);
	}
	
	/**
	 * Plays spawn sound and social action for all players inside the lair.
	 * @param npc Valakas instance.
	 */
	private void broadcastSpawnIntro(Npc npc)
	{
		if (ZONE_LAIR == null)
		{
			return;
		}
		
		for (Player player : ZONE_LAIR.getPlayersInside())
		{
			player.sendPacket(new PlaySound(1, "BS03_A", 0, 0, 0, 0, 0));
			player.sendPacket(new SocialAction(npc.getObjectId(), 3));
		}
	}
	
	private void handleSpawnStep1(Npc npc)
	{
		broadcastCamera(npc, 1800, 180, -1, 1500, 15000, 10000, 0, 0, 1, 0, 0);
	}
	
	private void handleSpawnStep2(Npc npc)
	{
		broadcastCamera(npc, 1300, 180, -5, 3000, 15000, 10000, 0, -5, 1, 0, 0);
	}
	
	private void handleSpawnStep3(Npc npc)
	{
		broadcastCamera(npc, 500, 180, -8, 600, 15000, 10000, 0, 60, 1, 0, 0);
	}
	
	private void handleSpawnStep4(Npc npc)
	{
		broadcastCamera(npc, 800, 180, -8, 2700, 15000, 10000, 0, 30, 1, 0, 0);
	}
	
	private void handleSpawnStep5(Npc npc)
	{
		broadcastCamera(npc, 200, 250, 70, 0, 15000, 10000, 30, 80, 1, 0, 0);
	}
	
	private void handleSpawnStep6(Npc npc)
	{
		broadcastCamera(npc, 1100, 250, 70, 2500, 15000, 10000, 30, 80, 1, 0, 0);
	}
	
	private void handleSpawnStep7(Npc npc)
	{
		broadcastCamera(npc, 700, 150, 30, 0, 15000, 10000, -10, 60, 1, 0, 0);
	}
	
	private void handleSpawnStep8(Npc npc)
	{
		broadcastCamera(npc, 1200, 150, 20, 2900, 15000, 10000, -10, 30, 1, 0, 0);
	}
	
	private void handleSpawnStep9(Npc npc)
	{
		broadcastCamera(npc, 750, 170, -10, 3400, 15000, 4000, 10, -15, 1, 0, 0);
	}
	
	private void handleSpawnStep10(Npc npc)
	{
		GrandBossManager.getInstance().setStatus(VALAKAS, STATUS_FIGHTING);
		npc.setInvul(false);
		
		startQuestTimer(EVT_REGEN_TICK, REGEN_TICK_DELAY, npc, null, true);
		startQuestTimer(EVT_SKILL_TICK, SKILL_TICK_DELAY, npc, null, true);
		
		if ((ZONE_LAIR != null) && GrandBossConfig.VALAKAS_RECOGNIZE_HERO)
		{
			for (Player player : ZONE_LAIR.getPlayersInside())
			{
				if (player.isHero())
				{
					ZONE_LAIR.broadcastPacket(new ExShowScreenMessage(player.getName() + "!!!! You cannot hope to defeat me with your meager strength.", 2, 4000));
					break;
				}
			}
		}
	}
	
	private void handleDieStep1(Npc npc)
	{
		broadcastCamera(npc, 2000, 130, -1, 0, 15000, 10000, 0, 0, 1, 1, 0);
	}
	
	private void handleDieStep2(Npc npc)
	{
		broadcastCamera(npc, 1100, 210, -5, 3000, 15000, 10000, -13, 0, 1, 1, 0);
	}
	
	private void handleDieStep3(Npc npc)
	{
		broadcastCamera(npc, 1300, 200, -8, 3000, 15000, 10000, 0, 15, 1, 1, 0);
	}
	
	private void handleDieStep4(Npc npc)
	{
		broadcastCamera(npc, 1000, 190, 0, 500, 15000, 10000, 0, 10, 1, 1, 0);
	}
	
	private void handleDieStep5(Npc npc)
	{
		broadcastCamera(npc, 1700, 120, 0, 2500, 15000, 10000, 12, 40, 1, 1, 0);
	}
	
	private void handleDieStep6(Npc npc)
	{
		broadcastCamera(npc, 1700, 20, 0, 700, 15000, 10000, 10, 10, 1, 1, 0);
	}
	
	private void handleDieStep7(Npc npc)
	{
		broadcastCamera(npc, 1700, 10, 0, 1000, 15000, 10000, 20, 70, 1, 1, 0);
	}
	
	private void handleDieStep8(Npc npc)
	{
		broadcastCamera(npc, 1700, 10, 0, 300, 15000, 250, 20, -20, 1, 1, 0);
		
		for (Location location : TELEPORT_CUBE_LOCATIONS)
		{
			addSpawn(TELEPORT_CUBE, location, false, TELEPORT_CUBE_LIFETIME);
		}
		
		startQuestTimer(EVT_REMOVE_PLAYERS, TELEPORT_CUBE_LIFETIME, null, null);
	}
	
	private void broadcastCamera(Npc npc, int distance, int yaw, int pitch, int time, int duration, int unk, int relYaw, int relPitch, int isWide, int unk2, int unk3)
	{
		if (ZONE_LAIR == null)
		{
			return;
		}
		
		ZONE_LAIR.broadcastPacket(new SpecialCamera(npc, distance, yaw, pitch, time, duration, unk, relYaw, relPitch, isWide, unk2, unk3));
	}
	
	/**
	 * Ejects all players from lair and returns them to town.
	 */
	private void oustPlayersFromLair()
	{
		if (ZONE_LAIR != null)
		{
			ZONE_LAIR.oustAllPlayers();
		}
	}
	
	/**
	 * Fallback tick (Mobius does not report self-targeted casts as finished): picks the next skill when Valakas is free.
	 * @param npc Valakas instance.
	 */
	private void callSkillAI(Npc npc)
	{
		if ((npc == null) || npc.isInvul())
		{
			return;
		}
		
		// Players keep hitting a fleeing Valakas and the Attackable AI turns him on them: keep him running to the flee point,
		// and end the flight on arrival (onMoveFinished does not fire when the move was interrupted) or after 15 seconds.
		if (_fleeing)
		{
			if ((_fleePoint == null) || (npc.calculateDistance2D(_fleePoint) < 150) || ((System.currentTimeMillis() - _fleeStart) > FLEE_TIMEOUT))
			{
				endFlee(npc);
			}
			else if (npc.getAI().getIntention() != Intention.MOVE_TO)
			{
				npc.getAI().setIntentionMoveTo(_fleePoint);
			}
			return;
		}
		
		if (!isFree(npc))
		{
			return;
		}
		
		chooseTargetAndCast(npc);
	}
	
	/**
	 * aCis: Valakas acts only when it is not already casting or running to a flee point.
	 * @param npc Valakas instance.
	 * @return {@code true} if a new skill can be chosen.
	 */
	private boolean isFree(Npc npc)
	{
		if (npc.isCastingNow() || _fleeing)
		{
			return false;
		}
		
		final Intention intention = npc.getAI().getIntention();
		return (intention != Intention.CAST) && (intention != Intention.MOVE_TO);
	}
	
	/**
	 * aCis hate update: the attacker's own slot is raised, otherwise it replaces one of the three slots.
	 * @param creature the attacker or the healer seen.
	 * @param value the hate value.
	 */
	private void refreshHate(Creature creature, int value)
	{
		for (int i = 0; i < 3; i++)
		{
			if (_hateTarget[i] == creature)
			{
				if ((value + 1000) > _hateValue[i])
				{
					_hateValue[i] = value + getRandom(3000);
				}
				return;
			}
		}
		
		int slot;
		if (_hateValue[0] > _hateValue[1])
		{
			slot = 1;
		}
		else if (_hateValue[0] == _hateValue[1])
		{
			slot = getRandomBoolean() ? 0 : 1;
		}
		else
		{
			slot = 0;
		}
		
		if (_hateValue[slot] > _hateValue[2])
		{
			slot = 2;
		}
		else if (_hateValue[slot] == _hateValue[2])
		{
			slot = getRandomBoolean() ? slot : 2;
		}
		
		_hateValue[slot] = value + getRandom(3000);
		_hateTarget[slot] = creature;
	}
	
	/**
	 * aCis: takes the most hated creature (forgetting dead ones and those farther than 5000), lowers its hate to 500 with 70% chance, and casts by HP stage.
	 * @param npc Valakas instance.
	 */
	private void chooseTargetAndCast(Npc npc)
	{
		for (int i = 0; i < 3; i++)
		{
			final Creature target = _hateTarget[i];
			if ((target == null) || target.isDead() || (npc.calculateDistance3D(target) > HATE_FORGET_RANGE))
			{
				_hateValue[i] = 0;
			}
		}
		
		int slot = (_hateValue[0] > _hateValue[1]) ? 0 : 1;
		if (_hateValue[2] > _hateValue[slot])
		{
			slot = 2;
		}
		
		if (_hateValue[slot] <= 0)
		{
			return;
		}
		
		final Creature target = _hateTarget[slot];
		if (getRandom(100) < 70)
		{
			_hateValue[slot] = 500;
		}
		
		final double hpRatio = npc.getCurrentHp() / npc.getMaxHp();
		if (hpRatio < 0.25)
		{
			castSkills(npc, target, 20, 15, 15, 10, 35, 20, 15);
		}
		else if (hpRatio < 0.5)
		{
			castSkills(npc, target, 5, 10, 10, 10, 20, 5, 10);
		}
		else if (hpRatio < 0.75)
		{
			castSkills(npc, target, 0, 5, 5, 10, 15, 0, 5);
		}
		else
		{
			castSkills(npc, target, 0, 10, 5, 10, 15, 0, 10);
		}
	}
	
	/**
	 * aCis valakasCastSkills: Meteor, Fear, Rear Strike (only once readied) and Rear Throw against targets in the tail cone, Breath, else a paw attack by side. Targets high above get Meteor, Fear or the high Breath.
	 */
	private void castSkills(Npc npc, Creature target, int meteorChance, int fearChance, int rearStrikeChance, int rearThrowChance, int breathChance, int airMeteorChance, int airFearChance)
	{
		final double direction = relativeDirection(npc, target);
		final double distance = npc.calculateDistance3D(target);
		final boolean tailCone = ((distance < 1423) && (direction < (180 + 8)) && (direction > (180 - 8))) || ((distance < 802) && (direction < (180 + 14)) && (direction > (180 - 14)));
		
		if (target.getZ() < (npc.getZ() + AIR_Z_DIFFERENCE))
		{
			if (getRandom(100) < meteorChance)
			{
				castOn(npc, npc, METEOR);
			}
			else if (getRandom(100) < fearChance)
			{
				castOn(npc, target, FEAR);
			}
			else if ((getRandom(100) < rearStrikeChance) && tailCone && _rearAttackReady)
			{
				castOn(npc, target, REAR_STRIKE);
			}
			else if ((getRandom(100) < rearThrowChance) && tailCone)
			{
				castOn(npc, target, REAR_THROW);
			}
			else if (getRandom(100) < breathChance)
			{
				castOn(npc, target, BREATH_LOW);
			}
			else if ((direction > 0) && (direction <= 180))
			{
				castOn(npc, target, NORMAL_ATTACK_RIGHT);
			}
			else
			{
				castOn(npc, target, NORMAL_ATTACK_LEFT);
			}
		}
		else if (getRandom(100) < airMeteorChance)
		{
			castOn(npc, npc, METEOR);
		}
		else if (getRandom(100) < airFearChance)
		{
			castOn(npc, target, FEAR);
		}
		else
		{
			castOn(npc, target, BREATH_HIGH);
		}
	}
	
	private void castOn(Npc npc, Creature target, SkillHolder holder)
	{
		final Skill skill = holder.getSkill();
		if ((skill == null) || !npc.checkDoCastConditions(skill))
		{
			return;
		}
		
		npc.setTarget(target);
		npc.getAI().setIntentionCast(skill, target);
	}
	
	/**
	 * Direction of the target seen from Valakas, relative to where Valakas faces: 0 is in front, 180 is behind.
	 */
	private static double relativeDirection(Npc npc, Creature target)
	{
		final double angle = LocationUtil.calculateAngleFrom(npc, target) - LocationUtil.convertHeadingToDegree(npc.getHeading());
		return ((angle % 360) + 360) % 360;
	}
	
	private static Location closestFleePoint(Npc npc)
	{
		Location closest = FLEE_POINTS[0];
		double closestDistance = Double.MAX_VALUE;
		for (Location location : FLEE_POINTS)
		{
			final double distance = npc.calculateDistance3D(location);
			if (distance < closestDistance)
			{
				closest = location;
				closestDistance = distance;
			}
		}
		
		return closest;
	}
	
	private static boolean isCleric(Player player)
	{
		final int classId = player.getPlayerClass().getId();
		for (int id : CLERIC_GROUP)
		{
			if (id == classId)
			{
				return true;
			}
		}
		
		return false;
	}
	
	private void resetCombatState()
	{
		for (int i = 0; i < 3; i++)
		{
			_hateTarget[i] = null;
			_hateValue[i] = 0;
		}
		
		_airDamage = 0;
		_groundDamage = 0;
		_fleeing = false;
		_fleePoint = null;
		_rearDamage = 0;
		_rearCheckDamage = 0;
		_rearAttackReady = false;
	}
	
	@Override
	public void unload(boolean removeFromList)
	{
		if (_valakas != null)
		{
			_valakas.deleteMe();
			_valakas = null;
		}
		
		super.unload(removeFromList);
	}
	
	public static void main(String[] args)
	{
		new Valakas();
	}
}
