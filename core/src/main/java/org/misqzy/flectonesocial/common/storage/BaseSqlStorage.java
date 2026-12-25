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
import java.util.ArrayList;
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

    protected static final int SCHEMA_VERSION = 2;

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

    protected abstract String upsertChannelSql();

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
                "friend_requests BOOLEAN NOT NULL DEFAULT TRUE, " +
                "friend_notify BOOLEAN NOT NULL DEFAULT TRUE, " +
                "party_invites BOOLEAN NOT NULL DEFAULT TRUE, " +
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

        try (PreparedStatement stmt = conn.prepareStatement(
                "SELECT version FROM " + tables.schemaVersion() + " WHERE id = 1");
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                int existingVersion = rs.getInt(1);
                if (existingVersion > SCHEMA_VERSION) {
                    logger.warning("Database schema version (" + existingVersion
                            + ") is newer than supported (" + SCHEMA_VERSION
                            + "); continuing with best-effort compatibility.");
                }
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "reading schema_version", e);
        }

        ensureSecondaryIndexes(conn);

        try (PreparedStatement stmt = conn.prepareStatement(upsertSchemaVersionSql())) {
            stmt.setInt(1, SCHEMA_VERSION);
            stmt.setString(2, pluginVersion);
            stmt.executeUpdate();
        }
    }

    /**
     * Ensures secondary indexes exist for frequent lookups (player_b friendships,
     * incoming/expiring friend requests, and username lookup).
     */
    protected void ensureSecondaryIndexes(Connection conn) throws SQLException {
        createIndexIfMissing(conn, tables.friends(), tables.prefix() + "idx_friends_player_b", "player_b");
        createIndexIfMissing(conn, tables.friendRequests(), tables.prefix() + "idx_fr_target_expires", "target_uuid, expires_at");
        createIndexIfMissing(conn, tables.friendRequests(), tables.prefix() + "idx_fr_expires", "expires_at");
        createIndexIfMissing(conn, tables.settings(), tables.prefix() + "idx_settings_last_name", "last_name");
        createIndexIfMissing(conn, tables.partyMembers(), tables.prefix() + "idx_party_members_player", "player_uuid");
    }

    protected abstract void createIndexIfMissing(Connection conn, String tableName, String indexName, String columns)
            throws SQLException;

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
        String sql = "SELECT last_name, friend_requests, friend_notify, party_invites, chat_mode, active_channel " +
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
                return Optional.of(new SocialSettings(
                        playerUuid,
                        rs.getString("last_name"),
                        rs.getBoolean("friend_requests"),
                        rs.getBoolean("friend_notify"),
                        rs.getBoolean("party_invites"),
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
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(upsertSettingsSql())) {
            stmt.setString(1, settings.uuid().toString());
            stmt.setString(2, settings.lastKnownName());
            stmt.setBoolean(3, settings.friendRequestsEnabled());
            stmt.setBoolean(4, settings.friendNotifyEnabled());
            stmt.setBoolean(5, settings.partyInvitesEnabled());
            stmt.setString(6, settings.chatMode().name());
            stmt.setString(7, settings.activeChannelName());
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
        String sql = "SELECT uuid FROM " + tables.settings() + " WHERE LOWER(last_name) = LOWER(?) LIMIT 1";
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, playerName.trim());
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
                    UUID playerUuid = UUID.fromString(rs.getString("player_uuid"));
                    ChannelRole role;
                    try {
                        role = ChannelRole.valueOf(rs.getString("role"));
                    } catch (IllegalArgumentException | NullPointerException e) {
                        role = ChannelRole.MEMBER;
                    }
                    membersByChannel.computeIfAbsent(channelId, ignored -> new LinkedHashMap<>())
                            .put(playerUuid, new ChannelMember(
                                    playerUuid,
                                    rs.getString("player_name"),
                                    role,
                                    rs.getBoolean("muted"),
                                    rs.getLong("joined_at")
                            ));
                }
            }
            try (PreparedStatement stmt = conn.prepareStatement(channelSql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    result.add(new CustomChannel(
                            id,
                            rs.getString("name"),
                            rs.getString("tag"),
                            UUID.fromString(rs.getString("owner_uuid")),
                            rs.getString("password_hash"),
                            rs.getBoolean("is_public"),
                            rs.getLong("created_at"),
                            membersByChannel.getOrDefault(id, Map.of())
                    ));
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
                            UUID playerUuid = UUID.fromString(mRs.getString("player_uuid"));
                            ChannelRole role;
                            try {
                                role = ChannelRole.valueOf(mRs.getString("role"));
                            } catch (IllegalArgumentException | NullPointerException e) {
                                role = ChannelRole.MEMBER;
                            }
                            members.put(playerUuid, new ChannelMember(
                                    playerUuid,
                                    mRs.getString("player_name"),
                                    role,
                                    mRs.getBoolean("muted"),
                                    mRs.getLong("joined_at")
                            ));
                        }
                    }
                }
                return Optional.of(new CustomChannel(
                        id,
                        rs.getString("name"),
                        rs.getString("tag"),
                        UUID.fromString(rs.getString("owner_uuid")),
                        rs.getString("password_hash"),
                        rs.getBoolean("is_public"),
                        rs.getLong("created_at"),
                        members
                ));
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadChannelByName", e);
            return Optional.empty();
        }
    }

    @Override
    public boolean saveChannel(CustomChannel channel) {
        try (Connection conn = openConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement stmt = conn.prepareStatement(upsertChannelSql())) {
                    stmt.setString(1, channel.id().toString());
                    stmt.setString(2, channel.name());
                    stmt.setString(3, channel.normalizedName());
                    stmt.setString(4, channel.tag());
                    stmt.setString(5, channel.ownerUuid().toString());
                    stmt.setString(6, channel.passwordHash());
                    stmt.setBoolean(7, channel.isPublic());
                    stmt.setLong(8, channel.createdAtMillis());
                    stmt.executeUpdate();
                }
                try (PreparedStatement stmt = conn.prepareStatement(upsertChannelMemberSql())) {
                    for (ChannelMember member : channel.members().values()) {
                        stmt.setString(1, channel.id().toString());
                        stmt.setString(2, member.uuid().toString());
                        stmt.setString(3, member.name());
                        stmt.setString(4, member.role().name());
                        stmt.setBoolean(5, member.muted());
                        stmt.setLong(6, member.joinedAtMillis());
                        stmt.addBatch();
                    }
                    stmt.executeBatch();
                }
                conn.commit();
                return true;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveChannel", e);
            return false;
        }
    }

    @Override
    public boolean deleteChannel(UUID channelId) {
        String deleteMembers = "DELETE FROM " + tables.channelMembers() + " WHERE channel_id = ?";
        String deleteChannel = "DELETE FROM " + tables.channels() + " WHERE id = ?";
        try (Connection conn = openConnection()) {
            boolean prev = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement m = conn.prepareStatement(deleteMembers)) {
                    m.setString(1, channelId.toString());
                    m.executeUpdate();
                }
                int removed;
                try (PreparedStatement c = conn.prepareStatement(deleteChannel)) {
                    c.setString(1, channelId.toString());
                    removed = c.executeUpdate();
                }
                conn.commit();
                return removed > 0;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prev);
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "deleteChannel", e);
            return false;
        }
    }

    @Override
    public boolean saveChannelMember(UUID channelId, ChannelMember member) {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(upsertChannelMemberSql())) {
            stmt.setString(1, channelId.toString());
            stmt.setString(2, member.uuid().toString());
            stmt.setString(3, member.name());
            stmt.setString(4, member.role().name());
            stmt.setBoolean(5, member.muted());
            stmt.setLong(6, member.joinedAtMillis());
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
                        UUID partyId = UUID.fromString(rs.getString(1));
                        PartyRow row = rows.get(partyId);
                        if (row == null) continue;
                        UUID playerUuid = UUID.fromString(rs.getString(2));
                        row.members.put(playerUuid, new PartyMember(
                                playerUuid,
                                rs.getString(3),
                                parsePartyRole(rs.getString(4)),
                                rs.getLong(5)
                        ));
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
        String partySql = "SELECT id, name, leader_uuid, is_open, created_at FROM " + tables.parties() + " WHERE id = ?";
        String memberSql = "SELECT player_uuid, player_name, role, joined_at FROM " + tables.partyMembers()
                + " WHERE party_id = ? ORDER BY joined_at ASC";
        try (Connection conn = openConnection()) {
            UUID partyId;
            try (PreparedStatement stmt = conn.prepareStatement(lookupSql)) {
                stmt.setString(1, playerUuid.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    partyId = UUID.fromString(rs.getString(1));
                }
            }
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
                        UUID memberUuid = UUID.fromString(rs.getString(1));
                        members.put(memberUuid, new PartyMember(
                                memberUuid,
                                rs.getString(2),
                                parsePartyRole(rs.getString(3)),
                                rs.getLong(4)
                        ));
                    }
                }
            }
            if (members.isEmpty()) return Optional.empty();
            return Optional.of(new Party(partyId, name, leaderUuid, open, createdAt, members));
        } catch (SQLException e) {
            PluginLog.warn(logger, "loadPartyForPlayer", e);
            return Optional.empty();
        }
    }

    @Override
    public boolean saveParty(Party party) {
        String clearMembers = "DELETE FROM " + tables.partyMembers() + " WHERE party_id = ?";
        try (Connection conn = openConnection()) {
            boolean prev = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement stmt = conn.prepareStatement(upsertPartySql())) {
                    stmt.setString(1, party.id().toString());
                    stmt.setString(2, party.name());
                    stmt.setString(3, party.leaderUuid().toString());
                    stmt.setBoolean(4, party.open());
                    stmt.setLong(5, party.createdAtMillis());
                    stmt.executeUpdate();
                }
                try (PreparedStatement stmt = conn.prepareStatement(clearMembers)) {
                    stmt.setString(1, party.id().toString());
                    stmt.executeUpdate();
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
                conn.commit();
                return true;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prev);
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "saveParty", e);
            return false;
        }
    }

    @Override
    public boolean deleteParty(UUID partyId) {
        String deleteMembers = "DELETE FROM " + tables.partyMembers() + " WHERE party_id = ?";
        String deleteParty = "DELETE FROM " + tables.parties() + " WHERE id = ?";
        try (Connection conn = openConnection()) {
            boolean prev = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement m = conn.prepareStatement(deleteMembers)) {
                    m.setString(1, partyId.toString());
                    m.executeUpdate();
                }
                int removed;
                try (PreparedStatement p = conn.prepareStatement(deleteParty)) {
                    p.setString(1, partyId.toString());
                    removed = p.executeUpdate();
                }
                conn.commit();
                return removed > 0;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prev);
            }
        } catch (SQLException e) {
            PluginLog.warn(logger, "deleteParty", e);
            return false;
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
