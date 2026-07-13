package io.github.economymod.economy;

/** Persisted per-player economy account. Public fields so Gson can (de)serialize directly. */
public class Account {
    public double balance;
    public String name;
    public long lastDailyReward; // epoch millis of last daily-reward claim (0 = never)

    public Account() {
        this.balance = 0.0;
        this.name = "?";
        this.lastDailyReward = 0;
    }

    public Account(double balance, String name) {
        this.balance = balance;
        this.name = name;
        this.lastDailyReward = 0;
    }
}
