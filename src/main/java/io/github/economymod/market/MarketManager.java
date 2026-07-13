package io.github.economymod.market;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import io.github.economymod.EconomyMod;
import io.github.economymod.economy.EconomyManager;
import io.github.economymod.util.ItemSerializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-wide global market. Players list an item from their hand, others buy it.
 * The seller is paid even if offline (their balance account is created on payout).
 */
public class MarketManager {
    public static final MarketManager INSTANCE = new MarketManager();

    private final Map<String, MarketEntry> entries = new ConcurrentHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Path file;

    public void init() {
        Path dir = FabricLoader.getInstance().getGameDir().resolve("economymod");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        file = dir.resolve("market.json");
        load();
        cleanupExpired();
        save();
    }

    public void load() {
        entries.clear();
        if (!Files.exists(file)) return;
        try {
            String json = Files.readString(file);
            Map<String, MarketEntry> map = gson.fromJson(json, new TypeToken<Map<String, MarketEntry>>() {
            }.getType());
            if (map != null) entries.putAll(map);
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to load market: {}", e.getMessage());
        }
    }

    public synchronized void save() {
        try {
            Files.writeString(file, gson.toJson(entries));
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to save market: {}", e.getMessage());
        }
    }

    /** List the player's held item. Consumes the item from hand. Returns the new listing id. */
    public String list(ServerPlayerEntity seller, ItemStack item, double price) {
        cleanupExpired();
        // Per-player listing limit (fused from 网站AI mod).
        long owned = entries.values().stream().filter(e -> e.seller.equals(seller.getUuid())).count();
        if (owned >= EconomyMod.config.maxListingsPerPlayer) {
            seller.sendMessage(Text.literal("§c你已达到最大上架数量限制 (" +
                    EconomyMod.config.maxListingsPerPlayer + ")。"));
            return null;
        }
        // Listing fee (fused from 网站AI mod).
        if (EconomyMod.config.marketListingFee > 0) {
            if (!EconomyManager.INSTANCE.withdraw(seller.getUuid(), EconomyMod.config.marketListingFee)) {
                seller.sendMessage(Text.literal("§c上架费不足! 需要 " +
                        EconomyMod.config.currencySymbol +
                        EconomyManager.INSTANCE.format(EconomyMod.config.marketListingFee)));
                return null;
            }
        }
        MarketEntry e = new MarketEntry();
        e.id = UUID.randomUUID().toString().substring(0, 8);
        e.seller = seller.getUuid();
        e.sellerName = seller.getName().getString();
        e.itemSnbt = ItemSerializer.serialize(item, seller.getServer().getRegistryManager());
        e.itemId = Registries.ITEM.getId(item.getItem()).toString();
        e.itemName = item.getName().getString();
        e.amount = item.getCount();
        e.price = price;
        e.createTime = System.currentTimeMillis();
        entries.put(e.id, e);
        save();
        if (EconomyMod.config.marketListingFee > 0) {
            seller.sendMessage(Text.literal("§7(已扣除上架费 " +
                    EconomyMod.config.currencySymbol +
                    EconomyManager.INSTANCE.format(EconomyMod.config.marketListingFee) + ")"));
        }
        return e.id;
    }

    public MarketEntry get(String id) {
        return entries.get(id);
    }

    public Collection<MarketEntry> all() {
        return entries.values();
    }

    // ── Paged / filtered / sorted views (used by the market GUI) ──

    /** Apply the search filter (item name, item id, or seller name). */
    private List<MarketEntry> filter(String search) {
        cleanupExpired();
        List<MarketEntry> list = new ArrayList<>(entries.values());
        if (search != null && !search.trim().isEmpty()) {
            String s = search.trim().toLowerCase(java.util.Locale.ROOT);
            list.removeIf(e -> {
                if (e.itemName != null && e.itemName.toLowerCase(java.util.Locale.ROOT).contains(s)) return false;
                if (e.itemId != null && e.itemId.toLowerCase(java.util.Locale.ROOT).contains(s)) return false;
                if (e.sellerName != null && e.sellerName.toLowerCase(java.util.Locale.ROOT).contains(s)) return false;
                return true;
            });
        }
        return list;
    }

    private Comparator<MarketEntry> comparatorFor(String sort) {
        switch (sort == null ? "" : sort) {
            case "price_asc":  return Comparator.comparingDouble((MarketEntry e) -> e.price);
            case "price_desc": return (a, b) -> Double.compare(b.price, a.price);
            case "name":       return Comparator.comparing(
                    (MarketEntry e) -> e.itemName == null ? "" : e.itemName, String.CASE_INSENSITIVE_ORDER);
            case "quantity":   return (a, b) -> Integer.compare(b.amount, a.amount);
            case "time":
            default:           return Comparator.comparingLong((MarketEntry e) -> e.createTime).reversed();
        }
    }

    /** Total number of pages for the given search term at the given page size. */
    public int getTotalPages(String search, int pageSize) {
        int total = filter(search).size();
        return Math.max(1, (int) Math.ceil(total / (double) Math.max(1, pageSize)));
    }

    /** One page of filtered + sorted listings. Page is 1-based and auto-clamped. */
    public List<MarketEntry> getFilteredListings(String search, String sort, int page, int pageSize) {
        List<MarketEntry> list = new ArrayList<>(filter(search));
        list.sort(comparatorFor(sort));
        int from = Math.max(0, (page - 1) * pageSize);
        int to = Math.min(from + pageSize, list.size());
        if (from > to) from = to;
        return new ArrayList<>(list.subList(from, to));
    }

    /**
     * Reconstruct the listed item. Tries the SNBT first; if that fails to parse
     * (e.g. stale data written by an older build), falls back to the raw item id
     * so the player never receives "air".
     */
    public static ItemStack resolve(MarketEntry e, net.minecraft.registry.RegistryWrapper.WrapperLookup lookup) {
        ItemStack s = ItemSerializer.deserialize(e.itemSnbt, lookup);
        if (s.isEmpty() && e.itemId != null && !e.itemId.isEmpty()) {
            s = new ItemStack(Registries.ITEM.get(Identifier.of(e.itemId)));
        }
        return s;
    }

    public boolean buy(ServerPlayerEntity buyer, String id) {
        MarketEntry e = entries.get(id);
        if (e == null) {
            buyer.sendMessage(Text.literal("§c订单不存在。"));
            return false;
        }
        ItemStack item = resolve(e, buyer.getServer().getRegistryManager());
        item.setCount(e.amount);
        if (!EconomyManager.INSTANCE.withdraw(buyer.getUuid(), e.price)) {
            buyer.sendMessage(Text.literal("§c余额不足。"));
            return false;
        }
        if (!buyer.getInventory().insertStack(item)) {
            // Refund and return the (partially) unstored item to the player.
            EconomyManager.INSTANCE.deposit(buyer.getUuid(), e.price);
            buyer.getInventory().offerOrDrop(item);
            buyer.sendMessage(Text.literal("§c背包空间不足，已取消。"));
            return false;
        }
        EconomyManager.INSTANCE.deposit(e.seller, e.price); // offline-safe payout
        entries.remove(id);
        save();
        buyer.sendMessage(Text.literal("§a购买成功: " + e.amount + " x " + item.getName().getString() +
                " 花费 " + EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(e.price)));
        // Notify the seller if online (fused from 网站AI mod).
        ServerPlayerEntity seller = buyer.getServer().getPlayerManager().getPlayer(e.seller);
        if (seller != null) {
            seller.sendMessage(Text.literal("§a你的商品 " + e.amount + "x " + item.getName().getString() +
                    " 已被 " + buyer.getName().getString() + " 购买，获得 " +
                    EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(e.price)));
        }
        if (EconomyMod.config.tradeSoundEnabled) {
            buyer.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f);
        }
        return true;
    }

    /** Remove listings older than the configured duration. */
    private void cleanupExpired() {
        if (EconomyMod.config.marketListingDurationDays <= 0) return;
        long expiry = (long) EconomyMod.config.marketListingDurationDays * 86_400_000L;
        long now = System.currentTimeMillis();
        boolean removed = entries.values().removeIf(e -> now - e.createTime > expiry);
        if (removed) EconomyMod.LOGGER.info("[EconomyMod] removed expired market listings");
    }

    public boolean remove(ServerPlayerEntity seller, String id) {
        MarketEntry e = entries.get(id);
        if (e == null) {
            seller.sendMessage(Text.literal("§c订单不存在。"));
            return false;
        }
        if (!e.seller.equals(seller.getUuid())) {
            seller.sendMessage(Text.literal("§c这不是你的订单。"));
            return false;
        }
        ItemStack item = resolve(e, seller.getServer().getRegistryManager());
        item.setCount(e.amount);
        if (!seller.getInventory().insertStack(item)) {
            seller.getInventory().offerOrDrop(item);
            seller.sendMessage(Text.literal("§c背包空间不足，无法取回物品。"));
            return false;
        }
        entries.remove(id);
        save();
        seller.sendMessage(Text.literal("§a已下架订单。"));
        return true;
    }
}
