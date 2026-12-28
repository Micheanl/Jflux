package io.jflux.examples;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import vendor.Handlers;

@Patch(Handlers.class)
final class HandlerPatch {
    static int parse(int base, String text, int[] audit) {
        try {
            return match(Integer.parseInt(text)) + 1;
        } catch (NumberFormatException error) {
            return -7;
        } finally {
            audit[0]++;
        }
    }

    static long divide(long left, long right, int[] audit) {
        try {
            return local(left / right) + 1L;
        } finally {
            audit[0]++;
        }
    }

    static String text(String value, String fallback) {
        try {
            return match(value.trim());
        } catch (NullPointerException error) {
            return fallback.trim();
        }
    }
}
