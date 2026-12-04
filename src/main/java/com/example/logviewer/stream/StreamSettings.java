package com.example.logviewer.stream;

import com.example.logviewer.config.LogViewerProperties;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Tuning knobs for the streaming layer. Defaults are safe for production; see
 * {@code log-viewer.properties} for the corresponding keys.
 */
public class StreamSettings {

    public Charset charset = StandardCharsets.UTF_8;
    /** Max characters per line sent to the browser. */
    public int maxLineLength = 10_000;
    /** Max bytes read from one file in one poll cycle (bounds memory per tick). */
    public int maxReadBytesPerPoll = 1024 * 1024;
    /** Max bytes scanned backwards for the initial tail. */
    public int maxInitialBytes = 2 * 1024 * 1024;
    /** Per-client queue: max queued items. */
    public int bufferSize = 5000;
    /** Per-client queue: max queued characters (≈ 2 bytes each). */
    public long bufferMaxChars = 500_000;
    public int maxLinesPerEvent = 500;
    public int maxEventsPerSecond = 20;
    public int maxOpenFiles = 100;
    public long pollIntervalMs = 500;
    public long heartbeatMs = 15_000;
    public int senderThreads = 4;

    public static StreamSettings from(LogViewerProperties p) {
        StreamSettings s = new StreamSettings();
        s.charset = p.getCharset();
        s.maxLineLength = p.getMaxLineLength();
        s.maxReadBytesPerPoll = p.getMaxReadBytesPerPoll();
        s.maxInitialBytes = p.getMaxInitialBytes();
        s.bufferSize = p.getBufferSize();
        s.bufferMaxChars = p.getLong("log.buffer.max.chars", 500_000, 10_000, 100_000_000);
        s.maxLinesPerEvent = p.getMaxLinesPerEvent();
        s.maxEventsPerSecond = p.getMaxEventsPerSecond();
        s.maxOpenFiles = p.getMaxOpenFiles();
        s.pollIntervalMs = p.getPollIntervalMs();
        s.heartbeatMs = p.getHeartbeatMs();
        s.senderThreads = p.getSenderThreads();
        return s;
    }

    /** Max bytes buffered for one incomplete line before it is force-emitted as truncated. */
    int maxLineBytes() {
        return maxLineLength * 4 + 4;
    }
}
