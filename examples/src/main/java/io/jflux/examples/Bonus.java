package io.jflux.examples;

import static io.jflux.api.Edit.*;
import io.jflux.api.Patch;
import vendor.Combat;

@Patch(Combat.class)
final class Bonus {
    static int attack(Combat self, int x) {
        return (match(self.baseDamage(x)) + 5) * 2;
    }

    static int defend(Combat self, int x) {
        return local(self.baseDamage(x) + 3) * 2;
    }

    void reward(int x) {
        when(x >= 10, x >= 15);
    }
}
