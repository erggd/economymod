package io.github.economymod.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.economymod.Config;
import io.github.economymod.EconomyMod;
import io.github.economymod.economy.EconomyManager;
import io.github.economymod.market.MarketChestMenu;
import io.github.economymod.teleport.TeleportCommands;
import io.github.economymod.teleport.TeleportManager;
import io.github.economymod.market.MarketEntry;
import io.github.economymod.market.MarketManager;
import io.github.economymod.shop.ChestShopManager;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.SimpleNamedScreenHandlerFactory;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Map;

import static net.minecraft.server.command.CommandManager.*;

/**
 * Vault-like command set:
 *   /money, /balance        balance + /money top + /money pay + /money scoreboard
 *   /econ give|take|set|reset <player> <amount>   (op only)
 *   /shop create|remove|info <...>                (looks at the chest you face)
 *   /market sell|buy|remove|open <...>
 */
public final class Commands {
    private Commands() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, env) -> {
            registerMoney(dispatcher);
            registerEcon(dispatcher);
            registerShop(dispatcher);
            registerMarket(dispatcher);
            TeleportCommands.register(dispatcher);
        });
    }

    /** Resolve a player argument, returning null instead of propagating the checked exception. */
    private static ServerPlayerEntity getPlayer(CommandContext<ServerCommandSource> ctx, String name) {
        try {
            return EntityArgumentType.getPlayer(ctx, name);
        } catch (CommandSyntaxException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- money

    private static void registerMoney(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("money")
                .executes(ctx -> balance(ctx.getSource()))
                .then(literal("top").executes(ctx -> top(ctx.getSource())))
                .then(literal("pay")
                        .then(argument("target", EntityArgumentType.player())
                                .then(argument("amount", DoubleArgumentType.doubleArg(0.01))
                                        .executes(Commands::pay)))));

        // /balance is an alias of /money
        d.register(literal("balance")
                .executes(ctx -> balance(ctx.getSource()))
                .redirect(d.getRoot().getChild("money")));
    }

    private static int balance(ServerCommandSource source) {
        ServerPlayerEntity p = source.getPlayer();
        if (p == null) {
            source.sendMessage(Text.literal("§c控制台无法查看余额，请在游戏内执行。"));
            return 0;
        }
        double bal = EconomyManager.INSTANCE.getBalance(p.getUuid());
        source.sendMessage(Text.literal("§a你的余额: §e" + EconomyMod.config.currencySymbol +
                EconomyManager.INSTANCE.format(bal) + " " + EconomyMod.config.currencyName));
        return 1;
    }

    private static int pay(CommandContext<ServerCommandSource> ctx) {
        ServerCommandSource source = ctx.getSource();
        ServerPlayerEntity sender = source.getPlayer();
        if (sender == null) {
            source.sendMessage(Text.literal("§c只有玩家可以转账。"));
            return 0;
        }
        ServerPlayerEntity target = getPlayer(ctx, "target");
        if (target == null) {
            source.sendMessage(Text.literal("§c找不到该玩家。"));
            return 0;
        }
        double amount = DoubleArgumentType.getDouble(ctx, "amount");
        if (target.getUuid().equals(sender.getUuid())) {
            source.sendMessage(Text.literal("§c不能给自己转账。"));
            return 0;
        }
        if (!EconomyManager.INSTANCE.withdraw(sender.getUuid(), amount)) {
            source.sendMessage(Text.literal("§c余额不足。"));
            return 0;
        }
        EconomyManager.INSTANCE.deposit(target.getUuid(), amount);
        String amt = EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(amount);
        sender.sendMessage(Text.literal("§a已向 " + target.getName().getString() + " 支付 " + amt));
        target.sendMessage(Text.literal("§a收到来自 " + sender.getName().getString() + " 的 " + amt));
        return 1;
    }

    private static int top(ServerCommandSource source) {
        var list = EconomyManager.INSTANCE.getTop(10);
        source.sendMessage(Text.literal("§6=== 财富排行榜 ==="));
        int i = 1;
        for (Map.Entry<java.util.UUID, io.github.economymod.economy.Account> e : list) {
            source.sendMessage(Text.literal("§e" + i + ". §f" + EconomyManager.INSTANCE.getName(e.getKey()) +
                    " §7- §a" + EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(e.getValue().balance)));
            i++;
        }
        return 1;
    }

    // ---------------------------------------------------------------- econ (admin)

    private static void registerEcon(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("econ")
                .requires(src -> src.hasPermissionLevel(2))
                .then(literal("give")
                        .then(argument("target", EntityArgumentType.player())
                                .then(argument("amount", DoubleArgumentType.doubleArg(0))
                                        .executes(Commands::econGive))))
                .then(literal("take")
                        .then(argument("target", EntityArgumentType.player())
                                .then(argument("amount", DoubleArgumentType.doubleArg(0))
                                        .executes(Commands::econTake))))
                .then(literal("set")
                        .then(argument("target", EntityArgumentType.player())
                                .then(argument("amount", DoubleArgumentType.doubleArg(0))
                                        .executes(Commands::econSet))))
                .then(literal("reset")
                        .then(argument("target", EntityArgumentType.player())
                                .executes(Commands::econReset)))
                .then(literal("reload")
                        .executes(Commands::econReload)));
    }

    private static int econGive(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity t = getPlayer(ctx, "target");
        if (t == null) return 0;
        double a = DoubleArgumentType.getDouble(ctx, "amount");
        EconomyManager.INSTANCE.deposit(t.getUuid(), a);
        ctx.getSource().sendMessage(Text.literal("§a已给予 " + t.getName().getString() + " " +
                EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(a)));
        return 1;
    }

    private static int econTake(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity t = getPlayer(ctx, "target");
        if (t == null) return 0;
        double a = DoubleArgumentType.getDouble(ctx, "amount");
        if (!EconomyManager.INSTANCE.withdraw(t.getUuid(), a)) {
            ctx.getSource().sendMessage(Text.literal("§c" + t.getName().getString() + " 余额不足。"));
            return 0;
        }
        ctx.getSource().sendMessage(Text.literal("§a已从 " + t.getName().getString() + " 扣除 " +
                EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(a)));
        return 1;
    }

    private static int econSet(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity t = getPlayer(ctx, "target");
        if (t == null) return 0;
        double a = DoubleArgumentType.getDouble(ctx, "amount");
        EconomyManager.INSTANCE.set(t.getUuid(), a, t.getName().getString());
        ctx.getSource().sendMessage(Text.literal("§a已设置 " + t.getName().getString() + " 的余额为 " +
                EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(a)));
        return 1;
    }

    private static int econReset(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity t = getPlayer(ctx, "target");
        if (t == null) return 0;
        EconomyManager.INSTANCE.reset(t.getUuid(), t.getName().getString());
        ctx.getSource().sendMessage(Text.literal("§a已重置 " + t.getName().getString() + " 的余额。"));
        return 1;
    }

    private static int econReload(CommandContext<ServerCommandSource> ctx) {
        try {
            EconomyMod.config = Config.load();
            EconomyManager.INSTANCE.load();
            ChestShopManager.INSTANCE.load();
            MarketManager.INSTANCE.load();
            TeleportManager.INSTANCE.load();
            ctx.getSource().sendMessage(Text.literal("§a已重新加载配置文件和数据。"));
        } catch (Exception e) {
            ctx.getSource().sendMessage(Text.literal("§c§l重载失败: §f" + e.getMessage()));
            EconomyMod.LOGGER.error("[EconomyMod] /econ reload failed: {}", e.getMessage(), e);
        }
        return 1;
    }

    // ---------------------------------------------------------------- shop

    private static void registerShop(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("shop")
                // ── Chat-wizard commands (used by clickable buttons) ────
                .then(literal("type")
                        .then(argument("type", StringArgumentType.word())
                                .executes(Commands::shopType)))
                .then(literal("price")
                        .then(argument("price", DoubleArgumentType.doubleArg(0))
                                .executes(Commands::shopPrice)))
                .then(literal("amount")
                        .then(argument("amount", IntegerArgumentType.integer(1))
                                .executes(Commands::shopAmount)))
                .then(literal("trade")
                        .then(argument("quantity", IntegerArgumentType.integer(1))
                                .executes(Commands::shopTrade)))
                .then(literal("buy")
                        .then(argument("trades", IntegerArgumentType.integer(1))
                                .executes(Commands::shopBuy)))
                .then(literal("sell")
                        .then(argument("trades", IntegerArgumentType.integer(1))
                                .executes(Commands::shopSell)))
                .then(literal("setbuyprice")
                        .then(argument("price", DoubleArgumentType.doubleArg(0))
                                .executes(Commands::shopSetBuyPrice)))
                .then(literal("setsellprice")
                        .then(argument("price", DoubleArgumentType.doubleArg(0))
                                .executes(Commands::shopSetSellPrice)))
                .then(literal("cancel").executes(Commands::shopCancel))
                // ── Classic commands ─────────────────────────────────────
                .then(literal("create")
                        .then(argument("type", StringArgumentType.word())
                                .then(argument("price", DoubleArgumentType.doubleArg(0))
                                        .then(argument("amount", IntegerArgumentType.integer(1))
                                                .executes(ctx -> shopCreate(ctx, -1))
                                                .then(argument("limit", IntegerArgumentType.integer(0))
                                                        .executes(ctx -> shopCreate(ctx,
                                                                IntegerArgumentType.getInteger(ctx, "limit"))))))))
                .then(literal("remove").executes(Commands::shopRemove))
                .then(literal("info").executes(Commands::shopInfo)));
    }

    private static int shopCreate(CommandContext<ServerCommandSource> ctx, int limit) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(Text.literal("§c只有玩家可以创建商店。"));
            return 0;
        }
        String type = StringArgumentType.getString(ctx, "type").toLowerCase();
        if (!type.equals("buy") && !type.equals("sell")) {
            p.sendMessage(Text.literal("§c类型必须是 buy 或 sell。"));
            return 0;
        }
        double price = DoubleArgumentType.getDouble(ctx, "price");
        int amount = IntegerArgumentType.getInteger(ctx, "amount");
        BlockPos pos = getTargetChest(p);
        if (pos == null) {
            p.sendMessage(Text.literal("§c请朝向一个箱子后重试。"));
            return 0;
        }
        ChestShopManager.INSTANCE.createFromChest(p, p.getWorld(), pos, type, price, amount, limit);
        return 1;
    }

    private static int shopRemove(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(Text.literal("§c只有玩家可以移除商店。"));
            return 0;
        }
        BlockPos pos = getTargetChest(p);
        if (pos == null) {
            p.sendMessage(Text.literal("§c请朝向一个箱子后重试。"));
            return 0;
        }
        ChestShopManager.INSTANCE.remove(p, p.getWorld(), pos);
        return 1;
    }

    private static int shopInfo(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(Text.literal("§c只有玩家可以查看商店。"));
            return 0;
        }
        BlockPos pos = getTargetChest(p);
        if (pos == null) {
            p.sendMessage(Text.literal("§c请朝向一个箱子后重试。"));
            return 0;
        }
        ChestShopManager.INSTANCE.info(p, p.getWorld(), pos);
        return 1;
    }

    // ── Chat wizard commands ────────────────────────────────────────────

    private static int shopType(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        String type = StringArgumentType.getString(ctx, "type");
        ChestShopManager.INSTANCE.onSelectType(p, type);
        return 1;
    }

    private static int shopPrice(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        double price = DoubleArgumentType.getDouble(ctx, "price");
        ChestShopManager.INSTANCE.onSelectPrice(p, price);
        return 1;
    }

    private static int shopAmount(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        int amount = IntegerArgumentType.getInteger(ctx, "amount");
        ChestShopManager.INSTANCE.onSelectAmount(p, amount);
        return 1;
    }

    private static int shopTrade(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        int quantity = IntegerArgumentType.getInteger(ctx, "quantity");
        ChestShopManager.INSTANCE.executeBuy(p, quantity); // /shop trade is an alias for buy
        return 1;
    }

    private static int shopBuy(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        int trades = IntegerArgumentType.getInteger(ctx, "trades");
        ChestShopManager.INSTANCE.executeBuy(p, trades);
        return 1;
    }

    private static int shopSell(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        int trades = IntegerArgumentType.getInteger(ctx, "trades");
        ChestShopManager.INSTANCE.executeSell(p, trades);
        return 1;
    }

    private static int shopSetBuyPrice(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        double price = DoubleArgumentType.getDouble(ctx, "price");
        ChestShopManager.INSTANCE.setBuyPrice(p, price);
        return 1;
    }

    private static int shopSetSellPrice(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        double price = DoubleArgumentType.getDouble(ctx, "price");
        ChestShopManager.INSTANCE.setSellPrice(p, price);
        return 1;
    }

    private static int shopCancel(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        ChestShopManager.INSTANCE.onCancel(p);
        return 1;
    }

    private static BlockPos getTargetChest(ServerPlayerEntity player) {
        HitResult hit = player.raycast(5.0, 0.0f, false);
        if (!(hit instanceof BlockHitResult bhr)) return null;
        World world = player.getWorld();
        BlockPos pos = bhr.getBlockPos();
        BlockState state = world.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock) return pos;
        return null;
    }

    // ---------------------------------------------------------------- market

    private static void registerMarket(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("market")
                .executes(ctx -> marketGui(ctx.getSource()))
                .then(literal("gui").executes(ctx -> marketGui(ctx.getSource())))
                .then(literal("open")
                        .executes(ctx -> marketOpen(ctx.getSource(), 1))
                        .then(argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> marketOpen(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "page")))))
                .then(literal("sell")
                        .then(argument("price", DoubleArgumentType.doubleArg(0))
                                .executes(Commands::marketSell)))
                .then(literal("buy")
                        .then(argument("id", StringArgumentType.word())
                                .executes(ctx -> marketBuy(ctx))))
                .then(literal("remove")
                        .then(argument("id", StringArgumentType.word())
                                .executes(ctx -> marketRemove(ctx)))));
    }

    /**
     * Open the interactive market GUI. This uses the vanilla {@code GENERIC_9X6}
     * container, so the menu renders on EVERY client — including vanilla players
     * who do not have the mod installed. All clicks are handled server-side in
     * {@link MarketChestMenu}.
     */
    private static int marketGui(ServerCommandSource source) {
        ServerPlayerEntity p = source.getPlayer();
        if (p == null) {
            source.sendMessage(Text.literal("§c请在游戏内打开市场 GUI。"));
            return 0;
        }
        p.openHandledScreen(new SimpleNamedScreenHandlerFactory(
                (syncId, inv, pl) -> new MarketChestMenu(syncId, inv, (ServerPlayerEntity) pl),
                Text.literal("§6全球市场")));
        return 1;
    }

    private static int marketSell(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(Text.literal("§c只有玩家可以出售。"));
            return 0;
        }
        double price = DoubleArgumentType.getDouble(ctx, "price");
        ItemStack held = p.getMainHandStack();
        if (held.isEmpty()) {
            p.sendMessage(Text.literal("§c请手持要出售的物品。"));
            return 0;
        }
        int amt = held.getCount();
        String name = held.getName().getString();
        String id = MarketManager.INSTANCE.list(p, held, price);
        held.decrement(amt); // consume from hand
        p.sendMessage(Text.literal("§a已上架 " + amt + " x " + name + " @ " +
                EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(price) + " (订单号 " + id + ")"));
        return 1;
    }

    private static int marketBuy(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(Text.literal("§c只有玩家可以购买。"));
            return 0;
        }
        String id = StringArgumentType.getString(ctx, "id");
        MarketManager.INSTANCE.buy(p, id);
        return 1;
    }

    private static int marketRemove(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(Text.literal("§c只有玩家可以下架。"));
            return 0;
        }
        String id = StringArgumentType.getString(ctx, "id");
        MarketManager.INSTANCE.remove(p, id);
        return 1;
    }

    private static int marketOpen(ServerCommandSource source, int page) {
        var all = new java.util.ArrayList<>(MarketManager.INSTANCE.all());
        if (all.isEmpty()) {
            source.sendMessage(Text.literal("§7全球市场暂无商品。"));
            return 1;
        }
        int perPage = 8;
        int pages = (int) Math.ceil(all.size() / (double) perPage);
        page = Math.max(1, Math.min(page, pages));
        int from = (page - 1) * perPage;
        int to = Math.min(from + perPage, all.size());
        source.sendMessage(Text.literal("§6=== 全球市场 (第 " + page + "/" + pages + " 页) ==="));
        for (int i = from; i < to; i++) {
            MarketEntry e = all.get(i);
            ItemStack sample = MarketManager.resolve(e, source.getServer().getRegistryManager());
            String line = "§e" + e.id + " §7| §f" + sample.getName().getString() + " x" + e.amount +
                    " §7| §a" + EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(e.price) +
                    " §7| §f" + e.sellerName;
            Text click = Text.literal(line).styled(s -> s
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/market buy " + e.id))
                    .withColor(Formatting.YELLOW));
            source.sendMessage(click);
        }
        if (pages > 1) {
            source.sendMessage(Text.literal("§7用 /market open " + (page + 1) + " 查看下一页。"));
        }
        return 1;
    }
}
