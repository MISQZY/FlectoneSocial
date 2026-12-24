package org.misqzy.flectonesocial.bukkit.api;

import org.bukkit.Bukkit;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Default {@link FlectoneSocialAPI} implementation backed by {@link SocialCore}.
 */
public final class FlectoneSocialAPIImpl implements FlectoneSocialAPI {

    private final SocialCore core;
    private final Predicate<UUID> onlineCheck;

    public FlectoneSocialAPIImpl(SocialCore core) {
        this(core, uuid -> Bukkit.getPlayer(uuid) != null);
    }

    public FlectoneSocialAPIImpl(SocialCore core, Predicate<UUID> onlineCheck) {
        this.core = core;
        this.onlineCheck = onlineCheck;
    }

    @Override
    public boolean areFriends(UUID first, UUID second) {
        return core.friends().areFriends(first, second);
    }

    @Override
    public Set<UUID> getFriends(UUID playerUuid) {
        return core.friends().getFriendUuids(playerUuid);
    }

    @Override
    public int getOnlineFriendsCount(UUID playerUuid) {
        int online = 0;
        for (UUID friendUuid : core.friends().getFriendUuids(playerUuid)) {
            if (onlineCheck.test(friendUuid)) online++;
        }
        return online;
    }

    @Override
    public Optional<Party> getParty(UUID playerUuid) {
        return core.parties().getPartyOf(playerUuid);
    }

    @Override
    public boolean areInSameParty(UUID first, UUID second) {
        if (first == null || second == null) return false;
        Optional<Party> firstParty = core.parties().getPartyOf(first);
        return firstParty.isPresent() && firstParty.get().isMember(second);
    }

    @Override
    public Optional<CustomChannel> getChannel(String channelName) {
        return core.channels().getChannel(channelName);
    }

    @Override
    public Collection<CustomChannel> getPlayerChannels(UUID playerUuid) {
        return core.channels().getChannelsOf(playerUuid);
    }

    @Override
    public ChatMode getChatMode(UUID playerUuid) {
        return core.friends().getSettings(playerUuid, "").chatMode();
    }

    @Override
    public Optional<String> getActiveChannelName(UUID playerUuid) {
        return Optional.ofNullable(core.friends().getSettings(playerUuid, "").activeChannelName());
    }
}
