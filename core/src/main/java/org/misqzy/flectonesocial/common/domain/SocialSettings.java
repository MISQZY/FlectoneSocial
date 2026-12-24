package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Per-player social preferences and active chat routing mode.
 */
public record SocialSettings(
        UUID uuid,
        String lastKnownName,
        boolean friendRequestsEnabled,
        boolean friendNotifyEnabled,
        boolean partyInvitesEnabled,
        ChatMode chatMode,
        String activeChannelName
) {

    public SocialSettings {
        Objects.requireNonNull(uuid, "uuid");
        lastKnownName = lastKnownName == null ? "" : lastKnownName;
        chatMode = chatMode == null ? ChatMode.DEFAULT : chatMode;
        activeChannelName = (activeChannelName == null || activeChannelName.isBlank()) ? null : activeChannelName.trim();
    }

    public static SocialSettings defaults(UUID uuid, String name) {
        return new SocialSettings(uuid, name == null ? "" : name, true, true, true, ChatMode.DEFAULT, null);
    }

    public SocialSettings withLastKnownName(String name) {
        return new SocialSettings(uuid, name, friendRequestsEnabled, friendNotifyEnabled, partyInvitesEnabled, chatMode, activeChannelName);
    }

    public SocialSettings withFriendRequestsEnabled(boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, enabled, friendNotifyEnabled, partyInvitesEnabled, chatMode, activeChannelName);
    }

    public SocialSettings withFriendNotifyEnabled(boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, enabled, partyInvitesEnabled, chatMode, activeChannelName);
    }

    public SocialSettings withPartyInvitesEnabled(boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, friendNotifyEnabled, enabled, chatMode, activeChannelName);
    }

    public SocialSettings withChatMode(ChatMode mode, String channelName) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, friendNotifyEnabled, partyInvitesEnabled, mode, channelName);
    }
}
