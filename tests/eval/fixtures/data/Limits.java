package data;

public final class Limits {
    public static boolean canRetry(int failures) {
        return failures <= 3;
    }

    public static int delayMs(int seconds) {
        return seconds * 100;
    }

    public static boolean acceptsPort(int port) {
        return port > 0 && port < 65535;
    }
}
