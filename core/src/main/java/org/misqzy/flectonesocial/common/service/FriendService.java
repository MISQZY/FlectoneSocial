package org.misqzy.flectonesocial.common.service;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.storage.Storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Manages persistent friendships, expiring friend requests, player social settings, and online caches.
 */
public final class FriendService {

    public enum ActionStatus {
        SUCCESS,
        FEATURE_DISABLED,
        SELF_NOT_ALLOWED,
        ALREADY_FRIENDS,
        NOT_FRIENDS,
        ALREADY_REQUESTED,
        AUTO_ACCEPTED,
        REQUEST_NOT_FOUND,
        TARGET_REQUESTS_DISABLED,
        MAX_FRIENDS_REACHED,
        TARGET_MAX_FRIENDS_REACHED
    }

    public record FriendActionResult(ActionStatus status, Friendship friendship, FriendRequest request) {
        public static FriendActionResult of(ActionStatus status) {
            return new FriendActionResult(status, null, null);
        }
    }

    private final Platform platform;
    private final NetworkMessenger messenger;
    private final Supplier<Storage> storageSupplier;
    private final Supplier<SocialFeatureConfig> configSupplier;
    private volatile LimitResolver limitResolver = LimitResolver.DEFAULT;
    private volatile SocialEventListener eventListener = SocialEventListener.NOOP;

    private final Map<UUID, Set<UUID>> friendsCache = new ConcurrentHashMap<>();
    private final Map<UUID, SocialSettings> settingsCache = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, FriendRequest>> incomingRequestsCache = new ConcurrentHashMap<>();

    public FriendService(Platform platform, NetworkMessenger messenger,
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

    /**
     * Loads a player's friends, incoming requests, and settings from storage into cache.
     * Must be invoked asynchronously (off main thread).
     */
    public SocialSettings loadPlayer(UUID playerUuid, String playerName) {
        Storage storage = storageSupplier.get();
        long now = System.currentTimeMillis();

        SocialSettings settings = storage.loadSettings(playerUuid)
                .map(s -> (playerName != null && !playerName.isBlank() && !playerName.equals(s.lastKnownName()))
                        ? s.withLastKnownName(playerName)
                        : s)
                .orElseGet(() -> SocialSettings.defaults(playerUuid, playerName));
        settingsCache.put(playerUuid, settings);
        storage.saveSettings(settings);

        List<Friendship> loaded = storage.loadFriends(playerUuid);
        Set<UUID> set = ConcurrentHashMap.newKeySet();
        for (Friendship f : loaded) {
            set.add(f.other(playerUuid));
        }
        friendsCache.put(playerUuid, set);

        List<FriendRequest> incoming = storage.loadIncomingRequests(playerUuid, now);
        Map<UUID, FriendRequest> reqMap = new ConcurrentHashMap<>();
        for (FriendRequest r : incoming) {
            if (!r.isExpired(now)) reqMap.put(r.senderUuid(), r);
        }
        incomingRequestsCache.put(playerUuid, reqMap);

        return settings;
    }

    public void unloadPlayer(UUID playerUuid) {
        friendsCache.remove(playerUuid);
        settingsCache.remove(playerUuid);
        incomingRequestsCache.remove(playerUuid);
    }

    public SocialSettings getSettings(UUID playerUuid, String fallbackName) {
        return settingsCache.computeIfAbsent(playerUuid, id ->
                storageSupplier.get().loadSettings(id).orElseGet(() -> SocialSettings.defaults(id, fallbackName)));
    }

    public SocialSettings updateSettings(SocialSettings updated) {
        settingsCache.put(updated.uuid(), updated);
        storageSupplier.get().saveSettings(updated);
        return updated;
    }

    public SocialSettings setChatMode(UUID playerUuid, String playerName, ChatMode mode, String activeChannel) {
        SocialSettings current = getSettings(playerUuid, playerName);
        return updateSettings(current.withChatMode(mode, activeChannel));
    }

    public Set<UUID> getFriendUuids(UUID playerUuid) {
        Set<UUID> cached = friendsCache.get(playerUuid);
        if (cached != null) return Collections.unmodifiableSet(cached);

        List<Friendship> loaded = storageSupplier.get().loadFriends(playerUuid);
        Set<UUID> result = ConcurrentHashMap.newKeySet();
        for (Friendship f : loaded) {
            result.add(f.other(playerUuid));
        }
        return Collections.unmodifiableSet(result);
    }

    public boolean areFriends(UUID first, UUID second) {
        if (first == null || second == null || first.equals(second)) return false;
        return getFriendUuids(first).contains(second);
    }

    public Collection<FriendRequest> getIncomingRequests(UUID targetUuid) {
        long now = System.currentTimeMillis();
        Map<UUID, FriendRequest> cached = incomingRequestsCache.get(targetUuid);
        if (cached != null) {
            cached.values().removeIf(r -> r.isExpired(now));
            return List.copyOf(cached.values());
        }
        return storageSupplier.get().loadIncomingRequests(targetUuid, now);
    }

    public Collection<FriendRequest> getOutgoingRequests(UUID senderUuid) {
        long now = System.currentTimeMillis();
        return storageSupplier.get().loadOutgoingRequests(senderUuid, now);
    }

    public Optional<UUID> resolveUuidByName(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        for (SocialSettings s : settingsCache.values()) {
            if (name.equalsIgnoreCase(s.lastKnownName())) return Optional.of(s.uuid());
        }
        return storageSupplier.get().findUuidByName(name);
    }

    public String resolveName(UUID uuid) {
        SocialSettings cached = settingsCache.get(uuid);
        if (cached != null && !cached.lastKnownName().isBlank()) return cached.lastKnownName();
        return storageSupplier.get().findNameByUuid(uuid).orElse(uuid.toString().substring(0, 8));
    }

    public FriendActionResult sendRequest(UUID senderUuid, String senderName, UUID targetUuid, String targetName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (senderUuid.equals(targetUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);

        if (areFriends(senderUuid, targetUuid)) {
            return FriendActionResult.of(ActionStatus.ALREADY_FRIENDS);
        }

        Set<UUID> senderFriends = getFriendUuids(senderUuid);
        int senderMax = limitResolver.maxFriends(senderUuid, cfg.maxFriends());
        if (senderMax > 0 && senderFriends.size() >= senderMax) {
            return FriendActionResult.of(ActionStatus.MAX_FRIENDS_REACHED);
        }

        SocialSettings targetSettings = getSettings(targetUuid, targetName);
        if (!targetSettings.friendRequestsEnabled()) {
            return FriendActionResult.of(ActionStatus.TARGET_REQUESTS_DISABLED);
        }

        Set<UUID> targetFriends = getFriendUuids(targetUuid);
        int targetMax = limitResolver.maxFriends(targetUuid, cfg.maxFriends());
        if (targetMax > 0 && targetFriends.size() >= targetMax) {
            return FriendActionResult.of(ActionStatus.TARGET_MAX_FRIENDS_REACHED);
        }

        long now = System.currentTimeMillis();
        Storage storage = storageSupplier.get();

        // If target already sent us a request, accept it automatically!
        List<FriendRequest> myIncoming = new ArrayList<>(getIncomingRequests(senderUuid));
        Optional<FriendRequest> reverse = myIncoming.stream()
                .filter(r -> r.senderUuid().equals(targetUuid) && !r.isExpired(now))
                .findFirst();
        if (reverse.isPresent()) {
            FriendActionResult accepted = acceptRequest(senderUuid, senderName, targetUuid);
            if (accepted.status() == ActionStatus.SUCCESS) {
                return new FriendActionResult(ActionStatus.AUTO_ACCEPTED, accepted.friendship(), reverse.get());
            }
            return accepted;
        }

        // Check duplicate outgoing request
        List<FriendRequest> outgoing = storage.loadOutgoingRequests(senderUuid, now);
        boolean alreadyPending = outgoing.stream()
                .anyMatch(r -> r.targetUuid().equals(targetUuid) && !r.isExpired(now));
        if (alreadyPending) {
            return FriendActionResult.of(ActionStatus.ALREADY_REQUESTED);
        }

        long expiresAt = now + Math.max(10L, cfg.friendRequestExpireSeconds()) * 1_000L;
        FriendRequest request = new FriendRequest(senderUuid, senderName, targetUuid, targetName, now, expiresAt);
        storage.saveFriendRequest(request);
        incomingRequestsCache.computeIfAbsent(targetUuid, ignored -> new ConcurrentHashMap<>()).put(senderUuid, request);

        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.FriendRequestSent(
                    platform.serverId(), senderUuid, senderName, targetUuid, targetName, expiresAt));
        }

        return new FriendActionResult(ActionStatus.SUCCESS, null, request);
    }

    public FriendActionResult acceptRequest(UUID accepterUuid, String accepterName, UUID requesterUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (accepterUuid.equals(requesterUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);

        long now = System.currentTimeMillis();
        Optional<FriendRequest> found = getIncomingRequests(accepterUuid).stream()
                .filter(r -> r.senderUuid().equals(requesterUuid) && !r.isExpired(now))
                .findFirst();
        if (found.isEmpty()) {
            return FriendActionResult.of(ActionStatus.REQUEST_NOT_FOUND);
        }

        int accepterMax = limitResolver.maxFriends(accepterUuid, cfg.maxFriends());
        if (accepterMax > 0 && getFriendUuids(accepterUuid).size() >= accepterMax) {
            return FriendActionResult.of(ActionStatus.MAX_FRIENDS_REACHED);
        }
        int requesterMax = limitResolver.maxFriends(requesterUuid, cfg.maxFriends());
        if (requesterMax > 0 && getFriendUuids(requesterUuid).size() >= requesterMax) {
            return FriendActionResult.of(ActionStatus.TARGET_MAX_FRIENDS_REACHED);
        }

        Storage storage = storageSupplier.get();
        storage.deleteFriendRequest(requesterUuid, accepterUuid);
        storage.deleteFriendRequest(accepterUuid, requesterUuid);
        removeIncomingFromCache(accepterUuid, requesterUuid);
        removeIncomingFromCache(requesterUuid, accepterUuid);

        Friendship friendship = Friendship.of(accepterUuid, requesterUuid, now);
        storage.saveFriendship(friendship);
        addFriendshipToCache(accepterUuid, requesterUuid);

        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.FriendAccepted(
                    platform.serverId(), accepterUuid, accepterName, requesterUuid, now));
        }
        eventListener.onFriendAdded(friendship, accepterUuid);

        return new FriendActionResult(ActionStatus.SUCCESS, friendship, found.get());
    }

    public FriendActionResult denyRequest(UUID targetUuid, UUID requesterUuid) {
        Storage storage = storageSupplier.get();
        boolean removedDb = storage.deleteFriendRequest(requesterUuid, targetUuid);
        boolean removedCache = removeIncomingFromCache(targetUuid, requesterUuid);
        if (!removedDb && !removedCache) {
            return FriendActionResult.of(ActionStatus.REQUEST_NOT_FOUND);
        }
        return FriendActionResult.of(ActionStatus.SUCCESS);
    }

    public FriendActionResult removeFriend(UUID actorUuid, UUID targetUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (actorUuid.equals(targetUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);

        Storage storage = storageSupplier.get();
        boolean deleted = storage.deleteFriendship(actorUuid, targetUuid);
        removeFriendshipFromCache(actorUuid, targetUuid);
        if (!deleted) {
            return FriendActionResult.of(ActionStatus.NOT_FRIENDS);
        }

        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.FriendRemoved(platform.serverId(), actorUuid, targetUuid));
        }
        eventListener.onFriendRemoved(actorUuid, targetUuid);
        return FriendActionResult.of(ActionStatus.SUCCESS);
    }

    public void applyRemoteFriendRequest(SyncMessage.FriendRequestSent msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        FriendRequest req = new FriendRequest(
                msg.senderUuid(), msg.senderName(), msg.targetUuid(), msg.targetName(),
                System.currentTimeMillis(), msg.expiresAtMillis());
        incomingRequestsCache.computeIfAbsent(msg.targetUuid(), ignored -> new ConcurrentHashMap<>())
                .put(msg.senderUuid(), req);
    }

    public void applyRemoteFriendAccepted(SyncMessage.FriendAccepted msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        removeIncomingFromCache(msg.accepterUuid(), msg.requesterUuid());
        removeIncomingFromCache(msg.requesterUuid(), msg.accepterUuid());
        addFriendshipToCache(msg.accepterUuid(), msg.requesterUuid());
    }

    public void applyRemoteFriendRemoved(SyncMessage.FriendRemoved msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        removeFriendshipFromCache(msg.actorUuid(), msg.targetUuid());
    }

    public void purgeExpiredRequests() {
        long now = System.currentTimeMillis();
        for (Map<UUID, FriendRequest> map : incomingRequestsCache.values()) {
            map.values().removeIf(r -> r.isExpired(now));
        }
        storageSupplier.get().purgeExpiredFriendRequests(now);
    }

    private void addFriendshipToCache(UUID a, UUID b) {
        Set<UUID> aSet = friendsCache.get(a);
        if (aSet != null) aSet.add(b);
        Set<UUID> bSet = friendsCache.get(b);
        if (bSet != null) bSet.add(a);
    }

    private void removeFriendshipFromCache(UUID a, UUID b) {
        Set<UUID> aSet = friendsCache.get(a);
        if (aSet != null) aSet.remove(b);
        Set<UUID> bSet = friendsCache.get(b);
        if (bSet != null) bSet.remove(a);
    }

    private boolean removeIncomingFromCache(UUID target, UUID sender) {
        Map<UUID, FriendRequest> map = incomingRequestsCache.get(target);
        return map != null && map.remove(sender) != null;
    }
}
