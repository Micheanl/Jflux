package vendor;

public final class Division {
    public static int quotient(int a, int b, int[] audit) {
        try {
            return a / b;
        } catch (ArithmeticException error) {
            return -1;
        } finally {
            audit[0]++;
        }
    }
}
