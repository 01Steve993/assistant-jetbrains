package ops;

import stock.Allocation;

public final class StockFeed {
    public static int publish(int stock, int reserved, int buffer) {
        return Allocation.sellable(stock, reserved);
    }
}
