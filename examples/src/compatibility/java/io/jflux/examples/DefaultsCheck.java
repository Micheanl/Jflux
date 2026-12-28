package io.jflux.examples;

import vendor.Defaults;

public final class DefaultsCheck {
    private final boolean patched;
    private int instances;

    private DefaultsCheck(boolean patched) {
        this.patched = patched;
    }

    private void check(Defaults value, long id) {
        String label = patched ? "JFlux" : "  JFlux  ";
        String title = patched ? "Defaults" : "  Defaults  ";
        if (!label.equals(value.label) || !title.equals(value.title) || value.initialLength != label.length()
                || !"  JFlux  ".equals(value.raw) || value.id != id) {
            throw new AssertionError("Unexpected field initialization for " + id);
        }
        instances++;
        if (Defaults.reads != instances || value.sequence != instances || Defaults.blockCalls != 1) {
            throw new AssertionError("Incorrect initialization order or count");
        }
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        DefaultsCheck test = new DefaultsCheck("patched".equals(args[0]));
        int expected = test.patched ? 10 : 7;
        if (Defaults.limit != expected || Defaults.capacity != expected || Defaults.otherLimit != 7
                || Defaults.blockCalls != 1 || Defaults.reads != 0
                || Defaults.class.getField("VERSION").getInt(null) != 1) {
            throw new AssertionError("Unexpected static initialization");
        }
        test.check(new Defaults(), -1);
        for (int id : new int[]{Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE}) {
            test.check(new Defaults(id), id);
        }
        for (long id : new long[]{Long.MIN_VALUE, -1, 0, 1, Long.MAX_VALUE}) {
            test.check(new Defaults(id), id);
        }
        System.out.println("PASS " + args[0] + " static initialization and " + test.instances + " instances");
    }
}
