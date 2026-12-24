package org.misqzy.flectonesocial.bukkit.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.common.service.LimitResolver;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Bukkit/LuckPerms-aware {@link LimitResolver} that reads {@link Player#getEffectivePermissions()}
 * to honor arbitrary numeric permission nodes (e.g. {@code flectonesocial.friends.limit.137}
 * or {@code flectonesocial.party.size.unlimited}) without requiring pre-declared tiers in config.
 * Falls back to {@link PulseLimitResolver} when the player is offline.
 */
public final class BukkitPermissionLimitResolver implements LimitResolver {

    private final LimitResolver fallback;

    public BukkitPermissionLimitResolver(LimitResolver fallback) {
        this.fallback = fallback == null ? LimitResolver.DEFAULT : fallback;
    }

    @Override
    public int maxFriends(UUID playerUuid, int fallbackDefault) {
        Integer resolved = resolveOnline(playerUuid, PulseLimitResolver.FRIENDS_PREFIX);
        if (resolved != null) {
            return resolved == 0 ? 0 : Math.max(resolved, fallbackDefault);
        }
        return fallback.maxFriends(playerUuid, fallbackDefault);
    }

    @Override
    public int maxPartySize(UUID leaderUuid, int fallbackDefault) {
        Integer resolved = resolveOnline(leaderUuid, PulseLimitResolver.PARTY_SIZE_PREFIX);
        if (resolved != null) {
            return resolved == 0 ? 0 : Math.max(resolved, fallbackDefault);
        }
        return fallback.maxPartySize(leaderUuid, fallbackDefault);
    }

    @Override
    public int maxChannelsOwned(UUID playerUuid, int fallbackDefault) {
        Integer resolved = resolveOnline(playerUuid, PulseLimitResolver.CHANNELS_PREFIX);
        if (resolved != null) {
            return resolved == 0 ? 0 : Math.max(resolved, fallbackDefault);
        }
        return fallback.maxChannelsOwned(playerUuid, fallbackDefault);
    }

    private static Integer resolveOnline(UUID uuid, String prefix) {
        if (uuid == null) return null;
        Player player = Bukkit.getPlayer(uuid);
        if (player == null) return null;

        List<String> granted = new ArrayList<>();
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            if (info.getValue()) {
                granted.add(info.getPermission());
            }
        }
        return PulseLimitResolver.resolveFromPermissionNodes(granted, prefix);
    }
}
