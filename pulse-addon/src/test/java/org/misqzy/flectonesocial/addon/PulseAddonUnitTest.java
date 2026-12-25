package org.misqzy.flectonesocial.addon;

import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.addon.bridge.NetworkPresenceCache;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.PulsePlayerLookup;
import org.misqzy.flectonesocial.addon.config.StorageConfigLoader;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.storage.StorageType;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void networkPresenceCacheDeduplicatesProxyDatabaseLookups() {
        UUID bobId = UUID.randomUUID();
        FPlayer offlineLocal = FPlayer.builder().id(1).uuid(bobId).name("Bob").online(false).build();
        FPlayer onlineDb = FPlayer.builder().id(1).uuid(bobId).name("Bob").online(true).build();
        AtomicInteger dbQueries = new AtomicInteger();

        FPlayerService players = (FPlayerService) Proxy.newProxyInstance(
                FPlayerService.class.getClassLoader(),
                new Class<?>[]{FPlayerService.class},
                (p, m, args) -> switch (m.getName()) {
                    case "getFPlayer" -> offlineLocal;
                    case "getFPlayerFromDatabase" -> {
                        dbQueries.incrementAndGet();
                        yield onlineDb;
                    }
                    default -> null;
                });
        ProxyRegistry proxyRegistry = (ProxyRegistry) Proxy.newProxyInstance(
                ProxyRegistry.class.getClassLoader(),
                new Class<?>[]{ProxyRegistry.class},
                (p, m, args) -> "hasEnabledProxy".equals(m.getName()));

        NetworkPresenceCache cache = new NetworkPresenceCache(15_000L);

        // First call hits DB; subsequent calls within TTL reuse cache
        assertTrue(PulsePlayerLookup.isOnlineAcrossProxy(players, proxyRegistry, cache, bobId));
        assertTrue(PulsePlayerLookup.isOnlineAcrossProxy(players, proxyRegistry, cache, bobId));
        assertTrue(PulsePlayerLookup.resolveLivePlayer(players, proxyRegistry, cache, bobId).isOnline());
        assertEquals(1, dbQueries.get());

        // Remote offline presence event overrides cache immediately without touching DB
        cache.recordPresence(bobId, offlineLocal, false);
        assertFalse(PulsePlayerLookup.isOnlineAcrossProxy(players, proxyRegistry, cache, bobId));
        assertEquals(1, dbQueries.get());
    }
}
