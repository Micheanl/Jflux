package vendor;

public final class Ticket {
    public final int value;

    public Ticket(int raw) {
        this.value = Math.abs(raw) + 3;
    }

    public static int choose(boolean left, int a, int b) {
        return Math.abs(left ? a : b) + 3;
    }

    public static int sum(int count) {
        int total = 0;
        for (int i = 0; i < count; i++) total += i;
        return total + 3;
    }
}
