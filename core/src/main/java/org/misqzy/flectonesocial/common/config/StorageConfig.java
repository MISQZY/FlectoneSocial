package org.misqzy.flectonesocial.common.config;

import org.misqzy.flectonesocial.common.storage.SqlConnectionSettings;
import org.misqzy.flectonesocial.common.storage.StorageType;

import java.util.Locale;

/**
 * Parsed storage configuration loaded from the addon's own {@code storage.yml}.
 */
public record StorageConfig(
        StorageType storageType,
        String fileName,
        SqlConnectionSettings sqlSettings
) {

    public static StorageConfig from(ConfigView view) {
        String rawType = view.getString("storage.type", "H2").trim().toUpperCase(Locale.ROOT);
        StorageType type;
        try {
            type = StorageType.valueOf(rawType);
        } catch (IllegalArgumentException e) {
            type = StorageType.H2;
        }

        String fileName = view.getString("storage.h2.file-name", "flectonesocial").trim();
        if (fileName.isEmpty()) fileName = "flectonesocial";

        SqlConnectionSettings sql = new SqlConnectionSettings(
                view.getString("storage.database.host", "127.0.0.1"),
                view.getInt("storage.database.port", 3306),
                view.getString("storage.database.name", "flectonesocial"),
                view.getString("storage.database.username", "root"),
                view.getString("storage.database.password", ""),
                view.getString("storage.database.table-prefix", "fs_"),
                view.getString("storage.database.params", ""),
                view.getInt("storage.pool.maximum-pool-size", 8),
                view.getInt("storage.pool.minimum-idle", 2),
                view.getLong("storage.pool.connection-timeout-ms", 10_000L),
                view.getLong("storage.pool.idle-timeout-ms", 600_000L),
                view.getLong("storage.pool.max-lifetime-ms", 1_800_000L)
        );
        return new StorageConfig(type, fileName, sql);
    }

    public static StorageConfig defaultH2() {
        return from(new YamlConfigView(null));
    }
}
