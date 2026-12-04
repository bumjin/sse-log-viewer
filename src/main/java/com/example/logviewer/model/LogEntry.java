package com.example.logviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A registered (or directory-derived) log file that may be shown in the viewer.
 *
 * <p>The browser only ever references a log by {@link #getId()}; the path is resolved and
 * validated on the server for every request.</p>
 *
 * <p>Extension point: {@code group} (WAS type / server) and {@code app} are free-form labels,
 * e.g. group=Tomcat, app=APP1. No WAS auto-detection is performed.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LogEntry {

    private final String id;
    private final String name;
    private final String group;
    private final String app;
    private final String description;
    private final String path;
    private final boolean enabled;

    public LogEntry(String id, String name, String group, String app, String description,
                    String path, boolean enabled) {
        this.id = id;
        this.name = name;
        this.group = group;
        this.app = app;
        this.description = description;
        this.path = path;
        this.enabled = enabled;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getGroup() {
        return group;
    }

    public String getApp() {
        return app;
    }

    public String getDescription() {
        return description;
    }

    /** Configured path. Not serialized by default; see {@link #toView(boolean)}. */
    @JsonIgnore
    public String getPath() {
        return path;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Returns a copy suitable for the browser, optionally hiding the file system path. */
    public LogEntryView toView(boolean showPath) {
        return new LogEntryView(id, name, group, app, description, showPath ? path : null);
    }

    /** Browser-facing representation. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class LogEntryView {
        private final String id;
        private final String name;
        private final String group;
        private final String app;
        private final String description;
        private final String path;

        public LogEntryView(String id, String name, String group, String app, String description, String path) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.app = app;
            this.description = description;
            this.path = path;
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public String getGroup() {
            return group;
        }

        public String getApp() {
            return app;
        }

        public String getDescription() {
            return description;
        }

        public String getPath() {
            return path;
        }
    }
}
