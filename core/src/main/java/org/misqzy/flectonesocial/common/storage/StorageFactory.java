package org.misqzy.flectonesocial.common.storage;

import org.misqzy.flectonesocial.common.BuildVersion;
import org.misqzy.flectonesocial.common.config.StorageConfig;

import java.io.File;
import java.util.logging.Logger;

/**
 * Constructs {@link Storage} instances from {@link StorageConfig}.
 */
public final class StorageFactory {

    private StorageFactory() {}

    public static Storage create(Logger logger, File dataFolder, StorageConfig config,
                                 JdbcDriverProvider driverProvider) {
        return switch (config.storageType()) {
            case H2 -> new H2Storage(logger, dataFolder, config.fileName(),
                    config.sqlSettings().tablePrefix(), BuildVersion.VERSION, driverProvider);
            case MYSQL -> new MySQLStorage(logger, config.sqlSettings(), BuildVersion.VERSION, driverProvider);
            case MARIADB -> new MariaDbStorage(logger, config.sqlSettings(), BuildVersion.VERSION, driverProvider);
        };
    }

    public static Storage createFallback(Logger logger, File dataFolder, StorageConfig config,
                                         JdbcDriverProvider driverProvider) {
        String fileName = (config != null && config.fileName() != null && !config.fileName().isBlank())
                ? config.fileName()
                : "flectonesocial";
        String prefix = (config != null && config.sqlSettings() != null)
                ? config.sqlSettings().tablePrefix()
                : "fs_";
        if (!TableNames.isValidPrefix(prefix)) {
            if (logger != null) {
                logger.warning("Invalid table-prefix '" + prefix + "' for H2 fallback; falling back to 'fs_'.");
            }
            prefix = "fs_";
        }
        return new H2Storage(logger, dataFolder, fileName, prefix, BuildVersion.VERSION, driverProvider);
    }

    public static Storage createFallback(Logger logger, File dataFolder, JdbcDriverProvider driverProvider) {
        return createFallback(logger, dataFolder, null, driverProvider);
    }
}
