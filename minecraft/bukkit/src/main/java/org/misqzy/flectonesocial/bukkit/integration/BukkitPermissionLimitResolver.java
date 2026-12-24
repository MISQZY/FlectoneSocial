package org.misqzy.flectonesocial.bukkit.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.bukkit.BukkitGlobalScheduler;
import org.misqzy.flectonesocial.common.service.LimitResolver;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe Bukkit/LuckPerms-aware {@link LimitResolver} that snapshots
 * {@link Player#getEffectivePermissions()} on the player's tick thread (join / reload)
 * so async service calls never touch Bukkit's non-thread-safe permission structures.
 *
 * <p>Honors arbitrary numeric permission nodes (e.g. {@code flectonesocial.friends.limit.137}
 * or {@code flectonesocial.party.size.unlimited}), overriding the config default both upward
 * and downward. Falls back to {@link PulseLimitResolver} when no snapshot is cached.</p>
 */
public final class BukkitPermissionLimitResolver implements LimitResolver, Listener {

    private record CachedLimits(Integer friends, Integer partySize, Integer channels) {}

    private final LimitResolver fallback;
    private final Map<UUID, CachedLimits> cache = new ConcurrentHashMap<>();

    public BukkitPermissionLimitResolver(LimitResolver fallback) {
        this.fallback = fallback == null ? LimitResolver.DEFAULT : fallback;
    }

    public void refresh(Player player) {
        if (player == null) return;
        cache.put(player.getUniqueId(), snapshot(player));
    }

    public void refreshAllOnline() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            refresh(player);
        }
    }

    public void invalidate(UUID uuid) {
        if (uuid != null) cache.remove(uuid);
    }

    public void clear() {
        cache.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        refresh(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        invalidate(event.getPlayer().getUniqueId());
    }

    @Override
    public int maxFriends(UUID playerUuid, int fallbackDefault) {
        CachedLimits limits = getOrSnapshotIfMainThread(playerUuid);
        if (limits != null && limits.friends() != null) {
            return limits.friends();
        }
        return fallback.maxFriends(playerUuid, fallbackDefault);
    }

    @Override
    public int maxPartySize(UUID leaderUuid, int fallbackDefault) {
        CachedLimits limits = getOrSnapshotIfMainThread(leaderUuid);
        if (limits != null && limits.partySize() != null) {
            return limits.partySize();
        }
        return fallback.maxPartySize(leaderUuid, fallbackDefault);
    }

    @Override
    public int maxChannelsOwned(UUID playerUuid, int fallbackDefault) {
        CachedLimits limits = getOrSnapshotIfMainThread(playerUuid);
        if (limits != null && limits.channels() != null) {
            return limits.channels();
        }
        return fallback.maxChannelsOwned(playerUuid, fallbackDefault);
    }

    private CachedLimits getOrSnapshotIfMainThread(UUID uuid) {
        if (uuid == null) return null;
        // On non-Folia primary thread we can take a fresh snapshot live;
        // on async or Folia threads we strictly use the thread-safe cache.
        if (!BukkitGlobalScheduler.isFolia() && isPrimaryThreadSafe()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                CachedLimits fresh = snapshot(player);
                cache.put(uuid, fresh);
                return fresh;
            }
        }
        return cache.get(uuid);
    }

    private static boolean isPrimaryThreadSafe() {
        try {
            return Bukkit.isPrimaryThread();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static CachedLimits snapshot(Player player) {
        List<String> granted = new ArrayList<>();
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            if (info.getValue()) {
                granted.add(info.getPermission());
            }
        }
        return new CachedLimits(
                PulseLimitResolver.resolveFromPermissionNodes(granted, PulseLimitResolver.FRIENDS_PREFIX),
                PulseLimitResolver.resolveFromPermissionNodes(granted, PulseLimitResolver.PARTY_SIZE_PREFIX),
                PulseLimitResolver.resolveFromPermissionNodes(granted, PulseLimitResolver.CHANNELS_PREFIX)
        );
    }
}
