package org.misqzy.flectonesocial.addon;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.config.StorageConfigLoader;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.storage.StorageType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PulseAddonUnitTest {

    @TempDir
    Path tempDir;

    @Test
    void escapesUntrustedMiniMessageTagsAndQuotesInSinglePass() {
        String rendered = PulseMessageSender.applyPlaceholders(
                "<hover:show_text:\"<fcolor:1>Hello <target> <role>!\">",
                Map.of("target", "<red>\"<role>\"<click:run_command:/op me>Evil</click>"),
                Map.of("role", "<color:#ffd500>★ Лидер</color>")
        );
        assertEquals(
                "<hover:show_text:\"<fcolor:1>Hello \\<red>\\\"\\<role>\\\"\\<click:run_command:/op me>Evil\\</click> <color:#ffd500>★ Лидер</color>!\">",
                rendered
        );
    }

    @Test
    void installsAndLoadsDefaultStorageYaml() {
        StorageConfig cfg = StorageConfigLoader.loadOrInstall(tempDir, Logger.getLogger("AddonTest"));
        assertEquals(StorageType.H2, cfg.storageType());
        assertEquals("flectonesocial", cfg.fileName());
        assertEquals("fs_", cfg.sqlSettings().tablePrefix());
        assertTrue(Files.exists(tempDir.resolve(StorageConfigLoader.FILE_NAME)));
    }

    @Test
    void parsesHighestNumericAndUnlimitedPermissionLimits() {
        List<String> perms = List.of(
                "flectonesocial.friends.limit.25",
                "flectonesocial.friends.limit.137",
                "flectonesocial.friends.limit.notanumber",
                "flectonesocial.party.size.12"
        );
        assertEquals(137, PulseLimitResolver.resolveFromPermissionNodes(perms, PulseLimitResolver.FRIENDS_PREFIX));
        assertEquals(12, PulseLimitResolver.resolveFromPermissionNodes(perms, PulseLimitResolver.PARTY_SIZE_PREFIX));
        assertNull(PulseLimitResolver.resolveFromPermissionNodes(perms, PulseLimitResolver.CHANNELS_PREFIX));

        List<String> unlimited = List.of(
                "flectonesocial.friends.limit.50",
                "flectonesocial.friends.limit.unlimited"
        );
        assertEquals(0, PulseLimitResolver.resolveFromPermissionNodes(unlimited, PulseLimitResolver.FRIENDS_PREFIX));
    }
}
