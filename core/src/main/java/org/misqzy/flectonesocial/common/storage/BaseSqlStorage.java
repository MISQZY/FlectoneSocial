package org.misqzy.flectonesocial.common.storage;

import com.zaxxer.hikari.HikariDataSource;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.log.PluginLog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Shared SQL/JDBC implementation across H2, MySQL, and MariaDB.
 */
public abstract class BaseSqlStorage implements Storage {

    protected static final int SCHEMA_VERSION = 4;
    private static final int NAME_LOOKUP_BATCH_SIZE = 200;

    @FunctionalInterface
    protected interface SqlTransaction {
        boolean run(Connection conn) throws SQLException;
    }

    protected final Logger logger;
    protected final String pluginVersion;
    protected final TableNames tables;
    protected final JdbcDriverProvider driverProvider;
    protected volatile HikariDataSource dataSource;

    protected BaseSqlStorage(Logger logger, String pluginVersion, String tablePrefix, JdbcDriverProvider driverProvider) {
        this.logger = logger;
        this.pluginVersion = pluginVersion;
        this.tables = new TableNames(tablePrefix);
        this.driverProvider = driverProvider == null ? JdbcDriverProvider.CLASSPATH : driverProvider;
    }

    protected abstract String tableSuffix();

    protected abstract String upsertSchemaVersionSql();

    protected abstract String upsertSettingsSql();

    protected abstract String upsertFriendRequestSql();

    protected abstract String upsertChannelMemberSql();

    protected abstract String insertFriendshipIgnoreSql();

    protected abstract String upsertPartySql();

    protected abstract String upsertPartyMemberSql();

    protected Connection openConnection() throws SQLException {
        HikariDataSource ds = this.dataSource;
        if (ds == null || ds.isClosed()) {
            throw new SQLException("Storage datasource is closed");
        }
        return ds.getConnection();
    }

    protected void initializeSchema(Connection conn) throws SQLException {
        String suffix = tableSuffix();

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.schemaVersion() + " (" +
                "id INT PRIMARY KEY, " +
                "version INT NOT NULL, " +
                "plugin_version VARCHAR(32) NOT NULL" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.settings() + " (" +
                "uuid VARCHAR(36) PRIMARY KEY, " +
                "last_name VARCHAR(32) NOT NULL, " +
                "last_name_lower VARCHAR(32) NOT NULL DEFAULT '', " +
                "friend_requests BOOLEAN NOT NULL DEFAULT TRUE, " +
                "friend_notify BOOLEAN NOT NULL DEFAULT TRUE, " +
                "party_invites BOOLEAN NOT NULL DEFAULT TRUE, " +
                "auto_join_voice BOOLEAN, " +
                "chat_mode VARCHAR(16) NOT NULL DEFAULT 'DEFAULT', " +
                "active_channel VARCHAR(64)" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.friends() + " (" +
                "player_a VARCHAR(36) NOT NULL, " +
                "player_b VARCHAR(36) NOT NULL, " +
                "created_at BIGINT NOT NULL, " +
                "PRIMARY KEY (player_a, player_b)" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.friendRequests() + " (" +
                "sender_uuid VARCHAR(36) NOT NULL, " +
                "sender_name VARCHAR(32) NOT NULL, " +
                "target_uuid VARCHAR(36) NOT NULL, " +
                "target_name VARCHAR(32) NOT NULL, " +
                "created_at BIGINT NOT NULL, " +
                "expires_at BIGINT NOT NULL, " +
                "PRIMARY KEY (sender_uuid, target_uuid)" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.channels() + " (" +
                "id VARCHAR(36) PRIMARY KEY, " +
                "name VARCHAR(64) NOT NULL, " +
                "name_lower VARCHAR(64) NOT NULL UNIQUE, " +
                "tag VARCHAR(32) NOT NULL, " +
                "owner_uuid VARCHAR(36) NOT NULL, " +
                "password_hash VARCHAR(255), " +
                "is_public BOOLEAN NOT NULL DEFAULT TRUE, " +
                "created_at BIGINT NOT NULL" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.channelMembers() + " (" +
                "channel_id VARCHAR(36) NOT NULL, " +
                "player_uuid VARCHAR(36) NOT NULL, " +
                "player_name VARCHAR(32) NOT NULL, " +
                "role VARCHAR(16) NOT NULL DEFAULT 'MEMBER', " +
                "muted BOOLEAN NOT NULL DEFAULT FALSE, " +
                "joined_at BIGINT NOT NULL, " +
                "PRIMARY KEY (channel_id, player_uuid)" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.parties() + " (" +
                "id VARCHAR(36) PRIMARY KEY, " +
                "name VARCHAR(64) NOT NULL, " +
                "leader_uuid VARCHAR(36) NOT NULL, " +
                "is_open BOOLEAN NOT NULL DEFAULT FALSE, " +
                "created_at BIGINT NOT NULL" +
                suffix);

        executeUpdate(conn, "CREATE TABLE IF NOT EXISTS " + tables.partyMembers() + " (" +
                "party_id VARCHAR(36) NOT NULL, " +
                "player_uuid VARCHAR(36) NOT NULL, " +
                "player_name VARCHAR(32) NOT NULL, " +
                "role VARCHAR(16) NOT NULL DEFAULT 'MEMBER', " +
                "joined_at BIGINT NOT NULL, " +
                "PRIMARY KEY (party_id, player_uuid)" +
                suffix);

        int existingVersion = 0;
        try (PreparedStatement stmt = conn.prepareStatement(
                "SELECT version FROM " + tables.schemaVersion() + " WHERE id = 1");
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                existingVersion = rs.getInt(1);
                if (existingVersion > SCHEMA_VERSION) {
                    logger.warning("Database schema version (" + existingVersion
                            + ") is newer than supported (" + SCHEMA_VERSION
                            + "); continuing with best-effort compatibility.");
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "reading schema_version", e);
        }

        ensureColumnIfMissing(conn, tables.settings(), "last_name_lower", "VARCHAR(32) NOT NULL DEFAULT ''");
        ensureColumnIfMissing(conn, tables.settings(), "auto_join_voice", "BOOLEAN");
        if (existingVersion > 0 && existingVersion < 3) {
            executeUpdate(conn, "UPDATE " + tables.settings() + " SET last_name_lower = LOWER(last_name) WHERE last_name_lower = ''");
        }

        ensureSecondaryIndexes(conn);

        if (existingVersion < SCHEMA_VERSION) {
            try (PreparedStatement stmt = conn.prepareStatement(upsertSchemaVersionSql())) {
                stmt.setInt(1, SCHEMA_VERSION);
                stmt.setString(2, pluginVersion);
                stmt.executeUpdate();
            }
        }
    }

    /**
     * Ensures secondary indexes exist for frequent lookups (player_b friendships,
     * incoming/expiring friend requests, case-insensitive username lookup, and active channel).
     */
    protected void ensureSecondaryIndexes(Connection conn) throws SQLException {
        createIndexIfMissing(conn, tables.friends(), tables.prefix() + "idx_friends_player_b", "player_b");
        createIndexIfMissing(conn, tables.friendRequests(), tables.prefix() + "idx_fr_target_expires", "target_uuid, expires_at");
        createIndexIfMissing(conn, tables.friendRequests(), tables.prefix() + "idx_fr_expires", "expires_at");
        createIndexIfMissing(conn, tables.settings(), tables.prefix() + "idx_settings_last_name", "last_name");
        createIndexIfMissing(conn, tables.settings(), tables.prefix() + "idx_settings_last_name_lower", "last_name_lower");
        createIndexIfMissing(conn, tables.settings(), tables.prefix() + "idx_settings_active_channel", "active_channel");
        createIndexIfMissing(conn, tables.partyMembers(), tables.prefix() + "idx_party_members_player", "player_uuid");
    }

    protected abstract void ensureColumnIfMissing(Connection conn, String tableName, String columnName, String columnDefinition)
            throws SQLException;

    protected abstract void createIndexIfMissing(Connection conn, String tableName, String indexName, String columns)
            throws SQLException;

    protected boolean inTransaction(String context, SqlTransaction work) {
        try (Connection conn = openConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            boolean committed = false;
            Throwable primaryFailure = null;
            try {
                boolean result = work.run(conn);
                conn.commit();
                committed = true;
                return result;
            } catch (Throwable t) {
                primaryFailure = t;
                throw t;
            } finally {
                if (!committed) {
                    try {
                        conn.rollback();
                    } catch (SQLException rollbackEx) {
                        if (primaryFailure != null) {
                            primaryFailure.addSuppressed(rollbackEx);
                        } else {
                            PluginLog.warn(logger, context + " rollback", rollbackEx);
                        }
                    }
                }
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException acEx) {
                    if (primaryFailure != null) {
                        primaryFailure.addSuppressed(acEx);
                    } else {
                        PluginLog.warn(logger, context + " restore autoCommit", acEx);
                    }
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, context, e);
            return false;
        }
    }

    protected static void executeUpdate(Connection conn, String sql) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.executeUpdate();
        }
    }

    protected void closeAndClear() {
        HikariDataSource ds = this.dataSource;
        this.dataSource = null;
        if (ds != null && !ds.isClosed()) {
            try {
                ds.close();
            } catch (RuntimeException e) {
                PluginLog.warn(logger, "closing datasource", e);
            }
        }
    }

    @Override
    public boolean testConnection() {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT 1");
             ResultSet rs = stmt.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            PluginLog.warn(logger, type() + " connection test", e);
            return false;
        }
    }

    @Override
    public void close() {
        closeAndClear();
    }

    @Override
    public Optional<SocialSettings> loadSettings(UUID playerUuid) {
        String sql = "SELECT last_name, friend_requests, friend_notify, party_invites, auto_join_voice, chat_mode, active_channel " +
                "FROM " + tables.settings() + " WHERE uuid = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, playerUuid.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                ChatMode mode;
                try {
                    mode = ChatMode.valueOf(rs.getString("chat_mode"));
                } catch (IllegalArgumentException | NullPointerException e) {
                    mode = ChatMode.DEFAULT;
                }
                Object rawAutoVoice = rs.getObject("auto_join_voice");
                Boolean autoJoinVoice = rawAutoVoice == null ? null : rs.getBoolean("auto_join_voice");
                return Optional.of(new SocialSettings(
                        playerUuid,
                        rs.getString("last_name"),
                        rs.getBoolean("friend_requests"),
                        rs.getBoolean("friend_notify"),
                        rs.getBoolean("party_invites"),
                        autoJoinVoice,
                        mode,
                        rs.getString("active_channel")
                ));
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadSettings", e);
            return Optional.empty();
        }
    }

    @Override
    public boolean saveSettings(SocialSettings settings) {
        String lastName = settings.lastKnownName() == null ? "" : settings.lastKnownName();
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(upsertSettingsSql())) {
            stmt.setString(1, settings.uuid().toString());
            stmt.setString(2, lastName);
            stmt.setString(3, lastName.toLowerCase(Locale.ROOT));
            stmt.setBoolean(4, settings.friendRequestsEnabled());
            stmt.setBoolean(5, settings.friendNotifyEnabled());
            stmt.setBoolean(6, settings.partyInvitesEnabled());
            if (settings.autoJoinVoice() == null) {
                stmt.setNull(7, Types.BOOLEAN);
            } else {
                stmt.setBoolean(7, settings.autoJoinVoice());
            }
            stmt.setString(8, settings.chatMode().name());
            stmt.setString(9, settings.activeChannelName());
            stmt.executeUpdate();
            return true;
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveSettings", e);
            return false;
        }
    }

    @Override
    public Optional<UUID> findUuidByName(String playerName) {
        if (playerName == null || playerName.isBlank()) return Optional.empty();
        String sql = "SELECT uuid FROM " + tables.settings() + " WHERE last_name_lower = ? LIMIT 1";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, playerName.trim().toLowerCase(Locale.ROOT));
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) return Optional.of(UUID.fromString(rs.getString(1)));
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "findUuidByName", e);
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> findNameByUuid(UUID playerUuid) {
        String sql = "SELECT last_name FROM " + tables.settings() + " WHERE uuid = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, playerUuid.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    String name = rs.getString(1);
                    if (name != null && !name.isBlank()) return Optional.of(name);
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "findNameByUuid", e);
        }
        return Optional.empty();
    }

    @Override
    public Map<UUID, String> findNamesByUuids(Collection<UUID> playerUuids) {
        if (playerUuids == null || playerUuids.isEmpty()) return Map.of();
        List<UUID> unique = new ArrayList<>(playerUuids.size());
        for (UUID uuid : playerUuids) {
            if (uuid != null) unique.add(uuid);
        }
        if (unique.isEmpty()) return Map.of();

        Map<UUID, String> result = new LinkedHashMap<>(unique.size());
        try (Connection conn = openConnection()) {
            for (int start = 0; start < unique.size(); start += NAME_LOOKUP_BATCH_SIZE) {
                int end = Math.min(unique.size(), start + NAME_LOOKUP_BATCH_SIZE);
                int count = end - start;
                StringBuilder sql = new StringBuilder("SELECT uuid, last_name FROM ")
                        .append(tables.settings())
                        .append(" WHERE uuid IN (");
                for (int i = 0; i < count; i++) {
                    if (i > 0) sql.append(',');
                    sql.append('?');
                }
                sql.append(')');
                try (PreparedStatement stmt = conn.prepareStatement(sql.toString())) {
                    for (int i = 0; i < count; i++) {
                        stmt.setString(i + 1, unique.get(start + i).toString());
                    }
                    try (ResultSet rs = stmt.executeQuery()) {
                        while (rs.next()) {
                            String name = rs.getString(2);
                            if (name != null && !name.isBlank()) {
                                result.put(UUID.fromString(rs.getString(1)), name);
                            }
                        }
                    }
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "findNamesByUuids", e);
        }
        return result;
    }

    @Override
    public List<Friendship> loadFriends(UUID playerUuid) {
        String sql = "SELECT player_a, player_b, created_at FROM " + tables.friends() +
                " WHERE player_a = ? OR player_b = ? ORDER BY created_at ASC";
        List<Friendship> result = new ArrayList<>();
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            String key = playerUuid.toString();
            stmt.setString(1, key);
            stmt.setString(2, key);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    result.add(new Friendship(
                            UUID.fromString(rs.getString("player_a")),
                            UUID.fromString(rs.getString("player_b")),
                            rs.getLong("created_at")
                    ));
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadFriends", e);
        }
        return result;
    }

    @Override
    public boolean saveFriendship(Friendship friendship) {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(insertFriendshipIgnoreSql())) {
            stmt.setString(1, friendship.playerA().toString());
            stmt.setString(2, friendship.playerB().toString());
            stmt.setLong(3, friendship.createdAtMillis());
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveFriendship", e);
            return false;
        }
    }

    @Override
    public boolean deleteFriendship(UUID firstUuid, UUID secondUuid) {
        Friendship canonical = Friendship.of(firstUuid, secondUuid, 0L);
        String sql = "DELETE FROM " + tables.friends() + " WHERE player_a = ? AND player_b = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, canonical.playerA().toString());
            stmt.setString(2, canonical.playerB().toString());
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            PluginLog.warn(logger, "deleteFriendship", e);
            return false;
        }
    }

    @Override
    public List<FriendRequest> loadIncomingRequests(UUID targetUuid, long nowMillis) {
        String sql = "SELECT sender_uuid, sender_name, target_uuid, target_name, created_at, expires_at " +
                "FROM " + tables.friendRequests() + " WHERE target_uuid = ? AND expires_at > ? ORDER BY created_at ASC";
        return loadRequests(sql, targetUuid, nowMillis);
    }

    @Override
    public List<FriendRequest> loadOutgoingRequests(UUID senderUuid, long nowMillis) {
        String sql = "SELECT sender_uuid, sender_name, target_uuid, target_name, created_at, expires_at " +
                "FROM " + tables.friendRequests() + " WHERE sender_uuid = ? AND expires_at > ? ORDER BY created_at ASC";
        return loadRequests(sql, senderUuid, nowMillis);
    }

    private List<FriendRequest> loadRequests(String sql, UUID uuid, long nowMillis) {
        List<FriendRequest> list = new ArrayList<>();
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, uuid.toString());
            stmt.setLong(2, nowMillis);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    list.add(new FriendRequest(
                            UUID.fromString(rs.getString("sender_uuid")),
                            rs.getString("sender_name"),
                            UUID.fromString(rs.getString("target_uuid")),
                            rs.getString("target_name"),
                            rs.getLong("created_at"),
                            rs.getLong("expires_at")
                    ));
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadFriendRequests", e);
        }
        return list;
    }

    @Override
    public boolean saveFriendRequest(FriendRequest request) {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(upsertFriendRequestSql())) {
            stmt.setString(1, request.senderUuid().toString());
            stmt.setString(2, request.senderName());
            stmt.setString(3, request.targetUuid().toString());
            stmt.setString(4, request.targetName());
            stmt.setLong(5, request.createdAtMillis());
            stmt.setLong(6, request.expiresAtMillis());
            stmt.executeUpdate();
            return true;
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveFriendRequest", e);
            return false;
        }
    }

    @Override
    public boolean deleteFriendRequest(UUID senderUuid, UUID targetUuid) {
        String sql = "DELETE FROM " + tables.friendRequests() + " WHERE sender_uuid = ? AND target_uuid = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, senderUuid.toString());
            stmt.setString(2, targetUuid.toString());
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            PluginLog.warn(logger, "deleteFriendRequest", e);
            return false;
        }
    }

    @Override
    public int purgeExpiredFriendRequests(long nowMillis) {
        String sql = "DELETE FROM " + tables.friendRequests() + " WHERE expires_at <= ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setLong(1, nowMillis);
            return stmt.executeUpdate();
        } catch (SQLException e) {
            PluginLog.warn(logger, "purgeExpiredFriendRequests", e);
            return 0;
        }
    }

    @Override
    public List<CustomChannel> loadAllChannels() {
        String channelSql = "SELECT id, name, tag, owner_uuid, password_hash, is_public, created_at FROM " + tables.channels();
        String memberSql = "SELECT channel_id, player_uuid, player_name, role, muted, joined_at FROM " + tables.channelMembers();
        Map<UUID, Map<UUID, ChannelMember>> membersByChannel = new LinkedHashMap<>();
        List<CustomChannel> result = new ArrayList<>();

        try (Connection conn = openConnection()) {
            try (PreparedStatement stmt = conn.prepareStatement(memberSql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    UUID channelId = UUID.fromString(rs.getString("channel_id"));
                    ChannelMember member = readChannelMember(rs);
                    membersByChannel.computeIfAbsent(channelId, ignored -> new LinkedHashMap<>())
                            .put(member.uuid(), member);
                }
            }
            try (PreparedStatement stmt = conn.prepareStatement(channelSql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    result.add(readChannel(rs, id, membersByChannel.getOrDefault(id, Map.of())));
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadAllChannels", e);
        }
        return result;
    }

    @Override
    public Optional<CustomChannel> loadChannelByName(String normalizedName) {
        if (normalizedName == null || normalizedName.isBlank()) return Optional.empty();
        String key = normalizedName.trim().toLowerCase(Locale.ROOT);
        String channelSql = "SELECT id, name, tag, owner_uuid, password_hash, is_public, created_at FROM " +
                tables.channels() + " WHERE name_lower = ?";
        String memberSql = "SELECT player_uuid, player_name, role, muted, joined_at FROM " +
                tables.channelMembers() + " WHERE channel_id = ?";

        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(channelSql)) {
            stmt.setString(1, key);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                UUID id = UUID.fromString(rs.getString("id"));
                Map<UUID, ChannelMember> members = new LinkedHashMap<>();
                try (PreparedStatement mStmt = conn.prepareStatement(memberSql)) {
                    mStmt.setString(1, id.toString());
                    try (ResultSet mRs = mStmt.executeQuery()) {
                        while (mRs.next()) {
                            ChannelMember member = readChannelMember(mRs);
                            members.put(member.uuid(), member);
                        }
                    }
                }
                return Optional.of(readChannel(rs, id, members));
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadChannelByName", e);
            return Optional.empty();
        }
    }

    @Override
    public boolean saveChannel(CustomChannel channel) {
        String updateSql = updateChannelByIdSql();
        String insertSql = insertChannelSql();
        return inTransaction("saveChannel", conn -> {
            int updated;
            try (PreparedStatement stmt = conn.prepareStatement(updateSql)) {
                bindChannelUpdate(stmt, channel);
                updated = stmt.executeUpdate();
            }
            if (updated == 0) {
                try (PreparedStatement stmt = conn.prepareStatement(insertSql)) {
                    bindChannelInsert(stmt, channel);
                    stmt.executeUpdate();
                }
            }
            if (!channel.members().isEmpty()) {
                try (PreparedStatement stmt = conn.prepareStatement(upsertChannelMemberSql())) {
                    for (ChannelMember member : channel.members().values()) {
                        bindChannelMemberUpsert(stmt, channel.id(), member);
                        stmt.addBatch();
                    }
                    stmt.executeBatch();
                }
            }
            return true;
        });
    }

    @Override
    public boolean saveChannelMetadata(CustomChannel channel) {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(updateChannelByIdSql())) {
            bindChannelUpdate(stmt, channel);
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveChannelMetadata", e);
            return false;
        }
    }

    @Override
    public boolean deleteChannel(UUID channelId) {
        String deleteMembers = "DELETE FROM " + tables.channelMembers() + " WHERE channel_id = ?";
        String deleteChannel = "DELETE FROM " + tables.channels() + " WHERE id = ?";
        return inTransaction("deleteChannel", conn -> {
            try (PreparedStatement m = conn.prepareStatement(deleteMembers)) {
                m.setString(1, channelId.toString());
                m.executeUpdate();
            }
            try (PreparedStatement c = conn.prepareStatement(deleteChannel)) {
                c.setString(1, channelId.toString());
                return c.executeUpdate() > 0;
            }
        });
    }

    @Override
    public boolean saveChannelMember(UUID channelId, ChannelMember member) {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(upsertChannelMemberSql())) {
            bindChannelMemberUpsert(stmt, channelId, member);
            stmt.executeUpdate();
            return true;
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveChannelMember", e);
            return false;
        }
    }

    @Override
    public boolean deleteChannelMember(UUID channelId, UUID memberUuid) {
        String sql = "DELETE FROM " + tables.channelMembers() + " WHERE channel_id = ? AND player_uuid = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, channelId.toString());
            stmt.setString(2, memberUuid.toString());
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            PluginLog.warn(logger, "deleteChannelMember", e);
            return false;
        }
    }

    @Override
    public int renameActiveChannel(String oldNormalizedName, String newChannelName) {
        if (oldNormalizedName == null || oldNormalizedName.isBlank() || newChannelName == null || newChannelName.isBlank()) {
            return 0;
        }
        String sql = "UPDATE " + tables.settings() + " SET active_channel = ? WHERE LOWER(active_channel) = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, newChannelName);
            stmt.setString(2, oldNormalizedName.toLowerCase(Locale.ROOT));
            return stmt.executeUpdate();
        } catch (SQLException e) {
            PluginLog.warn(logger, "renameActiveChannel", e);
            return 0;
        }
    }

    @Override
    public List<Party> loadAllParties() {
        Map<UUID, PartyRow> rows = new LinkedHashMap<>();
        String partySql = "SELECT id, name, leader_uuid, is_open, created_at FROM " + tables.parties();
        String memberSql = "SELECT party_id, player_uuid, player_name, role, joined_at FROM " + tables.partyMembers()
                + " ORDER BY joined_at ASC";
        try (Connection conn = openConnection()) {
            try (PreparedStatement stmt = conn.prepareStatement(partySql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString(1));
                    rows.put(id, new PartyRow(
                            id,
                            rs.getString(2),
                            UUID.fromString(rs.getString(3)),
                            rs.getBoolean(4),
                            rs.getLong(5),
                            new LinkedHashMap<>()
                    ));
                }
            }
            if (!rows.isEmpty()) {
                try (PreparedStatement stmt = conn.prepareStatement(memberSql);
                     ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        UUID partyId = UUID.fromString(rs.getString("party_id"));
                        PartyRow row = rows.get(partyId);
                        if (row == null) continue;
                        PartyMember member = readPartyMember(rs);
                        row.members.put(member.uuid(), member);
                    }
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadAllParties", e);
        }
        List<Party> result = new ArrayList<>(rows.size());
        for (PartyRow row : rows.values()) {
            if (!row.members.isEmpty()) {
                result.add(new Party(row.id, row.name, row.leaderUuid, row.open, row.createdAt, row.members));
            }
        }
        return result;
    }

    @Override
    public Optional<Party> loadPartyForPlayer(UUID playerUuid) {
        String lookupSql = "SELECT party_id FROM " + tables.partyMembers() + " WHERE player_uuid = ? LIMIT 1";
        try (Connection conn = openConnection()) {
            UUID partyId;
            try (PreparedStatement stmt = conn.prepareStatement(lookupSql)) {
                stmt.setString(1, playerUuid.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    partyId = UUID.fromString(rs.getString(1));
                }
            }
            return loadPartyById(conn, partyId);
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadPartyForPlayer", e);
            return Optional.empty();
        }
    }

    @Override
    public Optional<Party> loadPartyById(UUID partyId) {
        if (partyId == null) return Optional.empty();
        try (Connection conn = openConnection()) {
            return loadPartyById(conn, partyId);
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadPartyById", e);
            return Optional.empty();
        }
    }

    private Optional<Party> loadPartyById(Connection conn, UUID partyId) throws SQLException {
        String partySql = "SELECT id, name, leader_uuid, is_open, created_at FROM " + tables.parties() + " WHERE id = ?";
        String memberSql = "SELECT player_uuid, player_name, role, joined_at FROM " + tables.partyMembers()
                + " WHERE party_id = ? ORDER BY joined_at ASC";
        String name;
        UUID leaderUuid;
        boolean open;
        long createdAt;
        try (PreparedStatement stmt = conn.prepareStatement(partySql)) {
            stmt.setString(1, partyId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                name = rs.getString(2);
                leaderUuid = UUID.fromString(rs.getString(3));
                open = rs.getBoolean(4);
                createdAt = rs.getLong(5);
            }
        }
        Map<UUID, PartyMember> members = new LinkedHashMap<>();
        try (PreparedStatement stmt = conn.prepareStatement(memberSql)) {
            stmt.setString(1, partyId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    PartyMember member = readPartyMember(rs);
                    members.put(member.uuid(), member);
                }
            }
        }
        if (members.isEmpty()) return Optional.empty();
        return Optional.of(new Party(partyId, name, leaderUuid, open, createdAt, members));
    }

    @Override
    public boolean saveParty(Party party) {
        String clearMembers = "DELETE FROM " + tables.partyMembers() + " WHERE party_id = ?";
        String clearStalePlayerMembership = "DELETE FROM " + tables.partyMembers() + " WHERE player_uuid = ?";
        return inTransaction("saveParty", conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(upsertPartySql())) {
                bindPartyUpsert(stmt, party);
                stmt.executeUpdate();
            }
            try (PreparedStatement stmt = conn.prepareStatement(clearMembers)) {
                stmt.setString(1, party.id().toString());
                stmt.executeUpdate();
            }
            if (!party.members().isEmpty()) {
                try (PreparedStatement stmt = conn.prepareStatement(clearStalePlayerMembership)) {
                    for (UUID memberUuid : party.members().keySet()) {
                        stmt.setString(1, memberUuid.toString());
                        stmt.addBatch();
                    }
                    stmt.executeBatch();
                }
                try (PreparedStatement stmt = conn.prepareStatement(upsertPartyMemberSql())) {
                    for (PartyMember member : party.members().values()) {
                        stmt.setString(1, party.id().toString());
                        stmt.setString(2, member.uuid().toString());
                        stmt.setString(3, member.name());
                        stmt.setString(4, member.role().name());
                        stmt.setLong(5, member.joinedAtMillis());
                        stmt.addBatch();
                    }
                    stmt.executeBatch();
                }
            }
            return true;
        });
    }

    @Override
    public boolean savePartyMetadata(Party party) {
        String sql = "UPDATE " + tables.parties() + " SET name = ?, leader_uuid = ?, is_open = ? WHERE id = ?";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, party.name());
            stmt.setString(2, party.leaderUuid().toString());
            stmt.setBoolean(3, party.open());
            stmt.setString(4, party.id().toString());
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            PluginLog.warn(logger, "savePartyMetadata", e);
            return false;
        }
    }

    @Override
    public boolean deleteParty(UUID partyId) {
        String deleteMembers = "DELETE FROM " + tables.partyMembers() + " WHERE party_id = ?";
        String deleteParty = "DELETE FROM " + tables.parties() + " WHERE id = ?";
        return inTransaction("deleteParty", conn -> {
            try (PreparedStatement m = conn.prepareStatement(deleteMembers)) {
                m.setString(1, partyId.toString());
                m.executeUpdate();
            }
            try (PreparedStatement p = conn.prepareStatement(deleteParty)) {
                p.setString(1, partyId.toString());
                return p.executeUpdate() > 0;
            }
        });
    }

    private String insertChannelSql() {
        return "INSERT INTO " + tables.channels() +
                " (id, name, name_lower, tag, owner_uuid, password_hash, is_public, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
    }

    private String updateChannelByIdSql() {
        return "UPDATE " + tables.channels() +
                " SET name = ?, name_lower = ?, tag = ?, owner_uuid = ?, password_hash = ?, is_public = ? " +
                "WHERE id = ?";
    }

    private static void bindChannelInsert(PreparedStatement stmt, CustomChannel channel) throws SQLException {
        stmt.setString(1, channel.id().toString());
        stmt.setString(2, channel.name());
        stmt.setString(3, channel.normalizedName());
        stmt.setString(4, channel.tag());
        stmt.setString(5, channel.ownerUuid().toString());
        stmt.setString(6, channel.passwordHash());
        stmt.setBoolean(7, channel.isPublic());
        stmt.setLong(8, channel.createdAtMillis());
    }

    private static void bindChannelUpdate(PreparedStatement stmt, CustomChannel channel) throws SQLException {
        stmt.setString(1, channel.name());
        stmt.setString(2, channel.normalizedName());
        stmt.setString(3, channel.tag());
        stmt.setString(4, channel.ownerUuid().toString());
        stmt.setString(5, channel.passwordHash());
        stmt.setBoolean(6, channel.isPublic());
        stmt.setString(7, channel.id().toString());
    }

    private static void bindChannelMemberUpsert(PreparedStatement stmt, UUID channelId, ChannelMember member)
            throws SQLException {
        stmt.setString(1, channelId.toString());
        stmt.setString(2, member.uuid().toString());
        stmt.setString(3, member.name());
        stmt.setString(4, member.role().name());
        stmt.setBoolean(5, member.muted());
        stmt.setLong(6, member.joinedAtMillis());
    }

    private static void bindPartyUpsert(PreparedStatement stmt, Party party) throws SQLException {
        stmt.setString(1, party.id().toString());
        stmt.setString(2, party.name());
        stmt.setString(3, party.leaderUuid().toString());
        stmt.setBoolean(4, party.open());
        stmt.setLong(5, party.createdAtMillis());
    }

    private static ChannelMember readChannelMember(ResultSet rs) throws SQLException {
        return new ChannelMember(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("player_name"),
                parseChannelRole(rs.getString("role")),
                rs.getBoolean("muted"),
                rs.getLong("joined_at")
        );
    }

    private static CustomChannel readChannel(ResultSet rs, UUID id, Map<UUID, ChannelMember> members)
            throws SQLException {
        return new CustomChannel(
                id,
                rs.getString("name"),
                rs.getString("tag"),
                UUID.fromString(rs.getString("owner_uuid")),
                rs.getString("password_hash"),
                rs.getBoolean("is_public"),
                rs.getLong("created_at"),
                members
        );
    }

    private static PartyMember readPartyMember(ResultSet rs) throws SQLException {
        return new PartyMember(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("player_name"),
                parsePartyRole(rs.getString("role")),
                rs.getLong("joined_at")
        );
    }

    private static ChannelRole parseChannelRole(String raw) {
        if (raw == null) return ChannelRole.MEMBER;
        try {
            return ChannelRole.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ChannelRole.MEMBER;
        }
    }

    private static PartyRole parsePartyRole(String raw) {
        if (raw == null) return PartyRole.MEMBER;
        try {
            return PartyRole.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return PartyRole.MEMBER;
        }
    }

    private record PartyRow(UUID id, String name, UUID leaderUuid, boolean open, long createdAt,
                            Map<UUID, PartyMember> members) {}
}
