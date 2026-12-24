package org.misqzy.flectonesocial.bukkit.integration;

import org.bukkit.event.Listener;
import org.junit.jupiter.api.Test;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class FlectonePulseLifecycleHookTest {

    @Test
    void attachesImmediatelyWhenPulseReadyAndDetachesOnDisable() {
        FakeBridge bridge = new FakeBridge(true, true);
        FakeCallbacks callbacks = new FakeCallbacks();
        FlectonePulseLifecycleHook hook = new FlectonePulseLifecycleHook(bridge, callbacks);

        hook.init();
        assertTrue(hook.isAttached());
        assertEquals(1, callbacks.attachCount.get());
        assertEquals(1, bridge.pulseListenerRegistrations.get());

        // Pulse disables -> detaches cleanly
        bridge.pulseEnabled = false;
        bridge.pulseReady = false;
        hook.onPulsePluginDisabled();
        assertFalse(hook.isAttached());
        assertEquals(1, callbacks.detachCount.get());
        assertFalse(callbacks.lastPulseStillRunning);

        // Pulse restarts -> re-attaches cleanly
        bridge.pulseEnabled = true;
        bridge.pulseReady = true;
        hook.onPulsePluginEnabled();
        assertTrue(hook.isAttached());
        assertEquals(2, callbacks.attachCount.get());

        // Plugin shutdown while Pulse is still running -> detaches with pulseStillRunning=true
        hook.shutdown();
        assertFalse(hook.isAttached());
        assertEquals(2, callbacks.detachCount.get());
        assertTrue(callbacks.lastPulseStillRunning);
        assertTrue(bridge.bukkitUnregistered);
    }

    @Test
    void pollsUntilPulseBecomesReadyAndHandlesReloadSignal() {
        FakeBridge bridge = new FakeBridge(true, false);
        FakeCallbacks callbacks = new FakeCallbacks();
        FlectonePulseLifecycleHook hook = new FlectonePulseLifecycleHook(bridge, callbacks);

        hook.init();
        assertFalse(hook.isAttached());
        assertNotNull(bridge.timerTask);

        // First poll: still not ready
        bridge.timerTask.run();
        assertFalse(hook.isAttached());

        // Pulse becomes ready -> next poll attaches and cancels timer
        bridge.pulseReady = true;
        bridge.timerTask.run();
        assertTrue(hook.isAttached());
        assertTrue(bridge.timerCancelled);

        // Reload signal fires callback
        hook.onPulseReloadSignal(true, null);
        assertEquals(1, callbacks.reloadCount.get());

        // INIT signal fires early init callback
        hook.onPulseInitSignal();
        assertEquals(1, callbacks.initCount.get());

        // After shutdown, stray reload/ready/init signals are completely inert
        hook.shutdown();
        hook.onPulseInitSignal();
        hook.onPulseReloadSignal(true, null);
        hook.onPulseReadySignal();
        assertEquals(1, callbacks.initCount.get());
        assertEquals(1, callbacks.reloadCount.get());
        assertFalse(hook.isAttached());
    }

    @Test
    void retriesPulseListenerRegistrationAfterTransientFailure() {
        FakeBridge bridge = new FakeBridge(true, true);
        bridge.throwOnFirstRegister = true;
        FakeCallbacks callbacks = new FakeCallbacks();
        FlectonePulseLifecycleHook hook = new FlectonePulseLifecycleHook(bridge, callbacks);

        hook.init();
        assertTrue(hook.isAttached());
        assertEquals(0, bridge.pulseListenerRegistrations.get());

        // On subsequent reload/attach attempt, listener registration succeeds because flag was reset
        hook.tryAttach();
        assertEquals(1, bridge.pulseListenerRegistrations.get());
    }

    private static final class FakeCallbacks implements FlectonePulseLifecycleHook.Callbacks {
        final AtomicInteger initCount = new AtomicInteger();
        final AtomicInteger attachCount = new AtomicInteger();
        final AtomicInteger detachCount = new AtomicInteger();
        final AtomicInteger reloadCount = new AtomicInteger();
        boolean lastPulseStillRunning;

        @Override public void onPulseInit() { initCount.incrementAndGet(); }

        @Override public boolean attachToPulse() { attachCount.incrementAndGet(); return true; }
        @Override public void detachFromPulse(boolean pulseStillRunning) {
            detachCount.incrementAndGet();
            lastPulseStillRunning = pulseStillRunning;
        }
        @Override public void onPulseReloaded(boolean successful, String failureMessage) {
            reloadCount.incrementAndGet();
        }
    }

    private static final class FakeBridge implements FlectonePulseLifecycleHook.RuntimeBridge {
        boolean pluginEnabled = true;
        boolean pulseEnabled;
        boolean pulseReady;
        boolean bukkitUnregistered;
        boolean timerCancelled;
        boolean throwOnFirstRegister;
        Runnable timerTask;
        final AtomicInteger pulseListenerRegistrations = new AtomicInteger();

        FakeBridge(boolean pulseEnabled, boolean pulseReady) {
            this.pulseEnabled = pulseEnabled;
            this.pulseReady = pulseReady;
        }

        @Override public boolean isPluginEnabled() { return pluginEnabled; }
        @Override public boolean isPulsePluginEnabled() { return pulseEnabled; }
        @Override public boolean isPulseReady() { return pulseReady; }
        @Override public boolean registerPulseListener(FlectonePulseLifecycleHook owner) {
            if (!pulseReady) return false;
            if (throwOnFirstRegister) {
                throwOnFirstRegister = false;
                throw new IllegalStateException("transient register failure");
            }
            pulseListenerRegistrations.incrementAndGet();
            return true;
        }
        @Override public void runGlobal(Runnable task) { task.run(); }
        @Override public ScheduledTask runGlobalTimer(Runnable task, long d, long p) {
            this.timerTask = task;
            this.timerCancelled = false;
            return new ScheduledTask() {
                @Override public void cancel() { timerCancelled = true; }
                @Override public boolean isCancelled() { return timerCancelled; }
            };
        }
        @Override public void registerBukkitEvents(Listener listener) {}
        @Override public void unregisterBukkitEvents(Listener listener) { bukkitUnregistered = true; }
        @Override public Logger logger() { return Logger.getLogger("LifecycleHookTest"); }
    }
}
