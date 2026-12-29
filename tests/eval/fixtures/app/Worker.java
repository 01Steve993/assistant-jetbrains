package app;

import data.Limits;

final class Worker {
    int waitTime(int failures, int seconds) {
        return Limits.canRetry(failures) ? Limits.delayMs(seconds) : -1;
    }

    boolean valid(int port) {
        return Limits.acceptsPort(port);
    }
}
