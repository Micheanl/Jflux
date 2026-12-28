package io.jflux.examples;

import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import vendor.Edges;

@Patch(Edges.class)
final class EdgePatch {
    @Rule("<init>")
    int init(int raw) {
        return match(Math.abs(raw)) + 3;
    }

    static int sum(int n) {
        int total = 0;
        for (int i = 0; i < n; i++) total += i;
        return match(total) * 2;
    }

    @Rule(incoming = true)
    static int choose(boolean flag, int a, int b) {
        return match(Math.abs(b)) + 1;
    }

    @Rule(incoming = true)
    static int shared(long base, boolean flag, String a, String b, int[] audit) {
        try {
            return match(Integer.parseInt(b)) + 1;
        } catch (NumberFormatException failure) {
            return -1;
        } finally {
            audit[0]++;
        }
    }
}
