package io.jflux.examples;

import vendor.Joins;

public final class JoinDemo {
    public static void main(String[] args) {
        int[] counts = {0, 2};
        int[] audit = {0, 0, 0};
        int absolute = Joins.abs(true, -4, 7);
        long scaled = Joins.scale(false, 5L, 7L);
        String name = Joins.pick(false, true, null, " JFlux ", null);
        int selected = Joins.next(false, counts);
        long recovered = Joins.parse(true, "bad", "10", 50L, 2.0, audit);
        if (absolute != 5 || scaled != 17 || !"JFlux".equals(name)
                || selected != 13 || counts[0] != 0 || counts[1] != 3
                || recovered != 48 || audit[0] != 1 || audit[1] != 1 || audit[2] != 1) {
            throw new AssertionError("Incorrect join or stack recovery");
        }
        System.out.printf("abs = %d, scaled = %d, label = %s, recovered = %d%n", absolute, scaled, name, recovered);
    }
}
