package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/** Power outages / bot downtime, and small key-value bot state (heartbeat, clean stop). */
public class PowerDao {

    private static final Logger log = LoggerFactory.getLogger(PowerDao.class);

    public static final String SOURCE_BATTERY = "battery";
    public static final String SOURCE_DOWNTIME = "downtime";
    public static final String SOURCE_RESTART = "restart";

    /** endedAt is null while the outage is still going on. */
    public record Outage(long id, long startedAt, Long endedAt, String source) {
        public long endOr(long now) { return endedAt != null ? endedAt : now; }
        /** Battery and unexplained downtime count as no power; a clean restart does not. */
        public boolean isPowerCut() { return !SOURCE_RESTART.equals(source); }
    }

    private final Database db;

    public PowerDao(Database db) { this.db = db; }

    public void open(long startedAt, String source) {
        insert(startedAt, null, source);
    }

    public void insert(long startedAt, Long endedAt, String source) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "INSERT INTO power_outages (started_at, ended_at, source) VALUES (?, ?, ?)")) {
                ps.setLong(1, startedAt);
                if (endedAt == null) ps.setNull(2, Types.INTEGER); else ps.setLong(2, endedAt);
                ps.setString(3, source);
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Saving outage failed: {}", e.getMessage());
            }
        }
    }

    /** Ends every open outage at endedAt. */
    public void closeOpen(long endedAt) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "UPDATE power_outages SET ended_at = MAX(started_at, ?) WHERE ended_at IS NULL")) {
                ps.setLong(1, endedAt);
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Closing outage failed: {}", e.getMessage());
            }
        }
    }

    public Outage findOpen() {
        return one("SELECT id, started_at, ended_at, source FROM power_outages WHERE ended_at IS NULL "
                + "ORDER BY started_at DESC LIMIT 1", null);
    }

    /** The latest outage that started at or before the given time (it may have ended since). */
    public Outage latestStartedBefore(long time) {
        return one("SELECT id, started_at, ended_at, source FROM power_outages WHERE started_at <= ? "
                + "ORDER BY started_at DESC LIMIT 1", time);
    }

    /** Outages overlapping [from, to), oldest first. */
    public List<Outage> overlapping(long from, long to) {
        List<Outage> result = new ArrayList<>();
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT id, started_at, ended_at, source FROM power_outages "
                            + "WHERE started_at < ? AND (ended_at IS NULL OR ended_at > ?) ORDER BY started_at")) {
                ps.setLong(1, to);
                ps.setLong(2, from);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) result.add(map(rs));
                }
            } catch (SQLException e) {
                log.warn("Reading outages failed: {}", e.getMessage());
            }
        }
        return result;
    }

    public Long getLong(String key) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("SELECT value FROM bot_state WHERE key = ?")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Long.valueOf(rs.getString(1)) : null;
                }
            } catch (SQLException | NumberFormatException e) {
                log.warn("Reading state {} failed: {}", key, e.getMessage());
                return null;
            }
        }
    }

    public void setLong(String key, long value) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "INSERT INTO bot_state (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
                ps.setString(1, key);
                ps.setString(2, Long.toString(value));
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Saving state {} failed: {}", key, e.getMessage());
            }
        }
    }

    public void remove(String key) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement("DELETE FROM bot_state WHERE key = ?")) {
                ps.setString(1, key);
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("Removing state {} failed: {}", key, e.getMessage());
            }
        }
    }

    private Outage one(String sql, Long param) {
        synchronized (db.lock()) {
            try (PreparedStatement ps = db.connection().prepareStatement(sql)) {
                if (param != null) ps.setLong(1, param);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? map(rs) : null;
                }
            } catch (SQLException e) {
                log.warn("Reading outage failed: {}", e.getMessage());
                return null;
            }
        }
    }

    private static Outage map(ResultSet rs) throws SQLException {
        long ended = rs.getLong(3);
        return new Outage(rs.getLong(1), rs.getLong(2), rs.wasNull() ? null : ended, rs.getString(4));
    }
}
