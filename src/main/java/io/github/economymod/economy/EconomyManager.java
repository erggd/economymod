package io.github.economymod.economy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import io.github.economymod.EconomyMod;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe economy store. Balances persist to <gameDir>/economymod/balances.json.
 * All mutation methods are synchronized to keep transfers atomic.
 */
public class EconomyManager {
    public static final EconomyManager INSTANCE = new EconomyManager();

    private final Map<UUID, Account> accounts = new ConcurrentHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Path file;

    public void init() {
        Path dir = FabricLoader.getInstance().getGameDir().resolve("economymod");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        file = dir.resolve("balances.json");
        load();
    }

    public synchronized void load() {
        accounts.clear();
        if (!Files.exists(file)) return;
        try {
            String json = Files.readString(file);
            Map<String, Account> map = gson.fromJson(json, new TypeToken<Map<String, Account>>() {
            }.getType());
            if (map != null) {
                for (Map.Entry<String, Account> e : map.entrySet()) {
                    try {
                        accounts.put(UUID.fromString(e.getKey()), e.getValue());
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to load balances: {}", e.getMessage());
        }
    }

    public synchronized void save() {
        try {
            Map<String, Account> map = new LinkedHashMap<>();
            for (Map.Entry<UUID, Account> e : accounts.entrySet()) {
                map.put(e.getKey().toString(), e.getValue());
            }
            Files.writeString(file, gson.toJson(map));
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to save balances: {}", e.getMessage());
        }
    }

    /** Create the account with the starting balance if it does not exist yet. */
    public synchronized void ensure(UUID uuid, String name) {
        accounts.computeIfAbsent(uuid, k -> new Account(EconomyMod.config.startingBalance, name));
    }

    public double getBalance(UUID uuid) {
        Account a = accounts.get(uuid);
        return a == null ? 0.0 : a.balance;
    }

    public String getName(UUID uuid) {
        Account a = accounts.get(uuid);
        return a == null ? "?" : a.name;
    }

    /** Direct (non-copy) access to the account for reading/updating extra fields. */
    public Account getAccount(UUID uuid) {
        return accounts.computeIfAbsent(uuid, k -> new Account(0, "?"));
    }

    public synchronized boolean has(UUID uuid, double amount) {
        return getBalance(uuid) >= amount;
    }

    public synchronized boolean withdraw(UUID uuid, double amount) {
        if (amount < 0) return false;
        Account a = accounts.get(uuid);
        if (a == null || a.balance < amount) return false;
        a.balance = round(a.balance - amount);
        return true;
    }

    public synchronized boolean deposit(UUID uuid, double amount) {
        if (amount < 0) return false;
        Account a = accounts.computeIfAbsent(uuid, k -> new Account(0, "?")); // offline seller
        a.balance = round(a.balance + amount);
        return true;
    }

    public synchronized void set(UUID uuid, double amount, String name) {
        Account a = accounts.computeIfAbsent(uuid, k -> new Account(0, name));
        a.balance = round(amount);
        if (name != null) a.name = name;
    }

    public synchronized boolean transfer(UUID from, UUID to, double amount) {
        if (amount <= 0) return false;
        if (!withdraw(from, amount)) return false;
        deposit(to, amount);
        return true;
    }

    public synchronized void reset(UUID uuid, String name) {
        set(uuid, EconomyMod.config.startingBalance, name);
    }

    public synchronized List<Map.Entry<UUID, Account>> getTop(int n) {
        List<Map.Entry<UUID, Account>> list = new ArrayList<>(accounts.entrySet());
        list.sort((a, b) -> Double.compare(b.getValue().balance, a.getValue().balance));
        return list.subList(0, Math.min(n, list.size()));
    }

    public String format(double value) {
        return String.format(Locale.US, "%." + EconomyMod.config.decimals() + "f", value);
    }

    private double round(double v) {
        int d = (int) Math.pow(10, EconomyMod.config.decimals());
        return Math.round(v * d) / (double) d;
    }
}
