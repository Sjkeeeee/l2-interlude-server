import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.appearance.PlayerAppearance;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.RecipeManager;

public final class Stage124Util {
    private static final Pattern ACTION = Pattern.compile("action=\"bypass(?: -h)? ([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final int REFLECT_SKILL = 4576;

    public static RetailProfessionNative createActor(PlayerClass cls, String name, int level, int defaultWeaponId) throws Exception {
        var p = Player.create(
            PlayerTemplateData.getInstance().getTemplate(cls),
            "stage124qa",
            name,
            new PlayerAppearance((byte) 0, (byte) 0, (byte) 0, false)
        );
        if (p == null) throw new IllegalStateException("Player.create failed for " + cls);
        p.getStat().setLevel((byte) level);
        p.setExp(ExperienceData.getInstance().getExpForLevel(level));
        p.setCurrentHpMp(p.getMaxHp(), p.getMaxMp());
        p.setCurrentCp(p.getMaxCp());
        var h = new RetailProfessionNative(p);
        h.setScope("STAGE124_" + cls.name());
        p.spawnMe(82698, 148638, -3473); // Giran center
        // Equip strong B-grade gear & default weapon + supplies (owner-approved QA boost)
        equip(p, defaultWeaponId);
        // Strong B-grade armor (Blue Wolf Heavy/Light/Robe or Doom) - generic safe heavy/robe
        if (cls == PlayerClass.WIZARD || cls == PlayerClass.CLERIC || cls == PlayerClass.ORC_SHAMAN) {
            equip(p, 2398); // Blue Wolf Tunic
            equip(p, 2403); // Blue Wolf Stockings
            equip(p, 2416); // Blue Wolf Helmet
            equip(p, 5719); // Blue Wolf Gloves
            equip(p, 5735); // Blue Wolf Boots
        } else {
            equip(p, 358);  // Blue Wolf Breastplate
            equip(p, 2380); // Blue Wolf Gaiters
            equip(p, 2416); // Blue Wolf Helmet
            equip(p, 5718); // Blue Wolf Gloves
            equip(p, 5734); // Blue Wolf Boots
        }
        p.addItem(ItemProcessType.REWARD, 57, 1_000_000, null, false);   // Adena
        p.addItem(ItemProcessType.REWARD, 1465, 5000, null, false);      // Soulshot B
        p.addItem(ItemProcessType.REWARD, 3950, 5000, null, false);      // Blessed Spiritshot B
        p.addItem(ItemProcessType.REWARD, 1463, 2000, null, false);      // Soulshot D (for quest weapons)
        p.addItem(ItemProcessType.REWARD, 1835, 2000, null, false);      // Soulshot NG (for quest weapons)
        p.addItem(ItemProcessType.REWARD, 17, 1000, null, false);        // Wooden Arrows (for Q224)
        p.addItem(ItemProcessType.REWARD, 1458, 200, null, false);       // Crystal D (crafting/summons)
        p.addItem(ItemProcessType.REWARD, 1867, 20, null, false);        // Animal Skin (Q221)
        p.addItem(ItemProcessType.REWARD, 1880, 20, null, false);        // Steel (Q216)
        p.addItem(ItemProcessType.REWARD, 1865, 100, null, false);       // Varnish (Q216)
        applyBuffs(p);
        p.setInvul(true); // Owner-approved QA mode: prevents random social-aggro deaths without altering quest logic
        h.say("ACTOR_READY", "class=" + cls + " id=" + p.getObjectId() + " lv=" + p.getLevel() + " weapon=" + defaultWeaponId);
        return h;
    }

    public static void equip(Player p, int itemId) {
        Item item = p.getInventory().getItemByItemId(itemId);
        if (item == null) {
            item = p.addItem(ItemProcessType.REWARD, itemId, 1, null, false);
        }
        if (item != null && !item.isEquipped()) {
            p.useEquippableItem(item, false);
        }
    }

    public static void applyBuffs(Player p) {
        int[][] buffs = {
            {7029, 4}, // Super Haste lv 4
            {1068, 3}, // Might
            {1040, 3}, // Shield
            {1085, 3}, // Acumen
            {1059, 3}, // Empower
            {1077, 3}, // Focus
            {1242, 3}, // Death Whisper
            {1268, 4}, // Vampiric Rage
            {1204, 2}, // Wind Walk
            {1045, 6}, // Bless the Body
            {1048, 6}, // Bless the Soul
            {1036, 2}, // Magic Barrier
        };
        for (int[] b : buffs) {
            var sk = SkillData.getInstance().getSkill(b[0], b[1]);
            if (sk != null) sk.applyEffects(p, p);
        }
        p.setCurrentHpMp(p.getMaxHp(), p.getMaxMp());
        p.setCurrentCp(p.getMaxCp());
    }

    public static void tele(Player p, int x, int y, int z) throws Exception {
        var g = GeoEngine.getInstance();
        if (g.hasGeo(x, y)) z = g.getNearestZ(GeoEngine.getGeoX(x), GeoEngine.getGeoY(y), z);
        p.getAI().setIntentionIdle();
        p.teleToLocation(x, y, z, false);
        if (p.isTeleporting()) p.onTeleported();
        Thread.sleep(120);
    }

    public static Npc findNpc(RetailProfessionNative h, int npcId) throws Exception {
        return findNpc(h, npcId, Set.of(), Duration.ofSeconds(12));
    }

    public static Npc findNpc(RetailProfessionNative h, int npcId, Set<Integer> excluded, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            // 1. Check nearby visible objects (catches dynamic addSpawn NPCs!)
            var near = World.getVisibleObjectsInRange(h.player(), Npc.class, 4000,
                n -> n.getId() == npcId && n.isSpawned() && !n.isDead() && !excluded.contains(n.getObjectId()));
            if (!near.isEmpty()) {
                near.sort(Comparator.comparingDouble(n -> h.player().calculateDistance3D(n)));
                return near.getFirst();
            }
            // 2. Check SpawnTable
            var spList = h.liveNpcs(List.of(npcId), excluded);
            if (!spList.isEmpty()) {
                return spList.stream().min(Comparator.comparingDouble(n -> h.player().calculateDistance3D(n))).orElse(spList.getFirst());
            }
            // 3. Global World scan for dynamic addSpawn NPCs far away
            for (var obj : World.getVisibleObjects()) {
                if (obj instanceof Npc n && n.getId() == npcId && n.isSpawned() && !n.isDead() && !excluded.contains(n.getObjectId())) {
                    return n;
                }
            }
            Thread.sleep(150);
        }
        throw new IllegalStateException("NPC not found: " + npcId);
    }

    public static Npc findNearestMob(RetailProfessionNative h, List<Integer> mobIds, Set<Integer> excluded) {
        var p = h.player();
        // Check nearby dynamic spawns first
        var near = World.getVisibleObjectsInRange(p, Npc.class, 3500,
            n -> mobIds.contains(n.getId()) && n.isSpawned() && !n.isDead()
                && !excluded.contains(n.getObjectId()) && !n.isAffectedBySkill(REFLECT_SKILL));
        if (!near.isEmpty()) {
            near.sort(Comparator.comparingDouble(p::calculateDistance3D));
            return near.getFirst();
        }
        // Check SpawnTable
        var sp = h.liveNpcs(mobIds, excluded).stream()
            .filter(n -> !n.isAffectedBySkill(REFLECT_SKILL))
            .min(Comparator.comparingDouble(p::calculateDistance3D))
            .orElse(null);
        if (sp != null) return sp;
        // Global scan for dynamically spawned mobs
        Npc best = null;
        double bestDist = Double.MAX_VALUE;
        for (var obj : World.getVisibleObjects()) {
            if (obj instanceof Npc n && mobIds.contains(n.getId()) && n.isSpawned() && !n.isDead()
                && !excluded.contains(n.getObjectId()) && !n.isAffectedBySkill(REFLECT_SKILL)) {
                double d = p.calculateDistance3D(n);
                if (d < bestDist) { bestDist = d; best = n; }
            }
        }
        return best;
    }

    public static Npc talk(RetailProfessionNative h, int npcId, String quest) throws Exception {
        Npc npc = findNpc(h, npcId);
        h.prepareNear(npc, "talk_" + npcId);
        openQuestChat(h, npc, quest);
        return npc;
    }

    public static Npc talk(RetailProfessionNative h, Npc npc, String quest) throws Exception {
        h.prepareNear(npc, "talk_" + npc.getId());
        openQuestChat(h, npc, quest);
        return npc;
    }

    private static void openQuestChat(RetailProfessionNative h, Npc npc, String quest) throws Exception {
        var p = h.player();
        h.waitFor(() -> npc.isSpawned() && npc.canInteract(p), Duration.ofSeconds(8), "interact " + npc.getId());
        p.setTarget(npc);
        String menu = "npc_" + npc.getObjectId() + "_Script";
        // Always use native client Action (onFirstTalk / showChatWindow) so scripted trainers never log missing trainer/*.htm WARNINGs
        h.show(npc);
        if (h.has(menu) || h.has("Script")) {
            h.click(npc, h.has(menu) ? menu : "Script");
            h.waitFor(() -> !h.html().isBlank(), Duration.ofSeconds(5), "quest menu " + npc.getId());
        }
        String select = menu + " " + quest;
        String selectAlt = "Script " + quest;
        if (h.has(select)) {
            h.click(npc, select);
            h.waitFor(() -> !h.html().isBlank(), Duration.ofSeconds(5), "quest page " + npc.getId());
        } else if (h.has(selectAlt)) {
            h.click(npc, selectAlt);
            h.waitFor(() -> !h.html().isBlank(), Duration.ofSeconds(5), "quest page alt " + npc.getId());
        }
        // Some quests open onTalk directly without HTML when returning null, so only warn if completely unexpected
    }

    public static List<String> allActions(String html) {
        var res = new ArrayList<String>();
        var m = ACTION.matcher(html);
        while (m.find()) res.add(m.group(1).trim());
        return res;
    }

    /**
     * Talks to npcId and clicks targetEvent (following intermediate flavor .htm links natively if needed).
     */
    public static Npc talkClick(RetailProfessionNative h, int npcId, String quest, String targetEvent) throws Exception {
        Npc npc = talk(h, npcId, quest);
        clickToEvent(h, npc, quest, targetEvent);
        return npc;
    }

    public static Npc talkClick(RetailProfessionNative h, Npc npc, String quest, String targetEvent) throws Exception {
        talk(h, npc, quest);
        clickToEvent(h, npc, quest, targetEvent);
        return npc;
    }

    public static void clickToEvent(RetailProfessionNative h, Npc npc, String quest, String targetEvent) throws Exception {
        String cmd = "Script " + quest + " " + targetEvent;
        if (h.has(cmd)) {
            h.click(npc, cmd);
            Thread.sleep(80);
            return;
        }
        // Walk up to 6 intermediate links within the same quest to reach targetEvent
        Set<String> visited = new HashSet<>();
        for (int step = 0; step < 6; step++) {
            if (h.has(cmd)) {
                h.click(npc, cmd);
                Thread.sleep(80);
                return;
            }
            var actions = allActions(h.html());
            String next = null;
            for (String a : actions) {
                if (a.startsWith("Script " + quest + " ") && !visited.contains(a)) {
                    next = a;
                    break;
                }
            }
            if (next == null) break;
            visited.add(next);
            h.click(npc, next);
            Thread.sleep(80);
        }
        h.ck(h.has(cmd), "Could not reach event " + targetEvent + " on npc=" + npc.getId()
            + " quest=" + quest + " actions=" + allActions(h.html()) + " html=" + h.text(h.html()).substring(0, Math.min(200, h.text(h.html()).length())));
        h.click(npc, cmd);
        Thread.sleep(80);
    }

    public static void killMob(RetailProfessionNative h, Npc npc, String phase, int defaultWeaponId) throws Exception {
        killMob(h, npc, phase, defaultWeaponId, 0, 0);
    }

    public static void killMob(RetailProfessionNative h, Npc npc, String phase, int defaultWeaponId, int specialWeaponId, int skillId) throws Exception {
        var p = h.player();
        h.ck(npc instanceof Attackable, "not attackable: " + npc.getId());
        applyBuffs(p);
        int wId = specialWeaponId > 0 ? specialWeaponId : defaultWeaponId;
        equip(p, wId);
        h.prepareNear(npc, phase);
        p.setTarget(npc);
        long deadline = System.nanoTime() + 25_000_000_000L;
        int hits = 0;
        while (!npc.isDead() && npc.isSpawned() && System.nanoTime() < deadline) {
            h.ck(!p.isDead(), "player died at " + phase);
            if (p.getCurrentHp() < p.getMaxHp() * 0.6) p.setCurrentHp(p.getMaxHp());
            if (p.getCurrentMp() < p.getMaxMp() * 0.4) p.setCurrentMp(p.getMaxMp());
            double dist = p.calculateDistance3D(npc);
            if (dist > 140) {
                h.prepareNear(npc, phase + "_reclose");
            }
            if (skillId > 0) {
                int lv = Math.max(1, p.getSkillLevel(skillId));
                var sk = SkillData.getInstance().getSkill(skillId, lv);
                h.ck(sk != null, "missing skill " + skillId + " lv=" + lv);
                p.useMagic(sk, true, false);
                hits++;
                Thread.sleep(320);
            } else {
                p.doAttack(npc);
                hits++;
                Thread.sleep(260);
            }
        }
        // Restore default weapon if we equipped a special quest weapon
        if (specialWeaponId > 0 && defaultWeaponId > 0) {
            equip(p, defaultWeaponId);
        }
        h.ck(npc.isDead() || !npc.isSpawned(), "killMob timeout " + phase + " npc=" + npc.getId() + " hp=" + npc.getCurrentHp());
        Thread.sleep(200);
        if (hits % 25 == 0) h.say("KILL_INFO", phase + " hits=" + hits);
    }

    public static void hitOnce(RetailProfessionNative h, Npc npc, String phase, int defaultWeaponId, int specialWeaponId) throws Exception {
        var p = h.player();
        applyBuffs(p);
        equip(p, specialWeaponId > 0 ? specialWeaponId : defaultWeaponId);
        h.prepareNear(npc, phase);
        p.setTarget(npc);
        long deadline = System.nanoTime() + 8_000_000_000L;
        double startHp = npc.getCurrentHp();
        while (npc.isSpawned() && !npc.isDead() && npc.getCurrentHp() == startHp && System.nanoTime() < deadline) {
            p.doAttack(npc);
            Thread.sleep(250);
        }
        if (specialWeaponId > 0) equip(p, defaultWeaponId);
        Thread.sleep(300);
    }

    public static void huntItem(RetailProfessionNative h, int itemId, int targetCount, int defaultWeaponId, int... mobIds) throws Exception {
        huntItemWithSkill(h, itemId, targetCount, defaultWeaponId, 0, mobIds);
    }

    public static void huntItemWithSkill(RetailProfessionNative h, int itemId, int targetCount, int defaultWeaponId, int skillId, int... mobIds) throws Exception {
        List<Integer> list = Arrays.stream(mobIds).boxed().toList();
        int kills = 0;
        while (h.count(itemId) < targetCount && kills < 600) {
            Npc mob = findNearestMob(h, list, Set.of());
            if (mob == null) {
                Thread.sleep(500);
                continue;
            }
            killMob(h, mob, "hunt_" + itemId, defaultWeaponId, 0, skillId);
            kills++;
        }
        h.ck(h.count(itemId) >= targetCount, "huntItem incomplete item=" + itemId + " got=" + h.count(itemId) + " need=" + targetCount + " kills=" + kills);
        h.say("HUNT_DONE", "item=" + itemId + " count=" + h.count(itemId) + " kills=" + kills);
    }

    public static void huntCond(RetailProfessionNative h, String quest, int targetCond, int defaultWeaponId, int... mobIds) throws Exception {
        huntCondWithSkill(h, quest, targetCond, defaultWeaponId, 0, 0, mobIds);
    }

    public static void huntCondWithSkill(RetailProfessionNative h, String quest, int targetCond, int defaultWeaponId, int specialWeaponId, int skillId, int... mobIds) throws Exception {
        List<Integer> list = Arrays.stream(mobIds).boxed().toList();
        int kills = 0;
        while (h.cond(quest) < targetCond && kills < 600) {
            Npc mob = findNearestMob(h, list, Set.of());
            if (mob == null) {
                Thread.sleep(500);
                continue;
            }
            killMob(h, mob, quest + "_c" + targetCond, defaultWeaponId, specialWeaponId, skillId);
            kills++;
        }
        h.ck(h.cond(quest) >= targetCond, "huntCond incomplete quest=" + quest + " cond=" + h.cond(quest) + " need=" + targetCond + " kills=" + kills);
        h.say("COND_DONE", quest + " cond=" + h.cond(quest) + " kills=" + kills);
    }

    public static void learnSkill(Player p, int skillId, int level) {
        var sk = SkillData.getInstance().getSkill(skillId, level);
        if (sk == null) throw new IllegalStateException("Unknown skill " + skillId + " lv=" + level);
        p.addSkill(sk, true);
    }

    public static void craftRecipe(RetailProfessionNative h, int recipeItemId, int recipeListId, int times) throws Exception {
        var p = h.player();
        p.abortAttack();
        p.abortCast();
        p.setTarget(null);
        p.getAI().setAutoAttacking(false);
        p.getAI().clientStopAutoAttack();
        p.getAI().setIntentionIdle();
        org.l2jmobius.gameserver.taskmanagers.AttackStanceTaskManager.getInstance().removeAttackStanceTask(p);
        h.ck(h.useItem(recipeItemId), "Failed to learn recipe item " + recipeItemId);
        Thread.sleep(200);
        var rl = org.l2jmobius.gameserver.data.xml.RecipeData.getInstance().getValidRecipeList(p, recipeListId);
        StringBuilder ing = new StringBuilder();
        if (rl != null) {
            for (var rh : rl.getRecipes()) ing.append(rh.getItemId()).append(":").append(h.count(rh.getItemId())).append("/").append(rh.getQuantity()).append(",");
        }
        h.say("CRAFT_START", "recipeItem=" + recipeItemId + " listId=" + recipeListId + " rl=" + (rl != null) + " inBook=" + (rl != null && p.getDwarvenRecipeBook().contains(rl)) + " inCombat=" + p.isInCombat() + " ing=[" + ing + "]");
        // Wait until not in combat if CRAFTING_IN_COMBAT is false
        long cw = System.nanoTime() + 18_000_000_000L;
        while (p.isInCombat() && System.nanoTime() < cw) { Thread.sleep(250); }
        for (int i = 0; i < times; i++) {
            org.l2jmobius.gameserver.taskmanagers.AttackStanceTaskManager.getInstance().removeAttackStanceTask(p);
            p.setCurrentMp(p.getMaxMp());
            RecipeManager.getInstance().requestMakeItem(p, recipeListId);
            Thread.sleep(300);
        }
    }

    public static void assertMark(RetailProfessionNative h, String quest, int markId) {
        var st = h.player().getQuestState(quest);
        h.ck(st != null && st.isCompleted(), "Quest not completed: " + quest + " state=" + (st == null ? "null" : st.getState()));
        h.ck(h.count(markId) >= 1, "Missing mark " + markId + " for " + quest);
        h.say("STAGE124_MARK_PASS", "quest=" + quest + " mark=" + markId + " class=" + h.player().getPlayerClass());
    }
}
