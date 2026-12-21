# Human-like Phantom AI Upgrade — Аудит, реализация и QA-отчёт

**Дата:** 2026-12-21  
**Базовый коммит:** `470b5945` (`main`)  
**Ветка:** `codex/phantom-humanlike-ai`  
**Сборка:** JDK 27 (`ant jar` = `BUILD SUCCESSFUL`)

---

## 1. Аудит текущих «ботских» маркеров в `custom/phantom/`

Перед доработкой проведён полный аудит всех классов подсистемы (`PhantomBrain`, `PhantomManager`, `PhantomWalker`, `PhantomGear`, `PhantomConfig`, `PhantomWorld`, `PhantomStores`, `PhantomParty`, `chat/PhantomChat`, `chat/PhantomChatRouter`, `chat/TemplateBrain`, `chat/GrokBrain`) и конфигураций `Phantom.ini` / `phantom_chat_ru.txt`. Выявлены следующие конкретные маркеры, по которым опытные игроки Interlude отличают ботов:

| # | Маркер («палево») | Где находился в коде | Что именно выдавало бота |
|---|-------------------|----------------------|--------------------------|
| 1 | **Отсутствие индивидуальности и плоский суточный онлайн** | `PhantomBrain`, `PhantomManager` | Роль (`_farmer`, `_merchant`) перекидывалась случайно при каждом входе; одинаковый равномерный тик `Rnd.get(900, 2200)`; после волны входа онлайн оставался плоским 24/7 без длительности сессий и прайм-тайма. |
| 2 | **Короткие однотипные визиты в городе без поворота к живым NPC** | `PhantomBrain.enterTown`, `doErrands`, `thinkTown` | Поиск точек шёл только по статическим координатам `PhantomWorld.closest`, без обращения к живым NPC в радиусе видимости и без поворота лицом к NPC; пауза у NPC была слишком короткой (4–14 с), а посадка в городе делалась монеткой 4%/10% каждый тик вместо осмысленных AFK-пауз. |
| 3 | **Полное отсутствие соцреакций на живых игроков** | `PhantomBrain`, `PhantomManager` | Фантомы игнорировали бафы, хил и воскрешение от живых игроков, не реагировали на KS по своему мобу и не отвечали на флаг/ПК в PvP (`findMobAttacker` искал только `Monster`). |
| 4 | **Мгновенный лут и отсутствие кайта у дальнобойных классов** | `PhantomBrain.pickupLoot`, `attack`, `thinkRest` | Лут поднимался на следующем же тике после смерти моба без человеческой задержки реакции; лучники, маги и суммонеры стояли в упор к мили-мобам; подъём после регена происходил в точную миллисекунду достижения порога. |
| 5 | **Однотипные ники, одинаковый `+0` шмот и плоская задержка чата** | `PhantomManager.generateName`, `PhantomGear.equipForLevel`, `PhantomChatRouter.direct` | Все фантомы одного уровня носили одинаковую экипировку ровно `+0`; генератор имён часто выдавал шаблоны вида `xBossx` / 4-значные числа; задержка ответа в чате не зависела от длины сообщения; в `phantom_chat_ru.txt` не было разделов под соцреакции. |

---

## 2. Реализованные улучшения (Human-like Phantom AI)

Сохранена единая легковесная архитектура планировщика (`PhantomTaskManager`, **0 потоков на фантома**), полная обратная совместимость со всеми админ-командами (`//phantom_*`) и счётчиком `World.OnlineBreakdown`.

### 2.1. `PhantomPersona` — стабильный характер, привычки и суточная кривая онлайна
- Новый класс `org.l2jmobius.gameserver.custom.phantom.PhantomPersona`: детерминированный 64-битный хэш (`SplitMix64`) от `(objectId, name)` — персонаж сохраняет характер между релогами и перезапусками без изменения схемы БД.
- **5 архетипов:** `SOLO_GRINDER` (~32%), `PARTY_SOCIAL` (~24%), `TRADER_CRAFTER` (~16%), `CASUAL_EXPLORER` (~16%), `PVP_HUNTER` (~12%).
- **Персональные параметры:** `pvpStyle` (`FIGHT_BACK`, `KITE_AND_FIGHT`, `RETREAT_SOE`), `chatterFactor` (0.35–1.65), `afkTendency` (0.15–0.88), `sessionMinutes` (35–210 мин), `peakHour` (с перекосом в вечерний прайм-тайм 18:00–23:00), `gearVarianceOffset` (`-1..+3`).
- **Суточная кривая 24h (`diurnalMultiplier` / `targetOnlineCount` + `PhantomManager.diurnalTick`):** тихая ночь (02:00–06:59, ~25%) → утренний рост → дневное плато (~70%) → вечерний прайм-тайм (18:00–23:59, до 100%). Органические ступенчатые входы/выходы (только вне боя и пати; `TRADER_CRAFTER` может вместо выхода оставаться в торговой лавке).
- **Человеческий джиттер (`humanDelayMs`):** скошенное распределение (сумма 3 равномерных выборок + 10% «длинного хвоста») вместо плоского `Rnd.get`.

### 2.2. Осмысленные городские маршруты и AFK-паузы (`PhantomBrain`)
- `findNearbyTownNpc` сканирует реальных видимых NPC города через `World.forEachVisibleObjectInRange` (`Teleporter`, `Warehouse`, `Merchant`/бакалея/кузнец, `VillageMaster`/Newbie Guide/Class Master) с фоллбеком на `PhantomWorld.closest`.
- При подходе к NPC фантом **поворачивается лицом** (`faceCreature` через `LocationUtil.calculateHeadingFrom` + `ValidateLocation`) и выдерживает естественную паузу **8–35 сек** (у GK — 3–8 сек).
- Вместо монетки сидеть/вставать каждый тик введены осмысленные блоки **AFK/отдыха 20–90 сек**, зависящие от `afkTendency` персоны.

### 2.3. Социальные реакции на живых игроков (`PhantomManager` + `PhantomBrain`)
- Глобальный слушатель `ON_CREATURE_SKILL_USE`: при получении бафа, хила или воскрешения от **живого (не-фантомного) игрока** фантом с человеческой задержкой **1.2–4.5 сек** поворачивается, делает `SocialAction` (поклон `7` / победа `3`) и/или пишет короткое «спс!» из `[social_thanks]` (с кулдауном `SocialReactionCooldownSec = 45`).
- Глобальный слушатель `ON_CREATURE_DAMAGE_RECEIVED`:
  - **KS-детекция (`onPlayerHitMyTarget`):** если живой игрок бьёт заклеймленного моба фантома, `CASUAL_EXPLORER` / `TRADER_CRAFTER` вежливо уступают (`[social_ks_polite]`) и меняют цель, а `SOLO_GRINDER` / `PVP_HUNTER` реагируют репликой `[social_ks]`.
  - **PvP / флаг / ПК (`onPlayerAttackedMe` + `handlePvpThreat`):** реакция по `decidePvpAction(pvpStyle, hpRatio)` — отпор (`FIGHT_BACK`), кайт + бой (`KITE_AND_FIGHT`) или побег/SoE (`RETREAT_SOE`, принудительно при HP < 30%) + реплика `[social_pvp]`.

### 2.4. Бой по классам, кайт, естественный лут и реген (`PhantomBrain`)
- **Естественная задержка лута (`computeLootDelayMs`):** 350–1 400 мс с джиттером после убийства моба — убирает мгновенный «пылесос» в тот же тик.
- **Гео-валидированный кайт (`isRangedClass` + `computeKiteLocation`):** лучники, маги, суммонеры и хилеры при сближении мили-цели ближе `RangedKiteMinDist` (175) отступают на `RangedKiteStepDist` (260), проверяя 5 векторов отхода через `GeoEngine.getHeight` и `GeoEngine.canMoveToTarget`.
- **Естественный подъём после регена:** задержка 1–4 сек после достижения `RestUntilPercent`.

### 2.5. Ники, разброс экипировки и живой Interlude x1 чат
- `PhantomManager.generateName`: добавлен пул `INTERLUDE_HANDLES`, расширены естественные RU/EN ники, убраны шаблонные `xBossx` и 4-значные числа.
- `PhantomGear.applyGearVariance`: тонкий детерминированный разброс заточки (`+0..+3` на оружии и `+0..+2` на броне для уровней 20+, строго в рамках `ServerStage` / `StartStage = D`).
- `PhantomChatRouter.computeTypingDelayMs`: задержка набора **2–6 сек пропорционально длине текста** для обоих мозгов (`TemplateBrain` и `GrokBrain`).
- `dist/game/data/phantom/phantom_chat_ru.txt`: добавлены разделы `[social_thanks]`, `[social_ks]`, `[social_ks_polite]`, `[social_pvp]`, `[amb_lfp_x1]`, `[amb_town_x1]`.

---

## 3. Автотесты и изолированные живые прогоны

### 3.1. Сборка и автотест (`tools/qa/phantom/PhantomHumanlikeAiTest.java`)
- `ant jar` (JDK 27): **`BUILD SUCCESSFUL`** (1 625 файлов, 8 сек).
- `PhantomHumanlikeAiTest`: **12/12 PASS**:
  - `persona.determinism` — стабильность всех 7 полей персоны.
  - `persona.archetype_distribution` — 5 архетипов на 1 000 персонажей (`SOLO_GRINDER=344, PARTY_SOCIAL=241, TRADER_CRAFTER=149, CASUAL_EXPLORER=164, PVP_HUNTER=102`).
  - `persona.gear_variance_spread` — присутствуют все смещения `[-1, 0, 1, 2, 3]`.
  - `diurnal.curve_shape` — `04h=0.25 (25) < 09h=0.52 < 14h=0.73 (73) < 20h=1.00 (100)`.
  - `timing.human_jitter_non_uniform` — 200/200 уникальных задержек в `[8000, 35000]`.
  - `combat.natural_loot_delay` — 135/150 уникальных задержек в `[350, 1400]` мс.
  - `social.pvp_decision_matrix` — все стили + принудительный `RETREAT_SOE` при HP < 30%.
  - `combat.ranged_kite_contract` — null-safety и контракт `isRangedClass`.
  - `chat.typing_delay_proportional` — короткая фраза ~2 000 мс vs длинная ~5 486 мс (строго в `[2000, 6000]`).
  - `chat.ru_templates_integrity` — 42 раздела, все новые соцразделы заполнены, пустых разделов нет.
  - `invariants.phantom_ini_defaults` — `Enabled=False`, `AutoSpawnCount=0`, `GrokApiKey=''`, `ChatBrain=template`.
  - `invariants.server_rates_stage_fake` — `RateXp=1`, `RateSp=1`, `StartStage=D`, `EnableFakePlayers=False`.

### 3.2. Изолированный стенд MariaDB (`127.0.0.1:33201`, `l2phantom_qa`)
- **Boot A (Production Default: `Enabled = False`):**
  - `LoginServer` (порты `21201` / `9201`) + `GameServer` (порт `7901`) поднялись за 12 с, `Registered on login as Server 1: Bartz`.
  - **`0 WARNING / 0 SEVERE`** в обоих логах.
  - Заспавнено фантомов: **0** (в логах и в таблице `characters`).
- **Boot B (Isolated ZBT Simulation: временный оверрайд `Enabled = True`, `AutoSpawnCount = 25` только в `/tmp/l2dex-phantom-qa/runtime/`, ~65 сек soak):**
  - **Первый прогон (свежий старт):** созданы 25/25 фантомов (`created=25, failed=0`), `World.OnlineBreakdown`: **`livePlayers=0, liveGm=0, phantoms=25, offlineTraders=0, total=25`**.
  - Распределение персон: `{SOLO_GRINDER=4, PARTY_SOCIAL=6, TRADER_CRAFTER=4, CASUAL_EXPLORER=4, PVP_HUNTER=7}`.
  - Активность за 60 сек: `kills=162`, `pickups=205`, `trips=24`, `chat ambient=27`, `decisions=1465` (**0.17% одного ядра CPU**), `stuck=0`, `badPlaces=0`, **`0 WARNING / 0 SEVERE`** в `GameServer`.
  - **Повторный прогон (рестарт с восстановлением из БД):** все 25 фантомов восстановились (`restored=25, created=0`) с **идентичным** распределением персон (`{SOLO_GRINDER=4, PARTY_SOCIAL=6, TRADER_CRAFTER=4, CASUAL_EXPLORER=4, PVP_HUNTER=7}`), `kills=156`, `pickups=200`, `chat ambient=28`, `stuck=0`, **`0 WARNING / 0 SEVERE`** в `GameServer`, чистый `SIGTERM` shutdown.

---

## 4. Как безопасно включить режим соло-ЗБТ на Windows

В репозитории и релизных сборках фантомы **выключены по умолчанию** (`Enabled = False`, `AutoSpawnCount = 0`). Чтобы включить их локально для соло-ЗБТ на Windows:

1. Откройте `game\config\Custom\Phantom.ini` (только на тестовом сервере, не коммитьте в прод).
2. Выставьте:
   ```ini
   Enabled = True
   AutoSpawnCount = 40
   AutoSpawnDelaySec = 15
   DiurnalEnabled = True
   ```
3. Запустите `StartLoginServer.bat` и `StartGameServer.bat`.
4. В игре проверьте работу через GM-команды:
   - `//serverinfo` — раздельный учёт живых игроков, фантомов и офлайн-торговцев.
   - `//phantom_info` — сводка по состояниям, персонам, экономике и CPU.
   - Подойдите к фантому, бафните/похильте его (проверите соцреакцию «спс!» + поклон) или посмотрите городские маршруты у NPC в Гиране/Глудине.
5. По окончании ЗБТ верните `Enabled = False` и `AutoSpawnCount = 0` (или выполните `//phantom_purge` для очистки тестовых персонажей аккаунта `#phantoms`).
