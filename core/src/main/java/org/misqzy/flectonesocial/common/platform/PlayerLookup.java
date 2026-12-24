package org.misqzy.flectonesocial.common.platform;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Looks up currently online players on this server/network.
 */
public interface PlayerLookup {

    Optional<PlatformPlayer> findOnline(UUID uuid);

    Optional<PlatformPlayer> findOnlineByName(String name);

    Collection<PlatformPlayer> onlinePlayers();
}
