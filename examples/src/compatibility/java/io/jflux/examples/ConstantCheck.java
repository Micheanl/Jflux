package io.jflux.examples;

import client.Route;
import vendor.Folded;
import vendor.Limits;

public final class ConstantCheck {
    public static void main(String[] args) throws ReflectiveOperationException {
        boolean changed = args[0].equals("patched");
        int expected = changed ? 12 : 7;
        String unit = changed ? "mi" : "km";
        if (Limits.class.getField("MAX").getInt(null) != expected
                || !Limits.class.getField("UNIT").get(null).equals(unit)
                || Limits.current() != expected || Route.limit() != expected || Route.choose(true) != expected
                || !Route.unit().equals(unit) || Route.other() != 7 || Route.choose(false) != 7) {
            throw new AssertionError("Owner, caller or unrelated literal mismatch");
        }
        if (args[1].equals("source")) {
            if (Folded.class.getField("DOUBLE").getInt(null) != 2 * expected
                    || Folded.doubled() != 2 * expected || !Folded.title().equals("Limit " + expected + unit)) {
                throw new AssertionError("Stale folded value");
            }
            for (int n = -128; n <= 128; n++) {
                if (Route.limit(n) != n || Folded.matches(n) != (n == expected)) {
                    throw new AssertionError("Wrong overload or switch result for " + n);
                }
            }
        }
        System.out.println("PASS " + args[1] + " " + args[0] + " " + expected + unit);
    }
}
