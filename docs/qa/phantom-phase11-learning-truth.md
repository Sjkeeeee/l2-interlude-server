# Phase 11 QA Report — Self-Learning Truthfulness, Recruiter/Train Fixes & Default-ON Phantoms

**Date:** 2026-12-22  
**Branch:** `codex/phantom-phase11-learning-truth-defaults` (from `main` @ `17a5db3a`)  
**Total `custom/phantom/` codebase:** 28,841 LOC across 73 Java files  
**Build:** JDK 27 (`OpenJDK 27.0.1.1+4`) `ant jar` — **BUILD SUCCESSFUL**, 0 warnings

---

## 1. Post-Phase-10 Audit Bug Closure Matrix (6/6 Resolved + Default-ON)

| # | Audit Finding | Root Cause Found | Fix Implemented | Verification |
|---|---|---|---|---|
| 1 | **P0 — Recruiter parser, premature join & live-player AI control** | `parseApplyIntent` matched `"+ "` as DD, accepted bare `"го"`, lacked negation/LFM shout rejection; `tryMatchLiveApplicant` added players to `_memberIds` before party acceptance; `PhantomRaidBossCoordinator` lacked `isPhantom` guard in `moveCpToApproach` / `driveEngagement`. | Hardened `parseApplyIntent` (negation guard, LFM shout & 2+ role-tag guard, space normalization after `+`, bare `"го"` rejected). Added `PendingLiveInvite` (20s TTL) + `syncLivePartyMembership` verifying real `Party.containsPlayer`. Added `PhantomRaidBossCoordinator.canAiCommandPlayer` + `PhantomManager.isPhantom(p)` guards in movement & engagement. | `PhantomPhase11LearningTruthTest` Bug #1a–1l (**12/12 PASS**) |
| 2 | **P0 — Train timeout counted as 7-kill clear** | `AOE_BURN` timeout transitioned to `LOOT_REST`, where `tickTrain` used `Math.max(mobsCleared, pulledCount)` and `resolveAlivePulledMobs` counted out-of-range mobs as dead. | Added `_killedMobIds` (confirmed `mob.isDead()` only), `_timedOut`, and `AOE_BURN` timeout returning `null` (ABORT). Updated `TrainProfile.recordOutcome(..., aborted)` so 0-kill/aborted pulls reset streak and never grow pull size. | `PhantomPhase11LearningTruthTest` Bug #2a–2c (**3/3 PASS**) |
| 3 | **P0 — Synthetic level-only spot profitability** | `PhantomBrain` recorded `450.0 + (level * 25.0)` XP/min and `300.0 + (level * 35.0)` adena/min on every kill regardless of actual yield. | Replaced with real per-spot session counters (`_spotSessionStartMs`, `_spotStartExp`, `_spotStartAdena`, `_spotLootValueAdena`, `_spotSpentAdena`) + `computeSpotProfitability(...)` flushed on 60s windows, town return, spot switch, or death. | `PhantomPhase11LearningTruthTest` Bug #3a–3c (**3/3 PASS**) |
| 4 | **P0 — Destroyer death double-counted & polluted `FIGHTER`** | `resolveArchetype(TITAN)` fell through to `"FIGHTER"`; `onPhantomDeath` removed the train session and called `recordTrainOutcome` (which bumped `deathsAnalyzed` & `DESTROYER` survival), then `thinkDead` called `recordDeathMistake` (which bumped `deathsAnalyzed` & `FIGHTER` survival a second time). | Mapped `ORC_RAIDER/DESTROYER/TITAN -> "DESTROYER"` and `WARLORD/DREADNOUGHT -> "WARLORD"`. Removed duplicate death/survival accounting from `recordTrainOutcome`. `onPhantomDeath` now returns `wasInLimitPrep` and passes it to `recordDeathMistake` ONCE. | `PhantomPhase11LearningTruthTest` Bug #4a–4b (**2/2 PASS**) |
| 5 | **P0 — `Frenzy`/`Guts` conflict & `>30% HP` limit threshold** | `getLimitPrepHpThresholdPct` scaled up to `35.0%` (violating Interlude XML `<player hp="30"/>`); `popDestroyerLimits` / `TITAN` profile did not enforce `PINCH` mutual exclusion between `Frenzy` (176) and `Guts` (139). | Strictly capped `getLimitPrepHpThresholdPct` to `[26.0 .. 30.0%]` and enforced `Math.min(30.0, ...)` in `evaluateNextState`. Added `selectDestroyerLimitSkill` and `isAffectedBySkill` guards in `MeleeFighterProfiles.TITAN` & `PhantomTrainFarmer` so `Frenzy`/`Guts` never overwrite each other while `Zealot` (420, `PD_UP_SPECIAL`) stacks with `Frenzy`. | `PhantomPhase11LearningTruthTest` Bug #5a–5c (**3/3 PASS**) |
| 6 | **P1 — Runtime wiring of `recordExecutedDeal` & `recordStoreOutcome`** | `recordExecutedDeal` and `recordStoreOutcome` had no live production call sites outside tests. | Wired both into `PhantomTradeNegotiator.onLivePlayerConfirmed`, `TradeList.privateStoreBuy`, and `TradeList.privateStoreSell`, plus unsold-inventory `recordStoreOutcome(itemId, false)` on `PhantomStores.close`. | `PhantomPhase11LearningTruthTest` Bug #6a–6c (**3/3 PASS**) |
| 7 | **User-Requested Default-ON Phantoms** | `Phantom.ini` shipped with `Enabled = False`, `AutoSpawnCount = 0`. | Set `Enabled = True`, `AutoSpawnCount = 60`, `PopulationPreset = stage_living` while preserving `StrictX1Economy = True`, `ChatBrain = template`, empty `GrokApiKey`, `PoliticsAllowWarOnLiveClans = False`, `FakePlayers = False`, `x1` rates, and `StartStage = D`. | `PhantomPhase11LearningTruthTest` Default-ON + all 9 invariant suites (**100% PASS**) |

---

## 2. Full-Stack Automated Test Results (474 / 474 PASS)

| Suite | Passed | Failed |
|---|---:|---:|
| `GrokBrainTest` | 25 | 0 |
| `PhantomHumanlikeAiTest` (Phase 1) | 12 | 0 |
| `PhantomPhase2CombatLodTest` (Phase 2) | 18 | 0 |
| `PhantomPhase3SocialCpTuringTest` (Phase 3) | 36 | 0 |
| `PhantomPhase4EconomyEndgameTest` (Phase 4) | 41 | 0 |
| `PhantomPhase5LivingWorldTest` (Phase 5) | 40 | 0 |
| `PhantomPhase6CognitiveAiTest` (Phase 6) | 50 | 0 |
| `PhantomPhase7ActionTrade3dTest` (Phase 7) | 54 | 0 |
| `PhantomPhase8SelfLearningTest` (Phase 8) | 69 | 0 |
| `PhantomPhase9TrainsLfpTest` (Phase 9) | 31 | 0 |
| `PhantomPhase10AuditRemediationTest` (Phase 10) | 70 | 0 |
| `PhantomPhase11LearningTruthTest` (Phase 11) | 28 | 0 |
| **TOTAL** | **474** | **0** |

---

## 3. Out-of-the-Box Default-ON Live Soak (125s + Clean SIGTERM)

- **Environment:** Isolated MariaDB (`127.0.0.1:33212`), LoginServer (`21212/9212`), GameServer (`7912`), JDK 27, `env -u DISPLAY`.
- **Config:** Untouched `dist/game/config/Custom/Phantom.ini` (`Enabled = True`, `AutoSpawnCount = 60`, `PopulationPreset = stage_living`, `StrictX1Economy = True`).
- **Observed Boot & Soak:**
  - `GameServer: Server loaded in 18 seconds.`
  - `LoginServerThread: Registered on login as Server 1: Bartz`
  - `Phantoms: enabled, 0 stored phantom characters (account #phantoms).`
  - `Phantoms: stage_living populator planned 60 phantoms (cap=39).`
  - `Phantoms: opening wave of 60 (45 within 5 min, the rest over the next 40 min).`
  - Clean `SIGTERM` shutdown persisted `data/phantom/state/phantom_memory.json` (830 bytes) and closed `L2JMobiusPool` cleanly with `Shutdown persistence outcome: no reported error`.
  - **Errors:** `0 WARNING / 0 SEVERE / 0 Exception / 0 Duplicate entry`.
