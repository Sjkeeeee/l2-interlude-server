# KB / aCis data fixes (Mobius -> retail-like Interlude)

Source of truth: aCis 409 datapack == the Lineage 2 KB; Mobius differed.

Applied by `apply_fixes.py` (one-off, already applied; kept for audit):

| Area | File | Change |
|---|---|---|
| Stakato spoil | `stats/npcs/22100-22199.xml` | 22105, 22107, 22112, 22113 spoil lists set to aCis (min/max 1, aCis chances); 22109 got the missing spoil block (730, 5448, 5489). 5 NPCs |
| Duplicate spoil entries | `stats/npcs/18200-18299.xml` (Treasure Chests 18265, 18267, 18270, 18272, 18275, 18278) | 9 duplicated item rows merged into one row each (P = 1-prod(1-p), qty range keeps expected yield) |
| Sealed S-armor recipes 656-679 | `Recipes.xml` | extra Crafted Leather (1894) / HG Suede (1885/4043) ingredients removed, qty aligned to aCis (24 recipes) |
| Draconic Bow I/II 774, 775 | `Recipes.xml` | materials set to aCis |

Deliberately not changed: Sword of Ipos (847) and Journeyman Ring (315) recipes (Mobius kept), skill trees (aCis confirms no missing rows), bulk drop differences (arrows/potions on raid minions, Life Stones, adena rates) - not clearly data errors.
