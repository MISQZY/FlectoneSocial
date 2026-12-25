package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.model.entity.FPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-TTL cache for cross-server online presence and FlectonePulse database lookups,
 * preventing N+1 {@code getFPlayerFromDatabase} queries during {@code /friend list},
 * {@code /party list}, and periodic empty-party sweeps.
 */
public final class NetworkPresenceCache {

    public static final long DEFAULT_TTL_MILLIS = 15_000L;
    private static final int MAX_ENTRIES = 8_192;

    public record Entry(FPlayer snapshot, boolean online, long expiresAtMillis) {
        boolean isExpired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }

    private final long ttlMillis;
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();

    public NetworkPresenceCache() {
        this(DEFAULT_TTL_MILLIS);
    }

    public NetworkPresenceCache(long ttlMillis) {
        this.ttlMillis = Math.max(1_000L, ttlMillis);
    }

    public void recordPresence(UUID uuid, FPlayer snapshot, boolean online) {
        recordPresence(uuid, snapshot, online, System.currentTimeMillis());
    }

    public void recordPresence(UUID uuid, FPlayer snapshot, boolean online, long nowMillis) {
        if (uuid == null) return;
        trimIfNeeded(nowMillis);
        entries.put(uuid, new Entry(snapshot, online, nowMillis + ttlMillis));
    }

    public Entry getValid(UUID uuid, long nowMillis) {
        if (uuid == null) return null;
        Entry entry = entries.get(uuid);
        if (entry == null) return null;
        if (entry.isExpired(nowMillis)) {
            entries.remove(uuid, entry);
            return null;
        }
        return entry;
    }

    public void invalidate(UUID uuid) {
        if (uuid != null) entries.remove(uuid);
    }

    public void clear() {
        entries.clear();
    }

    private void trimIfNeeded(long nowMillis) {
        if (entries.size() < MAX_ENTRIES) return;
        entries.values().removeIf(e -> e.isExpired(nowMillis));
        if (entries.size() >= MAX_ENTRIES) {
            int removed = 0;
            int target = MAX_ENTRIES / 4;
            for (UUID key : entries.keySet()) {
                if (removed++ >= target) break;
                entries.remove(key);
            }
        }
    }
}
