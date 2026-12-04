# Quest bot

| File | What it does |
|---|---|
| `gen.py` | Reads the Mobius quest scripts for the class-change quests (1st profession 401-418, 2nd 211-233, 3rd sagas 70-100), subclass/Mimir's (234, 235) and noblesse (241, 242, 246, 247). Extracts the class and level to set, start/talk NPCs with their spawn locations, kill targets, quest items and every reward call (items, adena, exp/SP; Dimensional Diamond tables). Writes `scenarios.tsv` and `rewards_static.md`, which compares the rewards with the aCis script of the same quest id and flags differences. |
| `QuestBot.java` | Plays each scenario on a GM character without knowing the quest logic: resets the quest, `//setclass`, `//set_level`, teleports to each quest NPC, opens the chat like a player (Mobius only accepts bypasses it offered: `Script <Quest> <event>` links), clicks through unvisited quest links, uses quest items (equips quest weapons), and when talking stops advancing the quest it spawns (`//spawn_once`) and `//kill`s the kill targets. Progress is the quest cond (QuestList packet), quest items or inventory changes. PASS = the quest left the quest list after being started; the items, exp and SP received on that last step are checked against the script's rewards. FAIL reports the step it got stuck on. |

Usage: `python3 gen.py MOBIUS_QUESTS SPAWNS PlayerClass.java ACIS_QUESTS OUT`, then
`java -cp GameServer.jar:CLASSES QuestBot OUT/scenarios.tsv account char passfile RESULTDIR [minutesPerQuest] [ids]` (needs `Swarm.class` from `tools/swarm`).
Limits: quests that need an active subclass, a party or script-spawned NPCs that only appear far from the player usually FAIL with the step named; these are harness limits until checked by hand.
