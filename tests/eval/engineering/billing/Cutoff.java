package billing;

import java.time.*;

public final class Cutoff {
    public static LocalDate ledgerDay(Instant instant) {
        return instant.atZone(ZoneOffset.UTC).toLocalDate();
    }
}
