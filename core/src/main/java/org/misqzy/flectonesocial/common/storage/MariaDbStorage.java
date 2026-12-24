package org.misqzy.flectonesocial.common.storage;

import java.util.logging.Logger;

/**
 * MariaDB storage backend.
 */
public final class MariaDbStorage extends AbstractRemoteSqlStorage {

    public MariaDbStorage(Logger logger, SqlConnectionSettings settings, String pluginVersion,
                          JdbcDriverProvider driverProvider) {
        super(logger, settings, pluginVersion, driverProvider);
    }

    @Override
    public StorageType type() {
        return StorageType.MARIADB;
    }

    @Override
    protected String schemePrefix() {
        return "jdbc:mariadb://";
    }

    @Override
    protected String defaultParams() {
        return "useSsl=false&characterEncoding=utf8";
    }
}
