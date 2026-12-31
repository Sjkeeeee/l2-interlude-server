/*
 * Phantom players for L2J Mobius CT_0 Interlude.
 */
package org.l2jmobius.gameserver.custom.phantom.world;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.cache.HtmCache;
import org.l2jmobius.gameserver.custom.phantom.PhantomConfig;
import org.l2jmobius.gameserver.custom.phantom.PhantomEconomy;
import org.l2jmobius.gameserver.custom.phantom.PhantomGear;
import org.l2jmobius.gameserver.custom.stage.ServerStage;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MultisellData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ArmorType;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.itemcontainer.PlayerInventory;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.multisell.Entry;
import org.l2jmobius.gameserver.mechanics.multisell.Ingredient;
import org.l2jmobius.gameserver.mechanics.multisell.PreparedListContainer;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.stats.Stat;

/**
 * Weapon exchange coupons: Miss Queen's newbie and traveller coupons, and the shadow weapon coupons given by the class masters
 * at the first and second class transfer. The phantom follows the NPC's real dialog and pays the coupon through the opened multisell.
 */
public final class PhantomWeaponCoupons
{
	private static final Logger LOGGER = Logger.getLogger(PhantomWeaponCoupons.class.getName());
	public static final int MISS_QUEEN = 31760;
	public static final String MISS_QUEEN_SCRIPT = "MissQueen";
	public static final String SHADOW_SCRIPT = "ShadowWeapons";
	public static final int SHADOW_COMBINED_MULTISELL = 306893003;
	/** Remaining minutes at which the phantom prepares a regular replacement. */
	public static final int PREPARE_MANA = 20;
	public static final String VAR_SHADOW = "PHANTOM_SHADOW_WEAPON";
	public static final String VAR_BACKUP = "PHANTOM_SHADOW_BACKUP";
	public static final String VAR_TAKEN = "PHANTOM_SHADOW_TAKEN_";

	private static final int[] SHADOW_NPCS =
	{
		30037, 30066, 30070, 30109, 30115, 30120, 30174, 30175, 30176, 30187,
		30191, 30195, 30288, 30289, 30290, 30297, 30373, 30462, 30474, 30498,
		30499, 30500, 30503, 30504, 30505, 30511, 30512, 30513, 30595, 30676,
		30677, 30681, 30685, 30687, 30689, 30694, 30699, 30704, 30845, 30847,
		30849, 30854, 30857, 30862, 30865, 30894, 30897, 30900, 30905, 30910,
		30913, 31269, 31272, 31276, 31285, 31288, 31314, 31317, 31321, 31324,
		31326, 31328, 31331, 31334, 31336, 31958, 31961, 31965, 31968, 31974,
		31977, 31996, 32092, 32093, 32094, 32095, 32096, 32097, 32098
	};
	private static final Pattern ACTION = Pattern.compile("action\\s*=\\s*[\"']\\s*bypass\\s+(?:-h\\s+)?([^\"']+?)\\s*[\"']", Pattern.CASE_INSENSITIVE);

	public enum Exchange
	{
		NEWBIE(7832, 317606001, "newbie_coupon", "reward_1", false),
		TRAVELLER(7833, 317606003, "traveller_coupon", "reward_2", false),
		SHADOW_C(8870, 306893002, null, null, true),
		SHADOW_D(8869, 306893001, null, null, true);

		private final int _coupon;
		private final int _multisell;
		private final String _event;
		private final String _rewardVar;
		private final boolean _shadow;

		Exchange(int coupon, int multisell, String event, String rewardVar, boolean shadow)
		{
			_coupon = coupon;
			_multisell = multisell;
			_event = event;
			_rewardVar = rewardVar;
			_shadow = shadow;
		}

		public int coupon()
		{
			return _coupon;
		}

		public int multisell()
		{
			return _multisell;
		}

		public String event()
		{
			return _event;
		}

		public String rewardVar()
		{
			return _rewardVar;
		}

		public boolean shadow()
		{
			return _shadow;
		}
	}

	private PhantomWeaponCoupons()
	{
	}

	public static int[] shadowNpcs()
	{
		return SHADOW_NPCS.clone();
	}

	public static boolean enabled(Exchange ex)
	{
		return (ex != null) && (ex.shadow() ? PhantomConfig.SHADOW_WEAPONS_ENABLED : PhantomConfig.NEWBIE_COUPONS_ENABLED);
	}

	/** Same conditions as custom/MissQueen/MissQueen.java, without asking an already rewarded character again. */
	public static boolean canClaim(Exchange ex, int classLevel, int level, int pkKills, boolean alreadyClaimed)
	{
		if ((ex == null) || ex.shadow() || alreadyClaimed || (level < 6) || (level > 25) || (pkKills > 0))
		{
			return false;
		}
		return (ex == Exchange.NEWBIE) ? (classLevel == 0) : (classLevel == 1);
	}

	public static boolean canClaim(Player player, Exchange ex)
	{
		final Quest q = ScriptManager.getInstance().getScript(MISS_QUEEN_SCRIPT);
		if ((q == null) || !enabled(ex) || ex.shadow())
		{
			return false;
		}
		final QuestState qs = player.getQuestState(q.getName());
		return canClaim(ex, player.getPlayerClass().level(), player.getLevel(), player.getPkKills(), (qs != null) && (qs.getInt(ex.rewardVar()) == 1));
	}

	/** The class whose weapon the phantom chooses: a saved future transfer plan, else the current class. */
	public static PlayerClass effectiveClass(PlayerClass current, PlayerClass planned)
	{
		if ((planned != null) && (current != null) && planned.equalsOrChildOf(current))
		{
			return planned;
		}
		return current;
	}

	private static boolean healer(PlayerClass pc)
	{
		if (pc == null)
		{
			return false;
		}
		return pc.equalsOrChildOf(PlayerClass.CLERIC) || pc.equalsOrChildOf(PlayerClass.ORACLE) || pc.equalsOrChildOf(PlayerClass.SHILLIEN_ORACLE);
	}

	/** Weapon exchanged for a coupon, for the class and its planned profession. */
	public static int chooseWeapon(int coupon, PlayerClass current, PlayerClass planned, Race race)
	{
		final PlayerClass pc = effectiveClass(current, planned);
		final String kind = PhantomGear.kind(pc);
		switch (coupon)
		{
			case 7832:
			{
				return switch (kind)
				{
					case "MYSTIC" -> 7816;
					case "ARCHER" -> 7820;
					case "DAGGER" -> 7818;
					case "FIST" -> 7819;
					case "BLUNT", "POLE" -> 7817;
					default -> 7821;
				};
			}
			case 7833:
			{
				return switch (kind)
				{
					case "MYSTIC" -> healer(pc) ? 7822 : 7825;
					case "ARCHER" -> (race == Race.DARK_ELF) ? 7823 : 7824;
					case "DAGGER" -> 7830;
					case "FIST" -> 7828;
					case "BLUNT" -> 7829;
					case "POLE" -> 7831;
					default -> 7826;
				};
			}
			case 8869:
			{
				return switch (kind)
				{
					case "MYSTIC" -> 8824;
					case "ARCHER" -> 8828;
					case "DAGGER" -> 8825;
					case "FIST" -> 8827;
					case "BLUNT" -> 8823;
					case "POLE" -> 8829;
					case "TANK_SHIELD" -> 8822;
					default -> 8821;
				};
			}
			case 8870:
			{
				return switch (kind)
				{
					// The C list has no physical blunt weapon; dwarves take the strongest physical two-handed sword.
					case "MYSTIC" -> healer(pc) ? 8928 : 8929;
					case "ARCHER" -> 8932;
					case "DAGGER" -> 8931;
					case "FIST" -> 8934;
					case "POLE" -> 8927;
					case "DUAL" -> 8937;
					case "TANK_SHIELD" -> 8926;
					default -> 8933;
				};
			}
			default:
				return 0;
		}
	}

	private static PlayerClass savedPlan(Player player)
	{
		final int id = player.getVariables().getInt(PhantomClassQuestEngine.TARGET_CLASS_VAR, -1);
		return id < 0 ? null : PlayerClass.getPlayerClass(id);
	}

	public static String kind(Player player)
	{
		return PhantomGear.kind(effectiveClass(player.getPlayerClass(), savedPlan(player)));
	}

	static int desired(Player player, Exchange ex)
	{
		return chooseWeapon(ex.coupon(), player.getPlayerClass(), savedPlan(player), player.getRace());
	}

	public static boolean suitable(String kind, ItemTemplate t)
	{
		if (!(t instanceof Weapon w))
		{
			return false;
		}
		final WeaponType type = w.getItemType();
		if ((type == WeaponType.FISHINGROD) || (type == WeaponType.FLAG) || (type == WeaponType.NONE) || (type == WeaponType.OWNTHING))
		{
			return false;
		}
		switch (kind)
		{
			case "MYSTIC":
				return w.isMagicWeapon();
			case "ARCHER":
				return type == WeaponType.BOW;
			case "DAGGER":
				return (type == WeaponType.DAGGER) && !w.isMagicWeapon();
			case "FIST":
				return (type == WeaponType.FIST) || (type == WeaponType.DUALFIST);
			case "POLE":
				return type == WeaponType.POLE;
			case "DUAL":
				return ((type == WeaponType.DUAL) || (type == WeaponType.SWORD)) && !w.isMagicWeapon();
			case "BLUNT":
				return ((type == WeaponType.BLUNT) || (type == WeaponType.SWORD)) && !w.isMagicWeapon();
			case "TANK_SHIELD":
				return ((type == WeaponType.SWORD) || (type == WeaponType.BLUNT)) && !w.isMagicWeapon() && (t.getBodyPart() != BodyPart.LR_HAND);
			default:
				return !w.isMagicWeapon() && (type != WeaponType.BOW);
		}
	}

	/** Pure comparison used by the live equip decision. */
	public static boolean better(boolean hasCurrent, boolean newSuitable, boolean currentSuitable, double newPower, double currentPower)
	{
		if (!hasCurrent)
		{
			return true;
		}
		if (newSuitable != currentSuitable)
		{
			return newSuitable;
		}
		return newPower > currentPower;
	}

	private static double power(String kind, Weapon w, int enchant)
	{
		final double base = w.getBaseStat(kind.equals("MYSTIC") ? Stat.MAGIC_ATTACK : Stat.POWER_ATTACK);
		return base * (1.0 + (0.03 * Math.max(0, enchant)));
	}

	private static double power(String kind, Item item)
	{
		return (item != null) && (item.getTemplate() instanceof Weapon w) ? power(kind, w, item.getEnchantLevel()) : 0;
	}

	public static boolean better(Player player, ItemTemplate candidate, int enchant, Item current)
	{
		if (!(candidate instanceof Weapon w))
		{
			return false;
		}
		if ((current == null) || !(current.getTemplate() instanceof Weapon))
		{
			return true;
		}
		final String k = kind(player);
		return better(true, suitable(k, candidate), suitable(k, current.getTemplate()), power(k, w, enchant), power(k, current));
	}

	private static boolean usable(Player player, Item item)
	{
		return (item != null) && item.isWeapon() && item.isEquipable() && !item.isQuestItem() && (!item.isShadowItem() || (item.getMana() > 0)) && !ServerStage.isItemLocked(item.getId()) && item.getTemplate().checkCondition(player, player, false);
	}

	private static void equip(Player player, Item weapon)
	{
		final PlayerInventory inv = player.getInventory();
		final Item shield = inv.getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		inv.equipItem(weapon);
		// Bring a shield back when changing from a two-handed weapon to a one-handed one.
		if (weapon.isEquipped() && (weapon.getTemplate().getBodyPart() == BodyPart.R_HAND) && (inv.getPaperdollItem(Inventory.PAPERDOLL_LHAND) == null))
		{
			Item restore = shield;
			if ((restore == null) && kind(player).equals("TANK_SHIELD"))
			{
				for (Item it : inv.getItems())
				{
					if (!it.isEquipped() && (it.getTemplate().getItemType() == ArmorType.SHIELD) && !ServerStage.isItemLocked(it.getId()))
					{
						restore = it;
						break;
					}
				}
			}
			if ((restore != null) && !restore.isEquipped() && (restore.getTemplate().getItemType() == ArmorType.SHIELD) && restore.getTemplate().checkCondition(player, player, false))
			{
				inv.equipItem(restore);
			}
		}
		PhantomGear.refreshWeaponAmmo(player);
		player.broadcastUserInfo();
	}

	private static int count(Player player, int id)
	{
		return player.getInventory().getInventoryItemCount(id, -1, false);
	}

	/** @return the coupon action this phantom should do now, or null. */
	public static Exchange pending(Player player)
	{
		if ((player == null) || player.isDead() || (!PhantomConfig.NEWBIE_COUPONS_ENABLED && !PhantomConfig.SHADOW_WEAPONS_ENABLED))
		{
			return null;
		}
		for (Exchange ex : new Exchange[]
		{
			Exchange.SHADOW_C,
			Exchange.SHADOW_D,
			Exchange.TRAVELLER,
			Exchange.NEWBIE
		})
		{
			if (!enabled(ex))
			{
				continue;
			}
			final boolean held = count(player, ex.coupon()) > 0;
			if (ex.shadow())
			{
				if (!held || player.getVariables().getBoolean(VAR_TAKEN + ex.coupon(), false))
				{
					continue; // One shadow weapon per grade; after it expires the phantom uses a regular weapon.
				}
			}
			else if (!held && !canClaim(player, ex))
			{
				continue;
			}
			final int id = desired(player, ex);
			final ItemTemplate t = ItemData.getInstance().getTemplate(id);
			if ((t == null) || ServerStage.isItemLocked(id) || ServerStage.isShopLocked(id, true) || !t.checkCondition(player, player, false))
			{
				continue;
			}
			final boolean outdated = (ex == Exchange.SHADOW_D) ? (player.getPlayerClass().level() >= 2) : (!ex.shadow() && (player.getLevel() > 25));
			if (outdated && !better(player, t, 0, player.getActiveWeaponInstance()))
			{
				continue;
			}
			if (!player.getInventory().validateCapacity(1) || !player.getInventory().validateWeight(t.getWeight()))
			{
				continue;
			}
			return ex;
		}
		return null;
	}

	public static boolean npcAllowed(Exchange ex, int npcId)
	{
		if (!ex.shadow())
		{
			return npcId == MISS_QUEEN;
		}
		for (int id : SHADOW_NPCS)
		{
			if (id == npcId)
			{
				return true;
			}
		}
		return false;
	}

	/** Miss Queen is spawned by her script and is not in the SpawnTable, so scan the world. */
	public static Npc findNpc(Player player, Exchange ex)
	{
		Npc best = null;
		double bestDist = Double.MAX_VALUE;
		for (WorldObject wo : World.getVisibleObjects())
		{
			if (!wo.isNpc())
			{
				continue;
			}
			final Npc npc = wo.asNpc();
			if ((npc == null) || !npcAllowed(ex, npc.getId()) || npc.isDead() || !npc.isSpawned() || (npc.getInstanceId() != player.getInstanceId()))
			{
				continue;
			}
			final double d = player.calculateDistance2D(npc);
			if (d < bestDist)
			{
				best = npc;
				bestDist = d;
			}
		}
		return best;
	}

	/** Bypass commands offered by a dialog page. */
	public static List<String> actions(String html)
	{
		final List<String> out = new ArrayList<>();
		if (html != null)
		{
			final Matcher m = ACTION.matcher(html.replaceAll("(?s)<!--.*?-->", ""));
			while (m.find())
			{
				out.add(m.group(1).trim());
			}
		}
		return out;
	}

	public static boolean hasScriptAction(String html, String script, String event)
	{
		final String expected = "Script " + script + ((event == null) ? "" : " " + event);
		for (String a : actions(html))
		{
			if (a.equalsIgnoreCase(expected) || a.equalsIgnoreCase("Quest" + expected.substring("Script".length())))
			{
				return true;
			}
		}
		return false;
	}

	/** @return true if the page links to an allowed exchange list of this NPC (npcObjectId < 0: accept any NPC reference). */
	public static boolean offersMultisell(String html, int npcObjectId, int listId)
	{
		for (String a : actions(html))
		{
			final int sep = a.indexOf('_', 4);
			if (!a.startsWith("npc_") || (sep < 0))
			{
				continue;
			}
			final String who = a.substring(4, sep);
			if ((npcObjectId >= 0) && !who.equals(Integer.toString(npcObjectId)) && !who.equals("%objectId%"))
			{
				continue;
			}
			if (a.substring(sep + 1).equals("multisell " + listId))
			{
				return true;
			}
		}
		return false;
	}

	private static String page(Player player, Quest q, String res)
	{
		if (res == null)
		{
			return null;
		}
		return (res.endsWith(".htm") || res.endsWith(".html")) ? q.getHtm(player, res) : res;
	}

	/** Talk to the NPC, collect the coupon if needed, open the multisell from the dialog and exchange. */
	public static boolean visit(Player player, Npc npc, Exchange ex)
	{
		if (!enabled(ex) || (npc == null) || !npcAllowed(ex, npc.getId()) || !npc.canInteract(player))
		{
			return false;
		}
		if (PhantomConfig.REAL_CLASS_QUESTS_ENABLED)
		{
			PhantomClassQuestEngine.getInstance().savePlanForWeapon(player);
		}
		final Quest q = ScriptManager.getInstance().getScript(ex.shadow() ? SHADOW_SCRIPT : MISS_QUEEN_SCRIPT);
		if (q == null)
		{
			return false;
		}
		String html;
		if (ex.shadow())
		{
			final String root = HtmCache.getInstance().getHtm(player, npc.getHtmlPath(npc.getId(), 0));
			if (!hasScriptAction(root, SHADOW_SCRIPT, null))
			{
				return false;
			}
			html = page(player, q, q.onTalk(npc, player));
		}
		else
		{
			html = page(player, q, q.onFirstTalk(npc, player));
			if ((count(player, ex.coupon()) <= 0) && canClaim(player, ex))
			{
				if (!hasScriptAction(html, MISS_QUEEN_SCRIPT, ex.event()))
				{
					return false;
				}
				q.onEvent(ex.event(), npc, player);
				LOGGER.info("Phantoms: " + player.getName() + " asked Miss Queen for coupon " + ex.coupon() + ".");
			}
		}
		if (count(player, ex.coupon()) <= 0)
		{
			return false;
		}
		int listId = ex.multisell();
		if (!offersMultisell(html, npc.getObjectId(), listId))
		{
			if (ex.shadow() && offersMultisell(html, npc.getObjectId(), SHADOW_COMBINED_MULTISELL))
			{
				listId = SHADOW_COMBINED_MULTISELL;
			}
			else
			{
				return false;
			}
		}
		player.setMultiSell(null);
		MultisellData.getInstance().separateAndSend(listId, player, npc, false);
		final PreparedListContainer list = player.getMultiSell();
		if ((list == null) || (list.getListId() != listId) || (list.getNpcObjectId() != npc.getObjectId()) || (!list.isNpcAllowed(-1) && !list.isNpcAllowed(npc.getId())))
		{
			return false;
		}
		final int wanted = desired(player, ex);
		try
		{
			for (Entry entry : list.getEntries())
			{
				if ((entry.getIngredients().size() != 1) || (entry.getProducts().size() != 1))
				{
					continue;
				}
				final Ingredient in = entry.getIngredients().get(0);
				final Ingredient out = entry.getProducts().get(0);
				if ((in.getItemId() != ex.coupon()) || (out.getItemId() != wanted))
				{
					continue;
				}
				final PlayerInventory inv = player.getInventory();
				final ItemTemplate t = ItemData.getInstance().getTemplate(out.getItemId());
				if ((t == null) || (in.getItemCount() <= 0) || (out.getItemCount() != 1) || (count(player, in.getItemId()) < in.getItemCount()) || ServerStage.isShopLocked(out.getItemId(), true) || !inv.validateWeight(t.getWeight()))
				{
					return false;
				}
				final Item coupon = inv.getItemByItemId(in.getItemId());
				final int freed = (coupon.getCount() == in.getItemCount()) ? 1 : 0;
				if ((freed == 0) && !inv.validateCapacity(1))
				{
					return false;
				}
				if (!player.destroyItem(ItemProcessType.FEE, coupon.getObjectId(), in.getItemCount(), npc, true))
				{
					return false;
				}
				final Item product = inv.addItem(ItemProcessType.BUY, out.getItemId(), 1, player, npc);
				if (product == null)
				{
					return false;
				}
				if (ex.shadow())
				{
					player.getVariables().set(VAR_TAKEN + ex.coupon(), true);
				}
				final Item previous = player.getActiveWeaponInstance();
				final boolean equipNow = usable(player, product) && better(player, product.getTemplate(), product.getEnchantLevel(), previous);
				if (equipNow)
				{
					equip(player, product);
					if (ex.shadow() && product.isEquipped())
					{
						player.getVariables().set(VAR_SHADOW, product.getObjectId());
						if ((previous != null) && !previous.isShadowItem())
						{
							player.getVariables().set(VAR_BACKUP, previous.getObjectId());
						}
					}
				}
				LOGGER.info("Phantoms: " + player.getName() + " exchanged coupon " + ex.coupon() + " at NPC " + npc.getId() + " (multisell " + listId + ") for " + t.getName() + (equipNow ? " and equipped it." : "; kept the current weapon."));
				return true;
			}
			return false;
		}
		finally
		{
			player.setMultiSell(null);
		}
	}

	public static boolean isCouponWeapon(int id)
	{
		return ((id >= 7816) && (id <= 7831)) || ((id >= 8821) && (id <= 8829)) || ((id >= 8926) && (id <= 8934)) || (id == 8937);
	}

	/** Normal town gearing must not replace an equipped coupon weapon with a worse one. */
	public static boolean keepCurrentWeapon(Player player, int candidateId)
	{
		final Item current = player.getActiveWeaponInstance();
		if ((current == null) || !isCouponWeapon(current.getId()) || (current.getId() == candidateId))
		{
			return false;
		}
		if (current.isShadowItem() ? !PhantomConfig.SHADOW_WEAPONS_ENABLED : !PhantomConfig.NEWBIE_COUPONS_ENABLED)
		{
			return false;
		}
		final ItemTemplate t = ItemData.getInstance().getTemplate(candidateId);
		if (!(t instanceof Weapon))
		{
			return false;
		}
		final Item owned = player.getInventory().getItemByItemId(candidateId);
		return !better(player, t, owned == null ? 0 : owned.getEnchantLevel(), current);
	}

	/** Coupons and saved replacement weapons are never sold as loot. */
	public static boolean protect(Player player, Item item)
	{
		if ((player == null) || (item == null))
		{
			return false;
		}
		return protect(item.getId(), item.getObjectId(), player.getVariables().getInt(VAR_BACKUP, 0));
	}

	public static boolean protect(int itemId, int objectId, int backupObjectId)
	{
		if (PhantomConfig.NEWBIE_COUPONS_ENABLED && ((itemId == 7832) || (itemId == 7833)))
		{
			return true;
		}
		if (PhantomConfig.SHADOW_WEAPONS_ENABLED)
		{
			return (itemId == 8869) || (itemId == 8870) || ((backupObjectId != 0) && (objectId == backupObjectId));
		}
		return false;
	}

	// ------------------------------------------------------------------ shadow weapon lifetime

	public enum ShadowAction
	{
		NONE,
		TRACK,
		PREPARE,
		SWITCH,
		WAIT
	}

	/** Inventory operations used by the shadow weapon lifecycle. */
	public interface ShadowEnv
	{
		int active();

		boolean activeShadow();

		int activeMana();

		int tracked();

		void setTracked(int id);

		int backup();

		void setBackup(int id);

		/** The tracked shadow weapon still exists in the inventory. */
		boolean shadowExists(int id);

		boolean backupExists(int id);

		/** Keep an owned regular weapon or buy one; 0 if none is available. */
		int prepareReplacement();

		boolean equip(int id);
	}

	public static ShadowAction stepShadow(ShadowEnv e)
	{
		final int active = e.active();
		if ((active != 0) && e.activeShadow() && (e.activeMana() > 0))
		{
			if (e.tracked() != active)
			{
				e.setTracked(active);
			}
			if (e.activeMana() <= PREPARE_MANA)
			{
				final int replacement = e.prepareReplacement();
				if (replacement != e.backup())
				{
					e.setBackup(replacement);
				}
				return ShadowAction.PREPARE;
			}
			return ShadowAction.TRACK;
		}
		final int tracked = e.tracked();
		if (tracked == 0)
		{
			return ShadowAction.NONE;
		}
		if (e.shadowExists(tracked) || (active != 0))
		{
			// The phantom already switched to another (better) weapon.
			e.setTracked(0);
			e.setBackup(0);
			return ShadowAction.NONE;
		}
		int replacement = e.backup();
		if ((replacement == 0) || !e.backupExists(replacement))
		{
			replacement = e.prepareReplacement();
		}
		if ((replacement != 0) && e.equip(replacement))
		{
			e.setTracked(0);
			e.setBackup(0);
			return ShadowAction.SWITCH;
		}
		e.setBackup((replacement != 0) && e.backupExists(replacement) ? replacement : 0);
		return ShadowAction.WAIT;
	}

	private static Item regularReplacement(Player player)
	{
		final String k = kind(player);
		final PlayerInventory inv = player.getInventory();
		Item owned = null;
		Item fallback = null;
		for (Item it : inv.getItems())
		{
			if (it.isShadowItem() || !usable(player, it))
			{
				continue;
			}
			if (suitable(k, it.getTemplate()))
			{
				if ((owned == null) || (power(k, it) > power(k, owned)))
				{
					owned = it;
				}
			}
			else if ((fallback == null) || (power(k, it) > power(k, fallback)))
			{
				fallback = it;
			}
		}

		final Set<Integer> candidates = new LinkedHashSet<>();
		for (int level = player.getLevel(); level >= 1; level--)
		{
			for (int id : PhantomConfig.gearFor(k, level))
			{
				if (ItemData.getInstance().getTemplate(id) instanceof Weapon)
				{
					candidates.add(id);
				}
			}
		}
		final List<Integer> options = new ArrayList<>(candidates);
		for (int id : options)
		{
			final ItemTemplate t = ItemData.getInstance().getTemplate(id);
			if (!(t instanceof Weapon w) || ServerStage.isItemLocked(id) || !suitable(k, t) || !t.checkCondition(player, player, false))
			{
				continue;
			}
			final Item same = inv.getItemByItemId(id);
			if ((same != null) && !same.isShadowItem() && usable(player, same))
			{
				if ((owned == null) || (power(k, same) >= power(k, owned)))
				{
					return same;
				}
				return owned;
			}
			if ((owned != null) && ((power(k, owned) >= power(k, w, 0)) || (PhantomGear.weaponGrade(owned) >= PhantomGear.weaponGrade(t))))
			{
				return owned;
			}
			final int pricePct = PhantomConfig.STRICT_X1_ECONOMY ? Math.max(100, PhantomConfig.GEAR_PRICE_PERCENT) : PhantomConfig.GEAR_PRICE_PERCENT;
			final long cost = ((long) PhantomEconomy.basePrice(id) * pricePct) / 100;
			if ((player.getAdena() >= cost) && inv.validateCapacity(1) && inv.validateWeight(t.getWeight()) && PhantomEconomy.pay(player, cost))
			{
				final Item bought = inv.addItem(ItemProcessType.BUY, id, 1, player, null);
				if (bought != null)
				{
					LOGGER.info("Phantoms: " + player.getName() + " bought " + t.getName() + " as replacement for its shadow weapon.");
					return bought;
				}
				inv.addItem(ItemProcessType.BUY, PhantomGear.ADENA, (int) cost, player, null);
			}
			// Try a cheaper weapon for a lower level.
		}
		return (owned != null) ? owned : fallback;
	}

	/** Called from the phantom's brain tick: watch shadow mana and switch to the prepared regular weapon on expiry. */
	public static void maintain(Player player)
	{
		if ((player == null) || player.isDead() || !PhantomConfig.SHADOW_WEAPONS_ENABLED)
		{
			return;
		}
		final PlayerInventory inv = player.getInventory();
		final Item active = player.getActiveWeaponInstance();
		if (((active == null) || !active.isShadowItem()) && (player.getVariables().getInt(VAR_SHADOW, 0) == 0))
		{
			return;
		}
		final ShadowEnv env = new ShadowEnv()
		{
			@Override
			public int active()
			{
				return active == null ? 0 : active.getObjectId();
			}

			@Override
			public boolean activeShadow()
			{
				return (active != null) && active.isShadowItem();
			}

			@Override
			public int activeMana()
			{
				return active == null ? 0 : active.getMana();
			}

			@Override
			public int tracked()
			{
				return player.getVariables().getInt(VAR_SHADOW, 0);
			}

			@Override
			public void setTracked(int id)
			{
				player.getVariables().set(VAR_SHADOW, id);
			}

			@Override
			public int backup()
			{
				return player.getVariables().getInt(VAR_BACKUP, 0);
			}

			@Override
			public void setBackup(int id)
			{
				player.getVariables().set(VAR_BACKUP, id);
			}

			@Override
			public boolean shadowExists(int id)
			{
				final Item it = inv.getItemByObjectId(id);
				return (it != null) && (it.getMana() > 0);
			}

			@Override
			public boolean backupExists(int id)
			{
				final Item it = inv.getItemByObjectId(id);
				return (it != null) && !it.isShadowItem() && usable(player, it);
			}

			@Override
			public int prepareReplacement()
			{
				final Item it = regularReplacement(player);
				return it == null ? 0 : it.getObjectId();
			}

			@Override
			public boolean equip(int id)
			{
				final Item it = inv.getItemByObjectId(id);
				if ((it == null) || !usable(player, it))
				{
					return false;
				}
				PhantomWeaponCoupons.equip(player, it);
				return it.isEquipped();
			}
		};
		if (stepShadow(env) == ShadowAction.SWITCH)
		{
			final Item now = player.getActiveWeaponInstance();
			LOGGER.info("Phantoms: " + player.getName() + " shadow weapon expired; equipped " + (now == null ? "nothing" : now.getTemplate().getName()) + ".");
		}
	}
}
