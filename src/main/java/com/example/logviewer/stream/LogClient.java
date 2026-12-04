package com.example.logviewer.stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One connected viewer of one log file.
 *
 * <p><b>Backpressure:</b> lines are put in a bounded queue (by item count and by total
 * characters). When the browser cannot keep up, the <em>oldest</em> lines are discarded and
 * the client is told how many were skipped ({@code dropped} event). Server memory per client
 * is therefore bounded no matter how fast the log grows or how slow the network is.</p>
 *
 * <p><b>Rate limit:</b> at most {@code maxEventsPerSecond} SSE events per second, each with at
 * most {@code maxLinesPerEvent} lines.</p>
 *
 * <p>Producers (the file watcher) never block: sending happens on a shared sender pool and at
 * most one send task per client is active at a time.</p>
 */
public class LogClient {

    private static final Logger log = LoggerFactory.getLogger(LogClient.class);

    enum Kind { LINE, INIT, STATUS, HEARTBEAT }

    static final class Item {
        final Kind kind;
        final Object data;
        final long chars;

        Item(Kind kind, Object data, long chars) {
            this.kind = kind;
            this.data = data;
            this.chars = chars;
        }
    }

    private final String id = UUID.randomUUID().toString();
    private final String user;
    private final Path path;
    private final EventSink sink;
    private final ScheduledExecutorService sender;
    private final StreamSettings settings;

    private final Object lock = new Object();
    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private long queuedChars;
    private long dropped;
    private long totalDropped;

    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final java.util.List<Runnable> onClose = new java.util.concurrent.CopyOnWriteArrayList<>();

    // rate limiter state (only touched by the single active drain task)
    private long windowStart;
    private int eventsInWindow;

    public LogClient(String user, Path path, EventSink sink, ScheduledExecutorService sender,
                     StreamSettings settings) {
        this.user = user;
        this.path = path;
        this.sink = sink;
        this.sender = sender;
        this.settings = settings;
    }

    public String getId() {
        return id;
    }

    public String getUser() {
        return user;
    }

    public Path getPath() {
        return path;
    }

    public boolean isClosed() {
        return closed.get();
    }

    /** Adds a callback run once when this client closes (for any reason). */
    public void addOnClose(Runnable callback) {
        onClose.add(callback);
    }

    /** Total number of lines dropped because of backpressure (for monitoring/tests). */
    public long getTotalDropped() {
        synchronized (lock) {
            return totalDropped;
        }
    }

    /** Current queue length (for monitoring/tests). */
    public int getQueueSize() {
        synchronized (lock) {
            return queue.size();
        }
    }

    public long getQueuedChars() {
        synchronized (lock) {
            return queuedChars;
        }
    }

    // ------------------------------------------------------------------ producer side

    void enqueueInit(List<String> lines) {
        long chars = 0;
        for (String l : lines) {
            chars += l.length();
        }
        add(new Item(Kind.INIT, lines, chars));
    }

    void enqueueLines(List<String> lines) {
        if (lines.isEmpty() || closed.get()) {
            return;
        }
        synchronized (lock) {
            for (String l : lines) {
                addLocked(new Item(Kind.LINE, l, l.length()));
            }
        }
        schedule();
    }

    void enqueueStatus(String state, String message) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("state", state);
        m.put("message", message);
        add(new Item(Kind.STATUS, m, message.length()));
    }

    void enqueueHeartbeat() {
        add(new Item(Kind.HEARTBEAT, null, 0));
    }

    private void add(Item item) {
        if (closed.get()) {
            return;
        }
        synchronized (lock) {
            addLocked(item);
        }
        schedule();
    }

    private void addLocked(Item item) {
        queue.addLast(item);
        queuedChars += item.chars;
        while (queue.size() > settings.bufferSize || queuedChars > settings.bufferMaxChars) {
            Item old = queue.pollFirst();
            if (old == null) {
                break;
            }
            queuedChars -= old.chars;
            if (old.kind == Kind.LINE) {
                dropped++;
                totalDropped++;
            } else if (old.kind == Kind.INIT) {
                @SuppressWarnings("unchecked")
                List<String> l = (List<String>) old.data;
                dropped += l.size();
                totalDropped += l.size();
            }
        }
    }

    // ------------------------------------------------------------------ consumer side

    private void schedule() {
        if (!closed.get() && scheduled.compareAndSet(false, true)) {
            submit(0);
        }
    }

    private void submit(long delayMs) {
        try {
            if (delayMs <= 0) {
                sender.execute(this::drain);
            } else {
                sender.schedule(this::drain, delayMs, TimeUnit.MILLISECONDS);
            }
        } catch (RejectedExecutionException e) {
            close();
        }
    }

    private void drain() {
        try {
            while (!closed.get()) {
                long wait = acquirePermit();
                if (wait > 0) {
                    submit(wait); // keep 'scheduled' = true while waiting
                    return;
                }
                Object[] event = takeEvent();
                if (event == null) {
                    scheduled.set(false);
                    if (hasPending() && scheduled.compareAndSet(false, true)) {
                        continue;
                    }
                    return;
                }
                String name = (String) event[0];
                if (name == null) {
                    sink.sendComment("hb");
                } else {
                    sink.send(name, event[1]);
                }
            }
        } catch (Exception e) {
            log.debug("Client {} disconnected: {}", id, e.toString());
            close();
        }
    }

    private boolean hasPending() {
        synchronized (lock) {
            return !queue.isEmpty() || dropped > 0;
        }
    }

    /** @return 0 if an event may be sent now, otherwise the number of ms to wait. */
    private long acquirePermit() {
        long now = System.currentTimeMillis();
        if (now - windowStart >= 1000) {
            windowStart = now;
            eventsInWindow = 0;
        }
        if (eventsInWindow < settings.maxEventsPerSecond) {
            eventsInWindow++;
            return 0;
        }
        return Math.max(1, 1000 - (now - windowStart));
    }

    /** Takes the next event to send as {name, data}; name null = heartbeat comment. */
    private Object[] takeEvent() {
        synchronized (lock) {
            if (dropped > 0) {
                long d = dropped;
                dropped = 0;
                return new Object[]{"dropped", d};
            }
            Item first = queue.peekFirst();
            if (first == null) {
                return null;
            }
            if (first.kind == Kind.LINE) {
                List<String> batch = new ArrayList<>();
                while (batch.size() < settings.maxLinesPerEvent) {
                    Item it = queue.peekFirst();
                    if (it == null || it.kind != Kind.LINE) {
                        break;
                    }
                    queue.pollFirst();
                    queuedChars -= it.chars;
                    batch.add((String) it.data);
                }
                return new Object[]{"lines", batch};
            }
            queue.pollFirst();
            queuedChars -= first.chars;
            switch (first.kind) {
                case INIT:
                    return new Object[]{"init", first.data};
                case STATUS:
                    return new Object[]{"status", first.data};
                default:
                    return new Object[]{null, null};
            }
        }
    }

    /** Closes the client: discards queued data, completes the sink, runs the close callback. */
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (lock) {
            queue.clear();
            queuedChars = 0;
        }
        try {
            sink.complete();
        } catch (RuntimeException e) {
            log.debug("Error completing sink", e);
        }
        for (Runnable r : onClose) {
            try {
                r.run();
            } catch (RuntimeException e) {
                log.warn("Error in client close callback", e);
            }
        }
    }
}
