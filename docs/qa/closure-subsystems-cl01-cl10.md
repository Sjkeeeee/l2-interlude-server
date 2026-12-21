# Master Toma Research Closure — Block A: Подсистемы и QA-регрессии (CL-01..CL-10)

Дата: 21–22.12.2026 (Europe/Amsterdam, UTC+1)  
Базовый коммит `main`: `dfb3009d`  
Ветка: `codex/closure-subsystems-cl01-cl10`  
Харнес: `tools/qa/closure/ClosureSubsystemsTest.java` (JDK 27, `--with-db`, 163 тайла реальной геодаты Interlude `.l2j`, изолированная БД MariaDB `l2closure_a_qa`)

## 1. Сводка и результаты YouTube-расшифровок (TubeAlfred)

Для закрытия исследовательского пробела по дополнительным роликам Master Toma выполнены запросы через `user-Tubealfred-youtube`:

| Код | Video ID | Название | Статус расшифровки | Ключевые безопасные техфакты и версионные оговорки |
|---|---|---|---|---|
| **X04** | `V6q9r_fMBLk` | Как работают кубики в Lineage 2? (2021-02-22) | **FETCHED** (RU auto, 121 сегмент, 4 387 симв.) | Master Toma описывает модель кубиков C1–C4/PTS: HP-пороговые условия (хил-кубик: три диапазона HP 90–60% / 60–30% / <30%, окно перезарядки/блока), агрессивные/дебафф-кубики срабатывают в диапазоне HP цели. **Версионная оговорка:** историческое описание C1–C4 PTS не является автоматическим требованием Interlude; в L2Dex проверяются собственные XML-шаблоны `data/stats/cubics/` и режимы `Cubic.java`. |
| **X07** | `j0QmP3pHKzM` | CA или SA (Special Abilities) — механика, как и где качать CA (2021-03-30) | **FETCHED** (RU auto, 23 373 симв.) | Master Toma разбирает C2–C4 механику Soul Crystal / SA: активация кристалла на монстре при <=50% HP, проверка резонанса (строго 1 кристалл в инвентаре), режимы last-hit и party, сохранение заточки при вставке SA. **Версионная оговорка:** числовые шансы и поломки C2–C4 не переносятся в Interlude; проверяется собственная спецификация L2Dex (`LevelUpCrystalData.xml`, `Q00350_EnhanceYourWeapon`, SA-мультиселлы `maintainEnchantment="true"`). |
| **X05** | `cHN8Uy9xgog` | Как рассчитывается шанс дропа квестовых итемов. Группы дропа. (2021-02-22) | **SOURCE_BLOCKED** (метаданные получены, `no_captions`, 0 сегментов) | Субтитры у видео отсутствуют на стороне YouTube; утверждения из ролика не выдумывались и в код не переносились. |

## 2. Подтверждённые исправления в рамках собственной спецификации Interlude

### [FIX] `CL-02` — Защита жизненного цикла кубиков от утечки задач и преждевременного вытеснения
- **Файлы:**
  - `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/actor/Player.java` (`addCubic`, новый перегруженный `removeCubic(Cubic)`)
  - `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/actor/tasks/cubics/CubicDisappear.java`
  - `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/actor/tasks/cubics/CubicHeal.java`
  - `L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/actor/tasks/cubics/CubicAction.java`
- **Причина:** `Player.addCubic(cubicId, ...)` заменял существующую запись в `_cubics` через `_cubics.put(cubicId, cubic)` без вызова `oldCubic.stopAction()` и `oldCubic.cancelDisappear()`. При прямом вызове `addCubic` или гонке призыва (например, партийный и собственный призыв одного ID) периодические задачи старого экземпляра утекали, а срабатывание его `CubicDisappear` (или `CubicHeal`/`CubicAction`) вызывало `removeCubic(cubicId)` по ID и вытесняло **новый** активный кубик.
- **Исправление:**
  1. `Player.addCubic` при замене существующего экземпляра немедленно отменяет `oldCubic.stopAction()` и `oldCubic.cancelDisappear()`.
  2. Добавлен `Player.removeCubic(Cubic)` на базе `_cubics.remove(cubic.getId(), cubic)` — удаляет запись и шлёт `broadcastUserInfo()` только если в реестре всё ещё находится именно этот экземпляр.
  3. `CubicDisappear`, `CubicHeal` и `CubicAction` переведены на `removeCubic(_cubic)`.
- **Регрессия:** подтверждено автотестами `CL-02.replace_cancels_old_tasks` и `CL-02.stale_disappear_no_evict`.

## 3. Сводная таблица карточек CL-01..CL-10 (с версионной маркировкой CL-11)

| ID | Приоритет | Тема | Статус (Server / Headless) | Клиентский gate | Ключевые факты и измерения (`tested_sha = dfb3009d + fix`) |
|---|---|---|---|---|---|
| **CL-01** | P1 | Кубики: реестр данных и режимы выбора | **PASS** | N/A | 9 XML-файлов (`cubic-01.xml`..`cubic-09.xml`), 67 шаблонов (ID 1..9), 87 ссылок на скиллы — `missingSkills=0`, `invalidRates=0`, `invalidDurationOrDelay=0`; `targetTypes={HEAL=7, TARGET=60}`, `selectionModes={RANDOM=67}`; `getCubicSkill()` возвращает валидный non-priority скилл для 9/9 ID. |
| **CL-02** | P1 | Кубики: жизненный цикл | **PASS (FIXED)** | **LIVE CLIENT REQUIRED** (`NOT_TESTED_HEADLESS`) | Реестр, FIFO `removeFirstCubic()`, `stopCubicsByOthers()`, отмена задач при замене в `addCubic()`, защита от устаревшего `CubicDisappear`, полная очистка `stopCubics()` — 6/6 проверок PASS. 3D-отображение кубиков в клиенте — отдельный клиентский gate. |
| **CL-03** | P1 | Soul Crystal / SA | **PASS** | N/A | Реализация локализована: `LevelUpCrystalData.java` + `LevelUpCrystalData.xml` (39 кристаллов, 3 цвета × этапы 0→13, `missingItems=0`; 125 NPC, `missingNpcs=0`, `absorbTypes={FULL_PARTY=15, LAST_HIT=625, PARTY_ONE_RANDOM=23}`), `Q00350_EnhanceYourWeapon.java` (резонанс >1 кристалла), 12/12 SA-мультиселлов с `maintainEnchantment="true"`, `DEFAULT_STAGE=0 (D)`. DB round-trip на `l2closure_a_qa`: апгрейд `4629→4630` и обмен SA `84→6313` сохраняют `enchant_level=7` и `loc=INVENTORY`. |
| **CL-04** | P1 | Полнота веток квестов | **PASS** | N/A | Проверен аудит 4 не-профессионных IL-квестов (без дублирования Stage 10): `Q00330_AdeptOfTaste` (43 HTML, 0 отсутствующих), `Q00350_EnhanceYourWeapon`, `Q00001_LettersOfLove` (12 HTML, 0 отсутствующих), `Q00108_JumbleTumbleDiamondFuss` (34 HTML, 0 отсутствующих) — у всех подтверждены ветки `startQuest`, `exitQuest` и выдача награды без битых HTML-ссылок. |
| **CL-05** | P1 | Согласованность рецептов | **PASS (Server)** | **LIVE CLIENT REQUIRED** (нет `.dat` клиента) | Проверены все **871** рецепт в `RecipeData` / `Recipes.xml`: `missingRecipeItem=0`, `missingProduct=0`, `missingIng=0`, `dupIngRecipes=0`, корректные `count>0`, `successRate∈[1..100]`, `level∈[1..9]`. `Forest Bow` подтверждён в IL (`id=10, recipeId=1794, ingredients=4`). Сверка с клиентским `recipe-c.dat` / `itemname-e.dat` остаётся `LIVE CLIENT REQUIRED`. |
| **CL-06** | P1 | Водная зона: симуляция и индикация | **PASS (Server)** | **LIVE CLIENT REQUIRED** (3D анимация плавания) | Загружено 447 `WaterZone`; `startWaterTask()` идемпотентен, `WaterTask` снимает ровно `max(1, maxHp/100)` (1007.0 → 996.9, `actualLoss=10.07`), `stopWaterTask()` обнуляет `_taskWater` и отправляет `SetupGauge(objId, 2, 0)`; `doDie()` и `stopAllTimers()` гарантируют очистку. |
| **CL-07** | P1 | Спавны и физическая доступность | **PASS** | **LIVE CLIENT REQUIRED** (ручной осмотр кандидатов) | Наложены **11 862** точечных XML-спавна на **163** реальных `.l2j` тайла геодаты и `ZoneManager`: `highDeltaZ(>200)=568` (в т.ч. 31 в `WaterZone`/`BossZone`, остальные — многоуровневые интерьеры/башни/замки, не являющиеся авто-багами), `blocked4Dir=6`: 4 статичных осадных алтаря (`35322`, `35469`, `35514`, `35515` — норма), `31273 Borodin` (интерьер кузницы, `dZ=549`), `22125 Solina Lay Brother` (Монастырь Безмолвия, `dZ=0`). Не дублирует статический аудит ссылок Stage 17.1. |
| **CL-08** | P1 | Визуализация отдельных действий | **PASS (Server)** | **LIVE CLIENT REQUIRED** (3D клиентская анимация) | Проверены 5 обработчиков расходников (`SoulShots`, `SpiritShot`, `BlessedSpiritShot`, `BeastSoulShot`, `BeastSpiritShot`) и `Creature.onHitTimer`: 5/5 шлют ровно 1 `MagicSkillUse` на активацию, 5/5 защищены проверкой `isChargedShot()`, в `onHitTimer` дублирующего `MagicSkillUse` нет. |
| **CL-09** | P1 | Персональные исключения NPC и эпиков | **PASS** | N/A | Каталогизированы все 9 эпиков (`QueenAnt 29001`, `Core 29006`, `Orfen 29014`, `Zaken 29022`, `Baium 29020`, `Antharas 29019`, `Valakas 29028`, `Frintezza 29045`, `Sailren 29065`): 9/9 шаблонов, 9/9 AI-скриптов с индивидуальными правилами зон/телепорта/неподвижности/возврата, 10 `BossZone`, сверено с `docs/elmorelab-checklist.md` (включая сохранение флагов мобильности при `ServerStage` seal/unseal). |
| **CL-10** | P1 | Семейство призванных существ | **PASS** | N/A | Проверены все **48** эффектов `name="Summon"` в XML-скиллах: `invalidNpcIds=0`, `invalidExpMultipliers=0`, `distinctMultipliers=[0.1, 0.7, 0.85, 0.9, 0.95, 1.0]`. Проверен контракт `Servitor.getExpMultiplier()` в соло (`Attackable.calculateRewards`: `10000 * 0.7 = 7000`) и пати (`Party.distributeXpAndSp`: `10000 * 0.5 * 0.7 = 3500`). |

## 4. Верификация сборки, автотестов, чистого старта и инвариантов

- **Сборка JDK 27 (`ant jar`):** `BUILD SUCCESSFUL` (1 624 файла, 7 сек).
- **Харнес `ClosureSubsystemsTest --with-db`:** **25/25 PASS, 0 FAIL** (включая `INV-01.baseline_invariants`: `x1=true`, `startStage=0 (D)`, `phantomOff=true`, `gameserversSqlEmpty=true`, пустой `GrokApiKey`, отсутствие `hexid.txt` и секретов в репозитории).
- **Изолированный запуск LoginServer (21191/9191) + GameServer (7891) на `l2closure_a_qa` (MariaDB 33191):** `READY=1`, `0 WARNING / 0 SEVERE` (GameServer загружен за 15 сек, зарегистрирован на LoginServer, чистое завершение по `SIGTERM`).
- **Оставшиеся риски (честные внешние gates):** клиентская 3D-визуализация (`CL-02`, `CL-06`, `CL-08`), сверка клиентского текста рецептов `.dat` (`CL-05`), визуальный обход 2 интерьерных spawn-кандидатов (`CL-07`: `31273`, `22125`), а также отсутствие субтитров у ролика `X05` (`SOURCE_BLOCKED`).
