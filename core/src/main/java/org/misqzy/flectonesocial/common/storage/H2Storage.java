package org.misqzy.flectonesocial.common.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.misqzy.flectonesocial.common.log.PluginLog;

import java.io.File;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Embedded H2 SQL storage (default zero-setup backend).
 */
public final class H2Storage extends BaseSqlStorage {

    private final File databaseFile;

    public H2Storage(Logger logger, File dataFolder, String fileName, String tablePrefix,
                     String pluginVersion, JdbcDriverProvider driverProvider) {
        super(logger, pluginVersion, tablePrefix, driverProvider);
        String safeName = (fileName == null || fileName.isBlank()) ? "flectonesocial" : fileName.trim();
        this.databaseFile = new File(dataFolder, safeName);
    }

    @Override
    public StorageType type() {
        return StorageType.H2;
    }

    @Override
    public boolean initialize() {
        try {
            File parent = databaseFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                logger.warning("Could not create data directory: " + parent.getAbsolutePath());
            }
            Driver driver = driverProvider.load(StorageType.H2);
            String jdbcUrl = "jdbc:h2:file:" + databaseFile.getAbsolutePath().replace('\\', '/')
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE";

            HikariConfig cfg = new HikariConfig();
            cfg.setDataSource(new DriverBackedDataSource(driver, jdbcUrl, new Properties()));
            cfg.setMaximumPoolSize(4);
            cfg.setMinimumIdle(1);
            cfg.setConnectionTimeout(10_000L);
            cfg.setPoolName("FlectoneSocial-H2");

            this.dataSource = new HikariDataSource(cfg);
            try (Connection conn = openConnection()) {
                initializeSchema(conn);
            }
            return testConnection();
        } catch (Exception | LinkageError e) {
            closeAndClear();
            PluginLog.error(logger, "H2 initialization", e);
            return false;
        }
    }

    @Override
    protected void createIndexIfMissing(Connection conn, String tableName, String indexName, String columns)
            throws SQLException {
        executeUpdate(conn, "CREATE INDEX IF NOT EXISTS " + indexName + " ON " + tableName + " (" + columns + ")");
    }

    @Override
    protected String tableSuffix() {
        return ")";
    }

    @Override
    protected String upsertSchemaVersionSql() {
        return "MERGE INTO " + tables.schemaVersion() + " (id, version, plugin_version) KEY(id) VALUES (1, ?, ?)";
    }

    @Override
    protected String upsertSettingsSql() {
        return "MERGE INTO " + tables.settings() +
                " (uuid, last_name, friend_requests, friend_notify, party_invites, chat_mode, active_channel) " +
                "KEY(uuid) VALUES (?, ?, ?, ?, ?, ?, ?)";
    }

    @Override
    protected String upsertFriendRequestSql() {
        return "MERGE INTO " + tables.friendRequests() +
                " (sender_uuid, sender_name, target_uuid, target_name, created_at, expires_at) " +
                "KEY(sender_uuid, target_uuid) VALUES (?, ?, ?, ?, ?, ?)";
    }

    @Override
    protected String upsertChannelSql() {
        return "MERGE INTO " + tables.channels() +
                " (id, name, name_lower, tag, owner_uuid, password_hash, is_public, created_at) " +
                "KEY(id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
    }

    @Override
    protected String upsertChannelMemberSql() {
        return "MERGE INTO " + tables.channelMembers() +
                " (channel_id, player_uuid, player_name, role, muted, joined_at) " +
                "KEY(channel_id, player_uuid) VALUES (?, ?, ?, ?, ?, ?)";
    }

    @Override
    protected String insertFriendshipIgnoreSql() {
        return "INSERT IGNORE INTO " + tables.friends() + " (player_a, player_b, created_at) VALUES (?, ?, ?)";
    }

    @Override
    protected String upsertPartySql() {
        return "MERGE INTO " + tables.parties() +
                " (id, name, leader_uuid, is_open, created_at) " +
                "KEY(id) VALUES (?, ?, ?, ?, ?)";
    }

    @Override
    protected String upsertPartyMemberSql() {
        return "MERGE INTO " + tables.partyMembers() +
                " (party_id, player_uuid, player_name, role, joined_at) " +
                "KEY(party_id, player_uuid) VALUES (?, ?, ?, ?, ?)";
    }
}
