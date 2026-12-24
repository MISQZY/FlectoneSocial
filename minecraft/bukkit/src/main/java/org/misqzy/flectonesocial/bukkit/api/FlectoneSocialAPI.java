package org.misqzy.flectonesocial.bukkit.api;

import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Public Bukkit service API registered via {@code Bukkit.getServicesManager()}.
 */
public interface FlectoneSocialAPI {

    boolean areFriends(UUID first, UUID second);

    Set<UUID> getFriends(UUID playerUuid);

    int getOnlineFriendsCount(UUID playerUuid);

    Optional<Party> getParty(UUID playerUuid);

    boolean areInSameParty(UUID first, UUID second);

    Optional<CustomChannel> getChannel(String channelName);

    Collection<CustomChannel> getPlayerChannels(UUID playerUuid);

    ChatMode getChatMode(UUID playerUuid);

    Optional<String> getActiveChannelName(UUID playerUuid);
}
