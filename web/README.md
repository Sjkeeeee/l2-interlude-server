# Регистрация L2Dex

Форма создаёт обычный игровой аккаунт в таблице `accounts`. Логин содержит от 3 до 14 латинских букв или цифр, пароль — от 8 до 16 печатных символов ASCII без пробелов. Пароль хранится в формате `Base64(SHA-1(UTF-8))`, который использует LoginServer Interlude. [Код LoginServer](../L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/loginserver/controller/LoginController.java)

## Локальный запуск на Windows

1. Установите схему Mobius и создайте отдельного пользователя MariaDB с собственным паролем. Выдайте ему право на вставку только в два столбца. Пример для пользователя `l2dex_register` на том же ПК.

   ```sql
   GRANT INSERT (login, password) ON l2jmobiusinterlude.accounts TO 'l2dex_register'@'127.0.0.1';
   ```

2. Из каталога `web` запустите Java 27 с драйвером из исходников Mobius. Подставьте адрес и имя пользователя своей базы. Пароль вводится при запуске.

   ```powershell
   $env:REGISTRATION_DB_URL = 'jdbc:mysql://127.0.0.1:3306/l2jmobiusinterlude'
   $env:REGISTRATION_DB_USER = 'l2dex_register'
   $env:REGISTRATION_DB_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'Пароль MariaDB' -AsSecureString)).Password
   try { java --class-path '..\L2J_Mobius_CT_0_Interlude\dist\libs\*' Registration.java }
   finally { Remove-Item Env:REGISTRATION_DB_PASSWORD }
   ```

3. Откройте <http://127.0.0.1:8080>, создайте аккаунт и войдите с ним в игру. Для другого порта задайте `REGISTRATION_PORT`. Список переменных окружения есть в `registration.env.example`.

## Доступ из интернета

Веб-сервис слушает только `127.0.0.1`. Для публичного сайта задайте `REGISTRATION_ORIGIN` равным HTTPS-адресу без завершающей косой черты, например `https://register.example.org`. Передавайте запросы через HTTPS-прокси на том же ПК, который выставляет `Host` и заменяет входящий `X-Real-IP` адресом клиента. Пример блока Nginx внутри настроенного HTTPS-сайта.

```nginx
location / {
    client_max_body_size 1k;
    proxy_set_header Host $http_host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_pass http://127.0.0.1:8080;
}
```

Форма защищена токеном CSRF. Сервер допускает пять отправок с действительным токеном за минуту на один IP. Сессии и счётчики хранятся в памяти одного процесса. Чтобы создание аккаунтов шло через сайт, установите `AutoCreateAccounts = False` в `login/config/Server.ini` при развёртывании.
