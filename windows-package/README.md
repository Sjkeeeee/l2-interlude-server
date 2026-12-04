Скрипты и конфиги Windows-пакета (установщик, запуск, локальная база).

Собранные jar в архив кладёт `python3 windows-package/build-packages.py`
после `ant jar` (Java 27) из `L2J_Mobius_CT_0_Interlude`.
Готовый zip пишется в каталог `--out` (по умолчанию рядом с репозиторием:
`/workspace/l2-windows-package/L2Mobius-Interlude-Server.zip`) — не в git.

Кастомные конфиги:

- Database.ini — 127.0.0.1, пользователь l2j, пароль l2j_local (только для локального ПК)
- ipconfig.xml — адрес игрового сервера 127.0.0.1
- GeoEngine.ini — PathFinding = 0, потому что геодаты в репозитории нет
- game/java.cfg — -Xmx2g -Xms1g (в дистрибутиве Mobius стоит 4g/2g)
