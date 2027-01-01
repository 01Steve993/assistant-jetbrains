package queue;

import events.EventKey;

public final class Consumer {
    public static String consume(String tenant, String event) {
        return EventKey.keyOf(event);
    }
}
