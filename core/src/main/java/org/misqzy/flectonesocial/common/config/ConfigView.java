package org.misqzy.flectonesocial.common.config;

import java.util.Map;

/**
 * Read-only dot-path configuration view.
 */
public interface ConfigView {

    String getString(String path, String defaultValue);

    int getInt(String path, int defaultValue);

    long getLong(String path, long defaultValue);

    boolean getBoolean(String path, boolean defaultValue);

    Map<String, Object> raw();
}
