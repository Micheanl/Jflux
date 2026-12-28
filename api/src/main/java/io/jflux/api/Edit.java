package io.jflux.api;

public final class Edit {
    private Edit() {}

    public static boolean match(boolean expression) { throw marker(); }
    public static byte match(byte expression) { throw marker(); }
    public static short match(short expression) { throw marker(); }
    public static char match(char expression) { throw marker(); }
    public static int match(int expression) { throw marker(); }
    public static long match(long expression) { throw marker(); }
    public static float match(float expression) { throw marker(); }
    public static double match(double expression) { throw marker(); }
    public static <T> T match(T expression) { throw marker(); }

    public static boolean local(boolean initializer) { throw marker(); }
    public static byte local(byte initializer) { throw marker(); }
    public static short local(short initializer) { throw marker(); }
    public static char local(char initializer) { throw marker(); }
    public static int local(int initializer) { throw marker(); }
    public static long local(long initializer) { throw marker(); }
    public static float local(float initializer) { throw marker(); }
    public static double local(double initializer) { throw marker(); }
    public static <T> T local(T initializer) { throw marker(); }

    public static int index() { throw marker(); }

    public static void when(boolean before, boolean after) { throw marker(); }

    private static UnsupportedOperationException marker() {
        return new UnsupportedOperationException("Edit markers are only valid in compiled patch templates");
    }
}
