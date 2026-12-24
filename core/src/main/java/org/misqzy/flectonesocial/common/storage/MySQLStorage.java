package org.misqzy.flectonesocial.common.storage;

import java.util.logging.Logger;

/**
 * MySQL storage backend.
 */
public final class MySQLStorage extends AbstractRemoteSqlStorage {

    public MySQLStorage(Logger logger, SqlConnectionSettings settings, String pluginVersion,
                        JdbcDriverProvider driverProvider) {
        super(logger, settings, pluginVersion, driverProvider);
    }

    @Override
    public StorageType type() {
        return StorageType.MYSQL;
    }

    @Override
    protected String schemePrefix() {
        return "jdbc:mysql://";
    }

    @Override
    protected String defaultParams() {
        return "useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&useUnicode=true";
    }
}
