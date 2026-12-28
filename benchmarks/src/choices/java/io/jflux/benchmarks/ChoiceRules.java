package io.jflux.benchmarks;

import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import vendor.Choice;

@Patch(Choice.class)
final class ChoiceRules {
    static int price(int base, boolean flag, int a, int b, int factor) {
        return match(Math.abs(flag ? a : b)) + 3;
    }
}
