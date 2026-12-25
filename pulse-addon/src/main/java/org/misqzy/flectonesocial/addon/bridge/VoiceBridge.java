package org.misqzy.flectonesocial.addon.bridge;

import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.UUID;

/**
 * Platform-agnostic voice chat bridge (implemented on Bukkit/Paper via Simple Voice Chat API
 * when the {@code voicechat} plugin is installed).
 */
public interface VoiceBridge {

    VoiceBridge NOOP = new VoiceBridge() {};

    enum VoiceStatus {
        CONNECTED,
        DISCONNECTED,
        UNAVAILABLE,
        PLAYER_NOT_CONNECTED
    }

    default boolean isAvailable() {
        return false;
    }

    /** Returns {@code true} if the player is currently connected to the specified managed voice group. */
    default boolean isPlayerInVoiceGroup(UUID playerUuid, UUID groupId) {
        return false;
    }

    /** Returns {@code true} if the player is currently connected to any managed party or channel voice group. */
    default boolean isPlayerInAnyVoiceGroup(UUID playerUuid) {
        return false;
    }

    /** Applies a cross-server voice state notification so switching servers preserves active voice membership. */
    default void onRemoteVoiceState(UUID playerUuid, UUID groupId, boolean party, boolean active) {}

    /** Toggles the player's connection to their party's voice group. */
    default VoiceStatus togglePartyVoice(UUID playerUuid, Party party) {
        return VoiceStatus.UNAVAILABLE;
    }

    /** Toggles the player's connection to a custom channel's voice group. */
    default VoiceStatus toggleChannelVoice(UUID playerUuid, CustomChannel channel) {
        return VoiceStatus.UNAVAILABLE;
    }

    /** Auto-joins the player to their party's voice group when {@code voice.auto_join_party} is enabled. */
    default void onPartyJoined(UUID playerUuid, Party party) {}

    /** Disconnects a player from their party's voice group on leave or kick. */
    default void onPartyMemberLeft(UUID playerUuid, UUID partyId) {}

    /** Removes a party's voice group and disconnects all local members. */
    default void onPartyDisbanded(UUID partyId) {}

    /** Updates a party's voice group name and re-attaches local members. */
    default void onPartyRenamed(Party party) {}

    /** Disconnects a player from a channel's voice group (leave, kick, or mute). */
    default void onChannelMemberRemoved(UUID playerUuid, UUID channelId) {}

    /** Removes a channel's voice group and disconnects all local members. */
    default void onChannelDeleted(UUID channelId) {}

    /** Updates a channel's voice group name and re-attaches local members. */
    default void onChannelRenamed(CustomChannel channel) {}

    /** Synchronizes a channel's voice group after a remote invalidation/deletion. */
    default void onChannelInvalidated(String normalizedChannelName, boolean deleted) {}

    /** Applies updated voice configuration after a reload. */
    default void onConfigReloaded() {}
}
