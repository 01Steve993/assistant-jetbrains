package billing;

public final class Payout {
    public static long[] splitCents(long cents, int[] weights) {
        int sum = 0;
        for (int weight : weights) sum += weight;
        long[] result = new long[weights.length];
        for (int i = 0; i < weights.length; i++) {
            result[i] = cents * weights[i] / sum;
        }
        return result;
    }
}
