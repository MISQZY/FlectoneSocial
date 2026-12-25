package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.service.FriendService;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Shared FlectonePulse player online-status, proxy DB fallback, and vanish visibility helpers.
 */
public final class PulsePlayerLookup {

    private PulsePlayerLookup() {}

    public static boolean isOnline(FPlayer player) {
        return player != null && !player.isUnknown() && player.isOnline();
    }

    public static boolean isOnlineAcrossProxy(FPlayerService players, ProxyRegistry proxyRegistry, UUID uuid) {
        return isOnlineAcrossProxy(players, proxyRegistry, null, uuid);
    }

    /**
     * Checks live online status across the network (falling back to FlectonePulse's database
     * with optional short-TTL caching when a proxy is enabled and the local player cache is stale).
     * Must be called asynchronously.
     */
    public static boolean isOnlineAcrossProxy(FPlayerService players, ProxyRegistry proxyRegistry,
                                              NetworkPresenceCache presenceCache, UUID uuid) {
        if (players == null || uuid == null) return false;
        boolean proxyActive = proxyRegistry != null && proxyRegistry.hasEnabledProxy();
        if (proxyActive) {
            long now = System.currentTimeMillis();
            if (presenceCache != null) {
                NetworkPresenceCache.Entry cached = presenceCache.getValid(uuid, now);
                if (cached != null) {
                    return cached.online();
                }
            }
        }
        FPlayer fp = players.getFPlayer(uuid);
        if (isOnline(fp)) return true;
        if (proxyActive) {
            long now = System.currentTimeMillis();
            FPlayer dbFp = players.getFPlayerFromDatabase(uuid);
            boolean online = isOnline(dbFp);
            if (presenceCache != null) {
                presenceCache.recordPresence(uuid, (dbFp != null && !dbFp.isUnknown()) ? dbFp : fp, online, now);
            }
            return online;
        }
        return false;
    }

    /** Resolves a player by UUID with live proxy DB fallback. Must be called asynchronously. */
    public static FPlayer resolveLivePlayer(FPlayerService players, ProxyRegistry proxyRegistry, UUID uuid) {
        return resolveLivePlayer(players, proxyRegistry, null, uuid);
    }

    /** Resolves a player by UUID with short-TTL cached live proxy DB fallback. Must be called asynchronously. */
    public static FPlayer resolveLivePlayer(FPlayerService players, ProxyRegistry proxyRegistry,
                                            NetworkPresenceCache presenceCache, UUID uuid) {
        if (players == null || uuid == null) return null;
        boolean proxyActive = proxyRegistry != null && proxyRegistry.hasEnabledProxy();
        if (proxyActive && presenceCache != null) {
            long now = System.currentTimeMillis();
            NetworkPresenceCache.Entry cached = presenceCache.getValid(uuid, now);
            if (cached != null) {
                if (!cached.online()) {
                    if (cached.snapshot() != null && !cached.snapshot().isUnknown()) {
                        return cached.snapshot().withOnline(false);
                    }
                    FPlayer fp = players.getFPlayer(uuid);
                    return (fp != null && !fp.isUnknown()) ? fp.withOnline(false) : fp;
                }
                if (cached.snapshot() != null && !cached.snapshot().isUnknown()) {
                    return cached.snapshot().withOnline(true);
                }
                // Cache says online=true but snapshot is missing/unknown: fall through to DB lookup
            }
        }
        FPlayer fp = players.getFPlayer(uuid);
        if (isOnline(fp)) return fp;
        if (proxyActive) {
            long now = System.currentTimeMillis();
            FPlayer dbFp = players.getFPlayerFromDatabase(uuid);
            boolean online = isOnline(dbFp);
            FPlayer resolved = (dbFp != null && !dbFp.isUnknown()) ? dbFp : fp;
            if (presenceCache != null) {
                presenceCache.recordPresence(uuid, resolved, online, now);
            }
            return resolved;
        }
        return fp;
    }

    /** Resolves a player by name with live proxy DB fallback. Must be called asynchronously. */
    public static FPlayer resolveLivePlayer(FPlayerService players, ProxyRegistry proxyRegistry,
                                            FriendService friendService, String name) {
        if (players == null || name == null || name.isBlank()) return null;
        FPlayer fp = players.getFPlayer(name);
        if (isOnline(fp)) return fp;
        if (proxyRegistry != null && proxyRegistry.hasEnabledProxy()) {
            UUID uuid = (fp != null && !fp.isUnknown())
                    ? fp.uuid()
                    : (friendService != null ? friendService.resolveUuidByName(name).orElse(null) : null);
            if (uuid != null) {
                FPlayer dbFp = players.getFPlayerFromDatabase(uuid);
                if (dbFp != null && !dbFp.isUnknown()) return dbFp;
            }
        }
        return (fp == null || fp.isUnknown()) ? null : fp;
    }

    public static boolean canSee(SocialService pulseSocial, boolean respectVanish, FPlayer viewer, FPlayer target) {
        if (target == null || target.isUnknown()) return false;
        if (!respectVanish || pulseSocial == null) return true;
        if (viewer == null || viewer.isUnknown()) {
            return !pulseSocial.isVanished(target);
        }
        return pulseSocial.canSeeVanished(target, viewer);
    }

    public static boolean isIgnoredBy(SocialService pulseSocial, boolean respectIgnores,
                                      FPlayer target, FPlayer sender) {
        if (!respectIgnores || pulseSocial == null || target == null || sender == null) return false;
        if (target.isUnknown() || sender.isUnknown() || target.uuid().equals(sender.uuid())) return false;
        return pulseSocial.isIgnored(target, sender);
    }

    /**
     * Strictly non-blocking in-memory check suitable for main-thread / PAPI / chat formatting calls.
     * Never invokes {@link FPlayerService#getFPlayer(UUID)} on offline UUIDs (which may trigger SQL).
     */
    public static boolean isVisibleOnline(FPlayerService players, SocialService pulseSocial,
                                          boolean respectVanish, UUID viewerUuid, UUID targetUuid) {
        if (players == null || targetUuid == null) return false;
        List<FPlayer> onlinePlayers = players.getOnlineFPlayers();
        if (onlinePlayers == null || onlinePlayers.isEmpty()) return false;
        FPlayer target = null;
        FPlayer viewer = null;
        for (FPlayer fp : onlinePlayers) {
            if (fp == null || fp.isUnknown()) continue;
            UUID id = fp.uuid();
            if (target == null && targetUuid.equals(id)) {
                target = fp;
            }
            if (viewerUuid != null && viewer == null && viewerUuid.equals(id)) {
                viewer = fp;
            }
            if (target != null && (viewerUuid == null || viewer != null)) {
                break;
            }
        }
        if (!isOnline(target)) return false;
        return canSee(pulseSocial, respectVanish, viewer, target);
    }

    /**
     * Strictly non-blocking in-memory count of visible online friends (safe for main-thread / formatting).
     */
    public static int countVisibleOnlineFriends(SocialCore core, FPlayerService players,
                                                SocialService pulseSocial, FPlayer viewer) {
        if (core == null || players == null || viewer == null || viewer.isConsole()) return 0;
        UUID viewerUuid = viewer.uuid();
        if (viewerUuid == null || (viewer.isUnknown() && viewerUuid.equals(FPlayer.UNKNOWN.uuid()))) return 0;
        return countVisibleOnlineFriends(core, players, pulseSocial, viewerUuid, viewer.isUnknown() ? null : viewer);
    }

    /**
     * Single-pass O(P) non-blocking in-memory count of visible online friends for {@code viewerUuid}
     * (safe for main-thread PAPI / API calls without O(F * P) scans or SQL lookups).
     */
    public static int countVisibleOnlineFriends(SocialCore core, FPlayerService players,
                                                SocialService pulseSocial, UUID viewerUuid) {
        return countVisibleOnlineFriends(core, players, pulseSocial, viewerUuid, null);
    }

    private static int countVisibleOnlineFriends(SocialCore core, FPlayerService players,
                                                 SocialService pulseSocial, UUID viewerUuid, FPlayer knownViewer) {
        if (core == null || players == null || viewerUuid == null) return 0;
        Set<UUID> friendIds = core.friends().getCachedFriendUuids(viewerUuid);
        if (friendIds.isEmpty()) return 0;
        List<FPlayer> onlinePlayers = players.getOnlineFPlayers();
        if (onlinePlayers == null || onlinePlayers.isEmpty()) return 0;
        boolean respectVanish = core.featureConfig().respectVanish();

        FPlayer viewer = knownViewer;
        if (viewer == null && respectVanish && pulseSocial != null) {
            for (FPlayer fp : onlinePlayers) {
                if (fp != null && !fp.isUnknown() && viewerUuid.equals(fp.uuid())) {
                    viewer = fp;
                    break;
                }
            }
        }

        int online = 0;
        for (FPlayer fp : onlinePlayers) {
            if (!isOnline(fp)) continue;
            if (!friendIds.contains(fp.uuid())) continue;
            if (!canSee(pulseSocial, respectVanish, viewer, fp)) continue;
            online++;
        }
        return online;
    }
}
