package com.example.logviewer.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * Log viewer settings.
 *
 * <p>Load order (later wins):</p>
 * <ol>
 *   <li>{@code classpath:log-viewer.properties}</li>
 *   <li>{@code classpath:log-viewer-<env>.properties} where env = {@code -Dlog.viewer.env} or
 *       {@code LOG_VIEWER_ENV} (e.g. dev, test, prod)</li>
 *   <li>external file given by {@code -Dlog.viewer.config=/path/log-viewer.properties} or
 *       {@code LOG_VIEWER_CONFIG}</li>
 *   <li>JVM system properties whose name starts with {@code log.}</li>
 * </ol>
 *
 * <p>{@code ${user.home}} inside values is replaced with the JVM's home directory.</p>
 */
public class LogViewerProperties {

    private static final Logger log = LoggerFactory.getLogger(LogViewerProperties.class);

    private final Properties props;

    public LogViewerProperties(Properties props) {
        this.props = props;
    }

    /** Loads settings using the standard lookup order described in the class comment. */
    public static LogViewerProperties load() {
        Properties p = new Properties();
        loadClasspath(p, "log-viewer.properties", true);

        String env = firstNonBlank(System.getProperty("log.viewer.env"), System.getenv("LOG_VIEWER_ENV"));
        if (env != null) {
            if (!env.matches("[A-Za-z0-9_-]+")) {
                throw new IllegalStateException("Invalid log.viewer.env: " + env);
            }
            loadClasspath(p, "log-viewer-" + env + ".properties", false);
        }

        String external = firstNonBlank(System.getProperty("log.viewer.config"), System.getenv("LOG_VIEWER_CONFIG"));
        if (external != null) {
            Path file = Paths.get(external);
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(r);
                log.info("Loaded external log viewer configuration: {}", file);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read log viewer configuration: " + file, e);
            }
        }

        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("log.") && !name.startsWith("log.viewer.")) {
                p.setProperty(name, System.getProperty(name));
            }
        }
        return new LogViewerProperties(p);
    }

    private static void loadClasspath(Properties p, String name, boolean required) {
        ClassLoader cl = LogViewerProperties.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream(name)) {
            if (in == null) {
                if (required) {
                    log.warn("Configuration {} not found on classpath; using defaults", name);
                }
                return;
            }
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            log.info("Loaded log viewer configuration: classpath:{}", name);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + name, e);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ generic accessors

    public String get(String key) {
        String v = props.getProperty(key);
        if (v == null) {
            return null;
        }
        v = v.trim();
        if (v.isEmpty()) {
            return null;
        }
        return v.replace("${user.home}", System.getProperty("user.home"));
    }

    public String get(String key, String def) {
        String v = get(key);
        return v != null ? v : def;
    }

    public int getInt(String key, int def, int min, int max) {
        String v = get(key);
        if (v == null) {
            return def;
        }
        try {
            int i = Integer.parseInt(v);
            return Math.max(min, Math.min(max, i));
        } catch (NumberFormatException e) {
            log.warn("Invalid integer for {}: '{}', using default {}", key, v, def);
            return def;
        }
    }

    public long getLong(String key, long def, long min, long max) {
        String v = get(key);
        if (v == null) {
            return def;
        }
        try {
            long l = Long.parseLong(v);
            return Math.max(min, Math.min(max, l));
        } catch (NumberFormatException e) {
            log.warn("Invalid long for {}: '{}', using default {}", key, v, def);
            return def;
        }
    }

    public boolean getBoolean(String key, boolean def) {
        String v = get(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    public List<String> getList(String key) {
        String v = get(key);
        if (v == null) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        for (String s : v.split(",")) {
            if (!s.trim().isEmpty()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    /** Names of all keys (for entry discovery). */
    public List<String> keys() {
        return new ArrayList<>(props.stringPropertyNames());
    }

    // ------------------------------------------------------------------ typed settings

    public boolean isEnabled() {
        return getBoolean("log.enabled", true);
    }

    public boolean isHomeEnabled() {
        return getBoolean("log.home.enabled", true);
    }

    public List<String> getAllowedPaths() {
        return getList("log.allowed.paths");
    }

    public int getInitialLines() {
        return getInt("log.initial.lines", 200, 0, getMaxInitialLines());
    }

    public int getMaxInitialLines() {
        return getInt("log.max.initial.lines", 2000, 0, 100_000);
    }

    /** Max bytes scanned backwards when building the initial tail. */
    public int getMaxInitialBytes() {
        return getInt("log.max.initial.bytes", 2 * 1024 * 1024, 4096, 64 * 1024 * 1024);
    }

    public int getMaxLineLength() {
        return getInt("log.max.line.length", 10_000, 100, 1_000_000);
    }

    public int getMaxEventsPerSecond() {
        return getInt("log.max.events.per.second", 20, 1, 1000);
    }

    public int getMaxLinesPerEvent() {
        return getInt("log.max.lines.per.event", 500, 1, 10_000);
    }

    /** Per-client queue capacity (lines). Oldest lines are dropped beyond this. */
    public int getBufferSize() {
        return getInt("log.buffer.size", 5000, 100, 1_000_000);
    }

    public int getMaxConnectionsPerUser() {
        return getInt("log.max.connections.per.user", 10, 1, 10_000);
    }

    public int getMaxTotalConnections() {
        return getInt("log.max.total.connections", 100, 1, 100_000);
    }

    public int getMaxOpenFiles() {
        return getInt("log.max.open.files", 100, 1, 10_000);
    }

    public long getPollIntervalMs() {
        return getLong("log.poll.interval.ms", 500, 50, 60_000);
    }

    public int getMaxReadBytesPerPoll() {
        return getInt("log.max.read.bytes.per.poll", 1024 * 1024, 4096, 64 * 1024 * 1024);
    }

    public long getHeartbeatMs() {
        return getLong("log.heartbeat.ms", 15_000, 1000, 600_000);
    }

    /** SSE emitter timeout. 0 = no timeout (container default applies). */
    public long getSseTimeoutMs() {
        return getLong("log.sse.timeout.ms", 30L * 60 * 1000, 0, Long.MAX_VALUE);
    }

    public int getSenderThreads() {
        return getInt("log.sender.threads", 4, 1, 64);
    }

    public Charset getCharset() {
        String name = get("log.charset", "UTF-8");
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            log.warn("Unsupported log.charset '{}', falling back to UTF-8", name);
            return StandardCharsets.UTF_8;
        }
    }

    public boolean isShowPath() {
        return getBoolean("log.show.path", true);
    }

    /** container (default) or anonymous-dev. */
    public String getAuthMode() {
        return get("log.auth.mode", "container");
    }

    /** Roles allowed to register/remove logs in the browser (anonymous-dev: everyone). */
    public List<String> getAdminRoles() {
        List<String> roles = getList("log.admin.roles");
        return roles.isEmpty() ? Collections.singletonList("logviewer-admin") : roles;
    }

    /** Registry file for browser-registered logs. Empty value = memory only. */
    public String getRegistryFile() {
        if (props.containsKey("log.registry.file") && get("log.registry.file") == null) {
            return null;
        }
        return get("log.registry.file", System.getProperty("user.home") + "/.log-viewer/registry.json");
    }

    public boolean isRegistryEnabled() {
        return getBoolean("log.registry.enabled", true);
    }

    /** Optional comma separated role list; when set, container users must have one of them. */
    public List<String> getRequiredRoles() {
        return getList("log.auth.roles");
    }
}
