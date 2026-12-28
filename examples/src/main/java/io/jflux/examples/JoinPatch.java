package io.jflux.examples;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import vendor.Joins;

@Patch(Joins.class)
final class JoinPatch {
    static int abs(boolean left, int a, int b) {
        return match(Math.abs(left ? a : b)) + 1;
    }

    static long scale(boolean left, long a, long b) {
        return match(left ? a : b) * 2L;
    }

    static String pick(boolean first, boolean second, String a, String b, String c) {
        return local(first ? a : second ? b : c).trim();
    }

    static int next(boolean left, int[] counts) {
        return match(left ? Joins.take(counts, 0) : Joins.take(counts, 1)) + 10;
    }

    static int buffer(boolean left, String a, String b) {
        try {
            return match(Integer.parseInt(left ? a : b));
        } catch (NumberFormatException error) {
            return 8;
        }
    }

    static int parse(boolean left, String a, String b, long base, double rate, int[] audit) {
        try {
            return match(Integer.parseInt(left ? a : b));
        } catch (NumberFormatException error) {
            return -1;
        } finally {
            audit[1]++;
        }
    }
}
