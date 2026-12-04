# l2-interlude-server

Свой сервер Lineage II Interlude. Это форк открытой сборки **L2J_Mobius CT_0_Interlude**.

Репозиторий приватный. Здесь только серверная часть: исходники Interlude и скрипты установки для Windows. Клиент NCSoft, геодата и чужие закрытые сборки в этот репозиторий не входят.

## Откуда код

- Upstream: [L2J_Mobius](https://gitlab.com/MobiusDevelopment/L2J_Mobius) (MobiusDevelopment)
- Зафиксированный коммит: `01d12ca512f414848737b5b70fdfed8eb16e3149` от 1 декабря 2026 (Shine Maker skills follow their descriptions)
- Хроника: CT_0 Interlude, сетевой протокол 746

Взята только папка `L2J_Mobius_CT_0_Interlude`. Хроника C4 и остальные ветки Mobius сюда не копировались.

Историю upstream целиком сохранить нельзя: клон был shallow (один коммит) и partial (`blob:none`). Поэтому здесь новый начальный коммит с указанием исходного SHA.

Полный текст README upstream, включая раздел про лицензию, лежит в [docs/L2jMobius-README.md](docs/L2jMobius-README.md).

## Лицензия

Код Mobius смешанный: **новые и переписанные файлы — MIT, остальное — GPLv3**. Лицензия конкретного файла указана в его заголовке. Пока в дереве остаются файлы под GPLv3, **всю сборку нужно рассматривать как GPLv3**: если раздаёте сервер, нужно открывать и свои изменения к нему.

## Чего в репозитории нет и быть не должно

- Файлов клиента Lineage II (модели, текстуры, `.u` / `.utx` и т.п.)
- Файлов геодаты (есть только `Readme.txt` в каталоге geodata)
- Скачанного runtime (Java 27 и MariaDB ставятся установщиком в папку `runtime/`)
- Скомпилированных `GameServer.jar` / `LoginServer.jar`
- `hexid.txt` — этот файл сервер создаёт сам при первой регистрации на логине
- Паролей и токенов, кроме задокументированной **локальной** пары для Windows-пакета: пользователь `l2j`, пароль `l2j_local`

## Структура

- `L2J_Mobius_CT_0_Interlude/` — исходники и данные сервера (`java/`, `dist/`, `build.xml`)
- `windows-package/` — `install.bat`, скрипты запуска/остановки, `README_RU.txt`, `VERSIONS.txt` и конфиги для локального ПК (база на `127.0.0.1`, `l2j` / `l2j_local`, `ipconfig.xml`, геопоиск выключен)
- `docs/L2jMobius-README.md` — README upstream

## Сборка и запуск на Windows

Нужны 64-разрядная Windows и папка без пробелов и кириллицы в пути, например `C:\L2Server`.

### Вариант A. Сборка из исходников

1. Установите [Eclipse Temurin 27](https://adoptium.net/) и [Apache Ant 1.10.15](https://ant.apache.org/).
2. Поставьте MariaDB (или MySQL) и создайте базу `l2jmobiusinterlude`.
3. Импортируйте SQL из `L2J_Mobius_CT_0_Interlude/dist/db_installer/sql/login`, затем `.../sql/game`.
4. В каталоге `L2J_Mobius_CT_0_Interlude` выполните `ant`. Готовая сборка появится в `dist/`.
5. Пропишите доступ к базе в `dist/game/config/Database.ini` и `dist/login/config/Database.ini`. Для локального теста из `windows-package` можно взять готовые файлы (пользователь `l2j`, пароль `l2j_local`). Для своей машины лучше завести своего пользователя и **не коммитить** его пароль.
6. Если остался `dist/game/config/hexid.txt` — удалите его перед первым запуском, чтобы логин выдал новый ServerID (ожидается сервер 1, Bartz).
7. Запустите Login Server, затем Game Server (скрипты в `dist/login` и `dist/game`, либо `windows-package/start_all.bat`, если рядом лежит собранный `libs/` и runtime).

Порты по умолчанию: логин `2106` и `9014`, игра `7777`.

### Вариант B. Один клик, как в рассылавшемся архиве

Папка `windows-package/` содержит те же `install.bat` / `start_all.bat`, что и архив `L2Mobius-Interlude-Server.zip`. Сам установщик ожидает рядом уже собранные `libs\GameServer.jar`, `libs\LoginServer.jar` и `db_installer\sql`. В git эти собранные jar и дубли данных не кладём: их даёт команда `ant` из исходников (или ранее присланный архив).

`install.bat` сам скачает Java 27 и MariaDB в `runtime/` (около 250 МБ), создаст базу и импортирует таблицы. Права администратора не нужны. Затем запускайте `start_all.bat`.

Аккаунт создаётся при первом входе клиентом Interlude. Сделать персонажа GM можно скриптом `make_gm.bat`. Подробности на русском — в `windows-package/README_RU.txt`.

## Замечания

- Геодаты в сборке нет: мобы могут проходить сквозь стены, для тестов это нормально.
- Если на ПК уже запущен aCis или другой L2-сервер, остановите его: порты те же.
