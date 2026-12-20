# Живой аудит первых профессий Interlude

Срез: 20 декабря 2026, 08:17 (UTC+04:00). RC: `663c352bdda04a10259c7b99ff8aca711dff5ed6`. Это запись первого круга на исходном RC, не проверка финального архива.

Изолированная MariaDB и отдельный персонаж на каждый тест; обычные диалоги, бои, трофеи, сдача и смена класса. Для ускоренного круга на тестовых персонажах предусмотрены 200 000 аден, NG-экипировка, штатные бафы новичка и Super Haste 4. GM-выдача квестовых предметов, принудительная смена состояния и GM-убийства не применяются. Перемещения местами ускорены административным переносом; это не подтверждает обычные маршруты через Gatekeeper.

**Ускоренный круг: 18/18 подтверждённых смен класса. Второй круг без Super Haste завершён; см. [отдельный итоговый отчёт](first-class-no-haste-final.md).**

| Квест | Результат ускоренного круга | Последний подтверждённый шаг или препятствие |
|---|---|---|
| Q401 Воин | Класс 1, 15 D-купонов | 10 мечей Симплону → Аурон → 20 лапок → марка → смена |
| Q402 Рыцарь | Класс 4, 15 D-купонов | Все шесть испытаний и монет → марка списана у мастера 30373; SQL 4/4, исходный дамп восстановлен |
| Q403 Разбойник | Класс 7, 15 D-купонов | Оружие Нети → кости Спартой → вещи по списку Безика → марка |
| Q404 Маг человека | Класс 11, 15 D-купонов | Все четыре талисмана → Парина и марка; SQL класс 11/11 |
| Q405 Клирик | Класс 15, 15 D-купонов | Книги, кулон → Зигаунт → марка → штатный мастер |
| Q406 Эльфийский рыцарь | Класс 19, 15 D-купонов | Топазы → Сориус → Клуто и изумруд → коробка и марка |
| Q407 Эльфийский разведчик | Класс 22, 15 D-купонов | Четыре части письма → Моретти → ключ Приаса → Рейса и марка |
| Q408 Эльфийский маг | Класс 26, 15 D-купонов | Рубин, аквамарин и аметист → Розелла и марка; SQL класс 26/26 |
| Q409 Эльфийский оракул | Класс 29, 15 D-купонов | Аллана → ящеры → Перрин/Тамил → лист → Раймонд; оба бафа в этом прогоне не подтверждены |
| Q410 Тёмный рыцарь | Класс 32, 15 D-купонов | Черепа → Вирджил → шёлк и панцирь → Калинта → гроб → марка |
| Q411 Ассасин | Класс 35, 15 D-купонов | Аркения/Лейкан → зубы и Слёзы Шилен → Трискел и марка |
| Q412 Тёмный маг | Класс 39, 15 D-купонов | Останки, кости и сердца → три семени → Варика и марка; SQL класс 39/39 |
| Q413 Оракул Шилен | Класс 42, 15 D-купонов | Талбот и руны → Адониус и кости → Сидра и марка; SQL класс 42/42 |
| Q414 Орк-рейдер | Класс 45, 15 D-купонов | 10 зубов Куруки → 2 головы предателей → марка списана у мастера 30500; SQL 45/45, исходный дамп восстановлен |
| Q415 Орк-монах | Класс 47, 15 D-купонов | Рошик, все четыре вида трофеев для Тороку → свиток и письмо Касману → тотем; SQL класс 47/47 |
| Q416 Орк-шаман | Класс 50, 15 D-купонов | Татара и три трофея → Умос и кровь → Дурка → марка; SQL класс 50/50 |
| Q417 Собиратель | **Сменён**, ID 54 | Пять доставок Мион → 5 банок мёда → 20 бусин штатным Spoil → Тома → Раут → Торай → Раут выдаёт марку 1642 → мастер 30498 забирает марку и выдаёт 15 D-купонов. В SQL класс/базовый класс 54/54, уровень 20, access 0. На ускоренном стенде ГМ восполнял только ману; журнал остановки не прошёл отдельный критерий, восстановление тестовой БД прошло. |
| Q418 Ремесленник | Класс 56, 15 D-купонов | 10+2 зуба → Сильвера → Пинтер и коробка → Клуто и сертификат; SQL класс 56/56 |

Журналы: [Q401](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50545588339), [Q407](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50546039923), [Q403/Q405/Q406/Q410/Q411](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50546673218), [Q413](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50549911750), [Q412/Q416/Q418](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50552708444), [Q404](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50555568535), [Q408/Q415](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50558388886), [Q414](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50564115672), [Q402](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50566737656), [Q417: подтверждённая смена](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50587178811/job/156092914440).

Функциональная смена класса и запись SQL не равны успешному завершению CI. Для Q402, Q404, Q408, Q412, Q413, Q414, Q415, Q416 и Q418 исходный SQL-дамп восстановился побайтно, но обязательный контроль остановки сервера не закрыт. Повторный вход после рестарта, навыки после перехода, полный обычный маршрут с Gatekeeper и графический Windows-клиент не отмечены как пройденные. Второй круг начнётся на новых персонажах только после всех 18 смен первого.

## Второй круг

Новые персонажи, проверка отсутствия умения и эффекта Super Haste, без ГМ-пополнения маны. Журналы: [Q401–Q418, кроме Q417](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50592885095), [Q417](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50592885093).

### No-Super-Haste: Q409 gameplay pass (2026-12-20)

[Q409 run, job 156118909693](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50595621342/job/156118909693): fresh Elven Mystic, Newbie Guide, 7029 absent as skill and effect; two native Greater Healing Potions consumed. Raymond via ordinary dialogue consumed the quest mark, changed the class to Elven Oracle, and granted 15 D coupons. SQL before isolated restore: class/base 29/29, level 20, access 0, item 8869 ×15. Fixture used GM travel/level preparation only; this does not prove a fully retail travel route, nor persistence after restart. Overall job red because the old RC shutdown confirmation failed; isolated DB restore passed. No-Haste gameplay total: **1/18**.

### No-Super-Haste: Q405 gameplay pass (2026-12-20)

[Q405 job 156126970633](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50598199554/job/156126970633): fresh character, skill and effect 7029 absent. Zigaunt issued mark 1201; Grand Master 30037 accepted it, changed class to Cleric, and granted 15 D coupons. SQL class/base 15/15, Lv20, access 0, 8869 ×15 before exact isolated restore. Old RC shutdown gate failed separately. No-Haste gameplay total: **2/18**.

### No-Super-Haste: Q404 gameplay pass (2026-12-20)

[Q404 job 156126970643](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50598199554/job/156126970643): fresh actor; no 7029 skill/effect; ordinary quest progress, natural MP recovery during retries. Grand Master 30037 accepted Parina's mark, changed the class to Human Wizard, and granted 15 D coupons. SQL class/base 11/11, Lv20, access 0, 8869 ×15 before exact isolated restore. Old RC shutdown gate failed separately. No-Haste gameplay total: **3/18**.

### No-Super-Haste: Q407 gameplay pass (2026-12-20)

[Q407 job 156144234468](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50603716509/job/156144234468): Newbie Guide, 7029 absent as skill and effect; Grand Master 30288 consumed the mark, switched class to Elven Scout 22, and issued 15 D coupons. SQL 22/22/Lv20/access0 and 8869 ×15 before exact isolated restore. Old RC shutdown gate failed separately. No-Haste gameplay total: **4/18**.

### No-Super-Haste: Q411 gameplay pass (2026-12-20)

[Q411](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50609451530/job/156162258980): 7029 absent as skill and effect; Arkenia → Leikan → molars and Shilen's Tears → Arkenia → Triskel mark; native master consumed the mark, switched class to Assassin and granted 15 D coupons. SQL class/base 35/35, Lv20, access 0; isolated restore passed. Old RC shutdown gate failed separately. No-Haste gameplay total: **5/18**.

### Q418 native potion purchase, not a class pass (2026-12-20)

[Q418](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50609412313/job/156162146588): merchant Sara 30180; 100 Healing Potions (item 1061) bought via normal shop, adena debited 37,900. No confirmed consumption marker for those potions. Ratman Leader Teeth 2/2; Ratman Teeth 0/10; no class change.

### No-Super-Haste: Q413 gameplay pass (2026-12-20)

[Q413](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50603716509/job/156144234610): 7029 absent as skill and effect; Talbot and runes → Adonius and ten bones → Sidra issued the mark. Native master consumed the mark, switched class to Shillien Oracle and granted 15 D coupons. SQL class/base 42/42, Lv20, access0, 8869 ×15 before exact isolated restore. Old RC shutdown gate failed separately. No-Haste gameplay total: **6/18**.

### Correction: gear and shot acceptance are separate from class-change acceptance

The earlier fixture gave Mystic characters a D-grade Demon Fangs with No Grade Blessed Spiritshot and included D-grade head and feet armor for fighters under level 20. Prior verified quest and class results remain valid as gameplay evidence, but do not validate the requested NG loadout or consumable efficacy. Starting with [field recovery](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50614439934) and [Scavenger recovery](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50614441644), use compatible NG, confirm worn items from server inventory and report in-combat `NATIVE_SHOT_INVENTORY_DELTA`. Do not infer use from successful prepare or auto-shot request alone; verify required quest-weapon swaps and Newbie Guide separately.

### No-Super-Haste: Q401 sequential gameplay and gear pass (2026-12-20)

[Q401](https://github.com/Sjkeeeee/l2-interlude-server/actions/runs/50615010772/job/156179746472): fresh Lv19, access 0, worn NG [27,33,39,51,68,1148], six native fighter buffs, no skill/effect 7029; live inventory recorded 10 spent Soulshots (1835) during the first hunt. Simplon accepted 10 swords; Auron accepted 20 spider legs and issued mark 1145; native master consumed it, switched to Warrior and granted 15 D coupons. SQL class/base 1/1, Lv20, access0, 8869 ×15 before exact isolated restore. The old RC shutdown confirmation failed separately. No-Haste gameplay total: **7/18**, stricter sequential proof: **Q401**. Fixture travel/level prep remains a separate limitation.
