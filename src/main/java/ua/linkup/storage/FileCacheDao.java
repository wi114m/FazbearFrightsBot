package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Telegram file_id of files the bot already sent, keyed by source (URL or YouTube video id).
 * Filled from now on; re-sending from the cache comes with Priority 2.
 */
public class FileCacheDao {

    private static final Logger log = LoggerFactory.getLogger(FileCacheDao.class);

    /** A cached file and how Telegram should show it again (video, audio or document). */
    public record CachedFile(String fileId, String kind) {}

    private final Database db;

    public FileCacheDao(Database db) { this.db = db; }

    public void put(String key, String fileId, String kind) {
        if (key == null || fileId == null) return;
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("""
                    INSERT INTO file_cache (cache_key, file_id, kind, created_at) VALUES (?, ?, ?, ?)
                    ON CONFLICT(cache_key) DO UPDATE SET
                        file_id = excluded.file_id, kind = excluded.kind, created_at = excluded.created_at""")) {
                ps.setString(1, key);
                ps.setString(2, fileId);
                ps.setString(3, kind);
                ps.setLong(4, System.currentTimeMillis());
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Caching file_id failed: {}", e.getMessage());
            }
        }
    }

    /** The cached file for key (and counts the hit), or null. */
    public CachedFile get(String key) {
        if (key == null) return null;
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT file_id, kind FROM file_cache WHERE cache_key = ?")) {
                ps.setString(1, key);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    CachedFile found = new CachedFile(rs.getString(1), rs.getString(2));
                    try (PreparedStatement hit = db.connection().prepareStatement(
                            "UPDATE file_cache SET hits = hits + 1 WHERE cache_key = ?")) {
                        hit.setString(1, key);
                        hit.executeUpdate();
                    }
                    return found;
                }
            } catch (SQLException e) {
                log.warn("Reading file cache failed: {}", e.getMessage());
                return null;
            }
        }
    }

    public void remove(String key) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("DELETE FROM file_cache WHERE cache_key = ?")) {
                ps.setString(1, key);
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Removing cached file failed: {}", e.getMessage());
            }
        }
    }
}
