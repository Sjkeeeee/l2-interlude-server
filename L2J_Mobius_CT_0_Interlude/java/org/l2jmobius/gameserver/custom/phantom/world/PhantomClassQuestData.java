/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;

/**
 * Authentic Interlude 1st-class (Q00401-Q00418) and 2nd-class (Q00211-Q00233) quest &amp; Village Master registry
 * covering every active phantom class lineage.
 */
public final class PhantomClassQuestData
{
	public static final int FIRST_QUEST_MIN_LEVEL = 19;
	public static final int FIRST_TRANSFER_LEVEL = 20;
	public static final int SECOND_QUEST_MIN_LEVEL = 39;
	public static final int SECOND_TRANSFER_LEVEL = 40;
	
	public record QuestDef(
		int questId,
		String questName,
		int markItemId,
		int minLevel,
		int startNpcId,
		int[] talkNpcIds,
		int[] killMobIds,
		int[] questWeaponIds,
		boolean requiresFistOrUnarmed)
	{
	}
	
	public record TransferPlan(
		PlayerClass fromClass,
		PlayerClass targetClass,
		int tier,
		int questStartLevel,
		int transferLevel,
		int[] questIds,
		int[] markItemIds,
		String villageMasterScript,
		String villageMasterEvent,
		int[] villageMasterNpcIds)
	{
	}
	
	private static final int[] VM_ELF_HUMAN_FIGHTER_1 = { 30066, 30288, 30373, 32094 };
	private static final int[] VM_ELF_HUMAN_WIZARD_1 = { 30037, 30070, 30289, 32095, 32098 };
	private static final int[] VM_DARK_ELF_1 = { 30290, 30297, 30462 };
	private static final int[] VM_ORC_1 = { 30500, 30505, 30508, 32097 };
	private static final int[] VM_DWARF_WH_1 = { 30498, 30503, 30594, 32092 };
	private static final int[] VM_DWARF_BS_1 = { 30499, 30504, 30595, 32093 };
	
	private static final int[] VM_ELF_HUMAN_FIGHTER_2 = { 30109, 30187, 30689, 30849, 30900, 31276, 31321, 31965 };
	private static final int[] VM_ELF_HUMAN_WIZARD_2 = { 30115, 30174, 30176, 30694, 30854, 31331, 31755, 31996 };
	private static final int[] VM_ELF_HUMAN_CLERIC_2 = { 30120, 30191, 30857, 30905, 31279, 31328, 31968 };
	private static final int[] VM_DARK_ELF_2 = { 30195, 30699, 30474, 31324, 30862, 30910, 31285, 31334, 31974, 32096 };
	private static final int[] VM_ORC_2 = { 30513, 30681, 30704, 30865, 30913, 31288, 31326, 31336, 31977 };
	private static final int[] VM_DWARF_WH_2 = { 30511, 30676, 30685, 30845, 30894, 31269, 31314, 31958 };
	private static final int[] VM_DWARF_BS_2 = { 30512, 30677, 30687, 30847, 30897, 31272, 31317, 31961 };
	
	private static final Map<Integer, QuestDef> QUESTS = new HashMap<>();
	private static final Map<PlayerClass, List<TransferPlan>> PLANS_BY_FROM = new EnumMap<>(PlayerClass.class);
	private static final Map<PlayerClass, TransferPlan> PLAN_BY_TARGET = new EnumMap<>(PlayerClass.class);
	
	static
	{
		registerQuest(new QuestDef(211, "Q00211_TrialOfTheChallenger", 2627, 35, 30644, new int[]{30644, 30535, 30645, 30646, 30647}, new int[]{27110, 27112, 27113, 27114}, new int[]{}, false));
		registerQuest(new QuestDef(212, "Q00212_TrialOfDuty", 2633, 35, 30109, new int[]{30109, 30116, 30311, 30653, 30654, 30655, 30656}, new int[]{20144, 20190, 20191, 20200, 20201, 20270, 27119, 20577, 20578, 20579, 20580, 20581, 20582}, new int[]{3027}, false));
		registerQuest(new QuestDef(213, "Q00213_TrialOfTheSeeker", 2673, 35, 30106, new int[]{30106, 30064, 30526, 30684, 30715}, new int[]{20198, 20080, 20211, 20249, 20495, 20088, 20234, 20270, 20580, 20158}, new int[]{}, false));
		registerQuest(new QuestDef(214, "Q00214_TrialOfTheScholar", 2674, 35, 30461, new int[]{30461, 30070, 30071, 30103, 30111, 30115, 30230, 30316, 30458, 30608, 30609, 30610, 30611, 30612}, new int[]{20068, 20158, 20201, 20235, 20279, 20269, 20552, 20554, 20567, 20580}, new int[]{}, false));
		registerQuest(new QuestDef(215, "Q00215_TrialOfThePilgrim", 2721, 35, 30648, new int[]{30648, 30571, 30649, 30550, 30651, 30650, 30117, 30036, 30362, 30652, 30612}, new int[]{27116, 27117, 27118}, new int[]{}, false));
		registerQuest(new QuestDef(216, "Q00216_TrialOfTheGuildsman", 3119, 35, 30103, new int[]{30103, 30210, 30283, 30298, 30688}, new int[]{20079, 20080, 20083, 20154, 20155, 20156, 20168, 20200, 20201, 20202, 20267, 20268, 20269, 20270, 20271}, new int[]{}, false));
		registerQuest(new QuestDef(217, "Q00217_TestimonyOfTrust", 2734, 37, 30191, new int[]{30191, 30154, 30358, 30464, 30657, 30565, 30515, 30531, 30621, 30031}, new int[]{20013, 20019, 20036, 20044, 27121, 27120, 20550, 20082, 20084, 20086, 20087, 20088, 20157, 20230, 20232, 20234, 20553, 20213}, new int[]{}, false));
		registerQuest(new QuestDef(218, "Q00218_TestimonyOfLife", 3140, 37, 30460, new int[]{30460, 30154, 30300, 30371, 30375, 30419, 30655}, new int[]{20145, 20176, 20233, 27077, 20550, 20581, 20582, 20082, 20084, 20086, 20087, 20088}, new int[]{3026}, false));
		registerQuest(new QuestDef(219, "Q00219_TestimonyOfFate", 3172, 37, 30476, new int[]{30476, 30614, 30463, 30613, 30114, 30210, 30358, 30419, 31845, 31850}, new int[]{20144, 20157, 20158, 20192, 20193, 20202, 20230, 20232, 20233, 20234, 20270, 20554, 20582, 20600, 27079}, new int[]{}, false));
		registerQuest(new QuestDef(220, "Q00220_TestimonyOfGlory", 3203, 37, 30514, new int[]{30514, 30501, 30515, 30565, 30571, 30615, 30616, 30617, 30618, 30619, 30642}, new int[]{20192, 20234, 20550, 20563, 20583, 20584, 20585, 20586, 20587, 20588, 20601, 20602, 20778, 20779, 27080, 27081, 27082, 27083, 27086}, new int[]{}, false));
		registerQuest(new QuestDef(221, "Q00221_TestimonyOfProsperity", 3238, 37, 30104, new int[]{30104, 30005, 30368, 30466, 30517, 30519, 30531, 30532, 30533, 30534, 30535, 30536, 30553, 30554, 30555, 30556, 30597, 30620, 30621, 30622}, new int[]{20223, 20155, 20156, 20157, 20154, 20228, 20230, 20231, 20232, 20233, 20234}, new int[]{}, false));
		registerQuest(new QuestDef(222, "Q00222_TestOfTheDuelist", 2762, 39, 30623, new int[]{30623}, new int[]{20085, 20090, 20234, 20202, 20270, 20552, 20582, 20564, 20601, 20602, 20214, 20217, 20554, 20588, 20604}, new int[]{}, false));
		registerQuest(new QuestDef(223, "Q00223_TestOfTheChampion", 3276, 39, 30624, new int[]{30624, 30093, 30196, 30625}, new int[]{20145, 20158, 27088, 27089, 20551, 20553, 20577, 20578, 20579, 20580, 20581, 20582, 20780}, new int[]{}, false));
		registerQuest(new QuestDef(224, "Q00224_TestOfSagittarius", 3293, 39, 30702, new int[]{30702, 30626, 30653, 30514, 30717}, new int[]{20079, 20080, 20081, 20082, 20084, 20086, 20089, 20090, 20269, 20270, 20230, 20232, 20234, 20233, 20551, 20563, 20577, 20578, 20579, 20580, 20581, 20582, 27090}, new int[]{3028}, false));
		registerQuest(new QuestDef(225, "Q00225_TestOfTheSearcher", 2809, 39, 30690, new int[]{30690, 30291, 30420, 30627, 30628, 30728, 30729, 30730}, new int[]{20144, 20551, 20555, 20781, 27093, 27092}, new int[]{}, false));
		registerQuest(new QuestDef(226, "Q00226_TestOfTheHealer", 2820, 39, 30473, new int[]{30473, 30327, 30424, 30428, 30658, 30659, 30660, 30661, 30662, 30663, 30664, 30665, 30674}, new int[]{27123, 27124, 27125, 27126, 27127, 27134}, new int[]{}, false));
		registerQuest(new QuestDef(227, "Q00227_TestOfTheReformer", 2821, 39, 30118, new int[]{30118, 30666, 30667, 30668, 30669, 30670, 30732}, new int[]{20022, 20100, 20102, 20104, 20404, 27099, 27128, 27129, 27130, 27131, 27132}, new int[]{}, false));
		registerQuest(new QuestDef(228, "Q00228_TestOfMagus", 2840, 39, 30629, new int[]{30629, 30391, 30409, 30411, 30412, 30413, 30612}, new int[]{20145, 20157, 20176, 20230, 20231, 20232, 20234, 20553, 20564, 20565, 20566, 27095, 27096, 27097, 27098}, new int[]{}, false));
		registerQuest(new QuestDef(229, "Q00229_TestOfWitchcraft", 3307, 39, 30630, new int[]{30630, 30063, 30098, 30110, 30188, 30314, 30417, 30435, 30476, 30631, 30632, 30633}, new int[]{20557, 20565, 20577, 20578, 20579, 20580, 20581, 20582, 20601, 20602, 27099, 27100, 27101}, new int[]{}, false));
		registerQuest(new QuestDef(230, "Q00230_TestOfTheSummoner", 3336, 39, 30634, new int[]{30634, 30635, 30636, 30637, 30638, 30639, 30640, 30063}, new int[]{20089, 20090, 20176, 20192, 20193, 20267, 20268, 20269, 20270, 20271, 20552, 20553, 20555, 20563, 20577, 20578, 20579, 20580, 20581, 20582, 20600, 27102, 27103, 27104, 27105, 27106, 27107}, new int[]{}, false));
		registerQuest(new QuestDef(231, "Q00231_TestOfTheMaestro", 2867, 39, 30531, new int[]{30531, 30532, 30533, 30534, 30535, 30536, 30556, 30671, 30672, 30673}, new int[]{20225, 20229, 20233, 27133}, new int[]{}, false));
		registerQuest(new QuestDef(232, "Q00232_TestOfTheLord", 3390, 39, 30565, new int[]{30565, 30642, 30568, 30510, 30564, 30641, 30567, 30558, 30566, 30515, 30649, 30643}, new int[]{20233, 20269, 20270, 20564, 20583, 20584, 20585, 20586, 20587, 20588, 20778, 20779}, new int[]{}, false));
		registerQuest(new QuestDef(233, "Q00233_TestOfTheWarSpirit", 2879, 39, 30510, new int[]{30510, 30030, 30436, 30507, 30515, 30630, 30649, 30682}, new int[]{20089, 20090, 20158, 20213, 20214, 20215, 20581, 20582, 20601, 20602, 27108}, new int[]{}, false));
		registerQuest(new QuestDef(401, "Q00401_PathOfTheWarrior", 1145, 19, 30010, new int[]{30010, 30253}, new int[]{20035, 20038, 20042, 20043}, new int[]{1142}, false));
		registerQuest(new QuestDef(402, "Q00402_PathOfTheHumanKnight", 1161, 19, 30417, new int[]{30417, 30332, 30289, 30379, 30037, 30039, 30031, 30653, 30311}, new int[]{20775, 27024, 20038, 20043, 20050, 20030, 20027, 20024, 20103, 20106, 20108, 20404}, new int[]{}, false));
		registerQuest(new QuestDef(403, "Q00403_PathOfTheRogue", 1190, 19, 30379, new int[]{30379, 30425}, new int[]{20035, 20042, 20045, 20051, 20054, 20060, 27038}, new int[]{1182, 1181}, false));
		registerQuest(new QuestDef(404, "Q00404_PathOfTheHumanWizard", 1292, 19, 30391, new int[]{30391, 30409, 30410, 30411, 30412, 30413}, new int[]{20021, 20359, 27030}, new int[]{}, false));
		registerQuest(new QuestDef(405, "Q00405_PathOfTheCleric", 1201, 19, 30022, new int[]{30022, 30253, 30333, 30030, 30408, 30017}, new int[]{20029, 20026}, new int[]{}, false));
		registerQuest(new QuestDef(406, "Q00406_PathOfTheElvenKnight", 1204, 19, 30327, new int[]{30327, 30317}, new int[]{20035, 20042, 20045, 20051, 20054, 20060, 20782}, new int[]{}, false));
		registerQuest(new QuestDef(407, "Q00407_PathOfTheElvenScout", 1217, 19, 30328, new int[]{30328, 30337, 30334, 30426}, new int[]{20053, 27031}, new int[]{}, false));
		registerQuest(new QuestDef(408, "Q00408_PathOfTheElvenWizard", 1230, 19, 30414, new int[]{30414, 30157, 30371, 30423}, new int[]{20047, 20019, 20466}, new int[]{}, false));
		registerQuest(new QuestDef(409, "Q00409_PathOfTheElvenOracle", 1235, 19, 30293, new int[]{30293, 30424, 30428}, new int[]{27032, 27033, 27034, 27035}, new int[]{}, false));
		registerQuest(new QuestDef(410, "Q00410_PathOfThePalusKnight", 1244, 19, 30329, new int[]{30329, 30422}, new int[]{20038, 20043, 20049}, new int[]{}, false));
		registerQuest(new QuestDef(411, "Q00411_PathOfTheAssassin", 1252, 19, 30416, new int[]{30416, 30419, 30382}, new int[]{27036, 20369}, new int[]{}, false));
		registerQuest(new QuestDef(412, "Q00412_PathOfTheDarkWizard", 1261, 19, 30421, new int[]{30421, 30415, 30418, 30419}, new int[]{20015, 20022, 20045, 20517, 20518}, new int[]{}, false));
		registerQuest(new QuestDef(413, "Q00413_PathOfTheShillienOracle", 1270, 19, 30330, new int[]{30330, 30375, 30377}, new int[]{20776, 20457, 20458, 20514, 20515}, new int[]{}, false));
		registerQuest(new QuestDef(414, "Q00414_PathOfTheOrcRaider", 1592, 19, 30570, new int[]{30570, 30501, 31978}, new int[]{20320, 27045, 27054, 27320}, new int[]{}, false));
		registerQuest(new QuestDef(415, "Q00415_PathOfTheOrcMonk", 1615, 19, 30587, new int[]{30587, 30590, 30501, 30591, 32056, 31979}, new int[]{20014, 20017, 20024, 20359, 20415, 20476, 20478, 20479, 21118}, new int[]{}, true));
		registerQuest(new QuestDef(416, "Q00416_PathOfTheOrcShaman", 1631, 19, 30585, new int[]{30585, 30502, 30592, 30593, 31979, 32057, 32090}, new int[]{20038, 20043, 20335, 20415, 20478, 20479, 27056, 27319}, new int[]{}, false));
		registerQuest(new QuestDef(417, "Q00417_PathOfTheScavenger", 1642, 19, 30524, new int[]{30524, 30316, 30517, 30519, 30525, 30538, 30556, 30557, 31958}, new int[]{20403, 20508, 20777, 27058}, new int[]{}, false));
		registerQuest(new QuestDef(418, "Q00418_PathOfTheArtisan", 1635, 19, 30527, new int[]{30527, 30317, 30298, 32052, 31963, 30531, 31956}, new int[]{20389, 20390, 20017}, new int[]{}, false));
		
		// --- 1st Class Transfer Plans (18 classes) ---
		registerPlan1(PlayerClass.FIGHTER, PlayerClass.WARRIOR, 401, "ElfHumanFighterChange1", "1", VM_ELF_HUMAN_FIGHTER_1);
		registerPlan1(PlayerClass.FIGHTER, PlayerClass.KNIGHT, 402, "ElfHumanFighterChange1", "4", VM_ELF_HUMAN_FIGHTER_1);
		registerPlan1(PlayerClass.FIGHTER, PlayerClass.ROGUE, 403, "ElfHumanFighterChange1", "7", VM_ELF_HUMAN_FIGHTER_1);
		registerPlan1(PlayerClass.MAGE, PlayerClass.WIZARD, 404, "ElfHumanWizardChange1", "11", VM_ELF_HUMAN_WIZARD_1);
		registerPlan1(PlayerClass.MAGE, PlayerClass.CLERIC, 405, "ElfHumanWizardChange1", "15", VM_ELF_HUMAN_WIZARD_1);
		
		registerPlan1(PlayerClass.ELVEN_FIGHTER, PlayerClass.ELVEN_KNIGHT, 406, "ElfHumanFighterChange1", "19", VM_ELF_HUMAN_FIGHTER_1);
		registerPlan1(PlayerClass.ELVEN_FIGHTER, PlayerClass.ELVEN_SCOUT, 407, "ElfHumanFighterChange1", "22", VM_ELF_HUMAN_FIGHTER_1);
		registerPlan1(PlayerClass.ELVEN_MAGE, PlayerClass.ELVEN_WIZARD, 408, "ElfHumanWizardChange1", "26", VM_ELF_HUMAN_WIZARD_1);
		registerPlan1(PlayerClass.ELVEN_MAGE, PlayerClass.ORACLE, 409, "ElfHumanWizardChange1", "29", VM_ELF_HUMAN_WIZARD_1);
		
		// DarkElfChange1 uses array index: 0=PK(32), 1=AS(35), 2=DW(39), 3=SO(42)
		registerPlan1(PlayerClass.DARK_FIGHTER, PlayerClass.PALUS_KNIGHT, 410, "DarkElfChange1", "0", VM_DARK_ELF_1);
		registerPlan1(PlayerClass.DARK_FIGHTER, PlayerClass.ASSASSIN, 411, "DarkElfChange1", "1", VM_DARK_ELF_1);
		registerPlan1(PlayerClass.DARK_MAGE, PlayerClass.DARK_WIZARD, 412, "DarkElfChange1", "2", VM_DARK_ELF_1);
		registerPlan1(PlayerClass.DARK_MAGE, PlayerClass.SHILLIEN_ORACLE, 413, "DarkElfChange1", "3", VM_DARK_ELF_1);
		
		registerPlan1(PlayerClass.ORC_FIGHTER, PlayerClass.ORC_RAIDER, 414, "OrcChange1", "45", VM_ORC_1);
		registerPlan1(PlayerClass.ORC_FIGHTER, PlayerClass.ORC_MONK, 415, "OrcChange1", "47", VM_ORC_1);
		registerPlan1(PlayerClass.ORC_MAGE, PlayerClass.ORC_SHAMAN, 416, "OrcChange1", "50", VM_ORC_1);
		
		registerPlan1(PlayerClass.DWARVEN_FIGHTER, PlayerClass.SCAVENGER, 417, "DwarfWarehouseChange1", "54", VM_DWARF_WH_1);
		registerPlan1(PlayerClass.DWARVEN_FIGHTER, PlayerClass.ARTISAN, 418, "DwarfBlacksmithChange1", "56", VM_DWARF_BS_1);
		
		// --- 2nd Class Transfer Plans (31 classes) ---
		// Human Fighter
		registerPlan2(PlayerClass.WARRIOR, PlayerClass.GLADIATOR, 211, 217, 222, "ElfHumanFighterChange2", "2", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.WARRIOR, PlayerClass.WARLORD, 211, 217, 223, "ElfHumanFighterChange2", "3", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.KNIGHT, PlayerClass.PALADIN, 212, 217, 226, "ElfHumanFighterChange2", "5", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.KNIGHT, PlayerClass.DARK_AVENGER, 212, 217, 229, "ElfHumanFighterChange2", "6", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.ROGUE, PlayerClass.TREASURE_HUNTER, 213, 217, 225, "ElfHumanFighterChange2", "8", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.ROGUE, PlayerClass.HAWKEYE, 213, 217, 224, "ElfHumanFighterChange2", "9", VM_ELF_HUMAN_FIGHTER_2);
		// Human Mystic
		registerPlan2(PlayerClass.WIZARD, PlayerClass.SORCERER, 214, 217, 228, "ElfHumanWizardChange2", "12", VM_ELF_HUMAN_WIZARD_2);
		registerPlan2(PlayerClass.WIZARD, PlayerClass.NECROMANCER, 214, 217, 229, "ElfHumanWizardChange2", "13", VM_ELF_HUMAN_WIZARD_2);
		registerPlan2(PlayerClass.WIZARD, PlayerClass.WARLOCK, 214, 217, 230, "ElfHumanWizardChange2", "14", VM_ELF_HUMAN_WIZARD_2);
		registerPlan2(PlayerClass.CLERIC, PlayerClass.BISHOP, 215, 217, 226, "ElfHumanClericChange2", "16", VM_ELF_HUMAN_CLERIC_2);
		registerPlan2(PlayerClass.CLERIC, PlayerClass.PROPHET, 215, 217, 227, "ElfHumanClericChange2", "17", VM_ELF_HUMAN_CLERIC_2);
		// Elven Fighter
		registerPlan2(PlayerClass.ELVEN_KNIGHT, PlayerClass.TEMPLE_KNIGHT, 212, 218, 226, "ElfHumanFighterChange2", "20", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.ELVEN_KNIGHT, PlayerClass.SWORDSINGER, 211, 218, 222, "ElfHumanFighterChange2", "21", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.ELVEN_SCOUT, PlayerClass.PLAINS_WALKER, 213, 218, 225, "ElfHumanFighterChange2", "23", VM_ELF_HUMAN_FIGHTER_2);
		registerPlan2(PlayerClass.ELVEN_SCOUT, PlayerClass.SILVER_RANGER, 213, 218, 224, "ElfHumanFighterChange2", "24", VM_ELF_HUMAN_FIGHTER_2);
		// Elven Mystic
		registerPlan2(PlayerClass.ELVEN_WIZARD, PlayerClass.SPELLSINGER, 214, 218, 228, "ElfHumanWizardChange2", "27", VM_ELF_HUMAN_WIZARD_2);
		registerPlan2(PlayerClass.ELVEN_WIZARD, PlayerClass.ELEMENTAL_SUMMONER, 214, 218, 230, "ElfHumanWizardChange2", "28", VM_ELF_HUMAN_WIZARD_2);
		registerPlan2(PlayerClass.ORACLE, PlayerClass.ELDER, 215, 218, 226, "ElfHumanClericChange2", "30", VM_ELF_HUMAN_CLERIC_2);
		// Dark Elf (DarkElfChange2 uses array index: 0=SK, 1=BD, 2=SE, 3=AW, 4=PR, 5=SH, 6=PS)
		registerPlan2(PlayerClass.PALUS_KNIGHT, PlayerClass.SHILLIEN_KNIGHT, 212, 219, 229, "DarkElfChange2", "0", VM_DARK_ELF_2);
		registerPlan2(PlayerClass.PALUS_KNIGHT, PlayerClass.BLADEDANCER, 211, 219, 222, "DarkElfChange2", "1", VM_DARK_ELF_2);
		registerPlan2(PlayerClass.SHILLIEN_ORACLE, PlayerClass.SHILLIEN_ELDER, 215, 219, 227, "DarkElfChange2", "2", VM_DARK_ELF_2);
		registerPlan2(PlayerClass.ASSASSIN, PlayerClass.ABYSS_WALKER, 213, 219, 225, "DarkElfChange2", "3", VM_DARK_ELF_2);
		registerPlan2(PlayerClass.ASSASSIN, PlayerClass.PHANTOM_RANGER, 213, 219, 224, "DarkElfChange2", "4", VM_DARK_ELF_2);
		registerPlan2(PlayerClass.DARK_WIZARD, PlayerClass.SPELLHOWLER, 214, 219, 228, "DarkElfChange2", "5", VM_DARK_ELF_2);
		registerPlan2(PlayerClass.DARK_WIZARD, PlayerClass.PHANTOM_SUMMONER, 214, 219, 230, "DarkElfChange2", "6", VM_DARK_ELF_2);
		// Orc
		registerPlan2(PlayerClass.ORC_RAIDER, PlayerClass.DESTROYER, 211, 220, 223, "OrcChange2", "46", VM_ORC_2);
		registerPlan2(PlayerClass.ORC_MONK, PlayerClass.TYRANT, 211, 220, 222, "OrcChange2", "48", VM_ORC_2);
		registerPlan2(PlayerClass.ORC_SHAMAN, PlayerClass.OVERLORD, 215, 220, 232, "OrcChange2", "51", VM_ORC_2);
		registerPlan2(PlayerClass.ORC_SHAMAN, PlayerClass.WARCRYER, 215, 220, 233, "OrcChange2", "52", VM_ORC_2);
		// Dwarf
		registerPlan2(PlayerClass.SCAVENGER, PlayerClass.BOUNTY_HUNTER, 216, 221, 225, "DwarfWarehouseChange2", "55", VM_DWARF_WH_2);
		registerPlan2(PlayerClass.ARTISAN, PlayerClass.WARSMITH, 216, 221, 231, "DwarfBlacksmithChange2", "57", VM_DWARF_BS_2);
	}
	
	/**
	 * One real step of a multi-stage class quest: at a given cond (optionally narrowed by quest items held / not held),
	 * either talk to a specific NPC (running the real dialog/events) or kill specific quest monsters.
	 * @param cond quest cond this step applies to
	 * @param talk true = talk to NPC {@code targetIds[0]}; false = kill one of {@code targetIds}
	 * @param targetIds NPC id, or the monster ids that advance this stage
	 * @param respawnMobId for script-spawned NPCs/monsters: the monster whose death (or the NPC interaction) spawns the target again, 0 if permanent
	 * @param spawnX/spawnY/spawnZ where the script-spawned target / respawnMobId lives, used to walk back there when it is not spawned
	 * @param hasItems quest items the player must hold for this step to apply (item-driven quests that never change cond)
	 * @param lacksItems quest items the player must not hold for this step to apply
	 * @param countItem quest item whose count gates this step (0 = none)
	 * @param countMin minimum count of countItem
	 * @param countMax maximum count of countItem (Integer.MAX_VALUE = no upper bound)
	 */
	public record QuestStep(int cond, boolean talk, int[] targetIds, int respawnMobId, int spawnX, int spawnY, int spawnZ, int[] hasItems, int[] lacksItems, int countItem, int countMin, int countMax)
	{
		public int targetId()
		{
			return targetIds[0];
		}
		
		public int altTargetId()
		{
			return (targetIds.length > 1) ? targetIds[1] : 0;
		}
		
		public boolean matches(Player player)
		{
			for (int id : hasItems)
			{
				if (player.getInventory().getItemByItemId(id) == null)
				{
					return false;
				}
			}
			for (int id : lacksItems)
			{
				if (player.getInventory().getItemByItemId(id) != null)
				{
					return false;
				}
			}
			if (countItem > 0)
			{
				final Item it = player.getInventory().getItemByItemId(countItem);
				final long c = (it == null) ? 0 : it.getCount();
				if ((c < countMin) || (c > countMax))
				{
					return false;
				}
			}
			return varGateMatches(this, player);
		}
	}
	
	/** Quest-variable gates (e.g. Q00231 bCond/aCond/fCond), keyed by step instance. */
	private record VarGate(String questName, String var, int min, int max)
	{
	}
	
	private static final Map<QuestStep, VarGate> VAR_GATES = new IdentityHashMap<>();
	
	/** Same step, only while the quest variable is within [min, max] (unset counts as 0). */
	private static QuestStep varIs(QuestStep s, String questName, String var, int min, int max)
	{
		VAR_GATES.put(s, new VarGate(questName, var, min, max));
		return s;
	}
	
	static boolean varGateMatches(QuestStep s, Player player)
	{
		final VarGate g = VAR_GATES.get(s);
		if (g == null)
		{
			return true;
		}
		final QuestState st = player.getQuestState(g.questName());
		final int v = (st == null) ? 0 : st.getInt(g.var());
		return (v >= g.min()) && (v <= g.max());
	}
	
	private static final int[] NONE = new int[0];
	private static final int MAXC = Integer.MAX_VALUE;
	
	/** Kill one of {@code mobs} at this cond. */
	private static QuestStep K(int cond, int... mobs)
	{
		return new QuestStep(cond, false, mobs, 0, 0, 0, 0, NONE, NONE, 0, 0, MAXC);
	}
	
	/** Kill a script-spawned monster at this cond; if it is not spawned, go to (x,y,z) and wait for it. */
	private static QuestStep KS(int cond, int mob, int x, int y, int z)
	{
		return new QuestStep(cond, false, new int[] { mob }, 0, x, y, z, NONE, NONE, 0, 0, MAXC);
	}
	
	/** Talk to {@code npc} at this cond. */
	private static QuestStep T(int cond, int npc)
	{
		return new QuestStep(cond, true, new int[] { npc }, 0, 0, 0, 0, NONE, NONE, 0, 0, MAXC);
	}
	
	/** Talk to a script-spawned NPC; if it despawned, kill {@code respawnMob} (living at x,y,z) to spawn it again. */
	private static QuestStep TS(int cond, int npc, int respawnMob, int x, int y, int z)
	{
		return new QuestStep(cond, true, new int[] { npc }, respawnMob, x, y, z, NONE, NONE, 0, 0, MAXC);
	}
	
	/** Same step, only while the player holds all {@code has} and none of {@code lacks}. */
	private static QuestStep when(QuestStep s, int[] has, int[] lacks)
	{
		return new QuestStep(s.cond(), s.talk(), s.targetIds(), s.respawnMobId(), s.spawnX(), s.spawnY(), s.spawnZ(), has, lacks, s.countItem(), s.countMin(), s.countMax());
	}
	
	/** Same step, only while count(item) is within [min, max]. */
	private static QuestStep count(QuestStep s, int item, int min, int max)
	{
		return new QuestStep(s.cond(), s.talk(), s.targetIds(), s.respawnMobId(), s.spawnX(), s.spawnY(), s.spawnZ(), s.hasItems(), s.lacksItems(), item, min, max);
	}
	
	private static final Map<Integer, QuestStep[]> STEPS = new HashMap<>();
	
	static
	{
		registerSteps();
	}

	private static void registerSteps()
	{
		// Q00211 Trial of the Challenger
		STEPS.put(211, new QuestStep[] {
			K(1, 27110), T(2, 30644), T(3, 30645), K(4, 27112), T(5, 30645), K(6, 27113),
			TS(7, 30646, 27113, 20898, 184689, -3358), T(8, 30535), K(9, 27114),
			TS(10, 30646, 27114, 176532, -185904, -3752),
		});
		// Q00212 Trial of Duty (cond 2 needs the Old Knight Sword equipped)
		STEPS.put(212, new QuestStep[] {
			T(1, 30653), K(2, 20190, 20191, 27119), T(3, 30653), T(4, 30654), K(5, 20200, 20201), T(6, 30654),
			K(7, 20144), TS(8, 30656, 20144, 0, 0, 0), T(9, 30654), T(10, 30655), K(11, 20577, 20578, 20579, 20580, 20581, 20582), T(12, 30655),
			T(13, 30116), K(14, 20270), T(15, 30116), T(16, 30311), T(17, 30116), T(18, 30109),
		});
		// Q00213 Trial of the Seeker
		STEPS.put(213, new QuestStep[] {
			T(1, 30064), K(2, 20198), T(3, 30064), K(4, 20080, 20211, 20249, 20495), T(5, 30064), T(6, 30684),
			T(7, 30064), T(8, 30684), K(9, 20158), T(10, 30684), T(11, 30715), T(12, 30526), T(13, 30715),
			T(14, 30064), K(15, 20234, 20270, 20088, 20580), K(16, 20234, 20270, 20088, 20580), T(17, 30064),
		});
		// Q00214 Trial of the Scholar
		STEPS.put(214, new QuestStep[] {
			T(1, 30070), T(2, 30608), T(3, 30071), T(4, 30608), T(5, 30609), T(6, 30608), T(7, 30609),
			T(8, 30608), T(9, 30071), T(10, 30608), K(11, 20580), T(12, 30608), T(13, 30070), T(14, 30461),
			T(15, 30115),
			count(K(16, 20235, 20279), 2697, 0, 1), count(K(16, 20068), 2695, 0, 4), count(K(16, 20269), 2696, 0, 4),
			T(16, 30115),
			T(17, 30115), T(18, 30461), T(19, 30610), T(20, 30111), T(21, 30609), T(22, 30111), T(23, 30230),
			T(24, 30316), T(25, 30611),
			when(T(26, 30103), new int[] { 2705 }, new int[] { 2707, 2710, 2714 }),
			when(T(27, 30103), new int[] { 2705 }, new int[] { 2707, 2710, 2714 }),
			when(T(26, 30458), new int[] { 2705 }, new int[] { 2711 }),
			when(T(27, 30458), new int[] { 2705 }, new int[] { 2711 }),
			when(K(26, 20554), new int[] { 2705 }, new int[] { 2708 }),
			when(K(27, 20554), new int[] { 2705 }, new int[] { 2708 }),
			when(T(26, 30608), new int[] { 2710 }, new int[] { 2714 }),
			when(T(27, 30608), new int[] { 2710 }, new int[] { 2714 }),
			T(26, 30612), T(27, 30612),
			count(K(28, 20201), 2716, 0, 9), count(K(28, 20158), 2717, 0, 11), count(K(28, 20552), 2718, 0, 4),
			count(K(28, 20567), 2719, 0, 4),
			T(28, 30612), T(29, 30612), T(30, 30610), T(31, 30461),
		});
		// Q00215 Trial of the Pilgrim
		STEPS.put(215, new QuestStep[] {
			T(1, 30571), T(2, 30649), K(3, 27116), T(4, 30649), T(5, 30571), T(6, 30550),
			when(T(7, 30650), NONE, new int[] { 2726 }), T(7, 30651),
			when(T(8, 30650), new int[] { 2726 }, NONE), T(8, 30117),
			T(9, 30036), K(10, 27117), T(11, 30036), T(12, 30362), K(13, 27118), T(14, 30652), T(15, 30362),
			T(16, 30612), T(17, 30648),
		});
		// Q00216 Trial of the Guildsman (crafting of the Journeyman Ring / beads is required at cond 5)
		STEPS.put(216, new QuestStep[] {
			T(1, 30283), T(2, 30103), K(3, 20154, 20155, 20156), T(4, 30283),
			when(T(5, 30210), new int[] { 3123 }, NONE),
			when(T(5, 30688), new int[] { 3126 }, NONE),
			// Duning Keys (3128) drop from Breka Orcs 20267-20271 while holding Duning's Instructions (3127).
			when(count(K(5, 20267, 20268, 20269, 20270, 20271), 3128, 0, 29), new int[] { 3127 }, NONE),
			// 30 keys: Duning takes the instructions back, then Norman (30210) takes the 30 keys and gives Norman's List.
			when(count(T(5, 30688), 3128, 30, MAXC), new int[] { 3127 }, NONE),
			when(count(T(5, 30210), 3128, 30, MAXC), NONE, new int[] { 3127, 3129 }),
			// Norman's List (3129): Gray Bone Powder 3130 from Strain/Ghoul, Granite Whetstone 3131 from Granite Golem,
			// Red Pigment 3132 from Dead Seeker, Braided Yarn 3133 from Silenos.
			when(count(K(5, 20200, 20201), 3130, 0, 69), new int[] { 3129 }, NONE),
			when(count(K(5, 20083), 3131, 0, 69), new int[] { 3129 }, NONE),
			when(count(K(5, 20202), 3132, 0, 69), new int[] { 3129 }, NONE),
			when(count(K(5, 20168), 3133, 0, 69), new int[] { 3129 }, NONE),
			when(T(5, 30210), new int[] { 3129 }, NONE),
			when(T(5, 30298), new int[] { 3124 }, NONE),
			when(count(K(5, 20079, 20080), 3136, 0, 69), new int[] { 3135 }, NONE),
			when(T(5, 30298), new int[] { 3135 }, NONE),
			T(5, 30103), T(6, 30103),
		});
		// Q00217 Testimony of Trust
		STEPS.put(217, new QuestStep[] {
			T(1, 30154),
			// Dryad 20013 / Lirein 20036 can also spawn Actea / Luell; the spawned mob stays second so it is preferred while alive.
			when(K(2, 20019, 27121, 20013), NONE, new int[] { 2747 }),
			when(K(2, 20044, 27120, 20036), NONE, new int[] { 2746 }),
			T(3, 30154), T(4, 30358), T(5, 30464),
			// cond 6 is done with Stakato Ichor 2754, Honey Dew 2753 and Basilik Plasma 2752 (the scrolls 2740-2742 are not the gates).
			when(K(6, 20157, 20230, 20232, 20234), NONE, new int[] { 2754 }),
			when(K(6, 20082, 20084, 20086, 20087, 20088), NONE, new int[] { 2753 }),
			when(K(6, 20550), NONE, new int[] { 2752 }),
			T(7, 30464), T(8, 30358), T(9, 30191), T(10, 30657), T(11, 30657),
			// cond 12: Kakai takes the Letter to Orc (2738) -> cond 13; plasma/fluids 2752/2751 were handed in at cond 8.
			T(12, 30565),
			T(13, 30515), K(14, 20553), T(15, 30515), T(16, 30565), T(17, 30531), T(18, 30621), K(19, 20213),
			T(20, 30621), T(21, 30531), T(22, 30191), T(23, 30031),
		});
		// Q00218 Testimony of Life (cond 18 needs Talin's Spear equipped to kill the Unicorn of Eva)
		STEPS.put(218, new QuestStep[] {
			T(1, 30154), T(2, 30371), T(3, 30300),
			count(K(4, 20550), 3161, 0, 9), count(K(4, 20176), 3163, 0, 19), count(K(4, 20082, 20084, 20086, 20087, 20088), 3162, 0, 19),
			T(5, 30300), T(6, 30371), T(7, 30419), T(8, 30375),
			count(K(9, 20233), 3164, 0, 19), count(K(9, 20145), 3165, 0, 19),
			T(10, 30375), T(11, 30419), T(12, 30371), T(13, 30371), T(14, 30655), K(15, 20581, 20582), T(16, 30655),
			T(17, 30371), K(18, 27077), T(19, 30371), T(20, 30154), T(21, 30460),
		});
		// Q00219 Testimony of Fate
		STEPS.put(219, new QuestStep[] {
			T(1, 30614), K(2, 20144), T(3, 30614), T(4, 30614), T(5, 30463),
			count(K(6, 20202), 3180, 0, 9), count(K(6, 20192, 20193), 3181, 0, 9), count(K(6, 20158), 3178, 0, 9),
			count(K(6, 20157, 20230, 20232, 20234), 3182, 0, 9), count(K(6, 20233), 3179, 0, 9),
			T(7, 30463), T(8, 30614), T(9, 30476), TS(10, 30613, 0, 0, 0, 0), T(11, 30114), T(12, 30210), T(13, 30476),
			T(14, 30476), T(15, 30358), T(16, 30419),
			when(T(17, 31845), NONE, new int[] { 3193, 3198 }),
			when(count(K(17, 20554), 3194, 0, 9), new int[] { 3193 }, NONE),
			when(count(K(17, 20582), 3197, 0, 9), new int[] { 3193 }, NONE),
			when(count(K(17, 20270), 3196, 0, 9), new int[] { 3193 }, NONE),
			when(count(K(17, 20600), 3195, 0, 9), new int[] { 3193 }, NONE),
			when(T(17, 31845), new int[] { 3193 }, NONE),
			when(T(17, 31850), NONE, new int[] { 3199, 3201 }),
			when(K(17, 27079), new int[] { 3199 }, new int[] { 3200 }),
			when(T(17, 31850), new int[] { 3199 }, NONE),
			T(17, 30419), T(18, 30358),
		});
		// Q00220 Testimony of Glory
		STEPS.put(220, new QuestStep[] {
			count(K(1, 20192), 3206, 0, 9), count(K(1, 20550), 3207, 0, 9), count(K(1, 20563), 3205, 0, 9),
			T(2, 30514), T(3, 30642),
			when(T(4, 30515), NONE, new int[] { 3211, 3228, 3223, 3221 }),
			when(T(4, 30615), new int[] { 3228 }, NONE),
			when(K(4, 27080), new int[] { 3223 }, NONE),
			when(K(4, 27081), new int[] { 3223 }, NONE),
			when(T(4, 30615), new int[] { 3221, 3222 }, NONE),
			when(T(4, 30615), new int[] { 3223 }, NONE),
			when(T(4, 30515), new int[] { 3211 }, new int[] { 3212, 3229, 3225 }),
			when(T(4, 30616), new int[] { 3229 }, NONE),
			when(count(K(4, 27082), 3224, 0, 3), new int[] { 3225 }, NONE),
			when(T(4, 30616), new int[] { 3225 }, NONE),
			when(T(4, 30501), NONE, new int[] { 3214, 3230, 3233, 3213 }),
			when(T(4, 30619), new int[] { 3230 }, NONE),
			when(count(K(4, 20234), 3234, 0, 29), new int[] { 3233 }, NONE),
			when(T(4, 30619), new int[] { 3233 }, NONE),
			when(T(4, 30501), new int[] { 3213 }, new int[] { 3214, 3231, 3227 }),
			when(T(4, 30617), new int[] { 3231 }, NONE),
			when(count(K(4, 27083), 3226, 0, 1), new int[] { 3227 }, NONE),
			when(T(4, 30617), new int[] { 3227 }, NONE),
			when(T(4, 30501), new int[] { 3214 }, new int[] { 3215 }),
			when(T(4, 30618), new int[] { 3232 }, NONE),
			T(4, 30501),
			T(5, 30642),
			count(K(6, 20583, 20584, 20585, 20586, 20587, 20588), 3219, 0, 19),
			count(K(6, 20601, 20602), 3218, 0, 19),
			T(7, 30642), T(8, 30571), K(9, 20778, 20779, 27086), T(10, 30571), T(11, 30565),
		});
		// Q00221 Testimony of Prosperity (cond 1 contributions, cond 7 craft the Key of Titan)
		STEPS.put(221, new QuestStep[] {
			when(T(1, 30531), NONE, new int[] { 3246 }),
			when(T(1, 30517), new int[] { 3247 }, NONE),
			when(T(1, 30532), new int[] { 3252 }, NONE),
			when(T(1, 30519), new int[] { 3248 }, NONE),
			when(T(1, 30533), new int[] { 3253 }, NONE),
			when(T(1, 30553), new int[] { 3249 }, NONE),
			when(T(1, 30533), new int[] { 3254 }, NONE),
			when(T(1, 30554), new int[] { 3250 }, NONE),
			when(T(1, 30534), new int[] { 3257 }, NONE),
			when(T(1, 30556), new int[] { 3251 }, NONE),
			when(T(1, 30535), new int[] { 3256 }, NONE),
			when(T(1, 30531), new int[] { 3258, 3259, 3260, 3261, 3262 }, NONE),
			when(T(1, 30466), NONE, new int[] { 3264, 3267 }),
			when(count(K(1, 20223, 20154, 20155, 20156), 3265, 0, 19), new int[] { 3264 }, NONE),
			when(count(K(1, 20228), 3266, 0, 9), new int[] { 3264 }, NONE),
			when(T(1, 30466), new int[] { 3264 }, NONE),
			when(T(1, 30555), NONE, new int[] { 3263 }),
			when(T(1, 30368), NONE, new int[] { 3244 }),
			when(T(1, 30597), NONE, new int[] { 3242 }),
			when(T(1, 30620), NONE, new int[] { 3243 }),
			T(1, 30536),
			T(2, 30104), T(3, 30104), T(4, 30621), T(5, 30622), T(6, 30621),
			count(K(7, 20157, 20230, 20232, 20234), 3273, 0, 19), count(K(7, 20231), 3274, 0, 9), count(K(7, 20233), 3275, 0, 9),
			T(7, 30622), T(8, 30622), T(9, 30104),
		});
		// Q00222 Test of the Duelist
		STEPS.put(222, new QuestStep[] {
			T(1, 30623),
			count(K(2, 20085), 2768, 0, 9), count(K(2, 20090), 2769, 0, 9), count(K(2, 20234), 2770, 0, 9),
			count(K(2, 20202), 2771, 0, 9), count(K(2, 20270), 2772, 0, 9), count(K(2, 20552), 2773, 0, 9),
			count(K(2, 20582), 2774, 0, 9), count(K(2, 20564), 2775, 0, 9), count(K(2, 20601), 2776, 0, 9),
			count(K(2, 20602), 2777, 0, 9),
			T(3, 30623),
			count(K(4, 20214), 2779, 0, 2), count(K(4, 20217), 2780, 0, 2), count(K(4, 20604), 2783, 0, 2),
			count(K(4, 20554), 2781, 0, 2), count(K(4, 20588), 2782, 0, 2),
			T(5, 30623),
		});
		// Q00223 Test of the Champion
		STEPS.put(223, new QuestStep[] {
			T(1, 30625), K(2, 20780), T(3, 30625), T(4, 30624), T(5, 30093),
			count(K(6, 20145, 27088), 3287, 0, 29), count(K(6, 20158), 3288, 0, 29), count(K(6, 20553), 3289, 0, 29),
			T(7, 30093), T(8, 30624), T(9, 30196), K(10, 20551, 27089), T(11, 30196),
			K(12, 20577, 20578, 20579, 20580, 20581, 20582), T(13, 30196), T(14, 30624),
		});
		// Q00224 Test of Sagittarius
		STEPS.put(224, new QuestStep[] {
			T(1, 30626), T(2, 30653), K(3, 20090, 20079, 20080, 20081, 20082, 20084, 20086, 20089), T(4, 30626), T(5, 30514), K(6, 20270, 20269), T(7, 30514), T(8, 30626),
			T(9, 30717),
			when(K(10, 20234), NONE, new int[] { 3303 }), when(K(10, 20233), NONE, new int[] { 3304 }),
			when(K(10, 20551), NONE, new int[] { 3302 }), when(K(10, 20563), NONE, new int[] { 3305 }),
			T(11, 30717), T(12, 30626), K(13, 20577, 20578, 20579, 20580, 20581, 20582, 27090), T(14, 30626),
		});
		// Q00225 Test of the Searcher
		STEPS.put(225, new QuestStep[] {
			T(1, 30291), T(2, 30728), K(3, 20781), T(4, 30728), K(5, 27092, 27093), T(6, 30728), T(7, 30291),
			T(8, 30420), T(9, 30420), K(10, 20555), T(11, 30420), T(12, 30729), T(13, 30730),
			K(14, 20144, 20551), T(15, 30729), T(16, 30627), TS(17, 30628, 0, 10098, 157287, -2406), T(18, 30291), T(19, 30690),
		});
		// Q00226 Test of the Healer
		STEPS.put(226, new QuestStep[] {
			T(1, 30428), KS(2, 27134, -93254, 147559, -2679), T(3, 30428), T(4, 30424), T(5, 30659),
			when(T(6, 30660), NONE, new int[] { 2812 }),
			T(6, 30658), T(7, 30660), T(8, 30659), T(9, 30327), T(10, 30674),
			KS(11, 27123, -97441, 106585, -3405), T(12, 30674),
			// Talking to the spirits 30662/30663/30664 does not spawn anything; Mystery Dark Elf 30661 spawns the spirits.
			T(13, 30661), K(13, 27124), K(14, 27124),
			T(15, 30661), K(15, 27125), K(16, 27125),
			T(17, 30661), K(17, 27126, 27127), K(18, 27126, 27127),
			T(19, 30674), T(20, 30674), T(21, 30665), T(22, 30473), T(23, 30473),
		});
		// Q00227 Test of the Reformer
		STEPS.put(227, new QuestStep[] {
			K(1, 27099), K(2, 27128), T(3, 30118), T(4, 30666), T(5, 30668), K(6, 27129), TS(7, 30732, 0, -4015, 40141, -3664),
			K(8, 27130), T(9, 30668), T(10, 30666), T(11, 30667), KS(12, 27131, -9382, -89852, -2333),
			T(13, 30669), T(14, 30670), KS(15, 27132, 126019, -179983, -1781), T(16, 30670), T(17, 30667),
			K(18, 20022, 20100, 20102, 20104, 20404), T(19, 30667), T(20, 30118),
		});
		// Q00228 Test of the Magus
		STEPS.put(228, new QuestStep[] {
			T(1, 30391), T(2, 30612), K(3, 27095, 27096, 27097), T(4, 30629),
			when(T(5, 30411), NONE, new int[] { 2860, 2857 }),
			when(count(K(5, 27098), 2849, 0, 4), new int[] { 2860 }, NONE),
			when(T(5, 30411), new int[] { 2860 }, NONE),
			when(T(5, 30413), NONE, new int[] { 2862, 2856 }),
			when(count(K(5, 20157, 20230, 20231, 20232, 20234), 2848, 0, 19), new int[] { 2862 }, NONE),
			when(T(5, 30413), new int[] { 2862 }, NONE),
			when(T(5, 30412), NONE, new int[] { 2861, 2858 }),
			// Rukal's branch needs 20 Blood of Lizardmen (20145), 10 Legs (20176) and 10 Skulls (20553).
			when(count(K(5, 20145), 2850, 0, 19), new int[] { 2861 }, NONE),
			when(count(K(5, 20176), 2851, 0, 9), new int[] { 2861 }, NONE),
			when(count(K(5, 20553), 2852, 0, 9), new int[] { 2861 }, NONE),
			when(T(5, 30412), new int[] { 2861 }, NONE),
			when(T(5, 30409), NONE, new int[] { 2863, 2859 }),
			when(count(K(5, 20564), 2853, 0, 9), new int[] { 2863 }, NONE),
			when(count(K(5, 20565), 2854, 0, 9), new int[] { 2863 }, NONE),
			when(count(K(5, 20566), 2855, 0, 9), new int[] { 2863 }, NONE),
			when(T(5, 30409), new int[] { 2863 }, NONE),
			T(5, 30629), T(6, 30629),
		});
		// Q00229 Test of Witchcraft
		STEPS.put(229, new QuestStep[] {
			T(1, 30098),
			when(T(2, 30110), NONE, new int[] { 3310 }),
			when(count(K(2, 20557), 3311, 0, 19), new int[] { 3310 }, NONE),
			when(count(K(2, 20565), 3313, 0, 19), new int[] { 3310 }, NONE),
			when(count(K(2, 20577, 20578, 20579, 20580, 20581, 20582), 3312, 0, 19), new int[] { 3310 }, NONE),
			when(T(2, 30110), new int[] { 3310 }, NONE),
			when(T(2, 30063), NONE, new int[] { 3314, 3319 }),
			when(K(2, 27099), new int[] { 3314 }, NONE),
			when(T(2, 30314), NONE, new int[] { 3315 }),
			when(K(2, 27100), new int[] { 3315 }, NONE),
			when(T(2, 30435), NONE, new int[] { 3316 }),
			when(T(2, 30476), new int[] { 3316 }, NONE),
			T(2, 30110),
			T(3, 30630), KS(4, 27101, 70381, 109638, -3726), T(5, 30630),
			when(T(6, 30417), NONE, new int[] { 3327 }),
			when(T(6, 30188), new int[] { 3327 }, NONE),
			when(count(K(6, 20601, 20602), 3329, 0, 19), new int[] { 3328 }, NONE),
			when(T(6, 30188), new int[] { 3328 }, NONE),
			when(T(6, 30631), new int[] { 3330 }, NONE),
			T(6, 30110), T(7, 30632), T(8, 30633), KS(9, 27101, 13395, 169807, -3708), T(10, 30630),
		});
		// Q00230 Test of the Summoner (six servitor duels; crystals are exchanged at the summoner NPCs)
		STEPS.put(230, new QuestStep[] {
			T(1, 30063),
			// Lara's random list (3347..3351) decides which two materials, 30 each, are needed.
			when(count(K(2, 20555), 3338, 0, 29), new int[] { 3347 }, NONE),
			when(count(K(2, 20577, 20578, 20579, 20580, 20581, 20582), 3337, 0, 29), new int[] { 3347 }, NONE),
			when(count(K(2, 20563), 3340, 0, 29), new int[] { 3348 }, NONE),
			when(count(K(2, 20600), 3339, 0, 29), new int[] { 3348 }, NONE),
			when(count(K(2, 20552), 3342, 0, 29), new int[] { 3349 }, NONE),
			when(count(K(2, 20267, 20268, 20269, 20270, 20271), 3341, 0, 29), new int[] { 3349 }, NONE),
			when(count(K(2, 20553), 3345, 0, 29), new int[] { 3350 }, NONE),
			when(count(K(2, 20192, 20193), 3343, 0, 29), new int[] { 3350 }, NONE),
			when(count(K(2, 20089, 20090), 3344, 0, 29), new int[] { 3351 }, NONE),
			when(count(K(2, 20176), 3346, 0, 29), new int[] { 3351 }, NONE),
			T(2, 30063),
			// cond 3: repeat Lara's lists until 6 Beginner's Arcana (3353), then the six servitor duels.
			when(count(K(3, 20555), 3338, 0, 29), new int[] { 3347 }, NONE),
			when(count(K(3, 20577, 20578, 20579, 20580, 20581, 20582), 3337, 0, 29), new int[] { 3347 }, NONE),
			when(count(K(3, 20563), 3340, 0, 29), new int[] { 3348 }, NONE),
			when(count(K(3, 20600), 3339, 0, 29), new int[] { 3348 }, NONE),
			when(count(K(3, 20552), 3342, 0, 29), new int[] { 3349 }, NONE),
			when(count(K(3, 20267, 20268, 20269, 20270, 20271), 3341, 0, 29), new int[] { 3349 }, NONE),
			when(count(K(3, 20553), 3345, 0, 29), new int[] { 3350 }, NONE),
			when(count(K(3, 20192, 20193), 3343, 0, 29), new int[] { 3350 }, NONE),
			when(count(K(3, 20089, 20090), 3344, 0, 29), new int[] { 3351 }, NONE),
			when(count(K(3, 20176), 3346, 0, 29), new int[] { 3351 }, NONE),
			when(T(3, 30063), NONE, new int[] { 3353 }),
			when(count(T(3, 30063), 3353, 0, 5), NONE, NONE),
			when(T(3, 30635), NONE, new int[] { 3354 }),
			when(T(3, 30636), NONE, new int[] { 3355 }),
			when(T(3, 30637), NONE, new int[] { 3356 }),
			when(T(3, 30638), NONE, new int[] { 3357 }),
			when(T(3, 30639), NONE, new int[] { 3358 }),
			when(T(3, 30640), NONE, new int[] { 3359 }),
			K(3, 27102, 27103, 27104, 27105, 27106, 27107),
			T(4, 30634),
		});
		// Q00231 Test of the Maestro
		STEPS.put(231, new QuestStep[] {
			// Three independent branches tracked by quest variables bCond (Balanki), aCond (Arin), fCond (Filaur), not only by items.
			// Balanki: 30533-02 sets bCond 1 -> Croto gives Paint 2869 -> Evil Eye Lord 27133 drops Necklace 2870 -> Croto gives Letter 2868 (bCond 2) -> Balanki gives 2864.
			varIs(T(1, 30533), "Q00231_TestOfTheMaestro", "bCond", 0, 0),
			varIs(when(T(1, 30671), NONE, new int[] { 2869, 2870 }), "Q00231_TestOfTheMaestro", "bCond", 1, 1),
			varIs(when(K(1, 27133), new int[] { 2869 }, new int[] { 2870 }), "Q00231_TestOfTheMaestro", "bCond", 1, 1),
			varIs(when(T(1, 30671), new int[] { 2869, 2870 }, NONE), "Q00231_TestOfTheMaestro", "bCond", 1, 1),
			varIs(T(1, 30533), "Q00231_TestOfTheMaestro", "bCond", 2, 2),
			// Arin: 30536 gives Broken Device 2871 (aCond 1) -> Master Toma (moves between 3 spots) teleports and gives 2916 -> Toma gives 5 2872 (aCond 2) -> Arin gives 2866.
			varIs(when(T(1, 30536), new int[] { 2864 }, NONE), "Q00231_TestOfTheMaestro", "aCond", 0, 0),
			varIs(when(T(1, 30556), new int[] { 2871 }, new int[] { 2916, 2872 }), "Q00231_TestOfTheMaestro", "aCond", 1, 1),
			varIs(when(T(1, 30556), new int[] { 2916 }, new int[] { 2872 }), "Q00231_TestOfTheMaestro", "aCond", 1, 1),
			varIs(when(T(1, 30536), new int[] { 2872 }, NONE), "Q00231_TestOfTheMaestro", "aCond", 2, 2),
			// Filaur: 30535 gives 2873 (fCond 1) -> Lorain gives 2875 -> 10 Needles 2876 (20229), 10 Webs 2877 (20233), 10 Blood 2878 (20225) -> Lorain gives 2874 -> Filaur gives 2865.
			varIs(when(T(1, 30535), new int[] { 2866 }, NONE), "Q00231_TestOfTheMaestro", "fCond", 0, 0),
			varIs(when(T(1, 30673), new int[] { 2873 }, new int[] { 2875, 2874 }), "Q00231_TestOfTheMaestro", "fCond", 1, 1),
			when(count(K(1, 20229), 2876, 0, 9), new int[] { 2875 }, new int[] { 2874 }),
			when(count(K(1, 20233), 2877, 0, 9), new int[] { 2875 }, new int[] { 2874 }),
			when(count(K(1, 20225), 2878, 0, 9), new int[] { 2875 }, new int[] { 2874 }),
			varIs(when(T(1, 30673), new int[] { 2875 }, new int[] { 2874 }), "Q00231_TestOfTheMaestro", "fCond", 1, 1),
			when(T(1, 30535), new int[] { 2874 }, NONE),
			T(1, 30533), T(2, 30531),
		});
		// Q00232 Test of the Lord
		STEPS.put(232, new QuestStep[] {
			// Five parallel chief branches, each finished by an item: 3400 Huge Orc Fang, 3406 Axe of Ceremony,
			// 3404 Sword Into Skull, 3409 Handiwork Spider Brooch, 3411 Woodcarving.
			// Varkees / Manakia: charm 3392 -> orders 3397 -> 20 Breka Orc Fangs (Breka Orc Shaman/Overlord) -> amulet 3399 -> 3400.
			when(T(1, 30566), NONE, new int[] { 3392, 3400 }),
			when(T(1, 30515), new int[] { 3392 }, new int[] { 3397, 3399, 3400 }),
			when(count(K(1, 20269, 20270), 3398, 0, 19), new int[] { 3397 }, NONE),
			when(T(1, 30515), new int[] { 3397 }, NONE),
			when(T(1, 30566), new int[] { 3399 }, NONE),
			// Tantus / Jakal: charm 3393 -> Neruga Axe Blade 3405 (1000 adena) + 1000 Bone Arrows -> 3406.
			when(T(1, 30567), NONE, new int[] { 3393, 3406 }),
			when(T(1, 30558), new int[] { 3393 }, new int[] { 3405, 3406 }),
			when(T(1, 30567), new int[] { 3405 }, NONE),
			// Hatos / Sumari / Somak: charm 3394 -> letter 3401 -> Urutu Blade 3402 -> 10 Timak Orc Skulls -> 3404.
			when(T(1, 30568), NONE, new int[] { 3394, 3404 }),
			when(T(1, 30564), new int[] { 3394 }, new int[] { 3401, 3402, 3404 }),
			when(T(1, 30510), new int[] { 3401 }, NONE),
			when(count(K(1, 20583, 20584, 20585, 20586, 20587, 20588), 3403, 0, 9), new int[] { 3402 }, new int[] { 3404 }),
			when(T(1, 30568), new int[] { 3402 }, NONE),
			// Takuna: charm 3395 -> 10 Marsh Spider Feelers, then 10 Feet -> 3409.
			when(T(1, 30641), NONE, new int[] { 3395, 3409 }),
			when(count(K(1, 20233), 3407, 0, 9), new int[] { 3395 }, NONE),
			when(count(K(1, 20233), 3408, 0, 9), new int[] { 3395 }, NONE),
			when(T(1, 30641), new int[] { 3395 }, NONE),
			// Chianta: charm 3396 -> 20 Enchanted Monstereye Corneas -> 3411.
			when(T(1, 30642), NONE, new int[] { 3396, 3411 }),
			when(count(K(1, 20564), 3410, 0, 19), new int[] { 3396 }, NONE),
			when(T(1, 30642), new int[] { 3396 }, NONE),
			T(1, 30565),
			T(2, 30565), T(3, 30649), K(4, 20778), T(5, 30649), T(6, 30643), T(7, 30565),
		});
		// Q00233 Test of the War Spirit
		STEPS.put(233, new QuestStep[] {
			// Four remains branches at cond 1, finished by 2887 (Braki), 2910 (Kiruna), 2894 (Tonar), 2901 (Hermodt).
			// Braki: Orim's Contract 2883, 10 each of Porta Eye / Excuro Scale / Mordeo Talon, back to Orim.
			when(T(1, 30630), NONE, new int[] { 2883, 2887 }),
			when(count(K(1, 20213), 2884, 0, 9), new int[] { 2883 }, NONE),
			when(count(K(1, 20214), 2885, 0, 9), new int[] { 2883 }, NONE),
			when(count(K(1, 20215), 2886, 0, 9), new int[] { 2883 }, NONE),
			when(T(1, 30630), new int[] { 2883 }, NONE),
			// Kiruna: Racoy's Totem 2902 -> Vivyan's Letter 2903 -> Sarien's Insect Diagram Book 2904 -> Noble Ant bones -> Racoy.
			when(T(1, 30507), NONE, new int[] { 2902, 2910 }),
			when(T(1, 30030), new int[] { 2902 }, new int[] { 2903, 2904 }),
			when(T(1, 30436), new int[] { 2903 }, NONE),
			when(K(1, 20089, 20090), new int[] { 2904 }, new int[] { 2905 }),
			when(K(1, 20089, 20090), new int[] { 2904 }, new int[] { 2906 }),
			when(K(1, 20089, 20090), new int[] { 2904 }, new int[] { 2907 }),
			when(K(1, 20089, 20090), new int[] { 2904 }, new int[] { 2908 }),
			when(K(1, 20089, 20090), new int[] { 2904 }, new int[] { 2909 }),
			when(T(1, 30507), new int[] { 2904 }, NONE),
			// Tonar: Pekiron's Totem 2888, five bones from Leto Lizardman Shaman/Overlord, back to Pekiron.
			when(T(1, 30682), NONE, new int[] { 2888, 2894 }),
			when(K(1, 20581, 20582), new int[] { 2888 }, new int[] { 2889 }),
			when(K(1, 20581, 20582), new int[] { 2888 }, new int[] { 2890 }),
			when(K(1, 20581, 20582), new int[] { 2888 }, new int[] { 2891 }),
			when(K(1, 20581, 20582), new int[] { 2888 }, new int[] { 2892 }),
			when(K(1, 20581, 20582), new int[] { 2888 }, new int[] { 2893 }),
			when(T(1, 30682), new int[] { 2888 }, NONE),
			// Hermodt: Manakia's Totem 2895, four bones from Medusa plus the skull from Stenoa Gorgon Queen, back to Manakia.
			when(T(1, 30515), NONE, new int[] { 2895, 2901 }),
			when(K(1, 20158), new int[] { 2895 }, new int[] { 2897 }),
			when(K(1, 20158), new int[] { 2895 }, new int[] { 2898 }),
			when(K(1, 20158), new int[] { 2895 }, new int[] { 2899 }),
			when(K(1, 20158), new int[] { 2895 }, new int[] { 2900 }),
			when(K(1, 27108, 20158), new int[] { 2895 }, new int[] { 2896 }),
			when(T(1, 30515), new int[] { 2895 }, NONE),
			T(1, 30510),
			T(2, 30510), K(3, 20601, 20602), T(4, 30510), T(5, 30649),
		});
		// Q00401 Path of the Warrior
		STEPS.put(401, new QuestStep[] {
			T(1, 30253), K(2, 20035, 20042), T(3, 30253), T(4, 30010), K(5, 20038, 20043), T(6, 30010),
		});
		// Q00402 Path of the Human Knight (item-driven, cond stays 1)
		STEPS.put(402, new QuestStep[] {
			when(T(1, 30332), NONE, new int[] { 1162, 1168 }),
			when(count(K(1, 20775), 1169, 0, 9), new int[] { 1168 }, NONE),
			when(count(T(1, 30332), 1169, 10, MAXC), new int[] { 1168 }, NONE),
			when(T(1, 30289), NONE, new int[] { 1163, 1170 }),
			when(count(K(1, 27024), 1171, 0, 11), new int[] { 1170 }, NONE),
			when(count(T(1, 30289), 1171, 12, MAXC), new int[] { 1170 }, NONE),
			when(T(1, 30379), NONE, new int[] { 1164, 1172 }),
			when(count(K(1, 20038, 20043, 20050), 1173, 0, 19), new int[] { 1172 }, NONE),
			when(count(T(1, 30379), 1173, 20, MAXC), new int[] { 1172 }, NONE),
			when(T(1, 30037), NONE, new int[] { 1165, 1174 }),
			when(count(K(1, 20030, 20027, 20024), 1175, 0, 19), new int[] { 1174 }, NONE),
			when(count(T(1, 30037), 1175, 20, MAXC), new int[] { 1174 }, NONE),
			when(T(1, 30039), NONE, new int[] { 1166, 1176 }),
			when(count(K(1, 20103, 20106, 20108), 1177, 0, 19), new int[] { 1176 }, NONE),
			when(count(T(1, 30039), 1177, 20, MAXC), new int[] { 1176 }, NONE),
			when(T(1, 30031), NONE, new int[] { 1167, 1178 }),
			when(count(K(1, 20404), 1179, 0, 9), new int[] { 1178 }, NONE),
			when(count(T(1, 30031), 1179, 10, MAXC), new int[] { 1178 }, NONE),
			when(T(1, 30417), new int[] { 1162, 1163, 1164 }, NONE),
		});
		// Q00403 Path of the Rogue
		STEPS.put(403, new QuestStep[] {
			T(1, 30425), K(2, 20051, 20042, 20060, 20035, 20045, 20054), T(3, 30425), T(4, 30379), K(5, 27038), T(6, 30379),
		});
		// Q00404 Path of the Human Wizard
		STEPS.put(404, new QuestStep[] {
			T(1, 30411), K(2, 20359), T(3, 30411), T(4, 30412), T(5, 30410), T(6, 30412), T(7, 30413),
			K(8, 27030), T(9, 30413), T(10, 30409), K(11, 20021), T(12, 30409), T(13, 30391),
		});
		// Q00405 Path of the Human Cleric
		STEPS.put(405, new QuestStep[] {
			when(T(1, 30253), NONE, new int[] { 1195 }),
			when(T(1, 30333), new int[] { 1195 }, new int[] { 1196, 1199 }),
			when(K(1, 20029, 20026), new int[] { 1199 }, new int[] { 1198 }),
			when(T(1, 30333), new int[] { 1198 }, NONE),
			when(T(1, 30030), new int[] { 1195 }, new int[] { 1194 }),
			T(1, 30333), T(1, 30030),
			T(2, 30022), T(3, 30408), T(4, 30017), T(5, 30408), T(6, 30022),
		});
		// Q00406 Path of the Elven Knight
		STEPS.put(406, new QuestStep[] {
			K(1, 20060, 20035, 20042, 20045, 20051, 20054), T(2, 30327), T(3, 30317), K(4, 20782), T(5, 30317), T(6, 30327),
		});
		// Q00407 Path of the Elven Scout
		STEPS.put(407, new QuestStep[] {
			T(1, 30337), K(2, 20053, 27031), T(3, 30337), T(4, 30426), K(5, 20053, 27031), T(6, 30426),
			T(7, 30337), T(8, 30328),
		});
		// Q00408 Path of the Elven Wizard (item-driven)
		STEPS.put(408, new QuestStep[] {
			when(T(1, 30414), NONE, new int[] { 1220, 1218, 1272 }),
			when(T(1, 30157), new int[] { 1218 }, NONE),
			when(count(K(1, 20466), 1219, 0, 4), new int[] { 1272 }, NONE),
			when(count(T(1, 30157), 1219, 5, MAXC), new int[] { 1272 }, NONE),
			when(T(1, 30414), new int[] { 1220 }, new int[] { 1221, 1222, 1273 }),
			when(T(1, 30371), new int[] { 1222 }, NONE),
			when(count(K(1, 20019), 1223, 0, 4), new int[] { 1273 }, NONE),
			when(count(T(1, 30371), 1223, 5, MAXC), new int[] { 1273 }, NONE),
			when(T(1, 30414), new int[] { 1220, 1221 }, new int[] { 1226, 1224, 1274 }),
			when(T(1, 30423), new int[] { 1224 }, NONE),
			when(count(K(1, 20047), 1225, 0, 1), new int[] { 1274 }, NONE),
			when(count(T(1, 30423), 1225, 2, MAXC), new int[] { 1274 }, NONE),
			when(T(1, 30414), new int[] { 1220, 1221, 1226 }, NONE),
		});
		// Q00409 Path of the Elven Oracle
		STEPS.put(409, new QuestStep[] {
			T(1, 30293), KS(2, 27032, -92319, 154235, -3284), KS(2, 27033, -92361, 154190, -3284), KS(2, 27034, -92375, 154278, -3278),
			T(3, 30424), T(4, 30428), KS(4, 27035, -93194, 147587, -2672), T(5, 30428), T(6, 30424), T(7, 30293),
		});
		// Q00410 Path of the Palus Knight
		STEPS.put(410, new QuestStep[] {
			K(1, 20049), T(2, 30329), T(3, 30422), K(4, 20043, 20038), T(5, 30422), T(6, 30329),
		});
		// Q00411 Path of the Assassin
		STEPS.put(411, new QuestStep[] {
			T(1, 30419), T(2, 30382), K(3, 20369), T(4, 30382), K(5, 20369), T(6, 30419), T(7, 30416),
		});
		// Q00412 Path of the Dark Wizard (item-driven)
		STEPS.put(412, new QuestStep[] {
			when(T(1, 30415), NONE, new int[] { 1253, 1277 }),
			when(count(K(1, 20015), 1257, 0, 2), new int[] { 1277 }, NONE),
			when(count(T(1, 30415), 1257, 3, MAXC), new int[] { 1277 }, NONE),
			when(T(1, 30418), NONE, new int[] { 1255, 1278 }),
			when(count(K(1, 20022, 20517, 20518), 1259, 0, 1), new int[] { 1278 }, NONE),
			when(count(T(1, 30418), 1259, 2, MAXC), new int[] { 1278 }, NONE),
			when(T(1, 30419), NONE, new int[] { 1256, 1279 }),
			when(count(K(1, 20045), 1260, 0, 2), new int[] { 1279 }, NONE),
			when(count(T(1, 30419), 1260, 3, MAXC), new int[] { 1279 }, NONE),
			when(T(1, 30421), new int[] { 1253, 1255, 1256 }, NONE),
		});
		// Q00413 Path of the Shillien Oracle
		STEPS.put(413, new QuestStep[] {
			T(1, 30377), K(2, 20776), T(3, 30377), T(4, 30375), K(5, 20457, 20458, 20514, 20515), T(6, 30375), T(7, 30330),
		});
		// Q00414 Path of the Orc Raider
		STEPS.put(414, new QuestStep[] {
			K(1, 20320, 27045), T(2, 30570), K(3, 27054), T(4, 30501), T(5, 31978), K(6, 27320), T(7, 31978),
		});
		// Q00415 Path of the Orc Monk
		STEPS.put(415, new QuestStep[] {
			T(1, 30590), K(2, 20479), T(3, 30590), K(4, 20478), T(5, 30590), K(6, 20415), T(7, 30590), T(8, 30587),
			T(9, 30501), T(10, 30591), K(11, 20014, 20017, 20024, 20359), T(12, 30591), T(13, 30501),
			T(14, 32056), K(15, 20478, 20476), T(16, 32056), K(17, 21118), T(18, 32056), T(19, 32056), T(20, 31979),
		});
		// Q00416 Path of the Orc Shaman
		STEPS.put(416, new QuestStep[] {
			K(1, 20479, 20478, 20415), T(2, 30585), T(3, 30592), T(4, 30585),
			T(5, 30502), K(6, 20335), T(7, 30502), T(8, 30593), K(9, 20038, 20043, 27056), T(10, 30593), T(11, 30502),
			T(12, 31979), T(13, 32057), K(14, 27319), T(15, 32090), K(16, 27319), T(17, 32090), K(18, 27319),
			T(19, 32090), T(20, 32057), T(21, 31979),
		});
		// Q00417 Path of the Scavenger (honey jars / beads need spoil)
		STEPS.put(417, new QuestStep[] {
			T(1, 30519),
			when(T(2, 30517), new int[] { 1648 }, NONE),
			when(T(2, 30525), new int[] { 1647 }, NONE),
			when(T(2, 30538), new int[] { 1649 }, NONE),
			T(3, 30519), T(4, 30556), K(5, 20777, 27058), T(6, 30556), K(7, 20403, 20508), T(8, 30556),
			T(9, 30316), T(10, 30557), T(11, 30316), T(12, 31958),
		});
		// Q00418 Path of the Artisan
		STEPS.put(418, new QuestStep[] {
			K(1, 20389, 20390), T(2, 30527), T(3, 30317), T(4, 30298), K(5, 20017), T(6, 30298), T(7, 30317),
			T(8, 32052), T(9, 31963), T(10, 31963), T(11, 31963), T(12, 31956),
		});
	}
	
	private PhantomClassQuestData()
	{
	}
	
	private static void registerQuest(QuestDef def)
	{
		QUESTS.put(def.questId(), def);
	}
	
	private static void registerPlan1(PlayerClass from, PlayerClass target, int questId, String vmScript, String vmEvent, int[] vmNpcs)
	{
		final QuestDef q = QUESTS.get(questId);
		final TransferPlan plan = new TransferPlan(from, target, 1, FIRST_QUEST_MIN_LEVEL, FIRST_TRANSFER_LEVEL, new int[]
		{
			questId
		}, new int[]
		{
			q.markItemId()
		}, vmScript, vmEvent, vmNpcs);
		PLANS_BY_FROM.computeIfAbsent(from, k -> new ArrayList<>()).add(plan);
		PLAN_BY_TARGET.put(target, plan);
	}
	
	private static void registerPlan2(PlayerClass from, PlayerClass target, int q1, int q2, int q3, String vmScript, String vmEvent, int[] vmNpcs)
	{
		final QuestDef d1 = QUESTS.get(q1);
		final QuestDef d2 = QUESTS.get(q2);
		final QuestDef d3 = QUESTS.get(q3);
		final TransferPlan plan = new TransferPlan(from, target, 2, SECOND_QUEST_MIN_LEVEL, SECOND_TRANSFER_LEVEL, new int[]
		{
			q1,
			q2,
			q3
		}, new int[]
		{
			d1.markItemId(),
			d2.markItemId(),
			d3.markItemId()
		}, vmScript, vmEvent, vmNpcs);
		PLANS_BY_FROM.computeIfAbsent(from, k -> new ArrayList<>()).add(plan);
		PLAN_BY_TARGET.put(target, plan);
	}
	
	public static QuestDef getQuestDef(int questId)
	{
		return QUESTS.get(questId);
	}
	
	public static Map<Integer, QuestDef> allQuests()
	{
		return Collections.unmodifiableMap(QUESTS);
	}
	
	public static List<TransferPlan> getTransferPlans(PlayerClass fromClass)
	{
		if (fromClass == null)
		{
			return List.of();
		}
		final List<TransferPlan> plans = PLANS_BY_FROM.get(fromClass);
		return (plans == null) ? List.of() : Collections.unmodifiableList(plans);
	}
	
	public static TransferPlan getTransferPlan(PlayerClass targetClass)
	{
		return (targetClass == null) ? null : PLAN_BY_TARGET.get(targetClass);
	}
	
	public static Map<PlayerClass, TransferPlan> allTransferPlans()
	{
		return Collections.unmodifiableMap(PLAN_BY_TARGET);
	}
	
	/**
	 * Checks whether a phantom of {@code currentClass} at {@code level} is eligible to run a real 1st or 2nd class transfer quest
	 * under the active {@code stageLevelCap} (0 = uncapped).
	 */
	public static boolean isQuestEligible(PlayerClass currentClass, int level, int stageLevelCap)
	{
		if (currentClass == null)
		{
			return false;
		}
		final List<TransferPlan> plans = getTransferPlans(currentClass);
		if (plans.isEmpty())
		{
			return false;
		}
		final TransferPlan sample = plans.get(0);
		if (level < sample.questStartLevel())
		{
			return false;
		}
		if ((stageLevelCap > 0) && (sample.transferLevel() > stageLevelCap))
		{
			return false;
		}
		return true;
	}
	
	/** @return true if the player physically holds every required class-transfer mark in inventory. */
	public static boolean hasAllMarks(Player player, TransferPlan plan)
	{
		if ((player == null) || (plan == null))
		{
			return false;
		}
		for (int markId : plan.markItemIds())
		{
			if (player.getInventory().getItemByItemId(markId) == null)
			{
				return false;
			}
		}
		return true;
	}
	
	/** @return the first quest whose mark is not yet in the player's inventory, or null if all marks are earned. */
	public static QuestDef nextPendingQuest(Player player, TransferPlan plan)
	{
		if ((player == null) || (plan == null))
		{
			return null;
		}
		for (int i = 0; i < plan.questIds().length; i++)
		{
			if (player.getInventory().getItemByItemId(plan.markItemIds()[i]) == null)
			{
				return QUESTS.get(plan.questIds()[i]);
			}
		}
		return null;
	}

	/** @return true when the quest has scripted per-cond steps. */
	public static boolean hasScriptedSteps(int questId)
	{
		return STEPS.containsKey(questId);
	}

	/** @return the first scripted step for {@code cond} of quest {@code questId}, or null. */
	public static QuestStep stepFor(int questId, int cond)
	{
		final QuestStep[] steps = STEPS.get(questId);
		if (steps == null)
		{
			return null;
		}
		for (QuestStep s : steps)
		{
			if (s.cond() == cond)
			{
				return s;
			}
		}
		return null;
	}

	/** @return the scripted step for the player's current cond and quest items, or null. */
	public static QuestStep stepFor(Player player, int questId, int cond)
	{
		final QuestStep[] steps = STEPS.get(questId);
		if ((steps == null) || (player == null))
		{
			return null;
		}
		for (QuestStep s : steps)
		{
			if ((s.cond() == cond) && s.matches(player))
			{
				return s;
			}
		}
		return null;
	}

	public static QuestStep[] stepsOf(int questId)
	{
		final QuestStep[] steps = STEPS.get(questId);
		return (steps == null) ? new QuestStep[0] : steps.clone();
	}
}
