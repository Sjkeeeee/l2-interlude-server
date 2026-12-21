# Stage 14.2 QA Report — NPC Sleep Lifecycle & Master Toma Timer (MT1-026–MT1-031)

- **Branch:** `grok/stage14-p1-block2-npc-lifecycle`
- **Base commit:** `origin/main` (`271e53fc9ca15c4ab9e9e4027ccfc44face27a54`)
- **Build:** JDK 27 (`Temurin-27.0.1.1+4`), `ant jar` + `tools/ci/compile_datapack_scripts.py` (871 tracked datapack scripts / 928 classes) — **0 errors**
- **Automated harness:** `tools/qa/stage14/Stage14NpcLifecycleTest.java` — **27/27 checks PASSED (0 failed)**
- **Isolated clean boot (LoginServer + GameServer, temporary MariaDB schema dropped after test):** **0 WARNING / 0 SEVERE** (LoginServer: `0 WARNING / 0 SEVERE`, GameServer: `0 WARNING / 0 SEVERE`)

---

## Status Matrix (MT1-026–MT1-031)

| ID | Priority | Status | Root Cause / Finding | Fix & Verification |
|---|---|---|---|---|
| **MT1-026** | P1 | **PASS** | `Toma.java` spawned NPC `30556` at `getRandomEntry(LOCATIONS)` with `despawnDelay = 1800000` instead of deterministically at Mithril Mines entrance after restart. | Fixed `Toma.java` to always spawn at `LOCATION_MITHRIL_MINES` (`178834, -184336, -355, 41400`) with permanent `despawnDelay = 0`. Verified no conflicting static XML spawn in `dist/game/data/spawns/`. Note: L2J runs in a single JVM (script reload is not a separate C++ NPC-server process). |
| **MT1-027** | P1 | **PASS** | `Toma.java` used a global repeating `QuestTimer` (`npc = null`) decoupled from `WorldRegion` sleep/wake; period was `1800000` ms and had no approach trigger. | Kept `TELEPORT_DELAY_MS = 1800000L` (1800s) and `onFirstTalk` only (no `onSeeCreature`/approach reaction), while binding timer execution to Toma's `WorldRegion.isActive()` state. |
| **MT1-028** | P1 | **PASS** | `Toma.java` used uniform `getRandomEntry(LOCATIONS)` instead of PTS `Rand(90)` branching (`> 60` / `30..60` / `< 30`). | Implemented `Toma.selectLocationForRoll(int roll)` over `Rnd.get(90)`: `0..29` Coal Mines (`154153, -220105, -3402`), `30..60` North Island (`151680, -174891, -1782`), `61..89` Mithril Mines (`178834, -184336, -355, 41400`); re-picking current location allowed. Verified all boundary rolls (`0, 29, 30, 31, 59, 60, 61, 89`) and full 90-value distribution (`30 / 31 / 29`). |
| **MT1-029** | P0 | **PASS** | `WorldRegion.addVisibleObject` checked `!_requestedActive`, so walking from active Region A into neighbor-active Region B failed to activate Region B's far neighbors (Region C) and returning before `GridNeighborTurnOffTime` failed to cancel pending deactivation. `removeVisibleObject` checked `areNeighborsEmpty()`, so walking `A → B → C` never scheduled deactivation for Region A. | Fixed `addVisibleObject` to trigger `startActivation()` when `(_visiblePlayables == 1) || !_requestedActive`, and `removeVisibleObject` to trigger `startDeactivation()` when `_visiblePlayables == 0` (each surrounding region still validates `areNeighborsEmpty()` inside `deactivateIfEmpty()`). Verified sequential walk `A → B → C` and return-before-turnoff cancellation in `Stage14NpcLifecycleTest`. |
| **MT1-030** | P1 | **PASS** | `WorldRegion.switchAI(false)` and `Attackable.onSpawn()` had no sleep exemption for `RaidBoss` / `GrandBoss`, putting epics/raids to sleep when regions emptied; ordinary mobs did not pause HP/MP regen during sleep. | Added `Attackable.isExemptFromRegionSleep()` (`return _isRaid;`, covering `RaidBoss` and `GrandBoss`). `WorldRegion.switchAI(false)` now skips exempt bosses and ensures their HP/MP regen stays active, while pausing ordinary mob HP/MP regen until `switchAI(true)` resumes it. Verified at 10% HP with 0 players: ordinary `Monster` pauses regen while asleep and resumes on wake; `RaidBoss`, `Baium (29020)`, and `Orfen (29014)` keep regenerating without players. *(Note: any non-raid individual NPC sleep exceptions remain `SOURCE_OPEN` pending PTS `npcdata` enumeration.)* |
| **MT1-031** | P0 | **PASS** | `WorldRegion.switchAI(true)` had no wake callback for NPCs, and `Toma.java` ran a global repeating timer that ignored region sleep and risked auto-despawning while asleep. | Added lightweight `Npc.setRegionWakeListener(Runnable)` / `Npc.onWorldRegionActivated()` invoked from `WorldRegion.switchAI(true)`. `Toma.java` defers expired teleports while its `WorldRegion` is inactive (`_teleportOverdue = true`) and fires exactly 1 overdue teleport immediately upon wake, scheduling next for `now + 1800s`. Verified control at `1799s` (0 early teleports), sleeping `1801s` (0 while asleep, 1 on wake with repeat roll allowed), and sleeping `3601s` (0 while asleep, 1 on wake). |

---

## Files Changed

- `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/WorldRegion.java`
- `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/actor/Attackable.java`
- `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/actor/Npc.java`
- `L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/ai/areas/DwarvenVillage/Toma/Toma.java`
- `tools/qa/stage14/Stage14NpcLifecycleTest.java`
- `docs/qa/stage14-2-npc-lifecycle.md`

## Verification Commands

```bash
# 1. Build with JDK 27 + datapack script compile check
ant jar
python3 tools/ci/compile_datapack_scripts.py

# 2. Run Stage 14.2 automated verification suite (27/27 PASS)
CP="$PWD/build/dist/libs/*:$PWD/L2J_Mobius_CT_0_Interlude/dist/libs/*"
javac -cp "$CP" -d /tmp/s14_2_classes   L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/ai/areas/DwarvenVillage/Toma/Toma.java   tools/qa/stage14/Stage14NpcLifecycleTest.java
(cd L2J_Mobius_CT_0_Interlude/dist/game && java -cp "/tmp/s14_2_classes:$CP" Stage14NpcLifecycleTest)
```
