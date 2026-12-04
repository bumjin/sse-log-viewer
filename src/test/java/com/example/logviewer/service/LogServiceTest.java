package com.example.logviewer.service;

import com.example.logviewer.config.LogViewerProperties;
import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogEntry;
import com.example.logviewer.model.LogViewerException;
import com.example.logviewer.util.SecurePathResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogServiceTest {

    @TempDir
    Path tmp;

    Path allowed;
    Path outside;
    LogService service;

    @BeforeEach
    void setUp() throws IOException {
        allowed = Files.createDirectories(tmp.resolve("home/user/app1/logs")).toRealPath();
        outside = Files.createDirectories(tmp.resolve("home/other")).toRealPath();
        Files.write(allowed.resolve("app.log"), "a\n".getBytes("UTF-8"));
        Files.write(allowed.resolve("error.log"), "e\n".getBytes("UTF-8"));
        Files.write(allowed.resolve("notes.md"), "n\n".getBytes("UTF-8"));
        Files.write(outside.resolve("secret.log"), "s\n".getBytes("UTF-8"));

        Properties p = new Properties();
        p.setProperty("log.entry.cat.name", "catalina.out");
        p.setProperty("log.entry.cat.path", allowed.resolve("app.log").toString());
        p.setProperty("log.entry.cat.group", "Tomcat");
        p.setProperty("log.entry.app1.type", "dir");
        p.setProperty("log.entry.app1.path", allowed.toString());
        p.setProperty("log.entry.app1.pattern", "*.log");
        p.setProperty("log.entry.app1.group", "Application");
        p.setProperty("log.entry.app1.app", "APP1");
        p.setProperty("log.entry.evil.path", outside.resolve("secret.log").toString());
        p.setProperty("log.entry.off.path", allowed.resolve("error.log").toString());
        p.setProperty("log.entry.off.enabled", "false");
        p.setProperty("log.entry.missing.path", allowed.resolve("nope.log").toString());

        SecurePathResolver resolver = new SecurePathResolver(Collections.singletonList(allowed.getParent().getParent().toString()));
        service = new LogService(new LogViewerProperties(p), resolver, new CommonAllowedPathPolicy(resolver));
    }

    private static List<String> ids(List<LogEntry> entries) {
        return entries.stream().map(LogEntry::getId).collect(Collectors.toList());
    }

    @Test
    void listShowsOnlyAllowedEnabledExistingEntries() {
        List<String> ids = ids(service.listEntries("u"));
        assertTrue(ids.contains("cat"));
        assertTrue(ids.contains("app1~app.log"));
        assertTrue(ids.contains("app1~error.log"));
        assertFalse(ids.contains("app1~notes.md"), "pattern filter");
        assertFalse(ids.contains("evil"), "outside allowed area");
        assertFalse(ids.contains("off"), "disabled");
        assertFalse(ids.contains("missing"), "missing file");
    }

    @Test
    void resolveByIdReturnsRealPath() throws IOException {
        assertEquals(allowed.resolve("app.log").toRealPath(), service.resolve("u", "cat").getRealPath());
        assertEquals(allowed.resolve("error.log").toRealPath(), service.resolve("u", "app1~error.log").getRealPath());
    }

    @Test
    void unknownDisabledAndOutsideIdsAreRejected() {
        assertEquals(ErrorCode.NOT_FOUND, code("nope"));
        assertEquals(ErrorCode.NOT_FOUND, code("off"));
        assertEquals(ErrorCode.ACCESS_DENIED, code("evil"));
        assertEquals(ErrorCode.NOT_FOUND, code("missing"));
        assertEquals(ErrorCode.NOT_FOUND, code(""));
        assertEquals(ErrorCode.NOT_FOUND, code(null));
    }

    @Test
    void pathsCannotBeSmuggledThroughIds() {
        // browser-supplied ids are never paths
        assertEquals(ErrorCode.NOT_FOUND, code("app1~../../other/secret.log"));
        assertEquals(ErrorCode.NOT_FOUND, code("app1~..\\..\\other\\secret.log"));
        assertEquals(ErrorCode.NOT_FOUND, code("app1~" + outside.resolve("secret.log")));
        assertEquals(ErrorCode.NOT_FOUND, code("app1~notes.md"));
        assertEquals(ErrorCode.NOT_FOUND, code("app1~"));
        assertEquals(ErrorCode.NOT_FOUND, code("cat~app.log"));
        assertEquals(ErrorCode.NOT_FOUND, code("/etc/passwd"));
        assertEquals(ErrorCode.NOT_FOUND, code("../../etc/passwd"));
    }

    @Test
    void policyHookCanDenyPerUser() {
        SecurePathResolver resolver = new SecurePathResolver(Collections.singletonList(allowed.toString()));
        LogAccessPolicy adminOnly = (user, entry, real) -> "admin".equals(user) && resolver.isAllowed(real);
        Properties p = new Properties();
        p.setProperty("log.entry.cat.path", allowed.resolve("app.log").toString());
        LogService s = new LogService(new LogViewerProperties(p), resolver, adminOnly);
        assertTrue(s.listEntries("bob").isEmpty());
        assertEquals(1, s.listEntries("admin").size());
        assertEquals(ErrorCode.ACCESS_DENIED,
                assertThrows(LogViewerException.class, () -> s.resolve("bob", "cat")).getErrorCode());
    }

    @Test
    void browserViewHidesPathWhenConfigured() {
        LogEntry e = service.listEntries("u").get(0);
        assertEquals(null, e.toView(false).getPath());
    }

    private ErrorCode code(String id) {
        return assertThrows(LogViewerException.class, () -> service.resolve("u", id)).getErrorCode();
    }
}
