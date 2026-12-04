package com.example.logviewer.service;

import com.example.logviewer.config.LogViewerProperties;
import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogEntry;
import com.example.logviewer.model.LogViewerException;
import com.example.logviewer.util.SecurePathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Log catalog: the list of log files a user may open.
 *
 * <p>Two sources are merged:</p>
 * <ul>
 *   <li><b>config</b> - {@code log.entry.<id>.*} properties (read-only in the browser)</li>
 *   <li><b>registry</b> - entries added by an administrator in the browser, persisted by
 *       {@link RegistryStore} (ids start with {@value #REGISTRY_ID_PREFIX})</li>
 * </ul>
 *
 * <pre>
 * # single file
 * log.entry.catalina.name=catalina.out
 * log.entry.catalina.path=/home/user/tomcat/logs/catalina.out
 * log.entry.catalina.group=Tomcat
 * # directory: every matching regular file inside (non recursive)
 * log.entry.app1.type=dir
 * log.entry.app1.path=/home/user/app1/logs
 * log.entry.app1.pattern=*.log,*.out
 * </pre>
 *
 * <p>The browser refers to a log only by id ({@code catalina}, or {@code app1~app.log} for a
 * file inside a directory entry). Every request re-resolves and re-validates the path, and
 * paths typed by an administrator are validated with the same {@link SecurePathResolver}.</p>
 */
public class LogService {

    private static final Logger log = LoggerFactory.getLogger(LogService.class);

    static final String REGISTRY_ID_PREFIX = "ui-";
    static final String SOURCE_CONFIG = "config";
    static final String SOURCE_REGISTRY = "registry";

    private static final Pattern ENTRY_KEY = Pattern.compile("^log\\.entry\\.([A-Za-z0-9_-]+)\\.([a-z]+)$");
    private static final Pattern SAFE_PATTERN = Pattern.compile("^[A-Za-z0-9._*?, -]{1,200}$");
    private static final String DIR_SEPARATOR = "~";
    private static final int MAX_FILES_PER_DIR = 500;
    private static final int MAX_REGISTERED = 200;
    private static final int MAX_LABEL = 100;
    private static final int MAX_PATH = 1024;
    private static final String DEFAULT_PATTERN = "*.log,*.out,*.txt";

    /** Configured entry (single file or directory). */
    static final class ConfiguredEntry {
        String id;
        String name;
        String group;
        String app;
        String description;
        String path;
        String type = "file";
        String pattern;
        String source = SOURCE_CONFIG;
        boolean enabled = true;
    }

    /** Validated log: catalog entry plus real path. */
    public static final class ResolvedLog {
        private final LogEntry entry;
        private final Path realPath;

        public ResolvedLog(LogEntry entry, Path realPath) {
            this.entry = entry;
            this.realPath = realPath;
        }

        public LogEntry getEntry() {
            return entry;
        }

        public Path getRealPath() {
            return realPath;
        }
    }

    /** Request body for registering a log from the browser. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public static class NewEntry {
        public String type;
        public String path;
        public String pattern;
        public String name;
        public String group;
        public String app;
        public String description;
    }

    /** Registered definition as shown in the management dialog. */
    public static final class EntryDefinition {
        public final String id;
        public final String type;
        public final String path;
        public final String pattern;
        public final String name;
        public final String group;
        public final String app;
        public final String description;
        public final String source;
        public final boolean editable;
        public final boolean available;

        EntryDefinition(ConfiguredEntry c, boolean available) {
            this.id = c.id;
            this.type = c.type;
            this.path = c.path;
            this.pattern = "dir".equals(c.type) ? (c.pattern != null ? c.pattern : DEFAULT_PATTERN) : null;
            this.name = c.name;
            this.group = c.group;
            this.app = c.app;
            this.description = c.description;
            this.source = c.source;
            this.editable = SOURCE_REGISTRY.equals(c.source);
            this.available = available;
        }
    }

    private final SecurePathResolver resolver;
    private final LogAccessPolicy policy;
    private final Map<String, ConfiguredEntry> configured;
    private final RegistryStore registry;

    public LogService(LogViewerProperties props, SecurePathResolver resolver, LogAccessPolicy policy,
                      RegistryStore registry) {
        this.resolver = resolver;
        this.policy = policy;
        this.registry = registry;
        this.configured = Collections.unmodifiableMap(parse(props));
        log.info("Configured log entries: {}", configured.keySet());
    }

    /** Without browser registration (memory-only registry). */
    public LogService(LogViewerProperties props, SecurePathResolver resolver, LogAccessPolicy policy) {
        this(props, resolver, policy, new RegistryStore(null));
    }

    static Map<String, ConfiguredEntry> parse(LogViewerProperties props) {
        Map<String, ConfiguredEntry> map = new LinkedHashMap<>();
        for (String key : new TreeSet<>(props.keys())) {
            Matcher m = ENTRY_KEY.matcher(key);
            if (!m.matches()) {
                continue;
            }
            if (m.group(1).startsWith(REGISTRY_ID_PREFIX)) {
                log.warn("Log entry id '{}' ignored: prefix '{}' is reserved for browser-registered logs",
                        m.group(1), REGISTRY_ID_PREFIX);
                continue;
            }
            ConfiguredEntry e = map.computeIfAbsent(m.group(1), id -> {
                ConfiguredEntry c = new ConfiguredEntry();
                c.id = id;
                return c;
            });
            String v = props.get(key);
            switch (m.group(2)) {
                case "name": e.name = v; break;
                case "path": e.path = v; break;
                case "group": e.group = v; break;
                case "app": e.app = v; break;
                case "description": e.description = v; break;
                case "type": e.type = v == null ? "file" : v; break;
                case "pattern": e.pattern = v; break;
                case "enabled": e.enabled = v == null || Boolean.parseBoolean(v); break;
                default:
                    log.warn("Unknown log entry attribute ignored: {}", key);
            }
        }
        map.values().removeIf(e -> {
            if (e.path == null) {
                log.warn("Log entry '{}' has no path; ignored", e.id);
                return true;
            }
            return false;
        });
        return map;
    }

    /** Config entries followed by browser-registered entries (re-read on every call). */
    private Map<String, ConfiguredEntry> allEntries() {
        Map<String, ConfiguredEntry> all = new LinkedHashMap<>(configured);
        for (RegistryStore.StoredEntry s : registry.list()) {
            ConfiguredEntry c = new ConfiguredEntry();
            c.id = s.id;
            c.type = "dir".equals(s.type) ? "dir" : "file";
            c.path = s.path;
            c.pattern = s.pattern;
            c.name = s.name;
            c.group = s.group;
            c.app = s.app;
            c.description = s.description;
            c.source = SOURCE_REGISTRY;
            all.put(c.id, c);
        }
        return all;
    }

    // ------------------------------------------------------------------ viewing

    /** Returns all logs the user may open. Entries failing validation are omitted (and logged). */
    public List<LogEntry> listEntries(String user) {
        List<LogEntry> out = new ArrayList<>();
        for (ConfiguredEntry c : allEntries().values()) {
            if (!c.enabled) {
                continue;
            }
            if ("dir".equalsIgnoreCase(c.type)) {
                out.addAll(listDirectory(user, c));
            } else {
                LogEntry e = toEntry(c, c.id, displayName(c, c.path), c.path);
                try {
                    Path real = resolver.resolve(c.path);
                    if (policy.canAccess(user, e, real)) {
                        out.add(e);
                    }
                } catch (LogViewerException ex) {
                    log.debug("Log entry '{}' not available: {}", c.id, ex.getMessage());
                }
            }
        }
        return out;
    }

    private List<LogEntry> listDirectory(String user, ConfiguredEntry c) {
        List<LogEntry> out = new ArrayList<>();
        final Path dir;
        try {
            dir = resolver.resolveDirectory(c.path);
        } catch (LogViewerException ex) {
            log.warn("Log directory entry '{}' not available: {}", c.id, ex.getMessage());
            return out;
        }
        PathMatcher matcher = matcher(c);
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (files.size() >= MAX_FILES_PER_DIR) {
                    log.warn("Directory {} has more than {} files; list truncated", dir, MAX_FILES_PER_DIR);
                    break;
                }
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) {
                    if (matcher.matches(p.getFileName())) {
                        files.add(p);
                    }
                }
            }
        } catch (IOException | SecurityException ex) {
            log.warn("Cannot list directory {}: {}", dir, ex.toString());
            return out;
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        for (Path p : files) {
            String fileName = p.getFileName().toString();
            LogEntry e = toEntry(c, c.id + DIR_SEPARATOR + fileName, fileName, p.toString());
            try {
                Path real = resolver.resolve(p);
                if (policy.canAccess(user, e, real)) {
                    out.add(e);
                }
            } catch (LogViewerException ex) {
                log.debug("File {} not available: {}", p, ex.getMessage());
            }
        }
        return out;
    }

    /**
     * Resolves a log id to a validated real path for the given user.
     *
     * @throws LogViewerException NOT_FOUND for unknown ids, ACCESS_DENIED etc.
     */
    public ResolvedLog resolve(String user, String id) {
        if (id == null || id.isEmpty() || id.length() > 512) {
            throw new LogViewerException(ErrorCode.NOT_FOUND, "Invalid log id");
        }
        String baseId = id;
        String fileName = null;
        int sep = id.indexOf(DIR_SEPARATOR);
        if (sep >= 0) {
            baseId = id.substring(0, sep);
            fileName = id.substring(sep + 1);
        }
        ConfiguredEntry c = allEntries().get(baseId);
        if (c == null || !c.enabled) {
            throw new LogViewerException(ErrorCode.NOT_FOUND, "Unknown log id: " + id);
        }

        final LogEntry entry;
        final Path real;
        if ("dir".equalsIgnoreCase(c.type)) {
            if (!isSafeFileName(fileName)) {
                throw new LogViewerException(ErrorCode.NOT_FOUND, "Invalid file name in id: " + id);
            }
            Path dir = resolver.resolveDirectory(c.path);
            Path file = dir.resolve(fileName);
            if (!file.getParent().equals(dir) || !matcher(c).matches(file.getFileName())) {
                throw new LogViewerException(ErrorCode.NOT_FOUND, "File not part of entry: " + id);
            }
            entry = toEntry(c, id, fileName, file.toString());
            real = resolver.resolve(file);
        } else {
            if (fileName != null) {
                throw new LogViewerException(ErrorCode.NOT_FOUND, "Unknown log id: " + id);
            }
            entry = toEntry(c, c.id, displayName(c, c.path), c.path);
            real = resolver.resolve(c.path);
        }
        if (!policy.canAccess(user, entry, real)) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Policy denied " + user + " for " + id);
        }
        return new ResolvedLog(entry, real);
    }

    // ------------------------------------------------------------------ administration

    /** Allowed base directories (shown to administrators as a hint). */
    public List<String> getAllowedBases() {
        List<String> out = new ArrayList<>();
        for (Path p : resolver.getAllowedBases()) {
            out.add(p.toString());
        }
        return out;
    }

    /** All registered definitions (config + registry), not expanded into files. */
    public List<EntryDefinition> listDefinitions() {
        List<EntryDefinition> out = new ArrayList<>();
        for (ConfiguredEntry c : allEntries().values()) {
            out.add(new EntryDefinition(c, isAvailable(c)));
        }
        return out;
    }

    private boolean isAvailable(ConfiguredEntry c) {
        try {
            if ("dir".equalsIgnoreCase(c.type)) {
                resolver.resolveDirectory(c.path);
            } else {
                resolver.resolve(c.path);
            }
            return true;
        } catch (LogViewerException e) {
            return false;
        }
    }

    /**
     * Registers a log file or directory. The path is validated exactly like a configured one:
     * absolute, no "..", real path (symlinks resolved) inside an allowed base, not hidden,
     * not a system path, readable. Paths that fail are rejected and nothing is stored.
     */
    public EntryDefinition addEntry(String user, NewEntry req) {
        if (req == null) {
            throw invalid("요청 내용이 없습니다.");
        }
        final String type = req.type == null ? "" : req.type.trim().toLowerCase();
        if (!"file".equals(type) && !"dir".equals(type)) {
            throw invalid("종류는 file 또는 dir 이어야 합니다.");
        }
        final String path = req.path == null ? "" : req.path.trim();
        if (path.isEmpty()) {
            throw invalid("경로를 입력하세요.");
        }
        if (path.length() > MAX_PATH || path.indexOf('\0') >= 0) {
            throw invalid("경로가 올바르지 않습니다.");
        }
        if (registry.size() >= MAX_REGISTERED) {
            throw invalid("등록 가능한 항목 수(" + MAX_REGISTERED + ")를 초과했습니다.");
        }

        final Path real;
        try {
            real = "dir".equals(type) ? resolver.resolveDirectory(path) : resolver.resolve(path);
        } catch (LogViewerException e) {
            log.warn("Registration rejected for {} path '{}': {}", user, path, e.getMessage());
            throw new LogViewerException(e.getErrorCode(), e.getMessage(), registrationHint(e.getErrorCode()));
        }

        for (ConfiguredEntry other : allEntries().values()) {
            if (type.equals(other.type) && sameLocation(other, real)) {
                throw new LogViewerException(ErrorCode.DUPLICATE, "Duplicate of " + other.id);
            }
        }

        String pattern = null;
        if ("dir".equals(type)) {
            pattern = req.pattern == null || req.pattern.trim().isEmpty() ? DEFAULT_PATTERN : req.pattern.trim();
            if (!SAFE_PATTERN.matcher(pattern).matches()) {
                throw invalid("패턴은 영문/숫자/. _ - * ? , 만 사용할 수 있습니다. 예: *.log,*.out");
            }
        }

        RegistryStore.StoredEntry s = new RegistryStore.StoredEntry();
        s.id = REGISTRY_ID_PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        s.type = type;
        s.path = path;
        s.pattern = pattern;
        s.name = label(req.name);
        s.group = label(req.group);
        s.app = label(req.app);
        s.description = label(req.description);
        s.createdBy = user;
        s.createdAt = Instant.now().toString();
        try {
            registry.add(s);
        } catch (IOException | RuntimeException e) {
            throw new LogViewerException(ErrorCode.REGISTRY_ERROR, "Cannot persist registry: " + e, e);
        }
        log.info("AUDIT log entry registered: user={} id={} type={} path={}", user, s.id, type, real);

        ConfiguredEntry c = allEntries().get(s.id);
        return new EntryDefinition(c, true);
    }

    /** Removes a browser-registered entry. Entries defined in properties cannot be removed here. */
    public void removeEntry(String user, String id) {
        if (id == null || !id.startsWith(REGISTRY_ID_PREFIX)) {
            if (id != null && configured.containsKey(id)) {
                throw new LogViewerException(ErrorCode.READ_ONLY_ENTRY, "Attempt to remove config entry " + id);
            }
            throw new LogViewerException(ErrorCode.NOT_FOUND, "Unknown entry " + id);
        }
        try {
            if (!registry.remove(id)) {
                throw new LogViewerException(ErrorCode.NOT_FOUND, "Unknown entry " + id);
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof LogViewerException) {
                throw (LogViewerException) e;
            }
            throw new LogViewerException(ErrorCode.REGISTRY_ERROR, "Cannot persist registry: " + e, e);
        }
        log.info("AUDIT log entry removed: user={} id={}", user, id);
    }

    private boolean sameLocation(ConfiguredEntry other, Path real) {
        try {
            Path o = "dir".equals(other.type) ? resolver.resolveDirectory(other.path) : resolver.resolve(other.path);
            return o.equals(real);
        } catch (LogViewerException e) {
            return false;
        }
    }

    private static LogViewerException invalid(String message) {
        return new LogViewerException(ErrorCode.INVALID_REQUEST, message, message);
    }

    private static String registrationHint(ErrorCode code) {
        switch (code) {
            case NOT_FOUND:
                return "존재하지 않는 경로입니다.";
            case ACCESS_DENIED:
                return "허용된 경로(홈 디렉터리 또는 log.allowed.paths) 밖이거나, 숨김/시스템 경로이거나, 읽을 수 없습니다.";
            default:
                return code.getMessage();
        }
    }

    /** Trims, removes control characters and limits length. Empty becomes null. */
    static String label(String s) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < MAX_LABEL; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7F ? ' ' : c);
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? null : out;
    }

    // ------------------------------------------------------------------ helpers

    static boolean isSafeFileName(String name) {
        return name != null && !name.isEmpty() && name.length() <= 255
                && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf('\0') < 0
                && name.indexOf(':') < 0;
    }

    private static PathMatcher matcher(ConfiguredEntry c) {
        String pattern = c.pattern != null ? c.pattern : DEFAULT_PATTERN;
        StringBuilder glob = new StringBuilder("glob:{");
        boolean first = true;
        for (String part : pattern.split(",")) {
            String p = part.trim();
            if (p.isEmpty() || p.contains("/") || p.contains("\\") || p.contains("{") || p.contains("}")) {
                continue;
            }
            if (!first) {
                glob.append(',');
            }
            glob.append(p);
            first = false;
        }
        glob.append('}');
        return FileSystems.getDefault().getPathMatcher(first ? "glob:*.log" : glob.toString());
    }

    private static String displayName(ConfiguredEntry c, String path) {
        if (c.name != null) {
            return c.name;
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static LogEntry toEntry(ConfiguredEntry c, String id, String name, String path) {
        return new LogEntry(id, name, c.group, c.app, c.description, path, c.enabled);
    }
}
