package com.example.logviewer.stream;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import com.example.logviewer.util.LineSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tails one log file (identified by its real path) and fans new lines out to every
 * {@link LogClient} watching it. One instance per file, shared by all viewers, so the file is
 * read once regardless of the number of connected browsers.
 *
 * <p>Only Java NIO is used to read the file; no external process is ever started.</p>
 *
 * <h3>Handled file changes</h3>
 * <ul>
 *   <li><b>append</b> – new bytes after the current offset are read and split into lines.</li>
 *   <li><b>truncate</b> – the size becomes smaller than the offset: the offset is reset to 0.</li>
 *   <li><b>rotation</b> (rename + create) – detected by a different file key (inode) at the
 *       path. The remaining bytes of the old file are drained first, then the new file is
 *       opened from offset 0. The path is re-validated before reopening, so replacing the log
 *       with a symlink to a forbidden file is rejected.</li>
 *   <li><b>delete</b> – the watcher waits until a file appears again at the path.</li>
 * </ul>
 *
 * <p>All state is guarded by {@code this}; the manager calls {@link #poll()} from a single
 * scheduler thread.</p>
 */
public class LogFileWatcher {

    private static final Logger log = LoggerFactory.getLogger(LogFileWatcher.class);

    static final String MSG_TRUNCATED = "로그 파일이 초기화되었습니다 (truncate). 처음부터 다시 표시합니다.";
    static final String MSG_ROTATED = "로그 파일이 교체되었습니다 (rotation). 새 파일을 계속 표시합니다.";
    static final String MSG_WAITING = "로그 파일이 없습니다. 파일이 다시 생성되기를 기다리는 중입니다.";
    static final String MSG_LIVE = "실시간 수신 중";

    /** Re-validates the path before (re)opening. Must return the real path or throw. */
    public interface PathValidator {
        Path validate(Path path);
    }

    private final Path path;
    private final PathValidator validator;
    private final StreamSettings settings;
    private final List<LogClient> clients = new CopyOnWriteArrayList<>();
    private final ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
    private final ByteArrayOutputStream carry = new ByteArrayOutputStream();

    private FileChannel channel;
    private Object fileKey;
    private FileTime creationTime;
    private long offset;
    private boolean skipping;
    private boolean waiting;
    private ErrorCode lastError;
    private boolean closed;

    public LogFileWatcher(Path realPath, PathValidator validator, StreamSettings settings) {
        this.path = realPath;
        this.validator = validator;
        this.settings = settings;
    }

    public Path getPath() {
        return path;
    }

    public int getClientCount() {
        return clients.size();
    }

    /** Opens the file and positions at the start of the last (possibly incomplete) line. */
    public synchronized void open() {
        openChannel();
        try {
            offset = startOfLastLine(channel.size());
        } catch (IOException e) {
            closeChannel();
            throw new LogViewerException(ErrorCode.READ_ERROR, "Cannot read " + path, e);
        }
    }

    private void openChannel() {
        Path real = validator.validate(path);
        if (!real.equals(path)) {
            // the path became a symlink or otherwise changed identity
            throw new LogViewerException(ErrorCode.ACCESS_DENIED,
                    "Path no longer resolves to itself: " + path + " -> " + real);
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            channel = FileChannel.open(path, StandardOpenOption.READ);
            fileKey = attrs.fileKey();
            creationTime = attrs.creationTime();
            carry.reset();
            skipping = false;
            offset = 0;
        } catch (NoSuchFileException e) {
            throw new LogViewerException(ErrorCode.NOT_FOUND, "File disappeared: " + path, e);
        } catch (IOException | SecurityException e) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Cannot open " + path, e);
        }
    }

    private long startOfLastLine(long size) throws IOException {
        long floor = Math.max(0, size - settings.maxLineBytes());
        long pos = size;
        ByteBuffer b = ByteBuffer.allocate(8192);
        while (pos > floor) {
            int len = (int) Math.min(b.capacity(), pos - floor);
            pos -= len;
            b.clear();
            b.limit(len);
            int n = channel.read(b, pos);
            for (int i = n - 1; i >= 0; i--) {
                if (b.get(i) == '\n') {
                    return pos + i + 1;
                }
            }
        }
        return floor == 0 ? 0 : size;
    }

    /** Registers a client and queues the last {@code initialLines} complete lines for it. */
    public synchronized void addClient(LogClient client, int initialLines) {
        List<String> tail = new ArrayList<>();
        if (channel != null && initialLines > 0) {
            try {
                long committed = offset - carry.size();
                if (!skipping) {
                    tail = LogTailReader.readLastLines(channel, committed, initialLines,
                            settings.maxInitialBytes, settings.charset, settings.maxLineLength);
                }
            } catch (IOException e) {
                log.warn("Initial tail read failed for {}", path, e);
                client.enqueueStatus("error", ErrorCode.READ_ERROR.getMessage());
            }
        }
        client.enqueueInit(tail);
        if (waiting) {
            client.enqueueStatus("waiting", MSG_WAITING);
        }
        clients.add(client);
    }

    /** @return true if no client remains. */
    public synchronized boolean removeClient(LogClient client) {
        clients.remove(client);
        return clients.isEmpty();
    }

    /** Reads newly appended data and handles truncate / rotation / delete. */
    public synchronized void poll() {
        if (closed || clients.isEmpty()) {
            return;
        }
        List<String> lines = new ArrayList<>();
        try {
            if (channel == null) {
                if (!tryReopen()) {
                    return;
                }
                broadcastStatus("rotated", MSG_ROTATED);
            }

            BasicFileAttributes attrs = readAttributesOrNull();
            long size = channel.size();
            if (size < offset) {
                offset = 0;
                carry.reset();
                skipping = false;
                broadcastStatus("truncated", MSG_TRUNCATED);
            }
            readAvailable(size, lines);

            if (isReplaced(attrs) && offset >= channel.size()) {
                // old file fully drained -> switch to the new file (or wait for it)
                flushCarry(lines);
                broadcastLines(lines);
                lines.clear();
                closeChannel();
                if (attrs == null) {
                    enterWaiting(null);
                    return;
                }
                if (!tryReopen()) {
                    return;
                }
                broadcastStatus("rotated", MSG_ROTATED);
                readAvailable(channel.size(), lines);
            }
        } catch (IOException e) {
            log.warn("Read error on {}: {}", path, e.toString());
            closeChannel();
            enterWaiting(ErrorCode.READ_ERROR);
        } finally {
            broadcastLines(lines);
        }
    }

    private BasicFileAttributes readAttributesOrNull() {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    /** True if the file at {@link #path} is no longer the file we have open. */
    private boolean isReplaced(BasicFileAttributes attrs) throws IOException {
        if (attrs == null) {
            return true; // deleted or renamed away
        }
        if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
            return true;
        }
        Object key = attrs.fileKey();
        if (fileKey != null && key != null) {
            return !fileKey.equals(key);
        }
        // Platforms without file keys: fall back to creation time / size heuristics.
        if (creationTime != null && attrs.creationTime() != null && !creationTime.equals(attrs.creationTime())) {
            return true;
        }
        return attrs.size() < channel.size() && attrs.size() < offset;
    }

    private boolean tryReopen() {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            enterWaiting(null);
            return false;
        }
        try {
            openChannel();
            if (waiting || lastError != null) {
                log.info("Log file available again: {}", path);
            }
            waiting = false;
            lastError = null;
            return true;
        } catch (LogViewerException e) {
            if (e.getErrorCode() == ErrorCode.NOT_FOUND) {
                enterWaiting(null);
            } else {
                if (lastError != e.getErrorCode()) {
                    log.warn("Cannot reopen log file {}: {}", path, e.getMessage());
                }
                enterWaiting(e.getErrorCode());
            }
            return false;
        }
    }

    private void enterWaiting(ErrorCode error) {
        if (error != null) {
            if (lastError != error) {
                lastError = error;
                waiting = true;
                broadcastStatus("error", error.getMessage());
            }
            return;
        }
        if (!waiting || lastError != null) {
            waiting = true;
            lastError = null;
            broadcastStatus("waiting", MSG_WAITING);
        }
    }

    private void readAvailable(long size, List<String> out) throws IOException {
        long end = Math.min(size, offset + settings.maxReadBytesPerPoll);
        while (offset < end) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), end - offset));
            int n = channel.read(buffer, offset);
            if (n <= 0) {
                break;
            }
            offset += n;
            process(buffer.array(), n, out);
        }
    }

    private void process(byte[] b, int n, List<String> out) {
        int start = 0;
        int maxBytes = settings.maxLineBytes();
        for (int i = 0; i < n; i++) {
            if (b[i] == '\n') {
                if (skipping) {
                    skipping = false;
                } else {
                    emit(b, start, i - start, out);
                }
                start = i + 1;
            }
        }
        if (start < n && !skipping) {
            int len = Math.min(n - start, maxBytes + 1 - carry.size());
            carry.write(b, start, Math.max(0, len));
            if (carry.size() > maxBytes) {
                // extremely long line without newline: emit truncated and skip to next '\n'
                out.add(LineSanitizer.sanitize(decode(carry.toByteArray(), 0, carry.size()), settings.maxLineLength));
                carry.reset();
                skipping = true;
            }
        }
    }

    private void emit(byte[] b, int off, int len, List<String> out) {
        int maxBytes = settings.maxLineBytes();
        String text;
        if (carry.size() > 0) {
            carry.write(b, off, Math.min(len, Math.max(0, maxBytes - carry.size())));
            text = decode(carry.toByteArray(), 0, carry.size());
            carry.reset();
        } else {
            text = decode(b, off, Math.min(len, maxBytes));
        }
        out.add(LineSanitizer.sanitize(text, settings.maxLineLength));
    }

    private void flushCarry(List<String> out) {
        if (carry.size() > 0 && !skipping) {
            out.add(LineSanitizer.sanitize(decode(carry.toByteArray(), 0, carry.size()), settings.maxLineLength));
        }
        carry.reset();
        skipping = false;
    }

    private String decode(byte[] b, int off, int len) {
        return new String(b, off, len, settings.charset);
    }

    private void broadcastLines(List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        for (LogClient c : clients) {
            c.enqueueLines(lines);
        }
    }

    private void broadcastStatus(String state, String message) {
        for (LogClient c : clients) {
            c.enqueueStatus(state, message);
        }
    }

    void heartbeat() {
        for (LogClient c : clients) {
            c.enqueueHeartbeat();
        }
    }

    List<LogClient> getClients() {
        return clients;
    }

    private void closeChannel() {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException e) {
                log.debug("Error closing {}", path, e);
            }
            channel = null;
        }
    }

    /** Releases the file handle. Clients are not closed here (the manager does that). */
    public synchronized void close() {
        closed = true;
        closeChannel();
        clients.clear();
    }
}
