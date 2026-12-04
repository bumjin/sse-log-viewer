package com.example.logviewer.service;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConnectionLimiterTest {

    @Test
    void perUserLimit() {
        ConnectionLimiter l = new ConnectionLimiter(2, 100);
        l.acquire("a");
        l.acquire("a");
        LogViewerException e = assertThrows(LogViewerException.class, () -> l.acquire("a"));
        assertEquals(ErrorCode.TOO_MANY_CONNECTIONS, e.getErrorCode());
        l.acquire("b"); // other users unaffected
        l.release("a");
        l.acquire("a");
        assertEquals(3, l.getTotal());
    }

    @Test
    void totalLimit() {
        ConnectionLimiter l = new ConnectionLimiter(10, 3);
        l.acquire("a");
        l.acquire("b");
        l.acquire("c");
        assertThrows(LogViewerException.class, () -> l.acquire("d"));
        l.release("b");
        l.acquire("d");
    }

    @Test
    void releaseIsSafeWhenUnknown() {
        ConnectionLimiter l = new ConnectionLimiter(1, 1);
        l.release("nobody");
        assertEquals(0, l.getTotal());
    }

    @Test
    void checkCapacityDoesNotReserve() {
        ConnectionLimiter l = new ConnectionLimiter(1, 5);
        l.checkCapacity("a");
        assertEquals(0, l.getTotal());
        l.acquire("a");
        assertThrows(LogViewerException.class, () -> l.checkCapacity("a"));
    }
}
