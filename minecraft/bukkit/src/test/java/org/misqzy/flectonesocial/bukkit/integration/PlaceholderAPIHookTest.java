package org.misqzy.flectonesocial.bukkit.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPIImpl;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;

import java.io.File;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlaceholderAPIHookTest {

    @TempDir
    Path tempDir;

    private SocialCore core;

    @BeforeEach
    void setUp() {
        Platform platform = new Platform() {
            @Override public File dataFolder() { return tempDir.toFile(); }
            @Override public Logger logger() { return Logger.getLogger("PlaceholderTest"); }
            @Override public String serverId() { return "test"; }
            @Override public Scheduler scheduler() {
                return new Scheduler() {
                    private ScheduledTask noop() {
                        return new ScheduledTask() {
                            private boolean cancelled;
                            @Override public void cancel() { cancelled = true; }
                            @Override public boolean isCancelled() { return cancelled; }
                        };
                    }
                    @Override public ScheduledTask runAsync(Runnable task) { task.run(); return noop(); }
                    @Override public ScheduledTask runSync(Runnable task) { task.run(); return noop(); }
                    @Override public ScheduledTask runAsyncTimer(Runnable task, long d, long p) { return noop(); }
                };
            }
        };
        core = SocialCore.bootstrap(platform, NetworkMessenger.DISABLED,
                StorageConfig.defaultH2(), SocialFeatureConfig.defaults());
    }

    @AfterEach
    void tearDown() {
        if (core != null) core.shutdown();
    }

    @Test
    void resolvesFriendsPartyAndChannelPlaceholders() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        core.friends().sendRequest(alice, "Alice", bob, "Bob");
        core.friends().acceptRequest(bob, "Bob", alice);
        core.parties().createParty(alice, "Alice", "Explorers");
        core.channels().createChannel(alice, "Alice", "Builders", "BLD", null, true);
        core.friends().setChatMode(alice, "Alice", ChatMode.CHANNEL, "Builders");

        var api = new FlectoneSocialAPIImpl(core, Set.of(bob)::contains);
        var hook = new PlaceholderAPIHook(api);

        assertEquals("1", hook.resolve(alice, "friends_count"));
        assertEquals("1", hook.resolve(alice, "friends_online"));
        assertEquals("true", hook.resolve(alice, "party_in"));
        assertEquals("Explorers", hook.resolve(alice, "party_name"));
        assertEquals("1", hook.resolve(alice, "party_size"));
        assertEquals("Alice", hook.resolve(alice, "party_leader"));
        assertEquals("Builders", hook.resolve(alice, "channel"));
        assertEquals("BLD", hook.resolve(alice, "channel_tag"));
        assertEquals("CHANNEL", hook.resolve(alice, "chat_mode"));
        assertNull(hook.resolve(alice, "unknown_key"));
    }
}
