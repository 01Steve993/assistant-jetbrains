package billing;

import java.util.List;

public final class Journal {
    public record Posting(String id, String currency, String state, long cents) {}

    public static long netPosted(List<Posting> history, String currency) {
        return history.stream()
                .filter(p -> p.currency().equals(currency))
                .mapToLong(Posting::cents).sum();
    }
}
