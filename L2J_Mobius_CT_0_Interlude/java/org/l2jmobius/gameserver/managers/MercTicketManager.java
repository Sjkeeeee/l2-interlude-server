/*
 * This file is part of the L2J Mobius project.
 * 
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.l2jmobius.gameserver.managers;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Defender;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemLocation;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.mechanics.siege.Castle;

/**
 * This class is similar to the SiegeGuardManager, except it handles the loading of the mercenary tickets that are dropped on castle floors by the castle lords.<br>
 * These tickets (a.k.a. badges) need to be read after each server reboot except when the server crashed in the middle of an ongoing siege.<br>
 * In addition, this class keeps track of the added tickets, in order to properly limit the number of mercenaries in each castle and the number of mercenaries from each mercenary type.<br>
 * Finally, we provide auxiliary functions to identify the castle in which each item (and its corresponding NPC) belong to, in order to help avoid mixing them up.
 * @author yellowperil, Fulminus
 */
public class MercTicketManager
{
	private static final Logger LOGGER = Logger.getLogger(MercTicketManager.class.getName());
	
	private static final Collection<Item> DROPPED_TICKETS = ConcurrentHashMap.newKeySet();
	
	// TODO: move all these values into siege.properties
	// max tickets per merc type = 10 + (castleid * 2)?
	// max ticker per castle = 40 + (castleid * 20)?
	// @formatter:off
	private static final int[] MAX_MERC_PER_TYPE =
	{
		10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, // Gludio
		15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, // Dion
		10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, // Giran
		10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10, // Oren
		20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, // Aden
		20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, // Innadril
		20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, // Goddard
		20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, // Rune
		20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20, 20 // Schuttgart
	};
	
	// TODO: not retail like: clan level 5 - 30 ticks max, level 7+ - 50 max
	protected static final int[] MERCS_MAX_PER_CASTLE =
	{
		100, // Gludio
		150, // Dion
		200, // Giran
		300, // Oren
		400, // Aden
		400, // Innadril
		400, // Goddard
		400, // Rune
		400 // Schuttgart
	};
	
	private static final int[] ITEM_IDS =
	{
		3960, 3961, 3962, 3963, 3964, 3965, 3966, 3967, 3968, 3969, 6115, 6116, 6117, 6118, 6119, 6120, 6121, 6122, 6123, 6124, 6038, 6039, 6040, 6041, 6042, 6043, 6044, 6045, 6046, 6047, 6175, 6176, 6177, 6178, 6179, 6180, 6181, 6182, 6183, 6184, 6235, 6236, 6237, 6238, 6239, 6240, 6241, 6242, 6243, 6244, 6295, 6296,	// Gludio
		3973, 3974, 3975, 3976, 3977, 3978, 3979, 3980, 3981, 3982, 6125, 6126, 6127, 6128, 6129, 6130, 6131, 6132, 6133, 6134, 6051, 6052, 6053, 6054, 6055, 6056, 6057, 6058, 6059, 6060, 6185, 6186, 6187, 6188, 6189, 6190, 6191, 6192, 6193, 6194, 6245, 6246, 6247, 6248, 6249, 6250, 6251, 6252, 6253, 6254, 6297, 6298,	// Dion
		3986, 3987, 3988, 3989, 3990, 3991, 3992, 3993, 3994, 3995, 6135, 6136, 6137, 6138, 6139, 6140, 6141, 6142, 6143, 6144, 6064, 6065, 6066, 6067, 6068, 6069, 6070, 6071, 6072, 6073, 6195, 6196, 6197, 6198, 6199, 6200, 6201, 6202, 6203, 6204, 6255, 6256, 6257, 6258, 6259, 6260, 6261, 6262, 6263, 6264, 6299, 6300,	// Giran
		3999, 4000, 4001, 4002, 4003, 4004, 4005, 4006, 4007, 4008, 6145, 6146, 6147, 6148, 6149, 6150, 6151, 6152, 6153, 6154, 6077, 6078, 6079, 6080, 6081, 6082, 6083, 6084, 6085, 6086, 6205, 6206, 6207, 6208, 6209, 6210, 6211, 6212, 6213, 6214, 6265, 6266, 6267, 6268, 6269, 6270, 6271, 6272, 6273, 6274, 6301, 6302,	// Oren
		4012, 4013, 4014, 4015, 4016, 4017, 4018, 4019, 4020, 4021, 6155, 6156, 6157, 6158, 6159, 6160, 6161, 6162, 6163, 6164, 6090, 6091, 6092, 6093, 6094, 6095, 6096, 6097, 6098, 6099, 6215, 6216, 6217, 6218, 6219, 6220, 6221, 6222, 6223, 6224, 6275, 6276, 6277, 6278, 6279, 6280, 6281, 6282, 6283, 6284, 6303, 6304,	// Aden
		5205, 5206, 5207, 5208, 5209, 5210, 5211, 5212, 5213, 5214, 6165, 6166, 6167, 6168, 6169, 6170, 6171, 6172, 6173, 6174, 6105, 6106, 6107, 6108, 6109, 6110, 6111, 6112, 6113, 6114, 6225, 6226, 6227, 6228, 6229, 6230, 6231, 6232, 6233, 6234, 6285, 6286, 6287, 6288, 6289, 6290, 6291, 6292, 6293, 6294, 6305, 6306,	// Innadril
		6779, 6780, 6781, 6782, 6783, 6784, 6785, 6786, 6787, 6788, 6802, 6803, 6804, 6805, 6806, 6807, 6808, 6809, 6810, 6811, 6792, 6793, 6794, 6795, 6796, 6797, 6798, 6799, 6800, 6801, 6812, 6813, 6814, 6815, 6816, 6817, 6818, 6819, 6820, 6821, 6822, 6823, 6824, 6825, 6826, 6827, 6828, 6829, 6830, 6831, 6832, 6833,	// Goddard
		7973, 7974, 7975, 7976, 7977, 7978, 7979, 7980, 7981, 7982, 7998, 7999, 8000, 8001, 8002, 8003, 8004, 8005, 8006, 8007, 7988, 7989, 7990, 7991, 7992, 7993, 7994, 7995, 7996, 7997, 8008, 8009, 8010, 8011, 8012, 8013, 8014, 8015, 8016, 8017, 8018, 8019, 8020, 8021, 8022, 8023, 8024, 8025, 8026, 8027, 8028, 8029,	// Rune
		7918, 7919, 7920, 7921, 7922, 7923, 7924, 7925, 7926, 7927, 7941, 7942, 7943, 7944, 7945, 7946, 7947, 7948, 7949, 7950, 7931, 7932, 7933, 7934, 7935, 7936, 7937, 7938, 7939, 7940, 7951, 7952, 7953, 7954, 7955, 7956, 7957, 7958, 7959, 7960, 7961, 7962, 7963, 7964, 7965, 7966, 7967, 7968, 7969, 7970, 7971, 7972	// Schuttgart
	};
	
	private static final int[] NPC_IDS =
	{
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Gludio
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Dion
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Giran
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Oren
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Aden
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Innadril
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Goddard
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Rune
		35010, 35011, 35012, 35013, 35014, 35015, 35016, 35017, 35018, 35019, 35020, 35021, 35022, 35023, 35024, 35025, 35026, 35027, 35028, 35029, 35030,35031,35032,35033,35034,35035,35036,35037,35038,35039, 35040, 35041, 35042, 35043, 35044, 35045, 35046, 35047, 35048, 35049, 35050, 35051, 35052, 35053, 35054, 35055, 35056, 35057, 35058, 35059, 35060, 35061, // Schuttgart
	};
	// @formatter:on
	
	private static final int GUARDIAN_TYPES_COUNT = 52;
	
	/**
	 * Retail Interlude ticket rules (aCis castles.xml / L2OFF): itemId:maxAmount:seal mask (1 = Seal of Strife not owned, 2 = owned by Dawn, 4 = owned by Dusk).
	 */
	private static final String RETAIL_TICKET_RULES = //
		"6038:2:3,6039:2:3,6040:5:3,6041:1:3,6042:1:3,6043:2:3,6044:2:3,6045:5:3,6046:1:3,6047:1:3,6115:5:2,6116:2:2,6117:10:2,6118:2:2,6119:2:2,6120:5:2,6121:2:2,6122:10:2,6123:2:2,6124:2:" +
		"2,6175:2:4,6176:2:4,6177:5:4,6178:1:4,6179:1:4,6180:2:4,6181:2:4,6182:5:4,6183:1:4,6184:1:4,6235:5:4,6236:3:4,6237:10:4,6238:2:4,6239:2:4,6240:5:4,6241:3:4,6242:10:4,6243:2:4,6244:" +
		"2:4,6295:1:2,6296:1:2,3960:5:3,3961:3:3,3962:10:3,3963:2:3,3964:2:3,3965:5:3,3966:3:3,3967:10:3,3968:2:3,3969:2:3,3970:1:7,3971:1:7,3972:1:7,6051:2:3,6052:2:3,6053:5:3,6054:1:3,605" +
		"5:1:3,6056:2:3,6057:2:3,6058:5:3,6059:1:3,6060:1:3,6125:5:2,6126:2:2,6127:10:2,6128:2:2,6129:2:2,6130:5:2,6131:2:2,6132:10:2,6133:2:2,6134:2:2,6185:2:4,6186:2:4,6187:5:4,6188:1:4,6" +
		"189:1:4,6190:2:4,6191:2:4,6192:5:4,6193:1:4,6194:1:4,6245:5:4,6246:3:4,6247:10:4,6248:2:4,6249:2:4,6250:5:4,6251:3:4,6252:10:4,6253:2:4,6254:2:4,6297:1:2,6298:1:2,3973:5:3,3974:3:3" +
		",3975:10:3,3976:2:3,3977:2:3,3978:5:3,3979:3:3,3980:10:3,3981:2:3,3982:2:3,3983:1:7,3984:1:7,3985:1:7,6064:2:3,6065:2:3,6066:5:3,6067:1:3,6068:1:3,6069:2:3,6070:2:3,6071:5:3,6072:1" +
		":3,6073:1:3,6135:5:2,6136:2:2,6137:10:2,6138:2:2,6139:2:2,6140:5:2,6141:2:2,6142:10:2,6143:2:2,6144:2:2,6195:2:4,6196:2:4,6197:5:4,6198:1:4,6199:1:4,6200:2:4,6201:2:4,6202:5:4,6203" +
		":1:4,6204:1:4,6255:5:4,6256:3:4,6257:10:4,6258:2:4,6259:2:4,6260:5:4,6261:3:4,6262:10:4,6263:2:4,6264:2:4,6299:1:2,6300:1:2,3986:5:3,3987:3:3,3988:10:3,3989:2:3,3990:2:3,3991:5:3,3" +
		"992:3:3,3993:10:3,3994:2:3,3995:2:3,3996:1:7,3997:1:7,3998:1:7,6077:2:3,6078:2:3,6079:5:3,6080:1:3,6081:1:3,6082:2:3,6083:2:3,6084:5:3,6085:1:3,6086:1:3,6145:5:2,6146:2:2,6147:10:2" +
		",6148:2:2,6149:2:2,6150:5:2,6151:2:2,6152:10:2,6153:2:2,6154:2:2,6205:2:4,6206:2:4,6207:5:4,6208:1:4,6209:1:4,6210:2:4,6211:2:4,6212:5:4,6213:1:4,6214:1:4,6265:5:4,6266:3:4,6267:10" +
		":4,6268:2:4,6269:2:4,6270:5:4,6271:3:4,6272:10:4,6273:2:4,6274:2:4,6301:1:2,6302:1:2,3999:5:3,4000:3:3,4001:10:3,4002:2:3,4003:2:3,4004:5:3,4005:3:3,4006:10:3,4007:2:3,4008:2:3,400" +
		"9:1:7,4010:1:7,4011:1:7,6090:4:3,6091:4:3,6092:10:3,6093:2:3,6094:2:3,6095:4:3,6096:4:3,6097:10:3,6098:2:3,6099:2:3,6155:10:2,6156:4:2,6157:20:2,6158:4:2,6159:4:2,6160:10:2,6161:4:" +
		"2,6162:20:2,6163:4:2,6164:4:2,6215:4:4,6216:4:4,6217:10:4,6218:2:4,6219:2:4,6220:4:4,6221:4:4,6222:10:4,6223:2:4,6224:2:4,6275:10:4,6276:6:4,6277:20:4,6278:4:4,6279:4:4,6280:10:4,6" +
		"281:6:4,6282:20:4,6283:4:4,6284:4:4,6303:2:2,6304:2:2,4012:10:3,4013:6:3,4014:20:3,4015:4:3,4016:4:3,4017:10:3,4018:6:3,4019:20:3,4020:4:3,4021:4:3,4022:1:7,4023:1:7,4024:1:7,4025:" +
		"1:7,4026:1:7,6105:2:3,6106:2:3,6107:5:3,6108:1:3,6109:1:3,6110:2:3,6111:2:3,6112:5:3,6113:1:3,6114:1:3,6165:5:2,6166:2:2,6167:10:2,6168:2:2,6169:2:2,6170:5:2,6171:2:2,6172:10:2,617" +
		"3:2:2,6174:2:2,6225:2:4,6226:2:4,6227:5:4,6228:1:4,6229:1:4,6230:2:4,6231:2:4,6232:5:4,6233:1:4,6234:1:4,6285:5:4,6286:3:4,6287:10:4,6288:2:4,6289:2:4,6290:5:4,6291:3:4,6292:10:4,6" +
		"293:2:4,6294:2:4,6305:1:2,6306:1:2,5205:5:3,5206:3:3,5207:10:3,5208:2:3,5209:2:3,5210:5:3,5211:3:3,5212:10:3,5213:2:3,5214:2:3,5215:1:7,5218:1:7,5219:1:7,6792:2:3,6793:2:3,6794:5:3" +
		",6795:1:3,6796:1:3,6797:2:3,6798:2:3,6799:5:3,6800:1:3,6801:1:3,6802:5:2,6803:2:2,6804:10:2,6805:2:2,6806:2:2,6807:5:2,6808:2:2,6809:10:2,6810:2:2,6811:2:2,6812:2:4,6813:2:4,6814:5" +
		":4,6815:1:4,6816:1:4,6817:2:4,6818:2:4,6819:5:4,6820:1:4,6821:1:4,6822:5:4,6823:3:4,6824:10:4,6825:2:4,6826:2:4,6827:5:4,6828:3:4,6829:10:4,6830:2:4,6831:2:4,6832:1:2,6833:1:2,6779" +
		":5:3,6780:3:3,6781:10:3,6782:2:3,6783:2:3,6784:5:3,6785:3:3,6786:10:3,6787:2:3,6788:2:3,6789:1:7,6790:1:7,6791:1:7,7988:4:3,7989:4:3,7990:10:3,7991:2:3,7992:2:3,7993:4:3,7994:4:3,7" +
		"995:10:3,7996:2:3,7997:2:3,7998:10:2,7999:4:2,8000:20:2,8001:4:2,8002:4:2,8003:10:2,8004:4:2,8005:20:2,8006:4:2,8007:4:2,8008:4:4,8009:4:4,8010:10:4,8011:2:4,8012:2:4,8013:4:4,8014" +
		":4:4,8015:10:4,8016:2:4,8017:2:4,8018:10:4,8019:6:4,8020:20:4,8021:4:4,8022:4:4,8023:10:4,8024:6:4,8025:20:4,8026:4:4,8027:4:4,8028:2:2,8029:2:2,7973:10:3,7974:6:3,7975:20:3,7976:4" +
		":3,7977:4:3,7978:10:3,7979:6:3,7980:20:3,7981:4:3,7982:4:3,7983:1:7,7984:1:7,7985:1:7,7986:1:7,7987:1:7,7931:2:3,7932:2:3,7933:5:3,7934:1:3,7935:1:3,7936:2:3,7937:2:3,7938:5:3,7939" +
		":1:3,7940:1:3,7941:5:2,7942:2:2,7943:10:2,7944:2:2,7945:2:2,7946:5:2,7947:2:2,7948:10:2,7949:2:2,7950:2:2,7951:2:4,7952:2:4,7953:5:4,7954:1:4,7955:1:4,7956:2:4,7957:2:4,7958:5:4,79" +
		"59:1:4,7960:1:4,7961:5:4,7962:3:4,7963:10:4,7964:2:4,7965:2:4,7966:5:4,7967:3:4,7968:10:4,7969:2:4,7970:2:4,7971:1:2,7972:1:2,7918:5:3,7919:3:3,7920:10:3,7921:2:3,7922:2:3,7923:5:3" +
		",7924:3:3,7925:10:3,7926:2:3,7927:2:3,7928:1:7,7929:1:7,7930:1:7";
	private static final java.util.Map<Integer, int[]> TICKET_RULES = new java.util.HashMap<>();
	static
	{
		for (String rule : RETAIL_TICKET_RULES.split(","))
		{
			final String[] v = rule.split(":");
			TICKET_RULES.put(Integer.parseInt(v[0]), new int[]
			{
				Integer.parseInt(v[1]),
				Integer.parseInt(v[2])
			});
		}
	}
	
	/**
	 * @param itemId a mercenary ticket
	 * @param sealOwner owner of the Seal of Strife (SevenSigns.CABAL_*)
	 * @return true if the ticket may be posted while the Seal of Strife has this owner (retail rules)
	 */
	public boolean isAllowedBySealOfStrife(int itemId, int sealOwner)
	{
		final int[] rule = TICKET_RULES.get(itemId);
		if (rule == null)
		{
			return false;
		}
		final int bit = (sealOwner == 2) ? 2 : (sealOwner == 1) ? 4 : 1;
		return (rule[1] & bit) != 0;
	}
	
	protected MercTicketManager()
	{
		load();
	}
	
	// returns the castleId for the passed ticket item id
	public int getTicketCastleId(int itemId)
	{
		for (int i = 0; i < 9; i++) // CastleID`s from 1 to 9 minus;
		{
			for (int i2 = 0; i2 < 50; i2 += 10)
			{
				// Simplified if statement;
				if ((itemId >= ITEM_IDS[i2 + (i * GUARDIAN_TYPES_COUNT)]) && (itemId <= ITEM_IDS[i2 + 9 + (i * GUARDIAN_TYPES_COUNT)]))
				{
					return i + 1;
				}
			}
			
			if ((itemId >= ITEM_IDS[50]) && (itemId <= ITEM_IDS[51]))
			{
				return i + 1;
			}
		}
		
		return -1;
	}
	
	public void reload()
	{
		DROPPED_TICKETS.clear();
		load();
	}
	
	/**
	 * Load merc tickets into the world.
	 */
	private void load()
	{
		try (Connection con = DatabaseFactory.getConnection();
			Statement s = con.createStatement();
			ResultSet rs = s.executeQuery("SELECT * FROM castle_siege_guards Where isHired = 1"))
		{
			int npcId;
			int itemId;
			int x;
			int y;
			int z;
			final int[] mercPlaced = new int[20];
			
			// start index to begin the search for the itemId corresponding to this NPC
			// this will help with:
			// a) skip unnecessary iterations in the search loop
			// b) avoid finding the wrong itemId whenever tickets of different spawn the same npc!
			int startindex = 0;
			
			while (rs.next())
			{
				npcId = rs.getInt("npcId");
				x = rs.getInt("x");
				y = rs.getInt("y");
				z = rs.getInt("z");
				final Castle castle = CastleManager.getInstance().getCastle(x, y, z);
				if (castle != null)
				{
					if (mercPlaced[castle.getResidenceId() - 1] >= MERCS_MAX_PER_CASTLE[castle.getResidenceId() - 1])
					{
						continue;
					}
					
					startindex = GUARDIAN_TYPES_COUNT * (castle.getResidenceId() - 1);
					mercPlaced[castle.getResidenceId() - 1] += 1;
				}
				
				// Find the FIRST ticket itemId with spawns the saved NPC in the saved location.
				for (int i = startindex; i < (startindex + GUARDIAN_TYPES_COUNT); i++)
				{
					if (NPC_IDS[i] == npcId) // Find the index of the item used.
					{
						// only handle tickets if a siege is not ongoing in this npc's castle
						if ((castle != null) && !castle.getSiege().isInProgress())
						{
							itemId = ITEM_IDS[i];
							
							// Create the ticket in the gameworld.
							final Item dropticket = new Item(IdManager.getInstance().getNextId(), itemId);
							dropticket.setItemLocation(ItemLocation.VOID);
							dropticket.dropMe(null, x, y, z);
							dropticket.setDropTime(0); // avoids it from being removed by the auto item destroyer
							World.addObject(dropticket);
							DROPPED_TICKETS.add(dropticket);
						}
						break;
					}
				}
			}
			
			rs.close();
			s.close();
			
			LOGGER.info(getClass().getSimpleName() + ": Loaded " + DROPPED_TICKETS.size() + " Mercenary Tickets");
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "Exception: loadMercenaryData(): " + e.getMessage(), e);
		}
	}
	
	/**
	 * Checks if the passed item has reached the limit of number of dropped tickets that this SPECIFIC item may have in its castle
	 * @param itemId
	 * @return
	 */
	public boolean isAtTypeLimit(int itemId)
	{
		int limit = -1;
		
		// find the max value for this item
		for (int i = 0; i < ITEM_IDS.length; i++)
		{
			if (ITEM_IDS[i] == itemId) // Find the index of the item used.
			{
				final int[] rule = TICKET_RULES.get(itemId);
				limit = (rule != null) ? rule[0] : MAX_MERC_PER_TYPE[i];
				break;
			}
		}
		
		if (limit <= 0)
		{
			return true;
		}
		
		int count = 0;
		for (Item ticket : DROPPED_TICKETS)
		{
			if ((ticket != null) && (ticket.getId() == itemId))
			{
				count++;
			}
		}
		
		return count >= limit;
	}
	
	/**
	 * Checks if the passed item belongs to a castle which has reached its limit of number of dropped tickets.
	 * @param itemId
	 * @return
	 */
	public boolean isAtCasleLimit(int itemId)
	{
		final int castleId = getTicketCastleId(itemId);
		if (castleId <= 0)
		{
			return true;
		}
		
		final int limit = MERCS_MAX_PER_CASTLE[castleId - 1];
		if (limit <= 0)
		{
			return true;
		}
		
		int count = 0;
		for (Item ticket : DROPPED_TICKETS)
		{
			if ((ticket != null) && (getTicketCastleId(ticket.getId()) == castleId))
			{
				count++;
			}
		}
		
		return count >= limit;
	}
	
	public int getMaxAllowedMerc(int castleId)
	{
		return MERCS_MAX_PER_CASTLE[castleId - 1];
	}
	
	public boolean isTooCloseToAnotherTicket(int x, int y, int z)
	{
		for (Item item : DROPPED_TICKETS)
		{
			final double dx = x - item.getX();
			final double dy = y - item.getY();
			final double dz = z - item.getZ();
			if (((dx * dx) + (dy * dy) + (dz * dz)) < (25 * 25))
			{
				return true;
			}
		}
		
		return false;
	}
	
	/**
	 * addTicket actions 1) find the npc that needs to be saved in the mercenary spawns, given this item 2) Use the passed character's location info to add the spawn 3) create a copy of the item to drop in the world returns the id of the mercenary npc that was added to the spawn returns -1 if this
	 * fails.
	 * @param itemId
	 * @param player
	 * @return
	 */
	public int addTicket(int itemId, Player player)
	{
		final Castle castle = CastleManager.getInstance().getCastle(player);
		if (castle == null)
		{
			return -1;
		}
		
		final int x = player.getX();
		final int y = player.getY();
		final int z = player.getZ();
		final int heading = player.getHeading();
		for (int i = 0; i < ITEM_IDS.length; i++)
		{
			if (ITEM_IDS[i] == itemId) // Find the index of the item used.
			{
				spawnMercenary(NPC_IDS[i], x, y, z, 3000);
				
				// Hire merc for this castle. NpcId is at the same index as the item used.
				castle.getSiege().getSiegeGuardManager().hireMerc(x, y, z, heading, NPC_IDS[i]);
				
				// Create the ticket in the gameworld.
				final Item dropticket = new Item(IdManager.getInstance().getNextId(), itemId);
				dropticket.setItemLocation(ItemLocation.VOID);
				dropticket.dropMe(null, x, y, z);
				dropticket.setDropTime(0); // avoids it from beeing removed by the auto item destroyer
				World.addObject(dropticket); // add to the world
				
				// and keep track of this ticket in the list
				DROPPED_TICKETS.add(dropticket);
				
				return NPC_IDS[i];
			}
		}
		
		return -1;
	}
	
	private void spawnMercenary(int npcId, int x, int y, int z, int despawnDelay)
	{
		final NpcTemplate template = NpcData.getInstance().getTemplate(npcId);
		if (template == null)
		{
			return;
		}
		
		final Defender npc = new Defender(template);
		npc.setCurrentHpMp(npc.getMaxHp(), npc.getMaxMp());
		npc.setDecayed(false);
		npc.spawnMe(x, y, z + 20);
		if (despawnDelay > 0)
		{
			npc.scheduleDespawn(despawnDelay);
		}
	}
	
	/**
	 * Delete all tickets from a castle; remove the items from the world and remove references to them from this class
	 * @param castleId
	 */
	public void deleteTickets(int castleId)
	{
		for (Item item : DROPPED_TICKETS)
		{
			if ((item != null) && (getTicketCastleId(item.getId()) == castleId))
			{
				item.decayMe();
				// World.removeObject(item); // redundant - decayMe() already calls World.removeObject
				DROPPED_TICKETS.remove(item);
			}
		}
	}
	
	/**
	 * remove a single ticket and its associated spawn from the world (used when the castle lord picks up a ticket, for example)
	 * @param item
	 */
	public void removeTicket(Item item)
	{
		final int itemId = item.getId();
		int npcId = -1;
		
		// Find the FIRST ticket itemId with spawns the saved NPC in the saved location.
		for (int i = 0; i < ITEM_IDS.length; i++)
		{
			if (ITEM_IDS[i] == itemId) // Find the index of the item used.
			{
				npcId = NPC_IDS[i];
				break;
			}
		}
		
		// find the castle where this item is
		final Castle castle = CastleManager.getInstance().getCastleById(getTicketCastleId(itemId));
		if ((npcId > 0) && (castle != null))
		{
			(new SiegeGuardManager(castle)).removeMerc(npcId, item.getX(), item.getY(), item.getZ());
		}
		
		DROPPED_TICKETS.remove(item);
	}
	
	public int[] getItemIds()
	{
		return ITEM_IDS;
	}
	
	public Collection<Item> getDroppedTickets()
	{
		return DROPPED_TICKETS;
	}
	
	/**
	 * Gets the single instance of {@code MercTicketManager}.
	 * @return single instance of {@code MercTicketManager}
	 */
	public static MercTicketManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}
	
	private static class SingletonHolder
	{
		protected static final MercTicketManager INSTANCE = new MercTicketManager();
	}
}
