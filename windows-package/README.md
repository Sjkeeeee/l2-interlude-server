Скрипты и конфиги Windows-пакета (установщик, запуск, локальная база).

Собранные jar в архив кладёт `python3 windows-package/build-packages.py`
после `ant jar` (Java 27) из `L2J_Mobius_CT_0_Interlude`.
Готовый zip пишется в каталог `--out` (по умолчанию рядом с репозиторием:
`/workspace/l2-windows-package/L2Mobius-Interlude-Server.zip`) — не в git.

Кастомные конфиги:

- Database.ini — 127.0.0.1, пользователь l2j, пароль l2j_local (только для локального ПК)
- ipconfig.xml — адрес игрового сервера 127.0.0.1
- GeoEngine.ini — PathFinding = 2 (сервер сам отключает поиск пути, если файлов геодаты нет)
- game/java.cfg — -Xmx4g -Xms1g (с геодатой нужно 4g, как в дистрибутиве Mobius)

Геодата (в git и в основной zip не входит):

- `build-geodata.py <checkout Zyno/L2J_Geodata_Hi5>` собирает отдельные zip-части (каждая < 24 МБ)
  и `geodata-manifest.txt` (имя, размер, SHA256 163 файлов).
- `install_geodata.bat` на ПК пользователя берёт части, если они лежат рядом, иначе скачивает файлы
  из открытого репозитория с проверкой SHA256, и проверяет каждый файл по манифесту.
