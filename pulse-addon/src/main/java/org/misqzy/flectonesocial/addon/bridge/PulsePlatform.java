package org.misqzy.flectonesocial.addon.bridge;

import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.Scheduler;
import org.misqzy.flectonesocial.common.storage.JdbcDriverProvider;

import java.io.File;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Platform handle backed by FlectonePulse's runtime services.
 */
public final class PulsePlatform implements Platform {

    private final File dataFolder;
    private final Logger logger;
    private final Scheduler scheduler;
    private final String serverId;
    private final JdbcDriverProvider driverProvider;
    private volatile Predicate<UUID> onlineCheck;

    public PulsePlatform(Path dataDirectory, Logger logger, Scheduler scheduler,
                         String serverId, JdbcDriverProvider driverProvider,
                         Predicate<UUID> onlineCheck) {
        this.dataFolder = dataDirectory.toFile();
        this.logger = logger;
        this.scheduler = scheduler;
        this.serverId = (serverId == null || serverId.isBlank()) ? "default" : serverId;
        this.driverProvider = driverProvider == null ? JdbcDriverProvider.CLASSPATH : driverProvider;
        this.onlineCheck = onlineCheck == null ? ignored -> false : onlineCheck;
    }

    public void setOnlineCheck(Predicate<UUID> onlineCheck) {
        this.onlineCheck = onlineCheck == null ? ignored -> false : onlineCheck;
    }

    @Override
    public File dataFolder() {
        return dataFolder;
    }

    @Override
    public Logger logger() {
        return logger;
    }

    @Override
    public Scheduler scheduler() {
        return scheduler;
    }

    @Override
    public String serverId() {
        return serverId;
    }

    @Override
    public boolean isPlayerOnline(UUID uuid) {
        return uuid != null && onlineCheck.test(uuid);
    }

    @Override
    public JdbcDriverProvider driverProvider() {
        return driverProvider;
    }
}
