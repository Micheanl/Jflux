package io.jflux.benchmarks;

import static io.jflux.api.Edit.match;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import vendor.Ticket;

@Patch(Ticket.class)
final class TicketRules {
    @Rule("<init>")
    int init(int raw) {
        return match(Math.abs(raw)) + 3;
    }

    @Rule(incoming = true)
    static int choose(boolean left, int a, int b) {
        return match(Math.abs(b)) + 3;
    }

    static int sum(int count) {
        int total = 0;
        for (int i = 0; i < count; i++) total += i;
        return match(total) + 3;
    }
}
