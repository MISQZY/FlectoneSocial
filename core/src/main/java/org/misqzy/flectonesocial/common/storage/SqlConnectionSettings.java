package org.misqzy.flectonesocial.common.storage;

/**
 * JDBC and HikariCP connection settings.
 */
public record SqlConnectionSettings(
        String host,
        int port,
        String database,
        String username,
        String password,
        String tablePrefix,
        String params,
        int maxPoolSize,
        int minIdle,
        long connectionTimeoutMs,
        long idleTimeoutMs,
        long maxLifetimeMs
) {

    public SqlConnectionSettings {
        host = host == null ? "127.0.0.1" : host.trim();
        database = database == null ? "flectonesocial" : database.trim();
        username = username == null ? "root" : username;
        password = password == null ? "" : password;
        tablePrefix = tablePrefix == null ? "fs_" : tablePrefix.trim();
        params = params == null ? "" : params.trim();
    }
}
