# Phantom Players Phase 4: Dynamic Economy, Dwarf Craft Shops, Clan Politics, Siege & Olympiad Tactics, Seven Signs & Manor

**Branch:** `codex/phantom-phase4-economy-endgame`  
**Date:** 2026-12-22  
**JDK:** 27.0.1.1+4 (`ant jar` — `BUILD SUCCESSFUL`, 1,656 source files)  
**Production Invariants:** `Phantom.ini Enabled = False`, `AutoSpawnCount = 0`, `ChatBrain = template`, `GrokApiKey =` (empty), `PoliticsAllowWarOnLiveClans = False`, `FakePlayers.ini EnableFakePlayers = False`, `Rates.ini x1`, `StartStage = D`.

---

## 1. Architecture Summary

### 1.1 Dynamic Market Economy & Dwarf Craft Shops (`custom/phantom/economy/`)
- **`PhantomMarketPricing.java` (455 LOC):**
  - Thread-safe per-`itemId` `PriceTracker` combining live-player and phantom private-store observations via EWMA (`alpha = 0.35` live / `0.15` phantom) + 16-sample rolling median clamp (`[0.65x, 1.45x]`) with outlier rejection (blocks troll prices like `99,999,999` adena).
  - Applies persona-driven spreads (`TRADER_CRAFTER` tight undercut `-6%..+4%`, grinders fast dump `-8%..+6%`, casuals wider `-5%..+15%`) and human-looking rounding (`450`, `1,250`, `18,500`, `145,000` — never robotic `18,473`).
  - Periodically scans active world stores and recommends `SELL` / `BUY` / `MANUFACTURE` per town to maintain balanced Giran/Dion/Gludio/Aden market mixes.
- **`PhantomCraftShopManager.java` (422 LOC):**
  - Gives Artisan / Warsmith / Maestro phantoms authentic Interlude Dwarven Craft Shops (`PrivateStoreType.MANUFACTURE`) with `RecipeShopMsg` broadcasts.
  - 34 curated Interlude dwarven recipes (SSD/SpSD/BSSD/SSC/BSSC/SSB/BSSB, base/mid resources, Brigandine/Karmian/Full Plate/Stormbringer/Eminence Bow) validated at runtime against `RecipeData.getInstance()` and filtered by `ServerStage` (`StartStage = D` excludes C/B-grade recipes).
  - Realistic craft fees (`500..25,000` adena) and authentic Russian shop titles (`"Крафт SSD/BSSD дёшево"`, `"Гном крафт 100%"`, etc.) + rate-limited trade shouts (`[craft_shop_shout]`).

### 1.2 Organic Clan Politics & Siege Tactical Roles (`custom/phantom/endgame/`)
- **`PhantomPoliticsEngine.java` (367 LOC):**
  - Tracks pairwise clan rivalry scores driven by PvP kills, KS clashes, and contested spots/bosses.
  - Declares bilateral phantom-vs-phantom clan wars via `ClanTable.storeClanWars` when rivalry crosses `PoliticsWarThreshold` (default `60`), with max concurrent war cap (`4`), duration (`45m`), peace treaties (`deleteClanWars`), and post-war cooldown (`30m`).
  - **Hard safety rule:** NEVER declares war on a real-player clan unless `PoliticsAllowWarOnLiveClans = True` (default `False`).
- **`PhantomSiegeTactics.java` (311 LOC):**
  - Exhaustively maps all 89 `PlayerClass` values (31 Interlude class branches) to 5 tactical roles during active castle sieges:
    - `GATE_BREAKER` (Warsmith/Maestro, Destro, Warlord, Glad, Tyrant, Spoiler -> focus castle gates)
    - `FRONTLINE_TANK` (Tanks -> hold choke points)
    - `BACKLINE_SUPPORT` (Healers, Buffers, BD, SWS -> 250–450 standoff behind frontline, prioritize heals/buffs)
    - `FLANK_RANGED` (Archers, Nukers, Summoners, Daggers -> focus enemy healers/nukers from range)
    - `SEAL_GUARD` (Clan leader -> push/defend Artifact Room)

### 1.3 Class Olympiad Tactics (`custom/phantom/endgame/PhantomOlympiadTactics.java`, 353 LOC)
- Pre-match preparation during the 60s countdown (self-buffs + servitor summon for Summoners/Necro/DA/Maestro).
- Human-like `800..2200ms` start reaction delay (eliminates 0ms robotic bursts).
- Matchup matrix (`NUKER_VS_FIGHTER`, `FIGHTER_VS_NUKER`, `ARCHER_VS_MELEE`, `HEALER_MIRROR`, `SUMMONER_CONTROL`, `TANK_ATTRITION`, `DAGGER_BURST`) + `GeoEngine`-safe arena kiting and `[olympiad_gg]` post-match chat.

### 1.4 Seven Signs & Manor Participation (`custom/phantom/endgame/PhantomSevenSignsManor.java`, 319 LOC)
- Registers eligible lv20+ phantoms during `SevenSigns` competition period into Dawn/Dusk coherently by clan allegiance (so clans fight together) with persona-aligned seals (Avarice/Gnosis/Strife).
- 14 authentic Interlude Catacombs & Necropolises filtered by level bracket and `ServerStage` (`StartStage = D` routes lv20–40 phantoms to Sacrifice/Pilgrims/Heretic only).
- Read-only `CastleManorManager` polling (`ManorSnapshot`) for telemetry and authentic `[manor_chatter]` without corrupting live manor economy.

---

## 2. Automated Verification (132/132 PASS)

| Suite | Result | Coverage |
|---|---|---|
| `PhantomPhase4EconomyEndgameTest` | **41/41 PASS** | EWMA+median outlier clamp, human rounding, town mix, 34/34 real `Recipes.xml` dwarven validation, Stage D filtering, clan war rivalry/cooldown + live-clan safety guard, 89/89 `PlayerClass` siege roles, Olympiad matchup matrix & 800..2200ms delay, 7S clan cabal coherence & stage-filtered catacombs, Manor snapshot, 6 RU chat sections, production invariants |
| `PhantomPhase3SocialCpTuringTest` | **36/36 PASS** | Relationship memory, live interactions, CPs, 16×12 BMP crests, PathHumanizer, TuringGuard |
| `PhantomPhase2CombatLodTest` | **18/18 PASS** | 31/31 third classes, 89/89 predecessors, 285/285 datapack skills, Proximity LOD |
| `PhantomHumanlikeAiTest` | **12/12 PASS** | Personas, diurnal wave, jitter, loot delay, PvP matrix, 281 RU chat sections |
| `GrokBrainTest` | **25/25 PASS** | OpenAI-compatible LLM transport, prompt formatting, sanitization, timeout & fallback |

---

## 3. Isolated Live QA (MariaDB `33204`, Login `21204/9204`, Game `7904`)

### Boot A — Production Default (`Enabled = False`)
- **Startup:** Registered cleanly on LoginServer as `Server 1: Bartz`.
- **Phantoms spawned:** `0`.
- **Logs:** `0 WARNING / 0 SEVERE`.
- **Shutdown:** Clean `SIGTERM` exit.

### Boot B — Full-Stack 60-Phantom Soak (`Enabled = True`, `AutoSpawnCount = 60`, 125s soak)
- **Active population:** 53 active + 7 ramping at 2nd minute snapshot (`created=53 failed=0`), balanced across all 5 personas (`SOLO_GRINDER=18, PARTY_SOCIAL=9, TRADER_CRAFTER=10, CASUAL_EXPLORER=11, PVP_HUNTER=5`).
- **Performance:** `decisions=875, decision CPU 0.13% of one core`, `stuck=0 badPlaces=0`.
- **Full-Stack Telemetry:**
  - `lod[enabled=true micro=0 meso=0 macro=53 realPlayers=0]`
  - `combat[evals=587 skills=26]` (`kills=190 deaths=0 pickups=74 trips=29`)
  - `turing[score=91 desyncs=5 chatDedup=12 unstucks=0 overstack=0]`
  - `cp[count=5 members=37 formed=5 lfp=0]`
  - `econ[shops=0 craft=0 trackedItems=0 obs=0] pol[wars=0 rivalries=0 declared=0] 7s[dawn=0 dusk=0 cata=0 manor=MODIFIABLE]`
- **Logs:** `0 WARNING / 0 SEVERE`.
- **Shutdown:** Clean `SIGTERM` exit.
