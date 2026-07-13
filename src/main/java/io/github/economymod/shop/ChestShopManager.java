package io.github.economymod.shop;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import io.github.economymod.EconomyMod;
import io.github.economymod.economy.EconomyManager;
import io.github.economymod.util.InventoryUtil;
import io.github.economymod.util.ItemSerializer;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.InventoryProvider;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Formatting;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * QuickShop-style chest shops — fully chat-based, NO signs.
 *
 * === Creating a shop (chat UI) ===
 *   1. Hold the item you want to sell/buy in your main hand.
 *   2. Sneak + RIGHT-CLICK a chest that is NOT already a shop.
 *   3. A chat menu appears with clickable buttons:
 *      - Step 1: choose type  → [出售 sell] or [收购 buy]
 *      - Step 2: choose price → preset buttons + /shop price <n>
 *      - Step 3: choose amount per trade → [1] [8] [16] [32] [64]
 *   4. Shop is created immediately. Chest can be empty at creation.
 *
 *   Alternative: /shop create <buy|sell> <price> [amount] (command path,
 *   samples from chest contents).
 *
 * === Trading (QuickShop-style) ===
 *   - NON-owner LEFT-CLICK (or right-click) the shop chest → chat panel appears.
 *     The player can click a preset quantity OR type /shop trade <数量> in chat
 *     to buy/sell any amount. Money is transferred immediately.
 *   - OWNER RIGHT-CLICK (or left-click) the shop chest → the chest opens so the
 *     owner can restock / withdraw stock. No trade happens.
 *
 *   Commands used by clickable buttons / chat input:
 *     /shop type <buy|sell>   — select shop type during creation
 *     /shop price <amount>    — set unit price during creation
 *     /shop amount <number>   — set items-per-trade during creation
 *     /shop trade <quantity>  — execute trade with chosen quantity
 *     /shop cancel            — abort creation flow
 */
public class ChestShopManager {
    public static final ChestShopManager INSTANCE = new ChestShopManager();

    private final Map<String, ChestShop> shops = new ConcurrentHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Path file;
    private boolean listenersRegistered = false;

    /** Per-player shop creation state (chat wizard). */
    private final Map<UUID, PendingCreation> pendingCreations = new ConcurrentHashMap<>();

    /** Last shop chest the player right-clicked (for /shop trade command). */
    private final Map<UUID, BlockPos> lastClickedChest = new ConcurrentHashMap<>();

    // ── Creation step enum ──────────────────────────────────────────────

    public enum CreateStep { TYPE, PRICE, AMOUNT }

    // ── Pending creation data ───────────────────────────────────────────

    public static final class PendingCreation {
        final World world;
        final BlockPos chestPos;
        final ItemStack sample;       // item captured from hand at click time
        CreateStep step = CreateStep.TYPE;
        String type = "sell";         // "buy" or "sell"
        double price = -1;            // not yet set
        int amount = 1;               // default

        PendingCreation(World world, BlockPos chestPos, ItemStack sample) {
            this.world = world;
            this.chestPos = chestPos;
            this.sample = sample;
        }
    }

    // ── Initialization ──────────────────────────────────────────────────

    public void init() {
        Path dir = FabricLoader.getInstance().getGameDir().resolve("economymod");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        file = dir.resolve("shops.json");
        load();

        // Event listeners must be registered ONLY ONCE for the whole JVM lifetime.
        if (listenersRegistered) return;
        listenersRegistered = true;

        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            if (hit.getType() != HitResult.Type.BLOCK) return ActionResult.PASS;
            BlockPos pos = hit.getBlockPos();
            BlockState state = world.getBlockState(pos);
            if (!(state.getBlock() instanceof ChestBlock)) return ActionResult.PASS;

            ChestShop shop = get(world, pos);
            if (shop != null) {
                if (isOwner(shop, sp)) {
                    // Owner right-clicks → open the chest to restock (let vanilla handle it).
                    return ActionResult.PASS;
                }
                // Non-owner right-click → trade panel.
                lastClickedChest.put(sp.getUuid(), pos);
                sendTradeMenu(sp, world, pos, shop);
                return ActionResult.SUCCESS;
            }
            // Not a shop yet: SNEAK + right-click while holding item → start creation wizard.
            if (sp.isSneaking()) {
                ItemStack held = sp.getMainHandStack();
                if (!held.isEmpty()) {
                    startCreationWizard(sp, world, pos, held);
                    return ActionResult.SUCCESS;
                }
            }
            return ActionResult.PASS;
        });

        // Left-click on a shop chest.
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (world.isClient) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            BlockState state = world.getBlockState(pos);
            if (!(state.getBlock() instanceof ChestBlock)) return ActionResult.PASS;

            ChestShop shop = get(world, pos);
            if (shop == null) return ActionResult.PASS;
            if (isOwner(shop, sp)) {
                // Owner left-click → also restock (chest screen is opened via right-click;
                // left-click itself does nothing in vanilla, so just let it pass).
                return ActionResult.PASS;
            }
            // Non-owner left-click → trade panel (QuickShop-style buy).
            lastClickedChest.put(sp.getUuid(), pos);
            sendTradeMenu(sp, world, pos, shop);
            return ActionResult.SUCCESS;
        });

        // Clean up if player disconnects mid-wizard.
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            pendingCreations.remove(handler.getPlayer().getUuid());
            lastClickedChest.remove(handler.getPlayer().getUuid());
        });
    }

    // ── Persistence ─────────────────────────────────────────────────────

    public void load() {
        shops.clear();
        if (!Files.exists(file)) return;
        try {
            String json = Files.readString(file);
            Map<String, ChestShop> map = gson.fromJson(json, new TypeToken<Map<String, ChestShop>>() {}.getType());
            if (map != null) shops.putAll(map);
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to load shops: {}", e.getMessage());
        }
    }

    public synchronized void save() {
        try {
            Files.writeString(file, gson.toJson(shops));
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to save shops: {}", e.getMessage());
        }
    }

    private String key(World world, BlockPos pos) {
        return world.getRegistryKey().getValue() + ";" + pos.getX() + ";" + pos.getY() + ";" + pos.getZ();
    }

    public ChestShop get(World world, BlockPos pos) {
        return shops.get(key(world, pos));
    }

    // ── Item resolution ──────────────────────────────────────────────────

    private static ItemStack resolve(ChestShop shop, net.minecraft.registry.RegistryWrapper.WrapperLookup lookup) {
        ItemStack s = ItemSerializer.deserialize(shop.itemSnbt, lookup);
        if (s.isEmpty() && shop.itemId != null && !shop.itemId.isEmpty()) {
            s = new ItemStack(Registries.ITEM.get(Identifier.of(shop.itemId)));
        }
        return s;
    }

    // ════════════════════════════════════════════════════════════════════
    //  CREATION WIZARD (chat-based, no signs)
    // ════════════════════════════════════════════════════════════════════

    /** Start the creation wizard: capture hand item and show type selection. */
    public void startCreationWizard(ServerPlayerEntity player, World world, BlockPos chestPos, ItemStack sample) {
        pendingCreations.put(player.getUuid(), new PendingCreation(world, chestPos, sample.copy()));
        String itemName = sample.getName().getString();
        player.sendMessage(Text.literal(""));
        player.sendMessage(Text.literal("§a§l=== 创建箱子商店 ==="));
        player.sendMessage(Text.literal("§f物品: ").append(itemPreview(sample, itemName))
                .append(Text.literal(" §7x" + sample.getCount())));
        player.sendMessage(Text.literal("§7请点击选择商店类型（或输入 §f/shop cancel §7取消）:"));
        player.sendMessage(Text.literal(""));
        // [出售] button
        Text btnSell = Text.literal("§6[ 出售 SELL ]").styled(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop type sell"))
                .withFormatting(Formatting.BOLD)
                .withColor(Formatting.GOLD)
                .withUnderline(true));
        // [收购] button
        Text btnBuy = Text.literal("§b[ 收购 BUY ]").styled(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop type buy"))
                .withFormatting(Formatting.BOLD)
                .withColor(Formatting.AQUA)
                .withUnderline(true));
        player.sendMessage(btnSell);
        player.sendMessage(Text.literal("  §7你往箱子里放货，别人花钱买你的东西"));
        player.sendMessage(Text.literal(""));
        player.sendMessage(btnBuy);
        player.sendMessage(Text.literal("  §7别人把货卖给你，你花钱收购"));
        player.sendMessage(Text.literal(""));
    }

    /** Step 1 → 2: player chose type, now ask for price. */
    public void onSelectType(ServerPlayerEntity player, String type) {
        PendingCreation pc = pendingCreations.get(player.getUuid());
        if (pc == null) {
            player.sendMessage(Text.literal("§c你没有进行中的创建操作。手持物品潜行右键箱子开始。"));
            return;
        }
        pc.type = type.equals("buy") ? "buy" : "sell";
        pc.step = CreateStep.PRICE;

        String itemName = pc.sample.getName().getString();
        String typeLabel = "sell".equals(pc.type) ? "§6出售" : "§b收购";
        player.sendMessage(Text.literal(""));
        player.sendMessage(Text.literal("§e=== 商店类型: " + typeLabel + " §e==="));
        player.sendMessage(Text.literal("§f物品: ").append(itemPreview(pc.sample, itemName)));
        player.sendMessage(Text.literal("§7请选择单价，或输入 §f/shop price <金额>"));
        player.sendMessage(Text.literal(""));

        // Preset price buttons
        int[] presets = {1, 5, 10, 50, 100, 500, 1000, 5000};
        StringBuilder presetLine = new StringBuilder("§7  ");
        for (int i = 0; i < presets.length; i++) {
            if (i > 0) presetLine.append("  ");
            int v = presets[i];
            Text btn = Text.literal("[" + EconomyMod.config.currencySymbol + v + "]").styled(s ->
                    s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop price " + v))
                            .withColor(Formatting.GREEN).withUnderline(true));
            player.sendMessage(Text.literal(presetLine.toString()).append(btn)); // actually let's do one per line for clarity
        }
        // Better: one row with multiple buttons
        net.minecraft.text.MutableText row = Text.literal("");
        for (int i = 0; i < presets.length; i++) {
            if (i > 0) row.append(Text.literal(" "));
            int v = presets[i];
            row.append(Text.literal("[" + EconomyMod.config.currencySymbol + v + "]").styled(s ->
                    s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop price " + v))
                            .withColor(Formatting.GREEN).withUnderline(true)));
        }
        player.sendMessage(row);
        player.sendMessage(Text.literal(""));
    }

    /** Step 2 → 3: player set price, now ask for amount-per-trade. */
    public void onSelectPrice(ServerPlayerEntity player, double price) {
        PendingCreation pc = pendingCreations.get(player.getUuid());
        if (pc == null) {
            player.sendMessage(Text.literal("§c你没有进行中的创建操作。"));
            return;
        }
        if (price <= 0) {
            player.sendMessage(Text.literal("§c价格必须大于 0。"));
            return;
        }
        pc.price = price;
        pc.step = CreateStep.AMOUNT;

        String itemName = pc.sample.getName().getString();
        player.sendMessage(Text.literal(""));
        player.sendMessage(Text.literal("§e=== 单价: " + EconomyMod.config.currencySymbol +
                EconomyManager.INSTANCE.format(price) + " ==="));
        player.sendMessage(Text.literal("§f物品: ").append(itemPreview(pc.sample, itemName)));
        player.sendMessage(Text.literal("§7请选择每次交易数量（或输入 §f/shop amount <数量>）:"));
        player.sendMessage(Text.literal(""));

        // Amount presets: 1, 8, 16, 32, 64
        int[] amounts = {1, 8, 16, 32, 64};
        net.minecraft.text.MutableText row = Text.literal("");
        for (int i = 0; i < amounts.length; i++) {
            if (i > 0) row.append(Text.literal("  "));
            int v = amounts[i];
            double total = price * v;
            Text btn = Text.literal("[x" + v + " (" + EconomyMod.config.currencySymbol +
                    EconomyManager.INSTANCE.format(total) + ")]").styled(s ->
                    s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop amount " + v))
                            .withColor(Formatting.YELLOW).withUnderline(true));
            row.append(btn);
        }
        player.sendMessage(row);
        player.sendMessage(Text.literal(""));
    }

    /** Step 3 → DONE: player selected amount, finalize the shop. */
    public void onSelectAmount(ServerPlayerEntity player, int amount) {
        PendingCreation pc = pendingCreations.remove(player.getUuid());
        if (pc == null) {
            player.sendMessage(Text.literal("§c你没有进行中的创建操作。"));
            return;
        }
        if (amount < 1) amount = 1;

        finalizeCreate(player, pc.world, pc.chestPos, pc.type, pc.price, amount, -1, pc.sample);
    }

    /** Cancel current creation wizard. */
    public void onCancel(ServerPlayerEntity player) {
        PendingCreation pc = pendingCreations.remove(player.getUuid());
        if (pc != null) {
            player.sendMessage(Text.literal("§7商店创建已取消。"));
        } else {
            player.sendMessage(Text.literal("§c你没有进行中的创建操作。"));
        }
    }

    /**
     * Check if a player has a pending creation in progress (used by commands).
     */
    public boolean hasPendingCreation(UUID playerId) {
        PendingCreation pc = pendingCreations.get(playerId);
        return pc != null;
    }

    public CreateStep getPendingStep(UUID playerId) {
        PendingCreation pc = pendingCreations.get(playerId);
        return pc != null ? pc.step : null;
    }

    // ════════════════════════════════════════════════════════════════════
    //  TRADE PANEL (right-click existing shop → chat UI with quantity choice)
    // ════════════════════════════════════════════════════════════════════

    /** Show the trade panel when a player right-clicks a shop chest. */
    private void sendTradeMenu(ServerPlayerEntity player, World world, BlockPos pos, ChestShop shop) {
        ItemStack sample = resolve(shop, world.getRegistryManager());
        if (sample.isEmpty()) {
            player.sendMessage(Text.literal("§c商店物品数据损坏。"));
            return;
        }
        String itemName = sample.getName().getString();
        boolean isOwner = isOwner(shop, player);

        player.sendMessage(Text.literal(""));
        player.sendMessage(Text.literal("§6§l=== 箱子商店 ==="));
        player.sendMessage(Text.literal("§f物品: ").append(itemPreview(sample, itemName + " §7(悬停查看)")));
        player.sendMessage(Text.literal("§7店主: §f" + shop.ownerName + (isOwner ? " §a(你)" : "")));
        player.sendMessage(Text.literal("§7每笔数量: §f" + shop.amount));
        player.sendMessage(Text.literal(""));

        if (shop.buyPrice > 0) {
            // Player buys `amount` from the shop (owner supplies stock).
            Inventory inv = getChestInventory(world, pos);
            int stock = inv != null ? InventoryUtil.count(inv, sample) : 0;
            player.sendMessage(Text.literal("§a买入价: §e" + sym(shop.buyPrice) + " §7/笔   §7库存: §f" + stock));
            int[] quantities = {1, 8, 16, 32, 64};
            net.minecraft.text.MutableText row = Text.literal("§a购买: ");
            for (int i = 0; i < quantities.length; i++) {
                if (i > 0) row.append(Text.literal(" | "));
                int q = quantities[i];
                int items = q * shop.amount;
                double total = shop.buyPrice * q;
                boolean can = stock >= items && EconomyManager.INSTANCE.has(player.getUuid(), total);
                Formatting color = can ? Formatting.GREEN : Formatting.RED;
                row.append(Text.literal("x" + q + "(" + sym(total) + ")").styled(s ->
                        s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop buy " + q))
                                .withColor(color).withUnderline(can)));
            }
            player.sendMessage(row);
        }

        if (shop.sellPrice > 0) {
            // Player sells `amount` to the shop (owner pays out).
            ItemStack held = player.getMainHandStack();
            int heldCount = (!held.isEmpty() && ItemStack.areItemsAndComponentsEqual(held, sample))
                    ? held.getCount() : 0;
            player.sendMessage(Text.literal("§b卖出价: §e" + sym(shop.sellPrice) + " §7/笔   §7手持: §f" + heldCount));
            int maxQ = Math.min(heldCount / shop.amount, 64);
            if (maxQ >= 1) {
                int[] quantities;
                if (maxQ >= 64) quantities = new int[]{1, 8, 16, 32, 64};
                else if (maxQ >= 32) quantities = new int[]{1, 8, 16, 32};
                else if (maxQ >= 16) quantities = new int[]{1, 8, 16};
                else if (maxQ >= 8) quantities = new int[]{1, 8};
                else quantities = new int[]{1};

                net.minecraft.text.MutableText row = Text.literal("§b出售: ");
                for (int i = 0; i < quantities.length; i++) {
                    if (i > 0) row.append(Text.literal(" | "));
                    int q = quantities[i];
                    double total = shop.sellPrice * q;
                    boolean can = heldCount >= q * shop.amount;
                    Formatting color = can ? Formatting.AQUA : Formatting.RED;
                    row.append(Text.literal("x" + q + "(" + sym(total) + ")").styled(s ->
                            s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop sell " + q))
                                    .withColor(color).withUnderline(can)));
                }
                player.sendMessage(row);
            } else {
                player.sendMessage(Text.literal("§c请手持要出售的 " + itemName));
            }
        }

        if (shop.buyPrice <= 0 && shop.sellPrice <= 0) {
            player.sendMessage(Text.literal("§7该商店尚未设置价格。"));
        }

        player.sendMessage(Text.literal("§7输入 §f/shop buy <笔数> §7或 §f/shop sell <笔数> §7购买/出售任意笔数"));

        if (isOwner) {
            player.sendMessage(Text.literal(""));
            player.sendMessage(Text.literal("§7[店主] 设买入价 §e/shop setbuyprice <金额>   §7设卖出价 §e/shop setsellprice <金额>"));
            player.sendMessage(Text.literal("§7[§c移除商店§7]").styled(s ->
                    s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/shop remove"))));
        }
        player.sendMessage(Text.literal(""));
    }

    /**
     * Execute a BUY: the player pays the shop's buyPrice and receives
     * `trades` × `shop.amount` items taken from the chest. The owner is paid.
     * `trades` is the number of trade units (one unit = `shop.amount` items).
     */
    public void executeBuy(ServerPlayerEntity player, int trades) {
        BlockPos pos = lastClickedChest.get(player.getUuid());
        if (pos == null) {
            player.sendMessage(Text.literal("§c请先左键或右键点击一个商店箱子。"));
            return;
        }
        ChestShop shop = get(player.getWorld(), pos);
        if (shop == null) {
            player.sendMessage(Text.literal("§c该箱子已经不是商店了。"));
            lastClickedChest.remove(player.getUuid());
            return;
        }
        if (shop.buyPrice <= 0) {
            player.sendMessage(Text.literal("§c该商店未开放购买。"));
            return;
        }
        if (isOwner(shop, player)) {
            player.sendMessage(Text.literal("§c你不能和自己交易。请用另一个账号来买/卖这个商店。"));
            return;
        }
        if (trades < 1) trades = 1;

        ItemStack sample = resolve(shop, player.getWorld().getRegistryManager());
        if (sample.isEmpty()) {
            player.sendMessage(Text.literal("§c商店物品数据损坏。"));
            return;
        }
        String iname = itemName(sample);

        int totalItems = trades * shop.amount;
        double totalPrice = shop.buyPrice * trades;

        Inventory inv = getChestInventory(player.getWorld(), pos);
        if (inv == null) {
            player.sendMessage(Text.literal("§c箱子未找到。"));
            return;
        }
        int stock = InventoryUtil.count(inv, sample);
        if (stock < totalItems) {
            trades = stock / shop.amount;
            if (trades < 1) {
                player.sendMessage(Text.literal("§c商店库存不足（现有 " + stock + " 个）。"));
                return;
            }
            totalItems = trades * shop.amount;
            totalPrice = shop.buyPrice * trades;
        }

        // 1) Lock the buyer's funds first.
        if (!EconomyManager.INSTANCE.withdraw(player.getUuid(), totalPrice)) {
            player.sendMessage(Text.literal("§c余额不足。需要 " + sym(totalPrice)));
            return;
        }

        // 2) Take the items out of the chest.
        ItemStack toGive = sample.copy();
        toGive.setCount(totalItems);
        ItemStack taken = InventoryUtil.extract(inv, toGive, totalItems);
        if (taken.getCount() < totalItems) {
            EconomyManager.INSTANCE.deposit(player.getUuid(), totalPrice);
            if (!taken.isEmpty()) InventoryUtil.insert(inv, taken);
            player.sendMessage(Text.literal("§c提取失败，已取消。"));
            return;
        }

        // 3) Hand the items to the player.
        boolean fit = player.getInventory().insertStack(taken);
        if (!fit) {
            if (!taken.isEmpty()) InventoryUtil.insert(inv, taken);
            EconomyManager.INSTANCE.deposit(player.getUuid(), totalPrice);
            player.sendMessage(Text.literal("§c背包已满，已取消购买。"));
            return;
        }

        // 4) Pay the owner and persist.
        EconomyManager.INSTANCE.deposit(shop.owner, totalPrice);
        EconomyManager.INSTANCE.save();
        notifyOwner(player.getServer(), shop, "§a你的商店售出 " + totalItems + "x " + iname + "，获得 " + sym(totalPrice));
        playTradeSound(player);
        player.sendMessage(Text.literal("§a购买成功: " + totalItems + " x " + iname +
                " 花费 " + sym(totalPrice) + " §7(店主 §f" + shop.ownerName + " §7已收款)"));
        afterTrade(player.getWorld(), pos, shop, player);
    }

    /**
     * Execute a SELL: the player hands `trades` × `shop.amount` matching items to
     * the chest and receives the shop's sellPrice. The owner pays out.
     */
    public void executeSell(ServerPlayerEntity player, int trades) {
        BlockPos pos = lastClickedChest.get(player.getUuid());
        if (pos == null) {
            player.sendMessage(Text.literal("§c请先左键或右键点击一个商店箱子。"));
            return;
        }
        ChestShop shop = get(player.getWorld(), pos);
        if (shop == null) {
            player.sendMessage(Text.literal("§c该箱子已经不是商店了。"));
            lastClickedChest.remove(player.getUuid());
            return;
        }
        if (shop.sellPrice <= 0) {
            player.sendMessage(Text.literal("§c该商店未开放收购。"));
            return;
        }
        if (isOwner(shop, player)) {
            player.sendMessage(Text.literal("§c你不能和自己交易。请用另一个账号来买/卖这个商店。"));
            return;
        }
        if (trades < 1) trades = 1;

        ItemStack sample = resolve(shop, player.getWorld().getRegistryManager());
        if (sample.isEmpty()) {
            player.sendMessage(Text.literal("§c商店物品数据损坏。"));
            return;
        }
        String iname = itemName(sample);

        int totalItems = trades * shop.amount;
        double totalPrice = shop.sellPrice * trades;

        ItemStack held = player.getMainHandStack();
        if (held.isEmpty() || !ItemStack.areItemsAndComponentsEqual(held, sample)) {
            player.sendMessage(Text.literal("§c请手持要出售的 " + iname));
            return;
        }
        if (held.getCount() < totalItems) {
            trades = held.getCount() / shop.amount;
            if (trades < 1) {
                player.sendMessage(Text.literal("§c需要至少 " + shop.amount + " 个物品。"));
                return;
            }
            totalItems = trades * shop.amount;
            totalPrice = shop.sellPrice * trades;
        }

        // 1) Lock the owner's funds before moving stock.
        if (!EconomyManager.INSTANCE.has(shop.owner, totalPrice)) {
            player.sendMessage(Text.literal("§c店主余额不足，无法收购。"));
            return;
        }
        EconomyManager.INSTANCE.withdraw(shop.owner, totalPrice);
        held.decrement(totalItems);
        ItemStack toSell = sample.copy();
        toSell.setCount(totalItems);

        // 2) Put the items into the chest.
        Inventory inv = getChestInventory(player.getWorld(), pos);
        if (inv == null) {
            held.increment(totalItems);
            EconomyManager.INSTANCE.deposit(shop.owner, totalPrice);
            player.sendMessage(Text.literal("§c箱子未找到，已取消。"));
            return;
        }
        ItemStack leftover = InventoryUtil.insert(inv, toSell);
        if (!leftover.isEmpty()) {
            held.increment(totalItems);
            EconomyManager.INSTANCE.deposit(shop.owner, totalPrice);
            player.sendMessage(Text.literal("§c商店箱子已满，已取消。"));
            return;
        }

        // 3) Pay the player and persist.
        EconomyManager.INSTANCE.deposit(player.getUuid(), totalPrice);
        EconomyManager.INSTANCE.save();
        notifyOwner(player.getServer(), shop, "§e" + player.getName().getString() + " 向你的商店出售了 " +
                totalItems + "x " + iname + "，花费 " + sym(totalPrice));
        playTradeSound(player);
        player.sendMessage(Text.literal("§a出售成功: " + totalItems + " x " + iname +
                " 获得 " + sym(totalPrice) + " §7(已从店主 §f" + shop.ownerName + " §7扣款)"));
        afterTrade(player.getWorld(), pos, shop, player);
    }

    /** Owner sets the buy price (player-buys-from-shop price) on the shop they target. */
    public void setBuyPrice(ServerPlayerEntity player, double price) {
        ChestShop shop = getShopForConfig(player);
        if (shop == null) return;
        if (price < 0) {
            player.sendMessage(Text.literal("§c价格必须大于等于 0。"));
            return;
        }
        shop.buyPrice = price;
        save();
        player.sendMessage(Text.literal("§a已设置买入价: " + sym(price) + " §7/笔"));
    }

    /** Owner sets the sell price (player-sells-to-shop price) on the shop they target. */
    public void setSellPrice(ServerPlayerEntity player, double price) {
        ChestShop shop = getShopForConfig(player);
        if (shop == null) return;
        if (price < 0) {
            player.sendMessage(Text.literal("§c价格必须大于等于 0。"));
            return;
        }
        shop.sellPrice = price;
        save();
        player.sendMessage(Text.literal("§a已设置卖出价: " + sym(price) + " §7/笔"));
    }

    // ── Trade feedback helpers (fused from 网站AI mod) ──────────────────

    private static String sym(double v) {
        return EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(v);
    }

    /** Notify the shop owner (if online) that a trade happened at their shop. */
    private void notifyOwner(net.minecraft.server.MinecraftServer server, ChestShop shop, String msg) {
        if (server == null) return;
        ServerPlayerEntity owner = server.getPlayerManager().getPlayer(shop.owner);
        if (owner == null && shop.ownerName != null) {
            // Owner may be on a different online/offline mode than when the shop
            // was created, so their UUID differs — fall back to a name lookup.
            owner = server.getPlayerManager().getPlayer(shop.ownerName);
        }
        if (owner != null) owner.sendMessage(Text.literal(msg));
    }

    /** Play a satisfying sound on successful trade (if enabled). */
    private void playTradeSound(ServerPlayerEntity player) {
        if (!EconomyMod.config.tradeSoundEnabled) return;
        player.playSound(net.minecraft.sound.SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f);
    }

    // ── Online / Offline identity bridging ─────────────────────────────
    // Minecraft assigns a random (type-4) UUID to premium/online players, but a
    // name-derived (type-3) UUID to offline-mode players. The same human ends up
    // with two different UUIDs depending on the server's online-mode setting,
    // which previously broke shop ownership (shops became "lost"). We bridge the
    // two by falling back to a name match when the UUID mismatch is exactly the
    // online↔offline one.

    /** The UUID Minecraft would assign to `name` in offline mode. */
    private static UUID getOfflineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * True if `player` owns `shop`, robust across online/offline mode switches.
     * Matches when the UUID is an exact hit, or when the player's name equals the
     * stored owner name AND the UUID difference is the online↔offline one.
     */
    private static boolean isOwner(ChestShop shop, ServerPlayerEntity player) {
        UUID current = player.getUuid();
        if (shop.owner.equals(current)) return true;
        if (shop.ownerName == null) return false;
        String name = player.getGameProfile().getName();
        if (!shop.ownerName.equalsIgnoreCase(name)) return false;
        // Names match: the only way the UUIDs legitimately differ for the same
        // person is the online (Mojang) vs offline (name-derived) mode.
        UUID offline = getOfflineUuid(name);
        return shop.owner.equals(offline) || current.equals(offline);
    }

    private static String itemName(ItemStack stack) {
        return stack != null ? stack.getName().getString() : "???";
    }

    /**
     * Build a chat text that shows the item's full tooltip on hover
     * (QuickShop-style preview: enchantments, durability, lore, etc.).
     * The label is underlined to hint that it's interactive.
     */
    private static Text itemPreview(ItemStack sample, String label) {
        return Text.literal(label).styled(s -> s
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_ITEM,
                        new HoverEvent.ItemStackContent(sample)))
                .withUnderline(true)
                .withColor(Formatting.YELLOW));
    }

    // ════════════════════════════════════════════════════════════════════
    //  COMMAND PATH (/shop create ... samples from chest)
    // ════════════════════════════════════════════════════════════════════

    /** Command path: sample item taken from the chest's first non-empty stack. */
    public boolean createFromChest(ServerPlayerEntity player, World world, BlockPos pos, String type, double price, int amount, int limit) {
        Inventory inv = getChestInventory(world, pos);
        if (inv == null) {
            player.sendMessage(Text.literal("§c请朝向一个箱子。"));
            return false;
        }
        ItemStack sample = InventoryUtil.firstStack(inv);
        if (sample.isEmpty()) {
            player.sendMessage(Text.literal("§c箱子是空的，无法用命令创建商店。手持物品右键箱子或用 /shop create 前先放入物品。"));
            return false;
        }
        return finalizeCreate(player, world, pos, type, price, amount, limit, sample);
    }

    /** Finalize shop creation (shared by command path and wizard). */
    private boolean finalizeCreate(ServerPlayerEntity player, World world, BlockPos pos, String type,
                                    double price, int amount, int limit, ItemStack sample) {
        if (get(world, pos) != null) {
            player.sendMessage(Text.literal("§c该箱子已经是商店了。"));
            return false;
        }
        // Per-player shop limit (fused from 网站AI mod).
        long owned = shops.values().stream().filter(s -> isOwner(s, player)).count();
        if (owned >= EconomyMod.config.maxShopsPerPlayer) {
            player.sendMessage(Text.literal("§c你已达到最大商店数量限制 (" +
                    EconomyMod.config.maxShopsPerPlayer + ")。"));
            return false;
        }
        ChestShop shop = new ChestShop();
        shop.owner = player.getUuid();
        shop.ownerName = player.getName().getString();
        shop.world = world.getRegistryKey().getValue().toString();
        shop.x = pos.getX();
        shop.y = pos.getY();
        shop.z = pos.getZ();
        shop.itemSnbt = ItemSerializer.serialize(sample, world.getRegistryManager());
        shop.itemId = Registries.ITEM.getId(sample.getItem()).toString();
        shop.amount = amount;
        shop.price = price;
        shop.type = type;
        // Map the legacy (type, price) into the dual buy/sell prices:
        //  - "sell" (others buy from you)  → buyPrice
        //  - "buy"  (others sell to you)     → sellPrice
        if ("sell".equals(type)) shop.buyPrice = price;
        else shop.sellPrice = price;
        shop.limit = limit;
        shops.put(key(world, pos), shop);
        save();
        String typeLabel = "sell".equals(type) ? "§6出售" : "§b收购";
        player.sendMessage(Text.literal(""));
        player.sendMessage(Text.literal("§a§l✓ 商店创建成功!"));
        player.sendMessage(Text.literal("§f物品: ").append(itemPreview(sample, sample.getName().getString())));
        player.sendMessage(Text.literal("§7类型: " + typeLabel + "  §7单价: §a" +
                EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(price) + " §7/个"));
        player.sendMessage(Text.literal("§7每笔数量: §f" + amount +
                "  §7| §7其他人右键这个箱子即可交易"));
        player.sendMessage(Text.literal("§7之后可用 §e/shop setbuyprice <金额> §7/ §e/shop setsellprice <金额> §7追加另一方向价格"));
        player.sendMessage(Text.literal(""));
        return true;
    }

    // ── Admin operations ────────────────────────────────────────────────

    public boolean remove(ServerPlayerEntity player, World world, BlockPos pos) {
        ChestShop shop = get(world, pos);
        if (shop == null) {
            player.sendMessage(Text.literal("§c这里没有商店。"));
            return false;
        }
        if (!isOwner(shop, player) && !player.hasPermissionLevel(2)) {
            player.sendMessage(Text.literal("§c这不是你的商店。"));
            return false;
        }
        shops.remove(key(world, pos));
        save();
        player.sendMessage(Text.literal("§a已移除商店。"));
        return true;
    }

    public void info(ServerPlayerEntity player, World world, BlockPos pos) {
        ChestShop shop = get(world, pos);
        if (shop == null) {
            player.sendMessage(Text.literal("§c这里没有商店。"));
            return;
        }
        ItemStack sample = resolve(shop, world.getRegistryManager());
        player.sendMessage(Text.literal("§6=== 商店信息 ==="));
        player.sendMessage(Text.literal("§7物品: ").append(itemPreview(sample, sample.getName().getString())));
        player.sendMessage(Text.literal("§7数量/笔: §f" + shop.amount));
        player.sendMessage(Text.literal("§a买入价: §e" + (shop.buyPrice > 0 ? sym(shop.buyPrice) + " §7/笔" : "§c未开放")));
        player.sendMessage(Text.literal("§b卖出价: §e" + (shop.sellPrice > 0 ? sym(shop.sellPrice) + " §7/笔" : "§c未开放")));
        player.sendMessage(Text.literal("§7店主: §f" + shop.ownerName));
        player.sendMessage(Text.literal("§7剩余: §f" + (shop.limit < 0 ? "∞" : shop.limit)));
    }

    // ── Internal helpers ────────────────────────────────────────────────

    private void afterTrade(World world, BlockPos pos, ChestShop shop, ServerPlayerEntity player) {
        if (shop.limit > 0) {
            shop.limit -= 1;
            if (shop.limit <= 0) {
                shops.remove(key(world, pos));
                player.sendMessage(Text.literal("§7商店已售罄并自动移除。"));
            }
        }
        save();
    }

    /** Resolve a chest's inventory, handling double chests via InventoryProvider. */
    private Inventory getChestInventory(World world, BlockPos pos) {
        BlockEntity be = world.getBlockEntity(pos);
        if (be instanceof Inventory inv) return inv;
        BlockState state = world.getBlockState(pos);
        if (state.getBlock() instanceof InventoryProvider provider) {
            return provider.getInventory(state, world, pos);
        }
        return null;
    }

    /**
     * Resolve the shop a player is configuring via /shop setbuyprice / setsellprice:
     * prefer the chest they are currently looking at, otherwise fall back to the
     * last shop chest they clicked.
     */
    private ChestShop getShopForConfig(ServerPlayerEntity player) {
        ChestShop shop = null;
        HitResult hit = player.raycast(5.0, 0.0f, false);
        if (hit instanceof BlockHitResult bhr) {
            BlockState state = player.getWorld().getBlockState(bhr.getBlockPos());
            if (state.getBlock() instanceof ChestBlock) {
                shop = get(player.getWorld(), bhr.getBlockPos());
            }
        }
        if (shop == null) {
            BlockPos last = lastClickedChest.get(player.getUuid());
            if (last != null) shop = get(player.getWorld(), last);
        }
        if (shop == null) {
            player.sendMessage(Text.literal("§c请朝向（或先点击）你要配置的商店箱子。"));
            return null;
        }
        if (!isOwner(shop, player) && !player.hasPermissionLevel(2)) {
            player.sendMessage(Text.literal("§c这不是你的商店。"));
            return null;
        }
        return shop;
    }
}
