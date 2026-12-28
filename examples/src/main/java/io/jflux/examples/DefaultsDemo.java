package io.jflux.examples;

import vendor.Defaults;

public final class DefaultsDemo {
    public static void main(String[] args) {
        Defaults value = new Defaults();
        if (Defaults.limit != 10 || Defaults.capacity != 10 || Defaults.otherLimit != 7
                || !"JFlux".equals(value.label) || !"Defaults".equals(value.title)
                || !"  JFlux  ".equals(value.raw) || Defaults.blockCalls != 1 || Defaults.reads != 1) {
            throw new AssertionError("Unexpected static block or field initializer");
        }
        System.out.printf("limit = %d, capacity = %d, label = %s%n", Defaults.limit, Defaults.capacity, value.label);
    }
}
