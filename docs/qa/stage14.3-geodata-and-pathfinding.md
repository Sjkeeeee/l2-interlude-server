# Stage 14.3 · Геодата, поиск пути, видимость и коллизии (Master Toma · Пакет 1 · PR 3: `MT1-032`–`MT1-065`)

- **Дата прогона:** 2026-12-21 (Europe/Stockholm, UTC+1)
- **База `main`:** `a9d59e8393c91fb5732ac9cad0ee1551c2b702ff`
- **Ветка PR:** `grok/stage14-p1-block3-geodata`
- **Java:** OpenJDK Temurin `27.0.1.1+4` (`ant jar` -> `BUILD SUCCESSFUL`)
- **Геодата стенда:** 163 бинарных Interlude-тайла `.l2j` из `L2Mobius-Geodata-Interlude-part01..09.zip` (`GeoEngine: Loaded 163 regions.`, `nullRegions=861`). Контрольные SHA-256 (первые 16 hex):
  - `18_22.l2j` (Abandoned Camp): `e7f443bdf5236a8d`
  - `19_21.l2j` (Gludio Castle): `edcdebf0200a2363`
  - `20_21.l2j` (Cruma Tower / Dion): `d3f4086501a8d880`
  - `21_23.l2j` (Catacomb of the Branded): `a7845b299ec81737`
  - `21_24.l2j` (Devil's Isle / Zaken): `54135d10c21ce68b`
  - `22_22.l2j` (Giran): `aa62e3246858e79d`
  - `25_19.l2j` (Giant's Cave): `8dcc83f88bc5d9d7`
- **Конфигурация `GeoEngine.ini`:** `PathFinding = 2` (runtime cell A* через `NodeBuffer`), `MaxPostfilterPasses = 3`, `AvoidObstructedPathNodes = True`, `AdvancedDiagonalStrategy = False`.
- **Изолированный стенд:** временная MariaDB `127.0.0.1:33143` (`l2stage143_ls`, `l2stage143_gs`, удалена после теста), порты Login `21064` / `9018`, Game `7774`, `env -u DISPLAY`.
- **Логи чистого старта LoginServer + GameServer:** `0 WARNING`, `0 SEVERE` (без фильтрации). Загружены 163 региона геодаты, 2414 зон (`ZoneManager`), 547 дверей (`DoorData`), сервер зарегистрирован на логине (`Registered on login as Server 1: Bartz`).
- **Автоматизированный харнес:** `tools/qa/stage14/Stage14GeodataAndPathfindingTest.java` — **30/30 PASS** (`EXIT=0`).

---

## 1. Разделение диагностики по слоям

| Слой диагностики | Компоненты в коде | Проверенные ID |
|---|---|---|
| **Данные тайла** | `GeoEngine`, `Region`, `NullRegion`, `IBlock` (8×8=64), `FlatBlock`/`ComplexBlock`/`MultilayerBlock` | `MT1-032`, `MT1-035`, `MT1-036`, `MT1-039`, `MT1-057` |
| **Прямое движение** | `GeoEngine.canMoveToTarget` (`HEIGHT_INCREASE_LIMIT=40`), `checkNearestNsweAntiCornerCut`, `getValidLocation` | `MT1-033`, `MT1-034`, `MT1-038`, `MT1-040`, `MT1-049` |
| **Поиск пути** | `PathFinding.findPath`, `NodeBuffer`, `applyPostFiltering`, `Creature.moveToLocation` | `MT1-037`, `MT1-045`, `MT1-046`, `MT1-047`, `MT1-048` |
| **Динамические препятствия (двери/стены/вода)** | `DoorData.checkIfDoorsBetween` (`doubleFaceCheck=true/false`), `Doors.xml`, `WaterZone` | `MT1-043`, `MT1-044`, `MT1-060`, `MT1-061`, `MT1-062`, `MT1-063`, `MT1-064`, `MT1-065` |
| **Клиентский ввод и синхронизация** | `ValidatePosition`, `MoveBackwardToLocation`, `ValidateLocation` | `MT1-050`, `MT1-052`, `MT1-055`, `MT1-056` |
| **Фазы боя, LOS, MP и квестовые триггеры** | `Creature.doAttack`, `onMagicLaunchedTimer`, `reduceCurrentHp`, `Formulas`, `Q00234_FatesWhisper` | `MT1-041`, `MT1-042`, `MT1-051`, `MT1-053`, `MT1-054`, `MT1-058`, `MT1-059` |

---

## 2. Исправленный подтверждённый дефект (`MT1-065`, P0)

При проверке парных двустворчатых ворот и дверей в `L2J_Mobius_CT_0_Interlude/dist/game/data/Doors.xml` выявлен воспроизводимый дефект геометрии створок у **7 пар** (из 547 дверей): между внутренними рёбрами двух закрытых створок был зазор **1–2 игровых единицы**, из-за чего луч движения и LOS (`DoorData.checkIfDoorsBetween`) проходил насквозь при обеих закрытых створках:

- `19210005` + `19210006` (`gludio_castle_inner_001/002`): зазор `gapX=2` (`-18114`..`-18112`) — прямой луч по `x=-18113` проходил сквозь закрытые внутренние ворота Gludio Castle.
- `19210001` + `19210002` (`gludio_castle_outter_001/002`): зазор `gapX=1` (`-18351`..`-18350`) — диагональный луч проходил сквозь стык внешних ворот Gludio Castle.
- `17220001` + `17220002` (`gludin_agit_003_003/004`): зазор `gapY=2` (`155246`..`155248`).
- `19210011` + `19210012` (`gludio_castle_agit_002_001/002`): зазор `gapY=1`.
- `19210013` + `19210014` (`gludio_castle_agit_003_001/002`): зазор `gapY=1`.
- `19210015` + `19210016` (`gludio_castle_agit_004_001/002`): зазор `gapX=2` (`-12637`..`-12639`).
- `20220015` + `20220016` (`dion_castle_agit_003_001/002`): зазор `gapX=1` (`20155`..`20156`).

**Воспроизведение ДО правки:**
`[FAIL] MT1-065 :: gludioInnerLeaks=1 gludioOuterDiag=false agit1722Seam=false agit1921_15Seam=false innerOpenClear=true`

**Минимальная правка:** в `Doors.xml` внутренние узлы первой створки каждой из 7 пар сдвинуты ровно на 1–2 единицы до точного стыка со второй створкой (0-единичный зазор).

**Повтор ПОСЛЕ правки:**
`[PASS] MT1-065 :: gludioInnerLeaks=0 gludioOuterDiag=true agit1722Seam=true agit1921_15Seam=true innerOpenClear=true`
Обе створки образуют непрерывный закрытый контур, а при открытии обеих створок проход свободен. Исторический C4/IL-дефект парных ворот не перенесён.

---

## 3. Замеры нагрузки поиска пути (`MT1-037`, `MT1-046`)

Сцена: коридор Cruma Tower 1st floor (`17781, 113999, -11672` -> `17781, 114599, -11672`), 20 раундов на каждый размер группы, `PathFinding = 2` (runtime cell A* через `NodeBuffer`), `MaxPostfilterPasses = 3`:

| Преследователей (N) | Всего вызовов `findPath` | p50 (мкс / пакет) | p95 (мкс / пакет) | p99 (мкс / пакет) |
|---:|---:|---:|---:|---:|
| **1** | 20 | 189 µs | 215 µs | 242 µs |
| **5** | 100 | 1 092 µs | 1 607 µs | 1 923 µs |
| **20** | 400 | 3 229 µs | 3 708 µs | 5 403 µs |

Масштабирование линейное (~160–200 µs на один вызов `findPath`), искусственные ограничения C0/C1 в IL не требуются и не добавлялись.

---

## 4. Полная матрица результатов по всем 34 пунктам (`MT1-032`–`MT1-065`)

### P0 (6 пунктов — выполнены первыми)

| ID | Вердикт | Фактический результат (измерения и код) | Остаточная неопределённость / эталон IL |
|---|---|---|---|
| **MT1-054** | **PASS (поведение зафиксировано; защита LOS сохранена)** | Открытая линия (контроль): `openControl=true`, `WindStrike(1177)` (`hitTime=4000 > 550`, `castRange=600`) проходит полностью. Закрытая линия: до старта `canSeeTarget=false`; в `Creature.onMagicLaunchedTimer` (L5732) при `skillTime>550` невидимые цели фильтруются, кроме `TargetType.PARTY` + `EffectType.HEAL` (`Greater Group Heal 1219` подтверждён как `PARTY`); в `Creature.reduceCurrentHp` (L6631) при `isPlayer() && !isDOT && skill.getCastRange()>0` без LOS урон обнуляется (`amount=0`), тогда как для NPC-цели (`Monster`) урон применяется (`1000.0 -> 900.0`) и для `isDOT=true` тоже применяется. | По ролику при нанесении урона LOS якобы не проверяется, но хроника источника не доказана. Согласно правилу PR 3, проверка видимости в `reduceCurrentHp` **не отключалась**; вопрос эталона PTS IL оставлен открытым. |
| **MT1-041** | **PASS** | На синтетическом рельефе: ходьба через препятствие `h=24,48,49,80` запрещена (`walk=false`); LOS (`GeoEngine.canSeeTarget`, `MAX_SEE_OVER_HEIGHT=48`, `ELEVATED_SEE_OVER_DISTANCE=2`) проходит через `h=24` и `h=48` (`AB=true, BA=true`) и блокируется на `h=49` и `h=80` (`AB=false, BA=false`). С замковой стены (`z=200`, парапет `z=240`): у самого парапета (`pointIndex<2`) `atEdge=true/true`, при отходе назад (`pointIndex>=2`) `steppedBack=false/false`. | Константа `+24` из видео не навязывалась; подтверждён порог нашей Java-сборки `48`. |
| **MT1-057** | **PASS** | В регионе Giant's Cave (`25_19.l2j`, `x=181500..186500, y=46000..54000`) найдено `4715` многослойных клеток с максимальным разделением этажей `2784` (пример `183100, 51568`: верхний слой `-3232`, нижний `-6016`), слои не склеены; штатный маршрут (`181737, 46469, -4352`) строится чисто (`gcPathNodes=1`). | Правка парапета автором видео не является доказательством дефекта IL-тайла. |
| **MT1-059** | **PASS** | Подтверждено разделение уведомления о касте, фильтрации целей в `onMagicLaunchedTimer` (L5732) и обнуления урона в `reduceCurrentHp` (L6631). Луч `GeoEngine.canSeeTarget(Creature, WorldObject)` начинается строго в координатах `(x,y,z)` актора (без прибавки длины оружия `+60`), а для дверей в LOS передаётся `doubleFaceCheck=true` (L462), для движения — `false` (L687/L831). Через закрытую дверь `19210001` `canSeeTarget(attacker, target)=false`. | Визуальная клиентская анимация каста не означает прохождения урона на сервере. |
| **MT1-061** | **PASS** | На реальной двери `19210001` (`gludio_castle_outter_001`) цикл закрыта -> открыта -> закрыта: `closed(m=true,los=true) -> open(m=false,los=false) -> reclosed=true`, при этом статическая высота тайла `tileZ=-2768 -> -2768` неизменна. | Нет; полностью совпадает с динамической моделью дверей. |
| **MT1-065** | **FIXED & PASS** | Исправлены зазоры 1–2 ед. у 7 пар двустворчатых ворот/дверей в `Doors.xml`. До правки: `gludioInnerLeaks=1, gludioOuterDiag=false, agit1722Seam=false, agit1921_15Seam=false`. После правки: `gludioInnerLeaks=0, gludioOuterDiag=true, agit1722Seam=true, agit1921_15Seam=true, innerOpenClear=true`. | Нет; непрерывная закрытая граница и нормальное открытие обеих створок подтверждены. |

### P1 (18 пунктов)

| ID | Вердикт | Фактический результат (измерения и код) | Остаточная неопределённость |
|---|---|---|---|
| **MT1-033** | **PASS** | `IBlock` 8×8=64; на синтетической клетке с запрещённым восточным ребром: `directAB=false, directBA=false`, диагональный `checkNearestNsweAntiCornerCut(SE)` заблокирован (`cornerCutBlocked=true`), `PathFinding.findPath` строит обход (`detourNodes=3`). | Нет. |
| **MT1-034** | **PASS** | Изолированный тест ступеней вверх и вниз: `dz=32(up=true,dn=true)`, `dz=39(up=true,dn=true)`, `dz=40(up=true,dn=true)`, `dz=41(up=false,dn=true)`, `dz=48(up=false,dn=true)`. Подтверждён порог Java `HEIGHT_INCREASE_LIMIT = 40` вверх и асимметричный спуск вниз. | Эталон PTS IL (32/40/48) открыт; Java-граница `>40` не объявляется эталоном PTS. |
| **MT1-038** | **PASS** | В Abandoned Camp (`-49853, 147089, -2784`, `18_22.l2j`): `baseZ=-2792`, ровный сброс `flatDropZ=-2792`, сброс на склоне `Item.dropMe` -> `GeoEngine.getValidLocation` даёт `(-49653, 147289, -2776)`, точно совпадающий с `geoZ=-2776`. | Визуальная проверка вторым клиентом зависит от клиентских мешей (на сервере слой корректен). |
| **MT1-040** | **PASS** | На коридоре Cruma (`17781, 113999, -11672` -> `+600 Y`): прямая проверка `canMoveToTarget=true`, `Creature.moveToLocation` (L4707) вызывает `findPath(isPlayer())` только при преграде; оба варианта (`playable=true/false`) возвращают 1 сегмент. | Нет. |
| **MT1-042** | **PASS** | При `XY=590` и радиусе `600`: на `Z=0` `2D=true, 3D=true`; на `Z=200` (`hypot=622.98 > 600`) `2D=true, 3D=false`. В `Creature.onMagicLaunchedTimer` (L5725) используется `isInsideRadius3D`, в физических проверках — `getPhysicalAttackRange` (L6537); LOS отделён. | Нет. |
| **MT1-043** | **PASS** | Реальная `WaterZone` `20_21_water1` (`waterZ=-3780, minZ=-4780`): `Z-1 (-3781)=true`, `Z (-3780)=true`, `Z+1 (-3779)=false`, сухой слой ниже `minZ-100=false`. `WaterZone.onEnter/onExit` ставит/снимает `ZoneId.WATER` и останавливает `waterTask`. Единого уровня воды для всей карты нет. | Нет. |
| **MT1-044** | **PASS** | В `20_21_water1` при `swimmerZ=-3800` дно по геодате `bottomGeoZ=-3672`, а `Item.dropMe` через `getValidLocation` привязывает предмет к `dropValidZ=-3672` (на дно), тогда как пловец в `ValidatePosition` (L90) сохраняет клиентский `Z`. | Нет. |
| **MT1-045** | **PASS** | В коридоре Cruma `findPath(playable=true)` и `findPath(playable=false)` используют один и тот же runtime A* `NodeBuffer` (`playerNodes=1, mobNodes=1`), отличия только в повторных проходах `applyPostFiltering` (L282, зависят от `playable` и `MAX_POSTFILTER_PASSES=3`). Игрок искусственно не ухудшается. | Нет. |
| **MT1-046** | **PASS (архитектурное расхождение зафиксировано)** | В нашей сборке `PathFinding=2` использует runtime cell A* (`NodeBuffer.java:125,261`) без предвычисленных файлов PathNodes на ~500 МБ. Замеры p50/p95/p99 приведены в §3 (`p50=189 µs` на 1 вызов). | Иная архитектура поиска пути не является дефектом. |
| **MT1-049** | **PASS** | В `Spawn.initializeNpc` (L412, L456) для нелетающего монстра вне воды подставляется `geoZ` при `|geoZ - newlocz| < 300` и ограничивается `highZ`. На контроле Giran (`83400, 148630`): `geoZ=-3400`, `getSpawnHeight(z+100)=-3400`. | Полигоны спавна не исключают каждое дерево в мире — это особенность территорий, общий Z NPC не занижался. |
| **MT1-050** | **PASS (код + проверка)** | `GeoEngine` реализует точечную модель перемещения без коллизий между акторами (торговцы не блокируют серверный `canMoveToTarget`/`findPath`). Различия клика (`MoveBackwardToLocation`) и клавиатуры (`isCursorKeyMovement` -> `setSyncedXYZ` в `ValidatePosition:143`) разделены в коде. | Поведение Unreal-клиента при клике по торговцу требует живого 3D-клиента. |
| **MT1-051** | **PASS** | На неподвижной цели (`heading=0`, восток `+X`): атакующий спереди (`+X`) -> `front=true`, сбоку (`+Y`) -> `side=true`, сзади (`-X`) -> `back=true`. В `Formulas.java:1915` пороги углов: `<=60°` FRONT, `60°..120°` SIDE, `>=120°` BACK; смещения точки удара на длину оружия нет. | Нет. |
| **MT1-052** | **PASS (код-аудит)** | На сервере входная команда обрабатывается в `MoveBackwardToLocation` -> `Creature.moveToLocation` (L4707), а коррекция расхождения — в `ValidatePosition` (`ValidateLocation`). Предварительный отказ Unreal-клиента без отправки пакета на сервер отделён от серверного отказа/коррекции. | Требует живого клиента для проверки локального отсечения кликов Unreal. |
| **MT1-053** | **PASS** | Проверены данные `SkillData` и две фазы списания MP в `Creature.java` (L1901 `getMpInitialConsume`, L5852 `getMpConsume`): `Wind Strike (1177)` `init=2, main=7`; `Heal (1011)` `init=2, main=8`; `Greater Battle Heal (1218)` `init=18, main=69`. Доли задаются данными каждого навыка. | Нет. |
| **MT1-056** | **PASS (код-аудит)** | В `ValidatePosition.java`: ранний выход при падении `player.isFalling(_z)` (L70); в воде/полёте `Z` принимается напрямую, при `diffSq > 90000` отправляется `ValidateLocation` (L90); на суше при `diffSq < 360000` проверяется `200 < |dz| < 1500` и `|_z - clientZ| < 800` (L102). Вода не приравнена к суше. | Сетевой перехват клиентских пакетов при падении требует живого клиента. |
| **MT1-058** | **PASS (код-аудит)** | Найден точный обработчик квеста `Q00234_FatesWhisper.java:388-401` (`onAttack`): проверяет `st.isCond(7)`, `attacker.getActiveWeaponItem().getId() == 4665` (`PIPETTE_KNIFE`) и `!hasQuestItems(4673)` (`RED_PIPETTE_KNIFE`), после чего меняет нож на красный. Триггер `onAttack` вызывается через `Attackable` при нанесении удара с экипированным `PIPETTE_KNIFE`; LOS проверяется стандартно в `doAttack`/`onMagicLaunchedTimer`. | Личная правка автора ролика не является стандартом IL. |
| **MT1-060** | **PASS** | `GeoEngine.canSeeTarget` (L525) нормализует направление по высоте (`if (nearestToZ > nearestFromZ) swap`), поэтому на всех плоских и высотных сценах рельефа `canSeeTarget(A,B) == canSeeTarget(B,A)` (`atEdge=true/true`, `back=false/false`). Для дверей передаётся `doubleFaceCheck=true` (L462), что не означает «два луча всей геодаты». | Нет. |
| **MT1-063** | **PASS** | Разрушаемая стена замка Gludio `19210003` (`gludio_castle_wall_001`) смоделирована как `Door` с `is_wall="true"`: `isWall=true`, живая блокирует (`alive=true`), разрушенная пропускает (`dead=false`), восстановленная снова блокирует (`revived=true`). | Нет. |

### P2 (10 пунктов)

| ID | Вердикт | Фактический результат (измерения и код) | Остаточная неопределённость |
|---|---|---|---|
| **MT1-032** | **PASS** | Карта покрытия подтверждена: загружено 163 реальных Interlude-региона (`loadedRegions=163, nullRegions=861`), `NullRegion` отделён от реальных `Region`. | Размер отдельного файла не является нормативом. |
| **MT1-035** | **PASS** | Зафиксированы SHA-256 ключевых тайлов, проверена двусторонняя связность шва `19_21 <-> 20_21` (`z(-16)=-3720, z(+16)=-3736, AB=true, BA=true`), автоматической подмены карт нет. | Нет. |
| **MT1-036** | **PASS** | Подтверждены константы `IBlock.BLOCK_CELLS_X=8, BLOCK_CELLS_Y=8, BLOCK_CELLS=64`; плоские участки хранятся в `FlatBlock`, склоны — в `ComplexBlock`, многослойные — в `MultilayerBlock`. | Нет. |
| **MT1-037** | **PASS (НЕ INTERLUDE)** | Замер 1 / 5 / 20 преследователей на Cruma: `p50 = 189 / 1092 / 3229 µs`, `p99 = 242 / 1923 / 5403 µs`. Исторические ограничения C0/C1 в IL не добавлялись. | Нет. |
| **MT1-039** | **PASS (НЕ INTERLUDE)** | Вход Catacomb of the Branded (`46217, 170290, -4983`, `21_23.l2j`): геодата загружена, `geoZ=-4976`, `walk64=true`. Смешения версий C1/C4 нет. | Нет. |
| **MT1-047** | **PASS** | Синтетическое П-образное препятствие с закрытым восточным ребром пройдено в обе стороны: `pathAB=4` узла, `pathBA=4` узла, каждый сегмент проверен через `canMoveToTarget=true`. | Порядок равноценных путей не фиксируется как обязательный. |
| **MT1-048** | **PASS** | Сжатие пути на 49-клеточной прямой: `raw=1 -> filtered=1` (встроенное коллинеарное сжатие); на П-образном препятствии: `raw=10 -> filtered=4` (`applyPostFiltering`, `MAX_POSTFILTER_PASSES=3`). Все сегменты валидны. | Фиксированный коэффициент сжатия не требуется. |
| **MT1-055** | **PASS (код-аудит)** | Серверный `Z` в Giran (`83400, 148630`) стабильно привязан к геодате (`geoZ=-3400`), клиентский рендер и физика FPS отделены от серверного `ValidatePosition`. | Сравнение двух разрешений экрана/FPS требует живого 3D-клиента. |
| **MT1-062** | **PASS (НЕ INTERLUDE)** | `GeoEngine.canMoveToTarget` через закрытую дверь `19210001` возвращает `false` одинаково для игроков и NPC/монстров. Поведение Off C4 (игнор дверей мобами) не переносилось. | Нет. |
| **MT1-064** | **PASS (НЕ INTERLUDE)** | Одиночная дверь Zaken `21240006` (`Devil_006`) блокирует движение и LOS в закрытом состоянии (`move=true, los=true`) и пропускает в открытом (`move=false`). В `ValidatePosition.java:138` стоит защита от door-logout эксплойта (`!DoorData.checkIfDoorsBetween` перед `setLastServerPosition`). | Старое поведение C1/C2 не воспроизводится. |

---

## 5. Проверка инвариантов репозитория и сборки

- `ant jar` на JDK `27.0.1.1+4`: **BUILD SUCCESSFUL**
- `python3 tools/ci/compile_datapack_scripts.py`: проверено ниже (0 ошибок)
- Живой изолированный старт LoginServer + GameServer (163 региона геодаты): **0 WARNING / 0 SEVERE**
- Инварианты `main`: рейты `x1`, `StartStage = D`, Phantom `Enabled = False`, пустые `GrokApiKey` и `gameservers.sql`, отсутствие `hexid.txt`, бинарных `.zip` и секретов.

## 6. Команды воспроизведения

```bash
export JAVA_HOME=/workspace/l2-interlude-setup/tools/jdk-27.0.1.1+4
export PATH="$JAVA_HOME/bin:$PATH"
(cd L2J_Mobius_CT_0_Interlude && ant jar)

CP="$PWD/build/dist/libs/*:$PWD/L2J_Mobius_CT_0_Interlude/dist/libs/*"
javac -cp "$CP" -d /tmp/s14_3_classes tools/qa/stage14/Stage14GeodataAndPathfindingTest.java
# Запуск в изолированном runtime с распакованной Interlude-геодатой и временной БД:
(cd /path/to/isolated/game && java -Xmx3072m -cp "/tmp/s14_3_classes:$CP" Stage14GeodataAndPathfindingTest ./data/geodata)
```
