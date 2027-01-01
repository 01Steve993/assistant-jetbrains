package queue;

public final class Backoff {
    public static long delayMillis(long base, int attempt, long ceiling) {
        return Math.min(ceiling, base * (1L << attempt));
    }
}
