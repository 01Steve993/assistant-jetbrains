package web;

import billing.Cutoff;
import java.time.*;

public final class Receipt {
    public static String day(String isoInstant, String zoneId) {
        return Cutoff.ledgerDay(Instant.parse(isoInstant)).toString();
    }
}
