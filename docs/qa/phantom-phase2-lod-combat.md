# Phantom Players Phase 2: Proximity LOD & 31-Class Strategy–Trigger–Action Combat Engine

**Branch:** `codex/phantom-phase2-lod-combat`  
**Date:** 2026-12-22  
**JDK:** 27.0.1.1+4 (`ant jar` — `BUILD SUCCESSFUL`)  
**Production Invariants:** `Phantom.ini Enabled = False`, `AutoSpawnCount = 0`, `ChatBrain = template`, `GrokApiKey =` (empty), `FakePlayers.ini EnableFakePlayers = False`, `x1`, `StartStage = D`.

---

## 1. Architecture Summary

### 1.1 Proximity Level-of-Detail (`PhantomLodManager`)
- **File:** `custom/phantom/PhantomLodManager.java`
- **Config (`PhantomConfig.java` + `dist/game/config/Custom/Phantom.ini`):**
  - `LodEnabled = True`
  - `LodMicroRadius = 3000`
  - `LodMesoRadius = 9000`
  - `LodMesoTickMultiplier = 2.5`
  - `LodMacroTickMultiplier = 5.5`
- **Tiers:**
  - **`MICRO`:** Distance `<= 3000` from any live non-phantom player (same instance), OR phantom is in PvP (`pvpFlag > 0` / active attacker), Olympiad, Siege, or in a party with a live player. Full tick cadence (1.0×), full combat triggers, backstab positioning, ranged kiting.
  - **`MESO`:** Distance `<= 9000`. Scaled tick cadence (2.5×), normal class combat engine without expensive micro-positioning rules.
  - **`MACRO`:** Distance `> 9000` or no live players online. Coarse tick cadence (5.5×), lightweight combat loop for 300–500 phantoms on minimal CPU.
- **Lock-free snapshot:** `PhantomTaskManager` refreshes an immutable `List<RealPlayerPoint>` every 1.5s; per-phantom tier lookup is `O(realPlayers)` with atomic `micro / meso / macro` counters exposed in `PhantomManager.summary()`.

### 1.2 Strategy–Trigger–Action Combat Engine (`custom/phantom/combat/`)
- `CombatContext.java`: immutable per-tick snapshot (HP/MP/CP %, target state, spoil/sweepable flags, casting state, rear-cone `isBehindTarget`, party triage targets, servitor HP %, force/sonic charges, active cubics).
- `CombatTrigger.java`, `CombatAction.java`, `CombatRule.java`: prioritized rule model (`EMERGENCY=1000` → `RESURRECT=900` → `HEAL_TRIAGE=850` → `DISPEL=800` → `INTERRUPT=750` → `DEFENSIVE=700` → `SUMMON_SUPPORT=650` → `POSITIONING=600` → `PARTY_BUFF=550` → `DEBUFF=500` → `BURST=450` → `PRIMARY_SKILL=400` → `SUSTAIN=350` → `SELF_BUFF=300` → `TOGGLE=200`) with per-rule cooldowns, MP floors, and `microOnly` gating.
- `CombatHelpers.java`: verified Interlude casting, missing buff/debuff checks, toggle upkeep, HP/CP/MP potion usage, and geodata-validated behind-target positioning.
- `CommonSurvivalStrategy.java`: shared emergency HP/CP/MP potion rules.
- `PhantomCombatEngine.java`: evaluates `CommonSurvivalStrategy` + class `CombatStrategy` in priority order, tracks per-phantom cooldowns and combat telemetry (`evals`, `skills`, `heals`, `spoils`, `sweeps`, `dancesSongs`, `backstabs`, `summons`, `potions`), wired into `PhantomBrain.attack(...)` and `PhantomBrain.thinkFarm(...)` (including `Sweeper` on dead spoiled mobs).

### 1.3 Complete 31 Interlude Class Profiles (`custom/phantom/combat/profiles/`)
All **31** Interlude 3rd-class IDs (`88..118`) have dedicated combat profiles, and all **89/89** `PlayerClass` enum values (0th/1st/2nd/3rd classes) are mapped in `PhantomClassRegistry.java`:
1. **Daggers (3):** Adventurer (TH), Wind Rider (PW), Ghost Hunter (AW) — `DaggerProfiles.java`
2. **Archers (3):** Sagittarius (HE), Moonlight Sentinel (SR), Ghost Sentinel (PR) — `ArcherProfiles.java`
3. **Tanks (4):** Phoenix Knight, Hell Knight (DA), Eva's Templar (TK), Shillien Templar (SK) — `TankProfiles.java`
4. **Melee Fighters (5):** Duelist, Dreadnought, Titan, Grand Khavatari, Maestro — `MeleeFighterProfiles.java`
5. **Spoiler (1):** Fortune Seeker (BH / Scavenger) — `SpoilerProfile.java`
6. **Nukers (4):** Archmage, Soultaker (Necro), Mystic Muse (SpS), Storm Screamer (SH) — `NukerProfiles.java`
7. **Summoners (3):** Arcana Lord, Elemental Master, Spectral Master — `SummonerProfiles.java`
8. **Healers (3):** Cardinal, Eva's Saint (EE), Shillien Saint (SE) — `HealerProfiles.java`
9. **Buffers & Bards (5):** Hierophant, Spectral Dancer (BD), Sword Muse (SWS), Dominator (OL), Doomcryer (WC) — `BufferBardProfiles.java`

All **285** referenced skill IDs across all 31 profiles were programmatically verified against `dist/game/data/stats/skills/*.xml` (`0` missing).

---

## 2. Automated Verification Results

| Harness | Result | Key Checks |
|---|---|---|
| `tools/qa/phantom/PhantomPhase2CombatLodTest.java` | **18/18 PASS** | 31/31 3rd-class profiles, 89/89 `PlayerClass` mappings, 285/285 skill IDs in XML datapack, Healer/Spoiler/Dagger/Titan/Bard/Necro/Tank/Summoner/Archer priority triggers, LOD transitions/scaling/counters, production invariants |
| `tools/qa/phantom/PhantomHumanlikeAiTest.java` (Regression) | **12/12 PASS** | Persona determinism, diurnal curve, human jitter, loot delay, PvP matrix, kite contract, chat typing delay, Russian templates, production defaults |

---

## 3. Isolated Live Server QA (MariaDB 33202 + LoginServer 21202/9202 + GameServer 7902)

### Boot A — Production Default (`Phantom.ini Enabled = False`)
- **Startup:** Registered on LoginServer cleanly (`BOOT_A_READY=1`).
- **GameServer Warnings/Severe:** `0 WARNING / 0 SEVERE`.
- **Phantoms Spawned:** `0`.
- **Shutdown:** Clean `SIGTERM` exit.

### Boot B — ZBT Soak (`Enabled = True`, `AutoSpawnCount = 35`, 70s)
- **Startup:** Registered on LoginServer cleanly (`BOOT_B_READY=1`).
- **GameServer Warnings/Severe:** `0 WARNING / 0 SEVERE`.
- **Population:** `active=34 pending=1 failed=0`, all 5 races represented (`DARK_ELF/F=7, DARK_ELF/M=2, DWARF/F=6, ELF/F=5, HUMAN/F=4, HUMAN/M=3, ORC/F=5, ORC/M=2`), 5 personas active.
- **Activity:** `states={TOWN=12, FARM=22} kills=16 deaths=0 pickups=16 trips=22 stuck=0 badPlaces=0`.
- **LOD Telemetry:** `lod[enabled=true micro=0 meso=0 macro=34 realPlayers=0]` — automatic `MACRO` scaling held decision CPU to **0.17% of one core** (`140` decisions across 34 active phantoms).
- **Combat Engine Telemetry:** `combat[evals=34 skills=5 heals=0 spoils=0 sweeps=0 dancesSongs=0 backstabs=0 summons=0 potions=0]`.
- **Shutdown:** Clean `SIGTERM` exit.
