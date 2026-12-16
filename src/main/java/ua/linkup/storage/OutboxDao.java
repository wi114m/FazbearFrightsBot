package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Messages waiting to be sent, oldest first. */
public class OutboxDao {

    private static final Logger log = LoggerFactory.getLogger(OutboxDao.class);

    public record Item(long id, long chatId, String text, long createdAt, int attempts) {}

    private final Database db;

    public OutboxDao(Database db) { this.db = db; }

    public void add(long chatId, String text, long createdAt) {
        add(chatId, text, createdAt, null);
    }

    /** topic: a still-queued message to the same chat with the same topic is replaced by this one. */
    public void add(long chatId, String text, long createdAt, String topic) {
        synchronized (db.lock()) {
            try {
                if (topic != null) {
                    try (PreparedStatement del = db.connection().prepareStatement(
                            "DELETE FROM outbox WHERE chat_id = ? AND topic = ?")) {
                        del.setLong(1, chatId);
                        del.setString(2, topic);
                        del.executeUpdate();
                    }
                }
                try (PreparedStatement ps = db.connection().prepareStatement(
                        "INSERT INTO outbox (chat_id, text, created_at, topic) VALUES (?, ?, ?, ?)")) {
                    ps.setLong(1, chatId);
                    ps.setString(2, text);
                    ps.setLong(3, createdAt);
                    ps.setString(4, topic);
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                log.warn("Queueing a message failed: {}", e.getMessage());
            }
        }
    }

    public List<Item> pending(int limit) {
        List<Item> items = new ArrayList<>();
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT id, chat_id, text, created_at, attempts FROM outbox ORDER BY id LIMIT ?")) {
                ps.setInt(1, limit);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) items.add(new Item(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getInt(5)));
                }
            } catch (SQLException e) {
                log.warn("Reading the outbox failed: {}", e.getMessage());
            }
        }
        return items;
    }

    public void delete(long id) { exec("DELETE FROM outbox WHERE id = ?", id); }

    public void failedAttempt(long id) { exec("UPDATE outbox SET attempts = attempts + 1 WHERE id = ?", id); }

    /** Drops messages queued before the given time; returns how many. */
    public int purgeBefore(long time) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("DELETE FROM outbox WHERE created_at < ?")) {
                ps.setLong(1, time);
                return ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Purging the outbox failed: {}", e.getMessage());
                return 0;
            }
        }
    }

    public int count() {
        synchronized (db.lock()) {
            try (var st = db.connection().createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM outbox")) {
                return rs.next() ? rs.getInt(1) : 0;
            } catch (SQLException e) {
                return 0;
            }
        }
    }

    private void exec(String sql, long id) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(sql)) {
                ps.setLong(1, id);
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Updating the outbox failed: {}", e.getMessage());
            }
        }
    }
}
