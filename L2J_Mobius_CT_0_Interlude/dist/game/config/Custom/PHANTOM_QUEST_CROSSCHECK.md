# Phantom class quest cross-check vs datapack + Dot reference

Branch: `codex/phantom-quest-crosscheck`, created from `codex/phantom-lv1-progression`.

Ground truth: the datapack quest scripts under `L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/quests/` and the village master scripts. They were compared with the phantom steps in `PhantomClassQuestData.java` and with Dot's sheet "Interlude C6 x1 quest reference" (tabs: Quests, 498 rows; Grand Master, 90 rows; Summary, 41 rows). Where Dot and the datapack disagree, the datapack wins.

Status meanings:
- **OK**: the steps match the script.
- **Fixed**: a real gap was corrected in this branch.
- **Risk**: an open stall risk remains. The quest may also have been partly fixed.

## Counts

| Status | Count | Quests |
|---|---|---|
| OK | 25 | all others |
| Fixed, no known remaining stall | 11 | 212, 217, 219, 224, 226, 228, 231, 233, 403, 405, 406 |
| Open risk | 5 | 216, 221, 227, 230, 232 |

216, 227, 230 and 232 were also fixed in part. 221 was not changed. 231 is counted as fixed; its only remaining point is that Toma moves, which is not verified live.

## Per quest

| Quest | Name | Status | Notes |
|---|---|---|---|
| Q00211 | Trial of the Challenger | OK | Cond coverage and NPC/mob ids match the script and Dot. The Raldo re-summon steps are already present. |
| Q00212 | Trial of Duty | Fixed | cond 5 now hunts 20200 and 20201. cond 11 now hunts all Leto Lizardmen 20577-20582 (before: only 20582). |
| Q00213 | Trial of the Seeker | OK | Steps match the script conds and ids. |
| Q00214 | Trial of the Scholar | OK | Steps match the script conds and ids. |
| Q00215 | Trial of the Pilgrim | OK | Steps match the script conds and ids. |
| Q00216 | Trial of the Guildsman | Fixed / risk | cond 5: Duning Keys 3128 are now hunted on Breka Orcs 20267-20271 (before: ants), and 30 keys go back to Duning 30688 before Norman. Materials remapped: 3130 from Strain/Ghoul 20200/20201, 3132 from Dead Seeker 20202, 3133 from Silenos 20168. Amber adds 20079. Risk: cond 6 needs 7 Journeyman Rings 3139 crafted by the player, and phantoms have no self-craft step. |
| Q00217 | Testimony of Trust | Fixed | cond 2 adds the other spawners, Dryad 20013 and Lirein 20036. The spawned Actea/Luell stay second in the list, so they are preferred. cond 6 was gated on the scrolls 2740-2742: a Human holding scroll 2741 never matched the ant step, and the stakato step kept matching after ichor 2754 dropped. It is now gated on 2754/2753/2752 and lists all drop mobs. cond 12 required 2752/2751, which are handed in at cond 8, so no step matched. It now talks to Kakai 30565. |
| Q00218 | Testimony of Life | OK | Steps match the script conds and ids. |
| Q00219 | Testimony of Fate | Fixed | The cond 17 hunt of guardian 27079 now stops once 3200 drops, so the phantom returns to 31850. |
| Q00220 | Testimony of Glory | OK | Steps match the script conds and ids. |
| Q00221 | Testimony of Prosperity | Risk | Steps match the script, but cond 7 gives recipe 3023 and cond 8 needs the crafted Key of the Titan 3030. There is no phantom self-craft. Dot marks some Q221 chances unconfirmed; chances do not change routing. |
| Q00222 | Test of the Duelist | OK | Steps match the script conds and ids. |
| Q00223 | Test of the Champion | OK | Steps match the script conds and ids. |
| Q00224 | Test of Sagittarius | Fixed | cond 3 adds the other ants 20079-20089. cond 6 adds Breka Orc 20269. |
| Q00225 | Test of the Searcher | OK | Steps match the script conds and ids. |
| Q00226 | Test of the Healer | Fixed | cond 13/15/17 talked to the spirits 30662-30664, which spawn nothing. They now talk to Mystery Dark Elf 30661, which spawns the spirits. cond 14/16/18: if the spirits despawn (after 300 s), the phantom now goes back to 30661, which respawns them. The 100,000 adena donation at cond 6 is optional, because refusing leads to the cond 9 branch. |
| Q00227 | Test of the Reformer | Fixed / risk | cond 7 talked to Rosheek 30668 instead of the spawned Ol Mahum Pilgrim 30732. It now talks to 30732, and asks Rosheek to respawn the pilgrim if it is missing. Risk: cond 1/2 drops count only when the mob's last hit was Disrupt Undead (1031). cond 12: Crimson Werewolf 27131 despawns if hit by a normal attack or a skill that is not allowed. The script spawns at cond 6/8 have short timers. |
| Q00228 | Test of the Magus | Fixed | At cond 5, the Rukal and Gauen branches had ungated kill steps that never reached the hand-in. They are now count-gated per item: 2850 x20, 2851 x10, 2852 x10, and 2853/2854/2855 x10 each. |
| Q00229 | Test of Witchcraft | OK | Steps match the script conds and ids. |
| Q00230 | Test of the Summoner | Fixed / risk | cond 2/3 skipped Lara's list materials. They now collect per list 3347-3351 (30 + 30), hand in at Lara, repeat until 6 Beginner's Arcana, then go to the summoners and duels. Risk: the six servitor duels count only servitor hits, and a hit by the player is a foul. Phantoms do not control a servitor in the duel. |
| Q00231 | Test of the Maestro | Fixed | The branches are tracked by the quest variables bCond/aCond/fCond, not by items. The first step kept talking to Balanki after bCond became 1. The Arin branch sent the phantom to Toma gated on Balanki's letter 2868, and to the jailer Dubabah 30672. The Filaur branch had no hunts for 20229/20233/20225. The Evil Eye Lord hunt did not stop at 2870. The steps now use quest-variable gates, go to Toma, and include the three Filaur hunts. In the Toma dialog the engine now skips the dead-end links 30556-03 and 30556-05, so it reaches TELEPORT. Residual point: Toma moves between three spots every 30 min. The phantom finds him through the spawn table, but this is not verified live. |
| Q00232 | Test of the Lord | Fixed / risk | cond 1 had only talks, so the phantom never hunted. It now has five gated chief branches with kills: Breka 20269/20270, Timak 20583-20588, Marsh Spider 20233, Monstereye 20564. Risk: the Tantus branch needs 1000 Bone Arrows 1341 and 1000 adena for the Neruga Axe Blade. |
| Q00233 | Test of the War Spirit | Fixed | The cond 1 branch gates and mobs were wrong: Porta kills were gated on Kiruna's 2902, Noble Ants were hunted for Tonar's 2888, and only 27108 was hunted for Hermodt. The Braki, Kiruna, Tonar and Hermodt branches now have the correct gates and mobs. The end of cond 1, cond 2 and cond 4 return to Seer Somak 30510. |
| Q00401 | Path of the Warrior | OK | Steps match the script. Equipping sword 1142 is already handled. |
| Q00402 | Path of the Human Knight | OK | Steps match the script conds and ids. |
| Q00403 | Path of the Rogue | Fixed | cond 2 adds the other Trackers 20035, 20045 and 20054. |
| Q00404 | Path of the Human Wizard | OK | Steps match the script conds and ids. |
| Q00405 | Path of the Cleric | Fixed | The cond 1 hunt while holding 1199 now stops once 1198 drops. |
| Q00406 | Path of the Elven Knight | Fixed | cond 1 adds 20035, 20042, 20045, 20051 and 20054 besides 20060. |
| Q00407 | Path of the Elven Scout | OK | Steps match the script conds and ids. |
| Q00408 | Path of the Elven Wizard | OK | Steps match the script conds and ids. |
| Q00409 | Path of the Elven Oracle | OK | Steps match the script conds and ids. |
| Q00410 | Path of the Palus Knight | OK | Steps match the script conds and ids. |
| Q00411 | Path of the Assassin | OK | Steps match the script conds and ids. |
| Q00412 | Path of the Dark Wizard | OK | Steps match the script conds and ids. |
| Q00413 | Path of the Shillien Oracle | OK | Steps match the script conds and ids. |
| Q00414 | Path of the Orc Raider | OK | Steps match the script conds and ids. |
| Q00415 | Path of the Monk | OK | The fist/unarmed requirement is already handled. |
| Q00416 | Path of the Orc Shaman | OK | Steps match the script conds and ids. |
| Q00417 | Path of the Scavenger | OK | Steps match the script conds and ids. |
| Q00418 | Path of the Artisan | OK | cond 2 branches to cond 3 (Gludio, the first link) or cond 8, and both have steps. At cond 9 the first dialog path ends at 31963-03 without changing cond. The next visit takes 31963-06, then 31963-07, to cond 12, so it recovers. cond 10 cannot be reached from the dialog HTML (Dot marked it unconfirmed); a step exists for it anyway. |

## Grand Master and marks

All 49 transfer plans (18 first class, 31 second class) use exactly the NPC list of their village master script; a unit check verifies this. The mark item ids in the plans and QuestDefs match the datapack and Dot's Grand Master tab. No change was needed.

## Open stall risks

1. Q00216 cond 6: the player must craft 7 Journeyman Rings (3139).
2. Q00221 cond 7/8: the Key of the Titan (3030) must be crafted from recipe 3023.
3. Q00230 cond 3: six servitor duels, where hits by the player are fouls.
4. Q00227 cond 1/2: a drop counts only if the last hit was Disrupt Undead (1031). At cond 12 the Crimson Werewolf despawns on a normal hit.
5. Q00232 cond 1, Tantus branch: 1000 Bone Arrows (1341) and 1000 adena.
6. Q00231: Toma moves between three locations, and finding him is not verified live.

Dialog choices: the engine clicks the first link it has not clicked yet, and tries the other links on later visits if nothing changed. Q00231 Toma was the case where the dead ends used up the visits; it is fixed. The other multi-choice pages checked recover on retry, for example Q00418 cond 9.

## Dot sheet vs datapack

- Every NPC id and mob id in our steps is registered by the matching quest script.
- Q00231 cond 1 lists NPC 30675 (Corpse of Kamur) and mob 20150 (King Bugbear). Dot itself calls 30675 a landmark. 20150 is spawned by the teleport but does not have to be killed, because the TELEPORT event gives the Broken Teleport Device. This is not an error, but neither one is a step target.
- Dot's solo x1 times are "?" for all 41 quests, so no harness time window was changed.
- Dot marks some Q221 drop chances and the Q00418 cond 10 alternative branch as unconfirmed. Neither affects phantom routing.
- No case was found where Dot's step content contradicted the datapack on an NPC, mob, item or cond.

## Checks

- `ant jar`: BUILD SUCCESSFUL.
- All 24 offline phantom suites pass, including PhantomLv1AndClassQuestsTest (100 passed, 0 failed).
- The missing-step self-check passes: all 41 class quests have scripted steps, and those steps cover every cond used by each real quest script.
- New unit checks cover the fixes for Q00216, Q00217, Q00219, Q00226, Q00227, Q00228, Q00230, Q00231, Q00232, Q00233 and Q00405, plus the 49 village master plans.
