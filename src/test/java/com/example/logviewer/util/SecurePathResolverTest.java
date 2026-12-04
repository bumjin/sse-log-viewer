package com.example.logviewer.util;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SecurePathResolverTest {

    @TempDir
    Path tmp;

    Path home;
    Path adminBase;
    Path other;
    SecurePathResolver resolver;

    @BeforeEach
    void setUp() throws IOException {
        home = Files.createDirectories(tmp.resolve("home/user"));
        adminBase = Files.createDirectories(tmp.resolve("opt/company/apps/logs"));
        other = Files.createDirectories(tmp.resolve("home/otheruser/app/logs"));
        resolver = new SecurePathResolver(Arrays.asList(home.toString(), adminBase.toString()));
    }

    private Path file(Path dir, String rel) throws IOException {
        Path f = dir.resolve(rel);
        Files.createDirectories(f.getParent());
        Files.write(f, "x\n".getBytes("UTF-8"));
        return f;
    }

    private ErrorCode codeOf(String path) {
        return assertThrows(LogViewerException.class, () -> resolver.resolve(path)).getErrorCode();
    }

    // ---- allowed -----------------------------------------------------------

    @Test
    void allowsFilesUnderHome() throws IOException {
        Path f1 = file(home, "tomcat/logs/catalina.out");
        Path f2 = file(home, "app1/logs/app.log");
        assertEquals(f1.toRealPath(), resolver.resolve(f1.toString()));
        assertEquals(f2.toRealPath(), resolver.resolve(f2.toString()));
    }

    @Test
    void allowsFilesUnderAdminBase() throws IOException {
        Path f = file(adminBase, "svc/server.log");
        assertEquals(f.toRealPath(), resolver.resolve(f.toString()));
    }

    // ---- blocked: outside allowed ---------------------------------------------

    @Test
    void blocksOtherUsersHome() throws IOException {
        Path f = file(other, "app.log");
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(f.toString()));
    }

    @Test
    void blocksSystemFiles() {
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/etc/passwd"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/etc/shadow"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/root/.ssh/id_rsa"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/proc/1/environ"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/sys/kernel/notes"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/dev/null"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("/var/log/messages"));
    }

    // ---- blocked: traversal -----------------------------------------------------

    @Test
    void blocksRelativeTraversal() {
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("../../etc/passwd"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf("app.log"));
    }

    @Test
    void blocksAbsoluteTraversalEvenIfItWouldNormalizeInside() throws IOException {
        file(home, "app/logs/app.log");
        // would resolve to an allowed file, but '..' segments are rejected outright
        assertEquals(ErrorCode.ACCESS_DENIED,
                codeOf(home.resolve("app/../app/logs/app.log").toString()));
        assertEquals(ErrorCode.ACCESS_DENIED,
                codeOf(home.resolve("app/logs/../../../../etc/passwd").toString()));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(home + "/app/../../../../../../etc/passwd"));
    }

    @Test
    void blocksNulAndEmpty() {
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(null));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(""));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(home + "/a\0b.log"));
    }

    @Test
    void prefixSiblingIsNotInsideBase() throws IOException {
        // "/.../home/user2" must not match base "/.../home/user" (string prefix trap)
        Path sibling = Files.createDirectories(tmp.resolve("home/user2"));
        Path f = file(sibling, "app.log");
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(f.toString()));
    }

    // ---- file state -----------------------------------------------------------

    @Test
    void missingFileIsNotFound() {
        assertEquals(ErrorCode.NOT_FOUND, codeOf(home.resolve("missing.log").toString()));
    }

    @Test
    void directoryIsRejected() throws IOException {
        Path d = Files.createDirectories(home.resolve("logs"));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(d.toString()));
    }

    @Test
    void unreadableFileIsDenied() throws IOException {
        assumeTrue(Files.getFileStore(tmp).supportsFileAttributeView("posix"));
        Path f = file(home, "secret.log");
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("---------"));
        assumeTrue(!Files.isReadable(f), "running as root: permissions not enforced");
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(f.toString()));
    }

    // ---- symlinks -----------------------------------------------------------------

    @Test
    void blocksSymlinkEscapingAllowedDirectory() throws IOException {
        Path outside = file(other, "secret.log");
        Path link = home.resolve("logs/link.log");
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symlinks not supported here: " + e);
        }
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(link.toString()));
    }

    @Test
    void blocksSymlinkToSystemFile() throws IOException {
        Path target = Paths.get("/etc/passwd");
        assumeTrue(Files.exists(target));
        Path link = home.resolve("logs/passwd.log");
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symlinks not supported here: " + e);
        }
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(link.toString()));
    }

    @Test
    void blocksSymlinkedDirectoryEscape() throws IOException {
        file(other, "app.log");
        Path linkDir = home.resolve("linked");
        try {
            Files.createSymbolicLink(linkDir, other);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symlinks not supported here: " + e);
        }
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(linkDir.resolve("app.log").toString()));
    }

    @Test
    void allowsSymlinkThatStaysInsideAllowedArea() throws IOException {
        Path real = file(home, "real/app.log");
        Path link = home.resolve("alias.log");
        try {
            Files.createSymbolicLink(link, real);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symlinks not supported here: " + e);
        }
        assertEquals(real.toRealPath(), resolver.resolve(link.toString()));
    }

    // ---- hidden paths -------------------------------------------------------------------

    @Test
    void blocksHiddenFilesAndDirectoriesBelowBase() throws IOException {
        Path key = file(home, ".ssh/id_rsa");
        Path hist = file(home, ".bash_history");
        Path nested = file(home, "app/.secret/app.log");
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(key.toString()));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(hist.toString()));
        assertEquals(ErrorCode.ACCESS_DENIED, codeOf(nested.toString()));
        assertThrows(LogViewerException.class, () -> resolver.resolveDirectory(home.resolve(".ssh").toString()));
        // a dot inside a normal name is fine
        Path ok = file(home, "app/app.log.1");
        assertEquals(ok.toRealPath(), resolver.resolve(ok.toString()));
    }

    // ---- base configuration ------------------------------------------------------------

    @Test
    void rejectsDangerousBases() {
        SecurePathResolver r = new SecurePathResolver(Arrays.asList(
                "/", "/etc", "/proc", "relative/dir", "../x", tmp.resolve("does-not-exist").toString()));
        assertTrue(r.getAllowedBases().isEmpty(), "bases: " + r.getAllowedBases());
    }

    @Test
    void emptyBasesAllowNothing() throws IOException {
        SecurePathResolver r = new SecurePathResolver(Collections.<String>emptyList());
        Path f = file(home, "a.log");
        assertThrows(LogViewerException.class, () -> r.resolve(f.toString()));
        assertFalse(r.isAllowed(f.toRealPath()));
    }

    @Test
    void baseItselfIsNotAFile() throws IOException {
        assertFalse(resolver.isAllowed(home.toRealPath()));
    }
}
