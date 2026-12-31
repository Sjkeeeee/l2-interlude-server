# Validation: Dot loot, trade and farm routine C6 x1

Validator: `tools/qa/phantom/validate_loot.py`. Datapack: `dist/game/data` of this branch (items, NPC templates with drop/spoil lists, buylists, Recipes.xml, quest scripts, EnchantItemData.xml, skills).

| Section | Source rows | Matched | Mismatched | Checks |
|---|---:|---:|---:|---|
| Loot | 1944 | 1944 | 0 | item exists, name, reference price, NPC sell = reference / 2, every listed drop/spoil example NPC really lists the item, recipe items in Recipes.xml, quest turn-ins: quest script exists and references the item, quest NPC exists, enchant scrolls in EnchantItemData.xml |
| Income spots | 102 | 102 | 0 | coordinates parsed, mob ids exist, mob levels equal the template |
| Income mob links | 334 | 334 | 0 | mob exists, level equals the template, spot exists; adena EV per kill recomputed from the drop lists: 334/334 equal |
| Routine | 96 | 96 | 0 | every [id] is an item, NPC or skill |
| Budget and purchases | 152 | 152 | 0 | every [id] is an item or NPC, budget weapon is a weapon |
| Market | 112 | 112 | 0 | every [id] is an item |
| **Total** | **2740** | **2740** | **0** | |

## Notes

- All 2740 source rows matched, so all are loaded.
- 253 loot rows give drop/spoil NPC counts that differ from counting every NPC template. The listed example NPCs all check out; the sheet counts sources of NPC level 76 and below, while the raw template count also includes higher-level, rift and other templates. Informational only; drop data is not stored.
- "?" fields (all 1944 market prices in the loot tab, real farm metrics, used-gear prices) are not stored as prices. Runtime falls back to the x1 price chain: Dot x1 price table from the craft/economy import, then NPC price x fallback factor.
- Income values are Dot scenarios (editable kill rates and costs), not measurements. They are used only as a prior in the spot picker; `PhantomLootRoutine.recordMeasuredIncome` lets live measurements override them.
- 1 material row (loot) is marked craft material by Dot but is not an ingredient in Recipes.xml; it is kept as a material for store sale.
