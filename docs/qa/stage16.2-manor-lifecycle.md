# Этап 16.2 — Манор и жизненный цикл урожая (`MT16-012`–`MT16-031`)

- **PR:** Этап 16 / PR 16.2 (20 карточек: P0 = 7, P1 = 11, P2 = 2)
- **Опорный коммит `main`:** `4fea7117` (аудит-база плана: `271e53fc`)
- **Ветка:** `codex/stage16-2-manor-lifecycle`
- **Сборка:** `ant jar` на JDK 27 (`jdk-27.0.1.1+4`) — **BUILD SUCCESSFUL**
- **Автотест-харнес:** `tools/qa/stage16/Stage16ManorLifecycleTest.java` (`--with-db`, MariaDB `l2stage162_qa`, порт `33162`) — **34/34 PASS (0 FAIL)**
- **Изолированный бут:** LoginServer (`21162`/`9162`) + GameServer (`7862`) на временной БД `l2stage162_qa` — **GS_READY=1**, `0 WARNING / 0 SEVERE` (LoginServer: `0 WARNING / 0 SEVERE`, GameServer: `0 WARNING / 0 SEVERE`, `CastleManorManager: Loaded 242 seeds.`)
- **Итог P0 Gate:** **PASS (7/7 P0 PASS; всего 20/20 PASS)**

---

## 1. Подтверждённые исправления продакшен-кода и данных (4 фикса)

Все правки точечные и подтверждены регрессионными проверками; формула `Attackable.setSeeded` (Strong type `4303–4310` + `levelDiff > 5` + `RATE_DROP_MANOR`), расписание (`06:00`/`20:00`/`6m`), коэффициент созревания `0.9`, границы цен `0.6x..10x`, комиссия 5% за чужой замок и рейты `x1` **сохранены без искусственных подмен**.

1. **`dist/game/data/scripts/handlers/skill/effects/Sow.java:127`** (`MT16-021`, `MT16-024`)
   - **Баг:** `Math.max(basicSuccess, 1);` отбрасывал возвращаемое значение (no-op), из-за чего при больших разницах уровней (особенно на альтернативных семенах с базой 20%) шанс посева падал до `0%` вместо документированного минимума `1%` (в `Harvesting.java:144-147` пол `1%` был реализован корректно).
   - **Фикс:** `basicSuccess = Math.max(basicSuccess, 1);`
   - **Регрессия:** `MT16-021.symmetric_level_diff_sow_and_harvest_with_1pct_floor` — на `N=5000` попыток при экстремальном перепаде уровней альтернативного семени получено `61/5000` (~1.22%, ожидание `1/99 ≈ 1.01%`).

2. **`java/org/l2jmobius/gameserver/network/clientpackets/RequestSetSeed.java:102`** (`MT16-013`, `MT16-018`)
   - **Баг:** в отличие от `RequestSetCrop.java:104` (`getSeedByCrop(cp.getId(), _manorId)`), `RequestSetSeed` не проверял принадлежность семени замку (`s.getCastleId() == _manorId`), позволяя сохранить семя чужого замка в `_productionNext`.
   - **Фикс:** добавлена проверка `(s.getCastleId() == _manorId)`.
   - **Регрессия:** `MT16-018.request_set_seed_rejects_foreign_castle_seed` — замок 1 принял собственное семя и отклонил семя замка 2.

3. **`java/org/l2jmobius/gameserver/network/clientpackets/RequestSetCrop.java:105`** (`MT16-015`)
   - **Баг:** `RequestSetCrop` не проверял допустимость категории награды `type`; при `type=0` или `3` метод `Seed.getReward(int type)` молча подставлял `_reward2`.
   - **Фикс:** добавлена проверка `((cp.getReward() == 1) || (cp.getReward() == 2))`.
   - **Регрессия:** `MT16-015.request_set_crop_rejects_invalid_reward_types` — `type=1` принят, `type=0` и `type=3` отклонены.

4. **`dist/game/data/Seeds.xml`** (`MT16-030`)
   - **Баг:** в `Seeds.xml` присутствовали 16 пост-Interlude (Gracia/Freya, ур. 79–85) записей с несуществующими в `stats/items/*.xml` `seedId` (`15327–15340`, `17087–17088` в замках 4, 5, 6, 8, 9), для которых `ItemData.getTemplate(seedId) == null` (риск `NullPointerException` в `RequestBuySeed.java:156` и фиктивный `seedReferencePrice = 1`).
   - **Фикс:** удалены 16 битых пост-Interlude записей; в `Seeds.xml` остались ровно **242 валидных Interlude-семени** (`121` обычных + `121` альтернативных) по всем 9 замкам, 0 битых ссылок, все 242 шаблона семян/плодов/зрелых плодов и 34 награды существуют и складываются в стеки.

---

## 2. Документированные факты текущей реализации (без подмены формул)

- **`Attackable.setSeeded` (`MT16-023`):** текущая формула — `count = (StrongMult + max(0, mobLevel - seedLevel - 5)) * RATE_DROP_MANOR`, где `StrongMult` проверяет скиллы `4303–4310` (`x2..x9`). В датапаке Mobius Interlude `stats/npcs/*.xml` обнаружено `0` NPC со скиллами `4303–4310` (вместо них используется `4408` HP Increase у `723` шаблонов). Все 8 веток `4303–4310` и формула разницы уровней при `x1` подтверждены тестом `MT16-023`; замена на экономическую модель из лекции не выполнялась согласно контракту.
- **`CastleManorManager` созревание 90% (`MT16-027`):** `harvestedAmount = (int) ((startAmount - amount) * 0.9)`; при `sold == 1` (`harvestedAmount == 0`) срабатывает fallback `Rnd.get(99) < 90` (фактическая вероятность `90/99 ≈ 90.91%`, статистически подтверждено на `N=20000`: `obs=0.9068, z=-1.13`).
- **`NpcTemplate.calculateDropsUnfiltered` (`MT16-022`, `MT16-024`):** оба типа семян (обычное и альтернативное) при `isSeeded() == true` фильтруют обычный дроп, оставляя только Адену (`57`) и камни печатей (`6360, 6361, 6362`); ветка `SPOIL` не зависит от `isSeeded()`.
- **`Sow (2097)` / `Harvesting (2098)` (`MT16-020`):** статические скиллы (`isMagic=2`): `Sow` — `hitTime=1800ms`, `reuseDelay=10000ms` (подтверждает 10 с в текущем XML), `mpConsume=4/6/8`; `Harvesting` — `hitTime=500ms`, `reuseDelay=1000ms`, `mpConsume=3`.
- **Крафт из зрелых плодов (`MT16-029`):** все 9 списков Castle Blacksmith Multisell (`350980001–350980009`, всего `2396` записей) используют зрелые плоды + Адену (`57`) с 0 битых ссылок.

---

## 3. Сводная матрица верификации (`MT16-012`–`MT16-031`)

| ID | Приоритет | Кандидат Stage13/14 | Тест ID | Статус | P0 Gate |
| --- | --- | --- | --- | --- | --- |
| MT16-012 | P1 | C04 | `MT16-012.single_castle_full_day_asset_balance` | PASS | N/A |
| MT16-013 | P1 | C04 | `MT16-013.two_castles_disjoint_and_isolated` | PASS | N/A |
| MT16-014 | P1 | C04 | `MT16-014.*` (2/2) | PASS | N/A |
| MT16-015 | P1 | C04 | `MT16-015.*` (2/2) | PASS | N/A |
| MT16-016 | P0 | C04 | `MT16-016.*` (3/3) | PASS | PASS |
| MT16-017 | P0 | C04 | `MT16-017.*` (7/7) | PASS | PASS |
| MT16-018 | P1 | C04 | `MT16-018.request_set_seed_rejects_foreign_castle_seed` | PASS | N/A |
| MT16-019 | P0 | C05 | `MT16-019.mob_seed_harvest_spoil_respawn_lifecycle` | PASS | PASS |
| MT16-020 | P1 | C05 | `MT16-020.sowing_and_harvesting_xml_timings` | PASS | N/A |
| MT16-021 | P1 | C05 | `MT16-021.symmetric_level_diff_sow_and_harvest_with_1pct_floor` | PASS | N/A |
| MT16-022 | P0 | C05 | `MT16-022.seeded_drop_filter_keeps_adena_and_seal_stones_only` | PASS | PASS |
| MT16-023 | P1 | C05 | `MT16-023.setSeeded_strong_type_and_level_diff_formula_x1` | PASS | N/A |
| MT16-024 | P0 | C05 | `MT16-024.regular_vs_alternative_partition_and_sow_chance` | PASS | PASS |
| MT16-025 | P1 | C04 | `MT16-025.rate_drop_manor_x1_preserved` | PASS | N/A |
| MT16-026 | P2 | C04 | `MT16-026.cross_castle_5pct_fee_and_same_castle_zero` | PASS | N/A |
| MT16-027 | P0 | C04 | `MT16-027.*` (3/3) | PASS | PASS |
| MT16-028 | P1 | C04 | `MT16-028.fractional_reward_floor_and_subunit_rejection` | PASS | N/A |
| MT16-029 | P1 | C04 | `MT16-029.castle_blacksmith_mature_crop_craft_balance` | PASS | N/A |
| MT16-030 | P2 | C04 | `MT16-030.all_9_castles_242_seeds_zero_broken_refs_all_stackable` | PASS | N/A |
| MT16-031 | P0 | C04 | `MT16-031.*` (3/3) | PASS | PASS |

---

## 4. Инварианты L2Dex

- `Rates.ini`: `RateXp = 1`, `RateSp = 1`, `RateDropManor = 1` (x1 сохранён).
- `ServerStage.ini`: `StartStage = D`.
- `FakePlayers.ini` / `Phantom.ini`: `EnableFakePlayers = False`, `GrokApiKey =` (пустой).
- `gameservers.sql`: без `INSERT`.
- Отсутствуют `hexid.txt`, `.zip` и секреты.
