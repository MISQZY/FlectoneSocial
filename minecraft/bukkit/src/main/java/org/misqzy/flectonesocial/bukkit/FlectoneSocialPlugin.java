package org.misqzy.flectonesocial.bukkit;

import net.flectone.pulse.AddonInitializer;
import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.FlectonePulseAPI;
import net.flectone.pulse.platform.registry.AddonRegistry;
import net.flectone.pulse.service.FPlayerService;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.misqzy.flectonesocial.addon.FlectoneSocialAddon;
import org.misqzy.flectonesocial.addon.bridge.PulsePlayerLookup;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPIImpl;
import org.misqzy.flectonesocial.bukkit.integration.BukkitPermissionLimitResolver;
import org.misqzy.flectonesocial.bukkit.integration.FlectonePulseLifecycleHook;
import org.misqzy.flectonesocial.bukkit.integration.PlaceholderAPIHook;
import org.misqzy.flectonesocial.bukkit.integration.SimpleVoiceChatHook;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.log.PluginLog;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToIntFunction;

/**
 * Bukkit/Paper/Folia wrapper plugin for FlectoneSocial.
 *
 * <p>Hooks into FlectonePulse's {@code EnableEvent.Type.INIT} during {@link #onLoad()} when
 * FlectonePulse is already loaded (so configs merge in a single pass and commands register
 * before Brigadier freezes), and falls back cleanly via {@link FlectonePulseLifecycleHook}
 * for delayed startups, {@code /flectonepulse reload}, and runtime restarts.</p>
 */
public final class FlectoneSocialPlugin extends JavaPlugin implements FlectonePulseLifecycleHook.Callbacks {

    private BukkitGlobalScheduler globalScheduler;
    private FlectonePulseLifecycleHook lifecycleHook;
    private volatile FlectoneSocialAddon addon;
    private volatile boolean unloaded;
    private final AtomicBoolean duplicateDisabling = new AtomicBoolean();
    private volatile PlaceholderAttachment placeholderAttachment;
    private volatile BukkitPermissionLimitResolver limitResolver;
    private volatile FlectoneSocialAPI activeApi;
    private OptionalIntegrationsListener optionalIntegrationsListener;
    private volatile VoiceBridge voiceBridge = VoiceBridge.NOOP;
    private Runnable voiceShutdown;

    @Override
    public void onLoad() {
        runSafe("preparing FlectonePulse lifecycle hook for EnableEvent(INIT)",
                () -> lifecycleHook = FlectonePulseLifecycleHook.prepareEarly(this, this));
    }

    @Override
    public void onEnable() {
        if (duplicateDisabling.get()) {
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        globalScheduler = new BukkitGlobalScheduler(this);
        optionalIntegrationsListener = new OptionalIntegrationsListener();
        Bukkit.getPluginManager().registerEvents(optionalIntegrationsListener, this);
        runSafe("hooking Simple Voice Chat", this::registerVoiceChatIfPresent);
        if (lifecycleHook != null) {
            lifecycleHook.activate(globalScheduler);
        } else {
            lifecycleHook = FlectonePulseLifecycleHook.start(this, globalScheduler, this);
        }
    }

    @Override
    public void onDisable() {
        unloaded = true;
        if (optionalIntegrationsListener != null) {
            runSafe("unregistering optional integration listener", () -> HandlerList.unregisterAll(optionalIntegrationsListener));
            optionalIntegrationsListener = null;
        }
        shutdownVoiceChat();
        runSafe("shutting down FlectonePulse lifecycle hook", () -> {
            if (lifecycleHook != null) {
                lifecycleHook.shutdown();
                lifecycleHook = null;
            }
        });
        // Safeguard in case shutdown occurred while detached (unregisterSilently checks Pulse readiness)
        detachFromPulse(true);
    }

    @Override
    public void onPulseInit() {
        runSafe("early-registering FlectoneSocial addon on INIT", () -> PulseAttachment.ensureRegistered(this));
    }

    @Override
    public boolean attachToPulse() {
        try {
            return PulseAttachment.attach(this);
        } catch (RuntimeException | LinkageError e) {
            getLogger().warning("Failed to attach to FlectonePulse: " + PluginLog.describe(e));
            detachFromPulse(false);
            return false;
        }
    }

    @Override
    public void detachFromPulse(boolean pulseStillRunning) {
        teardownBukkitServices();
        runSafe("unregistering FlectonePulse addon", () -> {
            FlectoneSocialAddon current = this.addon;
            this.addon = null;
            if (current != null) {
                current.setEventListener(SocialEventListener.NOOP);
                current.setVoiceBridge(VoiceBridge.NOOP);
                current.setOnAddonReloaded(null);
                if (pulseStillRunning) {
                    PulseAttachment.unregisterSilently(current);
                }
                current.shutdownFully();
            }
        });
    }

    @Override
    public void onPulseReloaded(boolean successful, String failureMessage) {
        if (!successful) {
            getLogger().warning("FlectonePulse reload reported failure ("
                    + (failureMessage != null ? failureMessage : "unknown") + "); keeping current FlectoneSocial state.");
            return;
        }
        FlectoneSocialAddon current = this.addon;
        if (current != null) {
            if (current.core() != null) {
                wireLimitResolver(current);
                wireBukkitServices(current);
                current.setVoiceBridge(voiceBridge);
                current.setOnAddonReloaded(this::handleAddonReloaded);
            } else {
                // Addon was disabled via addons.flectonesocial.enable: false
                teardownBukkitServices();
                voiceBridge.onConfigReloaded();
            }
        }
        getLogger().info("FlectoneSocial refreshed after FlectonePulse reload.");
    }

    private void handleAddonReloaded() {
        if (unloaded || globalScheduler == null) return;
        globalScheduler.runGlobal(() -> {
            FlectoneSocialAddon current = this.addon;
            if (current == null || current.core() == null) {
                teardownBukkitServices();
                return;
            }
            BukkitPermissionLimitResolver resolver = this.limitResolver;
            if (resolver != null) {
                resolver.refreshAllOnline();
            }
        });
    }

    private void teardownBukkitServices() {
        unregisterLimitResolver();
        activeApi = null;
        runSafe("unregistering PlaceholderAPI expansion", () -> {
            PlaceholderAttachment current = this.placeholderAttachment;
            this.placeholderAttachment = null;
            if (current != null) {
                current.unregister();
            }
        });
        runSafe("unregistering Bukkit services", () -> Bukkit.getServicesManager().unregisterAll(this));
    }

    private void wireLimitResolver(FlectoneSocialAddon current) {
        unregisterLimitResolver();
        BukkitPermissionLimitResolver resolver = new BukkitPermissionLimitResolver(current.pulseLimitResolver(), globalScheduler);
        Bukkit.getPluginManager().registerEvents(resolver, this);
        resolver.hookLuckPermsIfPresent();
        resolver.refreshAllOnline();
        this.limitResolver = resolver;
        current.setLimitResolver(resolver);
    }

    private void unregisterLimitResolver() {
        BukkitPermissionLimitResolver current = this.limitResolver;
        this.limitResolver = null;
        if (current != null) {
            runSafe("unregistering BukkitPermissionLimitResolver", () -> {
                HandlerList.unregisterAll(current);
                current.close();
            });
        }
    }

    private void wireBukkitServices(FlectoneSocialAddon current) {
        SocialCore core = current.core();
        if (core == null) return;
        ToIntFunction<UUID> onlineFriendsCounter = PulseAttachment.buildOnlineFriendsCounter(current, core);
        FlectoneSocialAPI api = new FlectoneSocialAPIImpl(core, onlineFriendsCounter,
                uuid -> this.voiceBridge.isPlayerInAnyVoiceGroup(uuid));
        this.activeApi = api;
        Bukkit.getServicesManager().unregisterAll(this);
        Bukkit.getServicesManager().register(FlectoneSocialAPI.class, api, this, ServicePriority.Normal);
        syncPlaceholderRegistration(api);
    }

    private void registerVoiceChatIfPresent() {
        if (voiceShutdown != null || !Bukkit.getPluginManager().isPluginEnabled("voicechat")) return;
        VoiceChatAttachment.register(this);
    }

    private void shutdownVoiceChat() {
        runSafe("shutting down Simple Voice Chat hook", () -> {
            if (voiceShutdown != null) {
                voiceShutdown.run();
                voiceShutdown = null;
            }
            voiceBridge = VoiceBridge.NOOP;
            FlectoneSocialAddon current = this.addon;
            if (current != null) {
                current.setVoiceBridge(VoiceBridge.NOOP);
            }
        });
    }

    private final class OptionalIntegrationsListener implements Listener {
        @EventHandler
        public void onPluginEnable(PluginEnableEvent event) {
            String name = event.getPlugin().getName();
            if ("PlaceholderAPI".equals(name) && activeApi != null) {
                runSafe("hooking late-loaded PlaceholderAPI", () -> syncPlaceholderRegistration(activeApi));
            } else if ("voicechat".equals(name)) {
                runSafe("hooking late-loaded Simple Voice Chat", FlectoneSocialPlugin.this::registerVoiceChatIfPresent);
            } else if ("LuckPerms".equals(name)) {
                BukkitPermissionLimitResolver resolver = FlectoneSocialPlugin.this.limitResolver;
                if (resolver != null) {
                    runSafe("hooking late-loaded LuckPerms", resolver::hookLuckPermsIfPresent);
                }
            }
        }

        @EventHandler
        public void onPluginDisable(PluginDisableEvent event) {
            String name = event.getPlugin().getName();
            if ("PlaceholderAPI".equals(name)) {
                PlaceholderAttachment current = placeholderAttachment;
                placeholderAttachment = null;
                if (current != null) {
                    runSafe("unregistering PlaceholderAPI expansion", current::unregister);
                }
            } else if ("voicechat".equals(name)) {
                shutdownVoiceChat();
            }
        }
    }

    private void syncPlaceholderRegistration(FlectoneSocialAPI api) {
        boolean papiEnabled = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
        if (papiEnabled) {
            PlaceholderAttachment current = this.placeholderAttachment;
            if (current == null || !current.isRegistered()) {
                this.placeholderAttachment = PlaceholderAttachment.tryRegister(this);
            }
        } else {
            PlaceholderAttachment current = this.placeholderAttachment;
            this.placeholderAttachment = null;
            if (current != null) {
                runSafe("unregistering PlaceholderAPI expansion", current::unregister);
            }
        }
    }

    private void disableDueToDuplicateAddon() {
        if (!duplicateDisabling.compareAndSet(false, true)) return;
        getLogger().warning("FlectoneSocial is already loaded as a standalone addon in "
                + "FlectonePulse/addons/. Remove either the standalone addon jar or the Bukkit plugin jar "
                + "to avoid duplicate installation; disabling the Bukkit wrapper plugin.");
        FlectonePulseLifecycleHook hook = this.lifecycleHook;
        if (hook != null) {
            hook.shutdown();
        }
        if (isEnabled()) {
            Runnable disableTask = () -> {
                if (isEnabled()) {
                    Bukkit.getPluginManager().disablePlugin(this);
                }
            };
            if (globalScheduler != null) {
                globalScheduler.runGlobal(disableTask);
            } else {
                disableTask.run();
            }
        }
    }

    private void runSafe(String phase, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | LinkageError e) {
            getLogger().warning("Error while " + phase + ": " + PluginLog.describe(e));
        }
    }

    /** Isolated nested class keeping direct FlectonePulse types off the outer plugin's linkage boundary. */
    private static final class PulseAttachment {
        private PulseAttachment() {}

        static FlectoneSocialAddon ensureRegistered(FlectoneSocialPlugin plugin) {
            if (FlectonePulseAPI.isDisabling() || plugin.duplicateDisabling.get()) return null;
            FlectonePulse pulse = FlectonePulseAPI.getInstance();
            if (pulse == null || !pulse.isReady()) return null;

            AddonRegistry registry = pulse.get(AddonRegistry.class);
            Optional<AddonInitializer> existing = registry.getAddon(FlectoneSocialAddon.ADDON_KEY);
            if (existing.isPresent()) {
                if (existing.get() instanceof FlectoneSocialAddon sameLoaderAddon) {
                    plugin.addon = sameLoaderAddon;
                    return sameLoaderAddon;
                }
                plugin.disableDueToDuplicateAddon();
                return null;
            }

            FlectoneSocialAddon created = new FlectoneSocialAddon(
                    plugin.getDataFolder().toPath(), plugin.getLogger(), new BukkitSocialEventBridge());
            registry.register(created);
            plugin.addon = created;
            return created;
        }

        static boolean attach(FlectoneSocialPlugin plugin) {
            FlectoneSocialAddon current = ensureRegistered(plugin);
            if (current == null) return false;

            if (current.core() != null) {
                plugin.wireLimitResolver(current);
                plugin.wireBukkitServices(current);
                current.setVoiceBridge(plugin.voiceBridge);
                current.setOnAddonReloaded(plugin::handleAddonReloaded);
            }

            plugin.getLogger().info("FlectoneSocial Bukkit wrapper v" + BuildVersion.VERSION
                    + " attached to FlectonePulse.");
            return true;
        }

        static ToIntFunction<UUID> buildOnlineFriendsCounter(FlectoneSocialAddon addon, SocialCore core) {
            return viewerUuid -> {
                FPlayerService players = addon.fPlayerService();
                if (players == null) {
                    int count = 0;
                    for (UUID friendUuid : core.friends().getCachedFriendUuids(viewerUuid)) {
                        if (Bukkit.getPlayer(friendUuid) != null) count++;
                    }
                    return count;
                }
                return PulsePlayerLookup.countVisibleOnlineFriends(
                        core, players, addon.pulseSocialService(), viewerUuid);
            };
        }

        static void unregisterSilently(FlectoneSocialAddon addon) {
            try {
                FlectonePulse pulse = FlectonePulseAPI.getInstance();
                if (pulse != null && pulse.isReady() && !FlectonePulseAPI.isDisabling()) {
                    pulse.get(AddonRegistry.class).unregister(addon);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Pulse already tore down its registry
            }
        }
    }

    /** Isolated nested class keeping PlaceholderAPI types off the outer plugin's linkage boundary. */
    private static final class PlaceholderAttachment {
        private final PlaceholderAPIHook hook;

        private PlaceholderAttachment(PlaceholderAPIHook hook) {
            this.hook = hook;
        }

        static PlaceholderAttachment tryRegister(FlectoneSocialPlugin plugin) {
            PlaceholderAPIHook hook = new PlaceholderAPIHook(
                    () -> plugin.activeApi,
                    () -> {
                        FlectoneSocialAddon current = plugin.addon;
                        return current != null ? current.messageConfig() : null;
                    });
            return hook.register() ? new PlaceholderAttachment(hook) : null;
        }

        boolean isRegistered() {
            return hook.isRegistered();
        }

        void unregister() {
            hook.unregister();
        }
    }

    /** Isolated nested class keeping Simple Voice Chat types off the outer plugin's linkage boundary. */
    private static final class VoiceChatAttachment {
        private VoiceChatAttachment() {}

        static void register(FlectoneSocialPlugin plugin) {
            de.maxhenkel.voicechat.api.BukkitVoicechatService service =
                    Bukkit.getServicesManager().load(de.maxhenkel.voicechat.api.BukkitVoicechatService.class);
            if (service == null) return;
            SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> plugin.addon, plugin.getLogger());
            hook.register(service);
            plugin.voiceBridge = hook;
            plugin.voiceShutdown = hook::shutdown;
            FlectoneSocialAddon current = plugin.addon;
            if (current != null) {
                current.setVoiceBridge(hook);
            }
            plugin.getLogger().info("Simple Voice Chat integration enabled.");
        }
    }
}
