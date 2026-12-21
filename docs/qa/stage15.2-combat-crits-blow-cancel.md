# Этап 15 — PR 15.2: Контракты боевой системы, критические удары, Blow, щит и Cancel (MT15-018–MT15-033)

**Ветка:** `codex/stage15-2-combat-crits-blow-cancel`  
**Опорный коммит `main`:** `8bd2ad0cee188c892822a1a9e33ac29539060d36`  
**Среда проверки:** Linux, JDK 27 (`27.0.1.1+4`), `ant jar` = `BUILD SUCCESSFUL`, реальный XML-датапак `L2J_Mobius_CT_0_Interlude/dist/game/data`.  
**Харнес:** `tools/qa/stage15/Stage15CombatCritsCancelTest.java` (**23/23 PASS, 0 FAIL**).  
**Изолированный live-boot:** MariaDB (`33152`, БД `l2stage152_qa`) + LoginServer (`21152/9152`) + GameServer (`7852`, `env -u DISPLAY`) -> `READY=1`, `0 WARNING / 0 SEVERE` (загрузка за 13 с, `EnchantSkillTreeData: Loaded 14550 enchant skills`, `Registered on login as Server 1: Bartz`).  
**P0 Gate:** **PASS** (все 8 P0-карточек и 8 P1-карточек закрыты воспроизводимыми измерениями и независимыми расчётными эталонами).

---

## 1. Итоги по приоритетам и изменения в репозитории

| Приоритет | Всего | PASS | Правки продакшн-данных / кода |
| --- | ---: | ---: | --- |
| P0 | 8 | 8 | 0 (поведение ядра `Formulas.java` и `Cancel` подтверждено без переписывания по слухам) |
| P1 | 8 | 8 | 1 файл датапака: `EnchantSkillTreeData.xml` (исправлены 6 подтверждённых структурных багов непрерывности по `MT15-033`, 124 ошибки -> 0) |
| P2 | 0 | 0 | — |
| **Всего** | **16** | **16** | **1 datapack fix + 1 автоматизированный Java-харнес + отчёт и CSV** |

### Подтверждённый баг и фикс (`MT15-033` — `EnchantSkillTreeData.xml`)

Полная кросс-валидация всех 14 551 записей `EnchantSkillTreeData.xml` против `SkillData` и `DocumentSkill` (где Route 1 = `101..130`, Route 2 = `141..170`, а `RequestExEnchantSkill` требует точного совпадения `minSkillLevel` и ненулевого `SkillData.getSkill(id, level)`) выявила **124 структурные ошибки** до патча (6 конкретных навыков):

1. **`id=284` (`Hurricane Assault`, `levels=40`):** строка `level="141"` (`+1 Cost`) имела `minSkillLevel="7"` вместо `"40"` — игрок с максимальным базовым уровнем 40 не мог открыть Route 2. Исправлено на `minSkillLevel="40"`.
2. **`id=404` (`Mass Shackling`, `levels=5` в `00400-00499.xml` и `Paladin.xml`):** все 60 строк (`101..130` и `141..170`) имели `baseLevel="10"`, а стартовые `101`/`141` — `minSkillLevel="10"`, из-за чего навык был полностью недоступен для заточки. Исправлено на `baseLevel="5"` и `minSkillLevel="5"` на стартах обеих веток.
3. **`id=1381` (`Mass Fear`, `levels=5`, `enchantGroup2="1"`):** ветка 2 была пронумерована в стиле Gracia/H5 (`201..230`), хотя `DocumentSkill` загружает `enchantGroup2` в `141..170` (`SkillData.getSkill(1381, 201..230) == null`). Перенумеровано в `141..170` (`minSkillLevel="5"`, далее `141..169`).
4. **`id=1382` (`Mass Gloom`, `levels=5`, `enchantGroup2="1"`):** аналогичная ошибка нумерации ветки 2 (`201..230` -> `141..170`).
5. **`id=1401` (`Major Heal`, `levels=11`):** строка `level="141"` (`+1 Cost`) имела `minSkillLevel="10"` вместо `"11"` — недоступна при максимальном базовом уровне 11. Исправлено на `minSkillLevel="11"`.
6. **`id=1402` (`Major Group Heal`, `levels=5`):** лишняя «сиротская» строка `level="230" minSkillLevel="229"` (`SkillData.getSkill(1402, 230) == null`) поверх уже полных веток `101..130` и `141..170`. Удалена.

**До патча:** `totalRows=14551, routes=486, structuralErrors=124` (`FAIL`).  
**После патча:** `totalRows=14550, routes=485, structuralErrors=0` (`PASS`), live-boot чисто загрузил `14550 enchant skills` без единого `WARNING`.  
*Отдельное наблюдение (не менялось без утверждённого правила):* в таблице сохранены 1 455 розничных строк с немонотонным шансом по уровню персонажа (`rate78=92 > rate79=91, rate80=91` на рангах +4..+6) — шансы заточки не правились по контракту этапа 15.

---

## 2. Матрица результатов по карточкам `MT15-018`–`MT15-033`

| ID | Приоритет | Test ID | Фактические измерения и независимый эталон | Статус |
| --- | --- | --- | --- | --- |
| **MT15-018** | P0 | `MT15-018.hit_cond_bonuses`, `crit_no_pos_buff_invariant`, `crit_pos_buff_sectors`, `phys_pos_multipliers` | `HitConditionBonusData`: front=`-10`, side=`-5` (+5), back=`0` (+10), high=`-7` (+3 при `diffZ>50`), low=`-13` (-3 при `diffZ<-50`, с учётом ночного `dark=-10`), `calcHitChance(0)=900`. Без позиционных бафов `calcCrit` инвариантен к направлению/высоте (`base=132/1000`, N=20000: front=`0.1306`, back+high=`0.1281`, допуск `±0.0108`). С `Focus Chance (356)`: `CRITICAL_RATE_POS` даёт ровно `92.40` (×0.7), `171.60` (×1.3), `211.20` (×1.6). Множители `getPhysicalPositionMultiplier`: normal `1.0/1.05/1.2`, crit `1.0/1.025/1.1`. | **PASS** |
| **MT15-019** | P1 | `MT15-019.weapon_categories_crit` | При `DEX=30` (`dexBonus=1.1000`, `MAX_PCRIT_RATE=500`): `DAGGER=132`, `BOW=132`, `SWORD=88`, `DUAL=88`, `POLE=88`, `BLUNT=44`, `DUALFIST=44` — 100% совпадение с `xmlCrit * dexBonus * 10`, шкала 1000 = 100%, скрытой подмены DEX нет. | **PASS** |
| **MT15-020** | P1 | `MT15-020.dex_nonlinear_growth`, `crit_buffs_individual_and_combined` | Нелинейный рост `DEXbonus` на одинаковом шаге `+5`: `20->25` (+0.0400), `30->35` (+0.0500), `40->45` (+0.0600). Бафы на мече (`base=88`): `Focus 1077 lv3` = `114` (×1.3), `Song of Hunter 269` = `176` (×2.0), вместе = `229` (×2.6), точное совпадение с `Calculator.calc`. | **PASS** |
| **MT15-021** | P0 | `MT15-021.six_blow_weapon_admission`, `blow_3_sectors_statistical`, `lethal_rate_branches` | Все 6 кинжальных умений QA8 (`16, 30, 263, 321, 344, 409`): допуск `DAGGER=true`, `SWORD=false`. Секторы ±60° (N=20000): `Backstab front=0.0318` (эталон `0.0300`), `Backstab back=0.7534` (эталон `0.7590`), `Deadly Blow side=0.4873` (эталон `0.4840`). Ветки `getLethalRate`: `delta=-1` -> `50.00`, `delta=-7` -> `21.43`, `delta=-13` -> `3.33`. | **PASS** |
| **MT15-022** | P1 | `MT15-022.damage_paths_spread_and_shield` | При одинаковом P.Atk/P.Def: normal `[44.7..49.4]` (центр `47.0`), crit `[89.4..98.8]` (центр `94.1`), blow `[524.7..579.9]` (центр `552.3`, разброс 95..105% однократно), `SHIELD_DEFENSE_SUCCEED` среднее `38.0` (эталон `37.9`), `SHIELD_DEFENSE_PERFECT_BLOCK` = `1.0` на обоих путях. | **PASS** |
| **MT15-023** | P0 | `MT15-023.crit_add_vs_mul_separation` | Разделение `Vicious Stance (+609 critDmgAdd)` и `Death Whisper (×1.35 critDmg)` на двух `P.Def` (400 и 800): auto crit `73.4` (эталон `73.3`) и `36.6` (эталон `36.7`), отношение `2.004` (эталон `2.000`); blow `1275.9` (эталон `1275.4`, `add*6` без умножения на `critMul`). | **PASS** |
| **MT15-024** | P1 | `MT15-024.blow_ss_and_pos_buff` | На `Deadly Blow (263)`: `ssRatio=1.000` (эталон `1.002` при `ssBoost=0`), `Focus Power (357)` со спины даёт в `calcBlowDamage` ровно половину позиционной прибавки: `1.299` (эталон `((1.6-1)/2)+1 = 1.300`), обычный некритический удар не затронут (`1.001`). | **PASS** |
| **MT15-025** | P1 | `MT15-025.crit_buff_config_and_stacking` | Конфигурация XML подтверждена: `Death Whisper 1242 lv3` = `1.35` (`CRITICAL_DMG_UP`), `Dance of Fire 274` = `1.35` (`DANCE_OF_FIRE`) -> стакаются до `1.8225`. `Focus Death (355)` и `Focus Power (357)` делят `abnormalType=FOCUS_DAGGER` -> замещают друг друга (`fdBefore=true, fdAfter=false, fpAfter=true`). | **PASS** |
| **MT15-026** | P1 | `MT15-026.shield_rate_multipliers`, `shield_three_outcomes_and_guards` | Множители `getShieldRateMultiplier`: normal=`1`, bow=`3`, crit=`3`, bow+crit=`9`. N=20000 с фронта (`shldRate=22.00%`, `ALT_PERFECT_SHLD_BLOCK=5%`): `obsPerf=0.0519` (эталон `0.0500`), `obsSucc=0.1741` (эталон `0.1700`). Со спины: `0/500`, без щита: `0/500`. | **PASS** |
| **MT15-027** | P0 | `MT15-027.cancel_skill_inventory` | Инвентаризированы все активные Cancel/Dispel ID сборки: `1056 Cancellation` (`DispelByCategory buff, power=80, reuse=120000`), `342 Touch of Death` (`DispelByCategory buff, rate=80, reuse=600000`), `3592, 5008, 5042, 5113, 5118`, `1409 Cleanse`, `1425`, а также NPC `DispelAll` (`4094, 4147, 4177, 4334`). | **PASS** |
| **MT15-028** | P0 | `MT15-028.cancel_skill_vs_effect_branches` | Ветка навыка (`1056`, `diff=cancelMagicLvl-targetLvl`, N=15000): `lv1=0.3631` (эталон `0.3601`), `lv12=0.7509` (эталон `0.7500`). Ветка эффекта (`342 Touch of Death`, `diff=cancelMagicLvl-buffMagicLvl`, `rate=40`): низкоуровневый баф `0.7515` (эталон `0.75`), высокоуровневый баф `0.4085` (эталон `0.4001`). | **PASS** |
| **MT15-029** | P0 | `MT15-029.cancel_formula_clamps_and_duration_independence` | `calcCancelSuccess(diffLevel, baseRate, vuln)` проверена на нижней границе (`0.2491` vs `0.25`), середине (`0.5075` vs `0.5001`), верхней границе (`0.7445` vs `0.75`) и с `vuln=0.6` (`0.3683` vs `0.3601`). Остаток времени бафа (`10s` vs `1190s`) не влияет на шанс (`0.3616` vs `0.3700`, оба в пределах эталона `0.3601`): текущая реализация aCis rev 409 / Interlude использует константу периода тика `1/120.0`, а не оставшуюся длительность. Формула сохранена без недоказанных правок. | **PASS** |
| **MT15-030** | P0 | `MT15-030.protected_slots_and_categories` | На смешанном наборе (4 обычных бафа/танца + защищённые `1323/1325/5182` + toggle `312` + дебаф `1160`): за 200 прогонов `slot="buff"` снимались строго `[1040, 274, 1204, 1068]`, нарушений защищённых слотов/toggle/дебафов = `0`. `slot="debuff"` (`Cleanse 1409`) снял строго `[1160]`. | **PASS** |
| **MT15-031** | P1 | `MT15-031.summon_cleanse_dispel_by_slot_isolation` | `Cure of Seraphim (4704 lv13, DispelBySlotProbability rate=100)` снял разрешённый `Sleep (1069)` (`true -> false`), не тронул неразрешённый `Slow (1160)` (`true -> true`) и безопасно отработал на пустой цели. Общий `calcCancelEffects` не вызывается. | **PASS** |
| **MT15-032** | P0 | `MT15-032.cancellation_max_attempts_vs_removals` | `Cancellation 1056 lv12`: `reuseDelay=120000ms`, `max=5` ограничивает число рассмотренных допустимых бафов (защищённые `1323/1325/5182` пропускаются через `continue` без расхода лимита). На 10 бафах + 3 защищённых при 75% (N=5000): `maxSeen=5`, `avgRemoved=3.742` (эталон `5 * 0.75 = 3.750`), ровно 5 снятий в `1178/5000` (~23.6%, эталон `0.75^5 = 23.7%`). | **PASS** |
| **MT15-033** | P1 | `MT15-033.enchant_skill_tree_continuity` | До фикса: `124` структурные ошибки (навыки `284, 404, 1381, 1382, 1401, 1402`). После точечного фикса `EnchantSkillTreeData.xml`: **`totalRows=14550, routes=485, structuralErrors=0`** — все ссылки на `SkillData` валидны, диапазоны `101..130` / `141..170` непрерывны, цепочки `minSkillLevel` неразрывны. | **PASS (FIXED)** |

---

## 3. Проверка инвариантов L2Dex

- Рейты: `RateXp = 1`, `RateSp = 1` (`Rates.ini`) — сохранены.
- Стадия сервера: `StartStage = D` (`Custom/ServerStage.ini`) — сохранена.
- Фантомы: `Enabled = False`, `GrokApiKey =` пустой (`Custom/Phantom.ini`) — сохранены.
- База/артефакты: `gameservers.sql` чистый (без `INSERT`), `hexid.txt` и `.zip` в дереве отсутствуют.
- Сборка: `ant jar` на JDK 27 = `BUILD SUCCESSFUL`.
