package org.misqzy.flectonesocial.common.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Shared thread-safe in-memory store for expiring per-target invitations (parties and channels).
 * All mutations and empty-map evictions execute atomically inside per-target CHM compute blocks
 * to prevent detached-map lost updates.
 */
final class ExpiringInviteStore<K, V> {

    private final Map<UUID, Map<K, V>> invitesByTarget = new ConcurrentHashMap<>();

    void put(UUID targetUuid, K key, V invite) {
        invitesByTarget.compute(targetUuid, (ignored, map) -> {
            Map<K, V> targetMap = map != null ? map : new HashMap<>();
            targetMap.put(key, invite);
            return targetMap;
        });
    }

    V getValid(UUID targetUuid, K key, long nowMillis, Predicate<V> isExpired) {
        AtomicReference<V> result = new AtomicReference<>();
        invitesByTarget.computeIfPresent(targetUuid, (ignored, map) -> {
            V inv = map.get(key);
            if (inv != null) {
                if (isExpired.test(inv)) {
                    map.remove(key, inv);
                } else {
                    result.set(inv);
                }
            }
            return map.isEmpty() ? null : map;
        });
        return result.get();
    }

    V findFirst(UUID targetUuid, long nowMillis, Predicate<V> isExpired, Predicate<V> matcher) {
        AtomicReference<V> result = new AtomicReference<>();
        invitesByTarget.computeIfPresent(targetUuid, (ignored, map) -> {
            map.values().removeIf(isExpired);
            if (map.isEmpty()) {
                return null;
            }
            for (V inv : map.values()) {
                if (matcher.test(inv)) {
                    result.set(inv);
                    break;
                }
            }
            return map;
        });
        return result.get();
    }

    List<V> getAllValid(UUID targetUuid, long nowMillis, Predicate<V> isExpired, Predicate<V> stillValid) {
        AtomicReference<List<V>> result = new AtomicReference<>(List.of());
        invitesByTarget.computeIfPresent(targetUuid, (ignored, map) -> {
            map.values().removeIf(inv -> isExpired.test(inv) || !stillValid.test(inv));
            if (map.isEmpty()) {
                return null;
            }
            result.set(List.copyOf(map.values()));
            return map;
        });
        return result.get();
    }

    void remove(UUID targetUuid, K key) {
        invitesByTarget.computeIfPresent(targetUuid, (ignored, map) -> {
            map.remove(key);
            return map.isEmpty() ? null : map;
        });
    }

    void migrateKey(K oldKey, K newKey, UnaryOperator<V> remapper) {
        for (UUID target : List.copyOf(invitesByTarget.keySet())) {
            invitesByTarget.computeIfPresent(target, (ignored, map) -> {
                V oldInvite = map.remove(oldKey);
                if (oldInvite != null) {
                    map.put(newKey, remapper.apply(oldInvite));
                }
                return map.isEmpty() ? null : map;
            });
        }
    }

    void purgeExpired(Predicate<V> isExpired, Predicate<V> stillValid) {
        for (UUID target : List.copyOf(invitesByTarget.keySet())) {
            invitesByTarget.computeIfPresent(target, (ignored, map) -> {
                map.values().removeIf(inv -> isExpired.test(inv) || !stillValid.test(inv));
                return map.isEmpty() ? null : map;
            });
        }
    }

    void clear() {
        invitesByTarget.clear();
    }
}
