# Phantom leveling plan 1-80 (Dot data)

Source: the leveling plan built by the owner's Dot agent, Google Sheet "L2Dex — прокачка 31 профессии Interlude C6 x1":
https://docs.google.com/spreadsheets/d/1vBzSPkYpgYkXNt6qltT_Uv9refzdiXyimbdwdNndxjQ/edit

The material is community/guide research checked by Dot against this repository's datapack. It is not verified by live play on our build.
A `?` in any cell means unknown or unconfirmed (EXP/hour, shots/hour and HP potions/hour are `?` everywhere until measured).

## Files

| File | Content | Rows |
|---|---|---:|
| `leveling_31_classes.csv` | 31 third-class professions x 18 level bands (1-6, 6-11, ... 79-80): current class, main and alternative spot, coordinates, mobs, mode/party composition, rotation, available skills, buffs, gear, consumables, threats, supply | 558 |
| `popular_spots.csv` | Popular spots by level range: coordinates, mobs, role, crowd rating (estimate) | 102 |
| `validation.csv` | Per-row validation status and resolved runtime data (class ids, anchor, mob/skill/item ids, party templates, crowd) | 660 |
| `VALIDATION.md` | Validation report: matched / mismatched / unknown | - |

CSV files are UTF-8, comma-separated, with a header row; quoted fields may contain commas and newlines. Headers are the original Russian ones.
In `leveling_31_classes.csv` the column "Часы до цели (формула)" holds the sheet formula `=IF(ISNUMBER(S..),...)`, which computes hours to the next band once a real EXP/hour is entered.

## Validation and runtime use

`validation.csv` marks every row `matched`, `mismatched` or `unknown` (see `VALIDATION.md`). `PhantomLevelingPlan` uses only `matched` rows.

Switches in `config/Custom/Phantom.ini` (all default True):

- `LevelingPlanEnabled`: master switch.
- `LevelingPlanSpotsEnabled`: validated Dot spots for the phantom's current class and level band (main spot, validated alternative spot, popular spots of the level) are added as extra candidates next to the tuned spots when the phantom chooses where to farm. Tuned spots are never removed; the existing spot scoring (level fit, crowding, PK danger, UCB1 / episode bandit) picks among all candidates. Dot spots get an extra penalty from the sheet crowd rating and the live number of players near the anchor, so phantoms spread out.
- `LevelingPlanMaxSpotCandidates`: max Dot candidates added per choice (default 4).
- `LevelingPlanCombatMetaEnabled`: per-band plan skills (only those the class has learned at its current level), buffs, consumables and party templates are available through `PhantomCombatMeta`; a combat rule that uses a plan skill gets a small priority bonus (+3).

## Real measurements

`//phantom learn export` also writes `data/phantom/state/phantom_leveling_measurements.csv`: one line per sheet row (same first five columns as `leveling_31_classes.csv`) with measured episodes, minutes, shots/hour, HP potions/hour, EXP/hour, deaths and deaths/hour from hunting-session episodes, plus a second section per (class, band, spot). Unmeasured values stay `?`. Nothing is written to Google.

Re-run validation from the repository root:

    python3 tools/qa/phantom/validate_leveling.py L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb/leveling L2J_Mobius_CT_0_Interlude/dist --write
