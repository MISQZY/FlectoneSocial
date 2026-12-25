package org.misqzy.flectonesocial.common.storage;

import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistent storage contract for friendships, pending requests, custom channels, and player settings.
 * Parties are ephemeral and synchronized across servers via {@code NetworkMessenger}.
 */
public interface Storage extends AutoCloseable {

    StorageType type();

    boolean initialize();

    boolean testConnection();

    @Override
    void close();

    // --- Settings & Username lookup ---

    Optional<SocialSettings> loadSettings(UUID playerUuid);

    boolean saveSettings(SocialSettings settings);

    Optional<UUID> findUuidByName(String playerName);

    Optional<String> findNameByUuid(UUID playerUuid);

    /** Batch-resolves last known player names for the given UUIDs to avoid N+1 queries. */
    default Map<UUID, String> findNamesByUuids(Collection<UUID> playerUuids) {
        if (playerUuids == null || playerUuids.isEmpty()) return Map.of();
        Map<UUID, String> result = new LinkedHashMap<>();
        for (UUID uuid : playerUuids) {
            if (uuid != null) {
                findNameByUuid(uuid).ifPresent(name -> result.put(uuid, name));
            }
        }
        return result;
    }

    // --- Friends ---

    List<Friendship> loadFriends(UUID playerUuid);

    boolean saveFriendship(Friendship friendship);

    boolean deleteFriendship(UUID firstUuid, UUID secondUuid);

    // --- Friend requests ---

    List<FriendRequest> loadIncomingRequests(UUID targetUuid, long nowMillis);

    List<FriendRequest> loadOutgoingRequests(UUID senderUuid, long nowMillis);

    boolean saveFriendRequest(FriendRequest request);

    boolean deleteFriendRequest(UUID senderUuid, UUID targetUuid);

    int purgeExpiredFriendRequests(long nowMillis);

    // --- Custom channels ---

    List<CustomChannel> loadAllChannels();

    Optional<CustomChannel> loadChannelByName(String normalizedName);

    boolean saveChannel(CustomChannel channel);

    /** Updates channel metadata only (name, tag, owner, password, visibility) without re-upserting members. */
    default boolean saveChannelMetadata(CustomChannel channel) {
        return saveChannel(channel);
    }

    boolean deleteChannel(UUID channelId);

    boolean saveChannelMember(UUID channelId, ChannelMember member);

    boolean deleteChannelMember(UUID channelId, UUID memberUuid);

    default int renameActiveChannel(String oldNormalizedName, String newChannelName) {
        return 0;
    }

    // --- Active parties (persisted for seamless cross-server switches & empty-server sync) ---

    List<Party> loadAllParties();

    Optional<Party> loadPartyForPlayer(UUID playerUuid);

    /** Loads an active party by its ID, or empty if disbanded/absent. */
    default Optional<Party> loadPartyById(UUID partyId) {
        return Optional.empty();
    }

    boolean saveParty(Party party);

    /** Updates party metadata only (name, leader, open flag) without rewriting all members. */
    default boolean savePartyMetadata(Party party) {
        return saveParty(party);
    }

    boolean deleteParty(UUID partyId);
}
