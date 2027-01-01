package billing;

import java.time.LocalDate;

public final class CalendarPlan {
    public static LocalDate nextBill(LocalDate current, int anchorDay) {
        return current.plusMonths(1);
    }
}
