# Stage 12.4: Live QA всех оставшихся марок 2-й профессии (Q00211–Q00233)

## Объём проверки
Изолированные живые прогоны на чистом сервере `L2J_Mobius CT_0_Interlude` (Java 27, MariaDB 11.8, отдельные временные БД и headless-запуск через `tools/qa/stage12/profession-runtime/183-run-isolated.sh`) с обязательной проверкой точного отката БД (`RETAIL_12_DB_RESTORED_EXACT`) и чистых логов LoginServer и GameServer (`RETAIL_12_LOGS_WARNING_0_SEVERE_0`, `0 WARNING / 0 SEVERE`).

Вместе с 5 марками из [Stage 12.3](stage12.3-professions-and-gatekeeper.md) (`Q00211`, `Q00217`, `Q00218`, `Q00219`, `Q00222`) закрыты **все 23 квеста марок 2-й профессии (`Q00211`–`Q00233`)** — 18 оставшихся марок пройдены минимальным набором из **7 классов** (`Knight`, `Cleric`, `Rogue`, `Wizard`, `Artisan`, `Orc Raider`, `Orc Shaman`) без повторов.

## Результат по багам сервера и квестов
**Серверных и квестовых багов не обнаружено (`0` server/quest bugs).** Игровой код, скрипты квестов и конфигурации `main` не изменялись; добавлены только файлы тестового харнеса Stage 12.4 в `tools/qa/stage12/profession-runtime/` и данный QA-отчёт.

## Сводная таблица покрытия всех 23 марок (`Q00211`–`Q00233`)

| # | Квест | Этап | Класс прогона | Марка (Item ID) | Статус | Логи / БД | Evidence |
|---|---|---|---|---|---|---|---|
| 1 | `Q00211_TrialOfTheChallenger` | Stage 12.3 | Warrior / Elven Knight / Palus Knight | Mark of Challenger (`2627`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | [stage12.3](stage12.3-professions-and-gatekeeper.md) |
| 2 | `Q00212_TrialOfDuty` | Stage 12.4 | Knight | Mark of Duty (`2633`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113146Z` (`batch1`, `EXIT=0`) |
| 3 | `Q00213_TrialOfTheSeeker` | Stage 12.4 | Rogue | Mark of Seeker (`2673`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T112855Z` (`batch2`, `EXIT=0`) |
| 4 | `Q00214_TrialOfTheScholar` | Stage 12.4 | Wizard | Mark of Scholar (`2674`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T111852Z` / `20261221T113149Z` (`batch3`) |
| 5 | `Q00215_TrialOfThePilgrim` | Stage 12.4 | Cleric | Mark of Pilgrim (`2721`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113146Z` (`batch1`, `EXIT=0`) |
| 6 | `Q00216_TrialOfTheGuildsman` | Stage 12.4 | Artisan | Mark of Guildsman (`3119`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113546Z` (`batch4a`) |
| 7 | `Q00217_TestimonyOfTrust` | Stage 12.3 | Warrior (Gladiator) | Mark of Trust (`2734`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | [stage12.3](stage12.3-professions-and-gatekeeper.md) |
| 8 | `Q00218_TestimonyOfLife` | Stage 12.3 | Elven Knight (Swordsinger) | Mark of Life (`3140`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | [stage12.3](stage12.3-professions-and-gatekeeper.md) |
| 9 | `Q00219_TestimonyOfFate` | Stage 12.3 | Palus Knight (Bladedancer) | Mark of Fate (`3172`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | [stage12.3](stage12.3-professions-and-gatekeeper.md) |
| 10 | `Q00220_TestimonyOfGlory` | Stage 12.4 | Orc Raider | Mark of Glory (`3203`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T112055Z` (`batch4b`) |
| 11 | `Q00221_TestimonyOfProsperity` | Stage 12.4 | Artisan | Mark of Prosperity (`3238`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113546Z` (`batch4a`) |
| 12 | `Q00222_TestOfTheDuelist` | Stage 12.3 | Warrior / Elven Knight / Palus Knight | Mark of Duelist (`2762`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | [stage12.3](stage12.3-professions-and-gatekeeper.md) |
| 13 | `Q00223_TestOfTheChampion` | Stage 12.4 | Orc Raider | Mark of Champion (`3276`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T112055Z` (`batch4b`) |
| 14 | `Q00224_TestOfSagittarius` | Stage 12.4 | Rogue | Mark of Sagittarius (`3293`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T112855Z` (`batch2`, `EXIT=0`) |
| 15 | `Q00225_TestOfTheSearcher` | Stage 12.4 | Rogue | Mark of Searcher (`2809`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T112855Z` (`batch2`, `EXIT=0`) |
| 16 | `Q00226_TestOfTheHealer` | Stage 12.4 | Knight | Mark of Healer (`2820`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113146Z` (`batch1`, `EXIT=0`) |
| 17 | `Q00227_TestOfTheReformer` | Stage 12.4 | Cleric | Mark of Reformer (`2821`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113146Z` (`batch1`, `EXIT=0`) |
| 18 | `Q00228_TestOfMagus` | Stage 12.4 | Wizard | Mark of Magus (`2840`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T111852Z` (`batch3`) |
| 19 | `Q00229_TestOfWitchcraft` | Stage 12.4 | Knight | Mark of Witchcraft (`3307`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113146Z` (`batch1`, `EXIT=0`) |
| 20 | `Q00230_TestOfTheSummoner` | Stage 12.4 | Wizard | Mark of Summoner (`3336`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T115623Z` (`batch3_q230`, `EXIT=0`) |
| 21 | `Q00231_TestOfTheMaestro` | Stage 12.4 | Artisan | Mark of Maestro (`2867`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T114346Z` (`batch4a_q231`, `EXIT=0`) |
| 22 | `Q00232_TestOfTheLord` | Stage 12.4 | Orc Shaman | Mark of Lord (`3390`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113754Z` (`batch4b_shaman`, `EXIT=0`) |
| 23 | `Q00233_TestOfTheWarSpirit` | Stage 12.4 | Orc Shaman | Mark of Warspirit (`2879`) | PASS | `0 WARNING / 0 SEVERE`, `DB_RESTORED_EXACT` | `20261221T113754Z` (`batch4b_shaman`, `EXIT=0`) |

## Подтверждённые батчи Stage 12.4 (SHA-256 `game.log`)
- `batch1` (`Q00212`, `Q00226`, `Q00229`, `Q00215`, `Q00227`): `20261221T113146Z-RetailStage124MarksLive.summary`, `EXIT=0`, SHA-256 `b1c5d10b648c8db2312e34086bfce74bbfb8fc50d865a0ea54a5ad71313430cc`.
- `batch2` (`Q00213`, `Q00224`, `Q00225`): `20261221T112855Z-RetailStage124MarksLive.summary`, `EXIT=0`, SHA-256 `68c24f19f2710d0f6e52958254907ed0f430c2946781038b7dbcb32ad76f92e2`.
- `batch3` (`Q00214`, `Q00228`): `20261221T111852Z-RetailStage124MarksLive.summary`, SHA-256 `f81d4365df95778ec5a42cb5d15d75190a65d8f8ec603ec3e0638f44076f0580` (и повторно `Q00214` в `20261221T113149Z`, SHA-256 `a6162bc7aa6c448284adfc5744a2db96cd43eac8ccc31c9fdbf501588b2241b3`).
- `batch3_q230` (`Q00230`): `20261221T115623Z-RetailStage124MarksLive.summary`, `EXIT=0`, SHA-256 `b39815041ef954159bd772113559a8378ea70b4742b212eab7aded7772da54b6` — все 3 списка Lara (6 Beginner Arcana) и все 6 дуэлей саммонов (`Almors`, `Camoniell`, `Belthus`, `Basilla`, `Celestiel`, `Brynthea`, урон/килл исключительно саммоном игрока, все `= 6 -> 7`, `cond=4`, Mark of Summoner `3336`).
- `batch4a` (`Q00216`, `Q00221`): `20261221T113546Z-RetailStage124MarksLive.summary`, SHA-256 `047c302afe99ce751a48e01b7918a26e5e50d10ad9ae83fdeaebce2beb8ef26d` (гномий крафт по рецептам `3023/3024/3025`).
- `batch4a_q231` (`Q00231`): `20261221T114346Z-RetailStage124MarksLive.summary`, `EXIT=0`, SHA-256 `454e2d4643309cbec39266ac1424701e34f9bf6044b6fd62e90e429383bfd4be` (включая ветку `Master Toma`).
- `batch4b` (`Q00220`, `Q00223`): `20261221T112055Z-RetailStage124MarksLive.summary`, SHA-256 `727c9d640988f715b2abf92d647cb0b19cc7e0725911504c6183f2720b9b69a8`.
- `batch4b_shaman` (`Q00232`, `Q00233`): `20261221T113754Z-RetailStage124MarksLive.summary`, `EXIT=0`, SHA-256 `4de00a3bb514f4efba472365f5bd855c9a4f240a054d4eb4a7f6ba3c66d637fc`.

## Инварианты и сборка
- Рейты: `x1` (`RateXp = 1`, `RateSp = 1`, `RateQuestReward = 1`).
- Этап сервера: `StartStage = D`.
- Phantom Players: `Enabled = False`, `GrokApiKey` пустой.
- `gameservers.sql` без `INSERT`, без `hexid.txt`, без секретов и `.zip` в git.
- Сборка `ant jar` на Java 27 прошла успешно (`BUILD SUCCESSFUL`).
