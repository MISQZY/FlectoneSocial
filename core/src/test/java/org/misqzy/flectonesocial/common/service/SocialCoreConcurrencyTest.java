package org.misqzy.flectonesocial.common.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;
import org.misqzy.flectonesocial.common.storage.SqlConnectionSettings;
import org.misqzy.flectonesocial.common.storage.StorageType;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SocialCoreConcurrencyTest {

    @TempDir
    Path tempDir;

    private SocialCore core;

    @BeforeEach
    void setUp() {
        Platform platform = new Platform() {
            @Override public File dataFolder() { return tempDir.toFile(); }
            @Override public Logger logger() { return Logger.getLogger("ConcurrencyTest"); }
            @Override public String serverId() { return "conc-srv"; }
            @Override public Scheduler scheduler() {
                return new Scheduler() {
                    private ScheduledTask done() {
                        return new ScheduledTask() {
                            private boolean cancelled;
                            @Override public void cancel() { cancelled = true; }
                            @Override public boolean isCancelled() { return cancelled; }
                        };
                    }
                    @Override public ScheduledTask runAsync(Runnable task) { task.run(); return done(); }
                    @Override public ScheduledTask runSync(Runnable task) { task.run(); return done(); }
                    @Override public ScheduledTask runAsyncTimer(Runnable task, long d, long p) { return done(); }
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
    void concurrentFriendAcceptsRespectMaxLimitAndFireEventOncePerPair() throws Exception {
        UUID hub = UUID.randomUUID();
        core.friends().loadPlayer(hub, "Hub");

        // Cap hub to 3 friends max
        core.setLimitResolver(new LimitResolver() {
            @Override public int maxFriends(UUID u, int d) { return u.equals(hub) ? 3 : d; }
        });

        AtomicInteger addedEvents = new AtomicInteger();
        core.setEventListener(new SocialEventListener() {
            @Override public void onFriendAdded(Friendship f, UUID actor) { addedEvents.incrementAndGet(); }
        });

        int contenders = 10;
        List<UUID> peers = new ArrayList<>();
        for (int i = 0; i < contenders; i++) {
            UUID peer = UUID.randomUUID();
            peers.add(peer);
            core.friends().loadPlayer(peer, "Peer" + i);
            assertEquals(FriendService.ActionStatus.SUCCESS,
                    core.friends().sendRequest(peer, "Peer" + i, hub, "Hub").status());
        }

        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<FriendService.ActionStatus>> futures = new ArrayList<>();
        for (UUID peer : peers) {
            futures.add(pool.submit(() -> {
                start.await();
                return core.friends().acceptRequest(hub, "Hub", peer).status();
            }));
        }
        start.countDown();
        int successes = 0;
        for (Future<FriendService.ActionStatus> f : futures) {
            if (f.get(15, TimeUnit.SECONDS) == FriendService.ActionStatus.SUCCESS) {
                successes++;
            }
        }
        pool.shutdownNow();

        assertEquals(3, successes);
        assertEquals(3, addedEvents.get());
        assertEquals(3, core.friends().getCachedFriendUuids(hub).size());
    }

    @Test
    void concurrentOpenPartyJoinsNeverExceedMaxPartySize() throws Exception {
        UUID leader = UUID.randomUUID();
        core.parties().createParty(leader, "Leader", "Raid");
        core.parties().toggleOpen(leader);

        core.setLimitResolver(new LimitResolver() {
            @Override public int maxPartySize(UUID u, int d) { return 4; }
        });

        int joiners = 12;
        ExecutorService pool = Executors.newFixedThreadPool(joiners);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PartyService.Status>> futures = new ArrayList<>();
        for (int i = 0; i < joiners; i++) {
            UUID uid = UUID.randomUUID();
            String name = "Joiner" + i;
            futures.add(pool.submit(() -> {
                start.await();
                return core.parties().joinOpenParty(uid, name, leader).status();
            }));
        }
        start.countDown();
        int joined = 0;
        for (Future<PartyService.Status> f : futures) {
            if (f.get(15, TimeUnit.SECONDS) == PartyService.Status.SUCCESS) joined++;
        }
        pool.shutdownNow();

        assertEquals(3, joined); // leader + 3 joiners = 4
        assertEquals(4, core.parties().getPartyOf(leader).orElseThrow().size());
    }

    @Test
    void reloadWithChangedDatabaseSwapsPoolAndClearsStaleCaches() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");
        core.friends().sendRequest(alice, "Alice", bob, "Bob");
        core.friends().acceptRequest(bob, "Bob", alice);
        core.channels().createChannel(alice, "Alice", "OldRoom", "OLD", null, true);

        assertTrue(core.friends().areFriendsCached(alice, bob));
        assertTrue(core.channels().getChannel("OldRoom").isPresent());

        // Switch to a brand-new H2 database file
        SqlConnectionSettings sql = StorageConfig.defaultH2().sqlSettings();
        StorageConfig secondDb = new StorageConfig(StorageType.H2, "second_db", sql);
        core.reload(secondDb, SocialFeatureConfig.defaults());

        assertFalse(core.friends().areFriendsCached(alice, bob));
        assertTrue(core.friends().getCachedSettings(alice).isEmpty());
        assertTrue(core.channels().getChannel("OldRoom").isEmpty());
        assertTrue(core.storage().testConnection());
    }
}
