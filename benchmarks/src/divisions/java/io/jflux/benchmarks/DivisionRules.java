package io.jflux.benchmarks;

import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import vendor.Division;

@Patch(Division.class)
final class DivisionRules {
    static int quotient(int a, int b, int[] audit) {
        try {
            return match(a / b);
        } catch (ArithmeticException error) {
            return -1;
        } finally {
            audit[0]++;
        }
    }
}
