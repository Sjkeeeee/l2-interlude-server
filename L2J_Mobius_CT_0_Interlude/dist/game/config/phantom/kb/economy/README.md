# Phantom craft and economy reference (Dot data)

Source: the craft and economy reference built by the owner's Dot agent, Google Sheet "L2Dex — крафт и экономика Interlude C6 x1":
https://docs.google.com/spreadsheets/d/1hNDBw62q57W707wjUVAZhC8CGwX66INnAdSAfuQ7rwY

Dot extracted the craft and drop data from this C6 build (commit 627e8c50). This is a static import; it has not been verified by live play.

## Files

| File | Content | Rows |
|---|---|---:|
| `recipes.csv` | Рецепты: NG 178, D 115, C 186, B 173 | 652 |
| `materials.csv` | Материалы: one summary row per material (item id, NPC price, template price) | 744 |
| `prices_x1.csv` | Цены x1: cheap / normal / expensive, historical observations, NPC price | 210 |
| `traders.csv` | Поведение торговцев: 26 rules and 30 example trade-chat lines | 56 |
| `validation.csv` | Per-row validation status, source-row SHA-256, recipe shop NPCs, historical price | 1662 |
| `VALIDATION.md` | Validation report | - |

CSV files are UTF-8 with the original Russian headers.

The materials tab of the sheet also has 1265 drop chunks and 503 spoil chunks (10900 drop entries and 2910 spoil entries). They duplicate the NPC templates, so they are not stored. At runtime `PhantomCrafting` reads drop and spoil sources from the loaded NPC templates. The full tab was cross-checked against the templates: all 13810 entries match (see VALIDATION.md).

The "Квест 21 уровня" tab confirms Q170 and Q164, which were already implemented; it is not imported.

## Runtime use

Only rows marked `matched` in `validation.csv` are loaded. A row edited after validation is ignored until validation is rerun.

Switches in `config/Custom/Phantom.ini`, all default True:

- `CraftEconomyEnabled`: master switch.
- `DwarvenCraftingEnabled`: dwarven crafting (`PhantomCrafting`).
- `EconomyPricesEnabled`: Dot x1 prices for phantom stores.
- `TraderBehaviorEnabled`: trader towns for stores, demanded materials first, Dot trade ads.
- `EconomyPriceFallbackPercent` (100), `EconomyPriceMinPercent` (50), `EconomyPriceMaxPercent` (1000), `EconomyBuyPricePercent` (80).
- `CraftShotReserve` (300), `CraftMaxPerVisit` (7).

Re-run validation from the repository root (add `--materials-export` with the full materials tab to repeat the drop/spoil cross-check):

    python3 tools/qa/phantom/validate_economy.py L2J_Mobius_CT_0_Interlude/dist/game/config/phantom/kb/economy L2J_Mobius_CT_0_Interlude/dist
