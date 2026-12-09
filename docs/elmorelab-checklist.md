# Elmorelab checklist (roadmap step 2): Interlude content vs retail / aCis rev 409

Branch `elmorelab-audit` -> PR #22. Reference: aCis rev 409 (`/workspace/l2-audit/acis-ref`), quest bot results T-19 (`/workspace/l2-audit/swarm/t19`).
Live tests: box runtime, GM test char ElmGM, test client `phantom-port/client` (logs in `/workspace/l2-audit/elmorelab/`). DB restored to clean (0 chars) afterwards.
Status: OK = matches retail/aCis, FIXED = changed in PR #22, OPEN = not done / needs a live player.

## 1. Class transfers, noblesse, subclass
| Item | Status | Evidence |
|---|---|---|
| 1st class change (all races, 18 transitions: level 20 + item) | OK | Parsed `village_master/*Change1` tables vs aCis `FirstClassChange`: same classes, levels and items; 15 D-grade coupons |
| 2nd class change (31 transitions: level 40 + 3 marks) | OK | `*Change2` vs aCis `SecondClassChange`: same marks for every class; 15 C-grade coupons |
| 3rd class sagas 70-100 | OK | 28/31 pass in T-19; 81, 95 = harness never spawned guardians; 92 checked live (below) |
| Saga guardian step (cond 6, 10 Guardians of Forbidden Knowledge) | OK (+cleanup) | Live: saga 92 on Elemental Summoner lvl 76, 10 kills of 27215 -> cond 7 + Resonance Amulet 7321 (`saga92.log`, again after the change `saga92b.log`). T-19 failure was the harness. Code now uses the right quest state and clears the kill counter (as aCis) |
| Noblesse chain 241 -> 242 -> 246 -> 247 | OK | T-19 PASS all four (sub chain), noble granted |
| Subclass: add/change/cancel, lvl 75, Fate's Whisper (234) or Mimir's Elixir (235), max 3, race rules, no Overlord/Warsmith | OK | `VillageMaster` checks = aCis (`Q00234`/`Q00235`, level 75 on all classes, MAX_SUBCLASS 3, elf/dark elf exclusion); T-19: 234, 235 PASS, subclass added on SwBot005 |

## 2. Failed quests from T-19 (bot limitation vs server bug)
| Quest | Verdict | Why |
|---|---|---|
| 220, 221, 223 | bot | Drop/kill counters were still rising (e.g. 3218 12/20, 3274 9/10) when the bot hit its kill cap; scripts = aCis |
| 225 | bot | Torn Map Pieces are consumed into Solt/Makel maps (2801 drops back to 0); bot counted the wrong item. Script = aCis (50%, Road Scavenger / Hangman Tree) |
| 227 | bot | Ripped Diary only drops when the Nameless Revenant was hit by Disrupt Undead (`isScriptValue(1)`), same as aCis; bot doesn't cast it |
| 403 | bot | Stolen items need Neti's bow/dagger equipped at the kill (same as aCis); bot fought without it |
| 230 | bot | Needs summon duels (servitor vs servitor) |
| 214 | bot | Jurek's components = aCis (50% each, same mobs); bot used other mobs; Valkon dialog branch order |
| 216 | bot | Accept needs 2000 adena; Pinter wants 70 Amber Beads first (dialog order) |
| 231 | bot | Toma teleports between spots; bot looked at the old spot |
| 417 | bot | Bronk/Zimenf/Shari order is random per quest (`id` var), identical to aCis |
| Sagas 81, 95 | bot | Guardians spawn only at the Valley of Saints / Rune spots; harness didn't reach them. Same code path as 92 (live OK) |
| Saga 92 | OK | Live test above |
No server bug found in the quest scripts.

## 3. Manor
| Item | Status | Evidence |
|---|---|---|
| Periods (refresh 20:00, approve 06:00, maintenance 6 min, save rate 2h) | OK | `General.ini` = aCis `clans.properties` |
| Seeds/crops data | OK | Boot: "CastleManorManager: Loaded 258 seeds. Manor data loaded." |
| Live seed sale/harvest | OPEN | Needs a castle owner + a full manor day; not run |

## 4. Seven Signs
| Item | Status | Evidence |
|---|---|---|
| Periods (Monday 18:00, 15 min recruit, competition/validation weeks) | OK | `SevenSigns` constants = aCis; boot: competition period, next change Mon 18:00 |
| Registration fee (Dawn 50,000 adena or Lord's approval 6388), seal stones 3/5/10 | OK | `Feature.ini` + constants = aCis |
| Festival of Darkness timings | OK | All festival values = aCis; boot "first Festival cycle begins in 2 minutes" |
| Mammon merchant/blacksmith only for the winning cabal in seal validation | FIXED | `StrictSevenSigns = True` (Mobius had False; retail = True) |
| Catacombs/Necropolis access by seal (not always open) | OK | `AltOpenCatacumbs/Necropolis = False` |
| Seal effects: Avarice, Gnosis, Strife (gate defence 1.1/0.8) | OK | Same values as L2J/aCis |

## 5. Olympiad
| Item | Status | Evidence |
|---|---|---|
| Monthly period, 18:00-00:00 daily, 6 min fights, 18 start points, +3 weekly, 5 classed / 9 non-classed, max 10 points, hero points 300 | OK | `Olympiad.ini` = aCis `events.properties`; boot log period/weekly change |
| Hero selection (>= 9 fights, >= 1 win, by points) | OK | SQL in `Olympiad.java` |
| Points per fight: at least 1 (aCis clamp), tie uses the match divider (3 classed / 5 non-classed) | FIXED | `OlympiadGame.java` |
| Wait before teleport 120 s (aCis 30 s) | OPEN | Mobius only accepts 120/60/30/15/5; retail value not confirmed, left 120 |
| Live match | OPEN | Needs two nobles online at 18:00-00:00 |

## 6. Basic services
| Item | Status | Evidence |
|---|---|---|
| Drop groups (categories) | FIXED | Mobius rolled every item of a group again with its cumulative chance, so a group dropped 2-3x more than its chance (wolf 5% group -> ~13.6%). Now as aCis/retail: one roll for the group, one item by weight (x1; custom rates keep the old path). Live: 600 wolves, 5.01% group gave 31 items (5.2%), Short Bow 0.8% (data 1.04%) (`drops1.log`) |
| Level-gap drop penalty | OK | Mobius 100% -> 10% between 5 and 10 levels = aCis `1 - 0.18 * (diff - 5)`; seen live (GM levelled to 11: adena ~61%) |
| Clan create / level 1-5 SP | FIXED | Mobius 20k/100k/350k/1M/2.5M SP -> Interlude 30k/150k/500k/1.4M/3.5M (aCis), html fixed (also level 6-8: 10k/20k/40k reputation, 30/80/120 members). Live: create clan, lvl 1 took 30,000 SP, lvl 2 refused at 149,999 SP, accepted at 150,000 (`clan.log`, `clan2.log`) |
| Clan levels 6-8, clan skills | FIXED | Config = aCis; 63/64 clan skills = aCis, Clan Spirit (371) needed Memento Mori (8160) -> Nonliving Nucleus (8169) as aCis |
| Warehouses | OK | Slots 120/100/200 = aCis |
| Freight | FIXED | 200 -> 20 items (aCis/L2J Interlude) |
| Enchant (safe +3, full armor +4, 70%/40% weapons, 0.66^n armor) | OK | `EnchantItemGroups.xml` already follows aCis |
| Augmentation (Life Stones) | OK | Chances = aCis, retail colour chances, 22640 augmentations loaded |
| Soulshots, recipes (50/50), crafting | OK | Config = aCis |
| Pets: wolf (Q419), hatchlings (Q420-421), strider -> wyvern | FIXED | Wyvern fee 25 -> 10 B crystals (aCis), strider level 55 OK. Live wyvern not tested (needs castle lord) |
| Fishing | OK | 278 fish, 6 rods, 8 fishing monsters, championship on |

## 7. Config differences Mobius vs retail Interlude
| Setting | Was | Now | Source |
|---|---|---|---|
| RespawnRestoreHP | 65 | 70 | aCis 0.7 |
| PlayerSpawnProtection | 600 s | 0 | GE feature, aCis 0 |
| AltKarmaPlayerCanShop | True | False | aCis |
| ShowEffectMessagesOnLogin | False | True | Mobius comment "Retail: True" |
| MaximumFreightSlots | 200 | 20 | aCis |
| StrictSevenSigns | False | True | retail |
| Rates | x1 | x1 (unchanged) | |
| Left as is (no confirmed retail value): private store slots 4/3 sell, 5/4 buy (aCis 5/4); MaxRunSpeed 250, MaxEvasion 250, MaxPCrit 500, MaxMCrit 200 (old L2J Interlude caps); OlympiadWaitTime 120; offline trade on (custom, popular on x1); Random monster spawn offset 150 (Mobius); /time shows server time | | | OPEN |
