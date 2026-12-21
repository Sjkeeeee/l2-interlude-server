# Phantom Players — Phase 5 QA & 100-Phantom Stress Soak Report

**Date:** 2026-12-22 (Europe/Paris, UTC+1)  
**Branch:** `codex/phantom-phase5-living-world-100bot`  
**JDK:** OpenJDK 27.0.1.1+4  
**Total `custom/phantom/` footprint:** **20,446 LOC** across **58 Java files** (+2,597 LOC in Phase 5)

---

## 1. Delivered Modules

| Module | Path | Responsibility |
|---|---|---|
| `PhantomProgressionEngine` | `custom/phantom/world/PhantomProgressionEngine.java` | Stage-aware organic town class-transfer ceremonies (`WALKING_TO_MASTER` -> `PAUSING_AT_MASTER` 6–15s -> `COMPLETED`), `VillageMaster` scan + fallback waypoint, `MagicSkillUse` (5103) + `SocialAction` (3) feedback, gear/skill update & `PhantomClassRegistry` refresh. |
| `PhantomRaidBossCoordinator` | `custom/phantom/world/PhantomRaidBossCoordinator.java` | Stage- and level-appropriate world `RaidBoss` scanning (never touches sealed bosses or GrandBosses), CP selection (>=4 members, Tank + Healer, `bossLevel ± 8`), 4-state lifecycle (`GATHERING` -> `MARCHING` -> `ENGAGING` -> `DISPERSING`) with TuringGuard-gated LFP/victory chat. |
| `PhantomEventDirector` | `custom/phantom/world/PhantomEventDirector.java` | Cooldown-gated living-world micro-events: Town Gate 1v1 Duels (`PVP_HUNTER` pairs + `CASUAL_EXPLORER` spectators), Prime-Time Clan Plaza Gatherings, Rival Clan Spot Skirmishes, and Reactive World Pulse milestones. |
| `PhantomMemoryPersistence` | `custom/phantom/social/PhantomMemoryPersistence.java` | Zero-dependency crash-safe atomic JSON persistence (`.tmp` + `ATOMIC_MOVE`/`REPLACE_EXISTING`) for `PhantomRelationshipMemory` and `PhantomPoliticsEngine`, wired into `PhantomManager.init()`, periodic flush, and `Shutdown.saveData()`. |
| `PhantomInspector` + `AdminPhantom` | `custom/phantom/PhantomInspector.java`, `AdminPhantom.java`, `AdminCommands.xml` | GM Live Inspector HTML dashboards for `//phantom telemetry` and `//phantom inspect <name>` (plus `//phantom_telemetry`, `//phantom_inspect`). |

---

## 2. Automated Verification Suites (172 / 172 PASS)

| Suite | Result |
|---|---|
| `PhantomHumanlikeAiTest` (Phase 1) | **12 / 12 PASS** |
| `PhantomPhase2CombatLodTest` (Phase 2) | **18 / 18 PASS** |
| `PhantomPhase3SocialCpTuringTest` (Phase 3) | **36 / 36 PASS** |
| `PhantomPhase4EconomyEndgameTest` (Phase 4) | **41 / 41 PASS** |
| `PhantomPhase5LivingWorldTest` (Phase 5) | **40 / 40 PASS** |
| `GrokBrainTest` | **25 / 25 PASS** |
| **Total** | **172 / 172 PASS (0 failed)** |

---

## 3. Isolated Live Server Soak (MariaDB port 33205, Login 21205/9205, Game 7905)

### Boot A — Production Default (`Enabled = False`)
- **Result:** Clean start in **12 s** (585 / 2048 MB heap), **0 phantoms** spawned.
- **Warnings / Errors:** **`0 WARNING / 0 SEVERE`**.
- **Shutdown:** Clean `SIGTERM`, no reported errors.

### Boot B — 100-Phantom Full-Stack Stress Soak (~125 s)
- **Active Phantoms:** **100 / 100** (`created=100`, `failed=0`), distributed across all 5 starter villages (`talkingisland=30, elven=24, darkelven=20, orc=14, dwarven=12`).
- **Personas:** `SOLO_GRINDER=30, PARTY_SOCIAL=25, TRADER_CRAFTER=20, CASUAL_EXPLORER=12, PVP_HUNTER=13`.
- **Decision CPU:** **`0.32%` of one core** (`decisions=1420`, well under the `< 1%` target).
- **LOD:** `lod[enabled=true micro=0 meso=0 macro=100 realPlayers=0]`.
- **Combat & Progression:** `combat[evals=793 skills=94]`, `kills=255`, `deaths=0`, `pickups=77`, `trips=42`, 8 phantoms organically reached Lv 2 on x1 rates.
- **Social & TuringGuard:** `cp[count=8 members=71 formed=8]`, `turing[score=86 desyncs=98 chatDedup=9 unstucks=0 overstack=0]`, **`stuck=0`**, **`badPlaces=0`**.
- **Warnings / Errors:** **`0 WARNING / 0 SEVERE`**.

### Shutdown Persistence & Boot B2 Restart Reload Check
- On `SIGTERM`, `Shutdown.saveData()` flushed `data/phantom/state/phantom_memory.json` atomically (97 bytes, schema v1, no leftover `.tmp`).
- On Boot B2 restart, `PhantomMemoryPersistence` logged `Phantoms: restored memory snapshot (relationships=0, rivalries=0).` with **`0 WARNING / 0 SEVERE`**.

---

## 4. Production Invariants Verified
- `Phantom.ini`: `Enabled = False`, `AutoSpawnCount = 0`, `ChatBrain = template`, `GrokApiKey =` (empty), `PoliticsAllowWarOnLiveClans = False`.
- `FakePlayers.ini`: `EnableFakePlayers = False`.
- `Rates.ini` / `ServerStage.ini`: `RateXp = 1`, `StartStage = D`.
- `.gitignore`: ignores `L2J_Mobius_CT_0_Interlude/dist/game/data/phantom/state/`.
