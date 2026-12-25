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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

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
    private final BukkitGlobalScheduler globalScheduler;
    private final Map<UUID, CachedLimits> cache = new ConcurrentHashMap<>();
    private volatile Runnable luckPermsUnsubscribe;

    public BukkitPermissionLimitResolver(LimitResolver fallback) {
        this(fallback, null);
    }

    public BukkitPermissionLimitResolver(LimitResolver fallback, BukkitGlobalScheduler globalScheduler) {
        this.fallback = fallback == null ? LimitResolver.DEFAULT : fallback;
        this.globalScheduler = globalScheduler;
    }

    /** Subscribes reflectively to LuckPerms {@code UserDataRecalculateEvent} if LuckPerms is installed. */
    public void hookLuckPermsIfPresent() {
        if (luckPermsUnsubscribe != null) return;
        this.luckPermsUnsubscribe = LuckPermsBridge.trySubscribe(this::onLuckPermsRecalculate);
    }

    public void close() {
        Runnable unsub = this.luckPermsUnsubscribe;
        this.luckPermsUnsubscribe = null;
        if (unsub != null) {
            try {
                unsub.run();
            } catch (RuntimeException | LinkageError ignored) {
                // Best-effort cleanup
            }
        }
        cache.clear();
    }

    private void onLuckPermsRecalculate(UUID uuid) {
        if (uuid == null) return;
        // Invalidate immediately so stale cache is never served, then refresh on the player's tick thread
        cache.remove(uuid);
        if (globalScheduler == null) return;
        if (BukkitGlobalScheduler.isFolia()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                globalScheduler.runEntity(player, () -> {
                    if (player.isOnline()) {
                        refresh(player);
                    }
                });
            }
        } else {
            globalScheduler.runGlobal(() -> {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null && player.isOnline()) {
                    refresh(player);
                }
            });
        }
    }

    public void refresh(Player player) {
        if (player == null) return;
        cache.put(player.getUniqueId(), snapshot(player));
    }

    public void refreshAllOnline() {
        if (BukkitGlobalScheduler.isFolia() && globalScheduler != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                globalScheduler.runEntity(player, () -> {
                    if (player.isOnline()) {
                        refresh(player);
                    }
                });
            }
            return;
        }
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

    /** Zero-dependency reflective bridge to LuckPerms {@code UserDataRecalculateEvent}. */
    private static final class LuckPermsBridge {
        private LuckPermsBridge() {}

        static Runnable trySubscribe(Consumer<UUID> onUserRecalculated) {
            try {
                Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider");
                Object lp = providerClass.getMethod("get").invoke(null);
                Object eventBus = lp.getClass().getMethod("getEventBus").invoke(lp);
                Class<?> eventClass = Class.forName("net.luckperms.api.event.user.UserDataRecalculateEvent");
                Method getUser = eventClass.getMethod("getUser");
                Class<?> userClass = Class.forName("net.luckperms.api.model.user.User");
                Method getUniqueId = userClass.getMethod("getUniqueId");

                Consumer<Object> handler = event -> {
                    try {
                        Object user = getUser.invoke(event);
                        if (user != null) {
                            Object uuid = getUniqueId.invoke(user);
                            if (uuid instanceof UUID id) {
                                onUserRecalculated.accept(id);
                            }
                        }
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Ignore reflection failure
                    }
                };

                Method subscribe = eventBus.getClass().getMethod("subscribe", Class.class, Consumer.class);
                Object subscription = subscribe.invoke(eventBus, eventClass, handler);
                Method closeMethod = subscription.getClass().getMethod("close");
                return () -> {
                    try {
                        closeMethod.invoke(subscription);
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Best-effort unsubscribe
                    }
                };
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
