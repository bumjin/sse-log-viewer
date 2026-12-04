package com.example.logviewer.stream;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Test sink collecting events; optionally slow to simulate a stalled browser. */
public class ListSink implements EventSink {

    public static class Event {
        public final String name;
        public final Object data;

        Event(String name, Object data) {
            this.name = name;
            this.data = data;
        }
    }

    public final List<Event> events = Collections.synchronizedList(new ArrayList<Event>());
    public volatile boolean completed;
    public volatile boolean failOnSend;
    public volatile long sendDelayMs;

    @Override
    public void send(String eventName, Object data) throws IOException {
        if (failOnSend) {
            throw new IOException("broken pipe");
        }
        if (sendDelayMs > 0) {
            try {
                Thread.sleep(sendDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        events.add(new Event(eventName, data));
    }

    @Override
    public void sendComment(String comment) {
    }

    @Override
    public void complete() {
        completed = true;
    }

    /** All line payloads from init + lines events, in order. */
    @SuppressWarnings("unchecked")
    public List<String> allLines() {
        List<String> out = new ArrayList<>();
        synchronized (events) {
            for (Event e : events) {
                if ("init".equals(e.name) || "lines".equals(e.name)) {
                    out.addAll((List<String>) e.data);
                }
            }
        }
        return out;
    }

    public List<String> statusStates() {
        List<String> out = new ArrayList<>();
        synchronized (events) {
            for (Event e : events) {
                if ("status".equals(e.name)) {
                    out.add(String.valueOf(((java.util.Map<?, ?>) e.data).get("state")));
                }
            }
        }
        return out;
    }

    public long droppedTotal() {
        long n = 0;
        synchronized (events) {
            for (Event e : events) {
                if ("dropped".equals(e.name)) {
                    n += (Long) e.data;
                }
            }
        }
        return n;
    }

    public static boolean await(BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < end) {
            if (cond.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return cond.getAsBoolean();
    }
}
