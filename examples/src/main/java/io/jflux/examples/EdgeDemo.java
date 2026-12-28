package io.jflux.examples;

import vendor.Edges;

public final class EdgeDemo {
    public static void main(String[] args) {
        Edges object = new Edges(-7, -4);
        int left = Edges.choose(true, -5, 8);
        int right = Edges.choose(false, -5, 8);
        int sum = Edges.sum(5);
        if (object.value != 10 || object.offset != 4 || object.parentCalls != 1 || object.fieldCalls != 1
                || left != 6 || right != 9 || sum != 20) {
            throw new AssertionError("Incorrect constructor, shared expression or loop result");
        }
        System.out.printf("value = %d, left = %d, right = %d, sum = %d%n", object.value, left, right, sum);
    }
}
