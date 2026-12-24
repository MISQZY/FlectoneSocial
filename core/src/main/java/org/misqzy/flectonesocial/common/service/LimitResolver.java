package org.misqzy.flectonesocial.common.service;

import java.util.UUID;

/**
 * Resolves per-player numeric feature limits (e.g. from LuckPerms / permission nodes).
 * Returning {@code <= 0} indicates unlimited.
 */
public interface LimitResolver {

    LimitResolver DEFAULT = new LimitResolver() {};

    default int maxFriends(UUID playerUuid, int fallbackDefault) {
        return fallbackDefault;
    }

    default int maxPartySize(UUID leaderUuid, int fallbackDefault) {
        return fallbackDefault;
    }

    default int maxChannelsOwned(UUID playerUuid, int fallbackDefault) {
        return fallbackDefault;
    }
}
