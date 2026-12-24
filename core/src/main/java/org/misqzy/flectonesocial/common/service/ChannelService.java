package org.misqzy.flectonesocial.common.service;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.domain.ChannelInvite;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.storage.Storage;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Manages persistent player-created custom chat rooms/channels with optional passwords,
 * tags, moderation roles, and cross-server invalidation.
 */
public final class ChannelService {

    private static final Pattern NAME_PATTERN = Pattern.compile("^[\\p{L}\\p{N}_\\-]{2,32}$");

    public enum Status {
        SUCCESS,
        FEATURE_DISABLED,
        INVALID_NAME,
        ALREADY_EXISTS,
        NOT_FOUND,
        ALREADY_MEMBER,
        NOT_MEMBER,
        WRONG_PASSWORD,
        PRIVATE_CHANNEL,
        MAX_CHANNELS_OWNED,
        CHANNEL_FULL,
        NO_PERMISSION,
        OWNER_CANNOT_LEAVE,
        MUTED,
        SELF_NOT_ALLOWED,
        INVALID_ROLE_CHANGE
    }

    public record ChannelResult(Status status, CustomChannel channel, ChannelInvite invite, boolean targetMuted) {
        public static ChannelResult of(Status status) {
            return new ChannelResult(status, null, null, false);
        }

        public static ChannelResult ok(CustomChannel channel) {
            return new ChannelResult(Status.SUCCESS, channel, null, false);
        }

        public static ChannelResult invited(CustomChannel channel, ChannelInvite invite) {
            return new ChannelResult(Status.SUCCESS, channel, invite, false);
        }

        public static ChannelResult muted(CustomChannel channel, boolean nowMuted) {
            return new ChannelResult(Status.SUCCESS, channel, null, nowMuted);
        }
    }

    private final Platform platform;
    private final NetworkMessenger messenger;
    private final Supplier<Storage> storageSupplier;
    private final Supplier<SocialFeatureConfig> configSupplier;
    private volatile LimitResolver limitResolver = LimitResolver.DEFAULT;
    private volatile SocialEventListener eventListener = SocialEventListener.NOOP;

    private final Map<String, CustomChannel> channelsByName = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, ChannelInvite>> invitesByTarget = new ConcurrentHashMap<>();
    private final Object channelLock = new Object();

    public ChannelService(Platform platform, NetworkMessenger messenger,
                          Supplier<Storage> storageSupplier, Supplier<SocialFeatureConfig> configSupplier) {
        this.platform = platform;
        this.messenger = messenger;
        this.storageSupplier = storageSupplier;
        this.configSupplier = configSupplier;
    }

    public void setEventListener(SocialEventListener listener) {
        this.eventListener = listener == null ? SocialEventListener.NOOP : listener;
    }

    public void setLimitResolver(LimitResolver limitResolver) {
        this.limitResolver = limitResolver == null ? LimitResolver.DEFAULT : limitResolver;
    }

    public void loadAllFromStorage() {
        List<CustomChannel> all = storageSupplier.get().loadAllChannels();
        channelsByName.clear();
        for (CustomChannel channel : all) {
            channelsByName.put(channel.normalizedName(), channel);
        }
    }

    public Optional<CustomChannel> getChannel(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        String key = name.trim().toLowerCase(Locale.ROOT);
        CustomChannel cached = channelsByName.get(key);
        if (cached != null) return Optional.of(cached);
        Optional<CustomChannel> loaded = storageSupplier.get().loadChannelByName(key);
        loaded.ifPresent(c -> channelsByName.put(c.normalizedName(), c));
        return loaded;
    }

    public Collection<CustomChannel> getAllChannels() {
        return List.copyOf(channelsByName.values());
    }

    public List<CustomChannel> getChannelsOf(UUID playerUuid) {
        return channelsByName.values().stream()
                .filter(c -> c.isMember(playerUuid))
                .toList();
    }

    public List<CustomChannel> getPublicChannels() {
        return channelsByName.values().stream()
                .filter(CustomChannel::isPublic)
                .toList();
    }

    public List<CustomChannel> getModeratedChannelsOf(UUID playerUuid) {
        return channelsByName.values().stream()
                .filter(c -> c.member(playerUuid).map(m -> m.role().canModerate()).orElse(false))
                .toList();
    }

    public List<ChannelInvite> getInvitesFor(UUID targetUuid) {
        long now = System.currentTimeMillis();
        Map<String, ChannelInvite> map = invitesByTarget.get(targetUuid);
        if (map == null) return List.of();
        map.values().removeIf(i -> i.isExpired(now) || !channelsByName.containsKey(i.channelName().toLowerCase(Locale.ROOT)));
        return List.copyOf(map.values());
    }

    public ChannelResult createChannel(UUID ownerUuid, String ownerName, String rawName, String rawTag,
                                       String plainPassword, boolean isPublic) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.channelsEnabled()) return ChannelResult.of(Status.FEATURE_DISABLED);
        if (rawName == null) return ChannelResult.of(Status.INVALID_NAME);

        String name = rawName.trim();
        if (name.length() > cfg.maxChannelNameLength() || !NAME_PATTERN.matcher(name).matches()) {
            return ChannelResult.of(Status.INVALID_NAME);
        }
        String key = name.toLowerCase(Locale.ROOT);

        String tag = (rawTag == null || rawTag.isBlank()) ? name : rawTag.trim();
        if (tag.length() > cfg.maxChannelTagLength()) {
            tag = tag.substring(0, cfg.maxChannelTagLength());
        }

        CustomChannel created;
        synchronized (channelLock) {
            if (channelsByName.containsKey(key) || storageSupplier.get().loadChannelByName(key).isPresent()) {
                return ChannelResult.of(Status.ALREADY_EXISTS);
            }
            long ownedCount = channelsByName.values().stream().filter(c -> c.isOwner(ownerUuid)).count();
            int maxOwned = limitResolver.maxChannelsOwned(ownerUuid, cfg.maxChannelsPerPlayer());
            if (maxOwned > 0 && ownedCount >= maxOwned) {
                return ChannelResult.of(Status.MAX_CHANNELS_OWNED);
            }

            long now = System.currentTimeMillis();
            UUID id = UUID.randomUUID();
            Map<UUID, ChannelMember> members = new LinkedHashMap<>();
            members.put(ownerUuid, new ChannelMember(ownerUuid, ownerName, ChannelRole.OWNER, false, now));
            String passwordHash = PasswordHasher.hash(plainPassword);
            created = new CustomChannel(id, name, tag, ownerUuid, passwordHash, isPublic, now, members);
            storageSupplier.get().saveChannel(created);
            channelsByName.put(key, created);
        }

        broadcastInvalidated(key, false);
        eventListener.onChannelCreated(created);
        return ChannelResult.ok(created);
    }

    public ChannelResult joinChannel(UUID playerUuid, String playerName, String channelName, String plainPassword, boolean bypassPrivacy) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.channelsEnabled()) return ChannelResult.of(Status.FEATURE_DISABLED);

        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (existing.isMember(playerUuid)) return ChannelResult.of(Status.ALREADY_MEMBER);

            long now = System.currentTimeMillis();
            boolean hasValidInvite = consumeInviteIfValid(playerUuid, key, now);
            boolean canBypass = bypassPrivacy || hasValidInvite;

            if (!canBypass && !existing.isPublic() && !existing.hasPassword()) {
                return ChannelResult.of(Status.PRIVATE_CHANNEL);
            }
            if (!canBypass && existing.hasPassword() && !PasswordHasher.verify(plainPassword, existing.passwordHash())) {
                return ChannelResult.of(Status.WRONG_PASSWORD);
            }
            if (cfg.maxChannelMembers() > 0 && existing.members().size() >= cfg.maxChannelMembers()) {
                return ChannelResult.of(Status.CHANNEL_FULL);
            }

            ChannelMember member = new ChannelMember(playerUuid, playerName, ChannelRole.MEMBER, false, now);
            storageSupplier.get().saveChannelMember(existing.id(), member);
            updated = existing.withMember(member);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult leaveChannel(UUID playerUuid, String channelName) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isMember(playerUuid)) return ChannelResult.of(Status.NOT_MEMBER);
            if (existing.isOwner(playerUuid)) return ChannelResult.of(Status.OWNER_CANNOT_LEAVE);

            storageSupplier.get().deleteChannelMember(existing.id(), playerUuid);
            updated = existing.withoutMember(playerUuid);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult deleteChannel(UUID actorUuid, String channelName, boolean adminBypass) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel deleted;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!adminBypass && !existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            storageSupplier.get().deleteChannel(existing.id());
            channelsByName.remove(key);
            deleted = existing;
        }

        broadcastInvalidated(key, true);
        eventListener.onChannelDeleted(deleted, actorUuid);
        return ChannelResult.ok(deleted);
    }

    public ChannelResult kickMember(UUID actorUuid, String channelName, UUID targetUuid) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            ChannelMember actor = existing.member(actorUuid).orElse(null);
            ChannelMember target = existing.member(targetUuid).orElse(null);
            if (target == null) return ChannelResult.of(Status.NOT_MEMBER);
            if (actor == null || !actor.role().canManage(target.role())) return ChannelResult.of(Status.NO_PERMISSION);

            storageSupplier.get().deleteChannelMember(existing.id(), targetUuid);
            updated = existing.withoutMember(targetUuid);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult setPassword(UUID actorUuid, String channelName, String newPlainPassword) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            updated = existing.withPasswordHash(PasswordHasher.hash(newPlainPassword));
            storageSupplier.get().saveChannel(updated);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult inviteMember(UUID actorUuid, String actorName, String channelName, UUID targetUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.channelsEnabled()) return ChannelResult.of(Status.FEATURE_DISABLED);
        if (actorUuid.equals(targetUuid)) return ChannelResult.of(Status.SELF_NOT_ALLOWED);

        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel channel;
        ChannelInvite invite;
        synchronized (channelLock) {
            channel = getChannel(key).orElse(null);
            if (channel == null) return ChannelResult.of(Status.NOT_FOUND);
            ChannelMember actor = channel.member(actorUuid).orElse(null);
            if (actor == null || !actor.role().canModerate()) return ChannelResult.of(Status.NO_PERMISSION);
            if (channel.isMember(targetUuid)) return ChannelResult.of(Status.ALREADY_MEMBER);
            if (cfg.maxChannelMembers() > 0 && channel.members().size() >= cfg.maxChannelMembers()) {
                return ChannelResult.of(Status.CHANNEL_FULL);
            }

            long expiresAt = System.currentTimeMillis() + Math.max(10L, cfg.partyInviteExpireSeconds()) * 1_000L;
            invite = new ChannelInvite(channel.id(), channel.name(), actorUuid, actorName, targetUuid, expiresAt);
            invitesByTarget.computeIfAbsent(targetUuid, ignored -> new ConcurrentHashMap<>()).put(key, invite);
        }

        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.ChannelInviteSent(
                    platform.serverId(), channel.id(), channel.name(), actorUuid, actorName, targetUuid, invite.expiresAtMillis()));
        }
        return ChannelResult.invited(channel, invite);
    }

    public ChannelResult toggleMuteMember(UUID actorUuid, String channelName, UUID targetUuid) {
        if (actorUuid.equals(targetUuid)) return ChannelResult.of(Status.SELF_NOT_ALLOWED);
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        boolean nowMuted;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            ChannelMember actor = existing.member(actorUuid).orElse(null);
            ChannelMember target = existing.member(targetUuid).orElse(null);
            if (target == null) return ChannelResult.of(Status.NOT_MEMBER);
            if (actor == null || !actor.role().canManage(target.role())) return ChannelResult.of(Status.NO_PERMISSION);

            ChannelMember nextMember = target.withMuted(!target.muted());
            nowMuted = nextMember.muted();
            storageSupplier.get().saveChannelMember(existing.id(), nextMember);
            updated = existing.withMember(nextMember);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.muted(updated, nowMuted);
    }

    public ChannelResult toggleVisibility(UUID actorUuid, String channelName) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            updated = existing.withPublic(!existing.isPublic());
            storageSupplier.get().saveChannel(updated);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult setMemberRole(UUID actorUuid, String channelName, UUID targetUuid, ChannelRole newRole) {
        if (actorUuid.equals(targetUuid)) return ChannelResult.of(Status.SELF_NOT_ALLOWED);
        if (newRole == null || newRole == ChannelRole.OWNER) return ChannelResult.of(Status.INVALID_ROLE_CHANGE);
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            ChannelMember target = existing.member(targetUuid).orElse(null);
            if (target == null) return ChannelResult.of(Status.NOT_MEMBER);
            if (target.role() == newRole) return ChannelResult.of(Status.INVALID_ROLE_CHANGE);

            ChannelMember nextMember = target.withRole(newRole);
            storageSupplier.get().saveChannelMember(existing.id(), nextMember);
            updated = existing.withMember(nextMember);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult transferOwner(UUID actorUuid, String channelName, UUID newOwnerUuid) {
        if (actorUuid.equals(newOwnerUuid)) return ChannelResult.of(Status.SELF_NOT_ALLOWED);
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (channelLock) {
            CustomChannel existing = getChannel(key).orElse(null);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);
            if (!existing.isMember(newOwnerUuid)) return ChannelResult.of(Status.NOT_MEMBER);

            updated = existing.withOwner(newOwnerUuid);
            storageSupplier.get().saveChannel(updated);
            channelsByName.put(key, updated);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public void applyRemoteChannelInvite(SyncMessage.ChannelInviteSent msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        String key = normalize(msg.channelName());
        if (key == null) return;
        ChannelInvite invite = new ChannelInvite(
                msg.channelId(), msg.channelName(), msg.inviterUuid(), msg.inviterName(),
                msg.targetUuid(), msg.expiresAtMillis());
        invitesByTarget.computeIfAbsent(msg.targetUuid(), ignored -> new ConcurrentHashMap<>()).put(key, invite);
    }

    public void purgeExpiredInvites() {
        long now = System.currentTimeMillis();
        for (Map<String, ChannelInvite> map : invitesByTarget.values()) {
            map.values().removeIf(i -> i.isExpired(now));
        }
    }

    private boolean consumeInviteIfValid(UUID targetUuid, String normalizedChannel, long nowMillis) {
        Map<String, ChannelInvite> map = invitesByTarget.get(targetUuid);
        if (map == null) return false;
        ChannelInvite inv = map.remove(normalizedChannel);
        return inv != null && !inv.isExpired(nowMillis);
    }

    public void applyRemoteChannelInvalidated(SyncMessage.ChannelInvalidated msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        String key = msg.normalizedChannelName();
        if (msg.deleted()) {
            channelsByName.remove(key);
            return;
        }
        storageSupplier.get().loadChannelByName(key)
                .ifPresentOrElse(
                        c -> channelsByName.put(c.normalizedName(), c),
                        () -> channelsByName.remove(key)
                );
    }

    private static String normalize(String name) {
        if (name == null || name.isBlank()) return null;
        return name.trim().toLowerCase(Locale.ROOT);
    }

    private void broadcastInvalidated(String normalizedName, boolean deleted) {
        if (configSupplier.get().proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.ChannelInvalidated(platform.serverId(), normalizedName, deleted));
        }
    }
}
