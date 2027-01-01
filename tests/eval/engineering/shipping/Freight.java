package shipping;

public final class Freight {
    public static int postage(int subtotal) {
        return subtotal > 5000 ? 0 : 500;
    }
}
