package io.jflux.benchmarks;

import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import vendor.Quote;

@Patch(Quote.class)
final class Pricing {
    static double total(long units, double price, double adjustment) {
        return match(units * price) + adjustment;
    }

    static String label(String text, int end) {
        return match(text).trim();
    }
}
