package stock;

public final class Allocation {
    public static int sellable(int onHand, int held) {
        return onHand - held;
    }
}
