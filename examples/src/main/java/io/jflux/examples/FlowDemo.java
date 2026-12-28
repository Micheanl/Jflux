package io.jflux.examples;

import vendor.Flow;

public final class FlowDemo {
    public static void main(String[] args) {
        Flow flow = new Flow();
        int score = flow.score(8, -3, 4, false, false);
        int fallback = flow.guarded(-8, 0);
        if (score != 83 || flow.checks != 1 || fallback != -7 || flow.finished != 1) {
            throw new AssertionError("Unexpected control flow");
        }
        try {
            flow.unchecked(8, 0);
            throw new AssertionError("Expected division by zero");
        } catch (ArithmeticException expected) {
            if (flow.finished != 2) throw new AssertionError("Expected both finally blocks");
        }
        System.out.printf("score = %d, fallback = %d, finished = %d%n", score, fallback, flow.finished);
        int sum = Flow.sum(8, 3);
        if (sum != 6 || flow.charge(5, -3) != 24 || flow.charged != 4) {
            throw new AssertionError("Unexpected limit or charge");
        }
        try {
            flow.charge(0, -3);
            throw new AssertionError("Expected division by zero");
        } catch (ArithmeticException expected) {
            if (flow.charged != 8) throw new AssertionError("Missed exceptional cleanup");
        }
        System.out.printf("sum = %d, charged = %d%n", sum, flow.charged);
    }
}
