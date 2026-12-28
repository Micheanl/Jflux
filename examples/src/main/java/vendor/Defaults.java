package vendor;

public final class Defaults {
    public static final int VERSION = 1;
    public static final int limit = Math.abs(-7);
    public static final int otherLimit = Math.abs(-7);
    public static final int capacity;
    public static int blockCalls;
    public static int reads;

    static {
        blockCalls++;
        if (limit > 8) capacity = limit * 2;
        else capacity = limit;
    }

    public String label = "  JFlux  ";
    public String raw = "  JFlux  ";
    public final int initialLength = label.length();
    public final String title = readLabel();
    public final int sequence = reads;
    public final long id;

    public Defaults() {
        this(-1);
    }

    public Defaults(int id) {
        this.id = id;
    }

    public Defaults(long id) {
        this.id = id;
    }

    public static String readLabel() {
        reads++;
        return "  Defaults  ";
    }
}
