# Phase 7 QA Report — Action-Driven Chat, Live `/trade` Negotiation & 3D Spatial Choreography

**Date:** 2026-12-22  
**Branch:** `codex/phantom-phase7-action-trade-3d`  
**Build:** JDK 27 (`jdk-27.0.1.1+4`), `ant jar` — `BUILD SUCCESSFUL` (0 warnings, 0 errors)

---

## 1. Summary of Changes

1. **`custom/phantom/chat/PhantomChatActionBridge.java` (Action-Driven Chat Bridge)**
   - **Natural Russian/English intent detector** (works in both `template` and `grok` modes without any external API): recognizes `BUFF`, `HEAL_RES`, `PARTY`, `DUEL`, `FOLLOW`, and `GEAR_STATUS` requests and executes real delayed (`1.2..3.5s`) in-world actions (buffing 1–3 known targetable Interlude buffs, healing/ressing, party invite/join, 1v1 duel, 30–60s follow-leader, or factual level/class/weapon+enchant/Utility-AI-goal status replies).
   - **Structured `[ACTION:<TYPE>]` tag parser for `GrokBrain`**: updated `GrokBrain.systemPrompt` to allow optional trailing `[ACTION:BUFF/HEAL/PARTY/DUEL/FOLLOW]` tags, stripped cleanly before displaying the reply to the player, and dispatched to `PhantomChatActionBridge`.
2. **`custom/phantom/economy/PhantomTradeNegotiator.java` (Exploit-Proof Live `/trade` Negotiator)**
   - Hooked into `AddTradeItem` and `TradeDone` strictly guarded by `if (PhantomConfig.ENABLED && PhantomManager.isPhantom(partner))` (zero overhead when disabled or live-to-live).
   - Validates every offered item (rejects adena-for-adena, non-tradeable, quest, hero, augmented, and zero-value junk), valuates via `PhantomMarketPricing` / `ItemTemplate.getReferencePrice()` with conservative persona + sentiment-adjusted buyback margin (`0.45..0.75x`), places **only real owned phantom adena** (never mints adena, hard-capped by `phantom.getAdena()` and `TradeNegotiatorMaxAdenaPerDeal = 500000`), enforces per-player cooldown (`TradeNegotiatorCooldownSec = 30`), negotiates in Russian chat, and confirms cleanly after `0.8..1.6s`.
3. **`custom/phantom/visual/PhantomSpatialChoreography.java` (3D Spatial Choreography)**
   - **Anti-Stacking Town Shop Placement**: before sitting down for `SELL`/`BUY`/`MANUFACTURE` in `PhantomStores` / `PhantomCraftShopManager`, scans seated/store players within `260` units, relocates via `GeoEngine`-validated spiral offsets if `< 75` units away, and faces toward the town plaza center.
   - **Role-Aware CP Formation Slots**: maps all Interlude `PlayerClass`es into `TANK` (front), `MELEE_DD` (flanks), `RANGED_DD` (mid-rear), and `HEALER_BARD` (safe rear) relative to the CP leader's heading, wired into `PhantomBrain` `FOLLOW` movement.
   - **Idle Micro-Turns**: smoothly turns resting/town phantoms in `MICRO` LOD toward nearby passing live players or NPCs with an 8–18s cooldown.
4. **Live-Soak Hardening Fixes**
   - Fixed `PhantomManager` `stage_living` Dwarf crafter spawning to call `player.setBaseClass(crafterClassId)` alongside `setPlayerClass(...)`, eliminating 5 `reverted to base class` startup warnings.
   - Switched `PhantomBrain._errandNpcs` from `ArrayDeque` to `LinkedList` so errands with a null NPC object never throw `NullPointerException`.

---

## 2. Automated Verification (276 / 276 PASS)

| Suite | Result |
|---|---|
| `PhantomHumanlikeAiTest` (Phase 1) | **12 / 12 PASS** |
| `PhantomPhase2CombatLodTest` (Phase 2) | **18 / 18 PASS** |
| `PhantomPhase3SocialCpTuringTest` (Phase 3) | **36 / 36 PASS** |
| `PhantomPhase4EconomyEndgameTest` (Phase 4) | **41 / 41 PASS** |
| `PhantomPhase5LivingWorldTest` (Phase 5) | **40 / 40 PASS** |
| `PhantomPhase6CognitiveAiTest` (Phase 6) | **50 / 50 PASS** |
| `PhantomPhase7ActionTrade3dTest` (Phase 7) | **54 / 54 PASS** |
| `GrokBrainTest` | **25 / 25 PASS** |
| **Total** | **276 / 276 PASS** |

---

## 3. Isolated Live Server Verification (MariaDB `33207`, LS `21207/9207`, GS `7907`)

- **Boot A (Production Default `Enabled = False`):**
  - Clean startup, registered on LoginServer, 0 phantoms, clean `SIGTERM` shutdown.
  - **Logs:** `0 WARNING / 0 SEVERE`.
- **Boot B (60-Phantom `stage_living` 125s Soak):**
  - `active=60` across all 9 hubs (`dion=13, gludin=13, giran=10, gludio=7` + 5 starter villages), levels strictly `5..39` under `StartStage = D`.
  - **Phase 7 telemetry:** `choreo[shopsChecked=4 relocated=0 minShopDist=125 formations=206 idleTurns=0]` (all town shops spaced `>= 75` units, 206 role-aware CP formation moves).
  - **Full-stack telemetry:** `stores=4` (2 trade + 2 dwarf craft shops), `cp[count=5 members=33]`, `crests[3]`, `rbcoord[active=1 started=1]`, `7s[dawn=22 dusk=20 manor=on]`, `supply[autoShots=60 recharges=130]`, `combat[evals=635 skills=144 heals=8 spoils=7 sweeps=1 summons=6]`, `kills=102`, `turing[score=88 overstack=0]`, decision CPU **0.44% of one core**.
  - **Logs:** `0 WARNING / 0 SEVERE`, clean `SIGTERM` shutdown.

---

## 4. Production Invariants Preserved

- `Phantom.ini`: `Enabled = False`, `AutoSpawnCount = 0`, `ChatBrain = template`, `GrokApiKey =` (empty), `PoliticsAllowWarOnLiveClans = False`.
- `FakePlayers.ini`: `EnableFakePlayers = False`.
- `Rates.ini` / `ServerStage.ini`: `RateXp = 1`, `StartStage = D`.
- No secrets, no `hexid.txt`, no `.zip` artifacts, no runtime state files committed.
