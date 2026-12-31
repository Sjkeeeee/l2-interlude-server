import com.mysql.cj.xdevapi.DbDocImpl;
import com.mysql.cj.xdevapi.JsonArray;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

final class GmStore {
    private static final int PANEL_BAN = -100;
    private final Database login;
    private final Database game;

    GmStore(Map<String, String> env) {
        login = Database.read(env, "GM_LOGIN_DB");
        game = Database.read(env, "GM_GAME_DB");
    }

    boolean login(String actor, long step) throws SQLException {
        try (var connection = login.open()) {
            connection.setAutoCommit(false);
            try {
                try (var insert = connection.prepareStatement("INSERT INTO gm_totp_state (gm, last_step) VALUES (?, -1) ON DUPLICATE KEY UPDATE gm=gm")) {
                    insert.setString(1, actor);
                    insert.executeUpdate();
                }
                try (var update = connection.prepareStatement("UPDATE gm_totp_state SET last_step=? WHERE gm=? AND last_step<?")) {
                    update.setLong(1, step);
                    update.setString(2, actor);
                    update.setLong(3, step);
                    if (update.executeUpdate() != 1) {
                        connection.rollback();
                        return false;
                    }
                }
                audit(connection, actor, "Вход", actor, "");
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }

    DbDocImpl online() throws SQLException {
        try (var connection = readOnlyGame();
             var query = connection.prepareStatement("SELECT COUNT(*) AS online FROM characters WHERE online=1 AND account_name NOT LIKE '#%'");
             var rows = query.executeQuery()) {
            rows.next();
            return row(rows, "online");
        }
    }

    JsonArray search(String name) throws SQLException {
        try (var connection = readOnlyGame();
             var query = connection.prepareStatement(
                 "SELECT charId, char_name, account_name, level, classid, online FROM characters "
                 + "WHERE LOCATE(?, char_name)>0 ORDER BY online DESC, char_name, charId LIMIT 50")) {
            query.setString(1, name);
            return rows(query, "charId", "char_name", "account_name", "level", "classid", "online");
        }
    }

    JsonArray inventory(int character) throws SQLException {
        try (var connection = readOnlyGame();
             var query = connection.prepareStatement(
                 "SELECT object_id, item_id, `count`, enchant_level, loc FROM items "
                 + "WHERE owner_id=? AND loc IN ('INVENTORY','PAPERDOLL') ORDER BY loc, item_id, object_id LIMIT 500")) {
            query.setInt(1, character);
            return rows(query, "object_id", "item_id", "count", "enchant_level", "loc");
        }
    }

    boolean setBan(String actor, String account, String reason, boolean ban) throws SQLException {
        try (var connection = login.open()) {
            connection.setAutoCommit(false);
            try {
                final Integer access = number(connection, "SELECT accessLevel FROM accounts WHERE login=? FOR UPDATE", account);
                final Integer stored = number(connection, "SELECT old_level FROM gm_account_bans WHERE account=? FOR UPDATE", account);
                if (access == null || (ban ? access < 0 || stored != null : access != PANEL_BAN || stored == null)) {
                    connection.rollback();
                    return false;
                }
                try (var update = connection.prepareStatement("UPDATE accounts SET accessLevel=? WHERE login=?")) {
                    update.setInt(1, ban ? PANEL_BAN : stored);
                    update.setString(2, account);
                    update.executeUpdate();
                }
                if (ban) {
                    try (var insert = connection.prepareStatement("INSERT INTO gm_account_bans (account, old_level) VALUES (?, ?)")) {
                        insert.setString(1, account);
                        insert.setInt(2, access);
                        insert.executeUpdate();
                    }
                } else {
                    try (var delete = connection.prepareStatement("DELETE FROM gm_account_bans WHERE account=?")) {
                        delete.setString(1, account);
                        delete.executeUpdate();
                    }
                }
                audit(connection, actor, ban ? "Бан" : "Разбан", account, reason);
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }

    void audit(String actor, String action, String target, String reason) throws SQLException {
        try (var connection = login.open()) {
            audit(connection, actor, action, target, reason);
        }
    }

    JsonArray history() throws SQLException {
        try (var connection = login.open();
             var query = connection.prepareStatement("SELECT created_at, gm, action, target, reason FROM gm_audit ORDER BY id DESC LIMIT 100")) {
            return rows(query, "created_at", "gm", "action", "target", "reason");
        }
    }

    private Connection readOnlyGame() throws SQLException {
        var connection = game.open();
        try {
            connection.setReadOnly(true);
            return connection;
        } catch (SQLException error) {
            try {
                connection.close();
            } catch (SQLException close) {
                error.addSuppressed(close);
            }
            throw error;
        }
    }

    private static Integer number(Connection connection, String sql, String name) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            query.setString(1, name);
            try (var result = query.executeQuery()) {
                return result.next() ? result.getInt(1) : null;
            }
        }
    }

    private static void audit(Connection connection, String actor, String action, String target, String reason) throws SQLException {
        try (var insert = connection.prepareStatement("INSERT INTO gm_audit (gm, action, target, reason) VALUES (?, ?, ?, ?)")) {
            insert.setString(1, actor);
            insert.setString(2, action);
            insert.setString(3, target);
            insert.setString(4, reason);
            insert.executeUpdate();
        }
    }

    private static void rollback(Connection connection, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException error) {
            failure.addSuppressed(error);
        }
    }

    private static JsonArray rows(PreparedStatement query, String... columns) throws SQLException {
        var result = new JsonArray();
        try (var cursor = query.executeQuery()) {
            while (cursor.next()) {
                result.add(row(cursor, columns));
            }
        }
        return result;
    }

    private static DbDocImpl row(ResultSet result, String... columns) throws SQLException {
        var row = new DbDocImpl();
        for (String column : columns) {
            final String value = result.getString(column);
            row.put(column, SiteData.string(value == null ? "" : value));
        }
        return row;
    }

    private record Database(String url, String user, String password) {
        static Database read(Map<String, String> env, String prefix) {
            var values = new Database(env.getOrDefault(prefix + "_URL", ""), env.getOrDefault(prefix + "_USER", ""),
                env.getOrDefault(prefix + "_PASSWORD", ""));
            if (!values.url().startsWith("jdbc:mysql://") || values.user().isBlank() || values.password().isBlank()) {
                throw new IllegalArgumentException("Задайте адрес и отдельного пользователя для " + prefix + ".");
            }
            return values;
        }

        Connection open() throws SQLException {
            var properties = new java.util.Properties();
            properties.setProperty("user", user);
            properties.setProperty("password", password);
            properties.setProperty("connectTimeout", "2500");
            properties.setProperty("socketTimeout", "5000");
            properties.setProperty("connectionTimeZone", "UTC");
            return DriverManager.getConnection(url, properties);
        }
    }
}
