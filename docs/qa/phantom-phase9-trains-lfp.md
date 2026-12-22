# Phase 9 QA Report — Destroyer/Warlord Catacomb AoE Train Farming & Dynamic Role-Based LFP Recruitment

- **Date:** 2026-12-22
- **Branch:** `codex/phantom-phase9-trains-rb-lfp`
- **Build:** JDK 27 (`jdk-27.0.1.1+4`) + `ant jar` — `BUILD SUCCESSFUL`, 0 warnings
- **Subsystem Size:** `custom/phantom/` now **27,841 LOC** across **73 Java files** (+1,782 net LOC in `custom/phantom/`, +272 LOC QA test)

## 1. Implemented Subsystems
1. **`PhantomTrainFarmer` (`custom/phantom/combat/PhantomTrainFarmer.java`, 735 LOC):**
   - Authentic Interlude **Destroyer / Titan / Orc Raider** & **Warlord / Dreadnought** AoE train («парики») farming engine in Catacombs/Necropolises and AoE spots.
   - Full 5-state train lifecycle: `PULLING` → `CORNERING` → `LIMIT_PREP` (Destroyer/Titan only) → `AOE_BURN` → `LOOT_REST`.
   - **Anti-KS Guard:** strictly skips mobs already targeting a live player outside the party, Raid Bosses/minions, or mobs claimed by another phantom.
   - **Healer Limit-Prep Coordination (`shouldHoldHealForLimitPrep`):** wired into `HealerProfiles` and `PhantomBrain` so party Bishops/EEs/SEs and self-potions do NOT sabotage Destroyer `Frenzy` (176) / `Zealot` (420) / `Guts` (139) + `Rage` (94) activation during `LIMIT_PREP`, while still emergency-healing immediately at `<= 16% HP`.
   - **Adaptive Train Learning (`PhantomLearningEngine`):** records train outcomes (`mobsCleared`, `durationMs`, `died`) — shrinks recommended pull size (e.g. `7 → 5`) and raises limit-prep HP threshold (`30% → 35%`) after train deaths, and grows pull size back up (`5 → 6 → 7`) after smooth clears.
2. **`PhantomPartyRecruiter` (`custom/phantom/social/PhantomPartyRecruiter.java`, 863 LOC):**
   - Dynamic role-based ad-hoc party recruitment from scratch for **World Raid Bosses** (`1 TANK, 1 HEALER, 1 BUFFER, 3 DD`) and **Catacomb AoE Trains** (`1 PULLER, 1 HEALER, 1 BUFFER, 2 DD`).
   - Authentic Turing-guarded RU/EN shouts naming the exact Raid Boss (with level) or Catacomb and the **currently missing roles**, updating dynamically as slots fill.
   - **Live Player `+` Intake:** wired into `PhantomManager.onPlayerChat` (Shout/Trade/General, before the `length < 3` filter) and `onWhisper`, recognizing `+`, `+1`, `+биш`, `+танк`, `+баф`, `+дд`, `инвайт`, `возьми`, `inv`, `lfp` with Interlude `<= 19` party level-gap validation, real `offerPartyInvitation` + `AskJoinParty` invites, and a warm short reply naming remaining roles.
   - **Solo Phantom Organic Join & Handoff:** solo idle phantoms join with staggered 2–12 s delays into the leader's real `Party`; once minimum viable composition is reached, launches and hands off directly to `PhantomRaidBossCoordinator.launchAdHocExpedition` (for RB) or Catacomb AoE train, with clean `CANCELLED` expiry on timeout.
3. **Config, Telemetry & GM Visibility:**
   - Added `TrainFarmingEnabled = True`, `TrainMaxPullSize = 7`, `DynamicLfpEnabled = True`, `DynamicLfpMaxOpen = 3` to `PhantomConfig` and `Phantom.ini`.
   - Added `trains[active=.. started=.. cleared=.. aborted=.. mobsPulled=..] lfp[open=.. formed=.. cancelled=.. liveJoined=.. phantomJoined=..]` to `PhantomManager` periodic telemetry and `//phantom telemetry` (`PhantomInspector`).

## 2. Automated Test Suite Results (376 / 376 PASS)
| Suite | Passed | Failed |
|---|---:|---:|
| `PhantomHumanlikeAiTest` (Phase 1) | 12 | 0 |
| `PhantomPhase2CombatLodTest` (Phase 2) | 18 | 0 |
| `PhantomPhase3SocialCpTuringTest` (Phase 3) | 36 | 0 |
| `PhantomPhase4EconomyEndgameTest` (Phase 4) | 41 | 0 |
| `PhantomPhase5LivingWorldTest` (Phase 5) | 40 | 0 |
| `PhantomPhase6CognitiveAiTest` (Phase 6) | 50 | 0 |
| `PhantomPhase7ActionTrade3dTest` (Phase 7) | 54 | 0 |
| `PhantomPhase8SelfLearningTest` (Phase 8) | 69 | 0 |
| `PhantomPhase9TrainsLfpTest` (Phase 9) | 31 | 0 |
| `GrokBrainTest` | 25 | 0 |
| **Total** | **376** | **0** |

## 3. Isolated Full-Stack Soak Verification (MariaDB 33210, Login 21210/9210, Game 7910)
- **Boot A (Production Defaults `Enabled = False`):**
  - `GameServer: Server loaded in 12 seconds.`, registered cleanly on LoginServer, 0 phantoms spawned.
  - **`0 WARNING / 0 SEVERE`**.
- **Boot B (60-Phantom `stage_living` 125 s Soak):**
  - `GameServer: Server loaded in 12 seconds.`, 31 active / 29 staggered pending phantoms across D-stage hubs, 7 stores, 4 CPs, 3 clan crests.
  - Live Phase 9 telemetry: `trains[active=0 started=0 cleared=0 aborted=0 mobsPulled=0] lfp[open=1 formed=2 cancelled=0 liveJoined=0 phantomJoined=10]` — 2 ad-hoc Raid Boss parties dynamically formed from scratch and handed off to `rbcoord[active=2 started=2]`!
  - Learning & Turing: `learn[gen=1 ep=31 deaths=4 q=6 spots=10 mkt=0 nav=0]`, `turing[score=89 desyncs=4 chatDedup=17 unstucks=0 overstack=0]`.
  - Decision CPU: **0.31% of one core**, `stuck=0`, `badPlaces=0`.
  - **`0 WARNING / 0 SEVERE`**.

## 4. Production Invariants Verified
- `Phantom.ini`: `Enabled = False`, `AutoSpawnCount = 0`, `PopulationPreset = stage_living`, `ChatBrain = template`, `GrokApiKey =` (empty), `PoliticsAllowWarOnLiveClans = False`, `TrainFarmingEnabled = True`, `TrainMaxPullSize = 7`, `DynamicLfpEnabled = True`, `DynamicLfpMaxOpen = 3`.
- `FakePlayers.ini`: `EnableFakePlayers = False`.
- `Rates.ini` / `ServerStage.ini`: `x1`, `StartStage = D`.
- Zero secrets, zero `hexid.txt`, zero `.zip` artifacts, zero `gameservers.sql` changes, zero runtime state files committed.
