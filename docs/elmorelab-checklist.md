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
| Live seed sale, harvest and crop settlement | OK | Isolated Gludio test with a castle owner and accelerated manor periods. One Dark Coda yielded two Stem, with no same-manor fee. MariaDB confirmed the inventory, procurement balance and next-period rollover. |
| Seed income and unused crop budget | OPEN | Mobius credits the treasury immediately. aCis deducts applicable tax and tribute from seed income and credits the treasury at midnight. See the task 20 entry in `HANDOFF_LOG.md`. |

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
| Wait before teleport 120 s (aCis 30 s) | FIXED (step 4) | OlympiadWaitTime 30 as in aCis (Mobius accepts 120/60/30/15/5) |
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
| Left as is (no confirmed retail value): MaxRunSpeed 250, MaxEvasion 250, MaxPCrit 500, MaxMCrit 200 (old L2J Interlude caps); /time shows server time | | | OPEN |

# Roadmap step 3: sieges, clan halls, epic bosses (live tests 9 Dec 2026, bot clients + GM chars)

## 8. Castle sieges
| Item | Status | Evidence / change |
|---|---|---|
| Siege day/hour | FIXED | SiegeSchedule.xml: Saturday 18:00 for Gludio, Dion, Innadril, Aden, Rune (1,2,5,8,9); Sunday 18:00 for Giran, Oren, Goddard, Schuttgart (3,4,6,7). Same as aCis Siege.setNextSiegeDate (Mobius had Sunday 16/20). Live: after //endsiege the next siege was set to Sat Dec 26 18:00 |
| Lord changes the siege hour (16:00 or 20:00, once, within 24 h of the previous siege) | FIXED (new) | Chamberlain "Manage the next siege time" (siegetime-01..05 ported from aCis). Live: lord SgAtk 18:00 -> 20:00 OK, second try refused ("cannot be changed once it is set") |
| Registration | OK | Clan level 3 refused (sysmsg 645), level 4 accepted; defender request pending -> approved by the owner (0xA5). Registration closes 24 h before |
| Doors and walls HP/defence | FIXED | Doors.xml: 429 castle doors set to retail L2OFF / aCis values (outer gate 253200 HP, pDef 644, mDef 518; wall 543072; inner gate 126600). Mobius was 2.5x higher. Live: values on DoorStatusUpdate; attacking the gate lowers its HP |
| HQ flag (skill 247) | OK | 300 Gemstone C used, flag 35062 spawned inside the HQ zone; refused outside it ("cannot set up a base here") |
| Seal of Ruler (engrave) | OK | 180 s cast by the clan leader on the artifact, defenders warned (287), ownership changed mid-siege (285), //endsiege -> 291 victory |
| Clan reputation at siege end | FIXED | Interlude/aCis: +1000 for the winner, -1000 for the clan that lost the castle, +500 for a successful defence. Mobius gave min(1500, loser's score), so 0 to the winner when the loser had 0 (seen live: "+0 points"). Mobius also never cleared the former owner, so a successful defence in the next siege counted as a capture (seen live: +1000 instead of +500). The former owner is now set at siege start. Clans below level 5 get no reputation (as in aCis) |
| Taxes | FIXED | The tax rate set by the lord now applies from midnight, as the chamberlain text says (it applied at once before). The tax screen shows the real "tomorrow" rate. Live: set 12% -> today 0%, tomorrow 12% |
| Treasury | OK | Live deposit 500k / withdraw 200k: vault shows 300,000 |
| Chamberlain doors, crown | OK | Outer/inner gates open and close (DoorStatusUpdate), Lord's crown 6841 given once |
| Mercenaries | FIXED | Ticket limits and Seal of Strife rules from aCis castles.xml: per-type limits (e.g. 5 sword mercenaries), Dawn/Dusk-only tickets. Placing only in Seal Validation, gives the right message. Live (Validation, Strife unclaimed): 5x 3960 placed, 6th refused (656); Dusk-only 6175 refused (1195); spacing check (657) |
| Wyvern | OK | Wyvern Manager 35101: lord on a level 55 strider with 10 B crystals -> wyvern; without crystals refused (wyvernmanager-06) |
| Siege guards / golems | OK (spawn) | Guards spawn from castle_siege_guards; golem/ballista combat not scripted beyond Mobius defaults |
| Teleporter mercenary tickets, outer door upgrade prices (Mobius 3/4/5M vs aCis 300/400/500k) | OPEN | No reliable retail source; left as is |

## 9. Manor (live run)
| Item | Status | Evidence / change |
|---|---|---|
| Approve/refresh cycle | OK + FIXED | Live with a short cycle: lord set seeds (5016 x100 at 10) and crops (5073 x100 at 100) -> at approve the treasury paid 10500 (seed reference price + crop funds) -> at refresh they became the current period. Fixed: booting a few minutes after any full hour after 20:00 (e.g. 21:03) started in "approved" mode, so the lord could not edit that night. Fixed: a castle with too little money still ran the manor (wrong "&&") |
| Buy seed, sow, harvest | OK | Bought 5 seeds for 50 adena from Manor Manager 35103. Sowing works (889) with a level-12 character; a level-76 character always fails, because the chance drops with the level gap, as in retail. Harvester targets the corpse. Selling crops to the manager: OPEN (not tested) |

## 10. Olympiad (live match)
| Item | Status | Evidence |
|---|---|---|
| Non-class match between two nobles (Duelist 78) | OK | Registration through the Grand Olympiad Manager. 120 s countdown, teleport to the stadium, 60 s preparation, fight, "OlyA wins", +3 / -3 points (1657/1658), back to town after 40 s. Minimum participants were set to 2 for the test only |

## 11. Clan halls
| Item | Status | Evidence / change |
|---|---|---|
| Auction minimum bids, lease, deposit | OK | Same as aCis clanHalls.xml |
| Siege clan halls (Fortress of Resistance, Devastated Castle, Bandit Stronghold, Wild Beast Reserve, Fortress of the Dead, Rainbow Springs) | OK (code) | Scripts present, schedule "14;0;0;12;0" = aCis. Not run live (time budget) |
| HP/MP/buff functions | FIXED | Feature.ini AltClanHallMpBuffFree True -> False: buffs cost the buffer's MP, as in retail |
| Function fee levels | OPEN | Mobius uses the classic L2J level table, aCis uses its own deco table; left as is |
| Fortresses | OK | Not present in CT_0 (no fortress manager) |

## 12. Grand bosses
| Boss | Status | Evidence / change |
|---|---|---|
| Respawn configs | OK | GrandBoss.ini = aCis (QA 36+-17, Core 60+-23, Orfen 48+-20, Zaken 60+-20, Baium 168+-48, Antharas/Valakas 264+-72, Frintezza 48+-24, Sailren 36+-24); van Halter raidboss_spawnlist 36 h +- 24 h = aCis |
| Queen Ant, Core, Orfen, Zaken | OK | Live kill -> grandboss_data status DEAD and respawn time inside the random window (QA +39 h, Core +65 h, Orfen +67 h, Zaken +60 h). QA kill (level-42 GM): adena + 280/380/438/1125/851; Zaken kill (level 62): adena, 204, 633, Zaken's Earring 6659 |
| Antharas, Baium | FIXED | The respawn time was only kept in memory (DB respawn_time NULL after the kill), so after a crash the boss came back at once (seen live: after a restart Baium was set back to alive). Now saved at death; GrandBossManager also saves the timer when the boss object is gone. Live: Baium kill -> respawn +136 h in the DB |
| Valakas | OK | Kill -> DEAD, respawn +333 h saved |
| Sailren | OK | Respawn saved in a global variable |
| Entry, AI phases, teleport-out | OK (earlier PRs #7/#8) | Antharas 29066-68, Valakas AI, Frintezza entry already checked against aCis |
| ServerStage seal/unseal | FIXED | Unsealing a stage no longer forces "mobile + AI on" on every boss: Npc keeps the script's own flags while sealed and puts them back. Before, Core/QA larva/nurses would start walking and a sleeping Antharas would wake. Live: Core stayed immobile through stage C -> D |
| Deep-blue drop rule | NOTE | A level-80 GM killing QA or Orfen gets only adena: the drop chance falls with the level gap, as in aCis/retail |

## 13. Rates, balance and configs (roadmap step 4)
Default is retail x1. Reference: aCis rev 409 configs. Presets: `config/presets/x1|x3|x7` + `apply_preset.bat/.ps1/.sh`.

### Rates at x1 (Rates.ini, all reviewed)
| Item | Value | Note |
|---|---|---|
| EXP, SP, party bonus, drop/spoil/raid/herb chance and amount, quest reward (EXP/SP/adena/items), quest item drop amount | 1 | Unchanged from retail. Adena amount 1, epic jewelry (6656-6662, 8191) fixed at 1 by item id |
| Manor (RateDropManor), pet exp, sin eater, extractables, siege guard price, fishing | 1 | Retail |
| DynamicExpRates.xml | all 1 | Disabled by itself (it only replaces RateXp when some level is not 1). Presets do not touch it |
| Vitality | off | Player.ini EnableVitality False (not in Interlude) |
| BossDropEnable | False | Custom extra boss drop off |

### Non-retail features, state by default
| Feature | State | Where |
|---|---|---|
| Champion mobs | OFF | Custom/ChampionMonsters.ini ChampionEnable False |
| Wedding | OFF | Custom/Wedding.ini |
| Premium / PC cafe points / vote-style bonuses | OFF | Custom/PremiumSystem.ini EnablePremiumSystem False, PcCafeEnabled False |
| Custom community board (buffs, teleports, shop, premium) | OFF | CustomCommunityBoard False; the plain retail board `_bbshome` stays (EnableCommunityBoard True) |
| Scheme buffer NPC, GM shop NPC, global gatekeeper, Nobless/Delevel masters, Rebirth, Transmog, Banking, Sell buffs, Free mounts, Faction (GvE), FakePlayers | OFF | The NPC templates in data/stats/npcs/custom are loaded but not spawned anywhere (only FakePlayers.xml spawns them, and that system is off); the matching .ini switches are False |
| Auto-loot (items, adena, herbs, raids), AutoPlay, AutoPotions, offline play, captcha, PvP/PK item rewards, PvP announce, change password, online command | OFF | Player.ini AutoLoot* False; Custom/*.ini |
| Free teleport | retail | Gatekeepers are free up to level 40 (MaxFreeTeleportLevel 40, as in Interlude); CommunityEnableTeleports only matters if the custom board is on |
| Offline trade and offline craft | ON (kept on purpose) | Custom/OfflineTrade.ini. Common on x1 servers, no effect on balance. Set OfflineTradeEnable = False to remove it |
| Random monster spawn offset (150 units) | FIXED -> OFF | Custom/RandomSpawns.ini EnableRandomMonsterSpawns False (mobs spawn on their retail points) |
| Item auction | FIXED -> OFF | General.ini AltItemAuctionEnabled False (not in Interlude) |
| Private store slots | FIXED | Player.ini 5 (dwarf) / 4 (others) for sell and buy, as aCis `MaxPvtStoreSlots` |
| Olympiad wait before teleport | FIXED | Olympiad.ini OlympiadWaitTime 30 as aCis `OlyWaitTime` |
| Seasonal events (Christmas, Heavy Medal, L2 Day) | OFF | Their `active` dates are in 2006/2007/2016, they never run |
| Stat caps (MaxRunSpeed 250, MaxEvasion 250, MaxPCrit 500, MaxMCrit 200, MaxPAtk/MAtk) | left | As requested |

### Drop scaling above x1 (code)
At x1 the single-roll retail group logic (PR #22) runs. At any other rate the Mobius per-item logic runs: item chance x group chance x rate, so the expected drops per group are rate x retail (no extra multiplication). Problem found: a chance above 100% was just capped, so a 100% item at x3 still gave 1 item unless the amount rate was also raised, and raising both gave rate squared. Fixed in `NpcTemplate`: when item chance x rate exceeds 100%, the whole part gives that many copies and the remainder is rolled (aCis behaviour), for grouped drops, plain drops and spoil. At x1 nothing changes (chance never exceeds 100%). Presets therefore scale chance only; adena (always 100%) uses its own amount multiplier `DropAmountMultiplierByItemId 57,R`.

### Presets
| Preset | EXP/SP | Drop chance | Adena | Spoil chance | Quest reward EXP/SP/adena | Raid drop | Pet / sin eater exp |
|---|---|---|---|---|---|---|---|
| x1 (default) | 1 | 1 | 1 | 1 | 1 | 1 | 1 |
| x3 | 3 | 3 | 3 | 3 | 2 | 1 | 3 |
| x7 | 7 | 7 | 7 | 5 | 3 | 1 | 7 |

Presets only write keys of `Rates.ini` (merge, other keys and comments stay). Stage caps (`Custom/ServerStage.ini`) are never touched, so D/C/B/A/S level caps and grade locks work the same at every rate. Quest item drop amount stays 1 in all presets (Quest.giveItems also multiplies one-off quest items, which would break quest steps). The boot logs one line `Rates: EXP x.. SP x.. drop chance x..` for checking.
