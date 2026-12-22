# AGENTS.md: instructions for Codex (and any other coding agent)

## Project
Lineage II **Interlude** server, fork of **L2J_Mobius CT_0_Interlude** (protocol 746).
Goal: a **retail-quality Interlude server on the level of Elmorelab** (x1, honest rates, retail behaviour), with server-side
"phantom" players that behave like real players and a D/C/B/A/S stage progression. A Unity client is planned later.
The owner (Fondgand) speaks Russian. Write short notes for him in Russian.

Main reference for retail behaviour: **aCis rev 409** (open source). Then L2J Interlude / L2OFF data and community sources
that cite retail. Mobius defaults are not the reference when they differ.

## Build and layout
- Build (needs **Java 27** and Ant): `cd L2J_Mobius_CT_0_Interlude && ant jar` (javac `source/target 27`).
- `L2J_Mobius_CT_0_Interlude/java/` : core server sources.
- `L2J_Mobius_CT_0_Interlude/dist/game/` : game server datapack (`data/`: stats, scripts, spawns, zones, multisell, phantom/ ...).
- `L2J_Mobius_CT_0_Interlude/dist/game/config/` : configs; custom ones in `config/Custom/` (`Phantom.ini`, `ServerStage.ini`), rates in `Rates.ini`, presets in `config/presets/x1|x3|x7`.
- `L2J_Mobius_CT_0_Interlude/dist/login/` : login server; `dist/db_installer/sql/` : DB schema (DB `l2jmobiusinterlude`).
- Custom code: `java/org/l2jmobius/gameserver/custom/phantom/` (phantom players) and `.../custom/stage/` (`ServerStage.java`, `ServerStageConfig.java`; admin command `//stage` in `dist/game/data/scripts/handlers/chat/commands/admin/AdminStage.java`).
- `windows-package/` : the ready Windows package (portable Java 27 + MariaDB installed by `install.bat`, start/stop scripts, `apply_preset.bat`, `backup_db.*`, geodata installer). Read `windows-package/README_RU.txt` and `windows-package/VERSIONS.txt`.
- `docs/elmorelab-checklist.md` : what was checked against retail and what is still OPEN.
- `tools/` : test tools (questbot, swarm, livecheck, phantomtest, ...).

## Current defaults (do not change unless a plan item says so)
- Phantoms: release defaults are `Enabled = True`, `AutoSpawnCount = 60`, `PopulationPreset = stage_living`, `StrictX1Economy = True`. Tests that require an empty world set `Enabled = False` only in their isolated copy.
- Server stage: `config/Custom/ServerStage.ini` `StartStage = D` (stages D,C,B,A,S: level caps and grade locks).
- Rates: retail **x1**. Presets x3/x7 exist and are applied only by the owner with `apply_preset`.
- Grok chat for phantoms: `GrokApiKey` is empty and must stay empty in git; `ChatBrain = template`.

## Hard rules
1. **Never commit secrets**: no API keys (`GrokApiKey` stays empty), no `hexid.txt`, no passwords (the only allowed local default is DB `l2j` / `l2j_local`), no client/pass files, no private keys. Check `git diff --cached` before every commit.
2. **Open-source code is fine** (aCis, L2J, L2J_Mobius, other GPL/MIT emulators). **Never use leaked closed-source code** (official server sources, leaked commercial packs).
3. **Retail Interlude behaviour is the reference.** When you change a value, cite the source (aCis file, retail data, page) in the commit message or in `HANDOFF.md`. If no reliable source exists, leave it and write it down as open.
4. Keep the release defaults above: phantoms on, stage D, x1 rates, custom/paid features off (GM shop, buffers, premium, champions ...).
5. **Branches only**: work on a branch named `codex/<topic>` (for example `codex/antibot-basics`). **Do not push to `main`** and do not merge PRs. The owner passes your zip to Grok, and Grok reviews and merges.
6. Small, focused commits: one plan item = one branch. Keep items independent so branches do not conflict. Do not reformat or refactor unrelated code.
7. Run the Ant build (`ant jar`) before finishing each item. If you cannot run Java 27, say so in `HANDOFF.md`.
8. Database safety: before live tests back up the DB; after tests restore it. `//spawn` is permanent (writes spawn XML), use `//spawnat`.
9. After each item write a short note **in Russian** for the owner (2-5 lines: what changed, how checked, what is left).

## Work queue
Take items from **`docs/CODEX_PLAN.md`** in priority order. Each item has a goal, where in the code, acceptance criteria, how to test, and whether it is safe without a running server.

## Command: «подготовь файлы для Grok» / "prepare files for Grok"
When the owner says this (or anything equivalent), do these steps in order:
1. Make sure every finished item is committed on its `codex/<topic>` branch and pushed to `origin` as that branch (branches only, never `main`).
2. Write **`HANDOFF.md` in the repo root** (do not commit it). For each item/branch:
   - branch name and what was done (short);
   - files changed;
   - how it was tested (build, live test, static comparison) and the result;
   - what is unfinished;
   - known risks / things Grok should check.
   Add a short Russian summary for the owner at the top.
3. Run the handoff script:
   - Windows: `powershell -ExecutionPolicy Bypass -File tools\handoff\make_handoff.ps1`
   - Linux/macOS: `bash tools/handoff/make_handoff.sh`
   It creates **`grok-handoff-YYYYMMDD-HHMM.zip`** in the repo root (gitignored) with:
   `codex-branches.bundle` (git bundle of all `codex/*` branches relative to `origin/main`), `patches/` (format-patch series per branch, fallback), `HANDOFF.md`, `commits.txt` (`git log --oneline origin/main..`), `diffstat.txt` (`git diff --stat`).
4. Tell the owner **in Russian** where the zip is (full path) and that he should send it to Grok. Example: «Готово, брат: архив для Grok лежит тут: <путь>. Перешли его Grok.»
