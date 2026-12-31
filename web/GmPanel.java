import com.mysql.cj.xdevapi.DbDocImpl;
import com.mysql.cj.xdevapi.JsonArray;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class GmPanel {
    private static final int MAX_BODY = 4096;
    private static final int MAX_SESSIONS = 1024;
    private static final int ANONYMOUS_TTL = 300;
    private static final int GM_TTL = 1800;
    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z0-9_.@-]{1,45}");

    private final Registration.Settings settings;
    private final GmAuth auth;
    private final GmStore store;
    private final Path itemLogs;
    private final byte[] html = Files.readAllBytes(Path.of("gm.html"));
    private final byte[] script = Files.readAllBytes(Path.of("gm.js"));
    private final String cookie;
    private final Registration.RateLimit loginIp = new Registration.RateLimit(5);
    private final Registration.RateLimit loginTotal = new Registration.RateLimit(30);
    private final Registration.RateLimit requests = new Registration.RateLimit(60);
    private final Map<String, Session> sessions = new LinkedHashMap<>();

    static GmPanel from(Registration.Settings settings, Map<String, String> env) throws IOException {
        if (!Boolean.parseBoolean(env.getOrDefault("GM_ENABLED", "false"))) {
            return null;
        }
        return new GmPanel(settings, env);
    }

    private GmPanel(Registration.Settings settings, Map<String, String> env) throws IOException {
        this.settings = settings;
        auth = new GmAuth(Path.of(env.getOrDefault("GM_CREDENTIALS_FILE", "")));
        store = new GmStore(env);
        String logDir = env.getOrDefault("GM_ITEM_LOG_DIR", "");
        itemLogs = logDir.isBlank() ? null : Path.of(logDir);
        cookie = settings.https() ? "__Host-l2dex-gm" : "l2dex-gm";
    }

    void handle(HttpExchange exchange, String address) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String method = exchange.getRequestMethod();
        if (address == null) {
            Registration.sendText(exchange, 400, "Прокси не передал проверенный адрес.");
            return;
        }
        if ("GET".equals(method) && ("/gm".equals(path) || "/gm.js".equals(path))) {
            final boolean page = "/gm".equals(path);
            Registration.send(exchange, 200, page ? "text/html; charset=UTF-8" : "text/javascript; charset=UTF-8", page ? html : script);
            return;
        }
        if (!path.startsWith("/gm/api/")) {
            Registration.sendText(exchange, 404, "Страница не найдена.");
            return;
        }
        if (!requests.allow(address)) {
            tooMany(exchange);
            return;
        }

        var session = find(exchange);
        if ("GET".equals(method) && "/gm/api/session".equals(path)) {
            if (session == null) {
                session = issue(exchange, null, ANONYMOUS_TTL);
            }
            replySession(exchange, session);
            return;
        }
        if (!"POST".equals(method)) {
            Registration.methodNotAllowed(exchange, "POST");
            return;
        }
        var token = exchange.getRequestHeaders().getFirst("X-CSRF-Token");
        if (session == null || !settings.origin().toString().equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Origin"))
                || token == null || !MessageDigest.isEqual(session.csrf().getBytes(StandardCharsets.US_ASCII), token.getBytes(StandardCharsets.UTF_8))) {
            Registration.sendText(exchange, 403, "Сессия или токен формы недействителен.");
            return;
        }
        try {
            if ("/gm/api/login".equals(path)) {
                if (session.actor() != null) {
                    Registration.sendText(exchange, 409, "Сначала завершите текущий сеанс.");
                    return;
                }
                if (!loginIp.allow(address) || !loginTotal.allow("login")) {
                    tooMany(exchange);
                    return;
                }
                var body = readBody(exchange);
                var actor = body.getOrDefault("login", "").strip().toLowerCase(Locale.ROOT);
                long step = auth.check(actor, body.getOrDefault("password", ""), body.getOrDefault("code", ""), Instant.now());
                if (step < 0 || !store.login(actor, step)) {
                    Registration.sendText(exchange, 401, "Проверьте имя, пароль и одноразовый код.");
                    return;
                }
                remove(session);
                replySession(exchange, issue(exchange, actor, GM_TTL));
                return;
            }
            if (session.actor() == null) {
                Registration.sendText(exchange, 401, "Войдите в панель GM.");
                return;
            }

            var body = readBody(exchange);
            String actor = session.actor();
            switch (path) {
                case "/gm/api/logout" -> {
                    remove(session);
                    setCookie(exchange, "", 0);
                    store.audit(actor, "Выход", actor, "");
                    json(exchange, "{}");
                }
                case "/gm/api/online" -> json(exchange, store.online().toString());
                case "/gm/api/characters" -> {
                    String search = field(body, "name", 32);
                    var rows = store.search(search);
                    store.audit(actor, "Поиск персонажа", search, "");
                    json(exchange, rows.toString());
                }
                case "/gm/api/inventory" -> {
                    int id = Integer.parseInt(field(body, "id", 10));
                    if (id < 1) {
                        throw new IllegalArgumentException();
                    }
                    var rows = store.inventory(id);
                    store.audit(actor, "Инвентарь", Integer.toString(id), "");
                    json(exchange, rows.toString());
                }
                case "/gm/api/item-log" -> {
                    String query = body.getOrDefault("query", "").strip();
                    if (query.length() > 64) {
                        throw new IllegalArgumentException();
                    }
                    if (itemLogs == null || !Files.isDirectory(itemLogs)) {
                        Registration.sendText(exchange, 503, "Каталог журнала предметов не подключён.");
                        return;
                    }
                    final JsonArray result;
                    try {
                        result = recentItems(query);
                    } catch (IOException error) {
                        Registration.sendText(exchange, 503, "Журнал предметов недоступен для чтения.");
                        return;
                    }
                    store.audit(actor, "Журнал предметов", query, "");
                    json(exchange, result.toString());
                }
                case "/gm/api/ban", "/gm/api/unban" -> {
                    String account = field(body, "account", 45);
                    if (!ACCOUNT.matcher(account).matches()) {
                        throw new IllegalArgumentException();
                    }
                    final boolean ban = "/gm/api/ban".equals(path);
                    if (!store.setBan(actor, account, field(body, "reason", 240), ban)) {
                        Registration.sendText(exchange, 409, "Аккаунт отсутствует или его текущее состояние не позволяет изменить бан.");
                        return;
                    }
                    json(exchange, "{}");
                }
                case "/gm/api/audit" -> json(exchange, store.history().toString());
                default -> Registration.sendText(exchange, 404, "Действие не найдено.");
            }
        } catch (IllegalArgumentException e) {
            Registration.sendText(exchange, 400, "Проверьте поля формы.");
        } catch (SQLException | GeneralSecurityException e) {
            System.err.println("Ошибка панели GM (" + e.getClass().getSimpleName() + ").");
            Registration.sendText(exchange, 503, "Действие временно недоступно.");
        }
    }

    private JsonArray recentItems(String query) throws IOException {
        final String needle = query.toLowerCase(Locale.ROOT);
        final JsonArray result = new JsonArray();
        for (int number = 0; number < 4 && result.size() < 100; ++number) {
            Path file = itemLogs.resolve("item" + number + ".log");
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (var input = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                long size = input.size();
                int window = (int) Math.min(256 * 1024, size);
                var bytes = ByteBuffer.allocate(window);
                input.position(size - window);
                while (bytes.hasRemaining() && input.read(bytes) > 0) {
                    // Read a bounded tail from the current rotation.
                }
                String[] lines = new String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8).split("\\R");
                for (int i = lines.length - 1; i >= (size > window ? 1 : 0) && result.size() < 100; --i) {
                    String line = lines[i];
                    if (!line.isBlank() && line.toLowerCase(Locale.ROOT).contains(needle)) {
                        result.add(SiteData.string(line.substring(0, Math.min(line.length(), 900))));
                    }
                }
            } catch (java.nio.file.NoSuchFileException rotating) {
                // A rotated file can move between the existence check and open.
            }
        }
        return result;
    }

    private synchronized Session find(HttpExchange exchange) {
        String prefix = cookie + "=";
        for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
            for (String pair : header.split(";")) {
                String value = pair.strip();
                if (value.startsWith(prefix)) {
                    String id = value.substring(prefix.length());
                    var session = sessions.get(id);
                    if (session != null && session.expires() > Instant.now().getEpochSecond()) {
                        return session;
                    }
                }
            }
        }
        return null;
    }

    private synchronized Session issue(HttpExchange exchange, String actor, int ttl) {
        long now = Instant.now().getEpochSecond();
        sessions.values().removeIf(old -> old.expires() <= now);
        if (sessions.size() >= MAX_SESSIONS) {
            final var pending = sessions.values().stream().filter(old -> old.actor() == null).findFirst();
            if (pending.isPresent()) {
                sessions.remove(pending.get().id());
            } else {
                sessions.remove(sessions.keySet().iterator().next());
            }
        }
        var session = new Session(Registration.randomToken(), Registration.randomToken(), actor, now + ttl);
        sessions.put(session.id(), session);
        setCookie(exchange, session.id(), ttl);
        return session;
    }

    private synchronized void remove(Session session) {
        sessions.remove(session.id());
    }

    private void setCookie(HttpExchange exchange, String id, int ttl) {
        exchange.getResponseHeaders().add("Set-Cookie", cookie + "=" + id + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + ttl
                + (settings.https() ? "; Secure" : ""));
    }

    private static Map<String, String> readBody(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/x-www-form-urlencoded") || bytes.length > MAX_BODY) {
            throw new IllegalArgumentException();
        }
        return bytes.length == 0 ? Map.of() : Registration.readForm(bytes);
    }

    private static String field(Map<String, String> body, String key, int limit) {
        String value = body.getOrDefault(key, "").strip();
        if (value.isEmpty() || value.length() > limit || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private static void replySession(HttpExchange exchange, Session session) throws IOException {
        var reply = new DbDocImpl();
        reply.put("csrf", SiteData.string(session.csrf()));
        reply.put("gm", SiteData.string(session.actor() == null ? "" : session.actor()));
        json(exchange, reply.toString());
    }

    private static void json(HttpExchange exchange, String body) throws IOException {
        Registration.send(exchange, 200, "application/json; charset=UTF-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void tooMany(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Retry-After", "60");
        Registration.sendText(exchange, 429, "Слишком много запросов. Повторите через минуту.");
    }

    private record Session(String id, String csrf, String actor, long expires) {}
}
