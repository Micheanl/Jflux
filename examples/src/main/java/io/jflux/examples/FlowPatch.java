package io.jflux.examples;

import static io.jflux.api.Edit.index;
import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import vendor.Flow;

@Patch(Flow.class)
final class FlowPatch {
    static void sum(int rounds, int cap) {
        when(index() < rounds, index() < rounds && index() < cap);
    }

    @Rule(value = "charge", all = true)
    int adjustCharge(int quantity, int fee) {
        return match(Math.abs(fee)) + 1;
    }

    static int score(Flow self, int rounds, int price, int fee, boolean open, boolean bypass) {
        when((open && self.eligible(rounds)) || bypass,
                !bypass && (open || self.eligible(rounds)));
        return match(Math.abs(price)) + 2;
    }

    @Rule("score")
    int adjustFee(int rounds, int price, int fee, boolean open, boolean bypass) {
        return match(Math.max(fee, 0)) * 2;
    }

    int guarded(int value, int divisor) {
        return match(Math.abs(value)) / divisor;
    }

    @Rule("guarded")
    int fallback(int value, int divisor) {
        return match(Math.min(value, 0)) + 1;
    }

    int unchecked(int value, int divisor) {
        return match(Math.abs(value)) / divisor;
    }
}
