package io.github.economymod.placeholder;

import eu.pb4.placeholders.api.PlaceholderContext;
import eu.pb4.placeholders.api.PlaceholderHandler;
import eu.pb4.placeholders.api.PlaceholderResult;
import io.github.economymod.EconomyMod;
import io.github.economymod.economy.EconomyManager;
import io.github.economymod.market.MarketEntry;
import io.github.economymod.market.MarketManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.Comparator;
import java.util.Optional;

/**
 * Registers economy placeholders for the Text Placeholder API (mod).
 *
 * Available placeholders (player-scoped):
 *   %economymod_balance%           formatted balance with symbol, e.g. $1,234.50
 *   %economymod_balance_raw%       raw number, e.g. 1234.50
 *   %economymod_currency%          currency name
 *   %economymod_symbol%            currency symbol
 *   %economymod_top_name_1..10%    name of the Nth richest player
 *   %economymod_top_balance_1..10% formatted balance of the Nth richest player
 */
public final class Placeholders {
    private Placeholders() {
    }

    public static void register() {
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_balance"), (ctx, arg) -> {
            ServerPlayerEntity p = ctx.player();
            if (p == null) return PlaceholderResult.invalid();
            double bal = EconomyManager.INSTANCE.getBalance(p.getUuid());
            return PlaceholderResult.value(Text.literal(EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(bal)));
        });
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_balance_raw"), (ctx, arg) -> {
            ServerPlayerEntity p = ctx.player();
            if (p == null) return PlaceholderResult.invalid();
            return PlaceholderResult.value(Text.literal(EconomyManager.INSTANCE.format(EconomyManager.INSTANCE.getBalance(p.getUuid()))));
        });
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_currency"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(EconomyMod.config.currencyName)));
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_symbol"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(EconomyMod.config.currencySymbol)));

        for (int i = 1; i <= 10; i++) {
            final int rank = i;
            eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_top_name_" + i), (ctx, arg) -> topName(rank));
            eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_top_balance_" + i), (ctx, arg) -> topBalance(rank));
        }

        // --- Global market placeholders (not player-scoped) ---
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_market_count"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(String.valueOf(MarketManager.INSTANCE.all().size()))));
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_market_top_name"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(topMarketEntry().map(e -> e.itemName != null ? e.itemName : "物品").orElse("—"))));
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_market_top_amount"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(topMarketEntry().map(e -> String.valueOf(e.amount)).orElse("0"))));
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_market_top_price"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(topMarketEntry().map(e -> EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(e.price)).orElse("0"))));
        eu.pb4.placeholders.api.Placeholders.register(Identifier.of("economymod_market_top_seller"), (ctx, arg) ->
                PlaceholderResult.value(Text.literal(topMarketEntry().map(e -> e.sellerName != null ? e.sellerName : "—").orElse("—"))));

        EconomyMod.LOGGER.info("[EconomyMod] Registered Text Placeholder API placeholders.");
    }

    private static PlaceholderResult topName(int rank) {
        var list = EconomyManager.INSTANCE.getTop(10);
        if (rank > list.size()) return PlaceholderResult.value(Text.literal("-"));
        return PlaceholderResult.value(Text.literal(EconomyManager.INSTANCE.getName(list.get(rank - 1).getKey())));
    }

    private static PlaceholderResult topBalance(int rank) {
        var list = EconomyManager.INSTANCE.getTop(10);
        if (rank > list.size()) return PlaceholderResult.value(Text.literal("0"));
        double bal = list.get(rank - 1).getValue().balance;
        return PlaceholderResult.value(Text.literal(EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(bal)));
    }

    /** Most expensive global-market listing, if any. */
    private static Optional<MarketEntry> topMarketEntry() {
        return MarketManager.INSTANCE.all().stream()
                .max(Comparator.comparingDouble(e -> e.price));
    }
}
