package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Pending outgoing/incoming friend request.
 */
public record FriendRequest(
        UUID senderUuid,
        String senderName,
        UUID targetUuid,
        String targetName,
        long createdAtMillis,
        long expiresAtMillis
) {

    public FriendRequest {
        Objects.requireNonNull(senderUuid, "senderUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        senderName = senderName == null ? "" : senderName;
        targetName = targetName == null ? "" : targetName;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAtMillis > 0 && nowMillis >= expiresAtMillis;
    }
}
