# Stage 12.3: Live QA профессий (2-я и 3-я смены) и Gatekeeper

## Объём проверки
Изолированный живой прогон на чистом сервере `L2J_Mobius CT_0_Interlude` (Java 27, MariaDB 11.8, отдельные временные БД с проверкой точного отката `RETAIL_12_DB_RESTORED_EXACT` и `0 WARNING / 0 SEVERE` в логах LoginServer и GameServer). Игровой код и настройки `main` не изменялись; все доработки относятся только к тестовому харнесу в `tools/qa/stage12/profession-runtime/`.

## Подтверждённые результаты

### 1. Gatekeeper и Dimensional Diamond (`RetailGatekeeperLive`)
- **Сценарий:** обмен Dimensional Diamonds (`7562`: `20 -> 15`) через NPC `30080` (multisell `002`) на Scroll of Escape: Talking Island (`7117`: `0 -> 1`), проверка персистентности после полного релогина (`sql_7562=15, sql_7117=1, reloaded_7562=15, reloaded_7117=1`), телепорт по свитку (`7117` потреблён), платный телепорт через Gatekeeper `30006` в Gludin (`adena: 100000 -> 82000`, fee `18000`).
- **Итог:** `GATEKEEPER_PASS` (`EXIT=0`, `RETAIL_12_DB_RESTORED_EXACT`, `RETAIL_12_LOGS_WARNING_0_SEVERE_0`).
- **Evidence:** `20261221T041140Z-RetailGatekeeperLive.summary` (game.log SHA-256: `f630f992475afd148f8c97cbf0037e325c956e5469675d93d1e98ab7e8e68303`).

### 2. 2-я профессия (Bladedancer, Swordsinger, Gladiator)
- Пройдены изолированные CI-прогоны ветки `codex/stage12-3-quest-qa` (GitHub Actions runs `50691396107`, `50691426839`, `50691426896`, `50691426921`, `conclusion=success`): нативные квестовые диалоги/бои/дроп, смена 2-й профессии и немедленная проверка персистентности класса в БД и после перезагрузки актёра.

### 3. 3-я профессия — `Q00083_SagaOfTheMoonlightSentinel` (24 -> 102)
- **Полный нативный прогон этапов 1..17** (`20261221T094429Z-RetailSagaLive.summary`, game.log SHA-256: `f4ac88da535b599d85abeb959dba69b523adfb998b517095e2a2cca7aa623b1b`):
  - Ice Crystal (`50/50/50` Nepenthes/Bandersnatch/Atrox), таблички 1–5, соло-босс, альянс Ketra (`soldiers_I`, `soldiers_II`, `officers_II` с исключением рефлекта `Damage Shield 4576` в харнесе), Wisdom Stone, 700 Halisha Marks, триггер на 701-м убийстве и Archon of Halisha (`27232`), `tablet_5 (cond=17)`.
  - `RETAIL_12_DB_RESTORED_EXACT`, `RETAIL_12_LOGS_WARNING_0_SEVERE_0`.
- **Нативное завершение Tablet 6, смена класса 24 -> 102, обучение навыку и релогин** (`20261221T103506Z-RetailSagaLive.summary`, game.log SHA-256: `159185fefa04279ce0b30e151748a34f2159f6e4c91816fa23ab6d0017f3b2e0`):
  - `tablet6_after_fight tab=1 quest0=1`, `cond=18 -> 19`, нативный трансфер `24 -> 102` (`+5,000,000` adena, Giant's Codex `6622`, токен `7106` потреблён), обучение навыку `343` у тренера `30692` (`-12,500,000 SP`), проверка SQL `characters.classid=102, base_class=102` и полный релогин (`reloadPersistedActor`).
  - **Итог:** `SAGA_PASS Q00083_SagaOfTheMoonlightSentinel class=102 native_skill=343 actual_npc_training=true` (`EXIT=0`, `RETAIL_12_DB_RESTORED_EXACT`, `RETAIL_12_LOGS_WARNING_0_SEVERE_0`).

### 4. 3-я профессия — `Q00096_SagaOfTheSpectralDancer` (34 -> 107)
- **Полный нативный прогон этапов 1..17** (`20261221T094432Z-RetailSagaLive.summary`):
  - Ice Crystal (`50/50/50`), таблички 1–5, соло-босс, альянс Varka (`soldiers_I`, `soldiers_II`, `officers_II`), Wisdom Stone, 700 Halisha Marks, триггер на 701-м убийстве и Archon of Halisha (`27245`), `tablet_5 (cond=17)`.
  - `RETAIL_12_DB_RESTORED_EXACT`, `RETAIL_12_LOGS_WARNING_0_SEVERE_0`.
- **Нативное завершение Tablet 6, смена класса 34 -> 107, обучение навыку и релогин** (`20261221T103858Z-RetailSagaLive.summary`, game.log SHA-256: `bb1475268fbce0fbc649bef5be203f09f19dc159b9e3fd5f863fbbea8588070e`):
  - `tablet6_after_fight tab=1 quest0=1`, `cond=18 -> 19`, нативный трансфер `34 -> 107` (`+5,000,000` adena, Giant's Codex `6622`, токен `7092` потреблён), обучение навыку `329` у тренера `31582` (`-12,500,000 SP`), проверка SQL `characters.classid=107, base_class=107` и полный релогин (`reloadPersistedActor`).
  - **Итог:** `SAGA_PASS Q00096_SagaOfTheSpectralDancer class=107 native_skill=329 actual_npc_training=true` (`EXIT=0`, `RETAIL_12_DB_RESTORED_EXACT`, `RETAIL_12_LOGS_WARNING_0_SEVERE_0`).
