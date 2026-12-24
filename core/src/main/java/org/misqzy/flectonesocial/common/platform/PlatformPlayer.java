package org.misqzy.flectonesocial.common.platform;

import java.util.UUID;

/**
 * Platform-independent player representation.
 */
public interface PlatformPlayer {

    UUID uuid();

    String name();

    boolean isOnline();

    boolean hasPermission(String permission);
}
