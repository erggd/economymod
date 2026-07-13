package io.github.economymod.market;

import io.github.economymod.EconomyMod;
import io.github.economymod.economy.EconomyManager;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandlerType;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * Server-side global-market GUI built on the <b>vanilla</b> {@code GENERIC_9X6}
 * container type. Because the screen type is one the vanilla client already
 * knows how to render, this menu shows up for <b>every</b> player — even those
 * who do not have the mod installed. All interaction (buy / remove / paging /
 * sorting) is intercepted here on the server in {@link #onSlotClick}; the items
 * shown are display-only and can never be taken out.
 *
 * Layout (6 rows / 54 slots):
 *   slots 0..44  → listing icons (one page, up to 45 listings)
 *   slot  45     → previous page
 *   slot  48     → sort toggle
 *   slot  49     → "list an item" hint (points at /market sell)
 *   slot  50     → page indicator
 *   slot  53     → next page
 */
public class MarketChestMenu extends GenericContainerScreenHandler {

    private static final int ROWS = 6;
    private static final int SIZE = ROWS * 9;      // 54
    private static final int LISTING_SLOTS = 45;   // rows 0..4

    private static final int SLOT_PREV = 45;
    private static final int SLOT_SORT = 48;
    private static final int SLOT_SELL = 49;
    private static final int SLOT_INFO = 50;
    private static final int SLOT_NEXT = 53;

    private final SimpleInventory inv;
    private final ServerPlayerEntity player;
    private int page = 1;
    private String sort = "time";
    private final String search = "";

    /** Snapshot of the listings currently shown, indexed by slot (0..44). */
    private List<MarketEntry> current = new ArrayList<>();

    public MarketChestMenu(int syncId, PlayerInventory playerInventory, ServerPlayerEntity player) {
        this(syncId, playerInventory, player, new SimpleInventory(SIZE));
    }

    private MarketChestMenu(int syncId, PlayerInventory playerInventory,
                            ServerPlayerEntity player, SimpleInventory inv) {
        super(ScreenHandlerType.GENERIC_9X6, syncId, playerInventory, inv, ROWS);
        this.inv = inv;
        this.player = player;
        refresh();
    }

    // ------------------------------------------------------------------ render

    private void refresh() {
        int totalPages = MarketManager.INSTANCE.getTotalPages(search, LISTING_SLOTS);
        if (page < 1) page = 1;
        if (page > totalPages) page = totalPages;

        current = MarketManager.INSTANCE.getFilteredListings(search, sort, page, LISTING_SLOTS);

        for (int i = 0; i < SIZE; i++) inv.setStack(i, ItemStack.EMPTY);
        for (int i = 0; i < current.size() && i < LISTING_SLOTS; i++) {
            inv.setStack(i, buildDisplay(current.get(i)));
        }

        inv.setStack(SLOT_PREV, control(Items.ARROW, "§e« 上一页",
                page > 1 ? "§7点击查看第 " + (page - 1) + " 页" : "§8已是第一页"));
        inv.setStack(SLOT_SORT, control(Items.COMPARATOR, "§b排序: §f" + sortLabel(sort),
                "§7点击切换排序方式"));
        inv.setStack(SLOT_SELL, control(Items.EMERALD, "§a上架物品",
                "§7手持要出售的物品，", "§7输入 §f/market sell <单价>", "§7即可上架。"));
        inv.setStack(SLOT_INFO, control(Items.PAPER, "§f第 " + page + " / " + totalPages + " 页",
                "§7全球市场挂单一览"));
        inv.setStack(SLOT_NEXT, control(Items.ARROW, "§e下一页 »",
                page < totalPages ? "§7点击查看第 " + (page + 1) + " 页" : "§8已是最后一页"));

        this.sendContentUpdates();
    }

    private ItemStack buildDisplay(MarketEntry e) {
        ItemStack icon = MarketManager.resolve(e, player.getServer().getRegistryManager());
        if (icon.isEmpty()) icon = new ItemStack(Items.PAPER);
        icon.setCount(Math.max(1, Math.min(e.amount, 99)));

        boolean mine = player.getUuid().equals(e.seller);
        List<Text> lore = new ArrayList<>();
        lore.add(Text.literal("§7数量: §f" + e.amount));
        lore.add(Text.literal("§7单价: §a" + EconomyMod.config.currencySymbol +
                EconomyManager.INSTANCE.format(e.price)));
        lore.add(Text.literal("§7卖家: §f" + e.sellerName));
        lore.add(Text.literal("§8订单号: " + e.id));
        lore.add(Text.literal(""));
        lore.add(mine ? Text.literal("§c▶ 点击下架（取回物品）")
                      : Text.literal("§a▶ 点击购买"));
        icon.set(DataComponentTypes.LORE, new LoreComponent(lore));
        return icon;
    }

    private ItemStack control(Item item, String name, String... loreLines) {
        ItemStack s = new ItemStack(item);
        s.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal(name).styled(st -> st.withItalic(false)));
        if (loreLines.length > 0) {
            List<Text> lore = new ArrayList<>();
            for (String l : loreLines) {
                lore.add(Text.literal(l).styled(st -> st.withItalic(false)));
            }
            s.set(DataComponentTypes.LORE, new LoreComponent(lore));
        }
        return s;
    }

    // ------------------------------------------------------------------ clicks

    @Override
    public void onSlotClick(int slotIndex, int button, SlotActionType actionType, PlayerEntity playerEntity) {
        // This is a read-only browse menu: never let vanilla move any stack.
        // Handle our own top-container buttons, ignore everything else, and
        // re-sync so the client's optimistic prediction is corrected.
        if (slotIndex >= 0 && slotIndex < SIZE) {
            handleMenuClick(slotIndex);
        }
        // The cursor must stay empty in this read-only menu; clear any client-side
        // optimistic pickup and re-sync all slots so no ghost item lingers.
        this.setCursorStack(ItemStack.EMPTY);
        this.syncState();
    }

    @Override
    public ItemStack quickMove(PlayerEntity playerEntity, int slot) {
        // Block shift-click transfers entirely (would otherwise pull display
        // items into the player inventory, or push items into the menu).
        return ItemStack.EMPTY;
    }

    private void handleMenuClick(int slot) {
        switch (slot) {
            case SLOT_PREV -> {
                if (page > 1) { page--; refresh(); }
            }
            case SLOT_NEXT -> {
                int total = MarketManager.INSTANCE.getTotalPages(search, LISTING_SLOTS);
                if (page < total) { page++; refresh(); }
            }
            case SLOT_SORT -> {
                sort = nextSort(sort);
                page = 1;
                refresh();
            }
            case SLOT_SELL, SLOT_INFO -> {
                player.closeHandledScreen();
                player.sendMessage(Text.literal("§e手持要出售的物品，输入 §f/market sell <单价> §e即可上架。"));
            }
            default -> {
                if (slot >= 0 && slot < LISTING_SLOTS && slot < current.size()) {
                    MarketEntry e = current.get(slot);
                    if (player.getUuid().equals(e.seller)) {
                        MarketManager.INSTANCE.remove(player, e.id);
                    } else {
                        MarketManager.INSTANCE.buy(player, e.id);
                    }
                    refresh();
                }
            }
        }
    }

    // ------------------------------------------------------------------ sort

    private static String nextSort(String s) {
        return switch (s == null ? "time" : s) {
            case "time"       -> "price_asc";
            case "price_asc"  -> "price_desc";
            case "price_desc" -> "name";
            case "name"       -> "quantity";
            default           -> "time";
        };
    }

    private static String sortLabel(String s) {
        return switch (s == null ? "time" : s) {
            case "price_asc"  -> "价格升序";
            case "price_desc" -> "价格降序";
            case "name"       -> "名称";
            case "quantity"   -> "数量最多";
            default           -> "最新上架";
        };
    }
}
