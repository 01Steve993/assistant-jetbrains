package web;

import events.EventKey;

public final class Ingress {
    public static String accept(String org, String externalId) {
        return EventKey.keyOf(externalId);
    }
}
