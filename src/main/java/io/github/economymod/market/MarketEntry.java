package io.github.economymod.market;

import java.util.UUID;

/** A global-market listing, persisted to market.json. */
public class MarketEntry {
    public String id;
    public UUID seller;
    public String sellerName;
    public String itemSnbt;
    public String itemId;   // registry id (e.g. "minecraft:diamond") — fallback if SNBT fails to parse
    public String itemName; // cached display name for the HUD / placeholders
    public int amount;
    public double price;
    public long createTime; // epoch millis, for expiry

    public MarketEntry() {
    }
}
