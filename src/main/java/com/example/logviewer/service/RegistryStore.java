package com.example.logviewer.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists log entries registered from the browser.
 *
 * <p>This is the ONLY place in the application that writes a file, and it writes only its own
 * registry file (default {@code ${user.home}/.log-viewer/registry.json}). The file holds
 * registration metadata (paths and labels) - never log content. Log files themselves are
 * only ever opened read-only.</p>
 *
 * <p>Writes are atomic (temp file + move) so a crash cannot leave a half-written registry.
 * With {@code file == null} the store is memory-only.</p>
 */
public class RegistryStore {

    private static final Logger log = LoggerFactory.getLogger(RegistryStore.class);

    /** One registered entry. Plain public fields for Jackson. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StoredEntry {
        public String id;
        public String type;        // file | dir
        public String path;
        public String pattern;
        public String name;
        public String group;
        public String app;
        public String description;
        public String createdBy;
        public String createdAt;
    }

    private final Path file;
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final List<StoredEntry> entries = new ArrayList<>();

    public RegistryStore(Path file) {
        this.file = file;
        load();
    }

    /** @return the registry file, or null when memory-only */
    public Path getFile() {
        return file;
    }

    private void load() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            Map<String, List<StoredEntry>> root = mapper.readValue(file.toFile(),
                    new TypeReference<Map<String, List<StoredEntry>>>() { });
            List<StoredEntry> loaded = root.get("entries");
            if (loaded != null) {
                for (StoredEntry e : loaded) {
                    if (e != null && e.id != null && e.path != null) {
                        entries.add(e);
                    }
                }
            }
            log.info("Loaded {} registered log entries from {}", entries.size(), file);
        } catch (IOException | RuntimeException e) {
            // Keep the unreadable file for the administrator instead of overwriting it.
            Path backup = file.resolveSibling(file.getFileName() + ".corrupt");
            log.error("Cannot read registry {} ({}); moving it to {} and starting empty", file, e.toString(), backup);
            try {
                Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException io) {
                log.error("Cannot move corrupt registry file", io);
            }
        }
    }

    public synchronized List<StoredEntry> list() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public synchronized int size() {
        return entries.size();
    }

    /** Adds and persists. On a write failure the in-memory state is rolled back. */
    public synchronized void add(StoredEntry entry) throws IOException {
        entries.add(entry);
        try {
            save();
        } catch (IOException | RuntimeException e) {
            entries.remove(entry);
            throw e;
        }
    }

    /** @return true if an entry was removed */
    public synchronized boolean remove(String id) throws IOException {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id.equals(id)) {
                StoredEntry removed = entries.remove(i);
                try {
                    save();
                } catch (IOException | RuntimeException e) {
                    entries.add(i, removed);
                    throw e;
                }
                return true;
            }
        }
        return false;
    }

    private void save() throws IOException {
        if (file == null) {
            return;
        }
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = dir.resolve(file.getFileName() + ".tmp");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("entries", entries);
        mapper.writeValue(tmp.toFile(), root);
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system (e.g. Windows)
        }
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
