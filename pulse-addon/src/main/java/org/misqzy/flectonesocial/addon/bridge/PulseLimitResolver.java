package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.service.FPlayerService;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.common.service.LimitResolver;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Cross-platform {@link LimitResolver} powered by FlectonePulse's {@link PermissionChecker}.
 *
 * <p>Checks {@code <prefix>.unlimited} (returns {@code 0} = unlimited) and scans configured numeric
 * tiers in descending order so the highest granted permission node wins (e.g.
 * {@code flectonesocial.friends.limit.100}, {@code flectonesocial.party.size.12},
 * {@code flectonesocial.channels.limit.5}).</p>
 */
public final class PulseLimitResolver implements LimitResolver {

    public static final String FRIENDS_PREFIX = "flectonesocial.friends.limit.";
    public static final String PARTY_SIZE_PREFIX = "flectonesocial.party.size.";
    public static final String CHANNELS_PREFIX = "flectonesocial.channels.limit.";

    private record SortedTiers(
            SocialAddonConfig source,
            List<Integer> friendsDesc,
            List<Integer> partySizeDesc,
            List<Integer> channelsDesc
    ) {}

    private final Supplier<FPlayerService> fPlayerServiceSupplier;
    private final Supplier<PermissionChecker> permissionCheckerSupplier;
    private final Supplier<SocialAddonConfig> configSupplier;
    private volatile SortedTiers cachedTiers;

    public PulseLimitResolver(Supplier<FPlayerService> fPlayerServiceSupplier,
                              Supplier<PermissionChecker> permissionCheckerSupplier,
                              Supplier<SocialAddonConfig> configSupplier) {
        this.fPlayerServiceSupplier = fPlayerServiceSupplier;
        this.permissionCheckerSupplier = permissionCheckerSupplier;
        this.configSupplier = configSupplier;
    }

    @Override
    public int maxFriends(UUID playerUuid, int fallbackDefault) {
        return resolveViaChecker(playerUuid, FRIENDS_PREFIX, sortedTiers().friendsDesc(), fallbackDefault);
    }

    @Override
    public int maxPartySize(UUID leaderUuid, int fallbackDefault) {
        return resolveViaChecker(leaderUuid, PARTY_SIZE_PREFIX, sortedTiers().partySizeDesc(), fallbackDefault);
    }

    @Override
    public int maxChannelsOwned(UUID playerUuid, int fallbackDefault) {
        return resolveViaChecker(playerUuid, CHANNELS_PREFIX, sortedTiers().channelsDesc(), fallbackDefault);
    }

    private SortedTiers sortedTiers() {
        SocialAddonConfig cfg = configSupplier.get();
        SortedTiers current = this.cachedTiers;
        if (current != null && current.source() == cfg) {
            return current;
        }
        SocialAddonConfig.Limits limits = cfg != null ? cfg.safeLimits() : new SocialAddonConfig.Limits(null, null, null);
        SortedTiers built = new SortedTiers(
                cfg,
                sortDescending(limits.safeFriendsTiers()),
                sortDescending(limits.safePartySizeTiers()),
                sortDescending(limits.safeChannelsTiers())
        );
        this.cachedTiers = built;
        return built;
    }

    private static List<Integer> sortDescending(List<Integer> tiers) {
        List<Integer> sorted = new ArrayList<>(tiers.size());
        for (Integer tier : tiers) {
            if (tier != null && tier > 0) sorted.add(tier);
        }
        sorted.sort(Comparator.reverseOrder());
        return List.copyOf(sorted);
    }

    private int resolveViaChecker(UUID playerUuid, String prefix, List<Integer> sortedDescTiers, int fallbackDefault) {
        if (playerUuid == null) return fallbackDefault;
        FPlayerService players = fPlayerServiceSupplier.get();
        PermissionChecker checker = permissionCheckerSupplier.get();
        if (players == null || checker == null) return fallbackDefault;

        FPlayer fPlayer = players.getFPlayer(playerUuid);
        if (fPlayer == null || fPlayer.isUnknown() || !fPlayer.isOnline()) return fallbackDefault;

        if (checker.check(fPlayer, prefix + "unlimited")) {
            return 0;
        }

        for (Integer tier : sortedDescTiers) {
            if (checker.check(fPlayer, prefix + tier)) {
                return tier;
            }
        }
        return fallbackDefault;
    }

    /**
     * Parses arbitrary numeric permission nodes (e.g. from Bukkit's {@code getEffectivePermissions()}
     * or LuckPerms) matching {@code <prefix><number>} or {@code <prefix>unlimited}.
     *
     * @return {@code 0} for unlimited, the highest granted numeric limit, or {@code null} if no matching node was present
     */
    public static Integer resolveFromPermissionNodes(Iterable<String> grantedPermissions, String prefix) {
        if (grantedPermissions == null || prefix == null) return null;
        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        Integer best = null;
        for (String raw : grantedPermissions) {
            if (raw == null) continue;
            String perm = raw.trim().toLowerCase(Locale.ROOT);
            if (!perm.startsWith(lowerPrefix)) continue;
            String suffix = perm.substring(lowerPrefix.length());
            if ("unlimited".equals(suffix) || "*".equals(suffix)) {
                return 0;
            }
            try {
                int parsed = Integer.parseInt(suffix);
                if (parsed > 0 && (best == null || parsed > best)) {
                    best = parsed;
                }
            } catch (NumberFormatException ignored) {
                // Ignore non-numeric sub-permissions
            }
        }
        return best;
    }
}
