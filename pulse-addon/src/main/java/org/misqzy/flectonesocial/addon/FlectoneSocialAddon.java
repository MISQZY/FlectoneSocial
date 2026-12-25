package org.misqzy.flectonesocial.addon;

import net.flectone.pulse.AddonInitializer;
import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.annotation.Addon;
import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.constant.AddonFileTarget;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.file.FileFacade;
import net.flectone.pulse.file.FilePathProvider;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.logging.FLogger;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.lifecycle.ReloadEvent;
import net.flectone.pulse.module.command.spy.SpyModule;
import net.flectone.pulse.module.message.chat.ChatModule;
import net.flectone.pulse.parser.player.PlayerParser;
import net.flectone.pulse.parser.string.MessageParser;
import net.flectone.pulse.parser.string.SingleMessageParser;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.adapter.PlatformPlayerAdapter;
import net.flectone.pulse.platform.adapter.PlatformServerAdapter;
import net.flectone.pulse.platform.registry.AddonConfigRegistry;
import net.flectone.pulse.platform.registry.CommandRegistry;
import net.flectone.pulse.platform.registry.ListenerRegistry;
import net.flectone.pulse.platform.registry.PermissionRegistry;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.platform.sender.CooldownSender;
import net.flectone.pulse.platform.sender.MuteSender;
import net.flectone.pulse.platform.sender.ProxySender;
import net.flectone.pulse.scheduler.TaskScheduler;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.PlayerSwitchService;
import net.flectone.pulse.service.SocialService;
import org.jspecify.annotations.NonNull;
import org.misqzy.flectonesocial.addon.bridge.NetworkPresenceCache;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.addon.bridge.PulseLoggerBridge;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.PulsePlatform;
import org.misqzy.flectonesocial.addon.bridge.PulsePlayerLookup;
import org.misqzy.flectonesocial.addon.bridge.PulseProxyMessenger;
import org.misqzy.flectonesocial.addon.bridge.PulseScheduler;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.addon.command.SocialCommands;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
import org.misqzy.flectonesocial.addon.config.StorageConfigLoader;
import org.misqzy.flectonesocial.addon.listener.PulseSocialListener;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.log.PluginLog;
import org.misqzy.flectonesocial.common.service.LimitResolver;
import org.misqzy.flectonesocial.common.storage.LibbyDriverProvider;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Official FlectonePulse 1.16.0+ addon entry point.
 *
 * <p>Works both as a cross-platform standalone jar inside {@code FlectonePulse/addons/}
 * (discovered via generated {@code flectonepulse.yml}) and when registered programmatically
 * by {@code FlectoneSocialPlugin} via {@code AddonRegistry#register(AddonInitializer)}.</p>
 */
@Addon(
        id = "flectonesocial",
        name = "FlectoneSocial",
        version = BuildVersion.VERSION,
        authors = {"MISQZY"}
)
public final class FlectoneSocialAddon implements AddonInitializer {

    public static final String ADDON_KEY = "flectonesocial";

    private final Path customDataDirectory;
    private final Logger customLogger;
    private volatile Logger activeLogger;
    private volatile SocialEventListener eventListener;
    private volatile LimitResolver customLimitResolver;
    private volatile VoiceBridge voiceBridge = VoiceBridge.NOOP;
    private volatile Runnable onAddonReloaded = () -> {};
    private volatile FPlayerService activeFPlayerService;
    private volatile SocialService activePulseSocialService;
    private volatile PermissionChecker activePermissionChecker;
    private volatile CommandRegistry activeCommandRegistry;
    private volatile LimitResolver pulseLimitResolver;
    private volatile boolean pulseReloadInProgress;
    private final AtomicBoolean reloadTrackerRegistered = new AtomicBoolean();
    private final Object commandReloadLock = new Object();

    private volatile AddonConfig<SocialAddonConfig> addonConfig;
    private volatile AddonConfig<SocialMessageConfig> messageConfig;
    private volatile AddonConfig<SocialCommandConfig> commandConfig;
    private volatile AddonConfig<SocialPermissionConfig> permissionConfig;
    private volatile AddonLocalization<SocialLocalization> localization;

    private final NetworkPresenceCache presenceCache = new NetworkPresenceCache();
    private LibbyDriverProvider driverProvider;
    private PulsePlatform pulsePlatform;
    private PulseProxyMessenger proxyMessenger;
    private PulseMessageSender messageSender;
    private volatile SocialCore core;
    private volatile SocialChatDispatcher chatDispatcher;
    private PulseSocialListener socialListener;
    private SocialCommands commands;
    private Path resolvedDataDir;

    /** No-arg constructor required for standalone addon discovery in {@code FlectonePulse/addons/}. */
    public FlectoneSocialAddon() {
        this(null, null, SocialEventListener.NOOP);
    }

    /** Constructor used by platform wrappers (e.g. Bukkit plugin) supplying a dedicated data directory and event bridge. */
    public FlectoneSocialAddon(Path customDataDirectory, Logger logger, SocialEventListener eventListener) {
        this.customDataDirectory = customDataDirectory;
        this.customLogger = logger;
        this.activeLogger = logger != null ? logger : Logger.getLogger("FlectoneSocial");
        this.eventListener = eventListener == null ? SocialEventListener.NOOP : eventListener;
    }

    public SocialCore core() {
        return core;
    }

    public SocialAddonConfig addonConfig() {
        return addonConfig != null ? addonConfig.get() : null;
    }

    public SocialMessageConfig messageConfig() {
        return messageConfig != null ? messageConfig.get() : null;
    }

    public LimitResolver pulseLimitResolver() {
        return pulseLimitResolver;
    }

    public FPlayerService fPlayerService() {
        return activeFPlayerService;
    }

    public SocialService pulseSocialService() {
        return activePulseSocialService;
    }

    public void setLimitResolver(LimitResolver resolver) {
        this.customLimitResolver = resolver;
        if (core != null) {
            core.setLimitResolver(resolver != null ? resolver : pulseLimitResolver);
        }
    }

    public void setEventListener(SocialEventListener listener) {
        this.eventListener = listener == null ? SocialEventListener.NOOP : listener;
        if (core != null) core.setEventListener(this.eventListener);
        if (chatDispatcher != null) chatDispatcher.setEventListener(this.eventListener);
    }

    public VoiceBridge voiceBridge() {
        return voiceBridge;
    }

    public void setVoiceBridge(VoiceBridge bridge) {
        this.voiceBridge = bridge == null ? VoiceBridge.NOOP : bridge;
        if (chatDispatcher != null) {
            chatDispatcher.setVoiceBridge(this.voiceBridge);
        }
    }

    public void setOnAddonReloaded(Runnable callback) {
        this.onAddonReloaded = callback == null ? () -> {} : callback;
    }

    @Override
    public void onLoad(@NonNull FlectonePulse flectonePulse) {
        if (customLogger == null) {
            FLogger fLogger = tryGet(flectonePulse, FLogger.class);
            if (fLogger != null) {
                this.activeLogger = PulseLoggerBridge.adapt(fLogger);
            }
        }

        AddonConfigRegistry configs = flectonePulse.get(AddonConfigRegistry.class);

        addonConfig = configs.registerResource(
                AddonFileTarget.CONFIG, ADDON_KEY, SocialAddonConfig.class, "config/config.yml",
                "FlectoneSocial feature settings (storage lives in storage.yml)");
        messageConfig = configs.registerResource(
                AddonFileTarget.MESSAGE, ADDON_KEY, SocialMessageConfig.class, "config/message.yml",
                "FlectoneSocial message destinations and relational tags");
        commandConfig = configs.registerResource(
                AddonFileTarget.COMMAND, ADDON_KEY, SocialCommandConfig.class, "config/command.yml",
                "FlectoneSocial command aliases and pagination");
        permissionConfig = configs.registerResource(
                AddonFileTarget.PERMISSION, ADDON_KEY, SocialPermissionConfig.class, "config/permission.yml",
                "FlectoneSocial permissions");
        localization = configs.registerLocalizationResources(
                ADDON_KEY, SocialLocalization.class,
                Map.of(
                        "en_us", "localizations/en_us.yml",
                        "ru_ru", "localizations/ru_ru.yml"
                ),
                "FlectoneSocial localized messages");
    }

    @Override
    public void onEnable(@NonNull FlectonePulse flectonePulse) {
        if (addonConfig == null) {
            onLoad(flectonePulse);
        }
        if (!addonConfig.get().enable()) {
            // Addon was toggled off (e.g. during /flectonepulse reload) -> tear down active runtime cleanly
            deactivateRuntime();
            shutdownCoreOnly();
            return;
        }

        Logger logger = this.activeLogger;
        PermissionRegistry permissionRegistry = flectonePulse.get(PermissionRegistry.class);
        registerPermissions(permissionRegistry);

        FileFacade fileFacade = flectonePulse.get(FileFacade.class);
        PulseChatRegistrar.registerChats(
                fileFacade, permissionRegistry, addonConfig.get(), permissionConfig.get());

        resolvedDataDir = resolveDataDirectory(flectonePulse);
        SocialFeatureConfig featureConfig = buildFeatureConfig(fileFacade);

        FPlayerService fPlayerService = flectonePulse.get(FPlayerService.class);
        PermissionChecker permissionChecker = flectonePulse.get(PermissionChecker.class);
        SocialService pulseSocialService = flectonePulse.get(SocialService.class);
        this.activeFPlayerService = fPlayerService;
        this.activePulseSocialService = pulseSocialService;
        this.activePermissionChecker = permissionChecker;
        MuteSender muteSender = flectonePulse.get(MuteSender.class);
        CooldownSender cooldownSender = tryGet(flectonePulse, CooldownSender.class);
        SpyModule spyModule = tryGet(flectonePulse, SpyModule.class);
        ProxyRegistry proxyRegistry = flectonePulse.get(ProxyRegistry.class);
        PlayerSwitchService playerSwitchService = tryGet(flectonePulse, PlayerSwitchService.class);

        if (proxyMessenger == null) {
            proxyMessenger = new PulseProxyMessenger(logger);
        }
        proxyMessenger.attach(
                proxyRegistry,
                flectonePulse.get(ProxySender.class),
                fPlayerService
        );

        MessagePipeline pipeline = flectonePulse.get(MessagePipeline.class);
        ChatModule chatModule = tryGet(flectonePulse, ChatModule.class);

        if (messageSender == null) {
            messageSender = new PulseMessageSender(messageConfig, commandConfig, localization);
        }
        messageSender.attach(flectonePulse.get(MessageDispatcher.class), pipeline, chatModule);

        java.util.function.Predicate<java.util.UUID> onlineCheck =
                uuid -> PulsePlayerLookup.isOnlineAcrossProxy(fPlayerService, proxyRegistry, presenceCache, uuid);

        boolean existingCore = (core != null);
        if (!existingCore) {
            StorageConfig storageConfig = StorageConfigLoader.loadOrInstall(resolvedDataDir, logger);
            driverProvider = new LibbyDriverProvider(resolvedDataDir, logger);
            PlatformServerAdapter serverAdapter = flectonePulse.get(PlatformServerAdapter.class);
            PulseScheduler scheduler = new PulseScheduler(flectonePulse.get(TaskScheduler.class));
            pulsePlatform = new PulsePlatform(
                    resolvedDataDir, logger, scheduler, serverAdapter.getServerUUID(), driverProvider,
                    onlineCheck);

            core = SocialCore.bootstrap(pulsePlatform, proxyMessenger, storageConfig, featureConfig);
            core.setEventListener(eventListener);

            pulseLimitResolver = new PulseLimitResolver(
                    () -> activeFPlayerService,
                    () -> activePermissionChecker,
                    () -> addonConfig.get()
            );
            core.setLimitResolver(customLimitResolver != null ? customLimitResolver : pulseLimitResolver);

            chatDispatcher = new SocialChatDispatcher(core, messageSender);
            chatDispatcher.setEventListener(eventListener);
            chatDispatcher.setVoiceBridge(voiceBridge);
            core.setExternalSyncObserver((msg, affected) -> chatDispatcher.handleRemoteSync(msg, affected));
        } else {
            pulsePlatform.setOnlineCheck(onlineCheck);
            chatDispatcher.setVoiceBridge(voiceBridge);
        }

        PlatformPlayerAdapter platformPlayerAdapter = tryGet(flectonePulse, PlatformPlayerAdapter.class);
        chatDispatcher.setPresenceCache(presenceCache);
        chatDispatcher.attach(fPlayerService, pulseSocialService, muteSender, spyModule,
                platformPlayerAdapter, cooldownSender);

        ListenerRegistry listeners = flectonePulse.get(ListenerRegistry.class);
        if (reloadTrackerRegistered.compareAndSet(false, true)) {
            listeners.registerPermanent(new ReloadTracker(this));
        }
        listeners.register(proxyMessenger);
        if (socialListener != null) socialListener.deactivate();
        socialListener = new PulseSocialListener(
                core, chatDispatcher, fPlayerService, pulseSocialService,
                playerSwitchService, proxyRegistry, fileFacade, pipeline, () -> messageConfig.get(), presenceCache);
        listeners.register(socialListener);

        CommandRegistry commandRegistry = flectonePulse.get(CommandRegistry.class);
        this.activeCommandRegistry = commandRegistry;
        if (commands != null) {
            unregisterCommandsSafely();
        }
        commands = new SocialCommands(
                core, messageSender, chatDispatcher, fPlayerService, pulseSocialService, proxyRegistry,
                permissionChecker, pipeline, fileFacade,
                tryGet(flectonePulse, PlayerParser.class),
                flectonePulse.get(SingleMessageParser.class),
                flectonePulse.get(MessageParser.class),
                addonConfig, commandConfig, permissionConfig, presenceCache,
                () -> reloadFromCommand(fileFacade, permissionRegistry, fPlayerService, logger)
        );
        commands.registerAll(commandRegistry);

        // Offload storage reload (on /flectonepulse reload) and online player cache population off main thread
        core.platform().scheduler().runAsync(() -> {
            if (existingCore) {
                StorageConfig reloadedStorage = StorageConfigLoader.loadOrInstall(resolvedDataDir, logger);
                core.reload(reloadedStorage, featureConfig);
                voiceBridge.onConfigReloaded();
            }
            loadOnlinePlayers(fPlayerService);
        });
    }

    private void reloadFromCommand(FileFacade fileFacade, PermissionRegistry permissionRegistry,
                                   FPlayerService fPlayerService, Logger logger) {
        synchronized (commandReloadLock) {
            SocialCore activeCore = this.core;
            if (activeCore == null) return;
            try {
                fileFacade.reload();
            } catch (IOException | RuntimeException e) {
                PluginLog.warn(logger, "reloading FlectonePulse config files", e);
            }
            if (addonConfig != null && !addonConfig.get().enable()) {
                presenceCache.clear();
                activeCore.platform().scheduler().runSync(() -> {
                    deactivateRuntime();
                    shutdownCoreOnly();
                    voiceBridge.onConfigReloaded();
                    onAddonReloaded.run();
                });
                return;
            }
            activeCore.platform().scheduler().runSync(() -> {
                registerPermissions(permissionRegistry);
                PulseChatRegistrar.registerChats(
                        fileFacade, permissionRegistry, addonConfig.get(), permissionConfig.get());
            });

            presenceCache.clear();
            StorageConfig reloadedStorage = StorageConfigLoader.loadOrInstall(resolvedDataDir, logger);
            boolean reconnected = activeCore.reload(reloadedStorage, buildFeatureConfig(fileFacade));
            if (!reconnected) {
                activeCore.channels().loadAllFromStorage();
                activeCore.parties().loadAllFromStorage();
            }
            voiceBridge.onConfigReloaded();
            onAddonReloaded.run();
            loadOnlinePlayers(fPlayerService);
        }
    }

    private void loadOnlinePlayers(FPlayerService fPlayerService) {
        if (core == null || fPlayerService == null) return;
        for (FPlayer online : fPlayerService.getPlatformFPlayers()) {
            if (!online.isUnknown() && !online.isConsole()) {
                core.friends().loadPlayer(online.uuid(), online.name());
            }
        }
    }

    @Override
    public void onDisable() {
        deactivateRuntime();
        // Keep SocialCore/HikariCP alive ONLY across /flectonepulse reload (ReloadEvent START..END);
        // shut down fully on server shutdown or standalone AddonRegistry.unregister().
        if (net.flectone.pulse.FlectonePulseAPI.isDisabling() || !pulseReloadInProgress) {
            shutdownFully();
        }
    }

    public void shutdownFully() {
        pulseReloadInProgress = false;
        deactivateRuntime();
        shutdownCoreOnly();
        unregisterAddonConfigs();
        activeCommandRegistry = null;
        activeFPlayerService = null;
        activePulseSocialService = null;
        activePermissionChecker = null;
        presenceCache.clear();
    }

    private void deactivateRuntime() {
        if (socialListener != null) {
            socialListener.deactivate();
            socialListener = null;
        }
        if (proxyMessenger != null) {
            proxyMessenger.deactivate();
        }
        unregisterCommandsSafely();
        commands = null;
    }

    private void unregisterCommandsSafely() {
        SocialCommands current = this.commands;
        CommandRegistry registry = this.activeCommandRegistry;
        if (current == null || registry == null) return;
        try {
            current.unregisterAll(registry);
        } catch (RuntimeException ignored) {
            // Command registry may already be shutting down
        }
    }

    private void shutdownCoreOnly() {
        if (core != null) {
            core.shutdown();
            core = null;
        }
        if (driverProvider != null) {
            driverProvider.close();
            driverProvider = null;
        }
        chatDispatcher = null;
    }

    private void unregisterAddonConfigs() {
        runQuietly(() -> { if (addonConfig != null) { addonConfig.unregister(); addonConfig = null; } });
        runQuietly(() -> { if (messageConfig != null) { messageConfig.unregister(); messageConfig = null; } });
        runQuietly(() -> { if (commandConfig != null) { commandConfig.unregister(); commandConfig = null; } });
        runQuietly(() -> { if (permissionConfig != null) { permissionConfig.unregister(); permissionConfig = null; } });
        runQuietly(() -> { if (localization != null) { localization.unregister(); localization = null; } });
    }

    private static void runQuietly(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
            // Registry may already be torn down
        }
    }

    private SocialFeatureConfig buildFeatureConfig(FileFacade fileFacade) {
        return addonConfig.get().toFeatureConfig(
                PulseChatRegistrar.resolveTrigger(fileFacade, PulseChatRegistrar.CHAT_PARTY, PulseChatRegistrar.DEFAULT_PARTY_TRIGGER),
                PulseChatRegistrar.resolveTrigger(fileFacade, PulseChatRegistrar.CHAT_FRIENDS, PulseChatRegistrar.DEFAULT_FRIENDS_TRIGGER),
                PulseChatRegistrar.resolveTrigger(fileFacade, PulseChatRegistrar.CHAT_CHANNEL, PulseChatRegistrar.DEFAULT_CHANNEL_TRIGGER)
        );
    }

    private static <T> T tryGet(FlectonePulse pulse, Class<T> type) {
        try {
            return pulse.get(type);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void registerPermissions(PermissionRegistry permissions) {
        SocialPermissionConfig p = permissionConfig.get();
        permissions.register(p.safeFriend());
        permissions.register(p.safeParty());
        permissions.register(p.safeChannel());
        permissions.register(p.safeChannelCreate());
        permissions.register(p.safeAdmin());
    }

    private Path resolveDataDirectory(FlectonePulse pulse) {
        if (customDataDirectory != null) return customDataDirectory;
        FilePathProvider pathProvider = pulse.get(FilePathProvider.class);
        FileFacade fileFacade = pulse.get(FileFacade.class);
        Path pulseRoot = pathProvider.get(fileFacade.config()).getParent();
        return pulseRoot.resolve(AddonInitializer.ADDONS_FOLDER).resolve(ADDON_KEY);
    }

    /** Public listener so FlectonePulse's reflective {@code @Pulse} dispatcher can track reload boundaries. */
    public static final class ReloadTracker implements PulseListener {
        private final WeakReference<FlectoneSocialAddon> ref;

        ReloadTracker(FlectoneSocialAddon addon) {
            this.ref = new WeakReference<>(addon);
        }

        @Pulse(priority = Event.Priority.LOW)
        public Event onReload(ReloadEvent event) {
            FlectoneSocialAddon addon = ref.get();
            if (addon == null) return event;
            if (event.type() == ReloadEvent.Type.START) {
                addon.pulseReloadInProgress = true;
            } else if (event.type() == ReloadEvent.Type.END) {
                addon.pulseReloadInProgress = false;
            }
            return event;
        }
    }
}
