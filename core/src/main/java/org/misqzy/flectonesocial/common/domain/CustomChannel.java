package org.misqzy.flectonesocial.common.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistent player-created chat room / custom channel.
 */
public record CustomChannel(
        UUID id,
        String name,
        String tag,
        UUID ownerUuid,
        String passwordHash,
        boolean isPublic,
        long createdAtMillis,
        Map<UUID, ChannelMember> members
) {

    public CustomChannel {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        name = name.trim();
        tag = (tag == null || tag.isBlank()) ? name : tag.trim();
        passwordHash = (passwordHash == null || passwordHash.isBlank()) ? null : passwordHash;
        members = members == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }

    public String normalizedName() {
        return name.toLowerCase(Locale.ROOT);
    }

    public boolean hasPassword() {
        return passwordHash != null && !passwordHash.isEmpty();
    }

    public boolean isMember(UUID uuid) {
        return members.containsKey(uuid);
    }

    public boolean isOwner(UUID uuid) {
        return ownerUuid.equals(uuid);
    }

    public Optional<ChannelMember> member(UUID uuid) {
        return Optional.ofNullable(members.get(uuid));
    }

    public CustomChannel withMember(ChannelMember member) {
        Map<UUID, ChannelMember> next = new LinkedHashMap<>(members);
        next.put(member.uuid(), member);
        return new CustomChannel(id, name, tag, ownerUuid, passwordHash, isPublic, createdAtMillis, next);
    }

    public CustomChannel withoutMember(UUID uuid) {
        Map<UUID, ChannelMember> next = new LinkedHashMap<>(members);
        next.remove(uuid);
        return new CustomChannel(id, name, tag, ownerUuid, passwordHash, isPublic, createdAtMillis, next);
    }

    public CustomChannel withOwner(UUID newOwnerUuid) {
        Map<UUID, ChannelMember> next = new LinkedHashMap<>(members);
        ChannelMember oldOwner = next.get(ownerUuid);
        if (oldOwner != null) next.put(ownerUuid, oldOwner.withRole(ChannelRole.MODERATOR));
        ChannelMember newOwner = next.get(newOwnerUuid);
        if (newOwner != null) next.put(newOwnerUuid, newOwner.withRole(ChannelRole.OWNER));
        return new CustomChannel(id, name, tag, newOwnerUuid, passwordHash, isPublic, createdAtMillis, next);
    }

    public CustomChannel withPasswordHash(String newHash) {
        return new CustomChannel(id, name, tag, ownerUuid, newHash, isPublic, createdAtMillis, members);
    }

    public CustomChannel withPublic(boolean newPublic) {
        return new CustomChannel(id, name, tag, ownerUuid, passwordHash, newPublic, createdAtMillis, members);
    }

    public CustomChannel withTag(String newTag) {
        return new CustomChannel(id, name, newTag, ownerUuid, passwordHash, isPublic, createdAtMillis, members);
    }

    public CustomChannel withNameAndTag(String newName, String newTag) {
        return new CustomChannel(id, newName, newTag, ownerUuid, passwordHash, isPublic, createdAtMillis, members);
    }
}
