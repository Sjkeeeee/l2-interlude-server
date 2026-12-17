# Этап 2. Сверка спавнов и телепортов

Linux, headless, без клиента. Статическая сверка базы L2Dex [`f92b6c62`](https://github.com/Sjkeeeee/l2-interlude-server/commit/f92b6c623704c6216671fbeeaad10c82927e9c03) с [aCis rev 409 `55ff8a4e`](https://gitlab.com/Tryskell/acis_public/-/commit/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12).

| Область | Результат |
|---|---|
| XML спавнов | 186 активных файлов L2Dex, 102 файла aCis. В L2Dex нет ссылок на неопределённые шаблоны NPC, перевёрнутых интервалов Z, точек (0,0,0) или отрицательных задержек в статических записях. |
| Города / ключевые NPC | 23 файла городских NPC, 1 344 уникальных ID. Bathis, Bella, Manuel и Raymond: по одной точке в обеих базах. Black Marketeer of Mammon: 11/11; Gludio Manor Manager: 5/5; Grand Olympiad Manager: 17/16, не точный дубль. |
| Прокачка 1–78 | 1 186 уникальных ID монстров L2Dex, из них 1 174 есть в обычных записях aCis; 107 сопоставимых респавнов по ID и точному XYZ совпадают по базовой задержке. Охвачены стартовые остров/деревни, Execution Grounds, Cruma Marshlands, Wasteland, Dragon Valley, Enchanted Valley, Tower of Insolence, Hot Springs, Ketra/Varka, Stakato Nest, Imperial Tomb и Forge of Gods. |
| Катакомбы и некрополи | Все 14 файлов: каждый ID обычного моба присутствует в спавн-листе aCis. Это сверка ID, не доказательство одинаковой плотности в комнате или доступа по печатям. |
| Городские телепорты | 20 воротных NPC L2Dex найдены и в aCis, и в спавнах L2Dex. Для этих NPC 205 маршрутов NORMAL против 204 STANDARD; 202 точных совпадения по NPC и XYZ. У Rune → Monastery в aCis другая обычная точка, но точка Mobius реально присутствует в aCis для того же места (альтернативные маршруты). Не переносил координаты без проверки входа и геодаты. |

**Фикс:** в Stakato Nest две соседние записи Female Spiked Stakato (22108) полностью одинаковы, включая XYZ, heading и респавн 240 с. Обе обрабатываются как самостоятельные точки в `SpawnData.addSpawn`. Удалена одна строка, сохранена исходная точка. Скан до/после: точные дубли 1 → 0, остальное без изменений. aCis [описывает этих мобов как private-юниты в составе групп](https://gitlab.com/Tryskell/acis_public/-/blob/55ff8a4ec7e186d9816cd549246b4cf1f59c9f12/aCis_datapack/data/xml/spawnlist/22_16.xml#L4640-4671), поэтому плотность или модель группы не переносилась.

**Не менять по одному несовпадению:** записи aCis о Merchant of Mammon (31113) и Gatekeeper Spirit (31112) в L2Dex обслуживаются динамическим спавном Seven Signs и `GatekeeperSpirit`. Их отсутствие в статических XML не означает отсутствия NPC в игре. Различия в эвентах, AI, группах, геодате и несколько отличающихся городских маршрутов не объявлены дефектами.

**Проверка:** повторная сверка XML и Ant `jar` на Java 27. Ручная проверка геодаты и проход маршрутов клиентом не входили в статический прогон.

Воспроизвести сверку данных:
```sh
python3 tools/qa/spawn_audit_acis409.py L2J_Mobius_CT_0_Interlude/dist/game/data /path/to/acis/aCis_datapack/data/xml
```
