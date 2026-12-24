package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.logging.FLogger;

import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Bridges {@link java.util.logging.Logger} (used by platform-agnostic {@code :core}) into
 * FlectonePulse's native {@link FLogger} so standalone addon logs follow FlectonePulse's
 * prefix, color scheme, and {@code config.yml → logger.filter}.
 */
public final class PulseLoggerBridge {

    private static final String PREFIX = "[FlectoneSocial] ";

    private PulseLoggerBridge() {}

    public static Logger adapt(FLogger fLogger) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record == null || !isLoggable(record)) return;
                String msg = record.getMessage();
                if (msg == null) msg = "";
                String formatted = PREFIX + msg;
                Throwable thrown = record.getThrown();
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    if (thrown != null) {
                        fLogger.warning(formatted, thrown);
                    } else {
                        fLogger.warning(formatted);
                    }
                } else {
                    fLogger.info(formatted);
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }
}
