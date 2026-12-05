# Bot swarm test harness (Interlude, protocol 746)

Headless bots built on the `tools/testclient` protocol code. Everything runs as plain background programs; results go to files.

| File | What it does |
|---|---|
| `Swarm.java` | N concurrent bots (one virtual thread reading and one acting per bot). `mode=create` makes accounts `swbotNNN` (LoginServer `AutoCreateAccounts`) with a character of a rotating base class (all 5 races, fighter and mystic). `mode=closed`: move, class skills, party, trade, private store (sell) and buying from it, warehouse deposit/withdraw, drop and pickup, relog. `mode=open` adds fights against monsters a GM bot keeps around the hub (`//spawn_once`, no respawn, nothing written to spawn files), NPC buy/sell and multisell. Every decision comes from `Random(seed, bot)`, so runs can be repeated. Writes `stats.log` (every 30 s: online, actions, move echo latency p50/p95/max, disconnects), `findings.log` and `summary.txt` (counters per action and outcome, system messages by id). |
| `swarmdb.py` | `seed` (server stopped: level 20, a spot in the Giran square hub and a fixed item kit with object ids above the current maximum), `snapshot`/`compare` (item totals per item id over all bot characters), `watch` (every 30 s: new SEVERE/WARNING/exception log lines, GameServer CPU and RSS, online bots, characters outside the hub, impossible item counts), `cleanup` (deletes the bot accounts and everything they own). |
| `run.sh` | Unattended run: restart, seed, closed-economy run, snapshot, open run, snapshot, diffs. `run.sh OUT CLOSED_BOTS CLOSED_MIN OPEN_BOTS OPEN_MIN SEED` |
| `CrystalBot.java` | Crystallization check on a GM character with cases from `tools/crystaldiff/cases.py` (count, enchant bonus, skill level). |

Closed economy invariant: with only player-to-player actions the totals per item id must not change, except the warehouse fee
(30 adena per chargeable deposited stack) and items dropped and not picked up (`drop.lost_item_*` in `summary.txt`).

Setup: compile with `javac -cp runtime/libs/GameServer.jar -d CLASSES Swarm.java CrystalBot.java`; the bot password is read from a file
(`passfile=`), never from the repo. For class skills the runtime needs `AutoLearnSkills = True` in `Player.ini` during the run
(level 20 is set by SQL); restore it afterwards. Login flood protection allows one login per 800 ms, so 200 bots need about 3 minutes to log in.
