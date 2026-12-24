package org.misqzy.flectonesocial.common.config;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SnakeYAML-backed immutable {@link ConfigView}.
 */
public final class YamlConfigView implements ConfigView {

    private final Map<String, Object> root;

    public YamlConfigView(Map<String, Object> root) {
        this.root = root == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(root));
    }

    public static YamlConfigView load(Path file) throws IOException {
        if (file == null || !Files.exists(file)) {
            return new YamlConfigView(Collections.emptyMap());
        }
        String content = Files.readString(file, StandardCharsets.UTF_8);
        return parse(content);
    }

    public static YamlConfigView load(InputStream stream) {
        if (stream == null) return new YamlConfigView(Collections.emptyMap());
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(50);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Object loaded = yaml.load(stream);
        return fromObject(loaded);
    }

    public static YamlConfigView parse(String yamlText) {
        if (yamlText == null || yamlText.isBlank()) return new YamlConfigView(Collections.emptyMap());
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(50);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        return fromObject(yaml.load(yamlText));
    }

    @SuppressWarnings("unchecked")
    private static YamlConfigView fromObject(Object loaded) {
        if (loaded instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    copy.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return new YamlConfigView(copy);
        }
        return new YamlConfigView(Collections.emptyMap());
    }

    private Object resolve(String path) {
        if (path == null || path.isEmpty()) return null;
        Object current = root;
        for (String segment : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) return null;
            current = map.get(segment);
            if (current == null) return null;
        }
        return current;
    }

    @Override
    public String getString(String path, String defaultValue) {
        Object value = resolve(path);
        return value == null ? defaultValue : String.valueOf(value);
    }

    @Override
    public int getInt(String path, int defaultValue) {
        Object value = resolve(path);
        if (value instanceof Number n) return n.intValue();
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    @Override
    public long getLong(String path, long defaultValue) {
        Object value = resolve(path);
        if (value instanceof Number n) return n.longValue();
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    @Override
    public boolean getBoolean(String path, boolean defaultValue) {
        Object value = resolve(path);
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) {
            String trimmed = s.trim().toLowerCase();
            if ("true".equals(trimmed)) return true;
            if ("false".equals(trimmed)) return false;
        }
        return defaultValue;
    }

    @Override
    public Map<String, Object> raw() {
        return root;
    }
}
