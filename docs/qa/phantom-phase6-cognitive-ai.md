# Phantom Players — Phase 6: Cognitive & Tactical AI

**Branch:** `codex/phantom-phase6-cognitive-ai`  
**Date:** 2026-12-22  
**Status:** Verified (JDK 27 `ant jar` 0 warnings, 222/222 tests PASS, Boot A + Boot B 60-bot `stage_living` soak `0 WARNING / 0 SEVERE`)

## Overview
Phase 6 upgrades Phantom Players from rule-driven bots into autonomous cognitive players with Utility AI goal planning, tactical PvP threat assessment, spot danger heatmaps, smart PvP target focus & cast interruption, real glowing auto-soulshots/arrows/consumables, rolling 6-turn dialogue memory, and a Stage-aware Living World Populator.

## Modules Added
1. **`custom/phantom/ai/PhantomUtilityPlanner.java`** — 7-goal normalized `[0.0..1.0]` Utility AI planner (`GRIND_XP`, `RESTOCK_SUPPLY`, `UPGRADE_GEAR`, `SOCIAL_CP`, `PVP_HUNT`, `TRADE_CRAFT`, `REST_AFK`) with hysteresis, minimum commitment window (`UtilityCommitmentSec = 90`), urgent restock/upgrade pre-emption, and Russian situation summaries (`describeCurrentGoalRu`) for chat & `//phantom inspect`.
2. **`custom/phantom/ai/PhantomThreatAssessor.java`** — Tactical power-ratio evaluator (`0.0..3.0`) factoring level delta, weapon enchant, HP/MP readiness, ranged/melee matchup, active Ultimate Defense (`110`) / Celestial Shield (`1418`), persona `PvpStyle`, and nearby friendly/hostile allies within 1200 units -> clear verdict (`ENGAGE`, `KITE_ENGAGE`, `CALL_BACKUP`, `DISENGAGE_RETREAT`).
3. **`custom/phantom/ai/PhantomSpotIntelligence.java`** — Shared + per-phantom hunting spot intelligence tracking exponentially decaying PK/gank danger heat (20-min half-life), personal death avoidance (25 min), crowding, and kill throughput so phantoms organically spread across zones and migrate away from hot/camped spots.
4. **`custom/phantom/ai/PhantomTacticalBrain.java`** — Smart PvP target focus (`HEALER > NUKER_ARCHER > BARD_BUFFER > MELEE_DD > TANK`, `-75` UD/Invul penalty, `<35% HP` execute bonus, high-value cast bonus) + active cast interruption in `PhantomCombatEngine` using verified Interlude interrupt skills (`92, 101, 358, 1064, 1056, 260, 100, 1069, 1170`).
5. **`custom/phantom/ai/PhantomSupplyManager.java`** — Grade-appropriate Soulshots (`1835, 1463..1467`), Blessed Spiritshots (`3947..3952`), Arrows (`17, 1341..1345`), HP/CP potions & SoE (`736`) respecting `ServerStage` item locks, calling `Player.addAutoSoulShot(int)` + `Player.rechargeShots(true, true)` for real 3D client shot visuals.
6. **`custom/phantom/chat/PhantomConversationMemory.java`** — Thread-safe bounded rolling 6-turn dialogue memory per `(phantomObjectId, livePlayerObjectId)` pair with 30-min TTL & 2048-conversation eviction cap, enriching both `GrokBrain` prompts and `TemplateBrain` replies with current Utility AI goal context.
7. **`custom/phantom/world/PhantomWorldPopulator.java`** — Stage-aware Living World Populator (`PopulationPreset = stage_living`) distributing phantoms strictly within the active `StartStage` level cap (~25% Town Economy/Social including Dwarf `ARTISAN` `MANUFACTURE` craft shops, ~45% Mid-Tier Hunting & CPs, ~30% Starter Villages).

## Verification
- **Build:** `ant jar` on JDK 27 — `BUILD SUCCESSFUL` (0 warnings).
- **Automated Tests (222 / 222 PASS):**
  - `PhantomPhase6CognitiveAiTest`: **50 / 50 PASS** (including XML verification of all interrupt skills & shot/arrow/consumable item IDs)
  - `PhantomPhase5LivingWorldTest`: **40 / 40 PASS**
  - `PhantomPhase4EconomyEndgameTest`: **41 / 41 PASS**
  - `PhantomPhase3SocialCpTuringTest`: **36 / 36 PASS**
  - `PhantomPhase2CombatLodTest`: **18 / 18 PASS**
  - `PhantomHumanlikeAiTest`: **12 / 12 PASS**
  - `GrokBrainTest`: **25 / 25 PASS**
- **Isolated Live Soak (MariaDB `33206`, Login `21206/9206`, Game `7906`):**
  - **Boot A (Production Default `Enabled = False`):** Registered cleanly on LoginServer, 0 phantoms, **`0 WARNING / 0 SEVERE`**, clean `SIGTERM` shutdown.
  - **Boot B (60-Phantom `stage_living` Soak, 125s):**
    - **60/60 active phantoms** (`failed=0`), levels strictly `5..39` (Stage D cap 39, 0 illegal levels), spread across all 9 towns/villages (`giran=13, dion=13, gludio=10, gludin=6, darkelven=4, elven=4, talkingisland=4, dwarven=3, orc=3`).
    - `populator[preset=stage_living town=15 mid=27 starter=18 crafters=5]`
    - `stores=5` (`econ[shops=3 craft=2]` — 3 trade shops + 2 live Dwarf `MANUFACTURE` craft shops)
    - `supply[autoShots=60 recharges=120]` (100% active auto-soulshots)
    - `utility[evals=233 goals={GRIND_XP=52, PVP_HUNT=3, TRADE_CRAFT=5}]`
    - `combat[evals=233 skills=70 summons=2]`, `kills=35`, `deaths=0`
    - `cp[count=5 members=40 formed=5]`, `phantomClans=2`, `crests[2]`, `rbcoord[active=1 started=1]`, `7s[dawn=7 dusk=13 manor=on]`
    - `turing[score=91]`, `stuck=0`, decision CPU **`0.46%` of one core**, **`0 WARNING / 0 SEVERE`**, clean `SIGTERM` shutdown.
- **Production Invariants Preserved:** `Enabled = False`, `AutoSpawnCount = 0`, `ChatBrain = template`, empty `GrokApiKey`, `PoliticsAllowWarOnLiveClans = False`, `EnableFakePlayers = False`, `x1`, `StartStage = D`.
