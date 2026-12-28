package vendor;

class EdgeBase {
    public int parentCalls;
    public int fieldCalls;

    EdgeBase() {
        parentCalls++;
    }
}

public final class Edges extends EdgeBase {
    public final int sequence = ++fieldCalls;
    public final int value;
    public int offset;

    public Edges(int raw) {
        value = Math.abs(raw);
    }

    public Edges(int raw, int offset) {
        this(raw);
        this.offset = Math.abs(offset);
    }

    public static int sum(int n) {
        int total = 0;
        for (int i = 0; i < n; i++) total += i;
        return total;
    }

    public static int choose(boolean flag, int a, int b) {
        return Math.abs(flag ? a : b);
    }

    public static long choose(boolean flag, long a, long b) {
        return Math.abs(flag ? a : b);
    }

    public static long shared(long base, boolean flag, String a, String b, int[] audit) {
        return base + Integer.parseInt(flag ? a : b) * 2;
    }
}
