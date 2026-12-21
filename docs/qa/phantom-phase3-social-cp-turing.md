# Phantom Players Phase 3: Social Interactions, Relationship Memory, Constant Parties, Procedural Crests & TuringGuard

**Branch:** `codex/phantom-phase3-social-cp-turing`  
**Date:** 2026-12-22  
**JDK:** 27.0.1.1+4 (`ant jar` — `BUILD SUCCESSFUL`)  
**Production Invariants:** `Phantom.ini Enabled = False`, `AutoSpawnCount = 0`, `ChatBrain = template`, `GrokApiKey =` (empty), `FakePlayers.ini EnableFakePlayers = False`, `Rates.ini x1`, `StartStage = D`.

---

## 1. Architecture Summary

### 1.1 Relationship Memory & Gear Inspection (`custom/phantom/social/PhantomRelationshipMemory.java`)
- Thread-safe per-`(phantomObjectId, targetPlayerObjectId)` store with bounded cap (`RelationshipMaxPairs = 16384`, automatic oldest-10% eviction, zero memory leaks).
- Tracks `sentiment` (`0.0..1.0`, default `0.50`), relationship tiers (`ENEMY < 0.25`, `COLD 0.25..0.42`, `NEUTRAL 0.42..0.60`, `FRIENDLY 0.60..0.80`, `ALLY >= 0.80`), interaction counters (`buffsReceived`, `healsReceived`, `ressesReceived`, `tradesCompleted`, `partiesShared`, `duelsFought`, `ksIncidents`, `pvpAttacksReceived`, `pksReceived`, `chatsExchanged`), and a 5-event memory ring buffer.
- `inspectPlayerGearSummary(Player)` provides null-safe Russian summaries of visible class, level, weapon (+enchant), chest armor grade (+enchant), clan, and PvP/PK/Karma state.
- Wired into `PhantomBrain` social listeners (buff/heal/res/KS/PvP/PK), `PhantomChatRouter`, `TemplateBrain` (friend greetings / rival taunts), and `GrokBrain` system prompts (preserving backwards-compatible 14-arg `Facts` constructor).

### 1.2 Live-Player Interactions (`custom/phantom/social/PhantomInteractionHandler.java`)
- Delayed (`1500..4500ms`, never 0ms) human-like reactions to live player requests, guarded by `PhantomConfig.ENABLED && PhantomConfig.INTERACTIONS_ENABLED && PhantomManager.isPhantom(target)` (zero overhead for live-to-live interactions):
  - **Party Invites (`RequestJoinParty`):** persona + sentiment + level gap (<=15) + busy checks -> delayed join or polite Russian decline.
  - **Duel Requests (`RequestDuelStart`):** `PVP_HUNTER` / `FRIENDLY` / `ALLY` high accept when HP >= 70% and out of combat -> delayed `DuelManager.addDuel` or polite decline.
  - **Trade Requests (`TradeRequest`):** persona + sentiment accept/decline + automatic 15–25s `cancelActiveTrade()` failsafe so phantoms never stay stuck in open trade windows.
  - **Clan Invites (`RequestJoinPledge`) & Friend Requests (`RequestFriendInvite`):** delayed persona/sentiment-driven responses.

### 1.3 Real Constant Parties (`custom/phantom/social/PhantomConstantPartyManager.java`)
- Forms balanced Interlude CPs (4–9 members, scaling gracefully for smaller populations) grouped by level bracket (`CpLevelGap = 9`) prioritizing Tank + Healer + Buffer + Bard + DDs across all 89 `PlayerClass` mappings.
- Designates a **Main Assist (MA)** (Tank > Melee DD > Archer > Nuker > Support); CP members coordinate targets on the MA's live target, support classes execute `PhantomCombatEngine` heals/buffs/dances/songs for CP members, and open CPs (<9) occasionally shout authentic Russian LFP lines.
- Synchronized `PhantomBrain.followLeader`, `tick`, and `stop` to prevent concurrent state races between CP formation and `PhantomTaskManager`.

### 1.4 Procedural 16×12 Clan Crests & Path Micro-Curvature (`custom/phantom/visual/`)
- **`PhantomCrestFactory.java`:** generates deterministic valid **16×12 8-bit indexed (256-color) BMP** clan crests (`1270` bytes, fits `crests.data VARBINARY(2176)`) with 7 heraldic motifs (`SHIELD`, `CROSS`, `CHEVRON`, `STRIPES`, `DIAMOND`, `SWORD`, `CROWN`) and 8 medieval palettes. Automatically assigns crests via `CrestTable.createCrest` + `Clan.changeClanCrest` in `PhantomClans`.
- **`PhantomPathHumanizer.java`:** geodata-safe lateral Bezier/arc micro-curvature (`40..130` units offset on `350..1800` unit walks in `MICRO` LOD), validated via `GeoEngine.canMoveToTarget` with seamless straight-line fallback.

### 1.5 Anti-Bot-Pattern Supervisor (`custom/phantom/PhantomTuringGuard.java`)
- Tracks synchronized 50ms decision buckets (injects `50..350ms` desync jitter on spikes), oscillation/stuck loops (auto-reroutes), rolling duplicate chat suppression across `PhantomChat.say/shout`, and solo target over-stacking (>2 solo phantoms on one mob).
- Exposes composite `humanLikenessScore (0..100)` and unified Phase 3 telemetry in `PhantomManager.summary()`.

---

## 2. Automated Verification

| Suite | Result | Details |
|---|---|---|
| `PhantomPhase3SocialCpTuringTest` | **36/36 PASS** | Relationship tiers/clamping/eviction, interaction decision matrix & 1500..4500ms delays, CP roles (89/89) + scoring + MA + brackets, 16×12 BMP crest header & uniqueness, path humanizer bounds & fallback, TuringGuard dedup/desync/overstack/score, production invariants |
| `PhantomPhase2CombatLodTest` | **18/18 PASS** | 31/31 third classes, 89/89 predecessors, 285/285 datapack skills, LOD tiers/scaling |
| `PhantomHumanlikeAiTest` | **12/12 PASS** | Personas, diurnal curve, human jitter, loot delay, PvP matrix, RU chat integrity (275 sections) |
| `GrokBrainTest` | **25/25 PASS** | OpenAI-compatible transport, prompt formatting, sanitization, timeout & fallback |

---

## 3. Isolated Live QA (MariaDB `33203`, Login `21203/9203`, Game `7903`)

### Boot A — Production Default (`Enabled = False`)
- **Startup:** Registered cleanly on LoginServer as Server 1: Bartz.
- **Phantoms spawned:** `0`.
- **Logs:** `0 WARNING / 0 SEVERE`.
- **Shutdown:** Clean `SIGTERM` exit.

### Boot B — ZBT Soak (`Enabled = True`, `AutoSpawnCount = 40`, 70s soak)
- **Startup & Active:** 40 phantoms restored (29 lvl 1, 10 lvl 20, 39 active at 60s snapshot), `decision CPU 0.37% of one core`.
- **Constant Parties:** `cp[count=2 members=18 formed=2 lfp=0]`.
- **Procedural Clan Crests:** `crests[1]` (`DB_CLANS=1`, `DB_CRESTS=1`, exact `1270` bytes 16×12 8-bit BMP persisted in `crests` table).
- **TuringGuard:** `turing[score=94 desyncs=10 chatDedup=1 unstucks=0 overstack=0]`.
- **LOD & Combat:** `lod[enabled=true micro=0 meso=0 macro=38 realPlayers=0]`, `combat[evals=63 skills=5]`, `stuck=0 badPlaces=0`.
- **Logs:** `0 WARNING / 0 SEVERE / 0 Exception`.
- **Shutdown:** Clean `SIGTERM` exit.
