import com.mysql.cj.xdevapi.DbDocImpl;
import com.mysql.cj.xdevapi.JsonArray;
import com.mysql.cj.xdevapi.JsonLiteral;
import com.mysql.cj.xdevapi.JsonNumber;
import com.mysql.cj.xdevapi.JsonString;
import com.mysql.cj.xdevapi.JsonValue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

final class SiteData {
    private static final Map<String, String> RANKINGS = Map.of(
            "level", players("level"),
            "pvp", players("pvpkills"),
            "pk", players("pkkills"),
            "clans", """
                    SELECT clan_name AS name, reputation_score AS value, clan_level AS detail
                    FROM clan_data WHERE clan_name IS NOT NULL
                    ORDER BY reputation_score DESC, clan_level DESC, clan_id LIMIT ?
                    """,
            "castles", """
                    SELECT castle.name AS name, castle.taxPercent AS value,
                           COALESCE(clan_data.clan_name, '') AS detail
                    FROM castle LEFT JOIN clan_data ON clan_data.hasCastle=castle.id
                    ORDER BY castle.id LIMIT ?
                    """,
            "heroes", """
                    SELECT characters.char_name AS name, heroes.count AS value, heroes.class_id AS detail
                    FROM heroes INNER JOIN characters ON heroes.charId=characters.charId
                    WHERE heroes.played=1 AND characters.account_name<>? AND characters.accesslevel=0
                    ORDER BY heroes.class_id, heroes.charId LIMIT ?
                    """);
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final String url;
    private final Properties credentials;
    private final Endpoint login;
    private final Endpoint game;
    private final String phantomAccount;

    SiteData(Map<String, String> env) {
        url = env.getOrDefault("SITE_GAME_DB_URL", "");
        credentials = dbOptions(env.getOrDefault("SITE_GAME_DB_USER", ""), env.getOrDefault("SITE_GAME_DB_PASSWORD", ""));
        if (!url.isEmpty() && (credentials.getProperty("user").isBlank() || credentials.getProperty("password").isBlank())) {
            throw new IllegalArgumentException("Укажите SITE_GAME_DB_USER и SITE_GAME_DB_PASSWORD.");
        }
        if (!url.isEmpty() && credentials.getProperty("user").equalsIgnoreCase(env.getOrDefault("REGISTRATION_DB_USER", ""))) {
            throw new IllegalArgumentException("Для рейтингов нужен отдельный пользователь MariaDB с правами чтения.");
        }
        login = new Endpoint(env.getOrDefault("SITE_LOGIN_HOST", "127.0.0.1"),
                Integer.parseInt(env.getOrDefault("SITE_LOGIN_PORT", "2106")));
        game = new Endpoint(env.getOrDefault("SITE_GAME_HOST", "127.0.0.1"),
                Integer.parseInt(env.getOrDefault("SITE_GAME_PORT", "7777")));
        phantomAccount = env.getOrDefault("SITE_PHANTOM_ACCOUNT", "#phantoms");
    }

    String status() {
        return cached("status", Duration.ofSeconds(10), this::readStatus);
    }

    String rank(String type) {
        if (!RANKINGS.containsKey(type)) {
            throw new IllegalArgumentException("Неизвестный рейтинг.");
        }
        return cached(type, Duration.ofSeconds(30), () -> readRanking(type));
    }

    private String cached(String key, Duration ttl, Query query) {
        final long now = System.nanoTime();
        return cache.compute(key, (name, previous) -> {
            if (previous != null && previous.until() > now) {
                return previous;
            }
            try {
                return new Cached(query.read(), System.nanoTime() + ttl.toNanos());
            } catch (SQLException e) {
                return new Cached(null, System.nanoTime() + Duration.ofSeconds(5).toNanos());
            }
        }).body();
    }

    private String readStatus() {
        boolean loginOnline = login.open();
        boolean gameOnline = game.open();
        var body = new DbDocImpl();
        body.put("login", loginOnline ? JsonLiteral.TRUE : JsonLiteral.FALSE);
        body.put("game", gameOnline ? JsonLiteral.TRUE : JsonLiteral.FALSE);
        JsonValue count = JsonLiteral.NULL;
        if (gameOnline && !url.isEmpty()) {
            try (var connection = open();
                 var query = connection.prepareStatement("SELECT COUNT(*) FROM characters WHERE online=1 AND account_name<>?")) {
                query.setString(1, phantomAccount);
                try (var rows = query.executeQuery()) {
                    if (rows.next()) {
                        count = number(rows.getLong(1));
                    }
                }
            } catch (SQLException ignored) {
                // The status response keeps the online count unknown when MariaDB is unavailable.
            }
        }
        body.put("online", count);
        return body.toString();
    }

    private String readRanking(String type) throws SQLException {
        var result = new JsonArray();
        try (var connection = open();
             var query = connection.prepareStatement(RANKINGS.get(type))) {
            int position = 1;
            if (!type.equals("clans") && !type.equals("castles")) {
                query.setString(position++, phantomAccount);
            }
            query.setInt(position, 50);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var item = new DbDocImpl();
                    item.put("name", string(rows.getString("name")));
                    item.put("value", number(rows.getLong("value")));
                    item.put("detail", string(rows.getString("detail")));
                    result.add(item);
                }
            }
        }
        return result.toString();
    }

    private Connection open() throws SQLException {
        if (url.isEmpty()) {
            throw new SQLException("Рейтинги не настроены.");
        }
        final Connection connection = DriverManager.getConnection(url, credentials);
        try {
            connection.setReadOnly(true);
            return connection;
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
    }

    static Properties dbOptions(String user, String password) {
        var result = new Properties();
        result.setProperty("user", user);
        result.setProperty("password", password);
        result.setProperty("connectTimeout", "3000");
        result.setProperty("socketTimeout", "4000");
        return result;
    }

    private static String players(String metric) {
        // The three column names are constants selected when RANKINGS is initialized.
        return """
                SELECT char_name AS name, COALESCE(%1$s,0) AS value, level AS detail
                FROM characters WHERE account_name<>? AND accesslevel=0
                ORDER BY value DESC, exp DESC, charId LIMIT ?
                """.formatted(metric);
    }

    static JsonString string(String value) {
        return new JsonString().setValue(value == null ? "" : value);
    }

    static JsonNumber number(long value) {
        return new JsonNumber().setValue(Long.toString(value));
    }

    private record Cached(String body, long until) {}

    private record Endpoint(String host, int port) {
        Endpoint {
            if (host.isBlank() || port < 1 || port > 65535) {
                throw new IllegalArgumentException("Проверьте адрес и порт игрового сервиса.");
            }
        }

        boolean open() {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 600);
                return true;
            } catch (IOException | IllegalArgumentException unavailable) {
                return false;
            }
        }
    }

    @FunctionalInterface
    private interface Query {
        String read() throws SQLException;
    }
}
