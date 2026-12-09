# Codex work plan: Lineage II Interlude server (Elmorelab quality)

Read `AGENTS.md` first (rules, build, branches, handoff). Work top-down by priority. One item = one branch `codex/<topic>`, never push to `main`.
Legend: **STATIC** = can be done without a running server/DB (code/data review, Ant build). **LIVE** = needs a running server with MariaDB (and often a client or test bots).
Reference: aCis rev 409 unless noted. Status of earlier checks: `docs/elmorelab-checklist.md`.

Paths below are relative to `L2J_Mobius_CT_0_Interlude/` unless they start with `windows-package/`, `docs/` or `tools/`.
- Phantom code: `java/org/l2jmobius/gameserver/custom/phantom/` (PhantomBrain, PhantomEndgame, PhantomGear, PhantomStores, PhantomClans, PhantomWalker, PhantomWorld, ...), config `dist/game/config/Custom/Phantom.ini`, data `dist/game/data/phantom/` (`routes.tsv`, `spots.tsv`, `zones.tsv`).
- Stage code: `java/org/l2jmobius/gameserver/custom/stage/`, config `dist/game/config/Custom/ServerStage.ini`.

---

## P1. Top priority

### 1. Stage filter: multisell, craft, drop live verification  (LIVE)
- **Goal**: confirm that on stage D (and each later stage) items above the stage grade cannot be bought via multisell, crafted, or dropped/spoiled, for real players and phantoms.
- **Where**: stage hooks in `mechanics/multisell/PreparedListContainer.java`, `network/serverpackets/BuyList.java`, `network/clientpackets/RequestBuyItem.java`, `managers/RecipeManager.java`, `entity/actor/templates/NpcTemplate.java` (drop/spoil), `network/clientpackets/UseItem.java`, `entity/actor/Player.java`.
- **Accept**: on stage D a multisell with C+ products hides/refuses them; a recipe with C+ product is refused; mobs do not drop/spoil C+ items (adena and NG/D still drop); after `//stage next` the C items appear. No SEVERE in logs.
- **Test**: boot with `StartStage = D`, GM char, check 2-3 multisells, 2-3 recipes, kill 50+ mobs with C-grade entries in their drop list; repeat on stage C.

- **Grok live check (Dec 9, headless harness script, no client)**: PASSED on the server. Stage D: multisells 300974001 / 306893002 / 507 (all C) show 0 entries, 1001 shows only its 25 D entries; recipe 21 (mk_soulshot_c) refused; mob 21195 over 20000 rolls: 0 C+ drops, 0 C+ spoil. Stage C: all C multisell entries shown, recipe allowed, 32 C+ drops and 2 C+ spoil. **Fixed**: `ServerStage.itemGrade` used `ConcurrentHashMap.computeIfAbsent` and called itself for recipe items, which threw `IllegalStateException: Recursive update` inside the drop filter (mob death could fail). Still open: the spoil list of a real kill (sweep window) was not observed in the harness; check it with a GM spoiler.
### 2. Quest item drop scaling decision  (STATIC, small)
- **Goal**: decide and document whether quest item drops (`Rates.ini` `QuestItemDropAmountMultiplier`, quest reward item rates) must stay x1 in the x3/x7 presets. Current state: quest item drop amount stays 1 in all presets because `Quest.giveItems` also multiplies one-off quest items.
- **Where**: `dist/game/config/Rates.ini`, `dist/game/config/presets/x3|x7`, quest reward code in `java/org/l2jmobius/gameserver/mechanics/script/Quest.java` and `config/RatesConfig.java`.
- **Accept**: a written decision with source (aCis handling of quest drops vs rates) in `docs/` or in `HANDOFF.md`; if a safe split is possible (drop-chance quest items scale, one-off reward items do not), implement it behind config with default = current behaviour.
- **Test**: Ant build; static check of 3-5 quests (e.g. Q401, Q225) for both paths.

### 3. Phantom siege effectiveness  (LIVE)
- **Goal**: levelled phantom clans should be able to break castle doors and engrave the Seal of Ruler, not just die to guards. In the step-5 test level-35 phantoms died to Oren guards at the gate, no door was broken.
- **Where**: `PhantomEndgame.java` (siege task), `PhantomGear.java` (gear per level band, `Phantom.ini` `Gear.*`), buff logic in the raid/siege gather phase, `PhantomClans.java`.
- **Accept**: with phantoms of a realistic siege level (e.g. 60-76 on stage B/A) an attacking phantom clan breaks the outer gate and the leader engraves within the 2 h siege in at least one test run; phantoms use siege-useful skills (stun/root on defenders), buffs from their own buffers/prophets, and focus doors/leader targets. No change to retail door HP.
- **Test**: `//startsiege <castle>` with phantom clans registered (`//phantom_event siege`), log door HP over time and engrave events.

### 4. Phantom raid buffs and raid success  (LIVE)
- **Goal**: unbuffed D-grade phantom parties wiped on retail raids (1-11% boss damage). Improve buffs (prophet/elder/overlord buffs, dances/songs), consumables (potions, shots) and party composition so raids of the right level are winnable without cheating stats.
- **Where**: `PhantomEndgame.java` raid task (gather/buff up to 45 s), `PhantomGear.java`, `Phantom.ini` endgame section (`RaidLevelBelow/Above`, `RaidParties`).
- **Accept**: 2-party phantom groups of allowed level kill 3+ different retail raid bosses without GM help; buffs are real skills cast by phantom buffers; no stat multipliers.
- **Test**: `//phantom_event raid [npcId]`, log boss HP and party deaths.

### 5. Epic participation of phantoms  (LIVE)
- **Goal**: check phantoms on epics in `EpicBosses` (Queen Ant 29001, Core 29006, Orfen 29014, Zaken 29022) and decide on Antharas/Baium/Valakas (not in list by default).
- **Where**: `PhantomEndgame.java`, `dist/game/data/scripts/ai/bosses/*`, `Phantom.ini` `EpicBosses`, `ServerStage.ini` `BossStages` (epics sleep until their stage).
- **Accept**: phantom parties respect stage seal (never go to sleeping epics), enter lairs correctly, fight and retreat; report for each epic.
- **Test**: set stage with `//stage`, `//phantom_event raid 29001` etc.

---

## P2. Endgame and content verification

### 6. Olympiad with noble phantoms  (LIVE)
- **Goal**: phantom nobles register and fight in the Olympiad; verify points and classed/non-classed matches.
- **Where**: `PhantomEndgame.java` olympiad task, `dist/game/config/Olympiad.ini`, olympiad manager code in `java/.../model/olympiad/`.
- **Accept**: two noble phantoms (or phantom vs player) complete a match; points change as retail (min 1 point per fight); no exceptions.
- **Test**: lower `OlympiadNonClassedParticipants` temporarily to 2 on the test DB only; `//phantom_event oly`.

### 7. Sieg-able clan halls live run  (LIVE)
- **Goal**: run sieges of Fortress of Resistance, Devastated Castle, Bandit Stronghold, Wild Beast Reserve, Fortress of the Dead, Rainbow Springs (code present, not run live).
- **Where**: `dist/game/data/scripts/conquerablehalls/*`.
- **Accept**: each hall siege starts on schedule/GM command, flags/messengers work, winner clan gets the hall, as aCis. Fix only with aCis source.
- **Test**: GM commands / shorten schedule on test DB; later with phantom clans.

### 8. Frintezza, Sailren, Van Halter real-spawn checks  (LIVE)
- **Goal**: verify real spawn/entry, phases, minions, drops and respawn timers of Frintezza (29045-29047), Sailren, Van Halter (not run live yet; code compared to aCis).
- **Where**: `dist/game/data/scripts/ai/bosses/Frintezza`, `Sailren`, raid boss scripts, `GrandBoss.ini`, `ServerStage.ini` `BossStages` (S: 29045-29047).
- **Accept**: entry with required items, all phases, death -> respawn time saved in DB inside the retail window, drops listed and compared to aCis.
- **Test**: stage S, party of GM/test chars.

### 9. Baium and Valakas drop verification  (STATIC + LIVE)
- **Goal**: compare Baium (29020) and Valakas (29068) drop/spoil tables with aCis and retail lists (Baium ring/jewels, Valakas jewelry).
- **Where**: `dist/game/data/stats/npcs/` (npc XML for 29020, 29068), drop logic `NpcTemplate.java`.
- **Accept**: table of differences with sources; fix only confirmed retail values (retail single-roll group logic from PR #22).
- **Test**: static diff; optional live kill by a party of proper level (deep-blue rule reduces drops for over-levelled killers).

- **Grok live check (Dec 9)**: drop groups load (Baium 29020: 4, Valakas 29028: 36). Killed both at stage S through `doDie` with a test player: items dropped on the ground (Baium: Ring of Baium 6658 in one run, books/life stones; Valakas: adena, A/S weapons and jewels). ~6 s after death (the kill event is delayed 2.5 s) `grandboss_data` has status=3 and a respawn_time in the future for both. Note: the dormant Valakas is invulnerable until its script wakes it; the harness cleared invul. Still open: compare the lists with aCis/retail (goal above).
### 10. Teleporter mercenary tickets and outer gate upgrade prices: research  (STATIC)
- **Goal**: find reliable retail values. Open: Mobius 3/4/5M vs aCis 300/400/500k for outer door upgrade; teleporter mercenary ticket prices/limits.
- **Where**: castle chamberlain scripts/html, `dist/game/data/` castle data, multisells.
- **Accept**: a short research note with sources; change only if a reliable retail source is found, otherwise leave and mark open.

### 11. Clan hall function fees  (STATIC)
- **Goal**: compare function fee levels (HP/MP regen, EXP restore, teleport, support/buff) between Mobius (classic L2J table) and aCis deco table; decide retail values.
- **Where**: clan hall function code (`ClanHall`/`ResidenceFunction`), clan hall data XML, chamberlain html.
- **Accept**: comparison table; change only with source.

---

## P3. Security and launch (roadmap step 7)

### 12. Anti-dupe / exploit audit  (STATIC + optional LIVE)
- **Goal**: audit item duplication and exploit paths: multisell (negative counts, product/ingredient swap), warehouse/freight deposit-withdraw races, enchant (scroll reuse, double enchant), trade/private store packets (count overflow, price < 0, same item twice), item ownership checks (object id belongs to player, pet inventory), mail/freight, crystallize.
- **Where**: `network/clientpackets/Request*` (Trade*, WareHouse*, Enchant*, MultiSell*, PrivateStore*), `entity/itemcontainer/*`, `mechanics/multisell/*`.
- **Accept**: checklist of every path with verdict (safe / fixed / open) and a proof (code lines or live repro). Fixes must not change retail behaviour for honest players. Earlier PRs already fixed some dupes: do not revert them.
- **Test**: code review first; live with test client `tools/testclient` if available.

### 13. Anti-bot basics  (STATIC + LIVE)
- **Goal**: basic protection against third-party bots (L2Walker and similar) and multi-boxing, using what Mobius already has: `config/Custom/WalkerBotProtection.ini` (`L2WalkerProtection = False`), `config/Custom/Captcha.ini` (`EnableCaptcha = False`), `DualboxCheck.ini`.
- **Where**: those configs and their handlers in `java/` and scripts.
- **Accept**: a recommendation with defaults that do not annoy real players; keep them OFF by default unless the owner decides; document how to enable in `windows-package/README_RU.txt` (Russian, short).

### 14. Registration website  (STATIC + LIVE for DB)
- **Goal**: a simple registration page in a new folder `web/` where players create an account for the login server.
- **Where**: new `web/` (PHP with PDO/mysqli, or static HTML + tiny backend). DB table `accounts` (`dist/db_installer/sql/login/accounts.sql`): `login` varchar(45), `password` varchar(45).
- **Password format**: the login server checks `Base64(SHA-1(UTF-8 password))` (`LoginController.retriveAccountInfo`, `MessageDigest.getInstance("SHA")`). The site must store exactly this. No stronger hash unless the login server is changed too.
- **Accept**: login 3-14 chars `[A-Za-z0-9]`, password rules, duplicate login refused, prepared statements, CSRF token, simple rate limit, no DB credentials in git (config sample only), `web/README.md` with setup (Russian short).
- **Test**: register an account, log in with the game client.

### 15. `apply_preset.bat` test on Windows  (LIVE on Windows)
- **Goal**: verify `windows-package/apply_preset.bat` (and `.ps1`) for x1/x3/x7 on a real Windows install: only `Rates.ini` keys change, comments stay, `config/presets/active.txt` updated, stage caps untouched, boot log prints `Rates: EXP x.. SP x.. drop chance x..`.
- **Accept**: before/after diff of `Rates.ini` for each preset; report. Do not test on Linux-only and call it done for Windows.

### 16. `log.cfg` ClassNotFound warning when GUI is off  (STATIC + boot)
- **Goal**: remove the ClassNotFound / handler warning from `dist/game/log.cfg` (and login `log.cfg`) that appears when the GUI console is disabled.
- **Accept**: clean boot log without that warning; file logging (`log/java0.log`) still works.

---

## P4. Stability, low priority, future

### 17. Load test follow-up: 1000 phantoms, several hours  (LIVE, long)
- **Goal**: review results of the 4 h / 1000 phantom soak (step 6), fix memory leaks, stuck growth, thread issues, check crash auto-restart and DB backups from step 6A.
- **Accept**: report of heap/CPU over time; fixes with before/after numbers.

### 18. Phantom routes through closed stage zones  (STATIC + LIVE)
- **Goal**: `routes.tsv` walking routes can pass through zones closed by the current stage (only destinations are checked). Make the walker avoid closed stage zones.
- **Where**: `PhantomWalker.java`, `PhantomWorld.java`, `entity/zone/type/StageZone.java`, `dist/game/data/phantom/routes.tsv`.
- **Accept**: on stage D no phantom walks inside a zone closed until C+.

### 19. Stuck-log and geodata fixes  (LIVE)
- **Goal**: review `game/log/phantom_stuck.log` after long runs, fix geodata-related stuck spots or route entries.
- **Accept**: list of bad spots with fix or workaround.

### 20. Manor live run and crop selling  (LIVE)
- **Goal**: full manor day with a castle owner: seed sale, sow, harvest, sell crops to Manor Manager.
- **Accept**: money flow matches retail; report.

### 21. Quest bot failures that are not server bugs  (LOW, tools)
- **Goal**: T-19 quest bot failed on 214, 216, 220, 221, 223, 225, 227, 230, 231, 403, 417 and sagas 81, 95 because of harness limits (kill caps, dialog order, summon duels), not server bugs. Optionally improve `tools/questbot` to pass them. No server code changes expected.

### 22. Grok chat for phantoms: live test  (LIVE, needs key)
- **Goal**: when the owner provides an xAI API key (kept only in the local runtime config, never in git), test live replies for whispers/mentions/party invites, rate limits and fallback to templates.
- **Where**: `custom/phantom/chat/`, `Phantom.ini` `ChatBrain`, `GrokApiKey`; test `tools/phantomtest/GrokBrainTest.java`.

### 23. Phantoms roadmap phase 3 leftovers  (LIVE)
- **Goal**: Seven Signs participation, TvT (custom, not handled), phantom olympiad nobles, phantoms buying/selling with live players at scale.

### 24. Windows package refresh and final checklist  (STATIC + Windows)
- **Goal**: keep `windows-package/` in sync with main, update `VERSIONS.txt` and `README_RU.txt`, final secrets scan.

### 25. Unity client research document  (STATIC, last)
- **Goal**: research only, no code: open-source Unity clients for L2J (protocol 746), asset pipeline from the Interlude client, network/protocol support, licences. Write `docs/unity-client-research.md` with options and a recommended path.

---

## Independence map (to avoid conflicts)
- Stages: 1, 18. Rates: 2. Phantoms endgame: 3, 4, 5, 6, 23 (same files: split by method, or do in sequence). Sieges/castles: 7, 10. Clan halls: 7, 11. Bosses: 8, 9. Security: 12, 13. Web: 14 (new folder). Windows package: 15, 16, 24.
