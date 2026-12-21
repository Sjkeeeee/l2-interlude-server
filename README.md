# l2-interlude-server

Свой сервер Lineage II Interlude на базе открытой сборки **L2J_Mobius CT_0_Interlude** (протокол 746).

Репозиторий публичный: здесь только серверная часть, инструменты QA и скрипты установки для Windows. Клиент NCSoft, бинарники геодаты и чужие закрытые сборки в репозиторий не входят.

## Актуальный релиз

- **Релиз:** [`v-final-etalon-r5`](https://github.com/Sjkeeeee/l2-interlude-server/releases/tag/v-final-etalon-r5)
- **Артефакты:** `L2Mobius-Interlude-Server.zip` + `SHA256SUMS.txt` (собранные JAR-файлы на JDK 27, скрипты установки и запуска Windows-пакета, актуальные `VERSIONS.txt` и `README_RU.txt`).

## Базовые инварианты сборки

- **Рейты:** retail **x1** (`config/Rates.ini`; пресеты x3/x7 применяются владельцем вручную через `apply_preset.bat`).
- **Стадийность:** `StartStage = D` (`config/Custom/ServerStage.ini`, стадии D / C / B / A / S с капами уровней и грейдов).
- **Фантом-игроки:** `Enabled = False` по умолчанию (`config/Custom/Phantom.ini`, `ChatBrain = template`, `GrokApiKey` пустой).
- **Среда:** **JDK 27** (Eclipse Temurin 27.0.1.1+4), MariaDB 11.8.9, Apache Ant.
- **Геодата:** 163 тайла (`x_y.l2j`, ~838 МБ) не коммитятся в git и устанавливаются отдельно скриптом `windows-package/install_geodata.bat` с проверкой SHA-256 по `geodata-manifest.txt`.
- **Чистота git:** без `hexid.txt`, без секретов и API-ключей, пустая схема `gameservers.sql`, без собранных `.jar` / `.zip`.

## Статус QA и исследований Master Toma

Серверная часть, база данных, геодата и ключевые игровые механики прошли поэтапную проверку (включая исследования Master Toma: **этапы 13–18** и закрывающее дополнение **Research Closure `CL-01`–`CL-12`**, а также ранние этапы 2–12):

- **Серверная часть (SERVER-VERIFIED):** все P0-гейты закрыты, автотесты и харнесы в `tools/qa/` зелёные, изолированный запуск LoginServer + GameServer с MariaDB и 163 тайлами геодаты проходит чисто (`0 WARNING / 0 SEVERE`).
- **Вне серверного кода (LIVE CLIENT REQUIRED):** 3D-анимации, клиентские `.dat`-тексты, визуальная проверка NPC в клиенте Interlude и длительный живой ЗБТ (4–12 часов).

Полный каталог отчётов, CSV-матриц, реестров и харнесов см. в **[docs/qa/README.md](docs/qa/README.md)**.

## Откуда код

- Upstream: [L2J_Mobius](https://gitlab.com/MobiusDevelopment/L2J_Mobius) (MobiusDevelopment)
- Зафиксированный коммит: `01d12ca512f414848737b5b70fdfed8eb16e3149` от 1 декабря 2026 (Shine Maker skills follow their descriptions)
- Хроника: CT_0 Interlude, сетевой протокол 746

Взята только папка `L2J_Mobius_CT_0_Interlude`. Полный текст README upstream, включая раздел про лицензию, лежит в [docs/L2jMobius-README.md](docs/L2jMobius-README.md).

## Лицензия

Код Mobius смешанный: **новые и переписанные файлы — MIT, остальное — GPLv3**. Лицензия конкретного файла указана в его заголовке. Пока в дереве остаются файлы под GPLv3, **всю сборку нужно рассматривать как GPLv3**: если раздаёте сервер, нужно открывать и свои изменения к нему.

## Чего в репозитории нет и быть не должно

- Файлов клиента Lineage II (модели, текстуры, `.u` / `.utx` и т.п.)
- Бинарных файлов геодаты (`*.l2j`; в каталоге geodata хранится только `Readme.txt`)
- Скачанного runtime (Java 27 и MariaDB ставятся установщиком в папку `runtime/`)
- Скомпилированных `GameServer.jar` / `LoginServer.jar` и релизных `.zip`
- `hexid.txt` — этот файл сервер создаёт сам при первой регистрации на логине
- Паролей и токенов, кроме задокументированной **локальной** пары для Windows-пакета: пользователь `l2j`, пароль `l2j_local`

## Структура

- `L2J_Mobius_CT_0_Interlude/` — исходники и датапак сервера (`java/`, `dist/`, `build.xml`)
- `windows-package/` — `install.bat`, `install_geodata.bat`, скрипты запуска/остановки, `apply_preset.bat`, `backup_db.*`, `README_RU.txt`, `VERSIONS.txt` и конфиги для локального ПК
- `docs/` — документация проекта, чек-лист [docs/elmorelab-checklist.md](docs/elmorelab-checklist.md) и сводный индекс QA [docs/qa/README.md](docs/qa/README.md)
- `tools/` — QA-харнесы (`tools/qa/`), утилиты проверки БД, логов, бэкапов и экономики

## Сборка и запуск на Windows

Нужны 64-разрядная Windows и папка без пробелов и кириллицы в пути, например `C:\L2Server`.

### Вариант A. Готовый пакет из релиза (один клик)

1. Скачайте `L2Mobius-Interlude-Server.zip` со страницы [`v-final-etalon-r5`](https://github.com/Sjkeeeee/l2-interlude-server/releases/tag/v-final-etalon-r5) и сверьте SHA-256 по `SHA256SUMS.txt`.
2. Распакуйте в `C:\L2Server` и запустите `install.bat` — он сам скачает Java 27 и MariaDB в `runtime/` (~250 МБ), создаст базу и импортирует таблицы (права администратора не нужны).
3. При необходимости установите 163 тайла геодаты через `install_geodata.bat`.
4. Запустите `start_all.bat`. Аккаунт создаётся при первом входе клиентом Interlude, выдать права GM можно через `make_gm.bat`. Подробности на русском — в `windows-package/README_RU.txt`.

### Вариант B. Сборка из исходников

1. Установите [Eclipse Temurin 27](https://adoptium.net/) и [Apache Ant 1.10.15](https://ant.apache.org/).
2. Поставьте MariaDB (или MySQL) и создайте базу `l2jmobiusinterlude`.
3. Импортируйте SQL из `L2J_Mobius_CT_0_Interlude/dist/db_installer/sql/login`, затем `.../sql/game`.
4. В каталоге `L2J_Mobius_CT_0_Interlude` выполните `ant`. Готовая сборка появится в `dist/`.
5. Пропишите доступ к базе в `dist/game/config/Database.ini` и `dist/login/config/Database.ini`. Для локального теста можно взять готовые конфиги из `windows-package/` (`l2j` / `l2j_local`). Свои пароли в git **не коммитить**.
6. Если остался `dist/game/config/hexid.txt` — удалите его перед первым запуском, чтобы логин выдал новый ServerID (сервер 1, Bartz).
7. Запустите Login Server, затем Game Server (порты по умолчанию: логин `2106` и `9014`, игра `7777`).

## Замечания

- Если на ПК уже запущен aCis или другой L2-сервер, остановите его: порты те же.
- В самом репозитории геодаты нет — для локальной игры с геодвижком используйте `windows-package/install_geodata.bat`.
