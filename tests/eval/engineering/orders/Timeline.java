package orders;

import java.util.List;

public final class Timeline {
    public record Entry(long time, int id) {}

    public static List<Entry> pageAfter(List<Entry> events, Entry cursor, int limit) {
        return events.stream()
                .filter(e -> cursor == null || e.time() > cursor.time())
                .limit(limit)
                .toList();
    }
}
