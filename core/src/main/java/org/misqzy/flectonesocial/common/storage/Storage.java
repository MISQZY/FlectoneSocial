package org.misqzy.flectonesocial.common.storage;

import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;

import java.util.List;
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

    boolean deleteChannel(UUID channelId);

    boolean saveChannelMember(UUID channelId, ChannelMember member);

    boolean deleteChannelMember(UUID channelId, UUID memberUuid);

    default int renameActiveChannel(String oldNormalizedName, String newChannelName) {
        return 0;
    }

    // --- Active parties (persisted for seamless cross-server switches & empty-server sync) ---

    List<Party> loadAllParties();

    Optional<Party> loadPartyForPlayer(UUID playerUuid);

    boolean saveParty(Party party);

    boolean deleteParty(UUID partyId);
}
