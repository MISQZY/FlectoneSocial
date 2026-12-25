package org.misqzy.flectonesocial.common.di;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.log.PluginLog;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.service.ChannelService;
import org.misqzy.flectonesocial.common.service.FriendService;
import org.misqzy.flectonesocial.common.service.LimitResolver;
import org.misqzy.flectonesocial.common.service.PartyService;
import org.misqzy.flectonesocial.common.service.SocialChatRouter;
import org.misqzy.flectonesocial.common.storage.SqlConnectionSettings;
import org.misqzy.flectonesocial.common.storage.Storage;
import org.misqzy.flectonesocial.common.storage.StorageFactory;

import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Manual DI composition root modeled directly after {@code FlectoneGrowthCore}:
 * holds an atomic {@link CoreState} snapshot so reloads hot-swap configuration and
 * database pools safely without torn reads or leaked HikariCP connections.
 */
public final class SocialCore {

    private record CoreState(
            StorageConfig storageConfig,
            SocialFeatureConfig featureConfig,
            Storage storage
    ) {}

    private static final long CLEANUP_INTERVAL_MS = 15_000L;

    private final Platform platform;
    private final NetworkMessenger messenger;
    private final FriendService friendService;
    private final PartyService partyService;
    private final ChannelService channelService;
    private final SocialChatRouter chatRouter;
    private final Object reloadLock = new Object();
    private final Queue<Runnable> channelSyncQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean channelSyncDraining = new AtomicBoolean();

    private volatile CoreState state;
    private volatile LimitResolver limitResolver = LimitResolver.DEFAULT;
    private volatile ScheduledTask cleanupTask;
    private volatile BiConsumer<SyncMessage, Set<UUID>> externalSyncObserver = (ignored, affected) -> {};
    private volatile boolean closed;

    private SocialCore(Platform platform, NetworkMessenger messenger,
                       StorageConfig storageConfig, SocialFeatureConfig featureConfig) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.messenger = messenger == null ? NetworkMessenger.DISABLED : messenger;

        Storage initialStorage = initStorage(platform, storageConfig);
        this.state = new CoreState(storageConfig, featureConfig, initialStorage);

        this.friendService = new FriendService(platform, this.messenger, this::storage, this::featureConfig);
        this.partyService = new PartyService(platform, this.messenger, this::storage, this::featureConfig, this.friendService);
        this.channelService = new ChannelService(platform, this.messenger, this::storage, this::featureConfig);
        this.channelService.setOnChannelRenamed(this.friendService::onChannelRenamed);
        this.chatRouter = new SocialChatRouter(this::featureConfig, this.friendService, this.channelService);

        this.channelService.loadAllFromStorage();
        this.partyService.loadAllFromStorage();
        this.messenger.setIncomingHandler(this::handleIncomingSync);

        this.cleanupTask = platform.scheduler().runAsyncTimer(() -> {
            if (closed) return;
            try {
                friendService.purgeExpiredRequests();
                partyService.purgeExpiredInvites();
                channelService.purgeExpiredInvites();
                partyService.purgeEmptyParties(platform::isPlayerOnline, System.currentTimeMillis());
            } catch (RuntimeException e) {
                PluginLog.warn(platform.logger(), "periodic expiry sweep", e);
            }
        }, CLEANUP_INTERVAL_MS, CLEANUP_INTERVAL_MS);
    }

    public static SocialCore bootstrap(Platform platform, NetworkMessenger messenger,
                                       StorageConfig storageConfig, SocialFeatureConfig featureConfig) {
        return new SocialCore(platform, messenger, storageConfig, featureConfig);
    }

    public StorageConfig storageConfig() { return state.storageConfig(); }
    public SocialFeatureConfig featureConfig() { return state.featureConfig(); }
    public Storage storage() { return state.storage(); }
    public Platform platform() { return platform; }
    public NetworkMessenger messenger() { return messenger; }
    public FriendService friends() { return friendService; }
    public PartyService parties() { return partyService; }
    public ChannelService channels() { return channelService; }
    public SocialChatRouter chatRouter() { return chatRouter; }
    public LimitResolver limitResolver() { return limitResolver; }
    public boolean isClosed() { return closed; }

    public void setEventListener(SocialEventListener listener) {
        friendService.setEventListener(listener);
        partyService.setEventListener(listener);
        channelService.setEventListener(listener);
    }

    public void setLimitResolver(LimitResolver limitResolver) {
        this.limitResolver = limitResolver == null ? LimitResolver.DEFAULT : limitResolver;
        friendService.setLimitResolver(this.limitResolver);
        partyService.setLimitResolver(this.limitResolver);
        channelService.setLimitResolver(this.limitResolver);
    }

    public void setExternalSyncObserver(Consumer<SyncMessage> observer) {
        this.externalSyncObserver = observer == null
                ? (ignored, affected) -> {}
                : (msg, affected) -> observer.accept(msg);
    }

    /**
     * Registers an observer that also receives the affected member UUIDs computed while applying
     * remote state diffs (e.g. members removed by {@link SyncMessage.PartyUpdated} or {@link SyncMessage.PartyDisbanded}).
     */
    public void setExternalSyncObserver(BiConsumer<SyncMessage, Set<UUID>> observer) {
        this.externalSyncObserver = observer == null ? (ignored, affected) -> {} : observer;
    }

    /**
     * Atomically swaps feature and storage configs; only reconnects HikariCP if storage settings changed.
     *
     * @return {@code true} if storage reconnected and all caches were reloaded
     */
    public boolean reload(StorageConfig newStorageConfig, SocialFeatureConfig newFeatureConfig) {
        synchronized (reloadLock) {
            if (closed) return false;
            CoreState current = this.state;
            Storage oldStorage = current.storage();
            boolean needReconnect = storageChanged(current.storageConfig(), oldStorage, newStorageConfig);

            Storage nextStorage = needReconnect ? initStorage(platform, newStorageConfig) : oldStorage;
            try {
                this.state = new CoreState(newStorageConfig, newFeatureConfig, nextStorage);
                if (needReconnect) {
                    friendService.clearCaches();
                    channelService.loadAllFromStorage();
                    partyService.loadAllFromStorage();
                }
            } catch (RuntimeException e) {
                if (needReconnect && nextStorage != oldStorage) {
                    nextStorage.close();
                }
                this.state = current;
                throw e;
            }

            if (needReconnect && oldStorage != nextStorage) {
                oldStorage.close();
            }
            return needReconnect;
        }
    }

    public void shutdown() {
        synchronized (reloadLock) {
            if (closed) return;
            closed = true;
            ScheduledTask task = cleanupTask;
            cleanupTask = null;
            if (task != null) task.cancel();

            messenger.setIncomingHandler(null);
            CoreState current = this.state;
            if (current != null && current.storage() != null) {
                current.storage().close();
            }
        }
    }

    private void handleIncomingSync(SyncMessage message) {
        if (closed || message == null) return;
        // ChannelInvalidated (both deleted=true and deleted=false) and ChannelRenamed are serialized
        // through a single ordered async queue so deletions can never be overtaken by stale SQL refreshes.
        if (message instanceof SyncMessage.ChannelInvalidated m) {
            enqueueChannelSync(() -> {
                channelService.applyRemoteChannelInvalidated(m);
                externalSyncObserver.accept(message, Set.of());
            });
            return;
        }
        if (message instanceof SyncMessage.ChannelRenamed m) {
            enqueueChannelSync(() -> {
                channelService.applyRemoteChannelRenamed(m);
                friendService.onChannelRenamed(m.oldNormalizedName(), m.newName());
                externalSyncObserver.accept(message, Set.of());
            });
            return;
        }

        Set<UUID> affected = Set.of();
        if (message instanceof SyncMessage.FriendRequestSent m) {
            friendService.applyRemoteFriendRequest(m);
        } else if (message instanceof SyncMessage.FriendRequestDenied m) {
            friendService.applyRemoteFriendRequestDenied(m);
        } else if (message instanceof SyncMessage.FriendAccepted m) {
            friendService.applyRemoteFriendAccepted(m);
        } else if (message instanceof SyncMessage.FriendRemoved m) {
            friendService.applyRemoteFriendRemoved(m);
        } else if (message instanceof SyncMessage.PartyUpdated m) {
            affected = partyService.applyRemotePartyUpdated(m);
        } else if (message instanceof SyncMessage.PartyDisbanded m) {
            affected = partyService.applyRemotePartyDisbanded(m);
        } else if (message instanceof SyncMessage.PartyInviteSent m) {
            partyService.applyRemotePartyInvite(m);
        } else if (message instanceof SyncMessage.ChannelInviteSent m) {
            channelService.applyRemoteChannelInvite(m);
        }
        externalSyncObserver.accept(message, affected);
    }

    private void enqueueChannelSync(Runnable task) {
        channelSyncQueue.add(task);
        scheduleChannelSyncDrain();
    }

    private void scheduleChannelSyncDrain() {
        if (closed || !channelSyncDraining.compareAndSet(false, true)) return;
        platform.scheduler().runAsync(() -> {
            try {
                Runnable next;
                while (!closed && (next = channelSyncQueue.poll()) != null) {
                    try {
                        next.run();
                    } catch (RuntimeException e) {
                        PluginLog.warn(platform.logger(), "processing incoming channel sync", e);
                    }
                }
            } finally {
                channelSyncDraining.set(false);
                if (!closed && !channelSyncQueue.isEmpty()) {
                    scheduleChannelSyncDrain();
                }
            }
        });
    }

    private static Storage initStorage(Platform platform, StorageConfig config) {
        Logger logger = platform.logger();
        Storage primary = null;
        try {
            primary = StorageFactory.create(logger, platform.dataFolder(), config, platform.driverProvider());
            if (primary.initialize()) {
                return primary;
            }
        } catch (RuntimeException | LinkageError e) {
            PluginLog.error(logger, config.storageType() + " storage bootstrap", e);
        }
        if (primary != null) {
            try {
                primary.close();
            } catch (RuntimeException e) {
                PluginLog.warn(logger, "closing failed primary storage", e);
            }
        }

        logger.severe(config.storageType() + " storage unavailable; falling back to embedded H2.");
        Storage fallback = StorageFactory.createFallback(logger, platform.dataFolder(), config, platform.driverProvider());
        if (fallback.initialize()) {
            return fallback;
        }
        try {
            fallback.close();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup
        }
        throw new IllegalStateException("All storage backends failed to initialize.");
    }

    private static boolean storageChanged(StorageConfig oldCfg, Storage oldStorage, StorageConfig newCfg) {
        if (oldStorage.type() != newCfg.storageType()) return true;
        SqlConnectionSettings a = oldCfg.sqlSettings();
        SqlConnectionSettings b = newCfg.sqlSettings();
        return switch (newCfg.storageType()) {
            case H2 -> !oldCfg.fileName().equals(newCfg.fileName()) || !a.tablePrefix().equals(b.tablePrefix());
            case MYSQL, MARIADB -> !a.equals(b);
        };
    }
}
