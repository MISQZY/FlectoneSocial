package org.misqzy.flectonesocial.addon;

import net.flectone.pulse.AddonInitializer;
import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.annotation.Addon;
import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.constant.AddonFileTarget;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.file.FileFacade;
import net.flectone.pulse.file.FilePathProvider;
import net.flectone.pulse.logging.FLogger;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.module.command.spy.SpyModule;
import net.flectone.pulse.module.message.chat.ChatModule;
import net.flectone.pulse.parser.string.MessageParser;
import net.flectone.pulse.parser.string.SingleMessageParser;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.adapter.PlatformServerAdapter;
import net.flectone.pulse.platform.registry.AddonConfigRegistry;
import net.flectone.pulse.platform.registry.CommandRegistry;
import net.flectone.pulse.platform.registry.ListenerRegistry;
import net.flectone.pulse.platform.registry.PermissionRegistry;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.platform.sender.MuteSender;
import net.flectone.pulse.platform.sender.ProxySender;
import net.flectone.pulse.scheduler.TaskScheduler;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.jspecify.annotations.NonNull;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.addon.bridge.PulseLoggerBridge;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.PulsePlatform;
import org.misqzy.flectonesocial.addon.bridge.PulseProxyMessenger;
import org.misqzy.flectonesocial.addon.bridge.PulseScheduler;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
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
import org.misqzy.flectonesocial.common.service.LimitResolver;
import org.misqzy.flectonesocial.common.storage.LibbyDriverProvider;

import java.nio.file.Path;
import java.util.Map;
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
    private volatile FPlayerService activeFPlayerService;
    private volatile PermissionChecker activePermissionChecker;
    private volatile CommandRegistry activeCommandRegistry;
    private volatile LimitResolver pulseLimitResolver;

    private AddonConfig<SocialAddonConfig> addonConfig;
    private AddonConfig<SocialMessageConfig> messageConfig;
    private AddonConfig<SocialCommandConfig> commandConfig;
    private AddonConfig<SocialPermissionConfig> permissionConfig;
    private AddonLocalization<SocialLocalization> localization;

    private LibbyDriverProvider driverProvider;
    private PulsePlatform pulsePlatform;
    private PulseProxyMessenger proxyMessenger;
    private PulseMessageSender messageSender;
    private SocialCore core;
    private SocialChatDispatcher chatDispatcher;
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
        StorageConfig storageConfig = StorageConfigLoader.loadOrInstall(resolvedDataDir, logger);
        SocialFeatureConfig featureConfig = buildFeatureConfig(fileFacade);

        FPlayerService fPlayerService = flectonePulse.get(FPlayerService.class);
        PermissionChecker permissionChecker = flectonePulse.get(PermissionChecker.class);
        this.activeFPlayerService = fPlayerService;
        this.activePermissionChecker = permissionChecker;
        SocialService pulseSocialService = flectonePulse.get(SocialService.class);
        MuteSender muteSender = flectonePulse.get(MuteSender.class);
        SpyModule spyModule = tryGet(flectonePulse, SpyModule.class);
        ProxyRegistry proxyRegistry = flectonePulse.get(ProxyRegistry.class);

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
            messageSender = new PulseMessageSender(messageConfig, localization);
        }
        messageSender.attach(flectonePulse.get(MessageDispatcher.class), pipeline, chatModule);

        if (core == null) {
            driverProvider = new LibbyDriverProvider(resolvedDataDir, logger);
            PlatformServerAdapter serverAdapter = flectonePulse.get(PlatformServerAdapter.class);
            PulseScheduler scheduler = new PulseScheduler(flectonePulse.get(TaskScheduler.class));
            pulsePlatform = new PulsePlatform(
                    resolvedDataDir, logger, scheduler, serverAdapter.getServerUUID(), driverProvider,
                    uuid -> {
                        FPlayer fp = fPlayerService.getFPlayer(uuid);
                        return fp != null && !fp.isUnknown() && fp.isOnline();
                    });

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
            core.setExternalSyncObserver(chatDispatcher::handleRemoteSync);
        } else {
            pulsePlatform.setOnlineCheck(uuid -> {
                FPlayer fp = fPlayerService.getFPlayer(uuid);
                return fp != null && !fp.isUnknown() && fp.isOnline();
            });
            core.reload(storageConfig, featureConfig);
        }

        chatDispatcher.attach(fPlayerService, pulseSocialService, muteSender, spyModule);

        ListenerRegistry listeners = flectonePulse.get(ListenerRegistry.class);
        listeners.register(proxyMessenger);
        if (socialListener != null) socialListener.deactivate();
        socialListener = new PulseSocialListener(
                core, chatDispatcher, fPlayerService, pulseSocialService, pipeline, () -> messageConfig.get());
        listeners.register(socialListener);

        CommandRegistry commandRegistry = flectonePulse.get(CommandRegistry.class);
        this.activeCommandRegistry = commandRegistry;
        if (commands != null) {
            unregisterCommandsSafely();
        }
        commands = new SocialCommands(
                core, messageSender, chatDispatcher, fPlayerService, pulseSocialService, proxyRegistry,
                permissionChecker, pipeline,
                flectonePulse.get(SingleMessageParser.class),
                flectonePulse.get(MessageParser.class),
                addonConfig, commandConfig, permissionConfig,
                () -> {
                    StorageConfig reloadedStorage = StorageConfigLoader.loadOrInstall(resolvedDataDir, logger);
                    core.reload(reloadedStorage, buildFeatureConfig(fileFacade));
                }
        );
        commands.registerAll(commandRegistry);

        // Populate online cache after startup or /flectonepulse reload
        core.platform().scheduler().runAsync(() -> {
            for (FPlayer online : fPlayerService.getPlatformFPlayers()) {
                if (!online.isUnknown() && !online.isConsole()) {
                    core.friends().loadPlayer(online.uuid(), online.name());
                }
            }
        });
    }

    @Override
    public void onDisable() {
        deactivateRuntime();
        // Note: onDisable() is called both during /flectonepulse reload AND on server shutdown.
        // Keeping SocialCore alive across reloads avoids tearing down the HikariCP pool unnecessarily;
        // full shutdown occurs via shutdownFully() or when FlectonePulse is shutting down.
        if (net.flectone.pulse.FlectonePulseAPI.isDisabling()) {
            shutdownFully();
        }
    }

    public void shutdownFully() {
        deactivateRuntime();
        shutdownCoreOnly();
        unregisterAddonConfigs();
        activeCommandRegistry = null;
        activeFPlayerService = null;
        activePermissionChecker = null;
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
}
