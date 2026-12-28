package io.jflux.examples;

import vendor.Combat;

public final class Demo {
    public static void main(String[] args) {
        Combat player = new Combat(0);
        int attack = player.attack(10);
        int defend = player.defend(10);
        int reward = player.reward(12);
        if (attack != 27 || defend != ((26 ^ 0x5a5a) - 2) || reward != 11 || player.calls != 2) {
            throw new AssertionError("Patch did not apply correctly");
        }
        if (player.preview(10) != 10 || player.attack(10L) != 7 || player.calls != 3) {
            throw new AssertionError("Unrelated call site or overload changed");
        }
        System.out.printf("attack(10) = %d, defend(10) = %d, reward(12) = %d%n", attack, defend, reward);
    }
}
