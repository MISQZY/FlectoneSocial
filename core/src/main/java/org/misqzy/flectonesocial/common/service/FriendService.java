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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Manages persistent friendships, expiring friend requests, player social settings, and online caches.
 */
public final class FriendService {

    private static final int MAX_NAME_CACHE_SIZE = 4_096;
    private static final int LOCK_STRIPES = 64;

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
        TARGET_MAX_FRIENDS_REACHED,
        STORAGE_ERROR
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
    private final Map<UUID, Map<UUID, FriendRequest>> outgoingRequestsCache = new ConcurrentHashMap<>();
    private final Map<String, UUID> uuidByLowerName = new ConcurrentHashMap<>();
    private final Object nameCacheLock = new Object();
    private final Map<UUID, String> nameCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, String> eldest) {
            if (size() > MAX_NAME_CACHE_SIZE) {
                String oldName = eldest.getValue();
                if (oldName != null) {
                    uuidByLowerName.remove(oldName.toLowerCase(Locale.ROOT), eldest.getKey());
                }
                return true;
            }
            return false;
        }
    };
    private final Map<UUID, Long> loadGeneration = new ConcurrentHashMap<>();
    private final AtomicLong generationCounter = new AtomicLong();
    private final Object[] friendLocks = createLockStripes();

    private static Object[] createLockStripes() {
        Object[] locks = new Object[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    private Object lockForPlayer(UUID playerUuid) {
        return friendLocks[Math.floorMod(playerUuid.hashCode(), LOCK_STRIPES)];
    }

    private <T> T withPairLock(UUID first, UUID second, Supplier<T> action) {
        int s1 = Math.floorMod(first.hashCode(), LOCK_STRIPES);
        int s2 = Math.floorMod(second.hashCode(), LOCK_STRIPES);
        if (s1 == s2) {
            synchronized (friendLocks[s1]) {
                return action.get();
            }
        }
        Object outer = friendLocks[Math.min(s1, s2)];
        Object inner = friendLocks[Math.max(s1, s2)];
        synchronized (outer) {
            synchronized (inner) {
                return action.get();
            }
        }
    }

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
     * Loads a player's friends, incoming/outgoing requests, and settings from storage into cache.
     * Must be invoked asynchronously (off main thread).
     */
    public SocialSettings loadPlayer(UUID playerUuid, String playerName) {
        long gen;
        synchronized (lockForPlayer(playerUuid)) {
            gen = generationCounter.incrementAndGet();
            loadGeneration.put(playerUuid, gen);
        }

        Storage storage = storageSupplier.get();
        long now = System.currentTimeMillis();

        Optional<SocialSettings> existingSettings = storage.loadSettings(playerUuid);
        SocialSettings settings;
        boolean needsSave;
        if (existingSettings.isPresent()) {
            SocialSettings loadedSettings = existingSettings.get();
            if (playerName != null && !playerName.isBlank() && !playerName.equals(loadedSettings.lastKnownName())) {
                settings = loadedSettings.withLastKnownName(playerName);
                needsSave = true;
            } else {
                settings = loadedSettings;
                needsSave = false;
            }
        } else {
            settings = SocialSettings.defaults(playerUuid, playerName);
            needsSave = true;
        }
        if (needsSave) {
            storage.saveSettings(settings);
        }

        List<Friendship> loaded = storage.loadFriends(playerUuid);
        Set<UUID> set = ConcurrentHashMap.newKeySet();
        List<UUID> missingNames = new ArrayList<>();
        for (Friendship f : loaded) {
            UUID friendId = f.other(playerUuid);
            set.add(friendId);
            if (getCachedName(friendId) == null) {
                missingNames.add(friendId);
            }
        }
        if (!missingNames.isEmpty()) {
            Map<UUID, String> resolved = storage.findNamesByUuids(missingNames);
            resolved.forEach(this::rememberName);
        }

        List<FriendRequest> incoming = storage.loadIncomingRequests(playerUuid, now);
        Map<UUID, FriendRequest> inMap = new ConcurrentHashMap<>();
        for (FriendRequest r : incoming) {
            if (!r.isExpired(now)) inMap.put(r.senderUuid(), r);
        }

        List<FriendRequest> outgoing = storage.loadOutgoingRequests(playerUuid, now);
        Map<UUID, FriendRequest> outMap = new ConcurrentHashMap<>();
        for (FriendRequest r : outgoing) {
            if (!r.isExpired(now)) outMap.put(r.targetUuid(), r);
        }

        // Guard against race where unloadPlayer() ran while async loadPlayer() was in flight
        synchronized (lockForPlayer(playerUuid)) {
            Long activeGen = loadGeneration.get(playerUuid);
            if (activeGen == null || activeGen != gen) {
                return settings;
            }
            settingsCache.put(playerUuid, settings);
            friendsCache.put(playerUuid, set);
            incomingRequestsCache.put(playerUuid, inMap);
            outgoingRequestsCache.put(playerUuid, outMap);
        }
        rememberName(playerUuid, settings.lastKnownName());

        return settings;
    }

    public void unloadPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        synchronized (lockForPlayer(playerUuid)) {
            loadGeneration.remove(playerUuid);
            friendsCache.remove(playerUuid);
            settingsCache.remove(playerUuid);
            incomingRequestsCache.remove(playerUuid);
            outgoingRequestsCache.remove(playerUuid);
        }
    }

    /** Clears all in-memory caches (e.g. when reconnecting to a different storage backend). */
    public void clearCaches() {
        loadGeneration.clear();
        friendsCache.clear();
        settingsCache.clear();
        incomingRequestsCache.clear();
        outgoingRequestsCache.clear();
        synchronized (nameCacheLock) {
            nameCache.clear();
            uuidByLowerName.clear();
        }
    }

    /** Returns {@code true} if the player's friend set is currently loaded in cache. */
    public boolean hasCachedFriends(UUID playerUuid) {
        return playerUuid != null && friendsCache.containsKey(playerUuid);
    }

    /** Non-blocking cache-only settings lookup for hot paths (chat, formatting, PAPI). */
    public Optional<SocialSettings> getCachedSettings(UUID playerUuid) {
        return playerUuid == null ? Optional.empty() : Optional.ofNullable(settingsCache.get(playerUuid));
    }

    /** Non-blocking cache-only friends lookup for hot paths (chat, formatting, PAPI, tab-complete). */
    public Set<UUID> getCachedFriendUuids(UUID playerUuid) {
        if (playerUuid == null) return Set.of();
        Set<UUID> cached = friendsCache.get(playerUuid);
        return cached == null ? Set.of() : Collections.unmodifiableSet(cached);
    }

    /** Non-blocking cache-only friendship check for hot paths (relational tags, PAPI). */
    public boolean areFriendsCached(UUID first, UUID second) {
        if (first == null || second == null || first.equals(second)) return false;
        Set<UUID> firstFriends = friendsCache.get(first);
        if (firstFriends != null) return firstFriends.contains(second);
        Set<UUID> secondFriends = friendsCache.get(second);
        return secondFriends != null && secondFriends.contains(first);
    }

    /** Non-blocking cache-only outgoing requests lookup for tab-complete. */
    public Collection<FriendRequest> getCachedOutgoingRequests(UUID senderUuid) {
        if (senderUuid == null) return List.of();
        Map<UUID, FriendRequest> cached = outgoingRequestsCache.get(senderUuid);
        if (cached == null) return List.of();
        long now = System.currentTimeMillis();
        cached.values().removeIf(r -> r.isExpired(now));
        return List.copyOf(cached.values());
    }

    /** Non-blocking cache-only incoming requests lookup for tab-complete. */
    public Collection<FriendRequest> getCachedIncomingRequests(UUID targetUuid) {
        if (targetUuid == null) return List.of();
        Map<UUID, FriendRequest> cached = incomingRequestsCache.get(targetUuid);
        if (cached == null) return List.of();
        long now = System.currentTimeMillis();
        cached.values().removeIf(r -> r.isExpired(now));
        return List.copyOf(cached.values());
    }

    /** Non-blocking cache-only name lookup for tab-complete. */
    public String resolveCachedName(UUID uuid) {
        if (uuid == null) return "";
        SocialSettings cached = settingsCache.get(uuid);
        if (cached != null && !cached.lastKnownName().isBlank()) return cached.lastKnownName();
        String known = getCachedName(uuid);
        if (known != null && !known.isBlank()) return known;
        return uuid.toString().substring(0, 8);
    }

    public SocialSettings getSettings(UUID playerUuid, String fallbackName) {
        SocialSettings cached = settingsCache.get(playerUuid);
        if (cached != null) return cached;
        // Do not permanently cache offline players in settingsCache (prevents unbounded growth)
        SocialSettings loaded = storageSupplier.get().loadSettings(playerUuid)
                .orElseGet(() -> SocialSettings.defaults(playerUuid, fallbackName));
        synchronized (lockForPlayer(playerUuid)) {
            if (loadGeneration.containsKey(playerUuid)) {
                settingsCache.putIfAbsent(playerUuid, loaded);
            }
        }
        rememberName(playerUuid, loaded.lastKnownName());
        return loaded;
    }

    public SocialSettings updateSettings(SocialSettings updated) {
        if (storageSupplier.get().saveSettings(updated)) {
            synchronized (lockForPlayer(updated.uuid())) {
                if (loadGeneration.containsKey(updated.uuid()) || settingsCache.containsKey(updated.uuid())) {
                    settingsCache.put(updated.uuid(), updated);
                }
            }
            rememberName(updated.uuid(), updated.lastKnownName());
        }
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
        Set<UUID> cachedFirst = friendsCache.get(first);
        if (cachedFirst != null) return cachedFirst.contains(second);
        Set<UUID> cachedSecond = friendsCache.get(second);
        if (cachedSecond != null) return cachedSecond.contains(first);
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
        Map<UUID, FriendRequest> cached = outgoingRequestsCache.get(senderUuid);
        if (cached != null) {
            cached.values().removeIf(r -> r.isExpired(now));
            return List.copyOf(cached.values());
        }
        return storageSupplier.get().loadOutgoingRequests(senderUuid, now);
    }

    public Optional<UUID> resolveUuidByName(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        String lower = name.trim().toLowerCase(Locale.ROOT);
        UUID indexed = uuidByLowerName.get(lower);
        if (indexed != null) return Optional.of(indexed);
        for (SocialSettings s : settingsCache.values()) {
            if (name.equalsIgnoreCase(s.lastKnownName())) return Optional.of(s.uuid());
        }
        Optional<UUID> fromDb = storageSupplier.get().findUuidByName(name);
        fromDb.ifPresent(uuid -> rememberName(uuid, name.trim()));
        return fromDb;
    }

    public String resolveName(UUID uuid) {
        SocialSettings cached = settingsCache.get(uuid);
        if (cached != null && !cached.lastKnownName().isBlank()) return cached.lastKnownName();
        String cachedName = getCachedName(uuid);
        if (cachedName != null && !cachedName.isBlank()) return cachedName;
        Optional<String> fromDb = storageSupplier.get().findNameByUuid(uuid);
        fromDb.ifPresent(n -> rememberName(uuid, n));
        return fromDb.orElse(uuid.toString().substring(0, 8));
    }

    public FriendActionResult sendRequest(UUID senderUuid, String senderName, UUID targetUuid, String targetName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (senderUuid.equals(targetUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);

        int senderMax = limitResolver.maxFriends(senderUuid, cfg.maxFriends());
        int targetMax = limitResolver.maxFriends(targetUuid, cfg.maxFriends());

        FriendActionResult outcome = withPairLock(senderUuid, targetUuid, () -> {
            if (areFriends(senderUuid, targetUuid)) {
                return FriendActionResult.of(ActionStatus.ALREADY_FRIENDS);
            }

            Set<UUID> senderFriends = getFriendUuids(senderUuid);
            if (senderMax > 0 && senderFriends.size() >= senderMax) {
                return FriendActionResult.of(ActionStatus.MAX_FRIENDS_REACHED);
            }

            long now = System.currentTimeMillis();
            Storage storage = storageSupplier.get();

            // If target already sent us a request, accept it automatically even if target disabled new incoming requests
            List<FriendRequest> myIncoming = new ArrayList<>(getIncomingRequests(senderUuid));
            Optional<FriendRequest> reverse = myIncoming.stream()
                    .filter(r -> r.senderUuid().equals(targetUuid) && !r.isExpired(now))
                    .findFirst();
            if (reverse.isPresent()) {
                FriendActionResult accepted = acceptRequestLocked(senderUuid, targetUuid, senderMax, targetMax);
                if (accepted.status() == ActionStatus.SUCCESS) {
                    return new FriendActionResult(ActionStatus.AUTO_ACCEPTED, accepted.friendship(), reverse.get());
                }
                return accepted;
            }

            SocialSettings targetSettings = getSettings(targetUuid, targetName);
            if (!targetSettings.friendRequestsEnabled()) {
                return FriendActionResult.of(ActionStatus.TARGET_REQUESTS_DISABLED);
            }

            Set<UUID> targetFriends = getFriendUuids(targetUuid);
            if (targetMax > 0 && targetFriends.size() >= targetMax) {
                return FriendActionResult.of(ActionStatus.TARGET_MAX_FRIENDS_REACHED);
            }

            // Check duplicate outgoing request
            Collection<FriendRequest> outgoing = getOutgoingRequests(senderUuid);
            boolean alreadyPending = outgoing.stream()
                    .anyMatch(r -> r.targetUuid().equals(targetUuid) && !r.isExpired(now));
            if (alreadyPending) {
                return FriendActionResult.of(ActionStatus.ALREADY_REQUESTED);
            }

            long expiresAt = now + Math.max(10L, cfg.friendRequestExpireSeconds()) * 1_000L;
            FriendRequest request = new FriendRequest(senderUuid, senderName, targetUuid, targetName, now, expiresAt);
            if (!storage.saveFriendRequest(request)) {
                return FriendActionResult.of(ActionStatus.STORAGE_ERROR);
            }

            rememberName(senderUuid, senderName);
            rememberName(targetUuid, targetName);
            // Only cache incoming requests for online/loaded players so offline targets don't leak memory
            Map<UUID, FriendRequest> targetIn = incomingRequestsCache.get(targetUuid);
            if (targetIn != null) {
                targetIn.put(senderUuid, request);
            }
            Map<UUID, FriendRequest> senderOut = outgoingRequestsCache.get(senderUuid);
            if (senderOut != null) {
                senderOut.put(targetUuid, request);
            }
            return new FriendActionResult(ActionStatus.SUCCESS, null, request);
        });

        if (outcome.status() == ActionStatus.AUTO_ACCEPTED && outcome.friendship() != null) {
            notifyFriendAccepted(cfg, senderUuid, senderName, targetUuid, outcome.friendship());
        } else if (outcome.status() == ActionStatus.SUCCESS && outcome.request() != null
                && cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.FriendRequestSent(
                    platform.serverId(), senderUuid, senderName, targetUuid, targetName, outcome.request().expiresAtMillis()));
        }

        return outcome;
    }

    public FriendActionResult acceptRequest(UUID accepterUuid, String accepterName, UUID requesterUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (accepterUuid.equals(requesterUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);

        int accepterMax = limitResolver.maxFriends(accepterUuid, cfg.maxFriends());
        int requesterMax = limitResolver.maxFriends(requesterUuid, cfg.maxFriends());

        FriendActionResult outcome = withPairLock(accepterUuid, requesterUuid, () ->
                acceptRequestLocked(accepterUuid, requesterUuid, accepterMax, requesterMax));

        if (outcome.status() == ActionStatus.SUCCESS && outcome.friendship() != null) {
            notifyFriendAccepted(cfg, accepterUuid, accepterName, requesterUuid, outcome.friendship());
        }
        return outcome;
    }

    private void notifyFriendAccepted(SocialFeatureConfig cfg, UUID accepterUuid, String accepterName,
                                      UUID requesterUuid, Friendship friendship) {
        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.FriendAccepted(
                    platform.serverId(), accepterUuid, accepterName, requesterUuid, friendship.createdAtMillis()));
        }
        eventListener.onFriendAdded(friendship, accepterUuid);
    }

    private FriendActionResult acceptRequestLocked(UUID accepterUuid, UUID requesterUuid,
                                                   int accepterMax, int requesterMax) {
        long now = System.currentTimeMillis();
        Optional<FriendRequest> found = getIncomingRequests(accepterUuid).stream()
                .filter(r -> r.senderUuid().equals(requesterUuid) && !r.isExpired(now))
                .findFirst();
        if (found.isEmpty()) {
            return FriendActionResult.of(ActionStatus.REQUEST_NOT_FOUND);
        }

        if (areFriends(accepterUuid, requesterUuid)) {
            storageSupplier.get().deleteFriendRequest(requesterUuid, accepterUuid);
            removeRequestFromCaches(requesterUuid, accepterUuid);
            return FriendActionResult.of(ActionStatus.ALREADY_FRIENDS);
        }

        if (accepterMax > 0 && getFriendUuids(accepterUuid).size() >= accepterMax) {
            return FriendActionResult.of(ActionStatus.MAX_FRIENDS_REACHED);
        }
        if (requesterMax > 0 && getFriendUuids(requesterUuid).size() >= requesterMax) {
            return FriendActionResult.of(ActionStatus.TARGET_MAX_FRIENDS_REACHED);
        }

        Storage storage = storageSupplier.get();
        Friendship friendship = Friendship.of(accepterUuid, requesterUuid, now);
        if (!storage.saveFriendship(friendship)) {
            // INSERT IGNORE returns 0 when friendship already exists in shared SQL (e.g. concurrent proxy accept)
            boolean existsInStorage = storage.loadFriends(accepterUuid).stream()
                    .anyMatch(f -> f.other(accepterUuid).equals(requesterUuid));
            if (!existsInStorage) {
                return FriendActionResult.of(ActionStatus.STORAGE_ERROR);
            }
            storage.deleteFriendRequest(requesterUuid, accepterUuid);
            storage.deleteFriendRequest(accepterUuid, requesterUuid);
            removeRequestFromCaches(requesterUuid, accepterUuid);
            removeRequestFromCaches(accepterUuid, requesterUuid);
            addFriendshipToCache(accepterUuid, requesterUuid);
            return FriendActionResult.of(ActionStatus.ALREADY_FRIENDS);
        }

        storage.deleteFriendRequest(requesterUuid, accepterUuid);
        storage.deleteFriendRequest(accepterUuid, requesterUuid);
        removeRequestFromCaches(requesterUuid, accepterUuid);
        removeRequestFromCaches(accepterUuid, requesterUuid);
        addFriendshipToCache(accepterUuid, requesterUuid);

        return new FriendActionResult(ActionStatus.SUCCESS, friendship, found.get());
    }

    public FriendActionResult denyRequest(UUID targetUuid, UUID requesterUuid) {
        return removePendingRequest(requesterUuid, targetUuid);
    }

    /** Cancels an outgoing friend request sent by {@code senderUuid} to {@code targetUuid}. */
    public FriendActionResult cancelRequest(UUID senderUuid, UUID targetUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (senderUuid.equals(targetUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);
        return removePendingRequest(senderUuid, targetUuid);
    }

    private FriendActionResult removePendingRequest(UUID senderUuid, UUID targetUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        boolean removed = withPairLock(senderUuid, targetUuid, () -> {
            Storage storage = storageSupplier.get();
            boolean removedDb = storage.deleteFriendRequest(senderUuid, targetUuid);
            boolean removedCache = removeRequestFromCaches(senderUuid, targetUuid);
            return removedDb || removedCache;
        });
        if (!removed) {
            return FriendActionResult.of(ActionStatus.REQUEST_NOT_FOUND);
        }
        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.FriendRequestDenied(platform.serverId(), senderUuid, targetUuid));
        }
        return FriendActionResult.of(ActionStatus.SUCCESS);
    }

    public FriendActionResult removeFriend(UUID actorUuid, UUID targetUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.friendsEnabled()) return FriendActionResult.of(ActionStatus.FEATURE_DISABLED);
        if (actorUuid.equals(targetUuid)) return FriendActionResult.of(ActionStatus.SELF_NOT_ALLOWED);

        boolean deleted = withPairLock(actorUuid, targetUuid, () -> {
            Storage storage = storageSupplier.get();
            boolean removed = storage.deleteFriendship(actorUuid, targetUuid);
            removeFriendshipFromCache(actorUuid, targetUuid);
            return removed;
        });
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
        rememberName(msg.senderUuid(), msg.senderName());
        rememberName(msg.targetUuid(), msg.targetName());
        Map<UUID, FriendRequest> targetIn = incomingRequestsCache.get(msg.targetUuid());
        if (targetIn != null) {
            targetIn.put(msg.senderUuid(), req);
        }
        Map<UUID, FriendRequest> senderOut = outgoingRequestsCache.get(msg.senderUuid());
        if (senderOut != null) {
            senderOut.put(msg.targetUuid(), req);
        }
    }

    public void applyRemoteFriendRequestDenied(SyncMessage.FriendRequestDenied msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        removeRequestFromCaches(msg.requesterUuid(), msg.targetUuid());
    }

    public void onChannelRenamed(String oldChannelName, String newChannelName) {
        if (oldChannelName == null || oldChannelName.isBlank() || newChannelName == null || newChannelName.isBlank()) {
            return;
        }
        settingsCache.replaceAll((uuid, settings) -> {
            if (settings != null && oldChannelName.equalsIgnoreCase(settings.activeChannelName())) {
                return settings.withChatMode(settings.chatMode(), newChannelName);
            }
            return settings;
        });
    }

    public void applyRemoteFriendAccepted(SyncMessage.FriendAccepted msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        removeRequestFromCaches(msg.requesterUuid(), msg.accepterUuid());
        removeRequestFromCaches(msg.accepterUuid(), msg.requesterUuid());
        addFriendshipToCache(msg.accepterUuid(), msg.requesterUuid());
        rememberName(msg.accepterUuid(), msg.accepterName());
    }

    public void applyRemoteFriendRemoved(SyncMessage.FriendRemoved msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        removeFriendshipFromCache(msg.actorUuid(), msg.targetUuid());
    }

    public void purgeExpiredRequests() {
        long now = System.currentTimeMillis();
        incomingRequestsCache.forEach((uuid, map) -> {
            map.values().removeIf(r -> r.isExpired(now));
            if (map.isEmpty() && !loadGeneration.containsKey(uuid)) {
                incomingRequestsCache.remove(uuid, map);
            }
        });
        outgoingRequestsCache.forEach((uuid, map) -> {
            map.values().removeIf(r -> r.isExpired(now));
            if (map.isEmpty() && !loadGeneration.containsKey(uuid)) {
                outgoingRequestsCache.remove(uuid, map);
            }
        });
        storageSupplier.get().purgeExpiredFriendRequests(now);
    }

    private String getCachedName(UUID uuid) {
        synchronized (nameCacheLock) {
            return nameCache.get(uuid);
        }
    }

    private void rememberName(UUID uuid, String name) {
        if (uuid == null || name == null || name.isBlank()) return;
        String trimmed = name.trim();
        synchronized (nameCacheLock) {
            String previous = nameCache.put(uuid, trimmed);
            if (previous != null && !previous.equalsIgnoreCase(trimmed)) {
                uuidByLowerName.remove(previous.toLowerCase(Locale.ROOT), uuid);
            }
            uuidByLowerName.put(trimmed.toLowerCase(Locale.ROOT), uuid);
        }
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

    private boolean removeRequestFromCaches(UUID sender, UUID target) {
        boolean removed = false;
        Map<UUID, FriendRequest> inMap = incomingRequestsCache.get(target);
        if (inMap != null && inMap.remove(sender) != null) {
            removed = true;
        }
        Map<UUID, FriendRequest> outMap = outgoingRequestsCache.get(sender);
        if (outMap != null && outMap.remove(target) != null) {
            removed = true;
        }
        return removed;
    }
}
