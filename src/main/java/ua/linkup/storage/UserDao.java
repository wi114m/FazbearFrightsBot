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
                        last_seen = excluded.last_seen""")) {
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
