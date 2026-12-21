# Master Toma Research Closure — Блок B: Версионная доказательность и расширение личного покрытия NPC (`CL-11` .. `CL-12`)

- **Базовый коммит `main`:** `dfb3009d` (`Stage 18.1: NPC group formation, dependency graph, and compatibility QA`)
- **Ветка:** `codex/closure-npc-coverage-cl11-cl12`
- **Сборка:** JDK 27 (`27.0.1.1+4`), `ant jar` = `BUILD SUCCESSFUL` (1 624 исходных файла, 7 с)
- **Автоматизированный харнес:** `tools/qa/closure/ClosureNpcCoverageAndEvidenceTest.java` — **7/7 PASS (0 FAIL)**
- **Покрытие карточек:** **2/2 PASS** (`CL-11` P0 = **PASS**, `CL-12` P1 = **PASS**)
- **Изменения в прод-коде:** **0** (единый трассировщик `org.l2jmobius.gameserver.ai.NpcAiDiagnostics` переиспользован напрямую без создания второго трассировщика; подтверждённых дефектов боевого ядра не выявлено)
- **Изолированный бут (`l2closure_b_qa`, порты `33192 / 21192 / 9192 / 7892`):** `READY=1` (`LoginServer` + `GameServer` зарегистрирован как `Server 1: Bartz`, `NpcData: 6519 + 22 = 6541`, `SpawnData: 186 files / 34121 spawns`, `ZoneManager: 2414 zones`, `ServerStage: stage D (1/5)`), **`0 WARNING / 0 SEVERE`**
- **Инварианты L2Dex:** сохранены (`x1`, `StartStage = D`, `FakePlayers = False`, пустой `GrokApiKey`, пустой `gameservers.sql`, без `hexid.txt`/`.zip`/секретов)
- **Итог P0-гейта (`CL-11`):** **PASS**

---

## 1. `CL-11` (P0) — Версионная маркировка и доказательность

### Что формализовано
1. В [`docs/qa/mechanic-decision-ledger.md`](mechanic-decision-ledger.md) добавлена формальная схема 7 обязательных полей версионной доказательности:
   - `source_date` (`YYYY-MM-DD` или диапазон `YYYY-MM-DD..YYYY-MM-DD`)
   - `chronicle` (`C1`, `C2`, `C1-C2`, `C4`, `C5`, `Interlude`, `Interlude_CT0`, `Mixed_Non_IL`, `Multi_Chronicle`)
   - `source_type` (`INTERLUDE_CODE_AND_DATA`, `PROJECT_SPEC_AGENTS`, `FORUM_POST_HISTORICAL`, `PATCH_NOTES_HISTORICAL`, `INTERVIEW_TRANSCRIPT`, `VIDEO_CLIP_UNVERIFIED`, `QA_HARNESS_LOCAL`)
   - `target_spec`
   - `evidence_confidence` (`CONFIRMED_LOCAL_IL`, `HISTORICAL_NON_IL`, `OPEN_NEEDS_IL_PROOF`, `POLICY_PROJECT_INVARIANT`)
   - `planned_test`
   - `tested_sha`
2. Создан машиночитаемый реестр [`docs/qa/evidence-version-registry.csv`](evidence-version-registry.csv) (16 валидированных записей: `MDL-001`..`MDL-014`, `CL-11`, `CL-12`), строго разделяющий исторические факты (`HISTORICAL_FACT`, 5 записей — включая Prima Guide / Coin of Magic C1–C2, Aggression 27.08.2022, C1 Patch Notes, Grandis C4, custom-обсуждения) и требования Interlude CT0 (`INTERLUDE_REQUIREMENT`, 9 записей) + политику проекта (`PROJECT_POLICY`, 2 записи).
3. В `ClosureNpcCoverageAndEvidenceTest` реализован автоматический P0-валидатор:
   - `CL11.evidence_registry_schema_valid`: **PASS** (`validRows=16, historicalFacts=5, ilRequirements=9, errors=0, ledgerSchema=true`).
   - `CL11.negative_gate_rejects_unverified_overrides`: **PASS** — 4 негативных самопроверки подтвердили отбраковку: (а) C1-правки без Interlude-доказательства, (б) правки по непроверенной видео-нарезке `VIDEO_CLIP_UNVERIFIED`, (в) записи с пустой `source_date`, (г) попытки выдать `HISTORICAL_NON_IL` за `INTERLUDE_REQUIREMENT`.

---

## 2. `CL-12` (P1) — Расширение личного покрытия NPC (многозначные свойства + behavior fingerprint)

### Архитектурный принцип
- Второй трассировщик **не создавался**: напрямую переиспользован `org.l2jmobius.gameserver.ai.NpcAiDiagnostics` (`enableForNpcIds`, `getEntriesForNpc`, `recordGroupMove`, `disableAndClear`). Вне теста трассировщик выключен (`isEnabled() == false`).
- Для каждого из **6 541** runtime-шаблонов вычислен 7-осевой многозначный профиль (`role`, `skill_conditions`, `target_type`, `group_membership`, `zone_context`, `state_transitions`, `unique_script_contract`) и детерминированный SHA-256 **поведенческий fingerprint** (`FP-xxxxxxxx`).
- Массовые одинаковые NPC сгруппированы по fingerprint (**622 уникальных fingerprint**, сжатие **10.52×** относительно 6 541 шаблона; 6 543 дублирующих теста не генерируются). Полный реестр отпечатков экспортирован в [`docs/qa/npc-behavior-fingerprints.csv`](npc-behavior-fingerprints.csv).

### Раздельные знаменатели покрытия (ДО и ПОСЛЕ, без объединения)

| Знаменатель (строго раздельно) | Stage 17.1 (ДО) | Closure-B `CL-12` (ПОСЛЕ) | Изменение / Пояснение |
|---|---:|---:|---|
| `static` (XML-декларации `stats/npcs/**/*.xml`) | **6 543** | **6 543** | 0 дублей, неизменно |
| `static` (загружено в runtime `NpcData`) | **6 541** | **6 541** | −2 FakePlayer (`80000`, `81001`) при `FAKE_PLAYERS_ENABLED = false` |
| `linked` (уникальные NPC ID со спавнами / записей / зон) | **3 064** / 21 749 / 2 414 | **3 064** / 21 749 / 2 414 | Полная связность спавнов, зон и скриптов (`AI_BOSS_SCRIPT=108`, `AI_CUSTOM_SCRIPT=948`, `QUEST_HOOK=2267`) |
| Уникальные поведенческие fingerprint | — (12 первичных семейств) | **622** | Многозначная 7-осевая классификация (10.52× сжатие) |
| `contract-simulated` (уникальные NPC ID) | **18** | **165** | **×9.17** (покрыто **161 / 622** fingerprint + все приоритетные контракты) |
| `naturally observed` (живой цикл AI через `NpcAiDiagnostics`) | **12** | **143** | **×11.92** (покрыто **140 / 622** fingerprint; реальный `AttackableAI.thinkAttack()` + `NpcGroupFormation`) |
| Изолированный Stage S QA (недоступные в Stage D боссы) | **0** | **6 / 6** | `29019`, `29020`, `29022`, `29028`, `29045`, `29065` — подтверждена блокировка в Stage D, live AI трасса в изолированном Stage S и возврат `StartStage = D` |
| `client observed` (3D-клиент) | **0** | **0** | Явно помечено **`LIVE CLIENT REQUIRED`** |

### Распределение 6 541 runtime NPC по осям свойств
- **`role`:** `Monster=2026`, `Folk=1716`, `PetOrSummon=869`, `Minion=510`, `EventOrSpecial=416`, `SiegeGuard=339`, `Merchant=276`, `RaidBoss=211`, `Guard=164`, `GrandBoss=14` (сумма = **6 541**).
- **`group_membership` (многозначно):** `SOLO=3613`, `CLAN_SOCIAL=2387`, `MINION=521`, `MINION_MASTER=296`.
- **`zone_context` (многозначно):** `UNSPAWNED=4069`, `OPEN=1034`, `PEACE=965`, `RAID=239`, `SEVEN_SIGNS=212`, `SIEGE=140`, `WATER=10`.
- **`unique_script_contract` (многозначно):** `GENERIC_TEMPLATE=3534`, `QUEST_HOOK=2267`, `AI_CUSTOM_SCRIPT=948`, `AI_BOSS_SCRIPT=108`.

---

## 3. Результаты автотестов и изолированного бута

| Проверка | Статус | Детали |
|---|---|---|
| `CL11.evidence_registry_schema_valid` | PASS | 16/16 строк валидны, 0 ошибок, 5 исторических фактов отделены от 9 IL-требований |
| `CL11.negative_gate_rejects_unverified_overrides` | PASS | 4/4 негативных случая отклонены (C1-правка, video-clip, пустая дата, смешение historical/IL) |
| `CL12.static_and_linked_inventory` | PASS | 6 543 XML, 6 541 runtime, 3 064 spawned NPC IDs, 21 749 записей, единый `NpcAiDiagnostics` OFF |
| `CL12.multivalued_fingerprint_partition` | PASS | 6 541 runtime NPC -> 622 уникальных fingerprint (сжатие 10.52×) |
| `CL12.expanded_fingerprint_and_individual_coverage` | PASS | 159 batch simulated + 6 Stage S = **165** NPC ID; 137 batch + 6 Stage S = **143** naturally observed |
| `CL12.isolated_stage_s_qa_without_altering_defaults` | PASS | `defaultStageD=true`, `sealedInD=6/6`, `unsealedInS=6/6`, `observedInS=6/6`, `restoredStageD=true` |
| `CL12.single_tracer_clean_shutdown` | PASS | `NpcAiDiagnostics.isEnabled()==false`, буфер очищен |
| Изолированный бут (`l2closure_b_qa`) | PASS | `LoginServer` + `GameServer` (`Server 1: Bartz`), `0 WARNING / 0 SEVERE`, чистый `SIGTERM` shutdown |

## 4. Оставшиеся риски и внешние гейты
- Визуальная приёмка в 3D-клиенте Interlude (протокол `746`) остаётся **`LIVE CLIENT REQUIRED`** (`client_observed = 0`).
- Из 622 уникальных fingerprint 461 приходятся преимущественно на статические/небоевые/квестовые или редко-спавнящиеся комбинации; при необходимости их покрытие расширяется добавлением ID в ту же политику без создания второго трассировщика.
