package events;

public final class EventKey {
    public static String keyOf(String event) {
        return event.trim().toLowerCase();
    }
}
