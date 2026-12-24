package org.misqzy.flectonesocial.common.log;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Compact, consistent logging helpers modeled after FlectoneGrowth.
 */
public final class PluginLog {

    private PluginLog() {}

    public static String describe(Throwable throwable) {
        if (throwable == null) return "unknown error";
        String msg = throwable.getMessage();
        return (msg == null || msg.isBlank())
                ? throwable.getClass().getSimpleName()
                : throwable.getClass().getSimpleName() + ": " + msg;
    }

    public static void warn(Logger logger, String context, Throwable throwable) {
        if (logger == null) return;
        logger.log(Level.WARNING, "Failed during " + context + ": " + describe(throwable));
        logger.log(Level.FINE, "Stacktrace for " + context, throwable);
    }

    public static void error(Logger logger, String context, Throwable throwable) {
        if (logger == null) return;
        logger.log(Level.SEVERE, "Error during " + context + ": " + describe(throwable));
        logger.log(Level.FINE, "Stacktrace for " + context, throwable);
    }
}
