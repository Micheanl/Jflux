package vendor;

public final class Combat {
    private final int bias;
    public int calls;

    public Combat(int bias) {
        this.bias = bias;
    }

    public int baseDamage(int power) {
        calls++;
        return power ^ (power >>> 16) ^ bias;
    }

    public int attack(int power) {
        return (baseDamage(power) + 5) * 2 - 3;
    }

    public int defend(int power) {
        int scaled = (baseDamage(power) + 3) * 2;
        return (scaled ^ 0x5a5a) - 2;
    }

    public int reward(int score) {
        if (score >= 15) {
            return score + 1;
        }
        return score - 1;
    }

    public int preview(int power) {
        return baseDamage(power);
    }

    public long attack(long power) {
        return power - 3;
    }

    public int combo(int power) {
        return reward(defend(attack(power)));
    }
}
