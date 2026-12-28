package vendor;

public final class Folded {
    public static final int DOUBLE = Limits.MAX * 2;
    public static int doubled() { return DOUBLE; }
    public static String title() { return "Limit " + Limits.MAX + Limits.UNIT; }

    public static boolean matches(int distance) {
        switch (distance) {
            case Limits.MAX: return true;
            default: return false;
        }
    }
}
