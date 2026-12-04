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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Browser registration of log paths: every typed path goes through the same security checks. */
class LogRegistrationTest {

    @TempDir
    Path tmp;

    Path base;
    Path other;
    Path registryFile;
    SecurePathResolver resolver;
    LogViewerProperties props;

    @BeforeEach
    void setUp() throws IOException {
        base = Files.createDirectories(tmp.resolve("home/user")).toRealPath();
        other = Files.createDirectories(tmp.resolve("home/other")).toRealPath();
        registryFile = tmp.resolve("state/registry.json");
        Files.createDirectories(base.resolve("app1/logs"));
        Files.write(base.resolve("app1/logs/app.log"), "a\n".getBytes("UTF-8"));
        Files.write(base.resolve("app1/logs/error.log"), "e\n".getBytes("UTF-8"));
        Files.write(other.resolve("secret.log"), "s\n".getBytes("UTF-8"));
        resolver = new SecurePathResolver(Collections.singletonList(base.toString()));
        props = new LogViewerProperties(new Properties());
    }

    private LogService service() {
        return new LogService(props, resolver, new CommonAllowedPathPolicy(resolver), new RegistryStore(registryFile));
    }

    private static LogService.NewEntry req(String type, String path) {
        LogService.NewEntry n = new LogService.NewEntry();
        n.type = type;
        n.path = path;
        return n;
    }

    private ErrorCode rejected(LogService s, LogService.NewEntry n) {
        return assertThrows(LogViewerException.class, () -> s.addEntry("admin", n)).getErrorCode();
    }

    @Test
    void registersFileAndItBecomesViewable() throws IOException {
        LogService s = service();
        LogService.NewEntry n = req("file", base.resolve("app1/logs/app.log").toString());
        n.name = "  My App  ";
        n.group = "Tomcat";
        LogService.EntryDefinition d = s.addEntry("admin", n);

        assertTrue(d.id.startsWith("ui-"));
        assertTrue(d.editable);
        assertEquals("My App", d.name);
        List<LogEntry> list = s.listEntries("bob");
        assertEquals(1, list.size());
        assertEquals("My App", list.get(0).getName());
        assertEquals(base.resolve("app1/logs/app.log").toRealPath(), s.resolve("bob", d.id).getRealPath());
    }

    @Test
    void registersDirectoryWithPattern() {
        LogService s = service();
        LogService.NewEntry n = req("dir", base.resolve("app1/logs").toString());
        n.pattern = "*.log";
        LogService.EntryDefinition d = s.addEntry("admin", n);
        List<String> ids = s.listEntries("bob").stream().map(LogEntry::getId).collect(Collectors.toList());
        assertTrue(ids.contains(d.id + "~app.log"));
        assertTrue(ids.contains(d.id + "~error.log"));
    }

    @Test
    void survivesRestart() {
        LogService s = service();
        s.addEntry("admin", req("file", base.resolve("app1/logs/app.log").toString()));
        assertEquals(1, service().listEntries("bob").size(), "a new instance must load the saved registry");
        assertTrue(Files.isRegularFile(registryFile));
    }

    // ---- security: typed paths are validated like configured ones ----------------------

    @Test
    void rejectsPathsOutsideAllowedAreas() {
        LogService s = service();
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", other.resolve("secret.log").toString())));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", "/etc/passwd")));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", "/proc/1/environ")));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("dir", "/etc")));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("dir", other.toString())));
        assertEquals(0, s.listDefinitions().size());
    }

    @Test
    void rejectsTraversalAndRelativePaths() {
        LogService s = service();
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", "../../etc/passwd")));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", base + "/app1/../../other/secret.log")));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", "app.log")));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("dir", base + "/app1/logs/..")));
    }

    @Test
    void rejectsHiddenPathsInsideHome() throws IOException {
        Files.createDirectories(base.resolve(".ssh"));
        Files.write(base.resolve(".ssh/id_rsa"), "KEY".getBytes("UTF-8"));
        Files.write(base.resolve(".bash_history"), "x".getBytes("UTF-8"));
        LogService s = service();
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", base.resolve(".ssh/id_rsa").toString())));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("dir", base.resolve(".ssh").toString())));
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(s, req("file", base.resolve(".bash_history").toString())));
    }

    @Test
    void rejectsSymlinkEscape() throws IOException {
        Path link = base.resolve("app1/logs/link.log");
        try {
            Files.createSymbolicLink(link, other.resolve("secret.log"));
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symlinks unsupported: " + e);
        }
        assertEquals(ErrorCode.ACCESS_DENIED, rejected(service(), req("file", link.toString())));
    }

    @Test
    void missingPathIsNotFoundAndNothingIsStored() {
        LogService s = service();
        assertEquals(ErrorCode.NOT_FOUND, rejected(s, req("file", base.resolve("nope.log").toString())));
        assertEquals(0, s.listDefinitions().size());
        assertFalse(Files.exists(registryFile));
    }

    @Test
    void validatesRequestFields() {
        LogService s = service();
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, null));
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, req(null, "/x")));
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, req("exec", "/x")));
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, req("file", "   ")));
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, req("file", base + "/a\0b")));
        LogService.NewEntry badPattern = req("dir", base.resolve("app1/logs").toString());
        badPattern.pattern = "*.log;rm -rf /";
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, badPattern));
        badPattern.pattern = "../*.log";
        assertEquals(ErrorCode.INVALID_REQUEST, rejected(s, badPattern));
    }

    @Test
    void rejectsDuplicates() {
        LogService s = service();
        s.addEntry("admin", req("file", base.resolve("app1/logs/app.log").toString()));
        assertEquals(ErrorCode.DUPLICATE, rejected(s, req("file", base.resolve("app1/logs/app.log").toString())));
    }

    @Test
    void labelsAreSanitized() {
        LogService.NewEntry n = req("file", base.resolve("app1/logs/app.log").toString());
        n.group = "A\u0000B\nC";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            sb.append('x');
        }
        n.description = sb.toString();
        n.app = "   ";
        LogService.EntryDefinition d = service().addEntry("admin", n);
        assertEquals("A B C", d.group);
        assertEquals(100, d.description.length());
        assertNull(d.app);
    }

    // ---- removal --------------------------------------------------------------------------

    @Test
    void removesOnlyRegisteredEntries() {
        Properties p = new Properties();
        p.setProperty("log.entry.cfg.path", base.resolve("app1/logs/error.log").toString());
        LogService s = new LogService(new LogViewerProperties(p), resolver,
                new CommonAllowedPathPolicy(resolver), new RegistryStore(registryFile));
        LogService.EntryDefinition d = s.addEntry("admin", req("file", base.resolve("app1/logs/app.log").toString()));
        assertEquals(2, s.listDefinitions().size());

        assertEquals(ErrorCode.READ_ONLY_ENTRY,
                assertThrows(LogViewerException.class, () -> s.removeEntry("admin", "cfg")).getErrorCode());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(LogViewerException.class, () -> s.removeEntry("admin", "ui-doesnotexist")).getErrorCode());

        s.removeEntry("admin", d.id);
        assertEquals(1, s.listDefinitions().size());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(LogViewerException.class, () -> s.resolve("bob", d.id)).getErrorCode());
    }

    @Test
    void entryStaysSafeIfPathIsLaterMovedOutOfAllowedArea() throws IOException {
        // validation is repeated on every request, not only at registration time
        LogService s = service();
        LogService.EntryDefinition d = s.addEntry("admin", req("file", base.resolve("app1/logs/app.log").toString()));
        Files.delete(base.resolve("app1/logs/app.log"));
        Path link = base.resolve("app1/logs/app.log");
        try {
            Files.createSymbolicLink(link, other.resolve("secret.log"));
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symlinks unsupported: " + e);
        }
        assertEquals(ErrorCode.ACCESS_DENIED,
                assertThrows(LogViewerException.class, () -> s.resolve("bob", d.id)).getErrorCode());
    }

    @Test
    void configIdsCannotUseReservedPrefix() {
        Properties p = new Properties();
        p.setProperty("log.entry.ui-evil.path", base.resolve("app1/logs/app.log").toString());
        LogService s = new LogService(new LogViewerProperties(p), resolver, new CommonAllowedPathPolicy(resolver));
        assertTrue(s.listDefinitions().isEmpty());
    }
}
