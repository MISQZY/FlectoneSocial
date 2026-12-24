package org.misqzy.flectonesocial.common.platform;

/**
 * Platform scheduler abstraction (implemented over FlectonePulse's TaskScheduler or Bukkit/Folia).
 */
public interface Scheduler {

    ScheduledTask runAsync(Runnable task);

    ScheduledTask runSync(Runnable task);

    ScheduledTask runAsyncTimer(Runnable task, long delayMillis, long periodMillis);
}
