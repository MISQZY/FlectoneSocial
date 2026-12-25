package org.misqzy.flectonesocial.common.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.misqzy.flectonesocial.common.log.PluginLog;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Shared MySQL/MariaDB pooled JDBC storage with allowlisted JDBC parameters and
 * distributed advisory-lock DDL initialization (matching FlectoneGrowth).
 */
public abstract class AbstractRemoteSqlStorage extends BaseSqlStorage {

    private static final int INIT_LOCK_TIMEOUT_SECONDS = 30;
    private static final String TABLE_SUFFIX = ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";

    private static final Pattern SAFE_HOST_PATTERN = Pattern.compile(
            "^(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*|\\[[0-9A-Fa-f:.]+\\])$");

    private static final Set<String> ALLOWED_JDBC_PARAMS = Set.of(
            "usessl", "sslmode", "requiressl", "verifyservercertificate", "allowpublickeyretrieval",
            "enabledtlsprotocols", "tlsversions", "characterencoding", "useunicode", "connectioncollation",
            "servertimezone", "timezone", "connecttimeout", "sockettimeout", "tcpkeepalive", "tcpnodelay",
            "rewritebatchedstatements", "cacheprepstmts", "prepstmtcachesize", "prepstmtcachesqllimit",
            "useserverprepstmts", "autoreconnect", "tinyint1isbit"
    );

    protected final SqlConnectionSettings settings;

    protected AbstractRemoteSqlStorage(Logger logger, SqlConnectionSettings settings, String pluginVersion,
                                       JdbcDriverProvider driverProvider) {
        super(logger, pluginVersion, settings.tablePrefix(), driverProvider);
        this.settings = settings;
    }

    protected abstract String schemePrefix();

    protected abstract String defaultParams();

    protected String buildJdbcUrl() {
        String host = settings.host();
        if (host.isEmpty() || !SAFE_HOST_PATTERN.matcher(host).matches()) {
            throw new IllegalArgumentException("Invalid database host: '" + host + "'");
        }
        String database = settings.database();
        if (database.isEmpty() || containsAny(database, '/', '?', '&', '#', '%', ';', ' ', '\t', '\r', '\n')) {
            throw new IllegalArgumentException("Invalid database name: '" + database + "'");
        }
        int port = settings.port();
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid database port: " + port);
        }
        String rawParams = settings.params();
        while (rawParams.startsWith("?")) rawParams = rawParams.substring(1);
        String params = validateParams(rawParams.isEmpty() ? defaultParams() : rawParams);
        return schemePrefix() + host + ":" + port + "/" + database + "?" + params;
    }

    private static String validateParams(String params) {
        if (containsAny(params, '\r', '\n', '#', ';')) {
            throw new IllegalArgumentException("Disallowed control character in database params");
        }
        for (String pair : params.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String rawKey = (eq < 0 ? pair : pair.substring(0, eq)).trim();
            if (rawKey.isEmpty() || rawKey.indexOf('%') >= 0) {
                throw new IllegalArgumentException("Invalid JDBC parameter key: '" + rawKey + "'");
            }
            String decoded = URLDecoder.decode(rawKey, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_JDBC_PARAMS.contains(decoded)) {
                throw new IllegalArgumentException("Disallowed JDBC parameter: '" + decoded + "'");
            }
        }
        return params;
    }

    private static boolean containsAny(String s, char... forbidden) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            for (char f : forbidden) {
                if (c == f) return true;
            }
        }
        return false;
    }

    @Override
    public boolean initialize() {
        try {
            Driver driver = driverProvider.load(type());
            String jdbcUrl = buildJdbcUrl();
            Properties props = new Properties();
            props.setProperty("user", settings.username());
            props.setProperty("password", settings.password());
            props.setProperty("cachePrepStmts", "true");
            props.setProperty("prepStmtCacheSize", "250");
            props.setProperty("prepStmtCacheSqlLimit", "2048");
            props.setProperty("useServerPrepStmts", "true");

            HikariConfig cfg = new HikariConfig();
            cfg.setDataSource(new DriverBackedDataSource(driver, jdbcUrl, props));
            int maxPool = Math.max(1, settings.maxPoolSize());
            int minIdle = Math.max(0, Math.min(settings.minIdle(), maxPool));
            cfg.setMaximumPoolSize(maxPool);
            cfg.setMinimumIdle(minIdle);
            cfg.setConnectionTimeout(Math.max(250L, settings.connectionTimeoutMs()));
            cfg.setIdleTimeout(Math.max(0L, settings.idleTimeoutMs()));
            long maxLifetime = settings.maxLifetimeMs();
            cfg.setMaxLifetime(maxLifetime > 0L ? Math.max(30_000L, maxLifetime) : 0L);
            cfg.setLeakDetectionThreshold(60_000L);
            cfg.setPoolName("FlectoneSocial-" + type());

            this.dataSource = new HikariDataSource(cfg);
            runLockedInitialization();
            if (!testConnection()) {
                closeAndClear();
                return false;
            }
            return true;
        } catch (Exception | LinkageError e) {
            closeAndClear();
            PluginLog.error(logger, type() + " initialization", e);
            return false;
        }
    }

    private void runLockedInitialization() throws SQLException {
        String lockName = "fs_init_" + settings.database() + "_" + tables.prefix();
        if (lockName.length() > 64) lockName = lockName.substring(0, 64);

        try (Connection conn = openConnection()) {
            boolean locked;
            try (PreparedStatement stmt = conn.prepareStatement("SELECT GET_LOCK(?, ?)")) {
                stmt.setString(1, lockName);
                stmt.setInt(2, INIT_LOCK_TIMEOUT_SECONDS);
                try (ResultSet rs = stmt.executeQuery()) {
                    locked = rs.next() && rs.getInt(1) == 1;
                }
            }
            if (!locked) {
                throw new SQLException("Timed out acquiring schema init lock '" + lockName + "'");
            }
            try {
                initializeSchema(conn);
            } finally {
                try (PreparedStatement stmt = conn.prepareStatement("SELECT RELEASE_LOCK(?)")) {
                    stmt.setString(1, lockName);
                    stmt.executeQuery().close();
                } catch (SQLException ignored) {
                    // Best-effort unlock
                }
            }
        }
    }

    @Override
    protected void ensureColumnIfMissing(Connection conn, String tableName, String columnName, String columnDefinition)
            throws SQLException {
        String checkSql = "SELECT 1 FROM information_schema.columns " +
                "WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ? LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(checkSql)) {
            stmt.setString(1, tableName);
            stmt.setString(2, columnName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) return;
            }
        }
        executeUpdate(conn, "ALTER TABLE " + tableName + " ADD COLUMN " + columnName + " " + columnDefinition);
    }

    @Override
    protected void createIndexIfMissing(Connection conn, String tableName, String indexName, String columns)
            throws SQLException {
        String checkSql = "SELECT 1 FROM information_schema.statistics " +
                "WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ? LIMIT 1";
        try (PreparedStatement stmt = conn.prepareStatement(checkSql)) {
            stmt.setString(1, tableName);
            stmt.setString(2, indexName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) return;
            }
        }
        executeUpdate(conn, "CREATE INDEX " + indexName + " ON " + tableName + " (" + columns + ")");
    }

    @Override
    protected String tableSuffix() {
        return TABLE_SUFFIX;
    }

    @Override
    protected String upsertSchemaVersionSql() {
        return "INSERT INTO " + tables.schemaVersion() + " (id, version, plugin_version) VALUES (1, ?, ?) " +
                "ON DUPLICATE KEY UPDATE version = VALUES(version), plugin_version = VALUES(plugin_version)";
    }

    @Override
    protected String upsertSettingsSql() {
        return "INSERT INTO " + tables.settings() +
                " (uuid, last_name, last_name_lower, friend_requests, friend_notify, party_invites, auto_join_voice, chat_mode, active_channel) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                "last_name = VALUES(last_name), last_name_lower = VALUES(last_name_lower), " +
                "friend_requests = VALUES(friend_requests), friend_notify = VALUES(friend_notify), " +
                "party_invites = VALUES(party_invites), auto_join_voice = VALUES(auto_join_voice), " +
                "chat_mode = VALUES(chat_mode), active_channel = VALUES(active_channel)";
    }

    @Override
    protected String upsertFriendRequestSql() {
        return "INSERT INTO " + tables.friendRequests() +
                " (sender_uuid, sender_name, target_uuid, target_name, created_at, expires_at) " +
                "VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                "sender_name = VALUES(sender_name), target_name = VALUES(target_name), " +
                "created_at = VALUES(created_at), expires_at = VALUES(expires_at)";
    }

    @Override
    protected String upsertChannelMemberSql() {
        return "INSERT INTO " + tables.channelMembers() +
                " (channel_id, player_uuid, player_name, role, muted, joined_at) " +
                "VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                "player_name = VALUES(player_name), role = VALUES(role), muted = VALUES(muted)";
    }

    @Override
    protected String insertFriendshipIgnoreSql() {
        return "INSERT IGNORE INTO " + tables.friends() + " (player_a, player_b, created_at) VALUES (?, ?, ?)";
    }

    @Override
    protected String upsertPartySql() {
        return "INSERT INTO " + tables.parties() +
                " (id, name, leader_uuid, is_open, created_at) " +
                "VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                "name = VALUES(name), leader_uuid = VALUES(leader_uuid), is_open = VALUES(is_open)";
    }

    @Override
    protected String upsertPartyMemberSql() {
        return "INSERT INTO " + tables.partyMembers() +
                " (party_id, player_uuid, player_name, role, joined_at) " +
                "VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                "player_name = VALUES(player_name), role = VALUES(role)";
    }
}
