package org.misqzy.flectonesocial.common.network;

import org.misqzy.flectonesocial.common.domain.Party;

import java.util.Set;
import java.util.UUID;

/**
 * Typed cross-server sync envelope carried over {@link NetworkMessenger}.
 */
public sealed interface SyncMessage permits
        SyncMessage.FriendRequestSent,
        SyncMessage.FriendRequestDenied,
        SyncMessage.FriendAccepted,
        SyncMessage.FriendRemoved,
        SyncMessage.FriendPresence,
        SyncMessage.FriendChat,
        SyncMessage.PartyUpdated,
        SyncMessage.PartyDisbanded,
        SyncMessage.PartyInviteSent,
        SyncMessage.PartyChat,
        SyncMessage.PartyNotice,
        SyncMessage.ChannelInvalidated,
        SyncMessage.ChannelRenamed,
        SyncMessage.ChannelInviteSent,
        SyncMessage.ChannelChat,
        SyncMessage.VoiceState {

    enum PartyNoticeKind {
        JOINED,
        LEFT,
        KICKED,
        DISBANDED,
        LEADER_TRANSFERRED,
        PROMOTED,
        DEMOTED,
        OPENED,
        CLOSED,
        RENAMED
    }

    String originServer();

    record FriendRequestSent(String originServer, UUID senderUuid, String senderName, UUID targetUuid, String targetName, long expiresAtMillis) implements SyncMessage {}

    record FriendRequestDenied(String originServer, UUID requesterUuid, UUID targetUuid) implements SyncMessage {}

    record FriendAccepted(String originServer, UUID accepterUuid, String accepterName, UUID requesterUuid, long createdAtMillis) implements SyncMessage {}

    record FriendRemoved(String originServer, UUID actorUuid, UUID targetUuid) implements SyncMessage {}

    record FriendPresence(String originServer, UUID playerUuid, String playerName, boolean online) implements SyncMessage {}

    record FriendChat(String originServer, UUID senderUuid, String senderName, String message) implements SyncMessage {}

    record PartyUpdated(String originServer, Party party) implements SyncMessage {}

    record PartyDisbanded(String originServer, UUID partyId, UUID actorUuid) implements SyncMessage {}

    record PartyInviteSent(String originServer, UUID partyId, UUID inviterUuid, String inviterName, UUID targetUuid, long expiresAtMillis) implements SyncMessage {}

    record PartyChat(String originServer, UUID partyId, UUID senderUuid, String senderName, String message) implements SyncMessage {}

    record PartyNotice(String originServer, UUID partyId, Set<UUID> recipients, PartyNoticeKind kind, String subject) implements SyncMessage {
        public PartyNotice {
            recipients = recipients == null ? Set.of() : Set.copyOf(recipients);
            subject = subject == null ? "" : subject;
        }
    }

    record ChannelInvalidated(String originServer, String normalizedChannelName, boolean deleted) implements SyncMessage {}

    record ChannelRenamed(String originServer, String oldNormalizedName, String newName, String newTag) implements SyncMessage {}

    record ChannelInviteSent(String originServer, UUID channelId, String channelName, UUID inviterUuid, String inviterName, UUID targetUuid, long expiresAtMillis) implements SyncMessage {}

    record ChannelChat(String originServer, String channelName, String channelTag, UUID senderUuid, String senderName, String message) implements SyncMessage {}

    record VoiceState(String originServer, UUID playerUuid, UUID groupId, boolean party, boolean active) implements SyncMessage {}
}
