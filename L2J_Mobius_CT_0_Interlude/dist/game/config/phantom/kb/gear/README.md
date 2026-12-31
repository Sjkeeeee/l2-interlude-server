# Phantom gear, skills, buffs and consumables reference (Dot data)

Source: the reference built by the owner's Dot agent, Google Sheet "L2Dex — снаряжение, скиллы, бафы и расходники C6 x1":
https://docs.google.com/spreadsheets/d/1UHOKbn-sTMv6HZx5GjL_yNKZbkunL8lbi1Q18e4nN0Q

Static import, validated against this datapack; not yet verified by live play.

## Files

| File | Content | Rows |
|---|---|---:|
| `skill_priorities.csv` | Skill learning priority per class and skill rank (required / useful / skip). SP, learn level and books are read from the skill trees at runtime, not stored. | 13865 |
| `gear_sets.csv` | Gear sets per archetype (tank, archer, dagger, nuker, summoner, healer, buffer, dwarf), grade NG-A and budget (economy / rich): weapon, armor pieces, jewels, sources. | 80 |
| `buffs.csv` | Buffer buffs with the need per archetype (warrior, archer, mage, tank), Newbie Guide buffs, solo items, clan hall and clan skills, decision matrix. | 1035 |
| `consumables.csv` | Consumable catalog, hourly usage scenarios per archetype and grade, NPC shops (one row per NPC), multisell exchanges. | 485 |
| `min_kit.csv` | Minimum kit per level band and archetype: shots/arrows, consumables, buffs. | 152 |
| `validation.csv` | Per source row: status, SHA-256 of the stored row, notes. | 15617 |
| `VALIDATION.md` | Validation report. | - |

## Runtime use

Only rows marked `matched` in `validation.csv` are loaded (`PhantomGearKb`). A row edited after validation is ignored until validation is rerun.
`PhantomGearProgression` applies the data: skill learning by priority with real SP and books bought with own adena, budget-aware gear sets,
shot grade by weapon grade with stock for the next session plus reserve, buff needs per archetype and solo buff items after 25,
and the minimum kit gate before leaving town.

Switches in `config/Custom/Phantom.ini`, all default True: `GearProgressionEnabled`, `GearSkillLearningEnabled`, `GearProgressionSetsEnabled`,
`GearConsumablesEnabled`, `GearBuffDataEnabled`, `GearMinKitGateEnabled`. `GearLearnSkipSkills` (False) also learns skills marked skip.
`GearBookReserveAdena` (2000), `GearSessionMinutes` (60), `GearReservePercent` (30).

Re-run validation (needs the Dot CSV exports as source):

    python3 tools/qa/phantom/validate_gear.py L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb/gear L2J_Mobius_CT_0_Interlude/dist --source <dot csv dir>
