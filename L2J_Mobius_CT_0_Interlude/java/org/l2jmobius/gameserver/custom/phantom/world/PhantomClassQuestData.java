/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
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
	 * One real step of a multi-stage class quest whose stages alternate between specific NPCs and specific quest monsters.
	 * @param cond quest cond this step applies to
	 * @param talk true = talk to NPC {@code targetId} (running the real dialog/events); false = kill monster {@code targetId}
	 * @param targetId NPC or monster id for this step
	 * @param respawnMobId for script-spawned NPCs that despawn (e.g. Raldo): the monster whose death spawns that NPC again, 0 if permanent
	 * @param spawnX/spawnY/spawnZ where {@code respawnMobId} lives, used to walk back there when it is dead and waiting to respawn
	 */
	public record QuestStep(int cond, boolean talk, int targetId, int respawnMobId, int spawnX, int spawnY, int spawnZ, int altTargetId)
	{
	}
	
	private static final Map<Integer, QuestStep[]> STEPS = new HashMap<>();
	
	static
	{
		// Q00211_TrialOfTheChallenger (real script flow):
		// 1 kill Shyslassys -> 2 talk Kash -> 3 talk Martien (30645-02) -> 4 kill Gorr -> 5 talk Martien -> 6 kill Baraham
		// -> 7 talk Raldo (spawned by Baraham's death, 100 s) -> 8 talk Filaur -> 9 kill Succubus Queen
		// -> 10 talk Raldo (spawned by Succubus Queen's death) -> Mark of Challenger.
		STEPS.put(211, new QuestStep[]
		{
			new QuestStep(1, false, 27110, 0, 0, 0, 0, 0),
			new QuestStep(2, true, 30644, 0, 0, 0, 0, 0),
			new QuestStep(3, true, 30645, 0, 0, 0, 0, 0),
			new QuestStep(4, false, 27112, 0, 0, 0, 0, 0),
			new QuestStep(5, true, 30645, 0, 0, 0, 0, 0),
			new QuestStep(6, false, 27113, 0, 0, 0, 0, 0),
			new QuestStep(7, true, 30646, 27113, 20898, 184689, -3358, 0),
			new QuestStep(8, true, 30535, 0, 0, 0, 0, 0),
			new QuestStep(9, false, 27114, 0, 0, 0, 0, 0),
			new QuestStep(10, true, 30646, 27114, 176532, -185904, -3752, 0),
		});
		// Q00401_PathOfTheWarrior (real script flow):
		// 1 talk Simplon -> 2 kill Trackers (20035/20042) for 10 Rusted Bronze Swords -> 3 talk Simplon -> 4 talk Auron
		// -> 5 kill Poison Spiders / Arachnid Trackers (20038/20043) with Rusted Bronze Sword 3 for 20 legs -> 6 talk Auron -> Medallion.
		STEPS.put(401, new QuestStep[]
		{
			new QuestStep(1, true, 30253, 0, 0, 0, 0, 0),
			new QuestStep(2, false, 20035, 0, 0, 0, 0, 20042),
			new QuestStep(3, true, 30253, 0, 0, 0, 0, 0),
			new QuestStep(4, true, 30010, 0, 0, 0, 0, 0),
			new QuestStep(5, false, 20038, 0, 0, 0, 0, 20043),
			new QuestStep(6, true, 30010, 0, 0, 0, 0, 0),
		});
	}
	
	/** @return the scripted step for {@code cond} of quest {@code questId}, or null when the quest has no scripted steps / cond. */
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
	
	public static boolean hasScriptedSteps(int questId)
	{
		return STEPS.containsKey(questId);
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
}
