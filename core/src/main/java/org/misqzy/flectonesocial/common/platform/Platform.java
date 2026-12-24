package org.misqzy.flectonesocial.common.platform;

import org.misqzy.flectonesocial.common.storage.JdbcDriverProvider;

import java.io.File;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Platform abstraction consumed by {@code SocialCore}.
 */
public interface Platform {

    File dataFolder();

    Logger logger();

    Scheduler scheduler();

    String serverId();

    default boolean isPlayerOnline(UUID uuid) {
        return false;
    }

    default JdbcDriverProvider driverProvider() {
        return JdbcDriverProvider.CLASSPATH;
    }
}
