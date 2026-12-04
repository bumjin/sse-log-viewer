package com.example.logviewer.stream;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Registry of active {@link LogFileWatcher}s keyed by real path.
 *
 * <pre>
 * LogFileStreamManager
 *   app.log  (one watcher, one open file handle)
 *     ├── LogClient A
 *     ├── LogClient B
 *     └── LogClient C
 * </pre>
 *
 * <p>A single scheduler thread polls every watcher; a small sender pool delivers events to
 * clients so a slow browser never blocks file reading. A watcher is created on the first
 * subscription and closed when its last client leaves.</p>
 */
public class LogFileStreamManager {

    private static final Logger log = LoggerFactory.getLogger(LogFileStreamManager.class);

    private final StreamSettings settings;
    private final LogFileWatcher.PathValidator validator;
    private final Map<Path, LogFileWatcher> watchers = new ConcurrentHashMap<>();
    private final ScheduledExecutorService poller;
    private final ScheduledExecutorService sender;

    public LogFileStreamManager(StreamSettings settings, LogFileWatcher.PathValidator validator) {
        this.settings = settings;
        this.validator = validator;
        this.poller = Executors.newSingleThreadScheduledExecutor(daemon("log-viewer-poller"));
        this.sender = Executors.newScheduledThreadPool(settings.senderThreads, daemon("log-viewer-sender"));
    }

    private static ThreadFactory daemon(final String prefix) {
        final AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** Starts the periodic poll and heartbeat tasks. */
    public void start() {
        poller.scheduleWithFixedDelay(this::pollAll, settings.pollIntervalMs, settings.pollIntervalMs,
                TimeUnit.MILLISECONDS);
        poller.scheduleWithFixedDelay(this::heartbeatAll, settings.heartbeatMs, settings.heartbeatMs,
                TimeUnit.MILLISECONDS);
    }

    /**
     * Subscribes a new client to the given (already validated) real path.
     *
     * @throws LogViewerException TOO_MANY_OPEN_FILES, or open errors
     */
    public LogClient subscribe(Path realPath, String user, EventSink sink, int initialLines) {
        LogClient client = new LogClient(user, realPath, sink, sender, settings);
        synchronized (this) {
            LogFileWatcher w = watchers.get(realPath);
            if (w == null) {
                if (watchers.size() >= settings.maxOpenFiles) {
                    throw new LogViewerException(ErrorCode.TOO_MANY_OPEN_FILES,
                            "Open file limit reached: " + settings.maxOpenFiles);
                }
                w = new LogFileWatcher(realPath, validator, settings);
                w.open();
                watchers.put(realPath, w);
                log.info("Started watching {}", realPath);
            }
            client.addOnClose(() -> unsubscribe(client));
            w.addClient(client, initialLines);
        }
        return client;
    }

    /** Removes a client; closes the watcher when it was the last one. Idempotent. */
    public synchronized void unsubscribe(LogClient client) {
        LogFileWatcher w = watchers.get(client.getPath());
        if (w != null && w.removeClient(client)) {
            watchers.remove(client.getPath());
            w.close();
            log.info("Stopped watching {}", client.getPath());
        }
    }

    /** Polls every watcher once. Public for tests (normally driven by the scheduler). */
    public void pollAll() {
        for (LogFileWatcher w : watchers.values()) {
            try {
                w.poll();
            } catch (RuntimeException e) {
                // never let one file kill the scheduler thread
                log.error("Unexpected error polling {}", w.getPath(), e);
            }
        }
    }

    private void heartbeatAll() {
        for (LogFileWatcher w : watchers.values()) {
            try {
                w.heartbeat();
            } catch (RuntimeException e) {
                log.warn("Heartbeat failed for {}", w.getPath(), e);
            }
        }
    }

    public int getOpenFileCount() {
        return watchers.size();
    }

    public int getClientCount(Path realPath) {
        LogFileWatcher w = watchers.get(realPath);
        return w == null ? 0 : w.getClientCount();
    }

    /** Stops threads, closes every client and file. Called on application shutdown. */
    public void shutdown() {
        poller.shutdownNow();
        List<LogClient> all = new ArrayList<>();
        for (LogFileWatcher w : watchers.values()) {
            all.addAll(w.getClients());
        }
        for (LogClient c : all) {
            c.close();
        }
        synchronized (this) {
            for (LogFileWatcher w : watchers.values()) {
                w.close();
            }
            watchers.clear();
        }
        sender.shutdownNow();
        log.info("Log stream manager stopped");
    }
}
