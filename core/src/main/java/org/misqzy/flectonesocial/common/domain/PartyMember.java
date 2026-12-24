package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A member inside a {@link Party}.
 */
public record PartyMember(
        UUID uuid,
        String name,
        PartyRole role,
        long joinedAtMillis
) {

    public PartyMember {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(role, "role");
        name = name == null ? "" : name;
    }

    public PartyMember withRole(PartyRole newRole) {
        return new PartyMember(uuid, name, newRole, joinedAtMillis);
    }

    public PartyMember withName(String newName) {
        return new PartyMember(uuid, newName, role, joinedAtMillis);
    }
}
