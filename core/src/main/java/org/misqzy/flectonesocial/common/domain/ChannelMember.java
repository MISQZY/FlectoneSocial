package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Persistent membership in a {@link CustomChannel}.
 */
public record ChannelMember(
        UUID uuid,
        String name,
        ChannelRole role,
        boolean muted,
        long joinedAtMillis
) {

    public ChannelMember {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(role, "role");
        name = name == null ? "" : name;
    }

    public ChannelMember withRole(ChannelRole newRole) {
        return new ChannelMember(uuid, name, newRole, muted, joinedAtMillis);
    }

    public ChannelMember withMuted(boolean newMuted) {
        return new ChannelMember(uuid, name, role, newMuted, joinedAtMillis);
    }
}
