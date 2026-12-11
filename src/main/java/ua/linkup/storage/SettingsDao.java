package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/** What a user chose in /settings; a null field means "the default". */
public class SettingsDao {

    private static final Logger log = LoggerFactory.getLogger(SettingsDao.class);

    public record Prefs(String lang, Integer quality, String audioFormat) {
        public static final Prefs DEFAULT = new Prefs(null, null, null);
    }

    private final Database db;

    public SettingsDao(Database db) { this.db = db; }

    public Prefs get(long userId) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT lang, quality, audio_format FROM user_settings WHERE user_id = ?")) {
                ps.setLong(1, userId);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return Prefs.DEFAULT;
                    int q = rs.getInt(2);
                    Integer quality = rs.wasNull() ? null : q;
                    return new Prefs(rs.getString(1), quality, rs.getString(3));
                }
            } catch (SQLException e) {
                log.warn("Reading settings of {} failed: {}", userId, e.getMessage());
                return Prefs.DEFAULT;
            }
        }
    }

    public void put(long userId, Prefs prefs) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("""
                    INSERT INTO user_settings (user_id, lang, quality, audio_format) VALUES (?, ?, ?, ?)
                    ON CONFLICT(user_id) DO UPDATE SET
                        lang = excluded.lang, quality = excluded.quality, audio_format = excluded.audio_format""")) {
                ps.setLong(1, userId);
                ps.setString(2, prefs.lang());
                if (prefs.quality() != null) ps.setInt(3, prefs.quality()); else ps.setNull(3, java.sql.Types.INTEGER);
                ps.setString(4, prefs.audioFormat());
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Saving settings of {} failed: {}", userId, e.getMessage());
            }
        }
    }
}
