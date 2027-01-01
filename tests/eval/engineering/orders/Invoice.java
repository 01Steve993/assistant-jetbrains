package orders;

import shipping.Freight;

public final class Invoice {
    public static int delivery(int net, String zone) {
        return Freight.postage(net);
    }
}
