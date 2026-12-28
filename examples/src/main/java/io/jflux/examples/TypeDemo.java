package io.jflux.examples;

import vendor.Types;

public final class TypeDemo {
    public static void main(String[] args) {
        var pricing = new Types();
        double total = pricing.total(3L, 4.0, 0.5, 2);
        String label = Types.label(" JFlux ", "!");
        long adjusted = Types.adjust(2L, 3L, 4L);
        if (total != 8.0 || pricing.calls != 1 || !label.equals("JFlux!") || adjusted != 20L
                || Types.accepts(5, 5) || Types.adjust(true)) {
            throw new AssertionError("Typed patch did not apply correctly");
        }
        System.out.println("total = " + total + ", label = " + label + ", adjusted = " + adjusted);
    }
}
