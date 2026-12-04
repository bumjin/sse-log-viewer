package com.example.logviewer.stream;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import com.example.logviewer.util.SecurePathResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end tests of watcher + client + manager with real files (no HTTP). */
class LogStreamingTest {

    @TempDir
    Path tmp;

    Path dir;
    Path log;
    StreamSettings settings;
    LogFileStreamManager manager;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createDirectories(tmp.resolve("home/logs")).toRealPath();
    }

    private void init(int maxEventsPerSecond) throws IOException {
        Files.write(dir.resolve("app.log"), new byte[0]);
        log = dir.resolve("app.log").toRealPath();
        settings = new StreamSettings();
        settings.maxEventsPerSecond = maxEventsPerSecond;
        settings.pollIntervalMs = 20;
        SecurePathResolver resolver = new SecurePathResolver(Collections.singletonList(dir.toString()));
        manager = new LogFileStreamManager(settings, resolver::resolve);
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    private void append(String text) throws IOException {
        Files.write(log, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
    }

    private static boolean waitForLines(ListSink sink, int n) throws InterruptedException {
        return ListSink.await(() -> sink.allLines().size() >= n, 5000);
    }

    // ------------------------------------------------------------------ basics

    @Test
    void sendsInitialTailThenAppendedLines() throws Exception {
        init(1000);
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 500; i++) {
            sb.append("old-").append(i).append('\n');
        }
        append(sb.toString());

        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 200);
        assertTrue(waitForLines(sink, 200));
        List<String> initial = sink.allLines();
        assertEquals(200, initial.size());
        assertEquals("old-301", initial.get(0));
        assertEquals("old-500", initial.get(199));

        append("new-1\nnew-2\n");
        manager.pollAll();
        assertTrue(waitForLines(sink, 202));
        assertEquals(Arrays.asList("new-1", "new-2"), sink.allLines().subList(200, 202));
    }

    @Test
    void partialLineIsHeldUntilNewlineArrives() throws Exception {
        init(1000);
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 10);
        append("hello wor");
        manager.pollAll();
        Thread.sleep(100);
        assertEquals(0, sink.allLines().size());
        append("ld\n");
        manager.pollAll();
        assertTrue(waitForLines(sink, 1));
        assertEquals("hello world", sink.allLines().get(0));
    }

    @Test
    void multibyteCharacterSplitAcrossWritesIsDecodedOnce() throws Exception {
        init(1000);
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 10);
        byte[] bytes = "가나다\n".getBytes(StandardCharsets.UTF_8);
        Files.write(log, Arrays.copyOfRange(bytes, 0, 4), StandardOpenOption.APPEND); // 1 full + 1 partial char
        manager.pollAll();
        Files.write(log, Arrays.copyOfRange(bytes, 4, bytes.length), StandardOpenOption.APPEND);
        manager.pollAll();
        assertTrue(waitForLines(sink, 1));
        assertEquals("가나다", sink.allLines().get(0));
    }

    @Test
    void longLinesAreTruncated() throws Exception {
        init(1000);
        settings.maxLineLength = 100;
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 10);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            sb.append('x');
        }
        append(sb + "\nnext\n");
        manager.pollAll();
        assertTrue(waitForLines(sink, 2));
        String first = sink.allLines().get(0);
        assertTrue(first.length() < 200, "length " + first.length());
        assertTrue(first.endsWith("[truncated]"));
        assertEquals("next", sink.allLines().get(1));
    }

    @Test
    void scriptTagIsDeliveredVerbatimAsData() throws Exception {
        init(1000);
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 10);
        append("<script>alert(document.cookie)</script>\n");
        manager.pollAll();
        assertTrue(waitForLines(sink, 1));
        // The server never interprets markup; the browser renders it with textContent.
        assertEquals("<script>alert(document.cookie)</script>", sink.allLines().get(0));
    }

    // ------------------------------------------------------------------ truncate / rotation

    @Test
    void truncateResetsOffsetAndContinues() throws Exception {
        init(1000);
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            big.append("filler line number ").append(i).append('\n');
        }
        append(big.toString());

        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 5);
        assertTrue(waitForLines(sink, 5));

        try (RandomAccessFile raf = new RandomAccessFile(log.toFile(), "rw")) {
            raf.setLength(0);
        }
        append("after-truncate-1\nafter-truncate-2\n");
        manager.pollAll();
        assertTrue(ListSink.await(() -> sink.allLines().contains("after-truncate-2"), 5000));
        assertTrue(sink.statusStates().contains("truncated"));
    }

    @Test
    void rotationByRenameContinuesOnNewFileWithoutLosingOldTail() throws Exception {
        init(1000);
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 5);

        append("before-1\n");
        manager.pollAll();
        assertTrue(waitForLines(sink, 1));

        // lines written to the old file just before rotation must still be delivered
        append("last-of-old\n");
        Files.move(log, dir.resolve("app.log.1"));
        Thread.sleep(30);
        Files.write(log, "first-of-new\n".getBytes(StandardCharsets.UTF_8));

        for (int i = 0; i < 5; i++) {
            manager.pollAll();
        }
        assertTrue(ListSink.await(() -> sink.allLines().contains("first-of-new"), 5000), "lines=" + sink.allLines());
        List<String> lines = sink.allLines();
        assertTrue(lines.contains("last-of-old"), "lines=" + lines);
        assertTrue(lines.indexOf("last-of-old") < lines.indexOf("first-of-new"));
        assertTrue(sink.statusStates().contains("rotated"));

        append("later\n");
        manager.pollAll();
        assertTrue(ListSink.await(() -> sink.allLines().contains("later"), 5000));
    }

    @Test
    void deletedFileWaitsAndResumesWhenRecreated() throws Exception {
        init(1000);
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 5);
        Files.delete(log);
        manager.pollAll();
        assertTrue(ListSink.await(() -> sink.statusStates().contains("waiting"), 5000));

        Files.write(log, "reborn\n".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 3; i++) {
            manager.pollAll();
        }
        assertTrue(ListSink.await(() -> sink.allLines().contains("reborn"), 5000));
    }

    @Test
    void replacingLogWithSymlinkToForbiddenFileIsNotFollowed() throws Exception {
        init(1000);
        Path secret = Files.write(tmp.resolve("secret.txt"), "TOP-SECRET\n".getBytes(StandardCharsets.UTF_8));
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 5);

        Files.delete(log);
        try {
            Files.createSymbolicLink(log, secret);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "symlinks unsupported: " + e);
        }
        for (int i = 0; i < 3; i++) {
            manager.pollAll();
        }
        Thread.sleep(150);
        assertFalse(sink.allLines().contains("TOP-SECRET"), "leaked: " + sink.allLines());
    }

    // ------------------------------------------------------------------ backpressure

    @Test
    void slowConsumerQueueStaysBoundedAndDropsAreReported() throws Exception {
        init(2); // 2 events/second: consumer is effectively stalled
        settings.bufferSize = 100;
        settings.maxLinesPerEvent = 10;
        ListSink sink = new ListSink();
        LogClient client = manager.subscribe(log, "u", sink, 0);

        int maxQueue = 0;
        for (int round = 0; round < 50; round++) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 2000; i++) {
                sb.append("burst ").append(round).append('-').append(i).append('\n');
            }
            append(sb.toString());
            manager.pollAll();
            maxQueue = Math.max(maxQueue, client.getQueueSize());
        }
        // 100,000 lines were produced; the per-client queue never exceeded its limit.
        assertTrue(maxQueue <= settings.bufferSize + 5, "max queue " + maxQueue);
        assertTrue(client.getQueuedChars() <= settings.bufferMaxChars);
        assertTrue(client.getTotalDropped() > 90_000, "dropped " + client.getTotalDropped());
    }

    @Test
    void rateLimitCapsEventsPerSecond() throws Exception {
        init(5);
        settings.maxLinesPerEvent = 1;
        ListSink sink = new ListSink();
        manager.subscribe(log, "u", sink, 0);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("l").append(i).append('\n');
        }
        append(sb.toString());
        manager.pollAll();
        Thread.sleep(700);
        // 1 init + at most ~5 events in the first second window
        assertTrue(sink.events.size() <= 7, "events " + sink.events.size());
    }

    // ------------------------------------------------------------------ multi client / limits

    @Test
    void multipleClientsShareOneWatcherAndAllReceiveLines() throws Exception {
        init(1000);
        ListSink a = new ListSink();
        ListSink b = new ListSink();
        ListSink c = new ListSink();
        LogClient ca = manager.subscribe(log, "A", a, 5);
        LogClient cb = manager.subscribe(log, "B", b, 5);
        LogClient cc = manager.subscribe(log, "A", c, 5);
        assertEquals(1, manager.getOpenFileCount());
        assertEquals(3, manager.getClientCount(log));

        append("shared\n");
        manager.pollAll();
        assertTrue(ListSink.await(() -> a.allLines().contains("shared") && b.allLines().contains("shared")
                && c.allLines().contains("shared"), 5000));

        ca.close();
        cb.close();
        assertEquals(1, manager.getOpenFileCount());
        cc.close();
        assertEquals(0, manager.getOpenFileCount());
    }

    @Test
    void brokenClientIsRemoved() throws Exception {
        init(1000);
        ListSink good = new ListSink();
        ListSink bad = new ListSink();
        manager.subscribe(log, "good", good, 5);
        LogClient badClient = manager.subscribe(log, "bad", bad, 5);
        bad.failOnSend = true;
        append("x\n");
        manager.pollAll();
        assertTrue(ListSink.await(badClient::isClosed, 5000));
        assertTrue(bad.completed);
        assertEquals(1, manager.getClientCount(log));
        assertTrue(ListSink.await(() -> good.allLines().contains("x"), 5000));
    }

    @Test
    void openFileLimitIsEnforced() throws Exception {
        init(1000);
        settings.maxOpenFiles = 1;
        Path second = Files.write(dir.resolve("second.log"), new byte[0]).toRealPath();
        manager.subscribe(log, "u", new ListSink(), 5);
        LogViewerException e = assertThrows(LogViewerException.class,
                () -> manager.subscribe(second, "u", new ListSink(), 5));
        assertEquals(ErrorCode.TOO_MANY_OPEN_FILES, e.getErrorCode());
        // same file is still fine
        manager.subscribe(log, "u2", new ListSink(), 5);
    }
}
