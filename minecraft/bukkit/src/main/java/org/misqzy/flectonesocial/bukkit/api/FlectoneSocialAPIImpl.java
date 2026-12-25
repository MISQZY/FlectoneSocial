package org.misqzy.flectonesocial.bukkit.api;

import org.bukkit.Bukkit;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Default {@link FlectoneSocialAPI} implementation backed by {@link SocialCore}.
 *
 * <p>Reads strictly from in-memory caches so callers on the main server thread
 * (such as PlaceholderAPI expansions, scoreboards, and TAB plugins) never block on SQL I/O.</p>
 */
public final class FlectoneSocialAPIImpl implements FlectoneSocialAPI {

    private final SocialCore core;
    private final ToIntFunction<UUID> onlineFriendsCounter;
    private final Predicate<UUID> voiceCheck;

    public FlectoneSocialAPIImpl(SocialCore core) {
        this(core, (viewer, friend) -> Bukkit.getPlayer(friend) != null, ignored -> false);
    }

    public FlectoneSocialAPIImpl(SocialCore core, Predicate<UUID> onlineCheck) {
        this(core, (viewer, friend) -> onlineCheck.test(friend), ignored -> false);
    }

    /**
     * @param visibleOnlineCheck {@code (viewerUuid, friendUuid) -> true} if {@code friendUuid}
     *                           is online and visible (vanish-aware) to {@code viewerUuid}
     */
    public FlectoneSocialAPIImpl(SocialCore core, BiPredicate<UUID, UUID> visibleOnlineCheck) {
        this(core, visibleOnlineCheck, ignored -> false);
    }

    public FlectoneSocialAPIImpl(SocialCore core, BiPredicate<UUID, UUID> visibleOnlineCheck, Predicate<UUID> voiceCheck) {
        this(core, playerUuid -> {
            int online = 0;
            for (UUID friendUuid : core.friends().getCachedFriendUuids(playerUuid)) {
                if (visibleOnlineCheck.test(playerUuid, friendUuid)) online++;
            }
            return online;
        }, voiceCheck);
    }

    /**
     * Constructs an API instance with a dedicated single-pass online-friends counter
     * (e.g. {@code O(P)} scan over FlectonePulse's in-memory online players list).
     */
    public FlectoneSocialAPIImpl(SocialCore core, ToIntFunction<UUID> onlineFriendsCounter, Predicate<UUID> voiceCheck) {
        this.core = core;
        this.onlineFriendsCounter = onlineFriendsCounter == null ? ignored -> 0 : onlineFriendsCounter;
        this.voiceCheck = voiceCheck == null ? ignored -> false : voiceCheck;
    }

    @Override
    public boolean areFriends(UUID first, UUID second) {
        return core.friends().areFriendsCached(first, second);
    }

    @Override
    public Set<UUID> getFriends(UUID playerUuid) {
        return core.friends().getCachedFriendUuids(playerUuid);
    }

    @Override
    public int getOnlineFriendsCount(UUID playerUuid) {
        if (playerUuid == null) return 0;
        return onlineFriendsCounter.applyAsInt(playerUuid);
    }

    @Override
    public Optional<Party> getParty(UUID playerUuid) {
        return core.parties().getPartyOf(playerUuid);
    }

    @Override
    public boolean areInSameParty(UUID first, UUID second) {
        return core.parties().areInSameParty(first, second);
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
        return core.friends().getCachedSettings(playerUuid)
                .map(SocialSettings::chatMode)
                .orElse(ChatMode.DEFAULT);
    }

    @Override
    public Optional<String> getActiveChannelName(UUID playerUuid) {
        return core.friends().getCachedSettings(playerUuid)
                .map(SocialSettings::activeChannelName);
    }

    @Override
    public boolean isInVoiceGroup(UUID playerUuid) {
        return playerUuid != null && voiceCheck.test(playerUuid);
    }
}
