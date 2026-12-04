package com.example.logviewer.service;

import com.example.logviewer.config.LogViewerProperties;
import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import com.example.logviewer.stream.EventSink;
import com.example.logviewer.stream.LogClient;
import com.example.logviewer.stream.LogFileStreamManager;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Creates SSE streams: validates the log id, enforces connection limits, subscribes the
 * browser to the shared per-file watcher and guarantees cleanup when the connection ends
 * (browser closed, reload, timeout, network error, server shutdown).
 */
public class LogStreamService {

    private static final Logger log = LoggerFactory.getLogger(LogStreamService.class);

    private final LogService logService;
    private final LogFileStreamManager manager;
    private final ConnectionLimiter limiter;
    private final LogViewerProperties props;
    private final ObjectMapper mapper = new ObjectMapper();

    public LogStreamService(LogService logService, LogFileStreamManager manager,
                            ConnectionLimiter limiter, LogViewerProperties props) {
        this.logService = logService;
        this.manager = manager;
        this.limiter = limiter;
        this.props = props;
    }

    /**
     * Validates that a stream could be opened right now, without opening one. EventSource
     * cannot read HTTP error bodies, so the browser calls this after a failed connect to
     * obtain a user-readable reason.
     */
    public void check(String user, String logId) {
        if (!props.isEnabled()) {
            throw new LogViewerException(ErrorCode.DISABLED, "log.enabled=false");
        }
        logService.resolve(user, logId);
        limiter.checkCapacity(user);
    }

    /**
     * Opens a stream. All validation happens before the emitter is created so failures can
     * still be reported with a proper HTTP status.
     *
     * @param lines requested number of initial lines (clamped to the configured maximum)
     */
    public SseEmitter open(String user, String logId, Integer lines) {
        if (!props.isEnabled()) {
            throw new LogViewerException(ErrorCode.DISABLED, "log.enabled=false");
        }
        LogService.ResolvedLog resolved = logService.resolve(user, logId);
        int initial = lines == null ? props.getInitialLines()
                : Math.max(0, Math.min(lines, props.getMaxInitialLines()));

        limiter.acquire(user);
        final AtomicBoolean released = new AtomicBoolean();
        final Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                limiter.release(user);
            }
        };

        final SseEmitter emitter = new SseEmitter(props.getSseTimeoutMs());
        final LogClient client;
        try {
            client = manager.subscribe(resolved.getRealPath(), user, new SseSink(emitter), initial);
        } catch (RuntimeException e) {
            release.run();
            throw e;
        }
        client.addOnClose(release); // the manager unsubscribes the client itself on close
        emitter.onCompletion(client::close);
        emitter.onTimeout(client::close);
        emitter.onError(t -> {
            log.debug("SSE error for {}: {}", logId, t.toString());
            client.close();
        });
        log.info("SSE opened: user={} log={} clients(total)={}", user, logId, limiter.getTotal());
        return emitter;
    }

    /** Sink that serializes payloads to JSON and writes them to a Spring {@link SseEmitter}. */
    private final class SseSink implements EventSink {
        private final SseEmitter emitter;

        SseSink(SseEmitter emitter) {
            this.emitter = emitter;
        }

        @Override
        public void send(String eventName, Object data) throws IOException {
            String json;
            try {
                json = mapper.writeValueAsString(data);
            } catch (JsonProcessingException e) {
                throw new IOException("Cannot serialize event", e);
            }
            emitter.send(SseEmitter.event().name(eventName).data(json));
        }

        @Override
        public void sendComment(String comment) throws IOException {
            emitter.send(SseEmitter.event().comment(comment));
        }

        @Override
        public void complete() {
            try {
                emitter.complete();
            } catch (RuntimeException e) {
                log.debug("Emitter already completed", e);
            }
        }
    }
}
