package io.jflux.api;

public final class Edit {
    private Edit() {}

    public static int match(int expression) {
        throw marker();
    }

    public static int local(int initializer) {
        throw marker();
    }

    public static void when(boolean before, boolean after) {
        throw marker();
    }

    private static UnsupportedOperationException marker() {
        return new UnsupportedOperationException("Edit markers are only valid in compiled patch templates");
    }
}
