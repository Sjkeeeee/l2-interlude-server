# Fast live harness: LivingPlayerLive

Offline-prepared harness for checking that phantoms play the core loop like a real player: farm, gear up, buy, sell, progress.
It has not been run live yet.

## Files
- `PhantomLiveMonitor.java`: reusable layer.
  - Per-phantom time breakdown (farm / travel / town / idle / dead), logged every 30 s (`TIME ...`) with the brain state, gate, shots, buffs and `idleReason()`.
  - 5-minute windows per phantom (`WINDOW ...`): farm uptime, XP/hour, adena/hour, deaths.
  - Early-abort watchdog: town/idle > 120 s, unbuffed or out of shots > 60 s, no XP for 5 min while out of town, party wipe, position stall > 120 s.
- `LivingPlayerLive.java`: the scenario. Starts N fresh lv1 phantoms (default 6, mixed races and classes, each moved to its racial creation point) and logs gear changes (`GEAR`, with grade and inferred source), item gains (`ITEM+`, purchases) and sales (`ITEM-`, NPC or private store), level and class changes. At the end it prints `PASS`/`FAIL` per phantom.
- `PhantomLiveMonitorTest.java`: offline unit checks of the layer.
- `living_player.properties`: thresholds and defaults.
- `run_living_player.sh`: compile and run.

## Pass criteria (machine-checked)
- Farm uptime >= 70 %, excluding necessary town trips (town time within 3 min per trip). Each town trip must be <= 3 min.
- Gear: the weapon grade reaches the grade that became usable (D lv20, C lv40, B lv52, A lv61) within `gearGraceLevels` (3) levels.
- Never unbuffed or out of shots for more than 60 s (checked from lv8).
- Net adena positive over the run (adena lost to gear purchases counts as spent on gear if gear changed).
- No stall > 120 s; the watchdog aborts earlier on any of its conditions.
- Exit codes: 0 pass, 1 fail, 3 early abort (state dumped), 2 harness error.

## How to run on a QA copy
1. Make a separate copy of the server dist with its own MariaDB and ports. Do not use a stand that is running another live check, and run one GameServer at a time.
2. Use a fresh DB (or one without stored phantoms), so the N new lv1 characters are the ones tracked.
3. From the copy's game directory:
   ```
   QA_DIR=/path/to/qa-copy/game REPO=/workspace/l2-craft-economy bash /workspace/l2-craft-economy/tools/qa/phantom/fast/run_living_player.sh 6 60
   ```
4. Accelerated mode (QA-ONLY): `... run_living_player.sh 6 30 --accel 5` sets XP/SP rate 5 in memory for this process only, to cover lv1-40 quickly. No config file is changed. Judge XP/hour against the rate.
5. Watch `living_player.log`. An abort prints `EARLY_ABORT` with the reason and a `DUMP` of every tracked phantom.

The harness starts the GameServer itself (like the earlier live harnesses), so the copy's DB must be up.
