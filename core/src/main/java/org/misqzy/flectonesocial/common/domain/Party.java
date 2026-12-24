package org.misqzy.flectonesocial.common.domain;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Immutable snapshot of an ephemeral player party.
 */
public record Party(
        UUID id,
        String name,
        UUID leaderUuid,
        boolean open,
        long createdAtMillis,
        Map<UUID, PartyMember> members
) {

    public Party {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        name = (name == null || name.isBlank()) ? "Party" : name.trim();
        members = members == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }

    public int size() {
        return members.size();
    }

    public boolean isMember(UUID uuid) {
        return members.containsKey(uuid);
    }

    public boolean isLeader(UUID uuid) {
        return leaderUuid.equals(uuid);
    }

    public Optional<PartyMember> member(UUID uuid) {
        return Optional.ofNullable(members.get(uuid));
    }

    public Optional<PartyMember> leader() {
        return member(leaderUuid);
    }

    public Collection<PartyMember> memberList() {
        return members.values();
    }

    public Party withMember(PartyMember member) {
        Map<UUID, PartyMember> next = new LinkedHashMap<>(members);
        next.put(member.uuid(), member);
        return new Party(id, name, leaderUuid, open, createdAtMillis, next);
    }

    public Party withoutMember(UUID uuid) {
        Map<UUID, PartyMember> next = new LinkedHashMap<>(members);
        next.remove(uuid);
        return new Party(id, name, leaderUuid, open, createdAtMillis, next);
    }

    public Party withLeader(UUID newLeaderUuid) {
        Map<UUID, PartyMember> next = new LinkedHashMap<>(members);
        PartyMember oldLeader = next.get(leaderUuid);
        if (oldLeader != null) {
            next.put(leaderUuid, oldLeader.withRole(PartyRole.MEMBER));
        }
        PartyMember newLeader = next.get(newLeaderUuid);
        if (newLeader != null) {
            next.put(newLeaderUuid, newLeader.withRole(PartyRole.LEADER));
        }
        return new Party(id, name, newLeaderUuid, open, createdAtMillis, next);
    }

    public Party withOpen(boolean newOpen) {
        return new Party(id, name, leaderUuid, newOpen, createdAtMillis, members);
    }

    public Party withName(String newName) {
        return new Party(id, newName, leaderUuid, open, createdAtMillis, members);
    }
}
