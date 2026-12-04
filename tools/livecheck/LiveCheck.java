import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Prints Interlude-relevant values from a GameServer.jar by reflection and from its config/data files.
 * Usage: java -cp GameServer.jar:libs/*:. LiveCheck <label> <configDir> <dataDir>
 * Run from the game folder so statBonus.xml can be found.
 */
public class LiveCheck {
  static Class<?> F;
  static Method m(String n, Class<?>... p) { try { return F.getMethod(n, p); } catch (NoSuchMethodException e) { return null; } }
  static Object call(Method mm, Object... a) throws Exception { return mm.invoke(null, a); }

  public static void main(String[] a) throws Exception {
    String label = a[0]; Path cfg = Paths.get(a[1]); Path data = Paths.get(a[2]);
    System.out.println("===== " + label + " =====");
    F = Class.forName("org.l2jmobius.gameserver.mechanics.stats.Formulas");

    // Party bonus.
    Class<?> p = Class.forName("org.l2jmobius.gameserver.entity.groups.Party");
    Field b = p.getDeclaredField("BONUS_EXP_SP"); b.setAccessible(true);
    double[] arr = (double[]) b.get(null); StringBuilder sb = new StringBuilder();
    for (int n = 2; n <= 9; n++) { int i = n - 1; if (i >= arr.length) i = arr.length - 1; sb.append(n).append("=x").append(arr[i]).append(" "); }
    System.out.println("Бонус опыта пати: " + sb.toString().trim());

    // Karma gain: the Mobius caller passes the PK count before the kill.
    Method kg = m("calculateKarmaGain", int.class, boolean.class);
    for (int kill : new int[] {1, 10, 50}) {
      System.out.println("Карма за " + kill + "-е PK (убит игрок): " + call(kg, kill - 1, false) + ", за пета при " + (kill - 1) + " PK: " + call(kg, kill - 1, true));
    }

    // Magic crit.
    try { Field f = F.getField("MAGIC_CRITICAL_DAMAGE_MULTIPLIER"); System.out.println("Маг. крит: x" + f.get(null) + " (PvE и PvP)"); }
    catch (NoSuchFieldException e) { System.out.println("Маг. крит: x3 PvE / x2.5 PvP (константы в старом коде calcMagicDam)"); }

    // Hit chance with equal accuracy and evasion, front, day, same height.
    Method hc = m("calcHitChance", int.class);
    if (hc != null) System.out.println("Шанс попасть: diff=0 спереди " + ((int) call(hc, 0)) / 10.0 + "%, diff=0 сзади " + ((int) call(hc, 10)) / 10.0 + "%, diff=-40 " + ((int) call(hc, -40)) / 10.0 + "% (пол 30%)");
    else System.out.println("Шанс попасть: diff=0 спереди 80.0%, сзади 88.0%, diff=-40 20.0% (старый calcHitMiss: (80+2*diff)*10 * бонус, пол 20%)");

    // Blow chance for Mortal Blow (blowChance 20), DEX bonus 1.3 (assumed dagger DEX), no blow rate buffs.
    Method bc = m("calcBlowChance", double.class, double.class, double.class, boolean.class, boolean.class, boolean.class);
    double dex = 1.3;
    if (bc != null) System.out.printf("Mortal Blow (20, DEX-бонус 1.3): спереди %.1f%%, сбоку %.1f%%, сзади %.1f%%, потолок %s%%%n", call(bc, 20.0, dex, 1.0, false, true, false), call(bc, 20.0, dex, 1.0, false, false, false), call(bc, 20.0, dex, 1.0, true, false, false), F.getField("BLOW_CHANCE_CAP").get(null));
    else System.out.printf("Mortal Blow (20, DEX-бонус 1.3): спереди %.1f%%, сбоку %.1f%%, сзади %.1f%%, потолка нет (старый calcBlowSuccess)%n", 20 * dex, 20 * dex * 1.5, 20 * dex * 2);

    // Shield multipliers.
    Method sm = m("getShieldRateMultiplier", boolean.class, boolean.class);
    if (sm != null) System.out.println("Щит: против лука x" + call(sm, true, false) + ", на крите x" + call(sm, false, true));
    else System.out.println("Щит: против лука x1.3, крит не учитывается (старый calcShldUse)");

    // Debuff: Sleep (activateRate 80, lvlBonusRate 2, MEN), magic level 40 vs target level 40, target MEN 25, M.Atk modifier 1.23 (500 M.Atk with BSS vs 400 M.Def).
    Properties player = ini(cfg.resolve("Player.ini"));
    int min = Integer.parseInt(player.getProperty("MinAbnormalStateSuccessRate").trim());
    int max = Integer.parseInt(player.getProperty("MaxAbnormalStateSuccessRate").trim());
    double mAtkMod = Math.sqrt(500 * 4.0) / 400 * 11;
    Method ds = m("getDebuffStatModifier", Class.forName("org.l2jmobius.gameserver.mechanics.stats.BaseStat"), double.class, boolean.class);
    if (ds != null) {
      Class<?> bs = Class.forName("org.l2jmobius.gameserver.mechanics.stats.BaseStat");
      Field men = bs.getDeclaredField("MENbonus"); men.setAccessible(true);
      Object MEN = Enum.valueOf((Class) bs, "MEN");
      double menBonus = ((double[]) men.get(null))[25];
      double stat = (double) call(ds, MEN, menBonus, true);
      double lvl = (double) call(m("getDebuffLevelModifier", int.class, int.class, int.class), 40, 2, 40);
      double rate = Math.max(min, Math.min(max, 80 * stat * lvl * mAtkMod));
      System.out.printf("Sleep по цели своего уровня, MEN 25, BSS: %.1f%% (statMod %.3f, lvlMod %.3f, mAtkMod %.2f, пределы %d..%d%%)%n", rate, stat, lvl, mAtkMod, min, max);
    } else {
      double base = ((40 - 40 + 3) * 2) + 80 + 30 - 25;
      double rate = Math.max(min, Math.min(max, base * mAtkMod));
      System.out.printf("Sleep по цели своего уровня, MEN 25, BSS: %.1f%% (формула H5 даёт %.1f%%, но потолок %d%%)%n", rate, base * mAtkMod, max);
    }

    // Configs.
    Properties feature = ini(cfg.resolve("Feature.ini")), rates = ini(cfg.resolve("Rates.ini")), oly = ini(cfg.resolve("Olympiad.ini")), siege = ini(cfg.resolve("Siege.ini"));
    System.out.println("Идеальный блок щитом: " + player.getProperty("AltPerfectShieldBlockRate").trim() + "%");
    System.out.println("Клан 6/7/8: " + g(feature, "ClanLevel6Cost") + "/" + g(feature, "ClanLevel7Cost") + "/" + g(feature, "ClanLevel8Cost") + " репутации, " + g(feature, "ClanLevel6Requirement") + "/" + g(feature, "ClanLevel7Requirement") + "/" + g(feature, "ClanLevel8Requirement") + " человек");
    System.out.println("Штраф дропа: адена " + g(rates, "DropAdenaMinLevelDifference") + "-" + g(rates, "DropAdenaMaxLevelDifference") + " уровней, вещи " + g(rates, "DropItemMinLevelDifference") + "-" + g(rates, "DropItemMaxLevelDifference") + " уровней, минимум " + g(rates, "DropItemMinLevelGapChance") + "%");
    System.out.println("Олимпиада: BSS запрещены=" + g(oly, "OlympiadDisableBlessedSpiritShots") + ", очки героя=" + g(oly, "OlympiadHeroPoints"));
    System.out.println("Осада: кланов на сторону " + g(siege, "AttackerMaxClans") + "/" + g(siege, "DefenderMaxClans") + ", респаун атакующих " + g(siege, "AttackerRespawn") + " мс");

    // Enchant data.
    String groups = Files.readString(data.resolve("EnchantItemGroups.xml"));
    String items = Files.readString(data.resolve("EnchantItemData.xml"));
    System.out.println("Заточка, шанс с текущего уровня: воин +3 " + chance(groups, "FIGHTER_WEAPON_GROUP", 3) + "%, +15 " + chance(groups, "FIGHTER_WEAPON_GROUP", 15) + "%, +16 " + chance(groups, "FIGHTER_WEAPON_GROUP", 16) + "%; маг +3 " + chance(groups, "MAGE_WEAPON_GROUP", 3) + "%; броня +3 " + chance(groups, "ARMOR_GROUP", 3) + "%, +5 " + chance(groups, "ARMOR_GROUP", 5) + "%; потолок свитков: " + (items.contains("maxEnchant=\"16\"") ? "+16" : "нет"));
  }

  static String g(Properties p, String k) { String v = p.getProperty(k); return v == null ? "?" : v.trim(); }
  static Properties ini(Path f) throws IOException { Properties p = new Properties(); try (Reader r = Files.newBufferedReader(f)) { p.load(r); } return p; }
  static String chance(String xml, String group, int lvl) {
    Matcher g = Pattern.compile("<enchantRateGroup name=\"" + group + "\">(.*?)</enchantRateGroup>", Pattern.DOTALL).matcher(xml);
    if (!g.find()) return "?";
    Matcher c = Pattern.compile("<current enchant=\"(\\d+)(?:-(\\d+))?\" chance=\"([0-9.]+)\"").matcher(g.group(1));
    while (c.find()) { int lo = Integer.parseInt(c.group(1)); int hi = c.group(2) == null ? lo : Integer.parseInt(c.group(2)); if (lvl >= lo && lvl <= hi) return c.group(3); }
    return "?";
  }
}
