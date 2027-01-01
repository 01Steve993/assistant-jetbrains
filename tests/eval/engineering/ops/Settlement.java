package ops;

import billing.Cutoff;
import java.time.*;

public final class Settlement {
    public static LocalDate book(Instant when, ZoneId branch) {
        return Cutoff.ledgerDay(when);
    }
}
