package io.github.economymod.market;

import java.util.List;

/** Serializable snapshot of global-market status, sent server -> client for the UI HUD. */
public class MarketHudData {
    public int listingCount;
    public double totalValue;
    public List<TopEntry> top;

    public MarketHudData() {
    }

    public MarketHudData(int listingCount, double totalValue, List<TopEntry> top) {
        this.listingCount = listingCount;
        this.totalValue = totalValue;
        this.top = top;
    }

    public static class TopEntry {
        public String itemName;
        public int amount;
        public double price;

        public TopEntry() {
        }

        public TopEntry(String itemName, int amount, double price) {
            this.itemName = itemName;
            this.amount = amount;
            this.price = price;
        }
    }
}
