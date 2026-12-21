# Этап 16.1 — Генерация и распределение наград (MT16-001 .. MT16-011)

- **Базовый коммит `main`:** `4fea7117392b46b8b1c722ece116c8020c348169` (актуализация относительно опорного аудита `271e53fc9ca15c4ab9e9e4027ccfc44face27a54`)
- **Ветка:** `codex/stage16-1-drops-and-spoil`
- **Сборка:** JDK 27 (`27.0.1.1+4`), `ant jar` = `BUILD SUCCESSFUL` (1621 исходных файла, 7 с)
- **Автоматизированный харнес:** `tools/qa/stage16/Stage16DropsAndSpoilTest.java` — **20/20 PASS (0 FAIL)**
- **Покрытие карточек:** **11/11 PASS** (P0: **6/6**, P1: **4/4**, P2: **1/1**)
- **Изменения в прод-коде:** `1` точечный фикс в `Attackable.calculateRewards` (агрегация партийного урона из `rewards` с учётом питомцев/саммонов и `ALT_PARTY_RANGE`)
- **Изолированный бут (`l2stage161_qa`, порты `33161/21161/9161/7861`):** `READY=1` (`LoginServer` + `GameServer` зарегистрирован как Server 1: Bartz за 13 с), **`0 WARNING / 0 SEVERE`**
- **Итог P0-гейта:** **PASS**

---

## Разведение пяти контрактов (архитектурный аудит)

1. **Генерация (`NpcTemplate.calculateDrops` / `calculateGroupDrops` / `calculateUngroupedDrops` / `ServerStage.filterDrops`):**
   - Обычный дроп (`DropType.DROP`) и spoil (`DropType.SPOIL`) хранятся в раздельных списках (`_dropGroups` + `_dropListDeath` vs `_dropListSpoil`) и рассчитываются раздельно.
   - На `x1` групповой дроп использует retail-модель aCis (`getRetailGroupChance` + `pickGroupItem`): ровно 1 бросок на группу и выбор не более 1 предмета по весам; негрупповой дроп ограничен `DropMaxOccurrencesNormal = 2` (обычные мобы) и `DropMaxOccurrencesRaidboss = 7` (рейды) для шансов `< 100%`.
   - `ServerStage.filterDrops` на `StartStage = D` (`LockDrops = True`) удаляет предметы выше грейда D без замены.
   - Засеянный моб (`isSeeded()`) очищает `DropType.DROP` от всех предметов кроме Адены (`57`) и Seal Stones (`6360/6361/6362`), не затрагивая `DropType.SPOIL`.
2. **Право на награду (`Attackable.calculateRewards`):**
   - Получатель определяется по максимальному вкладу в урон в пределах `ALT_PARTY_RANGE = 1500` (соло `maxDealer` либо лидер партии `mostDamageParty` при `partyDamage > maxDamage`), а не по последнему удару.
   - `Summon.asPlayer()` возвращает владельца (`Player`), поэтому урон питомца/саммона в первом проходе (`rewards`) суммируется с уроном владельца.
3. **Физическая выдача и подбор (`Attackable.doItemDrop` → `Npc.dropItem` → `Item.dropMe` / `DropProtection` / `ItemManager.ResetOwner` / `Player.doPickupItem`):**
   - Позиция дропа валидируется через `GeoEngine.getValidLocation` в пределах `RANDOM_ITEM_DROP_LIMIT = 70`.
   - Права подбора защищены одновременно `DropProtection` (15 с) и `Item._ownerId` + `ResetOwner` (15 с) для владельца и его партии; истечение переводит предмет в общедоступное состояние; `ItemsAutoDestroyTaskManager` переводит просроченный предмет в `EXPIRED` с удалением из мира.
4. **Состояние Spoil / Seed (`Spoil`, `Sweeper`, `Attackable._sweepItems` / `_harvestItem`):**
   - Spoil активируется только на живом не-заспойленном `Monster` (`setSpoilerObjectId`), рассчитывается на смерти в отдельный `AtomicReference<Collection<ItemHolder>> _sweepItems` и атомарно забирается ровно один раз через `takeSweep()` (`getAndSet(null)`).
   - `_harvestItem` и `_sweepItems` полностью независимы; при респауне `onSpawn()` сбрасывает `_spoilerObjectId`, `_sweepItems`, `_seeded` и `_harvestItem`.
5. **Квестовая независимость и шкалы уровня:**
   - Квестовые награды (`OnAttackableKill` → `Quest.onKill` / `Quest.getRandomPartyMember`) полностью отделены от `NpcTemplate.calculateDrops` и не зависят от штрафа разницы уровней обычного дропа.

---

## Подтверждённое исправление в прод-коде (Before / After)

### `Attackable.java` — `calculateRewards(Creature lastAttacker)` (MT16-005, MT16-007)
- **Причина:** первый цикл `calculateRewards` корректно собирал `rewards` через `info.getAttacker().asPlayer()` (объединяя урон игрока и его питомца/саммона) и фильтровал по `calculateDistance3D(attacker) <= PlayerConfig.ALT_PARTY_RANGE`. Однако второй цикл (`damagingParties`) брал урон напрямую из `_aggroList.get(member)` по ключу `Player`, из-за чего:
  1. Урон питомца/саммона участника партии (ключ в `_aggroList` — `Summon`) полностью выпадал из суммы урона партии.
  2. Участники партии за пределами `ALT_PARTY_RANGE` продолжали учитываться в сумме урона партии вопреки `rewards`.
- **Исправление:** расчёт `damagingParties` переведён на агрегацию из уже отфильтрованного `rewards.values()`.
- **Доказательство до/после:**
  - **До фикса (базовый `4fea7117`):**
    - `[FAIL] MT16-005.party_summon_contribution_regression :: partyDmg=400(servitor)+400(member)=800 vs solo=500 -> actualOwner=SoloC005 (exp LeaderA005)`
    - `[FAIL] MT16-007.out_of_range_party_member_excluded :: oorA(200 in-range)+oorB(600 out-of-range) vs soloD(500) -> owner=OorA007 (exp SoloD007)`
  - **После фикса:**
    - `[PASS] MT16-005.party_summon_contribution_regression :: partyDmg=400(servitor)+400(member)=800 vs solo=500 -> actualOwner=LeaderA005 (exp LeaderA005), memberBCanPickup=true, soloCBlocked=true`
    - `[PASS] MT16-007.out_of_range_party_member_excluded :: oorA(200 in-range)+oorB(600 out-of-range) vs soloD(500) -> owner=SoloD007 (exp SoloD007)`

---

## Независимые таблицы и статистические доказательства

### Таблица штрафа разницы уровней (MT16-006, MT16-011)
Конфигурация `Rates.ini`: `DropAdena/ItemMinLevelDifference = 5`, `MaxLevelDifference = 10`, `MinLevelGapChance = 10%`, `RAID_DROP_LEVEL_PENALTY_SHIFT = 3`.

| `killerLvl - victimLvl` | Обычный моб (ожид. / факт) | Рейд-босс (сдвиг 3, ожид. / факт) | Spoil drop roll (факт, N=20 000) |
| --- | --- | --- | --- |
| `<= 0` | 100.0% / 100.0% | 100.0% / 100.0% (без сдвига) | 100.0% (`diff=+5: 1.000`, `diff=0: 1.000`) |
| `+1 .. +2` | 100.0% / 100.0% | 100.0% / 100.0% (`R(+2)=1.000`) | 100.0% |
| `+3` | 100.0% / 100.0% | 82.0% / 82.0% | 100.0% |
| `+4` | 100.0% / 100.0% | 64.0% / 64.0% | 100.0% |
| `+5` | 100.0% / 100.0% (`N(+5)=1.000`) | 46.0% / 46.0% (`R(+5)=0.466, z=1.8`) | 100.0% (`diff=-5: 1.000`) |
| `+6` | 82.0% / 82.0% | 28.0% / 28.0% | 82.0% |
| `+7` | 64.0% / 64.0% | 10.0% / 10.0% | 64.0% |
| `+8` | 46.0% / 46.0% (`N(+8)=0.465, z=1.4`) | 10.0% / 10.0% (`R(+8)=0.101, z=0.5`) | 46.0% (`diff=-8: 0.460, z=-0.0`) |
| `+9` | 28.0% / 28.0% | 10.0% / 10.0% | 28.0% |
| `>= +10` | 10.0% / 10.0% (`N(+12)=0.098, z=-0.9`) | 10.0% / 10.0% | 10.0% (`diff=-12: 0.104, z=1.9`) |

Дополнительно для Spoil (MT16-011) зафиксированы оба независимых этапа влияния уровня:
1. Шанс наложения умения Spoil (`id=254`, `Spoil.calcSuccess` → `Formulas.calcMagicSuccess`): `lowMob(lvl30)=993/1000 > highMob(lvl60)=861/1000` при кастере `lvl40`.
2. Шанс генерации трофея на смерти (`NpcTemplate.calculateDrops(DropType.SPOIL)`): `levelGapChanceToDrop` + `RATE_SPOIL_DROP_CHANCE_MULTIPLIER = 1.0` + `RATE_SPOIL_DROP_AMOUNT_MULTIPLIER = 1.0`.

### Статистика группового дропа на x1 (MT16-002, N = 40 000)
Группа `chance = 50%`, веса `A = 60%`, `B = 30%`, `C = 10%` (независимое ожидание: `0.30 / 0.15 / 0.05 / 0.50`, не более 1 предмета за убийство):
- `pA = 0.3000 (z = 0.01)`, `pB = 0.1502 (z = 0.13)`, `pC = 0.0477 (z = -2.11)`, `pNone = 0.5021 (z = 0.82)`, `maxOne = true`.

---

## Матрица результатов MT16-001 .. MT16-011

| ID | Приоритет | Ключ Stage13/14 | Test ID | Статус | Краткий итог |
| --- | --- | --- | --- | --- | --- |
| MT16-001 | P0 | C01 | `MT16-001.rates_x1_separation`, `MT16-001.four_reward_pipelines` | PASS | 4 независимых пайплайна (normal/raid/quest/spoil), x1, seed не трогает spoil |
| MT16-002 | P0 | C01 | `MT16-002.empty_group`, `single_group_bounds`, `weighted_group_stats_x1`, `ungrouped_occurrence_cap`, `server_stage_filter_D` | PASS | Границы групп, N=40000 x1 (|z|<=2.11), капы 2/7, ServerStage D фильтрует C/S |
| MT16-003 | P0 | C01 | `MT16-003.contributor_vs_lasthit` | PASS | Вкладчик (800) получает дроп и DropProtection вместо добившего (100) |
| MT16-004 | P1 | C02 | `MT16-004.quest_active_range_level_independence` | PASS | Активный/неактивный квест, граница ALT_PARTY_RANGE=1500, независимость от штрафа дропа |
| MT16-005 | P0 | C02 | `MT16-005.solo_summon_owner_and_npc_delete`, `party_summon_contribution_regression` | PASS | Фикс учёта саммона в партии; лут сохраняется после deleteMe() моба |
| MT16-006 | P1 | C01 | `MT16-006.level_gap_independent_table`, `level_gap_statistical` | PASS | 26/26 дельт [-10..+15] для Normal и Raid (shift=3) + N=20000 статистика |
| MT16-007 | P0 | C02 | `MT16-007.party_vs_solo_rights`, `out_of_range_party_member_excluded`, `party_distribution_conservation` | PASS | Партия vs соло, исключение >ALT_PARTY_RANGE, сохранение суммы в RANDOM/BY_TURN/Adena |
| MT16-008 | P2 | C02 | `MT16-008.drop_geometry_and_pickup` | PASS | 3 мировые точки (Giran/Gludio/TI): GeoEngine валидирует позицию, подбор штатный |
| MT16-009 | P1 | C02 | `MT16-009.drop_lifecycle_states` | PASS | Однозначные состояния: PROTECTED → UNPROTECTED (подбор) → EXPIRED (AutoDestroy) |
| MT16-010 | P0 | C03 | `MT16-010.spoil_sweep_lifecycle` | PASS | 1 переход takeSweep(), независимость от _harvestItem, права партии, сброс onSpawn() |
| MT16-011 | P1 | C03 | `MT16-011.spoil_level_gap_scale` | PASS | Задокументированы оба этапа spoil (каст + дроп-шкала), N=20000 совпал с ожиданием |

---

## Проверка инвариантов L2Dex

- `Rates.ini`: `RateXp=1`, `RateSp=1`, `DeathDrop*=1`, `SpoilDrop*=1`, `RaidDrop*=1`, `QuestItemDropAmountMultiplier=1` — **OK**
- `ServerStage.ini`: `Enabled=True`, `StartStage=D`, `LockDrops=True` — **OK**
- `Phantom.ini`: `Enabled=False`, `GrokApiKey=` (пусто) — **OK**
- `gameservers.sql`: без `INSERT` — **OK**
- Нет `hexid.txt`, `.zip` или секретов в репозитории — **OK**
