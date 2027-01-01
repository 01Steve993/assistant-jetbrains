package orders;

import stock.Allocation;

public final class Cart {
    public static boolean fits(int requested, int available, int locked, int safety) {
        return requested <= Allocation.sellable(available, locked);
    }
}
