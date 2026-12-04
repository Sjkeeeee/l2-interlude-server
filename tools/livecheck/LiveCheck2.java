import java.lang.reflect.*;

/**
 * PR #2 values (aCis rev 409 formulas and dupe fixes), read by reflection from a GameServer.jar.
 * Old builds do not have the helpers: the old formula values are printed instead (marked "старый код").
 * Usage: java -cp GameServer.jar:libs/*:. LiveCheck2 <label>
 */
public class LiveCheck2 {
  static Method m(String c, String n, Class<?>... p) { try { return Class.forName(c).getMethod(n, p); } catch (Exception e) { return null; } }
  static Field f(String c, String n) { try { return Class.forName(c).getField(n); } catch (Exception e) { return null; } }
  static final String FO = "org.l2jmobius.gameserver.mechanics.stats.Formulas";

  public static void main(String[] a) throws Exception {
    System.out.println("===== " + a[0] + " =====");

    // Physical damage, P.Atk 1000 vs P.Def 500, no shots, no crit stats (CRITICAL_DAMAGE 1, CRITICAL_DAMAGE_ADD 0).
    Method pos = m(FO, "getPhysicalPositionMultiplier", boolean.class, boolean.class, boolean.class);
    Field coef = f(FO, "PHYSICAL_DAMAGE_COEFFICIENT");
    if (pos != null) {
      double c = coef.getDouble(null);
      double b = (double) pos.invoke(null, true, false, false), s = (double) pos.invoke(null, false, false, false), fr = (double) pos.invoke(null, false, true, false);
      double bc = (double) pos.invoke(null, true, false, true), sc = (double) pos.invoke(null, false, false, true);
      System.out.printf("Автоатака 1000/500: сзади %.1f, сбоку %.1f, спереди %.1f; крит сзади %.1f, сбоку %.1f, спереди %.1f%n", c * 1000 * b / 500, c * 1000 * s / 500, c * 1000 * fr / 500, 2 * 1000 * bc * c / 500, 2 * 1000 * sc * c / 500, 2 * 1000 * c / 500);
      System.out.printf("Скилл (P.Atk 1000 + сила 1000)/500: %.1f с любой стороны, крит %.1f%n", c * 2000 / 500, 2 * c * 2000 / 500);
    } else {
      System.out.printf("Автоатака 1000/500: сзади %.1f, сбоку %.1f, спереди %.1f; крит сзади %.1f, сбоку %.1f, спереди %.1f (старый код: 76, позиция 1.2/1.1/1)%n", 76 * 1000 * 1.2 / 500, 76 * 1000 * 1.1 / 500, 76 * 1000.0 / 500, 2 * 76 * 1000 * 1.2 / 500, 2 * 76 * 1000 * 1.1 / 500, 2 * 76 * 1000.0 / 500);
      System.out.printf("Скилл (P.Atk 1000 + сила 1000)/500: сзади %.1f, спереди %.1f, крит сзади %.1f (старый код: позиция и для скиллов)%n", 76 * 2000 * 1.2 / 500, 76 * 2000.0 / 500, 2 * 76 * 2000 * 1.2 / 500);
    }

    // Backstab from the front.
    Field bs = f(FO, "BACKSTAB_FRONT_CHANCE");
    System.out.println("Backstab спереди: " + (bs != null ? bs.getDouble(null) + "%" : "0% (старый код: Backstab.calcSuccess отказывал спереди)"));

    // Cubic debuff M.Atk factor: cubic power 800 vs M.Def 400 / 800.
    Method cm = m(FO, "getCubicMAtkModifier", double.class, boolean.class, double.class);
    if (cm != null) System.out.printf("Кубик, множитель M.Atk (сила 800): M.Def 400 x%.3f, M.Def 800 x%.3f, с BSS хозяина и M.Def 400 x%.3f%n", cm.invoke(null, 800.0, false, 400.0), cm.invoke(null, 800.0, false, 800.0), cm.invoke(null, 800.0, true, 400.0));
    else System.out.println("Кубик, множитель M.Atk: нет (старый код: M.Def цели не влияла, \"TODO: Pending\")");

    // Mana burn crit.
    Method mb = m(FO, "getManaBurnCriticalMultiplier", boolean.class);
    System.out.println("Mana Burn на маг. крите: x" + (mb != null ? mb.invoke(null, true) : "3 (старый код)"));

    // Raid drop penalty, Rates.ini defaults 5-10 levels, minimum 10%.
    Method dl = m("org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate", "getDropLevelDifference", int.class, int.class, boolean.class);
    StringBuilder sb = new StringBuilder();
    for (int gap : new int[] {2, 3, 5, 7, 10}) {
      int diff = dl != null ? (int) dl.invoke(null, 60, 60 + gap, true) : -gap;
      sb.append("+").append(gap).append(" ур.: ").append(String.format("%.0f%%", scale(diff))).append("  ");
    }
    System.out.println("Дроп с РБ, убийца выше на " + sb.toString().trim());

    // Dance slots: 20 buffs and 5 dances, MaxBuffAmount 20, MaxDanceAmount 12.
    Method sl = m("org.l2jmobius.gameserver.entity.actor.holders.creature.EffectList", "isSlotLimitReached", boolean.class, int.class, int.class, int.class, int.class);
    if (sl != null) System.out.println("20 бафов + 5 танцев: новый танец вытесняет? " + sl.invoke(null, true, 20, 5, 20, 12) + ", новый баф вытесняет баф? " + sl.invoke(null, false, 20, 5, 20, 12) + ", 15 бафов + 5 танцев, новый баф: " + sl.invoke(null, false, 15, 5, 20, 12));
    else System.out.println("20 бафов + 5 танцев: новый танец вытесняет? true, новый баф: true, 15 бафов + 5 танцев, новый баф: true (старый код: бафы и танцы в одном лимите 20)");

    // Multisell overflow: ingredient 300000 x amount 7159.
    int count = 300000, amount = 7159;
    Method mo = m("org.l2jmobius.gameserver.network.clientpackets.MultiSellChoose", "isCountOverflow", int.class, int.class);
    System.out.println("Мультиселл 300000 x 7159: int-произведение " + (count * amount) + ", старая проверка (count*amount > Integer.MAX_VALUE) = " + ((count * amount) > Integer.MAX_VALUE) + ", " + (mo != null ? "новая проверка отказывает = " + mo.invoke(null, count, amount) : "новой проверки нет"));

    // NPC buy total: three lines 1.5e9 + 1.5e9 + 1294967396.
    int it = 0; for (int v : new int[] {1500000000, 1500000000, 1294967396}) it += v;
    Method bo = m("org.l2jmobius.gameserver.network.clientpackets.RequestBuyItem", "isTotalOverflow", long.class);
    System.out.println("Покупка у NPC 1.5e9 + 1.5e9 + 1294967396: int-сумма " + it + " адены, " + (bo != null ? "long-сумма отказ = " + bo.invoke(null, 1500000000L + 1500000000L + 1294967396L) : "старый код спишет " + it));

    // Item container: destroy with a negative count, stack overflow.
    Method so = m("org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer", "isStackOverflow", int.class, long.class, long.class);
    System.out.println("Адена 1 999 000 000 + 5 000 000 при MAX_ADENA 2e9: " + (so != null ? "передача отклонена = " + so.invoke(null, 57, 1999000000L, 5000000L) : "старый код: обрезка до 2e9, 4 000 000 потеряно"));
  }

  static double scale(int diff) { // MathUtil.scaleToRange(diff, -10, -5, 10, 100), clamped.
    double d = Math.max(-10, Math.min(-5, diff));
    return 10 + ((d + 10) / 5.0) * 90;
  }
}
