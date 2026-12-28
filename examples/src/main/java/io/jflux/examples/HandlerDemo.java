package io.jflux.examples;

import vendor.Handlers;

public final class HandlerDemo {
    public static void main(String[] args) {
        int[] audit = {0};
        int parsed = Handlers.parse(20, "4", audit);
        int recovered = Handlers.parse(20, "bad", audit);
        if (parsed != 30 || recovered != 6 || audit[0] != 2) {
            throw new AssertionError("Invalid return value or cleanup count");
        }
        try {
            Handlers.divide(15, 0, audit);
            throw new AssertionError("Division by zero must propagate");
        } catch (ArithmeticException expected) {
            if (audit[0] != 3) throw new AssertionError("Expected exceptional cleanup");
        }
        if (!"inner".equals(Handlers.text(null, " inner ")) || !"outer".equals(Handlers.text(null, null))) {
            throw new AssertionError("Incorrect catch priority");
        }
        System.out.printf("parsed = %d, recovered = %d, cleanups = %d%n", parsed, recovered, audit[0]);
    }
}
