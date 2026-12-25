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
        Boolean autoJoinVoice,
        ChatMode chatMode,
        String activeChannelName
) {

    public SocialSettings {
        Objects.requireNonNull(uuid, "uuid");
        lastKnownName = lastKnownName == null ? "" : lastKnownName;
        chatMode = chatMode == null ? ChatMode.DEFAULT : chatMode;
        activeChannelName = (activeChannelName == null || activeChannelName.isBlank()) ? null : activeChannelName.trim();
    }

    /** Backwards-compatible 7-argument constructor with {@code autoJoinVoice = null} (inherit server config). */
    public SocialSettings(UUID uuid, String lastKnownName, boolean friendRequestsEnabled,
                          boolean friendNotifyEnabled, boolean partyInvitesEnabled,
                          ChatMode chatMode, String activeChannelName) {
        this(uuid, lastKnownName, friendRequestsEnabled, friendNotifyEnabled, partyInvitesEnabled,
                null, chatMode, activeChannelName);
    }

    public static SocialSettings defaults(UUID uuid, String name) {
        return new SocialSettings(uuid, name == null ? "" : name, true, true, true, null, ChatMode.DEFAULT, null);
    }

    public boolean effectiveAutoJoinVoice(boolean serverDefault) {
        return autoJoinVoice != null ? autoJoinVoice : serverDefault;
    }

    public SocialSettings withLastKnownName(String name) {
        return new SocialSettings(uuid, name, friendRequestsEnabled, friendNotifyEnabled, partyInvitesEnabled, autoJoinVoice, chatMode, activeChannelName);
    }

    public SocialSettings withFriendRequestsEnabled(boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, enabled, friendNotifyEnabled, partyInvitesEnabled, autoJoinVoice, chatMode, activeChannelName);
    }

    public SocialSettings withFriendNotifyEnabled(boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, enabled, partyInvitesEnabled, autoJoinVoice, chatMode, activeChannelName);
    }

    public SocialSettings withPartyInvitesEnabled(boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, friendNotifyEnabled, enabled, autoJoinVoice, chatMode, activeChannelName);
    }

    public SocialSettings withAutoJoinVoice(Boolean enabled) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, friendNotifyEnabled, partyInvitesEnabled, enabled, chatMode, activeChannelName);
    }

    public SocialSettings withChatMode(ChatMode mode, String channelName) {
        return new SocialSettings(uuid, lastKnownName, friendRequestsEnabled, friendNotifyEnabled, partyInvitesEnabled, autoJoinVoice, mode, channelName);
    }
}
