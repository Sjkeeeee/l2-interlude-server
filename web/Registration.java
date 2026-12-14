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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class Registration {
    private static final Pattern LOGIN = Pattern.compile("[A-Za-z0-9]{3,14}");
    private static final Pattern PASSWORD = Pattern.compile("[!-~]{8,16}");
    private static final int MAX_BODY = 1024;
    private static final int SESSION_SECONDS = 900;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Settings settings;
    private final String page;
    private final byte[] style;
    private final String cookieName;
    private final Sessions sessions = new Sessions();
    private final RateLimit rateLimit = new RateLimit();

    private Registration(Settings settings) throws IOException {
        this.settings = settings;
        page = Files.readString(Path.of("index.html"));
        style = Files.readAllBytes(Path.of("style.css"));
        cookieName = settings.https() ? "__Host-l2dex-registration" : "l2dex-registration";
    }

    public static void main(String[] args) throws IOException {
        var settings = Settings.fromEnvironment();
        var registration = new Registration(settings);
        System.setProperty("jdk.httpserver.maxConnections", "64");
        System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384");
        System.setProperty("sun.net.httpserver.maxReqTime", "10000");
        System.setProperty("sun.net.httpserver.maxRspTime", "15000");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", settings.port()), 32);
        server.setExecutor(new ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.CallerRunsPolicy()));
        server.createContext("/", registration::handle);
        server.start();
        System.out.println("Регистрация L2Dex: " + settings.origin());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Security-Policy",
                    "default-src 'none'; style-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Cache-Control", "no-store");

            if (!settings.origin().getRawAuthority().equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Host"))) {
                sendText(exchange, 400, "Неверный адрес страницы.");
                return;
            }
            String method = exchange.getRequestMethod();
            switch (exchange.getRequestURI().getRawPath()) {
                case "/" -> {
                    switch (method) {
                        case "GET" -> render(exchange, 200, "");
                        case "POST" -> register(exchange);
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

        String clientAddress = exchange.getRemoteAddress().getAddress().getHostAddress();
        if (settings.https()) {
            // The HTTPS proxy connects over loopback and replaces this header.
            String forwardedAddress = headers.getFirst("X-Real-IP");
            if (forwardedAddress == null) {
                sendText(exchange, 400, "Прокси не передал адрес клиента.");
                return;
            }
            try {
                clientAddress = InetAddress.ofLiteral(forwardedAddress).getHostAddress();
            } catch (IllegalArgumentException invalidAddress) {
                sendText(exchange, 400, "Прокси передал неверный адрес клиента.");
                return;
            }
        }
        if (!rateLimit.allow(clientAddress)) {
            exchange.getResponseHeaders().set("Retry-After", "60");
            render(exchange, 429, "Слишком много попыток. Повторите через минуту.");
            return;
        }

        String login = form.getOrDefault("login", "");
        String password = form.getOrDefault("password", "");
        if (!LOGIN.matcher(login).matches() || !PASSWORD.matcher(password).matches()) {
            render(exchange, 400, "Проверьте длину и допустимые символы логина и пароля.");
            return;
        }

        try (var connection = DriverManager.getConnection(settings.jdbcUrl(), settings.dbProperties());
             var insert = connection.prepareStatement("INSERT INTO accounts (login, password) VALUES (?, ?)")) {
            insert.setString(1, login);
            insert.setString(2, gamePasswordHash(password));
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
        render(exchange, 201, "Аккаунт создан. Теперь можно войти в игровой клиент.");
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

    private static Map<String, String> readForm(byte[] body) {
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

    private static String gamePasswordHash(String password) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(password.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Java requires SHA-1 support", unavailable);
        }
    }

    private static void methodNotAllowed(HttpExchange exchange, String allow) throws IOException {
        exchange.getResponseHeaders().set("Allow", allow);
        sendText(exchange, 405, "Метод не поддерживается.");
    }

    private static void sendText(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, "text/plain; charset=UTF-8", message.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static String randomToken() {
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

    private static final class RateLimit {
        private final Map<String, Integer> counts = new HashMap<>();
        private long minute = -1;

        synchronized boolean allow(String address) {
            long currentMinute = Instant.now().getEpochSecond() / 60;
            if (minute != currentMinute) {
                counts.clear();
                minute = currentMinute;
            }
            int attempts = counts.getOrDefault(address, 0);
            if (attempts >= 5 || (attempts == 0 && counts.size() >= 4096)) {
                return false;
            }
            counts.put(address, attempts + 1);
            return true;
        }
    }

    private record Settings(int port, URI origin, String jdbcUrl, Properties dbProperties) {
        boolean https() {
            return "https".equals(origin.getScheme());
        }

        static Settings fromEnvironment() {
            Map<String, String> env = System.getenv();
            int port = Integer.parseInt(env.getOrDefault("REGISTRATION_PORT", "8080"));
            String loopbackOrigin = "http://127.0.0.1:" + port;
            URI origin = URI.create(env.getOrDefault("REGISTRATION_ORIGIN", loopbackOrigin).toLowerCase(Locale.ROOT));
            if (port < 1 || port > 65535 || origin.getHost() == null || origin.getRawUserInfo() != null
                    || origin.getRawQuery() != null || origin.getRawFragment() != null || !origin.getRawPath().isEmpty()
                    || (!"https".equals(origin.getScheme()) && !loopbackOrigin.equals(origin.toString()))) {
                throw new IllegalArgumentException("REGISTRATION_ORIGIN must be the loopback URL or an HTTPS origin");
            }
            var properties = new Properties();
            properties.setProperty("user", require(env, "REGISTRATION_DB_USER"));
            properties.setProperty("password", require(env, "REGISTRATION_DB_PASSWORD"));
            properties.setProperty("connectTimeout", "5000");
            properties.setProperty("socketTimeout", "5000");
            return new Settings(port, origin, require(env, "REGISTRATION_DB_URL"), properties);
        }

        private static String require(Map<String, String> env, String key) {
            String value = env.get(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Set " + key);
            }
            return value;
        }
    }
}
