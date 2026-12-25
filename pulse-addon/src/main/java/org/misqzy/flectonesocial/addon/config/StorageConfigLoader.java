package org.misqzy.flectonesocial.addon.config;

import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.config.YamlConfigView;
import org.misqzy.flectonesocial.common.log.PluginLog;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

/**
 * Installs the default {@code storage.yml} inside the addon's data directory if absent
 * and parses it into a {@link StorageConfig}.
 */
public final class StorageConfigLoader {

    public static final String FILE_NAME = "storage.yml";

    private StorageConfigLoader() {}

    public static StorageConfig loadOrInstall(Path dataDirectory, Logger logger) {
        try {
            Files.createDirectories(dataDirectory);
            Path target = dataDirectory.resolve(FILE_NAME);
            if (!Files.exists(target)) {
                try (InputStream in = StorageConfigLoader.class.getClassLoader().getResourceAsStream(FILE_NAME)) {
                    if (in != null) {
                        Files.copy(in, target);
                    }
                }
            }
            return StorageConfig.from(YamlConfigView.load(target));
        } catch (IOException | RuntimeException e) {
            PluginLog.warn(logger, "loading " + FILE_NAME + ", using default H2 config", e);
            return StorageConfig.defaultH2();
        }
    }
}
