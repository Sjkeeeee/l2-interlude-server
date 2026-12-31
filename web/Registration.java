import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class Registration {
    private static final Pattern LOGIN = Pattern.compile("[A-Za-z0-9]{3,14}");
    private static final Pattern PASSWORD = Pattern.compile("[!-~]{8,16}");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9.!#$%&'*+/=?^_{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
    private static final int MAX_BODY = 8192;
    private static final int SESSION_SECONDS = 900;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Settings settings;
    private final String page;
    private final byte[] style;
    private final byte[] script;
    private final String cookieName;
    private final Sessions sessions = new Sessions();
    private final RateLimit rateLimit = new RateLimit(5);
    private final RateLimit apiLimit = new RateLimit(90);
    private final SiteData data;
    private final Captcha captcha;
    private final GmPanel gm;

    private Registration(Settings settings, SiteData data, Captcha captcha, GmPanel gm) throws IOException {
        this.settings = settings;
        this.data = data;
        this.captcha = captcha;
        this.gm = gm;
        page = Files.readString(Path.of("index.html"))
                .replace("{{site-key}}", settings.captchaSiteKey())
                .replace("{{captcha-script}}", settings.captchaSiteKey().isEmpty() ? ""
                        : "<script src=\"https://challenges.cloudflare.com/turnstile/v0/api.js\" async defer></script>")
                .replace("{{registration-disabled}}", settings.captchaSiteKey().isEmpty() ? " disabled" : "")
                .replace("{{captcha-message}}", settings.captchaSiteKey().isEmpty() ? "<p>Регистрация временно недоступна.</p>" : "")
                .replace("{{notify-hidden}}", settings.events() == null ? " hidden" : "")
                .replace("{{client-download}}", link(settings.clientDownload(), "Скачать клиент"))
                .replace("{{patch-download}}", link(settings.patchDownload(), "Скачать патч"));
        style = Files.readAllBytes(Path.of("style.css"));
        script = Files.readAllBytes(Path.of("site.js"));
        cookieName = settings.https() ? "__Host-l2dex-registration" : "l2dex-registration";
    }

    public static void main(String[] args) throws IOException {
        var env = System.getenv();
        var settings = Settings.from(env);
        var captcha = new SiteCaptcha(settings.captchaSecret(), settings.origin().getHost());
        listen(settings, new SiteData(env), captcha::verify, GmPanel.from(settings, env));
        System.out.println("Сайт L2Dex открыт по адресу " + settings.origin());
    }

    static HttpServer listen(Settings settings, SiteData data, Captcha captcha) throws IOException {
        return listen(settings, data, captcha, null);
    }

    static HttpServer listen(Settings settings, SiteData data, Captcha captcha, GmPanel gm) throws IOException {
        var registration = new Registration(settings, data, captcha, gm);
        System.setProperty("jdk.httpserver.maxConnections", "64");
        System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384");
        System.setProperty("sun.net.httpserver.maxReqTime", "10");
        System.setProperty("sun.net.httpserver.maxRspTime", "15");
        var server = HttpServer.create(new InetSocketAddress(settings.bind(), settings.port()), 32);
        server.setExecutor(new ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.CallerRunsPolicy()));
        server.createContext("/", registration::handle);
        server.start();
        return server;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Security-Policy",
                    "default-src 'none'; script-src 'self' https://challenges.cloudflare.com; style-src 'self'; "
                            + "frame-src https://challenges.cloudflare.com; connect-src 'self' https://challenges.cloudflare.com; "
                            + "form-action 'self'; base-uri 'none'; frame-ancestors 'none'");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Cache-Control", "no-store");

            if (!settings.origin().getRawAuthority().equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Host"))) {
                sendText(exchange, 400, "Неверный адрес страницы.");
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getRawPath();
            if (gm != null && (path.equals("/gm") || path.equals("/gm.js") || path.startsWith("/gm/api/"))) {
                gm.handle(exchange, address(exchange));
                return;
            }
            switch (path) {
                case "/", "/news", "/rankings", "/downloads", "/rules" -> {
                    switch (method) {
                        case "GET" -> render(exchange, 200, "");
                        case "POST" -> {
                            if (exchange.getRequestURI().getRawPath().equals("/")) {
                                register(exchange);
                            } else {
                                methodNotAllowed(exchange, "GET");
                            }
                        }
                        default -> methodNotAllowed(exchange, "GET, POST");
                    }
                }
                case "/style.css" -> {
                    if ("GET".equals(method)) {
                        send(exchange, 200, "text/css; charset=UTF-8", style);
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                case "/site.js" -> {
                    if ("GET".equals(method)) {
                        send(exchange, 200, "text/javascript; charset=UTF-8", script);
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                case "/api/status", "/api/top" -> {
                    if ("GET".equals(method)) {
                        data(exchange);
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                default -> sendText(exchange, 404, "Страница не найдена.");
            }
        }
    }

    private void register(HttpExchange exchange) throws IOException {
        var headers = exchange.getRequestHeaders();
        if (!settings.origin().toString().equalsIgnoreCase(headers.getFirst("Origin"))) {
            sendText(exchange, 403, "Откройте страницу регистрации и отправьте форму с неё.");
            return;
        }
        String type = headers.getFirst("Content-Type");
        if (type == null || !"application/x-www-form-urlencoded".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
            sendText(exchange, 415, "Используйте форму регистрации.");
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            sendText(exchange, 413, "Форма слишком большая.");
            return;
        }
        Map<String, String> form;
        try {
            form = readForm(body);
        } catch (IllegalArgumentException invalidForm) {
            sendText(exchange, 400, "Проверьте поля формы.");
            return;
        }
        var session = sessions.find(cookie(exchange));
        if (session == null || !MessageDigest.isEqual(session.token().getBytes(StandardCharsets.UTF_8),
                form.getOrDefault("csrf", "").getBytes(StandardCharsets.UTF_8))) {
            render(exchange, 403, "Срок действия формы истёк. Заполните её ещё раз.");
            return;
        }

        String clientAddress = address(exchange);
        if (clientAddress == null) {
            sendText(exchange, 400, "Прокси не передал проверенный адрес клиента.");
            return;
        }
        if (!rateLimit.allow(clientAddress)) {
            exchange.getResponseHeaders().set("Retry-After", "60");
            render(exchange, 429, "Слишком много попыток. Повторите через минуту.");
            return;
        }

        String login = form.getOrDefault("login", "").toLowerCase(Locale.ROOT);
        String password = form.getOrDefault("password", "");
        String email = form.getOrDefault("email", "").strip();
        if (!LOGIN.matcher(login).matches() || !PASSWORD.matcher(password).matches()) {
            render(exchange, 400, "Проверьте длину и допустимые символы логина и пароля.");
            return;
        }
        if (!validEmail(email)) {
            render(exchange, 400, "Проверьте адрес электронной почты.");
            return;
        }
        if (settings.captchaSiteKey().isEmpty()) {
            render(exchange, 503, "Регистрация временно недоступна.");
            return;
        }
        try {
            if (!captcha.valid(form.getOrDefault("cf-turnstile-response", ""), clientAddress)) {
                render(exchange, 400, "Пройдите проверку CAPTCHA ещё раз.");
                return;
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            render(exchange, 503, "Проверка CAPTCHA временно недоступна.");
            return;
        } catch (IOException error) {
            render(exchange, 503, "Проверка CAPTCHA временно недоступна.");
            return;
        }

        try (var connection = DriverManager.getConnection(settings.jdbcUrl(), settings.dbProperties());
             var insert = connection.prepareStatement("INSERT INTO accounts (login, password, email) VALUES (?, ?, ?)")) {
            insert.setString(1, login);
            insert.setString(2, gamePasswordHash(password));
            insert.setString(3, email.isEmpty() ? null : email);
            insert.executeUpdate();
        } catch (SQLException error) {
            if (error.getErrorCode() == 1062 && "23000".equals(error.getSQLState())) {
                render(exchange, 409, "Этот логин уже занят.");
            } else {
                System.err.println("MariaDB: сбой при регистрации.");
                render(exchange, 503, "Регистрация временно недоступна. Повторите позже.");
            }
            return;
        }
        String notice = "Аккаунт создан. Теперь можно войти в игровой клиент.";
        if (settings.events() != null && "yes".equals(form.get("announce"))) {
            try {
                createdEvent(settings.events());
            } catch (IOException error) {
                notice += " Уведомление о регистрации временно недоступно.";
                System.err.println("Событие о регистрации не сохранено.");
            }
        }
        render(exchange, 201, notice);
    }

    private void data(HttpExchange exchange) throws IOException {
        final String address = address(exchange);
        if (address == null) {
            sendText(exchange, 400, "Прокси не передал проверенный адрес клиента.");
            return;
        }
        if (!apiLimit.allow(address)) {
            exchange.getResponseHeaders().set("Retry-After", "60");
            sendText(exchange, 429, "Слишком много запросов. Повторите через минуту.");
            return;
        }
        final String body;
        try {
            if (exchange.getRequestURI().getRawPath().equals("/api/status")) {
                body = data.status();
            } else {
                final String query = exchange.getRequestURI().getRawQuery();
                if (query == null || !query.matches("type=(level|pvp|pk|clans|castles|heroes)")) {
                    sendText(exchange, 400, "Выберите известный рейтинг.");
                    return;
                }
                body = data.rank(query.substring(5));
            }
        } catch (IllegalArgumentException error) {
            sendText(exchange, 400, "Выберите известный рейтинг.");
            return;
        }
        if (body == null) {
            sendText(exchange, 503, "Рейтинг временно недоступен.");
            return;
        }
        send(exchange, 200, "application/json; charset=UTF-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private String address(HttpExchange exchange) {
        final InetAddress peer = exchange.getRemoteAddress().getAddress();
        if (!settings.https()) {
            return peer.getHostAddress();
        }
        final List<String> incoming = exchange.getRequestHeaders().getOrDefault("X-Real-IP", List.of());
        if (!peer.equals(settings.trustedProxy()) || incoming.size() != 1) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(incoming.getFirst()).getHostAddress();
        } catch (IllegalArgumentException invalidAddress) {
            return null;
        }
    }

    static boolean validEmail(String email) {
        return email.isEmpty() || (email.length() <= 254 && EMAIL.matcher(email).matches());
    }

    private static String link(String address, String label) {
        if (address.isEmpty()) {
            return "<p>Ссылка ещё не опубликована.</p>";
        }
        final URI url = URI.create(address);
        if (!"https".equals(url.getScheme()) || url.getHost() == null || url.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Ссылки скачивания должны использовать HTTPS.");
        }
        final String href = url.toASCIIString().replace("&", "&amp;").replace("\"", "&quot;");
        return "<a class=\"button\" href=\"" + href + "\">" + label + "</a>";
    }

    static void createdEvent(Path directory) throws IOException {
        Files.createDirectories(directory);
        final String id = UUID.randomUUID().toString();
        final Path temp = Files.createTempFile(directory, ".registration-", ".tmp");
        final var event = new com.mysql.cj.xdevapi.DbDocImpl();
        event.put("id", SiteData.string(id));
        event.put("type", SiteData.string("account_created"));
        event.put("at", SiteData.string(Instant.now().toString()));
        try {
            Files.writeString(temp, event.toString());
            Files.move(temp, directory.resolve(id + ".json"), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void render(HttpExchange exchange, int status, String notice) throws IOException {
        var session = sessions.find(cookie(exchange));
        if (session == null) {
            String id = randomToken();
            session = sessions.create(id);
            exchange.getResponseHeaders().add("Set-Cookie",
                    cookieName + "=" + id + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + SESSION_SECONDS
                            + (settings.https() ? "; Secure" : ""));
        }
        // Only a generated token and fixed notices are inserted in the template.
        String message = notice.isEmpty() ? "" : "<p class=\"notice\" role=\"status\">" + notice + "</p>";
        send(exchange, status, "text/html; charset=UTF-8",
                page.replace("{{csrf}}", session.token()).replace("{{notice}}", message).getBytes(StandardCharsets.UTF_8));
    }

    private String cookie(HttpExchange exchange) {
        String prefix = cookieName + "=";
        for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
            for (String pair : header.split(";")) {
                String field = pair.trim();
                if (field.startsWith(prefix)) {
                    return field.substring(prefix.length());
                }
            }
        }
        return "";
    }

    static Map<String, String> readForm(byte[] body) {
        Map<String, String> values = new HashMap<>();
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&", -1)) {
            String[] parts = pair.split("=", 2);
            if (parts.length != 2) {
                throw new IllegalArgumentException("Expected form field");
            }
            String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            if (values.putIfAbsent(key, URLDecoder.decode(parts[1], StandardCharsets.UTF_8)) != null) {
                throw new IllegalArgumentException("Duplicate form field");
            }
        }
        return values;
    }

    static String gamePasswordHash(String password) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(password.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Java requires SHA-1 support", unavailable);
        }
    }

    static void methodNotAllowed(HttpExchange exchange, String allow) throws IOException {
        exchange.getResponseHeaders().set("Allow", allow);
        sendText(exchange, 405, "Метод не поддерживается.");
    }

    static void sendText(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, "text/plain; charset=UTF-8", message.getBytes(StandardCharsets.UTF_8));
    }

    static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record Session(String token, long expiresAt) {}

    private static final class Sessions {
        private final LinkedHashMap<String, Session> byId = new LinkedHashMap<>();

        synchronized Session find(String id) {
            Session session = byId.get(id);
            if (session != null && session.expiresAt() <= Instant.now().getEpochSecond()) {
                byId.remove(id);
                return null;
            }
            return session;
        }

        synchronized Session create(String id) {
            if (byId.size() >= 2048) {
                byId.pollFirstEntry();
            }
            var session = new Session(randomToken(), Instant.now().getEpochSecond() + SESSION_SECONDS);
            byId.put(id, session);
            return session;
        }
    }

    static final class RateLimit {
        private final int maxAttempts;
        private final Map<String, Integer> counts = new HashMap<>();
        private long minute = -1;

        RateLimit(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        synchronized boolean allow(String address) {
            long currentMinute = Instant.now().getEpochSecond() / 60;
            if (minute != currentMinute) {
                counts.clear();
                minute = currentMinute;
            }
            int attempts = counts.getOrDefault(address, 0);
            if (attempts >= maxAttempts || (attempts == 0 && counts.size() >= 4096)) {
                return false;
            }
            counts.put(address, attempts + 1);
            return true;
        }
    }

    record Settings(int port, InetAddress bind, URI origin, InetAddress trustedProxy, String jdbcUrl,
                    Properties dbProperties, String captchaSiteKey, String captchaSecret, Path events,
                    String clientDownload, String patchDownload) {
        boolean https() {
            return "https".equals(origin.getScheme());
        }

        static Settings from(Map<String, String> env) {
            int port = Integer.parseInt(env.getOrDefault("REGISTRATION_PORT", "8080"));
            String loopbackOrigin = "http://127.0.0.1:" + port;
            URI origin = URI.create(env.getOrDefault("REGISTRATION_ORIGIN", loopbackOrigin).toLowerCase(Locale.ROOT));
            if (port < 1 || port > 65535 || origin.getHost() == null || origin.getRawUserInfo() != null
                    || origin.getRawQuery() != null || origin.getRawFragment() != null || !origin.getRawPath().isEmpty()
                    || (!"https".equals(origin.getScheme()) && !loopbackOrigin.equals(origin.toString()))) {
                throw new IllegalArgumentException("REGISTRATION_ORIGIN must be the loopback URL or an HTTPS origin");
            }
            var bind = InetAddress.ofLiteral(env.getOrDefault("REGISTRATION_BIND", "127.0.0.1"));
            boolean https = "https".equals(origin.getScheme());
            if (!https && !bind.isLoopbackAddress()) {
                throw new IllegalArgumentException("Локальный HTTP привязывается к loopback.");
            }
            var proxy = https ? InetAddress.ofLiteral(env.getOrDefault("REGISTRATION_TRUSTED_PROXY", "127.0.0.1")) : null;
            var properties = SiteData.dbOptions(require(env, "REGISTRATION_DB_USER"), require(env, "REGISTRATION_DB_PASSWORD"));
            String key = env.getOrDefault("SITE_CAPTCHA_KEY", "");
            String secret = env.getOrDefault("SITE_CAPTCHA_SECRET", "");
            if ((!key.isEmpty() && !key.matches("[A-Za-z0-9_-]{1,128}")) || key.isEmpty() != secret.isEmpty()
                    || (https && key.isEmpty())) {
                throw new IllegalArgumentException("Укажите ключ и секрет Turnstile для публичного сайта.");
            }
            String events = env.getOrDefault("SITE_ACCOUNT_EVENTS", "");
            return new Settings(port, bind, origin, proxy, require(env, "REGISTRATION_DB_URL"), properties, key, secret,
                    events.isEmpty() ? null : Path.of(events), env.getOrDefault("SITE_CLIENT_DOWNLOAD", ""),
                    env.getOrDefault("SITE_PATCH_DOWNLOAD", ""));
        }

        private static String require(Map<String, String> env, String key) {
            String value = env.get(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Укажите " + key);
            }
            return value;
        }
    }

    @FunctionalInterface
    interface Captcha {
        boolean valid(String token, String address) throws IOException, InterruptedException;
    }
}
