# Phantom loot, trade and farm routine reference (Dot data)

Source: the reference built by the owner's Dot agent, Google Sheet "L2Dex — лут, торговля и распорядок фарма C6 x1":
https://docs.google.com/spreadsheets/d/1C7X0bxdb_ou_tf6p_GhXvXKW6muJrXr2iejeYo0uUt0

Static import, validated against this datapack; not yet verified by live play.

## Files

| File | Content | Rows |
|---|---|---:|
| `loot_rules.csv` | One row per item (1944): decision class (GEAR, RECIPE, CRAFT_MATERIAL, SPELLBOOK, OTHER, QUEST_TURNIN, CONSUMABLE, ENCHANT_SCROLL, HERB, CURRENCY, EVENT, ADENA, CLAN), store flag, item flags (sellable, tradeable, droppable, destroyable, depositable, quest), craft ingredient flag, quest ids. | 1944 |
| `income_spots.csv` | One row per spot: level band, anchor, mob ids, scenario cost, income and net profit per hour (solo/party, with/without spoil). Scenario values, not measurements. | 102 |
| `routine.csv` | Farm routine: session notes, weight and slot thresholds, town visit order, warehouse rules and warehouse NPCs. | 96 |
| `budget.csv` | Gear budget per archetype, grade and variant (96), enchant scrolls and safe limits (33), NPC town taxes (21), reserve rules (2). | 152 |
| `market.csv` | Private store mechanics, where/when to trade, phantom trade policy, 2007 price observations, chat templates. | 112 |
| `validation.csv` | Per source row: status, SHA-256 of the stored row, notes (income mob links are listed as section `income_mob`). | 2740 |
| `VALIDATION.md` | Validation report. | - |

Drop tables are not stored: the decisions use item flags and the live inventory, and the server reads drops itself.

## Runtime use

Only rows marked `matched` in `validation.csv` are loaded (`PhantomLootKb`). A row edited after validation is ignored until validation is rerun.
`PhantomLootRoutine` applies the data:

- loot decisions inside `PhantomGear.sellLoot`, which is the sell step of the town trip (also the NPC-trade sell stop);
- sell stores list the store candidates (materials, recipes, books, valuable spare gear);
- return to town at 50% weight, 80% inventory slots, or when shots/potions are gone;
- warehouse deposits of keep-items and surplus adena above the operating reserve, paying the 30 adena fee;
- budget: savings toward the next gear grade, buy order weapon/armor, gear from cheaper phantom stores, safe enchant to +3 with real scrolls;
- quest turn-ins: at the start of a town trip the phantom hands kept QUEST_TURNIN items to the quest NPC in that town (through the side-quest engine for Q260/Q324, otherwise the quest script); items for NPCs in other towns stay in the bag. It also accepts one eligible collection quest in that town so that the items can drop;
- enchant scrolls are part of the batched shopping plan: the route goes to an NPC selling the scroll or, when no NPC there sells it, to a phantom private store;
- spot picker: income prior from the income tab; measured income (`recordMeasuredIncome`, file `data/phantom/state/phantom_spot_income.csv`) overrides it.

"?" market prices are not stored. Prices use the x1 price chain of the craft/economy import (Dot x1 price table, then NPC price x fallback factor).

Switches in `config/Custom/Phantom.ini`, all default True: `LootRoutineEnabled`, `LootDecisionsEnabled`, `LootFarmRoutineEnabled`,
`LootWarehouseEnabled`, `LootBudgetEnabled`, `LootEnchantEnabled`, `LootSpotIncomeEnabled`. `LootTownWeightPercent` (50).

Re-run validation (needs the Dot CSV exports as source):

    python3 tools/qa/phantom/validate_loot.py L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb/loot L2J_Mobius_CT_0_Interlude/dist --source <dot csv dir>
