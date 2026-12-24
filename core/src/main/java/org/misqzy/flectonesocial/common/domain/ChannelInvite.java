package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Pending expiring invitation to join a private or password-protected {@link CustomChannel}.
 */
public record ChannelInvite(
        UUID channelId,
        String channelName,
        UUID inviterUuid,
        String inviterName,
        UUID targetUuid,
        long expiresAtMillis
) {

    public ChannelInvite {
        Objects.requireNonNull(channelId, "channelId");
        Objects.requireNonNull(channelName, "channelName");
        Objects.requireNonNull(inviterUuid, "inviterUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        channelName = channelName.trim();
        inviterName = inviterName == null ? "" : inviterName;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAtMillis > 0 && nowMillis >= expiresAtMillis;
    }
}
