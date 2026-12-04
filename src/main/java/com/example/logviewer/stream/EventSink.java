package com.example.logviewer.stream;

import java.io.IOException;

/**
 * Transport abstraction for one connected viewer (SSE in production, a list in tests).
 * Implementations may block on slow clients; callers invoke it from the sender pool only.
 */
public interface EventSink {

    /** Sends a named event whose data is serialized as JSON. */
    void send(String eventName, Object data) throws IOException;

    /** Sends a comment line (used as heartbeat to detect dead connections). */
    void sendComment(String comment) throws IOException;

    /** Ends the stream. Must not throw. */
    void complete();
}
