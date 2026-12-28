package client;

import vendor.Limits;

public final class Route {
    public static int limit() { return Limits.MAX; }
    public static int limit(int fallback) { return fallback; }
    public static int other() { return Limits.OTHER; }
    public static int choose(boolean useLimit) { return useLimit ? Limits.MAX : 7; }
    public static String unit() { return Limits.UNIT; }
}
