package org.misqzy.flectonesocial.common.platform;

/**
 * Cancellable scheduled task handle.
 */
public interface ScheduledTask {

    void cancel();

    boolean isCancelled();
}
