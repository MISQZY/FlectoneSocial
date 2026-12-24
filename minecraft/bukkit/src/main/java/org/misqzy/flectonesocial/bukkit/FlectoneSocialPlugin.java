package org.misqzy.flectonesocial.bukkit;

import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.FlectonePulseAPI;
import net.flectone.pulse.platform.registry.AddonRegistry;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.misqzy.flectonesocial.addon.FlectoneSocialAddon;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPIImpl;
import org.misqzy.flectonesocial.bukkit.integration.BukkitPermissionLimitResolver;
import org.misqzy.flectonesocial.bukkit.integration.FlectonePulseLifecycleHook;
import org.misqzy.flectonesocial.bukkit.integration.PlaceholderAPIHook;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.log.PluginLog;

/**
 * Bukkit/Paper/Folia wrapper plugin for FlectoneSocial.
 *
 * <p>Uses {@link FlectonePulseLifecycleHook} to attach safely even when FlectonePulse finishes
 * enabling asynchronously after this plugin, survives {@code /flectonepulse reload}, and
 * automatically detaches/re-attaches if FlectonePulse is disabled and re-enabled at runtime.</p>
 */
public final class FlectoneSocialPlugin extends JavaPlugin implements FlectonePulseLifecycleHook.Callbacks {

    private BukkitGlobalScheduler globalScheduler;
    private FlectonePulseLifecycleHook lifecycleHook;
    private FlectoneSocialAddon addon;
    private PlaceholderAPIHook placeholderHook;

    @Override
    public void onEnable() {
        globalScheduler = new BukkitGlobalScheduler(this);
        lifecycleHook = FlectonePulseLifecycleHook.start(this, globalScheduler, this);
    }

    @Override
    public void onDisable() {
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
        runSafe("unregistering PlaceholderAPI expansion", () -> {
            if (placeholderHook != null) {
                placeholderHook.unregister();
                placeholderHook = null;
            }
        });
        runSafe("unregistering Bukkit services", () -> Bukkit.getServicesManager().unregisterAll(this));
        runSafe("unregistering FlectonePulse addon", () -> {
            if (addon != null) {
                addon.setEventListener(SocialEventListener.NOOP);
                if (pulseStillRunning) {
                    PulseAttachment.unregisterSilently(addon);
                }
                addon.shutdownFully();
                addon = null;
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
        if (addon != null) {
            addon.setLimitResolver(new BukkitPermissionLimitResolver(addon.pulseLimitResolver()));
        }
        syncPlaceholderRegistration();
        getLogger().info("FlectoneSocial refreshed after FlectonePulse reload.");
    }

    private void syncPlaceholderRegistration() {
        if (addon == null || addon.core() == null) return;
        boolean papiEnabled = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
        if (papiEnabled && placeholderHook == null) {
            FlectoneSocialAPI api = new FlectoneSocialAPIImpl(addon.core());
            placeholderHook = new PlaceholderAPIHook(api);
            placeholderHook.register();
        } else if (!papiEnabled && placeholderHook != null) {
            runSafe("unregistering PlaceholderAPI expansion", () -> placeholderHook.unregister());
            placeholderHook = null;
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

        static boolean attach(FlectoneSocialPlugin plugin) {
            if (FlectonePulseAPI.isDisabling()) return false;
            FlectonePulse pulse = FlectonePulseAPI.getInstance();
            if (pulse == null || !pulse.isReady()) return false;

            FlectoneSocialAddon created = new FlectoneSocialAddon(
                    plugin.getDataFolder().toPath(), plugin.getLogger(), new BukkitSocialEventBridge());
            pulse.get(AddonRegistry.class).register(created);
            created.setLimitResolver(new BukkitPermissionLimitResolver(created.pulseLimitResolver()));
            plugin.addon = created;

            SocialCore core = created.core();
            if (core != null) {
                FlectoneSocialAPI api = new FlectoneSocialAPIImpl(core);
                Bukkit.getServicesManager().register(FlectoneSocialAPI.class, api, plugin, ServicePriority.Normal);
                plugin.syncPlaceholderRegistration();
            }

            plugin.getLogger().info("FlectoneSocial Bukkit wrapper v" + BuildVersion.VERSION
                    + " attached to FlectonePulse.");
            return true;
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
}
