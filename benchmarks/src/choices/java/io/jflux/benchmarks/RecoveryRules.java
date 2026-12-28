package io.jflux.benchmarks;

import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import vendor.Recovery;

@Patch(Recovery.class)
final class RecoveryRules {
    static int total(long base, boolean flag, int a, int b, int divisor) {
        try {
            return match((flag ? a : b) / divisor);
        } catch (ArithmeticException error) {
            return -1;
        }
    }
}
