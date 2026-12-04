package com.example.logviewer.service;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;

import java.util.HashMap;
import java.util.Map;

/** Enforces {@code log.max.connections.per.user} and {@code log.max.total.connections}. */
public class ConnectionLimiter {

    private final int maxPerUser;
    private final int maxTotal;
    private final Map<String, Integer> perUser = new HashMap<>();
    private int total;

    public ConnectionLimiter(int maxPerUser, int maxTotal) {
        this.maxPerUser = maxPerUser;
        this.maxTotal = maxTotal;
    }

    /** Reserves one connection slot or throws TOO_MANY_CONNECTIONS. */
    public synchronized void acquire(String user) {
        if (total >= maxTotal) {
            throw new LogViewerException(ErrorCode.TOO_MANY_CONNECTIONS, "Total connection limit reached: " + maxTotal);
        }
        int current = perUser.getOrDefault(user, 0);
        if (current >= maxPerUser) {
            throw new LogViewerException(ErrorCode.TOO_MANY_CONNECTIONS,
                    "Per-user connection limit reached for " + user + ": " + maxPerUser);
        }
        perUser.put(user, current + 1);
        total++;
    }

    /** Non-reserving check, used to give the browser a readable reason after a failed SSE connect. */
    public synchronized void checkCapacity(String user) {
        if (total >= maxTotal || perUser.getOrDefault(user, 0) >= maxPerUser) {
            throw new LogViewerException(ErrorCode.TOO_MANY_CONNECTIONS, "Connection limit reached for " + user);
        }
    }

    public synchronized void release(String user) {
        Integer current = perUser.get(user);
        if (current == null) {
            return;
        }
        if (current <= 1) {
            perUser.remove(user);
        } else {
            perUser.put(user, current - 1);
        }
        total--;
    }

    public synchronized int getTotal() {
        return total;
    }

    public synchronized int getCount(String user) {
        return perUser.getOrDefault(user, 0);
    }
}
