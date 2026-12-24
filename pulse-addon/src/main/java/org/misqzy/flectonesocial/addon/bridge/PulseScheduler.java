package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.scheduler.PulseTask;
import net.flectone.pulse.scheduler.TaskScheduler;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;

/**
 * Adapts FlectonePulse's {@link TaskScheduler} to {@code core}'s {@link Scheduler}.
 */
public final class PulseScheduler implements Scheduler {

    private static final long MS_PER_TICK = 50L;

    private final TaskScheduler delegate;

    public PulseScheduler(TaskScheduler delegate) {
        this.delegate = delegate;
    }

    @Override
    public ScheduledTask runAsync(Runnable task) {
        PulseTask handle = delegate.runAsync(task::run);
        return wrap(handle);
    }

    @Override
    public ScheduledTask runSync(Runnable task) {
        PulseTask handle = delegate.runSync(task::run);
        return wrap(handle);
    }

    @Override
    public ScheduledTask runAsyncTimer(Runnable task, long delayMillis, long periodMillis) {
        long delayTicks = Math.max(1L, delayMillis / MS_PER_TICK);
        long periodTicks = Math.max(1L, periodMillis / MS_PER_TICK);
        PulseTask handle = delegate.runAsyncTimer(task::run, delayTicks, periodTicks);
        return wrap(handle);
    }

    private static ScheduledTask wrap(PulseTask handle) {
        return new ScheduledTask() {
            @Override
            public void cancel() {
                if (handle != null) handle.cancel();
            }

            @Override
            public boolean isCancelled() {
                return handle == null || handle.isCancelled();
            }
        };
    }
}
