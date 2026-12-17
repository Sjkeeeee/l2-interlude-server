# P2. Дроп и спойл на выборке L2Dex и aCis rev 409

**Linux, headless, без клиента. Статическое сравнение XML; данные не изменялись.**

Проверен L2Dex [`a13afc33`](https://github.com/Sjkeeeee/l2-interlude-server/commit/a13afc333bc8ee702fd000f17058819b9769c61e) против открытого [aCis rev 409 `55ff8a4e`](https://gitlab.com/Tryskell/acis_public/-/commit/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12), который совпал с HEAD публичного репозитория в момент проверки. Это продолжение [PR №92](https://github.com/Sjkeeeee/l2-interlude-server/pull/92), не новое сравнение с нуля.

## Как повторить

Отдельно проверьте ожидаемые коммиты и чистоту NPC XML:

```bash
git -C /path/to/l2dex-main rev-parse HEAD
git -C /path/to/acis-409 rev-parse HEAD
python3 tools/qa/drop_audit/audit.py --mobius /path/to/l2dex-main --acis /path/to/acis-409 --out /tmp/l2dex-drop-all
python3 tools/qa/drop_audit/sample.py --mobius /path/to/l2dex-main --acis /path/to/acis-409 --out /tmp/l2dex-drop-p2
python3 -m unittest discover -s tools/qa/drop_audit -v
```

`sample.py` использует сверку G3 и отдельно читает исходные XML с номерами строк. Для каждого ключа «NPC / канал / предмет» второй расчёт на точных дробях проверяет номинальный шанс и количество. Несогласие расчётов останавливает прогон. `differences.csv` содержит только различия: сырые диапазоны и веса, нормализованные значения, тип, предложение и фиксированные URL обеих сторон по каждой строке. При отсутствии позиции ссылка ведёт на весь блок NPC соответствующей стороны. `coverage.csv` отдельно фиксирует состав выборки, уровни и ссылку на один спавн обычного моба, `summary.txt` показывает итог. CSV приложены к ZIP для ревью, в Git не добавляются.

Выборка стратифицирована по типу и уровню, не случайна: **30 обычных мобов (4–84, 25 файлов спавна), 10 рейдов (23–73), 8 эпиков (40–85)**. Использованы обычные стартовые зоны, катакомбы, Dion, Oren, Rune, Frozen Labyrinth, Primeval Isle и другие места. Подбор охватывает разные регионы и спорные позиции, но не оценивает долю дефектов всей сборки. Номинальные шансы не измерялись в игре; ограничения G3 остаются в силе. Ссылка на aCis в предлагаемой правке означает источник для сверки, не доказательство розничного поведения.

## Различия

Из **1 347** ключей независимо сверены все **784** расхождения: 463 у обычных мобов, 136 у рейдов, 185 у эпиков; 769 дроп / 15 спойл. В остальном **563** пары совпали в нормализованной модели. По правилам G3 (строго выше 10%, отсутствие или невалидный диапазон) в выборке **403** строки; дополнительно вынесены **381** точное расхождение, не превышающее порог, включая округления. Их переносить автоматически не предлагается.

| Тип | Строк |
|---|---:|
| Числовая дельта >10% | 239 |
| Числовая дельта ≤10% | 381 |
| Только в aCis для того же канала | 75 |
| Только в L2Dex для того же канала | 88 |
| Невалидный диапазон | 1 |

### Ручная сверка выбранных различий

Ниже проверены исходные XML непосредственно, включая дробные шансы, перенос между каналами, несколько групп и обе стороны отсутствующих предметов. Полный CSV имеет ссылки и варианты действий по всем строкам. Числа шанса в примерах округлены для чтения.

| NPC / предмет / канал | L2Dex → aCis | Предложение | XML |
|---|---|---|---|
| 20003 / 112 / drop | 7,963691% → 7,963671%; количество одинаково | Оставить: след округления. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/20000-20099.xml#L97-L98); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/20000-20999.xml#L218-219) |
| 20013 / 1866 / spoil | 14,3423% в обеих базах; 1–2 → 1 | Проверить количество Suede; кандидат — 1. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/20000-20099.xml#L1005); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/20000-20999.xml#L1173-1174) |
| 22094 / 1876 / drop | 1,219500%, 1 шт. → нет | Сверить канал Mithril Ore вместе со следующей строкой. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/22000-22099.xml#L7942-L7949); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/22000-22999.xml#L9847-L9959) |
| 22094 / 1876 / spoil | Нет → 93,8515%, 1 шт. | Не добавлять поверх дропа: сначала подтвердить, что нужен перенос именно в спойл. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/22000-22099.xml#L7900-L7998); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/22000-22999.xml#L9901-9902) |
| 22224 / 57 / drop | 70% в обеих базах; 56 398–11 510 → 4 589–9 014 | Срочно проверить исходный диапазон; aCis даёт 4 589–9 014. Не переставлять min/max автоматически. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/22200-22299.xml#L1318-L1319); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/22000-22999.xml#L19397-19398) |
| 25115 / 2432 / drop | 0,364602% → 0,364551%; 14–40 → 1 | Сверить количество Dwarven Chain Boots, шанс близок. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/25100-25199.xml#L678-L686); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/25000-25999.xml#L7280-7297) |
| 25035 / 8619 / drop | 81,249994%, 1–2 → 25%, 1 | Проверить две независимые группы книги Cabrio; вариант aCis — одна позиция с 25%. | [L2Dex1](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/25000-25099.xml#L1471-L1474), [L2Dex2](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/25000-25099.xml#L1476-L1477); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/25000-25999.xml#L2179-2180) |
| 29056 / 8340 / drop | 3,945293%, 36–108 → 0,028735%, 5–10 | Перепроверить концентрированный случай Sirra, обе величины расходятся. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2766-L2775); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L3681-3687) |
| 29006 / 8744 / drop | 20,000011%, 3–4 → 24,999975%, 1 | Сверить количество/группу Life Stone у Core. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L301-L303); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L398-400) |
| 29014 / 8745 / drop | 40%, 2–4 → нет | Проверить, должен ли этот Life Stone выпадать у Orfen. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L659-L662); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L796-L902) |
| 29028 / 8751 / drop | Нет → 100%, 4 шт. | Кандидат к восстановлению только после подтверждения независимым источником. | [L2Dex](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L1395-L1597); [aCis](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L2042-2043) |
| 29047 / 57 / drop | 100% в обеих базах; 18 100 002–21 720 000 → 18 050 001–21 860 000 | Не менять: суммарная дельта ≤10%, группы различаются. | [L2Dex1](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2307-L2308), [L2Dex2](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2310-L2311), [L2Dex3](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2313-L2314), [L2Dex4](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2316-L2317), [L2Dex5](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2319-L2320), [L2Dex6](https://github.com/Sjkeeeee/l2-interlude-server/blob/a13afc333bc8ee702fd000f17058819b9769c61e/L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs/29000-29099.xml#L2322-L2323); [aCis1](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L3070-3071), [aCis2](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L3073-3074), [aCis3](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L3076-3077), [aCis4](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/npcs/29000-29999.xml#L3079-3080) |

Проверки: штатный аудит G3 и P2 выполнены на двух закреплённых снимках; 17/17 тестов (14 G3 + 3 P2) и Ant `jar` с Temurin 27.0.1.1 прошли. Датапак и конфигурация не изменены. Игровые тесты и сравнение с розницей вне этой статической приёмки.
