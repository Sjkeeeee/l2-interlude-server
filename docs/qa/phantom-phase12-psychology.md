# Phase 12 QA — Phantom Psychology, Attention, Fatigue, Individual Traits & Emotional State

**Date:** 2026-12-22  
**Branch:** `codex/phantom-phase12-psychology-attention`  
**JDK:** 27.0.1.1+4 (`ant jar` — 0 warnings)

---

## 1. Architecture Summary

Phase 12 replaces artificial random RNG mistake coin-flips (which compound catastrophically across repeated checks) with a deterministic, event-driven cognitive & emotional engine (`PhantomPsychologyEngine`) wired directly into live gameplay:

- **Stable Per-Phantom Personality Traits (`PsychologyTraits`):** Deterministically seeded from character identity (`patience`, `greed`, `caution`, `riskAppetite`, `baselineConfidence`, and `SetbackCopingStyle`: `REDUCE_PULL`, `SWITCH_SPOT`, `SEEK_HEALER`).
- **Dynamic Cognitive & Emotional State (`PsychologyState`):**
  - `fatigue` (0.0–1.0): accumulates during `COMBAT_GRIND` / `TRAIN_FARM`, recovers during `REST_SIT`, `TOWN_REST`, `SHOP_IDLE`, and offline gaps across restarts.
  - `focus` / attention (0.25–0.98): degrades smoothly under high fatigue + multi-mob/multi-ally/PvP cognitive load.
  - `confidence` (0.05–0.98): grows on kills, train clears, big drops/boss kills, and good trades; drops on deaths, train aborts, and KS losses; drifts back toward baseline during town rest.
  - `EmotionalState`: `CALM`, `FOCUSED`, `EUPHORIC`, `TENSE`, `FRUSTRATED`, `TIRED`.
- **Hard Survival Safety Invariant:** `computeReactionDelayMs(..., isEmergencySurvival=true)` NEVER delays or skips critical survival heals or emergency saves.
- **Live Gameplay Integration:**
  - `PhantomBrain`: psychology tick + load tracking, bounded reaction cadence scaling (with emergency survival bypass), situational kite perception drift (still GeoEngine validated), fatigue-driven town breaks, caution/greed rest-threshold offsets, KS yielding, and train setback reactions.
  - `PhantomTrainFarmer` & `PhantomPartyRecruiter`: individual pull-size modulation and three distinct Destroyer/Warlord responses after 2+ train deaths/aborts (`REDUCE_PULL` shrinks pull size, `SWITCH_SPOT` rotates room/spot, `SEEK_HEALER` opens a healer-support LFP session via `openHealerSupportSession`), while preserving Phase 11's `<= 30%` limit-prep cap and `Frenzy`/`Guts` mutual exclusion.
  - `PhantomTradeNegotiator`, `PhantomMarketPricing`, `PhantomStores`: `greed` and `patience` modulate buyback offers, private store ask multipliers, and hold durations.
  - `PhantomChat`: subtle non-toxic emotional tone modulation (`TIRED` brevity, `FRUSTRATED` terse/civil, `EUPHORIC` upbeat).
  - `PhantomMemoryPersistence` (Schema v3): persists and restores per-phantom psychology state with offline fatigue recovery; 100% backward-compatible with v1 and v2 snapshots.
  - `PhantomConfig` / `Phantom.ini` & `AdminPhantom` / `PhantomInspector`: `PsychologyEnabled = True`, `//phantom mind [name]` / `//phantom psychology [name]`, plus telemetry & status summaries.

---

## 2. Full-Stack Automated Test Results (515 / 515 PASS)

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
| `PhantomPhase12PsychologyTest` (Phase 12) | 41 | 0 |
| **TOTAL** | **515** | **0** |

---

## 3. Isolated 120-Second Default-ON Live Soak

- **Environment:** Temporary MariaDB (`127.0.0.1:33214`), LoginServer (`21214/9214`), GameServer (`7914`), JDK 27, `env -u DISPLAY`.
- **Config:** Untouched `dist/game/config/Custom/Phantom.ini` (`Enabled = True`, `AutoSpawnCount = 60`, `PopulationPreset = stage_living`, `StrictX1Economy = True`, `PsychologyEnabled = True`).
- **Observed Boot & Soak:**
  - `GameServer: Server loaded in 12 seconds.`
  - `LoginServerThread: Registered on login as Server 1: Bartz`
  - `Phantoms: stage_living populator planned 60 phantoms (cap=39).`
  - `Phantoms: opening wave of 60 (45 within 5 min, the rest over the next 40 min).`
  - Clean `SIGTERM` shutdown persisted `data/phantom/state/phantom_memory.json` (**6.2 KB**, `schema_version: 3`, **28** live phantoms tracked with distinct confidence/focus/fatigue/mood states — e.g. `Kira87`: `mood=FOCUSED`, `fatigue=0.0068`, `focus=0.9572`, `confidence=0.7594`, `rKills=1`, `sessMin=0.55`) with `Shutdown persistence outcome: no reported error`.
  - **Errors:** `0 WARNING / 0 SEVERE / 0 Exception / 0 Duplicate entry`.
