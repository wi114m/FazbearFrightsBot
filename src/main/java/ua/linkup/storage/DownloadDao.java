package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;

/** One row per finished download (ok or failed), for /stats later. */
public class DownloadDao {

    private static final Logger log = LoggerFactory.getLogger(DownloadDao.class);

    private final Database db;

    public DownloadDao(Database db) { this.db = db; }

    /** Records a download. bytes may be null when nothing was produced. Never throws. */
    public void record(Long userId, long chatId, String source, String url, boolean ok, Long bytes, long durationMs) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("""
                    INSERT INTO downloads (user_id, chat_id, source, url, ok, bytes, duration_ms, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")) {
                if (userId == null) ps.setNull(1, Types.INTEGER); else ps.setLong(1, userId);
                ps.setLong(2, chatId);
                ps.setString(3, source);
                ps.setString(4, url);
                ps.setInt(5, ok ? 1 : 0);
                if (bytes == null) ps.setNull(6, Types.INTEGER); else ps.setLong(6, bytes);
                ps.setLong(7, durationMs);
                ps.setLong(8, System.currentTimeMillis());
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Recording download failed: {}", e.getMessage());
            }
        }
    }

    /** Successful downloads per source since the given time, most used first. */
    public Map<String, Integer> countBySource(long sinceMillis) {
        Map<String, Integer> result = new LinkedHashMap<>();
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("""
                    SELECT source, COUNT(*) FROM downloads
                    WHERE ok = 1 AND created_at >= ?
                    GROUP BY source ORDER BY COUNT(*) DESC""")) {
                ps.setLong(1, sinceMillis);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) result.put(rs.getString(1), rs.getInt(2));
                }
            } catch (SQLException e) {
                log.warn("Reading download stats failed: {}", e.getMessage());
            }
        }
        return result;
    }
}
