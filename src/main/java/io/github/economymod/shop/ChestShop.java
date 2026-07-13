package io.github.economymod.shop;

import java.util.UUID;

/** A single chest shop, persisted to shops.json. */
public class ChestShop {
    public UUID owner;
    public String ownerName;
    public String world;   // dimension registry key, e.g. minecraft:overworld
    public int x, y, z;
    public String itemSnbt; // serialized sample item
    public String itemId;   // registry id fallback (e.g. "minecraft:diamond")
    public int amount;      // items per transaction
    public double price;    // legacy/compat price (mapped into buyPrice/sellPrice on create)
    public String type;     // "buy" (shop buys from players) or "sell" (shop sells to players)
    public double buyPrice;   // price at which a player BUYS `amount` from the shop (owner supplies stock); 0 = disabled
    public double sellPrice;  // price at which a player SELLS `amount` to the shop (owner pays out); 0 = disabled
    public int limit;       // remaining transactions; -1 = unlimited

    public ChestShop() {
    }
}
