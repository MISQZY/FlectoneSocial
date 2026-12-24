package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Pending invitation to join a {@link Party}.
 */
public record PartyInvite(
        UUID partyId,
        UUID inviterUuid,
        String inviterName,
        UUID targetUuid,
        long expiresAtMillis
) {

    public PartyInvite {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(inviterUuid, "inviterUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        inviterName = inviterName == null ? "" : inviterName;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAtMillis > 0 && nowMillis >= expiresAtMillis;
    }
}
