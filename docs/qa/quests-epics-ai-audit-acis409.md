# Аудит квестов прогрессии и AI 8 эпических боссов vs aCis rev 409

Дата: 17 декабря 2026  
База сравнения: локальный **aCis rev 409** (`55ff8a4e`) vs `l2-interlude-server` (L2J Mobius CT_0 Interlude, от коммита `056fc927`).

---

## 1. Объем проверки

1. **Автоматический структурный скан 83 квестов:**
   - 1-я профессия (`Q00401`–`Q00419`, 19 квестов).
   - 2-я профессия (`Q00211`–`Q00233`, 23 квеста).
   - 3-я профессия / Saga (`Q00070`–`Q00100`, 31 квест) + базовый `AbstractSagaQuest.java`.
   - 10 ключевых квестов прогрессии: сабкласс (`Q00234`, `Q00235`), дворянство / Noblesse (`Q00241`, `Q00242`, `Q00246`, `Q00247`), проходки на эпиков (`Q00337` Antharas, `Q00348` Baium, `Q00618` Valakas, `Q00654` Frintezza).
   - Проверены наличие всех HTML, валидность всех NPC/mob ID (6 543 NPC) и item ID (9 211 предметов), уровни старта, награды и шансы дропа.
2. **Построчная сверка AI 8 эпических боссов:**
   - `QueenAnt`, `Core`, `Orfen`, `Zaken` (+ `ZakenDoor`), `Baium`, `Antharas`, `Valakas` (+ `ValakasTeleporters`), `Frintezza`.
   - Проверены вход/телепорты и списание проходок, анти-хай-лвл проклятие (>48 у Queen Ant), хил/респаун миньонов, двери и дневной/ночной цикл Zaken, пробуждение/сон по неактивности, фазы Scarlet van Halisha, сохранение `grandboss_data` и совместимость со Stage-Seal (включая фикс PR #100 в `Creature.decayMe()`).

---

## 2. Подтвержденные баги и внесенные исправления

| # | Файл | Проблема в Mobius | Эталон aCis rev 409 | Исправление |
|---|---|---|---|---|
| 1 | `dist/game/data/scripts/quests/AbstractSagaQuest.java` (строка 1146) | На 3-й профессии (`Q00070`–`Q00100`) с мобов в Shrine of Loyalty падало `getRandom(1, 4)` Halisha's Mark вместо 1, ускоряя фарм 700 марок в ~2.5 раза. | `ThirdClassQuest.java:1005`: `dropItemsAlways(p, tcq._itemHalishaMark, 1, 700)` — строго 1 марка за убийство. | Заменено на `giveItems(player, _items[3], 1);`. |
| 2 | `dist/game/data/scripts/quests/Q00246_PossessorOfAPreciousSoul3/Q00246_PossessorOfAPreciousSoul3.java` (строки 246–271) | При убийстве Flame of Splendor Barakiel (`25325`) предмет `RAIN_SONG` выдавался участникам группы и соло-игроку на `cond == 4` **без проверки активного сабкласса** (`isSubClassActive()`). | `Q246_PossessorOfAPreciousSoul.java:185`: `if (!pm.isSubClassActive()) continue;`. | Добавлена проверка `isSubClassActive()` для членов пати и для соло-убийцы Barakiel. |
| 3 | `dist/game/data/scripts/quests/Q00241_PossessorOfAPreciousSoul1/Q00241_PossessorOfAPreciousSoul1.java` (строки 67–68, 484, 511) | Завышенные шансы дропа квестовых предметов + ошибка границы `>=` с `getRandom(100)`: `MALRUK_SUCCUBUS_CLAW` 61% (`60 >= rnd`) и `CRIMSON_MOSS` 31% (`30 >= rnd`). | `Q241_PossessorOfAPreciousSoul.java:196-206`: Malruk Succubus (`20244`) — 10% (`100000`), Malruk Succubus Turen (`20245`) — 12% (`120000`), Crimson Moss — 10% (`100000`). | Выставлены шансы 10% / 12% / 10% с корректным сравнением `getRandom(100) < chance`. |
| 4 | `dist/game/data/scripts/quests/Q00654_JourneyToASettlement/Q00654_JourneyToASettlement.java` (строка 46) | Завышенный шанс дропа `ANTELOPE_SKIN` (`8072`): `DROP_CHANCE = 30` (30%). | `Q654_JourneyToASettlement.java:132`: `50000` (5%). | `DROP_CHANCE` исправлен с `30` на `5`. |
| 5 | `dist/game/data/scripts/ai/others/ValakasTeleporters/ValakasTeleporters.java` (строки 96–105, 169–175) | Статический счетчик `playerCount` увеличивался при каждом `ENTER_LAIR` и блокировал вход при `playerCount >= 200`, но **никогда не сбрасывался в 0**. После 200 суммарных заходов за время аптайма вход к Valakas блокировался навсегда до рестарта сервера. | `Valakas.java` / `HeartOfVolcano`: счетчик заходов принадлежит текущему бою и обнуляется при возврате Valakas в состояние `DORMANT`. | При `status == 0` (`DORMANT`) `playerCount` сбрасывается в `0` перед проверкой лимита в `ENTER_LAIR` и при диалоге с Klein (`31540`). |
| 6 | `dist/game/data/scripts/ai/bosses/Frintezza/Frintezza.java` (строка 1355) | В таймере неактивности `frintezza_despawn` запускались `room1_del`, `room3_del` и `minions_despawn`, но был пропущен `room2_del`. При вайпе рейда во 2-й комнате мобы `_room2Mobs` не удалялись и накапливались на следующем заходе. | Полная очистка всех комнат и миньонов при сбросе инстанса по таймауту. | В `case "frintezza_despawn":` добавлен `startQuestTimer("room2_del", 1000, npc, null);`. |

---

## 3. Проверено и подтверждено как соответствующее Interlude retail

### Квесты
- **Структурный скан 83 квестов (1/2/3 профы + 10 ключевых):** 0 отсутствующих HTML, 0 битых NPC/Item ID, 0 расхождений по минимальным уровням старта с aCis rev 409.
- **3-я профессия (`AbstractSagaQuest` + `Q00070`–`Q00100`):** все 31 квест совпадают по NPC, мобам и предметам; финальная награда 2 299 404 EXP, 5 000 000 Adena, 1× Secret Book of Giants (`6622`), проверка уровня `>= 76`, корректная смена класса и базового класса.
- **Сабкласс:** `Q00234_FatesWhisper` (уровень 75, сундуки Cabrio/Hallate/Kernon/Golkonda на 120 сек, Pipette Knife на Baium, Star of Destiny `5011`), `Q00235_MimirsElixir` (уровень 75, 20% дроп Sage's Stone и Blood Fire).
- **Дворянство:** `Q00242_PossessorOfAPreciousSoul2` (уровень 60, проверка сабкласса, 455 764 EXP, таймеры Fallen/Pure Unicorn), `Q00247_PossessorOfAPreciousSoul4` (уровень 75, проверка сабкласса, 93 836 EXP, Noblesse Tiara `7694`, `setNoble(true)`).
- **Проходки на эпиков:** `Q00337_AudienceWithTheLandDragon` (уровень 50, все 3 Abyssal Jewel, Portal Stone `3865`), `Q00348_AnArrogantSearch` (уровень 60, Angel Killer, Platinum Tribe, Bloody Fabric), `Q00618_IntoTheFlame` (уровень 60, 50% дроп Vacualite Ore, распределение по пати).

### AI 8 эпических боссов
- **Queen Ant:** анти-хай-лвл проклятие (`> +8` уровней, т.е. >48 — петрификация `4515` / сайленс `4215`, покрыто как в `QueenAnt.java`, так и глобально в `Creature.java` при атаках, скиллах и баффе/хиле атакующих); хил Nurse (`4020`/`4024`), респаун Nurse 10 сек, Royal Guard 280±40 сек, Larva, сохранение `grandboss_data`.
- **Core:** респаун миньонов 280–320 сек (уже выровнен под aCis 409), сохранение `grandboss_data`.
- **Orfen:** телепорт в гнездо на 50% HP, хил Riba Iren на 50% HP, телепорт атакующих/кастеров, сохранение `grandboss_data`.
- **Zaken:** `ZakenDoor.java` открывает дверь `21240006` в 00:00 игрового времени (наступление ночи) на 5 реальных минут; `Zaken.java` использует дневные/ночные баффы (`4223`/`4224`) и телепорты (`4216`/`4217`/`4222`).
- **Baium:** Angelic Vortex (`31862`) проверяет и забирает Blooded Fabric (`4295`), пробуждение из статуи (`29025`), Archangels (`29021`), сон по неактивности через 30 минут, сохранение `grandboss_data`.
- **Antharas:** Heart of Warding (`13001`) проверяет и забирает Portal Stone (`3865`), спаун Weak/Normal/Strong по числу вошедших, сон по неактивности через 15 минут, сохранение `grandboss_data`.
- **Valakas:** статусы `DORMANT`/`WAITING`/`FIGHTING`/`DEAD`, пробуждение, 15-минутный таймаут неактивности, сохранение `grandboss_data`, совместимость со Stage-Seal (PR #100 в `Creature.decayMe()`).
- **Frintezza:** вход лидером Command Channel (4–5 пати, <= 45 игроков, проверка дистанции CC, списание Scroll `8073`, очистка старых `8192`/`8556`), морфы Scarlet van Halisha на 75% и 50% HP, респаун-таймер и сброс статуса при рестарте.
- **GrandBoss.ini:** все 8 интервалов респауна соответствуют Interlude retail (Queen Ant 36±17h, Core 60±23h, Orfen 48±20h, Zaken 60±20h, Frintezza 48±24h, Baium 168±48h, Antharas 264±72h, Valakas 264±72h).

---

## 4. Верификация

- `ant jar` (Java 27): **BUILD SUCCESSFUL**.
- Изолированный smoke-запуск LoginServer + GameServer на свежей копии в `/tmp/` с отдельной временной БД MariaDB: все квесты и скрипты AI боссов скомпилировались и загрузились с **0 `SEVERE`** ошибок; временная БД и каталог `/tmp/` удалены.
