package ua.linkup.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * SQLite at DB_PATH (default data/bot.db). One connection shared by all DAOs;
 * callers synchronize on {@link #lock()}, which is plenty for a bot of this size.
 * WAL mode keeps the file consistent if the power goes out mid-write.
 */
public class Database implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(Database.class);

    /** Bump and add a step in {@link #migrate()} when the schema changes. */
    private static final int SCHEMA_VERSION = 6;

    private final Connection connection;

    public Database(String path) throws SQLException {
        File file = new File(path);
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.getPath());
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=NORMAL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
        migrate();
        log.info("Database ready: {}", file.getAbsolutePath());
    }

    Connection connection() { return connection; }

    Object lock() { return connection; }

    private void migrate() throws SQLException {
        synchronized (lock()) {
            try (Statement st = connection.createStatement()) {
                int version;
                try (var rs = st.executeQuery("PRAGMA user_version")) {
                    version = rs.next() ? rs.getInt(1) : 0;
                }
                if (version < 1) {
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS users (
                                id          INTEGER PRIMARY KEY,
                                username    TEXT,
                                first_name  TEXT,
                                lang        TEXT,
                                first_seen  INTEGER NOT NULL,
                                last_seen   INTEGER NOT NULL,
                                banned      INTEGER NOT NULL DEFAULT 0
                            )""");
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS downloads (
                                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                                user_id     INTEGER,
                                chat_id     INTEGER NOT NULL,
                                source      TEXT NOT NULL,
                                url         TEXT,
                                ok          INTEGER NOT NULL,
                                bytes       INTEGER,
                                duration_ms INTEGER,
                                created_at  INTEGER NOT NULL
                            )""");
                    st.execute("CREATE INDEX IF NOT EXISTS downloads_created ON downloads(created_at)");
                    st.execute("CREATE INDEX IF NOT EXISTS downloads_user ON downloads(user_id)");
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS file_cache (
                                cache_key   TEXT PRIMARY KEY,
                                file_id     TEXT NOT NULL,
                                kind        TEXT NOT NULL,
                                created_at  INTEGER NOT NULL,
                                hits        INTEGER NOT NULL DEFAULT 0
                            )""");
                }
                if (version < 2) {
                    // source: battery (seen on battery), downtime (bot was off, no clean stop), restart (clean stop)
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS power_outages (
                                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                                started_at  INTEGER NOT NULL,
                                ended_at    INTEGER,
                                source      TEXT NOT NULL
                            )""");
                    st.execute("CREATE INDEX IF NOT EXISTS power_outages_started ON power_outages(started_at)");
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS bot_state (
                                key         TEXT PRIMARY KEY,
                                value       TEXT NOT NULL
                            )""");
                }
                if (version < 3) {
                    // 1 = the user blocked the bot (403 on a broadcast); cleared when they write again
                    st.execute("ALTER TABLE users ADD COLUMN blocked INTEGER NOT NULL DEFAULT 0");
                }
                if (version < 4) {
                    // Messages to admins waiting for the internet (power alerts survive outages)
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS outbox (
                                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                                chat_id     INTEGER NOT NULL,
                                text        TEXT NOT NULL,
                                created_at  INTEGER NOT NULL,
                                attempts    INTEGER NOT NULL DEFAULT 0
                            )""");
                }
                if (version < 5) {
                    // /settings; NULL = default (language of the Telegram app, 720p, mp3)
                    st.execute("""
                            CREATE TABLE IF NOT EXISTS user_settings (
                                user_id      INTEGER PRIMARY KEY,
                                lang         TEXT,
                                quality      INTEGER,
                                audio_format TEXT
                            )""");
                }
                if (version < 6) {
                    // A newer queued message with the same topic replaces the older one (battery level)
                    st.execute("ALTER TABLE outbox ADD COLUMN topic TEXT");
                }
                if (version < SCHEMA_VERSION) {
                    st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                    log.info("Database schema migrated {} -> {}", version, SCHEMA_VERSION);
                }
            }
        }
    }

    @Override
    public void close() {
        synchronized (lock()) {
            try {
                connection.close();
                log.info("Database closed");
            } catch (SQLException e) {
                log.warn("Closing database failed: {}", e.getMessage());
            }
        }
    }
}
