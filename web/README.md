# Сайт L2Dex

Сайт показывает состояние LoginServer и GameServer, текущий онлайн, рейтинги, новости, ссылки на клиент и патч, правила. Аккаунт создаётся непосредственно в таблице `accounts` той же MariaDB, которую читает LoginServer. Хеш пароля совместим с игровым входом. Электронная почта необязательна, письмо для регистрации не требуется.

## Запуск через Docker Compose

1. Создайте `web/.env` из [примера](.env.example). Укажите публичный DNS-адрес в `SITE_DOMAIN`, раздельные реквизиты двух пользователей MariaDB и ключи Turnstile для этого домена. Ссылки `SITE_CLIENT_DOWNLOAD` и `SITE_PATCH_DOWNLOAD` принимают HTTPS URL. Остальные адреса и порты задают реальные точки подключения LoginServer и GameServer.
2. Назначьте пользователю регистрации право INSERT только на столбцы `login`, `password`, `email` существующей таблицы аккаунтов. Назначьте второму пользователю только SELECT на таблицы `characters`, `clan_data`, `castle`, `heroes` игровой схемы. Ограничьте доступ к MariaDB сетью приложения. Для удалённой MariaDB используйте JDBC с проверкой сертификата и имени хоста.
3. В каталоге `web` выполните `docker compose up --build -d`. Внешний вход идёт через Caddy на портах 80/443. Подключите домен к узлу Caddy и разрешите эти порты для выдачи TLS-сертификата.
4. Откройте HTTPS-адрес. Пройдите CAPTCHA, создайте аккаунт и войдите им в клиент. Затем проверьте /rankings и /downloads.

Caddy заменяет `X-Real-IP` фактическим адресом соединения. Java принимает этот заголовок только от адреса Caddy в выделенной сети Compose. Регистрация ограничена пятью запросами на IP в минуту. Сервер проверяет токен Turnstile, имя домена и действие `registration`. [Проверка токенов Turnstile на сервере](https://developers.cloudflare.com/turnstile/get-started/server-side-validation/)

На странице скачивания используются опубликованные оператором ссылки. Новости и правила находятся в `index.html`. Пустая ссылка отображается как ещё не опубликованная.

## Данные для Discord

- `GET /api/status` возвращает поля `login`, `game` и `online`. При недоступной MariaDB или игровом порте `online` равен `null`.
- `GET /api/top?type=level|pvp|pk|clans|castles|heroes` возвращает до 50 записей с полями `name`, `value`, `detail`. Данные запрашиваются учётной записью только для чтения. Онлайн и рейтинги персонажей исключают технический аккаунт из `SITE_PHANTOM_ACCOUNT`.
- `SITE_ACCOUNT_EVENTS=/app/events` включает необязательную галочку для уведомления в Discord. Событие создаётся только после успешной регистрации с согласием. Файл в томе `l2dex_account_events` содержит только `id`, `type=account_created` и `at` в UTC. Для чтения этого тома боту можно назначить UID 10001.

## Локальный запуск и проверки

Для прогона без Docker создайте отдельную тестовую MariaDB, задайте переменные из `registration.env.example` и запустите команды из каталога `web` в PowerShell.

```powershell
$driver = '..\L2J_Mobius_CT_0_Interlude\dist\libs\mysql-connector-j-9.5.0.jar'
javac --release 25 -encoding UTF-8 -cp $driver -d ..\build\website Registration.java SiteData.java SiteCaptcha.java SiteChecks.java
java -cp "..\build\website;$driver" SiteChecks
node --check site.js
java -cp "..\build\website;$driver" Registration
```

В режиме по умолчанию сайт поднимается по адресу `http://127.0.0.1:8080`. Без ключей CAPTCHA форма регистрации отключена, просмотр сайта работает. При обновлении существующего HTTPS-прокси задайте `REGISTRATION_TRUSTED_PROXY` его точным адресом и настройте замену заголовка `X-Real-IP`.
