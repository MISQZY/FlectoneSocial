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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Manages persistent player-created custom chat rooms/channels with optional passwords,
 * tags, moderation roles, and cross-server invalidation.
 */
public final class ChannelService {

    /** SQL schema max column widths (`channels.name VARCHAR(64)`, `channels.tag VARCHAR(32)`). */
    public static final int MAX_SQL_NAME_LENGTH = 64;
    public static final int MAX_SQL_TAG_LENGTH = 32;

    private static final Pattern NAME_CHARS = Pattern.compile("^[\\p{L}\\p{N}_\\-]+$");
    private static final Pattern TAG_CHARS = Pattern.compile("^[\\p{L}\\p{N}_\\-!?.&+()]+$");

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
        INVALID_ROLE_CHANGE,
        STORAGE_ERROR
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
    private volatile BiConsumer<String, String> onChannelRenamed = (oldName, newName) -> {};

    private static final int LOCK_STRIPES = 64;

    private final Map<String, CustomChannel> channelsByName = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> channelsByPlayer = new ConcurrentHashMap<>();
    private final ExpiringInviteStore<String, ChannelInvite> inviteStore = new ExpiringInviteStore<>();
    private final Object[] channelLocks = createLockStripes();
    private final Object createOwnerLock = new Object();

    private static Object[] createLockStripes() {
        Object[] locks = new Object[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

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

    public void setOnChannelRenamed(BiConsumer<String, String> callback) {
        this.onChannelRenamed = callback == null ? (oldName, newName) -> {} : callback;
    }

    public void loadAllFromStorage() {
        List<CustomChannel> all = storageSupplier.get().loadAllChannels();
        Map<String, CustomChannel> freshChannels = new LinkedHashMap<>(all.size());
        Map<UUID, Set<String>> freshByPlayer = new LinkedHashMap<>();
        for (CustomChannel channel : all) {
            String key = channel.normalizedName();
            freshChannels.put(key, channel);
            for (UUID member : channel.members().keySet()) {
                freshByPlayer.computeIfAbsent(member, ignored -> ConcurrentHashMap.newKeySet()).add(key);
            }
        }
        synchronized (createOwnerLock) {
            channelsByName.putAll(freshChannels);
            channelsByName.keySet().retainAll(freshChannels.keySet());
            channelsByPlayer.putAll(freshByPlayer);
            channelsByPlayer.keySet().retainAll(freshByPlayer.keySet());
        }
    }

    /**
     * Non-blocking cache-backed channel lookup. All existing channels are loaded into memory
     * on startup and kept in sync via {@link SyncMessage.ChannelInvalidated}.
     */
    public Optional<CustomChannel> getChannel(String name) {
        String key = normalize(name);
        if (key == null) return Optional.empty();
        return Optional.ofNullable(channelsByName.get(key));
    }

    /** Explicit storage refresh for a specific channel name (must be called off main thread). */
    public Optional<CustomChannel> refreshChannel(String name) {
        String key = normalize(name);
        if (key == null) return Optional.empty();
        synchronized (lockFor(key)) {
            Optional<CustomChannel> loaded = storageSupplier.get().loadChannelByName(key);
            loaded.ifPresentOrElse(
                    c -> putChannelIndexed(c.normalizedName(), c, channelsByName.get(c.normalizedName())),
                    () -> removeChannelIndexed(key)
            );
            return loaded;
        }
    }

    public Collection<CustomChannel> getAllChannels() {
        return List.copyOf(channelsByName.values());
    }

    public List<CustomChannel> getChannelsOf(UUID playerUuid) {
        if (playerUuid == null) return List.of();
        Set<String> keys = channelsByPlayer.get(playerUuid);
        if (keys == null || keys.isEmpty()) return List.of();
        List<CustomChannel> result = new ArrayList<>(keys.size());
        for (String key : keys) {
            CustomChannel ch = channelsByName.get(key);
            if (ch != null && ch.isMember(playerUuid)) {
                result.add(ch);
            }
        }
        return result;
    }

    public List<CustomChannel> getPublicChannels() {
        return channelsByName.values().stream()
                .filter(CustomChannel::isPublic)
                .toList();
    }

    public List<CustomChannel> getModeratedChannelsOf(UUID playerUuid) {
        return getChannelsOf(playerUuid).stream()
                .filter(c -> c.member(playerUuid).map(m -> m.role().canModerate()).orElse(false))
                .toList();
    }

    public List<ChannelInvite> getInvitesFor(UUID targetUuid) {
        long now = System.currentTimeMillis();
        return inviteStore.getAllValid(
                targetUuid,
                now,
                i -> i.isExpired(now),
                i -> channelsByName.containsKey(i.channelName().toLowerCase(Locale.ROOT)));
    }

    public ChannelResult createChannel(UUID ownerUuid, String ownerName, String rawName, String rawTag,
                                       String plainPassword, boolean isPublic) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.channelsEnabled()) return ChannelResult.of(Status.FEATURE_DISABLED);
        if (rawName == null) return ChannelResult.of(Status.INVALID_NAME);

        String name = rawName.trim();
        int maxNameLen = Math.min(Math.max(2, cfg.maxChannelNameLength()), MAX_SQL_NAME_LENGTH);
        if (name.length() < 2 || name.length() > maxNameLen || !NAME_CHARS.matcher(name).matches()) {
            return ChannelResult.of(Status.INVALID_NAME);
        }
        String key = name.toLowerCase(Locale.ROOT);

        String tag = (rawTag == null || rawTag.isBlank()) ? name : rawTag.trim();
        if (!TAG_CHARS.matcher(tag).matches()) {
            return ChannelResult.of(Status.INVALID_NAME);
        }
        int maxTagLen = Math.min(Math.max(1, cfg.maxChannelTagLength()), MAX_SQL_TAG_LENGTH);
        if (tag.length() > maxTagLen) {
            tag = tag.substring(0, maxTagLen);
        }

        // Hash password outside lock (PBKDF2 is CPU-intensive)
        String passwordHash = PasswordHasher.hash(plainPassword);
        int maxOwned = limitResolver.maxChannelsOwned(ownerUuid, cfg.maxChannelsPerPlayer());

        CustomChannel created;
        synchronized (createOwnerLock) {
            synchronized (lockFor(key)) {
                if (channelsByName.containsKey(key) || storageSupplier.get().loadChannelByName(key).isPresent()) {
                    return ChannelResult.of(Status.ALREADY_EXISTS);
                }
                long ownedCount = channelsByName.values().stream().filter(c -> c.isOwner(ownerUuid)).count();
                if (maxOwned > 0 && ownedCount >= maxOwned) {
                    return ChannelResult.of(Status.MAX_CHANNELS_OWNED);
                }

                long now = System.currentTimeMillis();
                UUID id = UUID.randomUUID();
                Map<UUID, ChannelMember> members = new LinkedHashMap<>();
                members.put(ownerUuid, new ChannelMember(ownerUuid, ownerName, ChannelRole.OWNER, false, now));
                created = new CustomChannel(id, name, tag, ownerUuid, passwordHash, isPublic, now, members);
                if (!storageSupplier.get().saveChannel(created)) {
                    if (storageSupplier.get().loadChannelByName(key).isPresent()) {
                        return ChannelResult.of(Status.ALREADY_EXISTS);
                    }
                    return ChannelResult.of(Status.STORAGE_ERROR);
                }
                putChannelIndexed(key, created, null);
            }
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

        // Pre-verify password outside lock against cached snapshot so PBKDF2 does not block channel lock
        CustomChannel snapshot = channelsByName.get(key);
        if (snapshot == null) return ChannelResult.of(Status.NOT_FOUND);
        boolean passwordMatches = !snapshot.hasPassword()
                || PasswordHasher.verify(plainPassword, snapshot.passwordHash());
        String verifiedHash = snapshot.passwordHash();

        CustomChannel updated;
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (existing.isMember(playerUuid)) return ChannelResult.of(Status.ALREADY_MEMBER);

            long now = System.currentTimeMillis();
            boolean hasValidInvite = hasValidInvite(playerUuid, key, now);
            boolean canBypass = bypassPrivacy || hasValidInvite;

            // Private channels are invite-only even if they also have a password configured
            if (!canBypass && !existing.isPublic()) {
                return ChannelResult.of(Status.PRIVATE_CHANNEL);
            }
            if (!canBypass && existing.hasPassword()) {
                boolean valid = verifiedHash != null && verifiedHash.equals(existing.passwordHash())
                        ? passwordMatches
                        : PasswordHasher.verify(plainPassword, existing.passwordHash());
                if (!valid) {
                    return ChannelResult.of(Status.WRONG_PASSWORD);
                }
            }
            if (cfg.maxChannelMembers() > 0 && existing.members().size() >= cfg.maxChannelMembers()) {
                return ChannelResult.of(Status.CHANNEL_FULL);
            }

            ChannelMember member = new ChannelMember(playerUuid, playerName, ChannelRole.MEMBER, false, now);
            if (!storageSupplier.get().saveChannelMember(existing.id(), member)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }

            // Consume invite only after member has been persisted successfully
            if (hasValidInvite) {
                inviteStore.remove(playerUuid, key);
            }
            updated = existing.withMember(member);
            putChannelIndexed(key, updated, existing);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult leaveChannel(UUID playerUuid, String channelName) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isMember(playerUuid)) return ChannelResult.of(Status.NOT_MEMBER);
            if (existing.isOwner(playerUuid)) return ChannelResult.of(Status.OWNER_CANNOT_LEAVE);

            if (!storageSupplier.get().deleteChannelMember(existing.id(), playerUuid)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
            updated = existing.withoutMember(playerUuid);
            putChannelIndexed(key, updated, existing);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult deleteChannel(UUID actorUuid, String channelName, boolean adminBypass) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel deleted;
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!adminBypass && !existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            if (!storageSupplier.get().deleteChannel(existing.id())) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
            removeChannelIndexed(key);
            deleted = existing;
        }

        broadcastInvalidated(key, true);
        eventListener.onChannelDeleted(deleted, actorUuid);
        return ChannelResult.ok(deleted);
    }

    public ChannelResult kickMember(UUID actorUuid, String channelName, UUID targetUuid) {
        if (actorUuid.equals(targetUuid)) return ChannelResult.of(Status.SELF_NOT_ALLOWED);
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        CustomChannel updated;
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            ChannelMember actor = existing.member(actorUuid).orElse(null);
            ChannelMember target = existing.member(targetUuid).orElse(null);
            if (target == null) return ChannelResult.of(Status.NOT_MEMBER);
            if (actor == null || !actor.role().canManage(target.role())) return ChannelResult.of(Status.NO_PERMISSION);

            if (!storageSupplier.get().deleteChannelMember(existing.id(), targetUuid)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
            updated = existing.withoutMember(targetUuid);
            putChannelIndexed(key, updated, existing);
        }

        broadcastInvalidated(key, false);
        return ChannelResult.ok(updated);
    }

    public ChannelResult renameChannel(UUID actorUuid, String oldChannelName, String rawNewName, String rawNewTag) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.channelsEnabled()) return ChannelResult.of(Status.FEATURE_DISABLED);

        String oldKey = normalize(oldChannelName);
        if (oldKey == null) return ChannelResult.of(Status.NOT_FOUND);
        if (rawNewName == null || rawNewName.isBlank()) return ChannelResult.of(Status.INVALID_NAME);

        String newName = rawNewName.trim();
        int maxNameLen = Math.min(Math.max(2, cfg.maxChannelNameLength()), MAX_SQL_NAME_LENGTH);
        if (newName.length() < 2 || newName.length() > maxNameLen || !NAME_CHARS.matcher(newName).matches()) {
            return ChannelResult.of(Status.INVALID_NAME);
        }
        String newKey = newName.toLowerCase(Locale.ROOT);

        int maxTagLen = Math.min(Math.max(1, cfg.maxChannelTagLength()), MAX_SQL_TAG_LENGTH);
        String explicitTag = null;
        if (rawNewTag != null && !rawNewTag.isBlank()) {
            String trimmedTag = rawNewTag.trim();
            if (!TAG_CHARS.matcher(trimmedTag).matches()) {
                return ChannelResult.of(Status.INVALID_NAME);
            }
            explicitTag = trimmedTag.length() > maxTagLen ? trimmedTag.substring(0, maxTagLen) : trimmedTag;
        }

        CustomChannel updated;
        String previousName;
        int oldStripe = stripeIndex(oldKey);
        int newStripe = stripeIndex(newKey);
        Object firstStripeLock = channelLocks[Math.min(oldStripe, newStripe)];
        Object secondStripeLock = channelLocks[Math.max(oldStripe, newStripe)];
        synchronized (createOwnerLock) {
            synchronized (firstStripeLock) {
                synchronized (secondStripeLock) {
                    CustomChannel existing = channelsByName.get(oldKey);
                    if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
                    if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

                    if (!newKey.equals(oldKey)
                            && (channelsByName.containsKey(newKey) || storageSupplier.get().loadChannelByName(newKey).isPresent())) {
                        return ChannelResult.of(Status.ALREADY_EXISTS);
                    }

                    String resolvedTag;
                    if (explicitTag != null) {
                        resolvedTag = explicitTag;
                    } else if (existing.tag().equals(existing.name())) {
                        resolvedTag = newName.length() > maxTagLen ? newName.substring(0, maxTagLen) : newName;
                    } else {
                        resolvedTag = existing.tag();
                    }

                    previousName = existing.name();
                    updated = existing.withNameAndTag(newName, resolvedTag);
                    if (!storageSupplier.get().saveChannelMetadata(updated)) {
                        return ChannelResult.of(Status.STORAGE_ERROR);
                    }
                    if (!newKey.equals(oldKey)) {
                        removeChannelIndexed(oldKey);
                        migrateInvites(oldKey, newKey, updated.name());
                    }
                    putChannelIndexed(newKey, updated, newKey.equals(oldKey) ? existing : null);
                    storageSupplier.get().renameActiveChannel(oldKey, updated.name());
                }
            }
        }

        onChannelRenamed.accept(previousName, updated.name());
        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.ChannelRenamed(platform.serverId(), oldKey, updated.name(), updated.tag()));
        }
        return ChannelResult.ok(updated);
    }

    public ChannelResult setPassword(UUID actorUuid, String channelName, String newPlainPassword) {
        String key = normalize(channelName);
        if (key == null) return ChannelResult.of(Status.NOT_FOUND);

        // Hash outside lock
        String hashed = PasswordHasher.hash(newPlainPassword);

        CustomChannel updated;
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            updated = existing.withPasswordHash(hashed);
            if (!storageSupplier.get().saveChannelMetadata(updated)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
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
        synchronized (lockFor(key)) {
            channel = channelsByName.get(key);
            if (channel == null) return ChannelResult.of(Status.NOT_FOUND);
            ChannelMember actor = channel.member(actorUuid).orElse(null);
            if (actor == null || !actor.role().canModerate()) return ChannelResult.of(Status.NO_PERMISSION);
            if (channel.isMember(targetUuid)) return ChannelResult.of(Status.ALREADY_MEMBER);
            if (cfg.maxChannelMembers() > 0 && channel.members().size() >= cfg.maxChannelMembers()) {
                return ChannelResult.of(Status.CHANNEL_FULL);
            }

            long expiresAt = System.currentTimeMillis() + Math.max(10L, cfg.channelInviteExpireSeconds()) * 1_000L;
            invite = new ChannelInvite(channel.id(), channel.name(), actorUuid, actorName, targetUuid, expiresAt);
            inviteStore.put(targetUuid, key, invite);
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
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            ChannelMember actor = existing.member(actorUuid).orElse(null);
            ChannelMember target = existing.member(targetUuid).orElse(null);
            if (target == null) return ChannelResult.of(Status.NOT_MEMBER);
            if (actor == null || !actor.role().canManage(target.role())) return ChannelResult.of(Status.NO_PERMISSION);

            ChannelMember nextMember = target.withMuted(!target.muted());
            nowMuted = nextMember.muted();
            if (!storageSupplier.get().saveChannelMember(existing.id(), nextMember)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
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
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            updated = existing.withPublic(!existing.isPublic());
            if (!storageSupplier.get().saveChannelMetadata(updated)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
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
        synchronized (lockFor(key)) {
            CustomChannel existing = channelsByName.get(key);
            if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
            if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);

            ChannelMember target = existing.member(targetUuid).orElse(null);
            if (target == null) return ChannelResult.of(Status.NOT_MEMBER);
            if (target.role() == newRole) return ChannelResult.of(Status.INVALID_ROLE_CHANGE);

            ChannelMember nextMember = target.withRole(newRole);
            if (!storageSupplier.get().saveChannelMember(existing.id(), nextMember)) {
                return ChannelResult.of(Status.STORAGE_ERROR);
            }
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

        SocialFeatureConfig cfg = configSupplier.get();
        int maxOwned = limitResolver.maxChannelsOwned(newOwnerUuid, cfg.maxChannelsPerPlayer());

        CustomChannel updated;
        synchronized (createOwnerLock) {
            synchronized (lockFor(key)) {
                CustomChannel existing = channelsByName.get(key);
                if (existing == null) return ChannelResult.of(Status.NOT_FOUND);
                if (!existing.isOwner(actorUuid)) return ChannelResult.of(Status.NO_PERMISSION);
                if (!existing.isMember(newOwnerUuid)) return ChannelResult.of(Status.NOT_MEMBER);

                long targetOwned = channelsByName.values().stream().filter(c -> c.isOwner(newOwnerUuid)).count();
                if (maxOwned > 0 && targetOwned >= maxOwned) {
                    return ChannelResult.of(Status.MAX_CHANNELS_OWNED);
                }

                updated = existing.withOwner(newOwnerUuid);
                if (!storageSupplier.get().saveChannel(updated)) {
                    return ChannelResult.of(Status.STORAGE_ERROR);
                }
                channelsByName.put(key, updated);
            }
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
        inviteStore.put(msg.targetUuid(), key, invite);
    }

    public void purgeExpiredInvites() {
        long now = System.currentTimeMillis();
        inviteStore.purgeExpired(
                i -> i.isExpired(now),
                i -> channelsByName.containsKey(i.channelName().toLowerCase(Locale.ROOT)));
    }

    private boolean hasValidInvite(UUID targetUuid, String normalizedChannel, long nowMillis) {
        return inviteStore.getValid(targetUuid, normalizedChannel, nowMillis, i -> i.isExpired(nowMillis)) != null;
    }

    public void applyRemoteChannelInvalidated(SyncMessage.ChannelInvalidated msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        String key = msg.normalizedChannelName();
        if (msg.deleted()) {
            synchronized (lockFor(key)) {
                removeChannelIndexed(key);
            }
            return;
        }
        refreshChannel(key);
    }

    public void applyRemoteChannelRenamed(SyncMessage.ChannelRenamed msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        String oldKey = normalize(msg.oldNormalizedName());
        String newKey = normalize(msg.newName());
        if (oldKey != null && !oldKey.equals(newKey)) {
            synchronized (lockFor(oldKey)) {
                removeChannelIndexed(oldKey);
            }
            if (newKey != null) {
                migrateInvites(oldKey, newKey, msg.newName());
            }
        }
        if (newKey != null) {
            refreshChannel(newKey);
        }
    }

    private void migrateInvites(String oldKey, String newKey, String newChannelName) {
        inviteStore.migrateKey(oldKey, newKey, oldInvite -> new ChannelInvite(
                oldInvite.channelId(), newChannelName, oldInvite.inviterUuid(),
                oldInvite.inviterName(), oldInvite.targetUuid(), oldInvite.expiresAtMillis()));
    }

    private void putChannelIndexed(String key, CustomChannel channel, CustomChannel previous) {
        channelsByName.put(key, channel);
        if (previous != null) {
            for (UUID oldMember : previous.members().keySet()) {
                if (!channel.isMember(oldMember)) {
                    removePlayerChannelIndex(oldMember, key);
                }
            }
        }
        for (UUID member : channel.members().keySet()) {
            channelsByPlayer.compute(member, (ignored, set) -> {
                Set<String> target = set != null ? set : ConcurrentHashMap.newKeySet();
                target.add(key);
                return target;
            });
        }
    }

    private void removeChannelIndexed(String key) {
        CustomChannel removed = channelsByName.remove(key);
        if (removed != null) {
            for (UUID member : removed.members().keySet()) {
                removePlayerChannelIndex(member, key);
            }
        }
    }

    private void removePlayerChannelIndex(UUID playerUuid, String key) {
        channelsByPlayer.computeIfPresent(playerUuid, (ignored, set) -> {
            set.remove(key);
            return set.isEmpty() ? null : set;
        });
    }

    private int stripeIndex(String normalizedName) {
        return Math.floorMod(normalizedName.hashCode(), LOCK_STRIPES);
    }

    private Object lockFor(String normalizedName) {
        return channelLocks[stripeIndex(normalizedName)];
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
