package org.l2jmobius.gameserver.ai;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

public final class RetailGrowTrace {
    public record Window(String name, long start, int x, int y, int z, Player actor) {}
    public static volatile Window window;
    private static final java.util.concurrent.ConcurrentHashMap<Integer,Integer> FOCUS_HITS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final boolean FOCUS_OL = "ol_mahum".equals(System.getProperty("retail.grow.focus"));
    public static int focusHits(int oid) { return FOCUS_HITS.getOrDefault(oid,0); }
    public static int focusTotalHits() { return FOCUS_HITS.values().stream().mapToInt(Integer::intValue).sum(); }

    public static final java.util.List<Integer> COHORT = java.util.Arrays.stream(
        System.getProperty("retail.grow.cohort", "20554,22009,21261").split(","))
        .map(Integer::parseInt).distinct().toList();

    private static boolean tracked(int id) {
        return COHORT.contains(id) || COHORT.contains(21261) && id >= 21262 && id <= 21264;
    }
    public static void record(String event, Creature c, int skill, int displaySkill, int target) {
        Window w = window;
        if (w == null || !(c instanceof Attackable a) || !tracked(a.getId())
            || a.calculateDistance3D(w.x(), w.y(), w.z()) > 1800) return;
        try {
            var region = a.getWorldRegion();
            if (FOCUS_OL && event.equals("HIT") && skill==0 && target==w.actor().getObjectId())
                FOCUS_HITS.merge(a.getObjectId(),1,Integer::sum);
            var players = World.getVisibleObjectsInRange(a, Player.class, 1000);
            Player p = w.actor();
            double dist = a.calculateDistance3D(p);
            boolean los = GeoEngine.getInstance().canSeeTarget(a, p);
            String effects = "";
            for (int id = 4089; id <= 4092; id++)
                if (a.isAffectedBySkill(id)) effects += id + ",";
            System.out.printf(java.util.Locale.ROOT,
                "NAT event=%s ms=%d window=%s npc=%d obj=%d phase=%s near=%d dist=%.1f los=%b region=%b neighbors=%b aggression=%b randomwalk=%b skillsDisabled=%b caster=%b skill=%d display=%d target=%d mp=%.3f hp=%.3f effects=%s%n",
                event, (System.nanoTime() - w.start())/1_000_000, w.name(), a.getId(), a.getObjectId(),
                a.getAI().getIntention(), players.size(), dist, los,
                region != null && region.isAIActive(), region != null && region.areNeighborsActive(),
                a.isAggressive(), a.isRandomWalkingEnabled(), a.isAllSkillsDisabled(), a.isCastingNow(),
                skill, displaySkill, target, a.getCurrentMp(), a.getCurrentHp(), effects);
        } catch (RuntimeException ex) {
            System.out.println("NAT invalid=observer_exception type=" + ex.getClass().getSimpleName());
        }
    }
}
