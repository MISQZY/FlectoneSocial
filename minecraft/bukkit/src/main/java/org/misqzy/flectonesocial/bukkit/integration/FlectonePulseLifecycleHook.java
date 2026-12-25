package org.misqzy.flectonesocial.bukkit.integration;

import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.FlectonePulseAPI;
import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.lifecycle.EnableEvent;
import net.flectone.pulse.model.event.lifecycle.ReloadEvent;
import net.flectone.pulse.platform.registry.ListenerRegistry;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.misqzy.flectonesocial.bukkit.BukkitGlobalScheduler;
import org.misqzy.flectonesocial.common.log.PluginLog;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Manages attachment/detachment of FlectoneSocial to FlectonePulse across delayed startup,
 * {@code /flectonepulse reload}, and runtime enable/disable cycles (modeled directly after
 * FlectoneGrowth's {@code FlectonePulseLifecycleListener}).
 *
 * <p>All direct references to {@code net.flectone.pulse.*} live inside the nested
 * {@link PulseBridge} class guarded by {@code LinkageError} catches so the outer Bukkit
 * {@link Listener} links cleanly even if FlectonePulse is missing or replaced at runtime.</p>
 */
public final class FlectonePulseLifecycleHook implements Listener {

    public static final String PULSE_PLUGIN_NAME = "FlectonePulse";
    private static final long POLL_PERIOD_MILLIS = 1_000L;
    private static final int MAX_POLLS = 60;

    public interface Callbacks {
        /**
         * Optional early hook invoked synchronously during {@code EnableEvent.Type.INIT}
         * (before FlectonePulse merges addon configs and initializes commands).
         */
        default void onPulseInit() {}

        /** Attempts to register the addon and Bukkit integrations. Returns {@code true} when attached. */
        boolean attachToPulse();

        /** Cleans up Bukkit integrations and unregisters the addon if Pulse is still running. */
        void detachFromPulse(boolean pulseStillRunning);

        /** Called on the global thread after a FlectonePulse reload completes. */
        void onPulseReloaded(boolean successful, String failureMessage);
    }

    interface RuntimeBridge {
        boolean isPluginEnabled();
        boolean isPulsePluginEnabled();
        boolean isPulseReady();
        boolean registerPulseListener(FlectonePulseLifecycleHook owner);
        void runGlobal(Runnable task);
        ScheduledTask runGlobalTimer(Runnable task, long delayMillis, long periodMillis);
        void registerBukkitEvents(Listener listener);
        void unregisterBukkitEvents(Listener listener);
        Logger logger();
    }

    private final RuntimeBridge bridge;
    private final Callbacks callbacks;
    private final AtomicBoolean attached = new AtomicBoolean();
    private final AtomicBoolean pulseListenerRegistered = new AtomicBoolean();
    private final Object lifecycleLock = new Object();

    private volatile boolean disabled;
    private volatile ScheduledTask pollTask;
    private int polls;

    public static FlectonePulseLifecycleHook start(JavaPlugin plugin, BukkitGlobalScheduler scheduler, Callbacks callbacks) {
        LiveRuntimeBridge live = new LiveRuntimeBridge(plugin, scheduler);
        FlectonePulseLifecycleHook hook = new FlectonePulseLifecycleHook(live, callbacks);
        hook.init();
        return hook;
    }

    /**
     * Prepares the lifecycle hook during {@link JavaPlugin#onLoad()} so a single {@link PulseBridge}
     * listener captures {@code EnableEvent(INIT)} without registering a second duplicate listener on enable.
     */
    public static FlectonePulseLifecycleHook prepareEarly(JavaPlugin plugin, Callbacks callbacks) {
        LiveRuntimeBridge live = new LiveRuntimeBridge(plugin, null);
        FlectonePulseLifecycleHook hook = new FlectonePulseLifecycleHook(live, callbacks);
        hook.ensurePulseListenerRegistered();
        return hook;
    }

    /** Activates Bukkit event listeners and initial attach/poll after {@link #prepareEarly}. */
    public void activate(BukkitGlobalScheduler scheduler) {
        if (bridge instanceof LiveRuntimeBridge live) {
            live.setScheduler(scheduler);
        }
        init();
    }

    FlectonePulseLifecycleHook(RuntimeBridge bridge, Callbacks callbacks) {
        this.bridge = bridge;
        this.callbacks = callbacks;
    }

    void init() {
        synchronized (lifecycleLock) {
            if (disabled) return;
            bridge.registerBukkitEvents(this);
        }
        if (!tryAttach() && bridge.isPulsePluginEnabled()) {
            bridge.logger().info("FlectonePulse is enabled but not ready yet; waiting for EnableEvent(READY)...");
            startPolling();
        } else if (!attached.get() && !disabled) {
            bridge.logger().warning("FlectonePulse is not enabled yet; waiting for it to enable before activating FlectoneSocial.");
        }
    }

    public boolean isAttached() {
        return attached.get();
    }

    public void shutdown() {
        synchronized (lifecycleLock) {
            if (disabled) return;
            disabled = true;
            cancelPolling();
            bridge.unregisterBukkitEvents(this);
            if (attached.compareAndSet(true, false)) {
                callbacks.detachFromPulse(bridge.isPulseReady());
            }
            pulseListenerRegistered.set(false);
        }
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (!PULSE_PLUGIN_NAME.equals(event.getPlugin().getName())) return;
        onPulsePluginEnabled();
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (!PULSE_PLUGIN_NAME.equals(event.getPlugin().getName())) return;
        onPulsePluginDisabled();
    }

    void onPulsePluginEnabled() {
        if (disabled) return;
        if (!tryAttach()) {
            startPolling();
        }
    }

    void onPulsePluginDisabled() {
        synchronized (lifecycleLock) {
            cancelPolling();
            pulseListenerRegistered.set(false);
            if (attached.compareAndSet(true, false)) {
                bridge.logger().info("FlectonePulse disabled; detaching FlectoneSocial until FlectonePulse restarts.");
                callbacks.detachFromPulse(false);
            }
        }
    }

    void onPulseInitSignal() {
        if (disabled) return;
        try {
            callbacks.onPulseInit();
        } catch (RuntimeException | LinkageError e) {
            bridge.logger().warning("Error during FlectonePulse INIT hook: " + PluginLog.describe(e));
        }
    }

    void onPulseReadySignal() {
        if (disabled) return;
        bridge.runGlobal(() -> {
            if (!disabled) tryAttach();
        });
    }

    void onPulseReloadSignal(boolean successful, String failureMessage) {
        if (disabled) return;
        bridge.runGlobal(() -> {
            if (disabled) return;
            if (!attached.get()) {
                tryAttach();
            }
            callbacks.onPulseReloaded(successful, failureMessage);
        });
    }

    boolean tryAttach() {
        synchronized (lifecycleLock) {
            if (disabled || !bridge.isPluginEnabled() || !bridge.isPulsePluginEnabled()) {
                return false;
            }
            ensurePulseListenerRegistered();
            if (attached.get()) {
                cancelPolling();
                return true;
            }
            if (!bridge.isPulseReady()) {
                return false;
            }
            if (callbacks.attachToPulse()) {
                attached.set(true);
                cancelPolling();
                return true;
            }
            return false;
        }
    }

    private void ensurePulseListenerRegistered() {
        if (pulseListenerRegistered.get()) return;
        if (pulseListenerRegistered.compareAndSet(false, true)) {
            try {
                if (!bridge.registerPulseListener(this)) {
                    pulseListenerRegistered.set(false);
                }
            } catch (RuntimeException | LinkageError e) {
                pulseListenerRegistered.set(false);
                bridge.logger().warning("Could not register FlectonePulse lifecycle listener: " + PluginLog.describe(e));
            }
        }
    }

    private void startPolling() {
        synchronized (lifecycleLock) {
            if (disabled || attached.get() || pollTask != null || !bridge.isPluginEnabled()) return;
            polls = 0;
            pollTask = bridge.runGlobalTimer(() -> {
                if (disabled || !bridge.isPluginEnabled() || tryAttach()) {
                    cancelPolling();
                } else if (++polls >= MAX_POLLS) {
                    cancelPolling();
                    bridge.logger().warning("FlectonePulse did not become ready within " + MAX_POLLS
                            + "s; FlectoneSocial will attach automatically if FlectonePulse enables later.");
                }
            }, POLL_PERIOD_MILLIS, POLL_PERIOD_MILLIS);
        }
    }

    private void cancelPolling() {
        ScheduledTask task = pollTask;
        pollTask = null;
        if (task != null) task.cancel();
    }

    private static final class LiveRuntimeBridge implements RuntimeBridge {
        private final JavaPlugin plugin;
        private volatile BukkitGlobalScheduler scheduler;

        private LiveRuntimeBridge(JavaPlugin plugin, BukkitGlobalScheduler scheduler) {
            this.plugin = plugin;
            this.scheduler = scheduler;
        }

        private void setScheduler(BukkitGlobalScheduler scheduler) {
            this.scheduler = scheduler;
        }

        @Override public boolean isPluginEnabled() { return plugin.isEnabled(); }

        @Override
        public boolean isPulsePluginEnabled() {
            try {
                return Bukkit.getPluginManager().isPluginEnabled(PULSE_PLUGIN_NAME);
            } catch (RuntimeException e) {
                return false;
            }
        }

        @Override
        public boolean isPulseReady() {
            if (!isPulsePluginEnabled()) return false;
            try {
                return PulseBridge.isReady();
            } catch (RuntimeException | LinkageError e) {
                return false;
            }
        }

        @Override
        public boolean registerPulseListener(FlectonePulseLifecycleHook owner) {
            // During onLoad() FlectonePulse may already be loaded (ready) even before PluginEnableEvent fires
            try {
                return PulseBridge.register(owner);
            } catch (RuntimeException | LinkageError e) {
                return false;
            }
        }

        @Override
        public void runGlobal(Runnable task) {
            BukkitGlobalScheduler active = this.scheduler;
            if (active != null) {
                active.runGlobal(task);
            } else {
                task.run();
            }
        }

        @Override
        public ScheduledTask runGlobalTimer(Runnable task, long d, long p) {
            BukkitGlobalScheduler active = this.scheduler;
            return active != null ? active.runGlobalTimer(task, d, p) : new ScheduledTask() {
                @Override public void cancel() {}
                @Override public boolean isCancelled() { return true; }
            };
        }

        @Override public void registerBukkitEvents(Listener listener) { Bukkit.getPluginManager().registerEvents(listener, plugin); }
        @Override public void unregisterBukkitEvents(Listener listener) { HandlerList.unregisterAll(listener); }
        @Override public Logger logger() { return plugin.getLogger(); }
    }

    /** Isolated nested class containing every direct FlectonePulse API reference. */
    public static final class PulseBridge implements PulseListener {

        private final WeakReference<FlectonePulseLifecycleHook> owner;
        private volatile EnableEvent lastEnableEvent;
        private volatile ReloadEvent lastReloadEvent;

        private PulseBridge(FlectonePulseLifecycleHook owner) {
            this.owner = new WeakReference<>(owner);
        }

        static boolean isReady() {
            if (FlectonePulseAPI.isDisabling()) return false;
            FlectonePulse instance = FlectonePulseAPI.getInstance();
            return instance != null && instance.isReady();
        }

        static boolean register(FlectonePulseLifecycleHook owner) {
            if (!isReady()) return false;
            FlectonePulse instance = FlectonePulseAPI.getInstance();
            if (instance == null) return false;
            ListenerRegistry registry = instance.get(ListenerRegistry.class);
            if (registry == null) return false;
            registry.registerPermanent(new PulseBridge(owner));
            return true;
        }

        @Pulse(priority = Event.Priority.MONITOR)
        public Event onEnable(EnableEvent event) {
            // FlectonePulse may re-register permanent listeners registered during onLoad(); dedup per event instance
            if (event == null || event == lastEnableEvent) return event;
            lastEnableEvent = event;
            try {
                FlectonePulseLifecycleHook hook = owner.get();
                if (hook != null && !hook.disabled) {
                    if (event.type() == EnableEvent.Type.INIT) {
                        hook.onPulseInitSignal();
                    } else if (event.type() == EnableEvent.Type.READY) {
                        hook.onPulseReadySignal();
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Never propagate exceptions back into FlectonePulse's event bus
            }
            return event;
        }

        @Pulse(priority = Event.Priority.MONITOR)
        public Event onReload(ReloadEvent event) {
            if (event == null || event == lastReloadEvent) return event;
            lastReloadEvent = event;
            try {
                FlectonePulseLifecycleHook hook = owner.get();
                if (hook != null && !hook.disabled && event.type() == ReloadEvent.Type.END) {
                    String err = event.reloadException() != null ? event.reloadException().getMessage() : null;
                    hook.onPulseReloadSignal(event.isSuccessful(), err);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Never propagate exceptions back into FlectonePulse's event bus
            }
            return event;
        }
    }
}
