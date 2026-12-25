package org.misqzy.flectonesocial.bukkit;

import net.flectone.pulse.AddonInitializer;
import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.FlectonePulseAPI;
import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.lifecycle.EnableEvent;
import net.flectone.pulse.platform.registry.AddonRegistry;
import net.flectone.pulse.platform.registry.ListenerRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.misqzy.flectonesocial.addon.FlectoneSocialAddon;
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

import java.lang.ref.WeakReference;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;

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
    private PlaceholderAPIHook placeholderHook;
    private BukkitPermissionLimitResolver limitResolver;
    private VoiceBridge voiceBridge = VoiceBridge.NOOP;
    private Runnable voiceShutdown;

    @Override
    public void onLoad() {
        runSafe("hooking FlectonePulse EnableEvent(INIT)", () -> PulseAttachment.registerEarlyInitHook(this));
    }

    @Override
    public void onEnable() {
        globalScheduler = new BukkitGlobalScheduler(this);
        runSafe("hooking Simple Voice Chat", this::registerVoiceChatIfPresent);
        lifecycleHook = FlectonePulseLifecycleHook.start(this, globalScheduler, this);
    }

    @Override
    public void onDisable() {
        unloaded = true;
        runSafe("shutting down Simple Voice Chat hook", () -> {
            if (voiceShutdown != null) {
                voiceShutdown.run();
                voiceShutdown = null;
            }
            voiceBridge = VoiceBridge.NOOP;
        });
        runSafe("shutting down FlectonePulse lifecycle hook", () -> {
            if (lifecycleHook != null) {
                lifecycleHook.shutdown();
                lifecycleHook = null;
            }
        });
        // Safeguard in case shutdown occurred while detached
        detachFromPulse(false);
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
        unregisterLimitResolver();
        runSafe("unregistering PlaceholderAPI expansion", () -> {
            if (placeholderHook != null) {
                placeholderHook.unregister();
                placeholderHook = null;
            }
        });
        runSafe("unregistering Bukkit services", () -> Bukkit.getServicesManager().unregisterAll(this));
        runSafe("unregistering FlectonePulse addon", () -> {
            FlectoneSocialAddon current = this.addon;
            this.addon = null;
            if (current != null) {
                current.setEventListener(SocialEventListener.NOOP);
                current.setVoiceBridge(VoiceBridge.NOOP);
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
                voiceBridge.onConfigReloaded();
            } else {
                // Addon was disabled via addons.flectonesocial.enable: false
                unregisterLimitResolver();
                runSafe("unregistering PlaceholderAPI expansion", () -> {
                    if (placeholderHook != null) {
                        placeholderHook.unregister();
                        placeholderHook = null;
                    }
                });
                runSafe("unregistering Bukkit services", () -> Bukkit.getServicesManager().unregisterAll(this));
            }
        }
        getLogger().info("FlectoneSocial refreshed after FlectonePulse reload.");
    }

    private void wireLimitResolver(FlectoneSocialAddon current) {
        unregisterLimitResolver();
        BukkitPermissionLimitResolver resolver = new BukkitPermissionLimitResolver(current.pulseLimitResolver());
        Bukkit.getPluginManager().registerEvents(resolver, this);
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
                current.clear();
            });
        }
    }

    private void wireBukkitServices(FlectoneSocialAddon current) {
        SocialCore core = current.core();
        if (core == null) return;
        BiPredicate<UUID, UUID> visibleOnlineCheck = PulseAttachment.buildVisibleOnlineCheck(current, core);
        FlectoneSocialAPI api = new FlectoneSocialAPIImpl(core, visibleOnlineCheck);
        Bukkit.getServicesManager().unregisterAll(this);
        Bukkit.getServicesManager().register(FlectoneSocialAPI.class, api, this, ServicePriority.Normal);
        syncPlaceholderRegistration(api);
    }

    private void registerVoiceChatIfPresent() {
        if (!Bukkit.getPluginManager().isPluginEnabled("voicechat")) return;
        VoiceChatAttachment.register(this);
    }

    private void syncPlaceholderRegistration(FlectoneSocialAPI api) {
        boolean papiEnabled = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
        if (papiEnabled && placeholderHook == null) {
            placeholderHook = new PlaceholderAPIHook(api, () -> {
                FlectoneSocialAddon current = this.addon;
                return current != null ? current.messageConfig() : null;
            });
            placeholderHook.register();
        } else if (!papiEnabled && placeholderHook != null) {
            runSafe("unregistering PlaceholderAPI expansion", () -> placeholderHook.unregister());
            placeholderHook = null;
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

    /** Public listener class required so FlectonePulse's reflective {@code @Pulse} dispatcher can invoke it. */
    public static final class EarlyInitListener implements PulseListener {
        private final WeakReference<FlectoneSocialPlugin> ref;

        EarlyInitListener(FlectoneSocialPlugin plugin) {
            this.ref = new WeakReference<>(plugin);
        }

        @Pulse(priority = Event.Priority.LOW)
        public Event onInit(EnableEvent event) {
            FlectoneSocialPlugin p = ref.get();
            if (p != null && !p.unloaded && event.type() == EnableEvent.Type.INIT) {
                PulseAttachment.ensureRegistered(p);
            }
            return event;
        }
    }

    /** Isolated nested class keeping direct FlectonePulse types off the outer plugin's linkage boundary. */
    private static final class PulseAttachment {
        private PulseAttachment() {}

        static void registerEarlyInitHook(FlectoneSocialPlugin plugin) {
            if (FlectonePulseAPI.isDisabling()) return;
            FlectonePulse pulse = FlectonePulseAPI.getInstance();
            if (pulse == null || !pulse.isReady()) return;

            ListenerRegistry listeners = pulse.get(ListenerRegistry.class);
            if (listeners == null) return;
            listeners.registerPermanent(new EarlyInitListener(plugin));
        }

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
            }

            plugin.getLogger().info("FlectoneSocial Bukkit wrapper v" + BuildVersion.VERSION
                    + " attached to FlectonePulse.");
            return true;
        }

        static BiPredicate<UUID, UUID> buildVisibleOnlineCheck(FlectoneSocialAddon addon, SocialCore core) {
            return (viewerUuid, friendUuid) -> {
                FPlayerService players = addon.fPlayerService();
                if (players == null) {
                    return Bukkit.getPlayer(friendUuid) != null;
                }
                FPlayer friend = players.getFPlayer(friendUuid);
                if (friend == null || friend.isUnknown() || !friend.isOnline()) {
                    return false;
                }
                if (!core.featureConfig().respectVanish()) {
                    return true;
                }
                SocialService pulseSocial = addon.pulseSocialService();
                if (pulseSocial == null) {
                    return true;
                }
                FPlayer viewer = viewerUuid != null ? players.getFPlayer(viewerUuid) : null;
                if (viewer == null || viewer.isUnknown()) {
                    return !pulseSocial.isVanished(friend);
                }
                return pulseSocial.canSeeVanished(friend, viewer);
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
