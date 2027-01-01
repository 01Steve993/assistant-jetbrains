package stock;

import java.util.Map;

public final class Inventory {
    public static boolean reserveBatch(Map<String, Integer> stock, String[] skus, int[] quantities) {
        for (int i = 0; i < skus.length; i++) {
            int left = stock.getOrDefault(skus[i], 0) - quantities[i];
            if (left < 0) return false;
            stock.put(skus[i], left);
        }
        return true;
    }
}
