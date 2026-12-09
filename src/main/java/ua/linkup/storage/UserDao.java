package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Users who wrote to the bot: first/last seen, language, ban flag (for the future admin panel). */
public class UserDao {

    private static final Logger log = LoggerFactory.getLogger(UserDao.class);

    private final Database db;

    public UserDao(Database db) { this.db = db; }

    /** Inserts the user or refreshes name, language and last_seen. Never throws. */
    public void touch(long id, String username, String firstName, String lang) {
        long now = System.currentTimeMillis();
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("""
                    INSERT INTO users (id, username, first_name, lang, first_seen, last_seen)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        username = excluded.username,
                        first_name = excluded.first_name,
                        lang = excluded.lang,
                        last_seen = excluded.last_seen,
                        blocked = 0""")) {
                ps.setLong(1, id);
                ps.setString(2, username);
                ps.setString(3, firstName);
                ps.setString(4, lang);
                ps.setLong(5, now);
                ps.setLong(6, now);
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Saving user {} failed: {}", id, e.getMessage());
            }
        }
    }

    public int count() {
        synchronized (db.lock()) {
            try (var st = db.connection().createStatement();
                 var rs = st.executeQuery("SELECT COUNT(*) FROM users")) {
                return rs.next() ? rs.getInt(1) : 0;
            } catch (SQLException e) {
                log.warn("Counting users failed: {}", e.getMessage());
                return 0;
            }
        }
    }

    /** Users seen since the given time. */
    public int countActiveSince(long sinceMillis) {
        return countWhere("last_seen >= ?", sinceMillis);
    }

    /** Users who wrote for the first time since the given time. */
    public int countNewSince(long sinceMillis) {
        return countWhere("first_seen >= ?", sinceMillis);
    }

    public int countBanned() { return countWhere("banned = 1", null); }

    public int countBlocked() { return countWhere("blocked = 1", null); }

    /** Who a broadcast goes to: everyone not banned and not known to have blocked the bot. */
    public java.util.List<Long> broadcastRecipients() {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        synchronized (db.lock()) {
            try (var st = db.connection().createStatement();
                 var rs = st.executeQuery("SELECT id FROM users WHERE banned = 0 AND blocked = 0 AND id > 0 ORDER BY id")) {
                while (rs.next()) ids.add(rs.getLong(1));
            } catch (SQLException e) {
                log.warn("Reading broadcast recipients failed: {}", e.getMessage());
            }
        }
        return ids;
    }

    /** Sets the ban flag; false if the user never wrote to the bot. */
    public boolean setBanned(long id, boolean banned) {
        return update("UPDATE users SET banned = ? WHERE id = ?", banned ? 1 : 0, id);
    }

    public void markBlocked(long id) {
        update("UPDATE users SET blocked = 1 WHERE id = ?", null, id);
    }

    /** id of the user with this @username (case-insensitive), or null. */
    public Long findIdByUsername(String username) {
        String name = username.startsWith("@") ? username.substring(1) : username;
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT id FROM users WHERE username = ? COLLATE NOCASE ORDER BY last_seen DESC LIMIT 1")) {
                ps.setString(1, name);
                try (var rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : null;
                }
            } catch (SQLException e) {
                log.warn("Finding user @{} failed: {}", name, e.getMessage());
                return null;
            }
        }
    }

    /** "Name (@username)" for messages to the admin, or just the id. */
    public String describe(long id) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("SELECT first_name, username FROM users WHERE id = ?")) {
                ps.setLong(1, id);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return String.valueOf(id);
                    String name = rs.getString(1), username = rs.getString(2);
                    return (name != null ? name : "") + (username != null ? " (@" + username + ")" : "") + " [" + id + "]";
                }
            } catch (SQLException e) {
                return String.valueOf(id);
            }
        }
    }

    private int countWhere(String condition, Long param) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("SELECT COUNT(*) FROM users WHERE " + condition)) {
                if (param != null) ps.setLong(1, param);
                try (var rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            } catch (SQLException e) {
                log.warn("Counting users failed: {}", e.getMessage());
                return 0;
            }
        }
    }

    /** UPDATE with an optional int flag and the user id last; true if a row changed. */
    private boolean update(String sql, Integer flag, long id) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(sql)) {
                int i = 1;
                if (flag != null) ps.setInt(i++, flag);
                ps.setLong(i, id);
                return ps.executeUpdate() > 0;
            } catch (SQLException e) {
                log.warn("Updating user {} failed: {}", id, e.getMessage());
                return false;
            }
        }
    }

    public boolean isBanned(long id) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("SELECT banned FROM users WHERE id = ?")) {
                ps.setLong(1, id);
                try (var rs = ps.executeQuery()) {
                    return rs.next() && rs.getInt(1) != 0;
                }
            } catch (SQLException e) {
                log.warn("Reading user {} failed: {}", id, e.getMessage());
                return false;
            }
        }
    }
}
