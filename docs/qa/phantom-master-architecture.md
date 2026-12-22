# Phantom Players — Master Architecture (Phases 1–5)

A production-ready, human-like Phantom Players AI subsystem for **L2J Mobius CT_0 Interlude (Java 27)** engineered to sustain **100–500 simultaneous phantoms** at **< 1% of one CPU core** while preserving strict x1 retail Interlude authenticity and `StartStage = D` progression rules.

**Codebase footprint:** **20,446 LOC** across **58 Java files** under `org.l2jmobius.gameserver.custom.phantom`.

---

## 1. Five-Phase Architecture Overview

| Phase | Core Capabilities | Key Packages / Classes |
|---|---|---|
| **Phase 1 — Human-like Behavior** | Deterministic personas (`SOLO_GRINDER`, `PARTY_SOCIAL`, `TRADER_CRAFTER`, `CASUAL_EXPLORER`, `PVP_HUNTER`), 24h diurnal online wave, town NPC errands & AFK pauses, live-player social reactions, ranged kiting, gear variance, typing-speed chat delays. | `PhantomPersona`, `PhantomBrain`, `PhantomGear`, `chat/*` |
| **Phase 2 — Proximity LOD & 31-Class Combat** | Dynamic proximity LOD (`MICRO <= 3000` / `MESO <= 9000` / `MACRO`) + modular Strategy–Trigger–Action `PhantomCombatEngine` covering all **31 Interlude class profiles** (89/89 `PlayerClass`, 285 verified XML skill IDs). | `PhantomLodManager`, `combat/*`, `combat/profiles/*` |
| **Phase 3 — Social, CPs, Crests & TuringGuard** | Per-pair relationship memory (`ENEMY..ALLY`, 5 recent events + gear inspection for `GrokBrain`/`TemplateBrain`), delayed reactions to live `/trade`/`/duel`/party/clan/friend invites, Constant Parties (4–9 with Main Assist), 16×12 BMP clan crests, geodata-safe path curvature, `PhantomTuringGuard`. | `social/PhantomRelationshipMemory`, `social/PhantomInteractionHandler`, `social/PhantomConstantPartyManager`, `visual/PhantomCrestFactory`, `visual/PhantomPathHumanizer`, `PhantomTuringGuard` |
| **Phase 4 — Economy, Politics & Endgame** | Dynamic EWMA + median-clamped market pricing, Dwarven `MANUFACTURE` craft shops, organic phantom-vs-phantom clan rivalries & wars (never auto-warring live clans), siege tactical roles, class-aware Olympiad tactics, Seven Signs & Manor participation. | `economy/PhantomMarketPricing`, `economy/PhantomCraftShopManager`, `endgame/PhantomPoliticsEngine`, `endgame/PhantomSiegeTactics`, `endgame/PhantomOlympiadTactics`, `endgame/PhantomSevenSignsManor` |
| **Phase 5 — Living World, Persistence & GM Inspector** | Stage-aware town class-transfer ceremonies at `VillageMaster`, Constant-Party 4-state Raid Boss coordinator, living-world micro-event director (town gate duels, prime-time plaza gatherings, rival spot skirmishes, world pulse), crash-safe atomic JSON memory persistence, GM live HTML dashboards. | `world/PhantomProgressionEngine`, `world/PhantomRaidBossCoordinator`, `world/PhantomEventDirector`, `social/PhantomMemoryPersistence`, `PhantomInspector` |

---

## 2. Configuration Reference (`config/Custom/Phantom.ini`)

All production defaults keep phantoms disabled until explicitly opted in:
- **Core:** `Enabled = False`, `AutoSpawnCount = 0`, `MaxCount = 500`, `ChatBrain = template`, `GrokApiKey =` (empty)
- **Human-like AI & LOD:** `DiurnalEnabled = True`, `LodEnabled = True`, `LodMicroRadius = 3000`, `LodMesoRadius = 9000`
- **Social & TuringGuard:** `RelationshipEnabled = True`, `InteractionsEnabled = True`, `CpEnabled = True`, `ClanCrestEnabled = True`, `PathHumanizerEnabled = True`, `TuringGuardEnabled = True`
- **Economy & Endgame:** `DynamicEconomyEnabled = True`, `CraftShopEnabled = True`, `PoliticsEnabled = True`, `PoliticsAllowWarOnLiveClans = False`, `SevenSignsEnabled = True`, `ManorEnabled = True`
- **Living World & Persistence:** `ProgressionCeremonyEnabled = True`, `RaidCoordinatorEnabled = True`, `EventDirectorEnabled = True`, `MemoryPersistenceEnabled = True`, `MemoryPersistenceFile = data/phantom/state/phantom_memory.json`, `MemoryPersistenceFlushSec = 180`

---

## 3. GM Commands Reference

| Command | Description |
|---|---|
| `//phantom telemetry` (or `//phantom_telemetry`) | Opens live `NpcHtmlMessage` telemetry dashboard (online count, CPU %, LOD tiers, TuringGuard score, personas, CPs, politics, economy, 7S/Manor, RB raids, progression ceremonies, events, persistence). |
| `//phantom inspect <name>` (or `//phantom_inspect <name>`) | Opens per-phantom `NpcHtmlMessage` inspector (persona, LOD tier, combat strategy profile, CP role, clan & crest, top relationships, combat stats & vitals). |
| `//phantom_spawn [count] [level] [town]` | Spawns phantoms (stored first, then Lv 1 race-village newbies; or test characters at a given level/town). |
| `//phantom_despawn [count|all]` | Takes phantoms offline while keeping them stored in DB. |
| `//phantom_info [name]` | Prints full system summary or single-phantom line to GM chat. |
| `//phantom_goto <name>` | Teleports GM to the specified phantom. |
| `//phantom_reload` | Hot-reloads `Phantom.ini`, chat templates, economy, spots, and world cache. |
| `//phantom_event <raid|market|siege|oly|store|clans|status>` | Triggers or inspects endgame subsystems on demand. |
| `//phantom_purge` | Despawns and permanently deletes all phantom characters and clans. |

---

## 4. How to Enable for Solo ZBT / Production

1. **Solo ZBT (local testing, 35–100 phantoms):**
   - In `dist/game/config/Custom/Phantom.ini`, set `Enabled = True` and `AutoSpawnCount = 60` (or `100`).
   - Optionally set `ChatBrain = grok` and supply `GrokApiKey` locally (never commit keys).
   - Start LoginServer and GameServer; inspect live behavior with `//phantom telemetry` and `//phantom inspect <name>`.
2. **Production Live Server (150–400 phantoms):**
   - Keep `PoliticsAllowWarOnLiveClans = False` and `LodEnabled = True`.
   - Set `Enabled = True`, `AutoSpawnCount = 250` (scaled naturally by `DiurnalEnabled = True` across 24h), and `MemoryPersistenceEnabled = True` so phantom relationships and clan rivalries survive restarts.

## Phase 6 — Cognitive & Tactical Intelligence (Added 2026-12-22)
- **`custom/phantom/ai/`**:
  - `PhantomUtilityPlanner`: 7-goal Utility AI planner with hysteresis, commitment window, urgent restock/upgrade pre-emption, and Russian situation summaries.
  - `PhantomThreatAssessor`: Tactical PvP power-ratio & ally-aware threat evaluator (`ENGAGE`, `KITE_ENGAGE`, `CALL_BACKUP`, `DISENGAGE_RETREAT`).
  - `PhantomSpotIntelligence`: Exponentially decaying PK danger heatmap, crowding avoidance, and organic spot migration.
  - `PhantomTacticalBrain`: PvP role focus (`HEALER > NUKER_ARCHER > BARD_BUFFER > MELEE_DD > TANK`, UD penalty, execute bonus) & cast interruption.
  - `PhantomSupplyManager`: Stage-aware Soulshots / Blessed Spiritshots / Arrows / Potions / SoE with real `addAutoSoulShot` + `rechargeShots`.
- **`custom/phantom/chat/PhantomConversationMemory`**: Bounded 6-turn rolling dialogue memory (30-min TTL, 2048-pair cap) enriching `GrokBrain` & `TemplateBrain`.
- **`custom/phantom/world/PhantomWorldPopulator`**: `PopulationPreset = stage_living` multi-tier living world seeding (~25% town traders & Dwarf crafters, ~45% mid-tier CPs, ~30% starter villages) strictly respecting `StartStage` level cap.
- See `docs/qa/phantom-phase6-cognitive-ai.md` for full Phase 6 test & 60-bot `stage_living` soak results.


## Phase 7 — Action-Driven Chat, Live `/trade` Negotiation & 3D Spatial Choreography (Added 2026-12-22)
- **`custom/phantom/chat/PhantomChatActionBridge`**: Natural Russian/English intent detector (`BUFF`, `HEAL_RES`, `PARTY`, `DUEL`, `FOLLOW`, `GEAR_STATUS`) + `GrokBrain` `[ACTION:...]` tag parser/stripper executing real delayed (1.2–3.5s) in-world actions.
- **`custom/phantom/economy/PhantomTradeNegotiator`**: Safe, anti-exploit live `/trade` negotiator hooked into `AddTradeItem` / `TradeDone` (guarded by `PhantomConfig.ENABLED && PhantomManager.isPhantom(partner)`), pricing via `PhantomMarketPricing` + `ItemTemplate.getReferencePrice()`, never minting adena, capped by `phantom.getAdena()` and `TradeNegotiatorMaxAdenaPerDeal`, with 30s per-player cooldown.
- **`custom/phantom/visual/PhantomSpatialChoreography`**: Anti-stacking town shop placement (`>= 75` units clearance + facing plaza center), role-aware CP formation geometry (`TANK` front, `MELEE_DD` flanks, `RANGED_DD` mid-rear, `HEALER_BARD` safe rear), and `MICRO`-LOD idle micro-turns.
- See `docs/qa/phantom-phase7-action-trade-3d.md` for full Phase 7 test (276/276 PASS) & 60-bot `stage_living` soak results.

## Phase 8 — Self-Learning Adaptive AI, Interlude D–S World Atlas & 7 Epic Boss Tactics (Added 2026-12-22)
- **`custom/phantom/ai/PhantomLearningEngine`**: Online self-learning from mistakes & combat/economic outcomes: Q-learning combat rule priority deltas (`[-25..+25]` in `PhantomCombatEngine`), adaptive survival thresholds on death/victory (`PhantomThreatAssessor` & `PhantomBrain`), UCB1 spot bandit (`PhantomSpotIntelligence`), market margin bias learning (`PhantomMarketPricing`), and stuck/oscillation navigation avoidance zones (`PhantomPathHumanizer`).
- **`custom/phantom/social/PhantomMemoryPersistence` (Schema v2)**: Backward-compatible atomic JSON persistence of all learned Q-weights, survival profiles, UCB1 spot stats, market biases, and avoidance zones across server restarts.
- **`custom/phantom/world/PhantomInterludeAtlas`**: Full structured Interlude atlas covering all 14 hubs (9 major towns + 5 starter villages with GK/WH/BS/Plaza/Gate coordinates) and 54 lv 1–80 hunting spots across stages `D/C/B/A/S` with strict `StartStage` filtering.
- **`custom/phantom/endgame/PhantomEpicTactics`**: Dedicated tactical profiles for all 7 iconic Interlude Epic Bosses (Queen Ant, Core, Orfen, Zaken, Baium, Antharas, Valakas) wired into `PhantomRaidBossCoordinator` and `PhantomCombatEngine`.
- **GM Dashboard**: `//phantom learning` / `//phantom_learning` (`PhantomInspector.buildLearningHtml()`).
- See `docs/qa/phantom-phase8-self-learning.md` for full Phase 8 test (345/345 PASS) & Boot A / Boot B / Boot B2 v2-persistence verification results.

## Phase 9 — Destroyer/Warlord Catacomb AoE Train Farming & Dynamic Role-Based LFP Recruitment (Added 2026-12-22)
- **`custom/phantom/combat/PhantomTrainFarmer`**: Full 5-state Destroyer/Titan & Warlord/Dreadnought AoE train («парики») cycle (`PULLING → CORNERING → LIMIT_PREP → AOE_BURN → LOOT_REST`) with anti-KS guard, party healer `shouldHoldHealForLimitPrep` coordination (holds heals above 16% HP so Destroyer `Frenzy`/`Zealot`/`Guts` limits aren't sabotaged), and adaptive pull-size + limit-threshold learning via `PhantomLearningEngine`.
- **`custom/phantom/social/PhantomPartyRecruiter`**: Dynamic role-based ad-hoc party recruitment from scratch for World Raid Bosses and Catacomb AoE trains with authentic RU/EN missing-role shouts, live player `+` / `+биш` / `inv` chat intake (`<= 19` level gap + real `Party` invites), staggered solo phantom joins, and direct handoff to `PhantomRaidBossCoordinator.launchAdHocExpedition` / `PhantomTrainFarmer`.
- See `docs/qa/phantom-phase9-trains-lfp.md` for full Phase 9 test (376/376 PASS) & Boot A / Boot B soak results.

## Phase 10 — Full Audit Remediation & x1 Authenticity Hardening (Added 2026-12-22)
- **31/31 Class-Accurate Interlude Weapons & Shields (`PhantomGear.kind(PlayerClass)` + `Phantom.ini`):** Split generic `FIGHTER` sword-only kit into 9 XML-verified weapon kinds (`DUAL`, `POLE`, `FIST`, `BLUNT`, `TANK_SHIELD`, `DAGGER`, `ARCHER`, `MYSTIC`, `FIGHTER`) across NG–S grades so BD/Gladiator (`DUAL`), WL/Destroyer (`POLE`), Tyrant (`DUALFIST`), Spoiler/Crafter (`BLUNT`), and Tanks (`SWORD + SHIELD`) satisfy all server skill `<using kind="..."/>` checks.
- **Negation-, Question-, Compound-, and Specific-Buff-Aware Chat (`PhantomChatActionBridge` + `PhantomChatRouter`):** Blocks negated directives (`"Не хиль, я под френзи"`, `"Не бафай, слотов нет"`, `"Стой, не иди за мной"`, `"Не бери в пати"`), avoids misfiring on existence questions (`"Хил есть в пати?"`), routes `+ биш 52` to `PhantomPartyRecruiter`, prioritizes explicit actions in compound messages (`"Куда идёшь? Кинь ВВ"` -> Wind Walk `1204`), resolves 16 specific Interlude buffs, and bypasses chat cooldown on urgent cancellations.
- **Planner/Brain Status Sync, No Cheat Teleports, Solo Spoiler `Sweeper`, & Honest RB Attribution:** Synced `PhantomUtilityPlanner` goals with `PhantomBrain` and actual physical state reporting (`describeActualActivityRu`), removed cheat blink-teleports to party leaders and direct-to-RB, guaranteed `Sweeper` (42) in solo `FARM` before `releaseTarget()`, and added `DisperseReason.BOSS_STOLEN_OR_UNAVAILABLE` so unengaged RB disappearances never award `BOSS_KILLED`.
- **x1 Economy & Self-Learning Integrity:** Order-invariant 3-bucket `PriceTracker` (`BUY`/`SELL`/`EXECUTED_DEAL`), `StrictX1Economy = True` (`BootstrapAdenaPerLevel = 250`, no free shot/gear/enchant minting), Discounted UCB (`gamma = 0.96`) with crowding penalty & `onStageChanged` decay, Destroyer `LIMIT_PREP` death-threshold protection, and split `titan.zealot`/`titan.frenzy`/`titan.guts` rules.
- See `docs/qa/phantom-phase10-audit-remediation.md` for full Phase 10 test (446/446 PASS) & Boot A / Boot B soak results.

## Phase 11 — Self-Learning Truthfulness, Recruiter/Train Fixes & Default-ON Phantoms (Added 2026-12-22)
- **Recruiter & Mixed-Party Safety (`PhantomPartyRecruiter`, `PhantomRaidBossCoordinator`):** Hardened `parseApplyIntent` against negations (`"не инвайт"`), other PLs' LFM shouts (`"+танк +биш на РБ 60+"`), bare `"го"`, and spaces after `+` (`"+ биш 52"` -> `HEALER`). Replaced immediate join on chat match with `PendingLiveInvite` (20s TTL) confirmed only from real `Party.containsPlayer`. Enforced `canAiCommandPlayer` / `PhantomManager.isPhantom` guards so AI coordinators never command live players.
- **Truthful Train & Spot Self-Learning (`PhantomTrainFarmer`, `PhantomBrain`, `PhantomLearningEngine`):** Confirmed `mob.isDead()` kill tracking (timeout with 0 kills = `ABORTED`, never grows pull size); real measured per-spot `xpPerMin` and `netAdenaPerMin` replacing synthetic level formulas; single canonical death recording for `DESTROYER`/`WARLORD` without `FIGHTER` pollution or double-counting; strict `<= 30% HP` Interlude limit-prep cap and `Frenzy`/`Guts` (`PINCH`) mutual exclusion with `Zealot` (`PD_UP_SPECIAL`) stacking.
- **Runtime Economy Feedback & Default-ON Ship Config:** Wired `recordExecutedDeal` and `recordStoreOutcome` into `PhantomTradeNegotiator`, `TradeList.privateStoreBuy`/`privateStoreSell`, and `PhantomStores.close`. Enabled phantoms by default in `Phantom.ini` (`Enabled = True`, `AutoSpawnCount = 60`, `PopulationPreset = stage_living`, `StrictX1Economy = True`).
- See `docs/qa/phantom-phase11-learning-truth.md` for full Phase 11 test (474/474 PASS) & Default-ON 125s live soak results.

## Phase 12 — Psychology, Attention, Fatigue, Individual Traits & Emotional State (Added 2026-12-22)
- **Core Engine (`custom/phantom/ai/PhantomPsychologyEngine`):** Deterministic per-phantom traits (`patience`, `greed`, `caution`, `riskAppetite`, `baselineConfidence`, `SetbackCopingStyle`) and dynamic cognitive state (`fatigue`, `focus`, `confidence`, `EmotionalState`: `CALM`/`FOCUSED`/`EUPHORIC`/`TENSE`/`FRUSTRATED`/`TIRED`). Strictly forbids random RNG heal-skip coin flips: critical survival/emergency responses bypass fatigue delay completely.
- **Gameplay & Social Wiring:**
  - `PhantomBrain`: fatigue growth/recovery, load-aware reaction cadence, bounded situational kite perception drift (GeoEngine validated), caution/greed rest offsets, fatigue town breaks, and non-toxic KS yielding.
  - `PhantomTrainFarmer` & `PhantomPartyRecruiter`: individual pull-size modulation and three distinct Destroyer/Warlord setback responses after 2+ deaths/aborts (`REDUCE_PULL`, `SWITCH_SPOT`, `SEEK_HEALER` -> `openHealerSupportSession`).
  - `PhantomTradeNegotiator`, `PhantomMarketPricing`, `PhantomStores`, `PhantomChat`: greed/patience trade & store pricing/hold modulation and subtle non-toxic emotional chat tone.
- **Persistence & Inspection:** `PhantomMemoryPersistence` bumped to Schema v3 (100% backward-compatible with v1/v2 snapshots, offline fatigue recovery); `//phantom mind [name]` / `//phantom psychology [name]` in `AdminPhantom` & `PhantomInspector`.
- See `docs/qa/phantom-phase12-psychology.md` for full Phase 12 test (515/515 PASS) & Default-ON 120s live soak results.
