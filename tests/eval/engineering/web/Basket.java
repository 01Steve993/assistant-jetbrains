package web;

import shipping.Freight;

public final class Basket {
    public static int payable(int goods, int coupon, boolean remote) {
        int net = Math.max(0, goods - coupon);
        return net + Freight.postage(goods);
    }
}
